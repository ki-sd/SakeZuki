"""Disposable MySQL/HTTP tests. Does not read .env or touch the application DB volume."""
import argparse
import base64
import os
from pathlib import Path
import secrets
import re
import signal
import socket
import subprocess
import sys
import time
import urllib.request
import urllib.error
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]


def start_owned(command, **options):
    if os.name != "nt":
        return subprocess.Popen(command, start_new_session=True, **options)

    # Gate Windows child creation until the launcher belongs to its private Job Object.
    # The job still owns descendants after npm or another intermediate parent exits.
    import ctypes
    from ctypes import wintypes

    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.CreateJobObjectW.argtypes = [ctypes.c_void_p, wintypes.LPCWSTR]
    kernel.CreateJobObjectW.restype = wintypes.HANDLE
    kernel.AssignProcessToJobObject.argtypes = [wintypes.HANDLE, wintypes.HANDLE]
    kernel.TerminateJobObject.argtypes = [wintypes.HANDLE, wintypes.UINT]
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    job = kernel.CreateJobObjectW(None, None)
    if not job:
        raise ctypes.WinError(ctypes.get_last_error())

    launcher = """import subprocess, sys
if sys.stdin.buffer.read(1) != b"1":
    sys.exit(1)
sys.exit(subprocess.call(sys.argv[1:]))
"""
    child = None
    try:
        child = subprocess.Popen([sys.executable, "-c", launcher, *command], stdin=subprocess.PIPE,
                                 creationflags=subprocess.CREATE_NO_WINDOW, **options)
        if not kernel.AssignProcessToJobObject(job, wintypes.HANDLE(int(child._handle))):
            raise ctypes.WinError(ctypes.get_last_error())
        child.stdin.write(b"1")
        child.stdin.close()
    except BaseException:
        kernel.TerminateJobObject(job, 1)
        kernel.CloseHandle(job)
        if child is not None:
            child.kill()
            child.wait(timeout=5)
        raise
    child.owned_job = (kernel, job)
    return child


