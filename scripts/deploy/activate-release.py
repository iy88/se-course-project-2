#!/usr/bin/python3 -I
"""Install and activate a verified three-role release on the Linux origin."""
from contextlib import contextmanager
from decimal import Decimal, InvalidOperation, localcontext
import fcntl
import filecmp
import grp
import hashlib
import io
import json
import os
from pathlib import Path
import pwd
import re
import select
import shutil
import signal
import socket
import stat
import subprocess
import sys
import tarfile
import tempfile
import time
import zipfile

ROOT = Path("/srv/project2")
CONFIG = Path("/etc/project2")
UNITS_DIR = Path("/etc/systemd/system")
JAVA = "/opt/project2/java/bin/java"
ROUTE = Path("/etc/nginx/project2/active.conf")
PREFLIGHT_JAVA = Path(__file__).resolve().parent / "ReleasePreflight.java"
API_PORT_BASE = 18180
API_BANKS = (("18180", "18181"), ("18182", "18183"))
WORKER_PORT_BASE = 18280
SCHEDULER_PORT = 18380
MAX_INSTANCE_COUNT = 8
SMOKE_IP = "203.0.113.10"
ROLES = ("api", "worker", "scheduler")
ROLE_UNITS = {
    "api": "project2-api@.service",
    "worker": "project2-worker@.service",
    "scheduler": "project2-scheduler@.service",
}
RELEASE_PATTERN = r"[0-9a-f]{40}-[0-9a-f]{16}"
QUEUE_PATTERN = r"project2\.(task|event|dead)\.[A-Za-z0-9._-]+"
ADMISSION_LIMITS = (
    "MODEL_TOKENS_PER_MINUTE", "MODEL_MAX_INFLIGHT",
    "MODEL_SEND_WINDOW_MS", "RERANK_SEND_WINDOW_MS", "EMBEDDING_SEND_WINDOW_MS",
    "RERANK_REQUESTS_PER_MINUTE", "RERANK_TOKENS_PER_MINUTE", "RERANK_MAX_INFLIGHT",
    "EMBEDDING_REQUESTS_PER_MINUTE", "EMBEDDING_INPUT_UNITS_PER_MINUTE", "EMBEDDING_MAX_IN_FLIGHT",
    "QA_GENERATION_MQ_CONSUMER_CONCURRENCY", "QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY",
    "QA_GENERATION_MQ_CONSUMER_PREFETCH", "MODEL_MAX_ATTEMPTS",
    "API_DATABASE_POOL_MAX_SIZE", "WORKER_DATABASE_POOL_MAX_SIZE", "SCHEDULER_DATABASE_POOL_MAX_SIZE",
    "QA_SSE_MAX_CONCURRENT_READS", "QA_GENERATION_MQ_CONNECTION_TIMEOUT_MS",
    "QA_GENERATION_DEADLINE_MS", "QA_GENERATION_RECOVERY_SCAN_LIMIT",
    "QUESTION_ACTIVITY_MQ_CONNECTION_TIMEOUT_MS", "QUESTION_ACTIVITY_MQ_CONSUMER_CONCURRENCY",
    "QUESTION_ACTIVITY_MQ_CONSUMER_PREFETCH", "OUTBOX_PUBLISH_BATCH_SIZE", "OUTBOX_PUBLISH_CONFIRM_TIMEOUT_MS",
    "MODEL_CONNECT_TIMEOUT_MS", "MODEL_FIRST_RESPONSE_TIMEOUT_MS", "MODEL_STREAM_IDLE_TIMEOUT_MS",
    "MODEL_EXECUTION_LEASE_MS", "MODEL_CALL_TIMEOUT_MS", "EMBEDDING_CALL_TIMEOUT_MS",
    "LLM_CONTEXT_LIMIT_TOKENS", "LLM_INPUT_LIMIT_TOKENS", "LLM_THINKING_INPUT_LIMIT_TOKENS",
    "LLM_MAX_OUTPUT_TOKENS", "QA_PLAN_MAX_SUBQUERIES", "QA_PLAN_MAX_INPUT_TOKENS",
    "QA_PLAN_MAX_OUTPUT_TOKENS", "QA_PLAN_TIMEOUT_MS",
    "QA_SSE_HEARTBEAT_SECONDS", "QA_SSE_MAX_PENDING_BYTES", "QA_SSE_CATCHUP_LIMIT",
    "QA_STREAM_BATCH_MAX_MS", "QA_STREAM_BATCH_MAX_BYTES", "QA_STREAM_BATCH_MAX_ITEMS",
    "QA_STREAM_EVENT_RETENTION_SECONDS",
)
CREDIT_LIMITS = ("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT", "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT")
MODEL_RATES = tuple(
    f"APP_LLM_QUOTA_{item}_CREDITS_PER_MILLION_TOKENS" for item in
    ("GENERAL_INPUT", "GENERAL_OUTPUT", "GENERAL_CACHE_HIT", "RERANKER_INPUT", "EMBEDDING_INPUT")
)
RETRIEVAL_RATIOS = ("QA_RERANK_MIN_SCORE", "QA_HISTORY_VECTOR_WEIGHT")
MODEL_IDENTIFIERS = (
    "DASHSCOPE_GENERAL_MODEL", "DASHSCOPE_RERANKER_MODEL", "DASHSCOPE_EMBEDDING_MODEL",
    "MODEL_QUOTA_GROUP", "EMBEDDING_QUOTA_GROUP", "APP_LLM_QUOTA_PRICING_VERSION",
)
SEED_POLICY = (*CREDIT_LIMITS, "APP_LLM_QUOTA_PRICING_VERSION")
MAINTENANCE_REQUIRED = (
    *SEED_POLICY,
    "QA_MQ_SHARD_COUNT",
    "DATABASE_URL", "DATABASE_USERNAME", "DATABASE_PASSWORD",
    "DATABASE_OWNER_USERNAME", "DATABASE_OWNER_PASSWORD",
    "RABBITMQ_HOST", "RABBITMQ_PORT", "RABBITMQ_VHOST", "RABBITMQ_TOPOLOGY_VERSION",
    "RABBITMQ_PUBLISHER_USERNAME", "RABBITMQ_PUBLISHER_PASSWORD",
    "RABBITMQ_CONSUMER_USERNAME", "RABBITMQ_CONSUMER_PASSWORD",
)


