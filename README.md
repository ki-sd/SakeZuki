# SakeZuki

SakeZuki는 사케를 검색하고 음식과 사케의 조합을 추천받는 웹 서비스입니다. 2026년 9월부터 혼자 개발하고 있습니다. 기획과 설계부터 백엔드·프런트엔드 구현, 데이터 구축, 인프라 구성과 테스트까지 직접 맡았습니다.

## 주요 기능

- 홈에서 사케 이름을 검색하면 자동완성 후보가 나옵니다. 종류별로 목록을 좁혀 페이지 단위로 살펴볼 수 있고, 상품을 고르면 원료미, 정미율, 브랜드, 양조장 등이 나옵니다. 기존 `/sake` 경로도 사용할 수 있으며, 초기 데이터에는 사케 10,337건이 들어 있습니다.
- 음식 이름을 입력하면 어울리는 사케 3개를, 사케를 고르면 어울리는 음식과 그 이유를 추천합니다. 로그인 없이도 실제 상품 정보를 바탕으로 편집한 무료 추천 예시를 볼 수 있습니다.
- 이메일이나 Google 계정으로 로그인할 수 있습니다. AI 추천을 새로 요청하면 서버가 본인·성인확인 상태와 크레딧을 확인합니다. 마이페이지에는 잔액과 거래 내역, 이전 추천이 표시됩니다.
- 목록에 없는 사케는 사진과 함께 제보할 수 있습니다. 관리자는 중복 상품과 출처, 사진의 이용 권리를 살펴본 뒤 보완을 요청하거나 반려·승인할 수 있습니다. 관리 화면에서 이미지 승인 작업의 상태를 보고 필요한 경우 재시도하거나 중단할 수 있습니다.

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
  <img src="https://img.shields.io/badge/Jenkins-D24939?style=flat-square&amp;logo=jenkins&amp;logoColor=white" alt="Jenkins">
</p>

## 아키텍처

Nginx가 화면 요청은 Next.js로, API 요청은 Spring Boot로 전달합니다. 이미지 승인 Worker는 Spring Boot 안에서 실행되며 설정에서 활성화할 수 있습니다.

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

## Technical Points

### 실제 사케를 후보로 추천하기

추천 결과에서 상품 상세로 바로 이동할 수 있도록 MySQL에서 후보를 고릅니다. Gemini가 사용자가 입력한 음식의 특징을 분석하면 서버는 정미율과 알코올 도수 등을 정규화한 추천 프로필에서 후보를 최대 40개 조회합니다. Gemini가 순위를 다시 매기면 서버는 최종 결과가 후보에 포함된 서로 다른 상품 3개인지 확인합니다. [후보 조회 SQL](backend/src/main/resources/mapper/recommend/RecommendMapper.xml)

