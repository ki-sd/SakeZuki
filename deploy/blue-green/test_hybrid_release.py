#!/usr/bin/env python3
"""Exercise CI publication and CD gates without GitHub writes, Docker or SSH."""
import copy
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import github_gate

ROOT = Path(__file__).resolve().parent
SHA, OLD_SHA, TREE = "a" * 40, "b" * 40, "c" * 40
RUN = {"id": 104, "run_attempt": 3, "run_number": 42, "head_sha": SHA, "head_branch": "main",
       "head_repository": {"full_name": github_gate.REPO, "id": 5}, "repository": {"id": 5},
       "event": "push", "path": ".github/workflows/verify.yml", "status": "completed", "conclusion": "success"}
NAMES = github_gate.REQUIRED | {github_gate.PUBLISH}


def publication():
    digests = {"backend": "sha256:" + "1" * 64, "frontend": "sha256:" + "2" * 64}
    return {"schema": 1, "repository": github_gate.REPO, "run_id": 104, "run_attempt": 3,
            "release": {"sha": SHA, "generation": 12, "migration": TREE, **digests},
            "images": {kind: {"ref": f"ghcr.io/ki-sd/sakezuki-{kind}@{digest}", "revision": SHA}
                       for kind, digest in digests.items()}}


def archive(manifest):
    result = io.BytesIO()
    with zipfile.ZipFile(result, "w") as zipped:
        zipped.writestr("release-manifest.json", json.dumps(manifest))
    return result.getvalue()


class PublicationGate(unittest.TestCase):
    def setUp(self):
        self.manifest = publication()
        self.run_info = copy.deepcopy(RUN)
        self.branch = SHA
        self.final_branch = SHA
        self.latest = self.run_info
        self.jobs = [{"name": name, "head_sha": SHA, "status": "completed", "conclusion": "success"} for name in NAMES]
        self.expired = False
        self.matches = 1
        self.mismatched_archive = False
        self.branches_read = 0

    def read(self, path):
        if path == "/branches/main":
            self.branches_read += 1
            return {"commit": {"sha": self.branch if self.branches_read == 1 else self.final_branch}}
        if "/workflows/" in path:
            return {"workflow_runs": [self.run_info if self.branches_read == 1 else self.latest]}
        if path.endswith("/jobs?per_page=100"):
            return {"jobs": self.jobs}
        self.assertIn("/artifacts?name=sakezuki-release-104-3&", path)
        zipped = archive(self.manifest)
        artifact = {"id": 53, "name": "sakezuki-release-104-3", "expired": self.expired, "size_in_bytes": len(zipped),
                    "digest": "sha256:" + hashlib.sha256(zipped).hexdigest(),
                    "workflow_run": {"id": 104, "head_sha": SHA, "head_branch": "main", "repository_id": 5, "head_repository_id": 5}}
        return {"total_count": self.matches, "artifacts": [artifact] * self.matches}

    def fetch(self):
        git = {"--is-shallow-repository": "false", "HEAD": SHA, SHA: "12",
               f"{SHA}:backend/src/main/resources/db/migration": TREE}
        self.branches_read = 0
        with patch("github_gate.read", side_effect=self.read), patch("github_gate.git", side_effect=lambda *args: git[args[-1]]), \
                patch("github_gate.download_archive", return_value=b"wrong" if self.mismatched_archive else archive(self.manifest)):
            return github_gate.fetch_release(SHA)

    def test_exact_successful_push_and_attempt(self):
        self.assertEqual(self.manifest["release"], self.fetch())

    def test_closed_for_non_push_failed_and_pending_checks(self):
        for field, value in [("event", "pull_request"), ("head_branch", "topic"), ("head_sha", OLD_SHA),
                             ("status", "in_progress"), ("conclusion", "failure")]:
            with self.subTest(field=field), patch.dict(self.run_info, {field: value}):
                with self.assertRaises(ValueError):
                    self.fetch()
        for name in ("Windows R2 사전점검 오프라인 검증", github_gate.PUBLISH):
            with self.subTest(name=name), patch.dict(next(job for job in self.jobs if job["name"] == name),
                                                     {"conclusion": "failure"}):
                with self.assertRaisesRegex(ValueError, name):
                    self.fetch()

    def test_closed_for_missing_duplicate_expired_or_corrupted_artifact(self):
        for field, value in (("matches", 0), ("matches", 2), ("expired", True), ("mismatched_archive", True)):
            with self.subTest(field=field), patch.object(self, field, value):
                with self.assertRaises(ValueError):
                    self.fetch()

    def test_closed_if_main_moves_or_a_new_attempt_starts(self):
        for field, value in (("branch", OLD_SHA), ("final_branch", OLD_SHA),
                             ("latest", {**RUN, "run_attempt": 4})):
            with self.subTest(field=field), patch.object(self, field, value):
                with self.assertRaises(ValueError):
                    self.fetch()

    def test_closed_for_invalid_manifest_fields(self):
        for fields, field, value in [
            (self.manifest, "run_attempt", 2), (self.manifest, "repository", "some/fork"),
            (self.manifest["release"], "sha", OLD_SHA), (self.manifest["release"], "generation", 13),
            (self.manifest["release"], "migration", OLD_SHA), (self.manifest["release"], "backend", "latest"),
            (self.manifest["images"]["backend"], "revision", OLD_SHA),
            (self.manifest["images"]["frontend"], "ref", "ghcr.io/some/fork:tag"),
        ]:
            with self.subTest(field=field), patch.dict(fields, {field: value}):
                with self.assertRaises(ValueError):
                    self.fetch()


