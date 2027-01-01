#!/usr/bin/env python3
"""Use two real JVMs, an isolated MySQL container and local Google OIDC and NAVER OAuth fixtures."""
import base64
import contextlib
import concurrent.futures
import datetime
import hashlib
import hmac
import http.cookiejar
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from apply_shared_schema import DDL, check_or_apply

ROOT = Path(__file__).resolve().parents[2]


def run(*args, **kwargs):
    return subprocess.run(args, check=True, text=True, **kwargs).stdout


def b64(value):
    return base64.urlsafe_b64encode(value).rstrip(b"=").decode()


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


class Redirects(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def request(browser, slot, path, *, headers=None, data=None, method=None):
    call = urllib.request.Request(f"http://127.0.0.1:{slot}{path}", headers=headers or {}, data=data, method=method)
    try:
        response = browser.open(call, timeout=12)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.code, response.headers, response.read()


def until_ready(port, process, expected=200):
    for _ in range(90):
        if process.poll() is not None:
            raise RuntimeError("Backend exited before readiness")
        try:
            if request(urllib.request.build_opener(), port, "/api/health/ready")[0] == expected:
                return
        except OSError:
            pass
        time.sleep(1)
    raise RuntimeError("Backend readiness deadline")


def start_backend(jar, slot, env, log, *, shared, fixture_classpath=None):
    launch = (["-cp", fixture_classpath, "com.sakezuki.backend.auth.NaverSlotFixture"]
              if fixture_classpath else ["-jar", str(jar)])
    return subprocess.Popen(["java", *launch, "--spring.config.import=",
                             "--server.address=127.0.0.1", f"--server.port={slot}",
                             f"--sakezuki.blue-green.enabled={str(shared).lower()}"],
                            cwd=log.parent, env=env, stdout=log.open("w"), stderr=subprocess.STDOUT)


def stop(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def oidc(server_root):
    key = server_root / "oidc-key.pem"
    run("openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048", "-out", str(key),
        stderr=subprocess.DEVNULL)
    modulus = run("openssl", "rsa", "-in", str(key), "-modulus", "-noout", capture_output=True).split("=")[1]
    public = {"kty": "RSA", "kid": "fixture", "alg": "RS256", "use": "sig",
              "e": "AQAB", "n": b64(bytes.fromhex(modulus.strip()))}
    codes = {}
    exchanges = []
    naver_codes = {}
    naver_profiles = {}
    google_profiles = {}
    naver_requests = []
    verification = {"calls": [], "received": threading.Event(), "respond": threading.Event()}

    def claims(nonce):
        return {"sub": "subject-fixture", "email": "fixture@example.test", "email_verified": True,
                "name": "OIDC Fixture", "aud": "isolated-client", "iss": issuer, "nonce": nonce,
                "iat": int(time.time()), "exp": int(time.time()) + 300}

    class Provider(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def send_json(self, data, status=200):
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            try:
                self.wfile.write(json.dumps(data).encode())
            except (BrokenPipeError, ConnectionResetError):
                pass

        def do_GET(self):
            if self.path == "/.well-known/openid-configuration":
                self.send_json({"issuer": issuer, "authorization_endpoint": issuer + "/authorize",
                                "token_endpoint": issuer + "/token", "jwks_uri": issuer + "/jwks",
                                "userinfo_endpoint": issuer + "/userinfo",
                                "response_types_supported": ["code"], "subject_types_supported": ["public"],
                                "id_token_signing_alg_values_supported": ["RS256"]})
            elif self.path == "/jwks":
                self.send_json({"keys": [public]})
            elif self.path == "/naver/profile":
                token = self.headers.get("Authorization", "").removeprefix("Bearer ")
                profile = naver_profiles.pop(token, None)
                if profile == "timeout":
                    time.sleep(6)
                elif profile == "error":
                    self.send_json({"resultcode": "024", "message": "Authentication failed"}, 401)
                elif profile == "malformed":
                    self.send_json({"resultcode": "00", "response": []})
                else:
                    self.send_json({"resultcode": "00", "response": profile})
            elif self.path == "/userinfo":
                token = self.headers.get("Authorization", "").removeprefix("Bearer ")
                self.send_json(google_profiles.get(token, claims("unused")))
            else:
                self.send_json({}, 404)

        def do_POST(self):
            raw = self.rfile.read(int(self.headers["Content-Length"]))
            if self.path == "/siteverify":
                payload = json.loads(raw)
                assert set(payload) == {"secret", "response", "idempotency_key"}
                assert payload["secret"] == "isolated-siteverify-secret"
                token = payload["response"]
                attempt = token.split(":")[1]
                calls = verification["calls"]
                calls.append((token, payload["idempotency_key"]))
                if token.startswith("retry:") and sum(value == token for value, _ in calls) == 1:
                    self.send_json({}, 503)
                    return
                if token.startswith("hold:"):
                    verification["received"].set()
                    assert verification["respond"].wait(6)
                self.send_json({"success": True, "hostname": "app.example.test",
                                "action": "onboarding_grant", "cdata": attempt,
                                "challenge_ts": datetime.datetime.now(datetime.timezone.utc).isoformat()})
                return
            data = urllib.parse.parse_qs(raw.decode())
            code = data.get("code", [""])[0]
            if self.path == "/naver/token":
                naver_requests.append(code)
                fixture = naver_codes.pop(code, None)
                if (not fixture or data.get("state") != [fixture[0]]
                        or data.get("grant_type") != ["authorization_code"]
                        or data.get("client_id") != ["naver-fixture"]
                        or data.get("client_secret") != ["naver-fixture-secret"]
                        or self.headers.get("Authorization")):
                    self.send_json({"error": "invalid_grant"})
                    return
                profile = fixture[1]
                if profile == "token-timeout":
                    time.sleep(6)
                elif profile == "token-malformed":
                    self.send_json({"token_type": "bearer", "expires_in": 300})
                else:
                    token = "naver-" + code
                    naver_profiles[token] = profile
                    self.send_json({"access_token": token, "token_type": "bearer",
                                    "expires_in": "300", "refresh_token": "fixture-discard"})
                return
            exchanges.append(code)
            if self.path != "/token" or code not in codes:
                self.send_json({"error": "invalid_grant"}, 400)
                return
            fixture = codes.pop(code)
            token = "fixture-access-token"
            if isinstance(fixture, dict):
                if "challenge" in fixture:
                    assert b64(hashlib.sha256(data["code_verifier"][0].encode()).digest()) == fixture["challenge"]
                    assert data["redirect_uri"] == [fixture["redirect"]]
                profile = claims(fixture["nonce"]) | fixture["claims"]
                token += "-" + code
                google_profiles[token] = profile
            else:
                profile = claims(fixture)
            content = (b64(b'{"typ":"JWT","alg":"RS256","kid":"fixture"}') + "." +
                       b64(json.dumps(profile).encode()))
            signature = subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(key)],
                                       input=content.encode(), capture_output=True, check=True).stdout
            self.send_json({"access_token": token, "token_type": "Bearer",
                            "expires_in": 300, "scope": "openid profile email",
                            "id_token": content + "." + b64(signature)})

    server = ThreadingHTTPServer(("127.0.0.1", 0), Provider)
    issuer = f"http://127.0.0.1:{server.server_port}"
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server, issuer, codes, exchanges, naver_codes, naver_requests, verification


def auth_checks(blue, green, codes, exchanges, issuer):
    jar = http.cookiejar.CookieJar()
    browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar), Redirects())
    content_headers = {"Content-Type": "application/json"}

    def csrf(slot):
        status, _, body = request(browser, slot, "/api/auth/csrf")
        assert status == 200, status
        token = json.loads(body)
        return {**content_headers, token["headerName"]: token["token"]}

    def post(slot, path, headers, document=None):
        return request(browser, slot, path, headers=headers, data=json.dumps(document or {}).encode())

    credentials = {"email": "member@example.test", "password": "FixturePassword123!"}
    signup = {**credentials, "name": "Fixture member", "passwordConfirmation": credentials["password"],
              "termsVersion": "test-v1", "privacyVersion": "test-v1", "termsAccepted": True, "privacyAccepted": True}
    assert post(green, "/api/auth/signup", content_headers, signup)[0] == 403
    assert post(green, "/api/auth/signup", csrf(blue), signup)[0] == 200
    assert post(blue, "/api/auth/logout", csrf(green))[0] == 204
    status, _, body = post(green, "/api/auth/login", csrf(blue), credentials)
    assert status == 200, ("cross-slot CSRF/login", status)
    token = json.loads(body)["accessToken"]
    authorization = {"Authorization": "Bearer " + token}
    queued_headers = csrf(green)
    first_session = next(cookie.value for cookie in jar if cookie.name == "JSESSIONID")
    assert request(browser, blue, "/api/user/me", headers=authorization)[0] == 200
    assert request(browser, green, "/api/user/me", headers=authorization)[0] == 200
    first_refresh = next(cookie.value for cookie in jar if cookie.path == "/api/auth")
    assert post(blue, "/api/auth/refresh", queued_headers)[0] == 200
    rotated = next(cookie.value for cookie in jar if cookie.path == "/api/auth")
    assert rotated != first_refresh
    assert post(green, "/api/auth/refresh", queued_headers)[0] == 200
    refresh = next(cookie for cookie in jar if cookie.path == "/api/auth")
    assert refresh.value != rotated
    assert next(cookie.value for cookie in jar if cookie.name == "JSESSIONID") == first_session
    assert post(green, "/api/auth/logout", csrf(blue))[0] == 204
    headers = csrf(green)
    session = next(cookie for cookie in jar if cookie.name == "JSESSIONID")
    headers["Cookie"] = f"{session.name}={session.value}; {refresh.name}={refresh.value}"
    assert post(blue, "/api/auth/refresh", headers)[0] == 401
    assert request(browser, blue, "/api/user/me", headers=authorization)[0] == 401
    print("PASS: cross-slot CSRF, standard login/JWT, refresh rotation, logout and rejected refresh replay")

    def begin(slot):
        status, headers, _ = request(browser, slot, "/oauth2/authorization/google")
        assert status == 302 and headers["Location"].startswith(issuer + "/authorize?"), status
        return urllib.parse.parse_qs(urllib.parse.urlsplit(headers["Location"]).query)

    def callback(slot, state, code):
        return request(browser, slot, "/login/oauth2/code/google?" +
                       urllib.parse.urlencode({"state": state, "code": code}))

    begun = begin(blue)
    assert callback(green, "forged", "never-exchange")[1]["Location"].endswith("/login?error=oauth")
    assert not exchanges
    begun = begin(blue)
    codes["code-blue-to-green"] = begun["nonce"][0]
    status, headers, _ = callback(green, begun["state"][0], "code-blue-to-green")
    assert status == 302 and headers["Location"].endswith("/signup/social"), (status, headers["Location"])
    assert exchanges == ["code-blue-to-green"]
    assert request(browser, blue, "/api/auth/social/signup-info")[0] == 200
    begun = begin(green)
    codes["code-green-to-blue"] = begun["nonce"][0]
    assert callback(blue, begun["state"][0], "code-green-to-blue")[1]["Location"].endswith("/signup/social")
    assert request(browser, green, "/api/auth/social/signup-info")[0] == 200
    assert callback(green, begun["state"][0], "code-green-to-blue")[1]["Location"].endswith("/login?error=oauth")
    assert exchanges == ["code-blue-to-green", "code-green-to-blue"], exchanges
    print("PASS: simulated Google OIDC Blue→Green and Green→Blue, forged state and callback replay rejected")
    status, _, body = post(blue, "/api/auth/login", csrf(green), credentials)
    assert status == 200, status
    return {"Authorization": "Bearer " + json.loads(body)["accessToken"]}


