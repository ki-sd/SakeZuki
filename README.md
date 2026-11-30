# SakeZuki

사케의 이름, 원료, 브랜드, 양조장을 탐색하고 음식과 사케를 양방향으로 추천받는 서비스입니다. 음식에서 사케를 추천할 때는 MySQL에서 실제 상품을 조회하고 Gemini가 후보의 순위를 매깁니다. 카탈로그에 없는 상품은 사용자가 제보할 수 있고, 관리자가 검수한 리비전만 공개 데이터에 반영됩니다.

| 개발 기간 | 인원 | 담당 |
| --- | --- | --- |
| 2026.09 - 현재 | 1명 | 기획, 설계, 백엔드, 프런트엔드, 데이터 구축, 인프라, 검증 |

## 주요 기능

- **사케 탐색** — 검색 홈 `/`와 호환 경로 `/sake`에서 이름 검색, 자동완성, 종류 필터, 페이지 이동을 지원합니다. 상세 화면에는 브랜드·양조장, 원료미·정미율 등의 정보를 보여 줍니다. 10,337건은 Flyway V2 시드 기준입니다. [검색 홈 복원](docs/development/UI-01_SEARCH_HOME.md)
- **음식 페어링** — 음식에서 사케 3개를 추천하거나, 선택한 사케에 어울리는 음식과 이유를 제공합니다. 비회원은 제품 정보를 대조해 편집한 무료 예시를 열람할 수 있습니다. [공개 화면 검증](docs/public-ui-validation-2026-11-19.md)
- **회원과 추천 기록** — 이메일 로그인과 Google OAuth2/OIDC를 지원합니다. 신규 AI 추천에는 본인·성인확인 상태와 크레딧을 확인합니다. 마이페이지에서 잔액, 거래 내역, 당시 추천 결과를 확인할 수 있습니다. [인증·크레딧](docs/security-credits-validation-2026-11-19.md)
- **제보와 이미지 검수** — 회원이 사케 정보와 이미지를 제보하면 관리자가 중복·출처·이용 권리를 검토합니다. 관리 화면에서 보완 요청, 반려, 승인, 이미지 승격 재시도 및 중단을 처리할 수 있습니다. [사용자 화면](docs/development/UGC-03A_SUBMISSION_UI.md) · [관리자 화면](docs/development/UGC-03B_ADMIN_REVIEW_UI.md)

## Tech Stack

### Backend

<p>
  <img src="https://img.shields.io/badge/Java_21-ED8B00?style=flat-square&amp;logo=openjdk&amp;logoColor=white" alt="Java 21">
  <img src="https://img.shields.io/badge/Spring_Boot_4.1.2-6DB33F?style=flat-square&amp;logo=springboot&amp;logoColor=white" alt="Spring Boot 4.1.2">
  <img src="https://img.shields.io/badge/Spring_Security-6DB33F?style=flat-square&amp;logo=springsecurity&amp;logoColor=white" alt="Spring Security">
  <img src="https://img.shields.io/badge/MyBatis-000000?style=flat-square" alt="MyBatis">
</p>

### Frontend

<p>
  <img src="https://img.shields.io/badge/Next.js_16.4.6-000000?style=flat-square&amp;logo=nextdotjs&amp;logoColor=white" alt="Next.js 16.4.6">
  <img src="https://img.shields.io/badge/React_19.2.8-61DAFB?style=flat-square&amp;logo=react&amp;logoColor=black" alt="React 19.2.8">
  <img src="https://img.shields.io/badge/TypeScript-3178C6?style=flat-square&amp;logo=typescript&amp;logoColor=white" alt="TypeScript">
  <img src="https://img.shields.io/badge/TanStack_Query-FF4154?style=flat-square&amp;logo=reactquery&amp;logoColor=white" alt="TanStack Query">
  <img src="https://img.shields.io/badge/Axios-5A29E4?style=flat-square&amp;logo=axios&amp;logoColor=white" alt="Axios">
  <img src="https://img.shields.io/badge/Tailwind_CSS-06B6D4?style=flat-square&amp;logo=tailwindcss&amp;logoColor=white" alt="Tailwind CSS">
