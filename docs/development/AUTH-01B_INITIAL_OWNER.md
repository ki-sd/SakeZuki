# AUTH-01B 초기 운영 소유자와 IMG-03D 실행

기준은 PR #34가 병합된 main `9732f6a10dd3ce7421babd09446d5871233091c1`이다. 사용자 제공 운영 기록은 PR #33 배포, MySQL 8.4.13, Flyway V16, 사케 10,337건, 회원 0명, SHA-256 확인을 마친 V5 백업과 새 TLS 인증서 준비다. V17 적용, TLS 인증서 설치, 초기 계정 생성 및 실제 이관은 이 작업에서 수행하지 않았다. 정식 약관, 일반 이메일 가입, PASS 및 SMS는 보류한다.

## 1. 승인된 배포에서 V17 적용

기존 운영 checkout과 기존 Compose 설정을 사용한다. 이미 검증한 백업이 현재 V16 스키마·데이터의 복구 근거인지 확인한다. V5 시점 자료만 있다면 V17 적용 전 현재 상태의 일관성 백업과 복구 검증이 필요하다. 이미 끝낸 동일 조건의 검증은 재수행하지 않는다. 운영 `.env`의 가입 약관 설정은 비어 있는 상태를 유지한다. 아래는 PR 병합과 운영 변경 승인을 각각 받은 뒤 실행한다.

```bash
cd /home/ubuntu/SakeZuki
git status --short
git switch main
git pull --ff-only origin main
dc() { sudo -n docker compose -p sakezuki -f docker-compose.yaml -f /home/ubuntu/sakezuki-local.yaml "$@"; }
dc config --quiet
dc build backend frontend
dc up -d --no-deps --no-build --pull never backend frontend
dc exec -T nginx nginx -t
dc exec -T nginx nginx -s reload
SAKEZUKI_URL='https://실제-운영-도메인'
curl -fsS "$SAKEZUKI_URL/api/health/ready"
curl -fsS "$SAKEZUKI_URL/api/auth/signup-policy"
```

readiness `UP`, 가입 `enabled: false`를 확인한다. Backend Flyway가 V17을 적용한다. 배포에 별도 Flyway 실행 계정을 사용하는 환경에서는 기존 승인된 마이그레이션 절차로 V17을 먼저 적용한다.

## 2. 초기 소유자 생성 및 로그인

운영자 본인이 실제 운영 스키마를 지정하고 Docker 라벨을 대조한 뒤 실행한다. `create`는 담긴 역할 및 등급만 기록하며, 이용약관 동의·본인확인·성인확인·크레딧·이메일 검증·Google 연결을 만들지 않는다. 비밀번호는 브라우저의 정상 로그인에 직접 사용한다.

```bash
OPERATING_SCHEMA='확인한_운영_스키마'
sudo -n docker inspect --format '{{index .Config.Labels "com.docker.compose.project"}}/{{index .Config.Labels "com.docker.compose.service"}}' sakezuki-backend
# 출력이 sakezuki/backend일 때만 실행
dc exec backend java -Xmx128m \
  -Dloader.main=com.sakezuki.backend.member.bootstrap.InitialOwnerBootstrap \
  -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher \
  --production "$OPERATING_SCHEMA"
```

터미널에 `CREATE-INITIAL-OWNER <운영 스키마>`를 입력하고 실제 이메일, 이름, 비밀번호와 확인을 입력한다. 비밀번호는 16–72 UTF-8 바이트이며 두 입력 모두 화면에 표시되지 않는다. 커밋 후 출력된 `VERIFIED_OWNER_NO`를 기록한다. Compose의 사설 `mysql:3306`에서 암호화된 MySQL 연결이 필요하다. 이 초기 명령은 현재 Backend의 DB 설정을 사용한다. IMG-03D의 외부 루프백 JDBC 검증에는 이후 단계의 `VERIFY_IDENTITY`가 별도로 필요하다.

초기 명령은 스키마의 V17 성공 이력과 Flyway 실패 여부, 공개 가입 설정, 회원 0명을 확인한다. 같은 스키마의 MySQL advisory lock으로 두 Bootstrap을 직렬화하고, InnoDB의 잠금 읽기로 빈 회원 범위를 보호한다. 회원·`ROLE_USER`·일반회원 등급을 같은 트랜잭션으로 생성한다. 기록이 하나라도 있으면 거부하며 계정이나 권한을 변경하지 않는다. 성공 뒤에 다시 실행할 필요가 없다. 연결이 끊긴 경우 재실행 전에 결과를 조회한다.

