# AUTH-NEXT-15 공개 베타 운영 준비와 전환 절차

PR #74 병합 main `a322a24490d0514ff0cd8235a01c5e0ff818a5ad`, [선행 CI 성공](https://github.com/ki-sd/SakeZuki/actions/runs/50275599612). 운영자 확인 기준은 A1-2 Blue 109, 이전 Green 108, V29, tree `ee169eaffcbd4ae7aa95cabf3c51ec303b5a2d15`, HTTPS 정상, CLOSED, 데모 OFF다. 새 OAuth 프로젝트 게시 및 Turnstile 키 발급은 운영자 확인, 신규 키·문서 버전은 서버 미적용이다. 운영 DB·회원·비밀값·실효 설정을 조회하지 않았다.

> **#75 이후 현행 절차** — [AUTH-NEXT-16](AUTH-NEXT-16_BETA_RELEASE_FINALIZATION.md)을 먼저 확인한다. Green 110에 이미 적용된 자격증명·키·기능은 다시 설정하지 않는다. 아래 최초 구성 절차는 미구성 환경에만 해당한다.

## 테스트 계정의 경계

- AuthController의 POST /api/auth/demo는 AuthServiceImpl.demoLogin에서 플래그가 꺼지면 404다. 켜면 요청마다 demo_expires_at_epoch가 24시간 뒤인 임시 회원과 DEMO 세션을 발급한다. 별도 고정 계정 로그인 수단이 없고 allowsDemo가 만료·비활성도 검사한다. CreditTransactions.reserve에서만 이 회원이 기존 차감 예외다. 과거 사용한 운영 계정의 종류는 미확인이다. 임시 계정이나 세션을 영구 계정으로 전환하지 않는다.
- 기존 본인 소유의 활성 일반 회원 한 명을 사용한다. 이메일 비밀번호 또는 이미 연결된 Google로 평소처럼 로그인한다. CLOSED에서도 기존 로그인은 가능하다. 본인만 접근할 수 있는 계정인지 연결 수단과 세션을 확인한다. 크레딧 계정이 있어야 하며 온보딩 대상이면 완료해야 한다. 권한 부여나 계정 전환 API가 없다. 관리자 권한도 추가하지 않는다.
- 보호된 설정의 AUTH_OPERATOR_ACCOUNT_HASH는 기본 공란이다. 운영자가 로그인으로 소유권을 확인한 회원 번호를 기존 승인된 로컬 DB 콘솔에서 아래 바인드 값으로 사용한다. 다른 사람의 계정이나 이메일·이름만 대조한 계정을 지정하지 않는다. 결과 한 건만 보호된 설정으로 옮기고 화면 공유, 로그, 채팅, 저장소에 남기지 않는다. 기존 계정을 확인하지 못하면 비워 둔다.

```sql
SELECT LOWER(SHA2(m.lifecycle_id,256))
FROM MEMBER m JOIN CREDIT_ACCOUNT a ON a.member_no=m.no
WHERE m.no=? AND m.status='ACTIVE' AND m.demo_expires_at_epoch IS NULL;
```

V27의 고유 lifecycle_id는 탈퇴 후 재가입하면 바뀐다. 구성값은 인증 비밀이나 HMAC 키가 아니다. JWT 주체로 식별한 회원의 현재 DB 값만 서버에서 대조한다. /api/user/account의 creditExempt는 본인 UI용이다. 실제 차감은 회원 잠금 안에서 다시 결정한다. 설정 지문은 기존 SignupPolicy 슬롯 계약에 포함하며 미지정 시 기존 계약을 유지한다. 변경·해제도 아래 유지보수 전환으로 양 슬롯 설정을 맞춘다. 노출·도용 의심 시 해당 세션을 폐기하고 설정을 비운다.

면제 요청도 원래 멱등 키·개인 기록·결과 만료·입력 검증·GenerationGuard를 거친다. 지급분과 일일 슬롯, RESERVE 원장을 만들지 않는다. 완료·장애 복구는 현재 설정 대신 예약에 저장된 지급분·날짜·승인 조건 및 RESERVE 원장 유무로 구분한다. 기존 유료 예약은 설정 변경 뒤에도 정산한다. 헬스 체크나 UI 표시를 권한 증거로 사용하지 않는다.

