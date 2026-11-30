# 개발 로드맵

우선순위는 작업 순서 제안이다. PARTIALLY READY는 일부 환경 제약을 기록한 상태다. PLANNED는 착수 전, BLOCKED는 명시된 조건 대기, IN_REVIEW는 PR 검토 중이다. DONE과 운영 적용을 별도로 기록한다. 연결된 Issue/PR가 없는 작업은 미등록이다.

| ID / 우선순위 | 작업·상태 | 선행·완료 기준 | Issue/PR·운영 |
| --- | --- | --- | --- |
| DEV-01 / P0 | Cloud 개발 기준선 · PARTIALLY READY | Cloud 복원·검증 결과 및 Docker 빌드 제약을 [기준선 기록](CLOUD_SETUP.md#dev-01-cloud-기준선)에 보관. 컨테이너 HTTP/HTTPS는 GitHub Actions 결과 참조 | DEV-01 문서 변경 · 해당 없음 |
| IMG-01 / P1 | 외부 이미지 장애 및 출처·권리 · BLOCKED | 저장소 분석 완료. 승인된 접속 환경에서 원본 응답과 이용 조건 확인. 권리 불명확 자료는 운영 복제 보류 | [조사 기록](IMG-01_IMAGE_SOURCES.md) · 미적용 |
| IMG-02 / P1 | 신규 상품 식별자 매핑 · 구현 병합 | 합성 입력으로 dry-run 구현·검증. 실제 링크·상품 변형 및 이용 범위 확인 대기 | [IMG-02 계약](IMG-02_PRODUCT_MAPPING.md) · 미적용 |
| IMG-03A / P1 | 이미지 검증·변환·Object Storage · DONE | IMG-02 의존. 합성 이미지·모의 HTTP/S3 검증 | [이미지 저장 계약](IMG-03A_IMAGE_STORAGE.md) · 미적용 |
| IMG-03A-IT / P1 | Windows 개발 버킷 R2 스모크 · DONE | 핵심 검증 완료. 읽기 전용 권한 미실행, 테스트 객체 정리 미확인 | [검증 기록](IMG-03A_IT_R2_SMOKE.md) · 개발 버킷 |
| IMG-03B-1 / P1 | 카탈로그 출처·레거시 호환성 · DONE | 출처 FK, backfill, Tools 경계 | [전환 기록](IMG-03B-1_CATALOG_SOURCES.md) · 미적용 |
| IMG-03B-2 / P1 | Tools·Backend 공통 이미지 처리 모듈 · DONE | IMG-03B-1 이후. Gradle·Docker 호환 검증 | [모듈 기록](IMG-03B-2_IMAGE_CORE.md) · 미적용 |
| IMG-03B-3 / P1 | 이미지 자산 메타데이터·Backend 이미지 제공 · DONE | V10 자산·권리, 검증 저장 및 공개 제공 | [이미지 자산](IMG-03B-3_IMAGE_ASSETS.md) · 미적용 |
| IMG-03C / P1 | 1 계획 · DONE (#25) / 2A WebP 입력 · IN_REVIEW / 2B 실행·재개 / 3 통합·운영 / IT · PLANNED | V10 WebP 원본 MIME 및 신뢰 승인 원장 선행 | [IMG-03C-2A WebP 입력](IMG-03C-2A_WEBP_INPUT_COMPATIBILITY.md) |
