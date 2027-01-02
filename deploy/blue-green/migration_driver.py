"""OCI schema driver. Its installed entry point accepts a phase and one JSON request."""
import contextlib
import fcntl
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import zlib
from urllib.parse import parse_qs, urlsplit

import migration_contract as risk_contract

from migration import (BASE_VERSION, DISABLED, FILENAME, HEX256, IDENTITY, RECOVERABLE, SQL_NAME,
                       encoded, fingerprint, literal_env, pending_migrations, protected, release_policy)
from release import DIGEST, HERE, SHA, DeployError, Deployment, replace, require

CONFIG = Path("/etc/sakezuki/migration/driver.json")
PHASES = ("inspect", "probe-candidate", "rehearse", "quiesce", "final-backup", "migrate",
          "preflight-candidate", "check-candidate", "check-normal-candidate", "restore-writers", "refence-writers",
          "baseline-evidence", "enroll-baseline")
NAME = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}")
ACCOUNT_HOST = re.compile(r"[a-zA-Z0-9%_.:-]{1,255}")
HISTORY = ("SELECT installed_rank,version,script,checksum,success "
           "FROM flyway_schema_history ORDER BY installed_rank")
SCHEMA_MANIFEST = HERE / "reconciliation-schema.json"
TEXT_TYPES = {"char", "varchar", "tinytext", "text", "mediumtext", "longtext", "enum", "set",
              "binary", "varbinary", "tinyblob", "blob", "mediumblob", "longblob", "bit"}
EXACT_TYPES = {"decimal", "tinyint", "smallint", "mediumint", "int", "bigint",
               "date", "datetime", "timestamp", "time", "year"}
COMPOSE_OVERRIDES = {"MYSQL_HOST", "MYSQL_PORT", "FORWARD_HEADERS_STRATEGY", "AUTH_FRONTEND_URL",
                     "GOOGLE_REDIRECT_URI", "AUTH_SECURE_COOKIES", "SAKEZUKI_BLUE_GREEN_ENABLED",
                     "SPRING_FLYWAY_ENABLED", "JDK_JAVA_OPTIONS", "SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE",
                     "SPRING_DATASOURCE_HIKARI_CONNECTION_TIMEOUT"}
ROLES = ("inspect", "backup", "fence", "migrator", "runtime")


# 운영과 격리 복원에서 동일한 직접 권한을 사용한다.
VIEW_DEFINER = "sakezuki_view_definer"
CATALOG_DEFINER = "sakezuki_catalog_definer"
DEFINER_HOST = "localhost"
VIEW_DEPENDENCIES = {
    "IMAGE_CURRENT_PUBLIC_GRANT": {"IMAGE_ASSET", "IMAGE_RIGHTS_EVENT", "UGC_IMAGE_STOP"},
    "IMAGE_DELIVERY_CANDIDATE": {"IMAGE_ASSET", "IMAGE_CURRENT_PUBLIC_GRANT", "IMAGE_OBJECT"},
    "PUBLIC_SAKE_IMAGE": {"IMAGE_DELIVERY_CANDIDATE", "SAKE_IMAGE", "UGC_IMAGE_STOP"},
    "UGC_VERIFIED_STAGING": {"IMAGE_ASSET", "IMAGE_OBJECT", "IMAGE_RIGHTS_EVENT", "UGC_IMAGE_STOP"},
    "CATALOG_MIGRATION_ASSET": {"CATALOG_IMAGE_JOB", "IMAGE_ASSET"},
    "CATALOG_MIGRATION_OBJECT": {"CATALOG_IMAGE_JOB", "IMAGE_OBJECT"},
}
VIEW_OWNERS = {view: CATALOG_DEFINER if view.startswith("CATALOG_MIGRATION_") else VIEW_DEFINER
               for view in VIEW_DEPENDENCIES}
DEFINER_WRITES = {
    ("IMAGE_ASSET", "INSERT"): (
        "id source_type evidence_ref original_mime original_bytes original_width original_height original_sha256 "
        "transformed_mime transformed_bytes transformed_width transformed_height transformed_sha256 transform_version"
    ).split(),
    ("IMAGE_OBJECT", "INSERT"): "asset_id storage_area object_key object_version".split(),
    ("IMAGE_OBJECT", "UPDATE"): "storage_state stored_bytes stored_sha256 verified_at attempt failure_code".split(),
}


def definer_account(user):
    require(user in VIEW_OWNERS.values(), "Unknown dedicated view principal")
    return f"'{user}'@'{DEFINER_HOST}'"


def definer_grants(user):
    definer_account(user)
    privileges = {(obj, "SELECT", "") for view, dependencies in VIEW_DEPENDENCIES.items()
                  if VIEW_OWNERS[view] == user for obj in dependencies}
    if user == CATALOG_DEFINER:
        privileges.update((obj, verb, column) for (obj, verb), columns in DEFINER_WRITES.items()
                          for column in columns)
    return privileges


def definer_grant_statements(schema, user):
    objects = {}
    for obj, verb, column in sorted(definer_grants(user)):
        objects.setdefault((obj, verb), []).append(column)
    for (obj, verb), columns in objects.items():
        suffix = "" if columns == [""] else " (" + ", ".join(map(risk_contract.qname, columns)) + ")"
        yield f"GRANT {verb}{suffix} ON {risk_contract.qname(schema)}.{risk_contract.qname(obj)} TO {definer_account(user)}"


def check_dedicated_definer(query, schema, user):
    account = definer_account(user)
    require(query(f"SELECT Host,account_locked FROM mysql.user WHERE User='{user}' ORDER BY Host")
            == f"{DEFINER_HOST}\tY\n".encode(), "VIEW_AUTHORITY_ACCOUNT_INVALID")
    require(query(f"SELECT COUNT(*) FROM mysql.default_roles WHERE `USER`='{user}'") == b"0\n" and
            query(f"SELECT COUNT(*) FROM mysql.role_edges WHERE TO_USER='{user}'") == b"0\n",
            "VIEW_AUTHORITY_ROLE_PRESENT")
    actual = set()
    usage = f"GRANT USAGE ON *.* TO `{user}`@`{DEFINER_HOST}`"
    for grant in query(f"SHOW GRANTS FOR {account}").decode().splitlines():
        if grant == usage:
            continue
        row = re.fullmatch(rf"GRANT (.+) ON `{re.escape(schema)}`\.`([A-Za-z0-9_]+)` "
                           rf"TO `{user}`@`{DEFINER_HOST}`", grant)
        require(row, "VIEW_AUTHORITY_UNEXPECTED_GRANT")
        terms = re.split(r", (?![^()]*\))", row[1])
        for term in terms:
            privilege = re.fullmatch(r"(SELECT|INSERT|UPDATE)(?: \((`[A-Za-z0-9_]+`(?:, `[A-Za-z0-9_]+`)*)\))?", term)
            require(privilege, "VIEW_AUTHORITY_UNEXPECTED_GRANT")
            columns = re.findall(r"`([A-Za-z0-9_]+)`", privilege[2] or "") or [""]
            actual.update((row[2], privilege[1], column) for column in columns)
    require(actual == definer_grants(user), "VIEW_AUTHORITY_UNEXPECTED_GRANT")
    return sorted(actual)


