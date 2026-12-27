//! Run from loadtest/ via ./cli. No credentials pass through this process.
mod qa_audit;
mod quota;
mod runtime;
mod study;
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
  #[arg(long, default_value="smoke",value_parser=["smoke","steady","mixed","capacity","race","sse","resilience","materials","verify","acceptance","exploration"])]
  suite: String,
  /// Compare the single-host acceptance profile with adjusted pool and consumer limits.
  #[arg(long)]
  tuned: bool,
  /// Diagnostic replay only: raise provider and embedding admission limits.
  #[arg(long)]
  relax_model_limits: bool,
  /// Run an isolated model/consumer comparison on the single-host workload.
  #[arg(long, value_enum, conflicts_with_all = ["tuned", "relax_model_limits"])]
  model_study: Option<study::ModelStudy>,
  #[arg(long, default_value_t=10, value_parser=clap::value_parser!(u32).range(1..=10000))]
  #[arg(default_value_if("suite", "acceptance", "500"))]
  #[arg(default_value_if("suite", "exploration", "500"))]
  users: u32,
  #[arg(long,default_value_t=1,value_parser=clap::value_parser!(u16).range(1..=16))]
  #[arg(default_value_if("suite", "acceptance", "2"))]
  #[arg(default_value_if("suite", "exploration", "2"))]
  apis: u16,
  #[arg(long,default_value_t=1,value_parser=clap::value_parser!(u16).range(1..=16))]
  #[arg(default_value_if("suite", "acceptance", "2"))]
  #[arg(default_value_if("suite", "exploration", "2"))]
  workers: u16,
  #[arg(long,default_value_t=240,value_parser=clap::value_parser!(u32).range(1..=3600))]
  ready_secs: u32,
  /// Worker memory estimate in MiB for building the semantic network.
  #[arg(long, default_value_t=512, value_parser=clap::value_parser!(u16).range(1..=1024))]
  network_memory_mb: u16,
  /// 1.0 preserves recorded relative timings.
  #[arg(long, default_value = "1.0")]
  replay_speed: f64,
  #[arg(long, value_enum, default_value = "none")]
  fault: Fault,
  #[arg(long,default_value_t=1,value_parser=clap::value_parser!(u32).range(1..))]
  fault_every: u32,
  /// Allow one retry after an injected pre-output 429 in the resilience suite.
  #[arg(long)]
  retry_rate_limit: bool,
  /// Begin measuring while seed publications are in progress.
  #[arg(long)]
  overlap: bool,
  #[arg(long)]
  duration_secs: Option<u32>,
  /// Max questions per SSE session for mixed and steady QA.
  #[arg(long, value_parser=clap::value_parser!(u32).range(1..=100))]
  qa_turns: Option<u32>,
  #[arg(long)]
  warmup_secs: Option<u32>,
  #[arg(long)]
  min_samples: Option<u32>,
  #[arg(long)]
  target_rps: Option<f64>,
  #[arg(long,value_parser=["ordinary","search","browse","history","notifications","stats","recommendations","course-network","section-network","node-search","practice","practice-qa","qa","qa-race","qa-reconnect"])]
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
  fn rate_limit_attempts(&self) -> Result<Option<u8>> {
    let throttle = self.suite == "resilience" && self.fault == Fault::RateLimit;
    ensure!(
      !self.retry_rate_limit
        || (throttle && self.fault_every > 1 && self.expected_qa_failure_code.is_none()),
      "--retry-rate-limit requires resilience, --fault rate-limit, --fault-every >= 2 and a successful response"
    );
    Ok(throttle.then_some(if self.retry_rate_limit { 2 } else { 1 }))
  }

  fn single_host(&self) -> bool {
    matches!(self.suite.as_str(), "acceptance" | "exploration")
  }

  fn practice_qa(&self) -> bool {
    matches!(self.suite.as_str(), "steady" | "capacity")
      && self.operation.as_deref() == Some("practice-qa")
  }

  fn validate_acceptance(&self) -> Result<()> {
    if !self.single_host() {
      ensure!(
        self.model_study.is_none(),
        "--model-study requires --suite acceptance or exploration"
      );
      ensure!(
        !self.tuned,
        "--tuned requires --suite acceptance or exploration"
      );
      return Ok(());
    }
    ensure!(
      (self.users, self.apis, self.workers) == (500, 2, 2)
        && (self.replay_speed == 1.0
          || (self.model_study == Some(study::ModelStudy::E) && self.replay_speed == 0.0))
        && self.fault == Fault::None
        && self.network_memory_mb == 512
        && !self.overlap
        && self.operation.is_none()
        && self.target_rps.is_none()
        && self.ordinary_p95_ms.is_none()
        && self.qa_first_content_p95_ms.is_none()
        && self.max_error_rate.is_none()
        && [
          self.warmup_secs,
          self.duration_secs,
          self.iterations,
          self.min_samples,
          self.min_samples_per_operation,
          self.sse_min_heartbeats,
          self.timeout_secs,
          self.qa_timeout_secs,
          self.qa_turns
        ]
        .iter()
        .all(Option::is_none),
      "fixed single-host profile: use run --suite acceptance|exploration [--tuned] [--relax-model-limits] or a separate --model-study group"
    );
    Ok(())
  }

  fn validate_overlap(&self) -> Result<()> {
    let needs_course = match self.suite.as_str() {
      "steady" | "capacity" => matches!(
        self.operation.as_deref().unwrap_or("ordinary"),
        "ordinary"
          | "search"
          | "browse"
          | "stats"
          | "course-network"
          | "section-network"
          | "node-search"
          | "practice"
          | "practice-qa"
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
    opts.validate_acceptance()?;
    if matches!(opts.operation.as_deref(), Some("practice" | "practice-qa")) {
      ensure!(
        matches!(opts.suite.as_str(), "steady" | "capacity"),
        "practice operations require --suite steady or capacity"
      );
    }
    ensure!(
      !opts.practice_qa() || opts.qa_turns.is_none_or(|n| n == 1),
      "practice-qa opens a fresh session for each paper or question"
    );
    let rate_limit_attempts = opts.rate_limit_attempts()?;
    opts.validate_overlap()?;
    let accounts = runtime::account_count(opts)?;
    let dir = fresh(&self.root)?;
    let _lease = lease(&dir)?;
    let id = dir.file_name().unwrap().to_string_lossy();
    println!("Run {id} — reports in {}", dir.display());
    if opts.relax_model_limits {
      println!("[diagnostic] relaxed offline model limits, excluded from baseline acceptance");
    }
    if let Some(group) = opts.model_study {
      println!(
        "[diagnostic] offline model study {}, excluded from baseline acceptance",
        group.label()
      );
    }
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
            "acceptance_profile":runtime::profile(opts),
            "model_limit_overrides":runtime::model_limit_overrides(opts),
            "model_study":opts.model_study.map(study::ModelStudy::label),
            "rate_limit_attempts":rate_limit_attempts,
            "workers":opts.workers,"scheduler":1,"seed_ms":seed_ms,
            "network_memory_mb":opts.network_memory_mb,
            "provider":"offline-replay","speed":opts.replay_speed,"fault":opts.fault.label(),
            "fault_every":opts.fault_every,"overlap":opts.overlap,
            "profile_sha256":profile_hash()?,
        }))?,
      )?;
      interrupt_point()?;
      let mut cluster = Cluster::start(opts, &dir)?;
      let mut sampler = None;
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
          if opts.single_host() {
            sampler = Some(
              fixture("sample", &dir, 5)
                .stdin(std::process::Stdio::piped())
                .spawn()?,
            );
          }
          if opts.suite != "materials" {
            launch_driver(opts, &dir, &mut cluster)?;
          }
        }
        cluster.healthy()
      })();
      let drain = cluster.observe(&mut fixture("drain", &dir, 30), "drain");
      let sampled = (|| -> Result<()> {
        if let Some(mut child) = sampler {
          drop(child.stdin.take());
          let stop = Instant::now();
          loop {
            if let Some(status) = child.try_wait()? {
              ensure!(status.success(), "outbox sampling failed");
              break;
            }
            if stop.elapsed().as_secs() >= 5 {
              let _ = child.kill();
              child.wait()?;
              bail!("outbox sampling did not stop");
            }
            std::thread::sleep(std::time::Duration::from_millis(50));
          }
        }
        Ok(())
      })();
      drop(cluster);
      let audit = audit_run(&dir, opts);
      let qa = if opts.single_host() || opts.practice_qa() || opts.retry_rate_limit {
        qa_audit::verify(&dir, opts.workers as usize)
      } else {
        Ok(())
      };
      let study = if opts.model_study.is_some() {
        wait(&mut fixture("study", &dir, 0), "study", true).and_then(|_| study::verify(&dir, opts))
      } else {
        Ok(())
      };
      let budget = check_budget(&dir, opts);
      if opts.single_host() {
        let checks = [
          ("driver", result),
          ("sampler", sampled),
          ("drain", drain),
          ("audit", audit),
          ("qa", qa),
          ("study", study),
          ("budget", budget),
        ];
        let failed: Vec<_> = checks
          .iter()
          .filter_map(|(key, r)| r.is_err().then_some(*key))
          .collect();
        fs::write(
          dir.join(format!("{}.json", opts.suite)),
          serde_json::to_vec_pretty(&json!({"failed_checks":failed}))?,
        )?;
        for (key, r) in &checks {
          if let Err(error) = r {
            eprintln!("[{key}] {error:#}");
          }
        }
        ensure!(
          failed.is_empty(),
          "single-host {} failed: {}",
          opts.suite,
          failed.join(", ")
        );
        return Ok(());
      }
      result.and(drain).and(audit).and(qa).and(budget)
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

