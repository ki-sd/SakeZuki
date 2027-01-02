"""Driver admission and lifecycle tests without a database or Docker."""
import io
import json
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch

import install_ops05c as installer
import migration_driver as authority
from migration_driver import Driver, bounded_json, read_json, scoped_grants, run
from release import DeployError


class DriverTests(unittest.TestCase):
    def test_credentials_and_request_fail_closed(self):
        with self.assertRaises(ValueError):
            bounded_json(io.BytesIO(b'{"sql":"/tmp/evil","sql":"x"}'))
        with self.assertRaises(DeployError):
            bounded_json(io.BytesIO(b'{"phase":"exec"}' * 5000))
        for args in (["inspect", "/tmp/config"], ["shell"], ["rehearse"]):
            result = subprocess.run([sys.executable, "-B", str(Path(__file__).with_name("migration_driver.py")), *args],
                                    input=b'{"password":"synthetic-secret-marker"}', capture_output=True)
            self.assertNotEqual(0, result.returncode)
            self.assertEqual(b"", result.stdout)
            self.assertNotIn(b"synthetic-secret-marker", result.stderr)

    def test_runtime_grants_reject_ddl_and_inherited_roles(self):
        for row in ("GRANT CREATE ON `app`.* TO `runtime`@`%`", "GRANT `db_admin`@`%` TO `runtime`@`%`",
                    "GRANT SELECT ON *.* TO `runtime`@`%`",
                    "GRANT SELECT ON `app`.* TO `runtime`@`%` WITH GRANT OPTION"):
            with self.subTest(row=row), self.assertRaises(DeployError):
                scoped_grants(row.encode(), "app", runtime=True)
        scoped_grants(b"GRANT USAGE ON *.* TO `runtime`@`%`\n"
                        b"GRANT SELECT, INSERT, UPDATE, DELETE ON `app`.* TO `runtime`@`%`", "app", runtime=True)

    def test_blocked_driver_keeps_container_untouched(self):
        with tempfile.TemporaryDirectory() as tmp:
            driver = Driver.__new__(Driver)
            driver.storage = Path(tmp)
            driver.label = "test-migration"
            with patch.object(driver, "docker", return_value=b"lingering named container") as docker:
                with self.assertRaisesRegex(DeployError, "interrupted run"):
                    driver.execute("inspect", {})
                docker.assert_called_once_with("ps", "-aq", "--filter", "label=test-migration")

    def test_changed_local_evidence_blocks_the_approved_plan(self):
        with tempfile.TemporaryDirectory() as tmp:
            driver = Driver.__new__(Driver)
            driver.storage = Path(tmp)
            driver.verify = lambda path: path
            path = driver.evidence_file("a" * 64, "final")
            data = {"reconciliation": "b" * 64}
            digest = driver.write_bundle(path, data)
            self.assertEqual(data, driver.from_evidence(path, digest))
            driver.write_bundle(path, {"reconciliation": "c" * 64})
            with self.assertRaisesRegex(DeployError, "checksum"):
                driver.from_evidence(path, digest)

    def test_timeout_kills_child_process_group(self):
        with tempfile.TemporaryDirectory() as tmp:
            marker = Path(tmp) / "unexpected"
            program = 'sleep 1; printf unexpected > "$1"'
            with self.assertRaises(subprocess.TimeoutExpired):
                run(["/bin/sh", "-c", program, "fixture", str(marker)], timeout=0.1)
            self.assertFalse(marker.exists())

    def test_anchor_seals_history_authority_and_schema(self):
        with tempfile.TemporaryDirectory() as tmp:
            driver = Driver.__new__(Driver)
            driver.scratch_root = Path(tmp)
            driver.approval_key = driver.scratch_root / "synthetic-key"
            driver.approval_key.write_bytes(b"fixture-only-key" * 4)
            driver.verify = lambda path: path
            history = [[32, "32", "fixture", 11, 1]]
            proof = {"database": "fixture", "history": "a" * 64, "schema": "b" * 64, "view_authority": "c" * 64}
            driver.store_anchor(history, proof)
            self.assertEqual(driver.check_anchor(history, proof=proof)["proof"], proof)
            with self.assertRaisesRegex(DeployError, "Missing approved"):
                driver.check_anchor([[32, "32", "fixture", 12, 1]], proof=proof)
            with self.assertRaisesRegex(DeployError, "authority drifted"):
                driver.check_anchor(history, proof=proof | {"view_authority": "d" * 64})
            path = driver.anchor_path(history)
            value = read_json(path)
            value["receipt"]["proof"]["schema"] = "f" * 64
            driver.write_bundle(path, value)
            with self.assertRaisesRegex(DeployError, "signature differs"):
                driver.check_anchor(history, proof=proof)

    def test_restore_and_sql_paths_must_be_protected(self):
        driver = Driver.__new__(Driver)
        driver.scratch_root = Path("/state/migration")
        with self.assertRaisesRegex(DeployError, "protected staged SQL"):
            driver.migration_inputs({"sql": "/tmp/sql-abcdefgh"})
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / "scratch"
            target.mkdir()
            target.chmod(0o755)
            from migration_driver import private
            with self.assertRaises(DeployError):
                private(target)
            target.chmod(0o700)
            self.assertEqual(target, private(target))


