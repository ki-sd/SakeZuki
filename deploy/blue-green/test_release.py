#!/usr/bin/env python3
"""Offline orchestration and GitHub gate regression checks."""
import fcntl
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import github_gate
from release import DeployError, Deployment, replace


def payload(number):
    return {"sha": f"{number:040x}", "generation": number, "migration": "f" * 40,
            "frontend": "sha256:" + "a" * 64, "backend": "sha256:" + "b" * 64}


class Fixture(Deployment):
    def __init__(self, root):
        self.root = root
        self.routes = root / "active.conf"
        self.state_path = root / "state.json"
        self.live = self.request(payload(1), "blue")
        self.state = {"active": self.live, "previous": None, "high_water": 1}
        self.stage_failure = None
        self.reload_failure = False
        self.public_failure = False
        self.drain_failure = False
        self.stopped = []
        self.policies = {}
        self.oauth_contracts = {}
        self.identity_contracts = {}
        self.onboarding_contracts = {}
        self.credit_contracts = {}
        self.verification_contracts = {}
        self.account_contracts = {}
        self.session_contracts = {}
        self.lifecycle_contracts = {}
        self.cleanup_contracts = {}
        self.recommendation_contracts = {}
        self.save()
        replace(self.routes, self.rendered(self.live))

    def stage(self, release, pull=True):
        if self.stage_failure:
            raise DeployError(self.stage_failure)

    def slot_probe(self, release, kind, port, path):
        ready = {"status": "UP", "oauthProviderContract": self.oauth_contracts.get(release["generation"], "auth-next-03:off"),
                           "creditContract": self.credit_contracts.get(release["generation"], "auth-next-05:v22:Asia/Seoul:10:1209600:3:10"),
                           "accountSecurityContract": self.account_contracts.get(release["generation"],
                               "auth-next-07:v24:false:false:false"),
                           "sessionManagementContract": self.session_contracts.get(release["generation"],
                               "auth-next-08:v25:family-required"),
                           "verificationContract": self.verification_contracts.get(release["generation"],
                               "auth-next-06:v23:00000000-0000-0000-0000-000000000000"),
                           "onboardingContract": self.onboarding_contracts.get(release["generation"], "auth-next-04:v21:" + "0" * 64),
                           "memberIdentityContract": self.identity_contracts.get(release["generation"], "auth-next-03a:v20"),
                           "signupPolicy": self.policies.get(
            release["generation"], "auth-next-02:CLOSED:false:00000000-0000-0000-0000-000000000000")}
        if release["generation"] in self.lifecycle_contracts:
            ready["memberLifecycleContract"] = self.lifecycle_contracts[release["generation"]]
        if release["generation"] in self.cleanup_contracts:
            ready["memberCleanupContract"] = self.cleanup_contracts[release["generation"]]
        if release["generation"] in self.recommendation_contracts:
            ready["recommendationContract"] = self.recommendation_contracts[release["generation"]]
        return json.dumps(ready)

    def https(self, path, local, marker=None):
        value = self.marker(self.live)
        return value == marker if marker else value

    def verify_https(self, release, local):
        if self.live != release or (not local and self.public_failure and release["sha"] == payload(2)["sha"]):
            raise DeployError("HTTPS verification failed")

    def wait(self, operation, description, seconds=45):
        operation()

    def reload(self):
        if self.reload_failure:
            self.reload_failure = False
            raise subprocess.CalledProcessError(1, "nginx -t")
        state = self.state.get("pending", {})
        for choice in (self.state["active"], state.get("candidate")):
            if choice and self.routes.read_bytes() == self.rendered(choice):
                self.live = choice
                return
        raise AssertionError("Unknown route file")

    def workers(self, draining_only=False):
        return [] if draining_only else ["14:5678"]

    def drain(self, workers):
        if self.drain_failure:
            raise DeployError("old workers still draining")

    def compose(self, release, *args, **kwargs):
        if args == ("stop",):
            self.stopped.append(release["slot"])


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.d = Fixture(Path(self.directory.name))

    def deploy(self, number, **changes):
        with patch("sys.stdin", io.StringIO(json.dumps({**payload(number), **changes}))), patch("release.time.sleep"):
            self.d.run("deploy")

    def test_concurrent_host_command_is_rejected_before_configuration_load(self):
        with (self.d.root / "lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            result = subprocess.run([sys.executable, str(Path(__file__).with_name("release.py")),
                                     "--root", str(self.d.root), "deploy"], capture_output=True, text=True)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("holds the host lock", result.stderr)

    def test_repeated_switch_rollback_duplicate_and_stale(self):
        self.deploy(2)
        self.assertEqual("green", self.d.state["active"]["slot"])
        self.deploy(2)
        self.deploy(3)
        self.assertEqual("blue", self.d.state["active"]["slot"])
        self.d.run("rollback")
        self.assertEqual(2, self.d.state["active"]["generation"])
        with self.assertRaisesRegex(DeployError, "Stale"):
            self.deploy(3)

    def test_pre_switch_failures_leave_old_route(self):
        for error in ("pull failed", "backend exited", "frontend exited", "not ready"):
            self.d.stage_failure = error
            with self.assertRaisesRegex(DeployError, error):
                self.deploy(2)
            self.d.active_matches(self.d.state["active"])
            self.assertEqual(1, self.d.state["active"]["generation"])
            self.assertEqual("green", self.d.stopped[-1])

    def test_google_beta_requires_matching_terms_and_signup_mode(self):
        beta = "auth-next-02:GOOGLE_BETA:false:00000000-0000-0000-0000-000000000000"
        self.d.policies[2] = beta
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.deploy(2)
        self.d.policies[1] = beta
        self.d.policies[3] = beta[:-1] + "1"
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.deploy(3)
        self.d.policies[4] = beta
        self.deploy(4)
        self.assertEqual(4, self.d.state["active"]["generation"])

    def test_mismatched_policy_preserves_routes_and_blocks_rollback(self):
        self.deploy(2)
        self.d.policies[1] = "auth-next-02:LEGACY:false:00000000-0000-0000-0000-000000000000"
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.d.run("rollback")
        self.d.active_matches(self.d.state["active"])
        self.assertEqual(2, self.d.state["active"]["generation"])

    def test_oauth_provider_mismatch_blocks_switch_and_rollback(self):
        self.d.oauth_contracts[1] = "auth-next-03:12345678-1234-1234-1234-123456789abc"
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.deploy(2)
        self.assertEqual(1, self.d.state["active"]["generation"])
        self.d.oauth_contracts[3] = self.d.oauth_contracts[1]
        self.deploy(3)
        self.d.oauth_contracts[1] = None
        with self.assertRaisesRegex(DeployError, "contract is incompatible"):
            self.d.run("rollback")

    def test_lifecycle_schema_and_flags_must_match_for_switch_and_rollback(self):
        self.d.lifecycle_contracts[2] = "auth-next-10b:v26:false:false"
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.deploy(2)
        self.assertEqual(1, self.d.state["active"]["generation"])
        self.d.lifecycle_contracts[1] = self.d.lifecycle_contracts[3] = self.d.lifecycle_contracts[2]
        self.deploy(3)
        self.d.lifecycle_contracts[1] = "auth-next-10b:v26:true:false"
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.d.run("rollback")
        self.d.active_matches(self.d.state["active"])

    def test_cleanup_policy_and_key_versions_must_match(self):
        baseline = "auth-next-10c:v27:true:true:withdrawal-v1:30:365:90:30:"
        self.d.cleanup_contracts[2] = baseline + "v1.v1"
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.deploy(2)
        self.d.cleanup_contracts[1] = self.d.cleanup_contracts[3] = baseline + "v1.v1"
        self.deploy(3)
        self.d.cleanup_contracts[1] = baseline + "v2.v1.v2"
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.d.run("rollback")
        self.d.active_matches(self.d.state["active"])

    def test_old_member_identity_contract_blocks_switch_and_rollback(self):
        self.d.identity_contracts[1] = None
        with self.assertRaisesRegex(DeployError, "member identity contract is incompatible"):
            self.deploy(2)
        self.assertEqual(1, self.d.state["active"]["generation"])
        self.d.identity_contracts[1] = "auth-next-03a:v20"
        self.deploy(3)
        self.d.identity_contracts[1] = None
        with self.assertRaisesRegex(DeployError, "member identity contract is incompatible"):
            self.d.run("rollback")

    def test_old_or_different_onboarding_contract_blocks_switch_and_rollback(self):
        self.d.onboarding_contracts[1] = None
        with self.assertRaisesRegex(DeployError, "onboarding contract is incompatible"):
            self.deploy(2)
        self.d.onboarding_contracts[1] = "auth-next-04:v21:" + "0" * 64
        self.deploy(3)
        self.d.onboarding_contracts[1] = "auth-next-04:v21:" + "1" * 64
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.d.run("rollback")

    def test_old_or_different_credit_contract_blocks_switch_and_rollback(self):
        default = "auth-next-05:v22:Asia/Seoul:10:1209600:3:10"
        for bad in (None, "auth-next-05:v21:Asia/Seoul:10:1209600:3:10",
                    "auth-next-05:v22:UTC:10:1209600:3:10"):
            self.d.credit_contracts[1] = bad
            with self.assertRaisesRegex(DeployError, "credit contract is incompatible"):
                self.deploy(2)
        self.d.credit_contracts[1] = default.replace(":3:", ":4:")
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.deploy(3)
        self.d.credit_contracts[1] = default
        self.deploy(4)
        self.d.credit_contracts[1] = None
        with self.assertRaisesRegex(DeployError, "credit contract is incompatible"):
            self.d.run("rollback")
        self.d.credit_contracts[1] = default
        self.d.run("rollback")

    def test_old_or_different_verification_contract_blocks_switch_and_rollback(self):
        default = "auth-next-06:v23:00000000-0000-0000-0000-000000000000"
        self.d.verification_contracts[1] = None
        with self.assertRaisesRegex(DeployError, "verification contract is incompatible"):
            self.deploy(2)
        self.d.verification_contracts[1] = default
        self.deploy(3)
        self.d.verification_contracts[1] = default[:-1] + "1"
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.d.run("rollback")
        self.d.verification_contracts[1] = default
        self.d.run("rollback")

    def test_session_contract_rejects_v24_rollbacks(self):
        self.deploy(2)
        self.d.session_contracts[1] = None
        with self.assertRaisesRegex(DeployError, "session management contract is incompatible"):
            self.d.run("rollback")

    def test_account_security_contract_blocks_incompatible_slots(self):
        self.d.account_contracts[1] = None
        with self.assertRaisesRegex(DeployError, "account security contract is incompatible"):
            self.deploy(2)
        self.d.account_contracts[1] = "auth-next-07:v24:true:false:false"
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.deploy(3)
        self.d.account_contracts[1] = "auth-next-07:v24:false:false:false"
        self.deploy(4)
        self.d.account_contracts[1] = "auth-next-07:v24:false:true:false"
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.d.run("rollback")

    def test_recommendation_contract_rejects_different_enabled_slots(self):
        self.d.recommendation_contracts[2] = "recommend-next-01b:v29:" + "a" * 64
        with self.assertRaisesRegex(DeployError, "contracts differ"):
            self.deploy(2)
        self.d.recommendation_contracts[1] = "recommend-next-01b:v29:" + "a" * 64
        self.d.recommendation_contracts[3] = "recommend-next-01b:v29:" + "a" * 64
        self.deploy(3)

    def test_old_slot_readiness_without_policy_cannot_switch(self):
        self.d.policies[1] = None
        with self.assertRaisesRegex(DeployError, "policy is incompatible"):
            self.deploy(2)
        self.d.active_matches(self.d.state["active"])
        self.assertEqual(1, self.d.state["active"]["generation"])

    def test_bad_nginx_test_restores_previous(self):
        self.d.reload_failure = True
        with self.assertRaises(subprocess.CalledProcessError):
            self.deploy(2)
        self.d.active_matches(self.d.state["active"])
        self.assertEqual(1, self.d.state["active"]["generation"])

    def test_failed_public_probe_rolls_back(self):
        self.d.public_failure = True
        with self.assertRaisesRegex(DeployError, "HTTPS verification failed"):
            self.deploy(2)
        self.d.active_matches(self.d.state["active"])
        self.assertEqual(1, self.d.state["active"]["generation"])

    def test_crash_after_reload_recovers_and_preserves_old(self):
        candidate = self.d.request(payload(2), "green")
        self.d.state["pending"] = {"phase": "switching", "candidate": candidate, "workers": ["14:5678"]}
        self.d.save()
        replace(self.d.routes, self.d.rendered(candidate))
        self.d.live = candidate
        self.d.run("recover")
        self.assertEqual(1, self.d.live["generation"])
        self.assertEqual(["green"], self.d.stopped)

    def test_drain_failure_preserves_both_and_persists_high_water(self):
        self.d.drain_failure = True
        with self.assertRaisesRegex(DeployError, "draining"):
            self.deploy(2)
        self.assertEqual(2, json.loads(self.d.state_path.read_text())["high_water"])
        self.assertEqual([], self.d.stopped)
        self.d.drain_failure = False
        self.d.run("recover")
        self.assertEqual(["blue"], self.d.stopped)

    def test_unknown_disk_live_and_schema_do_not_change_slots(self):
        with self.assertRaisesRegex(DeployError, "Migration tree"):
            self.deploy(2, migration="e" * 40)
        self.d.live = self.d.request(payload(3), "green")
        with self.assertRaisesRegex(DeployError, "Live Nginx"):
            self.deploy(2)
        self.d.live = self.d.state["active"]
        replace(self.d.routes, b"unrecognized")
        with self.assertRaisesRegex(DeployError, "On-disk"):
            self.deploy(2)
        self.assertEqual([], self.d.stopped)


