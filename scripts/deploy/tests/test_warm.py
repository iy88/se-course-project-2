"""Warm handover tests use isolated release trees and simulated system services."""
from contextlib import contextmanager
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from test_release import (DEFAULT_CONTRACT, DEFAULT_MIGRATIONS, SHA, DIGEST, UPLOAD,
                          Origin, patched, release)
from test_orchestration import local_child, policy_fixture

COMPATIBLE = dict(DEFAULT_CONTRACT, coexistenceVersion=1)


@contextmanager
def site(failure=None, **kwargs):
    with tempfile.TemporaryDirectory() as tmp:
        origin = Origin(Path(tmp).resolve(), old_contract=COMPATIBLE,
                        contract=kwargs.pop("contract", COMPATIBLE), **kwargs)
        with patched(origin, failure), patch.object(release, "api_connections", return_value=False), \
                patch.object(release, "nginx_workers", return_value=(1, {2})), \
                patch.object(release, "wait_for_route",
                             side_effect=lambda path: origin.events.append(("marker", path.name))), \
                patch.object(release, "drain_api",
                             side_effect=lambda ports, before: origin.events.append(("drain", ports))):
            yield origin


class WarmTest(unittest.TestCase):
    def test_warm_both_then_switch_then_retire(self):
        with site() as origin:
            release.activate(SHA, DIGEST, UPLOAD)
            events = origin.events
            self.assertNotIn(("maintenance",), events)
            self.assertEqual(events.count(("db", "migrate")), 1)
            order = [
                ("start", "api", "18182"), ("start", "api", "18183"),
                ("health", "18182"), ("health", "18183"),
                ("route", origin.candidate.name, release.API_BANKS[1]),
                ("marker", origin.candidate.name), ("smoke", origin.candidate.name),
                ("stop", "scheduler", "18380"), ("start", "worker", "18280"),
                ("start", "scheduler", "18380"), ("health", "18380"),
                ("drain", release.API_BANKS[0]), ("stop", "api", "18180"), ("stop", "api", "18181")]
            positions = [events.index(e) for e in order]
            self.assertEqual(positions, sorted(positions))
            self.assertEqual(origin.previous.read_text(), origin.old_route_text)
            self.assertFalse(origin.recovery.exists())
            self.assertEqual(json.loads(origin.state_path.read_text())["active"]["apiPorts"], ["18182", "18183"])
            n = len(events)
            release.activate(SHA, DIGEST, UPLOAD)
            self.assertEqual(len(events), n)
            release.rollback()
            self.assertEqual(origin.route.read_text(), origin.old_route_text)
            self.assertEqual(events.count(("db", "migrate")), 1)

    def test_next_release_reuses_first_bank(self):
        with site() as origin:
            release.activate(SHA, DIGEST, UPLOAD)
            with patch.object(release, "install", return_value=origin.old_release):
                release.activate("c"*40, "d"*64, UPLOAD)
            self.assertEqual(origin.route.read_text(), origin.old_route_text)
            self.assertNotIn(("maintenance",), origin.events)

    def test_fallback_without_compatible_pair(self):
        cases = [dict(initial=True), dict(api_count=3), dict(contract=DEFAULT_CONTRACT),
                 dict(contract=dict(COMPATIBLE, coexistenceVersion=2)),
                 dict(candidate_migrations=dict(DEFAULT_MIGRATIONS, **{"V3__next.sql": b"select 3;"}))]
        for case in cases:
            with self.subTest(case=case), site(**case) as origin:
                release.activate(SHA, DIGEST, UPLOAD)
                self.assertIn(("maintenance",), origin.events)

    def test_unavailable_bank_cannot_take_down_active_site(self):
        with site("port") as origin, self.assertRaisesRegex(RuntimeError, "busy"):
            try:
                release.activate(SHA, DIGEST, UPLOAD)
            finally:
                self.assertEqual(origin.route.read_text(), origin.old_route_text)
                self.assertFalse(origin.recovery.exists())
                self.assertFalse(any(e[0] in ("start", "stop", "db") for e in origin.events))

    def test_route_or_background_failure_restores_old_slots(self):
        for fault in ("db", "reload", "smoke", "worker-health", "scheduler-health"):
            with self.subTest(fault=fault), site(fault) as origin:
                old_state = origin.state_path.read_bytes()
                with self.assertRaises(RuntimeError):
                    release.activate(SHA, DIGEST, UPLOAD)
                self.assertEqual(origin.state_path.read_bytes(), old_state)
                self.assertFalse(origin.recovery.exists())
                self.assertEqual(origin.route.read_text(), origin.old_route_text)
                self.assertNotIn(("maintenance",), origin.events)
                self.assertNotIn(("stop", "api", "18180"), origin.events)
                for group in origin.old_ports.values():
                    for port in group:
                        self.assertEqual((origin.root / "slots" / port).resolve(), origin.old_release)

    def test_failed_readiness_keeps_old_route_without_switch(self):
        with site() as origin, patch.object(release, "check_instances", side_effect=[None, RuntimeError()]):
            with self.assertRaises(RuntimeError):
                release.activate(SHA, DIGEST, UPLOAD)
            self.assertFalse(any(e[0] in ("maintenance", "route") for e in origin.events))
            self.assertNotIn(("stop", "scheduler", "18380"), origin.events)

    def test_uncertain_reload_or_drain_blocks_new_operations(self):
        for method in ("wait_for_route", "drain_api"):
            with self.subTest(method=method), site() as origin, \
                    patch.object(release, method, side_effect=TimeoutError):
                with self.assertRaises(TimeoutError):
                    release.activate(SHA, DIGEST, UPLOAD)
                self.assertTrue(origin.recovery.exists())
                self.assertFalse(any(e[:2] == ("stop", "api") for e in origin.events))
                with self.assertRaisesRegex(RuntimeError, "handover"):
                    release.activate(SHA, DIGEST, UPLOAD)
                with self.assertRaisesRegex(RuntimeError, "handover"):
                    release.rollback()

    def test_marker_rejects_stale_spa_and_is_removed(self):
        hits = []
        def curl(*args, **kwargs):
            hits.append(args[-1])
            body = "old" if len(hits) == 1 else args[-1].split("/")[-1]
            return SimpleNamespace(stdout=body + "\n200")
        with tempfile.TemporaryDirectory() as tmp, patch.object(release, "run", side_effect=curl), \
                patch.object(release, "probe_identity", return_value={}), patch.object(release.time, "sleep"):
            root = Path(tmp)
            for app in ("user-web", "admin-web"):
                (root / app).mkdir()
            release.wait_for_route(root)
            self.assertEqual(len(hits), 3)
            self.assertFalse(list(root.glob("*/*.txt")))

    def test_drain_requires_consecutive_idle_checks(self):
        with patch.object(release, "api_connections", side_effect=[True, False, True, False, False, False]) as ss, \
                patch.object(release.time, "sleep"), patch.object(release, "nginx_workers", return_value=(1, {3})):
            release.drain_api(release.API_BANKS[1], (1, {2}))
            self.assertEqual(ss.call_count, 6)

    def test_real_child_completes_handover(self):
        session = release.orchestration
        with site() as origin, local_child(), patch.object(release, "orchestration", session):
            (origin.candidate / "orchestrate.py").write_text(policy_fixture())
            release.activate(SHA, DIGEST, UPLOAD)
            self.assertNotIn(("maintenance",), origin.events)
            self.assertEqual(release.parse_route(origin.route.read_text())["api_ports"], release.API_BANKS[1])
            self.assertIn(("stop", "api", "18180"), origin.events)
            self.assertFalse(origin.recovery.exists())

    def test_child_cannot_skip_warm_checks(self):
        session = release.orchestration
        with site() as origin, local_child(), patch.object(release, "orchestration", session):
            (origin.candidate / "orchestrate.py").write_text(
                "for cmd in ('warm','migrate','switch'):\n    input()\n    print(cmd, flush=True)\n")
            with self.assertRaisesRegex(RuntimeError, "role/port"):
                release.activate(SHA, DIGEST, UPLOAD)
            self.assertNotIn(("stop", "api", "18180"), origin.events)
            self.assertEqual(origin.route.read_text(), origin.old_route_text)

    def test_wait_for_previous_workers_even_when_sockets_are_idle(self):
        before = (10, {11, 12})
        retiring = (10, {12, 13})
        with patch.object(release, "nginx_workers", side_effect=[retiring]*5 + [(10, {13})]*3) as ps, \
                patch.object(release, "api_connections", return_value=False) as ss, \
                patch.object(release.time, "sleep"):
            release.drain_api(release.API_BANKS[0], before)
            self.assertEqual(ps.call_count, 8)
            self.assertEqual(ss.call_count, 3)

    def test_lost_worker_observation_never_retires_api(self):
        with patch.object(release, "nginx_workers", return_value=(20, {21})):
            with self.assertRaisesRegex(RuntimeError, "master changed"):
                release.drain_api(release.API_BANKS[0], (10, {11}))
        with patch.object(release, "nginx_workers", return_value=(10, {11, 12})), \
                patch.object(release.time, "monotonic", side_effect=[0, 1, 301]), \
                patch.object(release.time, "sleep"), self.assertRaises(TimeoutError):
            release.drain_api(release.API_BANKS[0], (10, {11}))

    def test_forward_and_reverse_keep_only_same_site_hashed_assets(self):
        for failure in (None, "smoke"):
            with self.subTest(failure=failure), site(failure) as origin:
                old, new = origin.old_release, origin.candidate
                for app in ("admin-web", "user-web"):
                    for folder, label in ((old, "old"), (new, "new")):
                        base = folder / app / "static/js/async"
                        base.mkdir(parents=True)
                        (base / f"{label}.abcde12345.js").write_text(app)
                        for name in ("plain.js", "sw.abcde12345.js", "other.abcde12345.html",
                                     "other.abcde12345.js.map"):
                            (base / (label + "-" + name if name.startswith("other") else name)).write_text(label)
                        (folder / app / "sw.js").write_text(label)
                        (folder / app / "index.html").write_text(label)
                if failure:
                    with self.assertRaisesRegex(RuntimeError, "smoke"):
                        release.activate(SHA, DIGEST, UPLOAD)
                else:
                    release.activate(SHA, DIGEST, UPLOAD)
                    release.rollback()
                for app in ("user-web", "admin-web"):
                    for folder, label, prior in ((new, "new", "old"), (old, "old", "new")):
                        base = folder / app / "static/js/async"
                        self.assertEqual((base / f"{prior}.abcde12345.js").read_text(), app)
                        self.assertFalse(list(base.glob(f"{prior}-*")))
                        for path in (base / "plain.js", base / "sw.abcde12345.js",
                                     folder / app / "sw.js", folder / app / "index.html"):
                            self.assertEqual(path.read_text(), label)

    def test_conflicting_assets_abort_before_reload(self):
        with site() as origin:
            for folder in (origin.old_release, origin.candidate):
                base = folder / "user-web/static/css"
                base.mkdir(parents=True)
                (base / "bundle.abcde12345.css").write_text(folder.name)
            with self.assertRaisesRegex(RuntimeError, "Conflicting static asset"):
                release.activate(SHA, DIGEST, UPLOAD)
            self.assertEqual(origin.route.read_text(), origin.old_route_text)
            self.assertNotIn(("stop", "api", "18180"), origin.events)

    def test_reload_waits_for_all_old_listeners_but_allows_draining(self):
        with patch.object(release, "nginx_workers", return_value=(10, {11, 12, 13})), \
                patch.object(release, "retiring_workers", side_effect=[set(), {11}, {11, 12}]), \
                patch.object(release.time, "sleep") as sleep:
            release.wait_for_handoff((10, {11, 12}))
            self.assertEqual(sleep.call_count, 2)

    def test_reload_requires_new_worker_and_stable_master(self):
        with patch.object(release, "nginx_workers", return_value=(11, {12})), \
                self.assertRaisesRegex(RuntimeError, "master changed"):
            release.wait_for_handoff((10, {9}))
        with patch.object(release, "nginx_workers", return_value=(10, {9})), \
                patch.object(release, "retiring_workers", return_value={9}), \
                patch.object(release.time, "sleep"), \
                patch.object(release.time, "monotonic", side_effect=[0, 1, 11]), self.assertRaises(TimeoutError):
            release.wait_for_handoff((10, {9}))
