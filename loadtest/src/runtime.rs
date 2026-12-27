use crate::Options;
use anyhow::{Context, Result, bail, ensure};
use serde_json::json;
use std::{
  fs::File,
  io::{Read, Write},
  net::{Ipv4Addr, TcpListener, TcpStream},
  os::unix::process::CommandExt,
  path::Path,
  process::{Child, Command, Stdio},
  sync::atomic::{AtomicBool, Ordering},
  thread,
  time::{Duration, Instant},
};
static INTERRUPT: AtomicBool = AtomicBool::new(false);
extern "C" fn stop(_: libc::c_int) {
  INTERRUPT.store(true, Ordering::Relaxed);
}
pub fn signals() {
  // Only set an atomic flag in the handler. Keep cleanup outside signal context.
  unsafe {
    for sig in [libc::SIGINT, libc::SIGTERM, libc::SIGHUP] {
      libc::signal(sig, stop as *const () as libc::sighandler_t);
    }
  }
}
pub fn interrupt_point() -> Result<()> {
  ensure!(!INTERRUPT.load(Ordering::Relaxed), "interrupted");
  Ok(())
}
fn isolated(program: &str) -> Command {
  let mut cmd = Command::new(program);
  cmd.env_clear().process_group(0);
  for name in ["PATH", "HOME", "LANG", "JAVA_HOME", "TMPDIR", "TZ"] {
    if let Some(value) = std::env::var_os(name) {
      cmd.env(name, value);
    }
  }
  cmd
}
pub fn java(class: &str) -> Command {
  jvm(class, None)
}

type Limits = std::collections::BTreeMap<&'static str, u64>;

// Only the replay application receives these overrides. Keep the real Redis
// admission, pacing, per-account budgets and the recorded model latency.
pub fn model_limit_overrides(opts: &Options) -> Option<Limits> {
  opts.relax_model_limits.then(|| {
    Limits::from([
      ("RERANK_REQUESTS_PER_MINUTE", 1_000_000),
      ("RERANK_TOKENS_PER_MINUTE", 1_000_000_000_000),
      ("RERANK_MAX_INFLIGHT", 100_000),
      ("MODEL_TOKENS_PER_MINUTE", 1_000_000_000_000),
      ("MODEL_MAX_INFLIGHT", 100_000),
      ("EMBEDDING_REQUESTS_PER_MINUTE", 1_000_000),
      ("EMBEDDING_INPUT_UNITS_PER_MINUTE", 1_000_000_000_000),
      ("EMBEDDING_MAX_IN_FLIGHT", 100_000),
    ])
  })
}

pub fn profile(opts: &Options) -> Option<Limits> {
  if !opts.single_host() {
    return None;
  }
  let (api, worker, reads) = if opts.tuned { (20, 18, 4) } else { (16, 22, 2) };
  let mut limits = Limits::from([
    // A single loopback client prepares all accounts before measurement.
    ("ACCOUNT_ENTRY_IP_LIMIT", 500),
    ("ACCOUNT_LOGIN_IP_LIMIT", 500),
    ("API_DATABASE_POOL_MAX_SIZE", api),
    ("WORKER_DATABASE_POOL_MAX_SIZE", worker),
    ("SCHEDULER_DATABASE_POOL_MAX_SIZE", 8),
    ("QA_GENERATION_MQ_CONSUMER_CONCURRENCY", 2),
    ("QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY", 8),
    ("QA_GENERATION_MQ_CONSUMER_PREFETCH", 1),
    ("QA_MQ_SHARD_COUNT", 1),
    ("OUTBOX_PUBLISH_BATCH_SIZE", 40),
    ("QA_SSE_MAX_CONCURRENT_READS", reads),
    ("LLM_MAX_OUTPUT_TOKENS", 131072),
    ("MODEL_MAX_ATTEMPTS", 1),
    ("MODEL_CONNECT_TIMEOUT_MS", 15_000),
    ("MODEL_FIRST_RESPONSE_TIMEOUT_MS", 120_000),
    ("MODEL_STREAM_IDLE_TIMEOUT_MS", 90_000),
    ("MODEL_EXECUTION_LEASE_MS", 60_000),
    ("MODEL_SEND_WINDOW_MS", 5_000),
    ("RERANK_SEND_WINDOW_MS", 5_000),
    ("EMBEDDING_SEND_WINDOW_MS", 5_000),
    ("MODEL_TOKENS_PER_MINUTE", 5_000_000),
    ("MODEL_MAX_INFLIGHT", 16),
    ("RERANK_REQUESTS_PER_MINUTE", 2_400),
    ("RERANK_TOKENS_PER_MINUTE", 7_200_000),
    ("RERANK_MAX_INFLIGHT", 8),
    ("EMBEDDING_REQUESTS_PER_MINUTE", 6_000),
    ("EMBEDDING_INPUT_UNITS_PER_MINUTE", 5_000_000),
    ("EMBEDDING_MAX_IN_FLIGHT", 16),
    ("EMBEDDING_CALL_TIMEOUT_MS", 10_000),
  ]);
  if let Some(overrides) = model_limit_overrides(opts) {
    limits.extend(overrides);
  }
  Some(limits)
}

