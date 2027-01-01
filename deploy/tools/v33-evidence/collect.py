"""Reviewed one-shot V32 evidence collection on OCI A1-2. No deploy-driver phase is invoked."""
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import stat
import subprocess
import sys
import tempfile
import time
from types import ModuleType

INSTALLED = Path("/opt/sakezuki-release")
BASE = "f19de38683ff5115989bbf1f8b425cd49c350184"
TARGET = "6968b63fb99642786cc1a2de415e9e15f2b68708"
SQL_SHA = "6f25175b744b9523569f28d1d1b77ae3546e5bd5df2efe4e662e618271a08125"
PYTHON_FILES = (
    "release.py", "migration.py", "migration_driver.py", "migration_contract.py",
    "retention.py", "github_gate.py", "reconciliation-schema.json",
)
INSTALLED_SHA = "bcebf4afbfa5da939c4b4d79fe7e413f28d5b3b005c5cdc1b548bb9289fbfa53"
GIT_ENV = {"PATH": "/usr/bin:/bin", "HOME": "/nonexistent", "GIT_CONFIG_NOSYSTEM": "1",
           "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_TERMINAL_PROMPT": "0", "GIT_ALLOW_PROTOCOL": "",
           "GIT_NO_LAZY_FETCH": "1", "GIT_ATTR_NOSYSTEM": "1"}

# -I와 보호된 설치 경로를 사용한다. PR checkout에서 Python을 import하지 않는다.
def installed_api():
    for path in (*INSTALLED.parents, INSTALLED):
        info = path.lstat()
        if info.st_uid != 0 or info.st_mode & 0o022 or not stat.S_ISDIR(info.st_mode):
            raise PermissionError("Unprotected installed directory")
    sources = {}
    for filename in PYTHON_FILES:
        path = INSTALLED / filename
        info = path.lstat()
        if (info.st_uid != 0 or info.st_mode & 0o022 or not stat.S_ISREG(info.st_mode)
                or info.st_nlink != 1):
            raise PermissionError("Unprotected installed module")
        sources[filename] = path.read_bytes()
    checksums = b"".join(hashlib.sha256(source).digest() for source in sources.values())
    if hashlib.sha256(checksums).hexdigest() != INSTALLED_SHA:
        raise ValueError("Unexpected installed source revision")
    # 해시를 확인한 소스 바이트만 실행해 설치 경로의 bytecode 캐시를 사용하지 않는다.
    order = ("release", "github_gate", "migration_contract", "migration", "migration_driver", "retention")
    if set(order) & sys.modules.keys():
        raise ValueError("Installed module was already loaded")
    for name in order:
        filename = name + ".py"
        module = ModuleType(name)
        module.__file__ = str(INSTALLED / filename)
        sys.modules[name] = module
        exec(compile(sources[filename], module.__file__, "exec"), module.__dict__)
    return tuple(sys.modules[name] for name in ("migration", "migration_contract", "migration_driver", "retention"))


def git_read(checkout, *args, binary=False):
    if not args or args[0] not in {"config", "rev-parse", "status", "show", "ls-tree", "cat-file"}:
        raise ValueError("Unsupported Git evidence command")
    output = subprocess.check_output([
        "/usr/bin/git", "--no-pager", "--no-optional-locks", "--no-replace-objects",
        "-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null", "-c", "submodule.recurse=false",
        f"--git-dir={checkout / '.git'}", f"--work-tree={checkout}", *args,
    ], env=GIT_ENV, stdin=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=180)
    return output if binary else output.decode("utf-8")


def git_checkout(checkout, d):
    checkout = d.protected(checkout, directory=True)
    git_dir = d.protected(checkout / ".git", directory=True)
    config = d.protected(git_dir / "config")
    d.require(not os.path.lexists(git_dir / "commondir"), "Expected an independent checkout")
    # 로컬 설정의 include와 필터도 차단해 status가 외부 프로그램을 호출하지 않게 한다.
    keys = git_read(checkout, "config", "--file", str(config), "--no-includes", "--name-only", "--null", "--list")
    allowed = re.compile(r"(?:core\.(?:repositoryformatversion|filemode|bare|logallrefupdates|ignorecase|"
                         r"precomposeunicode|autocrlf|eol|safecrlf|fsmonitor)|remote\..+\.(?:url|fetch|tagopt)|"
                         r"branch\..+\.(?:remote|merge))")
    d.require(all(allowed.fullmatch(key) for key in keys.split("\0") if key), "Unexpected local Git configuration")
    return checkout


def write_file(path, data):
    with path.open("xb") as stream:
        stream.write(data)
        stream.flush()
        os.fsync(stream.fileno())


