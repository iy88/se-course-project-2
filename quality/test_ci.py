"""Exercise the published job graph, including the actual final step on Linux."""

import csv
import json
import os
import subprocess
import sys
import unittest

import yaml

from backend_shards import INVENTORY, QUALITY, load_shards
from shard_reports import KNOWN_SKIPS, PACKAGE


class WorkflowTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        workflow = QUALITY.parent / ".github/workflows/ci.yml"
        cls.jobs = yaml.safe_load(workflow.read_text(encoding="utf-8"))["jobs"]
        cls.gate = cls.jobs["quality-gate"]
        cls.coverage = cls.jobs["backend-coverage"]
        cls.shards = load_shards()

    def test_all_required_jobs_are_direct_dependencies(self):
        tests = {f"backend-{name}" for name in self.shards}
        required = tests | {
            "backend-build", "backend-coverage", "frontend", "frontend-e2e-user",
            "frontend-e2e-admin", "source-metrics",
        }
        self.assertEqual(set(self.coverage["needs"]), tests)
        self.assertEqual(set(self.gate["needs"]), required)
        self.assertEqual(set(self.jobs), required | {"quality-gate"})
        self.assertEqual(self.gate["if"], "always()")
        for name, job in self.jobs.items():
            with self.subTest(job=name):
                self.assertNotIn("continue-on-error", job)
                for step in job["steps"]:
                    self.assertNotIn("continue-on-error", step)
        for app in ("admin", "user"):
            self.assertEqual(self.jobs[f"frontend-e2e-{app}"]["env"]["APP"], f"{app}-web")

    def test_service_dependencies_and_opt_in_suites_match_inventory(self):
        services = {name: set() for name in self.shards}
        with INVENTORY.open(encoding="utf-8") as stream:
            for row in csv.DictReader(stream, delimiter="\t"):
                key = row["module"], row["fqcn"].removeprefix(PACKAGE)
                if key in KNOWN_SKIPS:
                    self.assertEqual(str(KNOWN_SKIPS[key]), row["historical_skipped"])
                else:
                    services[row["shard"]].update(row["dependencies"].split(","))
        for shard, required in services.items():
            with self.subTest(shard=shard):
                job = self.jobs[f"backend-{shard}"]
                self.assertEqual(job["env"]["SHARD"], shard)
                self.assertEqual(set(job.get("services", {})), required - {"-"})

    @unittest.skipUnless(sys.platform.startswith("linux") or sys.platform == "darwin", "Actions uses bash")
    def test_gate_rejects_every_non_success_or_missing_result(self):
        script = self.gate["steps"][-1]["run"]
        self.assertEqual(self.gate["steps"][-1]["env"]["CHECKS"], "${{ toJSON(needs) }}")
        passed = {name: {"result": "success"} for name in self.gate["needs"]}

        def gate_code(checks):
            env = dict(os.environ, CHECKS=json.dumps(checks), GITHUB_STEP_SUMMARY=os.devnull,
                       GITHUB_SHA="abc", GITHUB_RUN_ATTEMPT="1")
            return subprocess.run(["bash", "-e", "-c", script], env=env, stdout=subprocess.DEVNULL).returncode

        self.assertEqual(gate_code(passed), 0)
        for job in passed:
            for outcome in ("skipped", "failure", "cancelled", None):
                with self.subTest(job=job, outcome=outcome):
                    checks = passed.copy()
                    if outcome is None:
                        del checks[job]
                    else:
                        checks[job] = {"result": outcome}
                    self.assertNotEqual(gate_code(checks), 0)
