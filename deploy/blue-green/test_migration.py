"""Exercise the approval boundary and durable schema cutover with an isolated host fixture."""
import base64
import hashlib
import hmac
import io
import json
import os
import subprocess
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

import github_gate
from migration import DISABLED, HostMigration, cutover_env, encoded, fingerprint, literal_env, pending_migrations, read_request, release_policy, sql_files
from release import DeployError
from test_release import Fixture, payload


class SchemaMigrationTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.deployment = Fixture(self.root)
        self.deployment.config = {"approved_schema_cutover": True}
        self.deployment._reload = self.deployment.reload

        def reload():
            phase = self.deployment.state.get("schema_change")
            if phase and phase["phase"] == "switching":
                self.deployment.live = phase["target"]
            else:
                self.deployment._reload()

        self.deployment.reload = reload
        def refresh_slot(release, *, switch=False):
            if switch:
                self.deployment.routes.write_bytes(self.deployment.rendered(release))
            reload()
        self.deployment.refresh_slot = Mock(side_effect=refresh_slot)
        self.host = HostMigration.__new__(HostMigration)
        self.host.deployment = self.deployment
        self.host.directory = self.root
        self.host.plan_file = self.root / "plan.json"
        self.host.key = b"test-only fixture key for local verification"
        self.host.verify = Mock(return_value={"run_id": 777, "attempt": 2, "artifact_sha256": "sha256:" + "a" * 64})
        self.release = payload(2) | {"migration": "e" * 40}
        self.old_files = {1: ("V1__seed.sql", "a" * 40, 10, b"seed")}
        self.new_files = self.old_files | {2: ("V2__columns.sql", "b" * 40, 20, b"columns")}
        self.old_history = [[1, "1", "V1__seed.sql", 10, 1]]
        self.new_history = self.old_history + [[2, "2", "V2__columns.sql", 20, 1]]
        self.baseline = {"database": "00000000-0000-0000-0000-000000000011",
                         "history": self.old_history, "preconditions": "a" * 64}
        self.current = self.baseline
        self.host.history = lambda: self.current
        self.steps = []
        self.error_phase = None
        self.deployment.maintenance = lambda held: self.steps.append("hold" if held else "open")
        self.patches = patch("migration.sql_files", side_effect=lambda _g, _s, tree:
                             self.new_files if tree == self.release["migration"] else self.old_files)
        self.patches.start()
        self.addCleanup(self.patches.stop)

        def step(name, scope, **kwargs):
            self.steps.append(name)
            if name == self.error_phase:
                raise DeployError("simulated protected driver failure")
            if name == "migrate":
                on_disk = json.loads(self.deployment.state_path.read_text())
                self.assertEqual("ddl-possibly-applied", on_disk["schema_change"]["phase"])
                self.current = self.baseline | {"history": self.new_history}
            return {
                "probe-candidate": {"tls": "verified"},
                "rehearse": {key: "2" * 64 for key in ("backup", "restore", "rehearsal", "reconciliation", "readiness")},
                "quiesce": {"writes": "blocked", "workers": "drained"},
                "final-backup": {"backup": "3" * 64, "reconciliation": "4" * 64},
                "migrate": {"validated": True, "reconciled": True},
                "preflight-candidate": {"policy": "approved"},
                "check-candidate": {"compatible": True, "policy": "approved"},
                "check-normal-candidate": {"compatible": True, "policy": "normal"},
                "restore-writers": {"restored": True},
                "refence-writers": {"writes": "blocked", "workers": "drained"},
            }[name]

        self.host.step = step

    def enable_managed(self):
        self.deployment.config["managed_schema_cutover"] = True
        self.host.prepare_inputs = Mock()
        (self.root / "reconciliation-candidate.json").write_bytes(b"{}")
        stage = self.deployment.stage
        self.deployment.stage = Mock(side_effect=lambda release, pull=False, backend_env=None: stage(release, pull))

    def test_managed_switch_restores_normal_environment_before_opening(self):
        self.enable_managed()
        actual_signup = "auth-next-02:GOOGLE_BETA:false:00000000-0000-0000-0000-000000000010"
        self.deployment.policies[1] = actual_signup
        self.deployment.stage.side_effect = lambda release, pull, backend_env: (
            self.deployment.policies.update({release["generation"]: actual_signup})
            if backend_env.name == "backend.normal.env" else None)
        with patch("migration.protected", side_effect=lambda path: path):
            plan = self.host.prepare(self.release)
            self.assertEqual(actual_signup, plan["signup_policy"])
            result = self.host.execute(self.approve(plan))
        self.assertEqual("completed", result["phase"])
        self.assertEqual(["backend.cutover.env", "backend.normal.env"],
                         [call.kwargs["backend_env"].name for call in self.deployment.stage.call_args_list])
        self.assertLess(self.steps.index("check-normal-candidate"), self.steps.index("open"))
        self.assertEqual(b"{}", (self.root / "reconciliation-current.json").read_bytes())
        self.assertFalse(self.host.plan_file.exists())

    def test_normal_environment_must_preserve_effective_signup(self):
        self.enable_managed()
        self.deployment.policies[1] = "auth-next-02:GOOGLE_BETA:false:00000000-0000-0000-0000-000000000010"
        with self.assertRaisesRegex(DeployError, "restoring-environment; maintenance retained"):
            self.host.execute(self.approve(self.host.prepare(self.release)))
        self.assertNotIn("open", self.steps)

    def test_rejected_or_expired_approval_never_starts_a_cutover(self):
        self.enable_managed()
        plan = self.host.prepare(self.release)
        self.assertNotIn("schema_change", self.deployment.state)
        with patch("migration.time.time", return_value=plan["expires"]), self.assertRaisesRegex(DeployError, "expired"):
            self.host.execute(self.approve(plan))
        self.assertEqual(["probe-candidate", "rehearse"], self.steps)
        self.deployment.stage.assert_not_called()

    def test_managed_final_backup_failure_restores_the_old_release(self):
        self.enable_managed()
        self.error_phase = "final-backup"
        with self.assertRaisesRegex(DeployError, "previous release restored"):
            self.host.execute(self.approve(self.host.prepare(self.release)))
        self.assertIn("restore-writers", self.steps)
        self.assertNotIn("migrate", self.steps)
        self.assertNotIn("schema_change", self.deployment.state)
        self.assertEqual(payload(1)["sha"], self.deployment.state["active"]["sha"])
        self.assertEqual("open", self.steps[-1])
        self.assertFalse(self.host.plan_file.exists())

    def test_managed_normal_environment_failure_keeps_post_ddl_journal(self):
        self.enable_managed()
        self.error_phase = "check-normal-candidate"
        with self.assertRaisesRegex(DeployError, "restoring-environment; maintenance retained"):
            self.host.execute(self.approve(self.host.prepare(self.release)))
        self.assertEqual("restoring-environment", self.deployment.state["schema_change"]["phase"])
        self.assertNotIn("restore-writers", self.steps)
        self.assertNotIn("open", self.steps)
        self.assertEqual(["hold", "refence-writers"], self.steps[-2:])

    def test_post_ddl_https_failure_refences_even_if_gate_probe_fails(self):
        self.enable_managed()
        previous_gate = self.deployment.maintenance

        def maintenance(enabled):
            previous_gate(enabled)
            if enabled and "open" in self.steps:
                raise DeployError("Synthetic failed public maintenance probe")

        def verify(release, local):
            raise DeployError("HTTPS_CHECK_FAILED scope=loopback path=/api/health/ready")

        self.deployment.maintenance = maintenance
        self.deployment.verify_https = verify
        with patch("migration.protected", side_effect=lambda path: path), self.assertRaisesRegex(
                DeployError, "writer fence unverified .*scope=loopback"):
            self.host.execute(self.approve(self.host.prepare(self.release)))
        self.assertIn("refence-writers", self.steps)
        self.assertEqual("traffic-ready", self.deployment.state["schema_change"]["phase"])
        self.assertNotIn("restore-writers", self.steps)

    def test_only_cutover_flags_change_in_private_environment(self):
        original = b"# synthetic\nAUTH_SIGNUP_MODE=GOOGLE_BETA\nGOOGLE_CLIENT_SECRET=synthetic\n" \
                   b"MEMBERCLEANUP_KEYS_BETA1=test+key==\nMEMBER_ADMIN_ENABLED=true\n"
        normal = literal_env(original)
        restricted = literal_env(cutover_env(original))
        self.assertEqual(normal["GOOGLE_CLIENT_SECRET"], restricted["GOOGLE_CLIENT_SECRET"])
        self.assertEqual(normal["MEMBERCLEANUP_KEYS_BETA1"], restricted["MEMBERCLEANUP_KEYS_BETA1"])
        self.assertEqual("CLOSED", restricted["AUTH_SIGNUP_MODE"])
        self.assertTrue(all(restricted[key] == "false" for key in DISABLED))
        for raw in (b"MYSQL_PASSWORD=first\nMYSQL_PASSWORD=second", b"KEY=${OTHER}", b"KEY=\xff"):
            with self.assertRaises(DeployError):
                cutover_env(raw)

    def test_version_policy_rejects_code_duplicate_versions_and_missing_rules(self):
        contract = {"before": "b" * 64, "after": "c" * 64, "risk": "LOW", "max_rows": 100,
                    "max_seconds": 12, "tables": {"TABLE_1": {"initial": {"keep": "31"}}}}
        rule = {"sql_sha256": "a" * 64, "contract": contract}
        self.assertEqual({"33": rule}, release_policy(encoded({"33": rule})))
        for raw in (encoded({"34": rule}), encoded({"33": rule | {"python": "code"}}),
                    encoded({"33": rule, "34": rule}),
                    encoded({"33": rule | {"contract": contract | {"tables": {"TABLE_1": {
                        "initial": {"keep": "SELECT 1"}}}}}}),
                    b'{"33":{},"33":{}}'):
            with self.assertRaises((DeployError, ValueError)):
                release_policy(raw)

    def approve(self, plan):
        approver = "qa-operator"
        return {"plan": plan["id"], "approver": approver, "release": self.release,
                "signature": hmac.digest(self.host.key, encoded([plan["id"], approver]), "sha256").hex()}

    def test_static_prefix_can_transition_to_tables_intent_without_downgrade(self):
        static = {"before": "a" * 64, "after": "b" * 64, "risk": "LOW", "max_rows": 0,
                  "max_seconds": 60, "tables": {}}
        portable = static | {"schema": "tables-v1", "before": "c" * 64, "after": "d" * 64}
        def entry(rule):
            return {"sql_sha256": "e" * 64, "contract": rule}
        chain = {"33": entry(static), "34": entry(portable)}
        self.assertEqual(release_policy(encoded(chain)), chain)
        for invalid in (static, portable):
            with self.assertRaises(DeployError):
                release_policy(encoded(chain | {"35": entry(invalid)}))

    def test_risk_review_cannot_be_changed_under_existing_approval(self):
        review = [{"version": 2, "risk": "HIGH", "effects": [{"table": "fixture", "operation": "drop-table"}]}]
        step = self.host.step
        self.host.step = lambda name, scope, **kwargs: (
            step(name, scope, **kwargs) | {"review": review} if name == "rehearse" else step(name, scope, **kwargs))
        plan = self.host.prepare(self.release)
        self.assertEqual(review, plan["risk_review"])
        approval = self.approve(plan)
        altered = {key: value for key, value in plan.items() if key != "id"}
        altered["risk_review"] = [{"version": 2, "risk": "LOW"}]
        altered["id"] = fingerprint(altered)
        self.host.plan_file.write_bytes(encoded(altered))
        with self.assertRaisesRegex(DeployError, "signature"):
            self.host.execute(approval | {"plan": altered["id"]})
        self.assertNotIn("quiesce", self.steps)

    def test_approved_switch_and_next_same_tree_release(self):
        record = self.host.execute(self.approve(self.host.prepare(self.release)))
        self.assertEqual("completed", record["phase"])
        self.assertEqual(["probe-candidate", "rehearse", "probe-candidate", "hold", "quiesce", "final-backup", "migrate", "preflight-candidate", "check-candidate", "open"], self.steps)
        state = self.deployment.state
        self.assertEqual(self.release["sha"], state["active"]["sha"])
        self.assertEqual(2, state["high_water"])
        self.assertNotIn("schema_change", state)
        with self.assertRaisesRegex(DeployError, "No compatible"):
            self.deployment.run("rollback")
        with patch("sys.stdin", io.StringIO(json.dumps(payload(3) | {"migration": self.release["migration"]}))), \
                patch("release.time.sleep"):
            self.deployment.run("deploy")
        self.assertEqual(payload(3)["sha"], state["active"]["sha"])
        with patch("release.time.sleep"):
            self.deployment.run("rollback")
        self.assertEqual(self.release["sha"], state["active"]["sha"])

    def test_plan_signature_expiry_history_and_publication_are_rechecked(self):
        for cause in ("signature", "tampered", "expired", "history", "publication", "release"):
            with self.subTest(cause=cause):
                plan = self.host.prepare(self.release)
                approval = self.approve(plan)
                if cause == "signature":
                    approval["signature"] = "0" * 64
                elif cause == "tampered":
                    self.host.plan_file.write_bytes(encoded(plan | {"expires": plan["expires"] + 1}))
                elif cause == "expired":
                    plan["expires"] = int(time.time()) - 1
                    plan["id"] = fingerprint({k: v for k, v in plan.items() if k != "id"})
                    self.host.plan_file.write_bytes(encoded(plan))
                    approval = self.approve(plan)
                elif cause == "history":
                    self.current = self.baseline | {"history": []}
                elif cause == "publication":
                    self.host.verify.return_value = plan["publication"] | {"attempt": 3}
                else:
                    approval["release"] = self.release | {"backend": "sha256:" + "a" * 64}
                with self.assertRaises(DeployError):
                    self.host.execute(approval)
                self.current = self.baseline
                self.host.verify.return_value = plan["publication"]
        self.assertEqual(["probe-candidate", "rehearse"] * 6, self.steps)
        self.assertNotIn("schema_change", self.deployment.state)

    def test_failed_rehearsal_never_creates_an_approval_plan(self):
        self.error_phase = "rehearse"
        with self.assertRaisesRegex(DeployError, "protected driver failure"):
            self.host.prepare(self.release)
        self.assertEqual(["probe-candidate", "rehearse"], self.steps)
        self.assertFalse(self.host.plan_file.exists())
        self.assertNotIn("schema_change", self.deployment.state)

    def test_candidate_tls_failure_after_approval_never_enters_maintenance(self):
        approval = self.approve(self.host.prepare(self.release))
        self.error_phase = "probe-candidate"
        with self.assertRaisesRegex(DeployError, "protected driver failure"):
            self.host.execute(approval)
        self.assertEqual(["probe-candidate", "rehearse", "probe-candidate"], self.steps)
        self.assertNotIn("schema_change", self.deployment.state)

    def test_failure_never_restores_old_slot_or_reuses_plan(self):
        for phase in ("final-backup", "migrate", "check-candidate"):
            with self.subTest(phase=phase):
                self.error_phase = phase
                approval = self.approve(self.host.prepare(self.release))
                with self.assertRaisesRegex(DeployError, "protected driver failure"):
                    self.host.execute(approval)
                state = json.loads(self.deployment.state_path.read_bytes())
                self.assertIn("schema_change", state)
                self.assertEqual(payload(1)["sha"], state["active"]["sha"])
                self.assertEqual("hold", self.steps[-1])
                self.assertNotIn("open", self.steps)
                for action in ("check", "recover", "rollback", "deploy", "apply-migration", "plan-migration"):
                    with self.assertRaisesRegex(DeployError, "cutover journal is active"):
                        self.deployment.run(action)
                self.deployment.state.pop("schema_change")
                self.current = self.baseline

    def test_disabled_install_does_not_construct_driver(self):
        self.deployment.config.clear()
        with patch("migration.HostMigration") as constructor:
            with self.assertRaisesRegex(DeployError, "disabled"):
                self.deployment.run("plan-migration")
        constructor.assert_not_called()

    def test_added_migrations_require_exact_successful_baseline(self):
        self.assertEqual(["V2__columns.sql"], [p["file"] for p in pending_migrations(self.old_files, self.new_files, self.old_history)])
        for invalid in ([], [[1, "1", "V1__seed.sql", 11, 1]], [[1, "1", "V1__seed.sql", 10, 0]],
                        self.old_history + [[2, "2", "V2__columns.sql", 20, 1]]):
            with self.subTest(invalid=invalid), self.assertRaisesRegex(DeployError, "history differs"):
                pending_migrations(self.old_files, self.new_files, invalid)
        with self.assertRaisesRegex(DeployError, "strictly additive"):
            pending_migrations(self.old_files, self.new_files | {1: ("V1__seed.sql", "c" * 40, 11, b"changed")}, self.old_history)

    def test_git_authentication_failure_blocks_plan_without_exposing_credentials(self):
        # 실제 verify 경로를 거치고 Git 실행 경계에서 인증 실패를 재현한다.
        del self.host.verify
        self.host.repo = self.root
        self.host.token = self.root / "github-token"
        token = "fixture_only_pat"
        self.host.token.write_text(token)
        failure = subprocess.CalledProcessError(128, ["git", "fetch"])
        with patch("migration.subprocess.check_output", side_effect=failure) as fetch, \
                patch("github_gate.fetch_release") as rest:
            with self.assertRaises(subprocess.CalledProcessError):
                self.host.prepare(self.release)
        rest.assert_not_called()
        self.assertFalse(self.host.plan_file.exists())
        self.assertEqual([], self.steps)
        args, = fetch.call_args.args
        env = fetch.call_args.kwargs["env"]
        self.assertIn("fetch", args)
        self.assertEqual("http.https://github.com/.extraHeader", env["GIT_CONFIG_KEY_0"])
        header = env["GIT_CONFIG_VALUE_0"]
        self.assertTrue(header.startswith("Authorization: Basic "))
        auth = header.removeprefix("Authorization: Basic ")
        self.assertTrue(base64.b64decode(auth, validate=True) == f"x-access-token:{token}".encode())
        self.assertFalse(any(token in arg or auth in arg for arg in args))
        self.assertEqual("0", env["GIT_TERMINAL_PROMPT"])
        self.assertEqual(("http.followRedirects", "false"), (env["GIT_CONFIG_KEY_1"], env["GIT_CONFIG_VALUE_1"]))
        self.assertIs(subprocess.DEVNULL, fetch.call_args.kwargs["stderr"])

    def test_github_rest_keeps_bearer_authentication(self):
        token = "fixture_only_pat"
        with patch.dict(os.environ, GITHUB_VERIFY_TOKEN=token), \
                patch("github_gate.urllib.request.build_opener") as opener:
            github_gate.github_open("/actions/runs")
        request, = opener.return_value.open.call_args.args
        self.assertTrue(request.get_header("Authorization") == "Bearer " + token)

    def test_git_tree_checkout_is_not_executed(self):
        def git(*args, binary=False):
            return subprocess.check_output(["git", *args], cwd=self.root, text=not binary)

        git("init", "-q")
        d = self.root / "backend/src/main/resources/db/migration"
        d.mkdir(parents=True)
        (d / "V1__seed.sql").write_bytes(b"\xef\xbb\xbfSELECT 1;\r\nSELECT 2;\n")
        git("add", "backend")
        tree = git("write-tree").strip()
        migration_tree = git("rev-parse", f"{tree}:backend/src/main/resources/db/migration").strip()
        self.assertEqual(b"\xef\xbb\xbfSELECT 1;\r\nSELECT 2;\n", sql_files(git, tree, migration_tree)[1][3])
        with self.assertRaisesRegex(DeployError, "tree mismatch"):
            sql_files(git, tree, "f" * 40)
        (d / "V2__unsafe.sql").symlink_to("V1__seed.sql")
        git("add", "backend")
        tree = git("write-tree").strip()
        migration_tree = git("rev-parse", f"{tree}:backend/src/main/resources/db/migration").strip()
        with self.assertRaisesRegex(DeployError, "Unexpected migration tree"):
            sql_files(git, tree, migration_tree)

    def test_duplicate_and_oversized_requests_are_rejected(self):
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            read_request(io.StringIO('{"plan":"first","plan":"second"}'))
        with self.assertRaisesRegex(DeployError, "exceeds limit"):
            read_request(io.StringIO(" " * 8193))


if __name__ == "__main__":
    unittest.main()
