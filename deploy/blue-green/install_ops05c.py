"""One-time OPS-NEXT-05C installation and independently approved V32 enrollment."""
import argparse
import base64
import contextlib
import ctypes
import fcntl
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import shutil
import signal
import stat
import subprocess
import sys
import tempfile
import time
from types import ModuleType

INSTALL = Path("/opt/sakezuki-release")
DEPLOYMENT = Path("/var/lib/sakezuki-release")
CONFIG = Path("/etc/sakezuki/migration/driver.json")
LEGACY = {
    "release.py": "818a4afe759e3ec8364736dcb56d471cf68e613a06ec291f92866f0e3117c5bf",
    "migration.py": "c5101c431563a93213b55451096087409b721c35717ea1b9e8ab80b72d82d8f9",
    "migration_driver.py": "6353f31ea1d7d681b1bc10615481cc718d69a4a252c8a51d59c2d2ee46bc870b",
    "migration_contract.py": "ff5e45553507796b58f82a434420b03553c5c2aee912f7aff9afd4402e854679",
    "retention.py": "2ede69135863fd1df2ddefafa63c6b3ca5f8bbaa5fb16ac3322567c099c5fad1",
}
UPGRADE = {
    "release.py": "4b9ad7fdd89027506cc2f63711927e0d942e0be7bb3411d077840208e6fe8ac5",
    "migration.py": "3d31b6bbc9c47cbb0ffafff698fb070ba9461ebdf1d65be4ab142348db5f3efb",
    "migration_driver.py": "b0cdf428f932cce0959298c7cb544b03f38c094bcac8029af48b2b4928860349",
    "migration_contract.py": "b5bde9e6e459860cabfa391ec36187811a561a1d0d9ccf77ded2e06f890c6a75",
    "retention.py": "67a48de720016eaff199accedc71c442ad7cd80e2fdb6c9cc8f1b50365e3380c",
}
SHARED = {
    "github_gate.py": "3ebdbbec4a166bc91dad2272d9b3e0e6d0d800842afdb69c3bd5fe1ea1bdd547",
    "reconciliation-schema.json": "78a201a0e730c1d52e6a435a25a1a15e3d94127022afb50844daa32cc44bef71",
}
MODULES = ("release", "github_gate", "migration_contract", "migration", "migration_driver", "retention")
GIT = Path("/etc/sakezuki/migration/git")
SHA = re.compile(r"[0-9a-f]{40}")
HASH = re.compile(r"[0-9a-f]{64}")


class InstallError(ValueError):
    pass


class RecoveryFailure(InstallError):
    def __init__(self, primary, operation, failure):
        # 원본 예외와 복구 예외를 보존하되 일반 출력에는 안전한 코드만 전달한다.
        super().__init__("Transition recovery failed")
        self.primary = primary
        self.operation = operation
        self.failure = failure


def require(ok, reason):
    if not ok:
        raise InstallError(reason)


def protected(path, directory=False, mode=None):
    require(path.is_absolute() and ".." not in path.parts, "Expected protected absolute path")
    for entry in (*reversed(path.parents), path):
        info = entry.lstat()
        is_directory = entry != path or directory
        require(info.st_uid == 0 and not info.st_mode & 0o022 and
                (stat.S_ISDIR(info.st_mode) if is_directory else
                 stat.S_ISREG(info.st_mode) and info.st_nlink == 1), "Unprotected host path")
    require(mode is None or stat.S_IMODE(info.st_mode) == mode, "Unexpected protected file mode")
    return path


def digest(data):
    return hashlib.sha256(data).hexdigest()


def sources(directory, expected):
    data = {}
    for name, sha in (expected | SHARED).items():
        mode = (0o755 if name == "release.py" else 0o644) if name in expected else None
        raw = protected(directory / name, mode=mode).read_bytes()
        require(digest(raw) == sha, "Unknown installed module checksum")
        data[name] = raw
    return data


@contextlib.contextmanager
def api(directory, data):
    # 검증한 바이트만 실행하고 import 경로의 캐시나 checkout 코드는 사용하지 않는다.
    require(not set(MODULES) & sys.modules.keys(), "Conflicting Python modules")
    try:
        for name in MODULES:
            module = ModuleType(name)
            filename = f"{name}.py"
            module.__file__ = str(directory / filename)
            sys.modules[name] = module
            exec(compile(data[filename], module.__file__, "exec"), module.__dict__)
        yield tuple(sys.modules[name] for name in ("release", "migration", "migration_driver",
                                                    "migration_contract", "retention"))
    finally:
        for name in MODULES:
            sys.modules.pop(name, None)


def git_read(*args, binary=False, token=None):
    env = {"PATH": "/usr/bin:/bin", "HOME": "/nonexistent", "GIT_CONFIG_NOSYSTEM": "1",
           "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_TERMINAL_PROMPT": "0", "GIT_NO_LAZY_FETCH": "1",
           "GIT_ALLOW_PROTOCOL": "https" if token else ""}
    if token:
        basic = base64.b64encode(("x-access-token:" + token).encode()).decode()
        env.update(GIT_CONFIG_COUNT="2", GIT_CONFIG_KEY_0="http.https://github.com/.extraHeader",
                   GIT_CONFIG_VALUE_0="Authorization: Basic " + basic,
                   GIT_CONFIG_KEY_1="http.followRedirects", GIT_CONFIG_VALUE_1="false")
    raw = subprocess.check_output(["/usr/bin/git", "--no-pager", "--no-replace-objects",
                                   "-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false",
                                   f"--git-dir={GIT}", *args], env=env, stdin=subprocess.DEVNULL,
                                  stderr=subprocess.DEVNULL, timeout=180)
    return raw if binary else raw.decode()


