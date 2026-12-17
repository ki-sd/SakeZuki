# AUTH-NEXT-13 Google 공개 베타

PR #72 병합 main `e504d3069e40f5d61f8c9fee51e3fe5be6776d36` 기준이다. 사용자가 확인한 Blue 107, V29, CLOSED에서 시작한다. 이 문서의 운영 명령은 병합과 별도 운영 승인 후 사용한다.

## 가입과 지급 경계

- [01 정책](AUTH-NEXT-01_POLICY.md)과 [02 가입 게이트](AUTH-NEXT-02_SIGNUP_GATE.md)는 검증이 끝날 때까지 신규 cohort를 격리했다. 운영 생성자는 isolatedPreview=false다. SOCIAL_PREVIEW는 NAVER도 허용하므로 별도 GOOGLE_BETA를 추가한다. LEGACY는 이메일·Google 즉시 지급, CLOSED·미지원 값은 신규 차단을 유지한다.
- OAuth2LoginSuccessHandler는 검증한 Google OIDC subject로 기존 연결을 먼저 찾는다. 03A의 이메일 선택 계약을 유지해 검증된 이메일만 사용한다. 이메일 충돌 시 409로 거부하며 자동 연결하지 않는다. 기존 이메일 로그인, 07 계정 연결, 08 세션 회전·폐기는 유지한다. SignupPolicy.requireEmail/requireSocial은 직접 API 요청에도 적용한다. 약관 URL·버전 누락 시 가입을 닫고 AuthServiceImpl.registration에서 현재 버전과 동의를 확인한다.
- finishSignup은 0 잔액과 대사 기준을 만든다. 04 OnboardingService가 표시 이름 → 취향·목적과 개인화 선택 → 두 방향 중 하나의 고정 예시 조회 및 확인 → 검증 대기 순으로 회원별 진행을 저장한다. 재로그인 시 서버 상태로 이어간다. 체험 UUID·회원·내용 버전·30분과 진행 버전을 확인한다. 별도 강의 단계와 Gemini 호출은 없다. 미완료 계정은 실제 추천·제보·기존 최초 지급을 사용할 수 없다.
- 06 VerificationStep과 OnboardingVerification이 Cloudflare 응답의 성공, hostname, action, cData, 시각과 토큰 재사용을 검사한다. 검증 실패·타임아웃은 지급을 허용하지 않는다. Nginx의 기존 IP 제한 및 회원별 DB 요청 제한을 유지한다. 05 CreditTransactions.completeOnboarding은 회원·잔액 잠금 아래 약관, 진행과 예시를 재검사하고 검증 소비·INITIAL 원장·ONBOARDING_FREE 지급분·완료를 함께 커밋한다. 동일 성공 재시도는 기존 결과를 반환한다. 기본 10개, 지급 후 14일, 한국 날짜 기준 하루 3회다. PASS 완료 상태를 만들지 않으며 기존 본인확인 지급 경로는 cohort에 지급할 수 없다.
- 09의 개인화 동의와 엔진 활성화는 별개다. [10 탈퇴·재가입](AUTH-NEXT-10_WITHDRAWAL_CLEANUP.md)의 회원별 최초 지급 방지는 유지한다. 회원 삭제 이후 동일 Google 계정 제한은 기존 MEMBER_INITIAL_BENEFIT_ENABLED와 키·보존 설정이 활성인 경우에만 적용된다. 제한된 회원도 온보딩을 완료하며 잔액 화면에서 결과를 확인한다. 서로 다른 Google 계정의 동일인 여부를 판정하지 않는다.
- [11 출시 점검](AUTH-NEXT-11_RELEASE_READINESS.md)의 실제 OAuth·Turnstile, 회원 탈퇴 접수 방식과 복구·보존, 성인 이용 범위, 운영자 연락처·시행일, 공급자 처리와 국외 이전 검토는 운영자가 확인한다. 공개 베타 문구는 법률 검토 전 초안이다. Google 로그인은 본인·성인확인을 증명하지 않는다.

## 설정 준비

