# AUTH-NEXT-16 베타 시행일과 운영 설정

운영자 보고 기준 PR #75 `6f5fbff44bce70faac2472a59d5d49584afaaa13`, A1-2 Green 110, V29, UP, 가입 CLOSED, Jenkins 일시 정지. Google·Turnstile 자격증명 등록, 후보 평가·탈퇴·정리·365일 제한·Google 재인증·Turnstile ON, 개인화·데모 OFF. 실제 서버나 비밀값을 조회하지 않았다.

## 시행일과 전환 순서

- 신규 공개 가입과 해당 버전의 신규 가입 동의가 아직 시작되지 않았다는 보고에 따라 /terms의 beta-terms-v1과 /privacy의 beta-privacy-v1 유지. 시행일은 2026년 12월 18일이다. 일정이 바뀌면 **개시 전** 두 page.tsx의 표시 날짜·dateTime과 auth.spec.ts 기대값을 함께 바꾸고 다시 배포한다. 동의 개시 후 변경은 버전·재동의 검토 대상이다.
- 병합 후 Jenkins가 멈춰 있으면 기존 일반 Job을 재개해 해당 main의 CI·발행 성공을 확인하고 CLOSED로 배포한다. 자동 트리거가 없으면 같은 Job에서 최신 main을 빌드하고 실제 SHA를 대조한다. 상태는 `sudo /opt/sakezuki-release/release.py status`와 `curl -fsS https://sakezuki.duckdns.org/api/health/ready`로 대조한다. 양 페이지, 가입 정책의 버전·URL, 문의 주소와 아래 계약을 확인한다.
- 아래 미확인 사항 검토와 운영자 승인 후 [15의 백업과 전환](AUTH-NEXT-15_BETA_FINAL_READINESS.md) 절차로 Jenkins를 다시 일시 정지하고 실행 중 작업이 없는지 확인한다. 기존 키와 기능은 유지하고 가입 모드만 전환한다. [13의 Bash 함수](AUTH-NEXT-13_GOOGLE_BETA.md)를 로드한 뒤 `apply_signup_policy GOOGLE_BETA`를 실행한다. 운영자 통제하에 최초 Google 가입, 동의, 가입 직후 0, 온보딩·Turnstile 단일 지급 10, 유효기간 14일·한국 날짜 하루 3회, 기존 로그인과 세션을 점검한다. 실패하면 기존 정리 작업과 키를 보존한 채 CLOSED로 복귀한다. 완료 후 Job을 재개한다. 이번 작업에서는 실행하지 않았다.

## 12월 18일 HMAC 장애

MySQL과 Flyway 검증 후 InitialBenefit 생성자가 Current benefit key is missing으로 기동을 중단했다. ExitCode 1과 재시작으로 readiness가 실패하여 유지보수가 유지됐다. 운영자는 동일 이미지·기존 키에 JSON 설정을 추가해 복구했다.