pub fn replay_application(opts: &Options, role: &str) -> Result<Command> {
  let mut cmd = jvm(
    "io.github.iy88.project2.LoadTestApplication",
    opts.single_host().then_some(role),
  );
  if opts.model_study.is_some() {
    cmd.env("LOADTEST_STUDY_METRICS", "true");
  }
  if let Some(attempts) = opts.rate_limit_attempts()? {
    cmd.env("MODEL_MAX_ATTEMPTS", attempts.to_string());
  }
  if let Some(limits) = profile(opts).or_else(|| model_limit_overrides(opts)) {
    for (key, value) in limits {
      cmd.env(key, value.to_string());
    }
  }
  Ok(cmd)
}

fn jvm(class: &str, role: Option<&str>) -> Command {
  let mut cmd = isolated("java");
  if let Some(role) = role {
    let (heap, cores) = match role {
      "api" => (1024, 4),
      "worker" => (1792, 5),
      "scheduler" => (768, 2),
      _ => unreachable!(),
    };
    cmd
      .arg(format!("-Xmx{heap}m"))
      .arg(format!("-XX:ActiveProcessorCount={cores}"));
  }
  let app = "target/backend-app/BOOT-INF/classes:target/backend-app/BOOT-INF/lib/*";
  let maintenance = "target/maintenance/BOOT-INF/classes:target/maintenance/BOOT-INF/lib/*";
  let cp = if class.starts_with("loadtest.env.") || class.ends_with(".LoadSeed") {
    format!("target/classes:{maintenance}")
  } else {
    format!("target/classes:resources:{app}")
  };
  cmd.args([
    "--enable-native-access=ALL-UNNAMED",
    "-Dfile.encoding=UTF-8",
    "-cp",
    &cp,
    class,
  ]);
  cmd
}
pub fn wait(cmd: &mut Command, task: &str, interruptible: bool) -> Result<()> {
  println!("[{task}]");
  let mut child = cmd.spawn().with_context(|| format!("starting {task}"))?;
  loop {
    if let Some(status) = child.try_wait()? {
      ensure!(status.success(), "{task} exited with {status}");
      return Ok(());
    }
    if interruptible && interrupt_point().is_err() {
      let _ = child.kill();
      let _ = child.wait();
      bail!("interrupted {task}");
    }
    thread::sleep(Duration::from_millis(100));
  }
}
struct Service {
  name: String,
  port: u16,
  child: Child,
}
pub struct Cluster {
  services: Vec<Service>,
  samples: File,
  acceptance_deadline: Option<Instant>,
  start: Instant,
  last: Option<Instant>,
}
impl Cluster {
  pub fn start(opts: &Options, dir: &Path) -> Result<Self> {
    let mut cluster = Self {
      services: vec![],
      acceptance_deadline: None,
      samples: File::create(dir.join("processes.jsonl"))?,
      start: Instant::now(),
      last: None,
    };
    let ports = (0..u32::from(opts.apis) + u32::from(opts.workers) + 1)
      .map(|_| TcpListener::bind((Ipv4Addr::LOCALHOST, 0)))
      .collect::<std::io::Result<Vec<_>>>()?;
    let mut ports = ports.into_iter();
    for (role, count) in [
      ("api", opts.apis),
      ("worker", opts.workers),
      ("scheduler", 1),
    ] {
      for index in 1..=count {
        interrupt_point()?;
        let socket = ports.next().unwrap();
        let port = socket.local_addr()?.port();
        let name = format!("{role}-{index}");
        let mut cmd = replay_application(opts, role)?;
        cmd
          .env("APP_BACKEND_PORT", port.to_string())
          .env("APP_ROLE", role)
          .env(
            "SEMANTIC_NETWORK_MEMORY_MB",
            opts.network_memory_mb.to_string(),
          )
          .arg(format!(
            "--env-file={}",
            dir.join(".env.loadtest").display()
          ))
          .arg("--server.address=127.0.0.1")
          .arg(format!("--server.port={port}"))
          .arg(format!("--project2.instance={name}"))
          .arg("--loadtest.watch-stdin=true")
          .arg("--spring.main.banner-mode=off")
          .arg("--logging.level.root=OFF")
          .arg(format!("--loadtest.replay-speed={}", opts.replay_speed))
          .arg(format!("--loadtest.replay-fault={}", opts.fault.label()))
          .arg(format!(
            "--loadtest.replay-fault-every={}",
            opts.fault_every
          ))
          .stdin(Stdio::piped())
          .stdout(Stdio::null());
        drop(socket);
        cluster.services.push(Service {
          name,
          port,
          child: cmd.spawn()?,
        });
      }
    }
    println!(
      "[readiness] {} APIs, {} workers, 1 scheduler",
      opts.apis, opts.workers
    );
    loop {
      interrupt_point()?;
      cluster.healthy()?;
      if cluster.services.iter().all(|service| ready(service.port)) {
        break;
      }
      ensure!(
        cluster.start.elapsed().as_secs() < u64::from(opts.ready_secs),
        "roles did not become ready"
      );
      thread::sleep(Duration::from_millis(300));
    }
    println!("[ready] {} ms", cluster.start.elapsed().as_millis());
    Ok(cluster)
  }
  pub fn observe(&mut self, cmd: &mut Command, task: &str) -> Result<()> {
    println!("[{task}]");
    let mut child = cmd.spawn()?;
    loop {
      if let Some(status) = child.try_wait()? {
        ensure!(status.success(), "{task} failed; check {task}.json");
        return Ok(());
      }
      if let Err(err) = interrupt_point().and_then(|_| self.healthy()) {
        let _ = child.kill();
        let _ = child.wait();
        return Err(err);
      }
      thread::sleep(Duration::from_millis(200));
    }
  }
  fn track_budget(&mut self, dir: &Path) -> Result<()> {
    let marker = dir.join("measurement.start");
    if self.acceptance_deadline.is_none() && marker.try_exists()? {
      let elapsed = marker.metadata()?.modified()?.elapsed()?;
      self.acceptance_deadline =
        Some(Instant::now() + Duration::from_secs(600).saturating_sub(elapsed));
    }
    Ok(())
  }
  pub fn healthy(&mut self) -> Result<()> {
    if let Some(deadline) = self.acceptance_deadline {
      ensure!(
        deadline.saturating_duration_since(Instant::now()) > Duration::from_secs(3),
        "single-host acceptance deadline reached"
      );
    }
    for service in &mut self.services {
      if let Some(status) = service.child.try_wait()? {
        bail!("{} stopped early: {status}", service.name);
      }
    }
    if self
      .last
      .is_none_or(|t| t.elapsed() >= Duration::from_secs(2))
    {
      self.last = Some(Instant::now());
      let arg = self
        .services
        .iter()
        .map(|s| s.child.id().to_string())
        .collect::<Vec<_>>()
        .join(",");
      if let Ok(output) = Command::new("ps")
        .args(["-p", &arg, "-o", "pid=,rss=,%cpu="])
        .output()
      {
        for line in String::from_utf8_lossy(&output.stdout).lines() {
          let fields = line.split_whitespace().collect::<Vec<_>>();
          if let [pid, rss, cpu] = fields.as_slice()
            && let (Ok(pid), Ok(rss), Ok(cpu)) =
              (pid.parse::<u32>(), rss.parse::<u64>(), cpu.parse::<f64>())
            && let Some(service) = self.services.iter().find(|s| s.child.id() == pid)
          {
            writeln!(
              self.samples,
              "{}",
              json!({"elapsed_ms":self.start.elapsed().as_millis(),"service":service.name,"rss_kib":rss,"cpu_percent":cpu})
            )?;
          }
        }
      }
    }
    Ok(())
  }
}
impl Drop for Cluster {
  fn drop(&mut self) {
    for service in &mut self.services {
      drop(service.child.stdin.take());
    }
    let start = Instant::now();
    for service in &mut self.services {
      while matches!(service.child.try_wait(), Ok(None))
        && start.elapsed() < Duration::from_secs(40)
        && self
          .acceptance_deadline
          .is_none_or(|d| d.saturating_duration_since(Instant::now()) > Duration::from_secs(2))
      {
        thread::sleep(Duration::from_millis(100));
      }
      if !matches!(service.child.try_wait(), Ok(Some(_))) {
        eprintln!("{} exceeded graceful shutdown deadline", service.name);
        let _ = service.child.kill();
        let _ = service.child.wait();
      }
    }
  }
}
fn ready(port: u16) -> bool {
  let timeout = Duration::from_millis(800);
  let Ok(mut stream) = TcpStream::connect_timeout(&(Ipv4Addr::LOCALHOST, port).into(), timeout)
  else {
    return false;
  };
  let _ = stream.set_read_timeout(Some(timeout));
  let mut response = String::new();
  write!(
    stream,
    "GET /readyz HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nConnection: close\r\n\r\n"
  )
  .is_ok()
    && stream.take(16384).read_to_string(&mut response).is_ok()
    && response.starts_with("HTTP/1.1 200 ")
    && response.contains("\"UP\"")
}
const VERIFY_STAGES: [&str; 6] = ["smoke", "race", "resilience", "mixed", "capacity", "sse"];

