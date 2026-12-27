//! Optional, same-host diagnostic. No SSE content or account credentials leave the driver.
use serde::Serialize;
use std::sync::Mutex;
use std::time::{Duration, Instant, SystemTime};

#[derive(Serialize)]
pub struct Receipt {
  phase: &'static str,
  answer_id: String,
  first_us: u64,
  terminal_us: u64,
}

#[derive(Default)]
pub struct DeliveryLog(Mutex<Vec<Receipt>>);

impl DeliveryLog {
  pub fn record(&self, answer: &str, submitted: Instant, first: Duration, terminal: Duration) {
    // Map the frame receipt instants to the same wall clock as PostgreSQL's event timestamps.
    // Capturing "now" alone would include all time spent waiting for the terminal event.
    let base = SystemTime::now()
      .duration_since(SystemTime::UNIX_EPOCH)
      .expect("system clock before epoch")
      .saturating_sub(submitted.elapsed());
    self.0.lock().expect("receipt lock").push(Receipt {
      phase: "",
      answer_id: answer.to_owned(),
      first_us: (base + first).as_micros() as u64,
      terminal_us: (base + terminal).as_micros() as u64,
    });
  }

  pub fn take_phase(&self, phase: &'static str) -> Vec<Receipt> {
    let mut batch = std::mem::take(&mut *self.0.lock().expect("receipt lock"));
    for receipt in &mut batch {
      receipt.phase = phase;
    }
    batch
  }
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn receipts_keep_frame_spacing_and_are_drained_once() {
    let log = DeliveryLog::default();
    log.record(
      "answer",
      Instant::now() - Duration::from_secs(5),
      Duration::from_millis(200),
      Duration::from_millis(4100),
    );
    let rows = log.take_phase("P-02");
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].phase, "P-02");
    assert_eq!(rows[0].terminal_us - rows[0].first_us, 3_900_000);
    assert!(log.take_phase("P-03").is_empty());
  }
}
