# AUTH-NEXT-07 계정 연결·해제 및 복구

기준 main은 PR #50 병합 커밋 `e8ef9a647b5990cd4ad5b640613ac1459827c17e`이다. [선행 CI](https://github.com/ki-sd/SakeZuki/actions/runs/48519031437)

## 정책과 V24

기존 회원 번호를 유지하며 연결 작업은 SOCIAL_ACCOUNT와 V24의 시도 및 감사 행만 변경한다. 이메일·회원·가입·동의·온보딩·크레딧·추천·UGC를 복제하거나 병합하지 않는다. 계정 복구는 사용할 수 있는 기존 수단으로 로그인한 본인의 연결 추가다. 모든 수단 상실은 자동 복구 대상 밖이다. 운영 공개 가입과 첫 무료 지급은 닫힌 상태를 유지한다.

V24는 `ACCOUNT_SECURITY_INTENT`, `ACCOUNT_SECURITY_AUDIT`, `ACCOUNT_SECURITY_RATE`를 추가한다. V20의 바이트 단위 외부 ID 비교와 `UNIQUE(provider,provider_user_id)`를 공유 DB에서 사용한다. 기존 중복 제공자 행의 존재 여부는 운영에서 확인이 필요하다. 이행에서 기존 행을 변경하거나 삭제하지 않는다. 회원 잠금 아래 신규 제공자별 중복을 거부한다. 복수 연결이 이미 있는 제공자는 자동 교체 없이 변경을 거부한다.

이메일 비밀번호는 사용 가능한 이메일과 현재 BCrypt 자격을 함께 검사한다. 소셜 이메일은 소유권 판단에 쓰지 않는다. NAVER 이메일은 신규 작업에서 수집하지 않는다. 로그인 출처를 저장하지 않는 기존 family 모델은 마이페이지에서 출처를 추정하지 않는다.

## 서버 세션과 재인증

JWT `refresh_family`와 현재 Refresh 쿠키가 가리키는 유효 family를 대조한다. 계정 전환과 로그아웃의 기존 family 폐기가 증적을 무효화한다. 일반 Refresh 회전은 같은 family 이어서 처리한다. 기존 액세스 JWT는 다음 정상 Refresh에서 새 claim을 받는다. 민감 API는 Bearer와 기존 CSRF를 모두 요구한다. OAuth 브라우저 시작 및 콜백은 해당 작업의 family와 일회 state를 검사한다. 콜백은 명시적 확인 이전에 대상 외부 ID를 서버에만 보관한다.

