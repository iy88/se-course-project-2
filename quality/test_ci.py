"""Exercise the published job graph and gate against path selection and job failures."""

import csv
import json
import subprocess
import unittest
from unittest.mock import patch

import yaml

from backend_shards import INVENTORY, QUALITY, load_shards
from ci_scope import AREAS, job_areas, reconcile, select
from shard_reports import KNOWN_SKIPS, PACKAGE


class WorkflowTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        workflow = QUALITY.parent / ".github/workflows/ci.yml"
        cls.workflow = yaml.load(workflow.read_text(encoding="utf-8"), Loader=yaml.BaseLoader)
        cls.jobs = cls.workflow["jobs"]
        cls.gate = cls.jobs["quality-gate"]
        cls.coverage = cls.jobs["backend-coverage"]
        cls.shards = load_shards()

    def test_full_ci_label_controls_scope_and_manual_dispatch_runs_everything(self):
        triggers = self.workflow["on"]
        self.assertIn("workflow_dispatch", triggers)
        self.assertTrue({"opened", "reopened", "synchronize", "labeled", "unlabeled"}
                        <= set(triggers["pull_request"]["types"]))
        plan = self.jobs["changes"]["steps"][-1]
        self.assertEqual(plan["env"]["FULL_CI"], "${{ contains(github.event.pull_request.labels.*.name, 'full-ci') }}")
        base, head = "b" * 40, "a" * 40
        with (patch("ci_scope.run_git", side_effect=[head.encode(), b"README.md\0"] * 2),
              patch("ci_scope.pr_baseline", return_value=(base, "whole PR"))):
            for forced, expected in ((False, set()), (True, AREAS), (False, set())):
                self.assertEqual(select("pull_request", base, head, force=forced)[0], expected)

    def test_unrelated_labels_cannot_replace_a_pending_run_or_publish_a_gate(self):
        ignored = "github.event.label.name && github.event.label.name != 'full-ci'"
        active = "!github.event.label.name || github.event.label.name == 'full-ci'"
        concurrency = self.workflow["concurrency"]
        group = " ".join(concurrency["group"].split())
        self.assertEqual(group, "${{ github.workflow }}-${{ " + ignored +
                         " && format('label-{0}', github.run_id) || github.event.pull_request.number || github.run_id }}")
        self.assertEqual(concurrency["cancel-in-progress"],
                         "${{ github.event_name == 'pull_request' && (" + active + ") }}")
        self.assertEqual(self.jobs["changes"]["if"], "${{ " + active + " }}")
        self.assertEqual(self.gate["if"], "always() && (" + active + ")")
        self.assertEqual(self.gate["name"], "${{ " + ignored + " && 'Ignored PR label' || 'Quality Gate' }}")
        self.assertIn(ignored + " && 'Ignored PR label' ||", self.workflow["run-name"])

    def test_all_required_jobs_are_direct_dependencies(self):
        tests = {f"backend-{name}" for name in self.shards}
        required = tests | {
            "changes", "backend-build", "backend-coverage", "frontend", "frontend-e2e-user",
            "frontend-e2e-admin", "quality-tools",
        }
        self.assertEqual(set(self.coverage["needs"]), tests | {"changes"})
        self.assertEqual(set(self.gate["needs"]), required)
        self.assertEqual(set(self.jobs), required | {"quality-gate"})
        for name, job in self.jobs.items():
            with self.subTest(job=name):
                self.assertNotIn("continue-on-error", job)
                for step in job["steps"]:
                    self.assertNotIn("continue-on-error", step)
        for app in ("admin", "user"):
            self.assertEqual(self.jobs[f"frontend-e2e-{app}"]["env"]["APP"], f"{app}-web")

    def test_metrics_are_the_only_conditional_tooling_step(self):
        job = self.jobs["quality-tools"]
        step, = [s for s in job["steps"] if "if" in s]
        self.assertEqual(step["id"], "metrics")
        self.assertEqual(step["run"], "python3 quality/check_metrics.py")
        self.assertEqual(step["if"], "fromJSON(needs.changes.outputs.scope).metrics")
        self.assertEqual(job["outputs"]["metrics"], "${{ steps.metrics.outcome }}")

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

    def test_scope_conditions_and_artifact_selection(self):
        for name, area in job_areas().items():
            job = self.jobs[name]
            self.assertEqual(job["if"], f"fromJSON(needs.changes.outputs.scope).{area}")
            if name != "backend-coverage":
                self.assertEqual(job["needs"], "changes")
        gate_step = self.gate["steps"][-1]
        self.assertEqual(gate_step["env"]["CHECKS"], "${{ toJSON(needs) }}")
        self.assertEqual(gate_step["run"], "python3 quality/ci_scope.py gate")
        self.assertEqual(self.jobs["changes"]["outputs"]["scope"], "${{ steps.plan.outputs.scope }}")
        self.assertCountEqual(self.coverage["steps"][-1]["run"].split()[3:], self.shards.keys())
        download = next(step for step in self.coverage["steps"] if "download-artifact" in step.get("uses", ""))
        self.assertEqual(download["with"]["pattern"], "{unit,it-*}")

    def test_cleanup_runs_after_any_conclusion_without_checking_out_pr_code(self):
        path = QUALITY.parent / ".github/workflows/cleanup-ci-artifacts.yml"
        cleanup = yaml.load(path.read_text(encoding="utf-8"), Loader=yaml.BaseLoader)
        self.assertEqual(cleanup["on"], {"workflow_run": {
            "workflows": [self.workflow["name"]], "types": ["completed"]}})
        self.assertEqual(cleanup["permissions"], {"actions": "write"})
        job = cleanup["jobs"]["cleanup"]
        self.assertEqual(job["if"], "github.event.workflow_run.event != 'pull_request' || "
                         "github.event.workflow_run.display_title != 'Ignored PR label'")
        step, = job["steps"]
        self.assertNotIn("if", step)
        self.assertNotIn("uses", step)
        self.assertEqual(step["env"]["RUN_ID"], "${{ github.event.workflow_run.id }}")
        self.assertEqual(step["env"]["ATTEMPT"], "${{ github.event.workflow_run.run_attempt }}")
        for shard in self.shards:
            steps = self.jobs[f"backend-{shard}"]["steps"]
            upload = next(s for s in steps if "upload-artifact" in s.get("uses", ""))
            self.assertEqual(upload["with"]["retention-days"], "1")

    def test_gate_accepts_only_planned_skips_and_rejects_missing_results(self):
        for selected in (AREAS, {"tooling"}, {"frontend", "tooling"}, {"backend", "tooling", "metrics"},
                         {"frontend", "user", "tooling", "metrics"}, set()):
            scope = {area: area in selected for area in AREAS}
            planned = {job: {"result": "success" if scope[area] else "skipped"}
                       for job, area in job_areas().items()}
            if scope["tooling"]:
                planned["quality-tools"]["outputs"] = {"metrics": "success" if scope["metrics"] else "skipped"}
            planned["changes"] = {"result": "success", "outputs": {"scope": json.dumps(scope)}}
            self.assertEqual(reconcile(planned)[1], [])
            for job in planned:
                for outcome in ("skipped", "failure", "cancelled", None):
                    if outcome == planned[job]["result"]:
                        continue
                    with self.subTest(job=job, outcome=outcome, selected=selected):
                        checks = planned.copy()
                        if outcome is None:
                            del checks[job]
                        else:
                            checks[job] = {"result": outcome}
                        if job == "changes" or outcome is None:
                            with self.assertRaises(ValueError):
                                reconcile(checks)
                        else:
                            self.assertEqual(reconcile(checks)[1], [job])
            if scope["tooling"]:
                for outcome in (None, "failure", "cancelled", "skipped" if scope["metrics"] else "success"):
                    planned["quality-tools"]["outputs"] = {"metrics": outcome} if outcome else {}
                    self.assertEqual(reconcile(planned)[1], ["quality-tools"])
            for bad in ("", "null", "{}", json.dumps({**scope, "backend": "false"}),
                        json.dumps({**scope, "user": True, "frontend": False}),
                        json.dumps({**scope, "backend": True, "tooling": False}),
                        json.dumps({**scope, "backend": False, "frontend": False, "metrics": True})):
                planned["changes"]["outputs"]["scope"] = bad
                with self.assertRaises(ValueError):
                    reconcile(planned)

    @patch("ci_scope.run_git")
    @patch("ci_scope.pr_baseline")
    def test_pr_diff_covers_both_sides_of_moves_and_embedded_newlines(self, baseline, git):
        base, head = "b" * 40, "a" * 40
        paths = b"backend/service/Foo.java\0frontend/apps/admin-web/src/new\nfile.ts\0"
        baseline.return_value = base, "whole PR"
        git.side_effect = [head.encode(), paths]
        self.assertEqual(select("pull_request", base, head)[0], {"backend", "frontend", "admin", "tooling", "metrics"})
        git.assert_called_with("diff", "--name-only", "--no-renames", "-z", base, "HEAD", "--")

    @patch("ci_scope.run_git")
    @patch("ci_scope.pr_baseline", side_effect=ValueError("unverified"))
    def test_manual_and_unknown_changes_fall_back_to_all_checks(self, baseline, git):
        base, head = "b" * 40, "a" * 40
        for event, revision, force in (("workflow_dispatch", "", False), ("push", "0" * 40, False),
                                       ("pull_request", base, True)):
            self.assertEqual(select(event, revision, head, force)[0], AREAS)
        git.assert_not_called()
        git.side_effect = [head.encode(), head.encode(), b"", head.encode(),
                           subprocess.CalledProcessError(1, "git diff")]
        for event in ("pull_request", "push", "push"):
            self.assertEqual(select(event, base, head)[0], AREAS)