def approved_release(release, migration, retention, driver, sha, *, transitioning=False):
    if not transitioning:
        retention.available(driver)
    protected(DEPLOYMENT / "config.json")
    protected(DEPLOYMENT / "state.json", mode=0o600)
    dep = release.Deployment(DEPLOYMENT)
    active = dep.state["active"]
    require(active["sha"] == sha, "Active release is not the requested main revision")
    require(dep.config.get("managed_schema_cutover") is True and
            dep.config.get("approved_schema_cutover") is True, "Existing managed cutover is not enabled")
    if transitioning:
        require(dep.state.get("schema_change", {}).get("phase") == "ops05d" and
                not any(dep.state.get(key) for key in ("pending", "retiring")) and
                not (driver.storage / "recovery.hold").exists() and
                protected(dep.proxy / "maintenance.flag").read_bytes() == b"schema migration\n" and
                dep.routes.read_bytes() == dep.rendered(active), "Missing owned maintenance window")
    else:
        dep.active_matches(active)
        dep.verify_https(active, False)
    config = protected(protected(GIT, directory=True) / "config")
    keys = git_read("config", "--file", str(config), "--no-includes", "--name-only", "--null", "--list")
    require(all(re.fullmatch(r"core\.(repositoryformatversion|filemode|bare|logallrefupdates)|"
                             r"remote\..+\.(url|fetch|tagopt)", key)
                for key in keys.split("\0") if key), "Unsupported local bare Git configuration")
    host = migration.HostMigration(dep)
    host.git = git_read
    host.verify(active, images=False)
    require(git_read("rev-parse", "refs/remotes/sakezuki/main").strip() == sha, "Verified main revision changed")
    files = migration.sql_files(git_read, sha, active["migration"])
    require(set(files) == set(range(1, 33)), "Active migrations must end exactly at V32")
    expected = [[n, str(n), entry[0], entry[2], 1] for n, entry in sorted(files.items())]
    require(driver.inspect()["history"] == expected, "Flyway V32 history differs from published SQL")
    return expected


@contextlib.contextmanager
def lock(path):
    with os.fdopen(os.open(path, os.O_CREAT | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_WRONLY, 0o600), "wb") as fd:
        s = os.fstat(fd.fileno())
        require(stat.S_ISREG(s.st_mode) and s.st_uid == 0 and s.st_nlink == 1 and not s.st_mode & 0o022,
                "Invalid host lock")
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


@contextlib.contextmanager
def driver_session(module, config):
    driver = module.Driver(config)
    require(not driver.docker("ps", "-aq", "--filter", f"label={driver.label}").strip(),
            "Unfinished driver container")
    with tempfile.TemporaryDirectory(prefix="ops05c-install-", dir=driver.storage) as tmp:
        driver.work = Path(tmp)
        try:
            yield driver
        finally:
            for container in reversed(driver.containers.copy()):
                driver.remove_container(container)


def fsync_directory(path):
    fd = os.open(path, os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def write_record(path, value):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as io:
        staging = Path(io.name)
        try:
            io.write(json.dumps(value, sort_keys=True).encode() + b"\n")
            io.flush()
            os.fsync(io.fileno())
            os.replace(staging, path)
            fsync_directory(path.parent)
        finally:
            staging.unlink(missing_ok=True)


def exchange(left, right):
    # Linux의 단일 교체로 정전·SIGKILL 이후에도 두 릴리스가 섞이지 않는다.
    rename = ctypes.CDLL(None, use_errno=True).renameat2
    rename.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint]
    if rename(-100, os.fsencode(left), -100, os.fsencode(right), 2) != 0:
        raise OSError(ctypes.get_errno(), "Atomic directory exchange unavailable")
    fsync_directory(left.parent)
    fsync_directory(right.parent)


def inode(path):
    info = path.stat()
    return [info.st_dev, info.st_ino]


class InstallTransaction:
    def __init__(self, installed, work, verify=sources):
        self.installed = installed
        self.work = work
        self.journal = work / "transaction.json"
        self.verify = verify

    def begin(self, stage):
        self.verify(self.installed, LEGACY)
        self.verify(stage, UPGRADE)
        write_record(self.journal, {"stage": stage.name, "old": inode(self.installed), "new": inode(stage)})
        exchange(self.installed, stage)

    def recover(self):
        data = json.loads(protected(self.journal, mode=0o600).read_bytes())
        require(set(data) == {"stage", "old", "new"} and re.fullmatch(r"generation-[A-Za-z0-9_]+", data["stage"]),
                "Invalid install journal")
        stage = protected(self.work / data["stage"], directory=True)
        pair = [inode(self.installed), inode(stage)]
        if pair == [data["new"], data["old"]]:
            self.verify(stage, LEGACY)
            self.verify(self.installed, UPGRADE)
            exchange(self.installed, stage)
        else:
            require(pair == [data["old"], data["new"]], "Unknown partial install orientation")
            self.verify(stage, UPGRADE)
        self.verify(self.installed, LEGACY)
        (self.work / "review.json").unlink(missing_ok=True)
        (self.work / "independent-evidence.json").unlink(missing_ok=True)
        self.finish()

    def finish(self):
        self.journal.unlink()
        fsync_directory(self.work)


def stage_release(work, sha):
    stage = Path(tempfile.mkdtemp(prefix="generation-", dir=work))
    try:
        populate_stage(stage, sha)
    except BaseException:
        shutil.rmtree(stage)
        raise
    return stage


def populate_stage(stage, sha):
    # 인접한 임시 루트에서 원본을 보존하고 고정된 실행기 파일만 바꾼다.
    for path in INSTALL.rglob("*"):
        protected(path, directory=path.is_dir())
        require(path.stat().st_dev == INSTALL.stat().st_dev, "Unexpected mount under installed runner")
    shutil.copytree(INSTALL, stage, dirs_exist_ok=True)
    for name, expected in UPGRADE.items():
        raw = git_read("show", f"{sha}:deploy/blue-green/{name}", binary=True)
        require(digest(raw) == expected, "Published driver differs from approved OPS-05D bytes")
        with (stage / name).open("wb") as fd:
            fd.write(raw)
            fd.flush()
            os.fsync(fd.fileno())
        (stage / name).chmod(0o755 if name == "release.py" else 0o644)
    for path in stage.rglob("*"):
        original = (INSTALL / path.relative_to(stage)).stat()
        os.chown(path, original.st_uid, original.st_gid)
        if path.is_file():
            with path.open("rb") as fd:
                os.fsync(fd.fileno())
    for path in sorted((p for p in stage.rglob("*") if p.is_dir()), key=lambda p: -len(p.parts)):
        fsync_directory(path)
    fsync_directory(stage)
    fsync_directory(stage.parent)


def v32_evidence(driver, contract, history):
    schema = contract.schema(lambda sql: driver.mysql("backup", sql))
    audited = []
    original = driver.mysql
    def observe(role, sql):
        value = original(role, sql)
        if sql.startswith("START TRANSACTION READ ONLY;") and (
                role == "fence" or "VIEW_TABLE_USAGE" in sql):
            audited.append([role, sql, value.decode()])
        return value
    driver.mysql = observe
    try:
        proof = driver.anchor_proof(history, schema)
    finally:
        driver.mysql = original
    return {"schema_metadata": schema, "flyway": history, "view_queries": audited, "proof": proof}


