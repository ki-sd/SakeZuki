"""Prepare a loopback-only pilot DB on a Linux Docker host. No image or R2 I/O."""
import argparse
from contextlib import contextmanager
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import secrets
import shlex
import socket
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
SCHEMA = "sakezuki_img03c_it"
SCOPE_SHA = "03a7c3491cbb5f0edc3135118405dbf163db040b57b9039514754737b7f38772"
PILOT = ROOT / "docs/development/IMG-03C_IT_REAL_CATALOG_PILOT.md"
DOCKER = ["docker", "--host=unix:///var/run/docker.sock"]
DOCKER_ENV = {k: v for k, v in os.environ.items() if k not in {
    "DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_TLS", "DOCKER_TLS_VERIFY", "DOCKER_CERT_PATH",
}}
JDBC_PROBE = r"""
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import org.flywaydb.core.Flyway;

class PilotJdbc {
    public static void main(String[] args) throws Exception {
        String user = System.getenv("PILOT_JDBC_USER");
        String password = System.getenv("PILOT_JDBC_PASSWORD");
        String url = args[1] + "?sslMode=VERIFY_IDENTITY&connectTimeout=5000&socketTimeout=35000";
        if (args[0].equals("migrate")) {
            var flyway = Flyway.configure().dataSource(url, user, password)
                .locations("filesystem:" + args[2]).load();
            flyway.migrate();
            flyway.validate();
            return;
        }
        var properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        try (var conn = DriverManager.getConnection(url, properties); var sql = conn.createStatement()) {
            try (var row = sql.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'")) {
                if (!row.next() || row.getString(2).isBlank()) throw new IllegalStateException("missing_tls_cipher");
                System.out.println("cipher=" + row.getString(2));
            }
            try (var row = sql.executeQuery("SELECT CURRENT_ROLE()")) {
                row.next();
                System.out.println("role=" + row.getString(1));
            }
            if (args.length == 3) {
                try {
                    sql.executeQuery(args[2]);
                    throw new IllegalStateException("forbidden_read_allowed");
                } catch (SQLException denied) {
                    if (denied.getErrorCode() != 1142) throw denied;
                    System.out.println("forbidden_read_denied=1142");
                }
            }
        } catch (SQLException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof javax.net.ssl.SSLException ||
                    cause instanceof java.security.cert.CertificateException) {
                    System.err.println("tls_certificate_rejected");
                    System.exit(1);
                }
            }
            System.err.println("jdbc_error=" + failure.getSQLState() + ":" + failure.getErrorCode());
            System.exit(1);
        }
    }
}
"""


@contextmanager
def phase(name, *, report=lambda message: print(message, file=sys.stderr, flush=True)):
    report(f"[START] {name}")
    try:
        yield
    except BaseException:
        report(f"[FAIL] {name}")
        raise
    else:
        report(f"[OK] {name}")


def failure_category(output, code, public_build=False):
    safe = re.search(r"(?m)^(ERROR \d+ \([0-9A-Z]+\)|jdbc_error=[0-9A-Z]+:\d+|tls_certificate_rejected)",
                     output)
    if safe:
        return safe[0]
    checks = (
        ("sudo-policy", r"(?im)^sudo: .*?(password is required|not allowed|not in the sudoers)"),
        ("dns-resolution", r"UnknownHostException|Temporary failure in name resolution|Could not resolve host"),
        ("tls-trust", r"SSLHandshakeException|PKIX path building failed|SELF_SIGNED_CERT_IN_CHAIN|UNABLE_TO_VERIFY_LEAF_SIGNATURE"),
        ("permission-denied", r"Permission denied|AccessDeniedException|Read-only file system"),
        ("storage-exhausted", r"No space left on device"),
        ("java-out-of-memory", r"OutOfMemoryError"),
        ("connection-timeout", r"timed out|ConnectTimeoutException"),
        ("connection-refused", r"Connection refused"),
    )
    for category, pattern in checks:
        if re.search(pattern, output):
            return category
    if public_build:
        status = re.search(r"(?i)(?:response code: |status code[ :]+|HTTP [0-9.]+ )([45][0-9]{2})\b", output)
        if status:
            return f"artifact-http-{status[1]}"
        for category, pattern in (
            ("wrapper-distribution", r"gradle/wrapper|distribution verification|Gradle distribution"),
            ("dependency-resolution", r"Could not resolve|Could not find .*Gradle"),
            ("gradle-daemon-disappeared", r"daemon disappeared"),
            ("java-compilation", r"Compilation failed|:compile(?:Test)?Java FAILED"),
            ("checkout-path", r"not a git repository|dubious ownership|not a directory|No such file or directory"),
        ):
            if re.search(pattern, output, re.IGNORECASE):
                return category
    return "process-killed" if code in (-9, 137) else "unclassified"