Google Cloud Console의 기존 프로젝트에서 Google Auth Platform → Audience의 External과 게시 상태를 확인한다. Testing이면 테스트 사용자와 기본 OIDC 범위의 예외 적용 여부를 확인한다. 불특정 외부 사용자 대상은 In production 상태와 실제 외부 계정 접근을 점검한다. Branding에서 홈페이지 https://sakezuki.duckdns.org/ 와 /terms, /privacy 공개 접근, 지원 연락처, 승인 도메인과 소유권 검증 가능 여부를 확인한다. DuckDNS 도메인 승인과 브랜딩 심사 완료를 가정하지 않는다. Data Access의 범위는 openid, profile, email이다. Clients에서 기존 Web application에 다음 URI를 정확히 대조한다.

- https://sakezuki.duckdns.org/login/oauth2/code/google
- https://sakezuki.duckdns.org/api/auth/account-security/oauth/callback/google (연결·재인증 사용 시, 재인증은 auth_time 설정도 확인)

기존 보호된 backend.env의 GOOGLE_CLIENT_ID와 GOOGLE_CLIENT_SECRET을 재사용한다. Cloudflare Turnstile 위젯의 허용 호스트를 확인하고 TURNSTILE_SITE_KEY와 TURNSTILE_SECRET을 같은 파일에 설정한다. 브라우저는 서버 정책 응답의 site key만 받는다. 실제 등록 여부는 미확인이다. 아래 버전은 승인된 문구에 대응하는 실제 값으로 바꾸고 중복 키 없이 리터럴로 편집한다.

```dotenv
AUTH_SIGNUP_MODE=GOOGLE_BETA
DEMO_LOGIN_ENABLED=false
AUTH_FRONTEND_URL=https://sakezuki.duckdns.org
AUTH_SECURE_COOKIES=true
GOOGLE_REDIRECT_URI=https://sakezuki.duckdns.org/login/oauth2/code/google
IDENTITY_TERMS_VERSION=<확정한 버전>
IDENTITY_PRIVACY_VERSION=<확정한 버전>
IDENTITY_TERMS_URL=/terms
IDENTITY_PRIVACY_URL=/privacy
TURNSTILE_ENABLED=true
TURNSTILE_VERIFICATION_ENABLED=true
TURNSTILE_GRANT_ENABLED=true
TURNSTILE_HOSTNAMES=sakezuki.duckdns.org
TURNSTILE_ACTION=onboarding_grant
CREDITS_ONBOARDING_GRANT=10
CREDITS_ONBOARDING_VALIDITY=14d
CREDITS_ONBOARDING_DAILY_LIMIT=3
```

베타에서는 데모가 켜져 있거나 검증·지급이 꺼진 조합을 기동 시 거부한다. 최초 지급량·유효기간·일일 제한은 위 기본값을 기준으로 안내한다. 변경할 때는 안내와 약관 버전도 함께 검토한다. 기존 회원의 잔액과 설정, 추천·이미지·탈퇴 기능 플래그는 유지한다.

## A1-2 첫 전환과 복구

1. 동일 V29에서 기존 Jenkins main Job으로 CLOSED 상태의 새 빌드를 먼저 배포한다. main 발행 성공과 활성 SHA를 대조한다. [기존 호스트 설치 절차](../operations/OPS-NEXT-01_SCHEMA_CUTOVER.md)에 따라 이번 병합 SHA의 deploy/blue-green/release.py를 /opt/sakezuki-release/release.py에 root 소유 0755로 갱신한다. 일반 배포와 롤백은 두 슬롯의 가입·약관·OAuth·온보딩·지급 등 전체 계약 일치를 계속 요구한다.
2. 배포 Job을 잠시 중지하고 진행 중인 배포가 없는 승인 창에서 아래 명령을 운영 관리자 셸에서 실행한다. 이전 슬롯은 정지 상태로 유지하고 다음 배포 때 같은 backend.env로 재생성한다. 활성 릴리스의 이미지 digest와 generation은 유지한다.

```bash
set -eu
sudo /opt/sakezuki-release/release.py status
root=/var/lib/sakezuki-release
envfile="$(sudo python3 -c 'import json; print(json.load(open("/var/lib/sakezuki-release/config.json"))["backend_env"])')"
saved="$(sudo mktemp "$root/backend.before-beta.XXXXXXXX")"
sudo install -m 0600 -o root -g root "$envfile" "$saved"
echo "$saved"
sudoedit "$envfile"
```

