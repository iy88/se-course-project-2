use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde::Serialize;

pub type Outcome<T> = Result<T, String>;

#[derive(Default)]
struct Samples {
  ok: Vec<f64>,
  errors: BTreeMap<String, u64>,
  slowest_failure_ms: f64,
}

#[derive(Clone, Default)]
pub struct Metrics(Arc<Mutex<BTreeMap<&'static str, Samples>>>);

#[derive(Serialize)]
pub struct Summary {
  pub samples: u64,
  pub succeeded: u64,
  pub failed: u64,
  pub errors: BTreeMap<String, u64>,
  pub p50_ms: Option<f64>,
  pub p95_ms: Option<f64>,
  pub p99_ms: Option<f64>,
  pub max_ms: Option<f64>,
  pub slowest_failure_ms: Option<f64>,
}

impl Metrics {
  pub fn record<T>(&self, name: &'static str, elapsed: Duration, result: &Outcome<T>) {
    let ms = elapsed.as_secs_f64() * 1000.0;
    let mut all = self.0.lock().expect("metrics lock");
    let samples = all.entry(name).or_default();
    match result {
      Ok(_) => samples.ok.push(ms),
      Err(error) => {
        *samples.errors.entry(error.clone()).or_default() += 1;
        samples.slowest_failure_ms = samples.slowest_failure_ms.max(ms);
      }
    }
  }

  pub fn summarize(&self) -> BTreeMap<&'static str, Summary> {
    self
      .0
      .lock()
      .expect("metrics lock")
      .iter()
      .map(|(&name, samples)| (name, summarize(samples)))
      .collect()
  }
}

fn summarize(samples: &Samples) -> Summary {
  let mut sorted = samples.ok.clone();
  sorted.sort_unstable_by(f64::total_cmp);
  let count = sorted.len() as u64;
  let failed = samples.errors.values().sum();
  let quantile = |numerator: usize| {
    if sorted.is_empty() {
      return None;
    }
    let rank = (sorted.len() * numerator).div_ceil(100);
    Some(sorted[rank - 1])
  };
  Summary {
    samples: count + failed,
    succeeded: count,
    failed,
    errors: samples.errors.clone(),
    p50_ms: quantile(50),
    p95_ms: quantile(95),
    p99_ms: quantile(99),
    max_ms: sorted.last().copied(),
    slowest_failure_ms: (failed > 0).then_some(samples.slowest_failure_ms),
  }
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn nearest_rank_uses_only_successful_samples() {
    let metrics = Metrics::default();
    for value in 1..=100 {
      metrics.record("test", Duration::from_millis(value), &Ok(()));
    }
    metrics.record(
      "test",
      Duration::from_millis(300),
      &Err::<(), _>("TIMEOUT".into()),
    );
    let summary = &metrics.summarize()["test"];
    assert_eq!(summary.samples, 101);
    assert_eq!(summary.p95_ms, Some(95.0));
    assert_eq!(summary.p99_ms, Some(99.0));
    assert_eq!(summary.slowest_failure_ms, Some(300.0));
  }
}
