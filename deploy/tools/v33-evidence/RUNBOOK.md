# QUALITY-03A 운영 V32 증거 수집 절차

상태는 **사전 준비**다. 대상은 OCI AlwaysFree-A1-2다. 수집기가 검증하는 V33 SQL 기준은 Draft PR #96의 커밋 `6968b63fb99642786cc1a2de415e9e15f2b68708`이다. 운영에 접속하거나 실행하지 않았다. 도구는 승인 계획·운영 계약을 생성하지 않는다.

## 독립 QA와 운영자 사전점검

1. 검토자가 [collect.py](collect.py)를 읽고 기존 릴리스·백업의 승인 범위를 확인한다. 파일 SHA-256을 대조한 뒤 운영자가 기존 보호된 전송 경로를 통해 검토본을 root 전용 위치로 전달한다. 운영 배포용 SSH, Jenkins 강제 명령, sudoers에는 이 도구를 추가하지 않는다.
2. 운영자는 기존 관리 경로에서 A1-2 호스트·현재 슬롯·MySQL V32·보호된 로컬 설정을 확인한다. 실행기 소스 기준은 main `f19de38683ff5115989bbf1f8b425cd49c350184`이다. 스크립트는 설치본의 Python 모듈과 기존 매니페스트를 해당 Git blob과 바이트 단위로 대조한다. 보호 경로와 고정 파일 해시는 import 전에 확인한다. 설치 파일은 root 소유 일반 파일, 단일 하드링크, 그룹·기타 쓰기 금지 조건을 충족해야 한다. 현재 설치본은 이 작업에서 직접 확인하지 않았다. 불일치하면 중단하고 설치 증거를 독립 QA에 제시한다.
3. 배포·백업·복구 작업 및 승인 대기가 없는 저부하 시간대를 고른다. 스크립트는 기존 배포 잠금→백업 드라이버 잠금 순서로 비차단 획득하고, 미완료 전환·복구·승인 및 남아 있는 드라이버 컨테이너를 검사한다. 잠금이 걸린 동안 일반 서비스 쓰기는 유지되지만 신규 배포·백업이 대기하거나 실패할 수 있다. DDL 병행 금지. 운영 스키마 상태는 시작과 종료에 비교한다.
4. 기존 정기 백업에서 승인·검증된 V32 `daily-<24자리 hex>` 한 벌을 고른다. 백업 선택은 운영자가 맡는다. 백업을 새로 생성하거나 복사본을 외부로 이동할 필요는 없다. 요구된 백업이 없으면 중단하고 기존 승인 백업 절차에 따라 확보한다. 파일 종류·소유권·0600·단일 링크, UUID·사이즈·SHA-256, 복원 후 Flyway 이력과 스키마를 확인한다. 호스트 메모리와 디스크 여유, 기존 고정 MySQL·Flyway 이미지가 로컬에 있는지 확인한다. 디스크나 메모리 부족 시 실행을 미룬다.
5. Git 검토본은 root가 제어하는 절대 경로 아래의 깨끗한 일반 checkout을 준비한다. `.git`이 실제 보호된 디렉터리인 별도 checkout을 사용한다. 두 SHA의 Git 객체가 모두 있어야 한다. 수집기는 고정 경로 Git, 자체 환경, 비대화형 설정을 사용한다. 로컬 설정은 일반 checkout 키만 허용하며 include·필터를 차단하고 fsmonitor를 끈다. 인증정보, 운영 설정, 덤프를 Git에 넣지 않는다.

## 실행

아래는 **승인과 독립 QA 이후 운영자가 A1-2에서 실행할 절차**다. 도구 설치나 실행기 교체는 포함하지 않는다. `/root/sakezuki-v33-evidence`에 검토한 스크립트를 root 소유 0600으로 둔다. 변수는 기존 승인 경로와 백업 식별자로 지정한다.

