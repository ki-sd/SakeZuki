"""Operate the single reviewed OCI image pilot without replacing its DB or plan."""
from contextlib import contextmanager
from getpass import getpass, GetPassWarning
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from threading import Event, Thread
from time import monotonic
import warnings

from prepare_catalog_image_pilot import ROOT, SCOPE_SHA

RUN = "c22aa0c3-615b-4623-a3e6-740b9c7b4944"
PLAN_SHA = "8f45fb0dd37d316f78d709494d40adf152e9e031e38caeb1e3d4910f7104157a"
FILE_SHA = "a6cf90728f57074edc47b55a58bd8fae4f5cf4e9bda8b2e28e63baff8c006738"
SCOPE = "1,83,548,557,1114,1179,1447,2717,2959,4508,4519,7159,7235,7412,7666,7690,7715,7908,7981,7990"
PLAN = "/workspace/bootstrap/catalog-pilot-plan.json"
OWNER = 1
BUCKETS = {"STAGING": "sakezuki-images-staging", "PRIVATE_DELIVERY": "sakezuki-images-private-delivery",
           "DELIVERY": "sakezuki-images-delivery"}
MAIN = "com.sakezuki.tools.migration.CatalogImageExecution"
OPERATING_WORKER = "sakezuki-img03d-worker"
TOOLS = Path("/workspace/repo/tools")
OBJECT_KEY = r"asset/[a-f0-9-]{36}/image-v[0-9]+/[a-f0-9]{64}\.(?:jpg|png)"


def verify_plan(pilot):
    if not (pilot.state / "setup-ready").is_file():
        raise RuntimeError("Completed setup evidence is required")
    path = pilot.state / "java-bootstrap/catalog-pilot-plan.json"
    if sha256(path.read_bytes()).hexdigest() != FILE_SHA:
        raise RuntimeError("OCI pilot plan file SHA does not match the reviewed plan")
    evidence = (pilot.state / "evidence.txt").read_text()
    for value in (f"plan_sha={PLAN_SHA}", f"scope_sha={SCOPE_SHA}", f"run={RUN}", "owner_fixture_no=1"):
        if value not in evidence.split():
            raise RuntimeError("OCI pilot evidence does not match the reviewed run")
    for certificate in ("ca.pem", "server.pem"):
        result = subprocess.run(["openssl", "x509", "-checkend", "86400", "-noout",
                                 "-in", str(pilot.state / "tls" / certificate)], capture_output=True)
        if result.returncode:
            raise RuntimeError("Pilot CA and server certificate must have at least one day remaining")


def verify_isolation(pilot):
    pilot.assert_owner()
    db = pilot.compose_run(["ps", "-q", "pilot-db"])
    if not re.fullmatch(r"[0-9a-f]{12,64}", db):
        raise RuntimeError("Expected the existing running pilot database")
    mounts = pilot.docker_run(["container", "inspect", "--format",
        '{{range .Mounts}}{{if eq .Destination "/var/lib/mysql"}}{{.Name}} {{end}}'
        '{{if eq .Destination "/run/secrets/pilot_mysql_password"}}{{.Source}} {{end}}{{end}}', db]).split()
    if set(mounts) != {"sakezuki-img03c-it_pilot-db-data", str(pilot.state / "mysql-root.password")}:
        raise RuntimeError("Pilot database mount contract changed")
    networks = pilot.docker_run(["container", "inspect", "--format",
        '{{range $name, $value := .NetworkSettings.Networks}}{{$name}} {{end}}', db]).split()
    if networks != ["sakezuki-img03c-it_default"]:
        raise RuntimeError("Pilot database is not isolated on the expected network")
    if (ROOT / ".env").exists():
        raise RuntimeError("Use the dedicated pilot checkout")


