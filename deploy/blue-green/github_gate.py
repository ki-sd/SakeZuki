#!/usr/bin/env python3
"""Require a successful, completed push run of the repository's verify workflow."""
import json
import os
import re
import sys
import urllib.error
import urllib.request

REPO = "ki-sd/SakeZuki"
ROOT = f"https://api.github.com/repos/{REPO}"
REQUIRED = {"verify", "Windows R2 사전점검 오프라인 검증"}


def read(path):
    request = urllib.request.Request(ROOT + path, headers={
        "Accept": "application/vnd.github+json",
        "Authorization": "Bearer " + os.environ["GITHUB_VERIFY_TOKEN"],
        "X-GitHub-Api-Version": "2022-11-28",
    })
    with urllib.request.urlopen(request, timeout=15) as response:
        return json.load(response)


def gate(sha):
    branch = read("/branches/main")
    if branch["commit"]["sha"] != sha:
        raise ValueError("Selected SHA is no longer the tip of remote main")
    runs = read(f"/actions/workflows/verify.yml/runs?branch=main&event=push&head_sha={sha}&per_page=100")
    matching = [run for run in runs["workflow_runs"] if run["head_sha"] == sha
                and run["head_branch"] == "main" and run["event"] == "push"
                and run["path"] == ".github/workflows/verify.yml"
                and (run.get("head_repository") or {}).get("full_name", "").lower() == REPO.lower()]
    if not matching:
        raise ValueError("No exact-SHA main push run for verify.yml")
    run = max(matching, key=lambda item: item["run_number"])
    if run["status"] != "completed" or run["conclusion"] != "success":
        raise ValueError(f"Verify run {run['id']} is {run['status']}/{run['conclusion']}")
    jobs = read(f"/actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs?per_page=100")
    passed = {job["name"] for job in jobs["jobs"] if job["head_sha"] == sha
              and job["status"] == "completed" and job["conclusion"] == "success"}
    if not REQUIRED <= passed:
        raise ValueError("Missing successful required jobs: " + ", ".join(sorted(REQUIRED - passed)))
    print(f"Verified main {sha} with GitHub Actions run {run['id']} attempt {run['run_attempt']}")


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2 or not re.fullmatch(r"[0-9a-f]{40}", sys.argv[1]):
            raise ValueError("Expected a full Git SHA")
        gate(sys.argv[1])
    except (KeyError, ValueError, OSError) as error:
        message = str(error) if isinstance(error, ValueError) else type(error).__name__
        if isinstance(error, urllib.error.HTTPError):
            message += f" HTTP {error.code}"
        sys.exit("GitHub deployment gate closed: " + message)