## 확정 설정과 필요한 확인

[13의 Google 설정과 전환 함수](AUTH-NEXT-13_GOOGLE_BETA.md), [14의 개인정보 검토](AUTH-NEXT-14_BETA_LEGAL_READINESS.md)를 계승한다. 문서 버전과 365일 정책은 이제 확정이다. 두 정적 페이지는 2026년 12월 18일을 시행일로 표시한다. 개시일 변경 시 가입 전에 두 페이지와 표시 테스트를 함께 수정해 CLOSED로 배포하고 공지·원본과 대조한다. 날짜 전용 환경변수는 없다. 가입 동의와 온보딩 완료가 버전을 재검사하므로 내용 변경 시 진행 중 회원과 재동의도 검토한다.

```dotenv
AUTH_SIGNUP_MODE=GOOGLE_BETA
DEMO_LOGIN_ENABLED=false
AUTH_FRONTEND_URL=https://sakezuki.duckdns.org
AUTH_SECURE_COOKIES=true
GOOGLE_REDIRECT_URI=https://sakezuki.duckdns.org/login/oauth2/code/google
IDENTITY_TERMS_VERSION=beta-terms-v1
IDENTITY_PRIVACY_VERSION=beta-privacy-v1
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
ACCOUNT_SECURITY_GOOGLE_REAUTHENTICATION_ENABLED=true
MEMBER_WITHDRAWAL_ENABLED=true
MEMBER_CLEANUP_ENABLED=true
MEMBER_INITIAL_BENEFIT_ENABLED=true
MEMBER_INITIAL_BENEFIT_DAYS=365
```

- application.yaml의 세 회원 플래그와 세 Turnstile 플래그는 boolean 기본 false다. 혜택 기간은 양의 정수 기본 365다. 지급량·유효기간·일일 한도는 위 기본값이다. 데모 OFF 및 Turnstile 지급 검증이 필요하다. Google 전용 탈퇴에는 AccountSecurity.beginWithdrawal이 요구하는 재인증 플래그(기본 false)도 켠다. 로그인 URI 외에 https://sakezuki.duckdns.org/api/auth/account-security/oauth/callback/google 등록과 서명된 auth_time 반환을 확인한다. 단순 계정 선택은 증명이 아니다. 일반 계정 연결·해제 및 관리자 플래그는 변경하지 않는다.
- InitialBenefit은 JWT·본인확인과 분리한 HMAC-SHA256 전용 키를 쓴다. 사용 중인 전용 키가 있다면 해당 버전과 값을 그대로 유지한다. MEMBER_INITIAL_BENEFIT_CURRENT_KEY에 소문자 영숫자 버전(1~24자), member-cleanup.keys.<버전>에 32바이트 이상 난수의 Base64를 설정한다. 직접 바인딩은 MEMBERCLEANUP_KEYS_BETA1이다. MEMBER_CLEANUP_KEYS_BETA1만으로는 실패한다. 현재 운영에서는 기존 SPRING_APPLICATION_JSON의 member-cleanup.keys.beta1과 이전 키를 유지한다. 신규 키가 없을 때만 아래 최초 등록 예시를 사용한다. 등록된 옛 키가 유실됐다면 생성으로 대체하지 말고 보호본에서 복구한다. 현재·이전 키를 함께 배포하고 마지막 활성·미만료 근거가 없어질 때까지 이전 키를 유지한다. 같은 버전을 다른 값으로 덮어쓰지 않는다. readiness가 검증값과 필요 버전을 확인한다.
- 최초 지급 회원의 Google·NAVER 연결 이력을 제공자별로 보호한다. 해제만으로 근거가 사라지지 않는다. 기존 지급 원장과 현재 연결은 활용하지만 과거에 수집하지 않은 연결은 복구하지 못한다. 탈퇴 확정부터 365×86400초가 되면 그 회원의 근거는 판정에서 제외하고 주기적으로 파기한다. 다른 활성·미만료 근거는 유지한다. 제한 회원도 온보딩을 마친다. 다른 소셜 계정의 동일인 여부는 판정하지 않는다.

