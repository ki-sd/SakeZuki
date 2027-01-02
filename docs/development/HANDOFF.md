# 새 세션 인수인계

## 최우선 운영 작업

사용자 보고 기준 A1-2는 Blue 135, MySQL V32, main `48b6bd2f5b3d464298d93f4dde50609d4cbaa8bb`이며 OPS-05D 긴급 복구를 완료했다. 이 기록 작성 시 V32 기준 서명 등록 증거는 아직 없다. 운영자가 현재 SHA에서 등록을 먼저 마치고, FINAL 검토·병합 후 같은 Flyway tree 앱을 배포하고 root 실행기를 반영한다. 그 다음 별도 승인으로 PR #96의 V33을 복원한다. 상세 근거와 상태 구분은 [FINAL 인수인계](OPS-NEXT-05_FINAL.md)를 따른다.

## 이전 개발 트랙의 인수인계 (보존)

저장소는 `ki-sd/SakeZuki`, 기준은 원격 `main`이다. [공통 규칙](../../AGENTS.md)의 시작 순서에 따라 필요한 문서를 읽고, 실제 브랜치·HEAD·작업 트리·원격 PR을 확인한다.

## 이어서 할 일

[관리자 대표 이미지와 V31 전환](ADMIN-NEXT-04B_SAKE_IMAGES.md)을 기준으로 독립 QA에서 권리 승인·만료·공유 이미지 보호를 검증한다. 운영 전환은 기존 승인과 격리 복원 절차를 사용한다.

[관리자 상품 등록·변경 이력](ADMIN-NEXT-04_CATALOG_HISTORY.md)의 독립 QA 후 승인형 V29 → V30 전환을 준비한다. 운영 실행기와 대사 목록을 같은 SHA에서 설치하고, 전환용 후보 환경에서 기존 HMAC 키를 직접 Map 환경변수로 이관한다.

