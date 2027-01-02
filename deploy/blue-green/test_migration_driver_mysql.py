"""Run the schema driver against disposable MySQL containers and a real backend JAR."""
import contextlib
import hashlib
from http.cookies import SimpleCookie
import json
import os
from pathlib import Path
import secrets
import shutil
import stat
import subprocess
import tempfile
import time
import zipfile
from unittest.mock import patch

from migration import HostMigration, MIGRATIONS, POLICY_PATH, encoded, fingerprint, pending_migrations, sql_files
from migration_driver import Driver, DeployError, run
from release import Deployment, replace
import migration_contract as risk_contract
import migration_driver as view_authority
import install_ops05c as installer
import retention
from test_v18_cutover import ROOT, SCHEMA, SEED, V25_SEED

MYSQL = "mysql:8.4.13"
FLYWAY = "flyway/flyway:12.4.0"
HTTP = "curlimages/curl:8.14.1"
BACKEND = "sakezuki-ops-qa-backend:local"


def docker(*args, **kwargs):
    return run(["docker", *args], **kwargs)


def expect_failure(call, cause):
    try:
        call()
    except DeployError as error:
        if cause not in str(error):
            raise
    else:
        raise AssertionError(f"Expected driver failure: {cause}")


def fixture_path(path, *, directory=False, secret=False):
    # 실운영 CLI는 예외 없는 root 소유권 검증을 사용한다. 이 하네스는 비특권 전용 작업공간을 사용한다.
    info = path.lstat()
    assert info.st_uid == os.geteuid() and not info.st_mode & 0o022
    assert (stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode))
    assert not secret or not info.st_mode & 0o077
    return path


def check_ops05d(driver, query, client):
    views, tables, dependencies = installer.verify_views(query, view_authority)
    target = installer.targets(views, view_authority)
    assert set(views) == set(target)
    runtime = driver.accounts["runtime"]["user"]
    for name in ("CATALOG_MIGRATION_ASSET", "CATALOG_MIGRATION_OBJECT", "IMAGE_DELIVERY_CANDIDATE"):
        view = views[name]
        installer.alter_view(query, [view[0], runtime, "%", *view[3:]])
    previous, _, _ = installer.verify_views(query, view_authority)
    expect_failure(lambda: driver.view_authority(risk_contract.schema(query)), "VIEW_AUTHORITY_FENCED_DEFINER")
    query("CREATE USER 'ops_catalog_fixture'@'localhost';")
    grants = (ROOT / "scripts/catalog-image-db-roles.sql").read_text()
    for statement in grants.split(";"):
        if ".CATALOG_MIGRATION_" in statement:
            query(statement.replace("__CATALOG_SCHEMA__", SCHEMA).replace(
                "'catalog_image_migrator'", "'ops_catalog_fixture'@'localhost'"))
    users = set(view_authority.VIEW_OWNERS.values())
    callers = installer.caller_acl(query, SCHEMA, users)
    now = int(time.time())
    rows = installer.view_results(query, views, now)

    def interrupted(kind, name, phase):
        if (kind, name, phase) == ("view", "IMAGE_CURRENT_PUBLIC_GRANT", "after"):
            raise InterruptedError()

    try:
        installer.normalize_views(query, view_authority, SCHEMA, previous, target, interrupted)
    except InterruptedError:
        first = "IMAGE_CURRENT_PUBLIC_GRANT"
        assert installer.view_record(query, first) == target[first]
        installer.change_view(query, first, target[first], previous[first])
        assert installer.view_record(query, first) == previous[first]
    else:
        raise AssertionError("Partial DDL interruption was not simulated")
    installer.normalize_views(query, view_authority, SCHEMA, previous, target, lambda *_: None)
    assert installer.verify_views(query, view_authority) == (target, tables, dependencies)
    assert installer.view_results(query, views, now) == rows
    assert installer.caller_acl(query, SCHEMA, users) == callers
    schema = risk_contract.schema(query)
    assert driver.view_authority(schema)
    for user in sorted(users):
        expect_failure(lambda: client(user, "SELECT 1"), "Protected command failed")
    catalog = "ops_catalog_fixture"
    asset = "00000000-0000-0000-0000-000000000088"
    sha = "b" * 64
    query("INSERT INTO CATALOG_IMAGE_RUN(id,plan_sha,scope_sha,owner_no,execution_mode,max_jobs,allow_fallback)"
          "VALUES('ops05d-fixture',REPEAT('d',64),REPEAT('e',64),99001,'DEVELOPMENT',1,0);"
          "INSERT INTO CATALOG_IMAGE_JOB(run_id,sake_no,source_id,catalog_sha,legacy_url,preferred_url,fallback_url,asset_id)"
          f"SELECT 'ops05d-fixture',MIN(no),1,REPEAT('a',64),'fixture','fixture','fixture','{asset}' FROM SAKE;")
    columns = ",".join(view_authority.DEFINER_WRITES["IMAGE_ASSET", "INSERT"])
    insert = (f"INSERT INTO CATALOG_MIGRATION_ASSET({columns}) VALUES("
              f"'{asset}','{{source}}','fixture','image/jpeg',1,1,1,REPEAT('a',64),'image/jpeg',1,1,1,'{sha}','image-v1')")
    expect_failure(lambda: client(catalog, insert.format(source="ADMIN")), "Protected command failed")
    client(catalog, insert.format(source="SAKE_GUIDE"))
    client(catalog, "INSERT INTO CATALOG_MIGRATION_OBJECT(asset_id,storage_area,object_key,object_version)"
           f"VALUES('{asset}','STAGING','asset/{asset}/image-v1/{sha}.jpg','image-v1');"
           f"UPDATE CATALOG_MIGRATION_OBJECT SET attempt=attempt+1 WHERE asset_id='{asset}'")
    assert client(catalog, f"SELECT attempt FROM CATALOG_MIGRATION_OBJECT WHERE asset_id='{asset}'") == b"1\n"
    expect_failure(lambda: client(catalog, f"UPDATE CATALOG_MIGRATION_OBJECT SET object_version='image-v2' WHERE asset_id='{asset}'"),
                   "Protected command failed")
    expect_failure(lambda: client(catalog, f"UPDATE IMAGE_OBJECT SET attempt=2 WHERE asset_id='{asset}'"),
                   "Protected command failed")
    ugc = "00000000-0000-0000-0000-000000000089"
    query(f"CREATE USER 'ops_attachment_fixture'@'localhost';"
          f"GRANT SELECT,UPDATE ON `{SCHEMA}`.SUBMISSION_ATTACHMENT TO 'ops_attachment_fixture'@'localhost';"
          f"GRANT SELECT ON `{SCHEMA}`.UGC_VERIFIED_STAGING TO 'ops_attachment_fixture'@'localhost';"
          f"INSERT INTO IMAGE_ASSET({columns}) VALUES('{ugc}','USER_SUBMISSION','fixture','image/jpeg',1,1,1,"
          f"REPEAT('a',64),'image/jpeg',1,1,1,'{sha}','image-v1');"
          "INSERT INTO IMAGE_OBJECT(asset_id,storage_area,object_key,object_version,stored_bytes,stored_sha256,"
          "storage_state,verified_at) VALUES("
          f"'{ugc}','STAGING','asset/{ugc}/image-v1/{sha}.jpg','image-v1',1,'{sha}','VERIFIED',UTC_TIMESTAMP(6));"
          "INSERT INTO SUBMISSION_ATTACHMENT(id,owner_no,request_key,request_hash,reserved_bytes,status,"
          f"generation,lease_until,expires_at) VALUES('{ugc}',99001,UUID(),'fixture',1,'UPLOADING',1,"
          "UTC_TIMESTAMP(6)+INTERVAL 1 HOUR,UTC_TIMESTAMP(6)+INTERVAL 1 HOUR)")
    client("ops_attachment_fixture", "UPDATE SUBMISSION_ATTACHMENT a JOIN UGC_VERIFIED_STAGING o ON o.asset_id=a.id "
           "SET a.asset_id=o.asset_id,a.status='READY',a.lease_until=NULL,a.reserved_bytes=o.bytes "
           f"WHERE a.owner_no=99001 AND a.id='{ugc}' AND a.status='UPLOADING' AND a.generation=1")
    assert query(f"SELECT status FROM SUBMISSION_ATTACHMENT WHERE id='{ugc}'") == b"READY\n"
    query(f"DELETE FROM SUBMISSION_ATTACHMENT WHERE id='{ugc}'")
    query(f"ALTER USER '{runtime}'@'%' ACCOUNT LOCK")
    assert driver.view_authority(schema)
    assert client(catalog, "SELECT COUNT(*) FROM CATALOG_MIGRATION_ASSET") == b"1\n"
    query(f"ALTER USER '{runtime}'@'%' ACCOUNT UNLOCK")
    for grant, undo, message in (
        (f"GRANT INSERT ON `{SCHEMA}`.IMAGE_ASSET TO 'sakezuki_view_definer'@'localhost'",
         f"REVOKE INSERT ON `{SCHEMA}`.IMAGE_ASSET FROM 'sakezuki_view_definer'@'localhost'",
         "VIEW_AUTHORITY_UNEXPECTED_GRANT"),
        (f"REVOKE SELECT ON `{SCHEMA}`.IMAGE_ASSET FROM 'sakezuki_view_definer'@'localhost'",
         f"GRANT SELECT ON `{SCHEMA}`.IMAGE_ASSET TO 'sakezuki_view_definer'@'localhost'",
         "VIEW_AUTHORITY_UNEXPECTED_GRANT"),
        ("ALTER USER 'sakezuki_view_definer'@'localhost' ACCOUNT UNLOCK",
         "ALTER USER 'sakezuki_view_definer'@'localhost' ACCOUNT LOCK", "VIEW_AUTHORITY_ACCOUNT_INVALID"),
    ):
        query(grant)
        expect_failure(lambda: driver.view_authority(schema), message)
        query(undo)
    assert driver.view_authority(schema)
    print("PASS: MySQL 8.4.13 mixed DEFINER guard, definition/result/ACL, partial ALTER reversal, view DML and writer fencing",
          flush=True)