</p>

### Database

<p>
  <img src="https://img.shields.io/badge/MySQL_8.4-4479A1?style=flat-square&amp;logo=mysql&amp;logoColor=white" alt="MySQL 8.4">
  <img src="https://img.shields.io/badge/Flyway-CC0200?style=flat-square&amp;logo=flyway&amp;logoColor=white" alt="Flyway">
</p>

### Infrastructure

<p>
  <img src="https://img.shields.io/badge/Docker_Compose-2496ED?style=flat-square&amp;logo=docker&amp;logoColor=white" alt="Docker Compose">
  <img src="https://img.shields.io/badge/Nginx-009639?style=flat-square&amp;logo=nginx&amp;logoColor=white" alt="Nginx">
  <img src="https://img.shields.io/badge/Oracle_Cloud_Infrastructure-C74634?style=flat-square" alt="Oracle Cloud Infrastructure">
  <img src="https://img.shields.io/badge/Cloudflare_R2-F38020?style=flat-square&amp;logo=cloudflare&amp;logoColor=white" alt="Cloudflare R2">
</p>

### AI & Data Tooling

<p>
  <img src="https://img.shields.io/badge/Spring_AI_2.0.1-6DB33F?style=flat-square&amp;logo=spring&amp;logoColor=white" alt="Spring AI 2.0.1">
  <img src="https://img.shields.io/badge/Google_Gemini-8E75B2?style=flat-square&amp;logo=googlegemini&amp;logoColor=white" alt="Google Gemini">
  <img src="https://img.shields.io/badge/jsoup-59666C?style=flat-square" alt="jsoup">
</p>

### Testing & CI/CD

<p>
  <img src="https://img.shields.io/badge/JUnit_Jupiter-25A162?style=flat-square&amp;logo=junit5&amp;logoColor=white" alt="JUnit Jupiter">
  <img src="https://img.shields.io/badge/Playwright_Chromium-2EAD33?style=flat-square" alt="Playwright Chromium">
  <img src="https://img.shields.io/badge/GitHub_Actions-2088FF?style=flat-square&amp;logo=githubactions&amp;logoColor=white" alt="GitHub Actions">
</p>

## 아키텍처

Compose 구성의 논리적 요청 흐름입니다. 이미지 승인 Worker는 Spring Boot 내부에서 실행되며, 명시적으로 활성화할 때만 작업을 처리합니다.

```mermaid
flowchart LR
    Browser["브라우저"] --> Proxy["Nginx"]
    Proxy -->|화면| Web["Next.js"]
    Proxy -->|REST API| Api["Spring Boot · Spring Security"]
    Api --> Db["MySQL 8.4"]
    Api -->|추천| Ai["Gemini"]
    Api -->|승인 작업 처리| Worker["이미지 승인 Worker"]
    Worker -->|작업 원장| Db
    Api -->|검증·전달| R2["Cloudflare R2 · STAGING / DELIVERY"]
    Worker -->|검증·승격| R2
    Tools["데이터 처리 Tools"] --> Db
    Api -.-> Core["공통 image-core"]
    Tools -.-> Core
```

## 백엔드 설계와 검증 사례

