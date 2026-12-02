"""Read-only image UI rehearsal on the existing isolated OCI pilot."""
from base64 import b64encode
from contextlib import ExitStack
from hashlib import sha256
from http.cookiejar import CookieJar
import json
from pathlib import Path
import re
import secrets
import shlex
from shutil import copyfile
import socket
import subprocess
from time import monotonic, sleep
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import (
    build_opener, HTTPRedirectHandler, HTTPCookieProcessor, ProxyHandler, Request,
)

from catalog_image_pilot_run import (
    BUCKETS, RUN, PLAN_SHA, SCOPE, SCOPE_SHA, assert_no_operating_worker, production_health, secret_input, service,
    verify_isolation, verify_plan, verify_success,
)
from prepare_catalog_image_pilot import ROOT, SCHEMA

SERVICES = ("pilot-edge", "pilot-frontend", "pilot-backend")
FRONT = "http://localhost:3087"
BACK = "http://127.0.0.1:8387"
EMAILS = ("pilot-owner@example.invalid", "pilot-other@example.invalid")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def client():
    return build_opener(ProxyHandler({}), NoRedirect(), HTTPCookieProcessor(CookieJar()))


def http(opener, base, path, *, data=None, headers=None, maximum=13_000_000):
    request = Request(base + path, data=None if data is None else json.dumps(data).encode(),
                      headers={"Origin": FRONT, "Content-Type": "application/json", **(headers or {})})
    try:
        response = opener.open(request, timeout=20)
    except HTTPError as error:
        response = error
    except (URLError, OSError):
        raise RuntimeError("Pilot HTTP endpoint is unavailable") from None
    with response:
        body = response.read(maximum + 1)
        if len(body) > maximum:
            raise RuntimeError("Unexpected pilot HTTP payload size")
        return response.code, response.headers, body


def completed_manifest(pilot):
    manifest = json.loads((pilot.state / "pilot-manifest.json").read_text())
    expected = {"id": RUN, "plan_sha": PLAN_SHA, "scope_sha": SCOPE_SHA, "owner_no": 1,
                "use_scope": "PERSONAL", "state": "ACTIVE"}
    if manifest["run_uuid"] != RUN or len(manifest["run"]) != 1 or any(
            manifest["run"][0].get(key) != value for key, value in expected.items()):
        raise RuntimeError("Completed manifest does not match the reviewed personal pilot")
    rows = manifest["objects"]
    jobs = {row["sake_no"]: row for row in rows}
    if (set(jobs) != set(map(int, SCOPE.split(","))) or len(rows) != 40
            or any(row["public_link"] or row["live_lease"] for row in rows)
            or verify_success(manifest, jobs) != 20):
        raise RuntimeError("Expected 20 successful jobs and 40 verified private-scope objects")
    delivery = {row["sake_no"]: row for row in rows if row["storage_area"] == "DELIVERY"}
    if any(row["transformed_mime"] != "image/jpeg" or not re.fullmatch(r"[a-f0-9-]{36}", row["asset_id"])
           for row in delivery.values()):
        raise RuntimeError("Expected the reviewed JPEG delivery objects")

    # Require live DB correspondence. Read only, through the existing isolated DB connection.
    live = pilot.sql(f"""USE {SCHEMA};
        SELECT j.sake_no,j.asset_id,j.source_id,o.object_key,o.stored_sha256,o.stored_bytes
        FROM CATALOG_IMAGE_JOB j JOIN CATALOG_IMAGE_RUN r ON r.id=j.run_id
        JOIN IMAGE_OBJECT o ON o.id=j.delivery_id AND o.asset_id=j.asset_id
        WHERE j.run_id='{RUN}' AND j.state='SUCCEEDED' AND r.owner_no=1 AND r.use_scope='PERSONAL'
          AND r.state='ACTIVE' AND r.plan_sha='{PLAN_SHA}' AND r.scope_sha='{SCOPE_SHA}'
          AND o.storage_area='DELIVERY' AND o.storage_state='VERIFIED'
          AND NOT EXISTS(SELECT 1 FROM SAKE_IMAGE s WHERE s.asset_id=j.asset_id)
        ORDER BY j.sake_no;
    """).splitlines()
    columns = ("sake_no", "asset_id", "source_id", "object_key", "stored_sha256", "stored_bytes")
    wanted = ["\t".join(str(delivery[no][field]) for field in columns) for no in sorted(delivery)]
    if live != wanted:
        raise RuntimeError("Live pilot ledger differs from the 20-object delivery manifest")
    return delivery