def managed_cutovers(root, settings, config, env, old_sql, cleanup, revision, query, jar):
    state = Path(settings["deployment"])
    directory = state / "migration"
    normal = env.read_bytes().replace(b"AUTH_SIGNUP_MODE=CLOSED", b"AUTH_SIGNUP_MODE=LEGACY")
    normal += b"MEMBER_ADMIN_ENABLED=true\nMEMBERCLEANUP_KEYS_BETA1=synthetic-retained==\n"
    normal += (b"IDENTITY_TERMS_VERSION=fixture-terms\nIDENTITY_PRIVACY_VERSION=fixture-privacy\n"
               b"IDENTITY_TERMS_URL=/terms\nIDENTITY_PRIVACY_URL=/privacy\n")
    replace(env, normal)
    replace(state / "config.json", encoded(config | {"managed_schema_cutover": True}))
    repo = root / "release-fixture"
    repo.mkdir()

    def git(*args, binary=False):
        return subprocess.check_output(["git", *args], cwd=repo, text=not binary)

    git("init", "-q")
    git("config", "user.name", "Fixture")
    git("config", "user.email", "fixture@example.invalid")
    (repo / MIGRATIONS).mkdir(parents=True)
    (repo / POLICY_PATH).parent.mkdir(parents=True)
    for entry in old_sql.iterdir():
        (repo / MIGRATIONS / entry.name).write_bytes(entry.read_bytes())

    def commit(policy):
        (repo / POLICY_PATH).write_bytes(encoded(policy))
        git("add", ".")
        git("commit", "--quiet", "-m", "Synthetic fixture")
        sha = git("rev-parse", "HEAD").strip()
        tree = git("rev-parse", f"{sha}:{MIGRATIONS}").strip()
        return {"sha": sha, "migration": tree}, sql_files(git, sha, tree)

    old, files = commit({})
    policy = {}
    host = HostMigration.__new__(HostMigration)
    host.deployment = FixtureDeployment(state)
    host.directory = directory
    host.git = git
    previous = {"slot": "green"}
    host.deployment.compose(previous, "stop")
    enrollment = FixtureDriver(settings, verify=fixture_path)
    enrollment.work = root
    history = enrollment.history(query)
    baseline_proof = enrollment.anchor_proof(history)
    enrollment.store_anchor(history, baseline_proof)
    retention.create_daily(enrollment)
    assert not enrollment.containers
    query("CREATE DATABASE OPS_RISK_REFERENCE")
    reference = lambda sql: query("USE OPS_RISK_REFERENCE; " + sql)
    reference(f"CREATE TABLE RECOMMEND_REQUEST LIKE `{SCHEMA}`.RECOMMEND_REQUEST")
    quality33 = (ROOT / "deploy/blue-green/test-fixtures/quality03a-v33.sql").read_bytes()
    assert hashlib.sha256(quality33).hexdigest() == "6f25175b744b9523569f28d1d1b77ae3546e5bd5df2efe4e662e618271a08125"
    phases = {
        33: (quality33.decode(), "LOW", {"RECOMMEND_OBSERVATION": {"empty": True}}),
        34: ("CREATE TABLE OPS_FIXTURE_LOG(id INT PRIMARY KEY, label VARCHAR(16), note VARCHAR(16) DEFAULT 'fixture');"
             "CREATE INDEX fixture_label ON OPS_FIXTURE_LOG(label);"
             "CREATE TABLE OPS_FIXTURE_DROP(id INT PRIMARY KEY);", "LOW",
             {"OPS_FIXTURE_LOG": {"empty": True}, "OPS_FIXTURE_DROP": {"empty": True}}),
        35: ("UPDATE OPS_FIXTURE_LOG SET label='ready' WHERE id=7 AND label IS NULL;"
             "ALTER TABLE OPS_FIXTURE_LOG ADD CONSTRAINT fixture_check CHECK (id>=1);", "MEDIUM",
             {"OPS_FIXTURE_LOG": {"backfill": {"column": "label", "where": "id", "equals": "37",
                                               "value": "7265616479", "rows": 1}}}),
        36: ("ALTER TABLE OPS_FIXTURE_LOG MODIFY id BIGINT NOT NULL, RENAME COLUMN note TO memo;"
             "DROP TABLE OPS_FIXTURE_DROP;", "HIGH",
             {"OPS_FIXTURE_LOG": {"rename_columns": {"note": "memo"}}, "OPS_FIXTURE_DROP": {"drop": 1}}),
    }
    for versions in ((33, 34), (35, 36)):
        before_version, version = versions[0] - 1, versions[-1]
        if version == 36:
            for fixture_query in (query, reference):
                fixture_query("INSERT INTO OPS_FIXTURE_LOG(id) VALUES(7);"
                              "INSERT INTO OPS_FIXTURE_DROP(id) VALUES(91)")
            expect_failure(lambda: reference("ALTER TABLE OPS_FIXTURE_LOG ADD CHECK(id>7)"), "Protected command failed")
            reference("CREATE TABLE OPS_CONVERSION_GUARD(value VARCHAR(12));"
                      "INSERT INTO OPS_CONVERSION_GUARD VALUES('sample')")
            expect_failure(lambda: reference("ALTER TABLE OPS_CONVERSION_GUARD MODIFY value VARCHAR(1)"),
                           "Protected command failed")
            assert reference("SELECT value FROM OPS_CONVERSION_GUARD") == b"sample\n"
            reference("DROP TABLE OPS_CONVERSION_GUARD")
        baseline_schema = risk_contract.schema(query)
        before_schema = risk_contract.digest(baseline_schema["tables"])
        expected_versions = {}
        for number in versions:
            statement, risk, tables = phases[number]
            reference(statement)
            expected_schema = risk_contract.schema(reference)
            schema_aside = {table: obj for table, obj in baseline_schema["tables"].items()
                            if not table.startswith("OPS_FIXTURE_")}
            projected = {key: value for key, value in expected_schema["tables"].items() if key != "RECOMMEND_REQUEST"}
            expected_shape = baseline_schema | {"tables": schema_aside | projected}
            after_schema = risk_contract.digest(expected_shape["tables"])
            expected_versions[after_schema] = expected_shape
            raw = quality33 if number == 33 else (statement + "\n").encode()
            filename = "V33__recommendation_observation.sql" if number == 33 else f"V{number}__synthetic.sql"
            (repo / MIGRATIONS / filename).write_bytes(raw)
            policy[str(number)] = {"sql_sha256": hashlib.sha256(raw).hexdigest(),
                                   "contract": {"schema": "tables-v1", "before": before_schema, "after": after_schema, "risk": risk,
                                                "max_rows": 10, "max_seconds": 60, "tables": tables}}
            before_schema = after_schema
        current, target_files = commit(policy)
        with patch("migration.protected", side_effect=fixture_path):
            host.prepare_inputs(old, current, files, target_files)
        driver = FixtureDriver(settings, verify=fixture_path, managed=True)
        driver.expected_schema = baseline_schema
        driver.expected_versions = expected_versions
        # 실제 릴리스처럼 후보 이미지에도 동일한 가상 Flyway 리소스를 넣는다.
        with tempfile.TemporaryDirectory(dir=root, prefix="fixture-image-") as context:
            candidate_jar = Path(context) / "app.jar"
            shutil.copyfile(jar, candidate_jar)
            with zipfile.ZipFile(candidate_jar, "a") as archive:
                for number in range(33, version + 1):
                    name, _, _, content = target_files[number]
                    archive.writestr(f"BOOT-INF/classes/db/migration/{name}", content)
            candidate_jar.chmod(0o644)
            driver.image_name = f"sakezuki-ops-qa-backend:v{version}-{secrets.token_hex(4)}"
            # 로컬 이미지의 진입점과 라벨을 그대로 쓰며 추가 Docker 빌드·레지스트리 조회를 피한다.
            container = docker("create", "--pull", "never", BACKEND).decode().strip()
            try:
                subprocess.run(["docker", "cp", candidate_jar, f"{container}:/app/app.jar"], check=True, timeout=30)
                subprocess.run(["docker", "commit", container, driver.image_name], check=True, timeout=120,
                               stdout=subprocess.DEVNULL)
            finally:
                docker("rm", "-v", container)
            cleanup.callback(docker, "image", "rm", driver.image_name)
        baseline = driver.execute("inspect", {})
        assert len(baseline["history"]) == before_version
        if version == 34:
            query("CREATE TABLE OPS_ONLY_DRIFT (id INT PRIMARY KEY)")
            expect_failure(lambda: driver.execute("inspect", {}), "Unexpected or missing reconciliation tables")
            query("DROP TABLE OPS_ONLY_DRIFT")
            query("UPDATE flyway_schema_history SET checksum=checksum+1 WHERE version='32'")
            expect_failure(lambda: driver.execute("inspect", {}), "Missing approved operating baseline")
            query("UPDATE flyway_schema_history SET checksum=checksum-1 WHERE version='32'")
            assert driver.execute("inspect", {}) == baseline
            print("PASS: baseline drift and Flyway checksum guards", flush=True)
        assert driver.normal_env.read_bytes() == env.read_bytes() == normal
        assert b"AUTH_SIGNUP_MODE=CLOSED\n" in driver.cutover_env.read_bytes()
        assert b"MEMBER_ADMIN_ENABLED=false\n" in driver.cutover_env.read_bytes()
        assert driver.cutover_env.stat().st_mode & 0o077 == 0
        target = current | {"sha": revision, "slot": "blue" if version == 34 else "green", "generation": version,
                            "backend": "sha256:" + "a" * 64, "frontend": "sha256:" + "b" * 64}
        scratch = directory / f"sql-synthetic{version}"
        scratch.mkdir(0o700)
        host.write_sql(target_files, scratch)
        request = {"sql": str(scratch), "baseline": baseline, "release": target,
                   "pending": pending_migrations(files, target_files, baseline["history"])}
        if version == 34:
            sql_file = scratch / target_files[33][0]
            replace(sql_file, quality33 + b"\n-- qa alteration\n")
            expect_failure(lambda: driver.execute("rehearse", request), "SQL directory differs")
            replace(sql_file, quality33)
        assert driver.execute("probe-candidate", {"baseline": baseline, "release": target}) == {"tls": "verified"}
        evidence = driver.execute("rehearse", request)
        plan = fingerprint(current)
        review = evidence.pop("review")
        assert [e["risk"] for e in review] == [phases[n][1] for n in versions]
        assert review[0]["before_schema"] == fingerprint(baseline_schema)
        assert all(len(step["after_schema"]) == len(step["view_authority"]) == 64 for step in review)
        approved_backup = json.loads((driver.storage / f"{evidence['backup']}-rehearsal.json").read_bytes())["backup"]
        assert approved_backup.startswith("daily-" if version == 34 else "rehearsal-")
        scope = request | {"plan": plan, "active": previous, "evidence": evidence, "risk_review": review}

        def journal(phase):
            replace(state / "state.json", encoded({"schema_change": {"target": target, "plan": plan,
                                                                      "phase": phase, "baseline": baseline}}))

        replace(state / "proxy" / "maintenance.flag", b"schema migration\n")
        journal("maintenance")
        assert driver.execute("quiesce", scope) == {"writes": "blocked", "workers": "drained"}
        assert driver.execute("restore-writers", {"plan": plan, "baseline": baseline}) == {"restored": True}
        assert len(driver.execute("inspect", {})["history"]) == before_version
        assert driver.execute("quiesce", scope) == {"writes": "blocked", "workers": "drained"}
        journal("final-backup")
        if version == 36:
            query("UPDATE OPS_FIXTURE_DROP SET id=92 WHERE id=91")
            expect_failure(lambda: driver.execute("final-backup", scope), "affected data changed")
            assert len(driver.execute("inspect", {})["history"]) == before_version
            assert driver.execute("restore-writers", {"plan": plan, "baseline": baseline}) == {"restored": True}
            query("UPDATE OPS_FIXTURE_DROP SET id=91 WHERE id=92")
            journal("maintenance")
            assert driver.execute("quiesce", scope) == {"writes": "blocked", "workers": "drained"}
            journal("final-backup")
        full = scope | {"final": driver.execute("final-backup", scope)}
        journal("ddl-possibly-applied")
        expect_failure(lambda: driver.execute("restore-writers", {"plan": plan, "baseline": baseline}), "pre-DDL")
        assert driver.execute("migrate", full) == {"validated": True, "reconciled": True}
        active_schema = risk_contract.schema(query)
        assert fingerprint(active_schema) == review[-1]["after_schema"]
        assert query("SELECT COUNT(*) FROM RECOMMEND_OBSERVATION") == b"0\n"
        journal("staging")
        assert driver.execute("preflight-candidate", full) == {"policy": "approved"}
        deployment = driver.deployment()
        cleanup.callback(deployment.compose, target, "down")
        for phase, env_file, expected_policy in (
            ("check-candidate", driver.cutover_env, "approved"),
            ("check-normal-candidate", driver.normal_env, "normal"),
        ):
            if expected_policy == "normal":
                journal("restoring-environment")
            deployment.compose(target, "up", "-d", "--no-deps", "--pull", "never", "slot-backend", backend_env=env_file)
            for _ in range(40):
                try:
                    assert driver.execute(phase, full) == {"compatible": True, "policy": expected_policy}
                    break
                except DeployError as error:
                    if "not ready" not in str(error) and "Protected command failed" not in str(error):
                        raise
                    time.sleep(2)
            else:
                raise AssertionError("Managed candidate did not become ready")
            with tempfile.TemporaryDirectory(dir=root, prefix="fixture-smoke-") as scratch:
                driver.work = Path(scratch)
                backend = deployment.compose(target, "ps", "-q", "slot-backend", capture=True).strip()
                body, status = driver.http(backend, "/api/health/ready").rsplit(b"\n", 1)
                mode = "LEGACY" if expected_policy == "normal" else "CLOSED"
                assert status == b"200" and json.loads(body)["signupPolicy"].startswith(f"auth-next-02:{mode}:false:")
        deployment.compose(target, "stop")
        if version == 36:
            journal("traffic-ready")
            assert driver.execute("refence-writers", {"plan": plan, "baseline": baseline}) == {
                "writes": "blocked", "workers": "drained"}
            assert query("SELECT account_locked FROM mysql.user WHERE User='ops_runtime'") == b"Y\n"
            assert len(driver.history(query)) == 36
            print("PASS: MySQL writer refenced after DDL without restoring old Flyway history", flush=True)
        replace(directory / "reconciliation-current.json", driver.policy_path.read_bytes())
        (state / "proxy" / "maintenance.flag").unlink()
        old, files, previous = current, target_files, target
    assert query("SELECT id,label,memo FROM OPS_FIXTURE_LOG") == b"7\tready\tfixture\n"
    assert "OPS_FIXTURE_DROP" not in risk_contract.schema(query)["tables"]
    assert env.read_bytes() == normal
    assert retention.expired(Path(settings["storage"]), settings["database"]["uuid"], int(time.time())) == []
    # 권한 변경은 정상 전환이 마무리된 후 합성 호스트에만 삽입한다.
    view_user = query("SELECT DISTINCT DEFINER FROM information_schema.VIEWS WHERE TABLE_SCHEMA=DATABASE()")
    assert set(view_user.splitlines()) == {b"sakezuki_view_definer@localhost", b"sakezuki_catalog_definer@localhost"}
    query("CREATE ROLE 'ops_fixture_view_role'; GRANT 'ops_fixture_view_role' TO 'sakezuki_view_definer'@'localhost';"
          "SET DEFAULT ROLE 'ops_fixture_view_role' TO 'sakezuki_view_definer'@'localhost'")
    enrollment.work = root
    expect_failure(lambda: enrollment.view_authority(active_schema), "VIEW_AUTHORITY_ROLE_PRESENT")
    query("DROP ROLE 'ops_fixture_view_role'")
    query(f"REVOKE SELECT ON `{SCHEMA}`.IMAGE_ASSET FROM 'sakezuki_view_definer'@'localhost'")
    expect_failure(lambda: enrollment.view_authority(active_schema), "VIEW_AUTHORITY_UNEXPECTED_GRANT")
    query(f"GRANT SELECT ON `{SCHEMA}`.IMAGE_ASSET TO 'sakezuki_view_definer'@'localhost'")
    assert enrollment.view_authority(active_schema)
    print("PASS: actual V33 SQL and synthetic V34–V36, automatic daily/fresh backups, approved schema evidence, "
          "constraint and truncation guards, consecutive changes, "
          "affected-data drift, writer recovery and operating environment",
          flush=True)


