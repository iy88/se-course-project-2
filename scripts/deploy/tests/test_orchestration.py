"""Exercise the actual child protocol without sudo, services or network access."""
from contextlib import contextmanager
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from test_release import DEPLOY, SHA, DIGEST, UPLOAD, Origin, load, patched, policy, release, ports_for


DEFAULT = (503, "<html><title>503 Service Temporarily Unavailable</title></html>")
MAINTENANCE = (503, '<main id="project2-maintenance">系统维护中</main>')
GUARD = (503, "Project2 I03 maintenance in progress\n")
OK = (200, '<div id="root"></div>')


class ProbeTest(unittest.TestCase):
    def test_retry_only_origin_maintenance_and_keep_status_checks(self):
        for response in (GUARD, (503, "unavailable"), (403, ""), (502, ""), (200, "wrong page")):
            with self.subTest(response=response), patch.object(
                    policy, "http_get_once", return_value=response) as get:
                with self.assertRaisesRegex(RuntimeError, "smoke failed"):
                    policy.smoke(DEPLOY, {})
                get.assert_called_once()

    def test_retries_home_and_api_after_reload(self):
        replies = [DEFAULT, MAINTENANCE, OK, OK, OK, OK, MAINTENANCE, (401, ""), (403, "")]
        with patch.object(policy, "http_get_once", side_effect=replies) as get, \
                patch.object(policy.time, "sleep") as sleep:
            policy.smoke(DEPLOY, {})
            self.assertEqual(sleep.call_count, 3)
            self.assertEqual(get.call_count, len(replies))

    def test_deadline_includes_request_duration(self):
        with patch.object(policy, "http_get_once", return_value=DEFAULT) as get, \
                patch.object(policy.time, "sleep"), \
                patch.object(policy.time, "monotonic", side_effect=[10, 14, 15, 16]):
            with self.assertRaisesRegex(RuntimeError, "503 persisted"):
                policy.http_get("/", "example")
            get.assert_called_once_with("/", "example", 1)

    def test_persistent_maintenance_is_bounded(self):
        with patch.object(policy, "http_get_once", return_value=MAINTENANCE) as get, \
                patch.object(policy.time, "sleep"), patch.object(policy.time, "monotonic", return_value=0):
            with self.assertRaisesRegex(RuntimeError, "503 persisted"):
                policy.http_get("/", "example")
            self.assertEqual(get.call_count, 21)

    def test_host_minimum_checks(self):
        with patch.object(release, "probe_identity", return_value={}), patch.object(release, "run") as curl:
            for result, host in [('{"status":"DOWN"}\n200', None), ("error\n200", "example"),
                                 ('<div id="root"></div>\n503', "example")]:
                curl.return_value.stdout = result
                with self.assertRaises(RuntimeError):
                    release.check_endpoint("80", host)
            curl.return_value.stdout = '{"status":"UP"}\n200'
            release.check_endpoint("18180")

    def test_host_denies_public_session_even_if_child_approves(self):
        with patch.object(release, "probe_identity", return_value={}), patch.object(release, "run") as curl:
            curl.return_value.stdout = '<div id="root"></div>\n200'
            with self.assertRaisesRegex(RuntimeError, "account/session"):
                release.check_sites()

    def test_reject_out_of_range_or_cross_role_ports(self):
        for name, value in (("api", "18081"), ("worker", "18180"), ("scheduler", "18381")):
            ports = ports_for(1, 1)
            ports[name] = (value,)
            route = release.nginx_route(SHA + "-" + DIGEST[:16], ports)
            with self.assertRaises(ValueError):
                release.parse_route(route)


@contextmanager
def local_child():
    # Substitute the local Python interpreter and fake identity only. Use real pipes.
    spawn = subprocess.Popen
    def start(command, **kwargs):
        if command[:6] != ["/usr/bin/setpriv", "--no-new-privs", "--", "/usr/bin/python3", "-I", "-B"]:
            raise AssertionError(command)
        return spawn([sys.executable, *command[4:]], **kwargs)

    with patch.object(release, "probe_identity", return_value={"env": release.PROBE_ENV,
                                                               "start_new_session": True, "close_fds": True}), \
            patch.object(release.subprocess, "Popen", side_effect=start):
        yield


