"""Offline checks. All database calls in this file are fakes."""
import hashlib
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch

import collect

sys.path.insert(0, str(Path(os.environ["SAKEZUKI_QA_CHECKOUT"]) / "deploy/blue-green"))
import migration as m
import migration_contract as c
import migration_driver as d
from release import DeployError


class CollectTests(unittest.TestCase):
    def migrations(self):
        actual = Path(os.environ["SAKEZUKI_QA_CHECKOUT"])

        def git(*args, binary=False):
            output = subprocess.check_output(["git", "-C", str(actual), *args])
            return output if binary else output.decode()

        return tuple(m.sql_files(git, rev, git("rev-parse", f"{rev}:{m.MIGRATIONS}").strip())
                     for rev in (collect.BASE, collect.TARGET))

    def source(self, *, security="DEFINER", dependency="fixture", exists=b"1\n"):
        active, target = self.migrations()
        history = [[n, str(n), v[0], v[2], 1] for n, v in sorted(active.items())]
        metadata = {"tables": {}, "views": {"V": [
            "select `fixture`.`T`.`id` from `fixture`.`T`", "NONE",
            security, "reader@localhost", "utf8mb4", "utf8mb4_0900_ai_ci"]}}
        commands = []

        def mysql(role, statement):
            commands.append((role, statement))
            self.assertTrue(statement.startswith("START TRANSACTION READ ONLY;\n"))
            self.assertTrue(statement.endswith(";\nROLLBACK;"))
            if role == "fence":
                if "FROM mysql.user" in statement:
                    return exists
                self.assertIn("SHOW GRANTS FOR 'reader'@'localhost'", statement)
                return b"GRANT SELECT ON fixture.T TO reader@localhost\n"
            self.assertEqual(role, "backup")
            if "SHOW GRANTS" in statement:
                return b"GRANT SELECT, SHOW VIEW ON `fixture`.* TO `backup`@`localhost`\n"
            if "VIEW_TABLE_USAGE" in statement:
                return json.dumps(["V", dependency, "T"]).encode().hex().encode() + b"\n"
            self.assertIn("SELECT 1 FROM `V` LIMIT 0", statement)
            return b""

        driver = SimpleNamespace(db={"schema": "fixture"}, mysql=mysql, db_identity=Mock(),
                                 history=lambda _read: history, migration_sql_mode=lambda _read: ["STRICT_TRANS_TABLES"])
        return driver, SimpleNamespace(schema=lambda _read: metadata, qname=c.qname), active, target, commands

    def test_actual_sql_and_history_pin(self):
        active, target = self.migrations()
        self.assertEqual(len(active), 32)
        self.assertEqual({n: target[n] for n in active}, active)
        self.assertEqual(hashlib.sha256(target[33][3]).hexdigest(), collect.SQL_SHA)
        c.admit_sql(target[33][3])

    def test_live_scope(self):
        driver, schema, active, target, calls = self.source()
        _, _, deps, grants, _ = collect.live_evidence(driver, schema, d, m, active, target)
        self.assertEqual(deps, [["V", "fixture", "T"]])
        self.assertEqual(set(grants), {"'reader'@'localhost'"})
        self.assertEqual([role for role, _ in calls], ["backup", "backup", "fence", "fence", "backup"])

    def test_rejects_external_dependency(self):
        driver, schema, active, target, _ = self.source(dependency="unapproved")
        with self.assertRaises(DeployError):
            collect.live_evidence(driver, schema, d, m, active, target)

    def test_rejects_invoker_until_reviewed(self):
        driver, schema, active, target, _ = self.source(security="INVOKER")
        with self.assertRaises(DeployError):
            collect.live_evidence(driver, schema, d, m, active, target)

    def test_rejects_missing_definer(self):
        driver, schema, active, target, _ = self.source(exists=b"0\n")
        with self.assertRaises(DeployError):
            collect.live_evidence(driver, schema, d, m, active, target)

    def test_does_not_overwrite_evidence(self):
        with tempfile.TemporaryDirectory() as work:
            file = Path(work) / "evidence"
            collect.write_file(file, b"original")
            with self.assertRaises(FileExistsError):
                collect.write_file(file, b"replacement")
            self.assertEqual(file.read_bytes(), b"original")

    def test_flyway_targets_only_restore_container(self):
        _, target = self.migrations()
        before = {"tables": {}, "views": {}}
        after = {"tables": {"RECOMMEND_OBSERVATION": {}}, "views": {}}
        history = [[n, str(n), entry[0], entry[2], 1] for n, entry in sorted(target.items())]
        mode = ["STRICT_TRANS_TABLES"]
        with tempfile.TemporaryDirectory() as temp:
            dir = Path(temp)
            backup = dir / "backup.sql"
            backup.write_text("fixture")
            driver = SimpleNamespace(work=dir, db={"schema": "fixture"}, flyway=Mock(),
                                     restore_mysql=Mock(return_value=("fixture_container", Mock(), "synthetic", "uuid")),
                                     migration_sql_mode=Mock(return_value=mode), invariant=Mock(),
                                     history=Mock(side_effect=[history[:32], history]))
            schema = SimpleNamespace(schema=Mock(side_effect=[before, after]), digest=c.digest,
                                     admit_sql=c.admit_sql, prepare=Mock(),
                                     verify=Mock(return_value=({"risk": "LOW", "affected_rows": 0}, {})))
            result = collect.rehearse(driver, schema, d, m, backup, {"sha256": d.sha_file(backup)},
                                      history[:32], before, mode, target)
            self.assertEqual(result["33"]["contract"]["after"], c.digest(after))
            self.assertEqual([call.args[2] for call in driver.flyway.call_args_list], ["validate", "migrate", "validate"])
            for args, kwargs in driver.flyway.call_args_list:
                self.assertEqual(args[0], "container:fixture_container")
                self.assertTrue(kwargs["url"].startswith("jdbc:mysql://127.0.0.1:3306/fixture?"))

    def test_checkout_target_changed(self):
        with self.assertRaises(DeployError):
            collect.check_approved_inputs(Mock(return_value="wrong revision"), Path("/unused"), m, d)

    def test_git_ignores_injected_environment_and_disables_fsmonitor(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            repo = root / "checkout"
            marker = root / "external-ran"
            helper = root / "git"
            helper.write_text(f"#!/bin/sh\ntouch '{marker}'\nexit 99\n")
            helper.chmod(0o755)
            config = root / "injected-config"
            config.write_text(f"[core]\nfsmonitor = {helper}\n")
            subprocess.run(["/usr/bin/git", "init", "--quiet", str(repo)], check=True)
            subprocess.run(["/usr/bin/git", "-C", str(repo), "config", "core.fsmonitor", str(helper)], check=True)
            env = {"PATH": str(root), "GIT_CONFIG_GLOBAL": str(config), "GIT_CONFIG_SYSTEM": str(config),
                   "GIT_CONFIG_COUNT": "1", "GIT_CONFIG_KEY_0": "core.fsmonitor",
                   "GIT_CONFIG_VALUE_0": str(helper), "GIT_DIR": str(root / "missing"),
                   "GIT_EXEC_PATH": str(root), "GIT_ASKPASS": str(helper)}
            with patch.dict(os.environ, env):
                self.assertEqual(collect.git_checkout(repo, SimpleNamespace(protected=lambda path, **kw: path,
                                                                          require=d.require)), repo)
                self.assertEqual(collect.git_read(repo, "status", "--porcelain"), "")
                actual = Path(os.environ["SAKEZUKI_QA_CHECKOUT"])
                sql = collect.git_read(actual, "show", f"{collect.TARGET}:{m.MIGRATIONS}/"
                                       "V33__recommendation_observation.sql", binary=True)
                self.assertEqual(hashlib.sha256(sql).hexdigest(), collect.SQL_SHA)
            self.assertFalse(marker.exists())

    def test_git_rejects_local_include_and_filter(self):
        verifier = SimpleNamespace(protected=lambda path, **kw: path, require=d.require)
        with tempfile.TemporaryDirectory() as work:
            repo = Path(work)
            subprocess.run(["/usr/bin/git", "init", "--quiet", str(repo)], check=True)
            config = repo / ".git" / "config"
            original = config.read_text()
            for external in ('[include]\npath = /dev/null\n', '[filter "test"]\nprocess = /bin/false\n'):
                with self.subTest(external=external):
                    config.write_text(original + external)
                    with self.assertRaisesRegex(DeployError, "Unexpected local Git configuration"):
                        collect.git_checkout(repo, verifier)

    def test_installed_file_rejected_before_import_on_hardlink_or_tamper(self):
        installed_fixture = Path(os.environ["SAKEZUKI_QA_CHECKOUT"]) / "deploy/blue-green"
        original_lstat = Path.lstat

        def synthetic_root_stat(path):
            entry = original_lstat(path)
            fields = list(entry)
            fields[stat.ST_UID] = 0
            if path in root.parents:
                fields[stat.ST_MODE] &= ~0o022
            return os.stat_result(fields)

        for mode, error in (("hardlink", PermissionError), ("tampered", ValueError), ("symlink", PermissionError)):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                for filename in collect.PYTHON_FILES:
                    (root / filename).write_bytes((installed_fixture / filename).read_bytes())
                module = root / "migration.py"
                if mode == "hardlink":
                    os.link(module, root / "alias")
                elif mode == "tampered":
                    module.write_bytes(b"raise AssertionError('Unverified module executed')\n")
                else:
                    module.rename(root / "alias")
                    module.symlink_to(root / "alias")
                with patch.object(collect, "INSTALLED", root), patch.object(Path, "lstat", synthetic_root_stat), \
                        patch("builtins.__import__", side_effect=AssertionError("Import before verification")) as load:
                    with self.assertRaises(error):
                        collect.installed_api()
                    load.assert_not_called()

        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            for filename in collect.PYTHON_FILES:
                (root / filename).write_bytes((installed_fixture / filename).read_bytes())
            with patch.object(collect, "INSTALLED", root), patch.object(Path, "lstat", synthetic_root_stat), \
                    patch.dict(sys.modules):
                for filename in collect.PYTHON_FILES:
                    if filename.endswith(".py"):
                        sys.modules.pop(Path(filename).stem, None)
                verified = collect.installed_api()
                self.assertEqual([Path(module.__file__).parent for module in verified], [root] * 4)
                self.assertEqual(verified[1].digest({}), c.digest({}))


if __name__ == "__main__":
    unittest.main()
