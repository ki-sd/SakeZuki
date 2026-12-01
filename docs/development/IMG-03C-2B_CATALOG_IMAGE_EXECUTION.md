# IMG-03C-2B 기존 카탈로그 개인 이미지 실행기

기준 main은 PR #27 병합 커밋 `5eb51245dd542627d13f52ac983e04d52bd600ee`다. 최종 HEAD `f0a602b5aa630bc8a6a2f39e257282db5535261a`의 원격 CI 성공을 확인했다. 사용자가 제공한 Antigravity 독립 QA는 R1–R13 PASS, P0/P1/P2 0, P3 참고 2건이다. JVM 340/340, Python 5/5, 기존 JPEG·PNG 비트 일치, 정상 WebP 9건, 경계·악성 입력 15건 차단, URL·승인 17개 시나리오, UGC WebP 415, nested bootJar와 MySQL ENUM 확장을 보고했다. 이는 이번 PR의 직접 검증과 구분한다. [PR #27](https://github.com/ki-sd/SakeZuki/pull/27) · [CI](https://github.com/ki-sd/SakeZuki/actions/runs/46412508991)

## 개인 이용 승인과 이미지 연결

소유자는 숫자 회원 PK 한 명이다. 승인용 MySQL 기본 역할 `catalog_image_approver`를 가진 운영자가 계획 SHA, 정렬·중복 제거된 명시적 범위 SHA, 수량 상한, 소유자, 환경, 폭 대체 여부를 기록한다. 자료의 SHA는 운반 무결성 증거다. CLI는 개인 실행용 기본 인벤토리 계획을 재구성해 분류·요약·행 및 카탈로그 해시를 재계산한다. detached 권리 검수 입력이 포함된 기존 공개 검토용 계획은 별도 흐름으로 남는다. 승인 사용자 이름은 DB `CURRENT_USER()`가 기록한다.

개인 승인 행을 `PUBLIC_WEB` 권리 이벤트로 변환하지 않는다. 파일 증거에는 실제 선택한 요청·최종 URL과 V10 원본/변환 메타데이터가 남는다. 별도의 비공개 연결은 완료된 `CATALOG_IMAGE_JOB`의 상품, 자산, DELIVERY FK로 식별한다. `SAKE_IMAGE`와 `PUBLIC_SAKE_IMAGE`에는 이 연결을 만들지 않는다. 기존 공개 승인 경로도 이관용 자산을 대표 이미지로 등록하지 못한다.

기존 카탈로그 및 추천 투영은 현재 관리 이력을 우선한다. 개인 연결이 생긴 상품은 레거시 URL 대신 자체 개인 이미지 주소를 받는다. 인증된 소유자만 `/api/user/catalog-images/{no}/{uuid}`에서 바이트를 읽는다. Backend는 기본 비활성인 `IMG03C_PRIVATE_IMAGES_ENABLED`와 현재 활성 회원, 검증 객체, 비철회 상태를 확인한다. 실제 GET 무결성 확인 후 연결을 다시 검사한다. 응답은 `private, no-store`이며 이미지 UI는 계정 세대가 바뀌면 요청을 중단하고 Blob을 폐기한다. 다른 사용자, 익명, 철회·실패·권한 상실은 대체 이미지로 이어진다. 기존 URL은 출처 추적용으로 보존한다. 이미 수신된 바이트의 회수는 불가능하다.

## DB와 영속 실행