def credit_checks(blue, green, mysql, headers):
    def post(slot, action, suffix):
        browser = urllib.request.build_opener()
        return request(browser, slot, f"/api/user/slot-credit-fixture/{action}/{suffix}", headers=headers, data=b"")

    def reserve(slot, key, category="LEGACY"):
        status, _, payload = post(slot, "reserve", f"{key}?category={category}")
        return status, json.loads(payload)

    key = str(uuid.uuid4())
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        replies = [pool.submit(reserve, slot, key) for slot in (blue, green)]
        first, second = [reply.result(timeout=15) for reply in replies]
    assert first[0] == second[0] == 200
    assert first[1]["id"] == second[1]["id"] and first[1]["owner"] != second[1]["owner"]
    owner = blue if first[1]["owner"] else green
    opposite = green if owner == blue else blue
    assert post(opposite, "complete", first[1]["id"])[0] == 200
    status, pending = reserve(blue, str(uuid.uuid4()))
    assert status == 200
    assert post(green, "refund", pending["id"])[0] == 200
    assert post(blue, "refund", pending["id"])[0] == 200

    # A synthetic later-time bucket exercises the shared credit cap without an activation or provider path.
    run(*mysql, input="""
        SET @member = (SELECT no FROM MEMBER WHERE email='member@example.test');
        INSERT INTO CREDIT_GRANT(member_no,source,policy_version,reference_id,issued_amount,remaining,
            issued_at_epoch,expires_at_epoch,daily_limited)
        VALUES(@member,'ONBOARDING_FREE','fixture','slot-fixture',5,5,UNIX_TIMESTAMP(),UNIX_TIMESTAMP()+3600,TRUE);
        SET @grant = LAST_INSERT_ID();
        UPDATE CREDIT_ACCOUNT SET balance=balance+5 WHERE member_no=@member;
        INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch,credit_grant_id)
            SELECT member_no,'slot-fixture','GRANT',5,balance,UNIX_TIMESTAMP(),@grant
            FROM CREDIT_ACCOUNT WHERE member_no=@member;
        """)
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        calls = [pool.submit(reserve, slot, str(uuid.uuid4()), "ONBOARDING_FREE") for slot in (blue, green) * 2]
        outcomes = [call.result(timeout=15) for call in calls]
    assert sorted(status for status, _ in outcomes) == [200, 200, 200, 409]
    unpaid = [payload for status, payload in outcomes if status == 409][0]
    assert unpaid["credits"]["freeUsedToday"] == 3 and unpaid["credits"]["onboardingFreeBalance"] == 2
    grant_id = run(*mysql, input="""
        UPDATE CREDIT_GRANT SET issued_at_epoch=UNIX_TIMESTAMP()-7200, expires_at_epoch=UNIX_TIMESTAMP()-3600
            WHERE reference_id='slot-fixture';
        SELECT id FROM CREDIT_GRANT WHERE reference_id='slot-fixture';
        """, capture_output=True).strip()
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        calls = [pool.submit(post, slot, "expire", grant_id) for slot in (blue, green)]
        assert all(call.result(timeout=15)[0] == 200 for call in calls)
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
        calls = [pool.submit(post, slot, "refund", payload["id"])
                 for (status, payload), slot in zip(outcomes, (blue, green) * 2) if status == 200]
        assert all(call.result(timeout=15)[0] == 200 for call in calls)
    assert run(*mysql, input=f"""
        SELECT remaining,(SELECT SUM(used) FROM CREDIT_DAILY_USAGE u WHERE u.member_no=g.member_no),
            (SELECT SUM(delta) FROM CREDIT_LEDGER l WHERE l.credit_grant_id=g.id AND l.kind='EXPIRE')
        FROM CREDIT_GRANT g WHERE id={int(grant_id)};
        """, capture_output=True).strip() == "0\t0\t-5"
    print("PASS: separate JVMs share idempotency, reservation completion/refund, free quota, and expiry")