class DedicatedViewTests(unittest.TestCase):
    def test_exact_column_grants_and_account_edges(self):
        user = authority.CATALOG_DEFINER
        statements = list(authority.definer_grant_statements("app", user))
        suffix = f"TO `{user}`@`localhost`"
        grants = [statement.replace(authority.definer_account(user), f"`{user}`@`localhost`")
                  for statement in statements]

        def check(rows, *, locked=b"localhost\tY\n", role=b"0\n"):
            def query(sql):
                if "mysql.user" in sql:
                    return locked
                if "mysql.role_edges" in sql or "mysql.default_roles" in sql:
                    return role
                self.assertTrue(sql.startswith("SHOW GRANTS FOR "))
                return ("\n".join(rows) + "\n").encode()
            return authority.check_dedicated_definer(query, "app", user)

        self.assertEqual(sorted(authority.definer_grants(user)), check(grants))
        for rows in (grants[:-1], grants + [f"GRANT SELECT ON *.* {suffix}"],
                     grants + [f"GRANT UPDATE ON `app`.`IMAGE_OBJECT` {suffix}"],
                     [grants[0] + " WITH GRANT OPTION", *grants[1:]]):
            with self.assertRaisesRegex(DeployError, "VIEW_AUTHORITY_UNEXPECTED_GRANT"):
                check(rows)
        with self.assertRaisesRegex(DeployError, "VIEW_AUTHORITY_ROLE_PRESENT"):
            check(grants, role=b"1\n")
        with self.assertRaisesRegex(DeployError, "VIEW_AUTHORITY_ACCOUNT_INVALID"):
            check(grants, locked=b"%\tY\nlocalhost\tY\n")

    def test_view_header_is_changed_without_rewriting_sql_literals(self):
        template = ("CATALOG_MIGRATION_OBJECT\tCREATE ALGORITHM=MERGE DEFINER=`old`@`%` "
                    "SQL SECURITY DEFINER VIEW `CATALOG_MIGRATION_OBJECT` AS {}\tutf8mb4\tutf8mb4_0900_ai_ci\n")
        body = "select 'DEFINER=`old`@`%`;literal' AS `description` WITH CASCADED CHECK OPTION"
        query = Mock(return_value=template.format(body).encode())
        record = installer.view_record(query, "CATALOG_MIGRATION_OBJECT")
        result = installer.targets({"CATALOG_MIGRATION_OBJECT": record}, authority)["CATALOG_MIGRATION_OBJECT"]
        installer.alter_view(query, result)
        self.assertIn("DEFINER=`sakezuki_catalog_definer`@`localhost`", query.call_args.args[0])
        self.assertTrue(query.call_args.args[0].endswith(body))
        for unsafe in ("select 1; DROP VIEW PUBLIC_SAKE_IMAGE", "select 1 /*!80000 INTO OUTFILE 'x' */"):
            query.return_value = template.format(unsafe).encode()
            with self.assertRaisesRegex(installer.InstallError, "VIEW_DEFINITION_DRIFT"):
                installer.view_record(query, "CATALOG_MIGRATION_OBJECT")


