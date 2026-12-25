# OPS-NEXT-01 승인 기반 스키마 전환

OPS-NEXT-03의 기준 main은 [PR #70](https://github.com/ki-sd/SakeZuki/pull/70)이 병합된 `f496261d2642770558ec28f2a77641621854ebcc`다. 사용자 제공 운영 기준선은 A1-2 ARM64 2 OCPU / 12 GiB, Green generation 92, MySQL 8.4.13, Flyway V25다. V25 tree는 `710210edf8a6b6644c9186ddcf3966ed7b68631d`이며, 저장소의 전환 목표는 V29다. 실제 기준선은 승인된 운영 창의 읽기 전용 사전점검에서 대조한다. [운영 기준선](OCI_CICD_RUNTIME.md)

## 배포 분기

- 같은 migration tree의 새 릴리스는 기존 SHA·발행 검증, pinned SSH, OCI 잠금과 Blue/Green 전환을 거친다. DB 백업과 운영자 승인 단계는 생략한다.
- 다른 tree는 기존 `deploy`에서 계속 거부한다. 별도 분기를 Jenkins와 OCI 양쪽에서 명시적으로 켜고 운영 사이트의 전환 실행기를 설치한 경우에만 계획 명령을 사용할 수 있다.
- 계획 생성은 배포 잠금 안에서 끝난다. 승인 대기 중 OCI 프로세스와 DB 잠금은 해제된다. Jenkins 단일 배포 Agent 할당은 유지된다. Job 전체 제한은 70분이며 승인 단계는 최대 25분, 호스트 계획은 30분간 유효하다.
- 운영자는 활성·대상 SHA, 순번, DB 식별자와 이력 해시, 적용 버전과 파일 해시, 이미지 digest, 발행 워크플로 회차와 Artifact 해시, 백업·복원·대사·readiness 증적, 유지보수와 복구 조건을 확인한다. 표준 Jenkins Input Step의 submitter allowlist를 사용한다. Jenkins 관리자는 플러그인 권한상 승인 가능하므로 Job과 자격증명 접근을 제한한다.
- 서명 키는 승인 완료 후 별도 단계에만 바인딩한다. 호스트는 계획 ID와 승인자에 대한 HMAC-SHA256을 확인한다. 강제 SSH 키만으로는 승인 서명을 만들 수 없다. 승인 후 정확한 원격 main과 현재 발행 회차, 서버·이력·보호된 설정, 순번과 이미지를 재확인한다. 적용 직전에도 main 발행과 DB 이력을 재확인한다. 승인 취소·만료·기준선 변경 시 새 계획부터 시작한다.

## SQL 출처와 권한

OCI 호스트는 고정된 GitHub 저장소에서 main을 내려받고 자체 읽기 전용 토큰으로 발행 Artifact를 검증한다. 보호된 bare 저장소 사용을 전제로 한다. 적용 파일은 확인된 commit에서 Git tree와 blob으로 읽는다. SSH 본문은 제한된 JSON으로 받으며 SQL이나 경로를 받지 않는다. 정규 이름의 `100644` SQL만 허용하고 순번 연속성, 기존 파일의 바이트 동일성, 현재 Flyway 버전·스크립트·체크섬·성공 상태를 확인한다. 실행 기간에만 전용 0700 디렉터리에 SQL을 작성한다.

읽기 전용 점검, 백업, 격리 DB 관리자, 운영 Flyway migrator, 운영 런타임을 각 역할에 맞게 제한한다. 운영 런타임의 기존 DML과 Flyway 검증 권한을 유지한다. DB 작업은 제한된 migrator로 수행하고 애플리케이션과 R2·OAuth·Gemini 자격증명을 전환 실행기에 제공하지 않는다. 백업 파일, 원본 대사 결과, SQL 및 Secret은 OCI 내부 접근 제어에 둔다. Jenkins에는 식별자, 검증 상태와 무결성 해시만 보낸다.

## OCI 실행기 연동 상태

저장소의 `deploy/blue-green/migration_driver.py`가 승인형 전환의 DB 점검·실행 단계를 담당한다. `driver`는 고정 경로의 Python 실행기를 부르는 래퍼다. 드라이버는 V25 이상에서 V31 이하로의 추가 마이그레이션을 지원한다. [V30 상품 이력 전환과 HMAC 설정](../development/ADMIN-NEXT-04_CATALOG_HISTORY.md#운영-인수인계)을 확인한다. [V31 대표 이미지 작업 전환](../development/ADMIN-NEXT-04B_SAKE_IMAGES.md#v31과-운영-적용)을 확인한다. 이후 버전은 대사 정책과 의도된 데이터 변경을 검토한 뒤 지원 범위를 확장한다. 드라이버 설치와 두 활성화 설정은 별도 운영 승인 대상이다.

| 단계 | 동작 |
| --- | --- |
| `inspect` | MySQL 8.4.x의 승인된 패치 버전·UUID·스키마, TLS 서버 신원과 접속 계정, Flyway 이력을 확인한다. 계정 역할과 후보 Compose 설정을 검사하고 보호된 설정·TLS 파일·대사 기준의 HMAC 요약을 반환한다. |
| `probe-candidate` | 계획 생성과 승인 재검증에서 실제 슬롯 Compose 설정과 후보 digest로 JDBC 전용 프로세스를 실행한다. 운영 DB에 읽기 전용 세션을 열고 VERIFY_IDENTITY, TLS cipher와 서버 UUID를 검증한다. |
| `rehearse` | InnoDB 덤프와 해시를 보관한다. `--network none`인 빈 MySQL에 복원하고 루프백을 공유하는 Flyway 12.4.0으로 이전 이력 validate, apply, 새 이력 validate를 수행한다. 같은 루프백에서 합성 자격증명으로 후보 백엔드를 시작해 readiness·카탈로그·보호된 엔드포인트를 확인한다. |
| `quiesce` | 유지보수 표식과 호스트 journal, 두 슬롯·별도 writer 정지를 확인한다. DB 런타임 및 구성된 추가 writer 계정을 잠그고 다른 foreground 연결, 예약 및 활성 Worker 작업을 검사한다. |
| `final-backup` | 승인된 리허설 증적 및 백업 바이트를 검증하고, DB 쓰기 차단이 유지된 상태에서 전환 직전 덤프와 행별 해시 대사 기준을 별도로 저장한다. |
| `migrate` | 최종 백업과 대사를 다시 확인하고 정확한 Git tree의 SQL만 전용 migrator로 적용한다. 대상 버전·전체 이력·도메인 대사와 불변식을 확인한다. |
| `preflight-candidate` | 적용 증적, 후보 설정, 실제 런타임 권한을 확인한다. 이후 후보에 필요한 정확한 DB 런타임 계정만 잠금을 푼다. |
| `check-candidate` | 배포 슬롯과 고정 이미지, 실제 Compose 환경, DB 계정, 로컬 readiness·카탈로그·인증 경계를 검증한다. 운영 점검은 추천·크레딧·인증 데이터 대사와 비인증 접근 경계를 확인한다. CI는 합성 계정으로 후보 로그인·세션 갱신·기존 추천 재열람 및 크레딧 잔액 보존을 검증한다. |

V25 업무 테이블 44개와 Blue/Green 공용 테이블 4개를 포함해 기존 행을 대사한다. [테이블·버전 목록](../../deploy/blue-green/reconciliation-schema.json)은 실제 MySQL 8.4.13에서 V25–V29와 `shared-schema.sql`을 적용한 열 이름·타입·선언 정밀도의 해시를 담는다. 인벤토리 밖 테이블 또는 열은 전환을 차단한다. Flyway 이력은 별도 버전·체크섬 검증을 적용하고 뷰 계약은 Flyway와 후보 기동 스모크에서 확인한다.

DECIMAL과 정수는 정확한 문자 표현을 사용한다. FLOAT를 DOUBLE로 승격하고 JSON의 왕복 가능한 숫자 표현을 사용한다. 문자열과 바이너리는 바이트를 HEX로, 날짜·시간은 UTC 세션의 소수초를 포함한 문자로 직렬화한다. JSON 배열에서 NULL과 빈 값을 구분하고 정렬된 고정 길이 행 SHA-256을 스트리밍한다. 기존 열의 값은 보존하고 새 테이블의 빈 상태·시드, V27 회원 키 재현 등은 적용된 버전에 맞게 별도 검사한다. SQL 원문 결과를 Jenkins로 전달하지 않는다. 백업은 root 전용 경로에 쓰며 리허설 증적과 최종 백업 증적은 다른 ID를 사용한다.

## 최초 설치와 실행 순서

1. 별도 승인 작업에서 정지된 작업과 실제 활성 슬롯을 확인한다. `sudo /opt/sakezuki-release/release.py status`, `df -h`, `df -i`, `free -m`, `docker system df` 및 권한이 제한된 설정으로 작성한 Flyway 읽기 전용 검사로 기준선을 대조한다. 실행 중인 `schema_change`가 있으면 host state 파일을 읽고 장애 절차로 전환한다.
2. 검토된 릴리스 SHA의 설치 파일 목록과 `sha256sum`을 비교한다. `release.py`, `receive.sh`, `slot.yaml`, `slot-tls.yaml`, `reconciliation-schema.json`, `migration.py`, `migration_driver.py`, `github_gate.py` 및 생성한 Nginx 템플릿을 root 소유로 설치하고 다시 확인한다. `prepare_proxy.py`로 사용자 지정 TLS 설정과 호환되는 템플릿을 만든다. 기존 마운트를 보존하고 별도 승인된 검증에서 `nginx -t`와 HTTPS 유지보수 응답을 확인한다. 옛 receiver는 두 신규 명령을 거부한다.
3. 기존 두 sudoers 항목에 정확한 `/opt/sakezuki-release/release.py plan-migration`과 `/opt/sakezuki-release/release.py apply-migration`만 추가한다. 관리자는 `visudo -c`와 forced command의 거부 동작을 확인한다. SSH 키에 `restrict`와 root 관리 receiver를 유지한다. Docker 그룹 및 임의 명령 권한을 추가하지 않는다.
4. root가 `/var/lib/sakezuki-release/migration`과 `/etc/sakezuki/migration`을 0700으로 설치한다. 보호된 bare 저장소 `git`, 읽기 전용 `github-token`, 32바이트 이상의 무작위 `approval-key`를 설치한다. 비밀 파일은 0600으로 보관한다. Jenkins에서는 동일 키의 Secret file을 `sakezuki-schema-approval-key`로 배포 Job에서만 접근 가능하게 설정한다. 기존 pinned known_hosts와 verify 토큰을 유지한다.
5. Pipeline Input Step과 Credentials Binding을 확인하고, 운영 실행기·DB 계정 분리·Nginx 유지보수 검증을 마친 후 승인된 설치에서만 `approved_schema_cutover` 및 `SAKEZUKI_SCHEMA_APPROVAL_ENABLED`를 켠다. `SAKEZUKI_SCHEMA_APPROVERS`에 허용 사용자 또는 그룹을 지정한다.
6. 마이그레이션이 포함된 정확한 main 발행을 기다린다. 운영자는 Job이 보여주는 계획 및 내부 리허설 증적을 확인하고 유지보수 창을 승인한다. 별도 빈 restore의 백업 무결성·정합성·readiness를 확인한 다음 승인한다. 권한 또는 설정이 빠졌거나 리허설에 실패하면 정상 배포 gate는 계속 tree 차이를 차단한다.
7. OCI에서는 journal을 먼저 저장하고 Nginx의 503 유지보수 표식을 영속화한다. 기존 Nginx worker를 배수하고 별도 writer를 차단한다. 기존 앱 정지, 최종 백업, DDL 적용·validate·대사 후 후보 슬롯 readiness를 확인한다. 새 라우팅 worker를 준비하고 유지보수를 해제한다. HTTPS/API/프런트와 릴리스 표식 확인 후 새 tree와 순번을 확정한다. 이전 릴리스는 비호환이므로 이전 슬롯 포인터를 비운다. 다음 동일 tree 배포가 정상 확정되어야 새 호환 롤백 대상을 갖는다.

### 드라이버 전용 최초 설정

- 기존 파일을 백업하고 아래 파일의 SHA-256과 권한을 확인한다. 초기 설치에서만 새 경로에 복사하고 운영 설정을 덮어쓰지 않는다.
  - `driver`를 `/etc/sakezuki/migration/driver`에 root 소유 0755로 설치한다.
  - `migration_driver.py`를 `/opt/sakezuki-release/`에 root 소유 0644로 설치한다. 기존 `release.py`, `migration.py`, `github_gate.py`와 같은 SHA를 사용한다.
  - `migration-driver.example.json`과 `migration-accounts.example.json`을 각각 `driver.json`과 `accounts.json`으로 검토·설치한다. 설정/자격증명 파일은 root 소유 0600, 전용 백업 디렉터리는 0700으로 설정한다. 비밀번호는 20자 이상의 독립 무작위 값으로 준비하고 `A–Z a–z 0–9 . _ ~ ! + -`만 사용한다.
- 데이터베이스 UUID와 TLS SAN, 스키마·네트워크를 실제 OCI에서 읽기 전용으로 대조한다. mysql 8.4 클라이언트, Flyway 12.4.0, curl 이미지의 검토된 아키텍처와 digest를 확인하고 로컬 `docker image inspect --format '{{.Id}}'` 결과를 설정한다. 실행 중 이미지 pull은 하지 않는다. `tls_ca` PEM과 비밀 키가 없는 PKCS12 trust store를 넣는다. 검증된 Backend 릴리스에서 MySQL Connector/J 라이브러리의 체크섬을 확인한 뒤 `mysql_connector`로 설치한다. Flyway는 이 JDBC 드라이버로 TLS 서버 신원을 검증한다. 고정 trust store를 여는 비밀번호는 `changeit`이다. 운영 후보는 동일한 대상 및 `sslMode=VERIFY_IDENTITY`가 들어간 `SPRING_DATASOURCE_URL`을 명시한다. Compose 백엔드 env는 리터럴 값으로 두고 공개 가입은 `AUTH_SIGNUP_MODE=CLOSED`로 지정한다.
- 배포 `config.json`의 `backend_trust_store`에 `{"path":"/etc/sakezuki/migration/mysql-trust.p12","sha256":"<검토한 SHA-256>"}`를 지정한다. 드라이버 `trust_store`와 동일한 root 소유 파일을 사용한다. 이 설정을 사용하는 슬롯은 `slot-tls.yaml`로 `/run/mysql-trust.p12`를 읽기 전용으로 마운트한다. JDBC URL은 이 경로, PKCS12 타입, `fallbackToSystemTrustStore=false`를 명시한다. 마운트 설정과 파일 해시는 승인 증적에 포함된다. 계획 및 승인 후 JDBC 점검과 DDL 직전 해시 재검증 사이에 파일을 갱신하면 새 계획이 필요하다. TLS 설정을 사용하지 않는 기존 일반 배포는 기본 슬롯 파일로 실행한다.
- 점검 계정에 대상 스키마 SELECT, 백업 계정에 대상 SELECT·SHOW VIEW, migrator에 대상 스키마용 Flyway DDL/DML, 런타임에는 대상 DML만 부여한다. 상속 역할·전역 런타임 권한은 지원하지 않는다. 별도 fence 계정에는 전용 MySQL 인스턴스에서만 `CREATE USER`, `PROCESS`, `mysql.*`과 `performance_schema.*`·대상 스키마 SELECT를 부여한다. 이 계정은 계정 잠금 권한을 가지므로 Jenkins에 전달하지 않는다. DB는 앱 전용 인스턴스를 전제로 하며 관리자·다른 배치의 동시 접속을 차단한다. 각 계정에 TLS를 요구한다.
- 승인된 기존 슬롯은 Compose 프로젝트 라벨로 찾는다. 별도 Worker·배치 컨테이너는 `writers`에 실제 이름을 등록하고 관련 DB 사용자 이름은 `extra_writers`에 등록한다. 창 시작 전에 운영자가 이들을 정지한다. 추가 writer 잠금은 자동 복구하지 않으므로 성공 후 별도 승인으로 재개한다.
- 전용 백업 경로는 A1-2 내부의 기존 `/var/lib/sakezuki-schema-backup`을 사용할 수 있다. 리허설과 최종 백업은 같은 호스트에서도 서로 다른 ID와 SHA-256으로 검증한다. 기존 `driver.json`에 `recovery_attestation`이 남아 있어도 무시한다. 외부 증적 파일, 증적 만료 시각, 독립 저장소 복원 증적은 계획과 적용의 필수 조건에서 제외한다.
- 활성화 전에 보호된 호스트에서 `printf '{}' | sudo /etc/sakezuki/migration/driver inspect`를 운영 관리자 전용으로 실행해 대상과 이력을 점검한다. Jenkins sudoers에는 기존 release 명령만 남긴다. 운영 계획·적용을 읽기 권한자나 PR SCM 코드가 제어할 수 없도록 Job/Agent의 변경 권한과 Secret 파일 범위를 검증한다. HMAC은 신뢰된 Jenkins 승인 흐름이 생성한 값을 확인하며 Jenkins 사용자 신원을 독립적으로 증명하지 않는다.

## OPS-NEXT-04 Git HTTPS 인증과 후보 환경

A1-2에서 같은 PAT로 Git HTTPS Bearer 요청은 종료 코드 128, Basic 요청은 성공했다. 호스트의 Git fetch는 기존 `github-token`을 읽어 `x-access-token:<PAT>`를 Base64로 인코딩하고 GitHub HTTPS 전용 Basic 헤더로 전달한다. GitHub REST API는 기존 Bearer 인증을 쓴다. 인코딩 값도 자격증명이므로 명령행, 로그, Git 디버그 출력에 남기지 않는다.

기존 계획 테스트는 `verify()`를 모의 처리했고 SQL 검사는 로컬 Git 저장소를 사용했다. 회귀 테스트는 실제 계획 검증 경로에서 Git 실행 직전의 환경과 인자를 확인하고 종료 코드 128에서 계획 생성이 중단되는지 검사한다.

`backend.env`에는 중복 없는 `KEY=값` 리터럴을 사용한다. 값에 달러 기호, 작은따옴표, 큰따옴표, 역슬래시, `#`을 넣을 수 없다. 주석은 별도 줄에 둔다. 승인형 전환 후보는 체험 로그인이 꺼져 있어야 하므로 `DEMO_LOGIN_ENABLED=false`를 사용한다. 기존 `AUTH_SIGNUP_MODE=CLOSED`도 유지한다.

PR #71 설치와 양쪽 승인 설정을 마친 A1-2에서는 아래 OPS-NEXT-03 교체 명령의 파일명 두 곳을 모두 `migration.py`로 변경해 병합된 main의 `/opt/sakezuki-release/migration.py`만 교체한다. 기존 PAT와 권한을 재사용한다. main의 검증과 발행을 확인한 뒤 기존 Jenkins Job에서 **Build Now**로 계획 생성을 다시 시도한다.

## 기존 A1-2와 Jenkins에서 OPS-NEXT-03 적용

병합 후 관리용 Git 체크아웃에서 검토한 main SHA와 그 SHA의 발행을 확인한다. GitHub Actions의 main push 실행이 통과하고 ARM64 릴리스 아티팩트가 발행되어야 한다.

```bash
git fetch origin main
merged_sha="$(git rev-parse origin/main)"
gh run list --repo ki-sd/SakeZuki --workflow verify.yml --branch main --event push --commit "$merged_sha"
```

기존 승인형 전환 설치가 완료된 A1-2에서는 아래 명령으로 운영 드라이버 모듈만 교체한다. 명령은 기존 운영 관리자 권한으로 실행한다. `approved_main`에 앞에서 확인한 SHA를 넣고, `status`에서 전환이 진행 중이면 중단해 복구 절차를 먼저 따른다.

```bash
sudo /opt/sakezuki-release/release.py status
```

```bash
set -eu
approved_main='<검토한 병합 후 main SHA>'
repo=/etc/sakezuki/migration/git
target=/opt/sakezuki-release/migration_driver.py
sudo git --git-dir="$repo" fetch --no-tags https://github.com/ki-sd/SakeZuki.git refs/heads/main
test "$(sudo git --git-dir="$repo" rev-parse FETCH_HEAD)" = "$approved_main"
stage="$(mktemp)"
trap 'rm -f -- "$stage"' EXIT
sudo git --git-dir="$repo" show "$approved_main:deploy/blue-green/migration_driver.py" > "$stage"
python3 -B -c 'import ast, pathlib, sys; ast.parse(pathlib.Path(sys.argv[1]).read_text())' "$stage"
sudo install -o root -g root -m 0644 "$stage" "$target.ops-next-03"
sudo mv -Tf "$target.ops-next-03" "$target"
sudo cmp "$stage" "$target"
printf '{}\n' | sudo /etc/sakezuki/migration/driver inspect
```

`inspect`의 UUID, TLS와 Flyway V25를 대조한다. 기존 `driver.json`, 백업 경로, DB 계정, TLS 파일, Jenkins 서명 키와 SSH 정책을 재사용한다. 이전 드라이버로 만든 계획이 있으면 새 드라이버에서 다시 만든다.

1. 승인된 운영 창에 `sudoedit /var/lib/sakezuki-release/config.json`을 실행해 `"approved_schema_cutover": true`로 설정한다.
2. 기존 Jenkins main 배포 Job에서 `SAKEZUKI_DEPLOY_ENABLED=true`, `SAKEZUKI_SCHEMA_APPROVAL_ENABLED=true`, `SAKEZUKI_SCHEMA_APPROVERS=redringo3`을 확인하고 **Build Now**를 실행한다.
3. **Approve the rehearsed schema release** 단계에서 운영자는 대상 SHA, 이미지 digest, 백업 해시, 격리 리허설 및 대사 성공을 확인한 뒤 **Approve schema cutover**를 선택한다. Jenkins가 유지보수, writer 차단, 최종 백업, DDL 적용, Flyway validate와 후보 전환을 순서대로 처리한다.
4. 성공 후 `sudo /opt/sakezuki-release/release.py status`와 `printf '{}\n' | sudo /etc/sakezuki/migration/driver inspect`로 새 활성 슬롯·릴리스 및 Flyway V29를 확인한다. 전환이 중단되면 journal과 유지보수 상태를 보존하고 아래 실패 절차를 따른다.

## 실패와 복구

| 관찰 | 운영자 확인 |
| --- | --- |
| 발행·승인·계획 검증 실패 | 새 원격 발행과 기준선을 확인하고 새 계획을 생성한다. |
| `maintenance`, `final-backup` | 쓰기 차단을 유지하고 두 슬롯·writer·백업을 확인한다. DDL 미실행을 이력과 실스키마로 확인한 뒤 별도 승인 절차로 이전 서비스를 복구한다. |
| `ddl-possibly-applied`, `staging`, `switching`, `traffic-ready` | 부분 적용 또는 적용 여부 불명으로 취급한다. 503, 접근 차단과 실제 DB 이력·객체·백업을 확인한다. 검증된 전진 복구를 우선한다. 복원은 별도 데이터 복구 승인, 독립 탈퇴/권리 중단 기록 재적용 및 재노출 검증을 거친다. |
| 프로세스 강제 종료·HTTPS 확인 실패 | `state.json`에 계획 ID·승인자·단계·최종 백업 증적이 남는다. 일반 배포·recover·rollback 모두 거부된다. 후보 슬롯 개방 이후 중단됐다면 활성 route와 스키마를 함께 확인한다. journal과 유지보수 표식은 검증 및 승인 후에만 정리한다. `traffic-ready`에는 새 기준선이 이미 저장돼 있다. 드라이버 label이 붙은 고아 컨테이너가 남으면 DB 서버에서 실행 여부를 확인하고 완료 또는 종료를 확인한 뒤 해당 컨테이너만 정리한다. |

`Flyway repair`, DB 역마이그레이션, 운영 백업 자동 덮어쓰기, 비호환 슬롯 자동 기동은 복구 절차에 포함하지 않는다. 실제 운영 데이터를 과거 백업에서 복원할 때는 서비스 전환 전에 신뢰할 수 있는 watermark를 기준으로 탈퇴·이미지 권리 중단 기록을 재적용하고 재노출 여부를 검증한다. 운영 공용 추천 캐시의 개인정보 감사도 별도 복구 승인에서 확인한다. 이 복구 정책은 일반 스키마 마이그레이션의 사전 차단 조건에서 제외한다. 동호스트 백업은 인스턴스나 스토리지 전체 유실에 대응할 수 없다. 독립 백업 저장소는 이 위험에 대비하는 선택적 개선 사항이다. [탈퇴 복구 계약](../development/AUTH-NEXT-10_WITHDRAWAL_CLEANUP.md) · [백업·복구 런북](UGC_BACKUP_RECOVERY_RUNBOOK.md)

## 격리 검증과 자원

```bash
python3 -B deploy/blue-green/test_migration.py
python3 -B deploy/blue-green/test_hybrid_release.py
python3 -B deploy/blue-green/test_release.py
python3 -B deploy/blue-green/test_nginx_slots.py
(cd backend && bash ./gradlew --no-daemon bootJar authE2eClasspath)
python3 -B deploy/blue-green/test_v18_cutover.py --v25-backup-restore
```

합성 리허설은 소스 MySQL과 빈 복원 MySQL을 별도 tmpfs에 생성한다. 각각 1 CPU와 800 MiB로 제한하고 V25 덤프의 SHA-256을 확인한다. 버전·체크섬과 회원·소셜·세션·크레딧 지급/예약·추천 스냅샷·기존 공용 캐시·카탈로그·제보·이미지 권리 연결을 대조한다. V29 런타임 부팅과 validate, CREATE TABLE 거부, 합성 부분 DDL 잔존과 실패 이력을 확인한다. 탈퇴·권리 중단 복구를 합성 데이터로 재적용한다. 운영 복원에서는 MySQL 격리 네트워크, 실제 provider 자격증명 없는 앱, 외부 통신 및 백그라운드 작업 차단, 두 DB와 덤프를 동시에 수용하는 디스크·메모리 여유를 별도로 입증한다. 전역 Docker prune은 사용하지 않는다.

운영 드라이버 통합 테스트는 외부 증적 키와 파일이 없는 설정으로 진행한다. 누락된 파일을 가리키는 기존 설정에서도 승인 결합 해시가 동일한지 검사한다.

Antigravity는 `test_migration_driver.py`와 `test_migration_driver_mysql.py`를 실행한다. 변경 HEAD와 Actions의 SHA 일치, 동일 tree 자동 경로, 위조·만료·DB 변경·재발행 승인 거부, 부분 DDL 이후 journal과 롤백 차단, Nginx 503 지속, 격리 복원 자료를 검증한다. 운영 실행기의 권한·격리·증적과 실제 Jenkins 승인 ACL은 별도 검증 항목이다. 이 항목이 충족될 때까지 운영 실행은 BLOCKED다.
