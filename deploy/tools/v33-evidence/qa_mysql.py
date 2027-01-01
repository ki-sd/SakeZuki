"""Socket-only SQL smoke test for the collector on a disposable MySQL with no network."""
import os
from pathlib import Path
import subprocess
import sys
from types import SimpleNamespace

import collect

path = Path(__file__).resolve().parent
mysql = Path((path / ".mysql-qa-path").read_text().strip())
assert mysql.parent == Path("/dev/shm") and mysql.name.startswith("sakezuki-v33-evidence-qa.")
assert (mysql / "mysql.sock").is_socket()
sys.path.insert(0, str(Path(os.environ["SAKEZUKI_QA_CHECKOUT"]) / "deploy/blue-green"))
import migration as m
import migration_contract as c
import migration_driver as d
from test_collect import CollectTests

isolated = os.environ | {"LD_LIBRARY_PATH": ":".join(str(mysql / lib)
                      for lib in ("lib64", "lib64/mysql", "lib64/mysql/private"))}


def query(role, statement, database="q33_preflight"):
    return subprocess.check_output(
        [str(mysql / "bin/mysql"), "--no-defaults", "--protocol=SOCKET",
         f"--socket={mysql}/mysql.sock", f"--user={role}", "-NB", database],
        input=statement.encode(), env=isolated)


assert query("root", "SELECT @@skip_networking", "mysql") == b"1\n"
query("root", """
    DROP DATABASE IF EXISTS q33_preflight;
    DROP USER IF EXISTS 'q33_owner'@'localhost', 'q33_backup'@'localhost', 'q33_fence'@'localhost';
    CREATE DATABASE q33_preflight;
    CREATE TABLE q33_preflight.T(id INT PRIMARY KEY);
    INSERT INTO q33_preflight.T VALUES (5);
    CREATE USER 'q33_owner'@'localhost' ACCOUNT LOCK;
    CREATE USER 'q33_backup'@'localhost';
    CREATE USER 'q33_fence'@'localhost';
    GRANT SELECT ON q33_preflight.T TO 'q33_owner'@'localhost';
    GRANT SELECT, SHOW VIEW ON q33_preflight.* TO 'q33_backup'@'localhost';
    GRANT SELECT ON mysql.* TO 'q33_fence'@'localhost';
    GRANT SELECT ON q33_preflight.* TO 'q33_fence'@'localhost';
    CREATE DEFINER='q33_owner'@'localhost' SQL SECURITY DEFINER VIEW q33_preflight.V AS SELECT id FROM q33_preflight.T;
    CREATE TABLE q33_preflight.flyway_schema_history (
        installed_rank INT, version VARCHAR(10), script VARCHAR(150), checksum INT, success INT);
""", "mysql")
active, target = CollectTests().migrations()
for n, (name, _, checksum, _) in sorted(active.items()):
    query("root", f"INSERT INTO flyway_schema_history VALUES ({n},'{n}','{name}',{checksum},1)")
driver = SimpleNamespace(db={"schema": "q33_preflight"}, db_identity=lambda _role: None,
                         history=d.Driver.history, migration_sql_mode=d.Driver.migration_sql_mode,
                         mysql=lambda role, statement: query("q33_" + role, statement))
history, schema, dependencies, grants, _ = collect.live_evidence(driver, c, d, m, active, target)
assert len(history) == 32 and dependencies == [["V", "q33_preflight", "T"]]
assert "V" in schema["views"] and "'q33_owner'@'localhost'" in grants
print("PASS: real MySQL read-only metadata, view access, and named definer privilege evidence")
query("root", "REVOKE SELECT ON q33_preflight.T FROM 'q33_owner'@'localhost'")
try:
    collect.live_evidence(driver, c, d, m, active, target)
except subprocess.CalledProcessError as error:
    assert error.returncode == 1
else:
    raise AssertionError("Revoked definer privileges did not fail the collector")
print("PASS: real MySQL access probe blocks revoked definer privileges")
