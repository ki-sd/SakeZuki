"""One-time OPS-NEXT-05C installation and independently approved V32 enrollment."""
import argparse
import base64
import contextlib
import ctypes
import fcntl
import hashlib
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
    "migration.py": "c5101c431563a93213b55451096087409b721c35717ea1b9e8ab80b72d82d8f9",
    "migration_driver.py": "6353f31ea1d7d681b1bc10615481cc718d69a4a252c8a51d59c2d2ee46bc870b",
    "migration_contract.py": "ff5e45553507796b58f82a434420b03553c5c2aee912f7aff9afd4402e854679",
    "retention.py": "2ede69135863fd1df2ddefafa63c6b3ca5f8bbaa5fb16ac3322567c099c5fad1",
}
UPGRADE = {
    "migration.py": "59b86719ad54b1909a4d2dc7384d3568e241193736a589daa45081610964a066",
    "migration_driver.py": "29e99d154c2795388789e3098cd7cd9580544d39c5b49ed523dc3242e4e12020",
    "migration_contract.py": "b5bde9e6e459860cabfa391ec36187811a561a1d0d9ccf77ded2e06f890c6a75",
    "retention.py": "67a48de720016eaff199accedc71c442ad7cd80e2fdb6c9cc8f1b50365e3380c",
}
SHARED = {
    "release.py": "818a4afe759e3ec8364736dcb56d471cf68e613a06ec291f92866f0e3117c5bf",
    "github_gate.py": "3ebdbbec4a166bc91dad2272d9b3e0e6d0d800842afdb69c3bd5fe1ea1bdd547",
    "reconciliation-schema.json": "78a201a0e730c1d52e6a435a25a1a15e3d94127022afb50844daa32cc44bef71",
}
MODULES = ("release", "github_gate", "migration_contract", "migration", "migration_driver", "retention")
GIT = Path("/etc/sakezuki/migration/git")
SHA = re.compile(r"[0-9a-f]{40}")
HASH = re.compile(r"[0-9a-f]{64}")


class InstallError(ValueError):
    pass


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
        mode = 0o644 if name in expected else None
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


def approved_release(release, migration, retention, driver, sha):
    retention.available(driver)
    protected(DEPLOYMENT / "config.json")
    protected(DEPLOYMENT / "state.json", mode=0o600)
    dep = release.Deployment(DEPLOYMENT)
    active = dep.state["active"]
    require(active["sha"] == sha, "Active release is not the requested main revision")
    require(dep.config.get("managed_schema_cutover") is True and
            dep.config.get("approved_schema_cutover") is True, "Existing managed cutover is not enabled")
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
    # 인접한 임시 루트에서 원본 파일 전체의 메타데이터를 보존하고 네 파일만 바꾼다.
    for path in INSTALL.rglob("*"):
        protected(path, directory=path.is_dir())
        require(path.stat().st_dev == INSTALL.stat().st_dev, "Unexpected mount under installed runner")
    shutil.copytree(INSTALL, stage, dirs_exist_ok=True)
    for name, expected in UPGRADE.items():
        raw = git_read("show", f"{sha}:deploy/blue-green/{name}", binary=True)
        require(digest(raw) == expected, "Published driver differs from approved PR #97 bytes")
        with (stage / name).open("wb") as fd:
            fd.write(raw)
            fd.flush()
            os.fsync(fd.fileno())
        (stage / name).chmod(0o644)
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


def collect_review(directory, expected, config, sha):
    with api(directory, sources(directory, UPGRADE)) as (release, m, d, contract, retention):
        with driver_session(d, config) as driver:
            require(approved_release(release, m, retention, driver, sha) == expected,
                    "Flyway baseline changed while preparing installation")
            independent = v32_evidence(driver, contract, expected)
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


def install(work, transaction, config, sha):
    existing = digest(protected(INSTALL / "migration_driver.py", mode=0o644).read_bytes())
    current = UPGRADE if existing == UPGRADE["migration_driver.py"] else LEGACY
    with api(INSTALL, sources(INSTALL, current)) as (release, m, d, _, retention):
        with driver_session(d, config) as driver:
            history = approved_release(release, m, retention, driver, sha)
    if current == UPGRADE:
        review, independent = collect_review(INSTALL, history, config, sha)
        write_review(work, review, independent)
        return review["evidence"]
    stage = stage_release(work, sha)
    try:
        before, _ = collect_review(stage, history, config, sha)
        try:
            transaction.begin(stage)
            review, independent = collect_review(INSTALL, history, config, sha)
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


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=("install", "enroll", "recover"))
    p.add_argument("--sha")
    p.add_argument("--approved-baseline")
    args = p.parse_args()
    require(os.geteuid() == 0, "Local root required")
    require(args.action == "recover" or bool(args.sha and SHA.fullmatch(args.sha)), "Expected verified main SHA")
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
        require_idle(storage)
        work.mkdir(mode=0o700, exist_ok=True)
        protected(work, directory=True, mode=0o700)
        transaction = InstallTransaction(INSTALL, work)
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
            print(json.dumps(enroll_review(work, config, args.sha, args.approved_baseline), sort_keys=True))
            print("V32 baseline signature and Flyway binding verified.")


if __name__ == "__main__":
    try:
        main()
    except InstallError as error:
        print(f"OPS-05C installation blocked ({error})", file=sys.stderr)
        sys.exit(1)
    except Exception as error:
        # DB·Git 하위 명령의 진단이나 운영 데이터는 출력하지 않는다.
        print(f"OPS-05C installation blocked ({type(error).__name__})", file=sys.stderr)
        sys.exit(1)
