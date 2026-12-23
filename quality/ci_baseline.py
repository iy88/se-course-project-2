"""Find the last successful, reproducible merge tree of this pull request."""

import json
import os
import re
import subprocess
from urllib.parse import urlencode


def run_git(*args):
    return subprocess.check_output(["git", *args])


def actions(path):
    endpoint = f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/{path}"
    return json.loads(subprocess.check_output(["gh", "api", endpoint], timeout=25))


def previous_success():
    # The nested pull_requests[].head.sha can reflect a *later* push. Only the
    # run's own head_sha identifies the revision tested by that run.
    env = os.environ
    query = urlencode({"event": "pull_request", "branch": env["GITHUB_HEAD_REF"],
                       "status": "success", "per_page": 100})
    runs = actions(f"workflows/ci.yml/runs?{query}")["workflow_runs"]
    for run in runs:
        # An all-skipped label event can appear among successful runs without a gate.
        if run.get("display_title") == "Ignored PR label":
            continue
        if (run["run_number"] < int(env["GITHUB_RUN_NUMBER"])
                and run["event"] == "pull_request" and run["conclusion"] == "success"
                and run["status"] == "completed"
                and run["head_branch"] == env["GITHUB_HEAD_REF"]
                and run["head_repository"]["full_name"] == env["GITHUB_REPOSITORY"]
                and any(pr["number"] == int(env["PR_NUMBER"]) for pr in run["pull_requests"])):
            return run
    return None


def verified_tree(run, base):
    # Require the successful gate from that exact attempt. No archived logs,
    # retained artifacts or mutable PR base fields are needed.
    jobs = actions(f"runs/{run['id']}/attempts/{run['run_attempt']}/jobs")["jobs"]
    prefix = f"Verify plan {base} {run['head_sha']} "
    trees = [step["name"][len(prefix):] for job in jobs
             if job["name"] == "Quality Gate" and job["conclusion"] == "success"
             and job["head_sha"] == run["head_sha"]
             for step in job["steps"]
             if step["conclusion"] == "success" and step["name"].startswith(prefix)]
    if len(trees) != 1 or not re.fullmatch("[0-9a-f]{40}", trees[0]):
        return None
    return trees[0]


def pr_baseline(event_base, pr_head):
    parents = run_git("show", "-s", "--format=%P", "HEAD").decode().split()
    if len(parents) != 2 or parents[1] != pr_head:
        raise ValueError("unexpected PR merge parents")
    base = parents[0]
    reason = f"whole PR against {base[:8]}"
    if base != event_base:
        # GitHub can send the old base even though it checked out a newer merge.
        run_git("merge-base", "--is-ancestor", event_base, base)
        reason += f" (event base {event_base[:8]})"
    if os.environ.get("PR_ACTION") != "synchronize":
        return base, reason
    run = previous_success()
    if not run:
        return base, f"{reason} · no previous successful run"
    prior = run["head_sha"]
    tree = verified_tree(run, base)
    if not tree or prior == pr_head:
        return base, f"{reason} · base changed or no distinct verified merge"
    # Old synthetic merge commits may not be in the checkout. Rebuild the
    # actual tested tree, including main's changes, and verify its object ID.
    run_git("merge-base", "--is-ancestor", prior, pr_head)
    rebuilt = run_git("merge-tree", "--write-tree", base, prior).decode().strip()
    if rebuilt != tree:
        raise ValueError("prior merge tree could not be reproduced")
    return tree, f"incremental from run {run['id']} ({prior[:8]}) · tested base {base[:8]}"
