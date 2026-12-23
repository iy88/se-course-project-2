//! Run from loadtest/ via ./cli. No credentials pass through this process.
mod runtime;
use anyhow::{Context, Result, bail, ensure};
use clap::{Args, Parser, Subcommand, ValueEnum};
use runtime::{Cluster, interrupt_point, java, launch_driver, wait};
use serde_json::json;
use std::{
  fs::{self, DirBuilder, File},
  os::unix::fs::{DirBuilderExt, PermissionsExt},
  path::{Path, PathBuf},
  time::Instant,
};

#[derive(Parser)]
#[command(about = "Project2 isolated load test controller. Run ./cli build first.")]
struct Cli {
  /// Existing backend configuration. Used by the provisioning bridge and explicit record only.
  #[arg(long, global = true, default_value = "../backend/.env.dev")]
  dev: PathBuf,
  #[arg(long, global = true, default_value = ".env.admin")]
  admin: PathBuf,
  #[command(subcommand)]
  task: Task,
}
#[derive(Subcommand)]
enum Task {
  /// Read-only checks on the target services.
  Preflight,
  /// Bounded live model calls using synthetic inputs. Writes a NEW capture for review.
  Record,
  /// Provision, seed, measure and destroy one isolated environment.
  Run(Box<Options>),
  /// Resume interrupted teardown for a specific run.
  Cleanup { id: String },
  /// Find stale runs. Pass --apply to clean unlocked, journalled runs.
  Gc {
    #[arg(long)]
    apply: bool,
  },
}
#[derive(Args, Clone)]
struct Options {
  #[arg(long, default_value="smoke",value_parser=["smoke","steady","mixed","capacity","race","sse","resilience","materials","verify"])]
  suite: String,
  #[arg(long, default_value_t=10, value_parser=clap::value_parser!(u32).range(1..=10000))]
  users: u32,
  #[arg(long,default_value_t=1,value_parser=clap::value_parser!(u16).range(1..=16))]
  apis: u16,
  #[arg(long,default_value_t=1,value_parser=clap::value_parser!(u16).range(1..=16))]
  workers: u16,
  #[arg(long,default_value_t=240,value_parser=clap::value_parser!(u32).range(1..=3600))]
  ready_secs: u32,
  /// 1.0 preserves recorded relative timings.
  #[arg(long, default_value = "1.0")]
  replay_speed: f64,
  #[arg(long, value_enum, default_value = "none")]
  fault: Fault,
  #[arg(long,default_value_t=1,value_parser=clap::value_parser!(u32).range(1..))]
  fault_every: u32,
  /// Begin measuring while seed publications are in progress.
  #[arg(long)]
  overlap: bool,
  #[arg(long)]
  duration_secs: Option<u32>,
  #[arg(long)]
  warmup_secs: Option<u32>,
  #[arg(long)]
  min_samples: Option<u32>,
  #[arg(long)]
  target_rps: Option<f64>,
  #[arg(long,value_parser=["ordinary","search","browse","history","notifications","stats","qa","qa-race","qa-reconnect"])]
  operation: Option<String>,
  #[arg(long)]
  qa_timeout_secs: Option<u32>,
  #[arg(long)]
  min_samples_per_operation: Option<u32>,
  #[arg(long)]
  sse_min_heartbeats: Option<u32>,
  #[arg(long)]
  ordinary_p95_ms: Option<f64>,
  #[arg(long)]
  qa_first_content_p95_ms: Option<f64>,
  #[arg(long)]
  max_error_rate: Option<f64>,
  #[arg(long)]
  expected_qa_failure_code: Option<String>,
  #[arg(long)]
  timeout_secs: Option<u32>,
  #[arg(long)]
  iterations: Option<u32>,
}
#[derive(ValueEnum, Clone, Copy, PartialEq)]
enum Fault {
  None,
  RateLimit,
  GenerationTimeout,
  MidStream,
  EmbeddingUnavailable,
  RerankUnavailable,
}
impl Fault {
  fn label(self) -> String {
    self.to_possible_value().unwrap().get_name().into()
  }
}

