# 현재 프로젝트 상태

## OPS-NEXT-05 기준 상태

운영자 보고 기준 A1-2는 Blue generation 135, MySQL V32, 활성 SHA `48b6bd2f5b3d464298d93f4dde50609d4cbaa8bb`다. OPS-05D 전용 DEFINER 전환, 새 실행기 설치, 503 긴급 복구가 완료됐다. 독립 구조 비교는 통과했으며 V32 서명 등록 결과는 미확인이다. FINAL 변경의 운영 실행기 반영 및 V33 적용도 아직 확인되지 않았다. [현재 상태와 증거](OPS-NEXT-05_FINAL.md)

## 이전 기준 상태 (보존)

2026-12-12 KST OPS-03 최초 운영 기준선은 `9c0e4bfefe98a0808b50eef98dca5e4d1c1e39fa`([PR #56](https://github.com/ki-sd/SakeZuki/pull/56) 병합)다. [main CI 및 ARM64 발행](https://github.com/ki-sd/SakeZuki/actions/runs/48936041357/attempts/2)이 통과했다. AUTH-NEXT-09가 [PR #53](https://github.com/ki-sd/SakeZuki/pull/53)으로 병합됐다. [병합 후 CI](https://github.com/ki-sd/SakeZuki/actions/runs/48787095209)와 [PR HEAD CI](https://github.com/ki-sd/SakeZuki/actions/runs/48737034440)가 통과했다. Antigravity 독립 QA 판정은 사용자 제공 기준 READY다.

| 영역 | main 구현 |
| --- | --- |
| 백엔드·프런트엔드 | Java 21, Spring Boot, Spring Security, MyBatis와 Next.js App Router, React, TypeScript. 사케 검색·상세, 양방향 추천, 편집 추천 예시, 마이페이지와 제보·검수 화면 |
| 데이터베이스 | MySQL 8.4. [Flyway 구현 V1–V26](../../backend/src/main/resources/db/migration). V19–V25는 가입 cohort, 회원 식별, 온보딩, 지급분, Turnstile, 계정 연결과 로그인 세션을 다룬다. |
| 회원·세션 | 기존 로그인과 Google·NAVER 신규 가입 게이트, 온보딩, 계정 연결·해제와 세션 조회·폐기 구현. 두 슬롯의 공유 인증 상태는 MySQL JDBC를 사용한다. [가입 게이트](AUTH-NEXT-02_SIGNUP_GATE.md) · [세션과 V25 전환](AUTH-NEXT-08_SESSION_MANAGEMENT.md) |
| 크레딧·추천 | 새 추천 1크레딧, 멱등성·실패 복구, 기존 기록 30일 무료 열람. DB 후보를 Gemini가 재랭킹하며 공용 캐시를 사용한다. 선택형 음식→사케 개인화도 병합됐다. 공개 가입·신규 최초 지급·개인화의 코드 기본값은 비활성이다. [지급분](AUTH-NEXT-05_CREDIT_LIFECYCLE.md) · [개인화](AUTH-NEXT-09_PERSONALIZED_RECOMMENDATION.md) |
| 이미지·제보 | 이미지 정규화·R2 저장·카탈로그 공개 제공, 제보 승인과 복구 도구 병합. V25 운영 전환과 DB 복원 리허설은 완료됐다. 실제 이미지 공개 전환 및 객체 복구는 별도다. [이미지 공개](IMG-04_PUBLIC_CATALOG_IMAGES.md) · [UGC 리허설](UGC-04B_OPERATIONAL_READINESS.md) |
| 배포 | Jenkins·Nginx Blue/Green 구현은 [PR #42](https://github.com/ki-sd/SakeZuki/pull/42)로 병합됐다. GitHub Actions의 격리 전환과 공유 인증 검증을 통과했으며 OPS-03에서 실제 V25·Blue를 시드하고 Jenkins CD를 활성화했다. [운영 런북](../operations/JENKINS_BLUE_GREEN.md) |

## 운영 상태와 다음 단계

- 운영자 확인 기준 A1-2는 MySQL 8.4.13·Flyway V25와 Blue 슬롯을 운영한다. 기존 DB 백업 복원, 정확한 이미지 revision, 공개 HTTPS 및 readiness 검증을 완료했다. [최신 운영 상태](../operations/OCI_CICD_RUNTIME.md)
- 사용자는 A1 두 대의 2 OCPU / 12 GB 증설과 기존 A1 자동 생성 작업의 부팅 실행 중지를 확인했다. A1-2 유휴 기준선은 확보했다. 당월 전체 사용량·비용, A1-1 실측, 외부 백업 및 지속 부하 검증은 대기다. [OCI 사전점검](../operations/OCI_A1_PREFLIGHT.md)
- OPS-02는 이미지 발행을 GitHub Actions ARM64로 옮기고 Jenkins를 CD 전용으로 전환한다. OCI Controller와 별도 전용 Agent 구축 및 GitHub 읽기 스모크는 운영자가 완료했다. GHCR 발행·Artifact 다운로드, 최초 운영 전환 및 Jenkins CD 활성화를 완료했다. 최초 운영 Pipeline은 활성 SHA의 중복 배포를 생략했다. 다음 호환 릴리스에서 실제 슬롯 전환을 확인한다. AUTH-NEXT-10 정책·설계를 재개하고 AUTH-NEXT-11 종합 QA 및 기능별 공개 활성화는 후속 승인에 따른다. [결정과 신뢰 경계](../adr/hybrid-cicd-native-arm64.md)

AUTH-NEXT-10B는 PR #58로 main에 병합됐다. 운영은 기존 V25이며 [10C 탈퇴 정리·재가입과 V27](AUTH-NEXT-10_WITHDRAWAL_CLEANUP.md)은 별도 전환과 기능 활성화 승인이 필요하다.

## 이전 검증과 운영 기록

PR #2 인증·크레딧은 main에 병합됐다. PR #3은 선행 브랜치에 병합됐고, PR #4가 그 결과를 main에 반영했다. 아래 CI는 PR #4 head `70710bb5964f4e42ae56be02f22ff82a1377907b` 대상이다. main 병합 커밋과 SHA는 다르며 Git tree는 동일하다. backend 28 + MySQL 24, frontend 16, Chromium 9 및 Linux Docker HTTP/HTTPS 통과가 기록돼 있다. [PR #2](https://github.com/ki-sd/SakeZuki/pull/2) · [PR #3](https://github.com/ki-sd/SakeZuki/pull/3) · [PR #4](https://github.com/ki-sd/SakeZuki/pull/4) · [CI](https://github.com/ki-sd/SakeZuki/actions/runs/44987630641)

DEV-01에서 게시된 Cloud 환경 복원과 개발 기준선을 확인했다. Cloud의 공개 컨테이너 빌드 제약과 동일 Git tree에 대한 CI 결과는 [DEV-01 검증 기록](CLOUD_SETUP.md#dev-01-cloud-기준선)을 참조한다.

UGC-03A는 독립 QA PASS, UGC-03B는 독립 CONDITIONAL PASS와 동일 HEAD 구현 E2E·CI 근거로 각각 main에 병합됐다. UGC-04A는 최종 독립 PASS 후 main에 병합됐다. UGC-04B는 최종 독립 QA PASS(사용자 제공) 후 main에 병합됐다. UGC 개발 트랙의 기능 통합과 격리 전환·복구 리허설이 완료됐다. 실제 배포, 권한 변경, 운영 점검 SQL과 덤프 리베이스 개선은 OPS에 남아 있다. [PR #22 최종 판정](UGC-04A_QA_PR22.md#최종-독립-검증-및-병합) · [UGC-04B](UGC-04B_OPERATIONAL_READINESS.md)

UI-01은 PR #24로 병합됐다. [라우팅과 독립 QA](UI-01_SEARCH_HOME.md)

IMG-03C-1은 PR #25로 main에 병합됐다. 읽기 전용 이미지 인벤토리와 계획을 제공한다. 실제 이관 및 R2 검증은 후속 단계다. [IMG-03C 계획과 실행기 인수인계](IMG-03C_CATALOG_IMAGE_MIGRATION.md)

[IMG-03C-2A WebP 입력](IMG-03C-2A_WEBP_INPUT_COMPATIBILITY.md) 은 PR #27로 병합됐으며 합성 입력 기반 정규화와 V10 원본 MIME의 차단 근거를 제공한다.

[AUTH-NEXT-09](AUTH-NEXT-09_PERSONALIZED_RECOMMENDATION.md)는 음식→사케의 기존 추천 순서에 선택형 취향 보정을 추가한다. 이 구현은 운영 기본 비활성이며 공개 가입과 최초 지급 정책은 기존 승인 범위를 따른다.

### 초기 내부 기동 기록 (사용자 제공)

OCI AlwaysFree-A1-2, Ubuntu 24.04 LTS ARM64, 1 OCPU / RAM 6GB / swap 2GB. Docker와 Compose, MySQL·Spring Boot·Next.js·Nginx가 기동했고 Flyway V1-V5 및 MySQL 영속 볼륨이 확인됐다. Backend HTTP 200/UP, frontend HTTP 200, SSH 터널로 내부 접근 가능하다고 사용자가 확인했다. 사케 10,337건 중 이미지 URL 보유 4,037건, 미보유 6,300건이다.

당시 운영 배포 SHA는 확인되지 않았다. URL 보유 수는 시드 데이터의 집계다. IMG-01에서 Flyway 시드의 URL 보유 수를 재현했다. 원본 응답은 Cloud 프록시에서 차단돼 개편·권리 여부는 미확인이다. [IMG-01 조사](IMG-01_IMAGE_SOURCES.md) 당시 공개 도메인·HTTPS·운영 OAuth·Jenkins 연결은 미완료로 기록됐다. [OCI 배포 절차](../oci-public-deployment.md) · [후속 계획](ROADMAP.md)

## IMG-SOURCE 후속 조사

기존 V2 URL 4,037건은 신규 경로 후보를 생성할 수 있다. 사용자 표시 3건과 코드 분석에서 얻은 후보 주소가 일치했고, Antigravity가 별도 환경에서 신규 표본 19건을 실측했다. 전체 복구율과 이미지 이용 권리는 미확인이다. 신규 V10 전환 경로는 다운로드 후 R2 저장 방식으로 진행할 계획이다. [조사·재현 및 승인 조건](IMG-SOURCE_GUIDE_IMAGE_RECOVERY.md)

## IMG-03C-2B 실행 경계

V15 원본 WebP MIME 확장 및 V16 개인 이용 실행·작업 모델을 적용한다. 사용자의 실행 승인과 제3자 공개 권리를 분리하고, 실제 외부 요청·개발 R2 실기는 별도 단계로 진행한다. [IMG-03C-2B 개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md)

PR #28의 R14 공개·개인 목록 503 및 지속 대체 이미지 문제에 공용 큐와 제한된 재시도를 적용했다. [재현·복구 검증](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md#r14-관리-이미지-목록-전달-회귀)을 확인한다. PR 전체 독립 QA와 IMG-03C-IT는 별도 검증이다.

PR #28 독립 QA의 R14 조건부 판정과 대량 CLI·R16·혼합 로그아웃 후속 결과는 [독립 QA 후속](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md#pr-28-독립-qa-후속)에 기록했다.

IMG-03C-IT는 사용자 OCI 실측에서 실제 이관과 소유자 API가 각각 20/20 PASS다. 실제 브라우저의 소유자 표시·비소유자 미표시까지 확인했다. [PR #32](https://github.com/ki-sd/SakeZuki/pull/32)는 main 커밋 `d82a678225e4b01aa2a0103289dad39932d6f227`에 병합됐다. [실측 및 최종 QA](IMG-03C_IT_OCI_PREFLIGHT.md#oci-api-실측과-pr-32-최종-qa)

IMG-03D는 1개 Run과 기본 2스레드로 처리하는 [운영 이관 도구와 런북](IMG-03D_OPERATING_IMAGE_MIGRATION.md)을 PR #33으로 추가했다. 당시 사용자 제공 운영 결과는 아래 AUTH-01 기록을 참조한다.

## AUTH-01 운영 가입

사용자 제공 운영 기록 기준 PR #33 배포와 V16 적용이 완료됐다. 회원은 0명이며 Google 인증 이후 가입 약관 설정이 비어 가입 완료가 차단됐다. AUTH-01의 V17과 승인 약관 적용, 실제 운영자 가입 및 IMG-03D 소유자 확인은 [가입·배포 안내](AUTH-01_SIGNUP_POLICY.md)를 따른다.

AUTH-01이 PR #34로 병합됐다. 사용자는 정식 약관·PASS·SMS·이메일 가입을 보류했다. V17 운영 적용과 초기 계정 생성, MySQL TLS 및 이관 역할 준비는 [AUTH-01B 런북](AUTH-01B_INITIAL_OWNER.md)을 따른다.

사용자 제공 운영 기록 기준 PR #35 배포, V17, 운영 회원 1번, MySQL TLS·이관 역할 준비 및 IMG-03D 전체 실행이 완료됐다. 검증 객체 4,036건의 공개 전환은 [IMG-04](IMG-04_PUBLIC_CATALOG_IMAGES.md)에서 다룬다.

## AUTH-02 일반 가입과 체험

이메일·Google 가입과 최초 크레딧 지급, 방문자별 24시간 체험을 준비했다. V18은 체험 만료 시각만 추가한다. 공개 가입은 운영자가 승인된 약관·개인정보 처리방침을 설정한 뒤 활성화하고 체험은 별도 설정으로 제어한다. 기존 운영자의 최초 지급 및 HTTPS Compose 배포는 [AUTH-02 런북](AUTH-02_SIGNUP_AND_DEMO.md)을 따른다.

[AUTH-NEXT-06 Turnstile 및 어뷰징 방어](AUTH-NEXT-06_TURNSTILE.md)에서 신규 검증 스키마·격리 QA·별도 운영 승인 항목을 확인한다.

[AUTH-NEXT-07 계정 연결·해제 및 복구](AUTH-NEXT-07_ACCOUNT_SECURITY.md)에 V24, 로그인 수단 변경, 독립 QA 및 운영 승인 조건을 기록한다.

AUTH-NEXT-08 변경에는 Refresh CSRF 수정, 본인 세션 조회·폐기, JWT 차단 및 V25가 포함된다. 운영 전환 조건은 [세션 관리](AUTH-NEXT-08_SESSION_MANAGEMENT.md)에 기록한다.
