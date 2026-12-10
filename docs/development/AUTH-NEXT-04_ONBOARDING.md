# AUTH-NEXT-04 온보딩과 개인화 프로필

기준 main은 PR #47 병합 커밋 `991f59eb1bf28fc1c23240ead3b1fee721179676`이다. 기존 회원 번호·선택 이메일·공개 가입 CLOSED 정책을 유지한다. [DEC-014](DECISIONS.md) · [회원 식별 계약](AUTH-NEXT-03A_MEMBER_IDENTITY.md)

## 진행과 프로필

- V21은 회원 번호 PK/FK를 사용하는 `MEMBER_ONBOARDING`을 추가한다. 기존 MEMBER 이름, 이메일, 소셜 연결, V19 cohort, 원장, 추천 기록, UGC 및 권한을 갱신하지 않는다. 별도 테이블은 값과 수정 버전의 수명을 기존 로그인 행에서 분리한다. 진행과 활동 증적은 회원당 한 행이면 충분하다. 배포 적용 전 V20 스냅샷과 V21 적용 후 기존 데이터 보존을 격리 MySQL에서 확인한다.
- 상태는 `PROFILE → PREFERENCES → EXPERIENCE → VERIFICATION_PENDING`이다. 행이 없는 신규 cohort는 PROFILE부터 시작한다. 기존 회원은 OPTIONAL에서 프로필과 취향을 선택적으로 수정하며 권한과 잔액은 유지된다. DEMO는 프로필 저장 대상에서 제외한다. COMPLETE는 후속 지급 트랜잭션을 위한 상태 표현이다. 이 변경에는 COMPLETE 진입 또는 cohort 해제 경로가 없다.
- 표시 이름은 1~32 코드포인트이며, 원래 회원명을 초깃값으로 제공한다. 공백만 있는 값, 제어문자 및 비정상 surrogate를 거부한다. 이메일, 고유 공개 이름 및 법적 신원 정보는 요구하지 않는다.
- 맛은 `SWEET`(달콤하고 부드러움), `DRY`(깔끔하고 드라이함), `UMAMI`(감칠맛), `NONE`(선호 없음), `UNSURE`(잘 모름) 중 하나다. 목적은 `PAIRING`, `EXPLORING`, `NONE`, `UNSURE`다. 미입력은 NULL이고 NONE과 UNSURE는 저장한 선택이다. 카탈로그의 일본주도·산도와 승인 설명은 향후 연결의 참고 자료다. 정미율이나 분류만으로 향을 추정하지 않으며 별도 카탈로그 분류를 생성하지 않는다. 개인화 적용 의사는 기본 false로 독립 저장하고 추천 입력·SQL·Gemini·캐시에는 연결하지 않는다.

## 인증 API 및 체험 증적

모든 요청은 활성 회원의 Bearer 토큰 내부 번호를 사용한다. 현재 cohort에서도 아래 메서드·경로만 기존 허용 목록에 추가했다. 인증 갱신과 로그아웃의 CSRF를 유지한다.

| 경로 | 계약 |
| --- | --- |
| GET `/api/user/onboarding` | 현재 진행, 버전, 프로필, 유효한 체험 내용 반환. 서버 상태를 변경하지 않는다. |
| PUT `/api/user/onboarding/profile` | 버전과 표시 이름 저장. 첫 저장만 PROFILE에서 PREFERENCES로 전이한다. |
| PUT `/api/user/onboarding/preferences` | 버전, 맛, 목적, 개인화 의사 저장. 최초 요건이 채워지면 EXPERIENCE로 전이한다. |
| POST `/api/user/onboarding/experience` | 진행 버전과 승인 slug로 시도를 발급하고 해당 승인 예시를 반환한다. |
| POST `/api/user/onboarding/experience/confirm` | 발급 ID, 승인 예시 버전, 진행 버전을 확인한 뒤 VERIFICATION_PENDING으로 전이한다. |

쓰기 트랜잭션은 MEMBER를 먼저 잠가 최초 행 중복과 교차 슬롯 경합을 방지한다. 다른 값의 오래된 저장은 409다. 동일값 저장·활성 같은 예시 시작·같은 완료 증적은 현재 상태를 반환한다. 프로필이나 취향 편집은 뒤의 진행을 되돌리지 않는다. FE는 실패한 입력을 유지하고 사용자가 최신 상태를 불러오게 한다.

