import importlib.util
import io
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

DEPLOY = Path(__file__).resolve().parents[1]
SHA = "a" * 40
DIGEST = "b" * 64
OLD_SHA = "c" * 40
OLD_DIGEST = "d" * 16


def load(name):
    spec = importlib.util.spec_from_file_location(name, DEPLOY / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


release = load("activate-release")


class ReleaseTest(unittest.TestCase):
    def test_rejects_links_and_wrong_revision(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            archive = root / "release.tgz"
            out = root / "out"
            out.mkdir()
            for unsafe in ("user-web/index.html", "../outside"):
                with tarfile.open(archive, "w:gz") as package:
                    link = tarfile.TarInfo(unsafe)
                    link.type = tarfile.SYMTYPE
                    link.linkname = "/etc/passwd"
                    package.addfile(link)
                with self.assertRaises(ValueError):
                    release.extract_payload(archive, out, SHA)
            with tarfile.open(archive, "w:gz") as package:
                for name in ("backend/backend-app.jar", "backend/maintenance.jar", "user-web/index.html",
                             "admin-web/index.html", "revision"):
                    data = b"other-sha\n"
                    member = tarfile.TarInfo(name)
                    member.size = len(data)
                    package.addfile(member, io.BytesIO(data))
            with self.assertRaisesRegex(ValueError, "revision mismatch"):
                release.extract_payload(archive, out, SHA)

    def test_atomic_write_fsyncs_file_and_parent_directory(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(release.os, "fsync") as fsync:
            target = Path(tmp) / "recovery.conf"
            release.atomic_write(target, "route\n")
            self.assertEqual(target.read_text(), "route\n")
            self.assertGreaterEqual(fsync.call_count, 2)

    def test_release_database_command_is_only_migrate(self):
        with patch.object(release, "run") as run:
            release.migrate(Path("/srv/project2/releases/candidate"))
        command = run.call_args.args
        self.assertEqual(command[4], "/opt/project2/java/bin/java")
        self.assertEqual(command[-3:-1], ("db", "migrate"))
        self.assertEqual(command[-1], "--env-file=/etc/project2/maintenance.env")

    def test_migration_precedes_candidate_and_proxy_switch(self):
        case = self.activation_case()
        self.assertEqual(case["events"][:7], [
            ("stop", "18181"), "maintenance", ("stop", "18180"), ("db", "migrate"),
            ("start", "18181"), ("health", "18181"), ("route", "18181"),
        ])
        self.assertEqual(case["active"], "18181")
        self.assertIn("127.0.0.1:18181", case["route"])
        self.assertIn(f"/releases/{SHA}-{DIGEST[:16]}", case["route"])
        self.assertEqual(release.active_port(case["previous"]), "18180")
        self.assertFalse(case["recovery_exists"])

    def test_nginx_reload_failure_keeps_maintenance_without_auto_restore(self):
        case = self.activation_case(failure="reload")
        self.assertIn(("route", "18181"), case["events"])
        self.assertEqual(case["events"][-3:], ["maintenance", ("stop", "18181"), ("disable", "18181")])
        self.assertNotIn(("start", "18180"), case["events"])
        self.assertNotIn(("health", "18180"), case["events"])
        self.assertNotIn(("route", "18180"), case["events"])
        self.assertIsNone(case["active"])
        self.assertEqual(release.active_port(case["recovery_route"]), "18180")

    def test_failed_candidate_health_keeps_maintenance(self):
        case = self.activation_case(failure="candidate")
        self.assertIn(("health", "18181"), case["events"])
        self.assertNotIn(("route", "18181"), case["events"])
        self.assertNotIn(("start", "18180"), case["events"])
        self.assertIsNone(case["active"])
        self.assertEqual(release.active_port(case["recovery_route"]), "18180")

    def test_missing_java_preserves_previous_route(self):
        case = self.activation_case(failure="java")
        self.assertEqual(case["events"], [])
        self.assertEqual(case["active"], "18180")
        self.assertFalse(case["recovery_exists"])

    def test_occupied_port_does_not_enter_maintenance(self):
        case = self.activation_case(failure="port")
        self.assertEqual(case["events"], [("stop", "18181")])
        self.assertEqual(case["active"], "18180")

    def test_failed_migration_never_starts_candidate_and_keeps_maintenance(self):
        case = self.activation_case(failure="db")
        self.assertNotIn(("start", "18181"), case["events"])
        self.assertNotIn(("route", "18181"), case["events"])
        self.assertNotIn(("start", "18180"), case["events"])
        self.assertIsNone(case["active"])
        self.assertEqual(release.active_port(case["recovery_route"]), "18180")

    def test_initial_empty_install_starts_without_recovery_marker(self):
        case = self.activation_case(initial=True)
        self.assertEqual(case["active"], "18180")
        self.assertIn("127.0.0.1:18180", case["route"])
        self.assertFalse(case["recovery_exists"])
        self.assertFalse(case["recovery_before_maintenance"])

    def test_maintenance_retry_refused_and_preserves_recovery_slot(self):
        # recovery.conf is persisted before maintenance; a kill after maintenance
        # leaves the marker behind even though the exception handler never runs.
        case = self.activation_case(failure="candidate", retry=True)
        self.assertTrue(case["recovery_before_maintenance"])
        self.assertIsNone(case["active"])
        self.assertEqual(case["retry_events"], [])
        self.assertEqual(case["slots"]["18180"], case["old_release"])
        self.assertTrue(case["recovery_exists"])
        self.assertEqual(release.active_port(case["recovery_route"]), "18180")

    def test_retry_after_hard_interrupt_refused_and_preserves_recovery_slot(self):
        case = self.activation_case(interrupted=True)
        self.assertIsNone(case["active"])
        self.assertEqual(case["events"], [])
        self.assertEqual(case["slots"]["18180"], case["old_release"])
        self.assertTrue(case["recovery_exists"])

    def test_manual_restore_after_failed_activation_switches_back(self):
        case = self.activation_case(failure="candidate", retry=True, recover=True)
        self.assertEqual(case["active"], "18180")
        self.assertEqual(case["events"][-4:], [
            ("start", "18180"), ("health", "18180"), ("route", "18180"), ("enable", "18180"),
        ])

    def activation_case(self, failure=None, retry=False, recover=False, initial=False,
                        interrupted=False):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "slots").mkdir()
            (root / "releases").mkdir()
            maintenance = (DEPLOY / "nginx/bootstrap.conf").read_text()
            (root / "maintenance-nginx.conf").write_text(maintenance)
            route = root / "active.conf"
            old_release = None
            if initial:
                route.write_text(maintenance)
            else:
                old_release = root / "releases" / (OLD_SHA + "-" + OLD_DIGEST)
                old_release.mkdir()
                (root / "slots" / "18180").symlink_to(old_release, target_is_directory=True)
                route.write_text(release.nginx_route(old_release.name, "18180"))
            events = []
            retry_events = []
            recovery_route = None
            recovery_before_maintenance = []

            def apply_route():
                port = release.active_port(route.read_text())
                if port is None and not recovery_before_maintenance:
                    recovery_before_maintenance.append((root / "recovery.conf").exists())
                events.append(("route", port) if port else "maintenance")
                if failure == "reload" and port == "18181":
                    raise RuntimeError("reload")

            def verify_java():
                if failure == "java":
                    raise RuntimeError("java")

            def ensure_port_available(_):
                if failure == "port":
                    raise RuntimeError("busy")

            def migrate(_):
                events.append(("db", "migrate"))
                if failure == "db":
                    raise RuntimeError("database")

            def health(port):
                events.append(("health", port))
                if failure == "candidate" and port == "18181":
                    raise RuntimeError("health")

            candidate = root / "releases" / f"{SHA}-{DIGEST[:16]}"
            candidate.mkdir()
            with (patch.object(release, "ROOT", root), patch.object(release, "CONFIG", root),
                  patch.object(release, "ROUTE", route),
                  patch.object(release, "ensure_port_available", side_effect=ensure_port_available),
                  patch.object(release, "verify_java", side_effect=verify_java),
                  patch.object(release, "install", return_value=candidate),
                  patch.object(release, "unit", side_effect=lambda *args: events.append(args)),
                  patch.object(release, "migrate", side_effect=migrate),
                  patch.object(release, "reload_nginx", side_effect=apply_route),
                  patch.object(release, "health", side_effect=health)):
                if interrupted:
                    (root / "recovery.conf").write_text(route.read_text())
                    route.write_text(maintenance)
                    with self.assertRaisesRegex(RuntimeError, "Maintenance mode"):
                        release.activate(SHA, DIGEST, Path("unused"))
                elif failure:
                    with self.assertRaises(RuntimeError):
                        release.activate(SHA, DIGEST, Path("unused"))
                    recovery = root / "recovery.conf"
                    recovery_route = recovery.read_text() if recovery.exists() else None
                    if retry:
                        before = len(events)
                        with self.assertRaisesRegex(RuntimeError, "Maintenance mode"):
                            release.activate(SHA, DIGEST, Path("unused"))
                        retry_events = events[before:]
                    if recover:
                        self.assertIsNone(release.active_port(route.read_text()))
                        saved = recovery.read_text()
                        release.unit("start", "18180")
                        release.health("18180")
                        route.write_text(saved)
                        release.reload_nginx()
                        release.unit("enable", "18180")
                else:
                    release.activate(SHA, DIGEST, Path("unused"))
            slots = {
                entry.name: str(entry.resolve())
                for entry in (root / "slots").iterdir()
                if entry.is_symlink()
            }
            previous = root / "previous.conf"
            return {
                "events": events,
                "retry_events": retry_events,
                "active": release.active_port(route.read_text()),
                "recovery_route": recovery_route,
                "recovery_exists": (root / "recovery.conf").exists(),
                "recovery_before_maintenance": recovery_before_maintenance[0]
                if recovery_before_maintenance else None,
                "previous": previous.read_text() if previous.exists() else None,
                "slots": slots,
                "old_release": str(old_release.resolve()) if old_release else None,
                "route": route.read_text(),
            }


if __name__ == "__main__":
    unittest.main()