fn check_budget(dir: &Path, opts: &Options) -> Result<()> {
  if opts.single_host() {
    let elapsed = dir
      .join("measurement.start")
      .metadata()?
      .modified()?
      .elapsed()?;
    fs::write(
      dir.join("budget.json"),
      serde_json::to_vec_pretty(&json!({
        "elapsed_ms":elapsed.as_millis(), "limit_ms":600000
      }))?,
    )?;
    ensure!(
      elapsed.as_secs_f64() <= 600.,
      "acceptance exceeded 600 seconds"
    );
  }
  Ok(())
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
    .filter(|row| row["outcome"] == "PREPARED" && row["ended"] != true)
    .filter_map(|row| row["calls"].as_u64())
    .sum();
  let reserved = attempts
    .iter()
    .any(|row| row["reservation_status"] == "RESERVED");
  let accounted = prepared == 0 && !reserved;
  let throttling = opts.rate_limit_attempts()?.is_some();
  let timeouts = matches!(opts.fault, Fault::MidStream | Fault::GenerationTimeout);
  let checked = (accounted && (opts.single_host() || opts.practice_qa() || timeouts || throttling))
    .then(|| quota::verify(dir, opts.fault, opts.retry_rate_limit))
    .transpose();
  let verified = checked.as_ref().ok().copied().flatten();
  let complete = accounted
    && checked
      .as_ref()
      .is_ok_and(|count| count.is_none_or(|n| n == injections));
  fs::write(
    dir.join("audit.json"),
    serde_json::to_vec_pretty(&json!({
      "fault":opts.fault.label(), "injections":injections, "prepared_model_attempts":prepared,
      "accounting_complete":complete,
      "verified_timeout_receipts":verified.filter(|_| timeouts),
      "verified_rate_limit_receipts":verified.filter(|_| throttling)
    }))?,
  )?;
  ensure!(
    accounted,
    "unfinished model attempts or reservations; see model-attempts.json"
  );
  if let Some(verified) = checked.context("quota reconciliation failed; see quota-audit.json")? {
    ensure!(
      verified == injections,
      "fault count mismatch; see quota-audit.json"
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
  fn rate_limit_recovery_is_opt_in_and_cannot_override_acceptance() {
    let flags = ["--suite", "resilience", "--fault", "rate-limit"];
    assert_eq!(run_options(&flags).rate_limit_attempts().unwrap(), Some(1));
    assert!(
      run_options(&["--suite", "acceptance", "--retry-rate-limit"])
        .rate_limit_attempts()
        .is_err()
    );
    let mut opts = run_options(&flags);
    opts.retry_rate_limit = true;
    assert!(opts.rate_limit_attempts().is_err());
    opts.fault_every = 2;
    assert_eq!(opts.rate_limit_attempts().unwrap(), Some(2));
    opts.expected_qa_failure_code = Some("GENERATION_RATE_LIMITED".into());
    assert!(opts.rate_limit_attempts().is_err());
  }

  #[test]
  fn acceptance_profile_is_fixed() {
    for flags in [
      &["--suite", "acceptance"][..],
      &["--suite", "acceptance", "--tuned"],
      &["--suite", "exploration"],
      &["--suite", "exploration", "--tuned"],
    ] {
      let opts = run_options(flags);
      assert!(opts.validate_acceptance().is_ok());
      let limits = runtime::profile(&opts).unwrap();
      assert_eq!(limits["QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY"], 2);
      assert_eq!(limits["QA_GENERATION_MQ_CONSUMER_PREFETCH"], 1);
      assert_eq!(limits["MODEL_MAX_INFLIGHT"], 4);
      assert_eq!(limits["MODEL_MAX_ATTEMPTS"], 1);
      assert_eq!(limits["MODEL_REQUESTS_PER_MINUTE"], 60);
      assert_eq!(limits["MODEL_TOKENS_PER_MINUTE"], 5_000_000);
      assert_eq!(limits["LLM_MAX_OUTPUT_TOKENS"], 131_072);
    }
    for flag in ["--users", "--duration-secs", "--qa-first-content-p95-ms"] {
      assert!(
        run_options(&["--suite", "acceptance", flag, "10"])
          .validate_acceptance()
          .is_err()
      );
    }
    assert!(run_options(&["--tuned"]).validate_acceptance().is_err());
    assert!(
      run_options(&["--suite", "exploration", "--replay-speed", "0"])
        .validate_acceptance()
        .is_err()
    );
  }

  #[test]
  fn relaxed_replay_changes_only_the_six_provider_limits() {
    for args in [
      &["--suite", "acceptance"][..],
      &["--suite", "acceptance", "--tuned"],
      &["--suite", "exploration"],
      &["--suite", "exploration", "--tuned"],
      &["--suite", "mixed"],
      &["--suite", "capacity", "--operation", "qa"],
      &["--suite", "resilience", "--fault", "rate-limit"],
    ] {
      let plain = run_options(args);
      assert!(runtime::model_limit_overrides(&plain).is_none());
      let relaxed = run_options(&[args, &["--relax-model-limits"]].concat());
      relaxed.validate_acceptance().unwrap();
      let overrides = runtime::model_limit_overrides(&relaxed).unwrap();
      assert_eq!(overrides.len(), 6);
      assert_eq!(overrides["MODEL_REQUESTS_PER_MINUTE"], 1_000_000);
      assert_eq!(overrides["MODEL_TOKENS_PER_MINUTE"], 1_000_000_000_000);
      assert_eq!(overrides["MODEL_MAX_INFLIGHT"], 100_000);
      assert_eq!(overrides["EMBEDDING_REQUESTS_PER_MINUTE"], 1_000_000);
      assert_eq!(
        overrides["EMBEDDING_INPUT_UNITS_PER_MINUTE"],
        1_000_000_000_000
      );
      assert_eq!(overrides["EMBEDDING_MAX_IN_FLIGHT"], 100_000);
      for role in ["api", "worker", "scheduler"] {
        let mut expected = runtime::replay_application(&plain, role).unwrap();
        for (key, value) in &overrides {
          expected.env(key, value.to_string());
        }
        let actual = runtime::replay_application(&relaxed, role).unwrap();
        assert!(expected.get_args().eq(actual.get_args()));
        assert!(expected.get_envs().eq(actual.get_envs()));
      }
      let expected = runtime::profile(&plain).map(|mut limits| {
        limits.extend(overrides);
        limits
      });
      assert_eq!(runtime::profile(&relaxed), expected);
    }
    assert!(Cli::try_parse_from(["cli", "record", "--relax-model-limits"]).is_err());
    assert!(
      run_options(&[
        "--suite",
        "acceptance",
        "--relax-model-limits",
        "--replay-speed",
        "0"
      ])
      .validate_acceptance()
      .is_err()
    );
  }

  #[test]
  fn model_studies_are_separate_from_default_acceptance_and_live_capture() {
    let plain = run_options(&["--suite", "acceptance"]);
    assert!(plain.model_study.is_none());
    let base = runtime::profile(&plain).unwrap();
    for (label, rpm, slots, consumers, rank_rpm, rank_slots, queues, embed) in [
      ("a", 60, 4, 2, 60, 4, 1, false),
      ("b", 600, 4, 2, 60, 4, 1, false),
      ("c-rate", 600, 4, 2, 2400, 4, 1, false),
      ("c", 600, 4, 2, 2400, 8, 1, false),
      ("d", 600, 8, 4, 2400, 8, 1, false),
      ("e-slots", 600, 16, 2, 2400, 8, 1, false),
      ("e", 600, 16, 8, 2400, 8, 1, false),
      ("f", 600, 24, 12, 2400, 8, 1, false),
      ("g", 1200, 16, 8, 2400, 8, 1, false),
      ("e-workers", 600, 16, 8, 2400, 8, 2, false),
      ("e-embedding", 600, 16, 8, 2400, 8, 1, true),
      ("e-combined", 600, 16, 8, 2400, 8, 2, true),
    ] {
      let opts = run_options(&["--suite", "acceptance", "--model-study", label]);
      opts.validate_acceptance().unwrap();
      assert_eq!(opts.model_study.unwrap().label(), label);
      let mut expected = base.clone();
      expected.insert("MODEL_REQUESTS_PER_MINUTE", rpm);
      expected.insert("MODEL_MAX_INFLIGHT", slots);
      expected.insert("QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY", consumers);
      expected.insert("QA_GENERATION_MQ_CONSUMER_CONCURRENCY", queues);
      expected.insert("LOADTEST_RERANK_REQUESTS_PER_MINUTE", rank_rpm);
      expected.insert(
        "LOADTEST_RERANK_TOKENS_PER_MINUTE",
        if rank_slots == 4 {
          5_000_000
        } else {
          7_200_000
        },
      );
      expected.insert("LOADTEST_RERANK_MAX_INFLIGHT", rank_slots);
      if embed {
        expected.insert("EMBEDDING_REQUESTS_PER_MINUTE", 6_000);
      }
      assert_eq!(runtime::profile(&opts).unwrap(), expected);
      let mut zero = opts.clone();
      zero.replay_speed = 0.;
      assert_eq!(zero.validate_acceptance().is_ok(), label == "e");
      zero.replay_speed = 0.5;
      assert!(zero.validate_acceptance().is_err());
    }
    for flag in ["--tuned", "--relax-model-limits"] {
      assert!(
        Cli::try_parse_from([
          "cli",
          "run",
          "--suite",
          "acceptance",
          "--model-study",
          "e",
          flag
        ])
        .is_err()
      );
    }
    assert!(
      run_options(&["--suite", "mixed", "--model-study", "e"])
        .validate_acceptance()
        .is_err()
    );
    assert!(Cli::try_parse_from(["cli", "record", "--model-study", "e"]).is_err());
  }

  #[test]
  fn deployment_examples_match_the_single_host_profile() {
    let mut expected = runtime::profile(&run_options(&["--suite", "acceptance"])).unwrap();
    // One loopback client signs in every student. Only deployment permits a safe retry.
    expected.remove("ACCOUNT_ENTRY_IP_LIMIT");
    expected.remove("ACCOUNT_LOGIN_IP_LIMIT");
    expected.insert("MODEL_MAX_ATTEMPTS", 2);
    expected.insert("API_INSTANCE_COUNT", 2);
    expected.insert("WORKER_INSTANCE_COUNT", 2);
    for (name, sample) in [
      ("dev", include_str!("../../backend/.env.dev.example")),
      ("prod", include_str!("../../backend/.env.prod.example")),
    ] {
      for (key, value) in &expected {
        let values: Vec<_> = sample
          .lines()
          .filter_map(|line| line.split_once('='))
          .filter_map(|(k, v)| (k == *key).then_some(v))
          .collect();
        assert_eq!(values, [value.to_string()], "{name}: {key}");
      }
    }
  }

  #[test]
  fn network_memory_matches_worker_bounds() {
    assert_eq!(run_options(&[]).network_memory_mb, 512);
    assert_eq!(
      run_options(&["--network-memory-mb", "1"]).network_memory_mb,
      1
    );
    for value in ["0", "1025"] {
      assert!(Cli::try_parse_from(["cli", "run", "--network-memory-mb", value]).is_err());
    }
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
    for op in [
      "browse",
      "course-network",
      "section-network",
      "node-search",
      "practice",
      "practice-qa",
    ] {
      assert!(early(op).validate_overlap().is_err());
    }
    assert!(early("recommendations").validate_overlap().is_ok());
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
    fs::write(
      dir.join("model-attempts.json"),
      br#"[{"outcome":"UNKNOWN","calls":2}]"#,
    )?;
    assert!(audit_run(&dir, &opts).is_err());
    let failed: serde_json::Value = serde_json::from_slice(&fs::read(dir.join("audit.json"))?)?;
    assert_eq!(failed["accounting_complete"], false);
    quota::tests::write_timeout_report(&dir)?;
    audit_run(&dir, &opts)?;
    fs::write(
      dir.join("model-attempts.json"),
      br#"[{"outcome":"UNKNOWN","calls":2},{"outcome":"PREPARED","ended":true,"reservation_status":"RELEASED","calls":1}]"#,
    )?;
    audit_run(&dir, &opts)?;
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
