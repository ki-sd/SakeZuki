"""Extend the OPS isolated V32 fixture with the real V33 collector rehearsal."""
import contextlib
import io
import json
import os
from pathlib import Path
import re
import signal
import time
from unittest.mock import patch

import collect
import migration
import migration_contract as contract
import migration_driver as db
import retention


def run_cli(callback, daily, output):
    # CLI가 등록한 신호 처리기를 기존 OPS 하네스에 남기지 않는다.
    handlers = {sig: signal.getsignal(sig) for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP)}
    try:
        with patch.object(collect, "collect", side_effect=callback), \
                patch.object(collect.sys, "argv", ["collect.py", str(daily), daily.name, "--reviewed-a1-2"]), \
                contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            collect.main()
    finally:
        for sig, handler in handlers.items():
            signal.signal(sig, handler)


def migrate_isolated_fixture(driver, root_query, daily, active, target):
    scratch = driver.storage
    meta, (dump, record) = retention.bundle(daily, daily.name, driver.db["uuid"], int(time.time()))
    paths = (dump, record, driver.root / "state.json", driver.credentials)
    files_before = {path: db.sha_file(path) for path in paths}
    history_before = driver.history(root_query)
    schema_before = contract.schema(root_query)
    assert len(history_before) == 32 and "RECOMMEND_OBSERVATION" not in schema_before["tables"]
    assert root_query("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=99002") == b"7\n"

    image_proof = {}
    for role in ("mysql_image", "flyway_image"):
        image, = json.loads(driver.docker("image", "inspect", driver.config[role]))
        image_proof[role] = {"id": image["Id"], "digests": image["RepoDigests"]}
    print("V33 isolated images:", json.dumps(image_proof, sort_keys=True), flush=True)

    # 합성 Docker 자원은 설치된 드라이버의 생성·정리 코드로 관리한다.
    restore = driver.restore_mysql
    flyway = driver.flyway
    docker = driver.docker
    query = None
    restore_id = None
    applied = False

    def restore_checked(path, metadata):
        nonlocal query, restore_id, applied
        restore_id, query, password, uuid = restore(path, metadata)
        applied = False
        info, = json.loads(docker("container", "inspect", restore_id))
        host = info["HostConfig"]
        assert host["NetworkMode"] == "none" and not host["PortBindings"]
        assert set(host["Tmpfs"]) == {"/var/lib/mysql"} and not host["Binds"]
        assert uuid != driver.db["uuid"]
        assert query("SELECT DATABASE()").decode().strip() == driver.db["schema"]
        assert driver.history(query) == history_before
        assert query("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=99002") == b"7\n"
        return restore_id, query, password, uuid

    def migrate_checked(network, path, phase, **kwargs):
        nonlocal applied
        assert network == f"container:{restore_id}"
        assert kwargs["url"] == (f"jdbc:mysql://127.0.0.1:3306/{driver.db['schema']}"
                                 "?sslMode=DISABLED&allowPublicKeyRetrieval=true")
        result = flyway(network, path, phase, **kwargs)
        if phase == "migrate":
            applied = True
        if phase == "validate" and applied:
            assert query("SELECT COUNT(*) FROM RECOMMEND_OBSERVATION") == b"0\n"
            assert query("SELECT COUNT(*) FROM RECOMMEND_REQUEST WHERE member_no=99002").strip() != b"0"
            after = contract.schema(query)
            table = after["tables"]["RECOMMEND_OBSERVATION"]
            assert table["indexes"]["PRIMARY"][0][2] == "request_id"
            assert any(index[0][2] == "expires_at_epoch" for index in table["indexes"].values())
            assert any(row[0] == "foreign" and row[3] == "request_id" and
                       row[5:7] == ["RECOMMEND_REQUEST", "id"] and row[-2] == "CASCADE"
                       for row in table["constraints"]), table["constraints"]
            assert driver.history(query)[:32] == history_before
            assert query("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=99002") == b"7\n"
        return result

    def capture(backup=daily.name):
        output = io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            collect.collect_evidence(driver, contract, db, migration, retention, backup, active, target)
        return output.getvalue()

    def no_leftovers():
        assert not driver.containers and not list(scratch.glob("v33-work-*"))
        assert not docker("ps", "-aq", "--filter", f"label={driver.label}={driver.owner}").strip()
        assert {path: db.sha_file(path) for path in paths} == files_before
        assert driver.history(root_query) == history_before and contract.schema(root_query) == schema_before

    with patch.object(driver, "restore_mysql", side_effect=restore_checked), \
            patch.object(driver, "flyway", side_effect=migrate_checked):
        # 운영 호스트·설치 경계 대신 합성 fixture를 주입하되 CLI 진입·출력 경로는 그대로 실행한다.
        output = io.StringIO()
        run_cli(lambda *_: collect.collect_evidence(driver, contract, db, migration, retention,
                                                    daily.name, active, target), daily, output)
        message = output.getvalue()
    no_leftovers()
    receipt, = scratch.glob("v33-evidence-*")
    share_path, private_path = receipt / "share.json", receipt / "private.json"
    assert list(sorted(p.name for p in receipt.iterdir())) == ["private.json", "share.json"]
    assert receipt.stat().st_mode & 0o777 == 0o700
    assert all(path.stat().st_mode & 0o777 == 0o600 for path in (share_path, private_path))
    public, private = db.read_json(share_path), json.loads(private_path.read_bytes())
    assert set(public) == {"schemaRehearsal", "viewAccessProbe", "definerGrantsReview", "baselineVersion",
                           "targetVersion", "targetHead", "sqlSha256", "beforeSha256", "afterSha256",
                           "privateEvidenceSha256", "backupSha256", "risk", "affectedRows"}
    assert (public["schemaRehearsal"], public["viewAccessProbe"], public["definerGrantsReview"],
            public["baselineVersion"], public["targetVersion"], public["risk"], public["affectedRows"]
            ) == ("PASS", "PASS", "PENDING", 32, 33, "LOW", 0)
    assert public["beforeSha256"] == contract.digest(schema_before)
    assert public["privateEvidenceSha256"] == db.sha_file(private_path)
    assert public["backupSha256"] == meta["sha256"] and private["history"] == history_before
    assert private["schema"] == schema_before and private["definer_grants"]
    assert len(message.splitlines()) == 2 and str(share_path) in message and "PENDING" in message
    for secret in (driver.db["uuid"], *(a["password"] for a in driver.accounts.values()), *private["definer_grants"]):
        assert secret not in message and secret not in share_path.read_text()

    def rejects(label, expected, operation):
        try:
            operation()
        except db.DeployError as error:
            assert expected in str(error), (label, type(error).__name__)
        else:
            raise AssertionError("Expected blocked rehearsal: " + label)
        no_leftovers()
        assert list(scratch.glob("v33-evidence-*")) == [receipt]
        print("PASS V33 blocked:", label, flush=True)

    # 기존 백업은 읽기 전용으로 두고 새 합성 파일만 변조한다.
    bad = scratch / ("daily-" + "0" * 24)
    bad.mkdir(mode=0o700)
    bad_dump = bad / f"{bad.name}.sql"
    bad_record = bad / f"{bad.name}.json"
    bad_dump.write_bytes(b"bad dump")
    bad_record.write_bytes(migration.encoded(meta | {"name": bad.name, "bytes": bad_dump.stat().st_size}))
    try:
        rejects("backup digest mismatch", "Invalid backup pair", lambda: capture(bad.name))
    finally:
        bad_dump.unlink()
        bad_record.unlink()
        bad.rmdir()

    def schema_drift(path, metadata):
        result = restore_checked(path, metadata)
        result[1]("ALTER TABLE MEMBER ADD COLUMN QA_ONLY_DRIFT INT")
        return result

    with patch.object(driver, "restore_mysql", side_effect=schema_drift):
        rejects("restored V32 schema mismatch", "Restored V32 metadata", capture)

    def duplicate_uuid(*args, **kwargs):
        result = docker(*args, **kwargs)
        statement = (kwargs.get("data") or b"")
        if b"SELECT @@server_uuid, VERSION(), @@skip_networking" in statement:
            uuid, separator, rest = result.partition(b"\t")
            if separator and re.fullmatch(rb"[0-9a-f-]+", uuid):
                return driver.db["uuid"].encode() + separator + rest
        return result

    with patch.object(driver, "docker", side_effect=duplicate_uuid):
        rejects("duplicate server UUID", "Restore target is not a distinct empty MySQL", capture)

    def wrong_target(network, sql, phase, **kwargs):
        # 잘못된 연결도 network=none 컨테이너의 닫힌 루프백 포트로만 보낸다.
        return flyway(network, sql, phase, **(kwargs | {"url": kwargs["url"].replace(":3306/", ":1/")}))

    with patch.object(driver, "flyway", side_effect=wrong_target):
        rejects("isolated Flyway connection error", "Protected command failed", capture)

    def fail_apply(network, sql, phase, **kwargs):
        if phase == "migrate":
            query("CREATE TABLE RECOMMEND_OBSERVATION (id INT PRIMARY KEY)")
        return flyway(network, sql, phase, **kwargs)

    with patch.object(driver, "restore_mysql", side_effect=restore_checked), \
            patch.object(driver, "flyway", side_effect=fail_apply):
        rejects("Flyway V33 DDL failure", "Protected command failed", capture)
        # 예외 원문이나 접속 값 대신 유형만 내보내는 실제 CLI 실패 출력도 확인한다.
        output = io.StringIO()
        try:
            run_cli(db.DeployError("qa-secret-marker"), daily, output)
        except SystemExit as error:
            assert error.code == 1
        else:
            raise AssertionError("Expected CLI failure")
        assert output.getvalue() == "V33 evidence BLOCKED (evidence collection, DeployError)\n"

    no_leftovers()
    print("PASS V33 Docker E2E: V32/V33 Flyway and data preservation; LOW, 0 rows; empty indexed FK table; "
          "private/public evidence; cleanup; definer review PENDING", flush=True)