같은 조건의 추천에 Gemini를 다시 호출하지 않도록 결과를 MySQL에 캐시합니다. 같은 요청을 비교한 한 사례에서는 캐시가 없을 때 31,449ms, 캐시에 결과가 있을 때 89ms가 걸렸습니다. 회원이 이전 추천을 열면 당시 결과를 그대로 볼 수 있도록 개인 기록은 별도 스냅샷으로 저장합니다. [당시 측정 기록](https://github.com/ki-sd/SakeZuki/blob/5eb51245dd542627d13f52ac983e04d52bd600ee/README.md#3-ai-추천-결과-캐싱)

### 크레딧 차감과 로그인 세션

기존 계정의 본인확인과 신규 소셜 가입자의 온보딩은 각 지급 정책을 따릅니다. 신규 정책은 온보딩과 서버 검증을 마치면 최초 10크레딧을 지급하도록 구현했으며, 신규 공개 가입과 지급은 기본 비활성입니다. 새 추천은 공용 캐시에 결과가 있어도 1크레딧을 사용하고, 이미 받은 추천은 30일간 무료로 다시 볼 수 있습니다. 서버는 회원별 계정을 잠가 크레딧을 예약한 뒤, 트랜잭션을 마치고 추천을 생성합니다. 추천이 끝나면 결과와 원장을 함께 확정합니다. 확정 후 응답이 유실되면 같은 멱등성 키로 결과를 다시 받을 수 있고, 실패하거나 만료된 예약은 한 번만 복구합니다.

Google 로그인에는 OAuth2/OIDC를 사용합니다. Access Token은 브라우저 메모리에 두고 Refresh Token은 HttpOnly 쿠키로 관리합니다. 갱신할 때 토큰을 회전시키고 이전 토큰의 재사용을 감지합니다. 계정을 바꾸는 중에 이전 요청의 응답이 늦게 도착할 수 있어, 응답을 반영하거나 요청을 재시도하기 전에 회원과 세션 세대를 다시 확인합니다.

### 제보 승인과 카탈로그 쓰기

제보 내용은 공개 카탈로그와 분리하고, 수정할 때마다 새 리비전을 남깁니다. 관리자가 승인하면 서버는 검수한 리비전의 버전과 중복 여부를 다시 확인합니다. 승인과 데이터 수집이 동시에 같은 상품을 등록할 수 있으므로 두 경로가 카탈로그 쓰기 잠금을 공유합니다. 승인된 상품과 승인 원장은 같은 트랜잭션에서 저장합니다.

### 이미지 저장과 작업 복구

외부 주소가 바뀌어도 저장한 이미지를 자체 경로로 제공할 수 있도록 이미지 저장 방식을 설계했습니다. 공통 이미지 모듈에서 MIME, 크기, 해상도를 검사하고 SHA-256을 포함한 버전형 키에 조건부 PUT을 수행합니다. 저장된 객체는 GET으로 다시 읽어 바이트와 메타데이터를 확인합니다. 제보 이미지는 STAGING에 두고 검수 후 DELIVERY로 옮깁니다. 공개 요청을 받을 때도 이미지 연결과 최신 권리를 확인해 철회된 이미지의 제공을 막습니다. [이미지 저장과 제공](docs/development/IMG-03B-3_IMAGE_ASSETS.md)

기존 카탈로그 이미지에는 이관 계획과 WebP 변환 도구를 마련했습니다.

이미지 승인 Worker는 MySQL의 `SKIP LOCKED`로 작업을 가져와 임대(Lease)를 받습니다. 저장소 I/O는 DB 트랜잭션 밖에서 수행합니다. 작업자가 중단되면 임대 만료 뒤 다른 작업자가 이어받을 수 있고, 이전 작업자가 뒤늦게 돌아와도 세대 번호(Fencing)가 맞지 않으면 결과를 확정할 수 없습니다. 재시도할 때는 이미 저장한 객체를 확인해서 재사용합니다.

스키마 변경은 Flyway로 관리합니다. 마이그레이션 계정과 애플리케이션 실행 계정을 나눠 각 역할에 필요한 권한만 부여하도록 구성했습니다. 실제 운영 DB를 별도 MySQL 환경에 복원해 V18에서 V25로 이행한 뒤, 쓰기를 멈추고 최종 백업을 확보해 운영 전환을 마쳤습니다.

## 데이터베이스 설계

사케는 양조장에 연결하고, 브랜드는 필요한 경우에 연결합니다. 내부 상품 키와 `SAKE_SOURCE` 등 출처별 외부 식별자를 분리해 기존 수집 데이터와 신규 제보를 함께 관리합니다.

회원 영역에는 권한, Refresh Token, 본인확인 데이터와 크레딧 계정·거래 원장을 둡니다. 공용 추천 캐시와 회원별 요청·스냅샷은 보존 기간을 각각 관리합니다.

제보에는 불변 리비전, 첨부, 검수 이벤트, 승인 원장과 작업을 연결합니다. 이미지 자산과 STAGING·DELIVERY 객체, 권리 이력, 공개 대표 이미지 연결은 각각 상태를 관리합니다.

## Testing & CI/CD

백엔드는 JUnit으로 서비스 로직을, 실제 MySQL로 DB 동작을 검증합니다. 프런트엔드는 단위 테스트와 Playwright Chromium으로 확인합니다. GitHub Actions에서 이 테스트를 실행하고 타입 검사와 빌드, Docker 환경의 HTTP·HTTPS 기동도 확인합니다.

남은 크레딧이 한 개일 때 요청이 몰리는 상황, 별도 Backend·Tools 프로세스의 등록 경합, 계정 전환 중 지연된 응답, 이미지 권리 철회와 작업자 종료 후 복구도 테스트합니다. [GitHub Actions 워크플로](.github/workflows/verify.yml)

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

루트 `.env`에서 `MYSQL_DATABASE`, `MYSQL_USER`, `MYSQL_PASSWORD`, `MYSQL_ROOT_PASSWORD`와 개발용 `JWT_SECRET`을 설정합니다. JWT에는 Base64로 인코딩한 독립 32바이트 이상 난수를 사용합니다. Backend 설정은 AI 및 OAuth 클라이언트 초기화에도 `GEMINI_API_KEY`, `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` 값을 읽습니다. 공개 탐색만 확인할 때는 로컬·격리 환경에서 외부 호출을 유발하지 않는 테스트용 값으로 시작할 수 있습니다. 실제 추천과 Google 로그인에는 개발 자격증명이 필요합니다. 지도 키는 선택이며 `frontend/.env.local.example`을 참고합니다. R2와 이미지 승인 Worker 활성화는 별도 설정입니다. [환경 예시](.env.example)

```bash
docker compose up -d --wait mysql
(cd backend && bash ./gradlew bootRun)    # 터미널 1 · localhost:8080
(cd frontend && npm ci && npm run dev)    # 터미널 2 · localhost:3000
```

MySQL은 호스트의 `127.0.0.1:3307`에 연결됩니다. Backend를 시작하면 Flyway가 필요한 마이그레이션을 적용합니다. 빈 DB라면 초기 사케 데이터도 함께 들어갑니다. 전체 구성으로 실행하려면 개별 개발 서버를 대신해 `docker compose up --build -d`를 사용하고 `http://localhost`로 접속합니다. Google 로그인을 확인하는 경우 콜백 URI와 프런트엔드 출처를 실제 접속 주소에 맞춥니다. [Compose 설정](docker-compose.yaml)

## Deployment

처음에는 AWS EC2의 Ubuntu 환경에 배포했고, 이후 OCI ARM64에 Docker Compose로 서비스를 띄워 내부 접속을 확인했습니다. Nginx가 화면과 API 요청을 받아 각각 Next.js와 Spring Boot로 전달하며, MySQL도 별도 컨테이너에서 실행합니다.

저사양 OCI 인스턴스에서 이미지 빌드까지 처리하지 않도록 GitHub Actions의 네이티브 ARM64 Runner에서 테스트·빌드·GHCR 발행을 수행하고, Jenkins는 배포만 조율하도록 분리했습니다. 전용 Agent는 성공한 main 실행의 릴리스 매니페스트, 이미지 digest, Git revision, Flyway tree를 확인한 뒤 제한 SSH로 OCI에 배포를 요청합니다.

```mermaid
flowchart LR
    Main["GitHub main"] --> CI["GitHub Actions · ARM64"]
    CI --> Registry["GHCR"]
    CI --> Manifest["Release Artifact"]
    Controller["Jenkins Controller"] --> Agent["전용 Deployment Agent"]
    Manifest --> Agent
    Agent -->|제한 SSH| Deploy["OCI A1-2 배포 엔진"]
    Registry -->|digest Pull| Deploy
    Deploy --> Proxy["Nginx"]
    Proxy --> Blue["Blue · Backend / Frontend"]
    Proxy -.-> Green["Green · 후속 슬롯"]
    Blue --> DB["공용 MySQL · Spring Session JDBC"]
    Green --> DB
```

2026년 12월 12일 실제 운영 DB 복원과 V25 마이그레이션, 최초 Blue 슬롯 기동, 공개 HTTPS 전환, Jenkins 자동 배포 활성화를 완료했습니다. 운영 Pipeline은 이미 활성인 릴리스를 정상적으로 건너뛰었습니다. 후속 슬롯 간 자동 전환과 롤백은 다음 호환 릴리스에서 확인할 예정입니다.

실제 본인확인 사업자와 결제(PG) 연동은 아직 남아 있습니다. [CI/CD 운영 결과](docs/operations/OCI_CICD_RUNTIME.md) · [하이브리드 CI/CD 결정](docs/adr/hybrid-cicd-native-arm64.md) · [Blue/Green 운영 런북](docs/operations/JENKINS_BLUE_GREEN.md)

## Documentation

- [로컬 개발 환경과 실행](docs/development/CLOUD_SETUP.md) · [개발 인수인계](docs/development/HANDOFF.md)
- [인증과 크레딧](docs/security-credits-validation-2026-11-19.md) · [계정 전환 QA](docs/development/UGC-03A_QA_PR20.md) · [관리자 화면 QA](docs/development/UGC-03B_QA_PR21.md)
- [제보와 승인 설계](docs/development/UGC_CATALOG_ARCHITECTURE.md) · [카탈로그 출처](docs/development/IMG-03B-1_CATALOG_SOURCES.md) · [승인 Worker](docs/development/UGC-02C_IMAGE_APPROVAL.md)
- [개발 R2 연동](docs/development/IMG-03A_IT_R2_SMOKE.md) · [이미지 이관 계획](docs/development/IMG-03C_CATALOG_IMAGE_MIGRATION.md)
- [OCI 배포 설정](docs/oci-public-deployment.md) · [운영 전환과 복구 시험](docs/development/UGC-04B_OPERATIONAL_READINESS.md) · [백업과 복구](docs/operations/UGC_BACKUP_RECOVERY_RUNBOOK.md)

## Developer

기승도 (ki-sd) · Java/Spring Backend Developer

- [GitHub](https://github.com/ki-sd)
- [Blog](https://ki-sd.tistory.com/)