def observation(proof, history, migration):
    # 교체 중에는 증거만 읽는다. 실제 기준 등록은 평상시 가용성 검사를 통해서만 실행한다.
    return {"baseline_sha256": migration.fingerprint(proof), "version": len(history),
            **{key: proof[key] for key in ("history", "schema", "tables", "view_authority")}}


def collect_review(directory, expected, config, sha, *, transitioning=False):
    with api(directory, sources(directory, UPGRADE)) as (release, m, d, contract, retention):
        with driver_session(d, config) as driver:
            require(approved_release(release, m, retention, driver, sha, transitioning=transitioning) == expected,
                    "Flyway baseline changed while preparing installation")
            independent = v32_evidence(driver, contract, expected)
            if transitioning:
                public = observation(driver.anchor_proof(expected), expected, m)
            else:
                public = driver.enroll_baseline("baseline-evidence", {})
            require(public["version"] == 32 and public["baseline_sha256"] == m.fingerprint(independent["proof"]) and
                    public["history"] == m.fingerprint(expected), "Live baseline changed during collection")
            if os.path.lexists(driver.anchor_path(expected)):
                driver.check_anchor(expected, proof=independent["proof"])
            return {"release": sha, "preconditions": driver.preconditions(), "evidence": public}, independent


def write_review(work, review, independent):
    private_evidence = work / "independent-evidence.json"
    write_record(private_evidence, independent)
    write_record(work / "review.json", review | {"evidence_file_sha256": digest(private_evidence.read_bytes())})


def enroll_review(work, config, sha, approval):
    with api(INSTALL, sources(INSTALL, UPGRADE)) as (release, m, d, _, retention):
        with driver_session(d, config) as driver:
            history = approved_release(release, m, retention, driver, sha)
            review = json.loads(protected(work / "review.json", mode=0o600).read_bytes())
            private = protected(work / "independent-evidence.json", mode=0o600)
            require(digest(private.read_bytes()) == review["evidence_file_sha256"], "Review evidence file changed")
            observed = driver.enroll_baseline("baseline-evidence", {})
            require(review["release"] == sha and review["preconditions"] == driver.preconditions() and
                    observed == review["evidence"] and observed["baseline_sha256"] == approval,
                    "Approved baseline or installer inputs differ")
            # 상위 배포·DB 잠금을 계속 잡은 상태에서 등록 함수 자체의 드리프트 재검증을 사용한다.
            result = driver.enroll_baseline("enroll-baseline", {"baseline_sha256": approval})
            require(result == review["evidence"], "Enrollment differs from the reviewed evidence")
            receipt = driver.check_anchor(history)
            require(m.fingerprint(receipt["proof"]) == approval and receipt["proof"]["history"] == m.fingerprint(history),
                    "Enrolled baseline is not bound to the reviewed Flyway history")
            return result


def install(work, transaction, config, sha, *, transitioning=False):
    existing = digest(protected(INSTALL / "migration_driver.py", mode=0o644).read_bytes())
    current = UPGRADE if existing == UPGRADE["migration_driver.py"] else LEGACY
    with api(INSTALL, sources(INSTALL, current)) as (release, m, d, _, retention):
        with driver_session(d, config) as driver:
            history = approved_release(release, m, retention, driver, sha, transitioning=transitioning)
    if current == UPGRADE:
        review, independent = collect_review(INSTALL, history, config, sha, transitioning=transitioning)
        write_review(work, review, independent)
        return review["evidence"]
    stage = stage_release(work, sha)
    try:
        before, _ = collect_review(stage, history, config, sha, transitioning=transitioning)
        try:
            transaction.begin(stage)
            review, independent = collect_review(INSTALL, history, config, sha, transitioning=transitioning)
            require(before["evidence"] == review["evidence"], "Baseline changed during installation")
            write_review(work, review, independent)
            transaction.finish()
        except BaseException:
            if transaction.journal.exists():
                transaction.recover()
            raise
        return review["evidence"]
    except BaseException:
        if not transaction.journal.exists() and protected(stage, directory=True):
            sources(stage, UPGRADE)
            shutil.rmtree(stage)
        raise


def require_idle(storage):
    # 중단 복구에는 혼합 여부를 모르는 실행 모듈을 로드하지 않는다.
    state = json.loads(protected(DEPLOYMENT / "state.json", mode=0o600).read_bytes())
    plan = DEPLOYMENT / "migration/plan.json"
    require(state.get("active") and not any(state.get(key) for key in ("pending", "retiring", "schema_change"))
            and not os.path.lexists(DEPLOYMENT / "proxy/maintenance.flag")
            and not os.path.lexists(storage / "recovery.hold"), "Deployment or recovery is in progress")
    if os.path.lexists(plan):
        require(json.loads(protected(plan, mode=0o600).read_bytes())["expires"] <= time.time(),
                "An approval plan is still active")


VIEW_HEADER = re.compile(
    r"CREATE ALGORITHM=(UNDEFINED|MERGE|TEMPTABLE) DEFINER=`([A-Za-z0-9_]+)`@`([A-Za-z0-9%_.:-]+)` "
    r"SQL SECURITY DEFINER VIEW (`[A-Z_]+`(?: \(`[A-Za-z0-9_]+`(?:,`[A-Za-z0-9_]+`)*\))?) AS (.+)", re.S
)
# SHOW CREATE is parsed only at its fixed header. Quoted SQL remains opaque.
SQL_TOKEN = re.compile(r"`(?:``|[^`])*`|'(?:''|\\.|[^'\\])*'|[^;'\x00`\\/#-]+|/(?!\*)|-(?!-)", re.S)
TRANSITION_TTL = 3600
SHARED_SCHEMA_SHA256 = "5bfd456be5b120ce9fa9f2dad76d1e430fc100cbd03215eb9896c9d2cfafa504"


def unescape_mysql(value):
    replacements = {"n": "\n", "r": "\r", "t": "\t", "0": "\x00", chr(92): chr(92)}
    return re.sub(r"\\(.)", lambda match: replacements[match[1]], value)


def view_record(query, name):
    row = query(f"SHOW CREATE VIEW `{name}`").decode().rstrip("\n").split("\t")
    require(len(row) == 4 and row[0] == name, "VIEW_DEFINITION_DRIFT")
    _, ddl, charset, collation = map(unescape_mysql, row)
    match = VIEW_HEADER.fullmatch(ddl)
    require(match and match[4].split(" ", 1)[0] == f"`{name}`" and
            re.fullmatch(r"(?:utf8mb4|utf8mb3)", charset) and
            re.fullmatch(rf"{charset}_[a-zA-Z0-9_]+", collation) and
            "".join(SQL_TOKEN.findall(match[5])) == match[5], "VIEW_DEFINITION_DRIFT")
    return [match[1], match[2], match[3], match[4], match[5], charset, collation]


