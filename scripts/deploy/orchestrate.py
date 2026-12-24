"""Unprivileged deployment policy shipped with each application release."""
import json
from pathlib import Path
import subprocess
import sys
import time

HEALTH_PATH = "/readyz"
SMOKE_IP = "203.0.113.10"
MAINTENANCE_MARKERS = ("<title>503 Service Temporarily Unavailable</title>", 'id="project2-maintenance"')


def run(*args, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def health(port):
    for _ in range(30):
        try:
            result = run("/usr/bin/curl", "-q", "-fsS", "--noproxy", "*", "--max-time", "2",
                         f"http://127.0.0.1:{port}{HEALTH_PATH}",
                         capture_output=True, text=True)
            if json.loads(result.stdout).get("status") == "UP":
                return
        except (subprocess.CalledProcessError, ValueError):
            pass
        time.sleep(2)
    raise RuntimeError(f"Application on port {port} did not become healthy")


def http_get_once(path, host, timeout):
    result = run("/usr/bin/curl", "-q", "-sS", "--noproxy", "*", "--max-time", str(timeout),
                 "-H", f"Host: {host}", "-H", f"X-Project2-Client-IP: {SMOKE_IP}",
                 "-w", "\n%{http_code}", f"http://127.0.0.1{path}",
                 capture_output=True, text=True)
    body, _, status = result.stdout.rpartition("\n")
    try:
        code = int(status.strip())
    except ValueError as error:
        raise RuntimeError("Nginx smoke returned an invalid response") from error
    return code, body


def http_get(path, host):
    # A reload can return while a previous Nginx worker still serves bootstrap.
    deadline = time.monotonic() + 5
    for attempt in range(21):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            break
        code, body = http_get_once(path, host, max(0.001, remaining))
        if code != 503 or not any(marker in body for marker in MAINTENANCE_MARKERS):
            if attempt:
                print(f"{host}{path}: HTTP {code} after {attempt} retries", file=sys.stderr)
            return code, body
        if attempt == 0:
            print(f"{host}{path}: retrying origin 503 after reload", file=sys.stderr)
        if attempt < 20:
            time.sleep(min(0.25, max(0, deadline - time.monotonic())))
    raise RuntimeError(f"Nginx smoke failed for {host}{path}: HTTP 503 persisted after reload")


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


def warm_plan(release, ports):
    yield "warm"
    yield "migrate"
    # systemd Type=exec returns before JVM readiness. Start both before polling either.
    for port in ports["api"]:
        yield f"start api {port}"
    for port in ports["api"]:
        health(port)
    yield "switch"
    smoke(release, ports)
    yield "handover"
    for role in ("worker", "scheduler"):
        for port in ports[role]:
            yield f"start {role} {port}"
    for role in ("worker", "scheduler"):
        for port in ports[role]:
            health(port)
    yield "commit"


def plan(release, ports, rollback, warm=False):
    if warm:
        yield from warm_plan(release, ports)
        return
    yield "maintenance"
    yield "stop"
    yield "verify" if rollback else "migrate"
    for role in ("worker", "scheduler", "api"):
        for port in ports[role]:
            yield f"start {role} {port}"
    for role in ("api", "worker", "scheduler"):
        for port in ports[role]:
            health(port)
    yield "switch"
    smoke(release, ports)
    yield "commit"


def main():
    # Only protocol messages go to stdout. Diagnostics belong on stderr.
    context = json.loads(input())
    if context["protocol"] != 1:
        raise RuntimeError("Unsupported host protocol")
    for action in plan(Path(__file__).resolve().parent, context["ports"], context["rollback"], context.get("warm", False)):
        print(action, flush=True)
        if action != "commit" and input() != "ok":
            raise RuntimeError("Host did not acknowledge the deployment step")


if __name__ == "__main__":
    main()