- V15는 `IMAGE_ASSET.original_mime` 끝에 `image/webp`를 추가하는 전진 전용 `ALGORITHM=INSTANT`다. 기존 ENUM 순서, 변환 JPEG/PNG, 기존 V1–V14, 공개 VIEW와 객체 키를 보존한다. 메타데이터 잠금은 필요하므로 운영 전 복제 환경에서 잠금 대기 한도와 활성 세션을 점검한다. WebP 생성 후 축소 ALTER 대신 승인된 백업 복구 절차를 사용한다.
- V16은 승인·중단 이력과 영속 작업을 UGC에서 분리한다. 상태는 PENDING, RUNNING, RETRY, SUCCEEDED, FAILED, EXCLUDED, CANCELLED다. 취소·철회된 실행에서는 미완료 상태를 CANCELLED로 보고하고 새 승인으로 같은 상품을 검토할 때 이전 예약을 해제한다. 성공 이력은 철회 이후에도 보호한다. `active_sake` 고유 인덱스는 동시에 두 실행이 같은 상품을 차지하지 못하게 한다.
- 실행 행 잠금 아래 claim을 직렬화하고 5분 lease, worker UUID, 작업 및 실행 generation을 기록한다. pause/resume/cancel/revoke는 실행 세대를 증가시킨다. 늦은 세대는 객체 상태·연결을 확정할 수 없다. 실행당 동시 lease 1개, CLI당 순차 처리, 한 호출 최대 100건 또는 10분(현재 건을 마친 후 확인), 건당 최대 4회다.
- 짧은 사전·완료 트랜잭션에서 V9 잠금과 현재 Guide 출처·상품 지문·이미지 이력을 재검사한다. 최종 단계는 V9 → 실행 → 작업 → SAKE 공유 잠금 순서다. 저장·HTTP·변환은 트랜잭션 밖에서 수행한다. 다른 V10 관리 또는 UGC 대표 이력이 생기면 기존 자료를 보존하고 작업을 제외한다.
- 먼저 V10 자산 및 STAGING/DELIVERY 객체 의도를 커밋한다. 자산 UUID는 작업 생성 시 고정한다. `asset/{uuid}/{version}/{transformedSha}.{jpg|png}`의 검증된 최종 객체만 저장한다. 동일 객체 조건부 PUT 이후 GET으로 크기·MIME·캐시 메타데이터·실제 SHA-256을 확인한다. STAGING에서 검증된 바이트를 DELIVERY로 복사해 재인코딩을 피한다.
- 재시작 때 DB 의도와 STAGING을 먼저 읽는다. 실제 바이트가 일치하면 다시 다운로드하지 않고 DELIVERY를 재검증한다. 새 원본이 의도와 달라졌으면 제외한다. 저장소 IO와 DB 커밋은 분리돼 있다. 늦은 PUT은 해시 기반의 같은 객체가 될 수 있지만 오래된 세대로 상태와 연결을 확정할 수 없다. `orphans`는 종료된 미연결 자산 후보만 보고하며 자동 삭제하지 않는다.
- `catalog_image_migrator`는 개인 승인 행을 만들거나 승인 범위·권리를 바꿀 수 없다. V10 자산과 객체 쓰기는 전용 작업에 속하는 행으로 제한하는 체크 옵션 VIEW를 사용한다. 별도 역할 설치 파일은 V16 적용 후 실행한다. 작업 CLI에는 기존 Guide Writer 또는 Backend runtime 계정을 사용하지 않는다. [권한 스크립트](../../scripts/catalog-image-db-roles.sql)

## 다운로드 정책

`GuideImageUrls`와 `ImagePipeline`, `SecureImageDownload` 및 image-core를 재사용한다. HTTP MIME과 바이트로 판정하고 WebP 원본 MIME·SHA 및 JPEG 0.95 또는 투명 PNG 최종 증거를 분리한다. 800에서 404 또는 손상된 이미지 응답이 발생하고 승인 범위에 포함된 경우 400을 별도 요청한다. 200 HTML·XHTML과 이미지 MIME으로 위장한 마크업은 `ACCESS_RESTRICTED`다. 401/403/410, rate limit 또는 Retry-After, DNS/TLS/timeout과 안전 한도 위반은 폭 대체 사유가 아니다. 개인 실행은 승인된 정확한 URL을 벗어난 리디렉션을 거부한다.

