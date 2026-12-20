# SZ-11 Credit State Transition 증빙

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af`

[Mermaid 원본](../source/SZ-11_credit_state_transition.mmd) · [SVG](../rendered/svg/SZ-11_credit_state_transition.svg) · [PNG](../rendered/png/SZ-11_credit_state_transition.png)

`CreditMapper.Request.status`는 Java `String`이며 상태 전용 enum은 없다. V5의 `RECOMMEND_REQUEST.status` CHECK, `CreditMapper.reserve / complete / fail` SQL과 서비스가 사용하는 값은 `RESERVED`, `COMPLETED`, `FAILED`, `TIMED_OUT`이다. 원장의 `RESERVE`, `COMMIT`, `REFUND`, `EXPIRE`는 전이 시 발생하는 거래 유형이다. [Mapper] · [Transactions] · [V5]

| 전이 | 주체와 조건 | 계정·지급분 및 원장 | 재전송과 중복 방지 |
| --- | --- | --- | --- |
| 신규 → `RESERVED` | `CreditTransactions.reserve`. 유효한 신규 요청 및 차감 가능 조건을 확인한다. | 유료 예약은 각각 −1, 해당 시 일일 사용량 +1, `RESERVE(-1)`. | 회원·계정 잠금 후 기존 키 검사, `UNIQUE(member_no,idempotency_key)`. 같은 요청이 진행 중이면 409. |
| `RESERVED` → `COMPLETED` | `CreditTransactions.complete`. 요청 잠금 후 `RESERVED` 확인과 조건부 UPDATE. | 추가 차감 0. 스냅샷 갱신과 같은 트랜잭션에서 유료 예약 `COMMIT(0)`. | 같은 키의 유효 스냅샷 재사용. 열람 만료 또는 결과 제거 시 410이며 상태는 그대로다. |
| `RESERVED` → `FAILED` | 요청 처리 서비스가 결과 생성, 검증, 직렬화 또는 확정 오류를 잡아 `refund(..., false)` 호출. | 유료 예약 복원 및 `REFUND`. 일일 제한 예약이면 최초 예약일 사용량 −1. | 이미 종결된 요청은 복구에서 건너뛴다. 기존 키에 409를 반환하고 새 키로 별도 요청을 만들어야 한다. |
| `RESERVED` → `TIMED_OUT` | `CreditMaintenance.recover`가 `refund(..., true)` 호출. 잠금 후 `RESERVED`이며 예약 시각이 기준보다 오래됐는지 재확인한다. | FAILED와 동일한 복원. 기본 예약 제한 10분과 60초 스캔 간격은 서로 다른 값이다. | 늦은 확정은 409. 이미 종결된 요청의 반복 복구는 무효이며 새 요청에는 새 키가 필요하다. |

`complete`와 `refund`는 동일한 잠금 순서를 사용한다. 두 조건부 UPDATE가 모두 `status='RESERVED'`를 요구하므로 한 건만 종결 상태를 쓸 수 있다. 유료 전이에서 원장까지 함께 커밋하며, `UNIQUE(member_no,reference_id,kind)`는 같은 거래 유형의 중복 삽입을 차단한다. 원장 UNIQUE만으로 서로 다른 `COMMIT`과 `REFUND` 간 경쟁을 막는 것은 아니며, 행 잠금과 상태 조건이 그 경쟁을 통제한다. 복구에서 만료된 지급분은 `REFUND`와 `EXPIRE`가 함께 기록되어 가용 잔액 복원 효과가 상쇄된다. 체험·운영자 비차감 예약에도 요청 상태는 적용되지만 유료 원장을 남기지 않는다. [Transactions] · [Mapper] · [GrantMapper] · [V5] · [V22] · [Maintenance] · [Settings]

## 검증과 재현

Cloud 번들 Mermaid(`@oai/artifact-tool` 2.8.184)와 Chromium 156.0.8078.79에서 `stateDiagram` 유형 파싱과 실제 SVG 확인을 통과했다. [B02의 어댑터와 재현 명령](../reports/B02.md#mermaid-및-png-재현)을 사용한다. 신규 진입선과 실제 상태 전이 3개를 확인했고, 주석 연결선은 상태 전이 집계에서 제외했다.

[CreditMySqlIntegrationTests]의 `completionAndRefundRaceHasExactlyOneTerminalOutcome`, `failureAndRestartRecoveryRefundOnlyOnceAndLateCompletionFails`, `generationFailureRefundsAndFailedKeyNeverChargesAgain`, `expiryExcludesPendingUnitsAndAllowsCompletionOrImmediateExpiryOnRefund`를 정적으로 대조했다. 이 작업에서는 해당 테스트를 새로 실행하지 않았다. 회원·지급분 자체의 생명주기와 PG 충전, PASS 본인확인 연동은 도식 범위 밖이다. 배포된 설정과 운영 DB 동작은 실측하지 않았다.

[CreditMySqlIntegrationTests]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/CreditMySqlIntegrationTests.java
[GrantMapper]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/CreditGrantMapper.java
[Maintenance]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/CreditMaintenance.java
[Mapper]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/CreditMapper.java
[Settings]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/application.yaml#L90-L104
[Transactions]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/credit/CreditTransactions.java
[V22]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V22__credit_grants.sql
[V5]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V5__verification_credits_and_history.sql
