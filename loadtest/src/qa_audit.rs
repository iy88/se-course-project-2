//! Cross-check the replayed first turns against titles, usage receipts and worker admission logs.
use anyhow::{Context, Result, ensure};
use serde_json::{Value, json};
use std::{collections::BTreeMap, fs, path::Path};

pub fn verify(dir: &Path, workers: usize) -> Result<()> {
  let mut reports = 0;
  let mut counters = BTreeMap::<String, i64>::new();
  for file in fs::read_dir(dir)? {
    let path = file?.path();
    if path
      .file_name()
      .and_then(|name| name.to_str())
      .is_some_and(|name| name.starts_with("admission-") && name.ends_with(".json"))
    {
      let worker: BTreeMap<String, i64> = serde_json::from_slice(&fs::read(path)?)?;
      reports += 1;
      for (label, count) in worker {
        *counters.entry(label).or_default() += count;
      }
    }
  }
  let diagnostics: Value = serde_json::from_slice(&fs::read(dir.join("qa-diagnostics.json"))?)?;
  let attempts: Vec<Value> = serde_json::from_slice(&fs::read(dir.join("model-attempts.json"))?)?;
  let verified = verify_titles(&diagnostics["titles"], &attempts);
  let complete = reports == workers
    && ["QA_GENERATION.granted", "QA_TITLE.granted"]
      .iter()
      .all(|key| counters.get(*key).is_some_and(|n| *n > 0));
  fs::write(
    dir.join("qa-audit.json"),
    serde_json::to_vec_pretty(&json!({
      "worker_reports":reports, "admission":counters, "admission_complete":complete,
      "verified_titles":verified.as_ref().ok()
    }))?,
  )?;
  verified?;
  ensure!(complete, "missing worker admission evidence");
  Ok(())
}

fn verify_titles(titles: &Value, attempts: &[Value]) -> Result<u64> {
  // All acceptance sessions start with a fresh question. No deletion or edit occurs in this suite.
  let rows = titles.as_array().context("missing title diagnostics")?;
  ensure!(
    rows.len() == 1 && rows[0]["task_state"] == "SUCCEEDED",
    "unfinished, missing or failed first-turn titles"
  );
  let expected = rows[0]["tasks"].as_u64().context("missing title count")?;
  let sent = attempts
    .iter()
    .filter(|row| row["purpose"] == "QA_TITLE" && row["outbound_state"] == "SENT")
    .try_fold(0_u64, |sum, row| Some(sum + row["calls"].as_u64()?))
    .context("invalid title attempt count")?;
  ensure!(
    expected > 0 && rows[0]["matched"] == expected && sent == expected,
    "title writeback and provider receipts disagree"
  );
  Ok(expected)
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn every_eligible_first_answer_needs_one_written_title_and_one_send() {
    let titles = json!([{"task_state":"SUCCEEDED","tasks":2,"matched":2}]);
    let mut calls = [json!({"purpose":"QA_TITLE","outbound_state":"SENT","calls":2})];
    assert_eq!(verify_titles(&titles, &calls).unwrap(), 2);
    for invalid in [
      json!([]),
      json!([{"task_state":"MISSING","tasks":2,"matched":2}]),
      json!([{"task_state":"SUCCEEDED","tasks":2,"matched":1}]),
      json!([titles[0],{"task_state":"FAILED","tasks":1}]),
    ] {
      assert!(verify_titles(&invalid, &calls).is_err());
    }
    calls[0]["calls"] = json!(3);
    assert!(verify_titles(&titles, &calls).is_err());
  }
}