struct Inputs {
  dev: PathBuf,
  admin: PathBuf,
  root: PathBuf,
}
impl Options {
  fn validate_overlap(&self) -> Result<()> {
    let needs_course = match self.suite.as_str() {
      "steady" | "capacity" => matches!(
        self.operation.as_deref().unwrap_or("ordinary"),
        "ordinary" | "search" | "browse" | "stats"
      ),
      "race" | "resilience" | "sse" => false,
      _ => true,
    };
    ensure!(
      !self.overlap || !needs_course,
      "--overlap requires a workload independent of published course fixtures"
    );
    Ok(())
  }
}

impl Inputs {
  fn action(&self, task: &str, dir: &Path) -> Result<()> {
    let mut cmd = java("loadtest.env.Environment");
    cmd.arg(task).arg(&self.dev).arg(&self.admin).arg(dir);
    wait(&mut cmd, task, false)
  }
  fn cleanup(&self, dir: &Path) -> Result<()> {
    let id = dir.file_name().unwrap().to_string_lossy();
    validate_id(&id)?;
    ensure!(
      dir.parent() == Some(&self.root) && dir.canonicalize()? == dir,
      "refusing unexpected run path"
    );
    if dir.join("cleanup.ok").exists() {
      return Ok(());
    }
    ensure!(
      dir.join("ownership.properties").is_file(),
      "no ownership journal; no remote changes attempted by cleanup"
    );
    self.action("cleanup", dir)?;
    for name in ["accounts.json", ".env.loadtest"] {
      let path = dir.join(name);
      if path.try_exists()? {
        fs::remove_file(path)?;
      }
    }
    let demo = dir.join("demo");
    if demo.try_exists()? {
      ensure!(demo.canonicalize()? == demo, "unexpected demo directory");
      for item in fs::read_dir(&demo)? {
        let path = item?.path();
        if path
          .file_name()
          .unwrap()
          .to_string_lossy()
          .starts_with("demo-accounts-")
          && path.extension().is_some_and(|ext| ext == "json")
        {
          fs::remove_file(path)?;
        }
      }
      fs::remove_dir(demo)?;
    }
    fs::write(dir.join("cleanup.ok"), b"verified\n")?;
    println!("Cleaned {id}");
    Ok(())
  }
  fn run(&self, opts: &Options) -> Result<()> {
    ensure!(
      (0.0..=100.0).contains(&opts.replay_speed),
      "invalid replay speed"
    );
    ensure!(
      Path::new("resources/replay/profile.json").is_file(),
      "missing replay profile"
    );
    ensure!(
      Path::new("driver/target/release/p2-driver").is_file(),
      "build driver first"
    );
    ensure!(
      opts
        .target_rps
        .is_none_or(|v| (0.001..=100_000.).contains(&v))
        && opts.max_error_rate.is_none_or(|v| (0.0..=1.0).contains(&v))
        && [opts.timeout_secs, opts.qa_timeout_secs, opts.duration_secs]
          .into_iter()
          .flatten()
          .all(|s| (1..=86400).contains(&s))
        && opts.warmup_secs.is_none_or(|s| s <= 86400)
        && [
          opts.iterations,
          opts.min_samples,
          opts.min_samples_per_operation
        ]
        .into_iter()
        .flatten()
        .all(|v| v > 0)
        && [opts.ordinary_p95_ms, opts.qa_first_content_p95_ms]
          .into_iter()
          .flatten()
          .all(|v| v.is_finite() && v > 0.)
        && (opts.iterations.is_none() || opts.suite != "capacity")
        && (opts.expected_qa_failure_code.is_none() || opts.suite == "resilience"),
      "invalid load parameters"
    );
    opts.validate_overlap()?;
    let accounts = runtime::account_count(opts)?;
    let dir = fresh(&self.root)?;
    let _lease = lease(&dir)?;
    let id = dir.file_name().unwrap().to_string_lossy();
    println!("Run {id} — reports in {}", dir.display());
    let start = Instant::now();
    let result = (|| {
      interrupt_point()?;
      self.action("init", &dir)?;
      interrupt_point()?;
      let seed_start = Instant::now();
      wait(&mut fixture("seed", &dir, accounts), "seed", false)?;
      let seed_ms = seed_start.elapsed().as_millis();
      fs::write(
        dir.join("run.json"),
        serde_json::to_vec_pretty(&json!({
            "run_id":id,"suite":opts.suite,"users":opts.users,"seeded_accounts":accounts,"apis":opts.apis,
            "workers":opts.workers,"scheduler":1,"seed_ms":seed_ms,
            "provider":"offline-replay","speed":opts.replay_speed,"fault":opts.fault.label(),
            "fault_every":opts.fault_every,"overlap":opts.overlap,
            "profile_sha256":profile_hash()?,
        }))?,
      )?;
      interrupt_point()?;
      let mut cluster = Cluster::start(opts, &dir)?;
      let result = (|| {
        let mut publish = fixture("publish", &dir, opts.ready_secs);
        if opts.overlap && opts.suite != "materials" {
          let mut monitor = publish.spawn()?;
          let measured = launch_driver(opts, &dir, &mut cluster);
          if measured.is_err() {
            let _ = monitor.kill();
          }
          let settled = monitor.wait()?;
          measured?;
          ensure!(settled.success(), "publication failed");
        } else {
          cluster.observe(&mut publish, "publication")?;
          if opts.suite != "materials" {
            launch_driver(opts, &dir, &mut cluster)?;
          }
        }
        cluster.healthy()
      })();
      let drain = cluster.observe(&mut fixture("drain", &dir, 30), "drain");
      drop(cluster);
      let audit = audit_run(&dir, opts);
      result.and(drain).and(audit)
    })();
    let cleanup = if dir.join("ownership.properties").exists() {
      self.cleanup(&dir)
    } else {
      ensure!(result.is_err(), "missing resource journal");
      if dir.join(".env.loadtest").exists() {
        fs::remove_file(dir.join(".env.loadtest"))?;
      }
      Ok(())
    };
    fs::write(
      dir.join("status.json"),
      serde_json::to_vec_pretty(&json!({
          "run_success":result.is_ok(),"cleanup_success":cleanup.is_ok(),
          "elapsed_ms":start.elapsed().as_millis()
      }))?,
    )?;
    if let Err(e) = cleanup {
      if let Err(ref problem) = result {
        eprintln!("Run failed: {problem:#}");
      }
      bail!("Cleanup incomplete ({e:#}). Retry ./cli cleanup {id} with the same configuration.");
    }
    result
  }
}