## 운영자 실행 순서

아래는 병합과 별도 운영 승인에 사용할 절차다. 실제 실행하지 않았다.

1. Jenkins 일반 배포로 새 main을 CLOSED 상태에서 반영한다. 아래 status의 active SHA와 발행 SHA, readiness의 UP·CLOSED·데모 false를 확인한다. 진행 중 전환이나 장애가 있으면 먼저 복구한다. Jenkins 배포 Job을 잠시 중지하고 실행 중 빌드가 없는지 확인한다. 설치된 #73 실행기를 유지한다.
2. 운영 관리자 Bash에서 설정을 백업한다. 편집 시 셸 추적과 기록을 끄고 운영자만 접근 가능한 터미널을 사용한다. 기존 리터럴 형식으로 중복 없이 GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET, TURNSTILE_SITE_KEY, TURNSTILE_SECRET을 직접 입력한다. 기존 Gemini·DB·JWT 설정은 유지한다.

```bash
set -eu
set +x
sudo /opt/sakezuki-release/release.py status
curl -fsS https://sakezuki.duckdns.org/api/health/ready
root=/var/lib/sakezuki-release
envfile="$(sudo python3 -I -c 'import json; print(json.load(open("/var/lib/sakezuki-release/config.json"))["backend_env"])')"
saved="$(sudo mktemp "$root/backend.before-auth15.XXXXXXXX")"
sudo install -m 0600 -o root -g root "$envfile" "$saved"
printf '%s\n' "$saved"
sudoedit "$envfile"
```

3. 기존 전용 키와 등록 이력이 모두 없을 때만 아래 예시로 보호 파일에 직접 추가한다. 키를 표준 출력이나 명령 인자로 전달하지 않는다. 키 설정이 포함된 보호본을 기존 A1-2 보호 저장소에서 관리하고 DB 백업과 복원 가능성을 확인한다.

```bash
sudo python3 -I - "$envfile" <<'PY'
import base64, os, secrets, sys
from pathlib import Path
p = Path(sys.argv[1])
if p.is_symlink() or p.stat().st_uid != 0 or p.stat().st_mode & 0o077:
    raise SystemExit("보호 파일 소유권과 권한 확인 필요")
if any(k in p.read_text() for k in ("MEMBER_INITIAL_BENEFIT_CURRENT_KEY=", "MEMBER_CLEANUP_KEYS_", "MEMBERCLEANUP_KEYS_", "SPRING_APPLICATION_JSON=")):
    raise SystemExit("기존 키 설정 확인 필요")
with p.open("a") as f:
    f.write("\nMEMBER_INITIAL_BENEFIT_CURRENT_KEY=beta1\nMEMBERCLEANUP_KEYS_BETA1=" +
            base64.b64encode(secrets.token_bytes(32)).decode() + "\n")
    f.flush()
    os.fsync(f.fileno())
PY
```

4. 위 목표 설정과 선택한 운영자 해시를 준비한다. 기존 탈퇴 대기 작업, R2 역할별 접근과 삭제 범위, 복원 이력, Google 콜백과 Turnstile 허용 호스트를 확인한다. 문서 버전·시행일·제공 조건을 확인하고 운영자 승인 후 마지막에 GOOGLE_BETA를 지정한다. 파일 편집만으로 실행 중 컨테이너는 바뀌지 않는다.
5. [13의 A1-2 첫 전환과 복구 3번](AUTH-NEXT-13_GOOGLE_BETA.md)에서 **apply_signup_policy 함수 정의 부분만** 같은 셸에 로드한다. 설치된 CLI 하위 명령이 아니다. 이 함수가 lock, maintenance 503, reload·drain, 동일 digest stage, 직접 슬롯 검증, 공개 복구와 status를 처리한다. 외부에서 flock이나 다른 배포 명령으로 감싸지 않는다.

