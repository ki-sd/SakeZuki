# OPS-NEXT-05 배포 자동화

## 기준과 문제

운영자 제공 기준은 main `1d6dee8dc7dd25f64c0c3f4a8685acce1f1d86e5`, Green generation 128, MySQL Flyway V32다. V31과 V32의 대사 정책은 설치된 실행기에 묶여 있었고, 실행기는 운영 설정 파일 자체에 가입 및 작업 제한을 요구했다. 버전 변경마다 실행기 교체와 설정 수정·복원, 새 슬롯 재시작이 필요했다.

## 일반 배포와 승인형 전환

일반 배포는 기존대로 PR 병합 후 Jenkins가 검증·발행된 main의 릴리스를 전환한다. migration tree가 달라지면 OCI가 GitHub의 main, Actions, 발행 산출물, 이미지의 digest·revision·플랫폼을 독립 검증한다. 대상 SHA의 대사 규칙과 운영 환경의 보호된 사본으로 TLS 검사, 백업, 격리 복원, Flyway 리허설, 행 대사와 앱 검증을 마친 후 Jenkins가 기존 승인자에게 계획을 제시한다.

승인 이후 OCI가 main·산출물·기준선·설정 봉인과 승인 서명을 다시 검증한다. 유지보수 503, Nginx drain, 컨테이너 정지, DB 계정 잠금, 최종 백업 후 적용과 대사를 수행한다. 제한 환경으로 새 슬롯을 먼저 검사하고 원본 운영 설정 사본으로 같은 슬롯을 다시 기동한다. 적용 영수증, Flyway, TLS, 양쪽 앱과 보호 API, 실제 가입 정책을 확인한 다음 라우트를 전환한다. 루프백과 공개 HTTPS 검증을 모두 통과하면 완료 영수증을 기록한다. Jenkins는 비밀 없는 영수증만 보관한다. SSH 응답만 유실된 경우 상태 조회로 정확히 같은 계획이 완료됐는지 확인한다.

## 실행기 신뢰 경계

호스트 설치본인 `release.py`, `migration.py`, `migration_driver.py`가 신뢰의 기준이다. Jenkins의 sudoers, forced SSH 명령, 제한된 GitHub 자격증명과 DB 역할을 재사용한다. 릴리스별로 가져오는 것은 고정 경로 `deploy/blue-green/reconciliation-releases.json`의 일반 Git blob과 기존 Flyway SQL이다. 가변 경로, Python, Compose 파일, hook을 릴리스 데이터로 받아 root에서 실행하는 기능은 없다.

V25–V32 대사는 기존 설치 매니페스트와 규칙을 사용한다. V33 이후에는 버전마다 다음 계약을 적용한다.

- 규칙 키는 33부터 대상 버전까지 연속이며, 기존에 적용된 규칙은 보관된 활성 규칙 및 활성 SHA와 일치해야 한다. 문서 크기는 128 KiB, 항목은 128개까지다.
- 각 규칙은 `sql_sha256`과 `tables`만 가진다. 용도에 맞게 새 빈 테이블, 기존 테이블의 새 열에 대한 초기값, 인덱스만 추가할 때 빈 `tables`를 선언한다. `tables`의 각 엔트리는 `schema`와 `initial`을 가진다.
- `schema`는 열 이름을 키로, `[DATA_TYPE, COLUMN_TYPE]`을 값으로 하는 사전을 Python `json.dumps(..., sort_keys=True, separators=(",", ":"), ensure_ascii=True)`로 인코딩한 SHA-256이다. 운영 대상이 아닌 격리 리허설의 `information_schema.columns`에서 읽는다.
- `initial`은 새 테이블에 대해 `"empty"`, 기존 테이블의 새 열에 대해 `{"column": null}` 또는 SQL `HEX(CAST(column AS BINARY))`의 대문자 결과를 갖는 사전이다. 예를 들어 문자열 `fixture`의 초기값은 `"66697874757265"`다. 기존 열 정의, 행 값 보존 및 새 구조 범위를 재검증한다.
- 자동화의 검토 범위는 V32 이상에서의 추가형 변경이다. 데이터 백필, 기존 열 타입 변경, 데이터가 들어 있는 신규 테이블 등 선언 범위 밖의 변경은 실패로 처리하고 별도 검토한다. 두 보류 버전이 같은 새 테이블을 생성하고 다시 변경하는 경우 버전을 나눠 각각 검증한다.

규칙의 스키마 값은 예상안을 기술할 뿐이다. 실제 메타데이터와 행 대사 결과를 격리 리허설과 운영 적용에서 비교하고, 정책이나 SQL이 바뀌면 승인을 다시 받아야 한다. 실행기 자체 변경이 필요한 보안 수정과 선언 계약 확장은 최초 설치와 동일한 신뢰 절차로 별도 설치한다.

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
2. [기존 설치 런북](../operations/OPS-NEXT-01_SCHEMA_CUTOVER.md)의 보호된 스테이징·체크섬·원자적 교체 절차로, 동일 SHA의 `release.py`(0755), `migration.py`와 `migration_driver.py`(0644)를 `/opt/sakezuki-release/`에 root 소유로 갱신한다. 기존 `driver`, `receive.sh`, sudoers, TLS 자료, DB 역할과 V25–V32 매니페스트를 그대로 사용한다. 런북에 기록한 SHA 및 설치 파일의 해시를 대조하고 `python3 -B -E -s /opt/sakezuki-release/release.py --help`로 진입점을 점검한다.
3. 기존 `/var/lib/sakezuki-release/config.json`에 `"managed_schema_cutover": true`만 추가하고 기존 `approved_schema_cutover` 및 Jenkins 승인 조건을 유지한다. 관리자는 `backend.env` 경로·권한·기존 바인딩만 확인한다. 운영 배포 없이 `sudo /opt/sakezuki-release/release.py status`로 현재 활성 슬롯과 HTTPS를 확인한다.
4. Jenkins를 재개한다. 이후 일반 변경은 PR 병합, 스키마 변경은 리허설 결과에 대한 Jenkins 승인까지로 운영자 작업을 줄인다.

## 검증과 제한

단위 하네스는 동일 트리, 승인 거절·만료, 계획 변조, pre-DDL 복구, post-DDL 차단 및 SSH 응답 유실을 재현한다. 기존 격리 MySQL 하네스에 테스트용 Git에서만 생성한 V33 빈 테이블과 V34 열 추가를 연결했다. 실제 Flyway·백업·복원·기동 및 제한/정상 환경을 같은 실행기로 검증하는 범위다. 실제 실행 결과와 미검증 항목은 최종 PR에 기록한다. 운영 설치, 운영 Jenkins 승인 및 실제 운영 데이터·자격증명은 검증 대상에서 제외한다.
