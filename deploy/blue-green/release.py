#!/usr/bin/env python3
"""Operate one SakeZuki deployment. Configuration and state are hosted outside Git."""
import argparse
import contextlib
import fcntl
import hashlib
import json
import os
import re
import secrets
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import stat
from pathlib import Path

HERE = Path(__file__).resolve().parent
SHA = re.compile(r"[0-9a-f]{40}")
DIGEST = re.compile(r"sha256:[0-9a-f]{64}")
NAME = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9_.-]*")
HOST = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9.-]*")
SLOTS = ("blue", "green")


class DeployError(Exception):
    pass


def require(condition, message):
    if not condition:
        raise DeployError(message)


def command(*args, capture=False, env=None, quiet=False, timeout=120):
    return subprocess.run(args, env=env, check=True, timeout=timeout,
                          text=True, stdout=subprocess.PIPE if capture else None,
                          stderr=subprocess.DEVNULL if quiet else None).stdout


def replace(path, data):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as output:
        temporary = Path(output.name)
        try:
            output.write(data)
            output.flush()
            os.fsync(output.fileno())
            os.chmod(temporary, 0o644 if path.suffix == ".conf" else 0o600)
            os.replace(temporary, path)
            descriptor = os.open(path.parent, os.O_DIRECTORY)
            try:
                os.fsync(descriptor)
            finally:
                os.close(descriptor)
        finally:
            temporary.unlink(missing_ok=True)