class FixtureDeployment(Deployment):
    image_name = BACKEND

    def image(self, release, kind):
        return self.image_name

    def trust_store(self, verify=None):
        return super().trust_store(verify or fixture_path)


class FixtureDriver(Driver):
    image_name = BACKEND

    def risk_steps(self, query, metadata, sql, expected, version, flyway, **kwargs):
        def show_diff(baseline, actual):
            for kind in ("tables", "views"):
                for table in sorted(baseline[kind].keys() | actual[kind].keys()):
                    before, after = baseline[kind].get(table), actual[kind].get(table)
                    if before != after:
                        if kind == "tables" and before is not None and after is not None:
                            changes = {key: [before.get(key), after.get(key)] for key in before.keys() | after.keys()
                                       if before.get(key) != after.get(key)}
                        else:
                            changes = [before, after]
                        print(f"Synthetic MySQL metadata difference: {kind} {table} {changes}", flush=True)

        actual = risk_contract.schema(metadata)
        first = self.policy[str(version + 1)]["contract"]
        if risk_contract.schema_digest(actual, first) != first["before"]:
            show_diff(self.expected_schema, actual)
        verify = risk_contract.verify

        def compare(query, source, target, rule, prepared):
            if risk_contract.schema_digest(target, rule) != rule["after"]:
                show_diff(self.expected_versions[rule["after"]], target)
            return verify(query, source, target, rule, prepared)

        with patch("migration_contract.verify", side_effect=compare):
            return super().risk_steps(query, metadata, sql, expected, version, flyway, **kwargs)

    def docker(self, *args, **options):
        try:
            return super().docker(*args, **options)
        except DeployError:
            if args[0] == "start" and args[1] in ("-a", "-ai"):
                info, = json.loads(docker("container", "inspect", args[2]))
                if info["Image"] in (self.config["flyway_image"], self.config["mysql_image"]):
                    # DB 덤프 stdout을 제외하고 합성 CI의 클라이언트 진단만 남긴다.
                    logs = subprocess.run(["docker", "logs", "--tail", "30", args[2]],
                                          capture_output=True, check=False)
                    log = (logs.stdout + logs.stderr if info["Image"] == self.config["flyway_image"]
                           else logs.stderr).decode()
                    for account in self.accounts.values():
                        log = log.replace(account["password"], "[redacted]")
                    print(log, flush=True)
            raise

    def deployment(self):
        deployment = FixtureDeployment(self.root)
        deployment.image_name = self.image_name
        return deployment

    def candidate_image(self, release):
        image, = json.loads(docker("image", "inspect", self.image_name))
        assert image["Config"]["Labels"]["org.opencontainers.image.revision"] == release["sha"]
        return self.image_name