기본 요청 최소 간격 1,500ms, 허용 설정 500–30,000ms, IO 타임아웃·바이트·픽셀 한도는 기존 값이다. HTTP 재시도는 기존 상한을 따른다. 작업은 지수 백오프와 지터를 적용하고 서버의 Retry-After 동안 실행 전체를 쉬게 한다. 연속 접근 제한·전송 실패 3회면 배치를 멈춘다. 24시간을 넘는 Retry-After는 수동 조치를 요구한다. 여러 실행을 동시에 가동하지 않는 운영 절차로 배치 간 요청량을 제한한다.

## CLI

`tools`에서 기존 `catalogImageDryRun`으로 기본 JSON 인벤토리를 만든다. 검토한 PK를 쉼표로 지정한다. 아래 값은 사용 형식 예시다.

```bash
bash ./gradlew -q catalogImageDryRun > /tmp/plan.json
bash ./gradlew -q catalogImageExecution --args='verify /tmp/plan.json 101,102'
bash ./gradlew -q catalogImageExecution --args='approve /tmp/plan.json 101,102 7 2 allow-fallback'
bash ./gradlew -q catalogImageExecution --args='enqueue /tmp/plan.json 101,102'
bash ./gradlew -q catalogImageExecution --args='--execute RUN_UUID 2'
bash ./gradlew -q catalogImageExecution --args='status RUN_UUID'
bash ./gradlew -q catalogImageExecution --args='pause RUN_UUID'
bash ./gradlew -q catalogImageExecution --args='resume RUN_UUID'
bash ./gradlew -q catalogImageExecution --args='retryable RUN_UUID'
bash ./gradlew -q catalogImageExecution --args='orphans RUN_UUID'
```

`approve`, `pause/resume/cancel/revoke`는 승인 계정 환경을, `enqueue`, `--execute`, 조회는 실행 계정 환경을 사용한다. `cancel`은 남은 작업을 종료하고 완료 이미지의 소유자 접근은 보존한다. `revoke`는 해당 배치 이미지의 접근도 제거한다. 실행은 `IMG03C_EXECUTION_JDBC_URL`, 해당 `IMG03C_APPROVER_DB_USER/DB_PASSWORD` 또는 `IMG03C_WORKER_DB_USER/DB_PASSWORD`, `IMG03C_EXECUTION_MODE`(`DEVELOPMENT` 또는 `PRODUCTION`)를 요구한다. 네트워크 접속에는 JDBC TLS 호스트 검증을 사용한다. 격리 로컬 개발 스키마만 예외다.

실제 처리에는 `IMG03C_EXECUTE_CONFIRM`에 `development-private` 또는 `production-private`, 그리고 STAGING과 PRIVATE_DELIVERY의 `IMAGE_*_R2_ENDPOINT/BUCKET/REGION/ACCESS_KEY_ID/SECRET_ACCESS_KEY`를 공급한다. 세 버킷(STAGING, DELIVERY, PRIVATE_DELIVERY)은 서로 다르며 개발 STAGING·PRIVATE_DELIVERY 이름은 `-dev`로 끝나야 한다. Backend PRIVATE_DELIVERY 자격증명은 GET 전용, Worker는 해당 버킷의 PUT/GET 최소 범위로 제한하고 공개 버킷 라우팅·R2 공개 주소는 비활성화한다. Windows에서는 `.\gradlew.bat`를 사용한다.

## 검증과 실기 인계

`python3 scripts/test_auth_integration.py --e2e`는 V1–V16, V14 업그레이드, 승인 역할, 이미지 IO 중 V9 무잠금, lease 소실·재개, 소유자 HTTP 경계와 기존 인증·UGC 회귀를 검증한다. URL fallback은 합성 HTTP 응답, 저장은 모의 저장소를 사용한다. `scripts/test_ugc_operational.py --seconds 2 3 2`는 V16 백업/복원과 기존 UGC 복구를 확인한다. 독립 QA에서는 권한 경계, 진행 중 철회, 다른 JVM 경합과 장시간 처리, 고아 면적, 실패 주입 및 객체 변경 경합을 추가 검증한다.

