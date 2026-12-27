mod acceptance;
mod delivery;
mod http;
mod metrics;
mod scenarios;
mod semantic;
mod sse;

use std::collections::{BTreeMap, HashSet};
use std::fs::{self, File, OpenOptions};
use std::io::Write;
#[cfg(unix)]
use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use anyhow::{Context, Result, bail, ensure};
use clap::{Parser, ValueEnum};
use reqwest::Url;
use serde::{Deserialize, Serialize};
use tokio::task::JoinSet;
use tokio::time::Instant;

use crate::http::{Account, Http, code, request_id};
use crate::metrics::{Metrics, Summary};
use crate::scenarios::{ORDINARY, Operation, SEMANTIC, User, Workload};

#[derive(Debug, Clone, Copy, Serialize, ValueEnum)]
#[serde(rename_all = "kebab-case")]
enum Suite {
  Acceptance,
  Exploration,
  Smoke,
  Steady,
  Capacity,
  Mixed,
  Race,
  Resilience,
  Sse,
}

#[derive(Parser)]
#[command(version, about = "Project2 authenticated HTTP and QA SSE load driver")]
struct Args {
  /// Explicit server URLs, separated by commas for round-robin account routing.
  #[arg(long, value_delimiter = ',', required = true)]
  base_url: Vec<Url>,
  /// Override the Origin header for a single server behind a trusted proxy.
  #[arg(long)]
  origin: Option<String>,
  #[arg(long)]
  manifest: PathBuf,
  #[arg(long)]
  output: PathBuf,
  #[arg(long)]
  suite: Suite,
  /// Temporary same-host SSE receipt timestamps for the isolated model study.
  #[arg(long)]
  capture_delivery: bool,
  #[arg(long, default_value_t = 1, value_parser = clap::value_parser!(u32).range(1..))]
  users: u32,
  /// First account in this stage, zero-based.
  #[arg(long, default_value_t = 0)]
  account_offset: usize,
  /// Select the operation for steady and fixed-arrival capacity.
  #[arg(long, value_enum, default_value = "ordinary")]
  operation: Operation,
  /// Admission window, or idle hold per connection for SSE. Defaults to 10s or 20s for SSE.
  #[arg(long, value_parser = clap::value_parser!(u64).range(1..))]
  duration_secs: Option<u64>,
  #[arg(long, default_value_t = 8, value_parser=clap::value_parser!(u32).range(1..=100))]
  qa_turns: u32,
  /// Limit iterations per user in closed-loop runs.
  #[arg(long, value_parser = clap::value_parser!(u32).range(1..))]
  iterations: Option<u32>,
  #[arg(long, default_value_t = 0)]
  warmup_secs: u64,
  /// Fixed arrivals per second for capacity runs.
  #[arg(long, default_value_t = 10.0)]
  target_rps: f64,
  /// Maximum HTTP request or SSE handshake time in seconds.
  #[arg(long, default_value_t = 15, value_parser = clap::value_parser!(u64).range(1..))]
  timeout_secs: u64,
  /// Maximum time from submission to terminal SSE output.
  #[arg(long, default_value_t = 60, value_parser = clap::value_parser!(u64).range(1..))]
  qa_timeout_secs: u64,
  #[arg(long, default_value_t = 1, value_parser = clap::value_parser!(u64).range(1..))]
  min_samples: u64,
  /// Require this many successful samples for every operation in the selected workload.
  #[arg(long, value_parser = clap::value_parser!(u64).range(1..))]
  min_samples_per_operation: Option<u64>,
  /// Optional p95 gate applied separately to each ordinary operation in the workload.
  #[arg(long)]
  ordinary_p95_ms: Option<f64>,
  /// Minimum heartbeat comments per idle SSE connection.
  #[arg(long, default_value_t = 1)]
  sse_min_heartbeats: u64,
  /// Maximum failed or dropped fraction in the measured stage.
  #[arg(long, default_value_t = 0.0)]
  max_error_rate: f64,
  /// Optional p95 gate on visible QA content deltas in the measured stage.
  #[arg(long)]
  qa_first_content_p95_ms: Option<f64>,
  /// If set, resilience expects this terminal code from the configured test provider.
  #[arg(long)]
  expected_qa_failure_code: Option<String>,
}

#[derive(Deserialize)]
struct Manifest {
  version: u64,
  accounts: Vec<Account>,
  #[serde(default)]
  search_terms: Vec<String>,
}