def build_current(pilot):
    # Stamp the reviewed revision and generated classpath. Verify visible runtime paths in the worker.
    rev = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if subprocess.check_output(["git", "status", "--porcelain", "--", "tools", "backend", "scripts/catalog_image_pilot_run.py",
                                "scripts/manage_catalog_image_pilot.py", "scripts/prepare_catalog_image_pilot.py",
                                "compose.img03c-pilot.yaml"], cwd=ROOT, text=True).strip():
        raise RuntimeError("Use a clean checkout of the reviewed pilot commit")
    path = ROOT / "tools/build/ugc-operational-classpath.txt"
    mark = pilot.state / "pilot-build.json"
    previous = json.loads(mark.read_text()) if mark.is_file() else {}
    if path.is_file():
        expected = {"revision": rev, "classpath_sha": sha256(path.read_bytes()).hexdigest()}
        if previous == expected:
            try:
                return classpath(path, pilot.state)
            except RuntimeError:
                pass  # Build outputs or cache entries may have been cleaned independently.
    with service(pilot, "pilot-java"):
        pilot.jvm_run(["bash", "./gradlew", "-q", "ugcOperationalClasspath"], cwd=TOOLS)
    result = classpath(path, pilot.state)
    mark.write_text(json.dumps({"revision": rev, "classpath_sha": sha256(path.read_bytes()).hexdigest()}))
    return result


def classpath(path, state):
    raw = path.read_text().strip()
    if not raw or not all(re.fullmatch(r"/workspace/(?:repo|gradle)/[a-zA-Z0-9_./+@=~-]+", p)
                          and ".." not in Path(p).parts for p in raw.split(":")):
        raise RuntimeError("Unexpected pilot classpath")
    for entry in map(Path, raw.split(":")):
        if entry.suffix != ".jar":
            continue
        mount = Path("/workspace") / entry.parts[2]
        root = ROOT if mount.name == "repo" else state / "gradle"
        if not (root / entry.relative_to(mount)).is_file():
            raise RuntimeError("A pilot runtime dependency is missing")
    if not (ROOT / "tools/build/classes/java/main/com/sakezuki/tools/migration/CatalogImagePilotReport.class").is_file():
        raise RuntimeError("Pilot runtime class is missing")
    return raw


@contextmanager
def service(pilot, name):
    profile = ["--profile", "worker", "--profile", "approver"]
    already_running = bool(pilot.compose_run(profile + ["ps", "-q", name]))
    try:
        if not already_running:
            pilot.compose_run(["up", "-d", "--no-deps", "--no-build", "--pull", "never", name])
        pilot.assert_owner()
        yield
    finally:
        if not already_running:
            pilot.stop_services(name)


def cli(pilot, cp, args, role="worker", **kwargs):
    role_file = f"/workspace/credentials/{role}.env"
    return pilot.jvm_run(
        ["bash", "-c", 'set -e; source "$1"; shift; '
         'test "$IMG03C_EXECUTION_JDBC_URL" = jdbc:mysql://pilot-db:3306/sakezuki_img03c_it; '
         'test "$IMG03C_EXECUTION_MODE" = PRODUCTION; exec java -cp "$@"',
         "pilot", role_file, cp, MAIN, *args],
        cwd=TOOLS, service=f"pilot-{role}", **kwargs,
    )


def report(pilot, cp):
    data = json.loads(cli(pilot, cp, ["pilot-report", RUN]))
    runs = data["run"]
    if runs:
        run = runs[0]
        expected = {"id": RUN, "plan_sha": PLAN_SHA, "scope_sha": SCOPE_SHA, "owner_no": OWNER,
                    "execution_mode": "PRODUCTION", "use_scope": "PERSONAL", "max_jobs": 20, "allow_fallback": True}
        if any(run.get(key) != value for key, value in expected.items()):
            raise RuntimeError("Existing approval does not match the reviewed pilot")
    rows = data["objects"]
    jobs = {row["sake_no"]: row for row in rows}
    plan = json.loads((pilot.state / "java-bootstrap/catalog-pilot-plan.json").read_text())
    scope = set(map(int, SCOPE.split(",")))
    sources = {item["catalog"]["no"]: item["catalog"]["sourceId"] for item in plan["plan"]["items"]
               if item["catalog"]["no"] in scope}
    wrong_scope = jobs and (set(jobs) != scope or any(sources.get(no) != row["source_id"]
                                                     for no, row in jobs.items()))
    if wrong_scope or any(row["public_link"] for row in rows):
        raise RuntimeError("Pilot work ledger or public image linkage changed")
    return data, jobs


