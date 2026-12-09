#!/usr/bin/python3
"""Install and activate a verified release on the Linux origin."""
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import stat
import subprocess
import sys
import tarfile
import tempfile
import time

ROOT = Path("/srv/project2")
CONFIG = Path("/etc/project2")
ROUTE = Path("/etc/nginx/project2/active.conf")
PORTS = ("18080", "18081")
SESSION_URI = "/api/v1/account/session"


def run(*args, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def unit(action, port):
    run("/usr/bin/systemctl", action, f"project2-api@{port}.service")


def health(port):
    for _ in range(30):
        try:
            result = run("curl", "-fsS", "--noproxy", "*", "--max-time", "2",
                         f"http://127.0.0.1:{port}/actuator/health", capture_output=True)
            if json.loads(result.stdout).get("status") == "UP":
                return
        except (subprocess.CalledProcessError, ValueError):
            pass
        time.sleep(2)
    raise RuntimeError(f"Application on port {port} did not become healthy")


def atomic_write(path, contents):
    fd, name = tempfile.mkstemp(dir=path.parent)
    try:
        with os.fdopen(fd, "w") as stream:
            stream.write(contents)
            os.fchmod(stream.fileno(), 0o644)
        os.replace(name, path)
    finally:
        Path(name).unlink(missing_ok=True)


def reload_nginx():
    run("/usr/sbin/nginx", "-t")
    run("/usr/bin/systemctl", "reload", "nginx")


def active_port(route):
    match = re.match(r"# project2-active (18080|18081) [0-9a-f]{40}-[0-9a-f]{16}\n", route)
    if match:
        return match[1]
    if route.startswith("# project2-bootstrap\n"):
        return None
    raise ValueError("Unrecognized current route; inspect origin state before releasing")


def nginx_route(release_id, port):
    return (
        f"# project2-active {port} {release_id}\n"
        f"upstream project2_api {{ server 127.0.0.1:{port}; keepalive 16; }}\n"
        "map $server_name $project2_maintenance { default 0; }\n"
        "map $server_name $project2_release_root {\n"
        f"    default {ROOT}/releases/{release_id};\n"
        "}\n"
    )


def config():
    settings = json.loads((CONFIG / "release.json").read_text())
    hosts = (settings["user_host"], settings["admin_host"])
    if hosts[0] == hosts[1] or any(not re.fullmatch(r"[a-z0-9]+(?:[.-][a-z0-9]+)+", host) for host in hosts):
        raise ValueError("Set two distinct DNS names in release.json")
    return settings, hosts


def session_smoke(curl, url):
    response = run(*curl, "-w", "\n%{http_code}", url + SESSION_URI, capture_output=True).stdout
    body, code = response.rsplit(b"\n", 1)
    if code != b"401" or b"AUTHENTICATION_REQUIRED" not in body:
        raise RuntimeError(f"{url} failed anonymous account API smoke")


def staged_smoke(hosts, port):
    for host in hosts:
        session_smoke(["curl", "--silent", "--show-error", "--noproxy", "*", "--max-time", "8",
                       "-H", f"Host: {host}", "-H", f"X-Forwarded-Host: {host}",
                       "-H", "X-Forwarded-Proto: https", "-H", "X-Forwarded-Port: 443"],
                      f"http://127.0.0.1:{port}")


def smoke(hosts, release):
    for app, host in zip(("user-web", "admin-web"), hosts, strict=True):
        # Probes stay on the target host; use its installed TLS certificate.
        curl = ["curl", "--silent", "--show-error", "--noproxy", "*", "--max-time", "8",
                "--resolve", f"{host}:443:127.0.0.1"]
        url = f"https://{host}"
        index = (release / app / "index.html").read_bytes()
        for path in ("/", "/__project2_smoke_deep_link"):
            body = run(*curl, "--fail", url + path, capture_output=True).stdout
            if body != index:
                raise RuntimeError(f"{host} did not serve the candidate SPA on {path}")
        session_smoke(curl, url)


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


def maintain(release, mode, settings):
    args = ["/usr/sbin/runuser", "-u", "project2-maintenance", "--",
            "/usr/bin/java", "-jar", str(release / "backend/maintenance.jar"),
            "db", mode, f"--env-file={CONFIG}/maintenance.env"]
    env = os.environ.copy()
    env.pop("POSTGRES_INIT_ADMIN_PASSWORD", None)
    if mode == "init":
        password = sys.stdin.readline(4096).removesuffix("\n")
        if not password:
            raise ValueError("Missing first-initialization password on stdin")
        env["POSTGRES_INIT_ADMIN_PASSWORD"] = password
        args.extend(["--admin-user", settings["postgres_init_admin_user"]])
    run(*args, env=env, cwd=release, stdin=subprocess.DEVNULL)


def activate(sha, digest, mode, upload):
    settings, hosts = config()
    # Approval is written on the target by its operator, not by the SSH deployment user.
    if (CONFIG / "approved-release").read_text().strip() != f"{sha} {mode}":
        raise ValueError("Target has not approved this SHA and database action")
    previous = ROUTE.read_text()
    old = active_port(previous)
    if old and previous.splitlines()[0].split()[3].startswith(sha + "-"):
        print(f"{sha} is already active")
        return
    candidate = PORTS[1] if old == PORTS[0] else PORTS[0]
    release = install(sha, digest, upload)
    unit("stop", candidate)
    slot = ROOT / "slots" / candidate
    next_slot = slot.with_suffix(".next")
    next_slot.unlink(missing_ok=True)
    next_slot.symlink_to(release, target_is_directory=True)
    os.replace(next_slot, slot)
    try:
        atomic_write(ROUTE, (CONFIG / "maintenance-nginx.conf").read_text())
        reload_nginx()
        if old:
            unit("stop", old)
        maintain(release, mode, settings)
        unit("start", candidate)
        health(candidate)
        staged_smoke(hosts, candidate)
        atomic_write(ROUTE, nginx_route(release.name, candidate))
        reload_nginx()
        smoke(hosts, release)
        unit("enable", candidate)
        if old:
            unit("disable", old)
        atomic_write(ROOT / "previous.conf", previous)
    except BaseException:
        # A failed recovery leaves the maintenance response in front of the database.
        atomic_write(ROUTE, (CONFIG / "maintenance-nginx.conf").read_text())
        reload_nginx()
        unit("stop", candidate)
        unit("disable", candidate)
        if old:
            unit("start", old)
            health(old)
            unit("enable", old)
        atomic_write(ROUTE, previous)
        reload_nginx()
        print("Restored previous route; database migrations were not rolled back", file=sys.stderr)
        raise
    print(f"Activated {sha} on port {candidate}. Previous release files retained.")


def main(args):
    sha, digest, mode, upload = args
    if (not re.fullmatch(r"[0-9a-f]{40}", sha) or not re.fullmatch(r"[0-9a-f]{64}", digest)
            or mode not in ("init", "migrate")
            or not re.fullmatch(r"/var/lib/project2-upload/release\.[a-zA-Z0-9]{8}", upload)):
        raise ValueError("Invalid release arguments")
    with (ROOT / "release.lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        activate(sha, digest, mode, Path(upload))


def interrupted(number, _frame):
    raise InterruptedError(f"Received signal {number}")


if __name__ == "__main__":
    for signum in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(signum, interrupted)
    main(sys.argv[1:])
