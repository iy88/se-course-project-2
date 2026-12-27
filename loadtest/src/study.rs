//! Named offline diagnostics. A repeats the unchanged limits with the same
//! split limiter used in the other groups, so routing overhead has a control.
use anyhow::{Context, Result, ensure};
use clap::ValueEnum;
use serde_json::Value;
use std::collections::BTreeMap;
use std::path::Path;

#[derive(Clone, Copy, PartialEq, Eq, Debug, ValueEnum)]
pub enum ModelStudy {
  A,
  B,
  CRate,
  C,
  D,
  ESlots,
  E,
  F,
  G,
  EWorkers,
  EEmbedding,
  ECombined,
}

impl ModelStudy {
  pub fn label(self) -> String {
    self.to_possible_value().unwrap().get_name().to_string()
  }

  pub fn overrides(self) -> BTreeMap<&'static str, u64> {
    use ModelStudy::*;
    let (rpm, inflight, consumers) = match self {
      A => (60, 4, 2),
      B | CRate | C => (600, 4, 2),
      D => (600, 8, 4),
      ESlots => (600, 16, 2),
      E | EWorkers | EEmbedding | ECombined => (600, 16, 8),
      F => (600, 24, 12),
      G => (1_200, 16, 8),
    };
    let (rank_rpm, rank_tpm, rank_slots) = match self {
      A | B => (60, 5_000_000, 4),
      CRate => (2_400, 5_000_000, 4),
      _ => (2_400, 7_200_000, 8),
    };
    let mut settings = BTreeMap::from([
      ("MODEL_REQUESTS_PER_MINUTE", rpm),
      ("MODEL_MAX_INFLIGHT", inflight),
      ("QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY", consumers),
      ("LOADTEST_RERANK_REQUESTS_PER_MINUTE", rank_rpm),
      ("LOADTEST_RERANK_TOKENS_PER_MINUTE", rank_tpm),
      ("LOADTEST_RERANK_MAX_INFLIGHT", rank_slots),
    ]);
    if matches!(self, EWorkers | ECombined) {
      settings.insert("QA_GENERATION_MQ_CONSUMER_CONCURRENCY", 2);
    }
    if matches!(self, EEmbedding | ECombined) {
      // The embedding budget is in bytes. Do not substitute a provider token quota.
      settings.insert("EMBEDDING_REQUESTS_PER_MINUTE", 6_000);
    }
    settings
  }
}

pub fn verify(dir: &Path, opts: &crate::Options) -> Result<()> {
  let read = |file: &str| -> Result<Value> {
    Ok(serde_json::from_slice(
      &std::fs::read(dir.join(file)).with_context(|| format!("missing {file}"))?,
    )?)
  };
  let profile = read("study-profile.json")?;
  let planned = crate::runtime::profile(opts).context("missing study profile")?;
  for (key, &value) in &planned {
    if key.starts_with("LOADTEST_RERANK_")
      || matches!(
        *key,
        "MODEL_REQUESTS_PER_MINUTE"
          | "MODEL_TOKENS_PER_MINUTE"
          | "MODEL_MAX_INFLIGHT"
          | "EMBEDDING_REQUESTS_PER_MINUTE"
          | "QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY"
          | "QA_GENERATION_MQ_CONSUMER_CONCURRENCY"
      )
    {
      ensure!(profile[key] == value, "unexpected worker setting: {key}");
    }
  }
  for name in ["api-1", "api-2", "worker-1", "worker-2", "scheduler-1"] {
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
  ] {
    ensure!(
      queues["max_consumers"][route] == 2 * planned[key],
      "unexpected consumer count for {route}"
    );
  }
  let qa = read("qa-audit.json")?;
  ensure!(
    qa["admission"]["QA_RERANK.granted"]
      .as_u64()
      .is_some_and(|n| n > 0),
    "missing rerank grants"
  );
  let audit = read("study-audit.json")?;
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

fn verify_receipts(report: &Value, audit: &Value) -> Result<()> {
  let receipts = audit["sse"].as_array().context("missing SSE receipts")?;
  let mut matched = 0;
  for phase in report["phases"].as_array().context("missing phases")? {
    let n = phase["stage"]["metrics"]["qa_terminal"]["succeeded"]
      .as_u64()
      .unwrap_or_default();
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
    let report = json!({"phases":[{"id":"P-01","stage":{}},{"id":"P-02","stage":{"metrics":{
      "qa_terminal":{"succeeded":4}}}},{"id":"P-06","skipped":true}]});
    let row = json!({"phase":"P-02","receipts":4,"answers":4,"first_matched":4,"terminal_matched":4,
                       "first_min_us":4,"terminal_min_us":10});
    let audit = json!({"sse":[row]});
    verify_receipts(&report, &audit).unwrap();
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