1. 운영자 보고 기준 #76 A1-2 Blue 111·V29·UP, 가입 CLOSED, Jenkins 일반 배포 정상, 유료 Gemini·후보 추천·탈퇴 정리 ON, 개인화·데모 OFF. [OPS-NEXT-05 로그·백업 적용 순서](../operations/OPS-NEXT-05_LOG_BACKUP_RETENTION.md)로 실제 설치, 최초 백업·파기 미리보기, 타이머 및 로그 기간을 검증한다. [AUTH-NEXT-16](AUTH-NEXT-16_BETA_RELEASE_FINALIZATION.md)의 기존 HMAC JSON을 유지하고 개시일 변경 시 두 페이지와 표시 테스트를 함께 갱신한다. 운영 적용과 가입 전환은 별도 작업이다.
2. OPS-03의 GHCR 발행·Artifact 수신, 운영 DB 격리 복원, V18 → V25 적용, 최초 Blue 슬롯 전환 및 Jenkins CD 활성화가 완료됐다. 실제 후속 자동 전환과 호환 슬롯 롤백은 남아 있다. [운영 현황](../operations/OCI_CICD_RUNTIME.md) · [최초 전환 런북](../operations/OCI_FIRST_CUTOVER.md)
3. 10B는 PR #58로 병합됐다. 10C는 [탈퇴 정리와 최초 혜택](AUTH-NEXT-10_WITHDRAWAL_CLEANUP.md)을 구현한다. [10D 회원 탈퇴·관리자 UI](AUTH-NEXT-10_MEMBER_LIFECYCLE_UI.md) 이후 UGC-NEXT-01, RECOMMEND-NEXT-01, AUTH-NEXT-11 순서로 진행한다. 운영 활성화 전 보존·R2·복원 계약을 확인한다.
4. [Cloud 설정](CLOUD_SETUP.md)에 따라 공유 도구를 재사용하고 전체 회귀 및 이미지 검증은 GitHub Actions에서 확인한다. UGC 운영 전환은 [격리 리허설](UGC-04B_OPERATIONAL_READINESS.md#최종-독립-qa와-병합)과 [복구 런북](../operations/UGC_BACKUP_RECOVERY_RUNBOOK.md)을 참조한다.

[UGC-NEXT-01C 이미지 검수 UI와 운영 인수인계](UGC-NEXT-01C_IMAGE_REVIEW_UI.md)는 세부 계약과 RECOMMEND-NEXT-01 시작 범위를 기록한다. 운영 이미지 검수는 문구·보존·복구 및 V28 수동 전환 승인 이후 활성화한다.

[RECOMMEND-NEXT-01B 공용 후보 평가](RECOMMEND-NEXT-01B_CANDIDATE_RANKING.md)는 V29 수동 전환, 운영 캐시 감사와 AUTH-NEXT-11 실제 모델 비교의 인수인계를 담고 있다.

[AUTH-NEXT-11 통합 검증과 공개 준비](AUTH-NEXT-11_RELEASE_READINESS.md)는 V29 전환, 실제 Gemini 비교, 기능별 활성화 승인 및 독립 QA 인수인계를 기록한다.

[RECOMMEND-QUALITY-01A Gemini 비교 평가 준비](../qa/RECOMMEND-QUALITY-01A_PREPARATION.md)는 #64 병합 이후 공급자 조건, 전송 경계, 비용 상한과 01B 실행 승인 조건을 정리한다. 실제 요청은 프로젝트·fixture·강제 상한을 확인하고 사용자 승인을 받은 뒤 진행한다.

[RECOMMEND-QUALITY-01B 모의 평가 실행기](../qa/RECOMMEND-QUALITY-01B_MOCK_EVALUATION.md)는 V29 격리 DB, 루프백 전송 통제와 블라인드 산출물을 제공한다. 실제 요청 승인은 01C에서 별도로 확인한다.

[RECOMMEND-QUALITY-01C 실제 평가 준비](../qa/RECOMMEND-QUALITY-01C_LIVE_PREFLIGHT.md)는 72개 V2 검토 표본, LIVE 승인 검사와 블라인드 채점 자료를 제공한다. 실제 요청은 토큰·네트워크 및 카탈로그 외부 전송 승인 전까지 차단한다.

[RECOMMEND-QUALITY-02A 음식 정규화](../qa/RECOMMEND-QUALITY-02A_FOOD_NORMALIZATION.md)는 워크시트 16개 수용과 v2 namespace, 별도 거부 세트의 모의 QA를 정리한다. 실제 Gemini 품질 비교는 별도 승인과 LIVE 차단 해소가 필요하다.

[RECOMMEND-QUALITY-02C 추천 조회 일관성](../qa/RECOMMEND-QUALITY-02C_CANDIDATE_SNAPSHOT.md)은 AUTH-NEXT-11의 P3 수정과 검증을 기록한다. 다음 우선순위는 OPS-NEXT-01 DB 마이그레이션 자동화다. 운영 V25는 문서 기준선이며 현재 상태 재확인과 별도 실행 승인이 필요하다.

[OPS-NEXT-01 승인 기반 스키마 전환](../operations/OPS-NEXT-01_SCHEMA_CUTOVER.md)은 실제 Compose 후보 TLS 사전점검, 타입별 행 해시와 V25 업무·공용 테이블 48개 대사를 정리한다. 다음 우선순위는 OPS-NEXT-03 병합 후 최신 main의 A1-2 배포다. 사용자 제공 기준은 Green generation 92, MySQL 8.4.13, Flyway V25다. 기존에 설치된 드라이버 모듈을 갱신한 뒤 같은 호스트의 보호된 백업·격리 복원·V29 리허설로 기존 Jenkins 승인을 진행한다. 외부 복구 증적은 일반 스키마 전환의 필수 조건에서 제외하고, 실제 데이터 복원 시 탈퇴·권리 철회 재적용을 유지한다. 운영 적용은 별도 승인 창에서 진행하며 공개 가입과 신규 기능 활성화는 별도 작업으로 둔다.

## 중단 시 체크포인트

안전한 변경을 커밋·push하고 필요한 경우 Draft PR을 만든다. 사용자 로컬 파일이나 민감 데이터가 섞이면 분리 전에는 커밋하지 않는다. 작업별 Issue/PR 또는 해당 문서에 아래 최소 정보만 적는다.

- 작업 ID·브랜치·기준 SHA·현재 head·PR
- 완료·미완료 범위, 수정 파일, 중요한 결정과 승인 대기 항목
- 마지막 검증 SHA·명령·관찰 결과·실패 원인·다음 명령

## 이전 작업 인수인계

UGC-04B는 사용자 제공 독립 QA PASS 후 PR #23으로 병합됐다. UI-01은 [라우팅 및 QA](UI-01_SEARCH_HOME.md)를 참조한다. IMG-03A-IT Windows 핵심 검증은 통과했고 읽기 전용 검증과 테스트 객체 정리는 미확인이다. IMG-03C-IT는 [PR #31 역할별 사전점검](IMG-03C_IT_R2_ROLE_PREFLIGHT.md)과 [PR #32 OCI 실측](IMG-03C_IT_OCI_PREFLIGHT.md#oci-api-실측과-pr-32-최종-qa)에 기록했다. 후자는 실제 이관·API 각 20/20과 소유자·비소유자 표시를 확인했다. `ui stop`은 격리 앱을 종료하며 원장과 객체는 보존한다.

## IMG-SOURCE 후속 조사

IMG-SOURCE 오프라인 분석과 공개 상품 표본 대조를 완료했다. PR #25 병합 기준 V2의 기존 4,037건 모두 후보 생성 가능. Windows 조사 당시 직접 이미지 GET은 0건이다. 사용자 제공 Antigravity가 별도 환경에서 19건을 실측했으며 실제 이용 권리는 확인 대기다. [조사·재현 및 승인 조건](IMG-SOURCE_GUIDE_IMAGE_RECOVERY.md)

## IMG-03C-2B 실행 경계

V15 원본 WebP MIME 확장 및 V16 개인 이용 실행·작업 모델을 적용한다. 사용자의 실행 승인과 제3자 공개 권리를 분리하고, 실제 외부 요청·개발 R2 실기는 별도 단계로 진행한다. [IMG-03C-2B 개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md)

PR #28의 R14 공개·개인 목록 503 및 지속 대체 이미지 문제에 공용 큐와 제한된 재시도를 적용했다. [재현·복구 검증](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md#r14-관리-이미지-목록-전달-회귀)을 확인한다. PR 전체 독립 QA와 IMG-03C-IT는 별도 검증이다.

PR #28 독립 QA의 R14 조건부 판정과 대량 CLI·R16·혼합 로그아웃 후속 결과는 [독립 QA 후속](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md#pr-28-독립-qa-후속)에 기록했다.

## IMG-03D 운영 이미지 이관

PR #32 병합 이후 [IMG-03D 운영 런북](IMG-03D_OPERATING_IMAGE_MIGRATION.md)에 2스레드 처리, 원본 제한, 사전점검·백업·승인과 같은 Run의 재개를 기록한다. 운영 인증서·계정과 백업 복구를 확인하고 최종 PR 검증 후 운영자가 명시적으로 실행한다. 이 문단은 구현 당시의 진행 상태다. 이후 사용자 제공 전체 이관 결과는 아래 IMG-04 항목에 기록했다.

PR #33의 `1856088841a76f98b805ae6828436e6533389d4f`에서 Antigravity Hydrogen 독립 QA는 PASS였다. P0/P1은 0건이고, P2 1건은 STAGING 이벤트가 매니페스트에서 `UNKNOWN`으로 기록되는 문제였다. 로그 필터 수정 및 회귀 검증은 [운영 런북의 독립 QA 후속](IMG-03D_OPERATING_IMAGE_MIGRATION.md#pr-33-독립-qa-후속)에 기록했다.

## AUTH-01 가입 정책

Google 신규 가입에서 주소를 제거하고 전화번호를 선택 사항으로 전환한다. 운영자는 승인된 두 정책 문서의 버전과 URL을 설정한 뒤 직접 가입하고, 실제 활성 회원 번호로 IMG-03D를 별도 승인한다. AUTH-02 이메일 가입과 PASS/SMS 보류 범위는 [가입·배포 안내](AUTH-01_SIGNUP_POLICY.md)에 기록했다.

## AUTH-01B 초기 운영 소유자

PR #34 병합 당시 사용자 제공 운영은 PR #33/V16 기준이었다. 이후 PR #35/V17 적용 및 초기 회원 생성은 [이전 운영 기록](PROJECT_STATE.md#auth-01-운영-가입)에 남겼다. [Bootstrap 및 IMG-03D 운영 절차](AUTH-01B_INITIAL_OWNER.md)를 사용한다.

## IMG-04 공개 카탈로그 이미지

운영자 제공 IMG-03D 결과는 검증 4,036건과 원본 404 1건이다. 기존 객체를 재사용하는 [공개 전환 명령](IMG-04_PUBLIC_CATALOG_IMAGES.md)을 적용한다. 운영 전환은 승인 대기다.

## AUTH-NEXT-05 크레딧 생명주기

[V22 지급분·예약·복구 및 06 인수인계](AUTH-NEXT-05_CREDIT_LIFECYCLE.md)를 읽는다. 공개 가입과 신규 지급의 코드 기본값은 비활성이다. 06의 서버 검증 기록은 지급 트랜잭션에서 소비한다.

## AUTH-NEXT-04 온보딩

[AUTH-NEXT-04 온보딩](AUTH-NEXT-04_ONBOARDING.md)에서 V21, 최종 검증 대기, 정적 체험 및 독립 QA를 확인한다.

## AUTH-NEXT-03A 회원 식별

V20, 이메일 없는 회원, 배포 계약과 독립 QA 재현은 [AUTH-NEXT-03A 회원 식별 구조](AUTH-NEXT-03A_MEMBER_IDENTITY.md)를 따른다.

## AUTH-NEXT-03 네이버 OAuth

[구현 및 독립 QA](AUTH-NEXT-03_NAVER_OAUTH.md)에서 제공자 식별, 격리 가입, 등록·콜백 설정, Blue/Green 전환 및 AUTH-NEXT-04 인수인계 계약을 확인한다. 공개 가입의 코드 기본값은 닫힘이다.

## AUTH-NEXT-02 신규 가입 게이트

[구현 및 독립 QA 안내](AUTH-NEXT-02_SIGNUP_GATE.md)는 기본 닫힘 설정, V19 이행, 기존 로그인과 신규 cohort 인가 및 두 슬롯의 동등성 검증을 설명한다. 이후 NAVER 연동은 이 가입 경계를 공유하며 신규 공개 가입은 AUTH-NEXT-03~06의 검증과 승인을 기다린다.

## AUTH-NEXT-01 인수인계

인증 후속 작업은 [승인 정책](AUTH-NEXT-01_POLICY.md) → [상세 설계와 UI/UX](AUTH-NEXT-01_DESIGN.md) → [구현·QA 순서](AUTH-NEXT-01_DELIVERY.md)를 읽는다. AUTH-NEXT-02의 신규 가입 게이트부터 AUTH-NEXT-09의 개인화까지 병합됐다. 가입·온보딩·지급·Turnstile이 함께 검증되기 전 신규 공개 가입을 열지 않는다.

## AUTH-02 일반 가입과 체험

이메일·Google 가입과 최초 크레딧 지급, 방문자별 24시간 체험을 준비했다. V18은 체험 만료 시각만 추가한다. 공개 가입은 운영자가 승인된 약관·개인정보 처리방침을 설정한 뒤 활성화하고 체험은 별도 설정으로 제어한다. 기존 운영자의 최초 지급 및 HTTPS Compose 배포는 [AUTH-02 런북](AUTH-02_SIGNUP_AND_DEMO.md)을 따른다.

## 프런트 디자인과 문구

[디자인 가이드](../../DESIGN.md)는 기존 색상, 폰트와 검색 중심 레이아웃을 기준으로 한다. 화면 제목과 버튼은 사용자 행동을 먼저 설명하고, 비용·동의·오류 안내는 실제 판단이 필요한 위치에 둔다.

## Jenkins와 Blue/Green

CI/CD 검증과 운영 전환 절차는 [Jenkins와 Nginx Blue/Green 런북](../operations/JENKINS_BLUE_GREEN.md)을 따른다. 최초 전환 결과는 [운영 기록](../operations/OCI_CICD_RUNTIME.md)에 보관한다. 스키마 변경 및 기능 활성화는 별도 승인 대상이다.

## AUTH-NEXT-06 Turnstile 및 어뷰징 방어

[AUTH-NEXT-06 Turnstile 및 어뷰징 방어](AUTH-NEXT-06_TURNSTILE.md)에서 V23, 시도와 지급의 트랜잭션 경계, 격리 QA 및 운영 승인 조건을 확인한다.

[AUTH-NEXT-07 계정 연결·해제 및 복구](AUTH-NEXT-07_ACCOUNT_SECURITY.md)에 V24, 로그인 수단 변경, 독립 QA 및 운영 승인 조건을 기록한다.

AUTH-NEXT-08의 403 재현·세션 폐기·V25 전환과 Antigravity 검증 절차는 [세션 관리 인수인계](AUTH-NEXT-08_SESSION_MANAGEMENT.md)를 따른다.
