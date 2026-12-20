# SakeZuki Portfolio V3 · 한국어 콘텐츠 명세

기술 기준 `717f164e4ed5aeb936d743a1268698dde084e1af`. 각 페이지의 **Canva 복사 문구**는 제목, 핵심 문장, 본문과 선택한 하단 캡션 순이다. 나머지는 제작·면접 참조용이다. [시각 지침](CANVA_BUILD_GUIDE.md)

## 01 · SakeZuki | 사케 탐색과 음식 페어링

### Canva 복사 문구

> **SakeZuki | 사케 탐색과 음식 페어링**
>
> 사케를 검색하고 상품 상세를 확인한 뒤, 음식에 어울리는 사케를 추천받을 수 있습니다.
>
> 검색 · 종류 필터로 사케 찾아보기
>
> 페어링 · 무료 예시로 조합 살펴보기
>
> 회원 추천 · 음식에 어울리는 사케 찾기
>
> UI-01 격리 화면 · 목록 데이터 예시

### 제작·면접 참고

- **문제** 검색 결과와 추천 결과가 서로 다른 제품 데이터에 기대면 실제 상품을 찾기 어렵다.
- **설계** 검색 홈과 상품 상세를 카탈로그에 연결하고, 무료 추천 예시와 회원 추천을 서로 다른 경로로 제공한다.
- **결정** 검색 조건을 URL에 남겨 새로고침과 상세 화면에서 돌아올 때 복원한다.
- **근거** UI-01에서 기존 경로 호환과 목록·검색·상세 진입을 격리 검증했다.
- **삽입 이미지** [UI-01_search_home_1440.png](assets/screens/UI-01_search_home_1440.png)
- **배치** 우측 56% · 상단 검색과 첫 카드 행 중심
- **면접** UI-01의 URL 복원 및 검색 회귀를 설명한다. [UI-01_SEARCH_HOME](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/docs/development/UI-01_SEARCH_HOME.md) · [README](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/README.md)
- **주의** 이미지는 기존 UI-01 격리 캡처다. 현재 운영 화면·상품 이미지 보급률·회원 기능 활성의 근거로 사용하지 않는다.

## 02 · 시스템 아키텍처 | 하나의 진입점

### Canva 복사 문구

> **시스템 아키텍처 | 하나의 진입점**
>
> Nginx가 활성 슬롯으로 요청을 보내고, Spring Boot가 공유 MySQL을 사용합니다.
>
> Next.js · 탐색과 추천 화면
>
> Spring Boot · API와 배경 작업
>
> MySQL · 카탈로그와 공유 세션

### 제작·면접 참고

- **문제** 화면 요청, API, 배경 작업과 외부 연동의 경계를 설명해야 한다.
- **설계** Next.js는 화면을 제공하고 Spring Boot는 API와 워커를 처리한다. Nginx는 활성 upstream을 선택한다.
- **결정** 카탈로그·세션의 공유 저장 경계와 옵션별 외부 호출을 구분한다.
- **근거** SZ-01에서 라우팅, 공유 DB 및 구성에 따른 연동 경로를 코드·설정과 대조했다.
- **삽입 이미지** [SZ-01_system_architecture_compact.svg](rendered/svg/SZ-01_system_architecture_compact.svg) · [PNG](rendered/png/SZ-01_system_architecture_compact.png)
- **배치** 본문 폭 94%
- **면접** OCI 드라이버 위치와 카탈로그 ERD를 함께 열어 설명한다. [SZ-01_system_architecture](evidence/SZ-01_system_architecture.md) · [SZ-02_core_domain_erd](evidence/SZ-02_core_domain_erd.md)
- **주의** 외부 서비스는 해당 설정과 경로의 구현 범위에서 설명한다.

## 03 · 크레딧 | 예약에서 복구까지

### Canva 복사 문구

> **크레딧 | 예약에서 복구까지**
>
> 같은 요청 키에는 하나의 예약만 만들고, 실패하거나 만료된 예약은 한 번만 복구합니다.
>
> 예약 · 크레딧 차감과 요청 키 기록
>
> 완료 · 개인 스냅샷 저장 및 추가 차감 0
>
> 복구 · 실패나 만료 시 남은 예약을 한 번만 환불
>
> 근거 · 동일 키 경쟁 및 재시작 복구 테스트 코드 검토

### 제작·면접 참고

