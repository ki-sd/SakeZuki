# PR #21 UGC-03B 독립 QA 후속

대상은 `main@154b19acef63c0016a037eacef0fecdf50bccde4`, 독립 QA HEAD는 `cdd34c4a67e6b275da8528b3a4806c8aaefebd8e`다. 사용자 제공 Antigravity의 판정은 **CONDITIONAL PASS**였다. P0·P1은 0건, P2는 2건, P3는 4건이다. JVM 236/236, 프런트 단위 40/40, 독립 단위 7/7, 독립 Backend·SQL·동시성 22/22, 독립 Chromium 16/17, 공식 Chromium 클린 실행 27/29가 기록됐다. 수정 HEAD의 로컬 실행과 원격 결과는 PR에서 구분한다. [이전 CI](https://github.com/ki-sd/SakeZuki/actions/runs/46216059285/attempts/2) · [PR #21](https://github.com/ki-sd/SakeZuki/pull/21)

## P2-1 관리자 재확인

QA의 R1.2에서 접근 권한 회수 후 700ms 지연된 403 응답 전에 상세 GET 2건을 관찰했다. 이전 성공 `data`와 `isFetchedAfterMount`가 같은 TanStack Query 키에 남아 있고, 재확인 버튼이 거부 상태를 동기적으로 지웠다.

`AdminBoundary.tsx`는 관리자 컴포넌트 마운트, 회원·인증 세대, 확인 번호를 접근 쿼리 키에 묶는다. 최초와 명시적 복구는 현재 확인 번호의 응답을 기다린다. 거부는 해당 확인 번호에서만 적용하며, 새 번호로 바꾸면 캐시의 이전 204가 영역을 열 수 없다. 정상 15초 백그라운드 확인은 허용된 확인 번호를 계속 사용하므로 입력을 유지한다. 거부·전환은 전용 캐시와 미리보기, polling 및 확인 폼을 폐기한다. Backend 현재 권한 검증과 응답 401·403의 구분을 사용한다. `ReviewDetail.tsx`는 mutation의 권한 상실을 확인하면 후속 GET을 시작하지 않는다.

Chromium은 서버의 실제 403을 750ms 이상 보류하여 최초 접근 및 재확인 중 하위 요청 0건을 확인한다. 격리 계정의 실제 역할을 회수·복구한 뒤 403 유지와 새 204 접근, 반복 클릭, 계정 전환 후 이전 204 폐기, 백그라운드 요청 중 입력 보존을 검사한다.

## P2-2 이미지 처리 permit

QA에서 이미지 업로드가 201 대신 503을 반환한 테스트 2건을 관찰했다. 이전 `ImageApprovalWorker`는 아직 만기 작업이 없어도 단일 permit을 가진 채 claim 트랜잭션을 열었다. `AttachmentService`는 READY 영수증이 없는 새 업로드에서 같은 permit을 즉시 시도하기 때문에 DB 예약과 저장소 접근 전 503을 반환할 수 있었다. 재현 테스트는 만기 작업 없음과 같은 permit 점유를 latch로 결합해 빈 claim 중의 503을 실제 HTTP에서 구분한다.

`ImageApprovalJobs`는 기존 claim과 동일한 `due_at<=UTC_TIMESTAMP(6)`과 정렬을 사용하는 `SELECT id ... LIMIT 1`을 추가했다. V14에서 활성 행만 due_at이 있고, 미래 행과 아직 유효한 임대가 제외되며 만기한 최대 시도 작업은 claim의 기존 종결 분기로 진입한다. 이 조회는 인덱스 힌트 역할만 한다. Worker가 단일 permit을 획득한 후 기존 READ COMMITTED 트랜잭션과 `FOR UPDATE SKIP LOCKED`로 소유권을 확정한다. 외부 claim이 먼저 성공한 경우 빈 claim으로 돌아가 permit을 반납한다. 실제 작업·업로드 경합에는 즉시 거부의 backpressure를 유지한다. 업로드 대기, permit 증설, E2E 무조건 재시도를 도입할 필요가 없었다. 운영 주기 5초 및 테스트 주기 250ms를 유지한다.

`UgcMySqlTests.java`는 빈 조회 동안 5건의 업로드 201과 추가 20회 조회의 claim 0건, 실제 업로드가 permit을 소유할 때 Worker 시도 0건, 반대 경합의 503·예약량 불변, 만기 소진 작업 종결, 힌트 이후 별도 JVM·MySQL 연결의 claim·fencing, 저장소 실패와 롤백을 검사한다. SQL 오류 1205/1213의 permit 해제는 JDBC 오류 주입이며 독립 JVM의 실제 데드락 재현과 구분한다. 만기 후 재획득도 별도 JVM에서 실행하고 첫 세대의 늦은 승격과 확정을 검사한다. PR #19의 기존 복구 회귀도 유지한다. EXPLAIN은 실 V14와 종료 키 20,000개를 가진 임시 인덱스 표본을 각각 사용한다. V9/V14 및 V1–V14는 그대로다.

운영 예정 사양은 OCI A1 ARM64, **1 OCPU·RAM 6GB**다. JVM당 permit 1개와 메모리 한도, V9 잠금 순서, V14 임대·세대, 저장소 I/O의 트랜잭션 분리, 기본 비활성 Worker를 유지한다.

## P3 및 하네스

- 미리보기는 JPEG/PNG만 수용한다. `admin-review.ts`는 형식 실패 타입만 지정 문구로 변환한다. Chromium은 실제 JPEG/PNG와 대체 SVG·octet-stream 응답을 확인하며 차단 항목에서 Blob 생성을 검사한다.
- 승인 입력 검증이 통과하면 UTC 이전 오류를 지운다. 통신 불확실성은 현재 리비전과 작업 상태 범위에 표시한다. 명시적 재조회 성공 시 배너를 지우며, 결과가 미확정이면 같은 요청과 키를 유지한다. 실제 영수증이나 최신 작업이 확인되어 범위를 벗어나면 이전 통신 배너를 숨긴다. 진행 중 실패는 작업 패널에 남는다. 감사 사유의 개행을 보존한다.
- `AdminReviewRepository.java`는 네 제안명 모두 JSON 문자열 타입을 확인한다. 실제 문자열 `"null"`은 이름으로 남기고 JSON null·누락·기타 타입은 SQL NULL로 읽는다. 목록 LIMIT 이후 PK 조회, 기존·제안 이름 모델 및 페이징을 테스트한다. 사용자 제공 QA의 10,000건 표본은 첫 페이지 10.339→10.615ms, 후반 페이지 24.002→24.002ms, 이름 검색 46.194→47.691ms로 보고됐다. 현재 합성 JDBC 측정과 구분한다.
- `scripts/test_auth_integration.py`는 이번 실행만의 Docker 프로젝트를 생성한다. Linux는 직접 실행한 명령의 세션 그룹을 TERM 후 필요하면 KILL로 닫으며, Windows는 전용 Job Object에 등록한 런처가 자식 실행을 시작한다. `python3 scripts/test_auth_harness_cleanup.py`로 부모 성공·오류 후 고아, 제한 시간, SIGTERM, 관련 없는 소켓 보존을 확인한다. 독립 QA에서도 시스템 전체 `pkill` 및 이름 패턴 Docker 삭제 대신 이 하네스와 출력된 정확한 실행 프로젝트만 사용한다.
- MySQL 8.4 엔트리포인트의 임시 서버는 `--skip-networking`으로 실행된다. Unix 소켓만 검사하면 임시 서버와 재시작 구간을 구분하지 못한다. Compose에서 테스트 계정·스키마의 TCP SELECT를 확인하고 호스트 3308에서 실제 MySQL 핸드셰이크를 제한 시간 안에 확인한다. Playwright 시작 전에 Next 개발 서버의 `/login`과 `/account`를 HTTP로 준비한다. 기존 브라우저 URL 단언을 유지한다.

## 실행 중 확인한 테스트 결함

첫 구현 확인에서는 Spring의 repository 프록시를 Mockito spy로 감싼 테스트 두 개가 설정 단계에서 실패했다. 실제 JdbcClient를 호출하는 별도 테스트 repository에 latch를 두어 SQL과 permit의 순서를 제어한다. 첫 Chromium 전체 실행에서는 새 JPEG 검수 사례와 기존 사용자 제보 사례가 같은 일일 쿼터를 소비하여 기존 테스트 1건이 429를 받았다. JPEG 표본의 소유자를 다른 격리 계정으로 분리했다. 운영 쿼터와 기존 201 단언을 유지한다.

## 독립 재검증

격리 루트에서 `python3 scripts/test_auth_integration.py --e2e`를 단독 실행한다. R1.2, 동일 쿼리 키의 포커스 복귀, 늦은 204와 계정 전환을 우선 본다. 별도 JVM 경쟁과 만기 처리, 250ms 빈 조회와 실제 저장소 점유 시 기존 503, UNCERTAIN 키 재사용과 종료 작업을 교차 확인한다. 종료 후 3308·8081·3001 재사용과 실행 프로젝트의 제거를 확인한다. 실제 R2, OCI ARM64, 운영 Worker 활성화, 추천 SQL 및 구버전 Tools 운영 통제는 별도 과제다. 수정 HEAD의 Antigravity 판정과 main 병합은 대기 상태다.


## 최종 독립 QA와 병합

사용자 제공 Antigravity 결과는 `7ca8e518c291276352fd666cff34863ec343b791`의 CONDITIONAL PASS였다. P0/P1/P2 제품 결함 0건, Backend 집중 프로브 64/64이며 기존 P2 2건과 P3-1~3을 해결했다. P3-4는 Linux 핵심을 확인했고 Windows는 미실행이었다. 공식 독립 JVM은 3회 243/243 이후 추가 실행에서 DELIVERY_DAMAGED 간헐 실패 1건을 확인했다. 독립 공식 Chromium은 렌더러 크래시와 실행 상한으로 단일 무중단 전체 성공을 확인하지 못했다.

구현 에이전트의 31/31 세 차례와 같은 HEAD의 GitHub Actions 31/31은 독립 실행과 별개 증거다. 사용자 승인 후 원격 main의 `d445948f3372f5878bba62cce0507c16e5d5b23f`로 병합됐다. [PR #21](https://github.com/ki-sd/SakeZuki/pull/21) · [동일 HEAD 원격 CI](https://github.com/ki-sd/SakeZuki/actions/runs/46225966192) · [UGC-04A 격리 개선](UGC-04A_CATALOG_SAFETY.md)
