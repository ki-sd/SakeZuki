# 면접 참조 색인

슬라이드에 들어가는 주장과 근거의 연결이다. 테스트 실행 범위는 연결된 증빙과 [SZ-14](evidence/SZ-14_test_qa_evidence_cards.md)에서 확인한다.

| 페이지 | 확인할 주장 | 면접에서 열 자료와 증빙 |
| --- | --- | --- |
| 1 | 사케를 검색하고 상품 상세를 확인한 뒤, 음식에 어울리는 사케를 추천받을 수 있습니다. | UI-01의 URL 복원 및 검색 회귀를 설명한다. [UI-01_SEARCH_HOME](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/docs/development/UI-01_SEARCH_HOME.md) · [README](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/README.md) |
| 2 | Nginx가 활성 슬롯으로 요청을 보내고, Spring Boot가 공유 MySQL을 사용합니다. | OCI 드라이버 위치와 카탈로그 ERD를 함께 열어 설명한다. [SZ-01_system_architecture](evidence/SZ-01_system_architecture.md) · [SZ-02_core_domain_erd](evidence/SZ-02_core_domain_erd.md) |
| 3 | 같은 요청 키에는 하나의 예약만 만들고, 실패하거나 만료된 예약은 한 번만 복구합니다. | SZ-11에서 전이 조건을, SZ-12 Compact에서 회원·원장 관계를 설명한다. [SZ-03_credit_transaction_sequence](evidence/SZ-03_credit_transaction_sequence.md) · [SZ-11_credit_state_transition](evidence/SZ-11_credit_state_transition.md) · [SZ-12_credit_domain_erd](evidence/SZ-12_credit_domain_erd.md) |
| 4 | MySQL이 후보를 좁히고, 서버가 모델 평가를 검증한 뒤 실제 카탈로그의 사케를 반환합니다. | 후보 조건과 정미보합 검증 범위는 SZ-04 증빙을 연다. [SZ-04_db_candidate_recommendation](evidence/SZ-04_db_candidate_recommendation.md) |
| 5 | 후보 평가는 공유하고, 최종 순위는 회원 취향을 반영해 계산합니다. | SZ-05의 평가 키·세대·TTL과 SZ-13의 측정 범위를 설명한다. [SZ-05_shared_candidate_cache_personalization](evidence/SZ-05_shared_candidate_cache_personalization.md) · [SZ-13_historical_cache_performance](evidence/SZ-13_historical_cache_performance.md) |
| 6 | 공용 캐시가 바뀌어도 유효기간 안에서는 회원이 받았던 추천 순서와 이유를 다시 볼 수 있습니다. | SZ-06에서 기본 30일 보존, 410 응답, 현재 이미지 투영을 설명한다. [SZ-06_recommendation_snapshot_consistency](evidence/SZ-06_recommendation_snapshot_consistency.md) |
| 7 | 이미지 준비와 공개 승인을 분리하고, 워커가 멈추면 유효한 임대로 작업을 이어갑니다. | Recovery Compact와 장애별 증빙을 열어 일시 오류와 검토 전환을 설명한다. [SZ-07_image_processing_worker](evidence/SZ-07_image_processing_worker.md) · [SZ-07_image_processing_recovery](evidence/SZ-07_image_processing_recovery.md) |
| 8 | Refresh Token을 한 번 쓰고 교체하며, 사용된 토큰이 다시 제출되면 해당 로그인 세션을 폐기합니다. | Refresh Compact와 Authorization Compact로 커밋 순서·가드·인가를 설명한다. [SZ-08_authentication_refresh_rotation](evidence/SZ-08_authentication_refresh_rotation.md) · [SZ-08_refresh_concurrency](evidence/SZ-08_refresh_concurrency.md) · [SZ-08_authorization_boundaries](evidence/SZ-08_authorization_boundaries.md) · [B05](reports/B05.md) |
| 9 | 검증된 릴리스와 이미지 digest를 대조한 뒤 후보 슬롯을 검증하고 트래픽을 전환합니다. | SZ-09에서 발행 조건과 전후 검증, slot 복귀 조건을 설명한다. [SZ-09_cicd_blue_green_deployment](evidence/SZ-09_cicd_blue_green_deployment.md) |
| 10 | 스키마 변경은 격리 리허설과 명시적 승인, 쓰기 중단을 거쳐 전용 Flyway 실행기로 적용합니다. | SZ-10에서 계획 만료, 실행 권한 분리, 호환성 및 복구 범위를 설명한다. [SZ-10_approval_gated_database_migration](evidence/SZ-10_approval_gated_database_migration.md) |
