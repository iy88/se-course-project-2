import csv
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from backend_shards import FIELDS, QUALITY, load_shards


class BackendShardsTest(unittest.TestCase):
    def setUp(self):
        workspace = tempfile.TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.backend = Path(workspace.name)
        (self.backend / "pom.xml").write_text(
            '<project xmlns="http://maven.apache.org/POM/4.0.0">'
            "<modules><module>library</module><module>service</module></modules></project>",
            encoding="utf-8",
        )
        self.write_source("library", "NestedTest", """
class NestedTest {
    @Nested
    class InnerTest {
        @Test void checksNestedBehavior() {}
    }
}
class TestHelper {}
""")
        self.write_source("service", "ExampleITCase", """
abstract class AbstractProbeIT {
    @Test void sharedCheck() {}
}
class ExampleITCase extends AbstractProbeIT {}
""")
        self.inventory = self.backend / "inventory.tsv"
        self.rows = [
            ("service", "failsafe", "sample.ExampleITCase", "it-postgres", "postgres", "1.100", "1", "0"),
            ("library", "surefire", "sample.NestedTest", "unit", "-", "-", "-", "-"),
        ]

    def write_source(self, module, name, declaration):
        directory = self.backend / module / "src/test/java/sample"
        directory.mkdir(parents=True, exist_ok=True)
        (directory / f"{name}.java").write_text(f"package sample;\n{declaration}", encoding="utf-8")

    def write_inventory(self, rows):
        with self.inventory.open("w", encoding="utf-8", newline="") as stream:
            writer = csv.writer(stream, delimiter="\t")
            writer.writerow(FIELDS)
            writer.writerows(rows)

    def test_uses_outer_selectors_and_excludes_abstract_bases_and_helpers(self):
        self.write_inventory(self.rows)
        self.assertEqual(load_shards(self.inventory, self.backend), {
            "it-postgres": {"service": ["sample.ExampleITCase"]},
            "unit": {"library": ["sample.NestedTest"]},
        })

    def test_rejects_new_classes_without_a_mapping(self):
        self.write_source("service", "TestNew", "class TestNew { @Test void checksInput() {} }")
        self.write_inventory(self.rows)
        with self.assertRaisesRegex(ValueError, r"missing Maven test classes: service sample\.TestNew"):
            load_shards(self.inventory, self.backend)

    def test_rejects_duplicate_mappings(self):
        self.write_inventory([*self.rows, self.rows[0]])
        with self.assertRaisesRegex(ValueError, r"duplicate mapping for service sample\.ExampleITCase"):
            load_shards(self.inventory, self.backend)

    def test_rejects_stale_mapping(self):
        self.write_inventory([*self.rows, (
            "service", "failsafe", "sample.DeletedIT", "it-postgres", "postgres", "-", "-", "-"
        )])
        with self.assertRaisesRegex(ValueError, r"no current Maven test class service sample\.DeletedIT"):
            load_shards(self.inventory, self.backend)

    def test_rejects_wrong_engine_and_shard(self):
        for engine, shard, message in (
            ("surefire", "unit", "belongs to failsafe"),
            ("failsafe", "unit", "invalid shard"),
        ):
            with self.subTest(engine=engine, shard=shard):
                module, _, fqcn, _, *metadata = self.rows[0]
                self.write_inventory([(module, engine, fqcn, shard, *metadata), self.rows[1]])
                with self.assertRaisesRegex(ValueError, message):
                    load_shards(self.inventory, self.backend)

    def test_cli_lists_classes_and_modules_for_current_inventory(self):
        module_to_classes = load_shards()["it-search"]
        command = [sys.executable, str(QUALITY / "backend_shards.py")]
        for args, expected in (
            (["it-search"], [fqcn for classes in module_to_classes.values() for fqcn in classes]),
            (["--modules", "it-search"], list(module_to_classes)),
        ):
            with self.subTest(args=args):
                result = subprocess.run([*command, *args], check=True, capture_output=True, text=True)
                self.assertEqual(result.stdout.strip().split(","), expected)


if __name__ == "__main__":
    unittest.main()
