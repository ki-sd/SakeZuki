# AUTH-NEXT-11 통합 검증 및 공개 활성화 준비

시작 기준 원격 main은 **601a0ef48c92fd8439ba78c0d7276c744b68886b**다. 열린 PR은 없었다. PR #63의 HEAD **fed71b768c050ee55cae1ceae71a4ab616433723**와 병합 기준의 Git tree가 동일함을 확인했다. Antigravity 결론은 사용자 제공 기준 P0/P1/P2 0건, P3 1건, 코드 병합 READY, 운영 활성화 BLOCKED다. [병합 PR](https://github.com/ki-sd/SakeZuki/pull/63) · [PR #63 CI](https://github.com/ki-sd/SakeZuki/actions/runs/49101686496) · [병합 main CI](https://github.com/ki-sd/SakeZuki/actions/runs/49107074031)

| 구분 | 판정 |
| --- | --- |
| 코드 통합 검증 | **PASS** (합성·격리 범위) |
| 코드 병합 | **READY** (검증 문서와 격리 하네스) |
| 실제 Gemini 품질 검증 | **NOT RUN** (비교 워크시트 준비) |
| 운영 마이그레이션 | **BLOCKED** (운영 대사, 백업·복원, 호환 슬롯 승인 필요) |
| 신규 추천 기능 활성화 | **BLOCKED** (실제 추천 품질·비용과 외부 전송·공용 캐시 감사 승인 필요) |
| 공개 서비스 활성화 | **BLOCKED** (회원 정책·실제 Provider 설정·복구·기능별 승인 필요) |

## 검토 범위와 증거

