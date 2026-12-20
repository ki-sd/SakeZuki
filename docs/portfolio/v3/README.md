# SakeZuki Portfolio V3

## Batch 1

기술 기준은 [`717f164e4ed5aeb936d743a1268698dde084e1af`](https://github.com/ki-sd/SakeZuki/tree/717f164e4ed5aeb936d743a1268698dde084e1af)이다. SZ-01은 브라우저 진입점부터 애플리케이션, 외부 연동, 배포까지의 경로를 보여 준다. SZ-02는 카탈로그와 추천 프로필, 카탈로그별 출처 식별자의 관계를 보여 준다.

| 산출물 | 편집 원본 | 렌더링 | 코드 근거와 재현 |
| --- | --- | --- | --- |
| SZ-01 System Architecture | [Mermaid](source/SZ-01_system_architecture.mmd) | [SVG](rendered/svg/SZ-01_system_architecture.svg) | [SZ-01 증빙](evidence/SZ-01_system_architecture.md) |
| SZ-02 Core Domain ERD | [Graphviz DOT](source/SZ-02_core_domain_erd.dot) | [SVG](rendered/svg/SZ-02_core_domain_erd.svg) · [PNG](rendered/png/SZ-02_core_domain_erd.png) | [SZ-02 증빙](evidence/SZ-02_core_domain_erd.md) |

운영 상태를 실측하지 않았으므로 SZ-01의 외부 연동은 설정과 요청 조건을 충족할 때의 경로로 읽는다. 세부 파일은 [산출물 목록](ARTIFACT_MANIFEST.md), 복구 범위와 검수 결과는 [Batch 1 보고서](reports/B01.md)에 있다.

## Batch 2

신규 추천의 크레딧 예약·확정·복구와 개인 기록 재사용을 다룬다. 세 산출물은 위와 동일한 기술 기준 SHA를 사용한다.

| 산출물 | 편집 원본 | 렌더링 | 코드 근거와 재현 |
| --- | --- | --- | --- |
| SZ-03 Credit Transaction Sequence | [정상·캐시](source/SZ-03_credit_transaction_sequence.mmd) · [재전송·복구](source/SZ-03_credit_transaction_exceptions.mmd) | [정상 SVG](rendered/svg/SZ-03_credit_transaction_sequence.svg) · [복구 SVG](rendered/svg/SZ-03_credit_transaction_exceptions.svg) | [SZ-03 증빙](evidence/SZ-03_credit_transaction_sequence.md) |
| SZ-11 Credit State Transition | [Mermaid](source/SZ-11_credit_state_transition.mmd) | [SVG](rendered/svg/SZ-11_credit_state_transition.svg) | [SZ-11 증빙](evidence/SZ-11_credit_state_transition.md) |
| SZ-12 Credit Domain ERD | [Graphviz DOT](source/SZ-12_credit_domain_erd.dot) | [SVG](rendered/svg/SZ-12_credit_domain_erd.svg) | [SZ-12 증빙](evidence/SZ-12_credit_domain_erd.md) |

PNG는 [산출물 목록](ARTIFACT_MANIFEST.md), 검수 및 기술 범위는 [Batch 2 보고서](reports/B02.md)에 있다.

## Batch 3

| 산출물 | 원본 및 렌더링 | 구현 근거 |
| --- | --- | --- |
| SZ-04 DB Candidate Recommendation Pipeline | [Mermaid](source/SZ-04_db_candidate_recommendation.mmd) · [SVG](rendered/svg/SZ-04_db_candidate_recommendation.svg) · [PNG](rendered/png/SZ-04_db_candidate_recommendation.png) | [증빙](evidence/SZ-04_db_candidate_recommendation.md) |
| SZ-05 Shared Candidate Cache & Personalization | [Mermaid](source/SZ-05_shared_candidate_cache_personalization.mmd) · [SVG](rendered/svg/SZ-05_shared_candidate_cache_personalization.svg) · [PNG](rendered/png/SZ-05_shared_candidate_cache_personalization.png) | [증빙](evidence/SZ-05_shared_candidate_cache_personalization.md) |
| SZ-06 Recommendation Snapshot Consistency | [Mermaid](source/SZ-06_recommendation_snapshot_consistency.mmd) · [SVG](rendered/svg/SZ-06_recommendation_snapshot_consistency.svg) · [PNG](rendered/png/SZ-06_recommendation_snapshot_consistency.png) | [증빙](evidence/SZ-06_recommendation_snapshot_consistency.md) |

[Batch 3 검수 및 재현 보고서](reports/B03.md)

## Batch 4 · 이미지 처리와 장애 복구

7페이지 주도식은 사용자 첨부가 승인 작업을 거쳐 공개되는 흐름을 보여 준다. 보조 도식은 업로드 뒤 멈춘 워커와 작업을 재선점한 워커를 비교한다. [B04 보고서](reports/B04.md)에 검증 범위를 기록했다.

| SZ-07 | 원본 | 벡터 | 래스터 | 코드와 재현 |
| --- | --- | --- | --- | --- |
| Image Processing Worker Pipeline | [Mermaid](source/SZ-07_image_processing_worker.mmd) | [SVG](rendered/svg/SZ-07_image_processing_worker.svg) | [PNG](rendered/png/SZ-07_image_processing_worker.png) | [증빙](evidence/SZ-07_image_processing_worker.md) |
| Approval Job Recovery · 보조 | [Mermaid](source/SZ-07_image_processing_recovery.mmd) | [SVG](rendered/svg/SZ-07_image_processing_recovery.svg) | [PNG](rendered/png/SZ-07_image_processing_recovery.png) | [증빙](evidence/SZ-07_image_processing_recovery.md) |

## Batch 5 · SZ-08 Authentication & Refresh Token Rotation

8페이지 주도식은 로그인부터 재발급까지, 보조 도식은 같은 토큰의 경쟁과 자원별 접근 권한을 다룬다. [B05 검수표](reports/B05.md)에 적용 범위를 기록했다.

| 도식 | 편집 원본 | SVG | PNG | 기술 증빙 |
| --- | --- | --- | --- | --- |
| Authentication & Refresh Token Rotation | [Mermaid](source/SZ-08_authentication_refresh_rotation.mmd) | [SVG](rendered/svg/SZ-08_authentication_refresh_rotation.svg) | [PNG](rendered/png/SZ-08_authentication_refresh_rotation.png) | [증빙](evidence/SZ-08_authentication_refresh_rotation.md) |
| Concurrent Refresh & Reuse · 보조 | [Mermaid](source/SZ-08_refresh_concurrency.mmd) | [SVG](rendered/svg/SZ-08_refresh_concurrency.svg) | [PNG](rendered/png/SZ-08_refresh_concurrency.png) | [증빙](evidence/SZ-08_refresh_concurrency.md) |
| Authorization Boundaries · 보조 | [Mermaid](source/SZ-08_authorization_boundaries.mmd) | [SVG](rendered/svg/SZ-08_authorization_boundaries.svg) | [PNG](rendered/png/SZ-08_authorization_boundaries.png) | [증빙](evidence/SZ-08_authorization_boundaries.md) |

## Batch 6 · 배포와 스키마 변경

[검수 보고서](reports/B06.md) · 같은 migration tree의 일반 전환과 승인 후 점검 모드에서 진행하는 DB 변경을 구분한다.

| 산출물 | 원본 | SVG | PNG | 근거와 재현 |
| --- | --- | --- | --- | --- |
| SZ-09 CI/CD & Blue/Green Deployment | [Mermaid](source/SZ-09_cicd_blue_green_deployment.mmd) | [SVG](rendered/svg/SZ-09_cicd_blue_green_deployment.svg) | [PNG](rendered/png/SZ-09_cicd_blue_green_deployment.png) | [증빙](evidence/SZ-09_cicd_blue_green_deployment.md) |
| SZ-10 Approval-Gated Database Migration | [Mermaid](source/SZ-10_approval_gated_database_migration.mmd) | [SVG](rendered/svg/SZ-10_approval_gated_database_migration.svg) | [PNG](rendered/png/SZ-10_approval_gated_database_migration.png) | [증빙](evidence/SZ-10_approval_gated_database_migration.md) |

## Batch 7 · 역사적 성능과 검증 근거

| 신규 핵심 산출물 | 데이터 | SVG | PNG | 증빙 |
| --- | --- | --- | --- | --- |
| SZ-13 Historical Cache Performance | [JSON](source/SZ-13_historical_cache_performance.json) | [SVG](rendered/svg/SZ-13_historical_cache_performance.svg) | [PNG](rendered/png/SZ-13_historical_cache_performance.png) | [증빙](evidence/SZ-13_historical_cache_performance.md) |
| SZ-14 Test & QA Evidence Cards | [JSON](source/SZ-14_test_qa_evidence_cards.json) | [SVG](rendered/svg/SZ-14_test_qa_evidence_cards.svg) | [PNG](rendered/png/SZ-14_test_qa_evidence_cards.png) | [증빙](evidence/SZ-14_test_qa_evidence_cards.md) |

[Batch 7 검수표](reports/B07.md) · [Master 및 Compact 목록](ARTIFACT_MANIFEST.md#master-artifact-목록)

## S4 · 최종 제작 패키지

[한국어 슬라이드 문구](PORTFOLIO_CONTENT_KO.md) · [10페이지 산출물 배치](SLIDE_ASSET_MAP.md) · [Canva 제작 가이드](CANVA_BUILD_GUIDE.md) · [면접 참조 색인](INTERVIEW_REFERENCE_MAP.md) · [S4 통합 검수](reports/S4.md)

제작에 필요한 원본은 이 디렉터리에 있다. 배치표의 파일을 사용하고 상세 기술은 증빙과 면접 색인에서 확인한다.
