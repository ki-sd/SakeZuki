# 슬라이드 산출물 배치

폭은 본문 영역 기준이다. 대체 산출물은 주도식을 교체할 때 사용한다. [전체 24종](ARTIFACT_MANIFEST.md) · [배치 지침](CANVA_BUILD_GUIDE.md)

| 페이지 | Master | 삽입 파일 | 역할과 목적 | 권장 배치 | 선택 이유 | 대체 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | — | [UI-01_search_home_1440.png](assets/screens/UI-01_search_home_1440.png) | 화면 · 검색과 목록을 한 화면에서 확인 | 우측 56% · 상단 검색과 첫 카드 행 중심 | 실제 UI 캡처 | 같은 이미지의 크롭 없는 배치 |
| 2 | SZ-01 | [SZ-01_system_architecture_compact.svg](rendered/svg/SZ-01_system_architecture_compact.svg) · [PNG](rendered/png/SZ-01_system_architecture_compact.png) | 주도식 · 런타임 흐름이 한 눈에 들어오는 Compact | 본문 폭 94% | Compact · 삽입 배율 우선 | [SZ-01_system_architecture.svg](rendered/svg/SZ-01_system_architecture.svg) |
| 3 | SZ-03 | [SZ-03_credit_transaction_sequence_compact.svg](rendered/svg/SZ-03_credit_transaction_sequence_compact.svg) · [PNG](rendered/png/SZ-03_credit_transaction_sequence_compact.png) | 주도식 · 중복·복구 경계까지 읽을 수 있는 Compact | 본문 폭 94% | Compact · 삽입 배율 우선 | [SZ-11_credit_state_transition.svg](rendered/svg/SZ-11_credit_state_transition.svg) |
| 4 | SZ-04 | [SZ-04_db_candidate_recommendation.svg](rendered/svg/SZ-04_db_candidate_recommendation.svg) · [PNG](rendered/png/SZ-04_db_candidate_recommendation.png) | 주도식 · 후보 조회부터 검증까지 연속으로 표시 | 본문 폭 94% | Master · 흐름 또는 수치 보존 | 동일 Master의 PNG |
| 5 | SZ-05 | [SZ-05_shared_candidate_cache_personalization.svg](rendered/svg/SZ-05_shared_candidate_cache_personalization.svg) · [PNG](rendered/png/SZ-05_shared_candidate_cache_personalization.png) | 주도식 · 평가 공유와 개인화 흐름을 표시 | 본문 왼쪽 64% | Master · 흐름 또는 수치 보존 | 동일 Master의 PNG |
| 5 | SZ-13 | [SZ-13_historical_cache_performance.svg](rendered/svg/SZ-13_historical_cache_performance.svg) · [PNG](rendered/png/SZ-13_historical_cache_performance.png) | 보조 · 과거 두 값의 크기를 독립적으로 비교 | 본문 오른쪽 34% · 하단에 관측 범위 표기 | Master · 흐름 또는 수치 보존 | 같은 관측값을 두 줄의 편집 텍스트로 표시 |
| 6 | SZ-06 | [SZ-06_recommendation_snapshot_consistency.svg](rendered/svg/SZ-06_recommendation_snapshot_consistency.svg) · [PNG](rendered/png/SZ-06_recommendation_snapshot_consistency.png) | 주도식 · 캐시 변화 전후 개인 결과를 비교 | 본문 폭 94% | Master · 흐름 또는 수치 보존 | 동일 Master의 PNG |
| 7 | SZ-07 | [SZ-07_image_processing_worker.svg](rendered/svg/SZ-07_image_processing_worker.svg) · [PNG](rendered/png/SZ-07_image_processing_worker.png) | 주도식 · 승인과 공개 경로를 보이는 Master | 본문 폭 94% · 하단 복구 문구 | Master · 흐름 또는 수치 보존 | [SZ-07_image_processing_recovery_compact.svg](rendered/svg/SZ-07_image_processing_recovery_compact.svg) |
| 8 | SZ-08 | [SZ-08_authentication_refresh_rotation.svg](rendered/svg/SZ-08_authentication_refresh_rotation.svg) · [PNG](rendered/png/SZ-08_authentication_refresh_rotation.png) | 주도식 · 로그인·요청 검증·재발급을 연결하는 Master | 본문 폭 94% · 하단 인가 문구 | Master · 흐름 또는 수치 보존 | [SZ-08_refresh_concurrency_compact.svg](rendered/svg/SZ-08_refresh_concurrency_compact.svg) |
| 9 | SZ-09 | [SZ-09_cicd_blue_green_deployment.svg](rendered/svg/SZ-09_cicd_blue_green_deployment.svg) · [PNG](rendered/png/SZ-09_cicd_blue_green_deployment.png) | 주도식 · 검증부터 트래픽 전환까지 한 장에 표시 | 본문 폭 94% | Master · 흐름 또는 수치 보존 | 동일 Master의 PNG |
| 10 | SZ-10 | [SZ-10_approval_gated_database_migration.svg](rendered/svg/SZ-10_approval_gated_database_migration.svg) · [PNG](rendered/png/SZ-10_approval_gated_database_migration.png) | 주도식 · 승인·격리·실패 경계가 세 단계로 보임 | 본문 폭 94% | Master · 흐름 또는 수치 보존 | 동일 Master의 PNG |

UI-01 이미지는 기존 격리 QA의 1440px 캡처 원본을 한 번만 보관한다. 목록에는 화면 비교용 고정 응답을 사용했다. [UI-01 검증 기록](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/docs/development/UI-01_SEARCH_HOME.md)

페이지 2의 SZ-02, 3의 SZ-11·12, 7의 Recovery Compact, 8의 Refresh 및 Authorization Compact는 면접 또는 대체용이다. SZ-14 Master는 면접 자료로 두고 3페이지에 정적 검토 근거 한 줄을 사용한다. [면접 색인](INTERVIEW_REFERENCE_MAP.md)