def alter_view(query, view):
    algorithm, user, host, name, body, charset, collation = view
    # 승인된 SHOW CREATE 레코드만 사용하고 SQL 본문은 다시 쓰지 않는다.
    query(f"SET SESSION sql_mode='STRICT_TRANS_TABLES,NO_ENGINE_SUBSTITUTION';SET NAMES {charset} COLLATE {collation};"
          f"ALTER ALGORITHM={algorithm} DEFINER=`{user}`@`{host}` SQL SECURITY DEFINER VIEW {name} AS {body}")


def query_db_admin(driver, option_file):
    # 기존 DBA 파일을 제한된 TLS 클라이언트에 읽기 전용으로 전달한다.
    path = protected(option_file, mode=0o600)
    content = path.read_bytes()
    require(re.fullmatch(rb"\[client\]\nuser=[A-Za-z0-9_]+\npassword=(?:[A-Za-z0-9._~!+-]+|\"[A-Za-z0-9._~!+-]+\")\n",
                         content), "DEFINER_ADMIN_PRIVILEGE_MISSING")
    seal = digest(content)
    def query(sql):
        require(digest(protected(path, mode=0o600).read_bytes()) == seal, "DBA_CONFIGURATION_DRIFT")
        db = driver.db
        # 각 연결 안에서 식별자를 확인한 뒤 첫 DDL을 허용한다.
        gate = (f"SELECT IF(@@server_uuid='{db['uuid']}' AND VERSION()='{db['mysql_version']}' "
                f"AND DATABASE()='{db['schema']}',1,JSON_EXTRACT(CONCAT('!',@@server_uuid),'$'));")
        raw = driver.container(driver.config["network"], driver.config["mysql_image"],
                               ["85", "/usr/bin/mysql", "--defaults-file=/run/dba.cnf", "--no-login-paths",
                                "--protocol=TCP", f"--host={db['host']}", f"--port={db['port']}",
                                "--ssl-mode=VERIFY_IDENTITY", "--ssl-ca=/run/db-ca.pem", "--binary-mode",
                                "--batch", "--skip-column-names", "--default-character-set=utf8mb4", db["schema"]],
                               mounts=((path, "/run/dba.cnf"), (driver.ca, "/run/db-ca.pem")),
                               entrypoint="/usr/bin/timeout", timeout=100, data=(gate + sql).encode())
        require(raw.startswith(b"1\n"), "DBA_IDENTITY_MISMATCH")
        return raw[2:]
    return query, seal


def admin_identity(query):
    values = query("SELECT CURRENT_USER(); SHOW SESSION STATUS LIKE 'Ssl_cipher'; SHOW GRANTS;").decode().splitlines()
    globals_ = set()
    for grant in values[2:]:
        row = re.fullmatch(r"GRANT ([A-Z_, ]+) ON \*\.\* TO `[^ `]+`@`[^ `]+`(?: (WITH GRANT OPTION))?", grant)
        if row:
            globals_.update(row[1].split(", "))
            if row[2]:
                globals_.add(row[2])
    required = {"CREATE USER", "CREATE VIEW", "DROP", "SELECT", "INSERT", "UPDATE"}
    require(len(values) >= 3 and values[1].startswith("Ssl_cipher\t") and values[1].split("\t")[1] and
            "WITH GRANT OPTION" in globals_ and ("ALL PRIVILEGES" in globals_ or
            required <= globals_ and {"SUPER", "SET_ANY_DEFINER"} & globals_),
            "DEFINER_ADMIN_PRIVILEGE_MISSING")
    return [values[0], digest("\n".join(sorted(values[2:])).encode())]


def authority_inventory(query, schema):
    # 뷰 호출자 객체·열 ACL, 기본 역할과 역할 간선을 고정한다.
    return [query(f"SELECT HEX(JSON_ARRAY(Host,Db,User,Table_name,Table_priv,Column_priv)) "
                  f"FROM mysql.tables_priv WHERE Db='{schema}' ORDER BY Host,Db,User,Table_name").decode(),
            query(f"SELECT HEX(JSON_ARRAY(Host,Db,User,Table_name,Column_name,Column_priv)) "
                  f"FROM mysql.columns_priv WHERE Db='{schema}' ORDER BY Host,Db,User,Table_name,Column_name").decode(),
            query(f"SELECT HEX(JSON_ARRAY(Host,Db,User,Select_priv,Insert_priv,Update_priv,Delete_priv,Grant_priv)) "
                  f"FROM mysql.db WHERE Db='{schema}' ORDER BY Host,Db,User").decode(),
            query("SELECT HEX(JSON_ARRAY(FROM_HOST,FROM_USER,TO_HOST,TO_USER,WITH_ADMIN_OPTION)) "
                  "FROM mysql.role_edges ORDER BY FROM_HOST,FROM_USER,TO_HOST,TO_USER").decode(),
            query("SELECT HEX(JSON_ARRAY(HOST,USER,DEFAULT_ROLE_HOST,DEFAULT_ROLE_USER)) "
                  "FROM mysql.default_roles ORDER BY HOST,USER,DEFAULT_ROLE_HOST,DEFAULT_ROLE_USER").decode()]


def caller_acl(query, schema, users):
    inventory = authority_inventory(query, schema)
    exclusions = ",".join(f"'{user}'" for user in sorted(users))
    identities = query(f"SELECT HEX(JSON_ARRAY(User,Host)) FROM mysql.user WHERE User NOT IN ({exclusions}) "
                       "ORDER BY User,Host")
    effective = {}
    for line in identities.splitlines():
        user, host = json.loads(bytes.fromhex(line.decode()))
        require(re.fullmatch(r"[A-Za-z0-9_.-]+", user) and re.fullmatch(r"[a-zA-Z0-9%_.:-]+", host),
                "VIEW_CALLER_ACL_UNSUPPORTED")
        effective[f"{user}@{host}"] = digest(query(f"SHOW GRANTS FOR '{user}'@'{host}'"))
    return {"direct": [[line for line in group.splitlines()
                        if json.loads(bytes.fromhex(line))[2] not in users] for group in inventory[:3]],
            "roles": inventory[3:], "effective": effective}


def dedicated_state(query, module, schema, user):
    if not query(f"SELECT Host FROM mysql.user WHERE User='{user}'"):
        return "absent"
    module.check_dedicated_definer(query, schema, user)
    return "target"


def targets(views, module):
    return {name: [view[0], module.VIEW_OWNERS[name], module.DEFINER_HOST, *view[3:]]
            for name, view in views.items()}