def naver_checks(blue, green, origin, codes, exchanges, mysql):
    run(*mysql, input="INSERT INTO SOCIAL_ACCOUNT (member_no, provider, provider_user_id) "
        "SELECT no, 'NAVER', 'subject-fixture' FROM MEMBER WHERE email='member@example.test'; "
        "INSERT INTO MEMBER(email,name,onboarding_signup) VALUES (NULL,'No email fixture',TRUE); "
        "INSERT INTO MEMBER_AUTHORITY (member_no,authority) VALUES (LAST_INSERT_ID(),'ROLE_USER'); "
        "INSERT INTO SOCIAL_ACCOUNT (member_no,provider,provider_user_id) "
        "SELECT no,'NAVER','Subject-fixture' FROM MEMBER WHERE name='No email fixture';")
    members = run(*mysql, capture_output=True, input="SELECT COUNT(*) FROM MEMBER;").strip()
    naver_members = run(*mysql, capture_output=True, input="SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider='NAVER';").strip()
    browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()), Redirects())

    def begin(slot):
        status, headers, _ = request(browser, slot, "/oauth2/authorization/naver")
        assert status == 302 and headers["Location"].startswith(origin + "/naver/authorize?")
        authorization = urllib.parse.parse_qs(urllib.parse.urlsplit(headers["Location"]).query)
        assert authorization["client_id"] == ["naver-fixture"]
        assert authorization["response_type"] == ["code"]
        assert authorization["redirect_uri"] == ["http://localhost/login/oauth2/code/naver"]
        assert "nonce" not in authorization and "openid" not in authorization.get("scope", [])
        return authorization["state"][0]

    def callback(slot, params, provider="naver"):
        status, headers, _ = request(browser, slot,
                                     "/login/oauth2/code/" + provider + "?" + urllib.parse.urlencode(params))
        assert status == 302, (params, status)
        return headers["Location"]

    for invalid in ({"code": "missing-state"}, {"state": "wrong", "code": "forged-state"}):
        begin(blue)
        assert callback(green, invalid).endswith("/login?error=oauth")
    state = begin(blue)
    assert callback(green, {"state": state, "error": "access_denied"}).endswith("/login?error=oauth")
    state = begin(blue)
    assert callback(green, {"state": state, "code": "wrong-provider"}, "google").endswith("/login?error=oauth")
    assert not exchanges

    for code, profile in (("missing-id", {"email": "member@example.test"}), ("blank-id", {"id": " "}),
                          ("token-missing", "token-malformed"), ("invalid-code", None),
                          ("profile-error", "error"), ("bad-profile", "malformed"),
                          ("profile-late", "timeout"), ("token-late", "token-timeout")):
        state = begin(blue)
        if profile is not None:
            codes[code] = state, profile
        assert callback(green, {"state": state, "code": code}).endswith("/login?error=oauth"), code
        assert request(browser, blue, "/api/auth/social/signup-info")[0] == 401

    for code, profile in (("no-consent", {"id": "different"}), ("same-email", {"id": "different", "email": "member@example.test"}),
                          ("different-case", {"id": "SUBJECT-fixture"})):
        state = begin(blue)
        codes[code] = state, profile
        assert callback(green, {"state": state, "code": code}).endswith("/login?error=signup-closed")
        assert request(browser, blue, "/api/auth/social/signup-info")[0] == 401

    for start, finish, code, profile, email in (
        (blue, green, "email-missing", {"id": "subject-fixture"}, "member@example.test"),
        (green, blue, "email-changed", {"id": "subject-fixture", "email": "different@example.test"}, "member@example.test"),
        (blue, green, "nullable-blue-green", {"id": "Subject-fixture"}, None),
        (green, blue, "nullable-green-blue", {"id": "Subject-fixture", "email": "member@example.test"}, None),
    ):
        state = begin(start)
        codes[code] = state, profile
        callback_params = {"state": state, "code": code}
        assert callback(finish, callback_params).endswith("/oauth/callback")
        csrf = json.loads(request(browser, finish, "/api/auth/csrf")[2])
        headers = {csrf["headerName"]: csrf["token"], "Content-Type": "application/json"}
        status, _, body = request(browser, start, "/api/auth/social/token", headers=headers, data=b"{}")
        assert status == 200 and "refreshToken" not in json.loads(body)
        token = json.loads(body)["accessToken"]
        authenticated = {"Authorization": "Bearer " + token}
        me = json.loads(request(browser, finish, "/api/user/me", headers=authenticated)[2])
        assert me["email"] == email
        if email is None:
            claims = token.split(".")[1]
            assert "email" not in json.loads(base64.urlsafe_b64decode(claims + "=" * (-len(claims) % 4)))
            csrf = json.loads(request(browser, start, "/api/auth/csrf")[2])
            headers = {csrf["headerName"]: csrf["token"], "Content-Type": "application/json"}
            status, _, body = request(browser, finish, "/api/auth/refresh", headers=headers, data=b"{}")
            assert status == 200
            renewed = {"Authorization": "Bearer " + json.loads(body)["accessToken"]}
            assert json.loads(request(browser, start, "/api/user/me", headers=renewed)[2]) == me
            csrf = json.loads(request(browser, finish, "/api/auth/csrf")[2])
            headers = {csrf["headerName"]: csrf["token"], "Content-Type": "application/json"}
            assert request(browser, start, "/api/auth/logout", headers=headers, data=b"{}")[0] == 204
        status, _, body = request(browser, finish, "/api/auth/csrf")
        assert status == 200
        csrf = json.loads(body)
        headers = {csrf["headerName"]: csrf["token"], "Content-Type": "application/json"}
        assert request(browser, finish, "/api/auth/social/token", headers=headers, data=b"{}")[0] == 401
        assert callback(finish, callback_params).endswith("/login?error=oauth")
        assert exchanges.count(code) == 1
        state = begin(start)
        assert callback(finish, {"state": state, "code": code}).endswith("/login?error=oauth")

    assert run(*mysql, capture_output=True, input="SELECT COUNT(*) FROM MEMBER;").strip() == members
    assert run(*mysql, capture_output=True, input="SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider='NAVER';").strip() == naver_members
    print("PASS: simulated NAVER cross-slot OAuth, binding, failure and replay handling, CLOSED and existing-account login")


