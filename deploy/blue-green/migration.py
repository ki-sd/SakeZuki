"""Admission and durable state for explicitly approved schema releases."""
import base64
import hashlib
import hmac
import io
import json
import os
import re
import signal
import stat
import subprocess
import tempfile
import time
import zlib
from contextlib import redirect_stdout
from pathlib import Path

import github_gate
from release import SHA, DeployError, command, replace, require

INSTALL = Path("/etc/sakezuki/migration")
MIGRATIONS = "backend/src/main/resources/db/migration"
FILENAME = re.compile(r"V([1-9][0-9]{0,8})__[A-Za-z0-9_]+\.sql")
IDENTITY = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
APPROVER = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.@-]{0,99}")
HEX256 = re.compile(r"[0-9a-f]{64}")
MAX_INPUT = 8192
PLAN_SECONDS = 30 * 60


def encoded(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode()


def read_request(stream):
    raw = stream.read(MAX_INPUT + 1)
    require(len(raw) <= MAX_INPUT, "Migration request exceeds limit")
    result = json.loads(raw, object_pairs_hook=github_gate.unique_object)
    require(isinstance(result, dict), "Expected a migration JSON object")
    return result


def fingerprint(value):
    return hashlib.sha256(encoded(value)).hexdigest()


def protected(path, *, directory=False, secret=False):
    for parent in (*reversed(path.parents), path):
        info = parent.lstat()
        mode = info.st_mode
        is_directory = parent != path or directory
        require(info.st_uid == 0 and not mode & 0o022 and
                (stat.S_ISDIR(mode) if is_directory else stat.S_ISREG(mode)),
                "Migration configuration must be root-owned and protected")
    if secret:
        require(not mode & 0o077 and info.st_size <= 4096, "Migration secret permissions or size are invalid")
    return path


def sql_files(git, revision, tree):
    require(SHA.fullmatch(tree) and git("rev-parse", f"{revision}:{MIGRATIONS}").strip() == tree,
            "Migration tree mismatch")
    result = {}
    for entry in git("ls-tree", "-z", tree).split("\0"):
        if not entry:
            continue
        metadata, name = entry.split("\t")
        mode, kind, blob = metadata.split()
        version = FILENAME.fullmatch(name)
        require(mode == "100644" and kind == "blob" and SHA.fullmatch(blob) and version,
                "Unexpected migration tree entry")
        number = int(version[1])
        require(number not in result and int(git("cat-file", "-s", blob)) <= 16 * 1024**2,
                "Duplicate version or oversized migration")
        contents = git("cat-file", "blob", blob, binary=True)
        # Flyway의 체크섬과 동일하게 줄 구분자와 첫 줄 BOM을 제외한다.
        checksum = 0
        for line in re.split(r"\r\n|\n|\r", contents.decode("utf-8-sig")):
            checksum = zlib.crc32(line.encode("utf-8"), checksum)
        if checksum >= 2**31:
            checksum -= 2**32
        result[number] = (name, blob, checksum, contents)
    require(result and sorted(result) == list(range(1, len(result) + 1)), "Unexpected migration version sequence")
    return result


def pending_migrations(active, target, rows):
    require(rows == [[version, str(version), active[version][0], active[version][2], 1]
                     for version in sorted(active)], "Flyway history differs from the active migration tree")
    require(len(target) > len(active) and all(target.get(version) == row for version, row in active.items()),
            "Migration change is not strictly additive")
    return [{"version": version, "file": target[version][0], "sha256": hashlib.sha256(target[version][3]).hexdigest()}
            for version in sorted(target.keys() - active.keys())]


class HostMigration:
    def __init__(self, deployment):
        self.deployment = deployment
        self.directory = protected(deployment.root / "migration", directory=True)
        self.driver = protected(INSTALL / "driver")
        self.repo = protected(INSTALL / "git", directory=True)
        self.token = protected(INSTALL / "github-token", secret=True)
        self.key = protected(INSTALL / "approval-key", secret=True).read_bytes()
        require(len(self.key) >= 32, "Migration approval key is too short")
        self.plan_file = self.directory / "plan.json"

    def git(self, *args, binary=False, token=None):
        env = {"PATH": "/usr/bin:/bin", "HOME": "/nonexistent", "GIT_CONFIG_NOSYSTEM": "1",
               "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_TERMINAL_PROMPT": "0"}
        if token:
            # Git HTTPS에만 Basic 인증을 쓰고 자격증명은 자식 프로세스 환경으로 전달한다.
            auth = base64.b64encode(("x-access-token:" + token).encode()).decode("ascii")
            env.update(GIT_CONFIG_COUNT="2", GIT_CONFIG_KEY_0="http.https://github.com/.extraHeader",
                       GIT_CONFIG_VALUE_0="Authorization: Basic " + auth,
                       GIT_CONFIG_KEY_1="http.followRedirects", GIT_CONFIG_VALUE_1="false")
        output = subprocess.check_output(["git", "-C", str(self.repo), *args], env=env, timeout=180,
                                         stderr=subprocess.DEVNULL)
        return output if binary else output.decode("utf-8")

    def verify(self, release, *, images=True):
        # 저장소의 hook이나 Jenkins 작업공간을 OCI root에서 실행하지 않는다.
        ref = "refs/remotes/sakezuki/main"
        token = self.token.read_text().strip()
        require(re.fullmatch(r"[A-Za-z0-9_]+", token), "Invalid GitHub verification credential")
        self.git("fetch", "--no-tags", "--no-recurse-submodules", "https://github.com/ki-sd/SakeZuki.git",
                 f"+refs/heads/main:{ref}", token=token)
        previous_token = os.environ.get("GITHUB_VERIFY_TOKEN")
        os.environ["GITHUB_VERIFY_TOKEN"] = token
        try:
            verified, provenance = github_gate.fetch_release(release["sha"], git_reader=lambda *a: self.git(*a).strip(),
                                                            checkout_ref=ref, with_provenance=True)
        except Exception as error:
            raise ValueError("Independent GitHub verification failed") from error
        finally:
            if previous_token is None:
                del os.environ["GITHUB_VERIFY_TOKEN"]
            else:
                os.environ["GITHUB_VERIFY_TOKEN"] = previous_token
        require(verified == {k: v for k, v in release.items() if k != "slot"}, "Verified release differs from plan")
        if not images:
            return provenance
        # 승인 전에 두 이미지의 digest, 아키텍처, revision을 다시 확인한다.
        self.deployment.preflight()
        for kind in ("backend", "frontend"):
            image = self.deployment.image(release, kind)
            command("docker", "pull", image, capture=True, quiet=True, timeout=900)
            info, = json.loads(command("docker", "image", "inspect", image, capture=True))
            require(info["Os"] == "linux" and info["Architecture"] == self.deployment.config["platform"] and
                    (info["Config"].get("Labels") or {}).get("org.opencontainers.image.revision") == release["sha"],
                    "Migration release image is incompatible")
        self.deployment.preflight()
        return provenance

    def step(self, phase, data=None, *, timeout=900):
        # 인자는 고정이며 DB 자격증명과 원본 SQL 출력은 Jenkins로 내보내지 않는다.
        try:
            with subprocess.Popen([self.driver, phase], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                  stderr=subprocess.DEVNULL, start_new_session=True,
                                  env={"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8"}) as process:
                try:
                    output, _ = process.communicate(encoded(data or {}), timeout=timeout)
                except BaseException:
                    # 드라이버에 소유 컨테이너를 정리할 시간을 준 뒤 프로세스 그룹을 종료한다.
                    if process.poll() is None:
                        process.terminate()
                    try:
                        process.communicate(timeout=45)
                    except subprocess.TimeoutExpired:
                        os.killpg(process.pid, signal.SIGKILL)
                        process.communicate()
                    raise
                require(process.returncode == 0, f"Protected migration driver failed at {phase}")
            value = json.loads(output, object_pairs_hook=github_gate.unique_object)
        except (subprocess.SubprocessError, OSError, ValueError):
            raise ValueError(f"Protected migration driver failed at {phase}") from None
        require(isinstance(value, dict), f"Unexpected driver response at {phase}")
        return value

    def history(self):
        value = self.step("inspect", timeout=120)
        require(set(value) == {"database", "history", "preconditions"} and
                isinstance(value["database"], str) and IDENTITY.fullmatch(value["database"]) and
                isinstance(value["history"], list) and
                isinstance(value["preconditions"], str) and HEX256.fullmatch(value["preconditions"]),
                "Invalid migration database inspection")
        return value

    def evidence(self, value, fields):
        require(set(value) == set(fields) and all(isinstance(value[key], str) and HEX256.fullmatch(value[key])
                                                 for key in fields), "Invalid protected migration evidence")
        return value

    def write_sql(self, files, directory):
        for name, _, _, contents in files.values():
            path = directory / name
            path.write_bytes(contents)
            path.chmod(0o600)

    def candidate(self, payload):
        deployment = self.deployment
        active = deployment.state["active"]
        require(not deployment.state.get("pending") and not deployment.state.get("retiring"),
                "Finish the application deployment before preparing a migration")
        deployment.active_matches(active)
        candidate = deployment.request(payload, "green" if active["slot"] == "blue" else "blue")
        require(candidate["generation"] > deployment.state["high_water"] and candidate["migration"] != active["migration"],
                "Expected a newer release with a changed migration tree")
        return active, candidate

    def prepare(self, payload):
        active, candidate = self.candidate(payload)
        provenance = self.verify(candidate)
        old_files = sql_files(self.git, active["sha"], active["migration"])
        new_files = sql_files(self.git, candidate["sha"], candidate["migration"])
        baseline = self.history()
        pending = pending_migrations(old_files, new_files, baseline["history"])
        require(self.step("probe-candidate", {"release": candidate, "baseline": baseline}) == {"tls": "verified"},
                "Candidate TLS was not verified")
        with tempfile.TemporaryDirectory(prefix="sql-", dir=self.directory) as scratch:
            self.write_sql(new_files, Path(scratch))
            evidence = self.evidence(self.step("rehearse", {"sql": scratch, "baseline": baseline,
                                                            "release": candidate, "pending": pending}),
                                     ("backup", "restore", "rehearsal", "reconciliation", "readiness"))
        require(self.history() == baseline, "Database changed during migration rehearsal")
        plan = {"active": active, "target": candidate, "high_water": self.deployment.state["high_water"],
                "database": baseline["database"], "history": fingerprint(baseline["history"]),
                "preconditions": baseline["preconditions"], "pending": pending,
                "from": len(old_files), "to": len(new_files), "evidence": evidence, "publication": provenance,
                "maintenance": True, "rollback": "compatible application only; no automatic database restore",
                "expires": int(time.time()) + PLAN_SECONDS, "nonce": os.urandom(16).hex()}
        plan["id"] = fingerprint(plan)
        replace(self.plan_file, encoded(plan))
        return plan

    def execute(self, request):
        require(set(request) == {"plan", "approver", "signature", "release"} and
                isinstance(request["approver"], str) and APPROVER.fullmatch(request["approver"]) and
                isinstance(request["signature"], str) and HEX256.fullmatch(request["signature"]),
                "Invalid migration approval request")
        plan = json.loads(self.plan_file.read_bytes(), object_pairs_hook=github_gate.unique_object)
        plan_id = plan.pop("id")
        require(request["plan"] == plan_id == fingerprint(plan), "Approved migration plan differs")
        signature = hmac.digest(self.key, encoded([plan_id, request["approver"]]), "sha256").hex()
        require(hmac.compare_digest(signature, request["signature"]), "Migration approval signature does not match")
        require(int(time.time()) < plan["expires"], "Migration approval expired")
        active, target = self.candidate(request["release"])
        require(active == plan["active"] and target == plan["target"] and
                self.deployment.state["high_water"] == plan["high_water"], "Release baseline changed after approval")
        require(self.verify(target) == plan["publication"], "Publication changed after approval")
        current = self.history()
        require(current["database"] == plan["database"] and fingerprint(current["history"]) == plan["history"]
                and current["preconditions"] == plan["preconditions"], "Database baseline changed after approval")
        old_files = sql_files(self.git, active["sha"], active["migration"])
        new_files = sql_files(self.git, target["sha"], target["migration"])
        require(pending_migrations(old_files, new_files, current["history"]) == plan["pending"],
                "Pending migration bytes changed after approval")
        require(self.step("probe-candidate", {"release": target, "baseline": current}) == {"tls": "verified"},
                "Candidate TLS was not verified after approval")
        require(int(time.time()) < plan["expires"], "Migration approval expired")
        with tempfile.TemporaryDirectory(prefix="sql-", dir=self.directory) as scratch:
            self.write_sql(new_files, Path(scratch))
            return self.cutover(plan_id, plan, request["approver"], current, new_files, scratch)

    def cutover(self, plan_id, plan, approver, current, files, scratch):
        deployment = self.deployment
        active, target = plan["active"], plan["target"]
        journal = {"plan": plan_id, "approver": approver, "target": target, "phase": "maintenance"}
        deployment.state["schema_change"] = journal
        deployment.save()
        scope = {"plan": plan_id, "active": active, "release": target, "baseline": current,
                 "sql": scratch, "evidence": plan["evidence"], "pending": plan["pending"]}

        def advance(phase):
            journal["phase"] = phase
            deployment.save()

        try:
            with redirect_stdout(io.StringIO()):
                old_workers = deployment.workers()
                require(old_workers, "Cannot identify Nginx workers before drain")
                deployment.maintenance(True)
                deployment.reload()
                deployment.drain(old_workers)
                # 앱 종료 이후 실제 연결과 Worker 상태를 확인하고 계정 재접속을 막는다.
                deployment.compose(active, "stop", timeout=90)
                deployment.compose(target, "stop", timeout=90)
                require(self.step("quiesce", scope) == {"writes": "blocked", "workers": "drained"},
                        "Application and external writers are not quiescent")
                require(self.history() == current, "Database baseline changed before final backup")
                advance("final-backup")
                scope["final"] = self.evidence(self.step("final-backup", scope), ("backup", "reconciliation"))
                journal["final_backup"] = scope["final"]["backup"]
                require(scope["final"]["backup"] != plan["evidence"]["backup"],
                        "Final backup must have independent evidence")
                require(self.verify(target, images=False) == plan["publication"], "Publication changed before DDL")
                require(self.history() == current, "Database baseline changed after final backup")
                require(int(time.time()) < plan["expires"], "Migration approval expired before DDL")
                # MySQL DDL은 부분 적용될 수 있으므로 실행 전에 복구 차단 상태를 영속화한다.
                advance("ddl-possibly-applied")
                require(self.step("migrate", scope) == {"validated": True, "reconciled": True},
                        "Target Flyway validation or reconciliation failed")
                actual = self.history()
                require(actual["database"] == current["database"] and actual["history"] ==
                        [[version, str(version), files[version][0], files[version][2], 1] for version in sorted(files)],
                        "Unexpected final Flyway history")
                advance("staging")
                require(self.step("preflight-candidate", scope) == {"policy": "approved"},
                        "Candidate runtime configuration was not approved")
                deployment.stage(target, pull=False)
                require(deployment.slot_policy(target)[0].startswith("auth-next-02:CLOSED:false:"),
                        "Candidate does not retain the approved closed-signup policy")
                require(self.step("check-candidate", scope) == {"compatible": True, "policy": "approved"},
                        "Candidate flags, policy or rollback preconditions were not verified")
                advance("switching")
                maintenance_workers = deployment.workers()
                require(maintenance_workers, "Cannot identify maintenance workers before switch")
                replace(deployment.routes, deployment.rendered(target))
                deployment.reload()
                deployment.drain(maintenance_workers)
                # 공개 직전에 새 기준선과 차단 journal을 함께 저장한다. 중단되어도 이전 앱은 재개되지 않는다.
                deployment.state.update(active=target, previous=None, high_water=target["generation"])
                advance("traffic-ready")
                deployment.maintenance(False)
                deployment.wait(lambda: deployment.verify_https(target, True), "Migrated loopback verification")
                deployment.wait(lambda: deployment.verify_https(target, False), "Migrated public verification")
                completed = {**journal, "phase": "completed", "completed_epoch": int(time.time())}
                deployment.state["last_schema_change"] = completed
                deployment.state.pop("schema_change")
                deployment.save()
        except BaseException as failure:
            # 스키마가 불명확하면 예전 슬롯으로 전환하지 않고 접근 차단을 다시 요청한다.
            try:
                deployment.maintenance(True)
            except (DeployError, OSError, ValueError, subprocess.SubprocessError):
                raise ValueError(f"Migration failed at {journal['phase']}; verify public maintenance immediately") from failure
            raise
        return completed