def check_authenticated_history(driver, candidate):
    cookies = SimpleCookie()

    def request(path, *, headers=None, payload=None):
        args = ["--noproxy", "*", "--silent", "--show-error", "--max-time", "8", "--dump-header", "-"]
        for name, value in (headers or {}).items():
            args.extend(("--header", f"{name}: {value}"))
        if cookies:
            args.extend(("--cookie", "; ".join(f"{key}={item.coded_value}" for key, item in cookies.items())))
        data = None
        if payload is not None:
            args.extend(("--header", "Content-Type: application/json", "--data-binary", "@-"))
            data = encoded(payload)
        args.append(f"http://127.0.0.1:8080{path}")
        response = driver.container(f"container:{candidate}", driver.config["http_image"], args,
                                    entrypoint="/usr/bin/curl", timeout=15, data=data)
        raw_headers, body = response.split(b"\r\n\r\n", 1)
        status = int(raw_headers.splitlines()[0].split()[1])
        assert status == 200, (path, status)
        for line in raw_headers.splitlines()[1:]:
            if line.lower().startswith(b"set-cookie:"):
                cookies.load(line.split(b":", 1)[1].decode().strip())
        return json.loads(body)

    def csrf_headers():
        csrf = request("/api/auth/csrf")
        return {csrf["headerName"]: csrf["token"]}

    credentials = {"email": "legacy-history@example.test", "password": "FixturePassword123!"}
    login = request("/api/auth/login", headers=csrf_headers(), payload=credentials)
    refreshed = request("/api/auth/refresh", headers=csrf_headers(), payload={})
    assert login["accessToken"] and refreshed["accessToken"]
    auth = {"Authorization": "Bearer " + refreshed["accessToken"]}
    assert request("/api/user/account", headers=auth)["balance"] == 7
    assert request("/api/user/recommendations/00000000-0000-0000-0000-000000000053", headers=auth) == {"legacy": True}
    assert request("/api/user/account", headers=auth)["balance"] == 7



