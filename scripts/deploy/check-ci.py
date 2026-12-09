"""Require the official main push gate for the exact release commit."""
import json
import os
import re
import sys
from urllib.request import Request, urlopen

URL = "https://api.github.com/repos/iy88/se-course-project-2/actions/workflows/ci.yml/runs"


def require_green(sha, runs):
    candidates = [
        run for run in runs
        if run["head_sha"] == sha and run["head_branch"] == "main" and run["event"] == "push"
    ]
    if not candidates:
        raise ValueError(f"No main push CI run for {sha}")
    latest = max(candidates, key=lambda run: run["run_number"])
    if latest["status"] != "completed" or latest["conclusion"] != "success":
        raise ValueError(f"Main CI not green: {latest['html_url']}")
    return latest["html_url"]


def main(sha):
    if not re.fullmatch(r"[0-9a-f]{40}", sha):
        raise ValueError("Expected a full Git SHA")
    request = Request(f"{URL}?branch=main&event=push&head_sha={sha}&per_page=20", headers={
        "Authorization": f"Bearer {os.environ['PROJECT2_GITHUB_TOKEN']}",
        "Accept": "application/vnd.github+json",
    })
    with urlopen(request, timeout=15) as response:
        print("Verified main CI: " + require_green(sha, json.load(response)["workflow_runs"]))


if __name__ == "__main__":
    main(sys.argv[1])