```bash
sudoedit "$envfile"
apply_signup_policy GOOGLE_BETA
curl -fsS https://sakezuki.duckdns.org/api/health/ready
curl -fsS https://sakezuki.duckdns.org/api/auth/signup-policy
curl -fsS https://sakezuki.duckdns.org/api/auth/member-features
```

6. UP, GOOGLE_BETA, Google 가입만 허용, demoEnabled=false, 두 버전·URL, withdrawal=true, memberCleanupContract의 true:true와 365, accountSecurityContract의 Google 재인증을 대조한다. 기존 로그인, 별도 일반 테스트 회원의 Google 동의·0잔액·예시·실제 위젯·10개 단일 지급, 운영자만 면제 표시를 확인한다. 새 AI 생성은 별도 승인 없이 하지 않는다. 탈퇴 실검증은 명시적으로 승인된 폐기용 회원에 한정한다. 세션 폐기, 접수와 정리 완료, 재가입 시 제한을 분리 확인한다. 성공 후 Jenkins Job을 재개한다.
7. 실패 시 Jenkins 중지를 유지한다. set -e로 셸이 끝났으면 보호본 경로와 envfile, 함수 정의를 먼저 복구한다. 다른 전환 journal이 있으면 해당 장애 절차를 따른다. 신규 상태가 전혀 생기기 전 설정 오류라면 보호본 복원 후 CLOSED로 돌아간다.

```bash
sudo install -m 0600 -o root -g root "$saved" "$envfile"
apply_signup_policy CLOSED
```

이미 가입·탈퇴·키 등록이나 지급이 발생했다면 위 일괄 복원을 피한다. 현재 유효한 키·동의 버전과 Worker·혜택 처리를 보존한 채 sudoedit으로 AUTH_SIGNUP_MODE=CLOSED만 적용하고 필요시 신규 탈퇴 접수만 끈 뒤 같은 함수로 CLOSED를 확인한다. 기존 데이터 파기는 되돌릴 수 없다. 후속 스키마 전환은 migration_driver.py가 별도로 요구하는 비활성 조건이 있어 작업 정산과 복원 계획을 확인한 후 진행한다.

## 보존과 복원

| 대상 | 구현·기본값과 미확인 경계 |
| --- | --- |
| 회원 | 일반 회원 일괄 만료 없음. 탈퇴 목적 재인증·동의 후 세션 폐기, WithdrawalScrub이 즉시 연락처·로그인·온보딩·추천 입력과 결과를 제거한다. 10분 intent 잔여 시간의 접수 확인은 정리 완료가 아니다. NAVER 전용·정지 회원 등은 문의와 별도 소유자 확인이 필요하다. |
| 인증 | 액세스 15분, 갱신 30일, 소셜 임시 상태 10분 기본. 만료 family 정리와 인증·감사 로그 보존은 구분한다. |
| 개인 추천·원장 | 완료 후 기본 30일 무료 열람, 만료 입력·결과 정리. 예약 기본 10분 뒤 복구 대상. 원장은 일괄 30일 삭제하지 않는다. 탈퇴 시 정산 후 잔여 무료분 소멸과 최소 증빙 분리 후 계정·지급분·원장을 정리한다. |
| 탈퇴 | MEMBER_CLEANUP_TARGET_DAYS=30은 삭제 목표, MEMBER_CLEANUP_EVIDENCE_DAYS=90은 분리 증빙 기본값이다. 정리가 끝나면 회원 행을 삭제한다. 혜택 제한은 별도 365일이다. |
| 백업·로그 | MEMBER_CLEANUP_BACKUP_DAYS=30은 복구 이력 계산 설정이다. 실제 백업 순환·서버 접근 로그 파기 주기는 미확인이다. |
| 공용 캐시 | 기존 음식명·추천 이유의 일괄 만료는 확인되지 않는다. 신규 후보 캐시는 기본 7일과 키별 분산 만료를 사용한다. 회원 탈퇴에 연동해 삭제되지 않는다. |