def policy_fixture():
    # The child uses deterministic HTTP responses in place of curl.
    source = (DEPLOY / "orchestrate.py").read_text()
    fake = '''
def run(*args, **kwargs):
    from types import SimpleNamespace
    url = args[-1]
    if url.endswith("/readyz"):
        return SimpleNamespace(stdout='{"status":"UP"}')
    if "/api/v1/" in url:
        return SimpleNamespace(stdout="{}\\n401")
    return SimpleNamespace(stdout='<div id="root"></div>\\n200')
'''
    source = source.replace('if __name__ == "__main__":', fake + '\nif __name__ == "__main__":')
    return source


class ProtocolTest(unittest.TestCase):
    def test_drop_identity_groups_and_environment(self):
        from types import SimpleNamespace
        users = {"deploy": 1001, "project2-probe": 200, "project2": 201, "project2-maintenance": 202}
        with patch.object(release.pwd, "getpwnam", side_effect=lambda n: SimpleNamespace(
                pw_uid=users[n], pw_gid=200)), patch.object(
                release.grp, "getgrgid", return_value=SimpleNamespace(gr_name="project2-probe")), \
                patch.dict(os.environ, {"SUDO_UID": "1001", "TEST_SECRET": "redacted"}):
            identity = release.probe_identity()
            self.assertEqual((identity["user"], identity["group"]), (200, 200))
            self.assertEqual(identity["extra_groups"], [])
            self.assertTrue(identity["close_fds"])
            self.assertNotIn("TEST_SECRET", identity["env"])
            users["project2-probe"] = 0
            with self.assertRaises(RuntimeError):
                release.probe_identity()

    def test_deploy_account_cannot_request_manual_rollback(self):
        with patch.dict(os.environ, {"SUDO_USER": "deploy"}), self.assertRaises(PermissionError):
            release.main(["rollback"])

    def test_real_child_activate_and_rollback(self):
        source = policy_fixture()
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            for path in (origin.candidate, origin.old_release):
                (path / "orchestrate.py").write_text(source)
            session = release.orchestration
            with patched(origin), local_child(), patch.object(release, "orchestration", session):
                release.activate(SHA, DIGEST, UPLOAD)
                self.assertEqual(origin.route.read_text(), origin.active_route_text())
                release.rollback()
                self.assertEqual(origin.route.read_text(), origin.old_route_text)
            self.assertEqual(origin.events.count(("db", "migrate")), 1)

    def test_child_deadline_and_exit_status(self):
        with tempfile.TemporaryDirectory() as tmp, local_child():
            work = Path(tmp)
            for code, error in [("import time; time.sleep(10)", TimeoutError),
                                ("print('commit'); raise SystemExit(1)", RuntimeError),
                                ("print('x'*100)", RuntimeError),
                                ("raise SystemExit(0)", RuntimeError)]:
                (work / "orchestrate.py").write_text(code)
                with self.subTest(code=code), self.assertRaises(error), \
                        release.orchestration(work, {}, False) as request:
                    request(0.05 if error == TimeoutError else 5)

    def test_illegal_requests_do_not_control_host(self):
        for commands in [["commit"], ["maintenance", "switch"], ["maintenance", "stop", "verify"],
                         ["maintenance", "stop", "migrate", "start api 18081"],
                         ["maintenance", "stop", "migrate", "start api 18180", "start api 18180"],
                         ["maintenance", "stop", "migrate", "start api 18180; reboot"]]:
            with self.subTest(commands=commands), tempfile.TemporaryDirectory() as tmp:
                origin = Origin(Path(tmp))
                session = release.orchestration
                (origin.candidate / "orchestrate.py").write_text(
                    f"for cmd in {commands!r}:\n    input()\n    print(cmd, flush=True)\n")
                with patched(origin), local_child(), patch.object(release, "orchestration", session), \
                        self.assertRaises(RuntimeError):
                    release.activate(SHA, DIGEST, UPLOAD)
                self.assertNotIn(("start", "api", "18081"), origin.events)
                self.assertFalse(any(e[0] in ("route", "enable") for e in origin.events))
                self.assertEqual(json.loads(origin.state_path.read_text())["active"]["release"],
                                 origin.old_release.name)
                self.assertEqual(origin.recovery.exists(), commands[0] == "maintenance")

    def test_host_checks_still_block_an_early_success(self):
        for guard in ("check_instances", "check_sites"):
            with self.subTest(guard=guard), tempfile.TemporaryDirectory() as tmp:
                origin = Origin(Path(tmp))
                with patched(origin), patch.object(release, guard, side_effect=RuntimeError("host gate")), \
                        self.assertRaisesRegex(RuntimeError, "host gate"):
                    release.activate(SHA, DIGEST, UPLOAD)
                self.assertIsNone(release.parse_route(origin.route.read_text()))
                self.assertTrue(origin.recovery.exists())
                self.assertFalse(any(e[0] == "enable" for e in origin.events))

    def test_missing_orchestrator_fails_before_cutover(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            session = release.orchestration
            with patched(origin), patch.object(release, "orchestration", session), \
                    self.assertRaisesRegex(RuntimeError, "lacks a compatible"):
                release.activate(SHA, DIGEST, UPLOAD)
            self.assertEqual(origin.route.read_text(), origin.old_route_text)
            self.assertFalse(origin.recovery.exists())


class PackageTest(unittest.TestCase):
    def test_build_and_extract_same_revision_with_policy_only(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            deploy = root / "scripts/deploy"
            deploy.mkdir(parents=True)
            for name in ("orchestrate.py", "release-contract.json", "package-release.sh"):
                shutil.copyfile(DEPLOY / name, deploy / name)
            for name in ("backend/backend-app/target/backend-app-1.jar",
                         "backend/maintenance/target/maintenance-1.jar",
                         "frontend/apps/user-web/dist/index.html", "frontend/apps/admin-web/dist/index.html"):
                target = root / name
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(b"test")
            subprocess.run(["bash", "-ec", 'git() { echo "$TEST_SHA"; }\n'
                            'source scripts/deploy/package-release.sh'], cwd=root, check=True,
                           env={**os.environ, "TEST_SHA": SHA}, capture_output=True)
            archive = root / "release-artifacts" / f"{SHA}.tar.gz"
            out = root / "out"
            out.mkdir()
            release.extract_payload(archive, out, SHA)
            self.assertIsNone(release.load_contract(out)["coexistenceVersion"])
            self.assertEqual((out / "orchestrate.py").read_bytes(), (deploy / "orchestrate.py").read_bytes())
            self.assertEqual({p.name for p in out.iterdir()},
                             {"revision", "orchestrate.py", "backend", "user-web", "admin-web"})


class InstallerTest(unittest.TestCase):
    def test_upgrade_checks_and_atomic_install(self):
        import hashlib
        installer = load("install-host")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            entry = root / "project2-release"
            entry.write_bytes(b"unexpected")
            shutil.copyfile(DEPLOY / "ReleasePreflight.java", root / "ReleasePreflight.java")
            backup = root / "saved"
            backup.mkdir()
            host = {"verify_unit_files": lambda: None, "nginx_workers": lambda: None, "ensure_port_available": lambda port: None,
                    "api_connections": lambda ports: False, "API_BANKS": release.API_BANKS}
            with patch.multiple(installer, ENTRY=entry, SBIN=root,
                                OLD_SHA256=hashlib.sha256(b"old").hexdigest()), \
                    patch.object(installer, "trusted"), patch.object(installer, "check_window") as window, \
                    patch.object(installer.runpy, "run_path", return_value=host), \
                    patch.object(installer, "check_account") as probe, \
                    patch.object(installer, "backup_entry", side_effect=lambda: shutil.copy2(entry, backup)) as save:
                with self.assertRaisesRegex(RuntimeError, "Unexpected installed"):
                    installer.upgrade()
                window.assert_not_called()
                entry.write_bytes(b"old")
                probe.side_effect = RuntimeError("probe")
                with self.assertRaisesRegex(RuntimeError, "probe"):
                    installer.upgrade()
                self.assertEqual(entry.read_bytes(), b"old")
                probe.side_effect = None
                installer.upgrade()
                self.assertEqual((backup / entry.name).read_bytes(), b"old")
                self.assertEqual(entry.read_bytes(), (DEPLOY / "activate-release.py").read_bytes())
                self.assertEqual(entry.stat().st_mode & 0o777, 0o755)
                installer.upgrade()
                save.assert_called_once()
                self.assertEqual((backup / entry.name).read_bytes(), b"old")

    def test_refuses_live_services_or_saved_state(self):
        installer = load("install-host")
        with tempfile.TemporaryDirectory() as tmp, patch.object(installer, "ROOT", Path(tmp)), \
                patch.object(Path, "read_bytes", return_value=b"# project2-bootstrap\n"), \
                patch.object(subprocess, "run"), patch.object(subprocess, "check_output") as live:
            live.return_value = b"project2-api@18180.service"
            with self.assertRaisesRegex(RuntimeError, "running"):
                installer.check_window()
            live.return_value = b""
            installer.check_window()
            (Path(tmp) / "recovery.conf").touch()
            with self.assertRaisesRegex(RuntimeError, "saved state"):
                installer.check_window()
