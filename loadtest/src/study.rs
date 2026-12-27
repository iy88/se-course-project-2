//! Observe the production admission path under the fixed acceptance workload.
use anyhow::{Context, Result, ensure};
use clap::ValueEnum;
use serde_json::Value;
use std::path::Path;

#[derive(Clone, Copy, PartialEq, Eq, Debug, ValueEnum)]
pub enum ModelStudy {
  ECombined,
}

impl ModelStudy {
  pub fn label(self) -> String {
    self.to_possible_value().unwrap().get_name().to_string()
  }
}

pub fn verify(dir: &Path) -> Result<()> {
  let read = |file: &str| -> Result<Value> {
    Ok(serde_json::from_slice(
      &std::fs::read(dir.join(file)).with_context(|| format!("missing {file}"))?,
    )?)
  };
  let planned = crate::runtime::profile();
  for worker in ["worker-1", "worker-2"] {
    let profile = read(&format!("study-profile-{worker}.json"))?;
    for key in [
      "MODEL_TOKENS_PER_MINUTE",
      "MODEL_MAX_INFLIGHT",
      "MODEL_CONNECT_TIMEOUT_MS",
      "MODEL_FIRST_RESPONSE_TIMEOUT_MS",
      "MODEL_STREAM_IDLE_TIMEOUT_MS",
      "MODEL_EXECUTION_LEASE_MS",
      "MODEL_SEND_WINDOW_MS",
      "RERANK_SEND_WINDOW_MS",
      "EMBEDDING_SEND_WINDOW_MS",
      "RERANK_REQUESTS_PER_MINUTE",
      "RERANK_TOKENS_PER_MINUTE",
      "RERANK_MAX_INFLIGHT",
      "EMBEDDING_REQUESTS_PER_MINUTE",
      "EMBEDDING_INPUT_UNITS_PER_MINUTE",
      "EMBEDDING_MAX_IN_FLIGHT",
      "EMBEDDING_CALL_TIMEOUT_MS",
      "QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY",
      "QA_GENERATION_MQ_CONSUMER_CONCURRENCY",
      "QA_GENERATION_MQ_CONSUMER_PREFETCH",
    ] {
      ensure!(
        profile[key] == planned[key],
        "unexpected {worker} setting: {key}"
      );
    }
  }
  for name in ["api-1", "api-2", "worker-1", "worker-2", "scheduler-1"] {
    let dispatch = read(&format!("study-dispatch-{name}.json"))?;
    verify_dispatch(&dispatch, name, &planned)?;
    let pool = read(&format!("study-pool-{name}.json"))?;
    ensure!(
      pool["count"].as_u64().is_some_and(|n| n > 0),
      "missing pool sample for {name}"
    );
  }
  let queues = read("study-queues.json")?;
  ensure!(
    queues["failed"] == false && queues["samples"].as_u64().is_some_and(|n| n > 0),
    "RabbitMQ samples unavailable"
  );
  for (route, key) in [
    (
      "model.generate",
      "QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY",
    ),
    ("qa.generation", "QA_GENERATION_MQ_CONSUMER_CONCURRENCY"),
    ("qa.deadline", "QA_GENERATION_MQ_CONSUMER_CONCURRENCY"),
    ("model.rerank", "QA_GENERATION_MQ_CONSUMER_CONCURRENCY"),
    (
      "model.query-embedding",
      "QA_GENERATION_MQ_CONSUMER_CONCURRENCY",
    ),
    (
      "model.completed.qa",
      "QA_GENERATION_MQ_CONSUMER_CONCURRENCY",
    ),
  ] {
    ensure!(
      queues["max_consumers"][route] == 2 * planned[key],
      "unexpected consumer count for {route}"
    );
  }
  ensure!(
    queues["max_consumers"]["qa.title"] == 2,
    "unexpected title consumers"
  );
  let qa = read("qa-audit.json")?;
  for purpose in ["QA_PLAN", "QA_GENERATION", "QA_TITLE"] {
    for reason in ["REQUEST_LIMIT", "PACING"] {
      let key = format!("{purpose}.wait.{reason}");
      ensure!(
        qa["admission"].get(&key).is_none_or(|n| n == 0),
        "unexpected generation wait: {key}"
      );
    }
  }
  ensure!(
    qa["admission"]["QA_RERANK.granted"]
      .as_u64()
      .is_some_and(|n| n > 0),
    "missing rerank grants"
  );
  let audit = read("study-audit.json")?;
  let deadlines = audit["dispatch"]
    .as_array()
    .context("missing dispatch audit")?;
  ensure!(
    !deadlines.is_empty() && deadlines.iter().all(|row| row["violations"] == 0),
    "inconsistent dispatch deadlines"
  );
  let stages = audit["stages"].as_array().context("missing task timings")?;
  ensure!(
    stages
      .iter()
      .any(|r| r["stage"] == "GENERATE" && r["delivered"].as_u64().is_some_and(|n| n > 0))
      && stages
        .iter()
        .all(|r| r["min_us"].as_i64().is_none_or(|us| us >= 0)),
    "invalid task timings"
  );
  verify_receipts(&read("report.json")?, &audit)
}