def tls(root):
    def openssl(*args):
        run(["openssl", *args])

    ca, key = root / "ca.pem", root / "ca.key"
    cert, server_key, csr, ext = (root / name for name in ("server.pem", "server.key", "server.csr", "server.ext"))
    openssl("req", "-new", "-newkey", "rsa:2048", "-x509", "-nodes", "-days", "1", "-subj", "/CN=fixture-ca",
            "-keyout", str(key), "-out", str(ca))
    openssl("req", "-new", "-newkey", "rsa:2048", "-nodes", "-subj", "/CN=driver-source",
            "-keyout", str(server_key), "-out", str(csr))
    ext.write_text("subjectAltName=DNS:driver-source\nextendedKeyUsage=serverAuth\n")
    openssl("x509", "-req", "-in", str(csr), "-CA", str(ca), "-CAkey", str(key), "-CAcreateserial",
            "-days", "1", "-extfile", str(ext), "-out", str(cert))
    ca.chmod(0o644)
    cert.chmod(0o644)
    server_key.chmod(0o644)
    store = root / "trust.p12"
    java = Path(os.environ["JAVA_HOME"])
    run([str(java / "bin/keytool"), "-importcert", "-noprompt", "-alias", "driver-fixture", "-file", str(ca),
         "-storetype", "PKCS12", "-keystore", str(store), "-storepass", "changeit"])
    return ca, cert, server_key, store


