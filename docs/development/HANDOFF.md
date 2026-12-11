# 새 세션 인수인계

저장소는 `ki-sd/SakeZuki`, 기준은 원격 `main`이다. [공통 규칙](../../AGENTS.md)의 시작 순서에 따라 필요한 문서를 읽고, 실제 브랜치·HEAD·작업 트리·원격 PR을 확인한다.

- IMG-03C-2B의 기준 main은 PR #27 병합 커밋 `5eb51245dd542627d13f52ac983e04d52bd600ee`다. UGC-04B는 사용자 제공 최종 독립 QA PASS 후 [PR #23](https://github.com/ki-sd/SakeZuki/pull/23)으로 병합됐다. UGC 개발 및 격리 리허설을 마쳤으며 운영 전환은 OPS에서 별도 승인한다. [검증 근거](UGC-04B_OPERATIONAL_READINESS.md#최종-독립-qa와-병합)
- DEV-01은 게시된 Cloud 환경의 복원과 개발 기준선을 확인했다. 실제 명령·대상 SHA·Cloud Docker 빌드 제약 및 CI 결과는 [Cloud 기준선 기록](CLOUD_SETUP.md#dev-01-cloud-기준선)을 참조한다.
- [IMG-01](IMG-01_IMAGE_SOURCES.md)에서 기존 이미지 구조와 시드, 표본을 정리했다. 승인된 접속 환경에서 원본 응답과 공식 약관 확인을 이어간다. [IMG-02 dry-run](IMG-02_PRODUCT_MAPPING.md)은 합성 입력으로 검증했다. 실제 후보 검수와 이용 조건 확인이 남아 있다. IMG-02와 IMG-03A는 PR #9를 통해 main에 반영됐다.
- [IMG-03A](IMG-03A_IMAGE_STORAGE.md)는 Tools에서 합성 이미지를 검증·변환하고 모의 저장 응답의 무결성을 확인했다. IMG-03B는 [출처·호환성](IMG-03B-1_CATALOG_SOURCES.md), 공통 이미지 처리 모듈, 이미지 자산·Backend 제공으로 나뉜다. 실이미지 처리는 이용 허가와 상품 승인 확인이 필요하다.
- [IMG-03A-IT](IMG-03A_IT_R2_SMOKE.md)의 핵심 검증은 사용자의 Windows 실행에서 통과했다. 읽기 전용 권한 검증은 미실행이고 테스트 객체 정리 여부는 확인 대기다.
- [카탈로그 제보·IMG-03B 설계](UGC_CATALOG_ARCHITECTURE.md)에서 제보와 공개 카탈로그 분리, IMG-03C와 UGC의 공통 자산 계약, UGC-01/02/03의 구현 범위를 제안했다. [IMG-03B-2 공통 모듈](IMG-03B-2_IMAGE_CORE.md)은 병합됐다. [IMG-03B-3](IMG-03B-3_IMAGE_ASSETS.md)은 V10, 검증 저장, 공개 게이트웨이와 URL 호환을 구현했다. [독립 QA PASS](IMG-03B-3_QA_PR15.md#최종-독립-qa-및-병합)를 확인했다. [UGC-01 제보 API](UGC-01_SUBMISSIONS.md)는 병합됐다. [UGC-02A 관리자 검수](UGC-02A_ADMIN_REVIEW.md)는 [최종 독립 QA PASS 후 병합](UGC-02A_QA_PR17.md#최종-독립-qa와-병합)됐다. [UGC-02B 공개 승인](UGC-02B_CATALOG_APPROVAL.md)은 이미지 없이 공개할 수 있는 리비전의 승인 원장과 V9 카탈로그 쓰기 계약을 구현한다.
- 운영 장애, 본인확인/PG·이미지 권리, 운영 SHA는 [현재 상태](PROJECT_STATE.md)에서 확인한다. 실키, 외부 API 호출, R2 실제 업로드, 배포 등은 [승인 범위](../../AGENTS.md)를 따른다.

- [UGC-03B 관리자 화면](UGC-03B_ADMIN_REVIEW_UI.md)의 경로·API·독립 검증 절차를 확인한다. [PR #21 독립 QA 후속](UGC-03B_QA_PR21.md)에서 권한 재확인과 빈 polling을 재현한다. 별도 승인 전까지 운영 선행 조건과 이미지 Worker 기본 비활성 정책을 유지한다.

- [IMG-03C-IT 역할별 R2 사전점검](IMG-03C_IT_R2_ROLE_PREFLIGHT.md)의 사용자 Windows 실행이 통과했다. GET 28회·PUT 17회·DELETE 6회, 8,139바이트 저장 및 이번 실행의 객체 6개 정리를 확인했다. [PR #31](https://github.com/ki-sd/SakeZuki/pull/31)에 깨끗한 체크아웃의 클래스패스 준비 수정과 검증 근거를 기록한다. 직접 공개 설정, 격리 DB 및 파일럿 실행 승인은 확인 대기다.

[IMG-03C-IT 파일럿](IMG-03C_IT_REAL_CATALOG_PILOT.md)의 실제 OCI 이관과 API는 사용자 실측 각 20/20 PASS다. 소유자 이미지 표시·비소유자 미표시를 브라우저에서 확인했다. [최종 QA와 OCI 추가 확인](IMG-03C_IT_OCI_PREFLIGHT.md#oci-api-실측과-pr-32-최종-qa) 이후 PR #32는 `d82a678`로 병합됐다. `ui stop`은 격리 앱만 종료하며 원장과 객체는 보존한다.

[AUTH-NEXT-09 개인화 추천](AUTH-NEXT-09_PERSONALIZED_RECOMMENDATION.md)의 예약 시점 취향과 기록 보존 경계를 확인한다. AUTH-NEXT-10은 회원 프로필·추천 이력의 보존 정책, AUTH-NEXT-11은 위험 기반 검증과 운영 품질·비용 평가를 이어받는다.

## 중단 시 체크포인트

안전한 변경을 커밋·push하고 필요한 경우 Draft PR을 만든다. 사용자 로컬 파일이나 민감 데이터가 섞이면 분리 전에는 커밋하지 않는다. 작업별 Issue/PR 또는 해당 문서에 아래 최소 정보만 적는다.

- 작업 ID·브랜치·기준 SHA·현재 head·PR
- 완료·미완료 범위, 수정 파일, 중요한 결정과 승인 대기 항목
- 마지막 검증 SHA·명령·관찰 결과·실패 원인·다음 명령

## 새 에이전트에 전달할 시작 문장

> [UGC-04B 리허설](UGC-04B_OPERATIONAL_READINESS.md)의 실제 검증과 차이를 확인한다. [UI-01 기존 사케 검색 메인 페이지 복원](UI-01_SEARCH_HOME.md)의 라우팅과 검증을 확인한다. [IMG-03C 계획과 실행기 인수인계](IMG-03C_CATALOG_IMAGE_MIGRATION.md)에서 IMG-03C-1을 확인한다. [IMG-03C-2A WebP 입력](IMG-03C-2A_WEBP_INPUT_COMPATIBILITY.md)는 V10 원본 MIME 제약과 IMG-03C-2B 인수인계를 기록한다. OPS는 승인된 환경에서 두 런북을 대조하고 운영 점검 SQL과 덤프 리베이스를 개선한다. Windows Job Object는 [별도 실기](UGC-04B_WINDOWS_VALIDATION.md)로 남긴다.

## IMG-SOURCE 후속 조사

IMG-SOURCE 오프라인 분석과 공개 상품 표본 대조를 완료했다. PR #25 병합 기준 V2의 기존 4,037건 모두 후보 생성 가능. Windows 조사 당시 직접 이미지 GET은 0건이다. 사용자 제공 Antigravity가 별도 환경에서 19건을 실측했으며 실제 이용 권리는 확인 대기다. [조사·재현 및 승인 조건](IMG-SOURCE_GUIDE_IMAGE_RECOVERY.md)

## IMG-03C-2B 실행 경계

V15 원본 WebP MIME 확장 및 V16 개인 이용 실행·작업 모델을 적용한다. 사용자의 실행 승인과 제3자 공개 권리를 분리하고, 실제 외부 요청·개발 R2 실기는 별도 단계로 진행한다. [IMG-03C-2B 개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md)

PR #28의 R14 공개·개인 목록 503 및 지속 대체 이미지 문제에 공용 큐와 제한된 재시도를 적용했다. [재현·복구 검증](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md#r14-관리-이미지-목록-전달-회귀)을 확인한다. PR 전체 독립 QA와 IMG-03C-IT는 별도 검증이다.

PR #28 독립 QA의 R14 조건부 판정과 대량 CLI·R16·혼합 로그아웃 후속 결과는 [독립 QA 후속](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md#pr-28-독립-qa-후속)에 기록했다.

## IMG-03D 운영 이미지 이관

PR #32 병합 이후 [IMG-03D 운영 런북](IMG-03D_OPERATING_IMAGE_MIGRATION.md)에 2스레드 처리, 원본 제한, 사전점검·백업·승인과 같은 Run의 재개를 기록한다. 운영 인증서·계정과 백업 복구를 확인하고 최종 PR 검증 후 운영자가 명시적으로 실행한다. 실제 운영 실행은 미실행이다.

PR #33의 `1856088841a76f98b805ae6828436e6533389d4f`에서 Antigravity Hydrogen 독립 QA는 PASS였다. P0/P1은 0건이고, P2 1건은 STAGING 이벤트가 매니페스트에서 `UNKNOWN`으로 기록되는 문제였다. 로그 필터 수정 및 회귀 검증은 [운영 런북의 독립 QA 후속](IMG-03D_OPERATING_IMAGE_MIGRATION.md#pr-33-독립-qa-후속)에 기록했다.

## AUTH-01 가입 정책

Google 신규 가입에서 주소를 제거하고 전화번호를 선택 사항으로 전환한다. 운영자는 승인된 두 정책 문서의 버전과 URL을 설정한 뒤 직접 가입하고, 실제 활성 회원 번호로 IMG-03D를 별도 승인한다. AUTH-02 이메일 가입과 PASS/SMS 보류 범위는 [가입·배포 안내](AUTH-01_SIGNUP_POLICY.md)에 기록했다.

## AUTH-01B 초기 운영 소유자

PR #34는 병합됐으며 사용자 제공 운영은 PR #33/V16 기준이다. 정식 가입을 닫은 상태에서 V17 적용 후 운영자 콘솔로 초기 일반 회원을 만든다. [Bootstrap 및 IMG-03D 운영 절차](AUTH-01B_INITIAL_OWNER.md)를 사용한다.

## IMG-04 공개 카탈로그 이미지

운영자 제공 IMG-03D 결과는 검증 4,036건과 원본 404 1건이다. 기존 객체를 재사용하는 [공개 전환 명령](IMG-04_PUBLIC_CATALOG_IMAGES.md)을 적용한다. 운영 전환은 승인 대기다.

## AUTH-NEXT-05 크레딧 생명주기

[V22 지급분·예약·복구 및 06 인수인계](AUTH-NEXT-05_CREDIT_LIFECYCLE.md)를 읽는다. 공개 가입과 신규 지급 활성화는 닫힌 상태다. 06의 서버 검증 기록은 지급 트랜잭션에서 소비한다.

## AUTH-NEXT-04 온보딩

[AUTH-NEXT-04 온보딩](AUTH-NEXT-04_ONBOARDING.md)에서 V21, 최종 검증 대기, 정적 체험 및 독립 QA를 확인한다.

## AUTH-NEXT-03A 회원 식별

V20, 이메일 없는 회원, 배포 계약과 독립 QA 재현은 [AUTH-NEXT-03A 회원 식별 구조](AUTH-NEXT-03A_MEMBER_IDENTITY.md)를 따른다.

## AUTH-NEXT-03 네이버 OAuth

[구현 및 독립 QA](AUTH-NEXT-03_NAVER_OAUTH.md)에서 제공자 식별, 격리 가입, 등록·콜백 설정, Blue/Green 전환 및 AUTH-NEXT-04 인수인계 계약을 확인한다. 공개 가입은 계속 닫는다.

## AUTH-NEXT-02 신규 가입 게이트

[구현 및 독립 QA 안내](AUTH-NEXT-02_SIGNUP_GATE.md)는 기본 닫힘 설정, V19 이행, 기존 로그인과 신규 cohort 인가 및 두 슬롯의 동등성 검증을 설명한다. 이후 NAVER 연동은 이 가입 경계를 공유하며 신규 공개 가입은 AUTH-NEXT-03~06의 검증과 승인을 기다린다.

## AUTH-NEXT-01 인수인계

인증 후속 작업은 [승인 정책](AUTH-NEXT-01_POLICY.md) → [상세 설계와 UI/UX](AUTH-NEXT-01_DESIGN.md) → [구현·QA 순서](AUTH-NEXT-01_DELIVERY.md)를 읽는다. 첫 구현은 AUTH-NEXT-02의 신규 가입 게이트다. 가입·온보딩·지급·Turnstile이 함께 검증되기 전 신규 공개 가입을 열지 않는다.

## AUTH-02 일반 가입과 체험

이메일·Google 가입과 최초 크레딧 지급, 방문자별 24시간 체험을 준비했다. V18은 체험 만료 시각만 추가한다. 공개 가입은 운영자가 승인된 약관·개인정보 처리방침을 설정한 뒤 활성화하고 체험은 별도 설정으로 제어한다. 기존 운영자의 최초 지급 및 HTTPS Compose 배포는 [AUTH-02 런북](AUTH-02_SIGNUP_AND_DEMO.md)을 따른다.

## 프런트 디자인과 문구

[디자인 가이드](../../DESIGN.md)는 기존 색상, 폰트와 검색 중심 레이아웃을 기준으로 한다. 화면 제목과 버튼은 사용자 행동을 먼저 설명하고, 비용·동의·오류 안내는 실제 판단이 필요한 위치에 둔다.

## Jenkins와 Blue/Green

CI/CD 검증과 운영 전환 절차는 [Jenkins와 Nginx Blue/Green 런북](../operations/JENKINS_BLUE_GREEN.md)을 따른다. 운영 설정과 최초 전환은 별도 승인 대상이다.

## AUTH-NEXT-06 Turnstile 및 어뷰징 방어

[AUTH-NEXT-06 Turnstile 및 어뷰징 방어](AUTH-NEXT-06_TURNSTILE.md)에서 V23, 시도와 지급의 트랜잭션 경계, 격리 QA 및 운영 승인 조건을 확인한다.

[AUTH-NEXT-07 계정 연결·해제 및 복구](AUTH-NEXT-07_ACCOUNT_SECURITY.md)에 V24, 로그인 수단 변경, 독립 QA 및 운영 승인 조건을 기록한다.

AUTH-NEXT-08의 403 재현·세션 폐기·V25 전환과 Antigravity 검증 절차는 [세션 관리 인수인계](AUTH-NEXT-08_SESSION_MANAGEMENT.md)를 따른다.
