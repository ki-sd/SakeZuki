# SZ-12 Credit Domain ERD 증빙

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af`

[DOT 원본](../source/SZ-12_credit_domain_erd.dot) · [SVG](../rendered/svg/SZ-12_credit_domain_erd.svg) · [PNG](../rendered/png/SZ-12_credit_domain_erd.png)

## 물리적 관계

FK를 가진 행의 부모 수와 부모 한 행에 대응하는 자식 수다. MySQL 제약이 허용하는 카디널리티를 사용했다.

| 부모 → 자식 | FK 및 NULL 허용 | 부모 수 | 자식 수 | DDL |
| --- | --- | --- | --- | --- |
| `MEMBER → CREDIT_ACCOUNT` | `member_no`가 PK 겸 FK | 1 | 0..1 | V5 |
| `MEMBER → RECOMMEND_REQUEST` | `member_no` NOT NULL | 1 | 0..* | V5 |
| `MEMBER → CREDIT_LEDGER` | `member_no` NOT NULL | 1 | 0..* | V5 |
| `CREDIT_ACCOUNT → CREDIT_GRANT` | `member_no` NOT NULL, 삭제 CASCADE | 1 | 0..* | V22 |
| `CREDIT_ACCOUNT → CREDIT_DAILY_USAGE` | `member_no` NOT NULL, 복합 PK의 일부, 삭제 CASCADE | 1 | 0..* | V22 |
| `CREDIT_ACCOUNT → CREDIT_RECONCILIATION` | `member_no`가 PK 겸 FK, 삭제 CASCADE | 1 | 0..1 | V22 |
| `CREDIT_GRANT → RECOMMEND_REQUEST` | `(member_no, credit_grant_id) → (member_no, id)`. `credit_grant_id`만 NULL 허용 | 0..1 | 0..* | V22 |
| `CREDIT_GRANT → CREDIT_LEDGER` | `(member_no, credit_grant_id) → (member_no, id)`. `credit_grant_id`만 NULL 허용 | 0..1 | 0..* | V22 |

[V3]은 회원 PK `no`를 정의한다. V1–V29의 관련 CREATE/ALTER를 검토했고, 도식의 크레딧 관계는 [V5]와 [V22]에서 정의된다. 회원의 수명주기 식별 및 탈퇴 처리 변경은 [V27]에 있다.

## 제약조건과 SQL 대응

- `RECOMMEND_REQUEST` PK는 `id`다. `UNIQUE(member_no,idempotency_key)`는 회원별 키를 강제한다. 상태 CHECK는 네 값을 허용한다. V22에서 `debit_category`와 `debit_cost`를 둘 다 NULL 또는 허용 범주와 양의 비용 조합으로 제한하며, `credit_service_date`에 값이 있으면 `credit_grant_id`가 필요하다. 서비스 유료 추천 비용은 1이다. 개인 추천 결과·이력은 같은 행의 nullable `result_snapshot`과 완료·만료 시각을 사용한다. [V5] · [V22] · [Mapper] · [Transactions] · [Account]
- `CREDIT_LEDGER`의 PK는 `id`이며 `UNIQUE(member_no,reference_id,kind)`를 둔다. `reference_id`는 NOT NULL 문자열이다. 요청 거래에는 UUID, 최초 지급에는 `INITIAL`, 지급분 만료나 탈퇴 정리에는 `GRANT:<id>`를 쓴다. 점선은 요청 거래에서만 사용하는 `member_no`와 `reference_id = request.id`의 논리 조인이다. Mapper는 개인 이력에서 `kind='COMMIT'`를 추가로 한정한다. 지급분 연결은 점선과 별개인 실제 복합 FK다. [V5] · [V22] · [Mapper] · [Transactions]
- `CREDIT_GRANT` PK는 `id`이며 `UNIQUE(member_no,id)`가 복합 FK의 참조 대상이다. `UNIQUE(member_no,source,reference_id)`도 정의한다. CHECK는 `issued_amount ≥ 0`, `0 ≤ remaining ≤ issued_amount`와 지급 범주·만료·일일 제한의 조합을 제한한다. `LEGACY`는 만료 없음·일일 제한 없음, `ONBOARDING_FREE`는 발급 뒤 만료·일일 제한 적용이다. [V22] · [GrantMapper]
- `CREDIT_ACCOUNT.balance`는 NOT NULL 및 0 이상이다. `CREDIT_DAILY_USAGE`는 `(member_no,service_date)` PK와 `daily_limit > 0`, `0 ≤ used ≤ daily_limit` CHECK를 가진다. `CREDIT_RECONCILIATION.baseline_ledger_id`는 이후 원장 합산의 정수 기준점이며 물리적 FK가 아니다. `CreditTransactions.reconciled`는 계정 잔액을 지급분 잔액 합계 및 기준점 이후 원장 합계에 대조한다. 예약·확정·복구는 같은 Spring 트랜잭션에서 관련 변경을 원자적으로 묶는다. [V5] · [V22] · [Transactions] · [GrantMapper]
- V1의 `RECOMMEND_FOOD / RECOMMEND_SAKE`와 V29의 `RECOMMEND_CANDIDATE_EVALUATION`은 공용 추천 캐시의 근거이며 개인 추천 이력이 아니다. 개인 스냅샷에 대한 물리적 FK가 없는 공유 캐시, 회원 부속 테이블, 비핵심 컬럼 및 인덱스는 그림에서 생략했다. [V1] · [V29] · [RecommendMapper] · [Cache]

## 검증과 재현

Graphviz `dot` 2.42.4와 DejaVu Sans를 사용했다. 저장소 루트에서 실행한다.

```sh
cd docs/portfolio/v3
dot -Tsvg source/SZ-12_credit_domain_erd.dot -o rendered/svg/SZ-12_credit_domain_erd.svg
dot -Gdpi=144 -Tpng source/SZ-12_credit_domain_erd.dot -o rendered/png/SZ-12_credit_domain_erd.png
```

Chromium에서 SVG를 직접 열었다. 엔티티 7개, 물리 관계 8개와 논리 관계 1개, 영어 레이블 및 FK 끝점의 판독성을 점검했다. [CreditMySqlIntegrationTests]의 `requestInsertFailureRollsBackGrantAndDailyUsage`, `concurrentLastCreditCannotOverspendAndRetriesAreIdempotent`, `resultAndLedgerRollbackTogetherThenRecoveryIsSafe`를 해당 SQL과 대조했다. 이번 작업은 정적 DDL 대조와 렌더링 검증으로 수행했다. 애플리케이션 테스트 재실행, MySQL에 마이그레이션을 적용한 실측, 운영 DB는 검증 범위에 포함되지 않았다.

[Account]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/AccountController.java
[Cache]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/recommend/service/CandidateEvaluationCache.java
[CreditMySqlIntegrationTests]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/CreditMySqlIntegrationTests.java
[GrantMapper]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/CreditGrantMapper.java
[Mapper]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/CreditMapper.java
[RecommendMapper]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/mapper/recommend/RecommendMapper.xml
[Transactions]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/CreditTransactions.java
[V1]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V1__initial_schema.sql
[V22]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V22__credit_grants.sql
[V27]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V27__withdrawal_cleanup.sql
[V29]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V29__recommend_candidate_evaluation.sql
[V3]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V3__add_member_tables.sql
[V5]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V5__verification_credits_and_history.sql