def change_view(query, name, source, target):
    actual = view_record(query, name)
    require(actual == source or actual == target, "VIEW_DEFINITION_DRIFT")
    if actual != target:
        alter_view(query, target)
        require(view_record(query, name) == target, "VIEW_DEFINITION_DRIFT")


def protected_plan(path, key, value=None):
    def sign(payload):
        raw = json.dumps(payload, sort_keys=True, separators=(",", ":")).encode()
        return hmac.digest(key, b"ops05d-plan-v1\0" + raw, "sha256").hex()
    if value is not None:
        signature = sign(value)
        write_record(path, {"plan": value, "signature": signature})
        return signature
    record = json.loads(protected(path, mode=0o600).read_bytes())
    require(hmac.compare_digest(sign(record["plan"]), record["signature"]), "TRANSITION_PLAN_TAMPERED")
    return record["plan"], record["signature"]


def verify_views(query, module):
    schema = module.risk_contract.schema(query)
    views = {name: view_record(query, name) for name in module.VIEW_OWNERS}
    require(schema["views"].keys() == views.keys(), "VIEW_DEFINITION_DRIFT")
    raw = query("SELECT HEX(JSON_ARRAY(VIEW_NAME,TABLE_SCHEMA,TABLE_NAME)) FROM information_schema.VIEW_TABLE_USAGE "
                "WHERE VIEW_SCHEMA=DATABASE() ORDER BY VIEW_NAME,TABLE_SCHEMA,TABLE_NAME")
    relations = [json.loads(bytes.fromhex(line.decode())) for line in raw.splitlines()]
    schema_name = query("SELECT DATABASE()").decode().strip()
    require(all(rel[1] == schema_name for rel in relations), "VIEW_AUTHORITY_DEPENDENCY_DRIFT")
    require({(view, obj) for view, _, obj in relations} ==
            {(view, obj) for view, objects in module.VIEW_DEPENDENCIES.items() for obj in objects},
            "VIEW_AUTHORITY_DEPENDENCY_DRIFT")
    return views, module.fingerprint(schema["tables"]), relations


def view_results(query, names, timestamp):
    return {name: digest(b"\n".join(sorted(query(f"SET timestamp={timestamp}; SELECT * FROM `{name}`").splitlines())))
            for name in names}


def normalize_views(query, module, schema, previous, target, step):
    for user in sorted(set(module.VIEW_OWNERS.values())):
        step("account", user, "before")
        if dedicated_state(query, module, schema, user) == "absent":
            query(f"CREATE USER {module.definer_account(user)} ACCOUNT LOCK")
            step("account-created", user, "after")
            for number, grant in enumerate(module.definer_grant_statements(schema, user), 1):
                item = f"{user}:{number}"
                step("grant", item, "before")
                query(grant)
                step("grant", item, "after")
        module.check_dedicated_definer(query, schema, user)
        step("account", user, "after")
    for name in module.VIEW_DEPENDENCIES:
        step("view", name, "before")
        change_view(query, name, previous[name], target[name])
        step("view", name, "after")


def independent_replay(driver, module, history, target, tables, relations, sha):
    database, query, password, _ = driver.isolated_mysql(driver.db["uuid"])
    sql = driver.work / "ops05d-v32"
    sql.mkdir()
    for _, _, name, _, _ in history:
        require(re.fullmatch(r"V[1-9][0-9]*__[A-Za-z0-9_]+\.sql", name), "Unexpected Flyway filename")
        (sql / name).write_bytes(git_read("show", f"{sha}:backend/src/main/resources/db/migration/{name}", binary=True))
    url = f"jdbc:mysql://127.0.0.1:3306/{driver.db['schema']}?sslMode=DISABLED&allowPublicKeyRetrieval=true"
    for phase in ("migrate", "validate"):
        driver.flyway(f"container:{database}", sql, phase, url=url, credentials={"user": "root", "password": password})
    # Flyway 이력 밖에서 설치하는 세션·OAuth·예산 테이블도 독립 기준에 포함한다.
    shared = git_read("show", f"{sha}:deploy/blue-green/shared-schema.sql", binary=True)
    require(digest(shared) == SHARED_SCHEMA_SHA256, "BASELINE_SHARED_SCHEMA_UNAPPROVED")
    query(shared.decode())
    original, replay_tables, replay_relations = verify_views(query, module)
    require(driver.history(query) == history, "BASELINE_INDEPENDENT_FLYWAY_MISMATCH")
    require(replay_tables == tables, "BASELINE_INDEPENDENT_TABLES_MISMATCH")
    require(replay_relations == relations and targets(original, module) == target,
            "BASELINE_INDEPENDENT_VIEWS_MISMATCH")
    normalize_views(query, module, driver.db["schema"], original, target, lambda *_: None)
    require(verify_views(query, module) == (target, tables, relations), "BASELINE_INDEPENDENT_REPLAY_MISMATCH")
    driver.remove_container(database)
    return module.fingerprint([history, target, tables, relations])


def prepare_transition(work, module, driver, history, args, query, admin_seal):
    schema = driver.db["schema"]
    users = set(module.VIEW_OWNERS.values())
    require(not users & ({a["user"] for a in driver.accounts.values()} | set(driver.config["extra_writers"])),
            "VIEW_AUTHORITY_FENCED_DEFINER")
    require(query("SELECT @@GLOBAL.mandatory_roles").strip() == b"", "VIEW_AUTHORITY_ROLE_PRESENT")
    admin = admin_identity(query)
    previous, tables, relations = verify_views(query, module)
    expected = targets(previous, module)
    account_states = {user: dedicated_state(query, module, schema, user) for user in sorted(users)}
    acl = caller_acl(query, schema, users)
    independent = independent_replay(driver, module, history, expected, tables, relations, args.sha)
    dump, backup, _ = driver.backup("ops05d-prepare")
    database, restored, _, _ = driver.restore_mysql(dump, backup)
    require(driver.history(restored) == history and verify_views(restored, module) == (previous, tables, relations),
            "TRANSITION_BACKUP_MISMATCH")
    now = int(time.time())
    old_rows = view_results(restored, previous, now)
    normalize_views(restored, module, schema, previous, expected, lambda *_: None)
    require(verify_views(restored, module) == (expected, tables, relations) and
            view_results(restored, expected, now) == old_rows, "VIEW_RESULT_DRIFT")
    driver.invariant(restored)
    driver.remove_container(database)
    require(verify_views(query, module) == (previous, tables, relations) and caller_acl(query, schema, users) == acl,
            "VIEW_DEFINITION_DRIFT")
    plan = {"sha": args.sha, "database": driver.db["uuid"], "history": history, "admin": admin,
            "settings": driver.preconditions(), "previous": previous, "target": expected, "acl": acl,
            "admin_seal": admin_seal, "accounts": account_states, "tables": tables, "relations": relations,
            "backup": backup, "independent": independent, "expires": int(time.time()) + TRANSITION_TTL}
    approval = protected_plan(work / "view-plan.json", driver.approval_key.read_bytes(), plan)
    return {"transition_sha256": approval, "expires": plan["expires"], "independent": independent,
            "backup_sha256": backup["sha256"], "version": 32}


