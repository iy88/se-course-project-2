"""Operator-only upgrade from the reviewed single-process host, under maintenance."""
import fcntl
import hashlib
import os
from pathlib import Path
import pwd
import runpy
import shutil
import stat
import subprocess
import sys
import tempfile

ROOT = Path("/srv/project2")
SBIN = Path("/usr/local/sbin")
ENTRY = SBIN / "project2-release"
SOURCE = Path(__file__).resolve().parent
OLD_SHA256 = "3b993e0f7655d728050422aaf94906e616e8e7fde1273b946b98f6e38957a693"


def require(condition, reason):
    if not condition:
        raise RuntimeError(reason)


def trusted(path, directory=False):
    info = path.lstat()
    kind = stat.S_ISDIR if directory else stat.S_ISREG
    require(kind(info.st_mode) and info.st_uid == 0 and not info.st_mode & 0o022,
            f"Unsafe ownership, type or permissions: {path}")


def check_window():
    active = Path("/etc/nginx/project2/active.conf").read_bytes()
    require(active.startswith(b"# project2-bootstrap\n") and
            active == Path("/etc/project2/maintenance-nginx.conf").read_bytes(),
            "Expected the bootstrap route")
    require(not any(os.path.lexists(ROOT / name) for name in
                    ("recovery.conf", "release-state.json", "previous.conf", "warm-pending")),
            "Expected a clean first release. Inspect saved state before upgrading.")
    subprocess.run(["/usr/bin/systemctl", "is-active", "--quiet", "nginx"], check=True)
    live = subprocess.check_output([
        "/usr/bin/systemctl", "list-units", "--no-pager", "--no-legend", "--plain",
        "--state=active,activating,deactivating,reloading", "project2-*.service"])
    require(not live.strip(), "Project2 services still running")


def check_account(host):
    user = host["PROBE_USER"]
    try:
        pwd.getpwnam(user)
    except KeyError:
        subprocess.run(["/usr/sbin/useradd", "--system", "--user-group", "--no-create-home",
                        "--home-dir", "/nonexistent", "--shell", "/usr/sbin/nologin", user], check=True)
    account = pwd.getpwnam(user)
    require(account.pw_shell == "/usr/sbin/nologin" and
            set(os.getgrouplist(user, account.pw_gid)) == {account.pw_gid},
            "Probe account must have no login or extra groups")
    # Exercise the exact privilege drop and pipes with a trusted, disposable fixture.
    with tempfile.TemporaryDirectory(dir=ROOT / "releases", prefix=".probe-") as tmp:
        work = Path(tmp)
        script = work / "orchestrate.py"
        script.write_text(
            "import os, json, sys\n"
            "ctx = json.loads(input())\n"
            f"if (os.getuid(), os.getgid(), os.getgroups()) != ({account.pw_uid}, {account.pw_gid}, []): sys.exit(1)\n"
            "if ctx['protocol'] != 1 or os.access('.', os.W_OK): sys.exit(2)\n"
            "if any(os.access('/etc/project2/' + n + '.env', os.R_OK) for n in ('application', 'maintenance')): sys.exit(3)\n"
            "if 'NoNewPrivs:\\t1' not in open('/proc/self/status').read(): sys.exit(4)\n"
            "print('commit', flush=True)\n")
        script.chmod(0o644)
        work.chmod(0o755)
        with host["orchestration"](work, {}, False) as request:
            host["expect"](request, "commit")


def backup_entry():
    backup = Path(tempfile.mkdtemp(prefix="project2-host-", dir="/root"))
    shutil.copy2(ENTRY, backup / ENTRY.name)
    print(f"Saved old executor in {backup}", flush=True)


def upgrade():
    candidate = SOURCE / "activate-release.py"
    helper = SBIN / "ReleasePreflight.java"
    for path in (candidate, ENTRY, helper, SOURCE / helper.name):
        trusted(path)
    require(helper.read_bytes() == (SOURCE / helper.name).read_bytes(), "Preflight helper mismatch")
    current = ENTRY.read_bytes()
    require(hashlib.sha256(current).hexdigest() == OLD_SHA256 or current == candidate.read_bytes(),
            "Unexpected installed executor. Review before replacing it.")
    check_window()
    host = runpy.run_path(str(candidate))
    host["verify_unit_files"]()
    host["nginx_workers"]()
    for port in host["API_BANKS"][1]:
        host["ensure_port_available"](port)
    host["api_connections"](host["API_BANKS"][1])
    check_account(host)
    if current != candidate.read_bytes():
        backup_entry()
        with tempfile.TemporaryDirectory(dir=SBIN) as tmp:
            staged = Path(tmp) / ENTRY.name
            shutil.copyfile(candidate, staged)
            staged.chmod(0o755)
            staged.replace(ENTRY)
    print("PASS host executor and isolated probe verified. Maintenance unchanged.")


def main():
    require(os.geteuid() == 0 and sys.version_info >= (3, 12) and sys.flags.isolated,
            "Use root and /usr/bin/python3 -I -B on Ubuntu with Python 3.12+")
    os.umask(0o077)
    os.chdir("/")
    os.environ["PATH"] = "/usr/sbin:/usr/bin:/sbin:/bin"
    require(SOURCE.parent == Path("/root"), "Stage in a private directory under /root")
    for path in (SOURCE, ROOT, ROOT / "releases", SBIN):
        trusted(path, directory=True)
    for path in (ROOT / "release.lock", Path("/usr/bin/curl"), Path("/usr/bin/setpriv"), Path("/usr/bin/ss")):
        trusted(path)
    with (ROOT / "release.lock").open("rb") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        upgrade()


if __name__ == "__main__":
    main()