def run(*args, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def load_properties(path, keys):
    found = {}
    wanted = set(keys)
    try:
        with Path(path).open(encoding="utf-8") as stream:
            for raw in stream:
                line = raw.strip()
                if not line or line[0] in "#!":
                    continue
                if "=" in line:
                    key, value = line.split("=", 1)
                elif ":" in line:
                    key, value = line.split(":", 1)
                else:
                    parts = line.split(None, 1)
                    key = parts[0]
                    value = parts[1] if len(parts) > 1 else ""
                key = key.strip()
                if key in wanted:
                    found[key] = value.strip()
    except FileNotFoundError as error:
        raise RuntimeError(f"Required configuration file is missing: {Path(path).name}") from error
    return found


def positive_integer(values, name, maximum=2_147_483_647):
    raw = values.get(name, "")
    if not re.fullmatch(r"[0-9]{1,19}", raw) or not 1 <= int(raw) <= maximum:
        raise RuntimeError(f"{name} must be between 1 and {maximum}")
    return int(raw)


def decimal_setting(values, name):
    raw = values.get(name, "")
    try:
        value = Decimal(raw)
    except InvalidOperation as failure:
        raise RuntimeError(f"{name} must be a decimal number") from failure
    if not value.is_finite() or "_" in raw:
        raise RuntimeError(f"{name} must be a finite decimal number")
    return value


def validate_pricing(values):
    for name in (*CREDIT_LIMITS, *MODEL_RATES):
        value = decimal_setting(values, name)
        if name in CREDIT_LIMITS:
            if value <= 0 or value >= 10**26:
                raise RuntimeError(f"{name} must be a positive credit limit")
        elif value < 0 or value >= 10**12:
            raise RuntimeError(f"{name} must be a non-negative credit rate")
        with localcontext() as context:
            context.prec = 38
            if value != value.quantize(Decimal("0.000001")):
                raise RuntimeError(f"{name} must have at most six decimal places")


def validate_qa_settings(values):
    for name in RETRIEVAL_RATIOS:
        if not 0 <= decimal_setting(values, name) <= 1:
            raise RuntimeError(f"{name} must be between 0 and 1")
    if values.get("QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED", "").lower() not in ("true", "false"):
        raise RuntimeError("QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED must be true or false")
    image_bound = "LLM_VERIFIED_IMAGE_TOKEN_BOUND"
    if values["DASHSCOPE_GENERAL_MODEL"] == "qwen3.8-flash":
        if positive_integer(values, image_bound) < 2562:
            raise RuntimeError(f"{image_bound} is below the verified image token bound")
    elif image_bound in values:
        raise RuntimeError(f"{image_bound} requires a verified vision model")
    positive_integer(values, "QA_PLAN_MAX_SUBQUERIES", 8)
    positive_integer(values, "QA_PLAN_TIMEOUT_MS", 120_000)
    if int(values["QA_PLAN_MAX_INPUT_TOKENS"]) + int(values["QA_PLAN_MAX_OUTPUT_TOKENS"]) > int(
            values["LLM_CONTEXT_LIMIT_TOKENS"]):
        raise RuntimeError("QA plan token limits exceed LLM_CONTEXT_LIMIT_TOKENS")


def deployment_settings():
    keys = ("APP_ENV", "API_INSTANCE_COUNT", "WORKER_INSTANCE_COUNT", "QA_MQ_SHARD_COUNT",
            "OUTBOX_RECOVERY_INTERVAL_MS", *ADMISSION_LIMITS, *MODEL_IDENTIFIERS, *CREDIT_LIMITS,
            *MODEL_RATES, *RETRIEVAL_RATIOS, "QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED",
            "LLM_VERIFIED_IMAGE_TOKEN_BOUND")
    values = load_properties(CONFIG / "application.env", keys)
    if values.get("APP_ENV") != "prod":
        raise RuntimeError("application.env must set APP_ENV=prod")
    api_count = positive_integer(values, "API_INSTANCE_COUNT", MAX_INSTANCE_COUNT)
    worker_count = positive_integer(values, "WORKER_INSTANCE_COUNT", MAX_INSTANCE_COUNT)
    positive_integer(values, "QA_MQ_SHARD_COUNT", 256)
    for key in MODEL_IDENTIFIERS:
        if not values.get(key):
            raise RuntimeError(f"{key} is required in application.env")
    if values["DASHSCOPE_GENERAL_MODEL"] == values["DASHSCOPE_RERANKER_MODEL"]:
        raise RuntimeError("Generation and reranking require distinct provider models")
    for key in ADMISSION_LIMITS:
        maximum = 2**63 - 1 if key.endswith(("_TOKENS_PER_MINUTE", "_INPUT_UNITS_PER_MINUTE")) else 2**31 - 1
        positive_integer(values, key, maximum)
    validate_pricing(values)
    validate_qa_settings(values)
    recovery = values.get("OUTBOX_RECOVERY_INTERVAL_MS", "")
    if not re.fullmatch(r"[0-9]{1,10}", recovery) or int(recovery) > 3_600_000:
        raise RuntimeError("OUTBOX_RECOVERY_INTERVAL_MS must be between 0 and 3600000")
    positive_integer(values, "QA_GENERATION_RECOVERY_SCAN_LIMIT", 1000)
    positive_integer(values, "OUTBOX_PUBLISH_BATCH_SIZE", 1000)
    positive_integer(values, "OUTBOX_PUBLISH_CONFIRM_TIMEOUT_MS", 60_000)
    positive_integer(values, "LLM_THINKING_INPUT_LIMIT_TOKENS", int(values["LLM_INPUT_LIMIT_TOKENS"]))
    positive_integer(values, "QA_PLAN_MAX_INPUT_TOKENS", int(values["LLM_INPUT_LIMIT_TOKENS"]))
    positive_integer(values, "QA_PLAN_MAX_OUTPUT_TOKENS", int(values["LLM_MAX_OUTPUT_TOKENS"]))
    if int(values["API_DATABASE_POOL_MAX_SIZE"]) < int(values["QA_SSE_MAX_CONCURRENT_READS"]) + 2:
        raise RuntimeError("QA_SSE_MAX_CONCURRENT_READS must leave two API database connections free")
    if int(values["WORKER_DATABASE_POOL_MAX_SIZE"]) < 2 or int(values["SCHEDULER_DATABASE_POOL_MAX_SIZE"]) < 4:
        raise RuntimeError("Database pool cannot serve the configured runtime role")
    return {
        "api_ports": tuple(str(API_PORT_BASE + index) for index in range(api_count)),
        "worker_ports": tuple(str(WORKER_PORT_BASE + index) for index in range(worker_count)),
        "scheduler_ports": (str(SCHEDULER_PORT),),
    }


def maintenance_settings():
    values = load_properties(CONFIG / "maintenance.env",
                             set(MAINTENANCE_REQUIRED) | {"APP_ENV"})
    for key in MAINTENANCE_REQUIRED:
        if not values.get(key):
            raise RuntimeError(f"{key} is required in maintenance.env")
    if values.get("APP_ENV") != "prod":
        raise RuntimeError("maintenance.env must set APP_ENV=prod")
    application = load_properties(CONFIG / "application.env", ("QA_MQ_SHARD_COUNT", *SEED_POLICY))
    for key in SEED_POLICY:
        if values[key] != application.get(key):
            raise RuntimeError(f"{key} must agree in application.env and maintenance.env")
    if positive_integer(application, "QA_MQ_SHARD_COUNT", 256) != positive_integer(values, "QA_MQ_SHARD_COUNT", 256):
        raise RuntimeError("QA_MQ_SHARD_COUNT must agree in application.env and maintenance.env")


def verify_unit_files():
    for template in ROLE_UNITS.values():
        if not (UNITS_DIR / template).is_file():
            raise RuntimeError(f"Missing systemd unit template: {template}")


def unit_name(role, port):
    return f"project2-{role}@{port}.service"


def unit(action, role, port):
    run("/usr/bin/systemctl", action, unit_name(role, port))


def unit_active(role, port):
    result = subprocess.run(
        ["/usr/bin/systemctl", "is-active", "--quiet", unit_name(role, port)],
        check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return result.returncode == 0


def stop_and_disable(role, port):
    unit("stop", role, port)
    unit("disable", role, port)
    if unit_active(role, port):
        raise RuntimeError(f"Service {unit_name(role, port)} is still active")


def stop_disable_quiet(role, port):
    for action in ("stop", "disable"):
        try:
            unit(action, role, port)
        except Exception:
            pass


PROBE_USER = "project2-probe"
PROBE_ENV = {"PATH": "/usr/bin:/bin", "HOME": "/nonexistent", "LANG": "C.UTF-8"}


def probe_identity():
    account = pwd.getpwnam(PROBE_USER)
    if (not account.pw_uid or not account.pw_gid or
            grp.getgrgid(account.pw_gid).gr_name != PROBE_USER or
            account.pw_uid in {pwd.getpwnam(name).pw_uid for name in ("deploy", "project2", "project2-maintenance")} or
            account.pw_uid == int(os.environ.get("SUDO_UID", "-1"))):
        raise RuntimeError("Invalid release probe account")
    return dict(user=account.pw_uid, group=account.pw_gid, extra_groups=[],
                start_new_session=True, env=PROBE_ENV, umask=0o077, close_fds=True)


def receive_step(process, timeout):
    # Each request is a single short pipe write. Never parse arbitrary shell text.
    if not select.select([process.stdout], [], [], timeout)[0]:
        raise TimeoutError("Release orchestrator timed out")
    message = os.read(process.stdout.fileno(), 80)
    if not message.endswith(b"\n") or message.count(b"\n") != 1:
        raise RuntimeError("Orchestrator exited or sent an invalid request")
    step = message[:-1].decode("ascii")
    if step == "commit" and process.wait(timeout=5) != 0:
        raise RuntimeError("Orchestrator failed before commit")
    return step


@contextmanager
def orchestration(release, ports, rollback, warm=False):
    script = release / "orchestrate.py"
    if not script.is_file() or script.is_symlink():
        raise RuntimeError("Release lacks a compatible orchestrator")
    context = {"protocol": 1, "ports": ports, "rollback": rollback, "warm": warm}
    # Never import release code in this process or pass it the lock or the root environment.
    with subprocess.Popen(
        ["/usr/bin/setpriv", "--no-new-privs", "--", "/usr/bin/python3", "-I", "-B", str(script)],
        cwd=release, stdin=subprocess.PIPE, stdout=subprocess.PIPE, bufsize=0, **probe_identity()
    ) as process:
        try:
            process.stdin.write((json.dumps(context) + "\n").encode())
            first = True

            def request(timeout=15):
                nonlocal first
                if not first:
                    process.stdin.write(b"ok\n")
                first = False
                return receive_step(process, timeout)

            yield request
        finally:
            if process.poll() is None:
                process.kill()


def expect(request, expected, timeout=15):
    if request(timeout) != expected:
        raise RuntimeError(f"Rejected deployment transition: expected {expected}")


def check_endpoint(port, host=None, path=None, allowed=("200",)):
    args = ["/usr/bin/curl", "-q", "-sS", "--noproxy", "*", "--max-time", "3",
            "--max-filesize", "1048576", "-w", "\n%{http_code}"]
    if host:
        args += ["-H", f"Host: {host}", "-H", f"X-Project2-Client-IP: {SMOKE_IP}"]
    url = f"http://127.0.0.1:{port}" + (path or ("/" if host else "/readyz"))
    result = run(*args, url, stdin=subprocess.DEVNULL, capture_output=True, text=True,
                 cwd="/", **probe_identity())
    body, _, code = result.stdout.rpartition("\n")
    if code not in allowed:
        raise RuntimeError(f"Host verification failed for {host or port}{path or '/'}: HTTP {code}")
    if not host and json.loads(body).get("status") != "UP":
        raise RuntimeError(f"Instance {port} is not ready")
    if host and not path and 'id="root"' not in body:
        raise RuntimeError(f"Missing SPA on {host}")


def check_instances(ports):
    for role, group in ports.items():
        for port in group:
            if not unit_active(role, port):
                raise RuntimeError(f"Inactive instance: {unit_name(role, port)}")
            check_endpoint(port)


def check_sites():
    for host in ("kejian.iy88.site", "admin.kejian.iy88.site"):
        check_endpoint("80", host)
    check_endpoint("80", "kejian.iy88.site", "/api/v1/account/session", ("401",))
    check_endpoint("80", "admin.kejian.iy88.site", "/api/v1/admin/accounts", ("401", "403"))


def atomic_write(path, contents):
    fd, name = tempfile.mkstemp(dir=path.parent)
    try:
        with os.fdopen(fd, "w") as stream:
            stream.write(contents)
            os.fchmod(stream.fileno(), 0o644)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(name, path)
        directory = os.open(path.parent, os.O_RDONLY)
        try:
            os.fsync(directory)
        finally:
            os.close(directory)
    finally:
        Path(name).unlink(missing_ok=True)


def reload_nginx():
    run("/usr/sbin/nginx", "-t")
    before = nginx_workers()
    run("/usr/bin/systemctl", "reload", "nginx")
    wait_for_handoff(before)
    return before


def release_ports(route):
    if route is None:
        return {role: () for role in ROLES}
    return {
        "api": tuple(route["api_ports"]),
        "worker": tuple(route["worker_ports"]),
        "scheduler": tuple(route["scheduler_ports"]),
    }


def desired_ports(settings):
    return {
        "api": tuple(settings["api_ports"]),
        "worker": tuple(settings["worker_ports"]),
        "scheduler": tuple(settings["scheduler_ports"]),
    }


def parse_route(route_text):
    lines = route_text.splitlines()
    if not lines:
        raise ValueError("Unrecognized current route; inspect origin state before releasing")
    if lines[0] == "# project2-bootstrap":
        if route_text.startswith("# project2-bootstrap\n"):
            return None
        raise ValueError("Unrecognized current route; inspect origin state before releasing")
    match = re.fullmatch(
        rf"# project2-active ({RELEASE_PATTERN}) api=([0-9,]+) worker=([0-9,]+) scheduler=([0-9,]+)",
        lines[0])
    if match:
        release, api, worker, scheduler = match.groups()
        api_ports = tuple(api.split(","))
        worker_ports = tuple(worker.split(","))
        scheduler_ports = tuple(scheduler.split(","))
        for ports in (api_ports, worker_ports, scheduler_ports):
            if len(set(ports)) != len(ports) or any(
                    not port.isdigit() or not 1 <= int(port) <= 65535 for port in ports):
                raise ValueError("Unrecognized current route; inspect origin state before releasing")
        if (not 1 <= len(api_ports) <= MAX_INSTANCE_COUNT or
                not 1 <= len(worker_ports) <= MAX_INSTANCE_COUNT or
                (api_ports != API_BANKS[1] and
                 api_ports != tuple(str(API_PORT_BASE + i) for i in range(len(api_ports)))) or
                worker_ports != tuple(str(WORKER_PORT_BASE + i) for i in range(len(worker_ports))) or
                scheduler_ports != (str(SCHEDULER_PORT),)):
            raise ValueError("Unrecognized current route; inspect origin state before releasing")
        return {
            "release": release,
            "api_ports": api_ports,
            "worker_ports": worker_ports,
            "scheduler_ports": scheduler_ports,
        }
    raise ValueError("Unrecognized current route; inspect origin state before releasing")


def active_port(route_text):
    route = parse_route(route_text)
    if route is None:
        return None
    return route["api_ports"][0]


def nginx_route(release_id, ports):
    if not re.fullmatch(RELEASE_PATTERN, release_id):
        raise ValueError("Invalid release id")
    api, worker, scheduler = ports["api"], ports["worker"], ports["scheduler"]
    if not api:
        raise ValueError("At least one API port is required")
    servers = "".join(f"    server 127.0.0.1:{port};\n" for port in api)
    return (
        f"# project2-active {release_id} api={','.join(api)} "
        f"worker={','.join(worker)} scheduler={','.join(scheduler)}\n"
        "upstream project2_api {\n"
        f"{servers}"
        "    keepalive 16;\n"
        "}\n"
        "map $server_name $project2_maintenance { default 0; }\n"
        "map $server_name $project2_release_root {\n"
        f"    default {ROOT}/releases/{release_id};\n"
        "}\n"
    )


def extract_payload(archive, target, sha):
    with tarfile.open(archive, "r:gz") as package:
        seen = set()
        for member in package:
            path = Path(member.name)
            if (path.is_absolute() or ".." in path.parts or not path.parts or path in seen
                    or (path.parts[0] not in ("backend", "user-web", "admin-web")
                        and not (member.isfile() and member.name in ("revision", "orchestrate.py")))
                    or not (member.isdir() or member.isfile())):
                raise ValueError(f"Unexpected archive entry: {member.name}")
            seen.add(path)
            package.extract(member, target, filter="data")
    required = ("backend/backend-app.jar", "backend/maintenance.jar",
                "user-web/index.html", "admin-web/index.html", "revision")
    if any(not (target / name).is_file() or (target / name).stat().st_size == 0 for name in required):
        raise ValueError("Release payload is incomplete")
    if (target / "revision").read_text() != sha + "\n":
        raise ValueError("Payload revision mismatch")
    if not (target / "orchestrate.py").is_file() or not (target / "orchestrate.py").stat().st_size:
        raise ValueError("Missing release orchestrator")
    for path in target.rglob("*"):
        path.chmod(0o755 if path.is_dir() else 0o644)
    target.chmod(0o755)


def install(sha, digest, upload):
    release = ROOT / "releases" / f"{sha}-{digest[:16]}"
    with tempfile.TemporaryDirectory(prefix=".incoming-", dir=release.parent) as name:
        scratch = Path(name)
        fd = os.open(upload, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(fd, "rb") as source, (scratch / "release.tar.gz").open("wb") as dest:
            info = os.fstat(source.fileno())
            if not stat.S_ISREG(info.st_mode) or info.st_uid != int(os.environ["SUDO_UID"]):
                raise ValueError("Upload must be a regular file owned by the deploy user")
            shutil.copyfileobj(source, dest)
        with (scratch / "release.tar.gz").open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
                raise ValueError("Upload checksum mismatch")
        if not release.exists():
            payload = scratch / "payload"
            payload.mkdir()
            extract_payload(scratch / "release.tar.gz", payload, sha)
            payload.rename(release)
    return release


def ensure_port_available(port):
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as probe:
        probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            probe.bind(("127.0.0.1", int(port)))
        except OSError as error:
            raise RuntimeError(f"Candidate port {port} is not available") from error


def verify_java():
    for user in ("project2", "project2-maintenance"):
        run("/usr/sbin/runuser", "-u", user, "--", JAVA, "-version", stdin=subprocess.DEVNULL)


def migrate(release):
    run("/usr/sbin/runuser", "-u", "project2-maintenance", "--",
        JAVA, "-jar", str(release / "backend/maintenance.jar"),
        "db", "migrate", f"--env-file={CONFIG}/maintenance.env",
        cwd=release, stdin=subprocess.DEVNULL)


def version_key(value):
    key = []
    for part in re.split(r"[._-]", str(value)):
        key.append((0, int(part)) if part.isdigit() else (1, part))
    return tuple(key)


def migration_metadata(release):
    maintenance = release / "backend/maintenance.jar"
    if not maintenance.is_file():
        raise ValueError("Release maintenance JAR is missing")
    migrations = {}

    def add(script_name, data):
        name = Path(script_name).name
        match = re.fullmatch(r"V([^_]+)__(.+)\.sql", name)
        if not match:
            return
        if name in migrations:
            raise ValueError(f"Duplicate release migration: {name}")
        migrations[name] = {
            "version": match.group(1),
            "script": name,
            "sha256": hashlib.sha256(data).hexdigest(),
        }

    with zipfile.ZipFile(maintenance) as archive:
        for name in archive.namelist():
            if name.startswith("BOOT-INF/lib/database-migrations-") and name.endswith(".jar"):
                with zipfile.ZipFile(io.BytesIO(archive.read(name))) as nested:
                    for entry in nested.namelist():
                        if entry.startswith("db/migration/") and entry.endswith(".sql"):
                            add(entry, nested.read(entry))
            elif name.startswith("BOOT-INF/classes/db/migration/") and name.endswith(".sql"):
                add(name, archive.read(name))
    if not migrations:
        raise ValueError("Release does not contain database migrations")
    return sorted(migrations.values(), key=lambda item: (version_key(item["version"]), item["script"]))


def validate_queue_name(name):
    if not isinstance(name, str) or not re.fullmatch(QUEUE_PATTERN, name):
        raise RuntimeError("Release contract contains an invalid RabbitMQ queue name")
    return name


def load_contract(release):
    path = release / "backend/release-contract.json"
    if not path.is_file():
        raise RuntimeError("Release messaging contract is missing")
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise RuntimeError("Release messaging contract is unreadable") from error
    if not isinstance(value, dict):
        raise RuntimeError("Release messaging contract is invalid")
    protocol = value.get("mqProtocolVersion")
    if isinstance(protocol, bool) or not isinstance(protocol, int) or protocol < 1:
        raise RuntimeError("Release messaging protocol version is invalid")
    coexist = value.get("coexistenceVersion")
    if coexist is not None and (type(coexist) is not int or coexist < 1):
        raise RuntimeError("Invalid coexistence version")
    required = value.get("requiredQueues")
    drain = value.get("drainQueues")
    if not isinstance(required, list) or not isinstance(drain, list):
        raise RuntimeError("Release messaging queue contract is invalid")
    return {
        "mqProtocolVersion": protocol,
        "coexistenceVersion": coexist,
        "requiredQueues": [validate_queue_name(name) for name in required],
        "drainQueues": [validate_queue_name(name) for name in drain],
    }


def verify_forward_migrations(previous, candidate):
    candidate_by_script = {item["script"]: item for item in candidate}
    for old in previous:
        current = candidate_by_script.get(old["script"])
        if current is None or current["sha256"] != old["sha256"]:
            raise RuntimeError("Candidate database migrations are incompatible with the active release")
    if version_key(candidate[-1]["version"]) < version_key(previous[-1]["version"]):
        raise RuntimeError("Candidate database migrations are older than the active release")


def probe_release(release, queues):
    queues = sorted(validate_queue_name(name) for name in queues)
    if not PREFLIGHT_JAVA.is_file():
        raise RuntimeError("Release preflight helper is missing")
    maintenance = release / "backend/maintenance.jar"
    if not maintenance.is_file():
        raise ValueError("Release maintenance JAR is missing")
    prefixes = ("postgresql-", "amqp-client-", "slf4j-api-", "slf4j-simple-", "slf4j-nop-",
                "netty-", "micrometer-", "metrics-core-")
    selected = []
    with zipfile.ZipFile(maintenance) as archive:
        for name in archive.namelist():
            base = Path(name).name
            if name.startswith("BOOT-INF/lib/") and base.endswith(".jar") and base.startswith(prefixes):
                selected.append((base, archive.read(name)))
    if not (any(base.startswith("postgresql-") for base, _ in selected)
            and any(base.startswith("amqp-client-") for base, _ in selected)
            and any(base.startswith("slf4j-api-") for base, _ in selected)):
        raise RuntimeError("Release maintenance archive is missing preflight libraries")
    with tempfile.TemporaryDirectory(prefix="project2-preflight-") as name:
        scratch = Path(name)
        os.chmod(scratch, 0o755)
        libraries = []
        for base, data in selected:
            target = scratch / base
            target.write_bytes(data)
            target.chmod(0o644)
            libraries.append(target)
        command = (
            "/usr/sbin/runuser", "-u", "project2-maintenance", "--", JAVA,
            "--class-path", os.pathsep.join(str(path) for path in libraries),
            str(PREFLIGHT_JAVA), str(CONFIG / "maintenance.env"), ",".join(queues),
        )
        try:
            result = run(*command, capture_output=True, text=True, cwd=release)
        except subprocess.CalledProcessError as error:
            raise RuntimeError("Release compatibility preflight failed") from error
    lines = [line for line in result.stdout.splitlines() if line.strip()]
    if not lines:
        raise RuntimeError("Release preflight returned no result")
    try:
        probe = json.loads(lines[-1])
    except ValueError as error:
        raise RuntimeError("Release preflight returned invalid output") from error
    if not isinstance(probe, dict):
        raise RuntimeError("Release preflight returned invalid output")
    return probe


def validate_probe_db(probe, migrations, require_exact=False):
    if probe.get("initialized") is not True:
        raise RuntimeError("Database is not initialized; run maintenance db init")
    applied = probe.get("applied")
    if not isinstance(applied, list) or not applied:
        raise RuntimeError("Database migration history is empty or invalid")
    applied_scripts = set()
    for item in applied:
        if not isinstance(item, dict) or not isinstance(item.get("script"), str):
            raise RuntimeError("Database migration history is invalid")
        if item.get("success") is not True:
            raise RuntimeError("Database migration history contains a failed migration")
        applied_scripts.add(item["script"])
    migration_scripts = {item["script"] for item in migrations}
    if require_exact:
        if applied_scripts != migration_scripts:
            raise RuntimeError("Database schema is not compatible with the rollback target; use a forward fix")
    elif not applied_scripts <= migration_scripts:
        raise RuntimeError("Candidate release is missing applied database migrations")
    highest_applied = max(applied, key=lambda item: version_key(str(item.get("version") or "0")))
    highest_release = migrations[-1]
    if version_key(str(highest_applied.get("version") or "0")) > version_key(highest_release["version"]):
        raise RuntimeError("Candidate release database migrations are older than the database")
    return highest_release["version"]


def validate_probe_mq(probe, contract, queues, require_empty=()):
    if probe.get("gateState") != "OPEN":
        raise RuntimeError("Async runtime gate is not open")
    if probe.get("mqAccounts") is not True:
        raise RuntimeError("RabbitMQ runtime accounts are not usable")
    topology = probe.get("topologyVersion")
    if not isinstance(topology, str) or not topology.strip():
        raise RuntimeError("RabbitMQ topology version is unavailable")
    observed = probe.get("queues")
    if not isinstance(observed, dict):
        raise RuntimeError("RabbitMQ topology preflight returned invalid queue state")
    for name in queues:
        state = observed.get(name)
        if not isinstance(state, dict) or state.get("exists") is not True:
            raise RuntimeError(f"Required RabbitMQ queue is missing or inaccessible: {name}")
    for name in require_empty:
        state = observed.get(name)
        if not isinstance(state, dict) or state.get("exists") is not True or state.get("nonEmpty") is not False:
            raise RuntimeError(f"RabbitMQ queue still has in-flight work for rollback: {name}")
    return topology


def load_state():
    path = ROOT / "release-state.json"
    if not path.exists():
        return {"active": None, "releases": {}}
    try:
        state = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise RuntimeError("Deployment state is unreadable; inspect origin state") from error
    if (not isinstance(state, dict) or not isinstance(state.get("releases"), dict)
            or not isinstance(state.get("active"), dict)):
        raise RuntimeError("Deployment state is invalid; inspect origin state")
    return state


def active_metadata(state, route):
    active = state["active"]
    name = active.get("release") if active else None
    if (not isinstance(name, str) or not re.fullmatch(RELEASE_PATTERN, name)
            or state["releases"].get(name) != active
            or route is not None and name != route["release"]):
        raise RuntimeError("Deployment state does not match the active route; inspect origin state")
    topology = active.get("topologyVersion")
    if not isinstance(topology, str) or not topology.strip():
        raise RuntimeError("Active release topology version is unavailable")
    return active


def save_state(state):
    atomic_write(ROOT / "release-state.json", json.dumps(state, indent=2, sort_keys=True) + "\n")


def release_metadata(release, contract, schema_version, topology_version, ports):
    metadata = {
        "release": release.name,
        "schemaVersion": schema_version,
        "mqProtocolVersion": contract["mqProtocolVersion"],
        "topologyVersion": topology_version,
        "apiPorts": list(ports["api"]),
        "workerPorts": list(ports["worker"]),
        "schedulerPorts": list(ports["scheduler"]),
        "activatedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
    }
    return metadata


def preflight_activation(release, old, settings):
    maintenance_settings()
    migrations = migration_metadata(release)
    contract = load_contract(release)
    state = load_state()
    if old is not None:
        old_release = ROOT / "releases" / old["release"]
        if not old_release.is_dir():
            raise RuntimeError("Active release directory is missing; inspect origin state")
        old_migrations = migration_metadata(old_release)
        old_contract = load_contract(old_release)
        verify_forward_migrations(old_migrations, migrations)
        if old_contract["mqProtocolVersion"] != contract["mqProtocolVersion"]:
            raise RuntimeError("MQ protocol version is incompatible with the active release")
        active = active_metadata(state, old)
        if active.get("mqProtocolVersion") != contract["mqProtocolVersion"]:
            raise RuntimeError("MQ protocol version is incompatible with the deployment state")
    elif state["active"] is not None:
        raise RuntimeError("Initial deployment requires a fresh release state")
    queues = sorted(set(contract["requiredQueues"]) | set(contract["drainQueues"]))
    probe = probe_release(release, queues)
    schema_version = validate_probe_db(probe, migrations, require_exact=False)
    topology_version = validate_probe_mq(probe, contract, queues, require_empty=())
    warm = (old is not None and old["release"] != release.name
            and old["api_ports"] in API_BANKS and settings["api_ports"] == API_BANKS[0]
            and old["worker_ports"] == settings["worker_ports"]
            and contract["coexistenceVersion"] is not None and contract == old_contract
            and migrations == old_migrations and active["topologyVersion"] == topology_version
            and active.get("schemaVersion") == schema_version
            and all(active.get(role + "Ports") == list(old[role + "_ports"]) for role in ROLES)
            and {m["script"] for m in probe["applied"]} == {m["script"] for m in migrations})
    return {
        "warm": warm,
        "migrations": migrations,
        "contract": contract,
        "probe": probe,
        "schemaVersion": schema_version,
        "topologyVersion": topology_version,
    }


def update_slot(port, release):
    slot = ROOT / "slots" / port
    next_slot = slot.with_suffix(".next")
    next_slot.unlink(missing_ok=True)
    next_slot.symlink_to(release, target_is_directory=True)
    os.replace(next_slot, slot)


def start_instances(request, ports):
    pending = {f"start {role} {port}": (role, port)
               for role in ports for port in ports[role]}
    while pending:
        action = request()
        if action not in pending:
            raise RuntimeError("Unexpected or repeated role/port request")
        unit("start", *pending.pop(action))


@contextmanager
def switch_release(release, old, ports, verify_rollback=None):
    # The host controls the state machine. The child can only request the next
    # legal step or abort, and selects start order within the validated port set.
    restoring = verify_rollback is not None
    maintenance = (CONFIG / "maintenance-nginx.conf").read_text()
    previous = ROUTE.read_text()
    old_ports = release_ports(old)
    with orchestration(release, ports, restoring) as request:
        expect(request, "maintenance")
        if not restoring and old is not None:
            atomic_write(ROOT / "recovery.conf", previous)
        try:
            atomic_write(ROUTE, maintenance)
            reload_nginx()
            expect(request, "stop")
            for role in ROLES:
                for port in sorted(set(old_ports[role]) | set(ports[role]), key=int):
                    stop_and_disable(role, port)
            expect(request, "verify" if restoring else "migrate")
            for role in ROLES:
                for port in ports[role]:
                    ensure_port_available(port)
            if restoring:
                verify_rollback()
            else:
                migrate(release)
            for role in ROLES:
                for port in ports[role]:
                    update_slot(port, release)
            start_instances(request, ports)
            expect(request, "switch", 300)
            check_instances(ports)
            atomic_write(ROUTE, nginx_route(release.name, ports))
            reload_nginx()
            expect(request, "commit", 90)
            check_sites()
            for role in ROLES:
                for port in ports[role]:
                    unit("enable", role, port)
            yield
        except BaseException:
            try:
                atomic_write(ROUTE, maintenance)
                reload_nginx()
            except Exception:
                print("URGENT: maintenance reload failed, check Nginx", file=sys.stderr)
            for role in ROLES:
                for port in ports[role]:
                    stop_disable_quiet(role, port)
            print("Release failed. Check maintenance, data and recovery state before retrying.",
                  file=sys.stderr)
            raise


# Rsbuild emits hashes in the basename. Never share HTML, manifests, source
# maps, service workers, or files between sites. Only root owns these trees.
STATIC_ASSET = re.compile(
    r"(?:js|css|font|image)/(?:[\w-]+/)*[\w.-]+\.[a-f0-9]{10}\."
    r"(?:js|css|woff2?|ttf|webp|png|jpe?g|gif|avif|svg|ico)"
)


def preserve_assets(source, target):
    for app in ("user-web", "admin-web"):
        origin = source / app / "static"
        dest = target / app / "static"
        for path in origin.rglob("*"):
            relative = path.relative_to(origin)
            if not STATIC_ASSET.fullmatch(relative.as_posix()) or not path.is_file():
                continue
            if path.stem.split(".")[0].lower() in ("sw", "service-worker"):
                continue
            out = dest / relative
            if (path.is_symlink() or path.resolve() != path or out.resolve() != out):
                raise RuntimeError("Unsafe static asset path")
            if out.exists():
                if not out.is_file() or not filecmp.cmp(path, out, shallow=False):
                    raise RuntimeError(f"Conflicting static asset in {app}: {relative}")
                continue
            for parent in reversed(relative.parents):
                directory = dest / parent
                if not directory.exists():
                    directory.mkdir()
                    directory.chmod(0o755)
            os.link(path, out)


def wait_for_route(release):
    # A previous worker can return a valid but stale SPA. A per-attempt file
    # distinguishes both the release and this reload without changing nginx.conf.
    for host, app in (("kejian.iy88.site", "user-web"), ("admin.kejian.iy88.site", "admin-web")):
        with tempfile.NamedTemporaryFile(dir=release / app, suffix=".txt") as marker:
            name = Path(marker.name).name
            marker.write(name.encode())
            marker.flush()
            os.fchmod(marker.fileno(), 0o644)
            deadline = time.monotonic() + 5
            while time.monotonic() < deadline:
                result = run("/usr/bin/curl", "-q", "-sS", "--noproxy", "*", "--max-time", "2",
                             "--max-filesize", "1048576", "-H", f"Host: {host}",
                             "-H", f"X-Project2-Client-IP: {SMOKE_IP}", "-w", "\n%{http_code}",
                             f"http://127.0.0.1/{name}", stdin=subprocess.DEVNULL, cwd="/",
                             capture_output=True, text=True, **probe_identity())
                body, _, status = result.stdout.rpartition("\n")
                if status == "200" and body == name:
                    break
                if status not in ("200", "404"):
                    raise RuntimeError(f"Unexpected HTTP {status} while switching {host}")
                time.sleep(0.2)
            else:
                raise TimeoutError(f"Nginx did not serve the selected release on {host}")


def api_connections(ports):
    query = "( " + " or ".join(f"sport = :{port}" for port in ports) + " )"
    return bool(run("/usr/bin/ss", "-Htn", "state", "established", query,
                    capture_output=True, timeout=5).stdout.strip())


def nginx_master():
    pid = int(run("/usr/bin/systemctl", "show", "nginx", "-p", "MainPID", "--value",
                  capture_output=True, text=True, timeout=5).stdout.strip())
    if pid <= 1:
        raise RuntimeError("No live Nginx master")
    return pid


def nginx_workers():
    master = nginx_master()
    output = run("/usr/bin/pgrep", "-P", str(master), "-f", "^nginx: worker process",
                 capture_output=True, text=True, timeout=5).stdout
    workers = frozenset(int(pid) for pid in output.split())
    if not workers:
        raise RuntimeError("No observable Nginx workers")
    return master, workers


def retiring_workers(master):
    result = subprocess.run(
        ["/usr/bin/pgrep", "-P", str(master), "-f", "^nginx: worker process is shutting down"],
        capture_output=True, text=True, timeout=5)
    if result.returncode == 1:
        return frozenset()
    result.check_returncode()
    return frozenset(int(pid) for pid in result.stdout.split())


def wait_for_handoff(before):
    # New and old workers briefly accept in parallel. A single successful
    # request to the new root cannot establish that every new request will.
    deadline = time.monotonic() + 10
    while time.monotonic() < deadline:
        master, workers = nginx_workers()
        if master != before[0]:
            raise RuntimeError("Nginx master changed during reload")
        retiring = retiring_workers(master)
        accepting = workers - retiring
        if accepting and not (accepting & before[1]):
            return
        time.sleep(0.1)
    raise TimeoutError("Nginx worker handoff did not complete")


def drain_api(ports, before):
    # Until pre-reload workers exit they can still forward buffered bodies to
    # the old upstream, even when no TCP connection to that API exists yet.
    deadline = time.monotonic() + 300
    quiet = 0
    while time.monotonic() < deadline:
        master, workers = nginx_workers()
        if master != before[0]:
            raise RuntimeError("Nginx master changed while draining. Inspect both API banks.")
        busy = bool(before[1] & workers) or api_connections(ports)
        quiet = 0 if busy else quiet + 1
        if quiet >= 3:
            return
        time.sleep(1)
    raise TimeoutError("API drain timed out. Both API banks retained. Inspect recovery state.")


def restore_background(old_release, background):
    for role in ("scheduler", "worker"):
        for port in background[role]:
            stop_and_disable(role, port)
    for role, ports in background.items():
        for port in ports:
            update_slot(port, old_release)
            unit("start", role, port)
            unit("enable", role, port)
    deadline = time.monotonic() + 120
    while True:
        try:
            check_instances(background)
            return
        except (RuntimeError, ValueError, subprocess.CalledProcessError):
            if time.monotonic() >= deadline:
                raise
            time.sleep(2)


@contextmanager
def warm_switch(release, old, ports):
    old_release = ROOT / "releases" / old["release"]
    old_ports = release_ports(old)
    background = {role: ports[role] for role in ("worker", "scheduler")}
    previous = ROUTE.read_text()
    saved = {path: path.read_text() if path.exists() else None
             for path in (ROOT / "previous.conf", ROOT / "release-state.json")}
    recovery = ROOT / "recovery.conf"
    pending = ROOT / "warm-pending"
    check_instances(old_ports)
    for role, group in old_ports.items():
        for port in group:
            if (ROOT / "slots" / port).resolve(strict=True) != old_release.resolve(strict=True):
                raise RuntimeError("Active slot does not match release")
    for port in ports["api"]:
        if unit_active("api", port):
            raise RuntimeError("Standby API is already active")
        ensure_port_available(port)
    api_connections(old_ports["api"])
    switched = handover = False
    with orchestration(release, ports, False, warm=True) as request:
        expect(request, "warm")
        atomic_write(pending, release.name + "\n")
        atomic_write(recovery, previous)
        try:
            expect(request, "migrate")
            migrate(release)
            for port in ports["api"]:
                update_slot(port, release)
            start_instances(request, {"api": ports["api"]})
            expect(request, "switch", 300)
            check_instances({"api": ports["api"]})
            preserve_assets(old_release, release)
            switched = True
            atomic_write(ROUTE, nginx_route(release.name, ports))
            previous_workers = reload_nginx()
            wait_for_route(release)
            expect(request, "handover", 90)
            check_sites()
            handover = True
            for role in ("scheduler", "worker"):
                for port in background[role]:
                    stop_and_disable(role, port)
                    ensure_port_available(port)
                    update_slot(port, release)
            start_instances(request, background)
            expect(request, "commit", 300)
            check_instances(ports)
            check_sites()
            for role, group in ports.items():
                for port in group:
                    unit("enable", role, port)
            yield
        except BaseException:
            # Do not stop a potentially routed API if the reverse reload fails.
            if switched:
                preserve_assets(release, old_release)
                atomic_write(ROUTE, previous)
                candidate_workers = reload_nginx()
                wait_for_route(old_release)
            if handover:
                restore_background(old_release, background)
            if switched:
                drain_api(ports["api"], candidate_workers)
            for port in ports["api"]:
                stop_and_disable("api", port)
            for path, data in saved.items():
                if data is None:
                    path.unlink(missing_ok=True)
                else:
                    atomic_write(path, data)
            recovery.unlink()
            pending.unlink()
            print("Warm deployment failed. Previous route retained.", file=sys.stderr)
            raise
    # State is committed. A drain failure must not undo a healthy new release.
    for port in old_ports["api"]:
        unit("disable", "api", port)
    print("Candidate serving. Draining previous API connections.", flush=True)
    drain_api(old_ports["api"], previous_workers)
    for port in old_ports["api"]:
        stop_and_disable("api", port)
    recovery.unlink()
    pending.unlink()


def activate(sha, digest, upload):
    if (ROOT / "warm-pending").exists():
        raise RuntimeError("Interrupted API handover. Inspect both API banks before releasing.")
    previous = ROUTE.read_text()
    old = parse_route(previous)
    recovery = ROOT / "recovery.conf"
    if recovery.exists():
        raise RuntimeError(
            "Maintenance mode follows a failed activation; restore matching data "
            "and the saved route in recovery.conf before releasing again"
        )
    settings = deployment_settings()
    release = ROOT / "releases" / f"{sha}-{digest[:16]}"
    desired = desired_ports(settings)
    if old is not None and old["release"] == release.name:
        old_ports = release_ports(old)
        if old_ports["api"] == API_BANKS[1] and desired["api"] == API_BANKS[0]:
            desired["api"] = API_BANKS[1]
        if old_ports == desired:
            active_metadata(load_state(), old)
            print(f"{sha} is already active")
            return
    verify_unit_files()
    verify_java()
    release = install(sha, digest, upload)
    info = preflight_activation(release, old, settings)
    new_ports = desired
    if info["warm"]:
        new_ports["api"] = API_BANKS[1] if old["api_ports"] == API_BANKS[0] else API_BANKS[0]
        print(f"Warm API deployment on {new_ports['api']}", flush=True)
        switch = warm_switch
    else:
        print("Maintenance deployment", flush=True)
        switch = switch_release
    with switch(release, old, new_ports):
        atomic_write(ROOT / "previous.conf", previous)
        metadata = release_metadata(release, info["contract"], info["schemaVersion"],
                                    info["topologyVersion"], new_ports)
        state = load_state()
        state["releases"][release.name] = metadata
        state["active"] = metadata
        save_state(state)
    recovery.unlink(missing_ok=True)
    print(f"Activated {sha} with API {','.join(new_ports['api'])}, "
          f"worker {','.join(new_ports['worker'])}, scheduler {','.join(new_ports['scheduler'])}.")


def rollback():
    if (ROOT / "warm-pending").exists():
        raise RuntimeError("Interrupted API handover. Inspect both API banks before rollback.")
    recovery = ROOT / "recovery.conf"
    previous_path = ROOT / "previous.conf"
    source = recovery if recovery.exists() else previous_path
    if not source.exists():
        raise RuntimeError("No saved route is available for rollback")
    target_text = source.read_text()
    target = parse_route(target_text)
    if target is None:
        raise RuntimeError("Saved rollback route is maintenance mode")
    release = ROOT / "releases" / target["release"]
    if not release.is_dir():
        raise RuntimeError("Rollback release files are missing")
    verify_unit_files()
    verify_java()
    maintenance_settings()
    target_migrations = migration_metadata(release)
    target_contract = load_contract(release)
    state = load_state()
    target_meta = state["releases"].get(target["release"])
    if not isinstance(target_meta, dict) or target_meta.get("release") != target["release"]:
        raise RuntimeError("Rollback target metadata is missing or inconsistent")
    expected_topology = target_meta.get("topologyVersion")
    if not isinstance(expected_topology, str) or not expected_topology.strip():
        raise RuntimeError("Rollback topology version is unavailable")
    current_text = ROUTE.read_text()
    current = parse_route(current_text)
    active_meta = active_metadata(state, current)
    current_contract = None
    protocol = target_contract["mqProtocolVersion"]
    if target_meta.get("mqProtocolVersion") != protocol or active_meta.get("mqProtocolVersion") != protocol:
        raise RuntimeError("MQ protocol version is incompatible with the rollback target")
    if active_meta["release"] != target["release"]:
        current_dir = ROOT / "releases" / active_meta["release"]
        current_contract = load_contract(current_dir)
        if current_contract["mqProtocolVersion"] != protocol:
            raise RuntimeError("MQ protocol version is incompatible with the rollback target")
    drain_queues = set(target_contract["drainQueues"])
    required_queues = set(target_contract["requiredQueues"]) | set(target_contract["drainQueues"])
    if current_contract is not None:
        drain_queues.update(current_contract["drainQueues"])
        required_queues.update(current_contract["requiredQueues"])
        required_queues.update(current_contract["drainQueues"])
    inspect_queues = sorted(required_queues | drain_queues)
    drain_sorted = sorted(drain_queues)

    def verify_live():
        probe = probe_release(release, inspect_queues)
        validate_probe_db(probe, target_migrations, require_exact=True)
        topology = validate_probe_mq(probe, target_contract, inspect_queues,
                                     require_empty=drain_sorted)
        if topology != expected_topology:
            raise RuntimeError("MQ topology version is incompatible with the rollback target")
        return probe, topology

    _, topology = verify_live()
    target_ports = release_ports(target)
    if current is not None and current["release"] != release.name:
        preserve_assets(ROOT / "releases" / current["release"], release)
    with switch_release(release, current, target_ports, verify_live):
        metadata = release_metadata(release, target_contract, target_migrations[-1]["version"],
                                    topology, target_ports)
        if target_meta.get("sha"):
            metadata["sha"] = target_meta["sha"]
        if target_meta.get("digest"):
            metadata["digest"] = target_meta["digest"]
        state["releases"][target["release"]] = metadata
        state["active"] = metadata
        save_state(state)
        if current is not None:
            atomic_write(previous_path, current_text)
        recovery.unlink(missing_ok=True)
    print(f"Rolled back to {target['release']} from {source.name}.")


def main(args):
    if list(args) == ["rollback"]:
        if os.environ.get("SUDO_USER") == "deploy":
            raise PermissionError("Rollback requires an operator")
        with (ROOT / "release.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            rollback()
        return
    if len(args) != 3:
        raise ValueError("Invalid release arguments")
    sha, digest, upload = args
    if (not re.fullmatch(r"[0-9a-f]{40}", sha) or not re.fullmatch(r"[0-9a-f]{64}", digest)
            or not re.fullmatch(r"/srv/project2/incoming/release\.[a-zA-Z0-9]{8}", upload)):
        raise ValueError("Invalid release arguments")
    with (ROOT / "release.lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        activate(sha, digest, Path(upload))


def interrupted(number, _frame):
    raise InterruptedError(f"Received signal {number}")


if __name__ == "__main__":
    os.chdir("/")
    os.environ["PATH"] = "/usr/sbin:/usr/bin:/sbin:/bin"
    for signum in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(signum, interrupted)
    main(sys.argv[1:])