def writer_fence(driver, accounts, locked):
    current = driver.fenced_accounts()
    require([row[:2] for row in current] == [row[:2] for row in accounts], "WRITER_INVENTORY_DRIFT")
    for (user, host, original), (_, _, observed) in zip(accounts, current):
        desired = "Y" if locked else original
        if observed != desired:
            action = "LOCK" if desired == "Y" else "UNLOCK"
            driver.mysql("fence", f"ALTER USER '{user}'@'{host}' ACCOUNT {action}")
    require(driver.fenced_accounts() == [[user, host, "Y" if locked else initial]
                                        for user, host, initial in accounts], "WRITER_STATE_DRIFT")


def restore_service(dep, driver, active, state):
    writer_fence(driver, state["writers"], False)
    dep.compose(active, "start", timeout=90)
    for container in state["containers"]:
        driver.docker("start", container)
        require(driver.docker("inspect", "--format", "{{.State.Running}}", container).strip() == b"true",
                "WRITER_RESTART_FAILED")
    dep.refresh_slot(active)
    maintenance = dep.proxy / "maintenance.flag"
    if maintenance.exists():
        dep.maintenance(False)
    try:
        dep.wait(lambda: dep.verify_https(active, True), "Restored loopback verification")
        dep.wait(lambda: dep.verify_https(active, False), "Restored public verification")
    except BaseException as primary:
        try:
            dep.maintenance(True)
        except BaseException as failure:
            raise RecoveryFailure(primary, "maintenance", failure) from primary
        raise


def ensure_fenced(dep, driver, state, plan):
    active = state["active"]
    gate_error = None
    try:
        dep.maintenance(True)
    except Exception as error:
        gate_error = error
    # 정지 슬롯의 DNS나 HTTPS 판정 실패가 DB writer 재차단을 막지 않는다.
    dep.compose(active, "stop", timeout=90)
    for container in state["containers"]:
        driver.docker("stop", container)
    writer_fence(driver, state["writers"], True)
    driver.drained({"baseline": {"history": plan["history"]}})
    if gate_error is not None:
        raise gate_error


