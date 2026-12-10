# AUTH-NEXT-06 Turnstile 및 어뷰징 방어

기준은 PR #49를 병합한 main `7a2673c8bd12d015c6edbbc626fd847cad3bdf46`다. [선행 main CI](https://github.com/ki-sd/SakeZuki/actions/runs/48493929481)

## 공급자 계약

Cloudflare Siteverify의 JSON POST는 `secret`, `response`, UUID `idempotency_key`를 전송한다. `remoteip`는 선택 항목이며 전송하지 않는다. 토큰은 최대 2,048자이며 발급부터 300초 이내 사용한다. 공급자 재사용 판정에는 전파 지연이 있으며, `timeout-or-duplicate` 응답 자체로 지급할 수 없다. 위젯에는 최대 32자의 action과 최대 255자의 cData를 전달한다. 기본 action은 `onboarding_grant`, cData는 개인정보가 없는 UUID다. 공식 테스트 키의 success 응답은 hostname이 `example.com`으로 고정되고 action·cdata가 없어서 실제 바인딩 검증에는 로컬 HTTP 모의를 사용한다. [Siteverify](https://developers.cloudflare.com/turnstile/get-started/server-side-validation/) · [위젯 설정](https://developers.cloudflare.com/turnstile/get-started/client-side-rendering/widget-configurations/) · [테스트 키](https://developers.cloudflare.com/turnstile/troubleshooting/testing/)

고정 HTTPS 엔드포인트에서 정상 HTTP 200과 JSON Boolean success를 확인한다. 서버 기대 hostname 목록과 DNS 대소문자를 정규화한 정확 일치, action·cdata 일치, 해결 시각을 확인한다. UTC 기준 해결 시각은 시도 발급 10초 전부터 서버 현재보다 최대 10초 앞까지 허용하며 공급자 성공 응답을 평가할 때 토큰 유효성을 확인한다. 코드의 기본 연결·응답 타임아웃은 2초·4초다. 리다이렉트는 따르지 않는다. 공식 테스트 키는 활성 설정 검사에서 거부하며, 실제 mock URL 주입은 테스트 클래스패스에서만 한다.

## 시도 발급·재시도·일회 소비

V23은 `ONBOARDING_VERIFICATION_ATTEMPT`와 `ONBOARDING_RATE_LIMIT`을 추가한다. 둘 다 MEMBER PK를 참조한다. 시도는 회원·지급 목적·진행 버전·공급자·정책 계약에 묶인다. 활성 신규 cohort, 최종 검증 대기, 유효한 표시 이름·취향·이용 목적·정적 추천 증적, 현재 약관 동의, 기존 INITIAL 부재를 발급·읽기·검증 접수·결과 기록 시 확인한다. 완료 후에는 온보딩 상태와 지급 원장을 조회한다.

- `ISSUED`는 새 토큰을 접수할 수 있다. 살아 있는 시도를 재사용하며, 갱신 시 접근 가능한 이전 시도를 종료한다. 공급자 요청 중인 시도는 실행 임대가 끝나기 전까지 교체하지 않는다.
- `PROCESSING`으로 바꾸며 SHA-256 해시와 실행 UUID를 저장한다. 해시는 MySQL에서 전역 고유하다. 다른 회원·시도·버전에서의 재사용을 막는다. 동일 시도는 동일 해시 및 멱등 키를 사용한다. 외부 요청은 커밋 이후 실행하고 결과는 별도 트랜잭션에서 기록한다. 실행 임대는 연결·응답 시간의 합에 5초를 더하며, 레이스에서 현재 실행 UUID만 결과를 기록할 수 있다.
- `VERIFIED`는 공급자 성공을 확인한 뒤 기록한다. 검증 성공 기록은 기본 5분간 사용할 수 있다. 시도 발급 수명 기본 5분과 성공 기록의 수명은 따로 판단한다.
- `REJECTED` 및 `EXPIRED`는 새 시도를 요구한다. 네트워크·5xx·429·잘못된 응답과 공급자 일시 오류는 최대 세 번의 외부 제출 범위에서 같은 토큰과 멱등 키로 재시도한다. 새로고침 뒤 토큰이 없으면 서버 성공 여부를 먼저 조회하고, 기록이 없으면 임대 종료 후 새 시도를 시작한다.
- `CONSUMED`는 지급 트랜잭션에서만 기록한다. 기존 `CreditTransactions.completeOnboarding`이 MEMBER → CREDIT_ACCOUNT → 시도를 잠근 뒤 INITIAL 지급, CREDIT_GRANT·CREDIT_ACCOUNT·CREDIT_LEDGER·COMPLETE를 커밋한다. 지급 실패는 소비도 롤백한다. 동일 회원·시도·버전으로 완료를 재호출하면 기존 지급을 반환한다. 10크레딧, 14×24시간, 한국 시간 하루 무료 3회는 기존 정책을 따른다.

검증·완료 라우트는 기존 인증 Bearer 및 활성 회원 필터를 사용한다. `GET /api/user/onboarding/verification/policy`는 공개 Site Key와 action 및 기능 플래그를 로그인 회원에게 반환한다. `GET/POST /api/user/onboarding/verification`은 현재 시도 조회·발급, `GET /verification/{id}`는 특정 시도 조회, `POST /verification/{id}/submit`은 토큰 접수, `POST /complete`는 지급 및 완료다. 정책·진행 버전 불일치는 서버 상태를 확인하고 이어서 진행한다.

## 요청 제한과 개인정보

OAuth 시작·콜백은 기존 Nginx auth 존(60회/분, 버스트 20), 소셜 생성은 기존 login 존(5회/분, 버스트 5)이다. 갱신과 일반 로그인·추천은 기존 경계에서 처리한다. Nginx는 소켓 주소를 사용하고 외부 Forwarded·X-Real-IP·CF-Connecting-IP와 공급된 X-Forwarded-For를 전달하지 않는다. Cloudflare 앞단을 적용한 실제 토폴로지와 주소 원복 정책은 운영에서 확인해야 한다. 공용 IP를 개인으로 간주하지 않으며 인증된 온보딩은 MySQL 회원 번호로 제어한다.

| 회원별 작업 | 격리 후보 |
| --- | --- |
| 프로필·취향·체험 저장 | 합계 60회/분 |
| 시도 발급·갱신 | 5회/5분 |
| 시도 조회 | 60회/분 |
| 토큰 제출 | 12회/5분, 같은 시도 외부 호출 최대 3회 |
| 최초 지급 요청 | 12회/분 |

검증 활성화 상태에서 온보딩 저장 한도를 적용한다. 작업별 상한은 `TURNSTILE_*_LIMIT` 설정으로 조정하며 시작 시 1–300 범위를 확인한다. 가벼운 조회 및 폼 수정에 여유를 두고, 외부 호출·시도 생성은 더 작은 상한을 사용한다. 고정 UTC 윈도우 경계에서는 인접 구간 요청이 연속 통과할 수 있다. 429는 남은 시간의 초 단위 `Retry-After`를 제공한다. 제한 상태는 회원·작업당 한 행을 갱신한다. 교차 슬롯 테스트는 동일 회원의 제한과 다른 회원 시도의 독립성을 확인한다. 장기 부하·운영 임계값 및 경보 기준은 승인 대기다.

토큰 원문·Secret·JWT·이메일·전체 응답은 일반 로그나 공개 readiness에 기록하지 않는다. Nginx 접근 로그의 검증 시도 경로에는 시도 UUID를 기록하지 않는다. 서버는 집계 가능한 고정 공급자 결과 코드만 기록한다. 원문 토큰은 브라우저 메모리에만 유지한다. 논리 만료와 물리 보존을 구분한다. 시도·해시·멱등 키를 운영에서 자동 삭제하는 작업은 활성화하지 않았다. 공개 가입 전에 최대 재시도 기간 이후의 삭제 주기, 집계 및 경보, 회원 탈퇴 시 FK 처리, Cloudflare 처리 내용을 포함한 개인정보 고지를 승인한다.

## 화면과 독립 QA

기존 온보딩 패널에서 시작, 위젯 로딩, 사용자 확인, 서버 제출, 지급, 실패 및 재개 상태를 표시한다. 화면은 서버 COMPLETE를 읽은 뒤 마이페이지로 이동하며, 지급 응답이 유실되면 COMPLETE를 다시 확인한다. 앱은 컴팩트 위젯과 라이브 상태 안내를 제공한다. 범위가 `/onboarding`인 프로덕션 CSP는 Next 스크립트 nonce와 Cloudflare script 및 frame 출처를 사용한다. 온보딩 진입 후 클라이언트 탐색에서 기존 양조장 지도 경로를 계속 제공한다. P3는 14일 안에 소진된 지급분의 안내를 숨기고, 배치 전 남은 만료 잔액 및 배치·환불 뒤 EXPIRE 원장을 반영한다. [Cloudflare CSP](https://developers.cloudflare.com/turnstile/reference/content-security-policy/)

1. 깨끗한 격리 환경에서 `source /workspace/sakezuki-dev/activate.sh` 후 `python3 scripts/test_auth_integration.py --e2e`를 실행한다. 모의 위젯 로딩 실패·429·응답 유실·재접속, 320·390·768·1440px, 키보드 및 크레딧 만료 표시를 확인한다.
2. 격리 두 JVM에서 `(cd backend && bash ./gradlew bootJar authE2eClasspath)` 후 `python3 -B deploy/blue-green/test_auth_slots.py`를 실행한다. 공급자 모의 HTTP, 교차 슬롯 발급·토큰 접수·동시성·실패 롤백·일회 지급·제한·V22에서 V23 이행을 확인한다.
3. `python3 -B deploy/blue-green/test_release.py`, `python3 -B deploy/blue-green/test_nginx_slots.py`와 [CI 검사](../../.github/workflows/verify.yml)를 실행한다. 검사 SHA와 환경을 기록한다. 운영 위젯 내부의 접근성과 실제 브라우저 동작은 별도 승인된 환경에서 검증한다.

## 운영 및 후속 CI/CD

`AUTH_SIGNUP_MODE=CLOSED`를 유지하며 `TURNSTILE_ENABLED`, `TURNSTILE_VERIFICATION_ENABLED`, `TURNSTILE_GRANT_ENABLED` 기본값은 false다. 가입 승인과 운영 최초 지급 승인에는 사용자의 별도 결정이 필요하다. [설정 예시](../../.env.example) · [Blue/Green 전환](../operations/JENKINS_BLUE_GREEN.md#v22에서-v23으로-수동-전환)

OCI 및 Jenkins 운영 연결에 앞서 Oracle A1 및 지원 계정 문의를 해결하고 ARM64 실제 이미지, CPU·RAM·디스크 여유, DB 백업·복구, Jenkins Credential 공급과 로그 마스킹을 승인된 환경에서 확인한다. Cloudflare hostname 및 실제 위젯, 실제 Google·NAVER 콜백과 공개 가입을 별도 변경 창에서 확인한다. AUTH-NEXT-07 계정 연결·복구, 08 인증·세션 기술 부채(Refresh 403 간헐 오류 포함), 09 개인화, 10 삭제 및 FK, 11 종합 QA의 범위를 유지한다.