class DeliveryShell(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.deploy = self.root / "deploy/blue-green"
        self.deploy.mkdir(parents=True)
        for script in ("deploy_verified.sh", "apply_verified_migration.sh", "publish_images.sh"):
            shutil.copyfile(ROOT / script, self.deploy / script)
        self.post_manifest = self.root / "sakezuki-release.json"
        self.post_manifest.write_text(json.dumps(publication()["release"]))
        self.calls = self.root / "calls"
        self.env = {**os.environ, "SAKEZUKI_DEPLOY_ENABLED": "true", "RELEASE_SHA": SHA,
                    "SSH_CALLS": str(self.calls), "ACTIVE_SHA": OLD_SHA, "ACTIVE_TREE": TREE}
        (self.deploy / "github_gate.py").write_text(
            "import os, pathlib, sys\nif os.getenv('REJECT'): sys.exit(1)\nprint(pathlib.Path('sakezuki-release.json').read_text(), end='')\n")
        (self.deploy / "ssh_release.sh").write_text(
            'echo "$1" >> "$SSH_CALLS"\nprintf \'{"active":{"sha":"%s","migration":"%s"}}\\n\' "$ACTIVE_SHA" "$ACTIVE_TREE"\n')

    def run_script(self, script):
        return subprocess.run(["bash", str(self.deploy / script)], cwd=self.root, env=self.env,
                              text=True, capture_output=True)

    def test_invalid_manifest_or_disabled_job_makes_no_ssh_calls(self):
        for env in ({"REJECT": "1"}, {"SAKEZUKI_DEPLOY_ENABLED": "false"}):
            with patch.dict(self.env, env):
                self.assertNotEqual(0, self.run_script("deploy_verified.sh").returncode)
                self.assertFalse(self.calls.exists())

    def test_changed_tree_does_not_call_normal_deploy(self):
        with patch.dict(self.env, {"ACTIVE_TREE": "d" * 40, "SAKEZUKI_SCHEMA_APPROVAL_ENABLED": "false"}):
            result = self.run_script("deploy_verified.sh")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Migration tree changed", result.stderr)
        self.assertEqual(["sakezuki-status"], self.calls.read_text().splitlines())
        self.assertFalse((self.root / "migration-plan.json").exists())

    def test_changed_tree_archives_only_a_matching_plan(self):
        plan = self.root / "fixture-plan.json"
        plan.write_text(json.dumps({"target": publication()["release"]}))
        with (self.deploy / "ssh_release.sh").open("w") as ssh:
            ssh.write("""echo "$1" >> "$SSH_CALLS"
case "$1" in
  sakezuki-status) printf '{"active":{"sha":"%s","migration":"%s"}}\n' "$ACTIVE_SHA" "$ACTIVE_TREE" ;;
  sakezuki-plan-migration) cat fixture-plan.json ;;
  *) exit 2 ;;
esac
""")
        with patch.dict(self.env, {"ACTIVE_TREE": "d" * 40, "SAKEZUKI_SCHEMA_APPROVAL_ENABLED": "true",
                                   "SAKEZUKI_SCHEMA_APPROVERS": "test-operator"}):
            self.assertEqual(0, self.run_script("deploy_verified.sh").returncode)
            self.assertEqual(plan.read_bytes(), (self.root / "migration-plan.json").read_bytes())
            plan.write_text(json.dumps({"target": publication()["release"] | {"sha": OLD_SHA}}))
            self.assertNotEqual(0, self.run_script("deploy_verified.sh").returncode)
            self.assertFalse((self.root / "migration-plan.json").exists())
        self.assertEqual(["sakezuki-status", "sakezuki-plan-migration"] * 2, self.calls.read_text().splitlines())

    def test_status_skips_active_sha_and_deploys_verified_release_without_docker(self):
        with patch.dict(self.env, {"ACTIVE_SHA": SHA}):
            self.assertEqual(0, self.run_script("deploy_verified.sh").returncode)
        self.assertEqual(["sakezuki-status"], self.calls.read_text().splitlines())
        result = self.run_script("deploy_verified.sh")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["sakezuki-status", "sakezuki-status", "sakezuki-deploy"], self.calls.read_text().splitlines())

    def test_lost_migration_reply_confirms_outcome_without_resubmitting_approval(self):
        from migration import fingerprint

        target = publication()["release"] | {"slot": "green"}
        plan = {"target": target}
        plan["id"] = fingerprint(plan)
        (self.root / "migration-plan.json").write_text(json.dumps(plan))
        key = self.root / "fixture-key"
        key.write_bytes(b"only-a-synthetic-approval-key-for-test")
        result = {"plan": plan["id"], "target": target, "phase": "completed"}
        state = self.root / "fixture-state.json"
        (self.deploy / "ssh_release.sh").write_text("""echo "$1" >> "$SSH_CALLS"
case "$1" in
  sakezuki-apply-migration) cat >/dev/null; exit 255 ;;
  sakezuki-status) cat fixture-state.json ;;
  *) exit 2 ;;
esac
""")
        with patch.dict(self.env, {"SAKEZUKI_SCHEMA_APPROVAL_ENABLED": "true", "SAKEZUKI_SCHEMA_APPROVERS": "operator",
                                   "MIGRATION_APPROVER": "operator", "MIGRATION_APPROVAL_KEY": str(key)}):
            for active, expected in ((target, True), (target | {"sha": OLD_SHA}, False)):
                state.write_text(json.dumps({"active": active, "last_schema_change": result}))
                attempt = self.run_script("apply_verified_migration.sh")
                self.assertEqual(expected, attempt.returncode == 0, attempt.stderr)
                self.assertEqual(expected, (self.root / "migration-result.json").exists())
        self.assertEqual(["sakezuki-apply-migration", "sakezuki-status"] * 2, self.calls.read_text().splitlines())

    def test_partial_publish_produces_no_manifest(self):
        self.env.update(GITHUB_SHA=SHA, GITHUB_REF="refs/heads/main", GITHUB_EVENT_NAME="push", GITHUB_REPOSITORY=github_gate.REPO,
                        GITHUB_RUN_ID="104", GITHUB_RUN_ATTEMPT="3", GITHUB_ACTOR="fixture", GHCR_TOKEN="fixture")
        fixtures = self.root / "bin"
        fixtures.mkdir()
        self.env["PATH"] = f"{fixtures}:{self.env['PATH']}"
        scripts = {
            "git": f'''case "$*" in
                "rev-parse HEAD") echo "{SHA}";;
                *is-shallow-repository*) echo false;;
                *ls-remote*) printf '%s\\trefs/heads/main\\n' "{SHA}";;
                *rev-list*) echo 12;;
                *migration*) echo "{TREE}";;
                esac''',
            "docker": f'''case "$*" in
                login*) cat >/dev/null;;
                "push "*frontend*) [ -z "${{FAIL_SECOND:-}}" ] || exit 1
                    echo "tag: digest: sha256:{'2' * 64} size: 200";;
                "push "*backend*) echo "tag: digest: sha256:{'1' * 64} size: 200";;
                esac''',
        }
        for name, script in scripts.items():
            path = fixtures / name
            path.write_text("#!/usr/bin/env bash\n" + script)
            path.chmod(0o755)
        with patch.dict(self.env, {"FAIL_SECOND": "1"}):
            self.assertNotEqual(0, self.run_script("publish_images.sh").returncode)
        manifest = self.root / "release-manifest.json"
        self.assertFalse(manifest.exists())
        result = self.run_script("publish_images.sh")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(publication(), json.loads(manifest.read_text()))


if __name__ == "__main__":
    unittest.main()