def credentials():
    endpoint = secret_input("R2 account HTTPS endpoint: ")
    if not re.fullmatch(r"https://[a-f0-9]{32}\.r2\.cloudflarestorage\.com/?", endpoint):
        raise RuntimeError("Invalid R2 account HTTPS endpoint")
    result = {}
    prefix = "IMAGE_PRIVATE_DELIVERY_R2_"
    for name in ("ACCESS_KEY_ID", "SECRET_ACCESS_KEY"):
        value = secret_input(f"PRIVATE_DELIVERY RO {name}: ")
        if not re.fullmatch(r"[A-Za-z0-9+/=_-]{16,128}", value):
            raise RuntimeError("Invalid R2 credential format")
        result[prefix + name] = value
    result.update({prefix + "REGION": "auto", prefix + "BUCKET": BUCKETS["PRIVATE_DELIVERY"],
                   prefix + "ENDPOINT": endpoint, "JWT_SECRET": b64encode(secrets.token_bytes(32)).decode()})
    return result


def user_password(email):
    value = secret_input(f"{email} pilot password: ")
    if not re.fullmatch(r"[!-~]{16,72}", value):
        raise RuntimeError("Use 16–72 printable ASCII characters for the pilot password")
    return value


def build_and_seed(pilot):
    backend = Path("/workspace/repo/backend")
    passwords = [user_password(email) for email in EMAILS]
    if passwords[0] == passwords[1]:
        raise RuntimeError("Use distinct passwords for the two pilot members")
    with service(pilot, "pilot-java"):
        pilot.jvm_run(["bash", "./gradlew", "-q", "bootJar", "authE2eClasspath"], cwd=backend)
        cp = (ROOT / "backend/build/auth-e2e-classpath.txt").read_text().strip()
        hashes = pilot.compose_run(
            ["exec", "-T", "pilot-java", "java", "-cp", cp, "/workspace/repo/scripts/PilotPasswordHash.java"],
            input_text="\n".join(passwords) + "\n", command="Pilot BCrypt fixture").splitlines()
    if len(hashes) != 2 or not all(re.fullmatch(r"\$2[aby]\$\d{2}\$[./A-Za-z0-9]{53}", h) for h in hashes):
        raise RuntimeError("Expected two BCrypt hashes")
    jars = [jar for jar in (ROOT / "backend/build/libs").glob("*.jar") if not jar.name.endswith("-plain.jar")]
    if len(jars) != 1:
        raise RuntimeError("Expected exactly one isolated Backend boot jar")
    temporary = pilot.state / "ui-backend.tmp"
    copyfile(jars[0], temporary)
    temporary.replace(pilot.state / "ui-backend.jar")
    pilot.compose_run(["build", "pilot-frontend"], timeout=1800, command="Pilot Frontend build", public_build=True)

    # Only the two synthetic members are eligible. Check exact identity and roles before changing passwords.
    found = pilot.sql(f"""USE {SCHEMA};
        SELECT m.no,m.email FROM MEMBER m WHERE m.email IN ('{EMAILS[0]}','{EMAILS[1]}')
          AND m.status='ACTIVE'
          AND (SELECT COUNT(*) FROM MEMBER_AUTHORITY a WHERE a.member_no=m.no)=1
          AND EXISTS(SELECT 1 FROM MEMBER_AUTHORITY a WHERE a.member_no=m.no AND a.authority='ROLE_USER')
        ORDER BY FIELD(m.email,'{EMAILS[0]}','{EMAILS[1]}');
    """).splitlines()
    if len(found) != 2 or found[0] != f"1\t{EMAILS[0]}" or not found[1].endswith("\t" + EMAILS[1]):
        raise RuntimeError("Expected the two non-admin pilot login fixtures")
    updates = "".join(f"UPDATE MEMBER SET password='{digest}' WHERE email='{email}' AND status='ACTIVE';\n"
                      for email, digest in zip(EMAILS, hashes))
    pilot.sql(f"USE {SCHEMA};\nSTART TRANSACTION;\n{updates}COMMIT;")


