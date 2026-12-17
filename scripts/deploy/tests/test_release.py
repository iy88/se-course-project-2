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

    def test_release_database_command_is_only_migrate(self):
        with patch.object(release, "run") as run:
            release.migrate(Path("/srv/project2/releases/candidate"))
        command = run.call_args.args
        self.assertEqual(command[4], "/opt/project2/java/bin/java")
        self.assertEqual(command[-3:-1], ("db", "migrate"))
        self.assertEqual(command[-1], "--env-file=/etc/project2/maintenance.env")

    def test_migration_precedes_candidate_and_proxy_switch(self):
        events, active, previous, route = self.activation_case()
        self.assertEqual(events[:7], [
            ("stop", "18181"), "maintenance", ("stop", "18180"), ("db", "migrate"),
            ("start", "18181"), ("health", "18181"), ("route", "18181"),
        ])
        self.assertEqual(active, "18181")
        self.assertIn("127.0.0.1:18181", route)
        self.assertIn(f"/releases/{SHA}-{DIGEST[:16]}", route)
        self.assertEqual(release.active_port(previous), "18180")

    def test_nginx_reload_failure_keeps_maintenance_without_auto_restore(self):
        events, active, previous, _ = self.activation_case(failure="reload")
        self.assertIn(("route", "18181"), events)
        self.assertEqual(events[-3:], ["maintenance", ("stop", "18181"), ("disable", "18181")])
        self.assertNotIn(("start", "18180"), events)
        self.assertNotIn(("health", "18180"), events)
        self.assertNotIn(("route", "18180"), events)
        self.assertIsNone(active)
        self.assertEqual(release.active_port(previous), "18180")

    def test_failed_candidate_health_keeps_maintenance(self):
        events, active, previous, _ = self.activation_case(failure="candidate")
        self.assertIn(("health", "18181"), events)
        self.assertNotIn(("route", "18181"), events)
        self.assertNotIn(("start", "18180"), events)
        self.assertIsNone(active)
        self.assertEqual(release.active_port(previous), "18180")

    def test_missing_java_preserves_previous_route(self):
        events, active, _, _ = self.activation_case(failure="java")
        self.assertEqual(events, [])
        self.assertEqual(active, "18180")

    def test_occupied_port_does_not_enter_maintenance(self):
        events, active, _, _ = self.activation_case(failure="port")
        self.assertEqual(events, [("stop", "18181")])
        self.assertEqual(active, "18180")

    def test_failed_migration_never_starts_candidate_and_keeps_maintenance(self):
        events, active, previous, _ = self.activation_case(failure="db")
        self.assertNotIn(("start", "18181"), events)
        self.assertNotIn(("route", "18181"), events)
        self.assertNotIn(("start", "18180"), events)
        self.assertIsNone(active)
        self.assertEqual(release.active_port(previous), "18180")

    def test_manual_restore_after_failed_activation_switches_back(self):
        events, active, _, _ = self.activation_case(failure="candidate", recover=True)
        self.assertEqual(active, "18180")
        self.assertEqual(events[-4:], [
            ("start", "18180"), ("health", "18180"), ("route", "18180"), ("enable", "18180"),
        ])

    def activation_case(self, failure=None, recover=False):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "slots").mkdir()
            maintenance = (DEPLOY / "nginx/bootstrap.conf").read_text()
            (root / "maintenance-nginx.conf").write_text(maintenance)
            route = root / "active.conf"
            route.write_text(release.nginx_route("c" * 40 + "-" + "d" * 16, "18180"))
            events = []

            def apply_route():
                port = release.active_port(route.read_text())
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

            candidate = root / f"{SHA}-{DIGEST[:16]}"
            with (patch.object(release, "ROOT", root), patch.object(release, "CONFIG", root),
                  patch.object(release, "ROUTE", route),
                  patch.object(release, "ensure_port_available", side_effect=ensure_port_available),
                  patch.object(release, "verify_java", side_effect=verify_java),
                  patch.object(release, "install", return_value=candidate),
                  patch.object(release, "unit", side_effect=lambda *args: events.append(args)),
                  patch.object(release, "migrate", side_effect=migrate),
                  patch.object(release, "reload_nginx", side_effect=apply_route),
                  patch.object(release, "health", side_effect=health)):
                if failure:
                    with self.assertRaises(RuntimeError):
                        release.activate(SHA, DIGEST, Path("unused"))
                    if recover:
                        self.assertIsNone(release.active_port(route.read_text()))
                        saved = (root / "previous.conf").read_text()
                        release.unit("start", "18180")
                        release.health("18180")
                        route.write_text(saved)
                        release.reload_nginx()
                        release.unit("enable", "18180")
                else:
                    release.activate(SHA, DIGEST, Path("unused"))
            previous = root / "previous.conf"
            return events, release.active_port(route.read_text()), (
                previous.read_text() if previous.exists() else None
            ), route.read_text()


if __name__ == "__main__":
    unittest.main()