기존 `PublicRecommendationExamples`와 결과 레이아웃을 재사용한다. 화면에서 두 방향을 제공하고 그중 하나를 조회한 뒤 명시적으로 확인하는 것을 최소 요건으로 선택했다. 사용자가 실제로 읽거나 이해했다는 증명은 제공하지 않는다. 회원당 활성 시도 하나에 UUID·slug·방향·예시 내용 해시·DB 시작/완료 시각을 연결한다. 30분 이내 해당 회원이 같은 ID와 버전을 확인해야 하며 다른 예시로 교체하면 이전 ID는 무효다. 승인 내용이 바뀌면 새 체험이 필요하다. 방문자의 공개 예시 읽기는 증적을 만들지 않는다. 서비스 의존성은 회원·진행 DB와 승인 자료로 한정되며, 격리 검증은 원장·잔액·추천 기록 및 공유 생성 예산의 변화가 없음을 확인한다.

## 운영 호환성과 후속 계약

Readiness는 V21 스키마와 `auth-next-04:v21` 세대, 같은 승인 예시 집합의 해시를 공개한다. V20 회원 식별, 가입 정책과 OAuth 계약을 별도로 계속 검증한다. 활성·후보 슬롯의 온보딩 계약이 없거나 다르면 전환·롤백을 차단한다. Flyway 트리 변경의 기존 수동 적용 요구사항을 유지한다.

- [AUTH-NEXT-05](AUTH-NEXT-05_CREDIT_LIFECYCLE.md)는 동일 MEMBER 잠금 순서에서 VERIFICATION_PENDING, 필수 프로필·취향, 기록된 체험 버전, 기존 INITIAL 지급 이력을 재검증하고 검증 시도 소비·첫 지급·COMPLETE를 한 트랜잭션으로 커밋한다. 검증 대기 중에는 초기 신규 잔액이 0이며 실제 추천, 캐시 적중 추천, UGC, 업로드 및 기존 INITIAL 경로를 차단한다. 05에서는 검증 소비 어댑터와 운영 완료 경로 없이 격리 검증만 수행한다.
- AUTH-NEXT-06은 같은 회원과 진행에 제한된 수명의 서버 검증 시도를 결합한다. 체험 식별자는 Turnstile의 대체 수단이나 지급 자격이 아니다. 응답 유실 시 저장된 상태를 먼저 조회하고 유효한 같은 시도는 재시도한다.
- AUTH-NEXT-09는 NULL/NONE/UNSURE와 개인화 의사를 구분한다. 일본주도·산도 및 승인된 시음 설명과 품질을 대조한 후 추천 입력과 캐시 계약을 별도로 결정한다.

## Antigravity 독립 QA

`V21__member_onboarding.sql`, `OnboardingService`, `ActiveMemberFilter`, `PublicRecommendationExamples` 및 프런트 `app/onboarding/page.tsx`를 우선 검토한다. `python3 -B scripts/test_auth_integration.py --e2e`로 무이메일 회원, 단계·버전·다른 회원 증적 거부, 양방향 예시와 0원장 경계를 재현한다. `(cd backend && bash ./gradlew bootJar authE2eClasspath)` 후 `python3 -B deploy/blue-green/test_auth_slots.py`로 슬롯 A에서 저장하고 B에서 재개·체험 완료하는 흐름과 경합을 확인한다. `test_release.py` 및 `test_nginx_slots.py`로 호환 전환·롤백과 구 계약 차단을 확인한다.

320·390·768·1440px Chromium에서 한글·일본어 표시 이름, 키보드 포커스, 충돌 후 입력 보존, 새로고침 복귀, 체험 선택 및 최종 검증 대기를 확인한다. 공유 Impeccable 스킬 4.13.0과 엔진 0.1.34의 context·detect를 사용하며, 기계 검출과 실제 화면을 따로 기록한다. 신규 공개 가입과 최초 지급의 활성화는 AUTH-NEXT-05·06 교차 검증 및 승인 이후 범위다.

최종 검증 API, 상태 복원과 지급 재개는 [AUTH-NEXT-06 Turnstile 및 어뷰징 방어](AUTH-NEXT-06_TURNSTILE.md)를 따른다.
