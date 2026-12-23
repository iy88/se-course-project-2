"""Select CI checks from the verified change range, then reconcile the plan against GitHub's job results."""

from functools import cache
import json
import os
import re
import subprocess
import sys
from pathlib import Path

from backend_shards import load_shards
from ci_baseline import pr_baseline, run_git
from ci_paths import ALL_AREAS as AREAS, changed_areas


@cache
def job_areas():
    return {
        "backend-build": "backend",
        **{f"backend-{shard}": "backend" for shard in load_shards()},
        "backend-coverage": "backend",
        "frontend": "frontend",
        "frontend-e2e-user": "user",
        "frontend-e2e-admin": "admin",
        "quality-tools": "tooling",
    }


def select(event, base, head, force=False, pr_head=None):
    if force:
        return AREAS, "full-ci label · all checks required"
    if event not in ("pull_request", "push"):
        return AREAS, "manual or unfiltered event · all checks required"
    if not re.fullmatch("[0-9a-f]{40}", base) or base == "0" * 40:
        return AREAS, "missing base"
    try:
        if run_git("rev-parse", "HEAD").decode().strip() != head:
            return AREAS, "checkout differs from event"
        reason = "push"
        if event == "pull_request":
            base, reason = pr_baseline(base, pr_head)
        diff = run_git("diff", "--name-only", "--no-renames", "-z", base, "HEAD", "--")
    except (OSError, subprocess.SubprocessError, KeyError, TypeError, ValueError) as error:
        return AREAS, f"unverified revision range ({type(error).__name__}) · all checks required"
    if not diff or not diff.endswith(b"\0"):
        return AREAS, "empty or incomplete diff"
    paths = [os.fsdecode(path) for path in diff[:-1].split(b"\0")]
    return changed_areas(paths), f"{reason} · {len(paths)} changed paths · {base[:8]} to {head[:8]}"


def summarize(lines):
    print(*lines, sep="\n")
    with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as output:
        print(*lines, sep="\n", file=output)


def detect():
    selected, reason = select(os.environ["GITHUB_EVENT_NAME"], os.environ["BASE_SHA"],
                              os.environ["GITHUB_SHA"], os.environ["FULL_CI"] == "true",
                              os.environ.get("PR_HEAD"))
    if not selected <= AREAS:
        raise ValueError("unrecognized check area")
    scope = {area: area in selected for area in sorted(AREAS)}
    summarize(["### Changed areas", "", reason, ""] +
              [f"- {area} — {'run' if run else 'skip'}" for area, run in scope.items()])
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as output:
        print("scope=" + json.dumps(scope), file=output)


def reconcile(needs):
    jobs = job_areas()
    if needs.keys() != jobs.keys() | {"changes"} or needs["changes"]["result"] != "success":
        raise ValueError("change detection failed or the required job set is incomplete")
    scope = json.loads(needs["changes"]["outputs"]["scope"])
    if not isinstance(scope, dict) or scope.keys() != AREAS or any(type(flag) is not bool for flag in scope.values()):
        raise ValueError("invalid CI scope")
    if (scope["user"] or scope["admin"]) and not scope["frontend"]:
        raise ValueError("an E2E selection requires frontend checks")
    if (scope["backend"] or scope["frontend"]) and not scope["tooling"]:
        raise ValueError("application checks require tooling checks")
    if scope["metrics"] and not (scope["backend"] or scope["frontend"]):
        raise ValueError("source metrics require an application check")
    errors, lines = [], []
    if not scope["backend"]:
        lines.append("- Backend coverage — not measured (no backend impact, no previous report reused)")
    for job, area in jobs.items():
        result = needs[job]["result"]
        expected = "success" if scope[area] else "skipped"
        lines.append(f"- {job} — {result} (expected {expected})")
        if result != expected:
            errors.append(job)
    if scope["tooling"]:
        result = needs["quality-tools"].get("outputs", {}).get("metrics")
        expected = "success" if scope["metrics"] else "skipped"
        lines.append(f"- Source metrics — {result} (expected {expected})")
        if result != expected and "quality-tools" not in errors:
            errors.append("quality-tools")
    return lines, errors


def gate():
    lines, errors = reconcile(json.loads(os.environ["CHECKS"]))
    summarize([f"### Quality Gate · {os.environ['GITHUB_SHA']} (attempt {os.environ['GITHUB_RUN_ATTEMPT']})",
               "", "- changes — success", *lines])
    if errors:
        raise SystemExit("Unexpected job results: " + ", ".join(errors))


if __name__ == "__main__":
    if sys.argv[1:] == ["detect"]:
        detect()
    elif sys.argv[1:] == ["gate"]:
        gate()
    else:
        raise SystemExit("Usage: ci_scope.py detect|gate")