- **문제** 중복 요청이나 처리 중단으로 잔액이 이중 차감되거나 중복 복구될 수 있다.
- **설계** 회원·계정 잠금과 회원별 요청 키로 예약한다. 추천 생성 후 별도 트랜잭션에서 결과를 확정한다.
- **결정** Gemini 호출은 크레딧 트랜잭션 밖에서 수행하고, 완료와 복구는 RESERVED 조건을 공유한다.
- **근거** 동일 키 경쟁과 재시작 복구 사례를 정적 검토했다. SZ-14 크레딧 카드에 구체적인 근거가 있다.
- **삽입 이미지** [SZ-03_credit_transaction_sequence_compact.svg](rendered/svg/SZ-03_credit_transaction_sequence_compact.svg) · [PNG](rendered/png/SZ-03_credit_transaction_sequence_compact.png)
- **배치** 본문 폭 94%
- **면접** SZ-11에서 전이 조건을, SZ-12 Compact에서 회원·원장 관계를 설명한다. [SZ-03_credit_transaction_sequence](evidence/SZ-03_credit_transaction_sequence.md) · [SZ-11_credit_state_transition](evidence/SZ-11_credit_state_transition.md) · [SZ-12_credit_domain_erd](evidence/SZ-12_credit_domain_erd.md)
- **주의** 확정된 결과는 유효기간 안에서 다시 볼 수 있다. 신규 요청의 캐시 적중 여부는 차감 기준을 바꾸지 않는다.

## 04 · DB 후보 기반 추천

### Canva 복사 문구

> **DB 후보 기반 추천**
>
> MySQL이 후보를 좁히고, 서버가 모델 평가를 검증한 뒤 실제 카탈로그의 사케를 반환합니다.
>
> DB · 카탈로그 후보 최대 40개 선택
>
> 모델 · 후보에 대한 페어링 평가
>
> 서버 · 후보와 평가를 확인해 사케 3개 반환

### 제작·면접 참고

- **문제** 생성 모델이 후보 밖 상품을 제안하면 실제 상품 상세와 연결되지 않는다.
- **설계** 음식 조건을 구조화해 MySQL 후보를 조회하고 후보 평가를 요청한다. 서버는 후보 ID와 평가 형식을 검사한다.
- **결정** 후보 집합과 평가 결과의 허용 범위를 서버에서 통제한다.
- **근거** 잘못된 후보 평가가 게시되지 않고 예약이 복구되는 테스트 코드를 검토했다.
- **삽입 이미지** [SZ-04_db_candidate_recommendation.svg](rendered/svg/SZ-04_db_candidate_recommendation.svg) · [PNG](rendered/png/SZ-04_db_candidate_recommendation.png)
- **배치** 본문 폭 94%
- **면접** 후보 조건과 정미보합 검증 범위는 SZ-04 증빙을 연다. [SZ-04_db_candidate_recommendation](evidence/SZ-04_db_candidate_recommendation.md)
- **주의** 최대 후보 수와 정상 결과 수의 의미를 구분한다. 추천 품질의 비교 실험으로 해석하지 않는다.

## 05 · 공용 후보 캐시와 개인화

### Canva 복사 문구

> **공용 후보 캐시와 개인화**
>
> 후보 평가는 공유하고, 최종 순위는 회원 취향을 반영해 계산합니다.
>
> 재사용 · 같은 조건의 후보 평가 공유
>
> 개인화 · 평가 등급을 유지하며 회원별 순위 조정
>
> 과거 동일 요청 관측 · 미스 31,449 ms / 히트 89 ms

### 제작·면접 참고

- **문제** 회원마다 동일한 모델 평가를 다시 수행하면 호출이 늘고, 최종 순위를 공유하면 개인화가 약해진다.
- **설계** 평가 캐시 적중 시 공용 평가를 재사용하고 회원별 순위를 구성한다. 미스 시 가드 안에서 재조회한다.
- **결정** 평가 세대와 카탈로그 지문으로 캐시 게시를 보호하고 취향 보정은 평가 등급 안에서 적용한다.
- **근거** 만료 세대의 덮어쓰기와 등급 유지 테스트를 정적으로 확인했다. SZ-13은 별도 과거 관측값이다.
- **삽입 이미지** [SZ-05_shared_candidate_cache_personalization.svg](rendered/svg/SZ-05_shared_candidate_cache_personalization.svg) · [PNG](rendered/png/SZ-05_shared_candidate_cache_personalization.png) / [SZ-13_historical_cache_performance.svg](rendered/svg/SZ-13_historical_cache_performance.svg) · [PNG](rendered/png/SZ-13_historical_cache_performance.png)
- **배치** 본문 왼쪽 64% / 본문 오른쪽 34% · 하단에 관측 범위 표기
- **면접** SZ-05의 평가 키·세대·TTL과 SZ-13의 측정 범위를 설명한다. [SZ-05_shared_candidate_cache_personalization](evidence/SZ-05_shared_candidate_cache_personalization.md) · [SZ-13_historical_cache_performance](evidence/SZ-13_historical_cache_performance.md)
- **주의** 과거 두 관측값을 현행 후보 캐시 성능, 평균, p95 또는 SLA로 일반화하지 않는다.