| 문제 | 설계와 검증 |
| --- | --- |
| AI가 카탈로그 밖의 상품을 추천할 수 있음 | Gemini가 음식 특성을 추출하면 MySQL에서 정규화된 추천 프로필로 후보를 최대 40개 조회합니다. Gemini가 후보를 재랭킹하고, 서버는 조회한 상품 중 서로 다른 3개를 검증해 반환합니다. [후보 SQL](backend/src/main/resources/mapper/recommend/RecommendMapper.xml) |
| 반복 추천의 외부 호출 지연 | 공용 DB 캐시를 적중하면 Gemini 호출을 생략합니다. 과거 동일 요청 표본에서 캐시 미스 **31,449ms**, 히트 **89ms**를 기록했습니다. 개인 기록은 별도 스냅샷으로 저장해 재열람 당시 공용 캐시 변경의 영향을 받지 않게 했습니다. [초기 실측 기록](https://github.com/ki-sd/SakeZuki/blob/5eb51245dd542627d13f52ac983e04d52bd600ee/README.md#3-ai-추천-결과-캐싱) · [추천 기록 검증](docs/security-credits-validation-2026-11-19.md) |
| 동시 요청과 응답 유실로 인한 중복 차감 | 최초 본인확인 시 기본 10크레딧을 한 번 지급합니다. 회원별 계정 잠금과 멱등성 키로 새 추천 1크레딧을 예약하고, 외부 호출 뒤 결과와 원장을 함께 확정합니다. 실패·만료 예약은 한 번만 복구합니다. 캐시 적중 여부와 과금은 독립적이며, 확정된 기록은 30일간 무료로 다시 열 수 있습니다. [동시성·응답 유실 검증](docs/security-credits-validation-2026-11-19.md) |
| 계정 변경 중 이전 요청이 도착함 | Access Token은 메모리에 두고 HttpOnly Refresh 쿠키를 회전시키며 재사용을 탐지합니다. 프런트엔드는 계정과 세션 세대를 대조해 이전 응답과 재시도를 버립니다. JWT 만료 응답과 이미지 미리보기를 지연시킨 Chromium 테스트로 교차 계정 동작을 검증했습니다. [인증 회귀 QA](docs/development/UGC-03A_QA_PR20.md) · [관리자 QA](docs/development/UGC-03B_QA_PR21.md) |
| 관리자 승인과 데이터 수집이 같은 상품을 등록할 수 있음 | 불변 리비전과 검수 이력을 공개 카탈로그에서 분리했습니다. 승인 시 버전과 중복을 다시 확인하고, Guide 쓰기와 공유하는 V9 잠금 아래 카탈로그·승인 원장을 함께 확정합니다. 별도 Backend·Tools JVM 간 경합을 시험했습니다. [승인 계약](docs/development/UGC-02B_CATALOG_APPROVAL.md) · [카탈로그 경합 QA](docs/development/UGC-04A_QA_PR22.md) |
| 저장 응답 유실·손상·권리 변경 | 공통 모듈이 MIME·크기·해상도를 검증하고, SHA-256을 포함한 버전형 키에 조건부 PUT을 수행합니다. 실제 GET으로 바이트와 메타데이터를 확인한 뒤 STAGING에서 DELIVERY로 승격합니다. 공개 제공 시 최신 권리와 참조를 다시 검사해 철회된 자산을 차단합니다. [이미지 자산 계약](docs/development/IMG-03B-3_IMAGE_ASSETS.md) |
| Worker 중단 및 운영 전환 중 정합성 | 승인 Worker는 MySQL의 `SKIP LOCKED`와 임대로 작업을 가져옵니다. I/O는 DB 트랜잭션 밖에서 수행하고, 만료된 작업자의 갱신은 세대 번호로 차단합니다. 재시도 시 검증된 객체를 재사용합니다. Flyway 변경과 Runtime 권한을 분리하고 쓰기 동결, 제한 역할, 백업 복원을 격리 환경에서 리허설했습니다. [Worker 계약](docs/development/UGC-02C_IMAGE_APPROVAL.md) · [운영 복구 리허설](docs/development/UGC-04B_OPERATIONAL_READINESS.md) |

## 데이터베이스 설계

- **카탈로그와 출처** — 사케는 양조장과 연결되며 브랜드는 선택 관계입니다. 내부 상품 키와 `SAKE_SOURCE` 등 출처별 외부 식별자를 분리해 기존 수집 데이터와 신규 제보를 함께 관리합니다.
- **회원과 추천** — 회원·권한·Refresh Token·본인확인 데이터와 크레딧 계정·거래 원장을 관리합니다. 공용 추천 결과와 회원별 요청·시점 스냅샷의 저장 수명을 분리합니다.
- **제보와 이미지** — 제보에 불변 리비전, 첨부, 검수 이벤트, 승인 원장과 작업이 연결됩니다. 이미지 자산, STAGING·DELIVERY 객체, 권리 이력, 공개 대표 이미지 연결은 각자의 상태를 갖습니다. [출처 스키마](docs/development/IMG-03B-1_CATALOG_SOURCES.md) · [UGC 설계](docs/development/UGC_CATALOG_ARCHITECTURE.md)

## 테스트와 QA

GitHub Actions는 JUnit 단위 테스트, 격리 MySQL 통합 테스트, 프런트엔드 단위·타입·빌드 검사, Playwright Chromium E2E, 운영 복구 스모크, Docker HTTP/HTTPS를 실행합니다. 독립 QA 기록에는 승인 경합, 작업자 강제 종료와 복구, 권리 철회 등 집중 재현을 공식 CI와 구분해 남깁니다. [검증 워크플로](.github/workflows/verify.yml) · [독립 QA 안내](docs/qa/README.md) · [운영 복구 검증](docs/development/UGC-04B_OPERATIONAL_READINESS.md)

- **병합된 PR #27** — 대상 HEAD `f0a602b5aa630bc8a6a2f39e257282db5535261a`의 직접 JVM 검증 340건과 동일 HEAD의 CI 성공을 확인했습니다. 해당 트리는 기준 main 병합 커밋과 일치합니다. [검증 문서](docs/development/IMG-03C-2A_WEBP_INPUT_COMPATIBILITY.md#실행-경계와-독립-qa) · [PR #27 CI](https://github.com/ki-sd/SakeZuki/actions/runs/46412508991)
- **검토 중인 PR #28** — HEAD `e315f4f3210ae2c5c06201186ac5c92717ffdde8`의 직접 JVM 348건, 프런트엔드 단위 42건, Chromium 45건 및 동일 HEAD CI가 통과했습니다. 이 수치는 이관 브랜치의 검증 기록이며 전체 독립 QA는 진행 중입니다. [PR #28](https://github.com/ki-sd/SakeZuki/pull/28) · [PR #28 CI](https://github.com/ki-sd/SakeZuki/actions/runs/46464561082)

## 배포 및 현재 상태

| 범위 | 확인한 상태 |
| --- | --- |
| 배포 이력 | 초기에는 AWS EC2 Ubuntu에 배포했습니다. 이후 OCI A1 ARM64에서 Docker Compose 기반 MySQL·Spring Boot·Next.js·Nginx 기동과 SSH 터널을 통한 내부 접근을 확인한 기록이 있습니다. [프로젝트 상태](docs/development/PROJECT_STATE.md) |
| OCI 운영 | 운영 배포 SHA는 미확인입니다. 공개 도메인·HTTPS·운영 Google OAuth도 확인 대기이며, 최신 UGC 기능과 이미지 Worker의 운영 활성화는 별도입니다. [공개 배포 준비](docs/oci-public-deployment.md) |
| 이미지 | Windows 개발 버킷에서 합성 JPEG·PNG의 조건부 PUT, GET, SHA-256 검증을 확인했습니다. main에는 읽기 전용 이관 계획과 WebP 입력 정규화가 반영됐습니다. 기존 카탈로그의 영속 개인 이관 실행기와 소유자 전용 제공은 PR #28에서 검토 중이고 전체 실이미지 이관은 미실행입니다. [개발 버킷 검증](docs/development/IMG-03A_IT_R2_SMOKE.md) · [이관 계획](docs/development/IMG-03C_CATALOG_IMAGE_MIGRATION.md) · [PR #28](https://github.com/ki-sd/SakeZuki/pull/28) |
| 본인확인·결제 | 본인·성인확인 상태 검사와 크레딧 원장은 구현돼 있습니다. 실제 본인확인 사업자와 PG는 미연동이고, 승인된 약관 설정이 없으면 신규 가입을 제한합니다. [인증·크레딧 검증](docs/security-credits-validation-2026-11-19.md) |

## 프로젝트 구조

```text
backend/                    Spring Boot API 및 Flyway 마이그레이션
  image-core/               이미지 검증·변환·저장 공통 Java 모듈
  catalog-identity/         상품명 정규화와 식별 규칙 공통 모듈
frontend/                   Next.js App Router 화면, 단위·브라우저 테스트
tools/                      데이터 수집·정제·번역, 이미지 분석·계획
nginx/                      리버스 프록시 설정
scripts/                    격리 통합 하네스 및 운영 점검 도구
docs/                       개발 설계, QA 증거 및 운영 런북
.github/workflows/          GitHub Actions
docker-compose.yaml         MySQL, Backend, Frontend, Nginx
```

## 로컬 실행

Java 21, Node.js 24와 npm, Docker Compose가 필요합니다. Backend와 Tools는 각 모듈의 Gradle Wrapper를 사용합니다.

```bash
git clone https://github.com/ki-sd/SakeZuki.git
cd SakeZuki
cp .env.example .env
```

루트 `.env`에서 `MYSQL_DATABASE`, `MYSQL_USER`, `MYSQL_PASSWORD`, `MYSQL_ROOT_PASSWORD`와 개발용 `JWT_SECRET`을 설정합니다. JWT에는 Base64로 인코딩한 독립 32바이트 이상 난수를 사용합니다. Backend 설정은 AI 및 OAuth 클라이언트 초기화에도 `GEMINI_API_KEY`, `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` 값을 읽습니다. 공개 탐색만 확인할 때는 로컬·격리 환경에서 외부 호출을 유발하지 않는 테스트용 값으로 시작할 수 있습니다. 실제 추천과 Google 로그인에는 개발 자격증명이 필요합니다. 지도 키는 선택이며 `frontend/.env.local.example`을 참고합니다. R2와 이미지 승인 Worker 활성화는 별도 설정입니다. [환경 예시](.env.example) · [Cloud·Windows 설정](docs/development/CLOUD_SETUP.md)

```bash
docker compose up -d --wait mysql
(cd backend && bash ./gradlew bootRun)    # 터미널 1 · localhost:8080
(cd frontend && npm ci && npm run dev)    # 터미널 2 · localhost:3000
```

MySQL은 호스트의 `127.0.0.1:3307`에 연결됩니다. Backend 기동 시 Flyway가 현재 main의 V1-V14를 적용하고 V2 시드를 구성합니다. 전체 구성으로 실행하려면 개별 개발 서버를 대신해 `docker compose up --build -d`를 사용하고 `http://localhost`로 접속합니다. Google 로그인을 확인하는 경우 콜백 URI와 프런트엔드 출처를 실제 접속 주소에 맞춥니다. [Compose 설정](docker-compose.yaml) · [배포 절차](docs/oci-public-deployment.md)

## 문서와 다음 작업

- **개발 시작** — [저장소 규칙](AGENTS.md) · [인수인계](docs/development/HANDOFF.md) · [프로젝트 상태](docs/development/PROJECT_STATE.md)
- **설계와 검증** — [인증·크레딧](docs/security-credits-validation-2026-11-19.md) · [카탈로그 제보](docs/development/UGC_CATALOG_ARCHITECTURE.md) · [이미지 자산](docs/development/IMG-03B-3_IMAGE_ASSETS.md)
- **운영 절차** — [OCI 배포](docs/oci-public-deployment.md) · [UGC 전환](docs/operations/UGC_ROLLOUT_RUNBOOK.md) · [백업·복구](docs/operations/UGC_BACKUP_RECOVERY_RUNBOOK.md)

다음 단계는 이용 범위를 확인한 표본의 개발 R2 이관 실기, OCI ARM64 운영 전환과 복구 검증, 실제 본인확인·결제 사업자 연동입니다. [로드맵](docs/development/ROADMAP.md)

## Developer

기승도 (ki-sd) · Java/Spring Backend Developer

- [GitHub](https://github.com/ki-sd)
- [Blog](https://ki-sd.tistory.com/)