def read_only(query, sql):
    return query("START TRANSACTION READ ONLY;\n" + sql.rstrip().rstrip(";") + ";\nROLLBACK;")


def check_approved_inputs(git, installed, m, d):
    d.require(git("rev-parse", "HEAD").strip() == TARGET and not git("status", "--porcelain").strip(),
              "Unexpected or dirty target checkout")
    for filename in PYTHON_FILES:
        artifact = d.protected(installed / filename)
        d.require(artifact.read_bytes() == git("show", f"{BASE}:deploy/blue-green/{filename}", binary=True),
                  "Installed implementation differs from reviewed baseline")
    active = m.sql_files(git, BASE, git("rev-parse", f"{BASE}:{m.MIGRATIONS}").strip())
    target = m.sql_files(git, TARGET, git("rev-parse", f"{TARGET}:{m.MIGRATIONS}").strip())
    d.require(len(active) == 32 and len(target) == 33 and
              all(target.get(n) == entry for n, entry in active.items()), "Expected V32 plus exactly V33")
    return active, target


def live_evidence(driver, c, d, m, active, target):
    driver.db_identity("backup")
    driver.db_identity("fence")
    def read(sql):
        return read_only(lambda statement: driver.mysql("backup", statement), sql)
    d.scoped_grants(read("SHOW GRANTS"), driver.db["schema"], backup=True)
    history = driver.history(read)
    pending = m.pending_migrations(active, target, history)
    d.require(len(pending) == 1 and pending[0]["version"] == 33 and pending[0]["sha256"] == SQL_SHA,
              "Unexpected V33 SQL identity")
    schema = c.schema(read)
    deps = read("""SELECT HEX(JSON_ARRAY(VIEW_NAME,TABLE_SCHEMA,TABLE_NAME))
        FROM information_schema.VIEW_TABLE_USAGE WHERE VIEW_SCHEMA=DATABASE()
        ORDER BY VIEW_NAME,TABLE_SCHEMA,TABLE_NAME""")
    dependencies = [json.loads(bytes.fromhex(line.decode())) for line in deps.splitlines()]
    d.require({row[0] for row in dependencies} == schema["views"].keys() and
              all(row[1] == driver.db["schema"] for row in dependencies), "Unverified view dependency scope")

    grants = {}
    for view, values in sorted(schema["views"].items()):
        d.require(values[2] == "DEFINER", "Unexpected SQL SECURITY; review required")
        user, host = values[3].split("@", 1)
        account = f"'{d.identifier(user, m.SQL_NAME)}'@'{d.identifier(host, d.ACCOUNT_HOST)}'"
        if account not in grants:
            def fence(sql):
                return read_only(lambda statement: driver.mysql("fence", statement), sql)
            exists = fence(f"SELECT COUNT(*) FROM mysql.user WHERE User='{user}' AND Host='{host}'")
            d.require(exists == b"1\n", "Definer account is missing")
            grants[account] = fence(f"SHOW GRANTS FOR {account}").decode().splitlines()
            d.require(grants[account], "Definer grants are unreadable")
        # LIMIT 0은 결과 열, 행, 개인정보를 수집하지 않는다. 실제 권한 범위 검토는 별도 수행.
        d.require(not read(f"SELECT 1 FROM {c.qname(view)} LIMIT 0"), "Unexpected view result")
    return history, schema, dependencies, grants, driver.migration_sql_mode(read)


def rehearse(driver, c, d, m, dump, metadata, history, schema, mode, target):
    dump_hash = metadata["sha256"]
    database, query, password, _ = driver.restore_mysql(dump, metadata)
    network = f"container:{database}"
    account = {"user": "root", "password": password}
    url = (f"jdbc:mysql://127.0.0.1:3306/{driver.db['schema']}"
           "?sslMode=DISABLED&allowPublicKeyRetrieval=true")

    def flyway(path, phase, seconds=90):
        driver.flyway(network, path, phase, url=url, credentials=account, seconds=seconds)

    directory = driver.work / "sql"
    directory.mkdir(mode=0o700)
    for _, (name, _, _, sql) in sorted(target.items())[:32]:
        write_file(directory / name, sql)
    flyway(directory, "validate")
    before = c.schema(query)
    d.require(driver.history(query) == history and before == schema and
              driver.migration_sql_mode(query) == mode, "Restored V32 metadata, history or SQL mode differs")
    driver.invariant(query)
    rule = {"before": c.digest(before), "after": c.digest(before), "risk": "LOW",
            "max_rows": 0, "max_seconds": 60, "tables": {"RECOMMEND_OBSERVATION": {"empty": True}}}
    prepared = c.prepare(query, before, rule)
    name, _, checksum, sql = target[33]
    c.admit_sql(sql)
    write_file(directory / name, sql)
    flyway(directory, "migrate", rule["max_seconds"])
    flyway(directory, "validate")
    after = c.schema(query)
    rule["after"] = c.digest(after)
    policy = {"33": {"sql_sha256": SQL_SHA, "contract": rule}}
    m.release_policy(m.encoded(policy))
    finding, _ = c.verify(query, before, after, rule, prepared)
    d.require(finding["risk"] == "LOW" and finding["affected_rows"] == 0 and
              driver.history(query) == history + [[33, "33", name, checksum, 1]],
              "Unexpected V33 effects or history")
    for view in sorted(after["views"]):
        d.require(not query(f"SELECT 1 FROM {c.qname(view)} LIMIT 0"), "Unexpected isolated view result")
    driver.invariant(query)
    d.require(d.sha_file(dump) == dump_hash, "Backup changed")
    return policy


