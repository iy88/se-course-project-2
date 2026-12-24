//! Reconcile each fault receipt with its reservation and both student quota windows.
use super::Fault;
use anyhow::{Context, Result, ensure};
use serde_json::Value;
use std::{
  collections::{HashMap, HashSet},
  fs,
  path::Path,
};

pub fn verify(dir: &Path, fault: Fault) -> Result<u64> {
  let report = serde_json::from_slice(&fs::read(dir.join("quota-audit.json"))?)?;
  let tape: Value = serde_json::from_slice(&fs::read("resources/replay/profile.json")?)?;
  let first = tape["answer"]["chunks"]
    .as_array()
    .and_then(|chunks| {
      chunks
        .iter()
        .find(|c| c["text"].as_str().is_some_and(|t| !t.is_empty()))
    })
    .context("missing answer prefix")?;
  reconcile(&report, fault, &first["usage"])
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

fn reconcile(report: &Value, fault: Fault, usage: &Value) -> Result<u64> {
  let mut expected = HashMap::new();
  let mut seen = HashSet::new();
  let mut verified = 0;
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
    if row["purpose"] == "QA_GENERATION" && row["outcome"] == "UNKNOWN" {
      verify_timeout(row, fault, usage).with_context(|| format!("invalid timeout receipt {id}"))?;
      verified += 1;
    }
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
  Ok(verified)
}

fn verify_timeout(row: &Value, fault: Fault, usage: &Value) -> Result<()> {
  ensure!(
    row["outbound_state"] == "SENT" && row["sent"] == true,
    "timeout before dispatch"
  );
  if fault == Fault::GenerationTimeout {
    ensure!(
      row["error_code"] == "GENERATION_FIRST_RESPONSE_TIMEOUT"
        && row["reservation_status"] == "RELEASED"
        && row["usage_state"] == "UNKNOWN"
        && [
          "tokens_in",
          "tokens_out",
          "total_tokens",
          "cache_hit_input_tokens",
          "actual",
          "replay"
        ]
        .iter()
        .all(|k| row.get(k) == Some(&Value::Null)),
      "expected unknown usage and no charge"
    );
    return Ok(());
  }
  ensure!(
    row["error_code"] == "GENERATION_IDLE_TIMEOUT"
      && row["replay"] == true
      && row["reservation_status"] == "SETTLED"
      && row["usage_state"] == "ACTUAL",
    "expected settled replay prefix"
  );
  let input = units(usage, "inputTokens")?;
  let output = units(usage, "outputTokens")?;
  let cached = usage["cacheHitInputTokens"].as_u64().unwrap_or(0) as u128;
  ensure!(
    cached <= input
      && units(row, "tokens_in")? == input
      && units(row, "tokens_out")? == output
      && units(row, "total_tokens")? == units(usage, "totalTokens")?
      && row["cache_hit_input_tokens"] == usage["cacheHitInputTokens"],
    "prefix token mismatch"
  );
  let cache_cost = if cached == 0 {
    0
  } else {
    cached * units(row, "cache_rate")?
  };
  let cost =
    (input - cached) * units(row, "input_rate")? + output * units(row, "output_rate")? + cache_cost;
  ensure!(
    cost > 0 && units(row, "settled")? == cost,
    "incorrect prefix cost"
  );
  Ok(())
}

#[cfg(test)]
pub(crate) mod tests {
  use super::*;
  use serde_json::json;

  fn report() -> Value {
    let mut calls = Vec::new();
    for id in ["a", "b"] {
      calls.push(
        json!({"call_id":id,"account_id":"student","purpose":"QA_GENERATION",
        "outcome":"UNKNOWN","outbound_state":"SENT","sent":true,"ended":true,"error_code":"GENERATION_IDLE_TIMEOUT","replay":true,
        "tokens_in":99,"tokens_out":1,"total_tokens":100,"cache_hit_input_tokens":4,
        "input_rate":2,"output_rate":5,"cache_rate":1,"actual":199,"settled":199,"reserved":0,
        "usage_state":"ACTUAL","reservation_status":"SETTLED",
        "seven_day_window_id":"w","five_hour_window_id":"h"}),
      );
    }
    json!({"calls":calls,"windows":[
      {"window_id":"w","account_id":"student","window_type":"SEVEN_DAY","reserved":0,"settled":398},
      {"window_id":"h","account_id":"student","window_type":"FIVE_HOUR","reserved":0,"settled":398}
    ]})
  }

  fn timeout_report() -> Value {
    let mut r = report();
    for row in r["calls"].as_array_mut().unwrap() {
      for key in [
        "tokens_in",
        "tokens_out",
        "total_tokens",
        "cache_hit_input_tokens",
        "actual",
        "replay",
      ] {
        row[key] = Value::Null;
      }
      row["error_code"] = json!("GENERATION_FIRST_RESPONSE_TIMEOUT");
      row["settled"] = json!(0);
      row["reservation_status"] = json!("RELEASED");
      row["usage_state"] = json!("UNKNOWN");
    }
    for w in r["windows"].as_array_mut().unwrap() {
      w["settled"] = json!(0);
    }
    r
  }

  pub fn write_timeout_report(dir: &Path) -> Result<()> {
    fs::write(
      dir.join("quota-audit.json"),
      serde_json::to_vec(&timeout_report())?,
    )?;
    Ok(())
  }

  #[test]
  fn checks_each_prefix_charge_and_both_windows() -> Result<()> {
    let usage =
      json!({"inputTokens":99,"outputTokens":1,"totalTokens":100,"cacheHitInputTokens":4});
    let check = |r: &Value| reconcile(r, Fault::MidStream, &usage);
    assert_eq!(check(&report())?, 2);
    let mut r = report();
    r["calls"][0]["tokens_in"] = json!(98);
    r["calls"][1]["tokens_in"] = json!(100);
    assert!(check(&r).is_err());
    let mut r = report();
    for field in ["actual", "settled"] {
      r["calls"][0][field] = json!(198);
      r["calls"][1][field] = json!(200);
    }
    assert!(check(&r).is_err());
    for i in 0..2 {
      for field in ["reserved", "settled"] {
        let mut r = report();
        r["windows"][i][field] = json!(1);
        assert!(check(&r).is_err());
      }
    }
    Ok(())
  }

  #[test]
  fn timeout_unknown_is_distinct_from_zero() -> Result<()> {
    let mut r = timeout_report();
    let check = |r: &Value| reconcile(r, Fault::GenerationTimeout, &Value::Null);
    assert_eq!(check(&r)?, 2);
    r["calls"][0]["sent"] = json!(false);
    assert!(check(&r).is_err());
    r = timeout_report();
    r["calls"][0]["actual"] = json!(0);
    assert!(check(&r).is_err());
    r = timeout_report();
    r["calls"][0]["tokens_out"] = json!(0);
    assert!(check(&r).is_err());
    Ok(())
  }
}
