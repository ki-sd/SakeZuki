"""Food-to-sake evaluation launcher. DRY_RUN and a disposable loopback MOCK are supported."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import uuid

from recommend_quality_artifacts import verify_artifacts
from recommend_quality_catalog import build_fixture, fixture_bytes
from recommend_quality_live import expected_approval, stop_before_live
from test_auth_integration import run_owned, verify_test_reports, wait_mysql_tcp

ROOT = Path(__file__).resolve().parents[1]
WORKSHEET = ROOT / "docs/qa/AUTH-NEXT-11_GEMINI_EVALUATION.md"
CATALOG = ROOT / "backend/src/test/resources/recommend-quality/catalog.csv"
PILOT = ("JP04", "JP05", "KR03", "WEST02")
REJECTIONS = ROOT / "backend/src/test/resources/recommend-quality/rejected-foods.tsv"
RUN_ROOT = (Path("/workspace") if Path("/workspace").is_dir() else Path.home()) / ".sakezuki-quality-runs"
JDBC = "jdbc:mysql://127.0.0.1:3308/sakezuki_auth_it?serverTimezone=UTC&characterEncoding=UTF-8"


def capture(command):
    return subprocess.check_output(command, stderr=subprocess.STDOUT, cwd=ROOT, text=True).strip()


def plan(mode, run_id, seed_catalog=False):
    rows = re.findall(r"^\| ((?:JP|KR|WEST|EDGE)\d+) \| ([^|]+?) \|", WORKSHEET.read_text(encoding="utf-8"), re.M)
    labels = dict(rows)
    if len(rows) != 16 or len(labels) != 16 or any(key not in labels for key in PILOT):
        raise ValueError("Unexpected worksheet dataset")
    rejected = tuple(dict(line.split("\t", 1) for line in REJECTIONS.read_text(encoding="utf-8").splitlines()))
    if len(rejected) != 5 or set(rejected).intersection(labels):
        raise ValueError("Unexpected rejection dataset")
    version = capture(["java", "-version"]).splitlines()
    java = next(line for line in version if 'version "' in line)
    if 'version "21.' not in java:
        raise ValueError("Java 21 is required")
    if subprocess.run(["git", "diff", "--quiet", "HEAD", "--"], cwd=ROOT).returncode != 0:
        raise ValueError("Commit tracked changes before recording a reproducible evaluation")
    inputs = "".join(f"{key}\t{food}\n" for key, food in rows).encode()
    manifest = {
        "runId": str(run_id), "approvedMode": mode, "codeSha": capture(["git", "rev-parse", "HEAD"]),
        "dbSchema": 30, "jdk": java, "springAi": "2.0.1", "genAiSdk": "1.65.0",
        "model": "gemini-3.5-flash-lite", "temperature": 0.4,
        "prompts": "pairing-analysis-v1+candidate-assessment-v1", "namespace": "verified by MOCK app",
        "fixtureSha256": hashlib.sha256(CATALOG.read_bytes()).hexdigest(),
        "foodInputSha256": hashlib.sha256(inputs).hexdigest(),
        "expectedProviderAttempts": len(PILOT) * 4, "maxAttempts": 16, "automaticRetries": 0,
        "inputLimit": 12000, "outputAndThinkingLimit": 2048, "thinking": "provider default; mock usage only",
        "timeoutSeconds": 20, "maxCostNanoUsd": 150_000_000,
        "pilot": PILOT, "inputUnsupported": rejected, "foodParserVersion": "food-ko-v2",
        "rejectionInputSha256": hashlib.sha256(REJECTIONS.read_bytes()).hexdigest(),
    }
    catalog = None
    if seed_catalog:
        fixture = build_fixture()
        catalog = fixture_bytes(fixture)
        manifest.update(fixtureSha256=hashlib.sha256(catalog).hexdigest(),
                        catalog={key: value for key, value in fixture.items() if key != "products"})
    return manifest, inputs, catalog


def run_mock(run_id, manifest, foods, catalog, offline):
    # 평가 프로세스에는 공유 개발 도구와 새 합성 값만 전달한다.
    retain = {"PATH", "HOME", "JAVA_HOME", "JAVA_TOOL_OPTIONS", "GRADLE_USER_HOME", "CI", "TZ",
              "TEMP", "TMP", "SYSTEMROOT", "WINDIR", "COMSPEC", "PATHEXT", "USERPROFILE",
              "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY"}
    env = {key: value for key, value in os.environ.items() if key.upper() in retain}
    env.update(AUTH_TEST_DB_PASSWORD=secrets.token_urlsafe(32), AUTH_TEST_DB_USER="auth_it", AUTH_TEST_JDBC_URL=JDBC,
               QUALITY_RUN_ID=str(run_id), QUALITY_RUN_ROOT=str(RUN_ROOT), QUALITY_DB_MARKER=secrets.token_hex(24),
               QUALITY_MANIFEST=json.dumps(manifest, ensure_ascii=False), QUALITY_FOODS=base64.b64encode(foods).decode())
    env["QUALITY_REJECTIONS"] = base64.b64encode(REJECTIONS.read_bytes()).decode()
    if catalog is not None:
        env["QUALITY_CATALOG"] = base64.b64encode(catalog).decode()
    project = f"sakezuki-quality-{uuid.uuid4().hex[:12]}"
    compose = ["docker", "compose", "-p", project, "-f", str(ROOT / "compose.auth-test.yaml")]
    wrapper = ["cmd", "/c", "gradlew.bat"] if os.name == "nt" else ["bash", "./gradlew"]
    try:
        subprocess.run(compose + ["up", "-d", "--wait", "--wait-timeout", "120"], env=env, cwd=ROOT, check=True)
        wait_mysql_tcp()
        # 일회용 DB의 소유권을 별도 스키마에 표시하고 Flyway 적용 대상은 비워 둔다.
        sql = ("CREATE DATABASE sakezuki_quality_marker;"
               "CREATE TABLE sakezuki_quality_marker.run_marker (nonce CHAR(48) NOT NULL);"
               f"INSERT INTO sakezuki_quality_marker.run_marker VALUES ('{env['QUALITY_DB_MARKER']}');"
               "GRANT SELECT ON sakezuki_quality_marker.* TO 'auth_it'@'%';")
        subprocess.run(compose + ["exec", "-T", "mysql-auth-test", "sh", "-c",
                                'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -u root'],
                       env=env, cwd=ROOT, input=sql, text=True, check=True)
        command = [*wrapper, "recommendQualityMockTest", "--tests", "*QualityEvaluationMySqlTests", "--no-daemon"]
        if offline:
            command.append("--offline")
        result = run_owned(command, env=env, cwd=ROOT / "backend")
        verify_test_reports("backend", "recommendQualityMockTest", result)
        if result:
            return result
        artifact = RUN_ROOT / str(run_id) / "metrics.json"
        if not artifact.is_file():
            raise RuntimeError("MOCK completed without a metrics artifact")
        labels = dict(row.split("\t", 1) for row in foods.decode().splitlines())
        result, quality = verify_artifacts(artifact.parent, labels, PILOT, manifest["inputUnsupported"], require_complete=True)
        (artifact.parent / "quality-blind.json").write_text(json.dumps(quality, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        (artifact.parent / "artifact-validation.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(result))
        print(artifact.parent)
        return 0
    finally:
        subprocess.run(compose + ["down", "--volumes"], env=env, cwd=ROOT, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", nargs="?", choices=("DRY_RUN", "MOCK", "LIVE"), default="DRY_RUN")
    parser.add_argument("--run-id", type=uuid.UUID, default=None)
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--seed-catalog", action="store_true", help="Use the review-only V2 catalog projection")
    parser.add_argument("--approval", type=Path, help="Private LIVE approval record, checked offline")
    args = parser.parse_args()
    if args.mode == "LIVE" and (args.approval is None or args.run_id is None):
        parser.error("LIVE requires --run-id and --approval")
    if args.mode != "LIVE" and args.approval is not None:
        parser.error("--approval requires LIVE")
    run_id = args.run_id or uuid.uuid4()
    manifest, foods, catalog = plan(args.mode, run_id, args.seed_catalog or args.mode == "LIVE")
    if args.mode == "LIVE":
        if (RUN_ROOT / str(run_id)).exists():
            parser.error("Run ID was already claimed")
        try:
            stop_before_live(args.approval, manifest)
        except (ValueError, OSError) as invalid:
            parser.error(str(invalid) if isinstance(invalid, ValueError) else "Could not read the private approval document")
    if args.mode == "DRY_RUN":
        if args.seed_catalog:
            manifest["liveApprovalBindings"] = expected_approval(manifest)
        print(json.dumps(manifest, ensure_ascii=False, indent=2))
        return 0
    if (RUN_ROOT / str(run_id)).exists():
        parser.error("MOCK run ID was already claimed")
    return run_mock(run_id, manifest, foods, catalog, args.offline)


if __name__ == "__main__":
    sys.exit(main())
