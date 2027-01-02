# 개발 로드맵

## 현재 순서

1. 현재 운영 SHA의 V32 기준 서명을 등록하고 결과를 보존한다.
2. FINAL의 독립 QA와 운영 승인을 거쳐 코드 배포 및 승인된 root 실행기 교체를 완료한다.
3. 별도 승인으로 PR #96의 V33과 호환 대사 계약을 제출한다. Jenkins 승인형 배포에서 V33과 사후 readiness를 확인한다. 정상 경로에서 별도 SQL 또는 반복 SSH가 필요하면 완료 상태로 기록하지 않는다.
4. 자동화가 운영에서 검증된 뒤 기존 제품 개발 트랙의 최신 승인·PR 상태를 점검한다. 아래 로드맵과 업무 분장을 후속 우선순위의 근거로 보존한다. [상세 인수인계](OPS-NEXT-05_FINAL.md)

## 이전 로드맵 스냅샷 (보존)

2026-12-12 KST. 우선순위는 다음 작업의 순서를 제안한다. 병합과 격리 검증, 운영 적용은 각 근거에 따라 표시한다.

| 다음 작업 | 상태 | 착수·완료 기준 |
| --- | --- | --- |
| OPS / OCI A1 사전점검 | 저장소 검토 완료 · 운영 확인 BLOCKED | 전체 인벤토리, 당월 사용량, 한도, 자동화, 기준선 및 복구 증적 확보. [콘솔 확인 절차](../operations/OCI_A1_PREFLIGHT.md) |
| OPS / A1 증설 후 검증 | 증설 및 A1-2 최초 전환 완료 | A1-1 실측, 비용 및 지속 부하 검증이 남아 있다. [증설 ADR](../adr/oci-a1-resource-scaling.md) |
| AUTH-NEXT-10 / 회원 탈퇴·관리자 회원 관리 | 착수 가능 · 정책 승인 대기 | 07·08의 세션/계정 경계를 재사용한다. 보존·탈퇴·재가입 정책 확정 후 설계와 검증을 진행한다. [완료 기준](AUTH-NEXT-01_DELIVERY.md#작업-순서와-완료-기준) |
| AUTH-NEXT-11 / 종합 QA 및 공개 활성화 검토 | AUTH-NEXT-10 및 공개 승인 대기 | 관련 기능의 종합 격리 QA와 운영 조건 확인 후 기능별 승인. [검증 계획](AUTH-NEXT-01_DELIVERY.md) |

## 구현 및 운영 항목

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
| IMG-03C / P1 | 계획·WebP·개인 실행기 병합 (#25·#27·#28), 파일럿 기록 병합 (#32) | 사용자 OCI 이관·API 각 20/20 및 브라우저 소유권 확인 | [실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md) · [파일럿](IMG-03C_IT_OCI_PREFLIGHT.md) |
| AUTH-01 / P0 | Google 가입 최소화 · 병합 (#34) | 승인 약관과 V17 | [가입·배포 안내](AUTH-01_SIGNUP_POLICY.md) |
| AUTH-01B / P0 | 초기 운영자 일반 계정 · 병합 (#35) | 사용자 제공 이전 기록에서 V17 및 초기 계정 준비 확인 | [운영 절차](AUTH-01B_INITIAL_OWNER.md) |
| AUTH-02 / P1 | 이메일 가입과 방문자별 체험 · 병합 (#37) | V18의 당시 가입·체험 정책. 현재 신규 가입 기본값은 AUTH-NEXT-02를 따른다. | [가입·배포 런북](AUTH-02_SIGNUP_AND_DEMO.md) |
| AUTH-NEXT-01~09 / P1 | 정책·설계부터 개인화까지 병합 (#43, #45–#53) | V25 구현, 병합 후 격리 CI 통과. 공개 가입·최초 지급 및 개인화 운영 활성화는 승인 대기 | [승인 정책](AUTH-NEXT-01_POLICY.md) · [개인화](AUTH-NEXT-09_PERSONALIZED_RECOMMENDATION.md) |
| IMG-03D / P1 | 운영 카탈로그 개인 이미지 이관 도구 · 병합 (#33) | 사용자 제공 이전 운영 기록에서 4,036건 검증 및 원본 404 1건 | [운영 런북](IMG-03D_OPERATING_IMAGE_MIGRATION.md) · [운영 기록](PROJECT_STATE.md#auth-01-운영-가입) |
| IMG-04 / P0 | 기존 검증 이미지 공개 제공 · 구현 병합 (#36) | 공개 승인 증빙과 기존 PRIVATE_DELIVERY 읽기 연결. 현재 운영 적용은 미확인 | [공개 전환 런북](IMG-04_PUBLIC_CATALOG_IMAGES.md) |
| UGC-01 / P1 | 사용자 제보 스키마 및 Backend API · DONE | IMG-03B-3. 제출, 리비전, 첨부, 소유자 API 및 제한 | [제보 API](UGC-01_SUBMISSIONS.md) · 미적용 |
| UGC-02A / P1 | 관리자 제보 검수 Backend · DONE | 역할 재검증·후보·리비전·반려·보완 | [QA·병합](UGC-02A_QA_PR17.md#최종-독립-qa와-병합) · 미적용 |
| UGC-02B / P1 | 이미지 없는 카탈로그 승인 · DONE | 02A 및 공개 쓰기 선행 조건. 식별자·원자적 등록 | [공개 승인](UGC-02B_CATALOG_APPROVAL.md) · 미적용 |
| UGC-02C / P1 | 이미지 권리 및 승인 작업 · DONE | 02B. 임대·세대·STAGING→DELIVERY·복구 | [이미지 승인](UGC-02C_IMAGE_APPROVAL.md) · 미적용 |
| UGC-03A / P1 | 사용자 제보 Frontend · DONE | 등록·첨부·내 제보·보완·취소 | [사용자 제보](UGC-03A_SUBMISSION_UI.md) · 미적용 |
| UGC-03B / P1 | 관리자 검수 Frontend · MERGED | 큐·비교·권리·리비전·승인 작업 | [관리자 검수 화면](UGC-03B_ADMIN_REVIEW_UI.md) · 독립 QA CONDITIONAL PASS |
| UGC-04A / P1 | 카탈로그 정합성 및 안전장치 · MERGED | 역방향 충돌·DB 역할·통합 테스트 격리 | [UGC-04A](UGC-04A_CATALOG_SAFETY.md) |
| UGC-04B / P1 | 운영 전 통합 재검증 · DONE | 장시간 교차 Writer 부하, Windows 종료, 운영 전환 리허설 | [UGC-04B](UGC-04B_OPERATIONAL_READINESS.md) |
| UI-01 / P1 | 기존 사케 검색 메인 페이지 복원 · DONE | 기존 목록·검색·상세·이미지와 인증 계약 검증 | [UI-01](UI-01_SEARCH_HOME.md) |
| OPS-01 / P2 | OCI ARM64 배포와 Blue/Green 최초 시드 · 완료 | 운영 후보·DB 호환·백업 확인. 후속 슬롯 전환·롤백, 운영 점검 SQL·덤프 리베이스는 후속 검토 | [운영 런북](../operations/JENKINS_BLUE_GREEN.md) |
| OPS-02 / P2 | AWS 빌드 Agent 의존성 제거 및 하이브리드 CI/CD · 운영 구성 완료 | GitHub ARM64 발행, 경량 Jenkins CD, 제한 SSH·중복 배포 방지 확인 | [하이브리드 ADR](../adr/hybrid-cicd-native-arm64.md) |
| 도메인·HTTPS·OAuth / P2 | 운영 상태 미확인 | 승인된 도메인·인증서·redirect URI 및 실제 왕복, 쿠키와 프록시 확인 | [OCI 배포 절차](../oci-public-deployment.md) |
| OPS-03 / P2 | V18 → V25 및 최초 Blue 전환 · 완료 | 실제 GHCR·Artifact, 운영 복원, V25 적용, 최초 전환, CD 활성화 완료. 후속 호환 릴리스 전환·롤백 미검증 | [운영 결과](../operations/OCI_CICD_RUNTIME.md) |

운영 준비 범위와 제약은 [현재 상태](PROJECT_STATE.md)와 [OCI 절차](../oci-public-deployment.md)를 참조한다.

## IMG-SOURCE 후속 조사

IMG-SOURCE 오프라인 후보 분석은 완료됐다. Antigravity가 별도 환경에서 표본을 실측했다. 운영 이관은 재배포 권리·매핑 승인, 원본 추적 변경 및 IMG-03C-2B 이후다. [조사·재현 및 승인 조건](IMG-SOURCE_GUIDE_IMAGE_RECOVERY.md)

## IMG-03C-2B 실행 경계

V15 원본 WebP MIME 확장 및 V16 개인 이용 실행·작업 모델을 적용한다. 사용자의 실행 승인과 제3자 공개 권리를 분리하고, 실제 외부 요청·개발 R2 실기는 별도 단계로 진행한다. [IMG-03C-2B 개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md)


## 회원 수명주기 이후 개발 순서

1. AUTH-NEXT-10C 탈퇴 데이터 정리·재가입 정책
2. AUTH-NEXT-10D 회원 탈퇴와 관리자 회원 관리 UI
3. UGC-NEXT-01 관리자 제보 검수 및 카탈로그 품질 관리
4. RECOMMEND-NEXT-01 개인화 추천 엔진 개선
5. AUTH-NEXT-11 종합 QA 및 공개 가입 검토

UGC-NEXT-01은 관리자 정보 정정 후 승인, 이미지 선택·교체·삭제·편집을 다룬다. 해상도·종횡비·포맷 표준과 EXIF 제거, 원본·수정본·공개본 생명주기, 제보 이용허락 동의·약관 버전·권리 기록을 검토한다. 탈퇴 뒤 적법한 이용 범위와 권리 침해 신고·공개 중단 동선을 정한다.

## 추천 후속 과제

RECOMMEND-NEXT-01은 AI 음식 분석과 후보 평가 결과의 공용 캐시를 검토한다. 개인화 ON/OFF의 최종 TOP 3는 Backend에서 선정하고 회원별 최종 스냅샷은 유지한다. 개인화 연산 캐시의 필요성·키 카디널리티와 추천 품질·호출 비용·응답 시간을 비교한다.