def policy_checks(legacy, closed, codes, mysql):
    jar = http.cookiejar.CookieJar()
    browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar), Redirects())

    def post(slot, path, document):
        csrf = json.loads(request(browser, slot, "/api/auth/csrf")[2])
        return request(browser, slot, path, headers={
            csrf["headerName"]: csrf["token"], "Content-Type": "application/json",
        }, data=json.dumps(document).encode())

    def google(start, target, code):
        status, headers, _ = request(browser, start, "/oauth2/authorization/google")
        assert status == 302
        params = urllib.parse.parse_qs(urllib.parse.urlsplit(headers["Location"]).query)
        codes[code] = params["nonce"][0]
        return request(browser, target, "/login/oauth2/code/google?" +
                       urllib.parse.urlencode({"state": params["state"][0], "code": code}))[1]["Location"]

    def policy(slot):
        return json.loads(request(browser, slot, "/api/health/ready")[2])["signupPolicy"]

    assert ":LEGACY:" in policy(legacy)
    assert ":CLOSED:" in policy(closed)
    assert policy(legacy) != policy(closed)
    assert google(legacy, closed, "closed-new").endswith("/login?error=signup-closed")
    assert google(closed, legacy, "legacy-pending").endswith("/signup/social")
    form = {"name": "Fixture", "termsVersion": "test-v1", "privacyVersion": "test-v1",
            "termsAccepted": True, "privacyAccepted": True}
    assert post(closed, "/api/auth/social/signup", form)[0] == 403
    assert post(closed, "/api/auth/signup", {})[0] == 403
    assert google(closed, legacy, "legacy-register").endswith("/signup/social")
    assert post(legacy, "/api/auth/social/signup", form)[0] == 200
    assert google(legacy, closed, "closed-known").endswith("/oauth/callback")
    assert post(closed, "/api/auth/social/token", {})[0] == 200

    # Synthetic previously created cohort is recognized from the shared DB by both JVMs.
    run(*mysql, input="UPDATE MEMBER SET onboarding_signup=TRUE WHERE email='fixture@example.test';")
    try:
        assert google(closed, legacy, "limited-known").endswith("/oauth/callback")
        status, _, body = post(legacy, "/api/auth/social/token", {})
        assert status == 200
        headers = {"Authorization": "Bearer " + json.loads(body)["accessToken"], "Content-Type": "application/json"}
        for slot in (legacy, closed):
            assert request(browser, slot, "/api/user/account", headers=headers)[0] == 200
            assert request(browser, slot, "/api/recommend/food", headers=headers, data=b"{}")[0] == 403
            assert request(browser, slot, "/api/user/sake-submissions", headers=headers, data=b"{}")[0] == 403
        def onboard(slot, suffix="", payload=None, method=None):
            data = None if payload is None else json.dumps(payload).encode()
            code, _, body = request(browser, slot, "/api/user/onboarding" + suffix,
                                    headers=headers, data=data, method=method)
            return code, json.loads(body) if code == 200 else None

        budget = run(*mysql, input="SELECT COALESCE(SUM(attempts),0) FROM SAKEZUKI_GENERATION_BUDGET;",
                     capture_output=True)
        assert onboard(legacy)[1]["stage"] == "PROFILE"
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            futures = [pool.submit(onboard, slot, "/profile", {"version": 0, "displayName": f"Slot {slot}"}, "PUT")
                       for slot in (legacy, closed)]
            assert sorted(f.result(timeout=20)[0] for f in futures) == [200, 409]
        assert onboard(closed)[1]["stage"] == "PREFERENCES"
        assert onboard(closed, "/preferences", {"version": 1, "taste": "NONE", "purpose": "PAIRING",
                                                 "personalization": False}, "PUT")[0] == 200
        state = onboard(legacy, "/experience", {"version": 2, "exampleSlug": "grilled-fish"})[1]
        assert onboard(closed)[1] == state
        proof = state["experience"]
        assert onboard(closed, "/experience/confirm", {"version": 3, "experienceId": proof["id"],
                                                        "exampleVersion": proof["version"]})[0] == 200
        assert onboard(legacy)[1]["stage"] == "VERIFICATION_PENDING"
        assert run(*mysql, input="SELECT COALESCE(SUM(attempts),0) FROM SAKEZUKI_GENERATION_BUDGET;",
                   capture_output=True) == budget
        assert request(browser, legacy, "/api/recommend/food", headers=headers, data=b"{}")[0] == 403
        assert request(browser, closed, "/api/user/sake-submissions/uploads/intent", headers=headers, data=b"{}")[0] == 403
        assert post(closed, "/api/auth/logout", {})[0] == 204
    finally:
        run(*mysql, input="UPDATE MEMBER SET onboarding_signup=FALSE WHERE email='fixture@example.test';")
    print("PASS: cross-slot policy distinction, stale signup denial, known OAuth login, cross-slot onboarding writes and cohort write gates")


def schema_checks(mysql, limited):
    def sql(command):
        return run(*mysql, input=command, capture_output=True).strip()

    def rejected(client, expected, **options):
        try:
            check_or_apply(client, **options)
        except ValueError as failure:
            assert expected in str(failure), str(failure)
        else:
            raise AssertionError("Invalid shared schema was accepted")

    rejected(mysql, "MISSING", verify_only=True)
    try:
        check_or_apply(limited)
    except subprocess.CalledProcessError:
        pass
    else:
        raise AssertionError("Installation succeeded without CREATE permission")
    assert sql("SHOW TABLES;") == ""

    # A prior run created only the first table. Its data must survive the retry.
    sql(DDL.read_text().split(";", maxsplit=1)[0] + ";")
    sql("""INSERT INTO SPRING_SESSION VALUES
        ('fixture-row', 'fixture-session', 1, 1, 600, 9999999999999, 'fixture');""")
    sql("ALTER TABLE SPRING_SESSION DROP INDEX SPRING_SESSION_IX2;")
    rejected(mysql, "MISMATCH SPRING_SESSION expected index:SPRING_SESSION_IX2")
    assert sql("SHOW TABLES;") == "SPRING_SESSION"
    sql("CREATE INDEX SPRING_SESSION_IX2 ON SPRING_SESSION (EXPIRY_TIME);")
    check_or_apply(mysql)
    check_or_apply(mysql)
    check_or_apply(limited, verify_only=True)
    assert sql("SELECT PRINCIPAL_NAME FROM SPRING_SESSION;") == "fixture"

    sql("ALTER TABLE SAKEZUKI_GENERATION_BUDGET MODIFY attempts BIGINT NOT NULL;")
    rejected(mysql, "MISMATCH SAKEZUKI_GENERATION_BUDGET")
    sql("ALTER TABLE SAKEZUKI_GENERATION_BUDGET MODIFY attempts INT NOT NULL;")
    sql("ALTER TABLE SPRING_SESSION_ATTRIBUTES DROP FOREIGN KEY SPRING_SESSION_ATTRIBUTES_FK;")
    rejected(mysql, "MISMATCH SPRING_SESSION_ATTRIBUTES")
    sql("""ALTER TABLE SPRING_SESSION_ATTRIBUTES ADD CONSTRAINT SPRING_SESSION_ATTRIBUTES_FK
        FOREIGN KEY (SESSION_PRIMARY_ID) REFERENCES SPRING_SESSION(PRIMARY_ID) ON DELETE CASCADE;""")
    check_or_apply(mysql, verify_only=True)
    print("PASS: missing schema, insufficient CREATE, partial recovery, repeat, index/type/FK drift and data preservation")


def google_beta_signup(slot, codes):
    browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()), Redirects())

    def post(path, document):
        csrf = json.loads(request(browser, slot, "/api/auth/csrf")[2])
        return request(browser, slot, "/api/auth/" + path, headers={
            csrf["headerName"]: csrf["token"], "Content-Type": "application/json",
        }, data=json.dumps(document).encode())

    policy = json.loads(request(browser, slot, "/api/auth/signup-policy")[2])
    assert policy["socialEnabled"] and not policy["emailEnabled"] and not policy["naverSignupEnabled"]
    assert not policy["initialCreditOnSignup"] and not policy["demoEnabled"]
    assert post("signup", {})[0] == 403
    _, headers, _ = request(browser, slot, "/oauth2/authorization/google")
    params = urllib.parse.parse_qs(urllib.parse.urlsplit(headers["Location"]).query)
    codes["beta"] = {"nonce": params["nonce"][0], "claims": {"sub": "beta-google", "email": "beta@example.test"}}
    query = urllib.parse.urlencode({"state": params["state"][0], "code": "beta"})
    assert request(browser, slot, "/login/oauth2/code/google?" + query)[1]["Location"].endswith("/signup/social")
    status, _, body = post("social/signup", {"name": "Beta", "termsAccepted": True, "privacyAccepted": True,
                                            "termsVersion": policy["termsVersion"], "privacyVersion": policy["privacyVersion"]})
    assert status == 200
    return json.loads(body)["accessToken"]


