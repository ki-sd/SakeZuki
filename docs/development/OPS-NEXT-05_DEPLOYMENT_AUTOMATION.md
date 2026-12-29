# OPS-NEXT-05 배포 자동화

## 기준과 문제

운영자 제공 기준은 main `1d6dee8dc7dd25f64c0c3f4a8685acce1f1d86e5`, Green generation 128, MySQL Flyway V32다. V31과 V32의 대사 정책은 설치된 실행기에 묶여 있었고, 실행기는 운영 설정 파일 자체에 가입 및 작업 제한을 요구했다. 버전 변경마다 실행기 교체와 설정 수정·복원, 새 슬롯 재시작이 필요했다.

## 일반 배포와 승인형 전환

일반 배포는 기존대로 PR 병합 후 Jenkins가 검증·발행된 main의 릴리스를 전환한다. migration tree가 달라지면 OCI가 GitHub의 main, Actions, 발행 산출물, 이미지의 digest·revision·플랫폼을 독립 검증한다. 대상 SHA의 대사 규칙과 운영 환경의 보호된 사본으로 TLS 검사, 백업, 격리 복원, Flyway 리허설, 행 대사와 앱 검증을 마친 후 Jenkins가 기존 승인자에게 계획을 제시한다.

승인 이후 OCI가 main·산출물·기준선·설정 봉인과 승인 서명을 다시 검증한다. 유지보수 503, Nginx drain, 컨테이너 정지, DB 계정 잠금, 최종 백업 후 적용과 대사를 수행한다. 제한 환경으로 새 슬롯을 먼저 검사하고 원본 운영 설정 사본으로 같은 슬롯을 다시 기동한다. 적용 영수증, Flyway, TLS, 양쪽 앱과 보호 API, 실제 가입 정책을 확인한 다음 라우트를 전환한다. 루프백과 공개 HTTPS 검증을 모두 통과하면 완료 영수증을 기록한다. Jenkins는 비밀 없는 영수증만 보관한다. SSH 응답만 유실된 경우 상태 조회로 정확히 같은 계획이 완료됐는지 확인한다.

## 실행기 신뢰 경계

호스트 설치본인 `release.py`, `migration.py`, `migration_driver.py`가 신뢰의 기준이다. Jenkins의 sudoers, forced SSH 명령, 제한된 GitHub 자격증명과 DB 역할을 재사용한다. 릴리스별로 가져오는 것은 고정 경로 `deploy/blue-green/reconciliation-releases.json`의 일반 Git blob과 기존 Flyway SQL이다. 가변 경로, Python, Compose 파일, hook을 릴리스 데이터로 받아 root에서 실행하는 기능은 없다.

V25–V32의 기존 대사 경로는 보존한다. V33부터 `reconciliation-releases.json`은 각 버전의 `sql_sha256`과 `contract`를 가진다. 최초 운영 V32에는 과거 리스크 규칙을 다시 작성할 필요가 없다. 기존 파일의 128 KiB·연속 128개 제한과 적용된 규칙 불변 조건을 유지한다.

### 버전별 승인 계약