def stop_owned(child):
    if os.name == "nt":
        kernel, job = child.owned_job
        try:
            if not kernel.TerminateJobObject(job, 1):
                import ctypes
                raise ctypes.WinError(ctypes.get_last_error())
        finally:
            kernel.CloseHandle(job)
    else:
        try:
            os.killpg(child.pid, signal.SIGTERM)
        except ProcessLookupError:
            child.wait(timeout=5)
            return
        deadline = time.monotonic() + 3
        while time.monotonic() < deadline:
            child.poll()
            try:
                os.killpg(child.pid, 0)
            except ProcessLookupError:
                return
            time.sleep(0.05)
        try:
            os.killpg(child.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
    child.wait(timeout=5)


def run_owned(command, *, timeout=900, **options):
    child = start_owned(command, **options)
    try:
        return child.wait(timeout=timeout)
    finally:
        stop_owned(child)


def wait_mysql_tcp():
    # The container healthcheck is authenticated inside MySQL. Verify the published port
    # reaches the final server by reading its protocol handshake before starting JDBC.
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        try:
            with socket.create_connection(("127.0.0.1", 3308), timeout=1) as client:
                with client.makefile("rb") as packet:
                    header = packet.read(5)
                    if len(header) == 5 and header[3:] == b"\x00\x0a":
                        return
        except OSError:
            pass
        time.sleep(0.2)
    raise RuntimeError("Isolated MySQL did not complete a TCP handshake")


def interrupt(_signum, _frame):
    raise KeyboardInterrupt

def verify_test_reports(module, task, exit_code):
    reports = list((ROOT / module / "build/test-results" / task).glob("TEST-*.xml"))
    suites = [ET.parse(report).getroot() for report in reports]
    counts = {key: sum(int(suite.attrib[key]) for suite in suites)
              for key in ("tests", "failures", "errors", "skipped")}
    print(f"{module}/{task}: {counts}", flush=True)
    if exit_code == 0 and (not counts["tests"] or any(counts[k] for k in ("failures", "errors", "skipped"))):
        raise RuntimeError(f"Required tests missing or unsuccessful: {module}/{task}")


def catalog_role_sql(compose, env, phase):
    template = (ROOT / "scripts/catalog-db-roles.sql").read_text(encoding="utf-8")
    bootstrap, table_grants = template.split("-- Table-specific grants (apply after Flyway).")
    private_image_grants = (ROOT / "scripts/catalog-image-db-roles.sql").read_text(encoding="utf-8")
    if phase == "tables":
        statements = [table_grants.replace("__CATALOG_SCHEMA__", "sakezuki_auth_it"),
                      private_image_grants.replace("__CATALOG_SCHEMA__", "sakezuki_auth_it"),
                      "ALTER USER 'catalog_it_migrator'@'%' ACCOUNT LOCK;"]
        planner_grants = (ROOT / "scripts/catalog-image-operating-planner.sql").read_text(encoding="utf-8")
        statements.append(planner_grants.replace("__CATALOG_SCHEMA__", "sakezuki_auth_it"))
        for role in ("approver", "migrator", "planner"):
            password = secrets.token_urlsafe(32)
            env[f"AUTH_TEST_IMAGE_{role.upper()}_PASSWORD"] = password
            account = f"'catalog_it_image_{role}'@'%'"
            statements.extend((f"CREATE USER {account} IDENTIFIED BY '{password}';",
                               f"GRANT 'catalog_image_{role}' TO {account};",
                               f"SET DEFAULT ROLE 'catalog_image_{role}' TO {account};"))
    else:
        _, schema_grants = bootstrap.split("-- Schema-wide grants (apply before Flyway).")
        statements = ["CREATE DATABASE sakezuki_roles_it;",
                      bootstrap.replace("__CATALOG_SCHEMA__", "sakezuki_auth_it"),
                      schema_grants.replace("__CATALOG_SCHEMA__", "sakezuki_roles_it")]

        for role, user in (("reader", "reader"), ("guide_writer", "guide"), ("backend_runtime", "backend"),
                           ("migrator", "migrator"), ("guide_writer", "legacy")):
            password = secrets.token_urlsafe(32)
            env[f"AUTH_TEST_CATALOG_{user.upper()}_PASSWORD"] = password
            account = f"'catalog_it_{user}'@'%'"
            statements.extend((f"CREATE USER {account} IDENTIFIED BY '{password}';",
                               f"GRANT 'catalog_{role}' TO {account};",
                               f"SET DEFAULT ROLE 'catalog_{role}' TO {account};"))
        statements.append("ALTER USER 'catalog_it_legacy'@'%' ACCOUNT LOCK;")
    subprocess.run(compose + ["exec", "-T", "mysql-auth-test", "sh", "-c",
                              'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -u root'],
                   env=env, cwd=ROOT, input="\n".join(statements), text=True, check=True, capture_output=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--keep-database", action="store_true", help="Keep only the isolated test container for further testing")
    parser.add_argument("--e2e", action="store_true", help="Also start isolated backend/frontend and run Chromium tests")
    parser.add_argument("--e2e-grep", help="Playwright test title filter (requires --e2e)")
    args = parser.parse_args()
    if args.e2e_grep and not args.e2e:
        parser.error("--e2e-grep requires --e2e")
    env = os.environ.copy()
    env.update(AUTH_TEST_DB_PASSWORD=secrets.token_urlsafe(32), AUTH_TEST_DB_USER="auth_it",
               AUTH_TEST_JDBC_URL="jdbc:mysql://127.0.0.1:3308/sakezuki_auth_it?serverTimezone=UTC&characterEncoding=UTF-8")
    env.update(AUTH_TEST_LOGIN_EMAIL=secrets.token_hex(12) + "@example.invalid", AUTH_TEST_LOGIN_PASSWORD=secrets.token_urlsafe(24),
               AUTH_TEST_BASE_URL="http://localhost:3001", BACKEND_ORIGIN="http://127.0.0.1:8316", AUTH_TEST_DIST_DIR=".next-auth-e2e")
    env.update(AUTH_TEST_SECOND_EMAIL=secrets.token_hex(12) + "@example.invalid", AUTH_TEST_SECOND_PASSWORD=secrets.token_urlsafe(24))
    for role in ("ADMIN", "OTHER_ADMIN"):
        env[f"AUTH_TEST_{role}_EMAIL"] = secrets.token_hex(12) + "@example.invalid"
        env[f"AUTH_TEST_{role}_PASSWORD"] = secrets.token_urlsafe(24)
    # 일반 기동 테스트도 같은 분리 DB만 사용한다. 기존 .env를 테스트 설정으로 가져오지 않는다.
    env.update(SPRING_CONFIG_IMPORT="", MYSQL_HOST="127.0.0.1", MYSQL_PORT="3308", MYSQL_DATABASE="sakezuki_auth_it",
               MYSQL_USER=env["AUTH_TEST_DB_USER"], MYSQL_PASSWORD=env["AUTH_TEST_DB_PASSWORD"], JWT_SECRET=base64.b64encode(secrets.token_bytes(32)).decode("ascii"),
               GOOGLE_CLIENT_ID="isolated-test", GOOGLE_CLIENT_SECRET="isolated-test", GEMINI_API_KEY="isolated-test")
    project = f"sakezuki-auth-it-{os.getpid()}-{secrets.token_hex(4)}"
    compose = ["docker", "compose", "-p", project, "-f", str(ROOT / "compose.auth-test.yaml")]
    print(f"Isolated Docker project: {project}", flush=True)
    children = []
    logs = []
    tsconfig = ROOT / "frontend/tsconfig.json"
    tsconfig_before = tsconfig.read_bytes()
    tsconfig_generated = None
    try:
        subprocess.run(compose + ["up", "-d", "--wait", "--wait-timeout", "120"], env=env, cwd=ROOT, check=True)
        wait_mysql_tcp()
        # Flyway upgrade/repair tests use a separate disposable schema in the same container.
        subprocess.run(compose + ["exec", "-T", "mysql-auth-test", "sh", "-c",
                                  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -u root'], env=env, cwd=ROOT,
                       input="CREATE DATABASE IF NOT EXISTS sakezuki_catalog_it;\n"
                             "GRANT ALL ON sakezuki_catalog_it.* TO 'auth_it'@'%';\n"
                             "CREATE DATABASE IF NOT EXISTS sakezuki_owner_it;\n"
                             "GRANT ALL ON sakezuki_owner_it.* TO 'auth_it'@'%';\n",
                       text=True, check=True)
        catalog_role_sql(compose, env, "bootstrap")
        # 저장소 wrapper의 실행 비트와 관계없이 Linux에서도 동일한 검증을 실행한다.
        wrapper = [str(ROOT / "backend" / "gradlew.bat")] if os.name == "nt" else ["bash", str(ROOT / "backend" / "gradlew")]
        gradle = wrapper + ["cleanTest", "cleanAuthIntegrationTest", "test", "authIntegrationTest", "--no-daemon"]
        result = run_owned(gradle, env=env, cwd=ROOT / "backend")
        for task in ("test", "authIntegrationTest"):
            verify_test_reports("backend", task, result)
        if result:
            return result
        catalog_role_sql(compose, env, "tables")
        tools_dir = ROOT / "tools"
        tools_wrapper = ([str(tools_dir / "gradlew.bat")] if os.name == "nt"
                         else ["bash", str(tools_dir / "gradlew")])
        tools_result = run_owned(tools_wrapper + ["--no-daemon", "cleanCatalogIntegrationTest",
                                                      "catalogIntegrationTest"], env=env, cwd=tools_dir)
        verify_test_reports("tools", "catalogIntegrationTest", tools_result)
        if tools_result:
            return tools_result
        if not args.e2e:
            return 0
        classpath_result = run_owned(wrapper + ["authE2eClasspath", "--no-daemon"], env=env, cwd=ROOT / "backend")
        if classpath_result:
            return classpath_result
        classpath = (ROOT / "backend/build/auth-e2e-classpath.txt").read_text().replace("\\", "/")
        java_args = ROOT / "backend/build/auth-e2e.args"
        java_args.write_text('-cp\n"' + classpath + '"\ncom.sakezuki.backend.auth.AuthE2eServer\n', encoding="utf-8")
        def start(command, cwd, log_name):
            log = open(ROOT / "backend/build" / log_name, "w", encoding="utf-8")
            logs.append(log)
            process = start_owned(command, cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT)
            children.append(process)
            return process
        backend = start(["java", "@" + str(java_args)], ROOT / "backend", "auth-e2e-backend.log")
        wait_http("http://127.0.0.1:8316/api/sake/list", backend)
        # The fixture insertion occurs immediately after the HTTP server starts.
        fixture_deadline = time.monotonic() + 60
        while backend.poll() is None and time.monotonic() < fixture_deadline:
            backend_log = (ROOT / "backend/build/auth-e2e-backend.log").read_text(encoding="utf-8", errors="replace")
            food = re.search(r"AUTH_E2E_FOOD=(.+)", backend_log)
            if "AUTH_E2E_READY" in backend_log and food:
                # 합성 캐시 조건을 전달해 크레딧 E2E가 환경 누락으로 skip되지 않게 한다.
                env["AUTH_TEST_FOOD"] = food.group(1).strip()
                break
            time.sleep(0.1)
        else:
            raise RuntimeError("E2E fixture initialization failed; inspect the ignored backend/build log")
        npm = "npm.cmd" if os.name == "nt" else "npm"
        frontend = start([npm, "run", "dev", "--", "--port", "3001"], ROOT / "frontend", "auth-e2e-frontend.log")
        wait_http("http://localhost:3001/login", frontend)
        tsconfig_generated = tsconfig.read_bytes()
        wait_http("http://localhost:3001/account", frontend)
        command = [npm, "run", "test:e2e"]
        if args.e2e_grep:
            command += ["--", "--grep", args.e2e_grep]
        result = run_owned(command, cwd=ROOT / "frontend", env=env)
        if result or args.e2e_grep:
            return result
        # The second fixture only receives a fresh login. A stale write must not affect its rows or quota.
        counts = subprocess.run(compose + ["exec", "-T", "mysql-auth-test", "sh", "-c",
                                'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -u root --default-character-set=utf8mb4 -N -B sakezuki_auth_it'],
                                env=env, cwd=ROOT, capture_output=True, text=True, check=True, input=f"""
            SELECT (SELECT COUNT(*) FROM CATALOG_SUBMISSION WHERE owner_no=m.no),
                   (SELECT COUNT(*) FROM SUBMISSION_ATTACHMENT WHERE owner_no=m.no),
                   (SELECT COALESCE(SUM(reserved_bytes),0) FROM SUBMISSION_ATTACHMENT WHERE owner_no=m.no),
                   (SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=m.no)
            FROM MEMBER m WHERE m.email='{env["AUTH_TEST_SECOND_EMAIL"]}';
            """)
        if counts.stdout.strip().split() != ["0","0","0","10"]:
            raise RuntimeError("Cross-session fixture data changed")
        print("Cross-session fixture: submissions=0, attachments=0, reserved_bytes=0, unchanged_credit=10", flush=True)
        admins = subprocess.run(compose + ["exec", "-T", "mysql-auth-test", "sh", "-c",
                                'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -u root --default-character-set=utf8mb4 -N -B sakezuki_auth_it'],
                                env=env, cwd=ROOT, capture_output=True, text=True, check=True, input=f"""
            SELECT r.payload->>'$.notes',
                   (SELECT COUNT(*) FROM SUBMISSION_APPROVAL a WHERE a.submission_id=s.id),
                   (SELECT COUNT(*) FROM SUBMISSION_APPROVAL a JOIN MEMBER m ON m.no=a.actor_no
                        WHERE a.submission_id=s.id AND m.email='{env["AUTH_TEST_ADMIN_EMAIL"]}'),
                   (SELECT COUNT(*) FROM SUBMISSION_IMAGE_APPROVAL_JOB j WHERE j.submission_id=s.id),
                   (SELECT COUNT(*) FROM SUBMISSION_IMAGE_APPROVAL_JOB j JOIN MEMBER m ON m.no=j.actor_no
                        WHERE j.submission_id=s.id AND m.email='{env["AUTH_TEST_ADMIN_EMAIL"]}'),
                   (SELECT COUNT(*) FROM SUBMISSION_IMAGE_APPROVAL_JOB j JOIN MEMBER m ON m.no=j.cancelled_by
                        WHERE j.submission_id=s.id AND m.email='{env["AUTH_TEST_OTHER_ADMIN_EMAIL"]}'),
                   (SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT e JOIN SUBMISSION_IMAGE_APPROVAL_JOB j ON j.asset_id=e.asset_id
                        WHERE j.submission_id=s.id),
                   (SELECT COUNT(*) FROM SUBMISSION_EVENT e WHERE e.submission_id=s.id AND e.actor_role='ADMIN')
            FROM CATALOG_SUBMISSION s JOIN SUBMISSION_REVISION r
                ON r.submission_id=s.id AND r.revision_no=s.current_revision_no
            WHERE r.payload->>'$.notes' IN ('E2E_ADMIN_DELAYED_200','E2E_ADMIN_DELAYED_202','E2E_ADMIN_EXPIRED_401');
            """)
        expected = {
            "E2E_ADMIN_DELAYED_200": ["1", "1", "0", "0", "0", "0", "1"],
            "E2E_ADMIN_DELAYED_202": ["0", "0", "1", "1", "1", "1", "0"],
            "E2E_ADMIN_EXPIRED_401": ["0", "0", "0", "0", "0", "0", "0"],
        }
        actual = dict((parts[0], parts[1:]) for parts in
                      (row.split("\t") for row in admins.stdout.strip().splitlines()))
        if actual != expected:
            raise RuntimeError(f"Admin cross-session approval, rights or audit counters changed: {actual}")
        print("Admin cross-session fixtures: three submissions and approval, rights, job, audit invariants confirmed", flush=True)
        return 0
    finally:
        cleanup_failures = []
        for child in reversed(children):
            try:
                stop_owned(child)
            except (OSError, subprocess.TimeoutExpired) as error:
                cleanup_failures.append(error)
        for log in logs:
            log.close()
        # Next may add generated type paths. Restore only its known edit, never concurrent user edits.
        if tsconfig_generated is not None and tsconfig.read_bytes() == tsconfig_generated:
            tsconfig.write_bytes(tsconfig_before)
        if not args.keep_database:
            # This project has a tmpfs DB and no application data volumes.
            subprocess.run(compose + ["down"], env=env, cwd=ROOT, check=True, timeout=45)
        if cleanup_failures:
            raise RuntimeError("Could not stop an integration test process") from cleanup_failures[0]


def wait_http(url, process):
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError("Test server stopped; inspect the ignored backend/build test logs")
        try:
            with urllib.request.urlopen(url, timeout=2) as response:
                if response.status == 200:
                    return
        except (urllib.error.URLError, OSError):
            pass
        time.sleep(0.3)
    raise RuntimeError("Timed out waiting for the isolated test server")


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, interrupt)
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