fn audit_run(dir: &Path, opts: &Options) -> Result<()> {
  let mut injections = 0u64;
  let mut processes = 0u32;
  if opts.fault != Fault::None {
    for item in fs::read_dir(dir)? {
      let path = item?.path();
      if path
        .file_name()
        .and_then(|name| name.to_str())
        .is_some_and(|name| name.starts_with("injections-") && name.ends_with(".json"))
      {
        injections += fs::read_to_string(path)?.parse::<u64>()?;
        processes += 1;
      }
    }
  }
  let attempts: Vec<serde_json::Value> =
    serde_json::from_slice(&fs::read(dir.join("model-attempts.json"))?)?;
  let prepared: u64 = attempts
    .iter()
    .filter(|row| row["outcome"] == "PREPARED")
    .filter_map(|row| row["calls"].as_u64())
    .sum();
  let reserved = attempts
    .iter()
    .any(|row| row["reservation_status"] == "RESERVED");
  let accounted = prepared == 0 && !reserved;
  let checked = match opts.fault {
    Fault::MidStream | Fault::GenerationTimeout => Some(timeout_receipts(&attempts, opts.fault)?),
    _ => None,
  };
  fs::write(
    dir.join("audit.json"),
    serde_json::to_vec_pretty(&json!({
      "fault":opts.fault.label(), "injections":injections, "prepared_model_attempts":prepared,
      "accounting_complete":accounted, "verified_timeout_receipts":checked
    }))?,
  )?;
  ensure!(
    accounted,
    "unfinished model attempts or reservations; see model-attempts.json"
  );
  if let Some(verified) = checked {
    ensure!(
      verified == injections,
      "timeout usage or budget mismatch; see model-attempts.json"
    );
  }
  if opts.fault != Fault::None {
    ensure!(
      processes == u32::from(opts.apis) + u32::from(opts.workers) + 1,
      "missing fault counters"
    );
    ensure!(injections > 0, "configured fault was never triggered");
  }
  Ok(())
}