class InstallerTests(unittest.TestCase):
    def setUp(self):
        tmp = self.enterContext(tempfile.TemporaryDirectory())
        self.root = Path(tmp)
        self.installed = self.root / "runner"
        self.work = self.root / "work"
        self.stage = self.work / "generation-fixture"
        self.installed.mkdir(mode=0o700)
        self.stage.mkdir(mode=0o700, parents=True)
        for directory, label in ((self.installed, "old"), (self.stage, "new")):
            (directory / "migration_driver.py").write_text(label)
            (directory / "unchanged.conf").write_text("preserved")
        self.enterContext(patch.object(installer, "INSTALL", self.installed))
        self.enterContext(patch.object(installer, "protected", side_effect=lambda path, **_: path))
        self.transaction = installer.InstallTransaction(self.installed, self.work, self.verify)

    def verify(self, directory, expected):
        installer.require((directory / "migration_driver.py").read_text() ==
                          ("old" if expected == installer.LEGACY else "new"), "Unexpected fixture checksum")

    def test_atomic_install_and_repeated_recovery(self):
        self.transaction.begin(self.stage)
        self.verify(self.installed, installer.UPGRADE)
        self.verify(self.stage, installer.LEGACY)
        self.assertEqual((self.installed / "unchanged.conf").read_text(), "preserved")
        self.transaction.recover()
        self.verify(self.installed, installer.LEGACY)
        self.verify(self.stage, installer.UPGRADE)
        self.assertFalse(self.transaction.journal.exists())

    def test_failure_before_exchange_leaves_recoverable_journal(self):
        with patch.object(installer, "exchange", side_effect=OSError("interrupted before switch")):
            with self.assertRaises(OSError):
                self.transaction.begin(self.stage)
        self.assertTrue(self.transaction.journal.exists())
        self.transaction.recover()
        self.verify(self.installed, installer.LEGACY)

    def test_recovery_rejects_changed_inode(self):
        self.transaction.begin(self.stage)
        self.stage.rename(self.work / "moved")
        self.stage.mkdir()
        with self.assertRaisesRegex(installer.InstallError, "orientation"):
            self.transaction.recover()
        self.assertTrue(self.transaction.journal.exists())
        self.verify(self.installed, installer.UPGRADE)

    def test_contended_lock_fails_closed(self):
        if os.geteuid() != 0:
            # flock는 일반 사용자에서도 동작하므로 테스트는 fstat의 소유자만 합성한다.
            real = os.fstat
            def root_owned(fd):
                info = real(fd)
                return SimpleNamespace(st_mode=info.st_mode, st_uid=0, st_nlink=info.st_nlink)
            self.enterContext(patch.object(installer.os, "fstat", side_effect=root_owned))
        path = self.root / "lock"
        with installer.lock(path), self.assertRaises(BlockingIOError):
            with installer.lock(path):
                self.fail("Concurrent install entered the lock")

    def test_active_deployment_approval_and_hold_block(self):
        self.enterContext(patch.object(installer, "DEPLOYMENT", self.root))
        state = self.root / "state.json"
        installer.write_record(state, {"active": {"slot": "blue"}})
        installer.require_idle(self.work)
        for key in ("pending", "retiring", "schema_change"):
            installer.write_record(state, {"active": {"slot": "blue"}, key: {"phase": "fixture"}})
            with self.assertRaises(installer.InstallError):
                installer.require_idle(self.work)
        installer.write_record(state, {"active": {"slot": "blue"}})
        (self.root / "migration").mkdir()
        installer.write_record(self.root / "migration/plan.json", {"expires": 4000000000})
        with self.assertRaisesRegex(installer.InstallError, "approval"):
            installer.require_idle(self.work)

    def test_wrong_installed_checksum_blocks_before_import(self):
        expected = {"migration_driver.py": "0" * 64}
        with patch.object(installer, "SHARED", {}):
            with self.assertRaisesRegex(installer.InstallError, "checksum"):
                installer.sources(self.installed, expected)

    def test_pinned_hashes_are_complete(self):
        for manifest in (installer.LEGACY, installer.UPGRADE, installer.SHARED):
            for filename, sha in manifest.items():
                with self.subTest(filename=filename):
                    self.assertRegex(sha, r"\A[0-9a-f]{64}\Z")

    def test_wrong_active_sha_blocks_before_remote_verification(self):
        active = {"sha": "b" * 40}
        release = SimpleNamespace(Deployment=lambda _: SimpleNamespace(state={"active": active}))
        migration = SimpleNamespace(HostMigration=Mock())
        with self.assertRaisesRegex(installer.InstallError, "not the requested main revision"):
            installer.approved_release(release, migration, SimpleNamespace(available=Mock()), Mock(), "a" * 40)
        migration.HostMigration.assert_not_called()

    def test_install_posts_evidence_and_rolls_back_failed_postcheck(self):
        from contextlib import nullcontext
        evidence = {"evidence": {"version": 32}}
        self.enterContext(patch.object(installer, "sources", side_effect=self.verify))
        self.enterContext(patch.object(installer, "api", return_value=nullcontext((None,) * 5)))
        self.enterContext(patch.object(installer, "driver_session", return_value=nullcontext(None)))
        self.enterContext(patch.object(installer, "approved_release", return_value=[]))
        self.enterContext(patch.object(installer, "stage_release", return_value=self.stage))
        with patch.object(installer, "collect_review", side_effect=[(evidence, {}), (evidence, {})]):
            self.assertEqual(installer.install(self.work, self.transaction, {}, "a" * 40), evidence["evidence"])
        self.verify(self.installed, installer.UPGRADE)
        self.verify(self.stage, installer.LEGACY)
        self.assertTrue((self.work / "review.json").exists())
        self.assertFalse(self.transaction.journal.exists())
        installer.exchange(self.installed, self.stage)
        with patch.object(installer, "collect_review", side_effect=[(evidence, {}), ValueError("postcheck")]):
            with self.assertRaisesRegex(ValueError, "postcheck"):
                installer.install(self.work, self.transaction, {}, "a" * 40)
        self.verify(self.installed, installer.LEGACY)
        self.assertFalse(self.transaction.journal.exists())
        self.assertFalse((self.work / "review.json").exists())

    def test_independent_approval_and_enrollment_are_bound(self):
        from contextlib import nullcontext
        from migration import fingerprint
        history = [[32, "32", "fixture", 1, 1]]
        proof = {"history": fingerprint(history), "schema": "a" * 64}
        claimed = fingerprint(proof)
        evidence = {"baseline_sha256": claimed, "version": 32}
        sha = "a" * 40
        driver = SimpleNamespace(preconditions=Mock(return_value="settings"),
                                 enroll_baseline=Mock(return_value=evidence),
                                 check_anchor=Mock(return_value={"proof": proof}))
        review = {"release": sha, "preconditions": "settings", "evidence": evidence}
        self.enterContext(patch.object(installer, "sources"))
        self.enterContext(patch.object(installer, "api", return_value=nullcontext(
            (None, SimpleNamespace(fingerprint=fingerprint), None, None, None))))
        self.enterContext(patch.object(installer, "driver_session", return_value=nullcontext(driver)))
        self.enterContext(patch.object(installer, "approved_release", return_value=history))
        installer.write_review(self.work, review, {"fixture": "private"})
        with self.assertRaisesRegex(installer.InstallError, "differ"):
            installer.enroll_review(self.work, {}, sha, "b" * 64)
        driver.enroll_baseline.assert_called_once_with("baseline-evidence", {})
        driver.enroll_baseline.reset_mock()
        self.assertEqual(installer.enroll_review(self.work, {}, sha, claimed), evidence)
        driver.enroll_baseline.assert_any_call("enroll-baseline", {"baseline_sha256": claimed})
        driver.check_anchor.assert_called_once_with(history)
        (self.work / "independent-evidence.json").write_text(json.dumps({"fixture": "changed"}))
        with self.assertRaisesRegex(installer.InstallError, "evidence file changed"):
            installer.enroll_review(self.work, {}, sha, claimed)