#[derive(Default, Serialize)]
struct Stage {
  elapsed_secs: f64,
  admission_window_secs: f64,
  drain_secs: f64,
  offered_rps: f64,
  admitted: u64,
  dropped: u64,
  completed: u64,
  succeeded: u64,
  failed: u64,
  achieved_rps: f64,
  completed_rps: f64,
  #[serde(skip_serializing_if = "BTreeMap::is_empty")]
  window_successes: BTreeMap<&'static str, u64>,
  metrics: BTreeMap<&'static str, Summary>,
}

#[derive(Serialize)]
struct Report {
  version: u64,
  suite: Suite,
  operation: Operation,
  operations: Vec<Operation>,
  api_nodes: usize,
  qa_turns: u32,
  requested_users: u32,
  ready_users: u64,
  target_rps: Option<f64>,
  min_samples: u64,
  min_samples_per_operation: Option<u64>,
  ordinary_p95_ms: Option<f64>,
  sse_min_heartbeats: Option<u64>,
  max_error_rate: f64,
  qa_first_content_p95_ms: Option<f64>,
  error_rate: f64,
  passed: bool,
  failures: Vec<String>,
  preparation: BTreeMap<&'static str, Summary>,
  warmup: Option<Stage>,
  measured: Stage,
}

#[derive(Clone, Copy)]
struct Plan {
  suite: Suite,
  operation: Operation,
  expected_failure: bool,
}

impl Plan {
  fn needs_course(self) -> bool {
    match self.suite {
      Suite::Acceptance | Suite::Exploration | Suite::Smoke | Suite::Mixed => true,
      Suite::Steady | Suite::Capacity => self.operation.needs_course(),
      _ => false,
    }
  }

  fn operation(self, sequence: u64) -> Operation {
    match self.suite {
      Suite::Acceptance | Suite::Exploration => self.operation,
      Suite::Smoke => Operation::Qa,
      Suite::Sse => Operation::SseIdle,
      Suite::Steady | Suite::Capacity if matches!(self.operation, Operation::Ordinary) => {
        ORDINARY[(sequence % ORDINARY.len() as u64) as usize]
      }
      Suite::Steady | Suite::Capacity => self.operation,
      Suite::Mixed if sequence.is_multiple_of(2) => Operation::Qa,
      Suite::Mixed => ORDINARY[((sequence / 2) % ORDINARY.len() as u64) as usize],
      Suite::Race => Operation::QaRace,
      Suite::Resilience if self.expected_failure => Operation::QaFailure,
      Suite::Resilience => Operation::QaReconnect,
    }
  }

  fn measured_operations(self) -> Vec<Operation> {
    if matches!(self.suite, Suite::Smoke | Suite::Mixed) {
      let mut ops: Vec<_> = std::iter::once(Operation::Qa).chain(ORDINARY).collect();
      if matches!(self.suite, Suite::Smoke) {
        ops.extend(SEMANTIC);
      }
      return ops;
    }
    if matches!(self.suite, Suite::Steady | Suite::Capacity)
      && matches!(self.operation, Operation::Ordinary)
    {
      return ORDINARY.to_vec();
    }
    vec![self.operation(0)]
  }

  async fn run(
    self,
    user: &User,
    sequence: u64,
    config: &Workload,
    metrics: &Metrics,
  ) -> metrics::Outcome<&'static str> {
    let operation = self.operation(sequence);
    user.run(operation, sequence, config, metrics).await?;
    if matches!(self.suite, Suite::Smoke) {
      let mut result = Ok(());
      for operation in ORDINARY.into_iter().chain(SEMANTIC) {
        result = result.and(user.run(operation, sequence, config, metrics).await);
      }
      return result.map(|()| "smoke");
    }
    Ok(operation.name())
  }
}

impl Args {
  fn measured_seconds(&self) -> u64 {
    self
      .duration_secs
      .unwrap_or(if matches!(self.suite, Suite::Sse) {
        20
      } else {
        10
      })
  }
}

fn valid_origin(url: &Url) -> bool {
  matches!(url.scheme(), "http" | "https")
    && url.host_str().is_some()
    && url.username().is_empty()
    && url.password().is_none()
    && url.path() == "/"
    && url.query().is_none()
    && url.fragment().is_none()
}