IMG-03C-IT에서는 독립 QA 이후 승인된 소량을 별도 개발 버킷·복제 DB에서 실행한다. 이용 범위와 매핑을 확인하고 실행·정지·재개·오브젝트 해시·접근 제한을 검수한다. ARM64 실기, 실제 R2 비용과 속도, DB 메타데이터 잠금의 운영 영향은 검증 대기다.

### Cloud 직접 실행 기록

- V2 URL 변환 4,037개와 MySQL 승인·등록 4,037개, 동일 계획 재실행 및 겹치는 실행의 거부를 확인했다. 합성 표본은 성공 25건(JPEG 24, PNG 1), 저장 중 카탈로그 변경으로 제외 1건, HTML 차단 3건이다. 중단된 작업은 새 DB 세션에서 lease 만료 후 기존 V10 자산 및 두 저장 객체를 재사용했다. 두 독립 DB 연결의 claim 경합에서 현재 세대 한 건만 획득됐다. 실제 다른 JVM의 이관 Worker 경합과 4,037건 전량 바이트 처리 시험은 별도다.
- JVM 347건 통과. image-core 23, Tools 단위 109·MySQL 32, Backend 단위 28·MySQL 155. 실패·오류·스킵 0건. 최초 기존 하네스는 정확한 V14 개수와 Guide 허용 migration 목록으로 인해 실패했다. V15·V16을 승인된 버전에 추가하고 검증을 재실행했다. Frontend 단위 40, TypeScript, lint(기존 경고 3개), npm audit, production build 및 Backend bootJar가 통과했다. Chromium과 동일 HEAD 원격 결과는 PR에 기록한다. Cloud 로컬 Docker 빌드는 컨테이너 내부 `services.gradle.org` DNS 조회에서 중단됐다.
- 최초 4,037건에서 w=800 단일 요청이 모두 성공하더라도 1.5초 기본 간격의 이론적 바닥은 약 101분이다. 새 객체마다 현재 경로는 조건부 PUT 2회와 확인·복제 GET 5회를 시도하므로, 깨끗한 버킷의 직선 경로 추정은 PUT 8,074회·GET 20,185회다. 재조회·후속 Backend 제공·SDK 재시도와 실제 Cloudflare 청구는 별도다. 한 번에 한 건을 처리하고 원본·변환본 각각 12MiB 한도를 사용하지만, 디코더 및 네트워크 버퍼를 포함한 OCI heap 고수위와 실측 비용은 확인 전이다.

첫 Chromium 실행에서 개발 Strict Mode가 인증된 이미지 효과를 취소하고 한 번 다시 시작해 요청 수가 2였다. 브라우저 단언을 인증 전 0건, 인증된 요청의 Authorization 존재, 로그아웃 뒤 요청 증가 없음과 Blob 제거로 고쳤다. 실제 소유자/타인/익명/철회 HTTP 상태는 별도 격리 Backend 통합 시험에서 확인한다.

## R14 관리 이미지 목록 전달 회귀

Antigravity 중간 QA는 PR #28의 `439819e38d7b59a3b7d78eb9b51931799294ae08`에서 개인 이미지 4장에 8개 요청, 측정별 503 1–4건과 지속 대체 이미지를 보고했다. 공개 목록에서도 503을 확인했다. 전체 R1–R17 결과는 미확보다. Codex 재현은 Spring HTTP, 격리 MySQL 8.4, 합성 PNG를 가진 Fake Storage, Chromium으로 수행했다. 기준 `main`에도 공개 전달에 즉시 실패하는 4-permit 게이트와 네이티브 이미지 오류 후 단일 대체 표시가 있다. PR #28의 개인 Blob 요청이 동일 게이트를 사용하면서 목록과 개발 Strict Mode의 취소·재실행이 경합을 확대했다. 브라우저 취소는 이미 진행 중인 저장소 GET과 서버 permit의 즉시 해제를 보장하지 않는다.

### 전달 계약