def verification_checks(blue, green, mysql, secret, fixture, codes):
    base = "/api/user/onboarding"
    families = {}

    def sql(statement):
        return run(*mysql, input=statement, capture_output=True).strip()

    beta_token = google_beta_signup(blue, codes)
    beta_member = int(sql("SELECT no FROM MEMBER WHERE email='beta@example.test' AND onboarding_signup=TRUE"))
    assert sql(f"SELECT balance FROM CREDIT_ACCOUNT WHERE member_no={beta_member}") == "0"
    assert sql(f"SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no={beta_member}") == "0"

    def authorize(member):
        if member == beta_member:
            return {"Authorization": "Bearer " + beta_token, "Content-Type": "application/json"}
        now = int(time.time())
        claims = {"sub": str(member), "iss": "sakezuki", "iat": now, "exp": now + 900, "roles": ["ROLE_USER"],
                  "refresh_family": families[member]}
        content = b64(b'{"alg":"HS256"}') + "." + b64(json.dumps(claims).encode())
        token = content + "." + b64(hmac.digest(base64.b64decode(secret), content.encode(), hashlib.sha256))
        return {"Authorization": "Bearer " + token, "Content-Type": "application/json"}

    def call(slot, member, suffix, document=None, method=None, expected=200):
        data = json.dumps(document).encode() if document is not None else None
        result, headers, body = request(urllib.request.build_opener(), slot, base + suffix,
                                        headers=authorize(member), data=data, method=method)
        assert result == expected, (suffix, expected, result, body.decode())
        return (json.loads(body) if body and result == 200 else None), headers

    def prepare(member):
        family = families[member] = str(uuid.uuid4())
        sql(f"""
            INSERT INTO MEMBER(no,email,password,name,onboarding_signup)
            VALUES ({member},NULL,NULL,'Verification fixture',TRUE);
            INSERT INTO AUTH_TOKEN_FAMILY(id,member_no,expires_at_epoch) VALUES ('{family}',{member},UNIX_TIMESTAMP()+3600);
            INSERT INTO CREDIT_ACCOUNT(member_no,balance) VALUES ({member},0);
            INSERT INTO CREDIT_RECONCILIATION(member_no,baseline_balance,baseline_ledger_id) VALUES ({member},0,0);
            INSERT INTO MEMBER_VERIFICATION(member_no,terms_version,privacy_version,consented_at_epoch)
            VALUES ({member},'test-v1','test-v1',UNIX_TIMESTAMP());
            """)
        tutorial(member)

    def tutorial(member):
        call(blue, member, "/profile", {"version": 0, "displayName": "합성 검증"}, method="PUT")
        call(green, member, "/preferences", {"version": 1, "taste": "DRY", "purpose": "PAIRING",
                                              "personalization": False}, method="PUT")
        stage, _ = call(blue, member, "/experience", {"version": 2, "exampleSlug": "grilled-fish"})
        proof = stage["experience"]
        call(green, member, "/experience/confirm", {"version": 3, "experienceId": proof["id"],
                                                    "exampleVersion": proof["version"]})

    def issue(slot, member, renew=False):
        view, _ = call(slot, member, "/verification", {"version": 4, "renew": renew})
        return view["id"]

    def submit(slot, member, attempt, token, expected=200):
        return call(slot, member, f"/verification/{attempt}/submit", {"version": 4, "token": token},
                    expected=expected)[0]

    def complete(slot, member, attempt, expected=200):
        return call(slot, member, "/complete", {"version": 4, "attemptId": attempt}, expected=expected)[0]

    member, other = beta_member, 98102
    tutorial(member)
    prepare(other)
    policy, _ = call(blue, member, "/verification/policy")
    assert policy == {"enabled": True, "grantEnabled": True, "siteKey": "isolated-site-key",
                      "action": "onboarding_grant"}
    call(blue, member, "/verification?version=4", expected=204)
    first = issue(blue, member)
    conflicting = issue(green, other)
    assert issue(green, member) == first
    call(blue, other, f"/verification/{first}?version=4", expected=404)
    complete(green, member, first, expected=403)

    token = "hold:" + first
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        working = pool.submit(submit, green, member, first, token)
        try:
            assert fixture["received"].wait(3)
            duplicate = pool.submit(submit, blue, member, first, token)
            assert duplicate.result(timeout=4)["state"] == "PROCESSING"
            submit(blue, other, conflicting, token, expected=409)
        finally:
            fixture["respond"].set()
        assert working.result(timeout=6)["state"] == "VERIFIED"
    assert len(fixture["calls"]) == 1
    assert sql(f"SELECT balance FROM CREDIT_ACCOUNT WHERE member_no={member}") == "0"
    assert sql(f"SELECT LENGTH(token_hash) FROM ONBOARDING_VERIFICATION_ATTEMPT WHERE attempt_id='{first}'") == "32"

    sql("CREATE TRIGGER turnstile_rollback BEFORE INSERT ON CREDIT_LEDGER FOR EACH ROW "
        "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture rollback'")
    try:
        complete(blue, member, first, expected=500)
        assert sql(f"SELECT state FROM ONBOARDING_VERIFICATION_ATTEMPT WHERE attempt_id='{first}'") == "VERIFIED"
        assert sql(f"SELECT balance FROM CREDIT_ACCOUNT WHERE member_no={member}") == "0"
    finally:
        sql("DROP TRIGGER turnstile_rollback")
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        replies = [pool.submit(complete, slot, member, first) for slot in (green, blue)]
        assert all(result.result(timeout=10)["balance"] == 10 for result in replies)
    assert sql(f"SELECT state FROM ONBOARDING_VERIFICATION_ATTEMPT WHERE attempt_id='{first}'") == "CONSUMED"
    assert sql(f"SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no={member} AND reference_id='INITIAL'") == "1"
    assert sql(f"SELECT remaining,expires_at_epoch-issued_at_epoch FROM CREDIT_GRANT WHERE member_no={member}") == "10\t1209600"
    assert complete(green, member, first)["freeDailyLimit"] == 3

    retry_token = "retry:" + conflicting
    submit(blue, other, conflicting, retry_token, expected=503)
    assert submit(green, other, conflicting, retry_token)["state"] == "VERIFIED"
    retries = [key for value, key in fixture["calls"] if value == retry_token]
    assert len(retries) == 2 and retries[0] == retries[1] and retries[0] != fixture["calls"][0][1]
    sql(f"UPDATE ONBOARDING_VERIFICATION_ATTEMPT SET verified_until_epoch=verified_epoch+1 WHERE attempt_id='{conflicting}'")
    time.sleep(1.1)
    complete(blue, other, conflicting, expected=403)
    sql(f"""UPDATE ONBOARDING_RATE_LIMIT SET hits=5, window_epoch=UNIX_TIMESTAMP()+30
            WHERE member_no={other} AND operation='ISSUE'""")
    _, headers = call(green, other, "/verification", {"version": 4}, expected=429)
    assert int(headers["Retry-After"]) >= 1
    assert sql(f"SELECT balance FROM CREDIT_ACCOUNT WHERE member_no={other}") == "0"
    print("PASS: cross-JVM Turnstile ownership, replay, HTTP retry key, lock-free provider, rollback, expiry, shared limits and credit")


