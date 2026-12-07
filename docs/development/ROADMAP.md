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
| IMG-03C / P1 | 1 계획 · DONE (#25) / 2A WebP 입력 · DONE (#27) / 2B 실행·재개 · IN_REVIEW / IT 실제 이관·API · PASS / 브라우저 추가 확인 · IN_REVIEW / 3 운영 이관 · PLANNED | V10 WebP 원본 MIME 및 신뢰 승인 원장 선행 | [IMG-03C-2B 개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md) |
| AUTH-01 / P0 | Google 가입 최소화 · IN_REVIEW | V17, 가입 약관 검증 및 운영자의 문서 승인 | [가입·배포 안내](AUTH-01_SIGNUP_POLICY.md) |
| AUTH-01B / P0 | 첫 운영자 일반 계정 · IN_REVIEW | V17과 운영자 실행 승인, IMG-03D 소유자 확인 | [운영 절차](AUTH-01B_INITIAL_OWNER.md) |
| AUTH-02 / P1 | 이메일 가입과 방문자별 체험 · IN_REVIEW | 운영 약관 확정, V18 배포, 필요 시 체험 활성화 | [가입·배포 런북](AUTH-02_SIGNUP_AND_DEMO.md) |
| AUTH-NEXT-01 / P1 | 정책·상세 설계 · 문서 검토 | AUTH-NEXT-02 신규 가입 게이트부터 분리 구현. 신규 공개 가입은 02–06 공동 검증과 승인 후 활성화 | [승인 정책](AUTH-NEXT-01_POLICY.md) · [구현 순서](AUTH-NEXT-01_DELIVERY.md) |
| IMG-03D / P1 | 운영 카탈로그 개인 이미지 병렬 이관 · IN_REVIEW | PR #32 병합, 운영 CA·권한 및 복구 검증, 별도 실행 승인 | [운영 런북](IMG-03D_OPERATING_IMAGE_MIGRATION.md) |
| IMG-04 / P0 | 기존 검증 이미지 공개 제공 · IN_REVIEW | 공개 승인 증빙, 기존 PRIVATE_DELIVERY 읽기 연결, 운영 승인 | [공개 전환 런북](IMG-04_PUBLIC_CATALOG_IMAGES.md) |
| UGC-01 / P1 | 사용자 제보 스키마 및 Backend API · DONE | IMG-03B-3. 제출, 리비전, 첨부, 소유자 API 및 제한 | [제보 API](UGC-01_SUBMISSIONS.md) · 미적용 |
| UGC-02A / P1 | 관리자 제보 검수 Backend · DONE | 역할 재검증·후보·리비전·반려·보완 | [QA·병합](UGC-02A_QA_PR17.md#최종-독립-qa와-병합) · 미적용 |
| UGC-02B / P1 | 이미지 없는 카탈로그 승인 · DONE | 02A 및 공개 쓰기 선행 조건. 식별자·원자적 등록 | [공개 승인](UGC-02B_CATALOG_APPROVAL.md) · 미적용 |
| UGC-02C / P1 | 이미지 권리 및 승인 작업 · DONE | 02B. 임대·세대·STAGING→DELIVERY·복구 | [이미지 승인](UGC-02C_IMAGE_APPROVAL.md) · 미적용 |
| UGC-03A / P1 | 사용자 제보 Frontend · DONE | 등록·첨부·내 제보·보완·취소 | [사용자 제보](UGC-03A_SUBMISSION_UI.md) · 미적용 |
| UGC-03B / P1 | 관리자 검수 Frontend · MERGED | 큐·비교·권리·리비전·승인 작업 | [관리자 검수 화면](UGC-03B_ADMIN_REVIEW_UI.md) · 독립 QA CONDITIONAL PASS |
| UGC-04A / P1 | 카탈로그 정합성 및 안전장치 · MERGED | 역방향 충돌·DB 역할·통합 테스트 격리 | [UGC-04A](UGC-04A_CATALOG_SAFETY.md) |
| UGC-04B / P1 | 운영 전 통합 재검증 · DONE | 장시간 교차 Writer 부하, Windows 종료, 운영 전환 리허설 | [UGC-04B](UGC-04B_OPERATIONAL_READINESS.md) |
| UI-01 / P1 | 기존 사케 검색 메인 페이지 복원 · DONE | 기존 목록·검색·상세·이미지와 인증 계약 검증 | [UI-01](UI-01_SEARCH_HOME.md) |
| OPS-01 / P2 | OCI ARM64 재배포 · PLANNED | 적용 후보·백업/복원 확인·사용자 승인. 운영 SHA, health, 볼륨과 데이터 보존 기록. 운영 점검 SQL·덤프 리베이스 P3 검토 | 미등록 · 기존 내부 기동만 사용자 확인 |
| OPS-02 / P2 | 도메인·HTTPS·Google OAuth 운영 검증 · BLOCKED | 도메인·인증서·redirect URI 승인 후 실제 왕복과 쿠키·프록시 확인 | 미등록 · 미적용 |
| OPS-03 / P2 | Jenkins Agent·자동 배포 · PLANNED | 환경 연결·권한·실패 시 복구·배포 승인 조건 검증 | 미등록 · 미연결 |

운영 준비 범위와 제약은 [현재 상태](PROJECT_STATE.md)와 [OCI 절차](../oci-public-deployment.md)를 참조한다. 이번 문서 PR은 이미지·UI·인프라 신규 구현을 포함하지 않는다.

## IMG-SOURCE 후속 조사

IMG-SOURCE 오프라인 후보 분석은 완료됐다. Antigravity가 별도 환경에서 표본을 실측했다. 운영 이관은 재배포 권리·매핑 승인, 원본 추적 변경 및 IMG-03C-2B 이후다. [조사·재현 및 승인 조건](IMG-SOURCE_GUIDE_IMAGE_RECOVERY.md)

## IMG-03C-2B 실행 경계

V15 원본 WebP MIME 확장 및 V16 개인 이용 실행·작업 모델을 적용한다. 사용자의 실행 승인과 제3자 공개 권리를 분리하고, 실제 외부 요청·개발 R2 실기는 별도 단계로 진행한다. [IMG-03C-2B 개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md)