// Isolate user history and usage between verification stages.
pub fn account_count(opts: &Options) -> Result<u32> {
  let total = if opts.suite == "verify" {
    opts.users * VERIFY_STAGES.len() as u32
  } else {
    opts.users
  };
  ensure!(
    total <= 10000,
    "more than 10000 fixture accounts across all stages"
  );
  Ok(total)
}

pub fn launch_driver(opts: &Options, dir: &Path, cluster: &mut Cluster) -> Result<()> {
  if opts.suite != "verify" {
    return run_stage(opts, dir, cluster, 0, "report.json");
  }
  let mut failures = Vec::new();
  for (index, suite) in VERIFY_STAGES.into_iter().enumerate() {
    interrupt_point()?;
    let mut stage = opts.clone();
    stage.suite = suite.into();
    stage.iterations = if suite == "capacity" { None } else { Some(1) };
    stage.duration_secs = Some(if suite == "sse" { 20 } else { 2 });
    stage.target_rps = Some(2.);
    stage.operation = Some("ordinary".to_string());
    if !matches!(suite, "smoke" | "mixed" | "capacity") {
      stage.ordinary_p95_ms = None;
    }
    if !matches!(suite, "smoke" | "mixed" | "race") {
      stage.qa_first_content_p95_ms = None;
    }
    if let Err(e) = run_stage(
      &stage,
      dir,
      cluster,
      index as u32 * opts.users,
      &format!("report-{suite}.json"),
    ) {
      eprintln!("{suite}: {e:#}");
      failures.push(suite);
    }
  }
  ensure!(
    failures.is_empty(),
    "failed suites: {}",
    failures.join(", ")
  );
  Ok(())
}
fn run_stage(
  opts: &Options,
  dir: &Path,
  cluster: &mut Cluster,
  offset: u32,
  output: &str,
) -> Result<()> {
  interrupt_point()?;
  cluster.healthy()?;
  let urls = cluster
    .services
    .iter()
    .filter(|s| s.name.starts_with("api-"))
    .map(|s| format!("http://127.0.0.1:{}", s.port))
    .collect::<Vec<_>>()
    .join(",");
  let mut cmd = isolated("driver/target/release/p2-driver");
  cmd
    .args([
      "--base-url",
      &urls,
      "--suite",
      &opts.suite,
      "--account-offset",
      &offset.to_string(),
      "--users",
      &opts.users.to_string(),
    ])
    .arg("--manifest")
    .arg(dir.join("accounts.json"))
    .arg("--output")
    .arg(dir.join(output));
  for (key, value) in [
    ("--qa-turns", opts.qa_turns),
    ("--qa-timeout-secs", opts.qa_timeout_secs),
    (
      "--min-samples-per-operation",
      opts.min_samples_per_operation,
    ),
    ("--sse-min-heartbeats", opts.sse_min_heartbeats),
    ("--warmup-secs", opts.warmup_secs),
    ("--duration-secs", opts.duration_secs),
    ("--min-samples", opts.min_samples),
    ("--iterations", opts.iterations),
    ("--timeout-secs", opts.timeout_secs),
  ] {
    if let Some(v) = value {
      cmd.arg(key).arg(v.to_string());
    }
  }
  for (key, value) in [
    ("--ordinary-p95-ms", opts.ordinary_p95_ms),
    ("--qa-first-content-p95-ms", opts.qa_first_content_p95_ms),
    ("--max-error-rate", opts.max_error_rate),
  ] {
    if let Some(v) = value {
      cmd.arg(key).arg(v.to_string());
    }
  }
  if let Some(code) = &opts.expected_qa_failure_code {
    cmd.arg("--expected-qa-failure-code").arg(code);
  }
  if let Some(op) = &opts.operation {
    cmd.arg("--operation").arg(op);
  }
  if let Some(rps) = opts.target_rps {
    cmd.arg("--target-rps").arg(rps.to_string());
  }
  if opts.model_study.is_some() {
    cmd.arg("--capture-delivery");
  }
  println!("[driver] {}", opts.suite);
  let mut child = cmd.spawn()?;
  loop {
    if let Some(status) = child.try_wait()? {
      ensure!(status.success(), "driver returned {status}, check {output}");
      return Ok(());
    }
    let health = interrupt_point().and_then(|_| {
      if opts.single_host() {
        cluster.track_budget(dir)?;
      }
      cluster.healthy()
    });
    if let Err(e) = health {
      let _ = child.kill();
      let _ = child.wait();
      return Err(e);
    }
    thread::sleep(Duration::from_millis(100));
  }
}