def account_security_checks(blue, green, mysql, issuer, codes, naver_codes):
    prefix = "/api/auth/account-security"
    jar = http.cookiejar.CookieJar()
    browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar), Redirects())
    auth = {}
    credentials = {"email": "link-fixture@example.test", "password": "FixturePassword123!"}

    def sql(statement):
        return run(*mysql, input=statement, capture_output=True).strip()

    def call(slot, path, value=None, expected=200, method=None, owner=browser):
        headers = dict(auth)
        data = None
        if value is not None or method == "DELETE":
            status, _, body = request(owner, slot, "/api/auth/csrf")
            assert status == 200
            csrf = json.loads(body)
            headers.update({csrf["headerName"]: csrf["token"], "Content-Type": "application/json"})
            data = json.dumps(value).encode() if value is not None else None
        result, received, body = request(owner, slot, path, data=data, headers=headers, method=method)
        assert result == expected, (path, expected, result)
        return json.loads(body) if result == 200 and body else received

    def refresh(slot):
        tokens = call(slot, "/api/auth/refresh", {})
        auth["Authorization"] = "Bearer " + tokens["accessToken"]

    def make(slot, operation, provider):
        return call(slot, prefix + "/intents", {"operation": operation, "provider": provider})["id"]

    def proof(slot, intent, password=credentials["password"], expected=200):
        return call(slot, prefix + f"/intents/{intent}/password", {"password": password}, expected=expected)

    def confirm(slot, intent, expected=200):
        return call(slot, prefix + f"/intents/{intent}/confirm", {"consent": True}, expected=expected)

    def start(intent, provider, reauth=False):
        dispatch = call(blue, prefix + f"/intents/{intent}/oauth", {"reauth": reauth, "provider": provider})["path"]
        nav = call(green, dispatch, expected=302)
        assert nav["Location"].startswith(issuer + ("/authorize?" if provider == "GOOGLE" else "/naver/authorize?"))
        return {key: values[0] for key, values in urllib.parse.parse_qs(
            urllib.parse.urlsplit(nav["Location"]).query).items()}

    def google(query, subject, *, fresh=None):
        claims = {"sub": subject}
        if fresh is not None:
            claims["auth_time"] = int(time.time()) if fresh else int(time.time()) - 600
        code = str(uuid.uuid4())
        parsed = urllib.parse.urlsplit(query["redirect_uri"])
        fixture = {"nonce": query["nonce"], "claims": claims}
        if "code_challenge" in query:
            fixture.update(challenge=query["code_challenge"], redirect=query["redirect_uri"])
        codes[code] = fixture
        return parsed.path + "?" + urllib.parse.urlencode({"state": query["state"], "code": code})

    def account_stage(slot, intent):
        return next(i["stage"] for i in call(slot, prefix)["intents"] if i["id"] == intent)

    sql("""
        INSERT INTO MEMBER(email,password,name)
        SELECT 'link-fixture@example.test',password,'Account link fixture'
        FROM MEMBER WHERE email='member@example.test';
        SET @member=(SELECT no FROM MEMBER WHERE email='link-fixture@example.test');
        INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES (@member,'ROLE_USER');
        INSERT INTO CREDIT_ACCOUNT(member_no,balance) VALUES (@member,0);
        INSERT INTO CREDIT_RECONCILIATION(member_no,baseline_balance,baseline_ledger_id) VALUES (@member,0,0);
        """)
    login = call(blue, "/api/auth/login", credentials)
    auth["Authorization"] = "Bearer " + login["accessToken"]
    member = call(green, "/api/user/me")["memberNo"]
    snapshot = f"""SELECT balance,
                     (SELECT COUNT(*) FROM CREDIT_GRANT WHERE member_no={member}),
                     (SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no={member}),
                     (SELECT COUNT(*) FROM CREDIT_DAILY_USAGE WHERE member_no={member}),
                     (SELECT COUNT(*) FROM CREDIT_RECONCILIATION WHERE member_no={member})
                 FROM CREDIT_ACCOUNT WHERE member_no={member}"""
    original = sql(snapshot)
    assert call(blue, prefix)["password"]
    call(blue, prefix, expected=401, owner=urllib.request.build_opener(Redirects()))

    link = make(blue, "LINK", "GOOGLE")
    proof(blue, link, "wrong-password", expected=403)
    assert proof(green, link)["stage"] == "PROVED"
    refresh(blue)
    query = start(link, "GOOGLE")
    assert query["code_challenge_method"] == "S256"
    assert account_stage(blue, link) == "LINK_OAUTH"
    confirm(green, link, expected=409)
    callback = google(query, "linked-account-fixture")
    assert call(blue, callback, expected=302, owner=urllib.request.build_opener(Redirects()))["Location"].endswith(
        "?security=oauth-error#login-security")
    call(green, callback.replace("/callback/google", "/callback/naver"), expected=302)
    refresh(green)
    assert call(blue, callback, expected=302)["Location"].endswith("/account#login-security")
    assert account_stage(green, link) == "CONFIRM"
    assert sql("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider_user_id='linked-account-fixture'") == "0"
    assert confirm(green, link)["stage"] == "DONE"
    assert confirm(blue, link)["stage"] == "DONE"
    call(blue, callback, expected=302)
    assert sql("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider_user_id='linked-account-fixture'") == "1"

    naver = make(green, "LINK", "NAVER")
    call(blue, prefix + f"/intents/{naver}/oauth", {"reauth": True, "provider": "NAVER"}, expected=403)
    query = start(naver, "GOOGLE", reauth=True)
    assert query["max_age"] == "0"
    call(blue, google(query, "linked-account-fixture", fresh=False), expected=302)
    assert account_stage(green, naver) == "REAUTH_REQUIRED"
    query = start(naver, "GOOGLE", reauth=True)
    call(green, google(query, "different-linked-account", fresh=True), expected=302)
    assert account_stage(blue, naver) == "REAUTH_REQUIRED"
    query = start(naver, "GOOGLE", reauth=True)
    call(green, google(query, "linked-account-fixture", fresh=True), expected=302)
    assert account_stage(blue, naver) == "PROVED"
    nav = start(naver, "NAVER")
    code = str(uuid.uuid4())
    naver_codes[code] = (nav["state"], {"id": "account-link-naver", "email": credentials["email"]})
    callback = prefix + "/oauth/callback/naver?" + urllib.parse.urlencode({"state": nav["state"], "code": code})
    assert call(blue, callback, expected=302)["Location"].endswith("/account#login-security")
    assert confirm(green, naver)["stage"] == "DONE"
    assert sql(f"SELECT email FROM MEMBER WHERE no={member}") == credentials["email"]

    # The old social login callback may arrive before unlink. Its pending token exchange must still fail after unlink.
    ordinary_browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()), Redirects())
    status, location, _ = request(ordinary_browser, blue, "/oauth2/authorization/google")
    assert status == 302
    ordinary = {key: values[0] for key, values in urllib.parse.parse_qs(
        urllib.parse.urlsplit(location["Location"]).query).items()}
    status, location, _ = request(ordinary_browser, green, google(ordinary, "linked-account-fixture"))
    assert status == 302 and location["Location"].endswith("/oauth/callback")
    live_google = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()), Redirects())
    status, location, _ = request(live_google, green, "/oauth2/authorization/google")
    assert status == 302
    query = {key: values[0] for key, values in urllib.parse.parse_qs(
        urllib.parse.urlsplit(location["Location"]).query).items()}
    assert request(live_google, blue, google(query, "linked-account-fixture"))[0] == 302
    google_tokens = call(green, "/api/auth/social/token", {}, owner=live_google)
    google_headers = {"Authorization": "Bearer " + google_tokens["accessToken"]}
    assert request(live_google, blue, "/api/user/me", headers=google_headers)[0] == 200
    current = call(blue, "/api/auth/sessions")
    google_session = next(family["id"] for family in current["others"] if family["loginMethod"] == "GOOGLE")
    legacy = str(uuid.uuid4())
    sql(f"INSERT INTO AUTH_TOKEN_FAMILY(id,member_no,expires_at_epoch) VALUES ('{legacy}',{member},UNIX_TIMESTAMP()+3600);")
    unlink = make(blue, "UNLINK", "GOOGLE")
    proof(green, unlink)
    sql("CREATE TRIGGER test_unlink_rollback BEFORE DELETE ON SOCIAL_ACCOUNT FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture rollback';")
    try:
        confirm(blue, unlink, expected=500)
        assert account_stage(green, unlink) == "PROVED"
        assert request(live_google, green, "/api/user/me", headers=google_headers)[0] == 200
        assert sql(f"SELECT COUNT(*) FROM ACCOUNT_SECURITY_AUDIT WHERE session_id='{google_session}'") == "0"
        assert sql("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider_user_id='linked-account-fixture'") == "1"
    finally:
        sql("DROP TRIGGER test_unlink_rollback;")
    assert confirm(blue, unlink)["stage"] == "DONE"
    assert confirm(green, unlink)["stage"] == "DONE"
    assert request(live_google, green, "/api/user/me", headers=google_headers)[0] == 401
    assert sql(f"SELECT COUNT(*) FROM AUTH_TOKEN_FAMILY WHERE id IN ('{google_session}','{legacy}') AND revoked=TRUE") == "2"
    assert call(green, "/api/auth/sessions")["current"]["id"] == current["current"]["id"]
    call(green, "/api/auth/social/token", {}, expected=401, owner=ordinary_browser)
    assert sql("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider_user_id='linked-account-fixture'") == "0"
    assert sql(snapshot) == original
    print("PASS: account proof, Google/NAVER link, atomic Google unlink, related session revocation and preserved credits")


