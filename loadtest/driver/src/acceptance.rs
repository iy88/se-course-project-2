use super::*;
use serde_json::json;

#[derive(Clone, Copy, Serialize)]
struct Phase {
  id: &'static str,
  seconds: u64,
  users: usize,
  qa: usize,
  required: bool,
}

const fn phase(id: &'static str, seconds: u64, users: usize, qa: usize, required: bool) -> Phase {
  Phase {
    id,
    seconds,
    users,
    qa,
    required,
  }
}

const WARMUP: Phase = phase("P-00", 20, 60, 10, false);
const ADVANCED: Phase = phase("P-03", 90, 240, 40, false);
const RECOVERY: Phase = phase("P-07", 40, 120, 20, true);

// Recovery must follow the same workload even if a faster configuration leaves extra time.
const PHASES: [Phase; 6] = [
  WARMUP,
  phase("P-01", 60, 300, 0, true),
  phase("P-02", 120, 120, 20, true),
  ADVANCED,
  phase("P-04", 60, 30, 30, true),
  RECOVERY,
];

// A fresh run keeps the ramp-up and recovery without changing the acceptance budget.
fn phases(suite: Suite) -> Vec<Phase> {
  if matches!(suite, Suite::Exploration) {
    return vec![
      WARMUP,
      Phase {
        required: true,
        ..ADVANCED
      },
      phase("P-05", 45, 300, 50, true),
      phase("P-06", 45, 500, 80, true),
      RECOVERY,
    ];
  }
  PHASES.to_vec()
}

// Contiguous groups distribute each role across both round-robin API clients.
fn assignment(phase: Phase, index: usize) -> Operation {
  if index < phase.qa {
    return Operation::Qa;
  }
  let position = (index - phase.qa) * 100 / (phase.users - phase.qa);
  match position {
    0..20 => Operation::Search,
    20..45 => Operation::Browse,
    45..55 => Operation::History,
    55..65 => Operation::Notifications,
    65..75 => Operation::Stats,
    75..85 => Operation::Recommendations,
    85..90 => Operation::CourseNetwork,
    90..95 => Operation::SectionNetwork,
    _ => Operation::NodeSearch,
  }
}

fn gates(phase: Phase, stage: &Stage) -> Vec<String> {
  let mut failures = Vec::new();
  let mut reads = 0;
  if phase.users > phase.qa {
    for op in ORDINARY.into_iter().chain(SEMANTIC) {
      let name = op.name();
      let Some(metric) = stage.metrics.get(name) else {
        failures.push(format!("MISSING:{name}"));
        continue;
      };
      reads += stage
        .window_successes
        .get(name)
        .copied()
        .unwrap_or_default();
      let limit = match op {
        Operation::Browse
        | Operation::Stats
        | Operation::CourseNetwork
        | Operation::SectionNetwork => 1000.,
        _ => 500.,
      };
      if metric.succeeded < 30 || metric.failed * 1000 > metric.samples {
        failures.push(format!("SUCCESS:{name}"));
      }
      if metric.p95_ms.is_none_or(|v| v > limit) || metric.p99_ms.is_none_or(|v| v > 2. * limit) {
        failures.push(format!("LATENCY:{name}"));
      }
    }
    if reads < phase.seconds * if phase.qa == 0 { 1000 } else { 500 } {
      failures.push("READ_RPS".into());
    }
  }
  if phase.qa > 0 {
    if stage
      .metrics
      .get("qa")
      .is_none_or(|m| m.succeeded == 0 || m.failed * 100 > m.samples)
    {
      failures.push("QA_SUCCESS".into());
    }
    if stage.window_successes.get("qa").copied().unwrap_or(0) * 60 < phase.seconds * 20 {
      failures.push("QA_RATE".into());
    }
    if stage
      .metrics
      .get("qa_generation_accepted")
      .is_none_or(|m| m.p95_ms.is_none_or(|v| v > 1000.) || m.p99_ms.is_none_or(|v| v > 2000.))
    {
      failures.push("QA_ACCEPT".into());
    }
  }
  if stage.dropped > 0 {
    failures.push("DROPPED".into());
  }
  failures
}