## 06 · 추천 결과 스냅샷 일관성

### Canva 복사 문구

> **추천 결과 스냅샷 일관성**
>
> 공용 캐시가 바뀌어도 유효기간 안에서는 회원이 받았던 추천 순서와 이유를 다시 볼 수 있습니다.
>
> 처음 · 추천 순서와 이유를 개인 기록으로 저장
>
> 다시 열기 · 소유권과 유효기간 확인
>
> 표시 · 관리 이미지는 현재 공개 상태 반영

### 제작·면접 참고

- **문제** 공유 데이터를 다시 읽어 개인 이력을 만들면 이미 받은 결과가 달라질 수 있다.
- **설계** 완료 시 개인 스냅샷을 저장하고, 조회 시 회원 소유권과 유효기간을 검사한다. 관리 이미지는 현재 표시 조건을 적용한다.
- **결정** 공용 평가와 개인 응답의 보존 범위를 분리한다.
- **근거** 캐시 갱신 후에도 유료 스냅샷을 보존하는 테스트 코드를 검토했다.
- **삽입 이미지** [SZ-06_recommendation_snapshot_consistency.svg](rendered/svg/SZ-06_recommendation_snapshot_consistency.svg) · [PNG](rendered/png/SZ-06_recommendation_snapshot_consistency.png)
- **배치** 본문 폭 94%
- **면접** SZ-06에서 기본 30일 보존, 410 응답, 현재 이미지 투영을 설명한다. [SZ-06_recommendation_snapshot_consistency](evidence/SZ-06_recommendation_snapshot_consistency.md)
- **주의** 이미지까지 영구 고정된다고 표현하지 않는다.

## 07 · 이미지 승인 워커 | 중단 후 재개

### Canva 복사 문구

> **이미지 승인 워커 | 중단 후 재개**
>
> 이미지 준비와 공개 승인을 분리하고, 워커가 멈추면 유효한 임대로 작업을 이어갑니다.
>
> 검증 · 비공개 스테이징에서 전달 객체 준비
>
> 공개 · 권리와 대표 연결 재확인 후 승인
>
> 복구 · 임대 만료 후 재선점, 이전 세대 완료 차단

### 제작·면접 참고

- **문제** 저장소 복사 중 프로세스가 종료되거나 이전 워커가 늦게 완료할 수 있다.
- **설계** 스테이징을 검증하고 R2에 복사한 뒤 DB 승인과 대표 연결을 확정한다. 세대·임대로 늦은 갱신을 차단한다.
- **결정** 외부 복사와 DB 갱신을 분리하고 재시도 시 기존 객체를 검증한다.
- **근거** 변경된 세대 이후 이전 워커의 쓰기를 차단하는 테스트를 정적으로 확인했다. Batch 4 문서 독립 QA는 별도 근거다.
- **삽입 이미지** [SZ-07_image_processing_worker.svg](rendered/svg/SZ-07_image_processing_worker.svg) · [PNG](rendered/png/SZ-07_image_processing_worker.png)
- **배치** 본문 폭 94% · 하단 복구 문구
- **면접** Recovery Compact와 장애별 증빙을 열어 일시 오류와 검토 전환을 설명한다. [SZ-07_image_processing_worker](evidence/SZ-07_image_processing_worker.md) · [SZ-07_image_processing_recovery](evidence/SZ-07_image_processing_recovery.md)
- **주의** 처리 완료와 현재 공개 가능 여부를 구분한다. 외부 작업의 단일 실행을 보장하지 않는다.

## 08 · 인증 | Refresh Token Rotation

### Canva 복사 문구

> **인증 | Refresh Token Rotation**
>
> Refresh Token을 한 번 쓰고 교체하며, 사용된 토큰이 다시 제출되면 해당 로그인 세션을 폐기합니다.
>
> Rotate · 이전 토큰 사용 처리와 새 해시 저장
>
> Reuse · 같은 로그인 세션 폐기
>
> Authorize · 보호 자원의 역할과 소유권 확인

### 제작·면접 참고

