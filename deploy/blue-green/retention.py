"""Root-only daily backup and retention for the existing release host."""
import fcntl
import os
from pathlib import Path
import re
import signal
import stat
import sys
import tempfile
import time
from contextlib import contextmanager

from migration_driver import (CONFIG, Driver, exact, fingerprint, private, protected,
                              read_json, require, sha_file, stop_on_signal)

DAY = 86400
DAILY = re.compile(r"daily-[0-9a-f]{24}")
SCHEMA = re.compile(r"(?:rehearsal|final)-[0-9a-f]{24}")
FINAL = re.compile(r"[0-9a-f]{64}-final\.json")


def regular(path):
    info = path.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_uid == os.geteuid()
            and stat.S_IMODE(info.st_mode) == 0o600, "Unsafe backup file")
    return path


def bundle(directory, name, database, now):
    is_daily = DAILY.fullmatch(name)
    require(is_daily or SCHEMA.fullmatch(name), "Unknown backup")
    sql = regular(directory / (name + ".sql"))
    record = regular(directory / (name + ".json"))
    if is_daily:
        require(set(directory.iterdir()) == {sql, record}, "Unexpected daily files")
    meta = read_json(record)
    exact(meta, "name database sha256 bytes snapshot captured")
    require(meta["name"] == name and meta["database"] == database
            and type(meta["captured"]) is int and 0 < meta["captured"] <= now
            and type(meta["bytes"]) is int and meta["bytes"] == sql.stat().st_size > 0
            and (isinstance(meta["snapshot"], dict) if name.startswith("final-") else meta["snapshot"] is None)
            and meta["sha256"] == sha_file(sql), "Invalid backup pair")
    return meta, [sql, record]


def elapsed(meta, files, now):
    # 최근 복원한 파일은 과거 캡처 시각만으로 조기 파기하지 않는다.
    return now - max(meta["captured"], *(int(path.stat().st_mtime) for path in files))


def daily_bundle(driver, name, now):
    require(DAILY.fullmatch(name), "Expected a daily backup bundle")
    return bundle(private(driver.verify(driver.storage / name, directory=True)), name, driver.db["uuid"], now)


def select_daily(driver, baseline_epoch, now):
    candidates = []
    for entry in driver.storage.glob("daily-*"):
        if DAILY.fullmatch(entry.name):
            directory = private(driver.verify(entry, directory=True))
            captured = read_json(regular(directory / f"{entry.name}.json"))["captured"]
            require(type(captured) is int and 0 < captured <= now, "Invalid daily backup timestamp")
            if captured >= max(baseline_epoch, now - DAY):
                candidates.append((captured, entry.name))
    if not candidates:
        return None
    meta, (dump, _) = daily_bundle(driver, max(candidates)[1], now)
    return dump, meta, fingerprint(meta)


def create_daily(driver):
    # 명령 옵션 파일은 공개할 백업 묶음과 분리한다.
    with tempfile.TemporaryDirectory(dir=driver.storage, prefix=".work-") as work, \
            tempfile.TemporaryDirectory(dir=driver.storage, prefix=".pending-") as stage:
        driver.work = Path(work)
        directory = Path(stage)
        dump, meta, digest = driver.backup("daily", directory=directory)
        checked, _ = bundle(directory, dump.stem, driver.db["uuid"], int(time.time()))
        require(fingerprint(checked) == digest, "Backup manifest changed")
        target = driver.storage / dump.stem
        require(not os.path.lexists(target), "Duplicate backup")
        directory.rename(target)
        fd = os.open(driver.storage, os.O_DIRECTORY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)
        return target / dump.name, meta


