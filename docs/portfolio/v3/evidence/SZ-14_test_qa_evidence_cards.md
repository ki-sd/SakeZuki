# SZ-14 Test & QA Evidence Cards

[데이터](../source/SZ-14_test_qa_evidence_cards.json) · [SVG](../rendered/svg/SZ-14_test_qa_evidence_cards.svg) · [PNG](../rendered/png/SZ-14_test_qa_evidence_cards.png)

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af`. 카드 전체를 Master로 제공한다. 세부 근거와 한계는 아래에서 확인할 수 있다.

| 기술 및 Master | 위험 | 검증과 범위 | 구체적인 근거 |
| --- | --- | --- | --- |
| Credit idempotency · SZ-03 · SZ-11 · SZ-12 | Duplicate reservation or double refund | Static review · PASS. MySQL test code reviewed | [concurrentSameKeyHasExactlyOneReservationOwner](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/CreditMySqlIntegrationTests.java) · [failureAndRestartRecoveryRefundOnlyOnceAndLateCompletionFails](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/CreditMySqlIntegrationTests.java) |
| Candidate validation · SZ-04 | Malformed evaluation is published | Static review · PASS. Candidate and payment test code reviewed | [malformedEvaluationsAreRejected](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/recommend/service/CandidateRankerTests.java) · [invalidCandidateEvaluationRefundsAndDoesNotPublish](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/CreditMySqlIntegrationTests.java) |
| Cache & personalization · SZ-05 | Stale writes or ranking across grades | Static review · PASS. Cache and ranker test code reviewed | [expiredGenerationNeverOverwritesAnotherSlotsPublishedEvaluation](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/recommend/service/CandidateEvaluationCacheMySqlTests.java) · [gradeAndUnknownTasteProtectBasePositions](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/recommend/service/CandidateRankerTests.java) |
| Snapshot consistency · SZ-06 | Shared cache refresh changes paid history | Static review · PASS. History test code reviewed | [candidateCacheSharesEvaluationAndPreservesPaidSnapshotsAcrossRefresh](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/CreditMySqlIntegrationTests.java) |
| Image job recovery · SZ-07 | Late worker creates delivery intent | Independent QA · PASS. Docs QA + static test review | [lateStagingReadCannotCreateDeliveryIntentAfterNewWorkerClaims](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/ugc/UgcMySqlTests.java) |
| Refresh & authorization · SZ-08 | Duplicate refresh or stale client request | Mock run · PASS + static review. Mocked client + DB code review | [401 retries a protected request once with the original generation](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/frontend/tests/auth.test.mjs) · [concurrentRotationCommitsReplayRevocationUnderMySqlRepeatableRead](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/AuthMySqlIntegrationTests.java) · [oauthOrCookieSessionCannotAuthenticateProtectedApi](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/AuthSecurityTests.java) |
| Blue / Green cutover · SZ-09 | Candidate or shared auth fails at switch | CI #87 · PASS. CI fixtures on Batch 6 head | [Nginx cutover and recovery](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/test_nginx_slots.py) · [Shared auth across slots](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/test_auth_slots.py) |
| Migration isolation · SZ-10 | Runtime DDL or invalid migration inputs | CI #87 · PASS. Isolated MySQL on Batch 6 head | [Runtime DDL denial and V25 to V29 migration](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/test_migration_driver_mysql.py) |

- **정적 검토**는 Batch 2~5 증빙의 테스트 및 코드 대조 결과다. 테스트 실행 성공을 뜻하지 않는다. [B02](../reports/B02.md) · [B03](../reports/B03.md) · [B04](../reports/B04.md) · [B05](../reports/B05.md)
- **실행**은 B05가 고정 SHA에서 모의 전송으로 실행한 프런트엔드 테스트 결과다. 서버 MySQL 테스트 근거는 정적이다. [B05](../reports/B05.md)
- **독립 QA**는 Batch 5 작업 지시에서 사용자가 확인한 Batch 4 문서 독립 QA PASS를 인용했다. 위 이미지 테스트 메서드는 별도의 정적 근거다. [PR #85](https://github.com/ki-sd/SakeZuki/pull/85)
- **CI**는 Batch 6 HEAD `e4c5a379744bb86b671a18616007f530dc196157`의 verify와 Migration 검증 잡 최종 성공을 확인한 결과다. Git 비교에서 관련 배포·테스트 경로가 고정 기술 SHA와 일치했다. 적용 범위는 격리 환경이다. [CI 실행](https://github.com/ki-sd/SakeZuki/actions/runs/50590834916) · [B06](../reports/B06.md)

## 재현

docs/portfolio/v3에서 실행한다. Python 표준 라이브러리로 SVG를 만들고 기존 Cloud Playwright와 Chromium으로 PNG를 캡처한다.

```bash
python3 source/render_batch07_visuals.py
export NODE_PATH=/opt/codex/runtimes/codex-primary-runtime/dependencies/node/node_modules
node source/render_batch07_png.cjs
```