class TransitionRecoveryTests(unittest.TestCase):
    fixture = Path(__file__).with_name("test-fixtures") / "ops05d_host.py"

    def start(self, folder, action, fault="", approval=""):
        return subprocess.run([sys.executable, "-B", str(self.fixture), str(folder), action, fault, approval],
                              capture_output=True, text=True, timeout=20)

    def state(self, folder, file):
        return json.loads((folder / file).read_bytes())

    def setup_host(self, folder):
        process = self.start(folder, "setup")
        self.assertEqual(process.returncode, 0, process.stderr)
        return process.stdout.strip()

    def verify_restored(self, folder, expected_runner, expected_views):
        host = self.state(folder, "host.json")
        self.assertEqual(host["views"], expected_views)
        self.assertFalse(host["locked"])
        self.assertTrue(host["running"])
        self.assertEqual(self.state(folder, "runner/migration_driver.py"), expected_runner)
        self.assertNotIn("schema_change", self.state(folder, "deployment.json"))
        for file in ("maintenance.flag", "work/view-transition.json", "work/transaction.json"):
            self.assertFalse((folder / file).exists(), file)

    def test_real_sigkill_and_fresh_recovery_at_seven_host_boundaries(self):
        previous = {"FIRST_VIEW": ["old-first"], "SECOND_VIEW": ["old-second"]}
        target = {"FIRST_VIEW": ["new-first"], "SECOND_VIEW": ["new-second"]}
        cases = [
            ("fencing", "pre-ddl", 0, "old", True, False, False),
            ("account-grant", "ddl", 0, "old", True, False, False),
            ("first-alter", "ddl", 1, "old", True, False, False),
            ("before-exchange", "views-complete", 2, "old", True, False, False),
            ("after-exchange", "views-complete", 2, "new", True, False, True),
            ("service-restore", "installed", 2, "new", False, True, False),
            ("https-recovery", "installed", 2, "new", False, True, False),
        ]
        for boundary, phase, actions, runner_before, locked, running, exchanging in cases:
            with self.subTest(boundary=boundary), tempfile.TemporaryDirectory() as temp:
                folder = Path(temp)
                signature = self.setup_host(folder)
                killed = self.start(folder, "apply", boundary, signature)
                self.assertEqual(killed.returncode, -signal.SIGKILL, killed.stderr)
                self.assertTrue((folder / "maintenance.flag").exists())
                journal = self.state(folder, "work/view-transition.json")
                self.assertEqual(journal["phase"], phase)
                self.assertEqual(journal["plan"], signature)
                if boundary == "account-grant":
                    self.assertEqual(journal["events"][-1][:3], ["grant", "dedicated:1", "before"])
                if boundary == "first-alter":
                    self.assertEqual(journal["events"][-1][:3], ["view", "FIRST_VIEW", "before"])
                self.assertEqual(self.state(folder, "deployment.json")["schema_change"]["plan"], signature)
                self.assertEqual((folder / "work/transaction.json").exists(), exchanging)
                host = self.state(folder, "host.json")
                self.assertEqual((len(host["ddl"]), host["locked"], host["running"]), (actions, locked, running))
                if boundary == "account-grant":
                    self.assertTrue(host["account"])
                    self.assertEqual(host["grants"], ["GRANT first"])
                self.assertEqual(self.state(folder, "runner/migration_driver.py"), runner_before)
                if not exchanging:
                    rejected = self.start(folder, "recover", approval="0" * 64)
                    self.assertEqual(rejected.returncode, 1, rejected.stderr)
                    self.assertEqual(json.loads(rejected.stderr)["code"], "TRANSITION_APPROVAL_MISMATCH")
                    self.assertEqual(self.state(folder, "host.json"), host)
                recovered = self.start(folder, "recover", approval=signature)
                self.assertEqual(recovered.returncode, 0, recovered.stderr)
                forward = boundary in ("service-restore", "https-recovery")
                self.verify_restored(folder, "new" if forward else "old", target if forward else previous)
                self.assertEqual(len(self.state(folder, "host.json")["ddl"]), actions if forward else actions * 2)
                if boundary == "account-grant":
                    self.assertEqual(self.state(folder, "host.json")["grants"], ["GRANT first"])

    def test_unknown_view_blocks_recovery_without_new_ddl(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            signature = self.setup_host(folder)
            stopped = self.start(folder, "apply", "first-alter", signature)
            self.assertEqual(stopped.returncode, -signal.SIGKILL, stopped.stderr)
            host = self.state(folder, "host.json")
            host["views"]["FIRST_VIEW"] = ["unapproved"]
            installer.write_record(folder / "host.json", host)
            result = self.start(folder, "recover", approval=signature)
            self.assertEqual(result.returncode, 1, result.stderr)
            self.assertEqual(json.loads(result.stderr)["code"], "VIEW_DEFINITION_DRIFT")
            self.assertEqual(self.state(folder, "host.json")["ddl"], host["ddl"])
            self.assertTrue((folder / "maintenance.flag").exists())
            self.assertTrue((folder / "work/view-transition.json").exists())
            self.assertIn("schema_change", self.state(folder, "deployment.json"))

    def test_compound_failures_preserve_primary_and_safe_recovery_diagnostics(self):
        cases = [
            ("pre-recovered", "NGINX_DRAIN_UNAVAILABLE", [], False, False),
            ("pre-restore-failure", "NGINX_DRAIN_UNAVAILABLE", [("restore-service", "WRITER_RESTART_FAILED")], True, False),
            ("post-recovered", "WRITER_RESTART_FAILED", [], True, True),
            ("post-refence-failure", "WRITER_RESTART_FAILED", [("refence", "WRITER_STATE_DRIFT")], True, False),
            ("https-failure", "SERVICE_HTTPS_RESTORE_FAILED", [], True, True),
            ("https-maintenance-failure", "SERVICE_HTTPS_RESTORE_FAILED",
             [("maintenance", "TRANSITION_CHECK_FAILED"), ("refence", "TRANSITION_CHECK_FAILED")], True, False),
        ]
        for fault, code, errors, journal, locked in cases:
            with self.subTest(fault=fault), tempfile.TemporaryDirectory() as temp:
                folder = Path(temp)
                signature = self.setup_host(folder)
                result = self.start(folder, "apply", fault, signature)
                self.assertEqual((result.returncode, result.stdout), (1, ""))
                self.assertNotIn("synthetic private", result.stderr)
                self.assertNotIn("Traceback", result.stderr)
                report = json.loads(result.stderr)
                self.assertEqual(report["code"], code)
                self.assertEqual(report["recovery_failed"], bool(errors))
                self.assertEqual(report["recovery_errors"], [{"operation": op, "code": err} for op, err in errors])
                self.assertIsNone(report["fencing_verified"])
                self.assertEqual(report["recovery_required"], journal)
                self.assertIs(report["database_ddl_possible"], (not fault.startswith("pre")) if journal else None)
                self.assertEqual((folder / "work/view-transition.json").exists(), journal)
                self.assertEqual("schema_change" in self.state(folder, "deployment.json"), journal)
                self.assertEqual((folder / "maintenance.flag").exists(), journal and fault != "https-maintenance-failure")
                self.assertEqual(self.state(folder, "host.json")["locked"], locked)
                if fault.startswith("https"):
                    recovered = self.start(folder, "recover", approval=signature)
                    self.assertEqual(recovered.returncode, 0, recovered.stderr)
                    self.verify_restored(folder, "new", {"FIRST_VIEW": ["new-first"], "SECOND_VIEW": ["new-second"]})

    def test_unknown_error_like_private_code_is_not_published(self):
        source = RuntimeError("WRITER_PRIVATE_TOKEN: secret")
        self.assertEqual(installer.error_details(source), ("TRANSITION_CHECK_FAILED", []))


if __name__ == "__main__":
    unittest.main()