// Compare persisted aggregates against the exact recorded prefix, never the full answer.
fn timeout_receipts(rows: &[serde_json::Value], fault: Fault) -> Result<u64> {
  let tape: serde_json::Value =
    serde_json::from_slice(&fs::read("resources/replay/profile.json")?)?;
  let first = tape["answer"]["chunks"]
    .as_array()
    .and_then(|chunks| {
      chunks
        .iter()
        .find(|c| c["text"].as_str().is_some_and(|t| !t.is_empty()))
    })
    .context("missing answer prefix")?;
  let input = first["usage"]["inputTokens"]
    .as_u64()
    .context("missing input usage")?;
  let output = first["usage"]["outputTokens"]
    .as_u64()
    .context("missing output usage")?;
  let mut verified = 0;
  for row in rows {
    if row["purpose"] != "QA_GENERATION"
      || row["outcome"] != "UNKNOWN"
      || row["reserved_cost"].as_f64() != Some(0.0)
    {
      continue;
    }
    let count = row["calls"].as_u64().context("missing call count")?;
    let matches = match fault {
      Fault::MidStream => {
        row["error_code"] == "GENERATION_IDLE_TIMEOUT"
          && row["reservation_status"] == "SETTLED"
          && row["usage_state"] == "ACTUAL"
          && row["replay_receipts"] == count
          && row["usage_receipts"] == count
          && row["tokens_in"] == input * count
          && row["tokens_out"] == output * count
      }
      Fault::GenerationTimeout => {
        row["error_code"] == "GENERATION_FIRST_RESPONSE_TIMEOUT"
          && row["reservation_status"] == "RELEASED"
          && row["usage_state"] == "UNKNOWN"
          && row["settled_cost"].as_f64() == Some(0.0)
          && row["usage_receipts"] == 0
          && row["tokens_in"].is_null()
          && row["tokens_out"].is_null()
      }
      _ => false,
    };
    if matches {
      verified += count;
    }
  }
  Ok(verified)
}

fn fixture(action: &str, dir: &Path, n: u32) -> std::process::Command {
  let mut cmd = java("io.github.iy88.project2.maintenance.database.LoadSeed");
  cmd.arg(action).arg(dir).arg(n.to_string());
  cmd
}
fn profile_hash() -> Result<String> {
  use sha2::{Digest, Sha256};
  Ok(format!(
    "{:x}",
    Sha256::digest(fs::read("resources/replay/profile.json")?)
  ))
}
fn validate_id(id: &str) -> Result<()> {
  ensure!(
    id.len() == 16
      && id
        .bytes()
        .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b)),
    "invalid run ID"
  );
  Ok(())
}
fn fresh(root: &Path) -> Result<PathBuf> {
  let dir = root.join(format!("{:016x}", rand::random::<u64>()));
  DirBuilder::new().mode(0o700).create(&dir)?;
  Ok(dir)
}
fn lease(dir: &Path) -> Result<File> {
  ensure!(
    dir.canonicalize()? == dir && dir.metadata()?.permissions().mode() & 0o777 == 0o700,
    "unexpected run directory"
  );
  let lock = File::open(dir)?;
  lock.try_lock().context("active load test")?;
  Ok(lock)
}
fn main() -> Result<()> {
  let cli = Cli::parse();
  runtime::signals();
  let root = std::env::current_dir()?.join("var");
  DirBuilder::new()
    .recursive(true)
    .mode(0o700)
    .create(&root)?;
  ensure!(root.canonicalize()? == root, "var must not be a symlink");
  let config = Inputs {
    root,
    dev: cli.dev,
    admin: cli.admin,
  };
  match cli.task {
    Task::Record => {
      let out = fresh(&config.root)?;
      let mut cmd = java("loadtest.replay.Recorder");
      cmd.arg(&config.dev).arg(&out);
      wait(&mut cmd, "record", true)?;
      println!("Review sanitized capture at {}", out.display());
      Ok(())
    }
    Task::Preflight => {
      let dir = fresh(&config.root)?;
      let result = config.action("preflight", &dir);
      let _ = fs::remove_file(dir.join(".environment.lock"));
      if fs::read_dir(&dir)?.next().is_none() {
        fs::remove_dir(dir)?;
      }
      result
    }
    Task::Run(opts) => config.run(&opts),
    Task::Cleanup { id } => {
      validate_id(&id)?;
      let dir = config.root.join(id);
      let _lease = lease(&dir)?;
      config.cleanup(&dir)
    }
    Task::Gc { apply } => {
      let mut failures = 0;
      for item in fs::read_dir(&config.root)? {
        let item = item?;
        let dir = item.path();
        if validate_id(&item.file_name().to_string_lossy()).is_err()
          || !dir.join("ownership.properties").exists()
          || dir.join("cleanup.ok").exists()
        {
          continue;
        }
        let Ok(_lease) = lease(&dir) else { continue };
        println!("Pending cleanup: {}", dir.display());
        if apply && let Err(e) = config.cleanup(&dir) {
          eprintln!("{e:#}");
          failures += 1;
        }
      }
      ensure!(failures == 0, "{failures} incomplete cleanups");
      Ok(())
    }
  }
}
#[cfg(test)]
mod tests {
  use super::*;
  fn run_options(args: &[&str]) -> Options {
    let cli = Cli::parse_from(["cli", "run"].into_iter().chain(args.iter().copied()));
    let Task::Run(opts) = cli.task else {
      unreachable!()
    };
    *opts
  }

