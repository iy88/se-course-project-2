//! Run from loadtest/ via ./cli. No credentials pass through this process.
mod qa_audit;
mod quota;
mod runtime;
mod study;
use anyhow::{Context, Result, bail, ensure};
use clap::{Args, Parser, Subcommand};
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
  Run(Options),
  /// Resume interrupted teardown for a specific run.
  Cleanup { id: String },
  /// Find stale runs. Pass --apply to clean unlocked, journalled runs.
  Gc {
    #[arg(long)]
    apply: bool,
  },
}
#[derive(Args)]
struct Options {
  #[arg(long, value_parser=["acceptance"])]
  suite: String,
  /// Collect additional process, queue and SSE delivery samples.
  #[arg(long, value_enum)]
  model_study: Option<study::ModelStudy>,
}

const USERS: u32 = 500;
const APIS: u16 = 2;
const WORKERS: u16 = 2;
const READY_SECS: u32 = 240;
const NETWORK_MEMORY_MB: u16 = 512;

struct Inputs {
  dev: PathBuf,
  admin: PathBuf,
  root: PathBuf,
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
      Path::new("resources/replay/profile.json").is_file(),
      "missing replay profile"
    );
    ensure!(
      Path::new("driver/target/release/p2-driver").is_file(),
      "build driver first"
    );
    let dir = fresh(&self.root)?;
    let _lease = lease(&dir)?;
    let id = dir.file_name().unwrap().to_string_lossy();
    println!("Run {id} — reports in {}", dir.display());
    if let Some(group) = opts.model_study {
      println!(
        "[acceptance] {} with queue, connection and SSE sampling",
        group.label()
      );
    }
    let start = Instant::now();
    let result = (|| {
      interrupt_point()?;
      self.action("init", &dir)?;
      interrupt_point()?;
      let seed_start = Instant::now();
      wait(&mut fixture("seed", &dir, USERS), "seed", false)?;
      let seed_ms = seed_start.elapsed().as_millis();
      fs::write(
        dir.join("run.json"),
        serde_json::to_vec_pretty(&json!({
            "run_id":id,"suite":opts.suite,"users":USERS,"seeded_accounts":USERS,"apis":APIS,
            "acceptance_profile":runtime::profile(),
            "model_study":opts.model_study.map(study::ModelStudy::label),
            "workers":WORKERS,"scheduler":1,"seed_ms":seed_ms,
            "network_memory_mb":NETWORK_MEMORY_MB,
            "provider":"offline-replay","speed":1.0,
            "profile_sha256":profile_hash()?,
        }))?,
      )?;
      interrupt_point()?;
      let mut cluster = Cluster::start(opts, &dir)?;
      let mut sampler = None;
      let result = (|| {
        let mut publish = fixture("publish", &dir, READY_SECS);
        cluster.observe(&mut publish, "publication")?;
        sampler = Some(
          fixture("sample", &dir, 5)
            .stdin(std::process::Stdio::piped())
            .spawn()?,
        );
        launch_driver(opts, &dir, &mut cluster)?;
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
      let audit = audit_run(&dir);
      let qa = qa_audit::verify(&dir, WORKERS as usize);
      let study = if opts.model_study.is_some() {
        wait(&mut fixture("study", &dir, 0), "study", true).and_then(|_| study::verify(&dir))
      } else {
        Ok(())
      };
      let budget = check_budget(&dir);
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
      Ok(())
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

fn check_budget(dir: &Path) -> Result<()> {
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
  Ok(())
}

fn audit_run(dir: &Path) -> Result<()> {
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
  let checked = quota::verify(dir);
  fs::write(
    dir.join("audit.json"),
    serde_json::to_vec_pretty(&json!({
      "prepared_model_attempts":prepared,
      "accounting_complete":accounted && checked.is_ok()
    }))?,
  )?;
  ensure!(
    accounted,
    "unfinished model attempts or reservations; see model-attempts.json"
  );
  checked.context("quota reconciliation failed; see quota-audit.json")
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
    opts
  }

  #[test]
  fn acceptance_profile_is_fixed() {
    let limits = runtime::profile();
    assert_eq!(limits["QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY"], 8);
    assert_eq!(limits["QA_GENERATION_MQ_CONSUMER_CONCURRENCY"], 2);
    assert_eq!(limits["QA_GENERATION_MQ_CONSUMER_PREFETCH"], 1);
    assert_eq!(limits["MODEL_MAX_INFLIGHT"], 16);
    assert_eq!(limits["MODEL_MAX_ATTEMPTS"], 1);
    assert_eq!(limits["MODEL_CONNECT_TIMEOUT_MS"], 15_000);
    assert_eq!(limits["MODEL_FIRST_RESPONSE_TIMEOUT_MS"], 120_000);
    assert_eq!(limits["MODEL_STREAM_IDLE_TIMEOUT_MS"], 90_000);
    assert_eq!(limits["MODEL_EXECUTION_LEASE_MS"], 60_000);
    for lane in ["MODEL", "RERANK", "EMBEDDING"] {
      assert_eq!(limits[format!("{lane}_SEND_WINDOW_MS").as_str()], 5_000);
    }
    assert_eq!(limits["RERANK_REQUESTS_PER_MINUTE"], 2400);
    assert_eq!(limits["RERANK_TOKENS_PER_MINUTE"], 7_200_000);
    assert_eq!(limits["RERANK_MAX_INFLIGHT"], 8);
    assert_eq!(limits["EMBEDDING_REQUESTS_PER_MINUTE"], 6000);
    assert_eq!(limits["EMBEDDING_INPUT_UNITS_PER_MINUTE"], 5_000_000);
    assert_eq!(limits["EMBEDDING_MAX_IN_FLIGHT"], 16);
    assert_eq!(
      limits
        .keys()
        .filter(|k| k.ends_with("REQUESTS_PER_MINUTE"))
        .count(),
      2
    );
    assert_eq!(limits["MODEL_TOKENS_PER_MINUTE"], 5_000_000);
    assert_eq!(limits["LLM_MAX_OUTPUT_TOKENS"], 131_072);
    for args in [
      ["--suite", "other"],
      ["--users", "10"],
      ["--duration-secs", "30"],
      ["--model-study", "other"],
      ["--replay-speed", "0"],
    ] {
      assert!(
        Cli::try_parse_from(
          ["cli", "run", "--suite", "acceptance"]
            .into_iter()
            .chain(args)
        )
        .is_err()
      );
    }
    assert!(Cli::try_parse_from(["cli", "run"]).is_err());
  }

  #[test]
  fn study_enables_metrics_without_changing_the_acceptance_limits() {
    let baseline = run_options(&["--suite", "acceptance"]);
    let flags = ["--suite", "acceptance", "--model-study", "e-combined"];
    let opts = run_options(&flags);
    assert_eq!(opts.model_study.unwrap().label(), "e-combined");
    for role in ["api", "worker", "scheduler"] {
      let mut expected = runtime::replay_application(&baseline, role);
      expected.env("LOADTEST_STUDY_METRICS", "true");
      let actual = runtime::replay_application(&opts, role);
      assert!(expected.get_args().eq(actual.get_args()));
      assert!(expected.get_envs().eq(actual.get_envs()));
    }
    assert!(Cli::try_parse_from(["cli", "record", "--model-study", "e-combined"]).is_err());
  }

  #[test]
  fn deployment_examples_match_the_single_host_profile() {
    let mut expected = runtime::profile();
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