def expired(storage, database, now):
    # 삭제 전에 모든 관리 대상과 연결된 영수증을 먼저 검증한다.
    fresh = False
    candidates = []
    finals = {}
    for entry in storage.iterdir():
        if FINAL.fullmatch(entry.name):
            receipt = read_json(regular(entry))
            exact(receipt, "name digest reconciliation")
            name = receipt["name"]
            require(SCHEMA.fullmatch(name) and name.startswith("final-") and name not in finals,
                    "Invalid final reference")
            finals[name] = (receipt, entry)
    for entry in storage.iterdir():
        if DAILY.fullmatch(entry.name):
            meta, files = bundle(private(entry), entry.name, database, now)
            age = now - meta["captured"]
            fresh |= age < DAY
            if elapsed(meta, files, now) >= 14 * DAY:
                digest = fingerprint(meta)
                path = storage / (digest + "-rehearsal.json")
                if os.path.lexists(path):
                    receipt = read_json(regular(path))
                    require(receipt["backup"] == entry.name and receipt["evidence"]["backup"] == digest,
                            "Daily rehearsal receipt mismatch")
                    files.append(path)
                candidates.append((entry.name, files, entry))
        elif entry.suffix == ".json" and SCHEMA.fullmatch(entry.stem):
            meta, files = bundle(storage, entry.stem, database, now)
            digest = fingerprint(meta)
            if entry.stem in finals:
                receipt, path = finals.pop(entry.stem)
                require(receipt["digest"] == digest and receipt["reconciliation"] == fingerprint(meta["snapshot"]),
                        "Final receipt mismatch")
                files.append(path)
            elif entry.stem.startswith("rehearsal-"):
                path = storage / (digest + "-rehearsal.json")
                if os.path.lexists(path):
                    receipt = read_json(regular(path))
                    require(receipt["backup"] == entry.stem and receipt["evidence"]["backup"] == digest,
                            "Rehearsal receipt mismatch")
                    files.append(path)
            if elapsed(meta, files, now) >= 30 * DAY:
                candidates.append((entry.stem, files, None))
    require(not finals and fresh, "Missing current backup or final manifest")
    return candidates


@contextmanager
def exclusive(path):
    with os.fdopen(os.open(path, os.O_CREAT | os.O_WRONLY | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600), "wb") as lock:
        info = os.fstat(lock.fileno())
        require(stat.S_ISREG(info.st_mode) and info.st_uid == os.geteuid() and info.st_nlink == 1
                and not info.st_mode & 0o022, "Invalid lock")
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def available(driver):
    state = read_json(driver.verify(driver.root / "state.json"))
    require(state.get("active") and not any(state.get(k) for k in ("schema_change", "pending", "retiring"))
            and not os.path.lexists(driver.root / "proxy/maintenance.flag")
            and not os.path.lexists(driver.storage / "recovery.hold"), "Transition or recovery in progress")
    plan = driver.root / "migration/plan.json"
    if os.path.lexists(plan):
        require(read_json(driver.verify(plan))["expires"] <= time.time(), "Outstanding migration approval")


def execute(driver, mode):
    require(mode in ("backup", "dry-run", "run"), "Invalid operation")
    # 배포와 같은 순서로 잠근다. 승인 대기와 수동 복구는 잠금 밖에서도 보호한다.
    with exclusive(driver.root / "lock"), exclusive(driver.storage / "driver.lock"):
        available(driver)
        require(not driver.docker("ps", "-aq", "--filter", f"label={driver.label}").strip(),
                "Unfinished driver container")
        if mode != "dry-run":
            create_daily(driver)
            print("Daily backup verified")
        if mode != "backup":
            targets = expired(driver.storage, driver.db["uuid"], int(time.time()))
            available(driver)
            for name, files, folder in targets:
                if mode == "run":
                    for path in files:
                        regular(path).unlink()
                    if folder:
                        folder.rmdir()
                print("Expired" if mode == "run" else "Would expire", name)
            print("Retention checked", len(targets))


if __name__ == "__main__":
    os.umask(0o077)
    for sig in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
        signal.signal(sig, stop_on_signal)
    try:
        require(os.geteuid() == 0 and len(sys.argv) == 2, "Root and one operation required")
        current = Driver(read_json(protected(CONFIG)))
        require(current.storage == Path("/var/lib/sakezuki-schema-backup")
                and current.root == Path("/var/lib/sakezuki-release"), "Unexpected host paths")
        execute(current, sys.argv[1])
    except Exception as error:
        print(f"SakeZuki backup/retention failed ({type(error).__name__})", file=sys.stderr)
        sys.exit(1)
