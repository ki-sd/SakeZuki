# AUTH-NEXT-01 후속 작업과 검증

[승인 정책](AUTH-NEXT-01_POLICY.md) · [상세 설계](AUTH-NEXT-01_DESIGN.md). 이 작업 ID들은 기존 AUTH-01·AUTH-01B·AUTH-02와 구분한다. 각 구현은 별도의 PR로 진행한다. 첫 구현 작업은 **AUTH-NEXT-02**이며 기존 로그인 호환과 출시 기본값을 먼저 확보한다.

## 작업 순서와 완료 기준

| ID / 목적 / 선행 | 변경 예상 / DB·API·UI | 보안·완료·회귀 | 교차 슬롯·독립 QA·복구 |
| --- | --- | --- | --- |
| **AUTH-NEXT-01** 정책과 설계 | Markdown만. DB·API·UI 구현 없음 | 정책 충돌, 미결 사항, 참조와 변경 범위 검증 | Draft 검토 요청. 운영 변경 없음 |
| **AUTH-NEXT-02** 소셜 신규 가입 게이트 / 01 문서 승인·병합 | `auth`, `config`, 로그인·가입 UI. DB 불필요를 우선 검토. 기존 signup API의 정책 거부 추가 | 직접 이메일 가입 차단, 기존 이메일/Google 로그인 성공, 승인 문서 설정 공백·플래그 꺼짐 검증. DEMO 쓰기 제한은 별도 커밋으로 분리 가능 | 두 모드·두 슬롯에서 기본값, 신규 정책 미지원 바이너리 배제와 실패 모드 검증. Antigravity 인증 진입·기존 계정. 새 가입을 닫아 후퇴 |
| **AUTH-NEXT-03** NAVER / 02 | OAuth 설정·UserService·가입 DTO·소셜 버튼. 외부 ID와 선택 이메일 호환에 추가형 DB 가능. 제공자별 콜백 계약 | 모의 코드/프로필, 기존·신규 로그인, ID·이메일 충돌, state·리다이렉트·동의 최소화. 실제 앱 등록과 공식 계약 재확인은 별도 승인 | 양 슬롯 데이터와 세션 교환. Antigravity 모의 흐름·취소 UI. NAVER 경로 비활성 유지 가능 |
| **AUTH-NEXT-03A** 회원 식별 / 03 | V20 선택 이메일·외부 ID 비교, JWT·계정 응답 | 무이메일 가입·회귀 및 교차 슬롯 검증 | [AUTH-NEXT-03A 회원 식별 구조](AUTH-NEXT-03A_MEMBER_IDENTITY.md) |
| **AUTH-NEXT-04** 온보딩·프로필·정적 체험 / 02·03A | 계정·프로필·예시 카탈로그, 가입·마이페이지·온보딩. 단계 API와 추가형 DB | 새 cohort 잔액 0, 단계 위조·재개·본인 계정·공개 읽기 허용, UGC·업로드·실제 추천의 서버 차단, 예시 외부 호출 0·차감 0 | 반대 슬롯 세션으로 기능별 인가, 완료 직후 적용, 비호환 readiness 차단과 호환 롤백 검증. Antigravity 모바일·키보드·중단 복귀. 새 cohort 가입을 닫고 데이터 보존 |
| **AUTH-NEXT-05** 지급분·만료·날짜 한도 / 04 스키마 계약, 시간대·복구 승인 | `credit`, MyBatis, 계정·추천 응답/UI. 지급분·usage·귀속에 추가형 DB/API | 최초 지급 단일성, 기존 최초 발행 보존, 대사, 멱등성, 여러 탭·기기의 마지막 잔액 경합·자정·만료·복구, 한도 소진에 따른 차감 없는 재확인 | 두 JVM이 같은 정책·잔액을 관측. Antigravity MySQL 경합·이행·복구. 지급을 중지하고 호환 릴리스로 복귀 |
| **AUTH-NEXT-06** Turnstile·요청 제한 / 02·04, 지급 계약 05 | 가입·완료 검증, Nginx 정책, 시도 저장과 위젯. DB·API·UI 변경 | 회원/시도/cdata 일치, 토큰 해시·용도 일회성, hostname/action, 동시 재사용·응답 유실·DB 실패·재시도, 합성 제공자 검증. 임계값 승인 | 교차 슬롯 시도 발급·검증·소비, 중복 없는 지급과 secret/정책 일치. Antigravity 실패·회복과 접근성. 지급·신규 가입 중지로 복구 |
| **AUTH-NEXT-07** 계정 연결·해제·복구 / 02·03, 이메일 전환/복구 정책 | `auth`, 계정 UI와 재인증/연결 API. 제공자 키 고유성·감사에 추가형 DB 가능 | 양쪽 재인증, 복수 수단, 마지막 수단과 경합, 충돌 이메일·콜백 목적 보장, 최초 지급 없음 | 구/신 임시 세션과 연결 intent 검증. Antigravity 계정 간 격리. 연결 UI와 신규 변경만 닫고 기존 로그인 유지 |
| **AUTH-NEXT-08** 세션·기기 / 02, 07 | Refresh와 CSRF 경합, V25 family 메타데이터, 세션 목록·폐기, JWT 차단 및 마이페이지 | 결정적 재현, 다중 탭, 본인 세션 소유권, 즉시 폐기, 소셜 해제 롤백과 데이터 보존 | 두 슬롯 V25 기반 전환·롤백. Antigravity 브라우저 및 격리 MySQL QA. [구현과 운영 조건](AUTH-NEXT-08_SESSION_MANAGEMENT.md) |
| **AUTH-NEXT-09** 개인화 추천 / 04, 비용 한계 승인 | 추천/후보 SQL·캐시·선호 반영 UI. 캐시 새 namespace, 필요 시 추가형 DB/API | 비활성·무선호·다른 회원 간 캐시 격리, 품질과 호출량·비용을 기준선과 비교 | 양 캐시 버전 공존. Antigravity 모의 추천·캐시 개인정보. 개인화 적용을 끄고 기록 보존 |
| **AUTH-NEXT-10** 탈퇴·관리자 / 07·08, 보존·재가입 정책 승인 | 상태·폐기·감사·탈퇴 UI/API와 비동기 데이터 정리 DB | 재인증, 동시 삭제·권한 변경, 백업 정책, UGC·원장 보존과 최소 식별자 관리 | 이전 슬롯 상태 해석, 정리 재시도. Antigravity 합성 삭제/복구와 감사 검증. 삭제 시작 기능을 닫고 진행된 작업은 재시도 |
| **AUTH-NEXT-11** 종합 격리 QA와 공개 활성화 검토 / 최소 02–06, 서비스 범위별 07–10 | 기존 CI·QA 도구 활용. 배포 계획과 기록 | 가입·혜택·예산·상태·장애·마이그레이션 종합 검증 후 사용자 승인 요청 | 두 JVM·브라우저·구/신 버전, 롤백 모의. Antigravity 독립 종합 QA. 기존 CI/CD/운영 배포 보류 해제는 별도 승인 |