def run(args, *, env=None, cwd=ROOT, input_text=None, expected_error=None, timeout=240,
        command=None, public_build=False, observe_stdout=None):
    kind = command or Path(args[0]).name
    try:
        result = subprocess.run(args, cwd=cwd, env=env, input=input_text, capture_output=True, text=True, timeout=timeout)
    except subprocess.TimeoutExpired as failure:
        if observe_stdout and failure.stdout:
            observe_stdout(failure.stdout.decode(errors="replace"))
        raise RuntimeError(f"{kind}: timeout after {timeout}s") from None
    if observe_stdout:
        observe_stdout(result.stdout)
    if expected_error is not None:
        if result.returncode == 0 or expected_error not in result.stderr:
            category = failure_category(result.stderr, result.returncode, public_build)
            raise RuntimeError(f"{kind}: exit={result.returncode} ({category}); expected TLS rejection")
    elif result.returncode:
        # Expose classifications only. Child output can contain credentials, SQL or signed URLs.
        category = failure_category(result.stderr + "\n" + result.stdout, result.returncode, public_build)
        raise RuntimeError(f"{kind}: exit={result.returncode} ({category})")
    return result.stdout


def certificates(state, dns_name=None):
    mounted = state / "tls"
    mounted.mkdir(mode=0o755)
    mounted.chmod(0o755)  # Parent state directory remains 0700.
    ca, key = mounted / "ca.pem", state / "ca-key.pem"
    server, server_key = mounted / "server.pem", mounted / "server-key.pem"
    run(["openssl", "req", "-x509", "-newkey", "rsa:3072", "-nodes", "-days", "14",
         "-subj", "/CN=SakeZuki isolated pilot CA", "-keyout", str(key), "-out", str(ca)])
    request = state / "server.csr"
    run(["openssl", "req", "-new", "-newkey", "rsa:2048", "-nodes",
         "-subj", "/CN=SakeZuki isolated pilot", "-keyout", str(server_key), "-out", str(request)])
    extensions = state / "server.ext"
    san = "IP:127.0.0.1" + (f",DNS:{dns_name}" if dns_name else "")
    extensions.write_text(f"basicConstraints=CA:FALSE\nextendedKeyUsage=serverAuth\nsubjectAltName={san}\n",
                          encoding="utf-8")
    run(["openssl", "x509", "-req", "-in", str(request), "-CA", str(ca), "-CAkey", str(key),
         "-set_serial", "1", "-days", "14", "-extfile", str(extensions), "-out", str(server)])
    for pem in (ca, server, server_key):
        pem.chmod(0o644)  # mysql UID in the container can read the bind-mounted files.
    key.unlink()  # Pilot has no further certificate issuance.
    run(["openssl", "verify", "-CAfile", str(ca), "-verify_ip", "127.0.0.1", str(server)])
    if dns_name:
        run(["openssl", "verify", "-CAfile", str(ca), "-verify_hostname", dns_name, str(server)])
    return mounted


def check_port(port):
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", port))


def wait_for_mysql(sql, port):
    for _ in range(75):
        try:
            if sql("SELECT @@require_secure_transport;").strip() == "1":
                with socket.create_connection(("127.0.0.1", port), timeout=2):
                    return
        except (RuntimeError, OSError):
            pass
        time.sleep(1)
    raise RuntimeError("Pilot MySQL readiness timed out")


