#!/usr/bin/python3
"""Install and activate a verified three-role release on the Linux origin."""
import fcntl
import hashlib
import io
import json
import os
from pathlib import Path
import re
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
HEALTH_PATH = "/readyz"
PREFLIGHT_JAVA = Path(__file__).resolve().parent / "ReleasePreflight.java"
API_PORT_BASE = 18180
WORKER_PORT_BASE = 18280
SCHEDULER_PORT = 18380
MAX_INSTANCE_COUNT = 8
DEFAULT_INSTANCE_COUNT = 2
SMOKE_IP = "203.0.113.10"
ROLES = ("api", "worker", "scheduler")
ROLE_UNITS = {
    "api": "project2-api@.service",
    "worker": "project2-worker@.service",
    "scheduler": "project2-scheduler@.service",
}
RELEASE_PATTERN = r"[0-9a-f]{40}-[0-9a-f]{16}"
QUEUE_PATTERN = r"project2\.(task|event|dead)\.[A-Za-z0-9._-]+"
MAINTENANCE_REQUIRED = (
    "DATABASE_URL", "DATABASE_USERNAME", "DATABASE_PASSWORD",
    "DATABASE_OWNER_USERNAME", "DATABASE_OWNER_PASSWORD",
    "RABBITMQ_HOST", "RABBITMQ_PORT", "RABBITMQ_VHOST", "RABBITMQ_TOPOLOGY_VERSION",
    "RABBITMQ_PUBLISHER_USERNAME", "RABBITMQ_PUBLISHER_PASSWORD",
    "RABBITMQ_CONSUMER_USERNAME", "RABBITMQ_CONSUMER_PASSWORD",
)
DEFAULT_DRAIN_QUEUES = (
    "project2.task.runtime.recover",
    "project2.task.statistics.material-open",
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


def parse_instance_count(raw, name):
    if raw is None or raw == "":
        return DEFAULT_INSTANCE_COUNT
    try:
        value = int(raw)
    except ValueError as error:
        raise RuntimeError(f"{name} must be an integer") from error
    if value < 1 or value > MAX_INSTANCE_COUNT:
        raise RuntimeError(f"{name} must be between 1 and {MAX_INSTANCE_COUNT}")
    return value


def deployment_settings():
    values = load_properties(CONFIG / "application.env",
                             ("APP_ENV", "API_INSTANCE_COUNT", "WORKER_INSTANCE_COUNT"))
    if values.get("APP_ENV") != "prod":
        raise RuntimeError("application.env must set APP_ENV=prod")
    api_count = parse_instance_count(values.get("API_INSTANCE_COUNT"), "API_INSTANCE_COUNT")
    worker_count = parse_instance_count(values.get("WORKER_INSTANCE_COUNT"), "WORKER_INSTANCE_COUNT")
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
    return {"topology_version": values["RABBITMQ_TOPOLOGY_VERSION"]}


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


def health(port):
    for _ in range(30):
        try:
            result = run("curl", "-fsS", "--noproxy", "*", "--max-time", "2",
                         f"http://127.0.0.1:{port}{HEALTH_PATH}",
                         capture_output=True, text=True)
            if json.loads(result.stdout).get("status") == "UP":
                return
        except (subprocess.CalledProcessError, ValueError):
            pass
        time.sleep(2)
    raise RuntimeError(f"Application on port {port} did not become healthy")


def http_get(path, host):
    result = run("curl", "-sS", "--noproxy", "*", "--max-time", "5",
                 "-H", f"Host: {host}", "-H", f"X-Project2-Client-IP: {SMOKE_IP}",
                 "-w", "\n%{http_code}", f"http://127.0.0.1{path}",
                 capture_output=True, text=True)
    body, _, status = result.stdout.rpartition("\n")
    try:
        code = int(status.strip())
    except ValueError as error:
        raise RuntimeError("Nginx smoke returned an invalid response") from error
    return code, body


def smoke(release, ports):
    checks = (
        ("kejian.iy88.site", ("/", "/courses")),
        ("admin.kejian.iy88.site", ("/", "/accounts")),
    )
    for host, paths in checks:
        for path in paths:
            code, body = http_get(path, host)
            if code != 200 or 'id="root"' not in body:
                raise RuntimeError(f"Nginx smoke failed for {host}{path}: HTTP {code}")
    code, _ = http_get("/api/v1/account/session", "kejian.iy88.site")
    if code != 401:
        raise RuntimeError(f"User API smoke expected 401, received HTTP {code}")
    code, _ = http_get("/api/v1/admin/accounts", "admin.kejian.iy88.site")
    if code not in (401, 403):
        raise RuntimeError(f"Admin API smoke expected authentication rejection, received HTTP {code}")
    if (release / "user-web" / "sw.js").is_file():
        code, _ = http_get("/sw.js", "kejian.iy88.site")
        if code != 200:
            raise RuntimeError(f"User PWA smoke expected HTTP 200, received {code}")
        if not (release / "admin-web" / "sw.js").is_file():
            code, _ = http_get("/sw.js", "admin.kejian.iy88.site")
            if code != 404:
                raise RuntimeError(f"Admin PWA isolation smoke expected HTTP 404, received {code}")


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
    run("/usr/bin/systemctl", "reload", "nginx")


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
        if not api_ports or len(scheduler_ports) != 1:
            raise ValueError("Unrecognized current route; inspect origin state before releasing")
        return {
            "release": release,
            "api_ports": api_ports,
            "worker_ports": worker_ports,
            "scheduler_ports": scheduler_ports,
            "legacy": False,
        }
    legacy = re.fullmatch(rf"# project2-active ([0-9]+) ({RELEASE_PATTERN})", lines[0])
    if legacy:
        port, release = legacy.groups()
        if not 1 <= int(port) <= 65535:
            raise ValueError("Unrecognized current route; inspect origin state before releasing")
        return {
            "release": release,
            "api_ports": (port,),
            "worker_ports": (),
            "scheduler_ports": (),
            "legacy": True,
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
    if "api_ports" in ports:
        api, worker, scheduler = ports["api_ports"], ports["worker_ports"], ports["scheduler_ports"]
    else:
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
                    or path.parts[0] not in ("revision", "backend", "user-web", "admin-web")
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
    default = {
        "mqProtocolVersion": 1,
        "requiredQueues": [],
        "drainQueues": list(DEFAULT_DRAIN_QUEUES),
    }
    if not path.is_file():
        return default
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise RuntimeError("Release messaging contract is unreadable") from error
    if not isinstance(value, dict):
        raise RuntimeError("Release messaging contract is invalid")
    protocol = value.get("mqProtocolVersion")
    if isinstance(protocol, bool) or not isinstance(protocol, int) or protocol < 1:
        raise RuntimeError("Release messaging protocol version is invalid")
    required = value.get("requiredQueues")
    drain = value.get("drainQueues")
    if not isinstance(required, list) or not isinstance(drain, list):
        raise RuntimeError("Release messaging queue contract is invalid")
    return {
        "mqProtocolVersion": protocol,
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
    if not isinstance(topology, str) or not topology:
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
    if not isinstance(state, dict) or not isinstance(state.get("releases", {}), dict):
        raise RuntimeError("Deployment state is invalid; inspect origin state")
    state.setdefault("active", None)
    state.setdefault("releases", {})
    return state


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
        active = state.get("active")
        if active is not None:
            if active.get("release") != old["release"]:
                raise RuntimeError("Deployment state does not match the active route; inspect origin state")
            if active.get("mqProtocolVersion") not in (None, contract["mqProtocolVersion"]):
                raise RuntimeError("MQ protocol version is incompatible with the deployment state")
    queues = sorted(set(contract["requiredQueues"]) | set(contract["drainQueues"]))
    probe = probe_release(release, queues)
    schema_version = validate_probe_db(probe, migrations, require_exact=False)
    topology_version = validate_probe_mq(probe, contract, queues, require_empty=())
    return {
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


def activate(sha, digest, upload):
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
    if old is not None and old["release"] == release.name and not old["legacy"]:
        old_ports = release_ports(old)
        if old_ports == desired:
            print(f"{sha} is already active")
            return
    verify_unit_files()
    verify_java()
    release = install(sha, digest, upload)
    info = preflight_activation(release, old, settings)
    maintenance_text = (CONFIG / "maintenance-nginx.conf").read_text()
    if old is not None:
        atomic_write(recovery, previous)
    atomic_write(ROUTE, maintenance_text)
    reload_nginx()
    old_ports = release_ports(old)
    new_ports = desired
    try:
        for role in ROLES:
            union = sorted(set(old_ports[role]) | set(new_ports[role]), key=int)
            for port in union:
                stop_and_disable(role, port)
        for role in ROLES:
            for port in new_ports[role]:
                ensure_port_available(port)
        migrate(release)
        for role in ROLES:
            for port in new_ports[role]:
                update_slot(port, release)
        for role in ("worker", "scheduler", "api"):
            for port in new_ports[role]:
                unit("start", role, port)
        for role in ("api", "worker", "scheduler"):
            for port in new_ports[role]:
                health(port)
        atomic_write(ROUTE, nginx_route(release.name, settings))
        reload_nginx()
        smoke(release, settings)
        for role in ROLES:
            for port in new_ports[role]:
                unit("enable", role, port)
        atomic_write(ROOT / "previous.conf", previous)
        metadata = release_metadata(release, info["contract"], info["schemaVersion"],
                                    info["topologyVersion"], new_ports)
        state = load_state()
        state["releases"][release.name] = metadata
        state["active"] = metadata
        save_state(state)
        recovery.unlink(missing_ok=True)
    except BaseException:
        try:
            atomic_write(ROUTE, maintenance_text)
            reload_nginx()
        except BaseException:
            pass
        for role in ("api", "worker", "scheduler"):
            for port in new_ports[role]:
                stop_disable_quiet(role, port)
        print(
            "Kept maintenance mode after failed activation; restore matching data and "
            "the saved route in recovery.conf before releasing again",
            file=sys.stderr,
        )
        raise
    print(f"Activated {sha} with API {','.join(new_ports['api'])}, "
          f"worker {','.join(new_ports['worker'])}, scheduler {','.join(new_ports['scheduler'])}.")


def rollback():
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
    maintenance = maintenance_settings()
    target_migrations = migration_metadata(release)
    target_contract = load_contract(release)
    state = load_state()
    target_meta = state.get("releases", {}).get(target["release"]) or {}
    current_text = ROUTE.read_text()
    current = parse_route(current_text)
    current_contract = None
    current_protocol = None
    if current is not None and current["release"] != target["release"]:
        current_dir = ROOT / "releases" / current["release"]
        if current_dir.is_dir():
            current_contract = load_contract(current_dir)
            current_protocol = current_contract["mqProtocolVersion"]
    active_meta = state.get("active") or {}
    if active_meta.get("release") not in (None, target["release"]):
        if active_meta.get("mqProtocolVersion") is not None:
            current_protocol = active_meta["mqProtocolVersion"]
    if current_protocol is not None and current_protocol != target_contract["mqProtocolVersion"]:
        raise RuntimeError("MQ protocol version is incompatible with the rollback target")
    expected_topology = target_meta.get("topologyVersion") or maintenance["topology_version"]
    if not expected_topology:
        raise RuntimeError("Rollback topology version is unavailable")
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

    probe, topology = verify_live()
    maintenance_text = (CONFIG / "maintenance-nginx.conf").read_text()
    current_ports = release_ports(current)
    target_ports = release_ports(target)
    if current is not None:
        atomic_write(ROUTE, maintenance_text)
        reload_nginx()
    try:
        for role in ROLES:
            union = sorted(set(current_ports[role]) | set(target_ports[role]), key=int)
            for port in union:
                stop_and_disable(role, port)
        probe, topology = verify_live()
        for role in ROLES:
            for port in target_ports[role]:
                ensure_port_available(port)
        for role in ROLES:
            for port in target_ports[role]:
                update_slot(port, release)
        for role in ("worker", "scheduler", "api"):
            for port in target_ports[role]:
                unit("start", role, port)
        for role in ("api", "worker", "scheduler"):
            for port in target_ports[role]:
                health(port)
        atomic_write(ROUTE, target_text)
        reload_nginx()
        smoke(release, target_ports)
        for role in ROLES:
            for port in target_ports[role]:
                unit("enable", role, port)
        metadata = release_metadata(release, target_contract, target_migrations[-1]["version"],
                                    topology, target_ports)
        if target_meta.get("sha"):
            metadata["sha"] = target_meta["sha"]
        if target_meta.get("digest"):
            metadata["digest"] = target_meta["digest"]
        state["releases"][target["release"]] = metadata
        state["active"] = metadata
        save_state(state)
        if recovery.exists():
            recovery.unlink(missing_ok=True)
        if current is not None and current_text != maintenance_text:
            atomic_write(previous_path, current_text)
    except BaseException:
        try:
            atomic_write(ROUTE, maintenance_text)
            reload_nginx()
        except BaseException:
            pass
        for role in ("api", "worker", "scheduler"):
            for port in target_ports[role]:
                stop_disable_quiet(role, port)
        print(
            "Kept maintenance mode after failed rollback; inspect origin state before retrying",
            file=sys.stderr,
        )
        raise
    print(f"Rolled back to {target['release']} from {source.name}.")


def main(args):
    if list(args) == ["rollback"]:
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
    for signum in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(signum, interrupted)
    main(sys.argv[1:])