def check_candidate_tls(driver, state, env, store, config, target, baseline):
    def probe(current):
        return driver.execute("probe-candidate", {"release": target, "baseline": current})

    assert probe(baseline) == {"tls": "verified"}
    original = store.read_bytes()
    env_bytes = env.read_bytes()
    config_path = state / "config.json"

    def set_store(content):
        replace(store, content)
        config["backend_trust_store"]["sha256"] = hashlib.sha256(content).hexdigest()
        replace(config_path, encoded(config))

    set_store(b"changed after approval")
    expect_failure(lambda: probe(baseline), "TLS configuration changed")
    expect_failure(lambda: probe(baseline | {"preconditions": driver.preconditions()}), "Compose TLS probe failed")
    foreign = store.parent / "untrusted-ca"
    foreign.mkdir()
    _, _, _, other_store = tls(foreign)
    set_store(other_store.read_bytes())
    expect_failure(lambda: probe(baseline | {"preconditions": driver.preconditions()}), "Compose TLS probe failed")
    set_store(original)
    store.unlink()
    expect_failure(lambda: probe(baseline), "trust store is missing")
    set_store(original)
    driver.db["host"] = "wrong-san"
    replace(env, env_bytes.replace(b"driver-source:", b"wrong-san:"))
    expect_failure(lambda: probe(baseline | {"preconditions": driver.preconditions()}), "Compose TLS probe failed")
    driver.db["host"] = "driver-source"
    replace(env, env_bytes)
    assert probe(baseline) == {"tls": "verified"}
    assert len(driver.execute("inspect", {})["history"]) == 25
    assert not (state / "state.json").exists()
    print("PASS: real Compose TLS read-only probe rejects missing, corrupt, changed, untrusted and wrong-SAN trust", flush=True)


def check_reconciliation_types(query):
    values = [
        ("decimal(8,3)", "decimal", "1.200", "1.400"),
        ("decimal(8,3)", "decimal", "1.500", "1.900"),
        ("decimal(8,3)", "decimal", "-1.200", "-1.400"),
        ("float", "float", "1.0000000000000000", "1.00000011920928955078125"),
        ("double", "double", "1.0000000000000000", "1.0000000000000002"),
        ("varchar(32) CHARACTER SET utf8mb4", "varchar", "NULL", "''"),
        ("varchar(32) CHARACTER SET utf8mb4", "varchar", "_utf8mb4'한글日本語'", "_utf8mb4'한글日本'"),
        ("varbinary(32)", "varbinary", "X'00FF00'", "X'00FF01'"),
        ("datetime(6)", "datetime", "'2024-01-01 00:00:00.123456'", "'2024-01-01 00:00:00.123457'"),
        ("timestamp(6)", "timestamp", "'2024-01-01 00:00:00.123456'", "'2024-01-01 00:00:00.123457'"),
    ]
    for definition, kind, left, right in values:
        expr = Driver.reconciliation_value("sample", kind)
        result = query("SET SESSION time_zone='+00:00'; SET NAMES utf8mb4;"
                       f"CREATE TEMPORARY TABLE qa_hash (sample {definition} NULL); "
                       f"INSERT INTO qa_hash VALUES ({left}),({right}),({left}); "
                       f"SELECT SHA2(CAST(JSON_ARRAY({expr}) AS CHAR CHARACTER SET utf8mb4),256) FROM qa_hash"
                       ).splitlines()
        assert len(result) == 3 and result[0] != result[1] and result[0] == result[2], (definition, left, right)
    print("PASS: MySQL type-specific hashes preserve decimals, FLOAT/DOUBLE, null, text, bytes and fractional time", flush=True)


