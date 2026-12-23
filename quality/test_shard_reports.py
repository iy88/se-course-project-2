import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from xml.etree import ElementTree as ET

import shard_reports as reports

SHA = "a" * 40
UNIT = "io.github.iy88.project2.OuterTest"
IT = "io.github.iy88.project2.ProbeIT"
EXEC = b"\x01\xc0\xc0\x10\x07\x10"


class ShardReportsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.backend = self.root / "backend"
        self.inbox = self.root / "artifacts"
        self.output = self.root / "aggregate"
        self.shards = {"unit": {"module": [UNIT]}, "it": {"module": [IT]}}
        publish = patch.object(reports, "publish_summary")
        publish.start()
        self.addCleanup(publish.stop)

    def source_report(self, shard, name):
        return Path("module", "target", reports.reports_for(shard), f"TEST-{name}.xml")

    def write_report(self, shard, name, *, tests=1, skipped=0, failures=0, cases=None):
        backend = self.backend / shard
        path = backend / self.source_report(shard, name)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.parents[1].joinpath("jacoco.exec").write_bytes(EXEC)
        if cases is None:
            outcomes = ["skipped"] * skipped + ["failure"] * failures + [""] * (tests - skipped - failures)
            cases = "".join(
                f'<testcase classname="{name}" name="test{index}">'
                f'{f"<{outcome}/>" if outcome else ""}</testcase>'
                for index, outcome in enumerate(outcomes)
            )
        path.write_text(
            f'<testsuite name="{name}" tests="{tests}" time="1.25" skipped="{skipped}"'
            f' failures="{failures}" errors="0"><properties><property name="SECRET"'
            f' value="test-secret"/></properties>{cases}<system-out>test-secret</system-out></testsuite>',
            encoding="utf-8",
        )
        return path

    def collect(self, shard):
        return reports.collect(
            self.backend / shard, shard, self.shards[shard], self.inbox / shard, SHA
        )

    def restore(self):
        return reports.restore(self.output, self.shards, self.inbox, SHA)

    def archive(self):
        # Maven can report a nested class separately and leave the outer test container empty.
        self.write_report("unit", UNIT, tests=0)
        self.write_report("unit", UNIT + "$Nested")
        self.write_report("it", IT)
        for shard in self.shards:
            self.assertEqual(self.collect(shard), [])

    def assert_restore_fails(self, message):
        self.assertIn(message, "\n".join(self.restore()))
        self.assertFalse(self.output.exists())

    def test_restores_reports_and_distinct_exec_files_without_sensitive_xml_content(self):
        self.archive()
        self.assertEqual(self.restore(), [])
        for shard, name in (("unit", UNIT + "$Nested"), ("it", IT)):
            path = self.output / self.source_report(shard, name)
            self.assertEqual(ET.parse(path).getroot().attrib["name"], name)
            self.assertNotIn("test-secret", path.read_text(encoding="utf-8"))
            self.assertEqual(path.parents[1].joinpath(f"jacoco-{shard}.exec").read_bytes(), EXEC)
        self.assertIn("existing report or JaCoCo data", "\n".join(self.restore()))

    def test_rejects_wrong_revision_even_with_intact_reports(self):
        self.archive()
        path = self.inbox / "it" / reports.MANIFEST
        content = json.loads(path.read_text(encoding="utf-8"))
        content["sha"] = "b" * 40
        path.write_text(json.dumps(content), encoding="utf-8")
        self.assert_restore_fails("manifest shard or commit")

    def test_rejects_changed_execution_data(self):
        self.archive()
        data = self.inbox / "unit/module/target/jacoco.exec"
        data.write_bytes(EXEC + b"changed")
        self.assert_restore_fails("SHA-256 mismatch")

    def test_rejects_missing_shard_before_restoring_any_files(self):
        self.write_report("it", IT)
        self.assertEqual(self.collect("it"), [])
        self.assert_restore_fails("missing shard directory")

    def test_rejects_missing_xml_even_with_matching_manifest(self):
        self.archive()
        directory = self.inbox / "it"
        relative = self.source_report("it", IT)
        (directory / relative).unlink()
        manifest = directory / reports.MANIFEST
        content = json.loads(manifest.read_text(encoding="utf-8"))
        content["files"].pop(relative.as_posix())
        manifest.write_text(json.dumps(content), encoding="utf-8")
        self.assert_restore_fails("missing suite")

    def test_empty_suite_cannot_satisfy_a_selected_class(self):
        self.write_report("it", IT, tests=0)
        self.assertIn("missing suite", "\n".join(self.collect("it")))

    def test_rejects_unexpected_skips_and_preserves_counts_in_diagnostics(self):
        self.write_report("unit", UNIT)
        self.assertEqual(self.collect("unit"), [])
        self.write_report("it", IT, skipped=1)
        self.assertIn("unexpected skips", "\n".join(self.collect("it")))
        self.assertIn("1 skipped", (self.inbox / "it" / reports.SUMMARY).read_text(encoding="utf-8"))
        self.assert_restore_fails("unexpected skips")

    def test_rejects_duplicate_report_with_same_nested_test_case(self):
        duplicate_case = f'<testcase classname="{UNIT}$Nested" name="test0"/>'
        self.write_report("unit", UNIT, cases=duplicate_case)
        self.write_report("unit", UNIT + "$Nested", cases=duplicate_case)
        self.write_report("it", IT)
        self.assertEqual(self.collect("unit"), [])
        self.assertEqual(self.collect("it"), [])
        self.assert_restore_fails("duplicate test identity")

    def test_rejects_inconsistent_counts_and_still_collects_diagnostics(self):
        self.write_report("unit", UNIT)
        self.assertEqual(self.collect("unit"), [])
        self.write_report("it", IT, tests=9, cases=f'<testcase classname="{IT}" name="test0"/>')
        self.assertIn("test counts must match", "\n".join(self.collect("it")))
        self.assertTrue((self.inbox / "it" / reports.SUMMARY).is_file())
        self.assert_restore_fails("shard collection reported errors")

    def test_known_skip_requires_exact_module_class_and_count(self):
        with patch.dict(reports.KNOWN_SKIPS, {("module", "ProbeIT"): 2}):
            for tests, skipped, allowed in ((2, 2, True), (3, 2, False), (2, 1, False), (2, 0, True)):
                with self.subTest(tests=tests, skipped=skipped):
                    suite = reports.Suite("module", IT, tests, 0, 0, skipped, 0)
                    self.assertEqual(not reports.reconcile("it", {"module": [IT]}, [suite]), allowed)
