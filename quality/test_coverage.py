from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

import check_coverage


class CoverageTest(unittest.TestCase):
    def test_uses_raw_counts_before_rounding_and_requires_a_denominator(self):
        self.assertTrue(check_coverage.passes(85, 100, 85))
        self.assertTrue(check_coverage.passes(65, 100, 65))
        self.assertFalse(check_coverage.passes(84999, 100000, 85))
        self.assertFalse(check_coverage.passes(0, 0, 65))

    def test_rejects_missing_and_unexpected_modules(self):
        report = ET.fromstring("<report><group name='adapter'/></report>")
        for expected in ({"adapter", "api"}, set()):
            with self.subTest(expected=expected), self.assertRaises(ValueError):
                check_coverage.scopes(report, expected)

    def test_missing_or_malformed_report_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory, "jacoco.xml")
            with patch.object(check_coverage, "REPORT", report), patch.dict(check_coverage.os.environ, {}, clear=True):
                with patch("builtins.print"):
                    self.assertEqual(check_coverage.main(), 1)
                    report.write_text("<report><group>", encoding="utf-8")
                    self.assertEqual(check_coverage.main(), 1)

    def test_aggregates_counts_and_accepts_resource_only_modules(self):
        report = ET.fromstring("""
            <report><group name="a"><counter type="LINE" covered="9" missed="1"/></group>
            <group name="b"><counter type="LINE" covered="70" missed="20"/></group>
            <group name="migrations"/>
            <counter type="LINE" covered="79" missed="21"/></report>
        """)
        groups = check_coverage.scopes(report, {"a", "b", "migrations"})
        self.assertEqual(check_coverage.measure(report, groups, "LINE"), (79, 100))
        self.assertEqual(check_coverage.measure(report, groups, "BRANCH"), (0, 0))
        groups[1].remove(groups[1].find("counter"))
        with self.assertRaises(ValueError):
            check_coverage.measure(report, groups, "LINE")
