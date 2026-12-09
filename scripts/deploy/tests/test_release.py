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
ci = load("check-ci")


class ReleaseTest(unittest.TestCase):
    def test_requires_exact_successful_main_push(self):
        success = {"head_sha": SHA, "head_branch": "main", "event": "push", "run_number": 1,
                   "status": "completed", "conclusion": "success", "html_url": "ci"}
        self.assertEqual(ci.require_green(SHA, [success]), "ci")
        for invalid in (dict(success, event="pull_request"), dict(success, head_branch="feature"),
                        dict(success, head_sha="c" * 40)):
            with self.assertRaises(ValueError):
                ci.require_green(SHA, [invalid])
        with self.assertRaises(ValueError):
            ci.require_green(SHA, [success, dict(success, run_number=2, status="in_progress")])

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

    def test_migration_precedes_candidate_and_proxy_switch(self):
        events, active, previous, route = self.activation_case()
        self.assertEqual(events[:9], [
            ("stop", "18081"), "maintenance", ("stop", "18080"), ("db", "migrate"),
            ("start", "18081"), ("health", "18081"), "staged-smoke", ("route", "18081"), "smoke",
        ])
        self.assertEqual(active, "18081")
        self.assertIn("127.0.0.1:18081", route)
        self.assertIn(f"/releases/{SHA}-{DIGEST[:16]}", route)
        self.assertEqual(release.active_port(previous), "18080")

    def test_smoke_failure_restores_health_checked_previous_slot(self):
        events, active, _, _ = self.activation_case(failure="smoke")
        self.assertEqual(events[-7:], [
            "maintenance", ("stop", "18081"), ("disable", "18081"), ("start", "18080"),
            ("health", "18080"), ("enable", "18080"), ("route", "18080"),
        ])
        self.assertEqual(active, "18080")

    def test_failed_staged_smoke_does_not_cut_traffic(self):
        events, active, _, _ = self.activation_case(failure="staged")
        self.assertIn("staged-smoke", events)
        self.assertNotIn(("route", "18081"), events)
        self.assertEqual(active, "18080")

    def test_failed_migration_never_starts_candidate(self):
        events, active, _, _ = self.activation_case(failure="db")
        self.assertNotIn(("start", "18081"), events)
        self.assertNotIn(("route", "18081"), events)
        self.assertEqual(active, "18080")

    def test_failed_previous_health_keeps_maintenance(self):
        _, active, _, _ = self.activation_case(failure="both")
        self.assertIsNone(active)

    def activation_case(self, failure=None):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "slots").mkdir()
            (root / "approved-release").write_text(f"{SHA} migrate\n")
            maintenance = (DEPLOY / "nginx/bootstrap.conf").read_text()
            (root / "maintenance-nginx.conf").write_text(maintenance)
            route = root / "active.conf"
            route.write_text(release.nginx_route("c" * 40 + "-" + "d" * 16, "18080"))
            events = []

            def apply_route():
                port = release.active_port(route.read_text())
                events.append(("route", port) if port else "maintenance")

            def maintain(_, mode, settings):
                events.append(("db", mode))
                if failure == "db":
                    raise RuntimeError("database")

            def health(port):
                events.append(("health", port))
                if failure == "both":
                    raise RuntimeError("health")

            def staged_smoke(*_):
                events.append("staged-smoke")
                if failure == "staged":
                    raise RuntimeError("staged")

            def smoke(*_):
                events.append("smoke")
                if failure == "smoke":
                    raise RuntimeError("smoke")

            candidate = root / f"{SHA}-{DIGEST[:16]}"
            with (patch.object(release, "ROOT", root), patch.object(release, "CONFIG", root),
                  patch.object(release, "ROUTE", route),
                  patch.object(release, "config", return_value=({}, ("user", "admin"))),
                  patch.object(release, "install", return_value=candidate),
                  patch.object(release, "unit", side_effect=lambda *args: events.append(args)),
                  patch.object(release, "maintain", side_effect=maintain),
                  patch.object(release, "reload_nginx", side_effect=apply_route),
                  patch.object(release, "health", side_effect=health),
                  patch.object(release, "staged_smoke", side_effect=staged_smoke),
                  patch.object(release, "smoke", side_effect=smoke)):
                if failure:
                    with self.assertRaises(RuntimeError):
                        release.activate(SHA, DIGEST, "migrate", Path("unused"))
                else:
                    release.activate(SHA, DIGEST, "migrate", Path("unused"))
            previous = root / "previous.conf"
            return events, release.active_port(route.read_text()), (
                previous.read_text() if previous.exists() else None
            ), route.read_text()


if __name__ == "__main__":
    unittest.main()