def apply_transition(work, transaction, release, module, m, retention, driver, config, args, query, admin_seal):
    path = work / "view-transition.json"
    plan, plan_id = protected_plan(work / "view-plan.json", driver.approval_key.read_bytes())
    require(plan_id == args.approved_transition and plan["sha"] == args.sha and
            plan["database"] == driver.db["uuid"] and plan["admin_seal"] == admin_seal and
            plan["admin"] == admin_identity(query), "TRANSITION_APPROVAL_MISMATCH")
    dep = release.Deployment(DEPLOYMENT)
    active = dep.state["active"]
    schema = driver.db["schema"]
    users = set(module.VIEW_OWNERS.values())
    resume = path.exists()
    require(resume or args.action == "apply", "TRANSITION_JOURNAL_MISSING")
    if resume:
        state = json.loads(protected(path, mode=0o600).read_bytes())
        require(state["plan"] == plan_id and state["active"] == active and
                dep.state.get("schema_change", {}).get("plan", plan_id) == plan_id, "TRANSITION_JOURNAL_MISMATCH")
    else:
        require(time.time() < plan["expires"] and approved_release(release, m, retention, driver, args.sha) ==
                plan["history"], "TRANSITION_APPROVAL_EXPIRED_OR_STALE")
        require(plan["settings"] == driver.preconditions(), "TRANSITION_CONFIGURATION_DRIFT")
        require(verify_views(query, module) == (plan["previous"], plan["tables"], plan["relations"]) and
                caller_acl(query, schema, users) == plan["acl"] and
                {user: dedicated_state(query, module, schema, user) for user in sorted(users)} == plan["accounts"],
                "VIEW_DEFINITION_DRIFT")
        containers = []
        for name in driver.config["writers"]:
            known, = json.loads(driver.docker("container", "inspect", name))
            if known["State"]["Running"]:
                require(not known["Config"]["Labels"].get("com.docker.compose.project", "").startswith(
                    dep.config["project_prefix"] + "-"), "WRITER_CONTAINER_OVERLAP")
                containers.append(known["Id"])
        state = {"plan": plan_id, "active": active, "containers": containers, "writers": driver.fenced_accounts(),
                 "phase": "pre-ddl", "events": []}
        write_record(path, state)
    require(plan["settings"] == driver.preconditions(), "TRANSITION_CONFIGURATION_DRIFT")
    require(caller_acl(query, schema, users) == plan["acl"] and
            query("SELECT @@GLOBAL.mandatory_roles").strip() == b"", "VIEW_AUTHORITY_UNEXPECTED_GRANT")
    dep.state["schema_change"] = {"phase": "ops05d", "plan": plan_id, "target": active}
    dep.save()

    def record(phase):
        state["phase"] = phase
        write_record(path, state)

    def step(kind, name, phase):
        if kind in ("view", "reverse-view"):
            fingerprint = module.fingerprint(view_record(query, name))
        elif kind in ("account", "account-created", "grant"):
            user = name.split(":", 1)[0]
            rows = query(f"SELECT Host,account_locked FROM mysql.user WHERE User='{user}' ORDER BY Host")
            grants = query(f"SHOW GRANTS FOR {module.definer_account(user)}") if rows else b""
            fingerprint = digest(rows + grants)
        else:
            raise InstallError("TRANSITION_JOURNAL_MISMATCH")
        state["events"].append([kind, name, phase, fingerprint])
        write_record(path, state)

    ddl_started = state["phase"] != "pre-ddl"
    backward = args.action == "recover" and current_pins() == LEGACY
    finish_installed = args.action == "recover" and not backward
    try:
        ensure_fenced(dep, driver, state, plan)
        if args.action == "apply":
            require(time.time() < plan["expires"] and approved_release(
                release, m, retention, driver, args.sha, transitioning=True) == plan["history"],
                "TRANSITION_APPROVAL_EXPIRED_OR_STALE")
        previous, target = plan["previous"], plan["target"]
        observed, tables, relations = verify_views(query, module)
        require(tables == plan["tables"] and relations == plan["relations"] and
                all(view in (target[name], previous[name]) for name, view in observed.items()),
                "VIEW_DEFINITION_DRIFT")
        if backward:
            for name in reversed(list(module.VIEW_DEPENDENCIES)):
                step("reverse-view", name, "before")
                change_view(query, name, target[name], previous[name])
                step("reverse-view", name, "after")
            require(verify_views(query, module) == (previous, tables, relations), "VIEW_DEFINITION_DRIFT")
            require(caller_acl(query, schema, users) == plan["acl"], "VIEW_CALLER_ACL_DRIFT")
        elif finish_installed:
            require(verify_views(query, module) == (target, tables, relations), "VIEW_DEFINITION_DRIFT")
            require(approved_release(release, m, retention, driver, args.sha, transitioning=True) ==
                    plan["history"], "TRANSITION_APPROVAL_EXPIRED_OR_STALE")
            evidence = observation(driver.anchor_proof(plan["history"]), plan["history"], m)
            review = json.loads(protected(work / "review.json", mode=0o600).read_bytes())
            require(evidence == review["evidence"] and evidence["tables"] == tables,
                    "BASELINE_INDEPENDENT_REPLAY_MISMATCH")
            report = comparison_report(evidence, plan)
            write_record(work / "view-independent-comparison.json", report)
            record("installed")
        else:
            if not ddl_started:
                first = driver.storage / (plan["backup"]["name"] + ".sql")
                require(digest_file(protected(first, mode=0o600)) == plan["backup"]["sha256"],
                        "TRANSITION_BACKUP_MISMATCH")
                final, metadata, _ = driver.backup("ops05d-final")
                require(digest_file(protected(final, mode=0o600)) == metadata["sha256"],
                        "TRANSITION_BACKUP_MISMATCH")
                state["final_backup"] = metadata
                require(time.time() < plan["expires"] and verify_views(query, module) ==
                        (previous, tables, relations) and caller_acl(query, schema, users) == plan["acl"],
                        "VIEW_DEFINITION_DRIFT")
                require({user: dedicated_state(query, module, schema, user)
                         for user in sorted(users)} == plan["accounts"], "VIEW_AUTHORITY_UNEXPECTED_GRANT")
                record("ddl")
                ddl_started = True
            require("final_backup" in state, "TRANSITION_JOURNAL_MISMATCH")
            final = driver.storage / (state["final_backup"]["name"] + ".sql")
            require(digest_file(protected(final, mode=0o600)) == state["final_backup"]["sha256"],
                    "TRANSITION_BACKUP_MISMATCH")
            normalize_views(query, module, schema, previous, target, step)
            require(verify_views(query, module) == (target, tables, relations), "VIEW_DEFINITION_DRIFT")
            require(caller_acl(query, schema, users) == plan["acl"], "VIEW_CALLER_ACL_DRIFT")
            driver.invariant(lambda sql: driver.mysql("backup", sql))
            record("views-complete")
            loaded = {name: sys.modules.pop(name) for name in MODULES}
            try:
                evidence = install(work, transaction, config, args.sha, transitioning=True)
            finally:
                sys.modules.update(loaded)
            require(evidence["tables"] == tables, "BASELINE_INDEPENDENT_REPLAY_MISMATCH")
            report = comparison_report(evidence, plan)
            write_record(work / "view-independent-comparison.json", report)
            record("installed")
        restore_service(dep, driver, active, state)
        dep.state.pop("schema_change")
        dep.save()
        path.unlink()
        fsync_directory(path.parent)
        return {"status": "REVERSED", "locked_accounts_retained": True} if backward else report
    except BaseException as primary:
        operation = "refence" if ddl_started else "restore-service"
        try:
            if not ddl_started:
                restore_service(dep, driver, active, state)
                dep.state.pop("schema_change")
                dep.save()
                path.unlink()
                fsync_directory(path.parent)
            else:
                # 적용 이후 서비스 복원 중 실패한 경우에도 쓰기 유입을 다시 차단한다.
                ensure_fenced(dep, driver, state, plan)
        except BaseException as failure:
            raise RecoveryFailure(primary, operation, failure) from primary
        raise


def comparison_report(evidence, plan):
    return {"baseline_sha256": evidence["baseline_sha256"], "independent": plan["independent"],
            "flyway_match": True, "tables_match": True, "views_match": True,
            "dependencies_match": True, "caller_acl_preserved": True, "version": 32}