def snapshot(pilot):
    production_health(pilot)
    print(pilot.docker_run(["ps", "--filter", "label=com.docker.compose.project=sakezuki",
                            "--format", "{{.Names}} {{.Status}}"]))
    print(pilot.compose_run(["ps", "-a", "pilot-db", *SERVICES]))
    active = [name for name in ("pilot-db", *SERVICES) if pilot.compose_run(["ps", "-q", name])]
    if active:
        print(pilot.docker_run(["stats", "--no-stream", "--format", "{{.Name}} {{.CPUPerc}} {{.MemUsage}}",
                                *[f"sakezuki-img03c-it-{name}-1" for name in active]]))
    for path, fields in (("/proc/meminfo", ("MemAvailable:", "SwapTotal:", "SwapFree:")),
                         ("/proc/vmstat", ("pswpin ", "pswpout "))):
        print("\n".join(line for line in Path(path).read_text().splitlines() if line.startswith(fields)))


def assert_ui_ports():
    for port in (8387, 3087):
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", port))


def stop(pilot):
    pilot.assert_owner()
    pilot.stop_services(*SERVICES)


def wait_http(base, path):
    end = monotonic() + 60
    opener = client()
    while monotonic() < end:
        try:
            status, _, body = http(opener, base, path, maximum=500_000)
            if status == 200 and (path == "/" or json.loads(body).get("status") == "UP"):
                return
        except (RuntimeError, ValueError):
            pass
        sleep(1)
    raise RuntimeError("Isolated app readiness timed out")


def backend_settings(pilot):
    # Parse only the three generated DB settings. Build a separate, explicit JVM environment.
    env = {}
    allowed = {"SPRING_DATASOURCE_URL", "MYSQL_USER", "MYSQL_PASSWORD"}
    for line in (pilot.state / "pilot-backend.env").read_text().splitlines():
        match = re.fullmatch(r"export ([A-Z_]+)=(.*)", line)
        if match and match[1] in allowed:
            values = shlex.split(match[2])
            if len(values) != 1:
                raise RuntimeError("Invalid isolated Backend role file")
            env[match[1]] = values[0]
    if (env.get("SPRING_DATASOURCE_URL") != f"jdbc:mysql://pilot-db:3306/{SCHEMA}?sslMode=VERIFY_IDENTITY"
            or env.get("MYSQL_USER") != "pilot_backend"
            or not re.fullmatch(r"[a-f0-9]{48}", env.get("MYSQL_PASSWORD", ""))):
        raise RuntimeError("Unexpected isolated Backend role or JDBC TLS settings")
    env["JAVA_TOOL_OPTIONS"] = ("-Xmx288m -XX:MaxDirectMemorySize=48m -XX:ActiveProcessorCount=1 "
                               "-Djavax.net.ssl.trustStore=/workspace/ui/truststore "
                               "-Djavax.net.ssl.trustStorePassword=changeit")
    return env


def start(pilot):
    assert_no_operating_worker(pilot.docker_run)
    if not production_health(pilot):
        raise RuntimeError("Production readiness must be UP before pilot build/start")
    assert_ui_ports()
    snapshot(pilot)
    build_and_seed(pilot)
    if not production_health(pilot):
        raise RuntimeError("Production readiness changed during the pilot build")
    env = backend_settings(pilot)
    env.update(credentials())
    try:
        pilot.compose_run(["up", "-d", "--no-deps", "--no-build", "--pull", "never", "pilot-backend"])
        pilot.assert_owner()
        statements = "".join(f"export {key}={shlex.quote(value)}\n" for key, value in env.items())
        # The FIFO is process-local and unlinked after reading. Docker Config.Env contains no injected values.
        pilot.compose_run(["exec", "-T", "pilot-backend", "bash", "-ec",
                           'for i in {1..50}; do [[ -p /tmp/pilot-env ]] && break; sleep .1; done; '
                           '[[ -p /tmp/pilot-env ]]; cat > /tmp/pilot-env'],
                          input_text=statements, timeout=20, command="Pilot Backend secret handoff")
        wait_http(BACK, "/api/health/ready")
        pilot.compose_run(["up", "-d", "--no-deps", "--no-build", "--pull", "never",
                           "pilot-frontend", "pilot-edge"])
        wait_http(FRONT, "/")
        wait_http(FRONT, "/api/health/ready")
        if not production_health(pilot):
            raise RuntimeError("Production readiness changed during isolated startup")
        snapshot(pilot)
    except BaseException:
        stop(pilot)
        raise
    finally:
        env.clear()


