"""Run the schema driver against disposable MySQL containers and a real backend JAR."""
import contextlib
import hashlib
from http.cookies import SimpleCookie
import json
import os
from pathlib import Path
import secrets
import stat
import subprocess
import tempfile
import time
import zipfile

from migration import MIGRATIONS, encoded, pending_migrations, sql_files
from migration_driver import Driver, DeployError, run
from release import replace
from test_v18_cutover import ROOT, SCHEMA, SEED, V25_SEED

MYSQL = "mysql:8.4.13"
FLYWAY = "flyway/flyway:12.4.0"
HTTP = "curlimages/curl:8.14.1"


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


class FixtureDriver(Driver):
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

    def candidate_image(self, release):
        return self.config["flyway_image"]

    def start_backend(self, network, env_file, labels=()):
        jar, = (ROOT / "backend/build/libs").glob("backend-*.jar")
        candidate = self.create(network, self.config["flyway_image"],
                                ["-jar", "/app.jar", "--spring.config.import="],
                                entrypoint="/opt/java/openjdk/bin/java",
                                mounts=((jar, "/app.jar"), (self.trust, "/run/mysql-trust.p12")),
                                options=("--env-file", str(env_file), "--memory", "1100m", *labels), owned=not labels)
        self.docker("start", candidate)
        return candidate

    def start_isolated_candidate(self, database, image, env_file):
        return self.start_backend(f"container:{database}", env_file)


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


def test(root):
    ca, cert, key, store = tls(root)
    jar, = (ROOT / "backend/build/libs").glob("backend-*.jar")
    connector = root / "mysql-connector-j.jar"
    with zipfile.ZipFile(jar) as archive:
        path, = [name for name in archive.namelist() if name.startswith("BOOT-INF/lib/mysql-connector-j-")]
        replace(connector, archive.read(path))
    for image in (MYSQL, FLYWAY, HTTP):
        docker("image", "inspect", image)
    network = f"sakezuki-driver-{secrets.token_hex(6)}"
    root_password = "root-" + secrets.token_hex(20)
    with contextlib.ExitStack() as cleanup:
        docker("network", "create", "--internal", network)
        cleanup.callback(docker, "network", "rm", network)
        source = docker("run", "-d", "--pull", "never", "--network", network, "--network-alias", "driver-source",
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
        creds, approval, recovery, env = (root / name for name in ("roles.json", "key", "recovery.json", "back.env"))
        replace(creds, encoded(accounts))
        replace(approval, secrets.token_bytes(32))
        replace(recovery, encoded({"database": uuid, "expires": int(time.time()) + 1800,
                                   **{name: "0" * 64 for name in ("independent_store", "withdrawal_replay", "rights_replay")}}))
        jdbc = (f"jdbc:mysql://driver-source:3306/{SCHEMA}?sslMode=VERIFY_IDENTITY"
                "&trustCertificateKeyStoreUrl=file:/run/mysql-trust.p12&trustCertificateKeyStoreType=PKCS12"
                "&trustCertificateKeyStorePassword=changeit&fallbackToSystemTrustStore=false")
        env_values = {"MYSQL_DATABASE": SCHEMA, "MYSQL_USER": accounts["runtime"]["user"],
                      "MYSQL_PASSWORD": accounts["runtime"]["password"], "SPRING_DATASOURCE_URL": jdbc,
                      "AUTH_SIGNUP_MODE": "CLOSED", "GOOGLE_CLIENT_ID": "synthetic", "GOOGLE_CLIENT_SECRET": "synthetic",
                      "GEMINI_API_KEY": "synthetic", "JWT_SECRET": "0123456789abcdef" * 4,
                      "SAKEZUKI_BLUE_GREEN_ENABLED": "true"}
        replace(env, ("\n".join(f"{k}={v}" for k, v in env_values.items()) + "\n").encode())
        replace(state / "config.json", encoded({"backend_env": str(env), "project_prefix": network}))
        image_ids = {key: docker("image", "inspect", "--format", "{{.Id}}", name).decode().strip()
                     for key, name in (("mysql_image", MYSQL), ("flyway_image", FLYWAY), ("http_image", HTTP))}
        settings = dict(database={"uuid": uuid, "mysql_version": "8.4.13", "host": "driver-source",
                                  "port": 3306, "schema": SCHEMA},
                        storage=str(backup), deployment=str(state), **image_ids, network=network,
                        image_prefix="ghcr.io/ki-sd/sakezuki", writers=[], extra_writers=[],
                        recovery_attestation=str(recovery), approval_key=str(approval),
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
        assert len(baseline["history"]) == 25
        driver.work = root
        expect_failure(lambda: driver.mysql("runtime", "CREATE TABLE MUST_NOT_EXIST(id INT)"), "Protected command failed")
        assert root_query("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() "
                          "AND table_name='MUST_NOT_EXIST'").strip() == b"0"
        settings["database"]["uuid"] = "00000000-0000-0000-0000-000000000000"
        expect_failure(lambda: driver.execute("inspect", {}), "identity")
        settings["database"]["uuid"] = uuid
        target = {"slot": "green", "sha": revision, "migration": tree, "generation": 2,
                  "backend": "sha256:" + "a" * 64, "frontend": "sha256:" + "b" * 64}
        pending = pending_migrations({n: files[n] for n in range(1, 26)}, files, baseline["history"])
        request = {"sql": str(sql), "baseline": baseline, "pending": pending, "release": target}
        alter = sql / pending[-1]["file"]
        original = alter.read_bytes()
        replace(alter, original + b"\n-- tampered\n")
        expect_failure(lambda: driver.execute("rehearse", request), "approved Git tree")
        replace(alter, original)
        evidence = driver.execute("rehearse", request)
        assert len(evidence) == 5
        print("PASS: live driver TLS inspection, isolated backup/restore, V25–V29 data and backend readiness", flush=True)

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
        assert driver.execute("migrate", full) == {"validated": True, "reconciled": True}
        journal("staging")
        assert driver.execute("preflight-candidate", full) == {"policy": "approved"}
        driver.work = root
        candidate = driver.start_backend(network, env, labels=("--label", f"com.docker.compose.project={network}-green",
                                                                 "--label", "com.docker.compose.service=slot-backend"))
        cleanup.callback(docker, "rm", "-fv", candidate)
        # 후보는 제어부가 소유한 배포 컨테이너를 흉내 낸다. 드라이버 임시 컨테이너 label과 분리한다.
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
        print("PASS: writer and backup gates, migration, login, session refresh, unchanged credit and recommendation replay")


if __name__ == "__main__":
    os.umask(0o077)
    with tempfile.TemporaryDirectory(prefix="sakezuki-driver-it-") as directory:
        test(Path(directory))
