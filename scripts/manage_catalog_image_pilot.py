"""Manage the isolated OCI pilot database and Java runtime without starting image jobs."""
import argparse
import fcntl
from hashlib import sha256
import json
import os
from pathlib import Path
import platform
import re
import secrets
import shlex
from tempfile import NamedTemporaryFile

from prepare_catalog_image_pilot import (
    ROOT, SCHEMA, DOCKER, DOCKER_ENV, certificates, check_port, initialize, phase, run, wait_for_mysql,
)

PROJECT = "sakezuki-img03c-it"
OWNER = "com.sakezuki.pilot.state"
IMAGES = ("mysql:8.4.13", "eclipse-temurin:21-jdk")
DB_URL = f"jdbc:mysql://pilot-db:3306/{SCHEMA}"
CONTAINER_REPO = Path("/workspace/repo")
CONTAINER_BOOTSTRAP = Path("/workspace/bootstrap")
CONTAINER_WORKER_ENV = "/workspace/credentials/worker.env"
JVM_ENV = {"JAVA_TOOL_OPTIONS": "-XX:ActiveProcessorCount=1 -Xmx384m"}
SNAPSHOT = f"""USE {SCHEMA};
    SELECT COUNT(*) FROM SAKE;
    SELECT COUNT(*) FROM flyway_schema_history WHERE success=1 AND version IS NOT NULL;
    SELECT COUNT(*) FROM MEMBER WHERE email IN ('pilot-owner@example.invalid','pilot-other@example.invalid');
    SELECT (SELECT COUNT(*) FROM CATALOG_IMAGE_RUN),(SELECT COUNT(*) FROM CATALOG_IMAGE_JOB);
"""
COMPOSE_ENV = {key: value for key, value in DOCKER_ENV.items()
               if not key.startswith(("PILOT_", "COMPOSE_"))}


