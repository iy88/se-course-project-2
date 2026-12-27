//! Match each reservation to the actual charge and both account windows.
use anyhow::{Context, Result, ensure};
use serde_json::Value;
use std::{
  collections::{HashMap, HashSet},
  fs,
  path::Path,
};

pub fn verify(dir: &Path) -> Result<()> {
  let report = serde_json::from_slice(&fs::read(dir.join("quota-audit.json"))?)?;
  reconcile(&report)
}

fn string<'a>(row: &'a Value, key: &str) -> Result<&'a str> {
  row[key]
    .as_str()
    .with_context(|| format!("missing {key} in quota-audit.json"))
}

fn units(row: &Value, key: &str) -> Result<u128> {
  row[key]
    .as_u64()
    .map(u128::from)
    .with_context(|| format!("invalid {key} in quota-audit.json"))
}

fn reconcile(report: &Value) -> Result<()> {
  let mut expected = HashMap::new();
  let mut seen = HashSet::new();
  for row in report["calls"].as_array().context("missing calls")? {
    let id = string(row, "call_id")?;
    ensure!(seen.insert(id), "duplicate call {id}");
    ensure!(row["ended"] == true, "unfinished call {id}");
    let account = string(row, "account_id")?;
    let settled = units(row, "settled")?;
    ensure!(units(row, "reserved")? == 0, "outstanding reservation {id}");
    match string(row, "reservation_status")? {
      "SETTLED" => ensure!(units(row, "actual")? == settled, "charge mismatch {id}"),
      "RELEASED" => ensure!(
        settled == 0 && row["actual"].is_null(),
        "invalid release {id}"
      ),
      _ => anyhow::bail!("unfinished reservation {id}"),
    }
    for (key, kind) in [
      ("seven_day_window_id", "SEVEN_DAY"),
      ("five_hour_window_id", "FIVE_HOUR"),
    ] {
      *expected
        .entry((string(row, key)?, account, kind))
        .or_insert(0u128) += settled;
    }
    ensure!(row["outcome"] != "UNKNOWN", "unknown model outcome {id}");
  }
  for window in report["windows"].as_array().context("missing windows")? {
    let id = string(window, "window_id")?;
    let key = (
      id,
      string(window, "account_id")?,
      string(window, "window_type")?,
    );
    ensure!(
      units(window, "reserved")? == 0,
      "outstanding window reservation {id}"
    );
    ensure!(
      expected.remove(&key) == Some(units(window, "settled")?),
      "window charge mismatch {id}"
    );
  }
  ensure!(expected.is_empty(), "missing student quota window");
  Ok(())
}

#[cfg(test)]
mod tests {
  use super::*;
  use serde_json::json;

  #[test]
  fn charges_require_both_windows_and_no_outstanding_reservations() {
    let mut report = json!({
      "calls":[{"call_id":"a", "account_id":"u", "ended":true, "outcome":"SUCCEEDED",
        "actual":42,"settled":42,"reserved":0,"reservation_status":"SETTLED",
        "seven_day_window_id":"w","five_hour_window_id":"h"}],
      "windows":[{"window_id":"w","account_id":"u","window_type":"SEVEN_DAY","reserved":0,"settled":42},
        {"window_id":"h","account_id":"u","window_type":"FIVE_HOUR","reserved":0,"settled":42}]
    });
    reconcile(&report).unwrap();
    for i in 0..2 {
      for field in ["reserved", "settled"] {
        let mut bad = report.clone();
        bad["windows"][i][field] = json!(1);
        assert!(reconcile(&bad).is_err());
      }
    }
    report["windows"].as_array_mut().unwrap().pop();
    assert!(reconcile(&report).is_err());
  }
}