- `before`와 `after`는 동일한 대상 스키마에서 취득한 정규화 메타데이터의 SHA-256이다. 격리 DB에서 변경 전과 예상 변경 후 각각 `migration_contract.schema(query)`를 실행하고 `migration_contract.digest(result)`로 생성한다. `query(sql)`는 기존 backup 역할과 같은 범위에서 `mysql --batch --skip-column-names --default-character-set=utf8mb4` 출력 바이트를 반환한다. 운영 DB에서 해시를 생성할 필요는 없다.
- 메타데이터에는 열 위치·타입·길이·NULL·DEFAULT·AUTO_INCREMENT 속성·생성식·문자셋·collation, 인덱스의 열 순서·식·접두 길이·가시성, PK·UNIQUE·CHECK·FK와 참조 동작을 포함한다. 순서가 의미 없는 목록, 타임스탬프 기본값과 세션 시간대, V28 ASCII 생성 열의 빈 리터럴 introducer를 정규화한다. 고정 MySQL 버전의 표현을 사용하며 버전 간 DDL 문자열의 동등성은 추측하지 않는다. 런타임 통계 및 변화하는 AUTO_INCREMENT 카운터는 제외하고 카운터를 직접 재설정하는 SQL을 차단한다.
- `risk`는 `LOW`, `MEDIUM`, `HIGH` 중 개발 PR에서 예상한 값이다. 실제 분류가 다르면 리허설을 실패 처리한다. `max_rows`는 변경된 기존 테이블 행 합계의 상한, `max_seconds`는 해당 버전 Flyway 적용 제한 시간이다. 전환 한 번에 최대 8개 버전, 선언된 적용 시간 합계 900초까지 허용한다. 제한 시간은 유지보수 종료 보장 시간이 아니다.
- `tables`에는 선언이 필요한 효과만 적는다. 새 테이블은 `{"empty":true}`, 삭제는 정확한 기존 행 수를 가진 `{"drop":n}`이다. 새 열은 `initial`에 예상 초기값을, 이름 변경은 `rename` 또는 `rename_columns`에 매핑을 적는다. 열 삭제는 `drop_columns`와 `drop_rows`로 범위와 행 수를 함께 고정한다. `backfill`은 같은 테이블의 `where` 열이 `equals`인 행에서 `column`을 `value`로 바꾸는 연산 하나와 실제 변경 행 수인 `rows`를 선언한다. 모든 값은 SQL NULL 또는 MySQL `HEX(CAST(value AS BINARY))`의 대문자 문자열이다.
- 예를 들어 `{"ITEM":{"backfill":{"where":"status","equals":null,"column":"status","value":"5245414459","rows":40}}}`은 상태가 NULL인 정확히 40행의 값을 `READY`로 만드는 계약이다. 원본에서 예상 행 집합을 계산하고 적용 후 모든 테이블의 행 집합과 비교한다. 지정되지 않은 데이터는 전부 보존해야 한다. 삭제가 선언된 열만 비교 투영에서 빠진다.

| 위험도 | 자동 검증 범위 |
| --- | --- |
| LOW | 빈 테이블·초기값이 선언된 열·일반 인덱스 추가 |
| MEDIUM | 단일 조건의 상수 백필, NULL·DEFAULT, UNIQUE·CHECK·FK 및 인덱스 변경. 10만 행 이상의 기존 테이블을 바꾸는 일반 인덱스 추가도 최소 MEDIUM |
| HIGH | 값이 그대로 보존되는 정수 타입 변환, 동일 문자셋의 문자열·바이너리 길이 변경, 명시적 테이블·열 이름 변경과 삭제 |

데이터 변환 스크립트의 의미를 SQL 문자열만으로 판정하지 않는다. SQL 허용 목록은 사용자 정의 프로시저·트리거·검증 우회 세션 설정 등을 걸러내고, 실제 영향은 격리 MySQL의 정규화 스키마와 행 대사로 확인한다. 엄격 모드 등을 운영과 복원에서 일치시킨다. 뷰 변경, 파티션, 다른 스키마 참조, 표현식·조인 백필, 기존 문자셋 전환, 기존 생성식·AUTO_INCREMENT 속성 변경, 값 손실을 허용하는 타입 변환, 개별 행 삭제는 자동화 범위 밖이다.

리허설은 보류 중인 각 버전을 순서대로 실제 Flyway에 적용한다. Jenkins 계획에 버전별 위험, 작업 유형, 영향 행 수, 리허설 시간, 제한 시간 및 복구 제약을 담고 기존 계획 ID와 HMAC 승인에 결합한다. 영향 데이터의 해시는 비공개 증적으로 유지한다. 최종 쓰기 차단 직후 생성한 백업을 다른 격리 DB에 복원하고 모든 버전을 다시 검증한다. 승인 이후 위험이 달라지거나 행 상한을 넘긴 경우, 또는 MEDIUM/HIGH 영향 테이블의 데이터가 달라진 경우에는 운영 DDL에 도달하기 전 자동 복구한다. LOW의 행 수는 승인 범위 안에서 변할 수 있다. 실제 적용에서도 버전마다 최종 복원에서 검증한 행과 스키마를 재확인한다.

## 환경 파일과 실패 복구

운영 `backend.env`에는 현재의 리터럴 Compose 정책을 유지한다. 파일은 보호된 절대 경로에 root 전용 0600으로 둔다. 기존 Spring 데이터소스·Flyway 재정의 검증을 통과해야 하며 HMAC 키에는 기존 직접 바인딩 `MEMBERCLEANUP_KEYS_BETA1`을 사용한다. 호스트는 `/var/lib/sakezuki-release/migration`의 0700 디렉터리에 원본 바이트를 0600 `backend.normal.env`로 보관하고, `backend.cutover.env`를 별도로 만든다. 가입·데모 및 기존 검수 정책이 끄도록 지정한 기능만 일시 제한한다. OAuth, R2, Turnstile, HMAC과 면제 설정 원문은 그대로 보존한다. 전환용 파일을 Compose에 경로로 전달하고, 정상 슬롯 기동 후 Docker의 실제 환경과 일치하는지 확인한다. 원본 파일을 수정하지 않는다. 사본은 최근 계획의 두 파일만 유지하며 Git, Jenkins artifact, 명령행 인자에 비밀값을 전송하지 않는다.