fn validate(args: &Args, plan: Plan) -> Result<()> {
  ensure!(
    args.base_url.iter().all(valid_origin),
    "base URLs must be HTTP origins"
  );
  if let Some(origin) = &args.origin {
    ensure!(
      args.base_url.len() == 1,
      "specify --origin only with one base URL"
    );
    ensure!(
      Url::parse(origin)
        .ok()
        .filter(valid_origin)
        .is_some_and(|url| url.origin().ascii_serialization() == *origin),
      "--origin must be in scheme://authority format"
    );
  }
  ensure!(
    args.measured_seconds() <= 86_400 && args.warmup_secs <= 86_400,
    "stage duration must be at most 86400 seconds"
  );
  ensure!(
    args.timeout_secs <= 86_400 && args.qa_timeout_secs <= 86_400,
    "timeouts must be at most 86400 seconds"
  );
  ensure!(
    (0.0..=1.0).contains(&args.max_error_rate),
    "max error rate must be in [0,1]"
  );
  if let Some(p95) = args.qa_first_content_p95_ms {
    ensure!(
      p95.is_finite() && p95 > 0.0,
      "QA p95 must be finite and positive"
    );
  }
  if let Some(p95) = args.ordinary_p95_ms {
    ensure!(
      p95.is_finite()
        && p95 > 0.0
        && plan
          .measured_operations()
          .iter()
          .any(|operation| operation.is_read_or_browse()),
      "ordinary p95 requires a positive threshold and an ordinary operation"
    );
  }
  if let Some(expected) = &args.expected_qa_failure_code {
    ensure!(
      code(Some(expected)) == expected && matches!(plan.suite, Suite::Resilience),
      "expected QA failure code applies to resilience and must be an API error code"
    );
  }
  if matches!(plan.suite, Suite::Capacity) {
    ensure!(
      args.iterations.is_none(),
      "iterations apply only to closed-loop suites"
    );
    ensure!(
      (0.001..=100_000.0).contains(&args.target_rps),
      "target RPS must be in [0.001,100000]"
    );
  }
  Ok(())
}

fn read_manifest(path: &Path, required: usize, needs_course: bool) -> Result<Manifest> {
  let file = File::open(path).context("open load-test manifest")?;
  let metadata = file.metadata().context("inspect load-test manifest")?;
  ensure!(metadata.is_file(), "manifest must be a regular file");
  #[cfg(unix)]
  ensure!(
    metadata.permissions().mode() & 0o777 == 0o600,
    "manifest permissions must be 0600"
  );
  let manifest: Manifest = serde_json::from_reader(file)
    .map_err(|_| anyhow::anyhow!("invalid load-test manifest JSON"))?;
  ensure!(manifest.version == 1, "unsupported manifest version");
  ensure!(
    manifest.accounts.len() >= required,
    "manifest has fewer accounts than requested users"
  );
  if needs_course {
    ensure!(
      !manifest.search_terms.is_empty()
        && manifest
          .search_terms
          .iter()
          .all(|term| !term.trim().is_empty()),
      "manifest requires nonempty search terms"
    );
  }
  let mut ids = HashSet::new();
  ensure!(
    manifest
      .accounts
      .iter()
      .take(required)
      .all(|account| account.is_valid() && ids.insert(account.id().to_ascii_lowercase())),
    "selected manifest accounts require distinct UUIDs and nonempty credentials"
  );
  Ok(manifest)
}

async fn prepare(
  clients: &[Http],
  accounts: &[Account],
  config: &Workload,
  needs_course: bool,
  metrics: &Metrics,
) -> Vec<Arc<User>> {
  // Keep auth and fixture discovery outside measured duration.
  let mut users = Vec::with_capacity(accounts.len());
  for (index, account) in accounts.iter().enumerate() {
    let client = &clients[index % clients.len()];
    let Ok(session) = client.login(account, metrics).await else {
      continue;
    };
    let mut user = User {
      session,
      course: None,
      conversation: Default::default(),
    };
    if needs_course {
      let course = user.search(config.keyword(index as u64), metrics).await;
      let Ok(course) = course else {
        continue;
      };
      user.course = Some(course);
    }
    users.push(Arc::new(user));
  }
  users
}

fn rate_limit_delay(error: Option<&str>, previous: Duration) -> Duration {
  let minimum = match error {
    Some("QA_FAILED:MODEL_PROVIDER_RATE_LIMITED") => 5,
    Some(code) if code.starts_with("HTTP_429:") => 1,
    _ => return Duration::ZERO,
  };
  (previous * 2).clamp(Duration::from_secs(minimum), Duration::from_secs(16))
}