Worker는 기본 5초 간격, SKIP LOCKED·120초 lease·소유자와 세대 검사로 양 슬롯과 재시작 경합을 제어한다. 단계별 최대 8회와 backoff 이후 FAILED 및 지연 건을 조사한다. R2 삭제는 DB 봉인과 참조 재확인 후 수행하며 합법적 공개·공유 자산은 보호한다. [10C 런북](AUTH-NEXT-10_WITHDRAWAL_CLEANUP.md)의 실패 재처리 절차를 따른다.

기존 A1-2 보호 경로 /var/lib/sakezuki-schema-backup 안에서 복원 대상 DB와 별도로 최신 탈퇴·혜택 및 이미지 중단 번들과 신뢰된 캡처 기준·체크섬을 관리한다. 동일 호스트 전체 유실에는 대응하지 못한다. 과거 백업 공개 전 격리 복원본에 scripts/export_withdrawal_recovery.sql 및 scripts/export_ugc_image_stops.sql로 사전에 확보한 최신 이력을 각각 replay_withdrawal_recovery.py, replay_ugc_image_stops.py로 검증·재적용한다. 오래된 번들이면 중단한다. 키·원래 만료 시각·재삭제 완료와 R2 중단 참조를 대조한다. 운영 복원은 미실행이다.

## 추천과 외부 처리

[14의 공급자별 공식 링크](AUTH-NEXT-14_BETA_LEGAL_READINESS.md)와 [기존 2026-12-13 Gemini 조사](../qa/RECOMMEND-QUALITY-01A_PREPARATION.md)를 참고한다. 당시 직접 접속은 제한됐으며 후속 16 문서에 공식 자료 확인 결과를 기록했다. Google OAuth는 로그인·식별자·확인된 이메일과 이름, Turnstile은 브라우저 신호·검증 토큰, R2는 이미지와 객체 키, OCI는 앱·DB·운영 기록을 처리한다. 계약별 국가·위탁·국외 이전·보존·공급자 개선 활용, 미성년 접근과 주류 정보 관련 조건, 운영자 표시 및 권리 행사 절차는 공개 전 확인한다. 법적 적합성은 미확정이다.

RECOMMEND_CANDIDATES_ENABLED와 RECOMMEND_PERSONALIZATION_ENABLED는 기본 false다. 실제 운영값은 미확인이다. 기존 음식 자유 입력은 Gemini와 공용 캐시에 남을 수 있어 입력란에 개인정보 경고를 추가했다. 경고만으로 차단되지 않는다. 신규 방식은 정제 음식과 후보 번호·분류·수치를 전송한다. 사케→음식은 선택 상품 정보를 사용한다. 실제 활성 경로·입력 통제와 기존 캐시 대응을 검토하기 전 공개 추천을 승인된 상태로 간주하지 않는다.

CREDITS_DAILY_GENERATION_LIMIT 기본 100은 UTC 생성 시도 한도다. 0은 새 생성만 막고 캐시 적중은 허용한다. GenerationGuard와 공유 DB 잠금은 운영자에게도 적용된다. SDK 재시도 때문에 생성 수와 실제 전송 수·청구액은 다르다. 운영 요청 전체의 명시적 타임아웃은 확인되지 않으며 예약 만료가 이를 대신하지 않는다. 공개 가입이 추천 접근으로 이어지므로 추천 준비가 끝나지 않았다면 가입 전환도 보류한다.

## 검증 근거

로컬 SignupPolicyTests 2건, 프런트 인증·크레딧·추천 흐름 36건, TypeScript와 변경 경로 ESLint 통과. Impeccable 변경 경로 검출 0건. 기존 #73·#74 회귀를 재사용하고 CreditMySqlIntegrationTests에 운영자·타 회원·익명·요청 조작·일일 제한과 생성 예산·설정 전환 정산, WithdrawalMySqlTests에 Google 재가입 365일 경계, auth.spec.ts에 두 버전과 시행일 표시 검사를 추가했다. 최종 CI와 직접 실행 범위는 PR에 기록한다.