class GateTests(unittest.TestCase):
    def test_matches_only_exact_main_successful_push_and_required_jobs(self):
        sha = "f" * 40
        run = {"id": 1, "run_attempt": 2, "run_number": 3, "head_branch": "main",
               "head_sha": sha, "head_repository": {"full_name": github_gate.REPO},
               "event": "push", "path": ".github/workflows/verify.yml", "status": "completed", "conclusion": "success"}
        jobs = [{"name": name, "head_sha": sha, "status": "completed", "conclusion": "success"}
                for name in github_gate.REQUIRED]
        branch = {"commit": {"sha": sha}}
        with patch("github_gate.read", side_effect=[branch, {"workflow_runs": [run]}, {"jobs": jobs}]):
            github_gate.gate(sha)
        with patch("github_gate.read", side_effect=[branch, {"workflow_runs": [{**run, "event": "pull_request"}]}]):
            with self.assertRaisesRegex(ValueError, "No exact-SHA"):
                github_gate.gate(sha)
        with patch("github_gate.read", side_effect=[branch, {"workflow_runs": [run]}, {"jobs": jobs[:1]}]):
            with self.assertRaisesRegex(ValueError, "Missing successful"):
                github_gate.gate(sha)
        with patch("github_gate.read", return_value={"commit": {"sha": "0" * 40}}):
            with self.assertRaisesRegex(ValueError, "no longer"):
                github_gate.gate(sha)


if __name__ == "__main__":
    unittest.main()