- 카탈로그·추천의 정확한 자체 관리 경로만 문서 단위 FIFO를 공유한다. 처리 3건, 대기 48건, 한 논리 요청은 대기·재시도를 포함해 15초다. Strict Mode 첫 효과의 작업을 microtask 전 취소할 수 있게 했으며, 세션 간 공동 Blob 캐시는 없다. 서버 게이트는 4건이며 servlet에서 대기하지 않는다.
- 공개 관리 이미지는 자격증명 없는 동일 출처 Fetch, 개인 이미지는 기존 인증 Axios와 세션 generation을 사용한다. 공개 경로·no-store 및 외부 레거시 이미지 네이티브 로딩을 유지한다. 관리 이미지만 Blob으로 표시한다. viewport 지연은 요청을 줄일 수 있지만 같은 화면의 동시 시작이나 다른 탭과의 경합을 해결하기 어려워 이번에는 공통 큐와 재시도를 채택했다.
- 일시적 503은 최초를 포함해 최대 4회다. 지수 backoff와 jitter, Retry-After 초 단위와 HTTP 날짜를 지원한다. 서버 게이트 503에는 Retry-After 1초를 제공한다. 15초 안에 서버 대기를 존중할 수 없거나 상한에 도달하면 대체 이미지를 유지한다. 설정 누락, 실제 객체 부재·손상에는 503과 `X-Image-Retry: no`를 반환한다. 잘못된 MIME과 400/403/404는 재시도하지 않으며 401은 기존 인증 복구만 적용한다.
- 요청 등록·실행·응답 수락 시 세션을 확인한다. 세션 교체, 로그아웃, URL 변경, 언마운트는 대기 항목과 타이머를 제거하고 진행 요청을 취소하며 Blob을 회수한다. 기존 소유자·권리·저장 무결성 검사, I/O 후 검사, 비공개 no-store를 유지한다.

`python3 scripts/test_auth_integration.py --e2e --e2e-grep R14`에서 12장 실제 페이지와 두 실제 페이지를 합친 20장 스트레스 조건을 검증한다. 수정 전 결과는 제품 코드 이전 HEAD에 동일 fixture를 올리고 `IMAGE_LIST_BASELINE=1`을 설정해 재현한다. production 측정은 `npm run build`로 만든 standalone 서버와 루프백 API 프록시를 사용했다. 계정 변경·Retry-After 등의 오류 순서 제어에서만 Playwright 경로 응답을 모의했다.

### Production Chromium 전후 실측

첫 관리 이미지 요청부터 최종 표시 또는 대체 상태 확인까지의 경과다. 요청 수는 시작 기준이며 503 외 최종 성공은 200이다. 수정 전 동시 수는 Playwright 요청 이벤트, 수정 후는 Chromium Resource Timing 값이다. XHR Promise가 완료되어 다음 작업이 시작된 뒤 Playwright가 이전 완료 이벤트를 전달하는 경우 이벤트 집계는 4로 보였지만 Resource Timing과 별도 큐 단위 시험은 최대 3을 확인했다.

| 구성 | GET 지연 | 요청 | 관측 동시 수 | 503 | 표시 / 대체 | 경과 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 개인 1장 | 100ms | 1→1 | 1→1 | 0→0 | 1/0→1/0 | 231→386ms |
| 개인 4장 | 100ms | 4→4 | 4→3 | 0→0 | 4/0→4/0 | 402→414ms |
| 개인 12장 | 250ms | 12→12 | 12→3 | 8→0 | 4/8→12/0 | 495→1,903ms |
| 개인 20장 | 500ms | 20→20 | 20→3 | 16→0 | 4/16→20/0 | 649→3,887ms |
| 공개 12장 | 250ms | 12→12 | 12→3 | 8→0 | 4/8→12/0 | 387→2,090ms |
| 공개 10장·개인 10장 | 100ms | 20→20 | 14→3 | 12→0 | 8/12→20/0 | 366→926ms |