def session(email):
    opener = client()
    code, _, body = http(opener, FRONT, "/api/auth/csrf")
    if code != 200:
        raise RuntimeError("Pilot CSRF endpoint failed")
    csrf = json.loads(body)
    code, _, body = http(opener, FRONT, "/api/auth/login", data={"email": email, "password": user_password(email)},
                         headers={csrf["headerName"]: csrf["token"]})
    if code != 200:
        raise RuntimeError("Pilot fixture login failed")
    return opener, {"Authorization": "Bearer " + json.loads(body)["accessToken"]}


def verify_jpeg(response, expected):
    status, headers, body = response
    cache = {token.strip().lower() for token in headers.get("Cache-Control", "").split(",")}
    if (status != 200 or headers.get_content_type() != "image/jpeg" or not {"private", "no-store"} <= cache
            or len(body) != expected["stored_bytes"] or sha256(body).hexdigest() != expected["stored_sha256"]):
        raise RuntimeError("Pilot image response does not match the verified JPEG manifest")


def api(pilot, delivery):
    with ExitStack() as stack:
        owner, owner_headers = session(EMAILS[0])
        other, other_headers = session(EMAILS[1])
        for opener in (owner, other):
            stack.callback(logout, opener)
        anonymous = client()
        first = min(delivery)
        for no, obj in sorted(delivery.items()):
            asset = obj["asset_id"]
            path = f"/api/user/catalog-images/{no}/{asset}"
            verify_jpeg(http(owner, FRONT, path, headers=owner_headers), obj)
            for opener, headers, expected in ((other, other_headers, 404), (anonymous, {}, 401)):
                if http(opener, FRONT, path, headers=headers)[0] != expected:
                    raise RuntimeError("Unexpected private image access status")
            if http(anonymous, FRONT, f"/api/images/sakes/{no}/{asset}")[0] != 404:
                raise RuntimeError("Unexpected public image link")
            for opener, headers, is_owner in ((owner, owner_headers, True), (other, other_headers, False),
                                              (anonymous, {}, False)):
                status, _, body = http(opener, FRONT, f"/api/sake/{no}", headers=headers)
                detail = json.loads(body) if status == 200 else {}
                image = detail.get("imageUrl")
                if status != 200 or (is_owner and image != path) or (not is_owner and image not in (None, path)):
                    raise RuntimeError("Unexpected catalog detail image link")
                if image and ".r2.cloudflarestorage.com" in image:
                    raise RuntimeError("Direct R2 URL returned by pilot catalog")
                if no == first:
                    query = urlencode({"fd": detail["nameJa"]})
                    list_status, _, listing = http(opener, FRONT, "/api/sake/list?" + query, headers=headers)
                    cards = json.loads(listing)["list"] if list_status == 200 else []
                    card = next((item for item in cards if item["no"] == first), None)
                    url = card.get("imageUrl") if card else None
                    if (card is None or (is_owner and url != path)
                            or (not is_owner and url not in (None, path))):
                        raise RuntimeError("Unexpected catalog list image link")
    print("API PASS: 20 verified JPEGs, 20 foreign/anonymous/public denials per category")
    snapshot(pilot)


def logout(opener):
    code, _, body = http(opener, FRONT, "/api/auth/csrf")
    if code == 200:
        csrf = json.loads(body)
        http(opener, FRONT, "/api/auth/logout", data={}, headers={csrf["headerName"]: csrf["token"]})


def execute(pilot, action):
    # All Compose actions use the explicit overlay. Existing management commands retain the base file.
    pilot.compose[-2:-2] = ["-f", str(ROOT / "compose.img03c-pilot-ui.yaml")]
    if action in ("stop", "status"):
        pilot.assert_owner()
        if action == "stop":
            stop(pilot)
        snapshot(pilot)
        return
    verify_plan(pilot)
    verify_isolation(pilot)
    delivery = completed_manifest(pilot)
    if any(pilot.compose_run(["--profile", "worker", "--profile", "approver", "--profile", "inventory",
                             "ps", "-q", name])
           for name in ("pilot-worker", "pilot-approver", "pilot-java", "pilot-inventory")):
        raise RuntimeError("Stop the image pipeline services before UI verification")
    if action == "preflight":
        pilot.compose_run(["config", "--quiet"])
        print(f"Pilot UI preflight: {RUN}, {len(delivery)} verified delivery objects")
        snapshot(pilot)
    elif action == "start":
        start(pilot)
    elif action == "api":
        api(pilot, delivery)