3. 기존 실행기의 잠금·유지보수·Compose·직접 점검을 사용한다. 첫 실행은 GOOGLE_BETA, 복구 시에는 원래 정책을 인자로 지정한다. 활성 컨테이너는 설정 파일 편집만으로 변경되지 않는다.

```bash
apply_signup_policy() {
sudo /usr/bin/python3 -I -B - "$1" <<'PY'
import fcntl, json, sys
from pathlib import Path
sys.path.insert(0, "/opt/sakezuki-release")
from release import Deployment, require
root = Path("/var/lib/sakezuki-release")
expected = sys.argv[1]
require(expected in ("GOOGLE_BETA", "CLOSED"), "Unexpected mode")
with (root / "lock").open("a") as lock:
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    d = Deployment(root)
    require(not any(d.state.get(k) for k in ("pending", "retiring", "schema_change")), "Unfinished transition")
    active = d.state["active"]
    require(d.routes.read_bytes() == d.rendered(active), "Route mismatch")
    if (d.proxy / "maintenance.flag").exists():
        require(expected == "CLOSED", "Check existing maintenance before opening signup")
    else:
        d.active_matches(active)
    workers = d.workers()
    require(workers, "Missing Nginx workers")
    d.maintenance(True)
    d.reload()
    d.drain(workers)
    d.stage(active, pull=False)
    require(d.slot_policy(active)[0].startswith(f"auth-next-02:{expected}:false:"), "Policy mismatch")
    policy = json.loads(d.slot_probe(active, "backend", 8080, "/api/auth/signup-policy"))
    require(policy["socialEnabled"] == (expected == "GOOGLE_BETA") and not policy["emailEnabled"]
            and not policy["naverSignupEnabled"] and not policy["demoEnabled"], "Unexpected signup routes")
    workers = d.workers()
    d.reload()
    d.drain(workers)
    try:
        d.maintenance(False)
        d.run("status")
    except BaseException:
        d.maintenance(True)
        raise
PY
}
apply_signup_policy GOOGLE_BETA
curl -fsS https://sakezuki.duckdns.org/api/auth/signup-policy
curl -fsS https://sakezuki.duckdns.org/api/health/ready
```

4. 실패 시 503 유지 여부와 상태를 먼저 확인한다. 다른 전환의 journal이 있으면 해당 장애 절차를 따른다. 이 설정 변경에서 실패했다면 위에서 기록한 보호본을 사용해 같은 셸에서 복구한다.

```bash
sudo install -m 0600 -o root -g root "$saved" "$envfile"
apply_signup_policy CLOSED
```

5. 성공 시 기존 이메일·Google 로그인, 이메일 가입 차단, 허용된 Google 테스트 계정의 약관·0잔액·재개·예시·Turnstile·최초 지급 1회와 재로그인, 로그아웃을 확인한다. 새 추천 생성은 제외한다. 확인 후 Jenkins를 재개하고 보호본은 기존 비밀 파일 관리 기준으로 정리한다. 이후 일반 전환에서는 후보가 동일 정책을 보고해야 한다.
6. 향후 스키마 변경 시 신규 가입을 닫는다. 진행 중 온보딩을 고려해 유지보수 창을 잡고 위 절차로 CLOSED 및 기존 [마이그레이션 실행기](../../deploy/blue-green/migration_driver.py)의 비활성 조건(Turnstile 세 설정 포함)을 복원한다. 승인형 전환·validate·후보 검증 후 그 시점의 승인된 설정으로 베타 전환을 다시 수행한다. 과거 비밀 파일을 향후 릴리스에 그대로 덮어쓰지 않는다.

## 검증 인수인계

SignupPolicyTests, AuthSecurityTests, OnboardingSignupMySqlTests, CreditMySqlIntegrationTests와 test_release.py를 확인한다. test_auth_slots.py는 모의 Google로 생성한 베타 회원의 0잔액부터 다른 JVM에서의 체험 확인, 모의 Turnstile 검증, 원장 실패 복구와 동시 완료까지 검사한다. Chromium은 auth.spec.ts와 onboarding.spec.ts에서 확인한다. 실제 운영 위젯과 OAuth 등록, 실제 운영 정책 전환은 별도 승인 후 검증한다.