def prepare(state, port):
    check_port(port)
    run(DOCKER + ["info", "--format", "{{.ServerVersion}}"], env=DOCKER_ENV)
    mounted = certificates(state)
    db_url = f"jdbc:mysql://127.0.0.1:{port}/{SCHEMA}"
    password = {role: secrets.token_hex(24) for role in ("root", "schema", "reader", "approver", "worker", "backend")}
    credentials = state / "mysql.env"
    credentials.write_text(f"MYSQL_ROOT_PASSWORD={password['root']}\nMYSQL_DATABASE={SCHEMA}\n", encoding="utf-8")
    container = "sakezuki-img03c-it-" + secrets.token_hex(5)
    # The exact container ID is retained only after the initial create succeeds.
    cid = run(DOCKER + ["run", "-d", "--pull=never", "--name", container, "--label", "sakezuki.purpose=img03c-pilot",
              "--env-file", str(credentials), "-p", f"127.0.0.1:{port}:3306", "--tmpfs", "/var/lib/mysql:rw",
              "--mount", f"type=bind,src={mounted},dst=/pilot-tls,readonly", "mysql:8.4.13",
              "--ssl-ca=/pilot-tls/ca.pem", "--ssl-cert=/pilot-tls/server.pem",
              "--ssl-key=/pilot-tls/server-key.pem", "--require-secure-transport=ON"], env=DOCKER_ENV).strip()
    try:
        def sql(statement):
            return run(DOCKER + ["exec", "-i", cid, "sh", "-c",
                                 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -N -B --default-character-set=utf8mb4'],
                       env=DOCKER_ENV, input_text=statement)

        wait_for_mysql(sql, port)
        initialize(state, port, container, db_url, "localhost", password, sql, run, os.environ)
    except BaseException:
        run(DOCKER + ["rm", "-f", cid], env=DOCKER_ENV)
        raise


def initialize(state, port, container, db_url, wrong_host, password, sql, jvm_run, jvm_env, *,
               inventory_url=None, java_state=None, execution_repo=ROOT, execution_bootstrap=None,
               step=phase, prebuild_tools=False):
    backend = ROOT / "backend"
    java_backend = execution_repo / "backend"
    java_tools = execution_repo / "tools"
    java_state = java_state or state
    execution_bootstrap = execution_bootstrap or java_state
    gradle = ["bash", "./gradlew", "-q", "--console=plain"]
    with step("Gradle authE2eClasspath"):
        jvm_run(gradle + ["authE2eClasspath"], cwd=java_backend)
        classpath = (backend / "build/auth-e2e-classpath.txt").read_text().strip()

    if prebuild_tools:
        with step("Gradle ugcOperationalClasspath"):
            jvm_run(gradle + ["ugcOperationalClasspath"], cwd=java_tools)

    with step("Java TLS truststore"):
        (java_state / "PilotJdbc.java").write_text(JDBC_PROBE, encoding="utf-8")
        helper = execution_bootstrap / "PilotJdbc.java"
        trust = execution_bootstrap / "pilot-truststore"
        ca = execution_bootstrap / "ca.pem" if java_state != state else state / "tls/ca.pem"
        jvm_run(["bash", "-c", 'cp "$JAVA_HOME/lib/security/cacerts" "$1"', "pilot", str(trust)])
        jvm_run(["keytool", "-importcert", "-noprompt", "-alias", "sakezuki-pilot",
                 "-file", str(ca),
                 "-keystore", str(trust), "-storepass", "changeit"])

    def account(user, role):
        return (f"CREATE USER 'pilot_{user}'@'%' IDENTIFIED BY '{password[user]}' REQUIRE SSL;\n"
                f"GRANT '{role}' TO 'pilot_{user}'@'%';\n"
                f"SET DEFAULT ROLE '{role}' TO 'pilot_{user}'@'%';\n")

    base_sql = (ROOT / "scripts/catalog-db-roles.sql").read_text().replace("__CATALOG_SCHEMA__", SCHEMA)
    bootstrap, grants = base_sql.split("-- Table-specific grants (apply after Flyway).")
    with step("MySQL migration role"):
        sql(bootstrap + account("schema", "catalog_migrator"))

    trust_flags = f"-Djavax.net.ssl.trustStore={trust} -Djavax.net.ssl.trustStorePassword=changeit"
    child_env = dict(jvm_env, JAVA_TOOL_OPTIONS=(jvm_env.get("JAVA_TOOL_OPTIONS", "") + " " + trust_flags).strip())

    def jdbc(role, *args, env=child_env, expected_error=None):
        return jvm_run(["java", "-Djava.net.preferIPv4Stack=true", "-cp", classpath, str(helper), *args],
                   env=dict(env, PILOT_JDBC_USER=f"pilot_{role}", PILOT_JDBC_PASSWORD=password[role]),
                   expected_error=expected_error)

    with step("Flyway migrate/validate and DB grants"):
        jdbc("schema", "migrate", db_url, str(java_backend / "src/main/resources/db/migration"))
        private = (ROOT / "scripts/catalog-image-db-roles.sql").read_text().replace("__CATALOG_SCHEMA__", SCHEMA)
        sql(grants + private + """CREATE ROLE 'pilot_inventory';
            GRANT 'catalog_reader' TO 'pilot_inventory';
            """ + "".join(f"GRANT SELECT ON `{SCHEMA}`.`{table}` TO 'pilot_inventory';\n" for table in
                          ("SAKE_IMAGE", "IMAGE_ASSET", "IMAGE_OBJECT", "IMAGE_RIGHTS_EVENT", "PUBLIC_SAKE_IMAGE"))
            + account("reader", "pilot_inventory") + account("approver", "catalog_image_approver")
            + account("worker", "catalog_image_migrator") + account("backend", "catalog_backend_runtime"))

    with step("JDBC role and TLS checks"):
        for role, default, forbidden in (
                ("reader", "pilot_inventory", "MEMBER"),
                ("approver", "catalog_image_approver", "IMAGE_OBJECT"),
                ("worker", "catalog_image_migrator", "MEMBER"),
                ("backend", "catalog_backend_runtime", None)):
            result = jdbc(role, "check", db_url, *([f"SELECT * FROM {forbidden} LIMIT 1"] if forbidden else []))
            if f"role=`{default}`@`%`" not in result:
                raise RuntimeError("Unexpected default role")
            print(result.strip(), flush=True)
        jdbc("worker", "check", re.sub(r"(?<=//)[^:]+", wrong_host, db_url, count=1), expected_error="tls_certificate_rejected")
        jdbc("worker", "check", db_url, env=jvm_env, expected_error="tls_certificate_rejected")
        print("VERIFY_IDENTITY rejected both SAN mismatch and untrusted CA", flush=True)

    with step("MySQL fixture validation"):
        counts = sql(f"""USE {SCHEMA};
            SELECT COUNT(*),SUM(image_url IS NOT NULL AND image_url <> '') FROM SAKE;
            SELECT GROUP_CONCAT(CAST(version AS UNSIGNED) ORDER BY installed_rank)
                FROM flyway_schema_history WHERE success=1 AND version IS NOT NULL;
            SELECT (SELECT COUNT(*) FROM CATALOG_IMAGE_RUN),(SELECT COUNT(*) FROM CATALOG_IMAGE_JOB);
        """).splitlines()
        if counts != ["10337\t4037", ",".join(map(str, range(1, 17))), "0\t0"]:
            raise RuntimeError("Schema or fixture counts differ")
        print("Flyway V1-V16 validated; catalog=10337 legacy=4037; approvals=0 jobs=0", flush=True)
        owners = sql(f"""USE {SCHEMA};
            INSERT INTO MEMBER(email,name,address1,phone) VALUES
                 ('pilot-owner@example.invalid','Pilot owner','Test fixture','pilot-owner'),
                 ('pilot-other@example.invalid','Pilot other','Test fixture','pilot-other');
            INSERT INTO MEMBER_AUTHORITY(member_no,authority)
                 SELECT no,'ROLE_USER' FROM MEMBER WHERE email IN ('pilot-owner@example.invalid','pilot-other@example.invalid');
            SELECT no FROM MEMBER WHERE email='pilot-owner@example.invalid';
            """).strip()

    roles = {
        "inventory": dict(IMG03C_JDBC_URL=inventory_url or db_url, IMG03C_DB_USER="pilot_reader",
                          IMG03C_DB_PASSWORD=password["reader"], IMG03C_INVENTORY_SSL_MODE="VERIFY_IDENTITY"),
        "approver": dict(IMG03C_EXECUTION_MODE="PRODUCTION", IMG03C_EXECUTION_JDBC_URL=db_url,
                         IMG03C_APPROVER_DB_USER="pilot_approver", IMG03C_APPROVER_DB_PASSWORD=password["approver"]),
        "worker": dict(IMG03C_EXECUTION_MODE="PRODUCTION", IMG03C_EXECUTION_JDBC_URL=db_url,
                       IMG03C_WORKER_DB_USER="pilot_worker", IMG03C_WORKER_DB_PASSWORD=password["worker"]),
        "backend": dict(SPRING_DATASOURCE_URL=db_url + "?sslMode=VERIFY_IDENTITY",
                        MYSQL_USER="pilot_backend", MYSQL_PASSWORD=password["backend"],
                        SPRING_FLYWAY_ENABLED="false"),
    }
    tools = ["bash", "./gradlew", "-q", "--console=plain"]
    plan = java_state / "catalog-pilot-plan.json"
    with step("Gradle catalogImageDryRun"):
        plan.write_text(jvm_run(tools + ["catalogImageDryRun", "--args=--dry-run"],
                            env=dict(child_env, **roles["inventory"]), cwd=java_tools), encoding="utf-8")

    candidates = re.findall(r"^\| (\d+) \| (\d+) \| `([^\x60]+)` \|$", PILOT.read_text(), re.MULTILINE)
    if len(candidates) != 20:
        raise RuntimeError("Expected the existing 20 pilot candidates")
    scope = ",".join(row[0] for row in candidates)
    items = {str(item["catalog"]["no"]): item for item in json.loads(plan.read_text())["plan"]["items"]}
    for pk, source, filename in candidates:
        row = items[pk]["catalog"]
        if (str(row["sourceId"]) != source or row["legacyUrl"] != "https://sake-guide.com/images/sake/main/big_" + filename):
            raise RuntimeError("Catalog candidate differs from the reviewed list")
    with step("Catalog scope and worker status"):
        result = jvm_run(tools + ["catalogImageExecution", f"--args=verify '{execution_bootstrap / plan.name}' {scope}"], env=child_env, cwd=java_tools).strip()
        if ("approved_candidates=20 " not in result or
                f"scope_sha={SCOPE_SHA} " not in result):
            raise RuntimeError("Plan scope verification failed")
        run_uuid = result.rsplit("run=", 1)[1]
        status = jvm_run(tools + ["catalogImageExecution", f"--args=status {run_uuid}"], env=dict(child_env, **roles["worker"]), cwd=java_tools).strip()
        if json.loads(status) != {}:
            raise RuntimeError("Pilot has unexpected job state")

    for name, settings in roles.items():
        (state / f"pilot-{name}.env").write_text(
            "".join(f"export {key}={shlex.quote(value)}\n" for key, value in settings.items())
            + f'export JAVA_TOOL_OPTIONS="${{JAVA_TOOL_OPTIONS:-}} {trust_flags}"\n', encoding="utf-8")
    (state / "evidence.txt").write_text(f"{result}\nfile_sha256={sha256(plan.read_bytes()).hexdigest()}\n"
        f"owner_fixture_no={owners}\ncontainer={container}\nport={port}\n", encoding="utf-8")
    print((state / "evidence.txt").read_text(), end="")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("state", type=Path, help="New private directory without spaces, for temporary pilot material")
    parser.add_argument("--port", type=int, default=3386, help="Loopback port on the Cloud Docker host")
    options = parser.parse_args()
    os.umask(0o077)
    path = options.state.resolve()
    if not re.fullmatch(r"/[A-Za-z0-9_./-]+", str(path)):
        parser.error("Use a local path without spaces or special characters")
    path.mkdir(mode=0o700)
    prepare(path, options.port)
