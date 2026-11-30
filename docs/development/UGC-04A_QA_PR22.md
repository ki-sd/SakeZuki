# PR #22 UGC-04A 독립 QA 후속

Antigravity의 최초 검증 대상은 `50bf9c080d93c5e048dc194a5322ee4664bbe339`이고 판정은 **CONDITIONAL PASS**다. P0/P1 0건, P2 1건, P3 4건이다. 독립 공식 JVM 재실행 252/252, Frontend 단위 40/40, 하네스 4/4, 독립 Suite 1은 26/27, Suite 2는 44/46, Worker 집중 반복은 10회 통과했다. 독립 Chromium 두 회차는 각각 25/31, 합집합 29/31이다. 당시 같은 HEAD의 원격 Chromium 31/31 및 Linux Docker HTTP/HTTPS 결과와 구분한다. 수정 HEAD의 최종 판정은 아래에 기록한다. [PR #22](https://github.com/ki-sd/SakeZuki/pull/22) · [최초 HEAD CI](https://github.com/ki-sd/SakeZuki/actions/runs/46238737865)

## 수정 계약

| 결함 | 독립 재현 및 수정 |
| --- | --- |
| D1 Migrator 역할 | V7에서 임시 테이블 권한 누락으로 1044, 임시 권한만 추가하면 V10 VIEW에서 1142. 카탈로그 스키마에 `CREATE TEMPORARY TABLES`, `CREATE VIEW`, `SHOW VIEW`를 추가했다. 격리 하네스는 실제 템플릿에서 동일 권한을 적용하고, 제한 계정으로 빈 DB V1–V14와 V5→V14를 실행한다. |
| D2 개발 링크 | 두 문서의 `UGC-03B_ADMMERGED_UI.md`를 실제 파일명 `UGC-03B_ADMIN_REVIEW_UI.md`로 정정했다. |
| D3 Guide preflight | 이름만 같은 오류 인덱스와 INVISIBLE 정의가 통과했고 실제 FORCE INDEX의 오류는 1176이었다. 외부 요청 전에 필수 인덱스의 열·순서·고유성·가시성·prefix·BTREE를 검사한다. 출처 키의 바이너리 collation과 전환용 generated `legacy_key`의 ai_ci·정의도 검사한다. Flyway 이력, 실제 쓰기 전제 DDL 및 별도 운영 무결성 감사의 범위를 구별한다. |
| D4 Guide 이름·관계 | 동일 원문은 V9 현재 읽기로 소유권 및 브랜드 소속을 확인한 뒤 기존 경로를 사용한다. NULL 브랜드를 지원한다. 개명은 자기 PK를 제외하고 다른 Guide·UGC·출처 없는 후보도 검사한다. 역사적 동명이품은 같은 원문으로 계속 수집할 수 있다. 표기만 바뀐 경우도 다른 기존 행이 계속 일치하면 사람 검수로 넘긴다. 이전부터 충돌했다는 이유로 다른 행의 동일성을 자동으로 단정하지 않기 위한 보수적 선택이다. |
| D5 테스트 API | 테스트 전용 `e2e-delivery`는 불완전한 UUID, 누락 파라미터 및 Boolean 이외 값에 400을 반환한다. 인증 401·403, 정상 204, 미존재 ID 해제와 실제 첨부별 오류 주입을 HTTP로 검사한다. |

D4에서 레거시 `source_id`는 있으나 출처 증거가 전혀 없는 행의 V6–V8 호환 backfill은 유지한다. 기존 Guide 원장이 정확하지 않은 상태에서 다른 출처 증거가 있으면 검수로 차단한다. 현재 Guide 원장이 정확한 행은 추가 출처를 덮어쓰지 않는다. 기존 다른 소유자나 다른 관계는 기존 검수 사유를 유지한다.

## Migrator, VIEW 및 운영 전환

`catalog-db-roles.sql`의 계정 역할과 스키마 범위 GRANT를 적용한 뒤 Migrator로 Flyway를 실행하고, 생성된 테이블의 Guide·Reader GRANT를 적용한다. Flyway validate 및 이력, 기존 시드 10,337건, 원장, V14 생성 컬럼·UNIQUE·보조 인덱스·FK·CHECK를 확인한다. Backend Runtime은 Flyway를 비활성화해 기동한다. V10·V11의 네 VIEW는 생성 계정을 `SQL SECURITY DEFINER`로 기록한다.

자격증명 회전 시 기존 DEFINER 계정 이름과 권한을 보존한다. 계정 잠금은 새 로그인에 적용된다. 격리 검증에서는 DEFINER가 잠긴 뒤에도 Runtime이 VIEW를 조회한다. 계정 DROP 또는 DEFINER 권한 회수는 VIEW를 깨뜨릴 수 있다. MySQL은 기본적으로 기존 DEFINER 고아화를 거부할 수 있으며, 이를 허용한 제거는 조회 시 1449를 일으킬 수 있다. 운영에서 DEFINER를 제거해야 하면 새 계정과 VIEW 변경의 별도 마이그레이션 및 권리·첨부 조회 리허설이 필요하다. [MySQL 8.4 DEFINER 보안](https://dev.mysql.com/doc/refman/8.4/en/stored-objects-security.html)

독립 QA에서 Guide의 동일 자격증명으로 임의 SQL을 보내면 허용된 컬럼의 UGC 행도 수정할 수 있었다. 컬럼 GRANT는 행 수준 격리나 V9 획득을 강제하지 않는다. `ACCOUNT LOCK` 이후 새 연결은 3118이고 기존 세션은 살아남는다. 실제 운영 전환에서는 쓰기를 중지하고 구계정을 잠근 뒤, 계정·접속 호스트·프로세스 목록 및 배치 소유권을 확인해 지정 연결만 종료한다. 이어서 이전 연결의 쓰기 실패를 확인하고 승인된 SHA의 배치에만 새 Guide 자격증명과 네트워크 접근을 허용한다. 운영 DB 직접 쓰기는 별도 승인과 기록으로 통제한다.

## Worker 관찰 및 기존 교차 프로세스 증거

독립 실행에서 `lostDeliveryPutResponseReusesTheSameBytesAndObjectOnRetry`의 작업 17번이 PENDING/attempts=0이었다. 앞선 16건은 terminal이고 due_at이 NULL이었다. 이후 재실행과 10회 집중 반복에서 재현하지 못했다. DB 시계 역행, 호출 경로 또는 permit 여부를 당시 상태만으로 확정할 수 없다. 새 테스트는 소유 작업의 due_at을 DB 시간보다 앞서게 고정하고, 작업 ID·생성/시도 시각·due_at·DB 현재 시각·세대를 기록한다. 이전 작업 우선, 미래 due_at, hint 후 만기 변경, permit 보유, 종료 상태를 각각 재현한다. hint의 오래된 결과는 독립된 claim에서 걸러진다. 운영 스케줄링, V14 임대 및 fencing은 그대로다.

최초 HEAD의 Antigravity R5는 실제 Backend JVM과 별도 Tools JVM에서 11/11 PASS였다. Guide 선행 후 승인 409, UGC 선행 후 Guide NAME_COLLISION, 동시 경합 5/5 단일 승자와 중복 0건, 이전 REPEATABLE READ 스냅샷에서 V9 이후 최신 충돌 읽기, 비충돌 동시 쓰기 및 동일 키 다중 JVM 갱신이 포함된다. 연속 Guide 쓰기 중 승인 5회의 평균 117.2ms, 최대 219ms였다. 이번 Codex 실행의 양방향 잠금·개명 검증과 별개 증거다. 현재 개명 테스트는 두 JDBC 연결에서 이전 스냅샷을 만든 뒤 V9 선행 개명과 후속 검수 거부를 확인한다. UGC-04B는 장시간 부하와 운영 전환 리허설을 중심으로 이어간다.

이전 독립 V9 중앙값은 128/512/2,048건 양조장에서 동일명 3.84/3.71/3.89ms, 신규 5.08/6.92/18.91ms였다. 새 Cloud 표본은 같은 세 규모에서 실제 V9 행 잠금 획득 확인부터 롤백 완료까지 측정하며 각 모드에서 워밍업 3회 후 15회 중앙값·p95를 기록한다. 별도 환경의 관측치로 관리하고 운영 OCI ARM64 수치로 일반화하지 않는다.

## 집중 재검증

`python3 scripts/test_auth_integration.py --e2e`를 최신 PR HEAD에서 실행한다. `CatalogRoleMigrationTests`의 V1–V14와 V5→V14, 잠긴 DEFINER 조회, `GuideCatalogMySqlTests`의 잘못된 실제 DDL·기존 키·개명·512행 이상 실행 계획, `UgcMySqlTests`의 Worker 반복 및 Chromium의 테스트 전용 입력 검증을 우선 확인한다. 실제 운영 역할 회전, Windows Native, OCI ARM64와 장시간 교차 프로세스 부하는 후속이다.

### Cloud 초기 실측

격리 MySQL에서 제한 Migrator로 빈 DB V1–V14, V5→V14 및 validate를 확인했다. 네 DEFINER VIEW를 Runtime 계정으로 조회했고 Migrator 잠금 이후에도 권리·첨부 VIEW를 읽었다. 독립 QA 후속의 첫 실행은 Backend 기본 28, Backend MySQL 123, Tools MySQL 28을 통과했다. Worker 반복을 추가한 전체 확인은 최신 PR 결과로 구분한다. `docs/` 상대 경로 링크 159개가 실제 위치에 연결됐다.

| 양조장 상품 수 | 동일명 중앙값/p95 | 신규 중앙값/p95 | 개명 중앙값/p95 | 충돌 중앙값/p95 |
| --- | ---: | ---: | ---: | ---: |
| 128 | 3.401 / 5.563ms | 3.141 / 4.123ms | 3.883 / 4.591ms | 2.702 / 4.107ms |
| 512 | 2.689 / 5.705ms | 4.122 / 8.388ms | 5.073 / 13.238ms | 3.177 / 3.645ms |
| 2,048 | 3.193 / 3.408ms | 6.864 / 8.791ms | 7.326 / 9.266ms | 5.760 / 11.869ms |

전체 양조장 908건 규모에서 집중 범위를 구성했다. 세 규모 모두 `uq_sake_approval_name`의 양조장 인덱스 조회를 사용했고 실제 읽은 후보는 각각 128/512/2,048행이다. 동일 원문은 후보 스캔을 건너뛴다. 별도 환경에서 얻은 기존 독립 V9 수치와의 단순 차이는 인과적 성능 비교로 사용하지 않는다.


## 최종 독립 검증 및 병합

사용자 제공 Antigravity 최종 결과는 `eff58e84dcfd7e83847134bc28e623f13a538af9`에서 **PASS**다. D1–D5 RESOLVED, 신규 P0–P3 0건, JVM 288/288, Frontend 40/40, 하네스 4/4, 변조 DDL 13/13, 출처 경계 8/8, Worker 집중 32/32, 테스트 장애 API 10/10이었다. 제한 Migrator 및 잠긴 DEFINER 서비스 실행, 두 Tools JVM 개명과 Tools·Backend 간 승인 경합을 실제 검증했다. 독립 Chromium은 VM hydration·리다이렉트 타임아웃으로 26/31이었으며 변경 관리자 스펙은 통과했다. Codex Cloud 직접 31/31 두 차례와 동일 SHA 원격 CI 성공은 독립 브라우저 결과와 구분한다. 원격 Git과 PR API로 `aed0f22166849fd8b3a67f96510a517ecd869b55`의 main 병합을 확인했다. [PR](https://github.com/ki-sd/SakeZuki/pull/22) · [CI](https://github.com/ki-sd/SakeZuki/actions/runs/46257206478)