02–06이 한 브랜치에 들어가는 것을 요구하지 않는다. 중간 병합은 기존 이메일 및 Google 로그인을 보존하고 신규 공개 경로·새 무료 지급 활성화를 분리한다. [05의 V22와 격리 검증 계약](AUTH-NEXT-05_CREDIT_LIFECYCLE.md)을 기준으로 06 어댑터를 연결한다. 실제 최초 지급의 활성화에는 둘 다 필요하다. 07·08의 계정 복구 범위와 서비스 출시 요건은 승인 정책에 맞춰 결정하고, 개인화 AI와 유료화는 신규 회원 기능의 선행조건에서 제외한다.

## 후속 테스트 매트릭스

| 묶음 | 재사용할 근거 | 필수 추가 검증 |
| --- | --- | --- |
| 가입·OAuth·연결 | `AuthServiceTests`, `AuthSecurityTests`, [Chromium 인증](../../frontend/tests/e2e/auth.spec.ts), [슬롯 간 인증](../../deploy/blue-green/test_auth_slots.py) | 신규 이메일 API 직접 호출 거부, 기존 이메일 유지, Google/NAVER 신규·기존, 제공자 ID 이름공간, 충돌·자동 연결 금지, 다른 회원 콜백·재사용·마지막 수단 경합 |
| 진행·체험·Turnstile | [공개 예시 테스트](../../backend/src/test/java/com/sakezuki/backend/auth/PublicExamplesTests.java)와 브라우저 흐름 | 단계 위조·재개·버전 충돌·동의 변경, 두 방향·차감/호출 0, 증적 미충족, 다른 회원/시도 cdata, 잘못된 hostname/action, 토큰/시도 만료·동시 중복, 공급자 응답 유실·DB 커밋 실패와 교차 슬롯 복구 |
| 원장·추천 | [격리 MySQL 크레딧](../../backend/src/test/java/com/sakezuki/backend/auth/CreditMySqlIntegrationTests.java), [공유 생성 예산](../../backend/src/test/java/com/sakezuki/backend/recommend/service/SharedGenerationBudgetMySqlTests.java) | 새 회원 동시 완료와 기존 INITIAL 재지급 금지, 캐시 적중 차감, 동일 키·다른 조건 또는 차감 종류 충돌, 여러 탭·기기의 잔액 경합, 한도 소진과 혼합 잔액에서 승인 없는 예약·차감 0, 자정과 3회 경합, 만료 sweep, 처리 중 만료, 원래 지급분·날짜 복구, 외부 예산 실패와 30일 기록 |
| 세션·교차 슬롯·이행 | [직렬화 테스트](../../backend/src/test/java/com/sakezuki/backend/config/SharedSessionSerializationTests.java), [프론트 인증](../../frontend/tests/auth.test.mjs), [슬롯 간 인증](../../deploy/blue-green/test_auth_slots.py) | 두 탭·두 기기·두 JVM, 동시 로그인/폐기, 키 교체, DB 연결 유실, 제공자 장애, 백필 재실행·기존 예치분·과거 정책 후퇴 차단, 미완료 회원의 활성/롤백 슬롯 권한과 비호환 슬롯 라우팅 차단, 호환 슬롯 롤백 |
| 개인화·UI | 기존 추천 경로와 디자인 공통 컴포넌트, [Impeccable 기준](AUTH-NEXT-01_DESIGN.md#9-impeccable-uiux-설계) | 개인화 opt-out, 공용 캐시 사용자 간 격리, 합성 입력에서 비용·품질 변화, 데스크톱·모바일·태블릿, 키보드·접근성·한일 줄바꿈, Antigravity 독립 검증 |

이 문서에는 구현 후 검증할 계약을 기록한다. 설계의 신규 시나리오는 구현 전이다. 이전 분석에서 **기준 main 동일 tree**의 백엔드 26/26, 프론트 34/34, 동일 main의 [GitHub Actions](https://github.com/ki-sd/SakeZuki/actions/runs/47159848372) 성공을 확인했다. 문서 PR의 CI는 별도 HEAD 결과로 보고한다. 운영 OCI, 실제 제공자, 운영 DB·R2와 시각 구현은 이 작업에서 검증하지 않는다.

AUTH-NEXT-06의 검증 명령과 후속 운영 조건은 [AUTH-NEXT-06 Turnstile 및 어뷰징 방어](AUTH-NEXT-06_TURNSTILE.md)를 참고한다.

[AUTH-NEXT-07 계정 연결·해제 및 복구](AUTH-NEXT-07_ACCOUNT_SECURITY.md)에 V24, 로그인 수단 변경, 독립 QA 및 운영 승인 조건을 기록한다.
