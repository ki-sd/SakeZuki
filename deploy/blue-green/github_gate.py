#!/usr/bin/env python3
"""Verify and download the release for the current main push."""
import hashlib
import io
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
import zipfile

REPO = "ki-sd/SakeZuki"
ROOT = f"https://api.github.com/repos/{REPO}"
REQUIRED = {"verify", "Windows R2 사전점검 오프라인 검증", "운영 DB 실행기 격리 검증"}
PUBLISH = "ARM64 이미지 발행"
DIGEST = re.compile(r"sha256:[0-9a-f]{64}")
MAX_ARCHIVE = 64 * 1024
MAX_MANIFEST = 16 * 1024


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def github_open(path):
    request = urllib.request.Request(ROOT + path, headers={
        "Accept": "application/vnd.github+json",
        "Authorization": "Bearer " + os.environ["GITHUB_VERIFY_TOKEN"],
        "X-GitHub-Api-Version": "2022-11-28",
    })
    return urllib.request.build_opener(NoRedirect()).open(request, timeout=15)



def read(path):
    with github_open(path) as response:
        return json.load(response)


def gate(sha, *, publication=False):
    if not re.fullmatch(r"[0-9a-f]{40}", sha):
        raise ValueError("Expected a full Git SHA")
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
    run_id, attempt = run["id"], run["run_attempt"]
    if any(type(value) is not int or value <= 0 for value in (run_id, attempt)):
        raise ValueError("Invalid run ID or attempt")
    jobs = read(f"/actions/runs/{run_id}/attempts/{attempt}/jobs?per_page=100")["jobs"]
    required = REQUIRED | ({PUBLISH} if publication else set())
    for name in sorted(required):
        matching = [job for job in jobs if job["name"] == name]
        if len(matching) != 1 or not all((
            matching[0]["head_sha"] == sha,
            matching[0]["status"] == "completed",
            matching[0]["conclusion"] == "success",
        )):
            raise ValueError("Missing successful required job: " + name)
    return run


def download_archive(artifact_id):
    try:
        with github_open(f"/actions/artifacts/{artifact_id}/zip"):
            raise ValueError("Expected a signed artifact download redirect")
    except urllib.error.HTTPError as error:
        if error.code != 302:
            raise
        location = error.headers.get("Location", "")
    url = urllib.parse.urlsplit(location)
    if (url.scheme != "https" or url.username or url.password
            or not (url.hostname or "").endswith((".blob.core.windows.net", ".actions.githubusercontent.com"))):
        raise ValueError("Unexpected artifact download host")
    # The signed URL grants access. Only the GitHub API request carries the Jenkins token.
    with urllib.request.build_opener(NoRedirect()).open(location, timeout=30) as response:
        return response.read(MAX_ARCHIVE + 1)


def unique_object(pairs):
    values = {}
    for key, value in pairs:
        if key in values:
            raise ValueError("Duplicate JSON field in release manifest")
        values[key] = value
    return values


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def validate_manifest(body, sha, run, git_reader=None):
    git_reader = git_reader or git
    manifest = json.loads(body, object_pairs_hook=unique_object)
    release = manifest["release"]
    if (type(manifest["schema"]) is not int or manifest["schema"] != 1
            or manifest["repository"].lower() != REPO.lower()
            or type(manifest["run_id"]) is not int or manifest["run_id"] != run["id"]
            or type(manifest["run_attempt"]) is not int or manifest["run_attempt"] != run["run_attempt"]):
        raise ValueError("Manifest does not match the GitHub run and attempt")
    if (set(release) != {"sha", "generation", "migration", "backend", "frontend"} or release["sha"] != sha
            or type(release["generation"]) is not int
            or release["generation"] != int(git_reader("rev-list", "--first-parent", "--count", sha))
            or release["migration"] != git_reader("rev-parse", f"{sha}:backend/src/main/resources/db/migration")):
        raise ValueError("Release does not match checkout SHA, generation or Flyway tree")
    for kind in ("backend", "frontend"):
        digest = release[kind]
        if not isinstance(digest, str) or not DIGEST.fullmatch(digest) or manifest["images"][kind] != {
            "ref": f"ghcr.io/ki-sd/sakezuki-{kind}@{digest}", "revision": sha,
        }:
            raise ValueError(f"Unexpected {kind} image path, digest or revision")
    return release


def fetch_release(sha, git_reader=None, checkout_ref="HEAD", *, with_provenance=False):
    git_reader = git_reader or git
    if git_reader("rev-parse", "--is-shallow-repository") != "false" or git_reader("rev-parse", checkout_ref) != sha:
        raise ValueError("A full checkout of the selected SHA is required")
    run = gate(sha, publication=True)
    run_id, attempt = run["id"], run["run_attempt"]
    name = f"sakezuki-release-{run_id}-{attempt}"
    artifacts = read(f"/actions/runs/{run_id}/artifacts?name={name}&per_page=100")
    if artifacts["total_count"] != 1 or len(artifacts["artifacts"]) != 1:
        raise ValueError("Expected exactly one release artifact for this run attempt")
    artifact, = artifacts["artifacts"]
    embedded = artifact["workflow_run"]
    if (artifact["name"] != name or artifact["expired"] is not False
            or embedded["id"] != run_id or embedded["head_sha"] != sha or embedded["head_branch"] != "main"
            or embedded["repository_id"] != run["repository"]["id"]
            or embedded["head_repository_id"] != run["head_repository"]["id"]
            or not DIGEST.fullmatch(artifact.get("digest") or "")
            or type(artifact["id"]) is not int or artifact["id"] <= 0
            or type(artifact["size_in_bytes"]) is not int or not 0 < artifact["size_in_bytes"] <= MAX_ARCHIVE):
        raise ValueError("Expired release artifact or unexpected provenance")
    zipped = download_archive(artifact["id"])
    if len(zipped) > MAX_ARCHIVE or "sha256:" + hashlib.sha256(zipped).hexdigest() != artifact["digest"]:
        raise ValueError("Artifact archive digest or size mismatch")
    with zipfile.ZipFile(io.BytesIO(zipped)) as archive:
        members = archive.infolist()
        if (len(members) != 1 or members[0].filename != "release-manifest.json"
                or not 0 < members[0].file_size <= MAX_MANIFEST):
            raise ValueError("Unexpected release artifact contents")
        release = validate_manifest(archive.read(members[0]), sha, run, git_reader)
    current = gate(sha, publication=True)
    if (current["id"], current["run_attempt"]) != (run_id, attempt):
        raise ValueError("Publication changed while the artifact was being verified")
    print(f"Verified main {sha} with GitHub Actions run {run_id} attempt {attempt}", file=sys.stderr)
    if with_provenance:
        return release, {"run_id": run_id, "attempt": attempt, "artifact_sha256": artifact["digest"]}
    return release


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError("Expected a full Git SHA")
        print(json.dumps(fetch_release(sys.argv[1]), sort_keys=True))
    except (KeyError, TypeError, ValueError, OSError, RuntimeError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        # Unexpected downloader/parsing errors can contain signed URLs or untrusted manifest values.
        message = str(error) if type(error) is ValueError else type(error).__name__
        if isinstance(error, urllib.error.HTTPError):
            message += f" HTTP {error.code}"
        sys.exit("GitHub deployment gate closed: " + message)
