#!/usr/bin/env python3
"""Rehearse V18 → V25 and verify V26 preserves the upgraded data with a disposable MySQL 8.4 container."""
import argparse
import base64
from contextlib import ExitStack
import hashlib
import json
import os
from pathlib import Path
import secrets
import subprocess
import tempfile
import time
import urllib.request

from apply_shared_schema import check_or_apply
from test_auth_slots import ROOT, free_port, oidc, request, run, start_backend, stop, until_ready

MIGRATIONS = "backend/src/main/resources/db/migration"
SCHEMA = "sakezuki_cutover_it"
SEED = """
INSERT INTO MEMBER(no,email,password,name,address1,phone) VALUES
(99001,'legacy-credit@example.test','fixture-hash','Synthetic Credit','Fixture','cutover-1'),
(99002,'legacy-history@example.test',NULL,'Synthetic History','Fixture','cutover-2');
INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES (99001,'ROLE_USER'),(99002,'ROLE_USER');
UPDATE MEMBER SET updated_at='2020-01-01 00:00:00' WHERE no IN (99001,99002);
INSERT INTO AUTH_TOKEN_FAMILY(id,member_no,expires_at_epoch)
VALUES ('00000000-0000-0000-0000-000000000051',99001,UNIX_TIMESTAMP()+7200);
INSERT INTO AUTH_REFRESH_TOKEN(token_hash,family_id)
VALUES (REPEAT('a',64),'00000000-0000-0000-0000-000000000051');
INSERT INTO CREDIT_ACCOUNT(member_no,balance) VALUES (99001,9);
INSERT INTO RECOMMEND_REQUEST
(id,member_no,idempotency_key,payload_hash,kind,input_value,status,result_snapshot,
 created_at_epoch,completed_at_epoch,expires_at_epoch)
VALUES
('00000000-0000-0000-0000-000000000052',99001,'00000000-0000-0000-0000-000000000062',
 REPEAT('b',64),'SAKE','Fixture reserved','RESERVED',NULL,UNIX_TIMESTAMP(),NULL,NULL),
('00000000-0000-0000-0000-000000000053',99002,'00000000-0000-0000-0000-000000000063',
 REPEAT('c',64),'SAKE','Fixture completed','COMPLETED','{"legacy":true}',UNIX_TIMESTAMP(),UNIX_TIMESTAMP(),UNIX_TIMESTAMP()+86400);
INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch)
VALUES (99001,'legacy-issue','INITIAL',10,10,UNIX_TIMESTAMP()),
       (99001,'00000000-0000-0000-0000-000000000052','RESERVE',-1,9,UNIX_TIMESTAMP());
"""
SNAPSHOT = """
SELECT no,email,password,status,updated_at FROM MEMBER WHERE no IN (99001,99002) ORDER BY no;
SELECT member_no,authority FROM MEMBER_AUTHORITY WHERE member_no IN (99001,99002) ORDER BY member_no;
SELECT id,member_no,expires_at_epoch,revoked FROM AUTH_TOKEN_FAMILY;
SELECT token_hash,family_id,used FROM AUTH_REFRESH_TOKEN;
SELECT member_no,balance FROM CREDIT_ACCOUNT;
SELECT id,member_no,idempotency_key,payload_hash,kind,input_value,status,result_snapshot,
       created_at_epoch,completed_at_epoch,expires_at_epoch FROM RECOMMEND_REQUEST ORDER BY id;
SELECT id,member_no,reference_id,kind,delta,balance_after,created_at_epoch FROM CREDIT_LEDGER ORDER BY id;
"""