class Deployment:
    def __init__(self, root):
        self.root = root
        self.config = json.loads((root / "config.json").read_text())
        self.proxy = root / "proxy"
        self.state_path = root / "state.json"
        self.routes = self.proxy / "active.conf"
        self.static = self.proxy / "static"
        for field in ("network", "nginx", "project_prefix"):
            require(NAME.fullmatch(self.config[field]), f"Invalid {field}")
        require(HOST.fullmatch(self.config["host"]), "Invalid HTTPS host")
        require(re.fullmatch(r"ghcr\.io/[a-z0-9._/-]+", self.config["image_prefix"]), "Invalid GHCR prefix")
        require(self.config["platform"] in ("arm64", "amd64"), "Invalid platform")
        require(Path(self.config["backend_env"]).is_file(), "Configured backend environment file is missing")
        require(1 <= self.config["https_port"] <= 65535, "Invalid HTTPS port")
        require(5 <= self.config["drain_seconds"] <= 300, "Invalid drain timeout")
        for limit in ("min_memory_mib", "min_disk_mib"):
            require(self.config[limit] > 0, f"Invalid {limit}")
        self.state = json.loads(self.state_path.read_text()) if self.state_path.exists() else None

    def save(self):
        replace(self.state_path, (json.dumps(self.state, sort_keys=True) + "\n").encode())

    def image(self, release, kind):
        return f"{self.config['image_prefix']}-{kind}@{release[kind]}"

    def trust_store(self, verify=None):
        setting = self.config.get("backend_trust_store")
        if setting is None:
            return None
        if verify is None:
            from migration import protected
            verify = protected
        require(isinstance(setting, dict) and set(setting) == {"path", "sha256"} and
                isinstance(setting["sha256"], str) and re.fullmatch(r"[0-9a-f]{64}", setting["sha256"]),
                "Invalid candidate trust store configuration")
        path = Path(setting["path"])
        require(path.is_absolute() and ".." not in path.parts, "Expected an absolute candidate trust store path")
        require(path.is_file(), "Candidate trust store is missing")
        path = verify(path)
        require(stat.S_IMODE(path.stat().st_mode) in (0o600, 0o640, 0o644),
                "Invalid candidate trust store permissions")
        with path.open("rb") as stream:
            require(hashlib.file_digest(stream, "sha256").hexdigest() == setting["sha256"],
                    "Candidate trust store checksum differs")
        return path

    def compose(self, release, *args, project=None, verify=None, backend_env=None, **kwargs):
        env = {**os.environ, "BACKEND_IMAGE": self.image(release, "backend"),
               "FRONTEND_IMAGE": self.image(release, "frontend"),
               "SAKEZUKI_BACKEND_ENV": str(backend_env or self.config["backend_env"]),
               "SAKEZUKI_HOST": self.config["host"], "SAKEZUKI_SLOT": release["slot"],
               "SAKEZUKI_NETWORK": self.config["network"]}
        project = project or f"{self.config['project_prefix']}-{release['slot']}"
        files = ["-f", str(HERE / "slot.yaml")]
        trust = self.trust_store(verify)
        if trust:
            env["SAKEZUKI_BACKEND_TRUST_STORE"] = str(trust)
            files += ["-f", str(HERE / "slot-tls.yaml")]
        return command("docker", "compose", "--env-file", "/dev/null", "-p", project,
                       *files, *args, env=env, **kwargs)

    def candidate_tls(self, release, database, verify, backend_env=None):
        # 후보와 같은 Compose 파일 및 환경으로 JDBC 전용 진입점만 실행한다.
        name = f"sakezuki-tls-probe-{secrets.token_hex(8)}"
        try:
            result = self.compose(
                release, "run", "--rm", "--name", name, "--no-deps", "--pull", "never", "-T", "--entrypoint", "java",
                "slot-backend", "-Dloader.main=com.sakezuki.backend.ops.DatabaseTlsProbe",
                "-cp", "/app/app.jar", "org.springframework.boot.loader.launch.PropertiesLauncher", database,
                project=f"{self.config['project_prefix']}-tls-probe", verify=verify, backend_env=backend_env,
                capture=True, quiet=True, timeout=30,
            )
        except (subprocess.SubprocessError, OSError):
            with contextlib.suppress(subprocess.SubprocessError, OSError):
                command("docker", "rm", "-f", name, capture=True, quiet=True, timeout=15)
            raise DeployError("Candidate Compose TLS probe failed") from None
        require(result.strip() == "Database TLS verified", "Candidate Compose TLS probe failed")

    def nginx(self, *args, **kwargs):
        return command("docker", "exec", self.config["nginx"], *args, **kwargs)

    def https(self, path, local, marker=None):
        host, port = self.config["host"], self.config["https_port"]
        resolve = ("--resolve", f"{host}:{port}:127.0.0.1", "--noproxy", host) if local else ()
        result = command("curl", "--proto", "=https", "--fail", "--silent", "--show-error",
                         "--max-time", "8", *resolve, f"https://{host}:{port}{path}",
                         capture=True, quiet=True, timeout=10)
        return result.strip() == marker if marker else result

    @staticmethod
    def marker(release):
        return f"{release['slot']} {release['sha']}"

    def rendered(self, release):
        slot = release["slot"]
        require(slot in SLOTS, "Invalid release slot")
        return (f"upstream sakezuki_backend {{ server sakezuki-backend-{slot}:8080; }}\n"
                f"upstream sakezuki_frontend {{ server sakezuki-frontend-{slot}:3000; }}\n"
                f'map $host $sakezuki_release {{ default "{self.marker(release)}"; }}\n').encode()

    def active_matches(self, release):
        require(self.https("/__sakezuki_release", True, self.marker(release)),
                "Live Nginx release differs from state. Inspect routing before making changes.")
        require(self.routes.read_bytes() == self.rendered(release),
                "On-disk Nginx routes differ from state. Inspect routing before making changes.")

    def maintenance(self, enabled):
        flag = self.proxy / "maintenance.flag"
        if not enabled:
            flag.unlink()
            descriptor = os.open(flag.parent, os.O_DIRECTORY)
            try:
                os.fsync(descriptor)
            finally:
                os.close(descriptor)
            return
        replace(flag, b"schema migration\n")
        host, port = self.config["host"], self.config["https_port"]
        for local in (True, False):
            resolve = ("--resolve", f"{host}:{port}:127.0.0.1", "--noproxy", host) if local else ()
            for path in ("/__sakezuki_release", "/api/health/ready", "/"):
                body = command("curl", "--proto", "=https", "--silent", "--show-error",
                               "--max-time", "8", "--write-out", "\n%{http_code}", *resolve,
                               f"https://{host}:{port}{path}", capture=True, quiet=True, timeout=10)
                require(body == "sakezuki schema maintenance\n503", "Nginx maintenance gate is not confirmed")

    def verify_https(self, release, local):
        scope = "loopback" if local else "public"
        checks = (
            ("/__sakezuki_release", lambda path: self.https(path, local, self.marker(release))),
            ("/api/health/ready", lambda path: json.loads(self.https(path, local)).get("status") == "UP"),
            ("/api/sake/list?page=1", lambda path: isinstance(json.loads(self.https(path, local)).get("list"), list)),
            ("/", lambda path: "<html" in self.https(path, local).lower()),
        )
        for path, check in checks:
            try:
                require(check(path), "Unexpected HTTPS response")
            except (DeployError, OSError, ValueError, TypeError, AttributeError, subprocess.SubprocessError):
                raise DeployError(f"HTTPS_CHECK_FAILED scope={scope} path={path}") from None

    def refresh_slot(self, release, *, switch=False):
        # 정지된 upstream은 시작과 직접 readiness 확인을 마친 뒤에만 다시 해석한다.
        self.wait(lambda: self.slot_ready(release), "Direct slot readiness")
        workers = self.workers()
        require(workers, "Cannot identify Nginx workers before drain")
        if switch:
            replace(self.routes, self.rendered(release))
        else:
            require(self.routes.read_bytes() == self.rendered(release), "Unexpected routes during recovery")
        self.reload()
        self.drain(workers)

    def wait(self, operation, description, seconds=45):
        deadline = time.monotonic() + seconds
        while True:
            try:
                operation()
                return
            except (DeployError, subprocess.SubprocessError, ValueError) as error:
                if time.monotonic() >= deadline:
                    raise DeployError(f"{description}: {error}") from error
                time.sleep(1)

    def preflight(self):
        mem = re.search(r"^MemAvailable:\s+(\d+)", Path("/proc/meminfo").read_text(), re.MULTILINE)
        require(mem and int(mem[1]) >= self.config["min_memory_mib"] * 1024, "Insufficient host memory")
        docker_root = Path(command("docker", "info", "--format", "{{.DockerRootDir}}", capture=True).strip())
        for path in (self.root, docker_root):
            require(shutil.disk_usage(path).free >= self.config["min_disk_mib"] * 1024**2,
                    f"Insufficient free space on {path}")
        command("docker", "network", "inspect", self.config["network"], capture=True)

    def stage(self, release, pull=True, backend_env=None):
        self.preflight()
        if pull:
            print(f"Pulling {self.marker(release)}", flush=True)
            self.compose(release, "pull", timeout=900)
            self.preflight()
        image_ids = {}
        for kind in ("backend", "frontend"):
            info = json.loads(command("docker", "image", "inspect", self.image(release, kind), capture=True))[0]
            require(info["Os"] == "linux" and info["Architecture"] == self.config["platform"],
                    f"Incompatible {kind} image platform")
            label = (info["Config"].get("Labels") or {}).get("org.opencontainers.image.revision")
            require(label == release["sha"], f"{kind} image revision label mismatch")
            image_ids[kind] = info["Id"]
        if backend_env:
            # Compose 오류에 운영 환경 파일의 값이 나타나지 않도록 후보 기동은 출력 없이 실행한다.
            self.compose(release, "up", "-d", "--no-build", "--pull", "never", timeout=180,
                         backend_env=backend_env, capture=True, quiet=True)
        else:
            self.compose(release, "up", "-d", "--no-build", "--pull", "never", timeout=180)
        for kind, expected in image_ids.items():
            identifier = self.compose(release, "ps", "-q", "slot-" + kind, capture=True).strip()
            actual = command("docker", "container", "inspect", "--format", "{{.Image}}", identifier, capture=True).strip()
            require(actual == expected, f"Running {kind} does not match the verified image")
        self.wait(lambda: self.slot_ready(release), "Candidate slot readiness failed", 120)
        self.copy_assets(release)

    def slot_probe(self, release, kind, port, path):
        slot = release["slot"]
        return self.nginx("wget", "-Y", "off", "-q", "-T", "4", "-O", "-",
                          f"http://sakezuki-{kind}-{slot}:{port}{path}", capture=True, quiet=True)

    def slot_policy(self, release):
        ready = json.loads(self.slot_probe(release, "backend", 8080, "/api/health/ready"))
        policy = ready.get("signupPolicy")
        require(ready.get("status") == "UP" and isinstance(policy, str)
                and re.fullmatch(r"auth-next-02:(?:(?:CLOSED|LEGACY):(?:true|false)|GOOGLE_BETA:false):[0-9a-f-]{36}", policy),
                "Slot signup policy is incompatible")
        oauth = ready.get("oauthProviderContract")
        require(isinstance(oauth, str) and re.fullmatch(r"auth-next-03:(?:off|[0-9a-f-]{36})", oauth),
                "Slot OAuth provider contract is incompatible")
        identity = ready.get("memberIdentityContract")
        require(identity == "auth-next-03a:v20", "Slot member identity contract is incompatible")
        onboarding = ready.get("onboardingContract")
        require(isinstance(onboarding, str) and re.fullmatch(r"auth-next-04:v21:[0-9a-f]{64}", onboarding),
                "Slot onboarding contract is incompatible")
        credit = ready.get("creditContract")
        require(isinstance(credit, str)
                and re.fullmatch(r"auth-next-05:v22:Asia/Seoul:[1-9][0-9]*:[1-9][0-9]*:[1-9][0-9]*:[0-9]+", credit),
                "Slot credit contract is incompatible")
        verification = ready.get("verificationContract")
        require(isinstance(verification, str)
                and re.fullmatch(r"auth-next-06:v23:[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", verification),
                "Slot onboarding verification contract is incompatible")
        account = ready.get("accountSecurityContract")
        require(isinstance(account, str) and re.fullmatch(r"auth-next-07:v24:(?:(?:true|false):){2}(?:true|false)", account),
                "Slot account security contract is incompatible")
        sessions = ready.get("sessionManagementContract")
        require(sessions == "auth-next-08:v25:family-required", "Slot session management contract is incompatible")
        lifecycle = ready.get("memberLifecycleContract")
        require("memberLifecycleContract" not in ready or isinstance(lifecycle, str)
                and re.fullmatch(r"auth-next-10b:v26:(?:true|false):(?:true|false)", lifecycle),
                "Slot member lifecycle contract is incompatible")
        cleanup = ready.get("memberCleanupContract")
        require("memberCleanupContract" not in ready or isinstance(cleanup, str)
                and re.fullmatch(r"auth-next-10c:v27:(?:true|false):(?:true|false):[a-zA-Z0-9._-]{1,32}:(?:[1-9][0-9]*:){4}[a-z0-9.]+", cleanup),
                "Slot member cleanup contract is incompatible")
        image_review = ready.get("ugcImageReviewContract")
        require("ugcImageReviewContract" not in ready or isinstance(image_review, str)
                and re.fullmatch(r"ugc-next-01b:v28:(?:off|[a-z0-9-]{1,32}:[0-9]{1,5})", image_review),
                "Slot UGC image review contract is incompatible")
        recommendation = ready.get("recommendationContract", "recommend-next-01b:v29:off")
        require(isinstance(recommendation, str)
                and re.fullmatch(r"recommend-next-01b:v29:(?:off|[0-9a-f]{64})", recommendation),
                "Slot recommendation contract is incompatible")
        return policy, oauth, identity, onboarding, credit, verification, account, sessions, lifecycle, cleanup, image_review, recommendation

    def slot_ready(self, release):
        self.slot_policy(release)
        def direct(kind, port, path):
            return self.slot_probe(release, kind, port, path)

        require(isinstance(json.loads(direct("backend", 8080, "/api/sake/list?page=1")).get("list"), list),
                "Candidate catalog API failed")
        require("<html" in direct("frontend", 3000, "/").lower(), "Candidate frontend failed")

    def copy_assets(self, release):
        identifier = self.compose(release, "ps", "-q", "slot-frontend", capture=True).strip()
        with tempfile.TemporaryDirectory(dir=self.root) as scratch:
            command("docker", "cp", f"{identifier}:/app/.next/static/.", scratch)
            self.proxy.chmod(0o755)
            self.static.mkdir(parents=True, exist_ok=True)
            self.static.chmod(0o755)
            for source in Path(scratch).rglob("*"):
                require(not source.is_symlink(), "Unexpected symlink in Next assets")
                dest = self.static / source.relative_to(scratch)
                if source.is_dir():
                    dest.mkdir(parents=True, exist_ok=True)
                    dest.chmod(0o755)
                else:
                    data = source.read_bytes()
                    require(not dest.exists() or dest.read_bytes() == data, f"Next asset collision: {dest.name}")
                    if not dest.exists():
                        replace(dest, data)
                        dest.chmod(0o644)

    def workers(self, draining_only=False):
        # Record PID plus Linux process start ticks to recognize surviving workers after reload.
        result = self.nginx("sh", "-c", """
            for path in /proc/[0-9]*/cmdline; do
                [ -r "$path" ] || continue
                case "$(tr '\\000' ' ' < "$path" 2>/dev/null)" in
                    'nginx: worker process is shutting down'*) awk '{print $1 ":" $22}' "${path%/cmdline}/stat" 2>/dev/null ;;
                    'nginx: worker process'*) if [ "$1" = all ]; then awk '{print $1 ":" $22}' "${path%/cmdline}/stat" 2>/dev/null; fi ;;
                esac
            done
            true
        """, "workers", "draining" if draining_only else "all", capture=True)
        return result.split()

    def drain(self, workers):
        self.wait(lambda: require(not set(workers) & set(self.workers()), "Old Nginx workers still draining"),
                  "Drain deadline reached; both slots preserved", self.config["drain_seconds"])

    def finish_retiring(self):
        retiring = self.state.get("retiring")
        if retiring:
            self.active_matches(self.state["active"])
            self.drain(retiring["workers"])
            self.compose(retiring["release"], "stop", timeout=90)
            self.state.pop("retiring")
            self.save()

    def reload(self):
        self.nginx("nginx", "-t")
        self.nginx("nginx", "-s", "reload")

    def recover(self):
        pending = self.state.get("pending")
        if not pending:
            return
        old, candidate = self.state["active"], pending["candidate"]
        live = self.https("/__sakezuki_release", True)
        require(live in (self.marker(old), self.marker(candidate)), "Unrecognized live route; both slots preserved")
        allowed = (self.rendered(old), self.rendered(candidate))
        require(self.routes.read_bytes() in allowed, "Unrecognized route file; both slots preserved")
        print(f"Recovering {self.marker(old)}", flush=True)
        if pending["phase"] == "staging":
            self.active_matches(old)
            retiring_workers = []
        else:
            # Persist the union before reload. A kill during rollback must not lose workers
            # that might still serve the candidate or the original active slot.
            retiring_workers = sorted(set(pending["workers"] + self.workers()))
            pending["workers"] = retiring_workers
            self.save()
            replace(self.routes, self.rendered(old))
            self.reload()
            self.wait(lambda: self.verify_https(old, True), "Rollback loopback verification")
            self.wait(lambda: self.verify_https(old, False), "Rollback public HTTPS verification")
            retiring_workers = sorted(set(retiring_workers + self.workers(draining_only=True)))
        self.state.pop("pending")
        self.state["retiring"] = {"release": candidate, "workers": retiring_workers}
        self.save()
        self.finish_retiring()

    def transition(self, candidate, advance=False):
        old = self.state["active"]
        self.active_matches(old)
        self.state["pending"] = {"candidate": candidate, "phase": "staging", "workers": []}
        self.save()
        try:
            self.stage(candidate, pull=advance)
            require(self.slot_policy(old) == self.slot_policy(candidate), "Slot signup, OAuth, onboarding, credit or verification contracts differ")
            workers = self.workers()
            require(workers, "Unable to identify active Nginx workers")
            self.state["pending"].update(phase="switching", workers=workers)
            self.save()
            replace(self.routes, self.rendered(candidate))
            self.reload()
            self.wait(lambda: self.verify_https(candidate, True), "Candidate loopback HTTPS verification")
            # A short sustained window catches startup failures before the old slot drains.
            for _ in range(3):
                self.verify_https(candidate, False)
                time.sleep(2)
        except Exception:
            self.recover()
            raise
        workers = sorted(set(workers + self.workers(draining_only=True)))
        self.state.update(active=candidate, previous=old,
                          retiring={"release": old, "workers": workers})
        self.state.pop("pending")
        if advance:
            self.state["high_water"] = candidate["generation"]
        self.save()
        self.finish_retiring()
        print(f"Active: {self.marker(candidate)}", flush=True)

    def request(self, payload, slot):
        require(isinstance(payload, dict) and set(payload) == {"sha", "generation", "migration", "backend", "frontend"},
                "Unexpected release JSON fields")
        require(SHA.fullmatch(payload["sha"]) and SHA.fullmatch(payload["migration"]), "Invalid Git identifier")
        require(type(payload["generation"]) is int and payload["generation"] > 0, "Invalid release generation")
        require(all(DIGEST.fullmatch(payload[kind]) for kind in ("backend", "frontend")), "Invalid image digest")
        return {**payload, "slot": slot}

    def run(self, action):
        if action == "seed":
            require(self.state is None and not self.routes.exists(), "Existing deployment state or routes")
            release = self.request(json.load(sys.stdin), "blue")
            self.stage(release)
            self.state = {"active": release, "previous": None, "high_water": release["generation"]}
            replace(self.routes, self.rendered(release))
            self.save()
            print("Blue staged. Install the approved proxy override and verify status before enabling Jenkins.")
            return
        require(self.state is not None, "Blue/Green has not been seeded")
        if self.state.get("schema_change") and action in ("check", "recover") and self.config.get("managed_schema_cutover"):
            from migration import HostMigration, RECOVERABLE

            if self.state["schema_change"]["phase"] in RECOVERABLE:
                HostMigration(self).recover_before_ddl()
        require(not self.state.get("schema_change"),
                "Schema cutover journal is active. Keep maintenance and use the operator recovery procedure.")
        if action in ("plan-migration", "apply-migration"):
            from migration import HostMigration, read_request

            require(self.config.get("approved_schema_cutover") is True, "Approved schema cutover is disabled")
            request = read_request(sys.stdin)
            migration = HostMigration(self)
            result = migration.prepare(request) if action == "plan-migration" else migration.execute(request)
            print(json.dumps(result, sort_keys=True))
            return
        if action == "check":
            with contextlib.redirect_stdout(sys.stderr):
                self.recover()
                self.finish_retiring()
        if action in ("status", "check"):
            require(not self.state.get("pending"), "Interrupted deployment. Run recover before proceeding.")
            self.active_matches(self.state["active"])
            self.verify_https(self.state["active"], False)
            print(json.dumps(self.state, sort_keys=True))
            return
        self.recover()
        self.finish_retiring()
        self.active_matches(self.state["active"])
        if action == "recover":
            return
        active = self.state["active"]
        if action == "rollback":
            previous = self.state["previous"]
            require(previous and previous["migration"] == active["migration"], "No compatible previous release")
            self.transition(previous)
            return
        candidate = self.request(json.load(sys.stdin), "green" if active["slot"] == "blue" else "blue")
        if candidate["sha"] == active["sha"]:
            print(f"Already deployed: {active['sha']}")
            return
        require(candidate["generation"] > self.state["high_water"], "Stale or previously superseded release")
        require(candidate["migration"] == active["migration"], "Migration tree changed; manual rollout required")
        # A failed candidate may be retried. The accepted generation must also survive a manual rollback.
        self.transition(candidate, advance=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("/var/lib/sakezuki-release"))
    parser.add_argument("action", choices=("seed", "deploy", "status", "check", "recover", "rollback",
                                           "plan-migration", "apply-migration"))
    args = parser.parse_args()
    if args.action in ("plan-migration", "apply-migration"):
        def interrupt(signum, frame):
            raise InterruptedError("Schema migration interrupted")

        for signum in (signal.SIGHUP, signal.SIGTERM):
            signal.signal(signum, interrupt)
    with (args.root / "lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            Deployment(args.root).run(args.action)
        except BlockingIOError:
            sys.exit("Another SakeZuki deployment holds the host lock")
        except (DeployError, ValueError, TypeError, KeyError, OSError, subprocess.SubprocessError) as failure:
            sys.exit(f"SakeZuki {args.action} failed: {failure}")


if __name__ == "__main__":
    sys.modules.setdefault("release", sys.modules[__name__])
    main()