- **문제** 동시 재발급과 이미 사용한 토큰의 재제출을 서버에서 일관되게 처리해야 한다.
- **설계** Refresh Token은 HttpOnly 쿠키로 받고 서버는 해시를 저장한다. 잠금 안에서 사용 표시와 새 해시 등록을 처리한다.
- **결정** API에서 JWT와 회원·세션을 확인하고, 보호 자원은 역할과 소유권을 추가 검사한다.
- **근거** B05의 기존 프런트엔드 모의 실행 27건과 DB 경쟁 테스트의 정적 검토를 구분했다.
- **삽입 이미지** [SZ-08_authentication_refresh_rotation.svg](rendered/svg/SZ-08_authentication_refresh_rotation.svg) · [PNG](rendered/png/SZ-08_authentication_refresh_rotation.png)
- **배치** 본문 폭 94% · 하단 인가 문구
- **면접** Refresh Compact와 Authorization Compact로 커밋 순서·가드·인가를 설명한다. [SZ-08_authentication_refresh_rotation](evidence/SZ-08_authentication_refresh_rotation.md) · [SZ-08_refresh_concurrency](evidence/SZ-08_refresh_concurrency.md) · [SZ-08_authorization_boundaries](evidence/SZ-08_authorization_boundaries.md) · [B05](reports/B05.md)
- **주의** 모의 테스트를 실제 다중 탭 또는 운영 OAuth 검증으로 표현하지 않는다.

## 09 · CI/CD | Blue/Green 전환

### Canva 복사 문구

> **CI/CD | Blue/Green 전환**
>
> 검증된 릴리스와 이미지 digest를 대조한 뒤 후보 슬롯을 검증하고 트래픽을 전환합니다.
>
> 검증 · 릴리스 커밋과 이미지 digest 대조
>
> 전환 · 비활성 슬롯 기동 후 Nginx 경로 변경
>
> 복구 · 전환 후 검사 실패 시 기존 경로 복구 시도

### 제작·면접 참고

- **문제** 검증한 커밋과 실행 이미지가 다르거나 후보가 준비되기 전에 트래픽이 이동할 수 있다.
- **설계** Actions에서 이미지와 릴리스 정보를 발행한다. Jenkins가 이를 대조하고 OCI 드라이버가 후보를 기동해 Nginx를 전환한다.
- **결정** 공유 DB의 migration tree가 같은 일반 배포에서 전환 후 검증 실패 시 이전 경로 복구를 시도한다.
- **근거** Batch 6 HEAD의 CI에서 격리 Nginx 전환과 공유 인증을 포함한 verify가 성공했다.
- **삽입 이미지** [SZ-09_cicd_blue_green_deployment.svg](rendered/svg/SZ-09_cicd_blue_green_deployment.svg) · [PNG](rendered/png/SZ-09_cicd_blue_green_deployment.png)
- **배치** 본문 폭 94%
- **면접** SZ-09에서 발행 조건과 전후 검증, slot 복귀 조건을 설명한다. [SZ-09_cicd_blue_green_deployment](evidence/SZ-09_cicd_blue_green_deployment.md)
- **주의** 실제 운영 무중단이나 모든 요청의 성공을 보장하는 표현을 피한다.

## 10 · 승인형 DB Migration

### Canva 복사 문구

> **승인형 DB Migration**
>
> 스키마 변경은 격리 리허설과 명시적 승인, 쓰기 중단을 거쳐 전용 Flyway 실행기로 적용합니다.
>
> 승인 · 변경 계획과 격리 리허설 확인
>
> 적용 · 쓰기 차단·최종 백업 후 전용 실행
>
> 실패 · 점검 모드에서 이력 확인과 운영자 복구 판단

### 제작·면접 참고

- **문제** 공유 DB에서 앱 기동과 DDL이 함께 진행되면 장애 시 복구 판단이 어려워진다.
- **설계** 변경 계획을 리허설한 뒤 승인과 기준선을 재검사한다. 최종 백업 후 전용 실행기가 변경하고, 검증을 마친 후보만 기동한다.
- **결정** 앱은 마이그레이션을 검증만 한다. DDL이 부분 반영될 수 있어 실패 시 이전 슬롯 자동 복귀를 막는다.
- **근거** Batch 6 HEAD의 격리 DB 실행기 CI에서 V25→V29와 런타임 DDL 거부를 검증했다.
- **삽입 이미지** [SZ-10_approval_gated_database_migration.svg](rendered/svg/SZ-10_approval_gated_database_migration.svg) · [PNG](rendered/png/SZ-10_approval_gated_database_migration.png)
- **배치** 본문 폭 94%
- **면접** SZ-10에서 계획 만료, 실행 권한 분리, 호환성 및 복구 범위를 설명한다. [SZ-10_approval_gated_database_migration](evidence/SZ-10_approval_gated_database_migration.md)
- **주의** 운영 GRANT 검증·자동 DB 롤백·무손실 복구를 주장하지 않는다.