```bash
set -euo pipefail
set +x
umask 077
test "$(id -u)" = 0
test -n "${REVIEWED_CHECKOUT:?}"
test -n "${APPROVED_DAILY_BACKUP:?}"
sha256sum /root/sakezuki-v33-evidence/collect.py
/usr/bin/python3 -I -B /root/sakezuki-v33-evidence/collect.py \
  "$REVIEWED_CHECKOUT" "$APPROVED_DAILY_BACKUP" --reviewed-a1-2
```

예상 성공 출력은 `Review locally: .../share.json`과 `View grants review remains PENDING` 두 줄이다. 경로는 로컬에만 남긴다. 실패는 비공개 출력 보호를 위해 단계와 예외 종류만 알린다. 셸 트레이스나 임시 MySQL 옵션 파일로 원인을 출력하지 않는다.

## 실행 범위와 판정

| 경계 | 실행 내용 |
|---|---|
| 운영 DB `backup` | 기존 고정 MySQL 클라이언트와 보호된 옵션·CA로 `VERIFY_IDENTITY`. DB UUID·서버 버전·스키마·현재 계정·TLS, `SHOW GRANTS`의 기존 `SELECT/SHOW VIEW` 범위를 검사. 읽기 전용 트랜잭션에서 Flyway 역사, 서버 정책, 대사 메타데이터, `VIEW_TABLE_USAGE` 수집. 각 승인 범위 뷰에 `SELECT 1 … LIMIT 0` 실행. 기존 복원 함수의 DEFINER 목록 조회는 추가 읽기 한 건이다. |
| 운영 DB `fence` | 이미 배치된 권한을 사용한다. 같은 DB·TLS·현재 계정을 확인한 뒤 정확한 `User/Host`로 `mysql.user` 존재 여부를 `COUNT(*)`로 조회하고 해당 계정의 `SHOW GRANTS FOR`만 수행한다. 해당 계정은 다른 운영 기능에서 쓸 수 있는 권한도 갖고 있으므로 독립 QA에서 이 도구의 호출 범위를 확인한다. 인증 열이나 계정 파일을 출력하지 않는다. 두 계정 중 하나의 현재 권한이 부족하면 즉시 중단한다. |
| 호스트 파일·Docker | 기존 잠금 파일과 보호된 백업을 사용한다. 기존 실행기·설정·백업은 읽기만 한다. root 전용 임시 작업 디렉터리에 DB 옵션 파일과 검증된 Flyway SQL을 새로 기록한다. 임시 MySQL 클라이언트 컨테이너에는 로그를 남기지 않는다. 마지막에 새 0700 폴더와 0600 증거 파일 두 개만 남긴다. |
| 격리 복원 DB | 설치된 `restore_mysql`을 호출한다. 네트워크 `none`, 일회용 `/var/lib/mysql` tmpfs, 포트 비공개, 운영 볼륨 마운트 없음, 운영과 다른 UUID, 같은 스키마명·MySQL 버전. 복원 전 덤프 SHA 확인. 격리 내부에서만 로그인 잠금 DEFINER와 SELECT 권한을 재현한다. Flyway는 복원 컨테이너의 네트워크 네임스페이스와 명시적 `127.0.0.1:3306` URL만 사용한다. 운영 Flyway·운영 writer fence·컷오버 phase는 호출하지 않는다. |
| A 구조 | V1–V32 Git blob 불변과 정확한 Flyway 체크섬, `schema()` 전체 메타데이터 동등성, 엄격 모드 등 서버 정책을 확인한다. V33 SQL SHA 고정, 기존 대사 `prepare/verify`, Flyway 전후 validate, 보호 행 보존, 신규 빈 테이블, 영향 0행, LOW, 60초 DDL 상한을 판정한다. V33 테이블의 UUID PK/FK, `ON DELETE CASCADE` 및 만료 인덱스는 고정 SQL과 DDL 이후 메타데이터 해시에 결합된다. |
| B 권한 | 실제 DEFINER 존재·현재 `SHOW GRANTS FOR`·뷰 열기 결과를 별도로 수집한다. 스크립트는 외부 스키마 의존이나 이 수집 범위 밖인 `SQL SECURITY INVOKER`가 발견되면 중단한다. 복원에서의 권한은 기존 실행기가 부여하는 읽기 전용 합성 권한이다. 운영의 역할·활성 권한을 그대로 재현했다는 판정은 운영자 검토 전까지 보류한다. |