브라우저 `/login`의 **이메일로 로그인**에서 같은 계정으로 로그인한다. `/account`에서 일반 회원·크레딧 0을 확인한다. 다음 조회에 출력된 번호가 CLI 출력과 일치해야 한다. SQL의 이메일에는 본인이 입력한 이메일을 사용한다.

```bash
dc exec mysql sh -ec 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --database="$MYSQL_DATABASE"'
```

```sql
START TRANSACTION READ ONLY;
SELECT DATABASE();
SELECT version, success FROM flyway_schema_history WHERE version='17';
SELECT m.no, m.status, a.authority
FROM MEMBER m JOIN MEMBER_AUTHORITY a ON a.member_no=m.no
WHERE m.email='실제_가입_이메일';
COMMIT;
```

## 3. MySQL TLS와 세 역할

이미 생성한 운영 CA·서버 인증서·키를 사용한다. 아래의 인증서 확인에서 SAN에 `IP Address:127.0.0.1`을 확인하고, Compose 서비스 호스트 `mysql`에서 별도로 서버 이름을 검증하는 기존 클라이언트가 있다면 `DNS:mysql`도 확인한다. 키는 MySQL 실행 UID가 읽을 수 있는 권한으로 제한한다.

```bash
export MYSQL_TLS_DIR='/확인한/운영/mysql-tls'
export MYSQL_CA_PATH="$MYSQL_TLS_DIR/ca.pem"
openssl verify -CAfile "$MYSQL_CA_PATH" "$MYSQL_TLS_DIR/server-cert.pem"
openssl x509 -in "$MYSQL_TLS_DIR/server-cert.pem" -noout -checkend 86400 -ext subjectAltName
```

기존 `/home/ubuntu/sakezuki-local.yaml`의 `services.mysql`에 다음 옵션과 mount를 **병합**한다. 기존 command·mount·loopback 포트·영속 데이터를 유지한다. 실제 파일명이 다르면 세 경로를 대조한다.

```yaml
services:
  mysql:
    volumes:
      - "${MYSQL_TLS_DIR:?}:/etc/mysql/sakezuki-tls:ro"
    command:
      - --ssl-ca=/etc/mysql/sakezuki-tls/ca.pem
      - --ssl-cert=/etc/mysql/sakezuki-tls/server-cert.pem
      - --ssl-key=/etc/mysql/sakezuki-tls/server-key.pem
```

`MYSQL_TLS_DIR`은 이후 운영 Compose 실행에서도 계속 사용할 운영 설정에 기록한다. 승인된 MySQL 재기동 시간에 적용한다. 이미 적용된 경우 기동 명령 대신 검증만 실행한다.

```bash
dc config --quiet
dc up -d --no-deps --no-build --pull never --wait mysql
dc exec -T mysql sh -ec 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot   --protocol=TCP -h127.0.0.1 --ssl-mode=VERIFY_IDENTITY --ssl-ca=/etc/mysql/sakezuki-tls/ca.pem   --database="$MYSQL_DATABASE" -e "SELECT DATABASE(); SHOW SESSION STATUS LIKE '\''Ssl_cipher'\'';"'
curl -fsS "$SAKEZUKI_URL/api/health/ready"
```

세 역할·계정이 이미 설정돼 있다면 아래 DDL을 재실행하지 말고 `oper preflight`와 각 역할의 실제 연결을 확인한다. 최초 설정에서는 아래를 운영 스키마에 적용한다. 스키마 이름이 명령에 들어가기 전에 허용 문자와 MySQL 컨테이너의 실제 DB 이름을 확인한다.

```bash
case "$OPERATING_SCHEMA" in (''|*[!a-zA-Z0-9_]*) exit 1;; esac
test "$(dc exec -T mysql sh -ec 'printf %s "$MYSQL_DATABASE"')" = "$OPERATING_SCHEMA" || exit 1
{
  printf "CREATE ROLE IF NOT EXISTS 'catalog_reader';\n"
  grep -E "^GRANT SELECT ON .+ TO 'catalog_reader';$" scripts/catalog-db-roles.sql
  cat scripts/catalog-image-db-roles.sql scripts/catalog-image-operating-planner.sql
} | sed "s/__CATALOG_SCHEMA__/$OPERATING_SCHEMA/g" |
  dc exec -T mysql sh -ec 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot'
```

계정은 승인된 DBA 콘솔에서 생성한다. 아래 `WORKER_SOURCE_HOST`는 MySQL이 OCI 호스트 네트워크의 Worker 연결에서 실제로 관측한 출발지로 치환한다. Docker 브리지/NAT에 따라 달라지므로 `127.0.0.1`로 추정하거나 `%`로 풀지 않는다. 생성 비밀번호는 승인된 비밀 관리 경로로 옮기고 콘솔 캡처·로그·Git에 남기지 않는다. 이미 존재하는 계정은 이 명령으로 재설정하지 않는다.

