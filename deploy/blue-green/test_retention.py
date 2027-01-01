"""Synthetic fixtures only. No running database or host configuration required."""
import io
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import tempfile
import time
import unittest
from contextlib import redirect_stdout
from unittest.mock import Mock, patch

from migration_driver import Driver, fingerprint, read_json
from release import DeployError, replace
from retention import DAY, create_daily, exclusive, execute, expired, select_daily


class RetentionTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.store = self.root / "backups"
        self.store.mkdir(0o700)
        (self.root / "migration").mkdir()
        replace(self.root / "state.json", b'{"active":{"slot":"blue"}}')
        driver = self.driver = object.__new__(Driver)
        driver.root, driver.storage = self.root, self.store
        driver.label = "fixture"
        driver.verify = lambda path, **_: path
        driver.db = {"uuid": "local"}
        driver.db_identity = Mock()
        driver.docker = Mock(return_value=b"")
        driver.mysql = self.mysql
        disk = shutil.disk_usage(self.root)._replace(free=1024**3)
        mock = patch("migration_driver.shutil.disk_usage", return_value=disk)
        mock.start()
        self.addCleanup(mock.stop)
        self.now = int(time.time())
        self.output = io.StringIO()
        redirect = redirect_stdout(self.output)
        redirect.__enter__()
        self.addCleanup(redirect.__exit__, None, None, None)

    @staticmethod
    def mysql(role, sql=None, **options):
        if role == "backup":
            options["stdout"].write(b"synthetic-private-row\n-- Dump completed on fixture\n")
            return
        return b"0\n" * (4 if role == "fence" else 1)

    def test_backup_commit_and_failure(self):
        execute(self.driver, "backup")
        folder, = self.store.glob("daily-*")
        self.assertEqual(stat.S_IMODE(folder.stat().st_mode), 0o700)
        for path in folder.iterdir():
            self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600)
        self.assertNotIn("synthetic-private-row", self.output.getvalue())
        with patch.object(self.driver, "mysql", side_effect=self.mysql) as client:
            def incomplete(role, sql=None, **kw):
                if role == "backup":
                    kw["stdout"].write(b"partial")
                else:
                    return self.mysql(role, sql)
            client.side_effect = incomplete
            with self.assertRaises(DeployError):
                execute(self.driver, "run")
        with patch.object(self.driver, "mysql", side_effect=OSError("synthetic-secret")):
            with self.assertRaises(OSError):
                execute(self.driver, "run")
        self.assertNotIn("synthetic-secret", self.output.getvalue())
        self.assertEqual([folder], list(self.store.glob("daily-*")))
        sql, = folder.glob("*.sql")
        sql.write_bytes(b"x" * sql.stat().st_size)
        with self.assertRaises(DeployError):
            execute(self.driver, "dry-run")

    def test_age_and_safety(self):
        self.now += 31 * DAY
        with patch("time.time", return_value=self.now - 30 * DAY):
            final, meta, digest = self.driver.backup("final", {"rows": 1})
            receipt = self.store / ("a" * 64 + "-final.json")
            self.driver.write_bundle(receipt, dict(name=meta["name"], digest=digest,
                                                   reconciliation=fingerprint(meta["snapshot"])))
            rehearsal, _, _ = self.driver.backup("rehearsal")
        with patch("time.time", return_value=self.now - 14 * DAY):
            daily, _ = create_daily(self.driver)
        with self.assertRaises(DeployError):
            expired(self.store, "local", self.now)
        other = self.store / "unmanaged.sql"
        other.touch()
        pending = self.store / ".pending-example"
        pending.mkdir()
        with patch("time.time", return_value=self.now - 1):
            fresh, _ = create_daily(self.driver)
            self.assertFalse(expired(self.store, "local", self.now - 1))
        with patch("time.time", return_value=self.now):
            execute(self.driver, "dry-run")
            for path in (final, daily, rehearsal):
                self.assertIn(path.stem, self.output.getvalue())
                self.assertTrue(path.exists())
            execute(self.driver, "run")
        for path in (daily.parent, final, receipt, rehearsal, final.with_suffix(".json")):
            self.assertFalse(path.exists())
        for path in (fresh, other, pending):
            self.assertTrue(path.exists())

    def test_reject_links_and_invalid_manifest(self):
        daily, _ = create_daily(self.driver)
        record = daily.with_suffix(".json")
        meta = read_json(record)
        self.driver.write_bundle(record, meta | {"name": "../outside"})
        with self.assertRaises(DeployError):
            execute(self.driver, "dry-run")
        self.driver.write_bundle(record, meta)
        target = self.root / "outside"
        daily.rename(target)
        daily.symlink_to(target)
        with self.assertRaises(DeployError):
            execute(self.driver, "dry-run")
        daily.unlink()
        target.rename(daily)
        link = self.store / ("daily-" + "f"*24)
        link.symlink_to(self.root)
        with self.assertRaises(DeployError):
            execute(self.driver, "run")
        self.assertTrue(daily.exists())

    def test_deployment_and_recovery_interlocks(self):
        for lock in (self.root / "lock", self.store / "driver.lock"):
            with exclusive(lock), self.assertRaises(BlockingIOError):
                execute(self.driver, "run")
        for path, value in ((self.store / "recovery.hold", {}),
                            (self.root / "migration/plan.json", {"expires": self.now + DAY}),
                            (self.root / "state.json", {"active": {"slot": "blue"}, "schema_change": {"phase": "ddl"}})):
            self.driver.write_bundle(path, value)
            with self.assertRaises(DeployError):
                execute(self.driver, "run")
            path.unlink()
        self.driver.docker.assert_not_called()

    def test_daily_selection_uses_post_baseline_backup_and_rejects_tampering(self):
        with patch("time.time", return_value=self.now - 40):
            create_daily(self.driver)
        self.assertIsNone(select_daily(self.driver, self.now - 20, self.now))
        with patch("time.time", return_value=self.now - 10):
            dump, metadata = create_daily(self.driver)
        self.assertEqual(select_daily(self.driver, self.now - 20, self.now),
                         (dump, metadata, fingerprint(metadata)))
        dump.write_bytes(b"forged" * dump.stat().st_size)
        with self.assertRaisesRegex(DeployError, "Invalid backup pair"):
            select_daily(self.driver, self.now - 20, self.now)


