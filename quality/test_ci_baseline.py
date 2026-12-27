"""Exercise selection against real merge trees and recorded Actions response shapes."""

from contextlib import chdir
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import yaml

from backend_shards import QUALITY
from check_resources import verify_prompts
from ci_paths import EXPERIMENTS, changed_areas
from ci_scope import AREAS, job_areas, reconcile, select


def git(*args):
    return subprocess.check_output(["git", "-c", "user.name=Tester", "-c", "user.email=ci@example.test",
                                    "-c", "commit.gpgsign=false", *args], text=True).strip()


def commit(path):
    file = Path(path)
    file.parent.mkdir(exist_ok=True, parents=True)
    file.write_text(path)
    git("add", path)
    git("commit", "-qm", path)
    return git("rev-parse", "HEAD")


class PackagedPromptTest(unittest.TestCase):
    def test_single_missing_or_broken_input_fails_the_selected_check(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        replay = Path("loadtest/resources/prompts")
        experiments = [Path(app) / "server/src/main/resources/prompts" for app in EXPERIMENTS]
        for folder in [replay, *experiments]:
            shutil.copytree(QUALITY.parent / folder, root / folder)
        benchmark = Path("experiments/rag-mvp/benchmark/question.txt")
        (root / benchmark.parent).mkdir(parents=True)
        shutil.copyfile(QUALITY.parent / benchmark, root / benchmark)
        verify_prompts(root)
        for path in (benchmark, replay / "question.txt", replay / "reasoning.txt", replay / "record-question.mustache",
                     experiments[0] / "system.txt", experiments[1] / "empty.txt",
                     experiments[0] / "material.st", experiments[1] / "question.st"):
            with self.subTest(path=path):
                self.assertEqual(changed_areas([path.as_posix()]), {"tooling"})
                file = root / path
                original = file.read_bytes()
                file.unlink()
                with self.assertRaises(FileNotFoundError):
                    verify_prompts(root)
                file.write_bytes(b" " if path.suffix == ".txt" else b"{{unknown}}")
                with self.assertRaises(ValueError):
                    verify_prompts(root)
                file.write_bytes(original)
        verify_prompts(root)


class BaselineTest(unittest.TestCase):
    def setUp(self):
        folder = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(chdir(folder))
        git("init", "-q", "-b", "main")
        self.event_base = commit("README.md")
        self.base = commit("docs/new.md")
        git("checkout", "-qb", "integration", self.event_base)
        self.citations = Path("backend/qa/src/test/resources/citation-cases.tsv")
        commit(str(self.citations))
        self.body = Path("backend/maintenance/src/main/resources/demo/academy/topic/intro.md")
        commit(str(self.body))
        self.previous = commit("backend/Service.java")
        self.tree = git("merge-tree", "--write-tree", self.base, self.previous)
        self.current = commit("frontend/apps/user-web/src/page.tsx")
        self.merge()
        self.enterContext(patch.dict(os.environ, {
            "PR_ACTION": "synchronize", "GITHUB_REPOSITORY": "org/project", "PR_NUMBER": "128",
            "GITHUB_HEAD_REF": "integration/test", "GITHUB_RUN_NUMBER": "42",
        }))
        self.run_data = {
            "id": 101, "run_number": 39, "head_sha": self.previous, "run_attempt": 2,
            "event": "pull_request", "status": "completed", "conclusion": "success",
            "head_repository": {"full_name": "org/project"}, "head_branch": "integration/test",
            "pull_requests": [{"number": 128, "head": {"sha": self.current}}],
        }
        self.step = {"name": f"Verify plan {self.base} {self.previous} {self.tree}", "conclusion": "success"}
        self.gate = {"name": "Quality Gate", "head_sha": self.previous,
                     "conclusion": "success", "steps": [self.step]}
        self.api = self.enterContext(patch("ci_baseline.actions"))
        self.api.side_effect = self.api_results

    def merge(self):
        git("checkout", "-q", "main")
        git("merge", "--no-ff", "-qm", "candidate", self.current)
        self.head = git("rev-parse", "HEAD")

    def api_results(self, path):
        if path.startswith("workflows/ci.yml/runs?"):
            self.assertIn("branch=integration%2Ftest", path)
            self.assertIn("status=success", path)
            return {"workflow_runs": [self.run_data]}
        self.assertEqual(path, "runs/101/attempts/2/jobs")
        return {"jobs": [self.gate]}

    def plan(self):
        return select("pull_request", self.event_base, self.head, pr_head=self.current)

    def test_stale_event_base_and_updated_pr_metadata_use_the_tested_trees(self):
        areas, reason = self.plan()
        self.assertEqual(areas, {"frontend", "user", "tooling", "metrics"})
        self.assertIn("incremental from run 101", reason)
        self.assertIn("1 changed paths", reason)

    def test_frontend_only_gate_skips_every_backend_job_and_reports_no_coverage(self):
        areas, _ = self.plan()
        jobs = {job: {"result": "success" if area in areas else "skipped"}
                for job, area in job_areas().items()}
        jobs["quality-tools"]["outputs"] = {"metrics": "success"}
        jobs["changes"] = {"result": "success", "outputs": {
            "scope": json.dumps({area: area in areas for area in AREAS})}}
        lines, errors = reconcile(jobs)
        self.assertEqual(errors, [])
        self.assertTrue(all(job["result"] == "skipped" for name, job in jobs.items()
                            if name.startswith("backend-")))
        self.assertIn("no previous report reused", lines[0])

    def test_shared_inputs_in_incremental_merges(self):
        for operation, expected_count in (("modify", 1), ("delete", 1), ("rename", 2), ("docs", 3), ("mixed", 4),
                                          ("asset-modify", 1), ("asset-delete", 1), ("asset-rename", 2),
                                          ("asset-add", 1)):
            with self.subTest(operation=operation):
                git("checkout", "-q", self.previous)
                if operation == "asset-modify":
                    self.body.write_text("new text")
                elif operation == "asset-delete":
                    self.body.unlink()
                elif operation == "asset-rename":
                    self.body.rename("guide.md")
                elif operation == "asset-add":
                    image = Path("backend/maintenance/src/main/resources/demo/qa/plot.png")
                    image.parent.mkdir(parents=True, exist_ok=True)
                    image.write_bytes(b"plot")
                elif operation == "modify":
                    self.citations.write_text("new shared case")
                elif operation == "delete":
                    self.citations.unlink()
                elif operation == "rename":
                    self.citations.rename(self.citations.with_name("other.tsv"))
                else:
                    for path in ("backend/maintenance/src/main/resources/docs/overview.png",
                                 "frontend/apps/user-web/guide.MD", "docs/design/prototype-draft/index.html"):
                        asset = Path(path)
                        asset.parent.mkdir(parents=True, exist_ok=True)
                        asset.write_bytes(b"fixture")
                    if operation == "mixed":
                        Path("backend/Service.java").write_text("service")
                git("add", "--all")
                git("commit", "-qm", operation)
                self.current = git("rev-parse", "HEAD")
                git("checkout", "-q", self.base)
                git("merge", "--no-ff", "-qm", "new candidate", self.current)
                self.head = git("rev-parse", "HEAD")
                areas, reason = self.plan()
                expected = {"backend", "frontend", "tooling", "metrics"}
                if operation.startswith("asset-"):
                    expected = {"tooling"}
                elif operation == "docs":
                    expected = set()
                elif operation == "mixed":
                    expected = {"backend", "tooling", "metrics"}
                self.assertEqual(areas, expected)
                self.assertIn("incremental from run 101", reason)
                self.assertIn(f"{expected_count} changed paths", reason)

    def test_failed_cancelled_and_unrelated_runs_cannot_hide_backend_changes(self):
        for change in ({"conclusion": "failure"}, {"conclusion": "cancelled"}, {"status": "in_progress"},
                       {"pull_requests": [{"number": 129}]}, {"event": "push"}, {"run_number": 42},
                       {"head_repository": {"full_name": "fork/project"}}):
            with self.subTest(change=change), patch.dict(self.run_data, change):
                self.assertEqual(self.plan()[0], {"backend", "frontend", "user", "tooling", "metrics"})

    def test_failed_backend_followed_by_frontend_still_includes_backend(self):
        git("checkout", "-q", "integration")
        failed = commit("backend/More.java")
        self.current = commit("frontend/packages/ui/shared.css")
        git("checkout", "-q", self.base)
        git("merge", "--no-ff", "-qm", "new candidate", self.current)
        self.head = git("rev-parse", "HEAD")
        self.api.side_effect = [{"workflow_runs": [
            dict(self.run_data, head_sha=failed, conclusion="failure", run_number=41),
            dict(self.run_data, conclusion="cancelled", run_number=40), self.run_data,
        ]}, {"jobs": [self.gate]}]
        areas, reason = self.plan()
        self.assertEqual(areas, AREAS)
        self.assertIn("3 changed paths", reason)

    def test_changed_main_missing_proof_or_failed_gate_rechecks_whole_pr(self):
        for change in ({"steps": []}, {"conclusion": "failure"}, {"head_sha": self.current},
                       {"steps": [dict(self.step, conclusion="skipped")]},
                       {"steps": [dict(self.step, name=self.step["name"].replace(self.base, self.event_base))]}):
            with self.subTest(change=change), patch.dict(self.gate, change):
                self.assertIn("whole PR", self.plan()[1])

    def test_rewritten_head_cannot_reuse_a_success_from_the_discarded_history(self):
        git("checkout", "-qb", "rewritten", self.event_base)
        self.current = commit("frontend/apps/admin-web/new.ts")
        git("checkout", "-q", self.base)
        git("merge", "--no-ff", "-qm", "rewritten candidate", self.current)
        self.head = git("rev-parse", "HEAD")
        self.assertEqual(self.plan()[0], AREAS)

    def test_new_main_uses_the_full_pr_against_the_actual_base(self):
        git("checkout", "-qb", "updated-main", self.base)
        updated = commit("frontend/apps/admin-web/unrelated.ts")
        git("merge", "--no-ff", "-qm", "updated candidate", self.current)
        self.head = git("rev-parse", "HEAD")
        areas, reason = self.plan()
        self.assertEqual(areas, {"backend", "frontend", "user", "tooling", "metrics"})
        self.assertIn(f"whole PR against {updated[:8]}", reason)

    def test_legacy_ignored_labels_do_not_hide_the_last_verified_gate(self):
        ignored = dict(self.run_data, id=102, run_number=40, display_title="Ignored PR label")
        self.api.side_effect = [{"workflow_runs": [ignored, self.run_data]}, {"jobs": [self.gate]}]
        self.assertIn("incremental from run 101", self.plan()[1])
        self.api.assert_called_with("runs/101/attempts/2/jobs")

    def test_open_and_reopen_do_not_look_up_prior_success(self):
        for action in ("opened", "reopened"):
            with patch.dict(os.environ, PR_ACTION=action):
                self.assertIn("whole PR", self.plan()[1])
        self.api.assert_not_called()

    def test_api_failure_tampering_and_bad_parents_never_narrow_scope(self):
        with patch.dict(self.step, name=self.step["name"].replace(self.tree, "d" * 40)):
            self.assertEqual(self.plan()[0], AREAS)
        self.api.side_effect = subprocess.TimeoutExpired("gh", 25)
        self.assertEqual(self.plan()[0], AREAS)
        self.assertEqual(select("pull_request", self.event_base, self.head, pr_head=self.previous)[0], AREAS)
        self.assertEqual(select("pull_request", self.current, self.head, pr_head=self.current)[0], AREAS)

    def test_workflow_records_the_tree_on_the_gate_step(self):
        workflow = yaml.load((QUALITY.parent / ".github/workflows/ci.yml").read_text(), Loader=yaml.BaseLoader)
        changes = workflow["jobs"]["changes"]
        self.assertEqual(changes["permissions"], {"actions": "read", "contents": "read"})
        self.assertIn("%P %T", changes["steps"][-1]["run"])
        self.assertEqual(changes["outputs"]["candidate"], "${{ steps.plan.outputs.candidate }}")
        gate = workflow["jobs"]["quality-gate"]["steps"]
        self.assertIn("ci_scope.py gate", gate[-1]["run"])
        self.assertEqual(gate[-1]["name"], "Verify plan ${{ needs.changes.outputs.candidate }}")