class Pilot:
    def __init__(self, state, port, sudo, config):
        self.state = state
        self.port = port
        self.owner = sha256(os.fsencode(state)).hexdigest()
        self.docker = (["sudo", "-n"] if sudo else []) + DOCKER
        self.compose = self.docker + ["compose", "--env-file", config, "-f",
                                      str(ROOT / "compose.img03c-pilot.yaml"), "-p", PROJECT]

    def docker_run(self, args):
        return run(self.docker + args, env=DOCKER_ENV, command=f"docker {args[0]}").strip()

    def compose_run(self, args, **kwargs):
        kwargs.setdefault("command", f"docker compose {args[0]}")
        return run(self.compose + args, env=COMPOSE_ENV, **kwargs).strip()

    def report(self, message):
        print(message, flush=True)
        if self.state.is_dir():
            with (self.state / "setup-diagnostics.log").open("a", encoding="utf-8") as log:
                print(message, file=log)

    def step(self, name):
        return phase(name, report=self.report)

    def resources(self):
        project_label = f"label=com.docker.compose.project={PROJECT}"
        return [(kind, ids) for kind, command in (
            ("container", ["ps", "-aq"]), ("volume", ["volume", "ls", "-q"]),
            ("network", ["network", "ls", "-q"]),
        ) if (ids := self.docker_run(command + ["--filter", project_label]).splitlines())]

    def assert_owner(self, *, empty=False):
        resources = self.resources()
        if empty and resources:
            raise RuntimeError("Pilot project already has resources. Use the original state directory or stop.")
        for kind, ids in resources:
            template = f'{{{{index .Config.Labels "{OWNER}"}}}}' if kind == "container" else f'{{{{index .Labels "{OWNER}"}}}}'
            owners = self.docker_run([kind, "inspect", "--format", template, *ids]).splitlines()
            if owners != [self.owner] * len(ids):
                raise RuntimeError("Pilot project contains resources owned by a different state directory")

    def jvm_run(self, args, *, cwd=CONTAINER_REPO, env=None, expected_error=None, service="pilot-java", observe_stdout=None):
        # Values go to the exec process via stdin. Compose and Docker exec arguments carry no secrets.
        gradle = args[:2] == ["bash", "./gradlew"]
        if gradle:
            args = args[:2] + ["--no-daemon", "--max-workers=1"] + args[2:]
        if env and "IMG03C_JDBC_URL" in env:
            # The dry-run CLI only permits loopback. Share the isolated DB namespace for this read.
            return self.inventory_run(args, cwd, env)
        exports = "".join(f"export {key}={shlex.quote(value)}\n" for key, value in (env or JVM_ENV).items())
        return self.compose_run(
            ["exec", "-T", "--workdir", str(cwd), service, "bash", "-c",
             'set -e; unset HTTP_PROXY HTTPS_PROXY ALL_PROXY http_proxy https_proxy all_proxy; '
             'source /dev/stdin; exec "$@"', "pilot", *args],
            input_text=exports, expected_error=expected_error, timeout=900,
            command="Gradle" if gradle else "Java container command", public_build=gradle, observe_stdout=observe_stdout,
        )

    def inventory_run(self, args, cwd, env):
        exports = "".join(f"export {key}={shlex.quote(value)}\n" for key, value in env.items())
        return self.compose_run(
            ["run", "--rm", "-T", "--no-deps", "--pull", "never", "--workdir", str(cwd),
             "--entrypoint", "bash", "pilot-inventory", "-c", 'set -e; source /dev/stdin; exec "$@"',
             "pilot", *args],
            input_text=exports, timeout=900, command="Gradle inventory", public_build=True,
        )

    def sql(self, statement):
        return self.compose_run(
            ["exec", "-T", "pilot-db", "sh", "-c",
             'MYSQL_PWD="$(cat /run/secrets/pilot_mysql_password)" '
             'exec mysql -uroot -N -B --default-character-set=utf8mb4'],
            input_text=statement, command="MySQL",
        )

    def check(self):
        self.compose_run(["config", "--quiet"])
        server = self.docker_run(["info", "--format", "{{.ServerVersion}} {{.Architecture}}"])
        print(f"Docker {server}; host={platform.machine()}; ports={self.port}/8387/3087")
        for image in IMAGES:
            try:
                print(f"{image} " + self.docker_run(["image", "inspect", "--format", "{{.Os}}/{{.Architecture}}", image]))
            except RuntimeError:
                print(f"{image} not available locally")

    def setup(self):
        self.assert_owner(empty=True)
        production = self.docker_run(
            ["ps", "-aq", "--filter", "label=com.docker.compose.project=sakezuki"]
        ).splitlines()
        if production:
            working_dirs = self.docker_run(
                ["container", "inspect", "--format",
                 '{{index .Config.Labels "com.docker.compose.project.working_dir"}}', *production]
            ).splitlines()
            if any(path.startswith("/") and Path(path).resolve() == ROOT for path in working_dirs):
                raise RuntimeError("Use a dedicated checkout outside the production project")
        if (ROOT / ".env").exists():
            raise RuntimeError("Use a dedicated checkout without an application .env")
        for port in (self.port, 8387, 3087):
            check_port(port)
        native_arch = {"aarch64": "arm64", "x86_64": "amd64"}.get(platform.machine())
        if native_arch is None:
            raise RuntimeError("Unsupported host architecture")
        for image in IMAGES:
            if self.docker_run(["image", "inspect", "--format", "{{.Os}}/{{.Architecture}}", image]) != f"linux/{native_arch}":
                raise RuntimeError(f"Native Linux image required: {image}")
        if self.state.exists():
            raise RuntimeError("Setup requires a new state directory")
        self.state.mkdir(mode=0o700)
        with self.step("Private state and TLS certificates"):
            for name in ("gradle", "java-bootstrap"):
                (self.state / name).mkdir()
            tls = certificates(self.state, "pilot-db")
            (self.state / "java-bootstrap/ca.pem").write_bytes((tls / "ca.pem").read_bytes())
            password = {role: secrets.token_hex(24) for role in
                        ("root", "schema", "reader", "approver", "worker", "backend")}
            (self.state / "mysql-root.password").write_text(password["root"], encoding="utf-8")
            (self.state / "compose-port").write_text(str(self.port), encoding="utf-8")
        self.finish_setup(password)

    def recover(self):
        self.assert_owner()
        if not self.state.is_dir() or (self.state / "setup-ready").exists():
            raise RuntimeError("Recovery requires an incomplete setup state")
        if self.docker_run(["ps", "-q", "--filter", f"label=com.docker.compose.project={PROJECT}"]):
            raise RuntimeError("Stop the pilot before recovery")
        db_id = self.compose_run(["ps", "-a", "-q", "pilot-db"])
        if not re.fullmatch(r"[0-9a-f]{12,64}", db_id):
            raise RuntimeError("Expected exactly one existing pilot database container")
        mount = self.docker_run(["container", "inspect", "--format",
            '{{range .Mounts}}{{if eq .Destination "/run/secrets/pilot_mysql_password"}}{{.Source}}{{end}}{{end}}', db_id])
        if mount != str(self.state / "mysql-root.password"):
            raise RuntimeError("Pilot database secret mount does not match this state directory")
        root_password = (self.state / "mysql-root.password").read_text()
        if not re.fullmatch(r"[0-9a-f]{48}", root_password):
            raise RuntimeError("Invalid generated pilot database credentials")
        with self.step("Recovery read-only ledger and schema check"):
            self.compose_run(["start", "pilot-db"])
            try:
                wait_for_mysql(self.sql, self.port)
                tables = set(self.sql(
                    f"SELECT TABLE_NAME FROM information_schema.tables WHERE TABLE_SCHEMA='{SCHEMA}';"
                ).splitlines())
                for table in ("CATALOG_IMAGE_RUN", "CATALOG_IMAGE_JOB"):
                    if table in tables and self.sql(f"SELECT COUNT(*) FROM {SCHEMA}.{table};") != "0":
                        raise RuntimeError("Pilot approval or image job data exists; recovery refused")
                accounts = self.sql("SELECT COUNT(*) FROM mysql.user WHERE LEFT(User, 6)='pilot_' "
                                    "OR LEFT(User, 8)='catalog_';")
                if tables or accounts != "0":
                    raise RuntimeError("Pilot database is partially initialized; preserved for review")
            finally:
                self.stop_services("pilot-db")
        password = {role: secrets.token_hex(24) for role in ("schema", "reader", "approver", "worker", "backend")}
        password["root"] = root_password
        self.finish_setup(password)

    def finish_setup(self, password):
        try:
            with self.step("Compose startup and MySQL readiness"):
                self.compose_run(["up", "-d", "--no-build", "--pull", "never", "pilot-db", "pilot-java"])
                self.assert_owner()
                wait_for_mysql(self.sql, self.port)
            with self.step("Java 21 and writable checkout"):
                version = self.jvm_run(["java", "--version"])
                if not re.match(r"^openjdk 21(?:[.\s]|$)", version):
                    raise RuntimeError("Java 21 required")
                print(version.splitlines()[0], flush=True)
                self.jvm_run(["bash", "-c",
                             'test -w "$PWD" && test -w "$GRADLE_USER_HOME" && test -w "$1" && test -r ./gradlew || '
                             '{ printf "Permission denied: checkout, Gradle home or bootstrap\n" >&2; exit 1; }',
                             "pilot", str(CONTAINER_BOOTSTRAP)], cwd=CONTAINER_REPO / "backend")
            initialize(self.state, self.port, PROJECT, DB_URL, "pilot-db-unverified", password,
                       self.sql, self.jvm_run, JVM_ENV, inventory_url=f"jdbc:mysql://127.0.0.1:3306/{SCHEMA}",
                       java_state=self.state / "java-bootstrap", execution_repo=CONTAINER_REPO,
                       execution_bootstrap=CONTAINER_BOOTSTRAP, step=self.step, prebuild_tools=True)
            with self.step("Persistent MySQL recreation"):
                self.stop_services("pilot-java")
                before = self.sql(SNAPSHOT)
                old = self.compose_run(["ps", "-q", "pilot-db"])
                self.compose_run(["up", "-d", "--force-recreate", "--no-deps",
                                  "--no-build", "--pull", "never", "pilot-db"])
                self.assert_owner()
                wait_for_mysql(self.sql, self.port)
                if not old or old == self.compose_run(["ps", "-q", "pilot-db"]) or before != self.sql(SNAPSHOT):
                    raise RuntimeError("Pilot DB persistence check failed")
            with self.step("Worker TLS status"):
                self.check_worker()
            (self.state / "setup-ready").touch()
            self.report("Persistent MySQL recreation, worker TLS and original plan verified")
        except BaseException as failure:
            if isinstance(failure, RuntimeError):
                self.report(f"Pilot setup: {failure}")
            try:
                self.stop()
            except RuntimeError:
                self.report("Pilot cleanup failed; inspect the isolated project before retrying")
            raise

    def worker_status(self):
        evidence = (self.state / "evidence.txt").read_text()
        run_id = re.search(r"\brun=([0-9a-f-]{36})\b", evidence).group(1)
        plan = self.state / "java-bootstrap/catalog-pilot-plan.json"
        if f"file_sha256={sha256(plan.read_bytes()).hexdigest()}\n" not in evidence:
            raise RuntimeError("Pilot plan file digest changed")
        classpath = (ROOT / "tools/build/ugc-operational-classpath.txt").read_text().strip()
        status = self.jvm_run(
            ["bash", "-c", 'source "$1"; shift; exec java -cp "$@"', "pilot",
             CONTAINER_WORKER_ENV, classpath,
             "com.sakezuki.tools.migration.CatalogImageExecution", "status", run_id],
            cwd=CONTAINER_REPO / "tools", service="pilot-worker",
        )
        print("Worker (TLS verified) job status:", json.dumps(json.loads(status), ensure_ascii=False))

    def verify(self):
        self.assert_owner()
        if not (self.state / "setup-ready").is_file():
            raise RuntimeError("Completed setup evidence is required")
        self.compose_run(["start", "pilot-db"])
        wait_for_mysql(self.sql, self.port)
        self.check_worker()

    def check_worker(self):
        try:
            self.compose_run(["up", "-d", "--no-deps", "--no-build", "--pull", "never", "pilot-worker"])
            self.assert_owner()
            self.worker_status()
        finally:
            self.stop_services("pilot-worker")

    def status(self):
        self.assert_owner()
        print(self.compose_run(["--profile", "worker", "--profile", "inventory", "--profile", "approver", "ps", "-a"]))
        if (self.state / "setup-ready").is_file():
            print((self.state / "evidence.txt").read_text().strip())

    def stop(self):
        self.stop_services("pilot-worker", "pilot-approver", "pilot-inventory", "pilot-java", "pilot-db")

    def stop_services(self, *services):
        self.assert_owner()
        profiles = ["--profile", "worker", "--profile", "inventory", "--profile", "approver"]
        existing = set(self.compose_run(profiles + ["ps", "-a", "--services"]).splitlines())
        targets = [service for service in services if service in existing]
        if targets:
            self.compose_run(profiles + ["stop", *targets])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("check", "setup", "recover", "verify", "status", "stop", "pilot", "ui"))
    parser.add_argument("state", type=Path)
    parser.add_argument("operation", nargs="?", choices=("preflight", "register", "first", "remaining", "pause", "resume", "report", "start", "api", "status", "stop"))
    parser.add_argument("--port", type=int, default=3387)
    parser.add_argument("--sudo", action="store_true", help="Use sudo -n for the local Docker socket only")
    options = parser.parse_args()
    operations = {
        "pilot": ("preflight", "register", "first", "remaining", "pause", "resume", "report"),
        "ui": ("preflight", "start", "api", "status", "stop"),
    }
    if options.operation not in operations.get(options.action, (None,)):
        parser.error("invalid operation for this command")
    os.umask(0o077)
    state = options.state.resolve()
    if not all(re.fullmatch(r"/[A-Za-z0-9_./-]+", str(path)) for path in (state, ROOT)):
        parser.error("Use absolute paths without spaces or special characters")
    if state == ROOT or state.is_relative_to(ROOT) or ROOT.is_relative_to(state):
        parser.error("Keep the private pilot state directory outside the checkout")
    if not 1024 <= options.port <= 65535 or options.port in (3307, 8387, 3087):
        parser.error("Invalid pilot DB port")
    port_record = state / "compose-port"
    port = int(port_record.read_text()) if port_record.is_file() else options.port
    if not 1024 <= port <= 65535 or port in (3307, 8387, 3087):
        parser.error("Invalid saved pilot DB port")
    owner = sha256(os.fsencode(state)).hexdigest()
    settings = dict(PILOT_STATE=state, PILOT_REPO=ROOT, PILOT_UID=os.getuid(), PILOT_GID=os.getgid(),
                    PILOT_PORT=port, PILOT_OWNER=owner)
    with NamedTemporaryFile(mode="w", suffix=".env") as config:
        config.write("".join(f"{key}={value}\n" for key, value in settings.items()))
        config.flush()
        pilot = Pilot(state, port, options.sudo, config.name)
        if options.action == "check":
            pilot.check()
        else:
            # Serialize local management of the single pilot project. No actions target production.
            lock_path = f"/tmp/{PROJECT}-{os.getuid()}.lock"
            lock_fd = os.open(lock_path, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
            with os.fdopen(lock_fd, "w") as lock:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                if options.action == "pilot":
                    from catalog_image_pilot_run import execute
                    execute(pilot, options.operation)
                elif options.action == "ui":
                    from catalog_image_pilot_ui import execute
                    execute(pilot, options.operation)
                else:
                    getattr(pilot, options.action)()


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, ValueError) as failure:
        raise SystemExit(f"Pilot preflight: {failure}") from None