  #[test]
  fn verification_isolates_stage_accounts() {
    let opts = run_options(&["--suite", "verify", "--users", "2"]);
    assert_eq!(runtime::account_count(&opts).unwrap(), 12);
    let big = run_options(&["--suite", "verify", "--users", "1700"]);
    assert!(runtime::account_count(&big).is_err());
    assert_eq!(
      runtime::account_count(&run_options(&["--users", "2"])).unwrap(),
      2
    );
  }

  #[test]
  fn early_measurement_never_requires_course_discovery() {
    let early = |op| run_options(&["--suite", "steady", "--overlap", "--operation", op]);
    assert!(early("browse").validate_overlap().is_err());
    assert!(early("qa").validate_overlap().is_ok());
    assert!(run_options(&["--overlap"]).validate_overlap().is_err());
  }

  #[test]
  fn fault_gate_requires_evidence_and_flags_unsettled_accounting() -> Result<()> {
    let opts = run_options(&["--suite", "resilience", "--fault", "generation-timeout"]);
    let dir = fresh(&std::env::temp_dir().canonicalize()?)?;
    fs::write(
      dir.join("model-attempts.json"),
      br#"[{"outcome":"PREPARED","calls":2}]"#,
    )?;
    for pid in [1, 2, 3] {
      fs::write(dir.join(format!("injections-{pid}.json")), b"0")?;
    }
    assert!(audit_run(&dir, &opts).is_err());
    fs::write(dir.join("injections-2.json"), b"2")?;
    assert!(audit_run(&dir, &opts).is_err());
    let report: serde_json::Value = serde_json::from_slice(&fs::read(dir.join("audit.json"))?)?;
    assert_eq!(report["injections"], 2);
    assert_eq!(report["accounting_complete"], false);
    let mut row = json!({"purpose":"QA_GENERATION", "outcome":"UNKNOWN", "calls":2,
      "error_code":"GENERATION_FIRST_RESPONSE_TIMEOUT", "reservation_status":"RELEASED",
      "usage_state":"UNKNOWN", "reserved_cost":0, "settled_cost":0, "usage_receipts":0});
    fs::write(
      dir.join("model-attempts.json"),
      serde_json::to_vec(&[&row])?,
    )?;
    audit_run(&dir, &opts)?;
    row["settled_cost"] = json!(1);
    assert_eq!(timeout_receipts(&[row], Fault::GenerationTimeout)?, 0);
    fs::remove_file(dir.join("injections-1.json"))?;
    assert!(audit_run(&dir, &opts).is_err());
    for entry in fs::read_dir(&dir)? {
      fs::remove_file(entry?.path())?;
    }
    fs::remove_dir(dir)?;
    Ok(())
  }

  #[test]
  fn strict_identifier() {
    assert!(validate_id("a0123456789abcde").is_ok());
    for id in [
      "123",
      "../0000000000000",
      "DEADBEEF12345678",
      "0123456789abcdef/",
    ] {
      assert!(validate_id(id).is_err());
    }
  }
  #[test]
  fn cleanup_cannot_race_an_active_run() -> Result<()> {
    let dir = fresh(&std::env::temp_dir().canonicalize()?)?;
    let first = lease(&dir)?;
    assert!(lease(&dir).is_err());
    drop(first);
    assert!(lease(&dir).is_ok());
    fs::remove_dir(dir)?;
    Ok(())
  }
}