| 상황 | 처리 |
| --- | --- |
| CI·발행·이미지·정책·TLS 검증 실패 | 계획·승인·쓰기 차단 이전에 종료 |
| 백업·리허설 실패, 승인 거절·시간 초과, 승인 후 main 변경 | DDL 실행 없음. 새로운 계획과 승인 필요. 설정 원본 유지 |
| 유지보수·최종 백업 단계 중단 | journal이 DDL 이전임을 확인한 뒤 DB 기준선과 설정 봉인을 재검증하고, 기록한 writer 잠금 상태와 이전 슬롯을 복구. Jenkins가 끊겼으면 다음 상태 조회에서도 수행 |
| DDL 시작 이후 실패, 제한·정상 환경 기동 실패, 전환 검증 실패 | journal과 유지보수 유지. 이전 앱으로 되돌리거나 DB를 자동 복원하지 않음. [기존 장애 런북](../operations/OPS-NEXT-01_SCHEMA_CUTOVER.md) 적용 |
| 중복 또는 응답 유실 | 승인 계획·host lock·generation 및 완료 영수증 검증. 이미 활성화된 SHA는 다시 배포하지 않음 |

스키마 적용 이후에는 기존 정책대로 후보 runtime 계정만 재활성화한다. 별도 외부 writer 계정의 재활성화는 기존 호환성 정책을 따른다. 호스트·Nginx·DB 확인 자체에 실패하면 자동 복구는 중단된다.

## 최초 운영 설치

기존 A1-2와 Jenkins를 사용한다. 별도 승인된 작업 창에 Jenkins Job을 일시 정지하고 활성 전환 journal이 없는지 확인한 후 다음 순서로 한 번 설치한다.

1. main 병합 SHA, 해당 SHA의 성공한 push Actions와 발행을 확인한다. 보호된 운영 bare Git에서 기존 자격증명으로 main을 가져와 그 SHA와 일치시킨다.
2. [기존 설치 런북](../operations/OPS-NEXT-01_SCHEMA_CUTOVER.md)의 보호된 스테이징·체크섬·원자적 교체 절차로, 동일 SHA의 `release.py`(0755), `migration.py`, `migration_driver.py`, `migration_contract.py`(0644)를 `/opt/sakezuki-release/`에 root 소유로 갱신한다. 기존 `driver`, `receive.sh`, sudoers, TLS 자료, DB 역할과 V25–V32 매니페스트를 그대로 사용한다. 런북에 기록한 SHA 및 설치 파일의 해시를 대조하고 `python3 -B -E -s /opt/sakezuki-release/release.py --help`로 진입점을 점검한다.
3. 기존 `/var/lib/sakezuki-release/config.json`에 `"managed_schema_cutover": true`만 추가하고 기존 `approved_schema_cutover` 및 Jenkins 승인 조건을 유지한다. 관리자는 `backend.env` 경로·권한·기존 바인딩만 확인한다. 운영 배포 없이 `sudo /opt/sakezuki-release/release.py status`로 현재 활성 슬롯과 HTTPS를 확인한다.
4. Jenkins를 재개한다. 이후 일반 변경은 PR 병합, 스키마 변경은 리허설 결과에 대한 Jenkins 승인까지로 운영자 작업을 줄인다.

## 검증과 제한

단위 하네스는 동일 트리, 승인 거절·만료, 계획 변조, pre-DDL 복구, post-DDL 차단 및 SSH 응답 유실을 재현한다. 기존 격리 MySQL 하네스에서 테스트용 Git으로만 생성한 V33–V36을 사용한다. 빈 테이블·열·인덱스 추가, 연속 버전의 백필·제약조건·타입 변환·이름 변경·테이블 삭제와 영향 데이터 변경 차단을 확인한다. 실제 Flyway·백업·복원·기동 및 제한/정상 환경을 같은 실행기로 검증한다. 실제 실행 결과와 미검증 항목은 최종 PR에 기록한다. 운영 설치, 운영 Jenkins 승인 및 실제 운영 데이터·자격증명은 검증 대상에서 제외한다.