def collect(checkout, backup):
    if os.geteuid() != 0:
        raise PermissionError("Root operator required")
    m, c, d, retention = installed_api()
    checkout = git_checkout(checkout, d)

    def git(*args, binary=False):
        return git_read(checkout, *args, binary=binary)

    active, target = check_approved_inputs(git, INSTALLED, m, d)
    d.require(retention.DAILY.fullmatch(backup), "Select an existing approved daily backup")
    driver = d.Driver(d.read_json(d.protected(d.CONFIG, secret=True)))
    d.require(driver.storage == Path("/var/lib/sakezuki-schema-backup") and
              driver.root == Path("/var/lib/sakezuki-release"), "Unexpected OCI paths")
    collect_evidence(driver, c, d, m, retention, backup, active, target)


def collect_evidence(driver, c, d, m, retention, backup, active, target):
    with retention.exclusive(driver.root / "lock"), retention.exclusive(driver.storage / "driver.lock"):
        retention.available(driver)
        d.require(not driver.docker("ps", "-aq", "--filter", f"label={driver.label}").strip(),
                  "Previous driver container needs operator review")
        metadata, (dump, _) = retention.bundle(d.private(driver.storage / backup),
                                              backup, driver.db["uuid"], int(time.time()))
        with tempfile.TemporaryDirectory(prefix="v33-work-", dir=driver.storage) as work:
            driver.work = Path(work)
            try:
                history, schema, deps, grants, mode = live_evidence(driver, c, d, m, active, target)
                candidate = rehearse(driver, c, d, m, dump, metadata, history, schema, mode, target)
                again = live_evidence(driver, c, d, m, active, target)
                d.require(again == (history, schema, deps, grants, mode), "Live baseline changed during rehearsal")
                retention.available(driver)
            finally:
                for container in reversed(driver.containers.copy()):
                    driver.remove_container(container)
        result = Path(tempfile.mkdtemp(prefix="v33-evidence-", dir=driver.storage))
        private = result / "private.json"
        write_file(private, m.encoded({"schema": schema, "history": history, "dependencies": deps,
                                      "definer_grants": grants, "backup_sha256": metadata["sha256"],
                                      "sql_mode": mode, "candidate": candidate}))
        report = {"schemaRehearsal": "PASS", "viewAccessProbe": "PASS",
                  "definerGrantsReview": "PENDING", "baselineVersion": 32, "targetVersion": 33,
                  "targetHead": TARGET, "sqlSha256": SQL_SHA,
                  "beforeSha256": candidate["33"]["contract"]["before"],
                  "afterSha256": candidate["33"]["contract"]["after"],
                  "privateEvidenceSha256": d.sha_file(private),
                  "backupSha256": metadata["sha256"], "risk": "LOW", "affectedRows": 0}
        write_file(result / "share.json", m.encoded(report) + b"\n")
        print(f"Review locally: {result}/share.json")
        print("View grants review remains PENDING")


def main():
    os.umask(0o077)
    def interrupted(_signum, _frame):
        raise InterruptedError

    for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(sig, interrupted)
    stage = "arguments"
    try:
        if len(sys.argv) != 4 or sys.argv[3] != "--reviewed-a1-2":
            raise ValueError
        filename = Path(sys.argv[1])
        if not filename.is_absolute() or ".." in filename.parts:
            raise ValueError
        stage = "evidence collection"
        collect(filename, sys.argv[2])
    except Exception as error:
        print(f"V33 evidence BLOCKED ({stage}, {type(error).__name__})", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
