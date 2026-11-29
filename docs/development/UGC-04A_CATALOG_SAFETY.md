# UGC-04A 카탈로그 정합성 및 쓰기 안전장치

기준 main은 `d445948f3372f5878bba62cce0507c16e5d5b23f`다. [PR #21 최종 독립 QA와 병합](UGC-03B_QA_PR21.md#최종-독립-qa와-병합)의 재현 증거를 기준선으로 삼는다.

## 쓰기 경로와 허용 범위

| 경로 | 쓰기 및 잠금 | 운영 전환 판단 |
| --- | --- | --- |
| Backend `CatalogApprovalService` → `CatalogRegistration` | 제보·관리자 검증 후 V9에서 관계, 상품, 추천 프로필, 출처, 승인 원장과 감사 이력을 확정한다. | 검증된 승인 경로다. 활성화는 별도 운영 단계에서 결정한다. |
| Backend `ImageApprovalWorker` / `ImageApprovalService` | V14 작업 임대와 V10 attempt를 검증한다. 저장소 I/O 이후 최종 트랜잭션에서 기존 등록 경로를 사용하고 이미지 연결 및 승인 원장을 함께 커밋한다. | 기존 기본 비활성을 유지한다. |
| Tools `Main`, `CatalogTransaction`, `{Brewery,Brand,Sake}Repository`, `GuideCatalogSource` | 세 엔티티와 출처 쓰기가 물리 연결 하나의 전체 그래프 트랜잭션을 공유한다. 원격 수집은 트랜잭션 밖에서 끝낸다. V9 후 최신 데이터에서 검사하고 1205/1213의 전체 재시도를 유지한다. | 승인된 버전, Guide 전용 계정 및 실행 모드로만 실행한다. |
| Tools `TranslationMain`, `SakeImageUpdater`, `SakeRecommendProfileGenerator` | 번역·정제 및 이미지 Repository SQL은 Guide 원장을 제한 조건으로 쓰지만 V9를 적용하지 않는다. 전역 프로필 생성기는 V9 없이 전체 상품을 읽어 INSERT하고 기존 PK와 충돌한다. 기존 숫자 문자열 파서는 UGC의 정확한 DECIMAL과 NULL을 보존한다는 계약이 없다. | 일괄 작업 진입점을 차단했다. Repository와 이미지 처리 회귀 테스트는 유지한다. 새 쓰기 경로는 별도 검토를 거쳐야 한다. |
| Flyway·시드 | V1–V5 기존 데이터 및 추천 프로필, V6–V8 출처와 nullable 호환, V9 mutex, V10 이미지, V11–V14 제보·검수·승인·작업. | 전용 마이그레이션 계정, 단일 배포 경로로 적용한다. 기존 V1–V14는 이 PR에서 변경하지 않는다. |
| 추천·일반 조회 | `RecommendMapper`의 추천 캐시 INSERT는 추천 ID와 이유를 저장한다. 공개 목록·상세 및 관리자 중복 조회는 읽기다. | 정책을 유지한다. |
| Jenkins / Compose / 수동 JDBC·SQL | Jenkins는 Backend·Frontend 배포를 실행한다. Compose·Backend 기동은 동일 DB 설정을 Flyway와 런타임에 연결한다. 수동 UPDATE와 구버전 Tools는 V9를 우회할 수 있다. | 운영 전환 전에 단독 마이그레이션과 애플리케이션 DB 계정을 분리하고 구계정·수동 쓰기 경로를 차단한다. |

## Guide 역방향 충돌

UGC는 원래 V9를 획득하고 기존 Guide 행까지 검사했다. Guide는 같은 V9를 쓰면서 외부 키의 소유권만 검사했으므로 새로운 Guide 키가 같은 UGC 내용을 다시 만들 수 있었다. `backend/catalog-identity`를 독립 Java 21 composite build로 공유한다. 공백 축약, NFKC 및 Locale.ROOT 소문자화, 기존 `catalog-name-v1\n` SHA-256 입력이 동일하다. 컬럼의 MySQL ai_ci 비교도 별도 신호로 사용한다. 사케와 브랜드는 확정 양조장 내부를 비교하고, 양조장은 전체를 확인한다. UGC의 제안 관계는 일본어와 한국어를 비교한다. Guide 입력에는 일본어 이름만 있으므로 한국어 이름을 추정하지 않는다.

| 경우 | 결정 |
| --- | --- |
| 기존 정확한 외부 키·소유 관계 | 내부 번호와 Guide 출처를 보존한다. 기존 키 표기는 그대로 둔다. 기존 동일 이름은 빠른 경로로 갱신한다. |
| 기존 Guide 이름 변경 | 자기 PK를 제외한 Guide·UGC·출처 없는 행을 모두 비교한다. 역사적 Guide 동명이품의 동일 원문 재수집을 유지하고 개명 충돌은 검수로 보낸다. |
| 새로운 외부 키 | 기존 모든 같은 범위 카탈로그 이름을 비교한다. 복수 후보, 정규화·ai_ci 충돌, 관계가 다른 외부 키는 검수 필요다. 용량과 변형 차이가 있어도 v1 충돌을 자동 해제하지 않는다. |
| 충돌 | `[CATALOG_REVIEW]` 뒤 JSON으로 출처, 엔티티, 외부 키, 관련 양조장·브랜드 번호, 원문, 결정적 후보 번호 순서, 정책 버전, 사유와 결과를 출력한다. 원본 카탈로그·UGC 출처나 승인 원장에 자동 연결하거나 승인을 거치지 않고 수정하지 않는다. 그래프 트랜잭션은 실패 전체를 롤백한다. |

V9를 확보한 이후 잠금 읽기로 REPEATABLE READ의 이전 스냅샷을 피한다. Guide 경로에 회원·제보의 역순 잠금이나 저장소 I/O를 추가하지 않았다. 새 양조장 입력은 양조장 전체의 이름을, 새 사케·브랜드 입력은 동일 양조장의 이름을 읽는다. 현 단계는 독립 충돌 원장을 추가하지 않는다. JSON 로그를 실행 SHA와 함께 보존하고, 격리 DB의 합성 fixture로 재현한다. 기존 `productMappingDryRun`의 오프라인 식별자 검토는 이 실DB 충돌 가드와 범위가 다르다.

## 추천 및 공개 조회

`RecommendMapper.xml`은 이미 `SAKE.brewery_no`에서 양조장을 연결한다. 조건 없는 점수 0, 종류·일본주도·산도·정미율 가중치 3/2/2/1, NULL 양쪽 제외, 범위 경계 포함, 점수 동률에서 내부 번호 순서, 후보 40건을 유지한다. 기존 캐시 미스에서 새 UGC 상품이 후보에 포함될 수 있다. 후보 자격과 TOP 40 선정을 구분한다. 승인 프로필은 원래 정밀도와 NULL을 저장하고 별도 일괄 재생성을 차단했다.

`RecommendServiceImpl`, `PaidRecommendService` 계열의 기존 저장·유료 추천은 추천 이유·순서와 30일 재열람 및 멱등·크레딧 계약을 유지한다. 현재 공개 이미지 URL은 `CatalogImageMapper`를 통해 새로 조회한다. 관리형 공개 링크가 철회·격리된 상품은 과거 레거시 URL로 우회하지 않는다. 캐시 전체 무효화나 추천 가중치 변경이 없다.

## 계정 분리 및 전환

[권한 템플릿](../../scripts/catalog-db-roles.sql)은 대상 스키마에 검토된 이름을 적용한다. 스키마 GRANT 후 Migrator로 Flyway를 실행하고 테이블별 GRANT를 적용한다. Guide는 카탈로그·출처·Flyway 조회와 필요한 추가·갱신 및 V9 행 잠금만 허용한다. Backend 런타임의 스키마 DML과 마이그레이션 DDL 계정을 분리한다. Backend 역할은 서버 전체 권한을 갖지 않으며 현재 애플리케이션의 해당 스키마 전반 DML을 허용한다. 권한 템플릿은 카탈로그 쓰기 전에 V9를 획득했는지 증명할 수 없다.

1. 쓰기를 중지하고 백업 및 복구 계획, 실제 Flyway 이력, V9 행과 출처 제약을 검토한다. 새 계정은 호스트 제한과 TLS를 적용하고 읽기·Guide·Backend·마이그레이션을 독립 자격증명으로 구성한다.
2. 구계정을 잠그거나 폐기하고 이전 세션도 종료한다. 같은 넓은 계정의 자격증명을 기존 바이너리에 제공하면 버전 검사가 우회될 수 있으므로 폐기 및 회전을 별도로 검증한다.
3. Jenkins 또는 운영 배치에는 검증된 커밋·빌드 산출물만 허용하고 그 경로에만 Guide 쓰기 자격증명을 주입한다. 네트워크와 배치 실행 권한을 제한한다. Backend·마이그레이션 계정을 배치에 전달하지 않는다.
4. 마이그레이션은 전용 계정으로 한 번 실행한다. Backend 런타임은 마이그레이션을 끄고 이미 적용된 스키마를 사용한다. Compose 운영 구조의 실제 전환은 별도 작업이다.
5. 실행 전 `bash ./gradlew guideCatalogIngest --args=--write-guide-v1`의 명시적 모드 및 Flyway 8/9/13/14 성공 및 알려진 V1–V14 버전 범위, V9 행, 원장 인덱스 검사를 확인한다. 수집에 필요한 계정은 `SAKEZUKI_DB_URL`, `SAKEZUKI_DB_USER`, `SAKEZUKI_DB_PASSWORD`로 주입한다. 이 작업의 검증에서는 수집 명령을 실행하지 않았다.
6. 다시 쓰기를 열기 전에 구계정 재연결 실패, 실제 승인 및 현재 Guide 동작, 승인 출처·프로필, 오류 리포트와 1205/1213 재시도를 확인한다. 롤백 시 구계정 복원보다 쓰기를 중단하고 승인된 산출물과 안전한 설정으로 돌아간다.

## 검증 및 독립 재현

- `python3 scripts/test_auth_integration.py --e2e`는 로컬 MySQL 3308과 격리 Docker 프로젝트를 만든다. Backend 공식 JUnit은 스키마·테스트 DDL을 허용하는 합성 계정, Chromium 실행의 실제 Backend는 마이그레이션을 끈 런타임 전용 합성 계정, Tools 권한 프로브는 각각 제한된 합성 계정을 사용한다.
- `GuideCatalogMySqlTests`에서 V9 아래 이전 스냅샷을 가진 Tools가 제출 스타일의 새 확정 행을 검수 대상으로 반환하는지 확인한다. 반대 사례는 `UgcMySqlTests`의 실제 HTTP 승인과 V9 아래 JDBC로 준비한 Guide 커밋을 사용한다. 최초 HEAD의 실제 두 JVM 검증은 Antigravity R5 11/11로 기록하고 장시간 경합은 UGC-04B로 이어간다. [독립 QA 및 후속](UGC-04A_QA_PR22.md)
- E2E Object Storage 실패는 첨부 UUID에만 적용한다. 활성 요청도 try/finally 안에 담는다. 실패·브라우저 종료로 복구 요청이 생략되어도 다른 첨부에는 상속되지 않는다. 실제 Fake Storage의 PUT 실패와 Worker 상태 전이는 유지한다.
- `earlierDueJobCanLeaveTargetPendingWithoutAStorageFailure`는 앞선 작업 ID·due_at·시도·세대를 기록하여 대기 중인 다른 작업이 먼저 처리되는 동일 증상을 재현한다. 실패·정상 테스트가 만든 첨부의 비종결 작업만 종료 처리한다. 이전 독립 실패에서 실제 선택된 ID는 확보되지 않았으므로 과거 사건과의 인과관계는 단정할 수 없다.
- Linux 프로세스 그룹과 Windows Job Object 경계는 기존 하네스를 따른다. 정상·실패·예외·SIGINT/TERM·자식 시간제한은 cleanup 경로를 갖는다. SIGKILL이나 외부 강제 종료는 cleanup 실행을 보장할 수 없다. 하네스가 출력한 정확한 프로젝트와 Compose 파일을 보존하고, 해당 실행 종료 및 `com.docker.compose.project` 라벨을 확인한 뒤 해당 프로젝트만 `docker compose -p <기록한-프로젝트> -f compose.auth-test.yaml down`으로 정리한다. 소유 프로세스의 PGID와 명령행을 확인하지 못하면 종료하지 않는다. 광범위한 프로세스·Docker 이름 검색 삭제나 prune은 사용하지 않는다.
- 공식 Chromium은 worker 1개, 포트 3001·8081·3308을 사용한다. 하네스가 로그인 및 계정 페이지 준비를 확인한다. Chromium 크래시가 나면 `/dev/shm`, 컨테이너 메모리·파일 디스크립터와 종료 직후 포트를 확인한다. Windows에서 Job Object 직접 검증은 UGC-04B에 남긴다. 운영 후보 사양은 OCI A1 ARM64, 1 OCPU / 6GB RAM이다. Cloud x86_64의 쿼리 측정은 이 환경의 운영 성능을 의미하지 않는다.

### Cloud 실행 기록

- 검증 후보는 이 문서와 함께 제출한 UGC-04A 변경이다. 기준 main과 달라진 코드는 PR의 HEAD 및 [Actions](https://github.com/ki-sd/SakeZuki/actions)에서 확인한다.
- Tools의 `bash ./gradlew --no-daemon test` 69건, image-core 11건. Backend `bootJar` 성공. `python3 scripts/test_auth_integration.py --e2e`의 JVM 구간에서 Backend 단위 28건, Backend MySQL/HTTP 121건, Tools MySQL 23건. JUnit XML 기준 총 252건에서 실패·오류·스킵 0.
- `npm ci`, `npm run test:auth` 40건, `npx tsc --noEmit`, `npm run lint` 기존 경고 3건, `npm audit --audit-level=low` 취약점 0건, `npm run build` 성공. `PYTHONDONTWRITEBYTECODE=1 python3 scripts/test_auth_harness_cleanup.py` 4건 통과.
- 최초 검증 중 작성 중인 테스트에서 합성 계정 미설정과 JDBC SELECT의 잘못된 실행 메서드를 확인했다. 추천 NULL fixture가 기본 수치를 상속하는 오류도 수정했다. 권한 검사는 MySQL의 실제 오류 번호를 확인하고 추천 fixture는 상속된 수치를 제거한 뒤 다시 실행했다.
- MySQL 8.4, 기존 seed와 양조장 한 곳에 512건 추가. 실제 쿼리의 `EXPLAIN ANALYZE`는 `uq_sake_approval_name`의 `brewery_no` 인덱스 조회 512행, 약 0.12–0.43ms였다. 같은 범위의 JDBC 읽기 및 NFKC 적용 25표본 중앙값 1.805ms, p95 2.073ms. 경합을 포함한 전체 V9 보유 시간과 구버전 대비 운영 처리량은 별도로 측정해야 한다. 기존 Tools의 실제 1205 복구와 다중 수집 스레드 회귀도 통과했다.
- 로컬 `python3 scripts/test_public_containers.py`는 빌드 컨테이너가 `services.gradle.org`를 해석하지 못해 Backend 이미지 빌드에서 중단됐다. Linux Docker HTTP/HTTPS는 동일 HEAD의 원격 CI 결과를 참조한다.
- 운영 버전의 계정 회전·배포·쓰기 활성화는 아직 하지 않았다. OCI ARM64 및 Windows Job Object 실기, 실제 Backend와 Tools의 서로 독립된 프로세스에서 교차 경합·처리량을 재측정하는 검증을 UGC-04B로 넘긴다.

[PR #22 독립 QA 후속](UGC-04A_QA_PR22.md)에 제한 Migrator, 뷰 DEFINER 수명, Guide 개명 검사 및 Worker 진단 계약을 정리했다.