def test(root):
    ca, cert, key, store = tls(root)
    jar = root / "app.jar"
    image_container = docker("create", BACKEND).decode().strip()
    try:
        docker("cp", f"{image_container}:/app/app.jar", str(jar))
    finally:
        docker("rm", "-v", image_container)
    connector = root / "mysql-connector-j.jar"
    with zipfile.ZipFile(jar) as archive:
        path, = [name for name in archive.namelist() if name.startswith("BOOT-INF/lib/mysql-connector-j-")]
        replace(connector, archive.read(path))
    for image in (MYSQL, FLYWAY, HTTP, BACKEND):
        docker("image", "inspect", image)
    network = f"sakezuki-driver-{secrets.token_hex(6)}"
    root_password = "root-" + secrets.token_hex(20)
    with contextlib.ExitStack() as cleanup:
        docker("network", "create", "--internal", network)
        cleanup.callback(docker, "network", "rm", network)
        source = docker("run", "-d", "--pull", "never", "--network", network, "--network-alias", "driver-source", "--network-alias", "wrong-san",
                        "--tmpfs", "/var/lib/mysql", "-e", f"MYSQL_ROOT_PASSWORD={root_password}",
                        "-e", f"MYSQL_DATABASE={SCHEMA}",
                        "-v", f"{ca}:/fixture-ca.pem:ro", "-v", f"{cert}:/fixture-cert.pem:ro",
                        "-v", f"{key}:/fixture-key.pem:ro", MYSQL,
                        "--ssl-ca=/fixture-ca.pem", "--ssl-cert=/fixture-cert.pem", "--ssl-key=/fixture-key.pem",
                        "--event-scheduler=OFF").decode().strip()
        cleanup.callback(docker, "rm", "-fv", source)

        def root_query(sql):
            return docker("exec", "-i", source, "sh", "-ec",
                          'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --batch --skip-column-names -uroot "$1"',
                          "mysql", SCHEMA, data=sql.encode())

        for _ in range(90):
            try:
                uuid, skip = root_query("SELECT @@server_uuid,@@skip_networking").decode().strip().split("\t")
                if skip == "0":
                    break
            except DeployError:
                pass
            time.sleep(1)
        else:
            raise AssertionError("Source fixture did not start")

        accounts = {role: {"user": f"ops_{role}", "host": "%", "password": "fixture-" + secrets.token_hex(20)}
                    for role in ("inspect", "backup", "fence", "runtime", "migrator")}
        grants = {"inspect": "SELECT", "backup": "SELECT, SHOW VIEW", "migrator": "ALL PRIVILEGES",
                  "runtime": "SELECT, INSERT, UPDATE, DELETE", "fence": "SELECT"}
        for role, account in accounts.items():
            user, password = account["user"], account["password"]
            root_query(f"CREATE USER '{user}'@'%' IDENTIFIED BY '{password}' REQUIRE SSL;"
                       f"GRANT {grants[role]} ON `{SCHEMA}`.* TO '{user}'@'%';")
        # 이 역할은 DB 운영 계정과 별개로 MySQL 계정 동결과 세션 읽기에만 사용한다.
        root_query("GRANT CREATE USER,PROCESS ON *.* TO 'ops_fence'@'%';"
                   "GRANT SELECT ON mysql.* TO 'ops_fence'@'%';"
                   "GRANT SELECT ON performance_schema.* TO 'ops_fence'@'%';")

        state, backup = root / "release", root / "backups"
        state.mkdir(0o700)
        backup.mkdir(0o700)
        (state / "migration").mkdir(0o700)
        (state / "proxy").mkdir(0o700)
        sql = state / "migration" / "sql-fixture00"
        sql.mkdir(0o700)
        previous = root / "v18"
        v25 = root / "v25"
        previous.mkdir()
        v25.mkdir()
        revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        def git(*args, binary=False):
            return subprocess.check_output(["git", *args], cwd=ROOT, text=not binary)
        tree = git("rev-parse", f"{revision}:{MIGRATIONS}").strip()
        files = sql_files(git, revision, tree)
        for version, (name, blob, checksum, contents) in files.items():
            replace(sql / name, contents)
            if version <= 18:
                replace(previous / name, contents)
            if version <= 25:
                replace(v25 / name, contents)
        creds, approval, env = (root / name for name in ("roles.json", "key", "back.env"))
        replace(creds, encoded(accounts))
        replace(approval, secrets.token_bytes(32))
        jdbc = (f"jdbc:mysql://driver-source:3306/{SCHEMA}?sslMode=VERIFY_IDENTITY"
                "&trustCertificateKeyStoreUrl=file:/run/mysql-trust.p12&trustCertificateKeyStoreType=PKCS12"
                "&trustCertificateKeyStorePassword=changeit&fallbackToSystemTrustStore=false")
        env_values = {"MYSQL_DATABASE": SCHEMA, "MYSQL_USER": accounts["runtime"]["user"],
                      "MYSQL_PASSWORD": accounts["runtime"]["password"], "SPRING_DATASOURCE_URL": jdbc,
                      "AUTH_SIGNUP_MODE": "CLOSED", "GOOGLE_CLIENT_ID": "synthetic", "GOOGLE_CLIENT_SECRET": "synthetic",
                      "GEMINI_API_KEY": "synthetic", "JWT_SECRET": "0123456789abcdef" * 4,
                      "SAKEZUKI_BLUE_GREEN_ENABLED": "true"}
        replace(env, ("\n".join(f"{k}={v}" for k, v in env_values.items()) + "\n").encode())
        release_config = {"backend_env": str(env), "project_prefix": network, "host": "fixture.invalid",
                          "network": network, "nginx": "unused", "image_prefix": "ghcr.io/ki-sd/sakezuki",
                          "platform": "amd64", "https_port": 443, "drain_seconds": 10,
                          "min_memory_mib": 1, "min_disk_mib": 1,
                          "backend_trust_store": {"path": str(store), "sha256": hashlib.sha256(store.read_bytes()).hexdigest()}}
        replace(state / "config.json", encoded(release_config))
        image_ids = {key: docker("image", "inspect", "--format", "{{.Id}}", name).decode().strip()
                     for key, name in (("mysql_image", MYSQL), ("flyway_image", FLYWAY), ("http_image", HTTP))}
        settings = dict(database={"uuid": uuid, "mysql_version": "8.4.13", "host": "driver-source",
                                  "port": 3306, "schema": SCHEMA},
                        storage=str(backup), deployment=str(state), **image_ids, network=network,
                        image_prefix="ghcr.io/ki-sd/sakezuki", writers=[], extra_writers=[],
                        approval_key=str(approval),
                        credentials=str(creds), tls_ca=str(ca), trust_store=str(store), mysql_connector=str(connector))
        driver = FixtureDriver(settings, verify=fixture_path)
        driver.work = root
        driver.flyway(network, previous, "migrate")
        root_query(SEED)
        # 기존 완료 기록의 소유자를 V18에서 만든 뒤 실제 로그인·세션·크레딧·재열람을 검증한다.
        root_query("""
UPDATE MEMBER SET password='$2a$10$YEwjcldnddmzc1Wx5zFT6OGvRJ.5fMfIFH0GpRn1I5SiodrQVFOBi' WHERE no=99002;
INSERT INTO CREDIT_ACCOUNT(member_no,balance) VALUES(99002,7);
INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch)
VALUES(99002,'fixture-initial','INITIAL',7,7,UNIX_TIMESTAMP());
""")
        driver.flyway(network, v25, "migrate")
        root_query(V25_SEED)
        root_query((Path(__file__).with_name("shared-schema.sql")).read_text())
        baseline = driver.execute("inspect", {})
        old_settings = settings | {"recovery_attestation": str(root / "missing-recovery.json")}
        old_config_driver = FixtureDriver(old_settings, verify=fixture_path)
        assert old_config_driver.preconditions() == baseline["preconditions"]
        assert len(baseline["history"]) == 25
        assert len(Driver.schema_columns(root_query, 25)) == 48
        root_query("CREATE TABLE QA_EXTRA(id INT PRIMARY KEY)")
        expect_failure(lambda: driver.execute("inspect", {}), "Unexpected or missing reconciliation tables")
        root_query("DROP TABLE QA_EXTRA")
        root_query("ALTER TABLE ACCOUNT_SECURITY_RATE ADD COLUMN qa_extra INT")
        expect_failure(lambda: driver.execute("inspect", {}), "Unexpected reconciliation columns")
        root_query("ALTER TABLE ACCOUNT_SECURITY_RATE DROP COLUMN qa_extra")
        driver.work = root
        expect_failure(lambda: driver.mysql("runtime", "CREATE TABLE MUST_NOT_EXIST(id INT)"), "Protected command failed")
        assert root_query("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() "
                          "AND table_name='MUST_NOT_EXIST'").strip() == b"0"
        settings["database"]["uuid"] = "00000000-0000-0000-0000-000000000000"
        expect_failure(lambda: driver.execute("inspect", {}), "identity")
        settings["database"]["uuid"] = uuid
        target = {"slot": "green", "sha": revision, "migration": tree, "generation": 2,
                  "backend": "sha256:" + "a" * 64, "frontend": "sha256:" + "b" * 64}
        check_candidate_tls(driver, state, env, store, release_config, target, baseline)
        check_reconciliation_types(root_query)
        # 정상 보존 만료와 미차감 예약은 허용하되 미만료 스냅샷 소실은 차단한다.
        root_query("""
            INSERT INTO RECOMMEND_REQUEST(id,member_no,idempotency_key,payload_hash,kind,status,created_at_epoch,expires_at_epoch)
            VALUES('00000000-0000-0000-0000-000000000091',99002,UUID(),REPEAT('a',64),'SAKE','COMPLETED',1,2),
                  ('00000000-0000-0000-0000-000000000092',99002,UUID(),REPEAT('a',64),'SAKE','RESERVED',1,NULL);
            """)
        Driver.invariant(root_query)
        root_query("UPDATE RECOMMEND_REQUEST SET expires_at_epoch=UNIX_TIMESTAMP()+3600 "
                   "WHERE id='00000000-0000-0000-0000-000000000091'")
        expect_failure(lambda: Driver.invariant(root_query), "Database domain invariant failed")
        root_query("DELETE FROM RECOMMEND_REQUEST WHERE id IN "
                   "('00000000-0000-0000-0000-000000000091','00000000-0000-0000-0000-000000000092')")

        root_query("INSERT INTO ACCOUNT_SECURITY_RATE(member_no,operation,window_epoch,hits) VALUES(99001,'QA',1,1);")
        root_query("UPDATE SAKE_RECOMMEND_PROFILE SET acidity_min=1.2 ORDER BY sake_no LIMIT 1;")
        pending = pending_migrations({n: files[n] for n in range(1, 26)}, files, baseline["history"])
        request = {"sql": str(sql), "baseline": baseline, "pending": pending, "release": target}
        alter = sql / pending[-1]["file"]
        original = alter.read_bytes()
        replace(alter, original + b"\n-- tampered\n")
        expect_failure(lambda: driver.execute("rehearse", request), "approved Git tree")
        replace(alter, original)
        evidence = driver.execute("rehearse", request)
        assert len(evidence) == 5
        print("PASS: no external recovery file, legacy config compatibility, local backup/restore, V25–V32 and readiness",
              flush=True)

        plan = hashlib.sha256(b"isolated-cutover-plan").hexdigest()
        scope = request | {"plan": plan, "active": {"slot": "blue"}, "evidence": evidence}
        replace(state / "proxy" / "maintenance.flag", b"schema migration\n")
        def journal(name):
            replace(state / "state.json", encoded({"schema_change": {"target": target, "plan": plan, "phase": name}}))

        journal("maintenance")
        expect_failure(lambda: driver.execute("quiesce", scope), "workers are still active")
        assert len(driver.execute("inspect", {})["history"]) == 25
        # 테스트 오퍼레이터가 합성 예약을 정산한 뒤 새 창에서 런타임 잠금을 다시 수행한다.
        root_query("UPDATE RECOMMEND_REQUEST SET status='FAILED' WHERE status='RESERVED';"
                   "ALTER USER 'ops_runtime'@'%' ACCOUNT UNLOCK")
        driver.execute("quiesce", scope)
        journal("final-backup")
        final = driver.execute("final-backup", scope)
        journal("ddl-possibly-applied")
        record = json.loads(driver.evidence_file(plan, "final").read_bytes())
        backup_file = backup / f"{record['name']}.sql"
        with backup_file.open("ab") as stream:
            stream.write(b"\n")
        expect_failure(lambda: driver.execute("migrate", scope | {"final": final}), "Final backup bytes differ")
        assert len(driver.execute("inspect", {})["history"]) == 25
        with backup_file.open("r+b") as stream:
            stream.truncate(backup_file.stat().st_size - 1)
        full = scope | {"final": final}
        for changed, restored in (
            ("UPDATE SAKE_RECOMMEND_PROFILE SET acidity_min=1.4 ORDER BY sake_no LIMIT 1",
             "UPDATE SAKE_RECOMMEND_PROFILE SET acidity_min=1.2 ORDER BY sake_no LIMIT 1"),
            ("UPDATE ACCOUNT_SECURITY_RATE SET hits=2 WHERE operation='QA'",
             "UPDATE ACCOUNT_SECURITY_RATE SET hits=1 WHERE operation='QA'"),
        ):
            root_query(changed)
            expect_failure(lambda: driver.execute("migrate", full), "Protected data changed after final backup")
            assert len(driver.execute("inspect", {})["history"]) == 25
            root_query(restored)
        print("PASS: profile decimal and ACCOUNT_SECURITY_RATE row changes block DDL", flush=True)
        assert driver.execute("migrate", full) == {"validated": True, "reconciled": True}
        journal("staging")
        assert driver.execute("preflight-candidate", full) == {"policy": "approved"}
        deployment = driver.deployment()
        cleanup.callback(deployment.compose, target, "down")
        deployment.compose(target, "up", "-d", "--no-deps", "--pull", "never", "slot-backend")
        candidate = deployment.compose(target, "ps", "-q", "slot-backend", capture=True).strip()
        for _ in range(30):
            try:
                assert driver.execute("check-candidate", full) == {"compatible": True, "policy": "approved"}
                break
            except DeployError as error:
                if "not ready" not in str(error) and "Protected command failed" not in str(error):
                    raise
                time.sleep(2)
        else:
            raise AssertionError("Protected candidate smoke did not succeed")
        check_authenticated_history(driver, candidate)
        assert root_query("SELECT COUNT(*) FROM SAKE_CHANGE_HISTORY") == b"0\n"
        assert "SAKE_IMAGE_CHANGE_JOB" in Driver.schema_columns(root_query, 32)
        assert root_query("SELECT COUNT(*) FROM SAKE_IMAGE_CHANGE_JOB")==b"0\n"
        assert root_query("SELECT COUNT(*) FROM MEMBER WHERE account_class<>'UNCLASSIFIED' OR admin_revision<>0")==b"0\n"

        # 격리 V32에서 만든 정기 백업을 네트워크가 없는 다른 MySQL에 복원한다.
        expect_failure(lambda: retention.execute(driver, "run"), "Transition or recovery")
        replace(state / "state.json", encoded({"active": target}))
        (state / "proxy" / "maintenance.flag").unlink()
        retention.execute(driver, "run")
        daily, = backup.glob("daily-*")
        meta, paths = retention.bundle(daily, daily.name, uuid, int(time.time()))
        driver.work = root
        try:
            _, query, _, _ = driver.restore_mysql(paths[0], meta)
            assert len(driver.history(query)) == 32
            assert query("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=99002").strip() == b"7"
        finally:
            for container in driver.containers.copy():
                driver.remove_container(container)
        print("PASS: V32 scheduled backup and offline MySQL restore", flush=True)
        print("PASS: writer and backup gates, migration, login, session refresh, unchanged credit and recommendation replay")
        def client(user, sql):
            return docker("exec", "-i", source, "mysql", "--batch", "--skip-column-names",
                          "-u" + user, SCHEMA, data=sql.encode())

        check_ops05d(driver, root_query, client)
        views, tables, dependencies = installer.verify_views(root_query, view_authority)
        with tempfile.TemporaryDirectory(dir=root, prefix="ops05d-independent-") as scratch:
            driver.work = Path(scratch)
            with patch.object(installer, "git_read", side_effect=git):
                replay = installer.independent_replay(driver, view_authority, driver.history(root_query),
                                                       views, tables, dependencies, revision)
                assert len(replay) == 64
        assert not driver.containers
        print("PASS: independent V1–V32 Flyway replay and normalized view evidence", flush=True)
        managed_cutovers(root, settings, release_config, env, sql, cleanup, revision, root_query, jar)


if __name__ == "__main__":
    os.umask(0o077)
    with tempfile.TemporaryDirectory(prefix="sakezuki-driver-it-") as directory:
        test(Path(directory))
