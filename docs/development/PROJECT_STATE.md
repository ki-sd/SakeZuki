# 현재 프로젝트 상태

2026-11-30 KST 기록. 저장소 기준 `main@5eb51245dd542627d13f52ac983e04d52bd600ee`. 세션 시작 시 다시 확인한다.

| 영역 | main 구현 및 상태 |
| --- | --- |
| backend | Java 21, Spring Boot 4.1.2, Spring AI 2.0.1, Spring Security, MyBatis. 사케 검색·상세, 양방향 추천, 본인확인·크레딧·기록 API |
| frontend | Next.js App Router, React 19, TypeScript, TanStack Query. 검색 홈, 상세·추천·마이페이지·무료 편집 예시 4건 |
| DB | MySQL 8.4, main의 Flyway V1–V14. 초기·회원·크레딧, 카탈로그 출처, 이미지 자산, 제보·관리자 결정 및 공개 승인 원장. V14 이미지 승인 작업은 기본 비활성 |
| 추천 | DB 후보를 Gemini가 재랭킹하고 공용 캐시를 활용. 유료 추천은 개인 스냅샷과 분리. 같은 조건의 유효한 개인 기록을 먼저 제시하고 무료 재열람 또는 새 추천 선택 |
| 권한·크레딧 | Google OAuth2·JWT, refresh 회전과 재사용 탐지. 본인·성인확인 완료 시 최초 10크레딧, 캐시 여부와 무관하게 새 추천 1크레딧. 예약·확정·실패 복구와 멱등성 유지. 개인 기록 30일 무료 재열람 |
| 외부 연동 | 본인확인 실제 사업자·PG 미연동. 공개 예시는 수동 편집 데이터이며 생성/차감 없음 |
| 이미지 및 수집 | 이미지 URL과 실패 시 대체 UI 사용. tools의 수집·파싱·번역은 별도 Gradle 모듈. 기존 외부 URL 로딩 장애 보고. Tools의 R2 저장 파이프라인이 main에 반영됐으며 Windows 개발 버킷 핵심 검증을 통과했다. IMG-03B-1 출처 구조는 main에 병합됐다. 공통 이미지 모듈은 main에 병합됐다. IMG-03B-3 자산 기반은 PR #15로 main에 병합됐다. 사용자 제보 Backend는 PR #16, 관리자 검수 Backend는 최종 독립 QA 후 PR #17에서 병합됐다. [IMG-03A-IT](IMG-03A_IT_R2_SMOKE.md) · [카탈로그 설계](UGC_CATALOG_ARCHITECTURE.md) |

PR #2 인증·크레딧은 main에 병합됐다. PR #3은 선행 브랜치에 병합됐고, PR #4가 그 결과를 main에 반영했다. 아래 CI는 PR #4 head `70710bb5964f4e42ae56be02f22ff82a1377907b` 대상이다. main 병합 커밋과 SHA는 다르며 Git tree는 동일하다. backend 28 + MySQL 24, frontend 16, Chromium 9 및 Linux Docker HTTP/HTTPS 통과가 기록돼 있다. [PR #2](https://github.com/ki-sd/SakeZuki/pull/2) · [PR #3](https://github.com/ki-sd/SakeZuki/pull/3) · [PR #4](https://github.com/ki-sd/SakeZuki/pull/4) · [CI](https://github.com/ki-sd/SakeZuki/actions/runs/44987630641)