| 기능 | 검증 |
| --- | --- |
| 가입·인증·세션 (#45–#48, #50–#52) | 가입 모드·온보딩·Google/NAVER 연결·Turnstile, CSRF와 refresh family 회전·폐기, 다중 슬롯·로그아웃은 기존 인증 MySQL·Chromium·Blue/Green 증거를 재사용했다. 실제 소셜 등록·Turnstile 운영 hostname·브라우저는 별도 검증 대상이다. |
| 크레딧·추천 (#49, #53, #63) | 지급·멱등성·과거 스냅샷·30일 무료 재열람과 마이페이지/이용 내역은 기존 CI를 재사용했다. 신규 HIT/MISS의 공용 평가와 회원별 과금, 미등록 입력의 차감 전 차단, 평가 실패·예약 만료 복구와 늦은 확정 차단은 직접 검증했다. |
| 탈퇴·관리자 (#58–#60), UGC 권리 (#61–#62) | 응답 유실과 세션 폐기, 관리자 인가·물리 삭제 및 권리 철회는 기존 CI를 재사용했다. 이번에는 재인증 목적 분리·DB 롤백, 스크럽과 정산 순서·응답 유실, 동일 소셜 식별자의 회원별 혜택 기한과 두 탈퇴 순서를 표적으로 실행했다. |

PR #63 CI는 백엔드 단위 87건, MySQL 통합 217건, Tools 통합 33건, Chromium 89건, Linux/ARM64·Windows 검증, Blue/Green 및 V29 복구 리허설을 통과했다. 독립 Blue/Green 표적 21건은 사용자 제공 증거다. [CI 로그](https://github.com/ki-sd/SakeZuki/actions/runs/49101686496) · [08 세션](AUTH-NEXT-08_SESSION_MANAGEMENT.md) · [09 개인화](AUTH-NEXT-09_PERSONALIZED_RECOMMENDATION.md) · [10B 생명주기](AUTH-NEXT-10_MEMBER_LIFECYCLE.md) · [10D 화면](AUTH-NEXT-10_MEMBER_LIFECYCLE_UI.md)

| 직접 수행 | 결과 |
| --- | --- |
| Gradle test의 CandidateRankerTests | 31건 PASS. 대표 음식군, OFF/SWEET/DRY, 한·두 자리 보정, 적합도 등급·근거, 입력과 구조화 응답 검증. |
| 격리 MySQL authIntegrationTest 표적 | 7건 PASS. AccountSecurityMySqlTests의 withdrawalProofIsScopedAndRollbackLeavesEveryFamilyAndTheIntentUsable, WithdrawalMySqlTests의 scrubsBeforeSettlementAndPreservesReceiptAcrossPhysicalDeletionAndLostObjectResponse 및 aSharedNaverIdentityRetainsEachPaidMembersIndependentDeadline 양 순서, CreditMySqlIntegrationTests의 candidateCacheSharesEvaluationAndPreservesPaidSnapshotsAcrossRefresh, invalidCandidateEvaluationRefundsAndDoesNotPublish, failureAndRestartRecoveryRefundOnlyOnceAndLateCompletionFails. |
| 합성 음식 입력 Java 표적 확인 | 독립 QA 보고 5개 표현에서 400, 지원 표현 6개와 소금·타레 분리 확인. |
| UGC 격리 복구 리허설 | 병합 main의 자동 Worker와 수동 재시도 경합을 확인하고, Worker 기동 전 합성 작업의 재시도 시각을 뒤로 미뤄 수동 요청만 작업을 다시 대기열에 넣도록 보완했다. |
| python3 -B scripts/test_ugc_image_stops.py | 4건 PASS. 합성 권리 중단 번들의 최신성·해시·형식과 복원 계약 검증. |

## 결함과 후속 제품 개선

- **P0/P1/P2**는 위 검증 범위에서 0건 관찰했다.
- **P3 1건**. getCandidateFacts()와 getCandidateDisplays() 사이에 카탈로그가 수정되면 추천 근거와 표시 필드의 읽기 시점이 다를 수 있다. 한 SQL로 최종 후보의 검증 지문과 표시를 조회하는 안을 우선한다. 대안은 최종 읽기만 짧은 읽기 전용 트랜잭션으로 묶어 같은 스냅샷에서 지문을 재검증하는 것이다. Gemini 호출은 트랜잭션 밖에 둔다. 합성 상품을 두 읽기 사이에 변경하는 표적 테스트를 후속에 둔다. 운영 활성화 전 조치 또는 예외 승인 여부를 정한다. [관련 코드](../../backend/src/main/java/com/sakezuki/backend/recommend/service/CandidateRecommendationService.java)
- **어휘**. 소금으로 구운 닭꼬치, 크림소스를 곁들인 연어구이, 고추장 양념 삼겹살, 방어회, 유자 폰즈를 곁들인 방어회는 현재 모두 400이다. 승인된 어종·소스·동의어와 조사·활용을 명시적으로 확장한다. 입력 전체가 등록된 식재료·조리법·소스로 해석될 때만 전송한다. 소금/타레, 회/구이, 폰즈 유무의 키는 구분하고, 야키토리 소금과 동의 표현은 같은 키로 합친다. 어휘 의미가 바뀌면 namespace 버전을 검토한다. 미등록 표현에는 구체적 예시를 안내한다. 자유 문장 해석과 레거시 우회는 개선 범위에서 제외했다.
- **이유**. 고정 이유 코드는 근거를 확인하기 쉽고, 같은 코드에서 문형이 반복될 수 있다. 실제 블라인드 평가 후 조리법·양념·근거 종류에 맞는 어순을 조금 늘리고 결과 안의 반복을 줄인다. 근거가 부족하면 일반 페어링 제안을 유지한다. 별도 Gemini 호출과 제품 고유 맛·향 추정은 후속안의 전제가 아니다. [신규 추천 계약](RECOMMEND-NEXT-01B_CANDIDATE_RANKING.md)

## 개인정보와 실제 평가

신규 공용 키는 정제된 음식·조리·양념과 버전으로 구성된다. 회원·취향·기록은 유료 요청·개인 스냅샷에 분리되며 공급자에게는 허용된 음식 문구와 카탈로그 분류·수치만 넘긴다. 신규 공용 payload는 자유 분석 이유를 버린다. 서비스의 명시적 로그는 개수·소요 시간을 기록한다. 운영 프록시·관찰·JDBC와 공급자에서의 본문·오류 기록 및 보존 정책은 활성화 전 확인한다.

기존 RECOMMEND_SAKE의 food/reason, RECOMMEND_FOOD의 name/reason은 자유 문구를 보유할 수 있다. 회원 요청의 input_value/result_snapshot은 탈퇴 스크럽에서 NULL 처리되고 정산 후 요청을 삭제한다. 기존 공용 캐시 감사에서는 승인된 격리 복원본과 합성 데이터로 식별정보 탐지·표적 정리를 검증한다. 승인된 역할만 원문을 보며 증적에는 행 번호와 분류만 남긴다. 정상 공용 캐시·기존 회원 기록을 대조한 뒤 표적 정리하고 승인된 목록의 백업 복원 후 재적용을 시험한다. 운영 데이터 감사와 삭제는 미실행이다. [10C 탈퇴·복구 계약](AUTH-NEXT-10_WITHDRAWAL_CLEANUP.md) · [백업·복구 런북](../operations/UGC_BACKUP_RECOVERY_RUNBOOK.md)

워크시트에는 일본·한국·서양·복합 조리의 합성 입력 16개, 레거시·신규 OFF·SWEET/DRY 한·두 자리·근거 부족 블라인드 비교, 비용·토큰·p50/p95·오류율·HIT/MISS와 전체 응답/엔진 구분을 담았다. PR #63의 모의 HIT p50 16.2ms/p95 59.0ms, 유료 MISS 216ms는 모의 수치다. [승인 후 실제 Gemini 비교 워크시트](../qa/AUTH-NEXT-11_GEMINI_EVALUATION.md)

## 운영 V25→V29 전환 체크리스트

1. **코드 병합과 이미지 준비**. 병합 SHA·필수 CI·발행 Artifact/ARM64 digest를 확인한다. 이미지 발행·전달과 운영 트래픽 전환을 따로 승인한다. 운영 V25는 문서상 기준이며 작업 중 운영에 접속하지 않았다.
2. **마이그레이션 승인**. 운영자가 실제 기준선과 두 슬롯을 대조한 뒤 DB/객체 백업을 격리 복원한다. 전용 migrator, 별도 런타임 계정과 TLS, 독립 탈퇴 HMAC 및 역할별 R2 자격증명, 제한된 복구 번들 보관을 검증한다. 승인된 점검창에 모든 쓰기·예약·Worker를 배수하고 백업의 최신성을 확인한다.
3. **수동 확대와 대사**. V26 회원 상태·감사·접수 → V27 스크럽·혜택·복구 → V28 제보 이미지·권리 → V29 공용 평가 순으로 적용한다. Flyway 이력, 기존 회원·세션·크레딧·추천 기록·공용 캐시·제보·권리를 대조한다. Jenkins는 migration tree 변경을 기존대로 차단한다. 부분 적용 시 쓰기를 막아 전진 복구 또는 승인된 복원으로 처리한다.
4. **복원 후 재삭제**. 탈퇴 v2 및 이미지 중단 번들의 최신성·체크섬을 독립적으로 확인한다. 삭제 대상 계정을 우선 차단하고 탈퇴·권리 중단과 승인된 캐시 정리를 격리 복원본에 재적용한다. 정리 완료·혜택 기한·공개 객체를 대조한다. 최신성 증명이 없는 복원본은 공개하지 않는다.
5. **스모크와 롤백**. 기능 OFF 상태로 HTTPS·readiness·기존 로그인/갱신/로그아웃·잔액·추천 재열람·카탈로그·제보를 합성 계정으로 검증한다. 두 슬롯의 recommendationContract, 가입·인증·정리 정책 및 migration tree를 확인한다. V25 슬롯은 V29 롤백 후보에서 제외한다. V29에서 검증된 호환 슬롯만 전환 대상으로 두며 DB 역마이그레이션을 전제하지 않는다.
6. **기능별 활성화와 비상 중단**. 정리 Worker와 독립 HMAC/R2·복구를 먼저 승인한 뒤 새 탈퇴 접수를 별도로 연다. 추천 엔진·개인화는 실제 품질·비용 및 개인정보 승인 후 양 슬롯에 같은 기준으로 전환한다. 장애 시 신규 추천·접수·공개 가입 플래그를 먼저 닫는다. 이미 접수된 탈퇴 정리는 Worker로 계속 처리한다.
7. **공개 가입 승인**. 실제 OAuth·Turnstile, 정책·약관·보존·최초 혜택, NAVER 전용·정지 회원의 재인증 보조 절차, 운영 책임자와 비상 중단 조건을 검증한 뒤 공개 가입을 연다.

[Blue/Green 런북](../operations/JENKINS_BLUE_GREEN.md) · [기존 V25 최초 전환](../operations/OCI_FIRST_CUTOVER.md) · [운영 기준선](../operations/OCI_CICD_RUNTIME.md) · [UGC 권리·문구 조건](UGC-NEXT-01C_IMAGE_REVIEW_UI.md)

## 변경·우선순위·독립 QA

변경은 이 보고서, Gemini 워크시트, HANDOFF 링크와 격리 UGC 복구 하네스의 재시도 순서다. 병합 main CI의 실패는 앱 Worker를 먼저 시작한 후 같은 RETRYABLE_FAILURE 작업에 수동 재시도를 보내는 동안 자동 선점이 가능한 시험 경합에서 발생했다. 제품 코드의 기존 409 계약을 유지한다. 우선순위는 ① 외부 전송·보존 및 격리 복원/재삭제 절차 승인 ② 실제 Gemini 비교 승인과 음식 수용 범위·설명 품질 검증 ③ P3 단일 조회 검증 ④ 별도 승인된 V29 운영 전환, 기능 활성화, 공개 가입 순이다.

Antigravity는 Draft PR의 실제 base/head와 CI를 먼저 확인하고 재사용 증거와 직접 수행 결과를 분리한다. 입력의 공용 캐시/로그 노출, 모의 실패 후 차감 복구, 동일 공용 평가에서 회원별 결과 보존, 워터마크·권리·혜택 대사를 우선 검토한다. P3 및 음식·설명 개선의 병합 영향과 공개 활성화 영향은 구별한다. [독립 QA 기준](../qa/README.md)
