# SakeZuki Portfolio V3 산출물 목록

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af`

## Batch 1

| 파일 | 역할 | 생성 도구 / 상태 |
| --- | --- | --- |
| [SZ-01_system_architecture.mmd](source/SZ-01_system_architecture.mmd) | 시스템 아키텍처 편집 원본 | 고정 SHA에서 재작성 |
| [SZ-01_system_architecture.svg](rendered/svg/SZ-01_system_architecture.svg) | 시스템 아키텍처 벡터 이미지 | Codex Cloud 번들 Mermaid · Chromium |
| [SZ-02_core_domain_erd.dot](source/SZ-02_core_domain_erd.dot) | 핵심 도메인 ERD 편집 원본 | 고정 SHA의 Flyway SQL에서 재작성 |
| [SZ-02_core_domain_erd.svg](rendered/svg/SZ-02_core_domain_erd.svg) | 핵심 도메인 ERD 벡터 이미지 | Graphviz `dot` 2.42.4 |
| [SZ-02_core_domain_erd.png](rendered/png/SZ-02_core_domain_erd.png) | 핵심 도메인 ERD 래스터 이미지 | Graphviz `dot` 2.42.4 · 144 DPI |
| [SZ-01_system_architecture.md](evidence/SZ-01_system_architecture.md) | 요청 방향 근거와 Mermaid 재현 | 구문 검사 · SVG 검수 기록 |
| [SZ-02_core_domain_erd.md](evidence/SZ-02_core_domain_erd.md) | Flyway 제약 대조와 Graphviz 재현 | SQL · SVG · PNG 검수 기록 |
| [README.md](README.md) | 산출물 탐색 | Batch 1 |
| [ARTIFACT_MANIFEST.md](ARTIFACT_MANIFEST.md) | 파일 목록 | Batch 1 |
| [B01.md](reports/B01.md) | 환경, 상태, 검수 및 인계 | Batch 1 |

## Batch 2

| 산출물 | 편집 원본 | SVG · PNG | 생성 도구 |
| --- | --- | --- | --- |
| SZ-03 정상·캐시 | [Mermaid](source/SZ-03_credit_transaction_sequence.mmd) | [SVG](rendered/svg/SZ-03_credit_transaction_sequence.svg) · [PNG](rendered/png/SZ-03_credit_transaction_sequence.png) | Cloud 번들 Mermaid · Chromium |
| SZ-03 파생 재전송·복구 | [Mermaid](source/SZ-03_credit_transaction_exceptions.mmd) | [SVG](rendered/svg/SZ-03_credit_transaction_exceptions.svg) · [PNG](rendered/png/SZ-03_credit_transaction_exceptions.png) | Cloud 번들 Mermaid · Chromium |
| SZ-11 | [Mermaid](source/SZ-11_credit_state_transition.mmd) | [SVG](rendered/svg/SZ-11_credit_state_transition.svg) · [PNG](rendered/png/SZ-11_credit_state_transition.png) | Cloud 번들 Mermaid · Chromium |
| SZ-12 | [DOT](source/SZ-12_credit_domain_erd.dot) | [SVG](rendered/svg/SZ-12_credit_domain_erd.svg) · [PNG](rendered/png/SZ-12_credit_domain_erd.png) | Graphviz `dot` 2.42.4 |

[증빙 SZ-03](evidence/SZ-03_credit_transaction_sequence.md) · [증빙 SZ-11](evidence/SZ-11_credit_state_transition.md) · [증빙 SZ-12](evidence/SZ-12_credit_domain_erd.md) · [B02 보고서](reports/B02.md)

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

[Batch 7 검수표](reports/B07.md) · [SVG 렌더러](source/render_batch07_visuals.py) · [PNG 렌더러](source/render_batch07_png.cjs)

## Master Artifact 목록

| ID | 편집 원본 | SVG | 근거 |
| --- | --- | --- | --- |
| SZ-01 | [system_architecture](source/SZ-01_system_architecture.mmd) | [SVG](rendered/svg/SZ-01_system_architecture.svg) | [증빙](evidence/SZ-01_system_architecture.md) |
| SZ-02 | [core_domain_erd](source/SZ-02_core_domain_erd.dot) | [SVG](rendered/svg/SZ-02_core_domain_erd.svg) | [증빙](evidence/SZ-02_core_domain_erd.md) |
| SZ-03 | [credit_transaction_sequence](source/SZ-03_credit_transaction_sequence.mmd) | [SVG](rendered/svg/SZ-03_credit_transaction_sequence.svg) | [증빙](evidence/SZ-03_credit_transaction_sequence.md) |
| SZ-04 | [db_candidate_recommendation](source/SZ-04_db_candidate_recommendation.mmd) | [SVG](rendered/svg/SZ-04_db_candidate_recommendation.svg) | [증빙](evidence/SZ-04_db_candidate_recommendation.md) |
| SZ-05 | [shared_candidate_cache_personalization](source/SZ-05_shared_candidate_cache_personalization.mmd) | [SVG](rendered/svg/SZ-05_shared_candidate_cache_personalization.svg) | [증빙](evidence/SZ-05_shared_candidate_cache_personalization.md) |
| SZ-06 | [recommendation_snapshot_consistency](source/SZ-06_recommendation_snapshot_consistency.mmd) | [SVG](rendered/svg/SZ-06_recommendation_snapshot_consistency.svg) | [증빙](evidence/SZ-06_recommendation_snapshot_consistency.md) |
| SZ-07 | [image_processing_worker](source/SZ-07_image_processing_worker.mmd) | [SVG](rendered/svg/SZ-07_image_processing_worker.svg) | [증빙](evidence/SZ-07_image_processing_worker.md) |
| SZ-08 | [authentication_refresh_rotation](source/SZ-08_authentication_refresh_rotation.mmd) | [SVG](rendered/svg/SZ-08_authentication_refresh_rotation.svg) | [증빙](evidence/SZ-08_authentication_refresh_rotation.md) |
| SZ-09 | [cicd_blue_green_deployment](source/SZ-09_cicd_blue_green_deployment.mmd) | [SVG](rendered/svg/SZ-09_cicd_blue_green_deployment.svg) | [증빙](evidence/SZ-09_cicd_blue_green_deployment.md) |
| SZ-10 | [approval_gated_database_migration](source/SZ-10_approval_gated_database_migration.mmd) | [SVG](rendered/svg/SZ-10_approval_gated_database_migration.svg) | [증빙](evidence/SZ-10_approval_gated_database_migration.md) |
| SZ-11 | [credit_state_transition](source/SZ-11_credit_state_transition.mmd) | [SVG](rendered/svg/SZ-11_credit_state_transition.svg) | [증빙](evidence/SZ-11_credit_state_transition.md) |
| SZ-12 | [credit_domain_erd](source/SZ-12_credit_domain_erd.dot) | [SVG](rendered/svg/SZ-12_credit_domain_erd.svg) | [증빙](evidence/SZ-12_credit_domain_erd.md) |
| SZ-13 | [historical_cache_performance](source/SZ-13_historical_cache_performance.json) | [SVG](rendered/svg/SZ-13_historical_cache_performance.svg) | [증빙](evidence/SZ-13_historical_cache_performance.md) |
| SZ-14 | [test_qa_evidence_cards](source/SZ-14_test_qa_evidence_cards.json) | [SVG](rendered/svg/SZ-14_test_qa_evidence_cards.svg) | [증빙](evidence/SZ-14_test_qa_evidence_cards.md) |

### Compact 파생본

| Master | 범위 | 원본 | SVG | PNG | 상세본 |
| --- | --- | --- | --- | --- | --- |
| SZ-01 | system architecture | [원본](source/SZ-01_system_architecture_compact.mmd) | [SVG](rendered/svg/SZ-01_system_architecture_compact.svg) | [PNG](rendered/png/SZ-01_system_architecture_compact.png) | [증빙](evidence/SZ-01_system_architecture.md) |
| SZ-03 | credit transaction sequence | [원본](source/SZ-03_credit_transaction_sequence_compact.mmd) | [SVG](rendered/svg/SZ-03_credit_transaction_sequence_compact.svg) | [PNG](rendered/png/SZ-03_credit_transaction_sequence_compact.png) | [증빙](evidence/SZ-03_credit_transaction_sequence.md) |
| SZ-07 | image processing recovery | [원본](source/SZ-07_image_processing_recovery_compact.mmd) | [SVG](rendered/svg/SZ-07_image_processing_recovery_compact.svg) | [PNG](rendered/png/SZ-07_image_processing_recovery_compact.png) | [증빙](evidence/SZ-07_image_processing_recovery.md) |
| SZ-08 | authorization boundaries | [원본](source/SZ-08_authorization_boundaries_compact.mmd) | [SVG](rendered/svg/SZ-08_authorization_boundaries_compact.svg) | [PNG](rendered/png/SZ-08_authorization_boundaries_compact.png) | [증빙](evidence/SZ-08_authorization_boundaries.md) |
| SZ-08 | refresh concurrency | [원본](source/SZ-08_refresh_concurrency_compact.mmd) | [SVG](rendered/svg/SZ-08_refresh_concurrency_compact.svg) | [PNG](rendered/png/SZ-08_refresh_concurrency_compact.png) | [증빙](evidence/SZ-08_refresh_concurrency.md) |
| SZ-12 | credit domain erd | [원본](source/SZ-12_credit_domain_erd_compact.dot) | [SVG](rendered/svg/SZ-12_credit_domain_erd_compact.svg) | [PNG](rendered/png/SZ-12_credit_domain_erd_compact.png) | [증빙](evidence/SZ-12_credit_domain_erd.md) |

SZ-14 Master에 8개 카드의 편집 데이터를 함께 관리한다. 기존 10페이지 구성은 유지한다.

## S4 제작 파일

| 파일 | 역할 |
| --- | --- |
| [PORTFOLIO_CONTENT_KO.md](PORTFOLIO_CONTENT_KO.md) | 10페이지의 복사 문구와 기술 설명 |
| [SLIDE_ASSET_MAP.md](SLIDE_ASSET_MAP.md) | 최종 삽입 이미지, 배치, 대체안 |
| [CANVA_BUILD_GUIDE.md](CANVA_BUILD_GUIDE.md) | 편집 텍스트와 이미지 적용 기준 |
| [INTERVIEW_REFERENCE_MAP.md](INTERVIEW_REFERENCE_MAP.md) | 페이지별 증빙과 면접용 상세본 |
| [UI-01_search_home_1440.png](assets/screens/UI-01_search_home_1440.png) | 1페이지용 기존 격리 캡처 원본 |
| [reports/S4.md](reports/S4.md) | 최종 통합 검수와 범위 |

Master 14개 및 시각 산출물 24종을 유지한다. UI 캡처는 별도 제작 재료다. SZ-02의 원본과 렌더링에는 `[nullable]` 정정을 반영했다. SZ-13의 정정은 증빙에 반영했다.
