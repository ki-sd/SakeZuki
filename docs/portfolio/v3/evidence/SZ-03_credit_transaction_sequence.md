# SZ-03 Credit Transaction Sequence 증빙

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af`

- 정상·캐시 경로 [Mermaid](../source/SZ-03_credit_transaction_sequence.mmd) · [SVG](../rendered/svg/SZ-03_credit_transaction_sequence.svg) · [PNG](../rendered/png/SZ-03_credit_transaction_sequence.png)
- 재전송·복구 경로 [Mermaid](../source/SZ-03_credit_transaction_exceptions.mmd) · [SVG](../rendered/svg/SZ-03_credit_transaction_exceptions.svg) · [PNG](../rendered/png/SZ-03_credit_transaction_exceptions.png)

## 실행 순서와 경계

| 도식 | 구현 대응 |
| --- | --- |
| Client → API → Paid request service | `RecommendController.foodRecommend / sakeRecommend`는 JWT의 회원 번호, 입력, `Idempotency-Key`와 선택적 차감 범주·비용을 전달한다. `PaidRecommendationService.recommend`는 UUID를 검증하고 소문자로 저장한다. `RecommendationCondition.of`는 추천 종류와 정규화 입력(음식명 trim 또는 양의 제품 번호)에서 요청 해시를 계산한다. [Controller] · [Paid] · [Condition] |
| TX 1 · Reserve | 별도 Spring 빈 `CreditTransactions.reserve`의 `@Transactional` 경계다. MyBatis는 `MEMBER` → 해당 시 `CREDIT_ACCOUNT` 순서로 `SELECT … FOR UPDATE` 후 `(member_no, idempotency_key)`를 조회한다. 신규 유료 요청은 지급분과 계정의 잔액을 각각 1 차감한다. 계정 UPDATE는 음수 잔액을 거부하며, 일일 제한 지급분은 한도 내 사용량을 추가한다. 요청 `RESERVED`와 원장 `RESERVE(-1)`도 같은 트랜잭션에 저장한다. 수혜 범주 또는 비용 재확인이 필요한 요청과 잔액 부족은 예약을 완료하지 않는다. [Transactions] · [Mapper] · [GrantMapper] · [V5] · [V22] |
| 캐시와 Gemini | `PaidRecommendationService.recommend`에는 트랜잭션 어노테이션이 없다. 예약이 반환된 뒤 `RecommendServiceImpl.foodRecommendList / sakeRecommendList`가 `RecommendMapper.xml`의 공용 결과를 조회한다. 후보 경로가 활성화된 음식→사케 요청은 `CandidateRecommendationService.recommend`가 V29 캐시를 조회해 제품 지문이 유효한 후보 3개 이상을 재사용한다. 생성 가드 내부 재조회에서도 적중하면 Gemini를 생략한다. 미적중 시 방향별로 Gemini 출력, 카탈로그 후보와 일관성을 검증하고 공유 결과를 저장한 뒤 개인 스냅샷을 직렬화한다. 캐시 적중이어도 신규 유료 요청의 예약은 그대로 정산된다. [Recommend] · [RecommendMapper] · [Candidate] · [Cache] · [Gemini] · [V1] · [V29] |
| 생성 동시성 | `GenerationGuard.generate`는 로컬 `ReentrantLock` 또는 Blue/Green 설정의 `SharedGenerationBudget`을 사용한다. 공유 방식은 MySQL 연결 수준 named lock을 생성 중 보유하며 예산 갱신에는 autocommit을 요구한다. Gemini 호출은 예약·확정·복구의 행 잠금 및 크레딧 트랜잭션 밖에 있다. [Guard] · [SharedGuard] · [NamedLock] |
| TX 2 · Complete | `CreditTransactions.complete`는 회원 → 해당 시 계정 → 요청을 잠그고 `RESERVED`를 요구한다. 조건부 UPDATE로 `COMPLETED`, 스냅샷, 완료·만료 시각을 저장하고 같은 트랜잭션에서 원장 `COMMIT(0)`을 남긴다. 차감은 TX 1에서 완료됐으므로 확정 시 잔액을 다시 줄이지 않는다. 현재 이미지 투영은 확정 이후 실행된다. [Paid] · [Transactions] · [Mapper] |
| Recovery TX · 실패 | 추천 처리·검증·직렬화 또는 확정에서 런타임 예외가 나면 `PaidRecommendationService`가 `refund(..., false)`를 호출하고 원래 예외를 다시 던진다. 복구 자체가 실패하면 원래 예외에 suppressed 예외가 붙고 미정산 예약은 이후 스케줄러의 대상이 될 수 있다. 예약 이전 입력·자격 오류와 확정 이후 이미지 투영은 이 catch의 범위 밖이다. [Paid] · [Transactions] |
| Recovery TX · 타임아웃 | `CreditMaintenance.recover`는 기본 10분보다 오래된 `RESERVED`를 조회한다. 예약 복구 스캔은 60초 fixed delay이며 조회당 최대 100건이다. 건별 `refund(..., true)`에 들어가 잠금 후 상태와 나이를 재검사한다. 두 복구 경로 모두 유료 예약의 원 지급분, 잔액, 해당 시 원래 서비스 일자의 사용량을 복원한다. 이미 만료된 지급분은 같은 트랜잭션에서 `REFUND` 후 동일 금액을 `EXPIRE`한다. [Maintenance] · [Settings] · [Mapper] · [GrantMapper] · [Transactions] |

## 재전송과 무료 열람

- 같은 회원·키의 기존 행은 종류, 입력 해시, 차감 승인 범주와 비용이 일치해야 한다. 조건 불일치 또는 `RESERVED`는 HTTP 409다. 열람 가능한 `COMPLETED`는 저장 결과를 재사용한다. 만료됐거나 스냅샷이 없으면 410이다. `FAILED`와 `TIMED_OUT`은 409이며 새 추천에는 새 키가 필요하다. 기존 키의 재전송에서 예약 소유권이 새로 생기거나 차감이 반복되지 않는다. [Paid] · [Transactions] · [Mapper]
- 브라우저의 `paid`는 진행 중인 동일 입력 호출을 합치고 세션 저장소에 UUID와 승인 조건을 보존한다. 응답 유실이나 진행 중 응답처럼 확정이 불명확하면 키를 유지하고, 실패가 확정된 409 응답에서는 키를 제거해 다음 명시적 시도가 새 키를 쓰게 한다. HTTP 클라이언트의 120초 타임아웃과 서버 복구의 기본 10분은 별도다. [Client]
- `AccountController.history / detail / match`는 인증 회원의 열람 가능한 완료 스냅샷을 조회한다. 기본 보존은 30일이며 기록 조회에는 차감과 Gemini 호출이 없다. 만료 정리는 입력과 결과를 지우고, 멱등성 키와 상태는 보존한다. 스냅샷 제품 정보를 유지하면서 응답의 이미지는 현재 공개 투영을 적용한다. [Account] · [Mapper] · [Settings] · [Maintenance]

## 검증과 재현

Cloud 번들 Mermaid(`@oai/artifact-tool` 2.8.184)와 Chromium 156.0.8078.79를 사용했다. [B02의 어댑터와 재현 명령](../reports/B02.md#mermaid-및-png-재현)에서 두 `sequence` 도식을 다시 만들 수 있다. 파싱, 실제 SVG 열기, 영어 레이블 및 화살표 방향과 경계, 고정 SHA의 정적 대조를 통과했다.

[CreditMySqlIntegrationTests] 코드에서 `concurrentSameKeyHasExactlyOneReservationOwner`, `concurrentLastCreditCannotOverspendAndRetriesAreIdempotent`, `cachedRecommendationChargesOnceSnapshotsAndSurvivesCacheChange`, `invalidCandidateEvaluationRefundsAndDoesNotPublish`, `resultAndLedgerRollbackTogetherThenRecoveryIsSafe`, `duplicateLookupUsesOwnedNewestUnexpiredSnapshotWithoutCharging`가 확인하는 계약을 읽었다. [SharedGenerationBudgetMySqlTests]는 Blue/Green 공용 생성 예산·락을 검증하는 테스트다. 이 작업에서 해당 애플리케이션 테스트를 새로 실행하거나 과거 결과를 Batch 2 실행 결과로 인용하지 않았다.

정상 주도식은 유료 추천에 집중한다. 체험·운영자 예외와 탈퇴한 회원의 스냅샷 저장 제한은 코드로 확인했으며 도식에서는 생략했다. 생성 내부의 방향별 프롬프트, 세부 순위 선정·이미지 투영 구현, 프런트엔드 재시도 UI는 증빙에서만 설명했다. 운영 DB, 실제 Gemini 요청, 운영 설정은 실측하지 않았다.

[Account]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/AccountController.java
[Cache]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/recommend/service/CandidateEvaluationCache.java
[Candidate]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/recommend/service/CandidateRecommendationService.java
[Condition]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/recommend/RecommendationCondition.java
[Controller]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/recommend/controller/RecommendController.java
[CreditMySqlIntegrationTests]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/CreditMySqlIntegrationTests.java
[Gemini]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/recommend/service/GeminiRecommendServiceImpl.java
[GrantMapper]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/CreditGrantMapper.java
[Guard]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/recommend/service/GenerationGuard.java
[Maintenance]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/CreditMaintenance.java
[Mapper]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/CreditMapper.java
[NamedLock]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/config/MysqlNamedLock.java
[Paid]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/PaidRecommendationService.java
[Recommend]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/recommend/service/RecommendServiceImpl.java
[RecommendMapper]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/mapper/recommend/RecommendMapper.xml
[Settings]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/application.yaml#L90-L104
[SharedGenerationBudgetMySqlTests]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/recommend/service/SharedGenerationBudgetMySqlTests.java
[SharedGuard]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/recommend/service/SharedGenerationBudget.java
[Transactions]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/CreditTransactions.java
[V1]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V1__initial_schema.sql
[V22]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V22__credit_grants.sql
[V29]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V29__recommend_candidate_evaluation.sql
[V5]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V5__verification_credits_and_history.sql
[Client]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/frontend/app/api/recommend.ts#L26-L63