def sha_file(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def bounded_json(stream, limit=65536):
    from github_gate import unique_object

    raw = stream.read(limit + 1)
    require(len(raw) <= limit, "Input exceeds size limit")
    data = json.loads(raw, object_pairs_hook=unique_object)
    require(isinstance(data, dict), "Expected a JSON object")
    return data


def read_json(path):
    with path.open("rb") as stream:
        return bounded_json(stream)


def exact(value, keys):
    require(isinstance(value, dict) and value.keys() == set(keys.split()), "Unexpected driver fields")


def identifier(value, pattern=NAME):
    require(isinstance(value, str) and pattern.fullmatch(value), "Invalid driver identifier")
    return value


def private(directory):
    require(directory.is_dir() and not directory.is_symlink() and directory.stat().st_uid == os.geteuid() and
            not directory.stat().st_mode & 0o077, "Driver state directory must be private")
    return directory


def stop_on_signal(signum, frame):
    raise InterruptedError("Migration driver interrupted")


def run(arguments, *, stdin=None, data=None, stdout=subprocess.PIPE, timeout=90):
    # 하위 CLI를 독립 프로세스 그룹으로 관리하고 명령·비밀·SQL 오류 원문은 출력하지 않는다.
    env = {"PATH": "/usr/bin:/bin", "HOME": "/root", "LANG": "C.UTF-8"}
    child = subprocess.Popen(arguments, stdin=subprocess.PIPE if data is not None else (stdin or subprocess.DEVNULL),
                             stdout=stdout, stderr=subprocess.DEVNULL, start_new_session=True, env=env)
    try:
        output, _ = child.communicate(data, timeout=timeout)
    except BaseException:
        with contextlib.suppress(ProcessLookupError):
            os.killpg(child.pid, signal.SIGKILL)
        child.communicate()
        raise
    require(child.returncode == 0, f"Protected command failed (exit {child.returncode})")
    return output


def scoped_grants(output, schema, *, runtime=False, backup=False, migrator=False):
    # 역할·동적 권한·위임 및 전역 권한은 허용하지 않는다. 런타임은 기존 DML만 허용한다.
    allowed = {"SELECT"}
    if runtime:
        allowed |= {"INSERT", "UPDATE", "DELETE"}
    if backup:
        allowed.add("SHOW VIEW")
    if migrator:
        allowed |= {"ALL PRIVILEGES", "INSERT", "UPDATE", "DELETE", "ALTER", "CREATE", "DROP",
                    "INDEX", "REFERENCES", "CREATE VIEW", "SHOW VIEW", "CREATE TEMPORARY TABLES"}
    for row in output.decode().splitlines():
        match = re.fullmatch(r"GRANT ([A-Z ,]+) ON (.+) TO `[^`]+`@`[^`]+`", row)
        require(match, "Unapproved database grant form")
        privileges = set(match[1].split(", "))
        if privileges == {"USAGE"} and match[2] == "*.*":
            continue
        require(privileges <= allowed and
                (match[2] == f"`{schema}`.*" or
                 re.fullmatch(rf"`{re.escape(schema)}`\.`[A-Za-z0-9_]+`", match[2])),
                "Unapproved database privilege")


class Driver:
    def __init__(self, config, verify=protected, *, managed=False):
        self.verify = verify
        config = config.copy()
        # 기존 설정 키는 허용하되 외부 복구 증적은 전환 계획에 사용하지 않는다.
        config.pop("recovery_attestation", None)
        self.config = config
        exact(config, "database storage deployment mysql_image flyway_image http_image image_prefix network "
                      "writers extra_writers approval_key credentials tls_ca trust_store mysql_connector")
        db = config["database"]
        exact(db, "host port schema uuid mysql_version")
        self.db = db
        identifier(db["host"])
        identifier(db["schema"], SQL_NAME)
        identifier(db["uuid"], IDENTITY)
        identifier(db["mysql_version"], re.compile(r"8\.4\.\d+"))
        require(type(db["port"]) is int and 0 < db["port"] < 65536, "Invalid database port")
        self.storage = self.path("storage", directory=True)
        self.root = self.path("deployment", directory=True)
        self.scratch_root = private(verify(self.root / "migration", directory=True))
        self.managed = managed
        self.normal_env = self.scratch_root / "backend.normal.env"
        self.cutover_env = self.scratch_root / "backend.cutover.env"
        self.policy_path = self.scratch_root / ("reconciliation-candidate.json" if managed else "reconciliation-current.json")
        self.policy = (release_policy(verify(self.policy_path).read_bytes())
                       if managed or os.path.lexists(self.policy_path) else {})
        private(self.storage)
        identifier(config["network"])
        identifier(config["image_prefix"], re.compile(r"ghcr\.io/[a-z0-9._/-]+"))
        for name in ("mysql_image", "flyway_image", "http_image"):
            identifier(config[name], DIGEST)
        for name in ("writers", "extra_writers"):
            require(isinstance(config[name], list) and len(set(config[name])) == len(config[name]),
                    "Expected a unique writer list")
            for item in config[name]:
                identifier(item)
        self.ca = self.path("tls_ca")
        self.trust = self.path("trust_store")
        self.connector = self.path("mysql_connector")
        self.approval_key = self.path("approval_key", secret=True)
        self.credentials = self.path("credentials", secret=True)
        self.accounts = read_json(self.credentials)
        exact(self.accounts, "inspect backup fence migrator runtime")
        for value in self.accounts.values():
            exact(value, "user host password")
            identifier(value["user"], SQL_NAME)
            identifier(value["host"], ACCOUNT_HOST)
            # 제한된 문자 집합은 MySQL 옵션 파일·Flyway TOML 보간 및 SQL 인용을 고정한다.
            require(re.fullmatch(r"[A-Za-z0-9._~!+-]{20,128}", value["password"]), "Invalid protected credential")
        users = [value["user"] for value in self.accounts.values()]
        require(len(set(users)) == len(ROLES), "Database roles must use distinct accounts")
        require(not set(users) & set(config["extra_writers"]), "Extra writers overlap driver roles")
        for user in config["extra_writers"]:
            identifier(user, SQL_NAME)
        self.owner = secrets.token_hex(12)
        self.label = "io.sakezuki.schema-driver"
        self.containers = []

    def path(self, name, **kwargs):
        path = Path(self.config[name])
        require(path.is_absolute() and ".." not in path.parts, "Expected an absolute protected path")
        return self.verify(path, **kwargs)

    def preconditions(self):
        # 공개 계획에는 고엔트로피 호스트 키로 봉인한 설정 요약만 전달한다.
        key = self.approval_key.read_bytes()
        require(len(key) >= 32, "Migration approval key is too short")
        release_config = self.verify(self.root / "config.json")
        backend_env = self.verify(Path(read_json(release_config)["backend_env"]))
        inputs = [sha_file(self.verify(path)) for path in (self.credentials, self.ca, self.trust, self.connector,
                                             release_config, backend_env, Path(__file__).resolve(),
                                             HERE / 'slot.yaml', HERE / 'slot-tls.yaml', HERE / 'release.py',
                                             HERE / 'migration.py', HERE / 'migration_contract.py', HERE / 'retention.py',
                                             SCHEMA_MANIFEST)]
        if self.managed:
            inputs += [sha_file(self.verify(path)) for path in (self.normal_env, self.cutover_env, self.policy_path)]
        return hmac.digest(key, encoded([self.config, inputs]), "sha256").hex()

    def docker(self, *args, **options):
        return run(["docker", *args], **options)

    def create(self, network, image, args, *, mounts=(), options=(), entrypoint=None, owned=True):
        argv = ["create", "--pull", "never", "-i", "--network", network, *options]
        if owned:
            argv += ["--label", f"{self.label}={self.owner}"]
        for src, target in mounts:
            require("," not in str(src), "Unsupported mount path")
            argv += ["--mount", f"type=bind,src={src},dst={target},readonly"]
        if entrypoint:
            argv += ["--entrypoint", entrypoint]
        container = self.docker(*argv, image, *args).decode().strip()
        identifier(container, HEX256)
        if owned:
            self.containers.append(container)
        return container

    def remove_container(self, container):
        self.docker("rm", "-fv", container, timeout=30)
        self.containers.remove(container)

    def container(self, network, image, args, *, mounts=(), entrypoint=None, timeout=90, **streams):
        # SQL 덤프와 조회 결과가 임시 DB 클라이언트의 Docker 로그에 복제되지 않도록 한다.
        hardened = ("--cap-drop", "ALL", "--cap-add", "DAC_OVERRIDE", "--security-opt", "no-new-privileges", "--memory", "512m", "--cpus", "1")
        if image == self.config["mysql_image"]:
            hardened += ("--log-driver", "none")
        container = self.create(network, image, args, mounts=mounts, options=hardened, entrypoint=entrypoint)
        try:
            attach = "-ai" if streams.get("data") is not None or streams.get("stdin") is not None else "-a"
            return self.docker("start", attach, container, timeout=timeout, **streams)
        finally:
            self.remove_container(container)

    def option_file(self, name, contents):
        path = self.work / name
        replace(path, contents.encode())
        return path

    def mysql(self, role, sql=None, *, dump=False, stdout=subprocess.PIPE):
        account = self.accounts[role]
        cnf = self.option_file(f"{role}.cnf", "[client]\n" + "\n".join((
            f"host={self.db['host']}", f"port={self.db['port']}", f"user={account['user']}",
            f'password="{account["password"]}"', "ssl-mode=VERIFY_IDENTITY", "ssl-ca=/run/db-ca.pem",
            "protocol=TCP", "")))
        mounts = ((cnf, "/run/client.cnf"), (self.ca, "/run/db-ca.pem"))
        args = (["--single-transaction", "--quick", "--skip-lock-tables", "--no-tablespaces",
                 "--set-gtid-purged=OFF", "--skip-triggers", "--hex-blob"] if dump else
                ["--connect-timeout=5", "--batch", "--skip-column-names", "--default-character-set=utf8mb4"])
        return self.container(
            self.config["network"], self.config["mysql_image"],
            ["630" if dump else "85", "/usr/bin/mysqldump" if dump else "/usr/bin/mysql",
             "--defaults-file=/run/client.cnf", *args, self.db["schema"]],
            mounts=mounts, entrypoint="/usr/bin/timeout", timeout=650 if dump else 100,
            data=sql.encode() if sql else None, stdout=stdout)

    @staticmethod
    def history(query):
        rows = []
        for line in query(HISTORY).decode().splitlines():
            rank, version, script, checksum, success = line.split("\t")
            rows.append([int(rank), version, script, int(checksum), int(success)])
        require(rows and all(rank == n and version == str(n) and row_success == 1
                             for n, (rank, version, _, _, row_success) in enumerate(rows, 1)),
                "Flyway history is empty or includes invalid rows")
        return rows

    def db_identity(self, role):
        rows = self.mysql(role, "SELECT @@server_uuid,VERSION(),DATABASE(),CURRENT_USER();"
                               "SHOW SESSION STATUS LIKE 'Ssl_cipher';").decode().splitlines()
        account = self.accounts[role]
        uuid, version, schema, user = rows[0].split("\t")
        require((uuid, version, schema, user) == (self.db["uuid"], self.db["mysql_version"], self.db["schema"],
                                                  f"{account['user']}@{account['host']}") and
                len(rows) == 2 and rows[1].startswith("Ssl_cipher\t") and bool(rows[1].split("\t")[1]),
                "Database identity, role or TLS differs from approved configuration")
        return uuid

    def flyway(self, network, sql, phase, *, url=None, credentials=None, seconds=630):
        require(phase in ("info", "validate", "migrate"), "Unexpected Flyway command")
        account = credentials or self.accounts["migrator"]
        if not url:
            self.db_identity("migrator")
            url = (f"jdbc:mysql://{self.db['host']}:{self.db['port']}/{self.db['schema']}"
                   "?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:/run/mysql-trust.p12"
                   "&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword=changeit"
                   "&fallbackToSystemTrustStore=false")
        config = self.option_file("flyway.conf", "\n".join((
            f"flyway.url={url}", f"flyway.user={account['user']}", f"flyway.password={account['password']}",
            "flyway.driver=com.mysql.cj.jdbc.Driver", "flyway.cleanDisabled=true", "flyway.validateOnMigrate=true", "flyway.baselineOnMigrate=false",
            "flyway.outOfOrder=false", "flyway.connectRetries=0", "flyway.placeholderReplacement=false",
            "flyway.createSchemas=false", "flyway.locations=filesystem:/run/migration-sql", "")))
        mounts = ((sql, "/run/migration-sql"), (config, "/run/sakezuki.conf"), (self.trust, "/run/mysql-trust.p12"),
                  (self.connector, "/flyway/drivers/sakezuki-mysql-connector.jar"))
        return self.container(network, self.config["flyway_image"],
                              [str(seconds), "/flyway/flyway", "-configFiles=/run/sakezuki.conf", "-outputType=json", phase],
                              mounts=mounts, entrypoint="/usr/bin/timeout", timeout=seconds + 20)

    def inspect(self):
        self.candidate_config(normal=not self.managed and self.deployment().config.get("managed_schema_cutover"))
        if self.managed:
            self.candidate_config(normal=True)
        database = self.db_identity("inspect")
        for role in ("backup", "fence", "migrator"):
            self.db_identity(role)
        scoped_grants(self.mysql("inspect", "SHOW GRANTS"), self.db["schema"])
        scoped_grants(self.mysql("backup", "SHOW GRANTS"), self.db["schema"], backup=True)
        self.check_runtime_grants()
        scoped_grants(self.mysql("migrator", "SHOW GRANTS"), self.db["schema"], migrator=True)
        require(self.docker("image", "inspect", "--format", '{{index .Config.Labels "org.opencontainers.image.version"}}',
                            self.config["flyway_image"]).strip() == b"12.4.0" and
                self.docker("image", "inspect", "--format", "{{.Id}}", self.config["mysql_image"]).strip() ==
                self.config["mysql_image"].encode(), "Client images do not match the installed contract")
        query = lambda q: self.mysql("inspect", q)
        history = self.history(query)
        self.schema_columns(query, len(history), self.policy)
        if len(history) > BASE_VERSION:
            schema = risk_contract.schema(lambda sql: self.mysql("backup", sql))
            rule = self.policy[str(len(history))]["contract"]
            require(risk_contract.schema_digest(schema, rule) == rule["after"],
                    "Unexpected deployed schema metadata")
        if self.anchored(len(history)):
            self.check_anchor(history, schema if len(history) > BASE_VERSION else None)
        return {"database": database, "history": history, "preconditions": self.preconditions()}

    def anchored(self, version):
        return any(self.policy.get(str(number), {}).get("contract", {}).get("schema") == risk_contract.TABLE_SCHEMA
                   for number in (version, version + 1))

    def view_authority(self, schema):
        read = lambda sql: self.mysql("backup", "START TRANSACTION READ ONLY; " + sql + "; ROLLBACK;")
        fence = lambda sql: self.mysql("fence", "START TRANSACTION READ ONLY; " + sql + "; ROLLBACK;")
        raw = read("SELECT HEX(JSON_ARRAY(VIEW_NAME,TABLE_SCHEMA,TABLE_NAME)) FROM information_schema.VIEW_TABLE_USAGE "
                   "WHERE VIEW_SCHEMA=DATABASE() ORDER BY VIEW_NAME,TABLE_SCHEMA,TABLE_NAME")
        dependencies = [json.loads(bytes.fromhex(line.decode())) for line in raw.splitlines()]
        require({item[0] for item in dependencies} == schema["views"].keys() and
                all(item[1] == self.db["schema"] and item[2] in schema["views"].keys() | schema["tables"].keys()
                    for item in dependencies), "Unverified view dependencies")
        # 설치된 MySQL에서 제공하는 기존 backup 루틴 검사를 공유한다. 스키마 밖 EXECUTE는 grants 검증에서 차단된다.
        require(fence("SELECT COUNT(*) FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA=DATABASE()") == b"0\n"
                and fence("SELECT @@GLOBAL.mandatory_roles").strip() == b"", "Unsupported view routines or mandatory roles")
        authorities = {}
        dedicated = any(values[3].split("@", 1)[0] in VIEW_OWNERS.values()
                        for values in schema["views"].values())
        if dedicated:
            require({view: values[3] for view, values in schema["views"].items()} ==
                    {view: f"{user}@{DEFINER_HOST}" for view, user in VIEW_OWNERS.items()},
                    "VIEW_AUTHORITY_OWNER_DRIFT")
            require({(view, obj) for view, _, obj in dependencies} ==
                    {(view, obj) for view, objects in VIEW_DEPENDENCIES.items() for obj in objects},
                    "VIEW_AUTHORITY_DEPENDENCY_DRIFT")
        definitions = {}
        for view, values in sorted(schema["views"].items()):
            require(values[2] == "DEFINER", "Unsupported view security mode")
            user, host = values[3].split("@", 1)
            identifier(user, SQL_NAME)
            identifier(host, ACCOUNT_HOST)
            require(user not in {self.accounts["runtime"]["user"], *self.config["extra_writers"]},
                    "VIEW_AUTHORITY_FENCED_DEFINER: A fenced application writer owns a view")
            definer = f"'{user}'@'{host}'"
            if dedicated and definer not in authorities:
                authorities[definer] = check_dedicated_definer(fence, self.db["schema"], user)
            elif definer not in authorities:
                account = fence(f"SELECT account_locked FROM mysql.user WHERE User='{user}' AND Host='{host}'")
                require(account in (b"Y\n", b"N\n") and fence(
                    f"SELECT COUNT(*) FROM mysql.default_roles WHERE `USER`='{user}' AND `HOST`='{host}'") == b"0\n",
                    "Absent definer or unsupported default roles")
                grants = fence(f"SHOW GRANTS FOR {definer}")
                require(grants, "Missing definer grants")
                # 역할·전역 SELECT·부분 REVOKE는 기존 grants 허용 목록에서 차단된다.
                scoped_grants(grants, self.db["schema"], migrator=True)
                authorities[definer] = [account.decode().strip(), sorted(grants.decode().splitlines())]
            require(not read(f"SELECT 1 FROM {risk_contract.qname(view)} LIMIT 0"), "View privilege check failed")
            if dedicated:
                definitions[view] = hashlib.sha256(read(f"SHOW CREATE VIEW {risk_contract.qname(view)}")).hexdigest()
        return fingerprint([dependencies, authorities, definitions] if dedicated else [dependencies, authorities])

    def anchor_path(self, history):
        return self.scratch_root / f"baseline-{fingerprint(history)}.json"

    def anchor_proof(self, history, schema=None):
        for role in ("backup", "fence"):
            self.db_identity(role)
        if schema is None:
            schema = risk_contract.schema(lambda sql: self.mysql("backup", sql))
        return {"database": self.db["uuid"], "history": fingerprint(history), "schema": fingerprint(schema),
                "tables": fingerprint(schema["tables"]), "view_authority": self.view_authority(schema)}

    def anchor_mac(self, receipt):
        key = self.approval_key.read_bytes()
        require(len(key) >= 32, "Migration approval key is too short")
        return hmac.digest(key, encoded(["schema-baseline-v1", receipt]), "sha256").hex()

    def store_anchor(self, history, proof):
        path = self.anchor_path(history)
        if os.path.lexists(path):
            self.check_anchor(history, proof=proof)
            return
        receipt = {"proof": proof, "recorded": int(time.time())}
        self.write_bundle(path, {"receipt": receipt, "signature": self.anchor_mac(receipt)})

    def check_anchor(self, history, schema=None, *, proof=None):
        path = self.anchor_path(history)
        require(os.path.lexists(path), "Missing approved operating baseline")
        value = read_json(self.verify(path))
        exact(value, "receipt signature")
        receipt = value["receipt"]
        exact(receipt, "proof recorded")
        require(hmac.compare_digest(identifier(value["signature"], HEX256), self.anchor_mac(receipt)),
                "Operating baseline signature differs")
        require(receipt["proof"] == (proof if proof is not None else self.anchor_proof(history, schema)),
                "Operating schema or view authority drifted since approved baseline")
        return receipt

    def enroll_baseline(self, phase, request):
        require(os.geteuid() == 0, "Root operator required for baseline enrollment")
        # 기존 배포 lock → driver lock 순서 아래에서만 도달한다.
        from retention import available
        available(self)
        self.db_identity("inspect")
        query = lambda sql: self.mysql("inspect", sql)
        history = self.history(query)
        self.schema_columns(query, len(history), self.policy)
        require(all(rule["contract"].get("schema") is None for rule in self.policy.values()),
                "A dynamic baseline must be advanced only by an approved migration")
        schema = risk_contract.schema(lambda sql: self.mysql("backup", sql))
        if len(history) > BASE_VERSION:
            require(fingerprint(schema) == self.policy[str(len(history))]["contract"]["after"],
                    "Existing static baseline differs")
        proof = self.anchor_proof(history, schema)
        approval = fingerprint(proof)
        if phase == "enroll-baseline":
            exact(request, "baseline_sha256")
            require(request["baseline_sha256"] == approval, "Independently approved baseline differs")
            self.store_anchor(history, proof)
        else:
            exact(request, "")
        return {"baseline_sha256": approval, "version": len(history),
                **{key: proof[key] for key in ("history", "schema", "tables", "view_authority")}}

    def account_sql(self, role):
        value = self.accounts[role]
        return f"'{value['user']}'@'{value['host']}'"

    def check_runtime_grants(self):
        scoped_grants(self.mysql("fence", f"SHOW GRANTS FOR {self.account_sql('runtime')}"), self.db["schema"],
                      runtime=True)

    def write_bundle(self, path, bundle):
        replace(path, encoded(bundle))
        return fingerprint(bundle)

    def evidence_file(self, plan, name):
        return self.storage / f"{identifier(plan, HEX256)}-{name}.json"

    def from_evidence(self, path, digest):
        value = read_json(self.verify(path))
        require(fingerprint(value) == digest, "Private evidence checksum differs from approved plan")
        return value

    def migration_inputs(self, request):
        path = Path(request["sql"])
        require(path.parent == self.scratch_root and re.fullmatch(r"sql-[A-Za-z0-9_-]{8,32}", path.name),
                "Expected the protected staged SQL directory")
        private(self.verify(path, directory=True))
        baseline = request["baseline"]
        exact(baseline, "database history preconditions")
        require(baseline["database"] == self.db["uuid"] and baseline["preconditions"] == self.preconditions(),
                "Approved database or protected configuration changed")
        old, new, tree = {}, {}, b""
        for entry in sorted(path.iterdir()):
            match = FILENAME.fullmatch(entry.name)
            require(match and self.verify(entry).stat().st_size <= 16 * 1024**2, "Unexpected staged SQL")
            content = entry.read_bytes()
            version = int(match[1])
            require(version not in new, "Duplicate staged migration version")
            blob = hashlib.sha1(f"blob {len(content)}\0".encode() + content).digest()
            tree += b"100644 " + entry.name.encode() + b"\0" + blob
            checksum = 0
            for line in re.split(r"\r\n|\n|\r", content.decode("utf-8-sig")):
                checksum = zlib.crc32(line.encode(), checksum)
            if checksum >= 2**31:
                checksum -= 2**32
            row = (entry.name, blob.hex(), checksum, content)
            new[version] = row
            if version <= len(baseline["history"]):
                old[version] = row
        release = request["release"]
        exact(release, "sha generation migration backend frontend slot")
        identifier(release["sha"], SHA)
        require(release["slot"] in ("blue", "green"), "Invalid release slot")
        identifier(release["backend"], DIGEST)
        identifier(release["frontend"], DIGEST)
        require(hashlib.sha1(f"tree {len(tree)}\0".encode() + tree).hexdigest() == release["migration"],
                "SQL directory differs from approved Git tree")
        limit = BASE_VERSION + len(self.policy) if self.managed else BASE_VERSION
        require(list(sorted(new)) == list(range(1, len(new) + 1)) and 25 <= len(old) < len(new) <= limit and
                (len(new) <= BASE_VERSION or len(old) >= BASE_VERSION) and
                pending_migrations(old, new, baseline["history"]) == request["pending"],
                "Unsupported cutover or staged SQL differs from approved plan")
        if len(new) > BASE_VERSION:
            require(len(new) - len(old) <= 8 and sum(self.policy[str(version)]["contract"]["max_seconds"]
                    for version in range(len(old) + 1, len(new) + 1)) <= 900,
                    "Pending risk contracts exceed the cutover time budget")
        for version in range(BASE_VERSION + 1, len(new) + 1):
            require(hashlib.sha256(new[version][3]).hexdigest() == self.policy[str(version)]["sql_sha256"],
                    "Staged migration SQL does not match reconciliation rule")
            if version > len(old):
                risk_contract.admit_sql(new[version][3])
        return path, [[n, str(n), new[n][0], new[n][2], 1] for n in sorted(new)]

    def baseline(self, request):
        self.db_identity("inspect")
        require(self.history(lambda q: self.mysql("inspect", q)) == request["baseline"]["history"],
                "Operating database history changed")

    @staticmethod
    def schema_columns(query, version, policy=None):
        policy = policy or {}
        require(25 <= version <= BASE_VERSION + len(policy), "Unsupported reconciliation schema")
        manifest = read_json(SCHEMA_MANIFEST)
        expected = {}
        for revision in range(25, min(version, BASE_VERSION) + 1):
            expected.update(manifest[str(revision)])
        rows = query(
            "SELECT TABLE_NAME,COLUMN_NAME,DATA_TYPE,COLUMN_TYPE FROM information_schema.columns "
            "JOIN information_schema.tables USING (TABLE_SCHEMA,TABLE_NAME) WHERE TABLE_SCHEMA=DATABASE() "
            "AND TABLE_TYPE='BASE TABLE' AND TABLE_NAME<>'flyway_schema_history' "
            "ORDER BY TABLE_NAME, ORDINAL_POSITION"
        ).decode().splitlines()
        columns = {}
        for line in rows:
            table, column, data_type, column_type = line.split("\t")
            columns.setdefault(identifier(table, SQL_NAME), {})[identifier(column, SQL_NAME)] = [data_type, column_type]
        if version <= BASE_VERSION:
            require(columns.keys() == expected.keys(), "Unexpected or missing reconciliation tables")
            for table, metadata in columns.items():
                require(fingerprint(metadata) == expected[table], f"Unexpected reconciliation columns for {table}")
        return columns

    @staticmethod
    def reconciliation_value(name, data_type):
        column = f"`{identifier(name, SQL_NAME)}`"
        if data_type in TEXT_TYPES:
            return f"HEX(CAST({column} AS BINARY))"
        if data_type in EXACT_TYPES:
            return f"CAST({column} AS CHAR CHARACTER SET ascii)"
        if data_type in {"float", "double"}:
            # FLOAT를 DOUBLE로 정확히 승격하고 MySQL JSON의 왕복 가능한 숫자 표현을 사용한다.
            return f"CAST({column} AS DOUBLE)"
        require(data_type == "json", "Unsupported reconciliation column type")
        return f"HEX(CAST({column} AS CHAR CHARACTER SET utf8mb4))"

    def snapshot(self, query, version, columns=None):
        live = self.schema_columns(query, version, self.policy)
        if columns is None:
            columns = {table: sorted(metadata) for table, metadata in live.items()}
        require(columns.keys() <= live.keys() and all(set(names) <= live[table].keys()
                                                       for table, names in columns.items()),
                "Unexpected data reconciliation scope")
        statements = ["SET SESSION time_zone='+00:00';", "START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;"]
        for table, names in sorted(columns.items()):
            args = ",".join(self.reconciliation_value(col, live[table][col][0]) for col in names)
            statements += [f"SELECT '{table}';",
                           f"SELECT SHA2(CAST(JSON_ARRAY({args}) AS CHAR CHARACTER SET utf8mb4),256) AS row_hash "
                           f"FROM `{table}` ORDER BY row_hash;"]
        # JSON 배열이 NULL과 열 경계를 구분한다. 행 해시는 고정 길이로 정렬·스트리밍한다.
        with tempfile.TemporaryFile() as stream:
            query("\n".join([*statements, "COMMIT;"]), stdout=stream)
            stream.seek(0)
            hashes = {}
            digest = None
            for line in stream:
                value = line.rstrip(b"\r\n")
                if re.fullmatch(rb"[0-9a-f]{64}", value):
                    require(digest is not None, "Missing reconciliation table marker")
                    digest.update(value)
                else:
                    table = value.decode()
                    require(table in columns and table not in hashes, "Invalid reconciliation stream")
                    digest = hashes[table] = hashlib.sha256()
        require(hashes.keys() == columns.keys(), "Incomplete reconciliation snapshot")
        return {"columns": columns, "hashes": {table: digest.hexdigest() for table, digest in hashes.items()}}

    @staticmethod
    def migration_defaults(query, before, after):
        checks = {
            26: ["SELECT COUNT(*) FROM MEMBER_LIFECYCLE_GUARD WHERE id=1",
                 "SELECT NOT EXISTS(SELECT 1 FROM MEMBER_WITHDRAWAL UNION ALL SELECT 1 FROM MEMBER_ADMIN_AUDIT)",
                 "SELECT NOT EXISTS(SELECT 1 FROM ACCOUNT_SECURITY_INTENT WHERE withdrawal_receipt_hash IS NOT NULL)"],
            27: ["SELECT COUNT(*) FROM MEMBER_BENEFIT_GUARD WHERE id=1",
                 "SELECT NOT EXISTS(SELECT 1 FROM MEMBER WHERE initial_benefit_limited OR "
                 "lifecycle_id<>SHA2(CONCAT('member-v27:',no,':',COALESCE(created_at,'')),256))",
                 "SELECT NOT EXISTS(SELECT 1 FROM MEMBER_WITHDRAWAL w LEFT JOIN MEMBER m ON w.member_no=m.no "
                 "WHERE m.no IS NULL OR w.lifecycle_id<>m.lifecycle_id OR w.stage<>'SCRUB' "
                 "OR w.generation<>0 OR w.attempts<>0 OR w.due_epoch<>0 OR w.policy_version IS NOT NULL "
                 "OR w.lease_owner IS NOT NULL OR w.lease_until IS NOT NULL OR w.failure_code IS NOT NULL "
                 "OR w.completed_epoch IS NOT NULL OR w.evidence_until IS NOT NULL OR w.benefit_until IS NOT NULL "
                 "OR w.restore_until IS NOT NULL)",
                 "SELECT NOT EXISTS(SELECT 1 FROM IMAGE_ASSET WHERE erasure_sealed)",
                 "SELECT NOT EXISTS(SELECT 1 FROM MEMBER_BENEFIT_KEY UNION ALL SELECT 1 FROM SOCIAL_INITIAL_BENEFIT "
                 "UNION ALL SELECT 1 FROM MEMBER_WITHDRAWAL_EVIDENCE UNION ALL SELECT 1 FROM MEMBER_OBJECT_ERASURE)"],
            28: ["SELECT NOT EXISTS(SELECT 1 FROM IMAGE_ASSET WHERE ugc_root_asset_id IS NOT NULL "
                 "UNION ALL SELECT 1 FROM IMAGE_RIGHTS_EVENT WHERE ugc_policy_version IS NOT NULL OR ugc_scope_flags IS NOT NULL "
                 "UNION ALL SELECT 1 FROM SUBMISSION_IMAGE_APPROVAL_JOB "
                 "WHERE material_policy_version IS NOT NULL OR selected_asset_id IS NOT NULL)",
                 "SELECT NOT EXISTS(SELECT 1 FROM UGC_IMAGE_STOP UNION ALL SELECT 1 FROM SUBMISSION_MATERIAL_LICENSE "
                 "UNION ALL SELECT 1 FROM SUBMISSION_IMAGE_EDIT UNION ALL SELECT 1 FROM SUBMISSION_IMAGE_EDIT_REQUEST "
                 "UNION ALL SELECT 1 FROM SUBMISSION_IMAGE_SELECTION)"],
            29: ["SELECT NOT EXISTS(SELECT 1 FROM RECOMMEND_CANDIDATE_EVALUATION)"],
            30: ["SELECT NOT EXISTS(SELECT 1 FROM SAKE_CHANGE_HISTORY)"],
            31: ["SELECT NOT EXISTS(SELECT 1 FROM SAKE_IMAGE_CHANGE_JOB)"],
            32: ["SELECT NOT EXISTS(SELECT 1 FROM MEMBER WHERE account_class<>'UNCLASSIFIED' OR admin_revision<>0 "
                 "UNION ALL SELECT 1 FROM MEMBER_ADMIN_AUDIT WHERE before_class IS NOT NULL OR after_class IS NOT NULL)"],
        }
        statements = [statement for version in range(before + 1, min(BASE_VERSION, after) + 1) for statement in checks[version]]
        if statements:
            require(query("SET SESSION time_zone='+00:00';" + ";".join(statements)).splitlines() ==
                    [b"1"] * len(statements), "Unexpected backfill or new migration data")
    @staticmethod
    def invariant(query):
        result = query("""
SELECT COUNT(*) FROM AUTH_REFRESH_TOKEN t LEFT JOIN AUTH_TOKEN_FAMILY f ON t.family_id=f.id WHERE f.id IS NULL;
SELECT COUNT(*) FROM RECOMMEND_REQUEST r LEFT JOIN CREDIT_GRANT g ON r.credit_grant_id=g.id
WHERE r.status='RESERVED' AND (g.id IS NULL OR g.member_no<>r.member_no)
  AND (r.credit_grant_id IS NOT NULL OR r.credit_service_date IS NOT NULL OR r.debit_category IS NOT NULL
       OR r.debit_cost IS NOT NULL OR EXISTS (SELECT 1 FROM CREDIT_LEDGER l WHERE l.member_no=r.member_no
                                             AND l.reference_id=r.id AND l.kind='RESERVE'));
SELECT COUNT(*) FROM RECOMMEND_REQUEST r JOIN MEMBER m ON m.no=r.member_no
WHERE r.status='COMPLETED' AND r.result_snapshot IS NULL AND
      (r.input_value IS NOT NULL OR (m.status<>'WITHDRAWN' AND
       (r.expires_at_epoch IS NULL OR r.expires_at_epoch>UNIX_TIMESTAMP())));
SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT e LEFT JOIN IMAGE_ASSET a ON e.asset_id=a.id WHERE a.id IS NULL;
SELECT COUNT(*) FROM CATALOG_SUBMISSION s LEFT JOIN SUBMISSION_REVISION r
ON r.submission_id=s.id AND r.revision_no=s.current_revision_no
WHERE s.current_revision_no IS NOT NULL AND r.revision_no IS NULL;
""")
        require(result.splitlines() == [b"0"] * 5, "Database domain invariant failed")

    def backup(self, label, snapshot=None, *, directory=None):
        directory = directory or self.storage
        self.db_identity("backup")
        existing = self.mysql("fence", """
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
AND table_type='BASE TABLE' AND engine<>'InnoDB';
SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema=DATABASE();
SELECT COUNT(*) FROM information_schema.events WHERE event_schema=DATABASE();
SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE();
""")
        require(existing.splitlines() == [b"0"] * 4, "Unsupported database objects in backup scope")
        allocated = int(self.mysql("inspect", "SELECT COALESCE(SUM(data_length+index_length),0) "
                                   "FROM information_schema.tables WHERE table_schema=DATABASE()").strip())
        require(shutil.disk_usage(self.storage).free >= max(512 * 1024**2, 3 * allocated),
                "Insufficient protected backup workspace")
        name = f"{label}-{secrets.token_hex(12)}"
        dump = directory / f"{name}.sql"
        try:
            with dump.open("xb") as output:
                os.fchmod(output.fileno(), 0o600)
                self.mysql("backup", dump=True, stdout=output)
                output.flush()
                os.fsync(output.fileno())
            size = dump.stat().st_size
            with dump.open("rb") as stream:
                stream.seek(max(size - 8192, 0))
                require(b"-- Dump completed" in stream.read(), "Database backup is incomplete")
            meta = {"name": name, "database": self.db["uuid"], "sha256": sha_file(dump),
                    "bytes": size, "snapshot": snapshot, "captured": int(time.time())}
            return dump, meta, self.write_bundle(directory / f"{name}.json", meta)
        except BaseException:
            dump.unlink(missing_ok=True)
            raise

    def isolated_mysql(self, source_uuid):
        password = "rehearsal-" + secrets.token_hex(24)
        schema = self.db["schema"]
        container = self.create("none", self.config["mysql_image"], ["--event-scheduler=OFF", "--local-infile=OFF"],
                                options=("--memory", "850m", "--cpus", "1", "--tmpfs", "/var/lib/mysql",
                                         "--env", f"MYSQL_ROOT_PASSWORD={password}",
                                         "--env", f"MYSQL_DATABASE={schema}"))
        self.docker("start", container)

        def query(sql=None, *, stdout=subprocess.PIPE, stdin=None):
            return self.docker("exec", "-i", container, "/bin/sh", "-ec",
                               'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; '
                               'exec mysql --batch --skip-column-names --default-character-set=utf8mb4 -uroot "$1"',
                               "mysql", schema, data=sql.encode() if sql else None, stdout=stdout,
                               stdin=stdin, timeout=150)

        deadline = time.monotonic() + 85
        while time.monotonic() < deadline:
            try:
                state = query("SELECT @@server_uuid, VERSION(), @@skip_networking;"
                              "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE();")
                uuid, version, skip = state.splitlines()[0].decode().split("\t")
                if skip == "0":
                    break
            except DeployError:
                pass
            time.sleep(1)
        else:
            raise DeployError("Isolated MySQL startup timed out")
        require(uuid != source_uuid and version == self.db["mysql_version"] and
                state.splitlines()[1:] == [b"0"], "Restore target is not a distinct empty MySQL")
        return container, query, password, uuid

    def restore_mysql(self, dump, metadata):
        container, query, password, uuid = self.isolated_mysql(metadata["database"])
        schema = self.db["schema"]
        require(sha_file(dump) == metadata["sha256"], "Backup bytes changed before restore")
        # 덤프의 기존 뷰를 실행할 수 있도록 접근이 잠긴 읽기 전용 DEFINER를 격리 DB에만 준비한다.
        definers = self.mysql("backup", "SELECT DISTINCT DEFINER FROM information_schema.views "
                              "WHERE table_schema=DATABASE() ORDER BY DEFINER").decode().splitlines()
        dedicated = []
        for definer in definers:
            user, host = definer.split("@", 1)
            identifier(user, SQL_NAME)
            identifier(host, ACCOUNT_HOST)
            account = f"'{user}'@'{host}'"
            if user in VIEW_OWNERS.values():
                require(host == DEFINER_HOST, "VIEW_AUTHORITY_ACCOUNT_INVALID")
                self.db_identity("fence")
                check_dedicated_definer(lambda sql: self.mysql("fence", sql), schema, user)
                dedicated.append(user)
            # mysqldump는 중첩 VIEW 생성 중에도 DEFINER의 SELECT를 검사한다.
            # 네트워크가 없는 복원 컨테이너에서만 임시 SELECT로 정의를 로드한다.
            query(f"CREATE USER IF NOT EXISTS {account} ACCOUNT LOCK;"
                  f"GRANT SELECT ON `{schema}`.* TO {account};")
        with dump.open("rb") as stream:
            query(stdin=stream, stdout=subprocess.DEVNULL)
        for user in dedicated:
            account = definer_account(user)
            query(f"REVOKE SELECT ON `{schema}`.* FROM {account}")
            for statement in definer_grant_statements(schema, user):
                query(statement)
            # 리허설 및 후보 기동으로 넘어가기 전에 정확한 객체·열 권한만 남긴다.
            check_dedicated_definer(query, schema, user)
        return container, query, password, uuid

    def http(self, container, path):
        return self.container(f"container:{container}", self.config["http_image"],
                              ["--noproxy", "*", "--silent", "--show-error", "--max-time", "8",
                               "--write-out", "\n%{http_code}", f"http://127.0.0.1:8080{path}"],
                              entrypoint="/usr/bin/curl", timeout=15)

    def smoke(self, container, normal_signup=None):
        ready, status = self.http(container, "/api/health/ready").rsplit(b"\n", 1)
        require(status == b"200", "Candidate is not ready")
        policy = json.loads(ready)
        require(policy["status"] == "UP" and policy["sessionManagementContract"] == "auth-next-08:v25:family-required"
                and policy["signupPolicy"].startswith(normal_signup or "auth-next-02:CLOSED:false:") and
                (normal_signup is not None or (policy["recommendationContract"] == "recommend-next-01b:v29:off" and
                 policy.get("ugcImageReviewContract", "").endswith(":off") and
                 policy.get("memberCleanupContract", "").startswith("auth-next-10c:v27:false:false:"))),
                "Candidate feature or identity policy differs")
        body, status = self.http(container, "/api/sake/list?page=1").rsplit(b"\n", 1)
        require(status == b"200" and isinstance(json.loads(body)["list"], list), "Candidate catalog smoke failed")
        for path in ("/api/user/account", "/api/user/recommendations"):
            require(self.http(container, path).rsplit(b"\n", 1)[1] in (b"401", b"403"),
                    "Candidate private account route lacks its authentication boundary")
        return fingerprint(policy)

    def candidate_image(self, release):
        image = f"{self.config['image_prefix']}-backend@{release['backend']}"
        info, = json.loads(self.docker("image", "inspect", image))
        require(info["Config"]["Labels"]["org.opencontainers.image.revision"] == release["sha"],
                "Candidate image revision differs")
        return image

    def start_isolated_candidate(self, database, image, env_file):
        container = self.create(f"container:{database}", image, [],
                                options=("--env-file", str(env_file), "--memory", "1100m", "--cpus", "1"))
        self.docker("start", container)
        return container

    def isolated_candidate(self, database, query, release):
        password = "rehearsal-" + secrets.token_hex(24)
        query(f"CREATE USER 'smoke_runtime'@'127.0.0.1' IDENTIFIED BY '{password}';"
              f"GRANT SELECT,INSERT,UPDATE,DELETE ON `{self.db['schema']}`.* TO 'smoke_runtime'@'127.0.0.1';")
        env = {"MYSQL_HOST": "127.0.0.1", "MYSQL_PORT": "3306", "MYSQL_DATABASE": self.db["schema"],
               "MYSQL_USER": "smoke_runtime", "MYSQL_PASSWORD": password, "AUTH_SIGNUP_MODE": "CLOSED",
               "GEMINI_API_KEY": "isolated-no-provider", "GOOGLE_CLIENT_ID": "isolated",
               "GOOGLE_CLIENT_SECRET": "isolated", "JWT_SECRET": "0123456789abcdef" * 4,
               "SAKEZUKI_BLUE_GREEN_ENABLED": "true", **{key: "false" for key in DISABLED}}
        env_file = self.option_file("isolated-backend.env", "\n".join(f"{k}={v}" for k, v in env.items()) + "\n")
        candidate = self.start_isolated_candidate(database, self.candidate_image(release), env_file)
        deadline = time.monotonic() + 100
        while True:
            try:
                return self.smoke(candidate)
            except (DeployError, ValueError, KeyError):
                require(time.monotonic() < deadline, "Isolated candidate readiness or smoke failed")
                time.sleep(2)

    @staticmethod
    def migration_sql_mode(query):
        mode, foreign, unique = query("SELECT @@GLOBAL.sql_mode, @@GLOBAL.foreign_key_checks, "
                                      "@@GLOBAL.unique_checks").decode().strip().split("\t")
        modes = set(mode.split(","))
        require(foreign == unique == "1" and modes & {"STRICT_TRANS_TABLES", "STRICT_ALL_TABLES"} and
                not modes & {"ANSI_QUOTES", "NO_BACKSLASH_ESCAPES"}, "Unsupported MySQL migration session policy")
        return sorted(modes)

    def risk_steps(self, query, metadata, sql, expected, version, flyway, *, final_proof=None, view_authority=None):
        mode = self.migration_sql_mode(query)
        directory = Path(tempfile.mkdtemp(prefix="version-sql-", dir=self.work))
        for row in expected[:version]:
            replace(directory / row[2], (sql / row[2]).read_bytes())
        review, proof = [], []
        before = risk_contract.schema(metadata)
        for number in range(version + 1, len(expected) + 1):
            contract = self.policy[str(number)]["contract"]
            prepared = risk_contract.prepare(query, before, contract)
            bound = {"scope": {}, "all_rows": prepared[1]}
            using_anchor = contract.get("schema") == risk_contract.TABLE_SCHEMA
            if using_anchor:
                require(view_authority is not None, "Missing approved view authority")
                bound.update(before_schema=fingerprint(before), view_authority=view_authority)
            if final_proof is not None:
                approved = final_proof[number - version - 1]
                require(all(approved.get(key) == value for key, value in bound.items() if key != "scope"),
                        "Operating schema, authority or rows changed before the next migration")
            path = expected[number - 1][2]
            replace(directory / path, (sql / path).read_bytes())
            started = time.monotonic()
            flyway(directory, "migrate", contract["max_seconds"])
            elapsed = round(time.monotonic() - started, 2)
            flyway(directory, "validate", 90)
            require(self.history(query) == expected[:number], "Unexpected per-version Flyway history")
            after = risk_contract.schema(metadata)
            finding, affected = risk_contract.verify(query, before, after, contract, prepared)
            if using_anchor:
                bound["after_schema"] = fingerprint(after)
                finding.update({key: bound[key] for key in ("before_schema", "after_schema", "view_authority")})
            bound["scope"] = affected
            if final_proof is not None:
                require(bound == approved, "Operating schema or rows differ from final isolated rehearsal")
            review.append(finding | {"version": number, "contract_sha256": fingerprint(contract),
                                     "ddl_seconds": elapsed, "max_seconds": contract["max_seconds"],
                                     "locking": "writers fenced; MySQL metadata locks depend on DDL",
                                     "recovery": "after DDL, maintenance and operator recovery only"})
            proof.append(bound)
            for view in after["views"]:
                metadata(f"SELECT 1 FROM {risk_contract.qname(view)} LIMIT 0")
            self.invariant(query)
            before = after
        return review, proof, mode

    @staticmethod
    def reviewed_effects(review):
        # LOW는 승인된 상한과 등급 안에서 정상 트래픽으로 늘어난 행을 최종 복원에서 대사한다.
        return [{key: value for key, value in entry.items()
                 if key != "ddl_seconds" and not (entry["risk"] == "LOW" and key == "affected_rows")}
                for entry in review]

    def isolated_migration(self, request, sql, expected, dump, meta, *, smoke):
        history = request["baseline"]["history"]
        version = len(history)
        authority = None
        if len(expected) > BASE_VERSION:
            operating = risk_contract.schema(lambda sql: self.mysql("backup", sql))
            rule = self.policy[str(version + 1)]["contract"]
            require(risk_contract.schema_digest(operating, rule) == rule["before"],
                    "Unexpected operating schema before backup rehearsal")
            if self.uses_generated_evidence(version, len(expected)):
                authority = self.check_anchor(history, operating)["proof"]["view_authority"]
        database, query, password, uuid = self.restore_mysql(dump, meta)
        require(self.history(query) == history, "Restored Flyway history differs")
        if authority is not None:
            require(risk_contract.schema(query) == operating, "Restored schema differs from approved operating baseline")
        self.invariant(query)
        network = f"container:{database}"
        # Flyway와 앱은 network=none인 복원 DB의 루프백만 공유한다.
        url = f"jdbc:mysql://127.0.0.1:3306/{self.db['schema']}?sslMode=DISABLED&allowPublicKeyRetrieval=true"
        account = {"user": "root", "password": password}
        old_sql = Path(tempfile.mkdtemp(prefix="previous-sql-", dir=self.work))
        for row in request["baseline"]["history"]:
            replace(old_sql / row[2], (sql / row[2]).read_bytes())
        self.flyway(network, old_sql, "validate", url=url, credentials=account)
        review, proof, mode, before = [], [], [], None
        if len(expected) > BASE_VERSION:
            review, proof, mode = self.risk_steps(
                query, query, sql, expected, version,
                lambda directory, phase, seconds: self.flyway(network, directory, phase, url=url,
                                                               credentials=account, seconds=seconds),
                view_authority=authority)
            live_mode = self.migration_sql_mode(lambda sql: self.mysql("inspect", sql))
            require(mode == live_mode, "Operating and isolated MySQL session policies differ")
        else:
            before = self.snapshot(query, version)
            self.flyway(network, sql, "migrate", url=url, credentials=account)
            self.flyway(network, sql, "validate", url=url, credentials=account)
            require(self.history(query) == expected and self.snapshot(query, len(expected), before["columns"]) == before,
                    "Isolated migration changed protected data or history")
            self.migration_defaults(query, version, len(expected))
            self.invariant(query)
        readiness = self.isolated_candidate(database, query, request["release"]) if smoke else None
        return uuid, readiness, review, proof, mode, before

    def uses_generated_evidence(self, version, target):
        return any(self.policy[str(number)]["contract"].get("schema") == risk_contract.TABLE_SCHEMA
                   for number in range(max(version, BASE_VERSION) + 1, target + 1))

    def rehearse(self, request, sql, expected):
        self.baseline(request)
        history = request["baseline"]["history"]
        selected = None
        if self.uses_generated_evidence(len(history), len(expected)):
            anchor = self.check_anchor(history)
            if all(self.policy[str(number)]["contract"]["risk"] == "LOW"
                   for number in range(len(history) + 1, len(expected) + 1)):
                from retention import select_daily
                selected = select_daily(self, anchor["recorded"], int(time.time()))
        dump, meta, backup = selected if selected is not None else self.backup("rehearsal")
        uuid, readiness, review, proof, mode, before = self.isolated_migration(
            request, sql, expected, dump, meta, smoke=True)
        scope = [item["scope"] for item in proof]
        receipt = {"backup": backup, "restore": fingerprint([uuid, meta["sha256"]]),
                   "rehearsal": fingerprint([expected, request["release"]]),
                   "reconciliation": fingerprint([review, scope, mode] if review else before), "readiness": readiness}
        record = {"evidence": receipt, "backup": meta["name"], "baseline": request["baseline"],
                  "release": request["release"]}
        if review:
            record.update(review=review, scope=scope, mode=mode)
        self.write_bundle(self.storage / f"{backup}-rehearsal.json", record)
        return receipt | {"review": review} if review else receipt

    def migration_journal(self, request, phase):
        state = read_json(self.verify(self.root / "state.json"))
        journal = state.get("schema_change", {})
        require(journal.get("plan") == request["plan"] and journal.get("target") == request["release"] and
                journal.get("phase") == phase, "No matching durable cutover journal")
        require(self.verify(self.root / "proxy" / "maintenance.flag").read_bytes() == b"schema migration\n",
                "Public maintenance marker is absent")

    def writer_containers(self):
        config = read_json(self.verify(self.root / "config.json"))
        containers = set(self.config["writers"])
        for slot in ("blue", "green"):
            containers.update(self.docker("ps", "-aq", "--filter",
                                          f"label=com.docker.compose.project={config['project_prefix']}-{slot}").decode().split())
        for name in sorted(containers):
            record, = json.loads(self.docker("container", "inspect", name))
            require(record["State"]["Status"] in ("created", "exited") and not record["State"]["Running"],
                    "A configured writer container is still running")

    def fenced_accounts(self):
        users = [self.accounts["runtime"]["user"], *self.config["extra_writers"]]
        listing = ",".join(f"'{user}'" for user in users)
        result = self.mysql("fence", f"SELECT User,Host,account_locked FROM mysql.user WHERE User IN ({listing}) "
                           "ORDER BY User,Host").decode()
        rows = [row.split("\t") for row in result.splitlines()]
        require({user for user, _, _ in rows} == set(users), "Configured database writer account does not exist")
        for user, host, locked in rows:
            identifier(user, SQL_NAME)
            identifier(host, ACCOUNT_HOST)
            require(locked in ("Y", "N"), "Invalid database user state")
        return rows

    def drained(self, request):
        self.writers_drained()
        self.baseline(request)

    def writers_drained(self):
        self.writer_containers()
        self.db_identity("fence")
        require(all(row[2] == "Y" for row in self.fenced_accounts()), "A database writer account is unlocked")
        sessions = self.mysql("fence", """
SELECT COUNT(*) FROM performance_schema.threads
WHERE TYPE='FOREGROUND' AND PROCESSLIST_ID IS NOT NULL AND PROCESSLIST_ID<>CONNECTION_ID()
AND PROCESSLIST_COMMAND<>'Daemon';
SELECT COUNT(*) FROM RECOMMEND_REQUEST WHERE status='RESERVED';
SELECT COUNT(*) FROM SUBMISSION_IMAGE_APPROVAL_JOB WHERE state='PROCESSING';
SELECT COUNT(*) FROM CATALOG_IMAGE_JOB WHERE state='RUNNING';
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
AND table_name='MEMBER_WITHDRAWAL';
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
AND table_name='SUBMISSION_IMAGE_EDIT';
""").splitlines()
        require(sessions[:4] == [b"0"] * 4, "Database sessions, reservations or image workers are still active")
        if sessions[4] == b"1":
            require(self.mysql("fence", "SELECT COUNT(*) FROM MEMBER_WITHDRAWAL WHERE cleanup_status='RUNNING'").strip()
                    == b"0", "Member withdrawal worker is still active")
        if sessions[5] == b"1":
            require(self.mysql("fence", "SELECT COUNT(*) FROM SUBMISSION_IMAGE_EDIT WHERE NOT ready AND "
                               "lease_until > UTC_TIMESTAMP(6)").strip() == b"0", "Image edit lease is still active")
    def refence_writers(self, request):
        require(self.managed, "Writer refence requires managed cutover")
        journal = read_json(self.verify(self.root / "state.json"))["schema_change"]
        phase = journal["phase"]
        require(phase in (*RECOVERABLE, "ddl-possibly-applied", "staging", "restoring-environment",
                          "switching", "traffic-ready") and journal["baseline"] == request["baseline"],
                "Writer refence requires the interrupted migration journal")
        self.migration_journal({"plan": request["plan"], "release": journal["target"]}, phase)
        require(request["baseline"]["preconditions"] == self.preconditions(), "Recovery configuration changed")
        self.writer_containers()
        self.db_identity("fence")
        accounts = self.fenced_accounts()
        path = self.evidence_file(request["plan"], "writers")
        if not os.path.lexists(path):
            require(phase in RECOVERABLE, "Missing prior writer inventory")
            self.baseline(request)
            self.write_bundle(path, {"accounts": accounts})
        original = read_json(self.verify(path))["accounts"]
        require([row[:2] for row in accounts] == [row[:2] for row in original], "Writer account inventory changed")
        self.mysql("fence", "ALTER USER " + ",".join(f"'{user}'@'{host}'" for user, host, _ in accounts) +
                   " ACCOUNT LOCK")
        # DDL 이후에도 이전 Flyway 이력으로의 복귀 없이 writer 차단을 검증한다.
        self.writers_drained()
        return {"writes": "blocked", "workers": "drained"}

    def quiesce(self, request):
        self.migration_journal(request, "maintenance")
        self.writer_containers()
        self.db_identity("fence")
        runtime = self.accounts["runtime"]
        accounts = self.fenced_accounts()
        require([locked for user, host, locked in accounts if (user, host) == (runtime["user"], runtime["host"])] ==
                ["N"], "Runtime writer must be unlocked before cutover")
        # 비정상 종료 후에도 기존 앱의 DB 재접속을 막기 위해 계정 잠금을 DB에 남긴다.
        self.write_bundle(self.evidence_file(request["plan"], "writers"), {"accounts": accounts})
        self.mysql("fence", "ALTER USER " + ",".join(f"'{user}'@'{host}'" for user, host, _ in accounts) +
                   " ACCOUNT LOCK")
        self.drained(request)
        return {"writes": "blocked", "workers": "drained"}

    def restore_writers(self, request):
        require(self.managed, "Automatic writer recovery requires managed cutover")
        journal = read_json(self.verify(self.root / "state.json"))["schema_change"]
        require(journal["phase"] in RECOVERABLE and journal["baseline"] == request["baseline"],
                "Writer recovery requires the pre-DDL journal")
        self.migration_journal({"plan": request["plan"], "release": journal["target"]}, journal["phase"])
        require(request["baseline"]["preconditions"] == self.preconditions(), "Recovery configuration changed")
        self.baseline(request)
        self.db_identity("fence")
        current = self.fenced_accounts()
        path = self.evidence_file(request["plan"], "writers")
        if os.path.lexists(path):
            original = read_json(self.verify(path))["accounts"]
            require([row[:2] for row in original] == [row[:2] for row in current] and
                    all(row[2] in ("Y", "N") for row in original), "Writer account inventory changed")
            # 동일 원상태를 재적용할 수 있어 마지막 저장 직전의 중단에도 안전하다.
            for (user, host, before), (_, _, after) in zip(original, current):
                if before != after:
                    action = "LOCK" if before == "Y" else "UNLOCK"
                    self.mysql("fence", f"ALTER USER '{user}'@'{host}' ACCOUNT {action}")
            require(self.fenced_accounts() == original, "Writer account restoration failed")
        else:
            runtime = self.accounts["runtime"]
            require([locked for user, host, locked in current if (user, host) ==
                     (runtime["user"], runtime["host"])] == ["N"], "Unrecorded writer fence")
        return {"restored": True}

    def final_backup(self, request, sql, expected):
        self.migration_journal(request, "final-backup")
        rehearsal = request["evidence"]
        exact(rehearsal, "backup restore rehearsal reconciliation readiness")
        record = read_json(self.verify(self.storage / f"{identifier(rehearsal['backup'], HEX256)}-rehearsal.json"))
        require(record["evidence"] == rehearsal and record["baseline"] == request["baseline"] and
                record["release"] == request["release"], "Rehearsal evidence does not match approval")
        backup_name = identifier(record["backup"])
        if backup_name.startswith("daily-"):
            from retention import daily_bundle
            rehearsal_meta, (rehearsal_dump, _) = daily_bundle(self, backup_name, int(time.time()))
            require(fingerprint(rehearsal_meta) == rehearsal["backup"], "Approved daily backup metadata changed")
        else:
            rehearsal_meta = self.from_evidence(self.storage / f"{backup_name}.json", rehearsal["backup"])
            rehearsal_dump = self.verify(self.storage / f"{backup_name}.sql")
        require(sha_file(rehearsal_dump) == rehearsal_meta["sha256"],
                "Approved rehearsal backup changed")
        self.drained(request)
        query = lambda q, **options: self.mysql("inspect", q, **options)
        self.invariant(query)
        version = len(request["baseline"]["history"])
        before = self.snapshot(query, version)
        dump, metadata, digest = self.backup("final", before)
        if len(expected) > BASE_VERSION:
            require(record["review"] == request.get("risk_review") and
                    fingerprint([record["review"], record["scope"], record["mode"]]) == rehearsal["reconciliation"],
                    "Risk review differs from approved rehearsal")
            _, _, review, proof, mode, _ = self.isolated_migration(request, sql, expected, dump, metadata, smoke=False)
            require(self.reviewed_effects(review) == self.reviewed_effects(record["review"]) and
                    [item["scope"] for item in proof] == record["scope"] and mode == record["mode"],
                    "Migration risk or affected data changed after rehearsal")
            # 최종 리허설 증적도 백업 해시와 만료 주기에 함께 묶는다.
            before["risk_proof"] = {"proof": proof, "review": review, "mode": mode}
            metadata["snapshot"] = before
            digest = self.write_bundle(self.storage / f"{metadata['name']}.json", metadata)
        self.drained(request)
        self.write_bundle(self.evidence_file(request["plan"], "final"),
                          {"name": metadata["name"], "digest": digest, "reconciliation": fingerprint(before)})
        return {"backup": digest, "reconciliation": fingerprint(before)}

    def migrate(self, request, sql, expected):
        self.migration_journal(request, "ddl-possibly-applied")
        self.drained(request)
        final = read_json(self.verify(self.evidence_file(request["plan"], "final")))
        require(request["final"] == {"backup": final["digest"], "reconciliation": final["reconciliation"]},
                "Final backup does not match the journal")
        metadata = self.from_evidence(self.storage / f"{identifier(final['name'])}.json", final["digest"])
        dump = self.verify(self.storage / f"{metadata['name']}.sql")
        require(dump.stat().st_size == metadata["bytes"] and sha_file(dump) == metadata["sha256"],
                "Final backup bytes differ")
        before = metadata["snapshot"].copy()
        approved = before.pop("risk_proof", None)
        query = lambda q, **options: self.mysql("inspect", q, **options)
        version = len(request["baseline"]["history"])
        require(self.snapshot(query, version, before["columns"]) == before, "Protected data changed after final backup")
        self.drained(request)
        # 실제 DDL 직전에 승인된 SQL tree와 기존 이력을 다시 확인한다.
        self.migration_inputs(request)
        authority = None
        if len(expected) > BASE_VERSION:
            require(approved and self.migration_sql_mode(query) == approved["mode"],
                    "Missing final risk evidence or changed MySQL session policy")
            if self.uses_generated_evidence(version, len(expected)):
                authority = self.check_anchor(request["baseline"]["history"])["proof"]["view_authority"]
            review, proof, _ = self.risk_steps(
                query, lambda sql: self.mysql("backup", sql), sql, expected, version,
                lambda directory, phase, seconds: self.flyway(self.config["network"], directory, phase, seconds=seconds),
                final_proof=approved["proof"], view_authority=authority)
            require(self.reviewed_effects(review) == self.reviewed_effects(approved["review"]) and
                    proof == approved["proof"], "Operating migration differs from final isolated verification")
        else:
            self.flyway(self.config["network"], sql, "migrate")
            self.flyway(self.config["network"], sql, "validate")
            require(self.snapshot(query, len(expected), before["columns"]) == before,
                    "Operating migration changed protected data")
            self.migration_defaults(query, version, len(expected))
            self.invariant(query)
        require(self.db_identity("inspect") == metadata["database"] and self.history(query) == expected,
                "Operating migration changed identity or history")
        if authority is not None:
            next_anchor = self.anchor_proof(expected)
            require(next_anchor["view_authority"] == authority and next_anchor["schema"] == review[-1]["after_schema"],
                    "Deployed schema or view authority changed before receipt")
            self.store_anchor(expected, next_anchor)
        self.write_bundle(self.evidence_file(request["plan"], "applied"),
                          {"target": request["release"], "final": request["final"], "history": expected})
        return {"validated": True, "reconciled": True}

    def deployment(self):
        return Deployment(self.root)

    def probe_candidate(self, request):
        self.candidate_config()
        require(request["baseline"]["preconditions"] == self.preconditions(),
                "Protected TLS configuration changed")
        release = request["release"]
        deployment = self.deployment()
        require(deployment.request({key: value for key, value in release.items() if key != "slot"},
                                   release["slot"]) == release and release["slot"] in ("blue", "green"),
                "Invalid TLS probe release")
        require(deployment.image(release, "backend") == self.candidate_image(release),
                "Compose backend differs from the approved candidate image")
        deployment.candidate_tls(release, self.db["uuid"], self.verify,
                                 backend_env=self.cutover_env if self.managed else None)
        self.baseline(request)
        require(request["baseline"]["preconditions"] == self.preconditions(),
                "Protected TLS configuration changed during candidate probe")
        return {"tls": "verified"}

    def candidate_config(self, info=None, *, normal=False):
        config = read_json(self.verify(self.root / "config.json"))
        require(self.deployment().trust_store(self.verify) == self.trust,
                "Candidate must mount the approved driver trust store")
        original = self.verify(Path(config["backend_env"]))
        path = self.verify(self.normal_env if normal else self.cutover_env) if self.managed else original
        require(path.stat().st_size <= 131072, "Candidate environment file exceeds limit")
        raw = path.read_bytes()
        if self.managed and normal:
            require(raw == original.read_bytes(), "Normal environment differs from protected source")
        configured = literal_env(raw)
        if normal:
            self.signup_prefixes(configured)
        values = configured
        if info:
            values = dict(item.split("=", 1) for item in info["Config"]["Env"])
            if self.managed:
                require(all(values.get(key) == value for key, value in configured.items() if key not in COMPOSE_OVERRIDES),
                        "Running candidate differs from prepared environment")
        dangerous = ("SPRING_APPLICATION_JSON", "SPRING_CONFIG", "SPRING_PROFILES", "SPRING_FLYWAY",
                     "SPRING_DATASOURCE", "SPRING_JPA", "LOADER_", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH")
        allowed_overrides = {"SPRING_DATASOURCE_URL": values.get("SPRING_DATASOURCE_URL"),
                             "SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE": "10",
                             "SPRING_DATASOURCE_HIKARI_CONNECTION_TIMEOUT": "3000",
                             "SPRING_FLYWAY_ENABLED": "true",
                             "JDK_JAVA_OPTIONS": "-XX:MaxRAMPercentage=60",
                             "SPRING_FLYWAY_CONNECT_RETRIES": "0"}
        require(all(not key.startswith(dangerous) or allowed_overrides.get(key) == value
                    for key, value in values.items()), "Candidate contains unapproved configuration overrides")
        jdbc = values.get("SPRING_DATASOURCE_URL", "")
        require(jdbc.startswith("jdbc:mysql://"), "Candidate must use an approved TLS JDBC URL")
        url = urlsplit(jdbc[5:])
        query = parse_qs(url.query)
        require(url.username is None and url.password is None and not url.fragment and
                url.hostname == self.db["host"] and (url.port or 3306) == self.db["port"] and
                url.path == "/" + self.db["schema"] and query.get("sslMode") == ["VERIFY_IDENTITY"] and
                query.get("trustCertificateKeyStoreUrl") == ["file:/run/mysql-trust.p12"] and
                query.get("trustCertificateKeyStoreType") == ["PKCS12"] and
                query.get("fallbackToSystemTrustStore") == ["false"] and
                query.keys() <= {"sslMode", "trustCertificateKeyStoreUrl", "trustCertificateKeyStoreType",
                                 "trustCertificateKeyStorePassword", "fallbackToSystemTrustStore",
                                 "serverTimezone", "connectionTimeZone", "characterEncoding"} and all(len(value) == 1 for value in query.values()),
                "Candidate JDBC target or TLS policy differs")
        require((normal or values.get("AUTH_SIGNUP_MODE") == "CLOSED" and
                 all(values.get(key, "false") == "false" for key in DISABLED)) and
                values.get("MYSQL_DATABASE") == self.db["schema"] and
                values.get("MYSQL_USER") == self.accounts["runtime"]["user"] and
                hmac.compare_digest(values.get("MYSQL_PASSWORD", ""), self.accounts["runtime"]["password"]),
                "Candidate runtime roles or feature flags differ")
        return config

    @staticmethod
    def signup_prefixes(values):
        mode = values.get("AUTH_SIGNUP_MODE", "CLOSED")
        demo = values.get("DEMO_LOGIN_ENABLED", "false")
        require(mode in ("CLOSED", "LEGACY", "GOOGLE_BETA") and demo in ("true", "false") and
                (mode != "GOOGLE_BETA" or demo == "false"), "Unrecognized operating signup policy")
        return (f"auth-next-02:{mode}:{demo}:", f"auth-next-02:CLOSED:{demo}:")

    def candidate(self, request, expected, *, running, normal=False):
        self.migration_journal(request, "restoring-environment" if normal else "staging")
        evidence = read_json(self.verify(self.evidence_file(request["plan"], "applied")))
        require(evidence == {"target": request["release"], "final": request["final"], "history": expected},
                "Candidate has no successful applied receipt")
        require(self.history(lambda q: self.mysql("inspect", q)) == expected, "Candidate history changed")
        self.check_runtime_grants()
        config = self.candidate_config(normal=normal)
        if not running:
            self.writer_containers()
            require(all(locked == "Y" for _, _, locked in self.fenced_accounts()), "Writer fence has changed")
            # 새 스키마 대사와 슬롯 설정 검증 후, 후보에 필요한 런타임 계정만 재활성화한다.
            self.mysql("fence", f"ALTER USER {self.account_sql('runtime')} ACCOUNT UNLOCK")
            return {"policy": "approved"}
        slot = request["release"]["slot"]
        candidate, = self.docker("ps", "-q", "--filter",
                                 f"label=com.docker.compose.project={config['project_prefix']}-{slot}",
                                 "--filter", "label=com.docker.compose.service=slot-backend").decode().split()
        info, = json.loads(self.docker("container", "inspect", candidate))
        require(info["Config"]["Image"] == self.candidate_image(request["release"]),
                "Unexpected running candidate")
        self.candidate_config(info, normal=normal)
        mounts = [mount for mount in info["Mounts"] if mount["Destination"] == "/run/mysql-trust.p12"]
        require(len(mounts) == 1 and mounts[0]["Source"] == str(self.trust) and
                mounts[0]["Type"] == "bind" and not mounts[0]["RW"],
                "Running candidate trust store mount differs")
        self.db_identity("runtime")
        normal_signup = self.signup_prefixes(literal_env(self.normal_env.read_bytes())) if normal else None
        self.smoke(candidate, normal_signup)
        self.invariant(lambda q: self.mysql("inspect", q))
        return {"compatible": True, "policy": "normal" if normal else "approved"}

    def execute(self, phase, request):
        require(phase in PHASES, "Unknown migration driver phase")
        enrollment = phase in ("baseline-evidence", "enroll-baseline")
        with contextlib.ExitStack() as locks:
            if enrollment:
                from retention import exclusive
                locks.enter_context(exclusive(self.root / "lock"))
            lock = locks.enter_context((self.storage / "driver.lock").open("a"))
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            require(not self.docker("ps", "-aq", "--filter", f"label={self.label}").strip(),
                    "A schema driver container from an interrupted run still exists")
            with tempfile.TemporaryDirectory(prefix="driver-", dir=self.storage) as tmp:
                self.work = Path(tmp)
                try:
                    if enrollment:
                        return self.enroll_baseline(phase, request)
                    if phase == "inspect":
                        exact(request, "")
                        return self.inspect()
                    if phase == "probe-candidate":
                        exact(request, "release baseline")
                        return self.probe_candidate(request)
                    if phase == "restore-writers":
                        exact(request, "plan baseline")
                        return self.restore_writers(request)
                    if phase == "refence-writers":
                        exact(request, "plan baseline")
                        return self.refence_writers(request)
                    keys = "sql baseline release pending" if phase == "rehearse" else (
                        "sql baseline release pending plan active evidence" +
                        (" final" if phase in ("migrate", "preflight-candidate", "check-candidate", "check-normal-candidate") else "") +
                        (" risk_review" if "risk_review" in request else ""))
                    exact(request, keys)
                    sql, expected = self.migration_inputs(request)
                    if phase == "rehearse":
                        return self.rehearse(request, sql, expected)
                    if phase == "quiesce":
                        return self.quiesce(request)
                    if phase == "final-backup":
                        return self.final_backup(request, sql, expected)
                    if phase == "migrate":
                        return self.migrate(request, sql, expected)
                    return self.candidate(request, expected, running=phase != "preflight-candidate",
                                          normal=phase == "check-normal-candidate")
                finally:
                    for container in reversed(self.containers.copy()):
                        self.remove_container(container)


def main():
    os.umask(0o077)
    for sig in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
        signal.signal(sig, stop_on_signal)
    phase = sys.argv[1] if len(sys.argv) == 2 and sys.argv[1] in PHASES else ""
    try:
        require(phase, "Expected a supported migration phase")
        driver = Driver(read_json(protected(CONFIG)), managed=os.environ.get("SAKEZUKI_MANAGED_CUTOVER") == "1")
        print(encoded(driver.execute(phase, bounded_json(sys.stdin.buffer))).decode())
    except (DeployError, OSError, ValueError, TypeError, KeyError, IndexError, subprocess.SubprocessError) as error:
        # 하위 명령의 stderr·환경·응답 본문은 정상 출력이나 Jenkins로 전달하지 않는다.
        print(f"Protected schema driver failed at {phase or 'request'} ({type(error).__name__})", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