def check_readiness(blue, green, mysql):
    browser = urllib.request.build_opener()
    for slot in (blue, green):
        status, _, data = request(browser, slot, "/api/health/ready")
        assert status == 200
        assert json.loads(data)["creditContract"] == "auth-next-05:v22:Asia/Seoul:10:1209600:3:10"
    change = "ALTER TABLE SAKEZUKI_OAUTH_REQUEST ALTER INDEX SAKEZUKI_OAUTH_EXPIRY"
    run(*mysql, input=change + " INVISIBLE;")
    try:
        for slot in (blue, green):
            status, _, body = request(browser, slot, "/api/health/ready")
            assert (status, json.loads(body)) == (503, {"status": "DOWN"})
    finally:
        run(*mysql, input=change + " VISIBLE;")
    for slot in (blue, green):
        assert request(browser, slot, "/api/health/ready")[0] == 200
    print("PASS: both slots are unready with index drift and recover after it is repaired")


def main():
    jar, = (ROOT / "backend/build/libs").glob("backend-*.jar")
    fixture_classpath = (ROOT / "backend/build/auth-e2e-classpath.txt").read_text().strip()
    with tempfile.TemporaryDirectory(prefix="sakezuki-bg-auth-", dir=ROOT.parent) as path, contextlib.ExitStack() as cleanup:
        temp = Path(path)
        password = secrets.token_hex(20)
        name = temp.name.replace("_", "-")
        mysql_env = {**os.environ, "MYSQL_ROOT_PASSWORD": password, "MYSQL_PASSWORD": password,
                     "MYSQL_DATABASE": "sakezuki_bg_it", "MYSQL_USER": "bg_test"}
        cleanup.callback(subprocess.run, ("docker", "rm", "-f", name), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        run("docker", "run", "-d", "--name", name, "-p", f"127.0.0.1:{free_port()}:3306",
            "--tmpfs", "/var/lib/mysql", "-e", "MYSQL_ROOT_PASSWORD", "-e", "MYSQL_PASSWORD",
            "-e", "MYSQL_DATABASE", "-e", "MYSQL_USER", "mysql:8.4", env=mysql_env, capture_output=True)
        mysql = ["docker", "exec", "-i", name, "sh", "-c",
                 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --batch --raw --skip-column-names --skip-force -h127.0.0.1 -uroot "$1"',
                 'mysql', 'sakezuki_bg_it']
        for _ in range(80):
            if subprocess.run(mysql, input="SELECT 1;", text=True, capture_output=True).returncode == 0:
                break
            time.sleep(1)
        else:
            raise RuntimeError("Isolated MySQL did not start")
        schema_name = "sakezuki_shared_schema_it"
        run(*mysql, input="CREATE DATABASE sakezuki_shared_schema_it; "
            "GRANT SELECT ON sakezuki_shared_schema_it.* TO 'bg_test'@'%';")
        schema_mysql = [*mysql[:-1], schema_name]
        limited = [*mysql[:6],
                   'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql --batch --raw --skip-column-names --skip-force '
                   '-h127.0.0.1 -ubg_test "$1"', 'mysql', schema_name]
        schema_checks(schema_mysql, limited)
        db_port = int(run("docker", "port", name, "3306", capture_output=True).strip().rsplit(":", 1)[1])
        provider, issuer, codes, exchanges, naver_codes, naver_requests, verification = oidc(temp)
        cleanup.callback(provider.server_close)
        cleanup.callback(provider.shutdown)
        slots = free_port(), free_port()
        env = {key: os.environ[key] for key in ("PATH", "JAVA_HOME") if key in os.environ}
        env.update(MYSQL_HOST="127.0.0.1", MYSQL_PORT=str(db_port), MYSQL_DATABASE="sakezuki_bg_it", MYSQL_USER="bg_test",
                   MYSQL_PASSWORD=password, JWT_SECRET=base64.b64encode(secrets.token_bytes(32)).decode(),
                   GEMINI_API_KEY="isolated-no-external-calls", GOOGLE_CLIENT_ID="isolated-client",
                   GOOGLE_CLIENT_SECRET="isolated-secret", GOOGLE_REDIRECT_URI="http://localhost/login/oauth2/code/google",
                   SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_GOOGLE_ISSUER_URI=issuer, DEMO_LOGIN_ENABLED="true",
                   AUTH_FRONTEND_URL="http://localhost", AUTH_SECURE_COOKIES="false", AUTH_SIGNUP_MODE="LEGACY",
                   IDENTITY_TERMS_VERSION="test-v1", IDENTITY_PRIVACY_VERSION="test-v1",
                   IDENTITY_TERMS_URL="/terms", IDENTITY_PRIVACY_URL="/privacy")
        try:
            pre_v21 = start_backend(jar, slots[0], {**env, "SPRING_FLYWAY_TARGET": "20"},
                                    temp / "bootstrap-v20.log", shared=False)
            cleanup.callback(stop, pre_v21)
            until_ready(slots[0], pre_v21, expected=503)
            stop(pre_v21)
            run(*mysql, input="""
                INSERT INTO MEMBER(no,email,password,name,onboarding_signup)
                VALUES (98001,'migration@example.test','synthetic-password-record','V20 persisted',TRUE);
                INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id)
                VALUES (98001,'GOOGLE','MigrationAbC'),(98001,'NAVER','MigrationXyZ');
                INSERT INTO CREDIT_ACCOUNT(member_no,balance) VALUES (98001,10);
                INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch)
                VALUES (98001,'INITIAL','GRANT',10,10,1);
                INSERT INTO RECOMMEND_REQUEST(id,member_no,idempotency_key,payload_hash,kind,status,created_at_epoch)
                VALUES ('00000000-0000-0000-0000-000000000001',98001,
                        '00000000-0000-0000-0000-000000000002',REPEAT('0',64),'FOOD','COMPLETED',1);
                """)
            snapshot = """
                SELECT m.no,m.email,m.password,m.onboarding_signup,c.balance,
                    (SELECT GROUP_CONCAT(CONCAT(provider, ':', provider_user_id) ORDER BY provider)
                        FROM SOCIAL_ACCOUNT WHERE member_no=m.no),
                    (SELECT SUM(delta) FROM CREDIT_LEDGER WHERE member_no=m.no),
                    (SELECT COUNT(*) FROM RECOMMEND_REQUEST WHERE member_no=m.no)
                FROM MEMBER m JOIN CREDIT_ACCOUNT c ON c.member_no=m.no WHERE m.no=98001;
                """
            before = run(*mysql, input=snapshot, capture_output=True)
            pre_v22 = start_backend(jar, slots[0], {**env, "SPRING_FLYWAY_TARGET": "21"},
                                    temp / "bootstrap-v21.log", shared=False)
            cleanup.callback(stop, pre_v22)
            until_ready(slots[0], pre_v22, expected=503)
            stop(pre_v22)
            pre_v23 = start_backend(jar, slots[0], {**env, "SPRING_FLYWAY_TARGET": "22"},
                                    temp / "bootstrap-v22.log", shared=False)
            cleanup.callback(stop, pre_v23)
            until_ready(slots[0], pre_v23, expected=503)
            stop(pre_v23)
            assert run(*mysql, input=snapshot, capture_output=True) == before
            pre_v24 = start_backend(jar, slots[0], {**env, "SPRING_FLYWAY_TARGET": "23"},
                                    temp / "bootstrap-v23.log", shared=False)
            cleanup.callback(stop, pre_v24)
            until_ready(slots[0], pre_v24, expected=503)
            stop(pre_v24)
            assert run(*mysql, input=snapshot, capture_output=True) == before
            before_sessions = start_backend(jar, slots[0], {**env, "SPRING_FLYWAY_TARGET": "24"},
                                            temp / "bootstrap-v24.log", shared=False)
            cleanup.callback(stop, before_sessions)
            until_ready(slots[0], before_sessions, expected=503)
            stop(before_sessions)
            run(*mysql, input="""
                INSERT INTO AUTH_TOKEN_FAMILY(id,member_no,expires_at_epoch)
                VALUES ('00000000-0000-0000-0000-000000000025',98001,UNIX_TIMESTAMP()+3600);
                INSERT INTO AUTH_REFRESH_TOKEN(token_hash,family_id)
                VALUES (REPEAT('a',64),'00000000-0000-0000-0000-000000000025');
                """)
            before_lifecycle = start_backend(jar, slots[0], {**env, "SPRING_FLYWAY_TARGET": "26"},
                                             temp / "bootstrap-v26.log", shared=False)
            cleanup.callback(stop, before_lifecycle)
            until_ready(slots[0], before_lifecycle, expected=503)
            stop(before_lifecycle)
            before_image_review = start_backend(jar, slots[0], {**env, "SPRING_FLYWAY_TARGET": "27"},
                                                temp / "bootstrap-v27.log", shared=False)
            cleanup.callback(stop, before_image_review)
            until_ready(slots[0], before_image_review, expected=503)
            stop(before_image_review)
            assert run(*mysql, input=snapshot, capture_output=True) == before
            before_candidate_cache = start_backend(jar, slots[0], {**env, "SPRING_FLYWAY_TARGET": "28"},
                                                   temp / "bootstrap-v28.log", shared=False)
            cleanup.callback(stop, before_candidate_cache)
            until_ready(slots[0], before_candidate_cache, expected=503)
            stop(before_candidate_cache)
            assert run(*mysql, input=snapshot, capture_output=True) == before
            before_sake_history = start_backend(jar, slots[0], {**env, "SPRING_FLYWAY_TARGET": "29"},
                                                temp / "bootstrap-v29.log", shared=False)
            cleanup.callback(stop, before_sake_history)
            until_ready(slots[0], before_sake_history, expected=503)
            stop(before_sake_history)
            assert run(*mysql, input=snapshot, capture_output=True) == before
            before_image_jobs = start_backend(jar, slots[0], {**env, "SPRING_FLYWAY_TARGET": "30"},
                                              temp / "bootstrap-v30.log", shared=False)
            cleanup.callback(stop, before_image_jobs)
            until_ready(slots[0], before_image_jobs, expected=503)
            stop(before_image_jobs)
            assert run(*mysql, input=snapshot, capture_output=True) == before
            before_management = start_backend(jar, slots[0], {**env, "SPRING_FLYWAY_TARGET": "31"},
                                               temp / "bootstrap-v31.log", shared=False)
            cleanup.callback(stop, before_management)
            until_ready(slots[0], before_management, expected=503)
            stop(before_management)
            assert run(*mysql, input=snapshot, capture_output=True) == before
            bootstrap = start_backend(jar, slots[0], env, temp / "bootstrap.log", shared=False)
            cleanup.callback(stop, bootstrap)
            until_ready(slots[0], bootstrap)
            stop(bootstrap)
            assert run(*mysql, input=snapshot, capture_output=True) == before
            assert run(*mysql, input="SELECT success FROM flyway_schema_history WHERE version='24';",
                       capture_output=True).strip() == "1"
            assert run(*mysql, input="""
                SELECT COUNT(*) FROM AUTH_TOKEN_FAMILY f JOIN AUTH_REFRESH_TOKEN t ON t.family_id=f.id
                WHERE f.id='00000000-0000-0000-0000-000000000025' AND f.login_method='LEGACY_UNKNOWN'
                    AND f.created_at_epoch IS NULL AND NOT f.revoked AND NOT t.used AND t.token_hash=REPEAT('a',64);
                """, capture_output=True).strip() == "1"
            assert run(*mysql, input="SELECT CONCAT(source,':',remaining,':',daily_limited) FROM CREDIT_GRANT WHERE member_no=98001;",
                       capture_output=True).strip() == "LEGACY:10:0"
            assert run(*mysql, input="SELECT COUNT(*) FROM RECOMMEND_CANDIDATE_EVALUATION;",
                       capture_output=True).strip() == "0"
            assert run(*mysql, input="SELECT COUNT(*) FROM RECOMMEND_OBSERVATION;", capture_output=True).strip() == "0"
            print("PASS: V20 through V31 readiness rejected; V33 preserves credentials, links, legacy credit, sessions and history")
            check_or_apply(mysql)
            check_or_apply(mysql)
            processes = []
            naver_env = {**env, "NAVER_LOGIN_ENABLED": "true", "NAVER_CLIENT_ID": "naver-fixture",
                         "NAVER_CLIENT_SECRET": "naver-fixture-secret",
                         "NAVER_REDIRECT_URI": "http://localhost/login/oauth2/code/naver",
                         "SAKEZUKI_FIXTURE_NAVER_ORIGIN": issuer}
            for slot in slots:
                process = start_backend(jar, slot, naver_env, temp / f"backend-{slot}.log", shared=True,
                                        fixture_classpath=fixture_classpath)
                cleanup.callback(stop, process)
                until_ready(slot, process)
                processes.append(process)
            check_readiness(*slots, mysql)
            authorization = auth_checks(*slots, codes, exchanges, issuer)
            credit_checks(*slots, mysql, authorization)
            stop(processes[1])
            closed_env = {**env, "AUTH_SIGNUP_MODE": "SOCIAL_PREVIEW"}
            closed = start_backend(jar, slots[1], closed_env, temp / "backend-closed.log", shared=True)
            cleanup.callback(stop, closed)
            until_ready(slots[1], closed)
            policy_checks(*slots, codes, mysql)
            off_contract = json.loads(request(urllib.request.build_opener(), slots[1], "/api/health/ready")[2])
            assert off_contract["oauthProviderContract"] == "auth-next-03:off"
            assert off_contract["memberIdentityContract"] == "auth-next-03a:v20"
            assert not json.loads(request(urllib.request.build_opener(), slots[1], "/api/auth/signup-policy")[2])["naverLoginEnabled"]
            stop(closed)
            closed_turnstile = {**naver_env, "AUTH_SIGNUP_MODE": "CLOSED", "TURNSTILE_ENABLED": "true",
                               "TURNSTILE_VERIFICATION_ENABLED": "true", "TURNSTILE_GRANT_ENABLED": "true",
                               "TURNSTILE_SITE_KEY": "isolated-site-key", "TURNSTILE_SECRET": "isolated-siteverify-secret",
                               "TURNSTILE_HOSTNAMES": "app.example.test", "TURNSTILE_RESPONSE_TIMEOUT": "8s",
                               "ACCOUNT_SECURITY_ENABLED": "true", "ACCOUNT_SECURITY_UNLINK_ENABLED": "true",
                               "ACCOUNT_SECURITY_GOOGLE_REAUTHENTICATION_ENABLED": "true"}
            closed_naver = start_backend(jar, slots[1], closed_turnstile,
                                         temp / "backend-closed-naver.log", shared=True, fixture_classpath=fixture_classpath)
            cleanup.callback(stop, closed_naver)
            until_ready(slots[1], closed_naver)
            # 두 슬롯 모두 NAVER 가입을 거부한다. Blue의 실제 Google 가입부터 지급까지 검증한다.
            stop(processes[0])
            beta_env = {**closed_turnstile, "AUTH_SIGNUP_MODE": "GOOGLE_BETA", "DEMO_LOGIN_ENABLED": "false"}
            beta = start_backend(jar, slots[0], beta_env, temp / "backend-beta.log",
                                 shared=True, fixture_classpath=fixture_classpath)
            cleanup.callback(stop, beta)
            until_ready(slots[0], beta)
            naver_checks(*slots, issuer, naver_codes, naver_requests, mysql)
            verification_checks(*slots, mysql, env["JWT_SECRET"], verification, codes)
            account_security_checks(*slots, mysql, issuer, codes, naver_codes)
        except Exception:
            for log in temp.glob("*.log"):
                print(log.name, "\n".join(log.read_text().splitlines()[-30:]), flush=True)
            raise


if __name__ == "__main__":
    main()
