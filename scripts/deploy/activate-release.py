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
import socket
import stat
import subprocess
import sys
import tarfile
import tempfile
import time

ROOT = Path("/srv/project2")
CONFIG = Path("/etc/project2")
JAVA = "/opt/project2/java/bin/java"
ROUTE = Path("/etc/nginx/project2/active.conf")
PORTS = ("18180", "18181")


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


def active_port(route):
    match = re.match(r"# project2-active ([0-9]+) [0-9a-f]{40}-[0-9a-f]{16}\n", route)
    if match and match[1] in PORTS:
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


def activate(sha, digest, upload):
    previous = ROUTE.read_text()
    old = active_port(previous)
    recovery = ROOT / "recovery.conf"
    if old is None and recovery.exists():
        raise RuntimeError(
            "Maintenance mode follows a failed activation; restore matching data "
            "and the saved route in recovery.conf before releasing again"
        )
    if old and previous.splitlines()[0].split()[3].startswith(sha + "-"):
        print(f"{sha} is already active")
        return
    candidate = PORTS[1] if old == PORTS[0] else PORTS[0]
    verify_java()
    release = install(sha, digest, upload)
    unit("stop", candidate)
    ensure_port_available(candidate)
    slot = ROOT / "slots" / candidate
    next_slot = slot.with_suffix(".next")
    next_slot.unlink(missing_ok=True)
    next_slot.symlink_to(release, target_is_directory=True)
    os.replace(next_slot, slot)
    if old:
        atomic_write(recovery, previous)
    try:
        atomic_write(ROUTE, (CONFIG / "maintenance-nginx.conf").read_text())
        reload_nginx()
        if old:
            unit("stop", old)
        migrate(release)
        unit("start", candidate)
        health(candidate)
        atomic_write(ROUTE, nginx_route(release.name, candidate))
        reload_nginx()
        unit("enable", candidate)
        if old:
            unit("disable", old)
        atomic_write(ROOT / "previous.conf", previous)
        recovery.unlink(missing_ok=True)
    except BaseException:
        # Failed rebuilds leave the database changed; keep maintenance in front.
        # recovery.conf was persisted before maintenance so an ordinary retry cannot
        # overwrite the recovery slot even after a hard interruption.
        atomic_write(ROUTE, (CONFIG / "maintenance-nginx.conf").read_text())
        reload_nginx()
        unit("stop", candidate)
        unit("disable", candidate)
        print(
            "Kept maintenance mode after failed activation; restore matching data and "
            "the saved route in recovery.conf before releasing again",
            file=sys.stderr,
        )
        raise
    print(f"Activated {sha} on port {candidate}. Previous release files retained.")


def main(args):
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