def digest_file(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def current_pins():
    installed = digest_file(protected(INSTALL / "migration_driver.py", mode=0o644))
    return UPGRADE if installed == UPGRADE["migration_driver.py"] else LEGACY


def transition(work, transaction, config, args):
    # 준비와 실행의 공통 보안 검사는 승인된 새 드라이버에서만 가져온다.
    if transaction.journal.exists():
        transaction.recover()
    installed = current_pins()
    if not (work / "view-transition.json").exists():
        with api(INSTALL, sources(INSTALL, installed)) as (release, m, module, _, retention):
            with driver_session(module, config) as driver:
                approved_release(release, m, retention, driver, args.sha)
    sources(INSTALL, installed)
    stage = stage_release(work, args.sha) if installed == LEGACY else INSTALL
    try:
        with api(stage, sources(stage, UPGRADE)) as (release, m, module, _, retention):
            with driver_session(module, config) as driver:
                query, seal = query_db_admin(driver, args.dba_defaults)
                if args.action == "prepare":
                    history = approved_release(release, m, retention, driver, args.sha)
                    return prepare_transition(work, module, driver, history, args, query, seal)
                return apply_transition(work, transaction, release, module, m, retention, driver, config, args, query, seal)
    finally:
        if stage != INSTALL:
            shutil.rmtree(stage)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=("prepare", "apply", "install", "enroll", "recover"))
    p.add_argument("--sha")
    p.add_argument("--approved-baseline")
    p.add_argument("--approved-transition")
    p.add_argument("--dba-defaults", type=Path)
    args = p.parse_args()
    require(os.geteuid() == 0, "Local root required")
    changing = args.action in ("prepare", "apply") or args.action == "recover" and args.dba_defaults
    require(args.action == "recover" and not changing or bool(args.sha and SHA.fullmatch(args.sha)),
            "Expected verified main SHA")
    require(not changing or args.dba_defaults is not None, "DEFINER_ADMIN_PRIVILEGE_MISSING")
    require(not changing or args.action == "prepare" or
            bool(args.approved_transition and HASH.fullmatch(args.approved_transition)), "TRANSITION_APPROVAL_MISMATCH")
    require(args.action != "enroll" or bool(args.approved_baseline and HASH.fullmatch(args.approved_baseline)),
            "Expected independently approved baseline SHA-256")
    os.umask(0o077)
    def interrupted(*_):
        raise InterruptedError()
    for sig in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
        signal.signal(sig, interrupted)
    protected(INSTALL, directory=True)
    protected(DEPLOYMENT, directory=True)
    config = json.loads(protected(CONFIG, mode=0o600).read_bytes())
    require(Path(config["deployment"]) == DEPLOYMENT, "Unexpected deployment root")
    storage = protected(Path(config["storage"]), directory=True, mode=0o700)
    work = INSTALL.parent / ".sakezuki-ops05c"
    with lock(DEPLOYMENT / "lock"), lock(storage / "driver.lock"):
        work.mkdir(mode=0o700, exist_ok=True)
        protected(work, directory=True, mode=0o700)
        transaction = InstallTransaction(INSTALL, work)
        interrupted_transition = (work / "view-transition.json").exists()
        if changing:
            if not interrupted_transition:
                require_idle(storage)
            else:
                require(args.action in ("apply", "recover"), "TRANSITION_PARTIAL_DDL")
            result = transition(work, transaction, config, args)
            print(json.dumps(result, sort_keys=True))
            return
        require(not interrupted_transition, "TRANSITION_PARTIAL_DDL")
        require_idle(storage)
        if os.path.lexists(transaction.journal):
            transaction.recover()
            print("Interrupted installation recovered. Recheck the active release before retrying.")
            return
        if args.action == "recover":
            print("No interrupted installation.")
            return
        if args.action == "install":
            print(json.dumps(install(work, transaction, config, args.sha), sort_keys=True))
            print("Independent baseline review required before enroll.")
        else:
            if (work / "view-plan.json").exists():
                report = json.loads(protected(work / "view-independent-comparison.json", mode=0o600).read_bytes())
                require(report["baseline_sha256"] == args.approved_baseline,
                        "BASELINE_INDEPENDENT_REVIEW_REQUIRED")
            print(json.dumps(enroll_review(work, config, args.sha, args.approved_baseline), sort_keys=True))
            print("V32 baseline signature and Flyway binding verified.")


PUBLIC_ERROR_CODES = frozenset("""
    BASELINE_INDEPENDENT_FLYWAY_MISMATCH BASELINE_INDEPENDENT_REPLAY_MISMATCH
    BASELINE_INDEPENDENT_REVIEW_REQUIRED BASELINE_INDEPENDENT_TABLES_MISMATCH
    BASELINE_INDEPENDENT_VIEWS_MISMATCH BASELINE_SHARED_SCHEMA_UNAPPROVED
    DBA_CONFIGURATION_DRIFT DBA_IDENTITY_MISMATCH DEFINER_ADMIN_PRIVILEGE_MISSING NGINX_DRAIN_UNAVAILABLE
    TRANSITION_APPROVAL_EXPIRED_OR_STALE TRANSITION_APPROVAL_MISMATCH TRANSITION_BACKUP_MISMATCH
    TRANSITION_CONFIGURATION_DRIFT TRANSITION_JOURNAL_MISMATCH TRANSITION_JOURNAL_MISSING
    TRANSITION_PARTIAL_DDL TRANSITION_PLAN_TAMPERED VIEW_AUTHORITY_ACCOUNT_INVALID
    VIEW_AUTHORITY_DEPENDENCY_DRIFT VIEW_AUTHORITY_FENCED_DEFINER VIEW_AUTHORITY_OWNER_DRIFT
    VIEW_AUTHORITY_ROLE_PRESENT VIEW_AUTHORITY_UNEXPECTED_GRANT VIEW_CALLER_ACL_DRIFT
    VIEW_CALLER_ACL_UNSUPPORTED VIEW_DEFINITION_DRIFT VIEW_RESULT_DRIFT WRITER_CONTAINER_OVERLAP
    WRITER_INVENTORY_DRIFT WRITER_RESTART_FAILED WRITER_STATE_DRIFT
""".split())


def error_details(error):
    if isinstance(error, RecoveryFailure):
        code, failures = error_details(error.primary)
        recovery_code, nested = error_details(error.failure)
        return code, [*failures, {"operation": error.operation, "code": recovery_code}, *nested]
    code = str(error).partition(":")[0]
    if code in ("Restored loopback verification", "Restored public verification"):
        return "SERVICE_HTTPS_RESTORE_FAILED", []
    return (code if code in PUBLIC_ERROR_CODES else "TRANSITION_CHECK_FAILED"), []


def https_diagnostic(error):
    primary = error
    while isinstance(primary, RecoveryFailure):
        primary = primary.primary
    match = re.search(r"HTTPS_CHECK_FAILED scope=(loopback|public) path="
                      r"(/__sakezuki_release|/api/health/ready|/api/sake/list\?page=1|/)$", str(primary))
    return {"failed_https_scope": match[1], "failed_https_path": match[2]} if match else {}


def failure_report(error, phase, work):
    code, failures = error_details(error)
    state = None
    transition_journal = work / "view-transition.json"
    try:
        state = json.loads(protected(transition_journal, mode=0o600).read_bytes())
    except (OSError, ValueError):
        pass
    recoverable = os.path.lexists(transition_journal) or os.path.lexists(work / "transaction.json") or bool(failures)
    installed = "unknown"
    try:
        installed = current_pins() == UPGRADE
    except (OSError, ValueError):
        pass
    ddl_possible = state.get("phase") != "pre-ddl" if isinstance(state, dict) and "phase" in state else None
    return {"phase": phase, "code": code, **https_diagnostic(error), "database_ddl_possible": ddl_possible,
            "runner_upgraded": installed, "recovery_required": recoverable,
            "recovery_failed": bool(failures), "recovery_errors": failures,
            "fencing_verified": None,
            "retry": "approved-recovery" if recoverable else "recheck-preconditions"}


if __name__ == "__main__":
    try:
        main()
    except (Exception, KeyboardInterrupt) as error:
        # 승인 입력과 보호된 증거의 내용은 오류 출력에 포함하지 않는다.
        phase = sys.argv[1] if len(sys.argv) > 1 and sys.argv[1] in (
            "prepare", "apply", "install", "enroll", "recover") else "input"
        work = INSTALL.parent / ".sakezuki-ops05c"
        print(json.dumps(failure_report(error, phase, work)), file=sys.stderr)
        sys.exit(1)