개발 Strict Mode의 수정 전 개인 4장에서는 요청 8건 중 4건이 브라우저에서 취소됐고 503 4건, 정상 표시 0건이었다. 위 production 4장에서는 중복과 503이 없었다. production 12장 이상에서는 Strict Mode의 중복 없이도 실패했다. 표의 수정 전 경과는 503 대체 표시까지 걸린 시간이다. 이 합성 결과를 운영 실패율로 일반화하지 않는다. 별도 JVM 두 개와 여러 탭의 혼합 부하, OCI ARM64의 RSS·heap과 실제 R2 지연은 검증 대기다.

## PR #28 독립 QA 후속

### 사용자 제공 Antigravity Sonnet 기록

대상은 `e315f4f3210ae2c5c06201186ac5c92717ffdde8`이다. 원본 하네스와 로그는 남아 있지 않아 사용자 제공 보고서를 근거로 기록한다. R1-R11 및 R15는 변경 영향 범위를 검토해 기존 QA 결과를 재사용했다. 이 HEAD에서 R12 11개, R13.1-R13.5 5개(비공개 Blob 회수 포함), R14와 R16 일부를 직접 확인했다. Frontend 단위 42/42, TypeScript, UGC 복구 스모크가 통과했다. Antigravity의 전체 JVM·Chromium 재실행은 없었다. 기존 Codex의 JVM 348건·Chromium 45건과 원격 CI는 별도 증거다. [기존 HEAD CI](https://github.com/ki-sd/SakeZuki/actions/runs/46464561082)

| R14 모의 S3 조건 | 표시 | 지속 대체 | 503 |
| --- | ---: | ---: | ---: |
| 개인 12장 · 100ms | 12/12 | 0 | 0 |
| 개인 12장 · 500ms | 12/12 | 0 | 0 |
| 개인 20장 · 100ms | 20/20 | 0 | 0 |
| 개인 20장 · 500ms | 20/20 | 0 | 0 |
| 공개 6장 + 개인 6장 · 100ms | 12/12 | 0 | 0 |

브라우저 동시 요청 최대 3개. 로그아웃 후 유지된 공개 Blob 6개를 하네스가 실패 처리했고, 항목별로 구분한 독립 재실행은 없었다. Antigravity R14 판정은 **CONDITIONAL PASS**로 보존한다.

Antigravity R16에서는 합성 파일과 모의 S3로 4,037건 승인 1.6초·큐 등록 14.6초, 25건 처리 32초(RSS 206MB, heap 63MB), 100건 처리 126초(RSS 218MB, heap 38MB)를 보고했다. 200건 시점 강제 종료까지 수행했으며 525건 재개는 미완료, 별도 400건 단계는 미실행이었다. R7의 별도 JVM 종료·재개 결과는 기존 기록이다.

### Codex 후속 실행

기존 HEAD에서 실제 `CatalogImageExecution verify`에 미존재 계획 파일을 주어 파싱이 끝났는지 확인했다. Java 21 기본 스택에서 1,187개와 1,188개는 파일 열기까지 도달했고, 4,037개는 파일 읽기 전에 `StackOverflowError`로 종료했다. 진단용 `-Xss512k`에서는 1,187개와 1,188개도 실패했다. Antigravity 환경의 1,187/1,188 경계와는 달랐다. 원인은 전체 CSV 문자열의 반복 그룹 `(?:,[1-9][0-9]*)*`를 처리할 때 ID 수에 따라 Java 정규식의 호출 스택이 증가한 것이다. `Error`는 CLI의 `catch (Exception)`에서 잡히지 않는다.

파서는 먼저 문자 수 상한을 확인하고 `split(",", -1)`로 빈 토큰을 보존한 뒤 ASCII 숫자와 첫 자리, `long` 범위를 반복 검사한다. 정렬과 중복 및 4,037건 상한은 기존 계획 검증에서 처리한다. 새 테스트 24건에는 1,187·1,188·4,037개, 19자리 ID만으로 구성한 유효 80,739자 입력, 길이·범위·구분자·중복 검사가 포함된다.

격리 MySQL의 새 `caching_sha2_password` 승인 계정은 로컬 CLI의 TLS 비사용 첫 연결에서 `SQLNonTransientConnectionException`이 발생했다. 테스트가 Connector/J의 TLS 연결로 승인·실행 역할을 먼저 확인한 뒤 CLI를 시작하도록 했다. 실제 권한과 제품의 연결 보안 설정은 그대로다. V15가 적용돼 WebP 원본 행을 기록한 뒤에는 ENUM 축소를 전제로 롤백할 수 없다. 운영 적용 전에 백업 및 복원 절차를 준비한다.

- Tools `bash ./gradlew --no-daemon test`에서 133/133 통과(신규 파서 24건). 기존 격리 하네스에서 Backend의 개인 이미지 통합 테스트와 Tools의 `CatalogImageWorkerMySqlTest`를 선별해 각각 1/1 통과했다. 신규 JVM은 실제 CLI `verify`에 1,187·1,188·4,037개를 전달했고, 역순 4,037개를 별도 역할로 `approve`(0.913초) 및 `enqueue`(8.775초)했다.
- R16은 525건 성공을 확인했다. 기존 합성 25건에 이어 두 JVM이 동일 실행의 500건을 처리했다. 첫 JVM을 총 200건 확정 후 201번째 DELIVERY 파일 저장 직후 Linux SIGKILL로 종료했다(137). 살아 있는 임대 동안 다른 작업자는 작업을 받지 못했다. 테스트에서 해당 행의 임대만 만료시키고 새 JVM으로 325건을 완료했다(18.262초). 중단 건은 세대·시도 2로 확정됐고 소스 다운로드 및 두 객체 쓰기를 반복하지 않았다. 525건의 상품·자산·DELIVERY 고유성, STAGING 및 DELIVERY 바이트·SHA-256, 임대 해제, 공개 연결·권리 추가 0건을 확인했다. 4,037건에서 남은 3,508건은 이미지 처리 표본 밖이다. 고의 제외 1건과 HTML 차단 3건은 별도로 집계했다.
- R16의 25건은 기존 메모리 저장소, 후속 500건은 두 JVM이 공유하는 임시 파일 저장소와 미리 변환한 합성 WebP 표본을 사용했다. 외부 요청 간격과 실제 S3 연결 성능을 이 수치에서 추정하지 않는다. 첫 복구 시험에서는 하네스의 완료 신호 경로가 일치하지 않아 재실행했다.
- Chromium 선별 실행에서 혼합 로그아웃 1/1 통과. 공개 6개는 같은 Blob URL을 유지했고, 개인 Blob은 한 번 회수됐다. 대기·진행 요청과 재시도를 취소한 뒤 다른 계정에 이전 응답이 표시되지 않았다. 이 검증에는 기존 HTTP 테스트 환경과 모의 이미지 응답을 사용했으며 제품 이미지 코드는 변경하지 않았다. Antigravity 전체 매트릭스의 독립 재실행은 수행하지 않았다.

로컬 R16은 격리 MySQL을 준비한 뒤 Tools `catalogIntegrationTest --tests '*CatalogImageWorkerMySqlTest'`에 포함된다. 혼합 로그아웃은 `python3 scripts/test_auth_integration.py --e2e --e2e-grep 'R14 retires blobs'`에서 확인한다. 최종 HEAD 전체 GitHub Actions 결과는 PR에 기록한다. 실제 R2·외부 이미지·OCI·Gemini 요청은 0건이다.

첫 후속 HEAD `557b9b0`의 원격 CI는 프런트 검사 단계에서 중단됐다. 로컬에서 ESLint의 간접 의존성 `cross-spawn@7.0.6`에 대한 새 보안 권고를 재현했다. 잠금 파일의 해당 항목만 `7.1.2`로 갱신했으며 `npm ci`와 `npm audit --audit-level=low`에서 취약점 0건을 확인했다. [첫 CI](https://github.com/ki-sd/SakeZuki/actions/runs/46592300905) · [보안 권고](https://github.com/advisories/GHSA-ghv9-86vm-4v8m)