- 비밀번호는 현재 회원의 기존 PasswordEncoder를 사용한다. 원문을 저장하지 않으며, 검증 중 자격 증명이 바뀌었는지와 최종 확인 시에도 같은 자격인지 확인한다.
- Google은 기존 Spring OIDC의 서명·issuer·audience·만료·nonce 검증, S256 PKCE와 state를 사용한다. 민감 재인증에서는 `claims`로 서명된 `auth_time`을 요구하고 `max_age=0`을 요청한다. 인증 시각은 요청 시작보다 최대 5초 앞선 값에서 서버 현재보다 최대 5초 뒤까지 허용한다. Google 프로젝트에서 Authentication Time 설정을 활성화해야 한다. `select_account`는 계정 선택 UX이며 재인증 증적은 서명된 시각과 정확한 연결 subject에서만 생성한다. 실제 Google 프로젝트 동작은 아직 검증하지 않았다. [Google OIDC](https://developers.google.com/identity/openid-connect/openid-connect) · [OIDC Core](https://openid.net/specs/openid-connect-core-1_0.html)
- NAVER는 기존 code 교환과 신뢰된 사용자 정보 엔드포인트에서 외부 ID를 읽어 대상 연결에 사용한다. 공식 응답에서 서명된 인증 시각 또는 그에 상응하는 강제 재인증 증거를 확인할 수 없어 민감 변경용 재인증은 닫혔다. NAVER만 사용할 수 있는 회원의 추가 연결·복구에는 향후 승인된 대체 수단이 필요하다. [NAVER 로그인 API](https://developers.naver.com/docs/login/api/api.md)

시도 10분, 새 재인증 5분은 기술 기본값이다. 최종 확인에는 두 수명이 모두 유효해야 한다. 일반 로그인과 계정 변경은 Spring의 공급자 검증 컴포넌트만 공유하며, 작업 state·콜백·성공 처리기는 분리한다. 계정 변경 콜백 경로는 `/api/auth/account-security/oauth/callback/{google|naver}`다. 양 슬롯이 MySQL state 해시를 경쟁 없이 한 번만 소비하고 외부 I/O 중에는 잠금을 해제한다.

## 커밋, 해제 및 조회

최종 작업은 MEMBER → AUTH_TOKEN_FAMILY 순으로 잠근 뒤 현재 재인증 수단과 intent, 남을 로그인 수단 및 외부 계정 소유권을 다시 검사한다. 외부 ID의 유일성은 DB에서 최종 강제한다. 동일 작업 재호출은 저장된 완료를 반환한다. 다른 회원 또는 family의 작업은 열람할 수 없다. 소셜 해제는 남는 기존 비밀번호 또는 검증 가능한 다른 소셜 수단의 재인증이 필요하다. 해제 직전에 발급된 일반 OAuth 로그인 대기 상태도 실제 연결 행을 회원 잠금에서 다시 확인하므로 새 세션으로 교환할 수 없다. 기존 Spring Session 직렬화 형식을 보존하며 연결 번호는 별도 Long 속성으로 저장한다. 연결 번호 없이 이행 전에 발급된 로그인 대기는 재로그인을 요구한다.

이미 발급된 Access Token(기본 15분)과 Refresh family의 폐기 범위는 AUTH-NEXT-08 운영 승인에 남긴다. 특정 수단의 family를 식별하지 못하는 현재 구조를 고려해 해제 기능은 별도 기본 비활성이다. 운영에는 폐기 정책과 기기·세션 UX를 승인한 뒤 적용한다.

`GET /api/auth/account-security`로 본인 수단과 진행 중 작업을 조회한다. `POST /intents` 후 비밀번호 재인증이나 공급자 시작을 준비하고, 확인 또는 취소한다. 민감한 증적·대상 외부 ID·원문 state를 JSON 응답에 싣지 않는다. 이동 주소는 서버 고정 경로이며 취소 또는 실패 후 마이페이지에서 상태를 복원한다.

## 제한, 감사와 보존

공유 MySQL 고정 윈도우의 격리 후보값은 분당 조회 60, 시도 8, 비밀번호 재인증 5, OAuth 준비와 브라우저 시작 각각 8, 콜백 16, 확인·취소 10이다. 같은 창의 제한 감사 행은 한 번만 추가한다. 429에 초 단위 Retry-After를 제공한다. 성공 감사 기록을 계정 변경과 같은 트랜잭션에 넣고, 감사 행에는 회원·이벤트·시각 및 필요한 제공자만 기록한다. 토큰, 원문 state, nonce·PKCE, 외부 계정 ID, 비밀번호는 일반 로그나 감사 행에 남기지 않는다. State는 해시로 저장하고 필요한 nonce·verifier와 대상 ID는 완료·취소·만료 시 제거한다. 논리·물리 보존, Turnstile 기록, 탈퇴 뒤 감사와 FK 처리는 AUTH-NEXT-10 및 운영 승인에 남긴다.

## 검증과 운영 조건

`python3 scripts/test_auth_integration.py --e2e`와 `python3 -B deploy/blue-green/test_auth_slots.py`에서 격리 MySQL, 실제 Spring 및 모의 Google·NAVER, 두 JVM 상태 교환, 권한과 크레딧 보존을 확인한다. `python3 -B deploy/blue-green/test_release.py`로 V24 이전 슬롯의 호환성 차단을 재현한다. 마이페이지 Chromium 테스트는 320·390·768·1440px에서 계정 변경 확인, 비밀번호 오류, 포커스와 응답 유실 복구를 점검한다.

운영 기능 설정은 `ACCOUNT_SECURITY_ENABLED`, `ACCOUNT_SECURITY_UNLINK_ENABLED`, `ACCOUNT_SECURITY_GOOGLE_REAUTHENTICATION_ENABLED` 모두 기본 false다. V24 별도 수동 이행, 양 슬롯 동일 정책과 OAuth 등록, AUTH-NEXT-08의 Refresh 403과 세션 폐기 정책, Oracle A1 지원 및 실측은 운영 선행 작업이다. [Blue/Green 운영 런북](../operations/JENKINS_BLUE_GREEN.md)