def main(legacy_ref):
    jar, = (ROOT / "backend/build/libs").glob("backend-*.jar")
    classpath = (ROOT / "backend/build/auth-e2e-classpath.txt").read_text().strip()
    with tempfile.TemporaryDirectory(prefix="sakezuki-cutover-") as scratch, ExitStack() as cleanup:
        temp = Path(scratch)
        # Reconstruct Flyway checksums from the historical checkout, independently of the current source.
        for file in (ROOT / MIGRATIONS).glob("V*__*.sql"):
            if int(file.name.split("__", 1)[0][1:]) <= 18:
                data = subprocess.check_output(["git", "show", f"{legacy_ref}:{MIGRATIONS}/{file.name}"], cwd=ROOT)
                (temp / file.name).write_bytes(data)

        password = secrets.token_hex(24)
        runtime_password = secrets.token_hex(24)
        name = temp.name
        mysql_env = {**os.environ, "MYSQL_ROOT_PASSWORD": secrets.token_hex(24), "MYSQL_PASSWORD": password,
                     "MYSQL_DATABASE": SCHEMA, "MYSQL_USER": "cutover_migrator"}
        identifier = run("docker", "run", "-d", "--pull", "never", "--name", name,
                         "-p", "127.0.0.1::3306", "--tmpfs", "/var/lib/mysql",
                         "-e", "MYSQL_ROOT_PASSWORD", "-e", "MYSQL_PASSWORD", "-e", "MYSQL_DATABASE",
                         "-e", "MYSQL_USER", "mysql:8.4.13", env=mysql_env, capture_output=True).strip()
        cleanup.callback(subprocess.run, ["docker", "rm", "-f", identifier], stdout=subprocess.DEVNULL, check=True)
        mysql = ["docker", "exec", "-i", identifier, "sh", "-c",
                 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --batch --raw --skip-column-names --skip-force -h127.0.0.1 -uroot "$1"',
                 "mysql", SCHEMA]

        def query(statement):
            return run(*mysql, input=statement, capture_output=True).strip()

        for _ in range(90):
            if subprocess.run(mysql, input="SELECT 1;", text=True, capture_output=True).returncode == 0:
                break
            time.sleep(1)
        else:
            raise RuntimeError("Rehearsal MySQL did not start")

        port = run("docker", "port", identifier, "3306/tcp", capture_output=True).strip().rsplit(":", 1)[1]
        env = {key: os.environ[key] for key in ("PATH", "JAVA_HOME") if key in os.environ}
        env["CUTOVER_JDBC_URL"] = f"jdbc:mysql://127.0.0.1:{port}/{SCHEMA}?serverTimezone=UTC"

        def flyway(action, *args, runtime=False):
            run("java", "-cp", classpath, "com.sakezuki.backend.auth.OpsCutoverFlywayProbe", action, *args,
                env={**env, "CUTOVER_DB_USER": "cutover_runtime" if runtime else "cutover_migrator",
                     "CUTOVER_DB_PASSWORD": runtime_password if runtime else password})

        flyway("bootstrap-v18", str(temp))
        query(SEED)
        before = query(SNAPSHOT)
        history = "SELECT version,checksum,success FROM flyway_schema_history WHERE installed_rank<=18 ORDER BY installed_rank;"
        v18_checksums = query(history)
        assert len(v18_checksums.splitlines()) == 18
        flyway("migrate")
        assert query(history) == v18_checksums
        assert query("SELECT GROUP_CONCAT(version ORDER BY installed_rank) FROM flyway_schema_history "
                     "WHERE installed_rank>18 AND success;") == "19,20,21,22,23,24,25"
        assert query("SELECT COUNT(*) FROM flyway_schema_history WHERE NOT success;") == "0"
        assert query(SNAPSHOT) == before
        assert query("""
            SELECT CONCAT(g.source,':',g.issued_amount,':',g.remaining,':',g.daily_limited)
            FROM CREDIT_GRANT g JOIN RECOMMEND_REQUEST r ON r.credit_grant_id=g.id AND r.member_no=g.member_no
            WHERE r.status='RESERVED' AND r.credit_service_date IS NULL;
            SELECT CONCAT(baseline_balance,':',baseline_ledger_id) FROM CREDIT_RECONCILIATION WHERE member_no=99001;
            SELECT login_method FROM AUTH_TOKEN_FAMILY WHERE login_connection_no IS NULL AND NOT revoked;
            SELECT COUNT(*) FROM MEMBER WHERE no IN (99001,99002) AND onboarding_signup;
            """) == "LEGACY:10:9:0\n9:2\nLEGACY_UNKNOWN\n0"

        flyway("upgrade-v26")
        assert query("SELECT version FROM flyway_schema_history WHERE installed_rank=26 AND success;") == "26"
        assert query(SNAPSHOT) == before
        assert query("SELECT COUNT(*) FROM MEMBER_WITHDRAWAL;") == "0"
        assert query("SELECT COUNT(*) FROM MEMBER_LIFECYCLE_GUARD WHERE id=1;") == "1"

        flyway("upgrade-v27")
        assert query("SELECT version FROM flyway_schema_history WHERE installed_rank=27 AND success;") == "27"
        assert query(SNAPSHOT) == before
        assert query("SELECT COUNT(*) FROM MEMBER_BENEFIT_GUARD WHERE id=1;") == "1"

        flyway("upgrade-v28")
        assert query("SELECT version FROM flyway_schema_history WHERE installed_rank=28 AND success;") == "28"
        assert query(SNAPSHOT) == before

        flyway("upgrade-v29")
        assert query("SELECT version FROM flyway_schema_history WHERE installed_rank=29 AND success;") == "29"
        assert query(SNAPSHOT) == before
        assert query("SELECT COUNT(*) FROM RECOMMEND_CANDIDATE_EVALUATION;") == "0"

        query(f"CREATE USER 'cutover_runtime'@'%' IDENTIFIED BY '{runtime_password}';"
              f"GRANT SELECT, INSERT, UPDATE, DELETE ON `{SCHEMA}`.* TO 'cutover_runtime'@'%';")
        check_or_apply(mysql)
        check_or_apply(mysql, verify_only=True)
        flyway("validate", runtime=True)

        provider, issuer, *_ = oidc(temp)
        cleanup.callback(provider.server_close)
        cleanup.callback(provider.shutdown)
        env.update(MYSQL_HOST="127.0.0.1", MYSQL_PORT=port, MYSQL_DATABASE=SCHEMA, MYSQL_USER="cutover_runtime",
                   MYSQL_PASSWORD=runtime_password, JWT_SECRET=base64.b64encode(secrets.token_bytes(32)).decode(),
                   GEMINI_API_KEY="isolated-no-external-calls", GOOGLE_CLIENT_ID="isolated-client",
                   GOOGLE_CLIENT_SECRET="isolated-secret", SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_GOOGLE_ISSUER_URI=issuer,
                   AUTH_SIGNUP_MODE="CLOSED", DEMO_LOGIN_ENABLED="false", NAVER_LOGIN_ENABLED="false",
                   TURNSTILE_ENABLED="false", TURNSTILE_VERIFICATION_ENABLED="false", TURNSTILE_GRANT_ENABLED="false",
                   ACCOUNT_SECURITY_ENABLED="false", RECOMMEND_PERSONALIZATION_ENABLED="false")
        backend_port = free_port()
        backend = start_backend(jar, backend_port, env, temp / "backend.log", shared=True)
        cleanup.callback(stop, backend)
        try:
            until_ready(backend_port, backend)
        except RuntimeError:
            print((temp / "backend.log").read_text()[-5000:], flush=True)
            raise
        _, _, body = request(urllib.request.build_opener(), backend_port, "/api/health/ready")
        ready = json.loads(body)
        assert ready["status"] == "UP" and ready["sessionManagementContract"] == "auth-next-08:v25:family-required"
        assert ready["memberLifecycleContract"] == "auth-next-10b:v26:false:false"
        assert ready["memberCleanupContract"] == "auth-next-10c:v27:false:false:withdrawal-v1:30:365:90:30:off"
        assert ready["ugcImageReviewContract"] == "ugc-next-01b:v28:off"
        assert ready["recommendationContract"] == "recommend-next-01b:v29:off"
        assert ready["signupPolicy"].startswith("auth-next-02:CLOSED:false:")
        assert query(SNAPSHOT) == before
        stop(backend)

        # 복구 대상에서 탈퇴 이력을 잃어버린 상태를 만들고 독립 번들로 재적용한다.
        query("""
            INSERT INTO MEMBER_WITHDRAWAL(member_no,lifecycle_id,confirmed_epoch,receipt_expires_epoch,
                                          policy_version,benefit_until)
            SELECT no,lifecycle_id,UNIX_TIMESTAMP()-60,UNIX_TIMESTAMP()-30,'fixture-v1',UNIX_TIMESTAMP()+3600
            FROM MEMBER WHERE no=99001;
            INSERT INTO SOCIAL_INITIAL_BENEFIT(provider,key_version,digest,member_lifecycle_id,expires_epoch,policy_version)
            SELECT 'NAVER','fixturev1',UNHEX(REPEAT('b',64)),lifecycle_id,
                   IF(no=99001,UNIX_TIMESTAMP()+1800,NULL),'fixture-v1'
            FROM MEMBER WHERE no IN (99001,99002);
            INSERT INTO SOCIAL_INITIAL_BENEFIT(provider,key_version,digest,member_lifecycle_id,expires_epoch,policy_version)
            VALUES ('NAVER','fixturev1',UNHEX(REPEAT('b',64)),REPEAT('c',64),UNIX_TIMESTAMP()+2700,'fixture-v1'),
                   ('NAVER','fixturev1',UNHEX(REPEAT('b',64)),REPEAT('d',64),UNIX_TIMESTAMP()-60,'fixture-v1');
            """)
        benefit_rows = """
            SELECT provider,key_version,HEX(digest),member_lifecycle_id,expires_epoch,policy_version
            FROM SOCIAL_INITIAL_BENEFIT
        """
        benefit_order = " ORDER BY provider,key_version,digest,member_lifecycle_id;"
        expected_benefits = query(benefit_rows + " WHERE expires_epoch IS NULL OR expires_epoch>UNIX_TIMESTAMP()" + benefit_order)
        assert len(expected_benefits.splitlines()) == 3
        export = (ROOT / "scripts/export_withdrawal_recovery.sql").read_text()
        bundle = temp / "withdrawal.ndjson"
        exported = query(export) + "\n"
        header = json.loads(exported.splitlines()[0])
        assert header["version"] == 2
        bundle.write_text(exported)
        query("DELETE FROM MEMBER_WITHDRAWAL; DELETE FROM SOCIAL_INITIAL_BENEFIT;")
        replay = run("python3", str(ROOT / "scripts/replay_withdrawal_recovery.py"), str(bundle),
                     "--sha256", hashlib.sha256(bundle.read_bytes()).hexdigest(), "--active-fallback-days", "365",
                     "--not-before-epoch", str(header["captured"]),
                     capture_output=True)
        assert query(replay) == "PENDING\t1"
        assert query(replay) == "PENDING\t1"
        assert query("SELECT status FROM MEMBER WHERE no IN (99001,99002) ORDER BY no;") == "WITHDRAWN\nACTIVE"
        assert query("SELECT revoked FROM AUTH_TOKEN_FAMILY WHERE member_no=99001;") == "1"
        assert query(benefit_rows + benefit_order) == expected_benefits
        # 정지 원장 v2를 실제 MySQL에서 내보내고, 이전 스냅샷에 두 번 재적용한다.
        query("""
            INSERT INTO UGC_IMAGE_STOP(root_or_asset,sake_no,reason_code,stopped_at)
            VALUES ('00000000-0000-0000-0000-000000000081',0,'RIGHTS','2025-01-01 00:00:00.000000');
            """)
        stops = temp / "ugc-stops.jsonl"
        raw_stops = query((ROOT / "scripts/export_ugc_image_stops.sql").read_text()).encode()
        stops.write_bytes(raw_stops)
        capture = json.loads(raw_stops.splitlines()[0])
        assert type(capture["captured"]) is int and abs(int(time.time()) - capture["captured"]) < 60
        query("DELETE FROM UGC_IMAGE_STOP WHERE root_or_asset='00000000-0000-0000-0000-000000000081';")
        query("""
            INSERT INTO UGC_IMAGE_STOP(root_or_asset,sake_no,reason_code,stopped_at)
            VALUES ('00000000-0000-0000-0000-000000000082',1,'REPORT','2025-01-01 00:00:00.000000');
            """)
        restore_stops = run("python3", str(ROOT / "scripts/replay_ugc_image_stops.py"), str(stops),
                            "--sha256", hashlib.sha256(raw_stops).hexdigest(),
                            "--not-before-epoch", str(capture["captured"] - 10), capture_output=True)
        query(restore_stops)
        query(restore_stops)
        assert query("SELECT reason_code FROM UGC_IMAGE_STOP ORDER BY root_or_asset;") == "RIGHTS\nREPORT"
        print(f"PASS: MySQL {query('SELECT VERSION();')}, Flyway V18 → V25 → V26 → V27 → V28 → V29, data preserved, V29 readiness and offline withdrawal replay")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--legacy-ref", required=True, help="Commit containing the historical V1–V18 SQL files")
    main(parser.parse_args().legacy_ref)
