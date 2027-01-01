"""Driver admission and lifecycle tests without a database or Docker."""
import io
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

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


if __name__ == "__main__":
    unittest.main()