fn verify_dispatch(
  stats: &Value,
  instance: &str,
  planned: &std::collections::BTreeMap<&str, u64>,
) -> Result<()> {
  let series = stats.as_object().context("invalid dispatch statistics")?;
  if instance.starts_with("worker-") {
    ensure!(!series.is_empty(), "missing {instance} dispatch samples");
  }
  for (key, row) in series {
    let samples = row["samples"]
      .as_array()
      .context("missing dispatch samples")?;
    ensure!(
      row["count"].as_u64() == Some(samples.len() as u64)
        && !samples.is_empty()
        && samples.iter().all(Value::is_u64),
      "invalid or truncated dispatch samples for {instance} {key}"
    );
    if let Some(stem) = key.strip_suffix(".TOTAL") {
      let setting = match stem.split('.').next().unwrap_or_default() {
        "QA_GENERATION" | "QA_PLAN" | "QA_TITLE" => "MODEL_SEND_WINDOW_MS",
        "QA_RERANK" => "RERANK_SEND_WINDOW_MS",
        _ => "EMBEDDING_SEND_WINDOW_MS",
      };
      let window = &stats[format!("{stem}.WINDOW")];
      ensure!(
        window["count"] == row["count"]
          && window["samples"].as_array().is_some_and(|values| values
            .iter()
            .all(|value| value.as_u64() == Some(1000 * planned[setting]))),
        "unexpected actual permit window for {instance} {key}"
      );
      if stem.ends_with(".CONFIRMED") {
        let remaining = &stats[format!("{stem}.REMAINING")];
        ensure!(
          remaining["count"] == row["count"]
            && remaining["samples"].as_array().is_some_and(|values| values
              .iter()
              .all(|value| value.as_u64().is_some_and(|n| n > 0))),
          "missing or expired post-confirmation deadline for {instance} {stem}"
        );
        for segment in [
          "AUTHORIZATION",
          "FINAL_VERIFY",
          "CONFIRM",
          "OUTBOUND_VERIFY",
        ] {
          ensure!(
            stats[format!("{stem}.{segment}")]["count"] == row["count"],
            "missing {instance} {stem} {segment} samples"
          );
        }
      }
    }
  }
  Ok(())
}

fn verify_receipts(report: &Value, audit: &Value) -> Result<()> {
  let receipts = audit["sse"].as_array().context("missing SSE receipts")?;
  let mut matched = 0;
  for phase in report["phases"].as_array().context("missing phases")? {
    let metrics = &phase["stage"]["metrics"];
    ensure!(metrics.is_object(), "missing stage metrics");
    if phase["id"] == "P-01" {
      ensure!(
        metrics.get("qa_terminal").is_none(),
        "unexpected QA in P-01"
      );
      continue;
    }
    let n = metrics["qa_terminal"]["succeeded"]
      .as_u64()
      .context("missing QA terminal count")?;
    if n > 0 {
      let row = receipts
        .iter()
        .find(|r| r["phase"] == phase["id"])
        .context("missing SSE phase")?;
      ensure!(
        ["receipts", "answers", "first_matched", "terminal_matched"]
          .iter()
          .all(|key| row[key] == n)
          && ["first_min_us", "terminal_min_us"]
            .iter()
            .all(|key| row[key].as_i64().is_some_and(|t| t >= 0)),
        "unmatched or invalid SSE event times"
      );
      matched += 1;
    }
  }
  ensure!(
    matched > 0 && matched == receipts.len(),
    "unexpected SSE phases"
  );
  Ok(())
}

#[cfg(test)]
mod tests {
  use super::*;
  use serde_json::json;

  #[test]
  fn delivery_counts_must_match_observed_successful_terminals_by_phase() {
    let report = json!({"phases":[{"id":"P-01","stage":{"metrics":{}}},{"id":"P-02","stage":{"metrics":{
      "qa_terminal":{"succeeded":4}}}}]});
    let row = json!({"phase":"P-02","receipts":4,"answers":4,"first_matched":4,"terminal_matched":4,
                       "first_min_us":4,"terminal_min_us":10});
    let audit = json!({"sse":[row]});
    verify_receipts(&report, &audit).unwrap();
    let mut incomplete = report.clone();
    incomplete["phases"][0]["stage"] = Value::Null;
    assert!(verify_receipts(&incomplete, &audit).is_err());
    let mut missing = report.clone();
    missing["phases"][1]["stage"]["metrics"] = json!({});
    assert!(verify_receipts(&missing, &audit).is_err());
    for (key, bad) in [
      ("answers", json!(3)),
      ("first_matched", json!(3)),
      ("terminal_min_us", json!(-1)),
      ("phase", json!("P-03")),
    ] {
      let mut invalid = audit.clone();
      invalid["sse"][0][key] = bad;
      assert!(verify_receipts(&report, &invalid).is_err());
    }
    assert!(verify_receipts(&report, &json!({"sse":[row,row]})).is_err());
  }
}