#[derive(Default)]
struct Successes {
  total: u64,
  in_window: BTreeMap<&'static str, u64>,
}

impl Successes {
  fn record(&mut self, outcome: Option<(&'static str, Instant)>, deadline: Option<Instant>) {
    if let Some((name, finished)) = outcome {
      self.total += 1;
      if let Some(limit) = deadline {
        *self.in_window.entry(name).or_default() += u64::from(finished <= limit);
      }
    }
  }

  fn merge(&mut self, other: Self) {
    self.total += other.total;
    for (name, count) in other.in_window {
      *self.in_window.entry(name).or_default() += count;
    }
  }
}

async fn closed_loop(
  assignment: impl Fn(usize) -> Plan,
  config: Arc<Workload>,
  users: &[Arc<User>],
  window: Duration,
  iterations: Option<u32>,
) -> Result<Stage> {
  let metrics = Metrics::default();
  let started = Instant::now();
  let deadline = started + window;
  let mut workers = JoinSet::new();
  let user_count = users.len() as u64;
  for (index, user) in users.iter().cloned().enumerate() {
    let plan = assignment(index);
    let config = config.clone();
    let metrics = metrics.clone();
    workers.spawn(async move {
      let mut attempts = 0u64;
      let mut cooldown = Duration::ZERO;
      let mut successes = Successes::default();
      while if let Some(limit) = iterations {
        attempts < u64::from(limit)
      } else {
        Instant::now() < deadline
      } {
        let sequence = attempts * user_count + index as u64;
        let result = plan.run(&user, sequence, &config, &metrics).await;
        successes.record(
          result.as_ref().ok().map(|name| (*name, Instant::now())),
          iterations.is_none().then_some(deadline),
        );
        attempts += 1;
        cooldown = rate_limit_delay(result.err().as_deref(), cooldown);
        if !cooldown.is_zero() && iterations.is_none_or(|limit| attempts < u64::from(limit)) {
          let resume = Instant::now() + cooldown;
          tokio::time::sleep_until(if iterations.is_some() {
            resume
          } else {
            resume.min(deadline)
          })
          .await;
        }
        tokio::task::yield_now().await;
      }
      (attempts, successes)
    });
  }
  let mut admitted = 0;
  let mut successes = Successes::default();
  while let Some(result) = workers.join_next().await {
    let (attempts, worker) = result.context("closed-loop worker failed")?;
    admitted += attempts;
    successes.merge(worker);
  }
  let elapsed = started.elapsed();
  let admission = if iterations.is_some() {
    elapsed
  } else {
    window
  };
  Ok(stage(elapsed, admission, admitted, 0, successes, &metrics))
}

fn arrival_offset(sequence: u64, rate: f64) -> Duration {
  Duration::from_secs_f64(sequence as f64 / rate)
}

async fn fixed_arrival(
  plan: Plan,
  config: Arc<Workload>,
  users: &[Arc<User>],
  window: Duration,
  rate: f64,
) -> Result<Stage> {
  let metrics = Metrics::default();
  let mut tasks = JoinSet::new();
  let mut available = users
    .iter()
    .cloned()
    .collect::<std::collections::VecDeque<_>>();
  let mut scheduled = 0;
  let mut dropped = 0;
  let mut successes = Successes::default();
  let started = Instant::now();
  let deadline = started + window;
  let offered = (window.as_secs_f64() * rate).ceil() as u64;
  while scheduled < offered {
    let now = Instant::now();
    if now >= deadline {
      // Count all remaining arrivals without enqueueing work after the admission deadline.
      dropped += offered - scheduled;
      scheduled = offered;
      break;
    }
    let next = started + arrival_offset(scheduled, rate);
    if !tasks.is_empty() && now < next {
      tokio::select! {
          biased;
          done = tasks.join_next() => {
              let (user, outcome) = done.expect("active worker").context("capacity worker failed")?;
              successes.record(outcome, Some(deadline));
              available.push_back(user);
              continue;
          }
          () = tokio::time::sleep_until(next) => {},
      }
    } else {
      tokio::time::sleep_until(next).await;
    }
    while let Some(done) = tasks.try_join_next() {
      let (user, outcome) = done.context("capacity worker failed")?;
      successes.record(outcome, Some(deadline));
      available.push_back(user);
    }
    if Instant::now() >= deadline {
      continue;
    }
    let sequence = scheduled;
    scheduled += 1;
    if Instant::now() >= started + arrival_offset(scheduled, rate) {
      // A scheduler delay must not create a burst of backlogged arrivals.
      dropped += 1;
      continue;
    }
    let Some(user) = available.pop_front() else {
      dropped += 1;
      continue;
    };
    let config = config.clone();
    let metrics = metrics.clone();
    tasks.spawn(async move {
      // Count at scenario completion, even if the scheduler collects the task after drain.
      let outcome = plan
        .run(&user, sequence, &config, &metrics)
        .await
        .ok()
        .map(|name| (name, Instant::now()));
      (user, outcome)
    });
  }
  while let Some(done) = tasks.join_next().await {
    let (_, outcome) = done.context("capacity worker failed")?;
    successes.record(outcome, Some(deadline));
  }
  tokio::time::sleep_until(deadline).await;
  Ok(stage(
    started.elapsed(),
    window,
    scheduled - dropped,
    dropped,
    successes,
    &metrics,
  ))
}

fn stage(
  elapsed: Duration,
  admission: Duration,
  admitted: u64,
  dropped: u64,
  successes: Successes,
  metrics: &Metrics,
) -> Stage {
  let succeeded = successes.total;
  let elapsed_secs = elapsed.as_secs_f64();
  let admission_window_secs = admission.as_secs_f64();
  Stage {
    elapsed_secs,
    admission_window_secs,
    drain_secs: elapsed.saturating_sub(admission).as_secs_f64(),
    offered_rps: (admitted + dropped) as f64 / admission_window_secs,
    admitted,
    dropped,
    completed: admitted,
    succeeded,
    failed: admitted - succeeded,
    achieved_rps: admitted as f64 / admission_window_secs,
    completed_rps: admitted as f64 / elapsed_secs,
    window_successes: successes.in_window,
    metrics: metrics.summarize(),
  }
}

async fn run_stage(
  plan: Plan,
  args: &Args,
  config: Arc<Workload>,
  users: &[Arc<User>],
  warmup: bool,
) -> Result<Stage> {
  let seconds = if warmup {
    args.warmup_secs
  } else {
    args.measured_seconds()
  };
  let window = Duration::from_secs(seconds);
  if matches!(plan.suite, Suite::Capacity) {
    return fixed_arrival(plan, config, users, window, args.target_rps).await;
  }
  if matches!(plan.suite, Suite::Sse) {
    let mut config = (*config).clone();
    config.idle_duration = window;
    if warmup {
      config.min_heartbeats = 0;
    }
    let iterations = if warmup {
      1
    } else {
      args.iterations.unwrap_or(1)
    };
    return closed_loop(|_| plan, Arc::new(config), users, window, Some(iterations)).await;
  }
  let iterations = if warmup {
    None
  } else {
    args.iterations.or_else(|| {
      matches!(
        plan.suite,
        Suite::Smoke | Suite::Race | Suite::Resilience | Suite::Sse
      )
      .then_some(1)
    })
  };
  closed_loop(|_| plan, config, users, window, iterations).await
}

fn write_report(path: &Path, report: &impl Serialize) -> Result<()> {
  let nonce = request_id().map_err(|error| anyhow::anyhow!(error))?;
  let pending = path.with_extension(format!("{nonce}.tmp"));
  let write = || -> Result<()> {
    let mut options = OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    options.mode(0o600);
    let mut output = options
      .open(&pending)
      .context("create report staging file")?;
    serde_json::to_writer_pretty(&mut output, report)?;
    output.write_all(b"\n")?;
    output.sync_all()?;
    fs::rename(&pending, path).context("publish report")?;
    Ok(())
  };
  let result = write();
  if result.is_err() {
    let _ = fs::remove_file(&pending);
  }
  result
}

#[tokio::main]
async fn main() -> Result<()> {
  let args = Args::parse();
  let plan = Plan {
    suite: args.suite,
    operation: args.operation,
    expected_failure: args.expected_qa_failure_code.is_some(),
  };
  validate(&args, plan)?;
  let count = args.users as usize;
  let manifest_path = args
    .manifest
    .canonicalize()
    .context("locate load-test manifest")?;
  ensure!(
    args.output.canonicalize().ok().as_ref() != Some(&manifest_path),
    "the report must not replace the private manifest"
  );
  let end = args
    .account_offset
    .checked_add(count)
    .context("invalid account range")?;
  let manifest = read_manifest(&manifest_path, end, plan.needs_course())?;
  ensure!(
    !args.capture_delivery || matches!(args.suite, Suite::Acceptance | Suite::Exploration),
    "--capture-delivery requires a single-host suite"
  );
  let config = Arc::new(Workload {
    delivery: args.capture_delivery.then(Default::default),
    qa_turns: if !matches!(args.operation, Operation::PracticeQa)
      && matches!(
        args.suite,
        Suite::Mixed | Suite::Steady | Suite::Acceptance | Suite::Exploration
      ) {
      args.qa_turns
    } else {
      1
    },
    keywords: manifest.search_terms,
    qa_timeout: Duration::from_secs(args.qa_timeout_secs),
    http_timeout: Duration::from_secs(args.timeout_secs),
    idle_duration: Duration::from_secs(args.measured_seconds()),
    min_heartbeats: args.sse_min_heartbeats,
    expected_qa_failure_code: args.expected_qa_failure_code.clone(),
  });
  let clients = args
    .base_url
    .iter()
    .map(|url| Http::new(url.clone(), args.origin.as_deref(), config.http_timeout))
    .collect::<Result<Vec<_>>>()?;
  let preparation = Metrics::default();
  let users = prepare(
    &clients,
    &manifest.accounts[args.account_offset..end],
    &config,
    plan.needs_course(),
    &preparation,
  )
  .await;
  if matches!(args.suite, Suite::Acceptance | Suite::Exploration) {
    return acceptance::run(&args, config, &users, preparation).await;
  }
  let mut warmup = None;
  let mut measured = Stage::default();
  let mut failures = Vec::new();
  if users.len() != count {
    failures.push("PREPARATION_FAILED".into());
  } else {
    if args.warmup_secs > 0 {
      warmup = Some(run_stage(plan, &args, config.clone(), &users, true).await?);
    }
    measured = run_stage(plan, &args, config.clone(), &users, false).await?;
  }
  let attempts = measured.admitted + measured.dropped;
  let error_rate = if attempts == 0 {
    0.0
  } else {
    (measured.failed + measured.dropped) as f64 / attempts as f64
  };
  if error_rate > args.max_error_rate {
    failures.push("ERROR_RATE".into());
  }
  if measured.succeeded < args.min_samples {
    failures.push("MIN_SAMPLES".into());
  }
  for operation in plan.measured_operations() {
    let metric = measured.metrics.get(operation.name());
    if let Some(minimum) = args.min_samples_per_operation
      && metric.is_none_or(|summary| summary.succeeded < minimum)
    {
      failures.push(format!("MIN_SAMPLES:{}", operation.name()));
    }
    if let Some(threshold) = args.ordinary_p95_ms
      && operation.is_read_or_browse()
      && metric
        .and_then(|summary| summary.p95_ms)
        .is_none_or(|p95| p95 > threshold)
    {
      failures.push(format!("ORDINARY_P95:{}", operation.name()));
    }
  }
  if let Some(threshold) = args.qa_first_content_p95_ms {
    let p95 = measured
      .metrics
      .get("qa_first_content")
      .and_then(|summary| summary.p95_ms);
    if p95.is_none_or(|value| value > threshold) {
      failures.push("QA_FIRST_CONTENT_P95".into());
    }
  }
  let report = Report {
    version: 1,
    suite: args.suite,
    operation: args.operation,
    operations: plan.measured_operations(),
    api_nodes: clients.len(),
    qa_turns: config.qa_turns,
    requested_users: args.users,
    ready_users: users.len() as u64,
    target_rps: matches!(plan.suite, Suite::Capacity).then_some(args.target_rps),
    min_samples: args.min_samples,
    min_samples_per_operation: args.min_samples_per_operation,
    ordinary_p95_ms: args.ordinary_p95_ms,
    sse_min_heartbeats: matches!(plan.suite, Suite::Sse).then_some(args.sse_min_heartbeats),
    max_error_rate: args.max_error_rate,
    qa_first_content_p95_ms: args.qa_first_content_p95_ms,
    error_rate,
    passed: failures.is_empty(),
    failures,
    preparation: preparation.summarize(),
    warmup,
    measured,
  };
  write_report(&args.output, &report)?;
  if !report.passed {
    bail!("load-test gates failed: {}", report.failures.join(", "));
  }
  Ok(())
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn closed_loop_backs_off_on_429_and_resets_after_success() {
    let mut delay = Duration::ZERO;
    for seconds in [1, 2, 4, 8, 16, 16] {
      delay = rate_limit_delay(Some("HTTP_429:MODEL_BUDGET_CONCURRENCY_LIMITED"), delay);
      assert_eq!(delay, Duration::from_secs(seconds));
    }
    assert_eq!(rate_limit_delay(None, delay), Duration::ZERO);
    assert_eq!(
      rate_limit_delay(Some("HTTP_409:CONFLICT"), delay),
      Duration::ZERO
    );
  }

  #[test]
  fn model_throttling_also_slows_new_sessions() {
    let error = Some("QA_FAILED:MODEL_PROVIDER_RATE_LIMITED");
    let first = rate_limit_delay(error, Duration::ZERO);
    assert_eq!(first, Duration::from_secs(5));
    assert_eq!(rate_limit_delay(error, first), Duration::from_secs(10));
    assert_eq!(
      rate_limit_delay(Some("QA_FAILED:OTHER"), first),
      Duration::ZERO
    );
  }

  #[test]
  fn fixed_arrivals_follow_offsets_without_interarrival_drift() {
    assert_eq!(arrival_offset(0, 2.5), Duration::ZERO);
    assert_eq!(arrival_offset(1, 2.5), Duration::from_millis(400));
    assert_eq!(arrival_offset(31, 2.5), Duration::from_millis(12400));
  }

  #[test]
  fn smoke_measures_each_semantic_read_without_changing_the_mixed_workload() {
    let plan = Plan {
      suite: Suite::Smoke,
      operation: Operation::Ordinary,
      expected_failure: false,
    };
    let mixed = Plan {
      suite: Suite::Mixed,
      ..plan
    };
    for op in SEMANTIC {
      assert!(op.is_read_or_browse());
      assert_eq!(
        plan
          .measured_operations()
          .iter()
          .filter(|s| s.name() == op.name())
          .count(),
        1
      );
      assert!(
        !mixed
          .measured_operations()
          .iter()
          .any(|s| s.name() == op.name())
      );
    }
  }

  #[test]
  fn completed_during_drain_is_a_success_but_not_window_throughput() {
    let end = Instant::now();
    let mut counts = Successes::default();
    counts.record(Some(("qa", end)), Some(end));
    counts.record(None, Some(end));
    let mut worker = Successes::default();
    worker.record(Some(("qa", end + Duration::from_nanos(1))), Some(end));
    worker.record(Some(("search", end)), Some(end));
    counts.merge(worker);
    assert_eq!(counts.total, 3);
    assert_eq!(counts.in_window, BTreeMap::from([("qa", 1), ("search", 1)]));
  }

  #[test]
  fn timed_suites_count_the_actual_ordinary_operation() {
    for suite in [Suite::Steady, Suite::Capacity] {
      let plan = Plan {
        suite,
        operation: Operation::Ordinary,
        expected_failure: false,
      };
      assert_eq!(plan.measured_operations().len(), ORDINARY.len());
      for (i, op) in ORDINARY.iter().cycle().take(10).enumerate() {
        assert_eq!(plan.operation(i as u64).name(), op.name());
      }
    }
  }

  #[test]
  fn mixed_alternates_qa_with_every_ordinary_operation() {
    let plan = Plan {
      suite: Suite::Mixed,
      operation: Operation::Ordinary,
      expected_failure: false,
    };
    for (index, ordinary) in ORDINARY.iter().enumerate() {
      assert!(matches!(plan.operation(2 * index as u64), Operation::Qa));
      assert_eq!(plan.operation(2 * index as u64 + 1).name(), ordinary.name());
    }
  }

  #[test]
  fn origins_must_exclude_credentials_and_paths() {
    for valid in [
      "https://example.net",
      "http://127.0.0.1:38080",
      "http://[::1]:38080",
    ] {
      assert!(valid_origin(&Url::parse(valid).unwrap()));
    }
    for invalid in [
      "https://u:p@example.net",
      "https://example.net/anything",
      "http://example.net?x",
      "file:///",
    ] {
      assert!(!valid_origin(&Url::parse(invalid).unwrap()));
    }
  }
}