## 비공개 권한 검토와 공유

운영자와 독립 QA는 A1-2의 보호된 위치에서만 `private.json`을 검토한다.

- 뷰 정의 및 MySQL이 보고한 의존성 목록을 대조한다. MySQL 메타데이터 가시성으로 목록이 일부만 보일 수 있다. 뷰별 참조 테이블·열, 중첩 뷰·각 뷰의 DEFINER를 추적한다. 미해석 참조, 외부 스키마, 사용자 정의 함수, 예상 외 의존성이 있으면 BLOCKED다.
- 해당 사용자와 호스트의 **현재 유효한** SELECT 범위를 검토한다. 직접 스키마·테이블·열 권한, 역할 부여와 활성화·기본 역할, 부분 REVOKE, 중첩 뷰의 권한 주체를 확인한다. `SHOW GRANTS`에 역할이 포함된 경우 기존 권한으로 역할 전개와 기본 역할을 별도 검토한다. 간접 권한이나 접근 가능 범위를 확인할 수 없으면 BLOCKED다. 운영 DEFINER를 추정하거나 계정·권한을 바꾸지 않는다.
- 뷰 열기 검사는 운영 백업 계정으로 상수 SELECT를 수행한다. 격리에서 운영 권한 범위를 직접 재현해야 할 경우 운영에서 확인된 참조 객체의 읽기 권한만 로그인 잠금 합성 계정으로 재현한다. 격리에서 검증할 정적 바인딩·중첩 경계가 불명확하면 BLOCKED다.
- 공유는 `share.json`의 스키마 버전·판정·SHA-256·파일 무결성 해시로 한정한다. 별도 권한 검토 판정과 승인 식별자도 계정명을 빼고 전달할 수 있다. `private.json`, DB UUID·Host·계정·GRANT 원문·뷰 SQL·덤프·개별 행 해시는 공유하지 않는다. `privateEvidenceSha256`은 보호된 로컬 증거 파일 무결성 확인용이며 승인 서명은 아니다.

## 실패 및 정리

오류·시간 초과·신호 시 스크립트는 자체 컨테이너와 임시 옵션 파일을 정리하고 기존 잠금을 반환한다. 강제 종료나 Docker 장애 뒤에는 드라이버 라벨 컨테이너가 남아 다음 시도를 차단할 수 있다. A1-2에서 새 작업·백업·컷오버가 없는지 확인하고, 기존 복구 런북을 따라 이번 실행의 컨테이너 ID와 마운트를 확인한 뒤 해당 임시 자원만 정리한다. 컨테이너 라벨 전체를 일괄 삭제하는 명령은 사용하지 않는다. 기존 백업과 실행기, 서비스 DB를 보존한다.

A와 B가 모두 승인된 이후에만 검증된 `before/after`를 V33 매니페스트 후보로 사용한다. 실제 등록과 이후 Jenkins 승인은 별도 작업이다. 이번에는 PR #96을 Draft로 유지한다.

## 사전 검증 기록

로컬 도구 테스트는 고정 Git blob과 V33 SQL 해시, 허용 계정과 쿼리, 외부 의존성·INVOKER·DEFINER 누락 차단, 격리 루프백 Flyway, 증거 덮어쓰기 차단을 확인한다. 네트워크를 끈 실제 MySQL 8.4.13에서 읽기 전용 메타데이터 수집, DEFINER 존재·권한 조회 및 SELECT 권한 회수 시 뷰 검사가 실패하는 것을 확인했다. Docker 복원은 아래 OPS 합성 하네스에서 실행한다. A1-2 계정 접속과 운영 권한 판정은 별도 승인 작업이다.