fn critical(stage: &Stage) -> bool {
  stage
    .metrics
    .values()
    .flat_map(|m| m.errors.keys())
    .any(|code| {
      !(code.starts_with("HTTP_4")
        || code.starts_with("QA_FAILED:")
        || matches!(
          code.as_str(),
          "HTTP_TIMEOUT"
            | "HTTP_CONNECT"
            | "HTTP_TRANSPORT"
            | "SSE_TERMINAL_TIMEOUT"
            | "SSE_OPEN_TIMEOUT"
            | "SSE_CLOSED_BEFORE_TERMINAL"
        ))
    })
}

// Leave time for controller-side asynchronous drain and audit.
const DRIVER_SECONDS: u64 = 565;

pub(super) async fn run(
  args: &Args,
  config: Arc<Workload>,
  users: &[Arc<User>],
  preparation: Metrics,
) -> Result<()> {
  let phases = phases(args.suite);
  let mut report = json!({
    "version":1, "suite":args.suite, "ready_users":users.len(), "api_nodes":args.base_url.len(),
    "preparation":preparation.summarize(), "passed":false, "phases":[], "plan":phases,
  });
  write_report(&args.output, &report)?;
  ensure!(
    users.len() == 500 && args.base_url.len() == 2,
    "need 500 prepared students and two APIs"
  );
  let started = Instant::now();
  File::create_new(args.output.with_file_name("measurement.start"))?;
  let deadline = started + Duration::from_secs(DRIVER_SECONDS);
  let mut passed = true;
  let mut overloaded = false;
  let mut deliveries = Vec::new();
  for phase in phases {
    let remaining = deadline.saturating_duration_since(Instant::now()).as_secs();
    let exploration = matches!(phase.id, "P-05" | "P-06");
    if exploration && (overloaded || remaining < phase.seconds + 100) {
      if phase.required {
        passed = false;
      }
      println!("[{}] skipped: overload or recovery reserve", phase.id);
      report["phases"].as_array_mut().unwrap().push(
        json!({"id":phase.id,"skipped":true,"remaining_secs":remaining,"overload":overloaded}),
      );
      write_report(&args.output, &report)?;
      continue;
    }
    let plan = |index| Plan {
      suite: args.suite,
      operation: assignment(phase, index),
      expected_failure: false,
    };
    println!(
      "[{}] {} users, {} QA, {}s, {}s left",
      phase.id, phase.users, phase.qa, phase.seconds, remaining
    );
    let outcome = tokio::time::timeout_at(
      deadline,
      closed_loop(
        plan,
        config.clone(),
        &users[..phase.users],
        Duration::from_secs(phase.seconds),
        None,
      ),
    )
    .await;
    let Ok(result) = outcome else {
      report["timeout"] = json!(phase.id);
      write_report(&args.output, &report)?;
      bail!("driver budget exhausted during {}", phase.id);
    };
    let stage = result?;
    if let Some(log) = &config.delivery {
      deliveries.extend(log.take_phase(phase.id));
    }
    for user in &users[..phase.qa] {
      user.conversation.lock().unwrap().take();
    }
    let mut failures = gates(phase, &stage);
    if critical(&stage) {
      failures.push("SERVER_OR_CONTRACT_ERROR".into());
      passed = false;
    }
    if phase.required && !failures.is_empty() {
      passed = false;
    }
    if matches!(phase.id, "P-03" | "P-05")
      && (stage.failed * 10 > stage.admitted || critical(&stage))
    {
      overloaded = true;
    }
    println!(
      "[{}] success={} failed={} drain={:.2}s {:?}",
      phase.id, stage.succeeded, stage.failed, stage.drain_secs, failures
    );
    report["phases"]
      .as_array_mut()
      .unwrap()
      .push(json!({"id":phase.id,"failures":failures,"stage":stage}));
    report["elapsed_secs"] = json!(started.elapsed().as_secs_f64());
    write_report(&args.output, &report)?;
  }
  report["passed"] = json!(passed);
  write_report(&args.output, &report)?;
  if config.delivery.is_some() {
    let file = File::create_new(args.output.with_file_name("study-delivery.json"))?;
    serde_json::to_writer(file, &deliveries)?;
  }
  ensure!(passed, "single-host {:?} gates failed", args.suite);
  Ok(())
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn plan_keeps_recovery_and_both_apis() {
    let exploration = phases(Suite::Exploration);
    assert_eq!(
      exploration
        .iter()
        .filter(|p| p.required)
        .map(|p| p.id)
        .collect::<Vec<_>>(),
      ["P-03", "P-05", "P-06", "P-07"]
    );
    let acceptance = phases(Suite::Acceptance);
    assert_eq!(
      acceptance.iter().map(|p| p.id).collect::<Vec<_>>(),
      ["P-00", "P-01", "P-02", "P-03", "P-04", "P-07"]
    );
    assert_eq!(acceptance.iter().map(|p| p.seconds).sum::<u64>(), 390);
    assert_eq!(
      PHASES
        .iter()
        .filter(|p| p.required)
        .map(|p| p.id)
        .collect::<Vec<_>>(),
      ["P-01", "P-02", "P-04", "P-07"]
    );
    for p in acceptance.into_iter().chain(exploration) {
      let mut counts = BTreeMap::new();
      for i in 0..p.users {
        counts.entry(assignment(p, i).name()).or_insert([0usize; 2])[i % 2] += 1;
      }
      if p.qa > 0 {
        assert_eq!(counts["qa"], [p.qa / 2; 2]);
      }
      if p.users > p.qa {
        for op in ORDINARY.into_iter().chain(SEMANTIC) {
          assert!(counts[op.name()].iter().all(|n| *n > 0));
        }
      }
      if p.id == "P-02" {
        assert_eq!(
          ORDINARY
            .into_iter()
            .chain(SEMANTIC)
            .map(|op| counts[op.name()].iter().sum::<usize>())
            .collect::<Vec<_>>(),
          [20, 25, 10, 10, 10, 10, 5, 5, 5]
        );
      }
    }
  }

  #[test]
  fn qa_gate_ignores_first_content_but_not_drain_or_errors() {
    let metrics = Metrics::default();
    for _ in 0..30 {
      metrics.record("qa", Duration::from_secs(16), &Ok(()));
      metrics.record("qa_first_content", Duration::from_secs(12), &Ok(()));
      metrics.record("qa_generation_accepted", Duration::from_secs(1), &Ok(()));
    }
    let mut stage = Stage {
      metrics: metrics.summarize(),
      ..Stage::default()
    };
    stage.window_successes.insert("qa", 20);
    assert!(gates(PHASES[4], &stage).is_empty());
    stage.window_successes.insert("qa", 19);
    assert_eq!(gates(PHASES[4], &stage), ["QA_RATE"]);
    metrics.record(
      "qa",
      Duration::ZERO,
      &Err::<(), _>("QA_FAILED:MODEL_PROVIDER_RATE_LIMITED".into()),
    );
    stage.metrics = metrics.summarize();
    assert!(gates(PHASES[4], &stage).contains(&"QA_SUCCESS".into()));
    assert!(!critical(&stage));
    for reason in [
      "HTTP_503:UNAVAILABLE",
      "SSE_CLOSED_BEFORE_SNAPSHOT",
      "SSE_SESSION_DELETED",
      "SSE_HEARTBEAT_BEFORE_SNAPSHOT",
      "SSE_SEQUENCE_GAP",
      "SSE_READBACK_CONTENT_MISMATCH",
    ] {
      let bad = Metrics::default();
      bad.record("qa", Duration::ZERO, &Err::<(), _>(reason.into()));
      stage.metrics = bad.summarize();
      assert!(critical(&stage));
    }
  }

  #[test]
  fn reads_require_each_operation_and_both_percentiles() {
    let metrics = Metrics::default();
    let mut stage = Stage::default();
    for op in ORDINARY.into_iter().chain(SEMANTIC) {
      for _ in 0..100 {
        metrics.record(op.name(), Duration::from_millis(500), &Ok(()));
      }
      stage.window_successes.insert(op.name(), 7000);
    }
    stage.metrics = metrics.summarize();
    assert!(gates(PHASES[1], &stage).is_empty());
    stage.metrics.get_mut("history").unwrap().p99_ms = Some(1001.);
    stage.metrics.get_mut("stats").unwrap().p95_ms = Some(1001.);
    stage.metrics.remove("section_network");
    assert_eq!(
      gates(PHASES[1], &stage),
      [
        "LATENCY:history",
        "LATENCY:stats",
        "MISSING:section_network",
        "READ_RPS"
      ]
    );
  }
}
