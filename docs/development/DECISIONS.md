# 결정 기록

개별 결정의 시점과 적용 범위는 연결된 PR 또는 상세 문서를 따른다. Accepted는 사용자 승인 또는 채택한 구현을 뜻한다. 운영 적용 상태는 [현재 상태](PROJECT_STATE.md)에 기록한다. 대체한 결정은 Superseded로 남기고 후속 근거를 연결한다.

| ID | 상태 | 배경·결정·대안과 이유 | 영향·근거·재검토 조건 |
| --- | --- | --- | --- |
| DEC-001 | Accepted | Java 21/Spring Boot, MyBatis/MySQL, Flyway를 현행 기준으로 사용한다. 이관 단계에서 다른 ORM·DB를 도입할 필요가 없다. | backend·DB. [PR #2](https://github.com/ki-sd/SakeZuki/pull/2). 스키마 추가는 새 Flyway 버전으로 검토 |
| DEC-002 | Accepted | DB 후보 → LLM 재랭킹 및 공용 캐시를 유지한다. 개인 기록은 조회 시점마다 다시 생성하는 대신 당시 결과를 스냅샷으로 보관한다. | 추천·기록. [공개 UI 검증](../public-ui-validation-2026-11-19.md). 추천 품질이나 캐시 계약 변경 시 검토 |
| DEC-003 | 최초 지급 범위 Superseded · 과금/복구 유지 | 본인·성인확인 후 최초 10크레딧. 새 추천은 캐시 여부와 무관하게 1크레딧, 같은 멱등성 키 재시도 및 30일 기록 재열람은 추가 차감 없음. 실패 예약은 복구. | 인증·원장. [PR #2](https://github.com/ki-sd/SakeZuki/pull/2). 최초 지급 범위는 DEC-014의 승인된 신규 정책 활성화 시 대체. 기존 회원 지급분과 과금·복구·열람 계약을 유지 |
| DEC-004 | Accepted | 기존 OCI ARM64를 운영 대상으로 유지하고 공개 도메인·HTTPS·OAuth는 별도 단계로 진행한다. | 인프라. [운영 상태](PROJECT_STATE.md). 공개 전 ARM64/운영 확인 |
| DEC-005 | Proposed | 원본 외부 URL 장애 해소를 위해 R2와 안정적인 상품 매핑을 검토한다. 원본 URL 교체만 하는 대안과 권리·비용·누락/재실행 대응을 비교한다. | 저장·마이그레이션. [IMG 계획](ROADMAP.md). 출처·재배포 권한과 업로드 승인 후 실제 데이터 처리 |
| DEC-006 | Accepted | 기존 사케 목록 UI를 메인에 복원한다. `/`와 `/sake`에서 검색 화면을 공유해 북마크, 로그인 복귀, 상세 경로를 보존한다. 공개 예시와 추천은 전용 경로에서 제공한다. | [UI-01 라우팅과 URL 계약](UI-01_SEARCH_HOME.md) |
| DEC-007 | Accepted | GitHub를 공통 개발 기록의 기준으로 두고 Codex Cloud Linux를 기본 개발환경으로 준비한다. Windows와 다른 에이전트는 같은 규칙과 Git 이력을 읽는다. | [설정](CLOUD_SETUP.md) · [인수인계](HANDOFF.md). Cloud 기준선 실패 시 도구/권한을 재검토 |
| DEC-008 | Accepted | 작업별 주 개발자, 별도 브랜치·작업 공간, 증거 SHA를 사용한다. 동시 push와 상시 문서 잠금 방식은 피하고 GitHub PR/Issue로 충돌을 조율한다. | [작업 범위](WORKSTREAMS.md) · [QA](../qa/README.md). 공유 자원 변경이 겹치면 작업 순서 재조정 |
| DEC-009 | Proposed | 제보 리비전·승인 이력을 공개 카탈로그에서 분리하고, 내부 PK를 유지하면서 외부 ID를 출처별 연결로 옮긴다. 공개 전 승인 리비전과 상품 식별값의 중복을 검증한다. | [카탈로그 설계](UGC_CATALOG_ARCHITECTURE.md) · 마이그레이션과 도구 호환 검증 후 확정 |
| DEC-010 | Proposed | IMG-03C와 UGC가 이미지 자산·권리·검증된 객체 계약을 공유한다. 객체 저장과 DB 공개 전환은 개별 단계로 기록하고 활성 자산만 전달한다. | [카탈로그 설계](UGC_CATALOG_ARCHITECTURE.md) · [V10 구현 및 초기 제공 정책](IMG-03B-3_IMAGE_ASSETS.md) |
| DEC-011 | Proposed | 내부 PK를 유지하고 대상별 실제 FK 출처 테이블로 전환한다. 백필 검증 이후 레거시 ID에 NULL을 허용하며 신규 Guide 쓰기는 같은 트랜잭션에서 두 표현을 기록한다. | [IMG-03B-1 전환](IMG-03B-1_CATALOG_SOURCES.md) · 구버전 쓰기 작업을 중지한 뒤 전환 |
| DEC-012 | Accepted | `backend/image-core`를 독립 Java 21 라이브러리로 두고 Backend·Tools의 Gradle composite build로 공유한다. 외부 다운로드·권리 정책은 Tools에서 유지한다. | [공통 모듈](IMG-03B-2_IMAGE_CORE.md) · 기존 Docker 컨텍스트 및 Wrapper 보존 |
| DEC-013 | Proposed | 이미지 승인에 기본 비활성 MySQL 작업 큐를 사용한다. 작업 세대 아래 객체 attempt를 연결하고 외부 복사와 최종 공개를 나눈다. | [UGC-02C 승인 계약](UGC-02C_IMAGE_APPROVAL.md) · 독립 QA와 운영 검토 후 활성화 |
| DEC-014 | Accepted · 지급 계약 구현 · 활성화 대기 | 신규 가입 Google·NAVER 전용. 기존 계정 로그인 유지. 잔액 0으로 시작하고 온보딩 및 서버 검증을 마치면 회원당 최초 10크레딧, 14일, 하루 무료 3회. | DEC-003의 최초 지급 및 AUTH-02의 가입 즉시 지급을 새 회원 정책에서 대체. [승인 정책](AUTH-NEXT-01_POLICY.md) · [출시 조건](AUTH-NEXT-01_DELIVERY.md) |


DEC-014 후속 승인으로 소셜 이메일을 선택화하고, 내부 회원 번호와 제공자별 원문 외부 ID를 식별 기준으로 삼는다. 미검증 이메일은 로그인·복구에 사용하지 않는다. [AUTH-NEXT-03A 회원 식별 구조](AUTH-NEXT-03A_MEMBER_IDENTITY.md)

DEC-014의 온보딩 진행은 V19 cohort와 분리한다. 두 방향 중 승인된 정적 예시 하나의 서버 증적을 받은 뒤 최종 검증을 기다린다. [AUTH-NEXT-04 온보딩](AUTH-NEXT-04_ONBOARDING.md)

AUTH-NEXT-09는 음식→사케의 공용 생성 결과에서 동의한 취향으로 순서만 보정한다. 후보와 1위를 유지하고 외부 요청에 프로필 데이터를 추가하지 않는다. [개인화의 적용 근거와 캐시](AUTH-NEXT-09_PERSONALIZED_RECOMMENDATION.md)

- UGC-02B는 승인 입력과 반려·보완 결정을 별도 API 및 원장으로 관리한다. V9 잠금 아래 기존 카탈로그까지 검사하고, 양조장과 정규화한 일본어 이름의 충돌은 현재 검수 단계로 반환한다. [승인 식별·원장 계약](UGC-02B_CATALOG_APPROVAL.md)

## 회원 수명주기

회원 상태의 즉시 비활성화와 개인정보 정리를 분리한다. 운영 탈퇴 활성화, 보존 기한, 재가입 혜택 제한은 별도 승인한다. [10B 구현 경계](AUTH-NEXT-10_MEMBER_LIFECYCLE.md)

## 운영 배포와 A1 증설

PR #42에서 Jenkins·Nginx Blue/Green 구성을 채택했다. 인증 상태는 기존 MySQL의 Spring Session JDBC로 공유하며 2026-12-12 최초 운영 전환을 승인받아 적용했다. 스키마 변경과 기능별 운영 활성화는 별도 승인 대상이다. [구현과 전환 절차](../operations/JENKINS_BLUE_GREEN.md)

[OCI Ampere A1 증설 ADR](../adr/oci-a1-resource-scaling.md)은 Oracle Support의 비용 정책 회신과 두 대의 순차 증설안을 기록한다. 사용자는 두 대의 증설을 확인했다. A1-2 실측과 당월 사용량·복구 등 미확인 항목을 [사전점검](../operations/OCI_A1_PREFLIGHT.md)에 기록했다.

OPS-02는 EC2·QEMU 빌드 경로를 네이티브 GitHub ARM64 발행으로 대체하고 Jenkins를 CD로 한정한다. [하이브리드 CI/CD ADR](../adr/hybrid-cicd-native-arm64.md)

OPS-03에서 마이그레이션 계정과 DML 전용 런타임 계정을 분리하고 런타임 DB TLS를 강제했다. 기존 VIEW DEFINER와 영속 볼륨을 유지한다. 운영 V25 전환 후 V18 앱을 단순 재기동하지 않으며, 다음 호환 릴리스부터 슬롯 롤백을 검증한다. [운영 결과](../operations/OCI_CICD_RUNTIME.md)

## 관리자 검수 화면의 세션과 읽기 응답

UGC-03B는 기존 JWT·Axios 세대 검사와 서버의 현재 회원 상태 및 역할 검사를 사용한다. 관리자 화면은 서버 권한 확인 후 세대별 전용 QueryClient를 생성한다. 별도 탭의 명시적 로그인·로그아웃은 동일 출처 브라우저 채널에서 변경 사실만 알린다. 관리자 화면은 이 이벤트를 받으면 로컬 세대를 무효화한다. 기존 카탈로그 표시명은 페이지를 결정한 뒤 PK 조인으로 조회하고, 최종 영수증은 V13 승인 원장과 V14 완료 작업을 읽는다. 명시적 관리자 복구 검증은 별도 쿼리 번호로 시작한다. Worker는 V14 인덱스에서 만기 후보가 있을 때만 기존 단일 이미지 permit을 시도한다. [UGC-03B 계약](UGC-03B_ADMIN_REVIEW_UI.md) · [QA 근거](UGC-03B_QA_PR21.md)


## UGC-04A Guide 및 UGC의 카탈로그 쓰기

기존 V9 잠금 아래에 Guide 역방향 이름 검사를 추가하고 v1 정규화와 해시를 독립 Java 모듈로 공유한다. 새로운 키가 충돌하면 검수 JSON을 남기고 그래프 트랜잭션을 롤백한다. 수집 쓰기는 버전 모드와 스키마 preflight를 요구하며 미지원 레거시 배치 진입점을 차단한다. 구버전 자격증명 폐기와 승인된 산출물 제한은 운영 전환에서 수행한다. [설계 및 최소 권한](UGC-04A_CATALOG_SAFETY.md) · [제한 Migrator와 Guide 개명 결정](UGC-04A_QA_PR22.md)


## UGC-04B 운영 전환과 복구

쓰기 동결과 기존 프로세스 종료, 백업 복원 및 제한 Migrator를 별도 격리 환경에서 검증한다. 기본 DEFINER 전략은 필요한 권한을 유지한 채 로그인을 잠그는 방식이다. V14 데이터에 새 사용자 쓰기가 들어온 뒤에는 현 스키마 전진 복구를 우선하고, 백업 시점으로 복원하려면 이후 DB와 객체의 변경을 대조한다. [전환 런북](../operations/UGC_ROLLOUT_RUNBOOK.md) · [복구 런북](../operations/UGC_BACKUP_RECOVERY_RUNBOOK.md)

## IMG-03C 실행 승인 경계

IMG-03C-1은 DB 읽기 전용으로 계획을 생성한다. 권리·상품 검수 입력과 계획 해시는 실행기 권한과 별개다. IMG-03C-2는 V10 자산·권리·정합성 확인을 재사용하고 이관용 승인·세대를 UGC 제보 큐와 별도로 정의한다. [IMG-03C 계획과 실행기 인수인계](IMG-03C_CATALOG_IMAGE_MIGRATION.md)

## IMG-SOURCE 후속 조사

Accepted (2026-11-30 사용자 결정). 기존 카탈로그 대표 이미지는 승인된 출처에서 바이트를 내려받아 기존 V10/R2 STAGING·DELIVERY 계약으로 저장한 후 자체 공개 경로로 제공한다. 외부 hotlink는 이관 완료 목표에서 제외하고, 기존 URL은 출처·감사에 보존한다. 적용은 이용 권리·상품 매핑·검증된 객체 및 별도 실행 승인을 전제로 한다. [조사·재현 및 승인 조건](IMG-SOURCE_GUIDE_IMAGE_RECOVERY.md)

## IMG-03C-2A 입력과 저장 경계

[IMG-03C-2A WebP 입력](IMG-03C-2A_WEBP_INPUT_COMPATIBILITY.md)에서 w=800 우선·승인된 w=400 대체, WebP 정규화와 V10 원본 MIME 제약을 확인한다. 원본 WebP를 정규화된 JPEG/PNG로 치환해 원장에 기록하지 않는다. IMG-03C-2B의 DB 연결에는 원본 추적 변경 승인과 신뢰된 권리 원장이 필요하다.

## IMG-03C-2B 실행 경계

V15 원본 WebP MIME 확장 및 V16 개인 이용 실행·작업 모델을 적용한다. 사용자의 실행 승인과 제3자 공개 권리를 분리하고, 실제 외부 요청·개발 R2 실기는 별도 단계로 진행한다. [IMG-03C-2B 개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md)

## IMG-03D 운영 이미지 이관

기존 개인 이용 이관 원장과 저장 계약에 전체 실행을 추가한다. Run·승인은 한 번 만들고 Worker JVM 하나에 최대 두 작업을 둔다. 전역 원본 요청 제한과 직렬 이미지 변환으로 원본과 OCI의 부하를 제한하며 R2 입출력은 병렬로 진행한다. 별도 checkout 및 tmux에서 운영자가 실행하고, 운영 DB 계획·백업·복원과 권리 범위를 먼저 검증한다. [실행 및 복구 계약](IMG-03D_OPERATING_IMAGE_MIGRATION.md)

DEC-014의 크레딧 이행과 예약은 V22 지급분·원장 기준점을 사용한다. 무료 사용 날짜는 Asia/Seoul이며 차감 범주·비용을 예약에 귀속한다. [AUTH-NEXT-05 크레딧 생명주기](AUTH-NEXT-05_CREDIT_LIFECYCLE.md)

## AUTH-NEXT-06 검증 및 지급

MySQL의 시도·토큰 고유성과 실행 임대를 양 슬롯이 공유한다. 외부 검증 뒤 기존 지급에서 소비하고, 가입과 최초 지급은 기본 비활성으로 유지한다. [AUTH-NEXT-06 Turnstile 및 어뷰징 방어](AUTH-NEXT-06_TURNSTILE.md)

[AUTH-NEXT-07 계정 연결·해제 및 복구](AUTH-NEXT-07_ACCOUNT_SECURITY.md)에 V24, 로그인 수단 변경, 독립 QA 및 운영 승인 조건을 기록한다.

## AUTH-NEXT-08 인증 세션

정상 Refresh 및 Bearer 읽기에서 CSRF 세션을 유지한다. 폐기 커밋 후 새 Bearer 요청을 차단하며, 기존 JWT에 family가 없으면 유효한 Refresh로 전환한다. V24 이하 슬롯은 V25 전환 후 사용할 수 없다. [세션 보안 결정과 QA](AUTH-NEXT-08_SESSION_MANAGEMENT.md)

## OPS-NEXT-05 FINAL

- 유지보수는 요청 시 파일로 검사한다. 정지 슬롯의 DNS에 의존하는 사전 reload를 복구 경로에서 제거한다. 슬롯을 시작해 직접 readiness를 확인한 뒤 기존 Nginx reload와 worker drain을 완료하고 공개 검증으로 이어간다.
- HTTPS 실패 시 다시 유지보수와 writer 차단을 시도한다. 공개 경로 확인 실패를 이유로 writer 차단을 건너뛰지 않는다. DDL 이후에는 이전 Flyway 이력을 전제로 하는 복구를 호출하지 않는다.
- 운영자 소유 실행기 교체를 별도 승인 단계로 유지한다. 자동 다운로드 설치 또는 정적 upstream의 전면적인 DNS 구성 변경은 이번 장애에 필요한 변경보다 범위가 크므로 채택하지 않았다. [장애 근거와 대안](OPS-NEXT-05_FINAL.md)