def verify_success(data, jobs):
    successful = {n for n, row in jobs.items() if row["state"] == "SUCCEEDED"}
    objects = {}
    for row in data["objects"]:
        if row["sake_no"] in successful:
            objects.setdefault(row["sake_no"], []).append(row)
    for no in successful:
        rows = objects.get(no, [])
        if {row["storage_area"] for row in rows} != {"STAGING", "DELIVERY"} or len(rows) != 2:
            raise RuntimeError("Successful job is missing its object pair")
        for row in rows:
            extension = {"image/jpeg": "jpg", "image/png": "png"}.get(row["transformed_mime"])
            expected_key = f'asset/{row["asset_id"]}/{row["transform_version"]}/{row["transformed_sha256"]}.{extension}'
            if (row["object_key"] != expected_key or row["storage_state"] != "VERIFIED" or row["stored_bytes"] != row["transformed_bytes"]
                    or row["stored_sha256"] != row["transformed_sha256"] or not row["verified_at"]
                    or not re.fullmatch(OBJECT_KEY, row["object_key"] or "")):
                raise RuntimeError("Successful job has inconsistent object verification")
    return len(successful)


def secret_input(prompt):
    with warnings.catch_warnings():
        warnings.simplefilter("error", GetPassWarning)
        try:
            return getpass(prompt).strip()
        except GetPassWarning:
            raise RuntimeError("Unable to disable credential echo") from None


def read_credentials():
    if not sys.stdin.isatty():
        raise RuntimeError("R2 credentials require an interactive OCI terminal")
    endpoint = secret_input("R2 account HTTPS endpoint: ")
    if not re.fullmatch(r"https://[a-f0-9]{32}\.r2\.cloudflarestorage\.com/?", endpoint):
        raise RuntimeError("Invalid R2 account HTTPS endpoint")
    env = {"JAVA_TOOL_OPTIONS": "-XX:ActiveProcessorCount=1 -Xmx384m", "IMG03C_EXECUTE_CONFIRM": "production-private",
           "IMG03C_PILOT_REPORT": "true", "IMG03C_MIN_INTERVAL_MS": "1500", "IMAGE_DELIVERY_R2_BUCKET": BUCKETS["DELIVERY"]}
    for role in ("STAGING", "PRIVATE_DELIVERY"):
        prefix = f"IMAGE_{role}_R2_"
        env.update({prefix + "ENDPOINT": endpoint, prefix + "BUCKET": BUCKETS[role], prefix + "REGION": "auto"})
        for suffix in ("ACCESS_KEY_ID", "SECRET_ACCESS_KEY"):
            value = secret_input(f"{role} {suffix}: ")
            if not re.fullmatch(r"[A-Za-z0-9+/=_-]{16,128}", value):
                raise RuntimeError("Invalid R2 credential format")
            env[prefix + suffix] = value
    if env["IMAGE_STAGING_R2_ACCESS_KEY_ID"] == env["IMAGE_PRIVATE_DELIVERY_R2_ACCESS_KEY_ID"]:
        raise RuntimeError("Use distinct staging and private-delivery credentials")
    return env


def record_events(path, output):
    with path.open("a", encoding="utf-8") as record:
        for line in output.splitlines():
            if re.fullmatch(rf"pilot-object {RUN} [0-9]+ (STAGING|PRIVATE_DELIVERY) {OBJECT_KEY} (CREATED|REUSED)", line):
                print(line, file=record)
            elif re.fullmatch(rf"pilot-attempt {RUN}(?: [0-9]+){{6}}", line):
                print(line, file=record)