DEV-01에서 게시된 Cloud 환경 복원과 개발 기준선을 확인했다. Cloud의 공개 컨테이너 빌드 제약과 동일 Git tree에 대한 CI 결과는 [DEV-01 검증 기록](CLOUD_SETUP.md#dev-01-cloud-기준선)을 참조한다.

UGC-03A는 독립 QA PASS, UGC-03B는 독립 CONDITIONAL PASS와 동일 HEAD 구현 E2E·CI 근거로 각각 main에 병합됐다. UGC-04A는 최종 독립 PASS 후 main에 병합됐다. UGC-04B는 최종 독립 QA PASS(사용자 제공) 후 main에 병합됐다. UGC 개발 트랙의 기능 통합과 격리 전환·복구 리허설이 완료됐다. 실제 배포, 권한 변경, 운영 점검 SQL과 덤프 리베이스 개선은 OPS에 남아 있다. [PR #22 최종 판정](UGC-04A_QA_PR22.md#최종-독립-검증-및-병합) · [UGC-04B](UGC-04B_OPERATIONAL_READINESS.md)

UI-01은 PR #24로 병합됐다. [라우팅과 독립 QA](UI-01_SEARCH_HOME.md)

IMG-03C-1은 PR #25로 main에 병합됐다. 읽기 전용 이미지 인벤토리와 계획을 제공한다. 실제 이관 및 R2 검증은 후속 단계다. [IMG-03C 계획과 실행기 인수인계](IMG-03C_CATALOG_IMAGE_MIGRATION.md)

[IMG-03C-2A WebP 입력](IMG-03C-2A_WEBP_INPUT_COMPATIBILITY.md) 은 PR #27로 병합됐으며 합성 입력 기반 정규화와 V10 원본 MIME의 차단 근거를 제공한다.

[AUTH-NEXT-09](AUTH-NEXT-09_PERSONALIZED_RECOMMENDATION.md)는 음식→사케의 기존 추천 순서에 선택형 취향 보정을 추가한다. 이 구현은 운영 기본 비활성이며 공개 가입과 최초 지급 정책은 기존 승인 범위를 따른다.

## 사용자 제공 운영 기록

OCI AlwaysFree-A1-2, Ubuntu 24.04 LTS ARM64, 1 OCPU / RAM 6GB / swap 2GB. Docker와 Compose, MySQL·Spring Boot·Next.js·Nginx가 기동했고 Flyway V1-V5 및 MySQL 영속 볼륨이 확인됐다. Backend HTTP 200/UP, frontend HTTP 200, SSH 터널로 내부 접근 가능하다고 사용자가 확인했다. 사케 10,337건 중 이미지 URL 보유 4,037건, 미보유 6,300건이다.

운영 배포 SHA는 미확인이다. 이미지 URL 보유 수는 실제 표시 성공 수가 아니다. IMG-01에서 Flyway 시드의 URL 보유 수를 재현했다. 원본 응답은 Cloud 프록시에서 차단돼 개편·권리 여부는 미확인이다. [IMG-01 조사](IMG-01_IMAGE_SOURCES.md) 공개 도메인·HTTPS·운영 OAuth·Jenkins 연결은 미완료다. 운영 서버를 이번 개발 인수인계 작업에서 다시 검사하지 않았다. [OCI 배포 절차](../oci-public-deployment.md) · [후속 계획](ROADMAP.md)

## IMG-SOURCE 후속 조사

기존 V2 URL 4,037건은 신규 경로 후보를 생성할 수 있다. 사용자 표시 3건과 코드 분석에서 얻은 후보 주소가 일치했고, Antigravity가 별도 환경에서 신규 표본 19건을 실측했다. 전체 복구율과 이미지 이용 권리는 미확인이다. 신규 V10 전환 경로는 다운로드 후 R2 저장 방식으로 진행할 계획이다. [조사·재현 및 승인 조건](IMG-SOURCE_GUIDE_IMAGE_RECOVERY.md)

## IMG-03C-2B 실행 경계

V15 원본 WebP MIME 확장 및 V16 개인 이용 실행·작업 모델을 적용한다. 사용자의 실행 승인과 제3자 공개 권리를 분리하고, 실제 외부 요청·개발 R2 실기는 별도 단계로 진행한다. [IMG-03C-2B 개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md)

PR #28의 R14 공개·개인 목록 503 및 지속 대체 이미지 문제에 공용 큐와 제한된 재시도를 적용했다. [재현·복구 검증](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md#r14-관리-이미지-목록-전달-회귀)을 확인한다. PR 전체 독립 QA와 IMG-03C-IT는 별도 검증이다.

PR #28 독립 QA의 R14 조건부 판정과 대량 CLI·R16·혼합 로그아웃 후속 결과는 [독립 QA 후속](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md#pr-28-독립-qa-후속)에 기록했다.

IMG-03C-IT는 사용자 OCI 실측에서 실제 이관과 소유자 API가 각각 20/20 PASS다. 실제 브라우저의 소유자 표시·비소유자 미표시까지 확인했다. [PR #32](https://github.com/ki-sd/SakeZuki/pull/32)는 main 커밋 `d82a678225e4b01aa2a0103289dad39932d6f227`에 병합됐다. [실측 및 최종 QA](IMG-03C_IT_OCI_PREFLIGHT.md#oci-api-실측과-pr-32-최종-qa)

IMG-03D는 실제 운영 카탈로그를 1개 Run과 기본 2스레드로 처리하는 [운영 이관 도구와 런북](IMG-03D_OPERATING_IMAGE_MIGRATION.md)을 추가한다. 운영 데이터의 범위와 계정·TLS·백업 복구 및 실행 승인 확인이 남아 있다.

## AUTH-01 운영 가입

사용자 제공 운영 기록 기준 PR #33 배포와 V16 적용이 완료됐다. 회원은 0명이며 Google 인증 이후 가입 약관 설정이 비어 가입 완료가 차단됐다. AUTH-01의 V17과 승인 약관 적용, 실제 운영자 가입 및 IMG-03D 소유자 확인은 [가입·배포 안내](AUTH-01_SIGNUP_POLICY.md)를 따른다.

AUTH-01이 PR #34로 병합됐다. 사용자는 정식 약관·PASS·SMS·이메일 가입을 보류했다. V17 운영 적용과 초기 계정 생성, MySQL TLS 및 이관 역할 준비는 [AUTH-01B 런북](AUTH-01B_INITIAL_OWNER.md)을 따른다.

사용자 제공 운영 기록 기준 PR #35 배포, V17, 운영 회원 1번, MySQL TLS·이관 역할 준비 및 IMG-03D 전체 실행이 완료됐다. 검증 객체 4,036건의 공개 전환은 [IMG-04](IMG-04_PUBLIC_CATALOG_IMAGES.md)에서 다룬다.

## AUTH-NEXT-01 승인 정책과 현재 동작

Google·NAVER 소셜 신규 가입과 온보딩 지급을 승인 정책으로 기록했다. 현재 main 동작과 후속 구현을 구분한다. 최신 운영 가입 플래그·회원 수·배포 SHA는 UNKNOWN이다. Oracle Support 회신을 기다리는 동안 운영 CI/CD와 배포는 보류한다. [승인 정책](AUTH-NEXT-01_POLICY.md)

## AUTH-02 일반 가입과 체험

이메일·Google 가입과 최초 크레딧 지급, 방문자별 24시간 체험을 준비했다. V18은 체험 만료 시각만 추가한다. 공개 가입은 운영자가 승인된 약관·개인정보 처리방침을 설정한 뒤 활성화하고 체험은 별도 설정으로 제어한다. 기존 운영자의 최초 지급 및 HTTPS Compose 배포는 [AUTH-02 런북](AUTH-02_SIGNUP_AND_DEMO.md)을 따른다.

[AUTH-NEXT-06 Turnstile 및 어뷰징 방어](AUTH-NEXT-06_TURNSTILE.md)에서 신규 검증 스키마·격리 QA·별도 운영 승인 항목을 확인한다.

[AUTH-NEXT-07 계정 연결·해제 및 복구](AUTH-NEXT-07_ACCOUNT_SECURITY.md)에 V24, 로그인 수단 변경, 독립 QA 및 운영 승인 조건을 기록한다.

AUTH-NEXT-08 변경에는 Refresh CSRF 수정, 본인 세션 조회·폐기, JWT 차단 및 V25가 포함된다. 운영 전환 조건은 [세션 관리](AUTH-NEXT-08_SESSION_MANAGEMENT.md)에 기록한다.