```sql
CREATE USER 'img03d_plan'@'WORKER_SOURCE_HOST' IDENTIFIED BY RANDOM PASSWORD REQUIRE SSL;
CREATE USER 'img03d_approve'@'WORKER_SOURCE_HOST' IDENTIFIED BY RANDOM PASSWORD REQUIRE SSL;
CREATE USER 'img03d_worker'@'WORKER_SOURCE_HOST' IDENTIFIED BY RANDOM PASSWORD REQUIRE SSL;
GRANT 'catalog_image_planner' TO 'img03d_plan'@'WORKER_SOURCE_HOST';
GRANT 'catalog_image_approver' TO 'img03d_approve'@'WORKER_SOURCE_HOST';
GRANT 'catalog_image_migrator' TO 'img03d_worker'@'WORKER_SOURCE_HOST';
SET DEFAULT ROLE 'catalog_image_planner' TO 'img03d_plan'@'WORKER_SOURCE_HOST';
SET DEFAULT ROLE 'catalog_image_approver' TO 'img03d_approve'@'WORKER_SOURCE_HOST';
SET DEFAULT ROLE 'catalog_image_migrator' TO 'img03d_worker'@'WORKER_SOURCE_HOST';
```

## 4. 단일 Run 승인과 2스레드 실행

기존 운영과 파일럿 checkout/상태를 그대로 둔다. 전용 이관 checkout이 이미 있으면 활성 Run이 없고 작업 트리가 깨끗한지 확인한 뒤, `git -C /home/ubuntu/SakeZuki-img03d fetch origin main`과 `git -C /home/ubuntu/SakeZuki-img03d switch --detach origin/main`으로 갱신한다. 진행 중인 Run과 연결된 checkout은 해당 Run의 기존 승인·클래스패스 계약을 유지한다. 없다면 처음 한 번 다음과 같이 준비한다.

```bash
cd /home/ubuntu/SakeZuki
git worktree add --detach /home/ubuntu/SakeZuki-img03d main
tmux new -s img03d
```

tmux 안에서 확인한 값을 설정한다. 상태 디렉터리를 이전에 구성했다면 `configure`를 건너뛰고 기존 증거와 범위를 확인한다.

```bash
cd /home/ubuntu/SakeZuki-img03d
OPERATING_SCHEMA='확인한_운영_스키마'
VERIFIED_OWNER_NO='확인한_회원_번호'
MYSQL_CA_PATH='/확인한/운영/mysql-tls/ca.pem'
oper() { python3 scripts/manage_catalog_image_operating.py --sudo "$1" "$HOME/img03d-operating-state" "${@:2}"; }
oper configure --database "$OPERATING_SCHEMA" --owner "$VERIFIED_OWNER_NO" --ca "$MYSQL_CA_PATH"
oper preflight
oper backup
oper plan
```

`plan-review.json`의 실제 수와 제외 사유 및 `scope.json`의 해시를 확인한다. 백업의 SHA·복구 증거를 대조하고 전체 Run을 별도 승인한다. 이전 운영 덤프는 신규 회원 및 V17을 포함한 현재 이관 전 백업을 대체하지 않는다. `run`은 STAGING 및 PRIVATE_DELIVERY 전용 키를 비에코로 요청한다.

```bash
REVIEWED_SCOPE_SHA='검토하고_승인한_scope_sha'
oper register --approve-scope "$REVIEWED_SCOPE_SHA"
oper run --threads 2
```

분리는 `Ctrl-b` 후 `d`다. `tmux attach -t img03d`로 복귀하거나 같은 `oper` 함수로 `oper status`, `oper report`를 실행한다. 기존 Run을 안전하게 중단하고 재개하려면 `oper stop`, 점검 후 `oper resume --threads 2`를 사용한다. 원본 요청 1,500ms 제한, 소유권 및 R2 권한은 기존 [IMG-03D 런북](IMG-03D_OPERATING_IMAGE_MIGRATION.md)을 따른다.

운영 미확인 항목은 실제 Flyway V17/계정 생성, 새 인증서 SAN·소유권과 MySQL 재기동, MySQL에서 관측한 Worker 접속 출발지, 역할별 TLS·권한, 운영 범위와 백업 복구 승인이다. 개인 이미지 제공에 필요한 기존 PRIVATE_DELIVERY 읽기 전용 설정도 별도 승인 후 확인한다.