class ComposeTests(unittest.TestCase):
    def test_persistent_logging_and_json(self):
        here = Path(__file__).resolve().parent
        with tempfile.TemporaryDirectory() as tmp:
            env = Path(tmp) / "backend.env"
            sample = '{"member-cleanup":{"keys":{"beta1":"synthetic"}},"other":true}'
            env.write_text("SPRING_APPLICATION_JSON=" + sample + "\n")
            params = dict(PATH=os.environ["PATH"], BACKEND_IMAGE="example:local", FRONTEND_IMAGE="example:local",
                          SAKEZUKI_HOST="example.invalid", SAKEZUKI_SLOT="blue", SAKEZUKI_NETWORK="test",
                          SAKEZUKI_BACKEND_ENV=str(env), SAKEZUKI_PROXY_DIR=tmp, SAKEZUKI_PROXY_TEMPLATE=str(env),
                          PUBLIC_HOST="example.invalid", TLS_CERT_DIR=tmp)

            def config(*paths):
                args = ["docker", "compose", "--env-file", "/dev/null", "-p", "sakezuki"]
                for path in paths:
                    args.extend(["-f", str(here / path)])
                return json.loads(subprocess.check_output(args + ["config", "--format", "json"],
                                                         env=params, stderr=subprocess.PIPE))["services"]

            slots = config("slot.yaml")
            self.assertEqual(slots["slot-backend"]["environment"]["SPRING_APPLICATION_JSON"], sample)
            for name in ("docker-compose.yaml", "compose.https.yaml"):
                shutil.copy(here.parents[1] / name, tmp)
            (Path(tmp) / ".env").touch()
            shared = config(Path(tmp) / "docker-compose.yaml", Path(tmp) / "compose.https.yaml", "proxy.override.yaml")
            self.assertTrue(any(v.get("source") == "sakezuki-mysql-data" and v["target"] == "/var/lib/mysql"
                                for v in shared["mysql"]["volumes"]))
            for service in (*slots.values(), shared["mysql"], shared["nginx"]):
                self.assertEqual(service["logging"], {"driver": "json-file", "options": {"max-size": "10m", "max-file": "3"}})


if __name__ == "__main__":
    unittest.main()