application.yaml은 enabled와 current-key 등에 명시적인 환경변수 치환을 둔다. 반면 WithdrawalPolicy의 Map은 [Spring Boot 직접 바인딩](https://docs.spring.io/spring-boot/reference/features/external-config.html#features.external-config.typesafe-configuration-properties.relaxed-binding.environment-variables)을 사용한다. 점은 밑줄로 바꾸고 하이픈은 지운다. MEMBER_CLEANUP_KEYS_BETA1은 member.cleanup.keys.beta1으로 분리되어 member-cleanup의 Map이 비었다. 키 길이나 Docker 전달 실패가 원인이 아니다.

1. 현재 MEMBER_INITIAL_BENEFIT_ENABLED=true, MEMBER_INITIAL_BENEFIT_CURRENT_KEY=beta1과 복구된 SPRING_APPLICATION_JSON을 그대로 유지한다. 예시 구조만 표시한다. 아래 자리표시자를 복사해 사용하지 않는다.

```json
{"member-cleanup":{"keys":{"beta1":"<기존 키>"}}}
```

2. 복원할 경우 보호본을 먼저 확보한다. 운영자만 접근하는 편집기에서 기존 JSON 객체를 기준으로 member-cleanup → keys 아래 필요한 버전만 병합한다. 다른 최상위 설정, 형제 필드와 이전 키를 보존한다. 같은 경로가 다르거나 중복·파싱 오류가 있으면 중단하고 보호본과 대조한다. 환경 파일에는 한 줄 한 항목으로 유지한다. 두 번째 JSON 변수 추가, 전체 객체 교체, 같은 버전의 키 재생성, 명령행·로그·Compose 설정 출력 금지.
3. JSON을 쓰지 않는 환경에서는 MEMBERCLEANUP_KEYS_BETA1이 직접 바인딩된다. 운영 중인 JSON을 지금 교체할 필요는 없다. 잘못된 옛 변수에만 의존하지 않는다. 현재 버전 누락, 잘못된 Base64, 32바이트 미만은 계속 기동 실패한다. 과거 활성·미만료 지급 근거와 연결된 키도 유지한다.
4. UP과 `auth-next-10b:v26:true:false`, `auth-next-10c:v27:true:true:withdrawal-v1:30:365:90:30:beta1.beta1`을 확인한다. 마지막 두 값은 현재 버전과 등록 버전 목록이다. 키 원문 일치까지 입증하지 않는다.

일반 배포는 release.py가 경로만 slot.yaml의 env_file로 전달한다. 합성 JSON의 기존 항목과 키가 함께 보존됨을 Compose에서 확인했다. 향후 **SQL tree 변경** 시 migration_driver.py의 candidate_config는 따옴표를 포함한 설정과 SPRING_APPLICATION_JSON 재정의를 모두 차단한다. 데이터소스·Flyway 우회 방지 경계를 유지한다. 당시 보호본에서 모든 JSON 항목을 점검하고 각각 허용된 리터럴 설정으로 무손실 이관 가능한 경우에만 격리 리허설한다. CLOSED와 DISABLED 목록도 별도로 충족해야 한다. 이관이 어렵거나 진행 중 탈퇴 정리와 충돌하면 해당 스키마 전환을 보류한다. 이번 V29 일반 배포에는 적용되지 않는다.

## 개인정보 처리 근거

2026-12-18 공식 공개 문서 조회. 국가·수탁 범위와 보유기간은 개별 계약 및 운영 설정에 따라 달라진다. 아래 기록은 법적 적합성 판정이 아니다.

| 주체·목적 | 처리 항목과 확인 범위 | 운영자 확인 |
| --- | --- | --- |
| [Google OAuth](https://developers.google.com/identity/protocols/oauth2/policies) 로그인 | 계정 식별자·검증 이메일·이름, [국외 서버 처리 가능](https://policies.google.com/privacy?hl=en) | 실제 국가·로그 기간 및 이전 관계 |
| [Google Gemini](https://ai.google.dev/gemini-api/terms) 추천 | 정제한 음식 조건과 후보 번호·분류·수치 또는 선택 상품 정보. 무료 서비스는 개선·사람 검토 가능, 활성 결제 계정 연결 API의 유료 조건에서는 제품 개선 미사용. [악용 방지](https://ai.google.dev/gemini-api/docs/usage-policies) 요청문·문맥·응답 55일, 의심 건 검토 가능. 해외 임시 저장 가능 | 실제 프로젝트 조건, [별도 로그·데이터셋](https://ai.google.dev/gemini-api/docs/data-logging), 제공 가능 지역·18세 미만 접근 가능성. 55일을 전체 보존 상한으로 적용하지 않는다 |
| [Cloudflare Turnstile](https://www.cloudflare.com/turnstile-privacy-policy/) 자동화 방지 | IP·TLS 특성·브라우저·사이트 정보와 검증 토큰. 사이트 보호는 처리자, 자체 탐지 개선은 독립적인 처리 목적 | 국가·보유기간, 목적별 위탁·이전 고지 |
| [Cloudflare R2](https://developers.cloudflare.com/r2/reference/data-location/) 첨부 보관·제공 | 이미지와 객체 키. 미승인 개인 자료는 탈퇴 정리, 유효 권리의 공개·공유 자산 보호. 위치 힌트는 국가 보장이 아니다 | 버킷별 관할 제한·저장국·삭제 후 잔존 기간 |
| [Oracle OCI](https://www.oracle.com/legal/privacy/services-privacy-policy.html) 호스팅 | 회원·세션·DB·파일·로그·백업. 서비스 개인정보는 계약·지시에 따라 처리하고 글로벌 접근 가능 | 리전과 별도로 처리국·재위탁·지원 접근·삭제 조건 확인 |

운영자는 가입·추천·탈퇴 처리를 담당한다. 열람·정정·삭제·처리 정지·탈퇴는 sakezuki.contact@gmail.com에서 요청자 확인 후 처리한다. 공개 전 계약별 수령자·국가·항목·목적·이전 시점과 방법·기간·적용 근거 및 거부 방법과 영향을 확인하고 필요한 고지 또는 동의 절차를 결정한다.

- nginx/policies.conf의 접근 로그는 메서드·일부 경로를 가린 URI·상태·시간이다. 쿼리·IP·쿠키를 이 형식에 넣지 않는다. 요청 제한은 IP를 사용한다. 앱의 WithdrawalWorker는 단계와 예외 종류를 남긴다. 오류 로그나 호스트 전체에 동일한 제거가 적용된다고 단정하지 않는다.
- CreditMapper는 완료 후 기본 30일 무료 열람이 끝난 입력·결과를 배치로 비운다. 상태·실패 기록·원장·백업까지 일괄 파기하지 않는다. CandidateRecommendationPolicy와 CandidateEvaluationCache는 기본 7일과 0~86399초 분산 만료 후 순차 삭제한다. 과거 자유 입력 및 음식 추천 공용 캐시는 별도 점검 대상이다.
- WithdrawalScrub·Cleanup·Queue는 즉시 개인정보 제거, 예약 정산, 최소 증빙 분리(탈퇴일부터 기본 90일), 잔여 자료 정리와 회원 삭제(30일 목표)를 구분한다. InitialBenefit은 지급 회원의 제공자별 HMAC을 개인정보로 보호하고 탈퇴 365일 뒤 판정에서 제외·주기 삭제한다. 백업 관련 30일은 복구 이력 계산값이다. 실제 백업 순환은 별도이며 [복원 전 재삭제](AUTH-NEXT-15_BETA_FINAL_READINESS.md)를 적용한다.
- 로그와 백업은 현재 회전 설정을 확인해 그대로 명문화하거나 목적별 기간과 삭제 방법을 정한다. 원장·기타 감사 기록은 계정 유지 중 필요한 범위와 별도 만료 필요성을 결정한다. 기존 공용 캐시는 의심 자료의 개별 처리 또는 별도 만료 도입을 검토한다. 이번 작업에서 기간·정책을 변경하지 않았다.

## 검증

합성 SystemEnvironmentPropertySource와 실제 YAML·Spring JSON 처리기·Binder·InitialBenefit을 사용한 WithdrawalEnvironmentTests 2건 통과. Compose 2.40.3의 slot.yaml 설정 해석과 candidate_config 두 거부 경로를 합성 설정으로 확인했다. test_migration_driver 및 test_release 28건 통과. TypeScript·대상 ESLint·Impeccable 검출 0건, 320px Chromium 정적 본문 렌더에서 두 날짜·버전·365일·문의 링크·가로 폭 확인. 전체 로그인 전 접근과 헤더 포함 화면 검증은 CI의 auth.spec.ts에서 수행한다.
