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
use clap::Parser;
use reqwest::Url;
use serde::{Deserialize, Serialize};
use tokio::task::JoinSet;
use tokio::time::Instant;

use crate::http::{Account, Http, request_id};
use crate::metrics::{Metrics, Summary};
use crate::scenarios::{ORDINARY, Operation, SEMANTIC, User, Workload};

#[derive(Parser)]
#[command(version, about = "Project2 authenticated HTTP and QA SSE load driver")]
struct Args {
  /// Explicit server URLs, separated by commas for round-robin account routing.
  #[arg(long, value_delimiter = ',', required = true)]
  base_url: Vec<Url>,
  #[arg(long)]
  manifest: PathBuf,
  #[arg(long)]
  output: PathBuf,
  /// Temporary same-host SSE receipt timestamps for the isolated model study.
  #[arg(long)]
  capture_delivery: bool,
}

#[derive(Deserialize)]
struct Manifest {
  version: u64,
  accounts: Vec<Account>,
  search_terms: Vec<String>,
}

#[derive(Default, Serialize)]
struct Stage {
  elapsed_secs: f64,
  admission_window_secs: f64,
  drain_secs: f64,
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

fn valid_origin(url: &Url) -> bool {
  matches!(url.scheme(), "http" | "https")
    && url.host_str().is_some()
    && url.username().is_empty()
    && url.password().is_none()
    && url.path() == "/"
    && url.query().is_none()
    && url.fragment().is_none()
}

fn read_manifest(path: &Path) -> Result<Manifest> {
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
    manifest.accounts.len() == 500,
    "expected exactly 500 accounts"
  );
  ensure!(
    !manifest.search_terms.is_empty()
      && manifest
        .search_terms
        .iter()
        .all(|term| !term.trim().is_empty()),
    "manifest requires nonempty search terms"
  );
  let mut ids = HashSet::new();
  ensure!(
    manifest
      .accounts
      .iter()
      .all(|account| account.is_valid() && ids.insert(account.id().to_ascii_lowercase())),
    "selected manifest accounts require distinct UUIDs and nonempty credentials"
  );
  Ok(manifest)
}

async fn prepare(
  clients: &[Http],
  accounts: &[Account],
  config: &Workload,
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
    let course = user.search(config.keyword(index as u64), metrics).await;
    let Ok(course) = course else {
      continue;
    };
    user.course = Some(course);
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
  fn record(&mut self, outcome: Option<(&'static str, Instant)>, deadline: Instant) {
    if let Some((name, finished)) = outcome {
      self.total += 1;
      *self.in_window.entry(name).or_default() += u64::from(finished <= deadline);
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
  assignment: impl Fn(usize) -> Operation,
  config: Arc<Workload>,
  users: &[Arc<User>],
  window: Duration,
) -> Result<Stage> {
  let metrics = Metrics::default();
  let started = Instant::now();
  let deadline = started + window;
  let mut workers = JoinSet::new();
  let user_count = users.len() as u64;
  for (index, user) in users.iter().cloned().enumerate() {
    let operation = assignment(index);
    let config = config.clone();
    let metrics = metrics.clone();
    workers.spawn(async move {
      let mut attempts = 0u64;
      let mut cooldown = Duration::ZERO;
      let mut successes = Successes::default();
      while Instant::now() < deadline {
        let sequence = attempts * user_count + index as u64;
        let result = user.run(operation, sequence, &config, &metrics).await;
        successes.record(
          result
            .as_ref()
            .ok()
            .map(|_| (operation.name(), Instant::now())),
          deadline,
        );
        attempts += 1;
        cooldown = rate_limit_delay(result.err().as_deref(), cooldown);
        if !cooldown.is_zero() {
          tokio::time::sleep_until((Instant::now() + cooldown).min(deadline)).await;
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
  let succeeded = successes.total;
  let elapsed_secs = elapsed.as_secs_f64();
  let admission_window_secs = window.as_secs_f64();
  Ok(Stage {
    elapsed_secs,
    admission_window_secs,
    drain_secs: elapsed.saturating_sub(window).as_secs_f64(),
    admitted,
    dropped: 0,
    completed: admitted,
    succeeded,
    failed: admitted - succeeded,
    achieved_rps: admitted as f64 / admission_window_secs,
    completed_rps: admitted as f64 / elapsed_secs,
    window_successes: successes.in_window,
    metrics: metrics.summarize(),
  })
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
  ensure!(
    args.base_url.len() == 2 && args.base_url.iter().all(valid_origin),
    "expected two HTTP origins"
  );
  let manifest_path = args
    .manifest
    .canonicalize()
    .context("locate load-test manifest")?;
  ensure!(
    args.output.canonicalize().ok().as_ref() != Some(&manifest_path),
    "the report must not replace the private manifest"
  );
  let manifest = read_manifest(&manifest_path)?;
  let config = Arc::new(Workload {
    delivery: args.capture_delivery.then(Default::default),
    qa_turns: 8,
    keywords: manifest.search_terms,
    qa_timeout: Duration::from_secs(60),
    http_timeout: Duration::from_secs(15),
  });
  let clients = args
    .base_url
    .iter()
    .map(|url| Http::new(url.clone(), config.http_timeout))
    .collect::<Result<Vec<_>>>()?;
  let preparation = Metrics::default();
  let users = prepare(&clients, &manifest.accounts, &config, &preparation).await;
  acceptance::run(&args, config, &users, preparation).await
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
  fn completed_during_drain_is_a_success_but_not_window_throughput() {
    let end = Instant::now();
    let mut counts = Successes::default();
    counts.record(Some(("qa", end)), end);
    counts.record(None, end);
    let mut worker = Successes::default();
    worker.record(Some(("qa", end + Duration::from_nanos(1))), end);
    worker.record(Some(("search", end)), end);
    counts.merge(worker);
    assert_eq!(counts.total, 3);
    assert_eq!(counts.in_window, BTreeMap::from([("qa", 1), ("search", 1)]));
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