def write_manifest(pilot, data):
    audit = pilot.state / "pilot-events.log"
    events = audit.read_text().splitlines() if audit.exists() else []
    history = {}
    attempts = []
    for line in events:
        fields = line.split()
        if fields[0] == "pilot-object":
            _, _, no, role, key, outcome = fields
            history.setdefault((int(no), role, key), []).append(outcome)
        else:
            _, _, no, generation, origin, get, put, elapsed = fields
            attempts.append(dict(zip(("sake_no", "generation", "origin_attempts", "r2_get_attempts",
                                      "r2_put_attempts", "elapsed_ms"),
                                     map(int, (no, generation, origin, get, put, elapsed)))))
    for row in data["objects"]:
        role = row["storage_area"]
        if role is None:
            continue
        role = "PRIVATE_DELIVERY" if role == "DELIVERY" else role
        row["bucket_role"], row["bucket"] = role, BUCKETS[role]
        records = history.get((row["sake_no"], role, row["object_key"]), [])
        row["observed_object_actions"] = records
        row["creation_observed"] = ("CREATED" if "CREATED" in records else
                                    "REUSED" if records else "UNKNOWN")
    counts = {name: sum(attempt[name] for attempt in attempts)
              for name in ("origin_attempts", "r2_get_attempts", "r2_put_attempts")}
    document = {"run_uuid": RUN, **data, "observed_attempts": attempts, "observed_request_totals": counts,
                "request_coverage": "observed SDK/origin attempts only; interruption can leave unknown observations"}
    path = pilot.state / "pilot-manifest.json"
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(document, ensure_ascii=False, indent=2) + "\n")
    temp.replace(path)
    print(f"Manifest: {path}", flush=True)


@contextmanager
def resource_samples(pilot):
    stop = Event()
    path = pilot.state / "pilot-resources.log"

    def observe():
        with path.open("a", encoding="utf-8") as log:
            while not stop.is_set():
                try:
                    print(pilot.docker_run(["stats", "--no-stream",
                          "--format", "{{.Name}} {{.CPUPerc}} {{.MemUsage}}",
                          "sakezuki-img03c-it-pilot-db-1", "sakezuki-img03c-it-pilot-worker-1"]), file=log)
                    memory = Path("/proc/meminfo").read_text().splitlines()
                    print(*(line for line in memory if line.startswith(("MemAvailable:", "SwapTotal:", "SwapFree:"))),
                          file=log)
                    print(*(line for line in Path("/proc/vmstat").read_text().splitlines()
                            if line.startswith(("pswpin ", "pswpout "))), file=log)
                except (RuntimeError, OSError):
                    print("Sample unavailable", file=log)
                log.flush()
                stop.wait(3)
    thread = Thread(target=observe, daemon=True)
    thread.start()
    started = monotonic()
    try:
        yield
    finally:
        stop.set()
        thread.join(6)
        with path.open("a", encoding="utf-8") as log:
            print(f"batch_wall_seconds={monotonic()-started:.2f}", file=log)


def production_health(pilot):
    try:
        result = subprocess.run(["curl", "-q", "--noproxy", "*", "-fsS", "--max-time", "8",
                                 "http://127.0.0.1/api/health/ready"], capture_output=True, text=True)
        up = result.returncode == 0 and json.loads(result.stdout).get("status") == "UP"
    except (OSError, ValueError, AttributeError):
        up = False
    with (pilot.state / "pilot-resources.log").open("a", encoding="utf-8") as log:
        print(f"production_readiness={'UP' if up else 'UNAVAILABLE'}", file=log)
    return up


def batch_limit(operation, count, reviewed):
    if operation == "first":
        return max(0, 5 - count)
    if count < 5 or not reviewed:
        raise RuntimeError("First five must be verified and pause/resume rehearsed before the remaining batch")
    return 20 - count


def assert_no_pilot_ui(docker):
    for service in ("pilot-edge", "pilot-frontend", "pilot-backend"):
        if docker(["ps", "-q", "--filter", "label=com.docker.compose.project=sakezuki-img03c-it",
                   "--filter", f"label=com.docker.compose.service={service}"]):
            raise RuntimeError("Stop the isolated pilot UI before running image migration")


def assert_no_operating_worker(docker):
    if docker(["ps", "-q", "--filter", f"name=^/{OPERATING_WORKER}$"]):
        raise RuntimeError("An operating catalog migration is still running")


