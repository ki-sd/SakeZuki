"""Operate one approved PERSONAL catalog migration from a dedicated OCI checkout."""
import argparse
from contextlib import contextmanager
import fcntl
from hashlib import file_digest
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
from threading import Event, Thread
from time import monotonic
from types import SimpleNamespace

from catalog_image_pilot_run import (
    BUCKETS, OPERATING_WORKER, assert_no_operating_worker, assert_no_pilot_ui,
    production_health, read_credentials, secret_input, verify_success,
)
from prepare_catalog_image_pilot import ROOT, run

JAVA = "eclipse-temurin:21-jdk"
MAIN = "com.sakezuki.tools.migration.CatalogImageExecution"
DRY = "com.sakezuki.tools.migration.CatalogImageDryRun"
TOOL_PATH = "/workspace/repo/tools"
FLAG = "stop-requested"


def write_json(path, data):
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n")
    temporary.replace(path)


def digest(path):
    with path.open("rb") as source:
        return file_digest(source, "sha256").hexdigest()


@contextmanager
def locked(path):
    fd = os.open(path, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


class Operating:
    def __init__(self, state, sudo):
        self.state = state
        self.engine = (["sudo", "-n"] if sudo else []) + ["docker", "--host=unix:///var/run/docker.sock"]
        self.roles = {}
        self.base = ["run", "--rm", "-i", "--pull", "never", "--user", f"{os.getuid()}:{os.getgid()}",
                     "-e", "HOME=/tmp", "-w", TOOL_PATH,
                     "-e", "GRADLE_USER_HOME=/workspace/state/gradle",
                     "-v", f"{ROOT}:/workspace/repo", "-v", f"{state}:/workspace/state"]
        self.conf = state / "operating.json"

    def docker(self, args, **kw):
        return run(self.engine + args, command=f"docker {args[0]}", **kw).strip()

    def configure(self, database, owner, ca):
        if self.state.exists() or not database or not owner or owner < 1 or ca is None:
            raise RuntimeError("Configure a new state directory with the verified database, owner and CA")
        if not re.fullmatch(r"[A-Za-z0-9_]+", database) or database.lower().endswith("_it"):
            raise RuntimeError("Expected an operating database name")
        run(["openssl", "x509", "-in", str(ca), "-checkend", "86400", "-noout"])
        self.state.mkdir(mode=0o700)
        (self.state / "gradle").mkdir()
        shutil.copyfile(ca, self.state / "mysql-ca.pem")
        write_json(self.conf, {"database": database, "owner": owner})
        self.docker(self.base + ["--memory", "1152m", JAVA, "bash", "-ec",
                    'cp "$JAVA_HOME/lib/security/cacerts" /workspace/state/truststore; '
                    'keytool -importcert -noprompt -alias image-operating-db -file /workspace/state/mysql-ca.pem '
                    '-keystore /workspace/state/truststore -storepass changeit; '
                    'bash ./gradlew --no-daemon --max-workers=1 -q ugcOperationalClasspath'], timeout=900,
                    public_build=True)
        cp = ROOT / "tools/build/ugc-operational-classpath.txt"
        write_json(self.state / "build.json", {"commit": revision(), "classpath": digest(cp)})

    def contract(self):
        return json.loads(self.conf.read_text())

    def settings(self, role):
        if role in self.roles:
            return self.roles[role].copy()
        cfg = self.contract()
        url = f"jdbc:mysql://127.0.0.1:3307/{cfg['database']}"
        env = {"JAVA_TOOL_OPTIONS": "-Xmx384m -XX:ActiveProcessorCount=1 "
               "-Djavax.net.ssl.trustStore=/workspace/state/truststore -Djavax.net.ssl.trustStorePassword=changeit"}
        if role:
            user = secret_input(f"{role} DB account: ")
            password = secret_input(f"{role} DB password: ")
            if not re.fullmatch(r"[a-zA-Z0-9_.-]{1,32}", user) or not password or "\n" in password:
                raise RuntimeError("Invalid database account input")
            if role == "planner":
                env.update(IMG03C_JDBC_URL=url, IMG03C_INVENTORY_SSL_MODE="VERIFY_IDENTITY",
                           IMG03C_DB_USER=user, IMG03C_DB_PASSWORD=password)
            else:
                env.update(IMG03C_EXECUTION_JDBC_URL=url, IMG03C_EXECUTION_MODE="PRODUCTION")
                env[f"IMG03C_{role.upper()}_DB_USER"] = user
                env[f"IMG03C_{role.upper()}_DB_PASSWORD"] = password
        self.roles[role] = env
        return env.copy()

    def command(self, main, args, worker=False):
        cp = ROOT / "tools/build/ugc-operational-classpath.txt"
        if json.loads((self.state / "build.json").read_text()) != {"commit": revision(), "classpath": digest(cp)}:
            raise RuntimeError("Rebuild the approved checkout classpath before execution")
        entries = cp.read_text().strip()
        if any(not entry.startswith(("/workspace/repo/", "/workspace/state/gradle/"))
               for entry in entries.split(":")):
            raise RuntimeError("Unexpected worker classpath")
        base = self.base.copy()
        # Existing build artifacts and credentials stay outside Docker's environment metadata.
        base[-3] += ":ro"
        if worker:
            base += ["--name", OPERATING_WORKER]
        return self.engine + base + ["--network", "host", "--memory", "768m", "--memory-swap", "768m",
                "--cpu-shares", "128", JAVA, "bash", "-ec",
                'unset HTTP_PROXY HTTPS_PROXY ALL_PROXY http_proxy https_proxy all_proxy; source /dev/stdin; exec "$@"',
                "sakezuki", "java", "-cp", entries, main, *map(str, args)]

    def java(self, main, args, role=None):
        return run(self.command(main, args), input_text=exports(self.settings(role)),
                   command=f"operating {args[0]}", timeout=900).strip()

    def preflight(self):
        cfg = self.contract()
        info = json.loads(self.java(DRY, ["--operating-preflight", cfg["owner"]], "planner"))
        if info["database"] != cfg["database"]:
            raise RuntimeError("Wrong operating schema")
        print(json.dumps({key: value for key, value in info.items() if key != "reserved"}, ensure_ascii=False))
        return info

    def plan(self):
        path = self.state / "plan.json"
        if path.exists():
            raise RuntimeError("Existing operating plan retained")
        info = self.preflight()
        path.write_text(self.java(DRY, ["--operating-plan", self.contract()["owner"]], "planner") + "\n")
        review = json.loads(self.java(DRY, ["--operating-candidates", "/workspace/state/plan.json"]))
        reserved = set(info["reserved"])
        scope = sorted(set(review["eligible"]) - reserved)
        excluded = review["excluded"] | {str(no): "EXISTING_JOB" for no in reserved.intersection(review["eligible"])}
        write_json(self.state / "plan-review.json", {"baseline": 4037, "total": len(scope), "preflight": info,
                                                    "excluded": excluded})
        print(f"Eligible {len(scope)}; delta from 4037: {len(scope) - 4037}; excluded {len(excluded)}")
        if not 1 <= len(scope) <= 4037:
            raise RuntimeError("Review the observed count against the V16 maximum before approval")
        csv = ",".join(map(str, scope))
        identity = self.java(MAIN, ["verify", "/workspace/state/plan.json", csv])
        values = dict(re.findall(r"(\w+)=([^\s]+)", identity))
        write_json(self.state / "scope.json", {"csv": csv, "id": values["run"], "size": len(scope),
                   "plan_sha": values["plan_sha"], "scope_sha": values["scope_sha"], "file_sha": digest(path)})
        print(identity, flush=True)

    def scope(self):
        meta = json.loads((self.state / "scope.json").read_text())
        if digest(self.state / "plan.json") != meta["file_sha"]:
            raise RuntimeError("Plan file SHA changed")
        actual = self.java(MAIN, ["verify", "/workspace/state/plan.json", meta["csv"]])
        if actual != (f'plan_sha={meta["plan_sha"]} scope_sha={meta["scope_sha"]} '
                      f'approved_candidates={meta["size"]} run={meta["id"]}'):
            raise RuntimeError("Operating plan identity changed")
        return meta

    def registered(self, meta):
        return json.loads(self.java(MAIN, ["pilot-report", meta["id"]], "worker"))

    def verify_backup(self):
        evidence = json.loads((self.state / "backup.json").read_text())
        if evidence["schema"] != self.contract()["database"] or digest(self.state / "backup.sql") != evidence["sha256"]:
            raise RuntimeError("Verified backup file is required")

    def register(self, approved):
        meta = self.scope()
        self.verify_backup()
        if approved != meta["scope_sha"]:
            raise RuntimeError("Supply the reviewed scope SHA with --approve-scope")
        status = self.registered(meta)
        owner = self.contract()["owner"]
        if status["run"]:
            previous = status["run"][0]
            expected = {"owner_no": owner, "plan_sha": meta["plan_sha"], "scope_sha": meta["scope_sha"],
                        "max_jobs": meta["size"], "allow_fallback": True, "execution_mode": "PRODUCTION"}
            if any(previous.get(key) != val for key, val in expected.items()):
                raise RuntimeError("Existing run approval differs")
        else:
            self.java(MAIN, ["approve", "/workspace/state/plan.json", meta["csv"], owner, meta["size"],
                             "allow-fallback"], "approver")
        if not status["objects"]:
            self.java(MAIN, ["enqueue", "/workspace/state/plan.json", meta["csv"]], "worker")
        print(f"Registered {meta['id']} ({meta['size']} jobs)")

    def backup(self):
        path = self.state / "backup.sql"
        if path.exists() or shutil.disk_usage(self.state).free < 1024**3:
            raise RuntimeError("Retain the existing backup or ensure at least 1 GiB scratch space")
        if self.docker(["inspect", "--format", '{{index .Config.Labels "com.docker.compose.project"}}',
                        "sakezuki-mysql"]) != "sakezuki":
            raise RuntimeError("Expected the operating MySQL container")
        db = self.contract()["database"]
        if self.docker(["exec", "sakezuki-mysql", "sh", "-ec", 'printf %s "$MYSQL_DATABASE"']) != db:
            raise RuntimeError("Operating backup schema differs")
        estimate = self.docker(["exec", "-i", "sakezuki-mysql", "sh", "-ec",
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -N -B'],
            input_text=f"SELECT COALESCE(SUM(data_length+index_length),0) FROM information_schema.tables "
                       f"WHERE table_schema='{db}';\n")
        if not estimate.isdecimal() or shutil.disk_usage(self.state).free < max(1024**3, int(estimate) * 2):
            raise RuntimeError("Insufficient space for consistent backup and verified restore staging")
        temp = self.state / "backup.tmp"
        try:
            with temp.open("xb") as output:
                dump = subprocess.run(self.engine + ["exec", "sakezuki-mysql", "sh", "-ec",
                    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction '
                    '--quick --skip-lock-tables --no-tablespaces --set-gtid-purged=OFF '
                    '--routines --events --triggers --databases "$MYSQL_DATABASE"'],
                    stdout=output, stderr=subprocess.PIPE, timeout=3600)
            with temp.open("rb") as data:
                data.seek(max(0, temp.stat().st_size - 8192))
                if dump.returncode or b"-- Dump completed" not in data.read():
                    raise RuntimeError("Operating backup did not complete")
            temp.replace(path)
            write_json(self.state / "backup.json", {"schema": db, "bytes": path.stat().st_size,
                                                   "sha256": digest(path)})
            print(f"Backup {path}, SHA-256 {digest(path)}")
        finally:
            temp.unlink(missing_ok=True)

    def run_worker(self, slots, resume):
        meta = self.scope()
        self.verify_backup()
        assert_no_pilot_ui(self.docker)
        assert_no_operating_worker(self.docker)
        if not production_health(SimpleNamespace(state=self.state)):
            raise RuntimeError("Operating readiness must be UP")
        if resume:
            self.java(MAIN, ["full-resume", meta["id"]], "approver")
            (self.state / FLAG).unlink(missing_ok=True)
        if (self.state / FLAG).exists():
            raise RuntimeError("Stop request retained; use resume after checking the incident")
        # Open one worker JVM. Credentials enter over stdin. Nothing is persisted in Docker Config.Env.
        env = self.settings("worker")
        r2 = read_credentials()
        r2.pop("JAVA_TOOL_OPTIONS")
        env.update(r2, IMG03D_STOP_FILE=f"/workspace/state/{FLAG}")
        command = self.command(MAIN, ["--execute-full", "/workspace/state/plan.json", meta["csv"],
                                       self.contract()["owner"], slots], worker=True)
        code = stream_worker(self, command, env, meta)
        # From DB even after interruption; unobserved conditional puts remain UNKNOWN.
        self.report(meta)
        if code:
            raise RuntimeError(f"Worker exited {code}; review progress and the manifest")
        outcome = json.loads(self.java(MAIN, ["status", meta["id"]], "worker"))
        status_path = self.state / "progress.json"
        status = json.loads(status_path.read_text()) if status_path.is_file() else {}
        done = outcome.get("SUCCEEDED:", 0)
        write_json(status_path, {**status, "run": meta["id"], "states": outcome, "done": done,
                                 "total": meta["size"], "percent": round(100 * done / meta["size"], 2),
                                 "eta_seconds": 0 if done == meta["size"] else None})
        print(json.dumps(outcome))
        if outcome.get("SUCCEEDED:", 0) != meta["size"]:
            raise RuntimeError("Run stopped with unfinished or failed jobs; inspect the manifest")

    def report(self, meta):
        data = self.registered(meta)
        jobs = {row["sake_no"]: row for row in data["objects"]}
        done = verify_success(data, jobs)
        events = self.state / "progress.log"
        history = {}
        counters = {"origin": 0, "get": 0, "put": 0}
        if events.exists():
            with events.open(encoding="utf-8") as lines:
                for line in lines:
                    fields = line.split()
                    if fields[:2] == ["pilot-object", meta["id"]] and len(fields) == 6:
                        history.setdefault((fields[2], fields[3], fields[4]), set()).add(fields[5])
                    if fields[:2] == ["pilot-attempt", meta["id"]] and len(fields) == 8:
                        for key, amount in zip(counters, fields[4:7]):
                            counters[key] += int(amount)
        for row in data["objects"]:
            area = row["storage_area"]
            if area:
                area = "PRIVATE_DELIVERY" if area == "DELIVERY" else area
                row["bucket"] = BUCKETS[area]
                observed = history.get((str(row["sake_no"]), area, row["object_key"]), set())
                row["created"] = "CREATED" if "CREATED" in observed else "REUSED" if "REUSED" in observed else "UNKNOWN"
        write_json(self.state / "operating-manifest.json", {**data, "verified": done, "observed_attempts": counters})
        print(f"{done}/{meta['size']} verified; manifest: {self.state / 'operating-manifest.json'}")


def revision():
    if subprocess.check_output(["git", "status", "--porcelain", "--", "tools", "backend", __file__],
                               cwd=ROOT, text=True).strip():
        raise RuntimeError("Use an unmodified reviewed operating checkout")
    return subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()


def exports(env):
    return "".join(f"export {key}={shlex.quote(value)}\n" for key, value in env.items())


def pressured(available, swap_in, readiness):
    return available < 786432 or swap_in or not readiness


def monitor(operator, stop):
    bad = 0
    swap = None
    path = operator.state / "resources.log"
    while not stop.wait(10):
        try:
            mem = dict(line.split(":", 1) for line in Path("/proc/meminfo").read_text().splitlines())
            vm = dict(line.split() for line in Path("/proc/vmstat").read_text().splitlines())
            current = int(vm["pswpin"]), int(vm["pswpout"])
            free = int(mem["MemAvailable"].split()[0])
            ready = production_health(SimpleNamespace(state=operator.state))
            bad = bad + 1 if pressured(free, swap is not None and current[0] > swap[0], ready) else 0
            swap = current
            if bad >= 3:
                (operator.state / FLAG).touch()
                (operator.state / "stop-reason.txt").write_text("HOST_RESOURCE_OR_READINESS\n")
            with path.open("a", encoding="utf-8") as output:
                print(f"MemAvailableKiB={free} pswpin={current[0]} pswpout={current[1]} readiness={ready}", file=output)
                print(operator.docker(["stats", "--no-stream", "--format", "{{.CPUPerc}} {{.MemUsage}}", OPERATING_WORKER],
                                      timeout=8), file=output)
        except (OSError, RuntimeError, ValueError):
            continue


def stream_worker(operator, command, env, meta):
    stop = Event()
    thread = Thread(target=monitor, args=(operator, stop), daemon=True)
    thread.start()
    started = monotonic()
    recent = []
    try:
        with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, text=True) as child:
            child.stdin.write(exports(env))
            child.stdin.close()
            with (operator.state / "progress.log").open("a", encoding="utf-8", buffering=1) as log:
                for raw in child.stdout:
                    line = raw.strip()
                    if re.fullmatch(r"(?:worker-(?:start|idle) \d+ \d+|origin-start -?\d+|"
                                    r"pilot-attempt [a-f0-9-]{36}(?: \d+){6}|"
                                    r"pilot-object [a-f0-9-]{36} \d+ (?:SOPERATING_WORKERING|PRIVATE_DELIVERY) "
                                    r"asset/[a-f0-9-]{36}/image-v\d+/[a-f0-9]{64}\.(?:png|jpg) (?:CREATED|REUSED)|"
                                    r"worker-stop [A-Za-z0-9_,]*|catalog_image_execution_failed:[A-Za-z0-9_]+)", line):
                        print(line, file=log)
                    elif line.startswith("worker-progress "):
                        counts = json.loads(line.removeprefix("worker-progress "))
                        done = counts.get("SUCCEEDED:", 0)
                        now = monotonic()
                        recent.append((now, done))
                        recent = [sample for sample in recent if now - sample[0] <= 120]
                        elapsed = now - started
                        rate = (done - recent[0][1]) / max(1, now - recent[0][0])
                        eta = round((meta["size"] - done) / rate) if rate > 0 else None
                        status = {"run": meta["id"], "states": counts, "done": done, "total": meta["size"],
                                  "percent": round(100 * done / meta["size"], 2),
                                  "elapsed_seconds": round(elapsed), "per_second": round(rate, 2), "eta_seconds": eta}
                        write_json(operator.state / "progress.json", status)
                        print(json.dumps(status), flush=True)
            return child.wait()
    finally:
        env.clear()
        stop.set()
        thread.join(timeout=20)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("configure", "preflight", "backup", "plan", "register", "run", "status",
                                           "report", "stop", "pause", "resume"))
    parser.add_argument("state", type=Path)
    parser.add_argument("--sudo", action="store_true")
    parser.add_argument("--database")
    parser.add_argument("--owner", type=int)
    parser.add_argument("--ca", type=Path)
    parser.add_argument("--approve-scope")
    parser.add_argument("--threads", type=int, choices=(1, 2), default=2)
    args = parser.parse_args()
    os.umask(0o077)
    state = args.state.resolve()
    if not all(re.fullmatch(r"/[A-Za-z0-9_./-]+", str(path)) for path in (state, ROOT)) or state.is_relative_to(ROOT):
        raise RuntimeError("Use a dedicated checkout and private state outside it")
    if (ROOT / ".env").exists() or ROOT.name == "SakeZuki":
        raise RuntimeError("Use a separate operating migration checkout without the application .env")
    operator = Operating(state, args.sudo)
    if args.action == "status":
        event_log = state / "progress.log"
        slots = {}
        if event_log.exists():
            with event_log.open(encoding="utf-8") as events:
                for line in events:
                    fields = line.split()
                    if len(fields) == 3 and fields[0] in ("worker-start", "worker-idle"):
                        slots[fields[1]] = fields[2] if fields[0] == "worker-start" else "idle"
        print(json.dumps({"last_observed_slots": slots}))
        path = state / "progress.json"
        if path.exists():
            print(path.read_text())
        else:
            print("No progress sample")
        print(operator.docker(["ps", "--filter", f"name=^/{OPERATING_WORKER}$", "--format", "{{.Names}} {{.Status}}"]))
    elif args.action in ("pause", "stop"):
        if not operator.conf.is_file():
            raise RuntimeError("Expected a configured operating state")
        (state / FLAG).touch()
    else:
        with locked(f"/tmp/sakezuki-img03c-it-{os.getuid()}.lock"):
            if args.action == "configure":
                operator.configure(args.database, args.owner, args.ca)
            elif args.action == "register":
                operator.register(args.approve_scope)
            elif args.action in ("run", "resume"):
                operator.run_worker(args.threads, args.action == "resume")
            elif args.action == "report":
                operator.report(operator.scope())
            else:
                getattr(operator, args.action)()


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, ValueError, KeyError) as failure:
        raise SystemExit(f"Operating migration: {failure}") from None