독립 QA는 저장소 루트에서 다음 명령으로 체크섬과 표적 테스트를 검증한다. 고정 커밋 두 개를 읽을 수 있도록 전체 Git 이력을 사용한다. 운영 서버에서는 이 QA 명령을 실행하지 않는다.

```bash
(cd deploy/tools/v33-evidence && sha256sum -c SHA256SUMS)
SAKEZUKI_QA_CHECKOUT="$(git rev-parse --show-toplevel)" \
  python3 -B deploy/tools/v33-evidence/test_collect.py
```

### 선택 검증 · 소켓 전용 MySQL

[qa_mysql.py](qa_mysql.py)는 실 MySQL에서 읽기 전용 수집 SQL과 DEFINER 권한 회수 차단을 확인하는 합성 테스트다. DB·계정·테이블 픽스처는 스크립트 안에 있다. 네트워크가 꺼진 전용 일회용 서버에서만 실행한다. 이 테스트는 합성 DB와 계정을 생성·삭제하므로 운영 서버에서 실행하지 않는다.

Linux QA 호스트에서 검증된 네이티브 MySQL 8.4.13 배포판의 `bin/mysql`을 `/dev/shm/sakezuki-v33-evidence-qa.XXXXXX/bin/mysql` 형식의 전용 디렉터리에 놓는다. 같은 경로 아래의 전용 데이터 디렉터리로 서버를 초기화하고, `--skip-networking --mysqlx=OFF --socket="$qa_dir/mysql.sock"`을 사용한다. 초기화한 합성 서버의 root 소켓 접속과 새 데이터 디렉터리를 확인한다. `qa_dir`은 이 임시 디렉터리의 실제 절대 경로다.

```bash
printf '%s\n' "${qa_dir:?}" > deploy/tools/v33-evidence/.mysql-qa-path
SAKEZUKI_QA_CHECKOUT="$(git rev-parse --show-toplevel)" \
  python3 -B deploy/tools/v33-evidence/qa_mysql.py
```

테스트를 마치면 해당 임시 서버를 종료하고 자체 데이터 디렉터리와 `.mysql-qa-path`를 정리한다. 임시 경로, SQL 출력 또는 테스트 DB 파일은 커밋 대상에서 제외한다.

### Docker 전체 복원 · OPS 합성 하네스

기존 GitHub Actions의 **운영 DB 실행기 격리 검증**과 같은 경로다. 저장소 루트에서 Docker·OpenSSL·keytool을 사용할 수 있는 일회용 Linux QA 머신에서만 실행한다. 기존 검증 태그를 사용하고, CI 로그의 `V33 isolated images`에서 이미지 ID와 레지스트리 digest를 확인한다.

```bash
docker pull mysql:8.4.13
docker pull flyway/flyway:12.4.0
docker pull curlimages/curl:8.14.1
docker build --label org.opencontainers.image.revision="$(git rev-parse HEAD)" \
  -t sakezuki-ops-qa-backend:local backend
python3 -B deploy/blue-green/test_migration_driver_mysql.py
```

[합성 어댑터](docker_rehearsal.py)는 기존 하네스가 만든 V1–V32 이력과 정기 백업을 재사용한다. 수집기의 파일·DB·Flyway 복원 흐름은 실제 코드로 실행하고, 운영 호스트에만 해당하는 CLI 진입 검증에는 합성 입력을 주입한다. 성공 시 `PASS V33 Docker E2E`와 부정 테스트 판정 5개가 로그에 나온다. 운영의 실제 계정·권한·백업은 사용하지 않는다. 실행 후 새 복원 컨테이너나 작업 경로가 남지 않았는지, 합성 기준 DB의 이력·스키마와 백업 파일이 보존됐는지 확인한다.