def execute(pilot, operation):
    if operation in ("first", "remaining"):
        assert_no_operating_worker(pilot.docker_run)
        assert_no_pilot_ui(pilot.docker_run)
    verify_plan(pilot)
    verify_isolation(pilot)
    cp = build_current(pilot)
    with service(pilot, "pilot-worker"):
        verified = cli(pilot, cp, ["verify", PLAN, SCOPE])
        if verified != f"plan_sha={PLAN_SHA} scope_sha={SCOPE_SHA} approved_candidates=20 run={RUN}":
            raise RuntimeError("Independent plan verification failed")
        data, jobs = report(pilot, cp)
        count = verify_success(data, jobs)
        print(f"{RUN}: 20 images; owner={OWNER}; PRIVATE_DELIVERY; verified={count}; "
              f"external_io={'enabled after credential input' if operation in ('first', 'remaining') else 'none'}",
              flush=True)
        review = pilot.state / "pilot-first-five-reviewed"
        active = data["run"][0] if data["run"] else None

        if not jobs and operation in ("preflight", "register"):
            cli(pilot, cp, ["pilot-plan-check", PLAN, SCOPE])
        if operation == "preflight":
            with service(pilot, "pilot-approver"):
                cli(pilot, cp, ["pilot-approver-check"], role="approver")
        elif operation == "register":
            if not active:
                with service(pilot, "pilot-approver"):
                    cli(pilot, cp, ["approve", PLAN, SCOPE, str(OWNER), "20", "allow-fallback"], role="approver")
            if not jobs:
                cli(pilot, cp, ["enqueue", PLAN, SCOPE])
        elif operation in ("pause", "resume", "first", "remaining"):
            if not active or len(jobs) != 20 or any(row["live_lease"] for row in jobs.values()):
                raise RuntimeError("Complete registration and wait for any live worker lease")
            if active["blocked_count"] >= 3 or active["cooldown_active"]:
                raise RuntimeError("Run has a source/storage block or cooldown; review the ledger before continuing")
            if operation in ("pause", "resume"):
                required = "ACTIVE" if operation == "pause" else "PAUSED"
                if active["state"] != required:
                    raise RuntimeError("Unexpected state for pause/resume")
                with service(pilot, "pilot-approver"):
                    cli(pilot, cp, [operation, RUN], role="approver")
                after, _ = report(pilot, cp)
                expected = "PAUSED" if operation == "pause" else "ACTIVE"
                if after["run"][0]["state"] != expected or after["run"][0]["generation"] <= active["generation"]:
                    raise RuntimeError("Pause/resume transition was not recorded")
                if operation == "resume" and count == 5 and all(
                        row["state"] in ("SUCCEEDED", "PENDING") for row in jobs.values()):
                    review.write_text(RUN + "\n")
            else:
                if active["state"] != "ACTIVE" or any(row["state"] in ("FAILED", "EXCLUDED", "CANCELLED")
                                                      for row in jobs.values()):
                    raise RuntimeError("Pilot contains final errors or is not active")
                limit = batch_limit(operation, count, review.is_file() and review.read_text().strip() == RUN)
                if limit:
                    if not production_health(pilot):
                        raise RuntimeError("Production readiness is unavailable; batch not started")
                    env = read_credentials()
                    try:
                        with resource_samples(pilot):
                            cli(pilot, cp, ["--execute", RUN, str(limit)], env=env,
                                observe_stdout=lambda out: record_events(pilot.state / "pilot-events.log", out))
                    finally:
                        env.clear()
                        production_health(pilot)
                        latest, _ = report(pilot, cp)
                        write_manifest(pilot, latest)
                    latest, latest_jobs = report(pilot, cp)
                    achieved = verify_success(latest, latest_jobs)
                    if achieved != (5 if operation == "first" else 20):
                        raise RuntimeError("Batch did not reach its verified target; inspect the manifest before retry")
                    return
        latest, latest_jobs = report(pilot, cp)
        verify_success(latest, latest_jobs)
        write_manifest(pilot, latest)
