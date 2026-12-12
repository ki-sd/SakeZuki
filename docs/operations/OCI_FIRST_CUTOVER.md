# OCI 최초 Blue/Green 전환

운영자가 승인된 점검 시간대에 실행한다. 출발점은 레거시 Compose의 MySQL 8.4.13과 Flyway V18이다. Jenkins Controller·전용 Agent 연결과 GitHub 읽기 API는 운영자 검증을 마쳤다. 이 문서는 최초 전환 절차를 보존한다. 2026-12-12 실제 전환과 자동 배포의 최초 중복 배포 방지 확인 결과는 [OPS-03 운영 기록](OCI_CICD_RUNTIME.md#ops-03-최초-운영-전환-결과-2026-12-12-kst)에 별도로 기록했다. 호환 슬롯 간 자동 전환과 롤백은 후속 릴리스에서 확인한다. [운영 현황](OCI_CICD_RUNTIME.md)

## 1. 대상과 복구 계획 확인

- 운영 checkout SHA와 이미지의 revision은 따로 기록한다. 기존 Backend·Frontend에 revision label이 없으므로 checkout을 실행 이미지의 근거로 쓰지 않는다. 이미지 ID·digest, 현재 TLS·MySQL 연결 설정, Compose 입력과 Nginx 원본, 데이터 볼륨, 백업 및 복원 담당자를 기록한다. 공개 문서에는 집계 경향만 남긴다.
- 아래 Compose 배열을 운영자 셸에 준비한다. 현재와 같은 `--env-file`을 쓰고 원본 override를 보관한다. 작업 경로와 환경 파일은 운영자가 실제 설정에 맞춰 지정한다.

```bash
cd "$LEGACY_CHECKOUT"
legacy=(docker compose --env-file "$LEGACY_ENV_FILE" -p sakezuki
  -f docker-compose.yaml -f "$LOCAL_COMPOSE_OVERRIDE" -f compose.https.yaml)
"${legacy[@]}" config --quiet
"${legacy[@]}" ps
docker network inspect sakezuki_default --format '{{.Name}}'
docker volume inspect sakezuki_sakezuki-mysql-data --format '{{.Name}}'
docker exec sakezuki-nginx nginx -t
```

- 실제 Flyway V18, 실패 이력 없음, 예약과 원장 정합성, 기존 HTTPS·readiness·목록 응답을 확인한다. 불일치, 미복구 백업, 운영 쓰기 주체 미식별이면 중단한다. MySQL 네트워크 별칭 `mysql`, 기존 볼륨과 TLS bind mount를 보존한다. IMG-03C 파일럿 컨테이너와 별도 DB 볼륨은 작업 대상에서 제외한다.

## 2. 배포 엔진과 승인된 릴리스 준비

1. 정확한 목표 SHA의 `$RELEASE_CHECKOUT`에서 배포 엔진을 설치한다.

   ```bash
   sudo install -d -o root -g root -m 0755 /opt/sakezuki-release /var/lib/sakezuki-release/proxy
   sudo install -o root -g root -m 0755 "$RELEASE_CHECKOUT/deploy/blue-green/release.py" \
     "$RELEASE_CHECKOUT/deploy/blue-green/receive.sh" /opt/sakezuki-release/
   sudo install -o root -g root -m 0644 "$RELEASE_CHECKOUT/deploy/blue-green/slot.yaml" /opt/sakezuki-release/
   ```

   `config.example.json`을 토대로 `/var/lib/sakezuki-release/config.json`을 준비하고 실제 호스트, 기존 공용 네트워크, `sakezuki-nginx`, 보호된 Backend 환경 파일, `arm64`를 확인한다. 제한 SSH 계정과 sudo 범위는 [기존 런북](JENKINS_BLUE_GREEN.md#oci-사전점검-및-레거시에서-첫-전환)을 따른다. 아직 Jenkins 배포를 켜지 않는다.
2. 승인 후 보호된 GitHub 발행 환경에서 정확한 `main` push SHA의 발행 Job을 완료한다. 승인된 Agent에서 전체 checkout, 읽기 전용 Credential과 아래 명령으로 Artifact를 확인한다. 검증 뒤에만 출력 파일을 운영자에게 전달한다. 실제 GHCR 읽기 권한과 두 digest의 Pull도 확인한다.

   ```bash
   umask 077
   python3 deploy/blue-green/github_gate.py "$(git rev-parse HEAD)" > sakezuki-release.json
   ```

3. V25 런타임 계정과 마이그레이션 계정을 분리한다. JDBC URL과 TLS의 현재 검증 수준, CA 또는 truststore를 유지한다. 별도 컨테이너 mount가 필요한 경우 설치된 root 소유 `slot.yaml`에 승인된 읽기 전용 mount를 반영하고 두 슬롯을 같은 설정으로 검증한다. 두 슬롯의 `JWT_SECRET`, 쿠키·OAuth 주소와 DB 설정을 일치시킨다. 신규 가입은 `AUTH_SIGNUP_MODE=CLOSED`로 두고 지급·Turnstile·계정 연결·해제 및 개인화 기능 플래그와 이미지 Worker를 승인된 비활성 상태로 둔다. 기존 로그인 및 권한은 유지한다. 설정 이름과 기본값은 [Backend 설정](../../backend/src/main/resources/application.yaml)을 확인한다.

## 3. 백업, 쓰기 차단, V18 → V25

1. 전환 전에 [백업·복구 런북](UGC_BACKUP_RECOVERY_RUNBOOK.md)에 따라 백업을 별도 빈 MySQL에 복원해 기동과 데이터 대사를 확인한다. 마이그레이션 계정·런타임 계정·TLS 구성과 예상 시간을 그 환경에서 검증한다.
2. 점검 시간대를 시작하고 모든 앱 쓰기·예약·Worker와 별도 배치/수집기를 정지하거나 배수한다. 남은 활성 쓰기·처리 중 승인 작업·예약과 원장 불일치가 있으면 진행하지 않는다. 레거시 앱을 중지해 V18 프로세스가 V25 DB에 연결하지 못하게 한다. MySQL과 Nginx는 유지한다. 외부에는 점검 상태를 안내하며 쓰기 트래픽은 열지 않는다.

   ```bash
   "${legacy[@]}" stop backend frontend
   ```

3. 전환 직전 V18 최종 백업을 생성하고 무결성과 복구 위치를 확인한다. Flyway 12.4.0의 MySQL 지원이 포함된 배포본을 사용하고 보호된 설정 파일에 대상 DB·TLS·계정 정보를 넣는다. `$V18_MIGRATIONS`는 운영 체크아웃으로 보고된 커밋에서 추출한 V1–V18 디렉터리다. `$V25_MIGRATIONS`는 발행 SHA의 전체 디렉터리다. Git tree와 Artifact의 `migration` 값이 일치해야 한다. 같은 V18 파일로 이력 체크섬을 먼저 검증하고, 정확한 대상에서만 적용한다.

   ```bash
   flyway -configFiles="$MIGRATOR_CONF" -locations="filesystem:$V18_MIGRATIONS" -cleanDisabled=true validate
   flyway -configFiles="$MIGRATOR_CONF" -locations="filesystem:$V25_MIGRATIONS" -cleanDisabled=true -validateOnMigrate=true migrate
   flyway -configFiles="$MIGRATOR_CONF" -locations="filesystem:$V25_MIGRATIONS" -cleanDisabled=true validate
   python3 "$RELEASE_CHECKOUT/deploy/blue-green/apply_shared_schema.py" --login-path "$SCHEMA_ADMIN_LOGIN" --database "$SAKEZUKI_DATABASE"
   python3 "$RELEASE_CHECKOUT/deploy/blue-green/apply_shared_schema.py" --verify-only --login-path "$RUNTIME_LOGIN" --database "$SAKEZUKI_DATABASE"
   ```

4. V25까지 모두 성공, 실패·미적용 이력 없음, 회원·기존 세션 family 및 Refresh 해시·추천 스냅샷·크레딧 계정과 원장 보존을 전환 직전 집계와 대조한다. 기존 예약이 있는 검증 환경에서는 귀속된 LEGACY 지급분도 확인한다. 하나라도 불일치하면 Nginx를 전환하지 않는다.

## 4. Blue 시드, Nginx 전환, 자동 배포

1. 기존 Nginx가 공용 네트워크에서 실행 중인 상태로 Blue를 시드한다. 엔진이 두 이미지의 플랫폼, revision, readiness 및 정적 자산을 확인한다. 후보가 실패하면 외부 트래픽을 열지 않는다.

   ```bash
   sudo /opt/sakezuki-release/release.py seed < "$VERIFIED_RELEASE_JSON"
   python3 "$RELEASE_CHECKOUT/deploy/blue-green/prepare_proxy.py" "$RELEASE_CHECKOUT" "$NEW_PROXY_TEMPLATE"
   ```

2. 생성한 템플릿에 기존 커스텀 Nginx 정책과 TLS 경로가 유지되는지 검토하고 보호된 경로에 설치한다. `$SAKEZUKI_PROXY_DIR`은 엔진의 기존 상태 경로 아래 `proxy/`를 가리킨다. 두 경로를 Compose에 전달해 원래 Compose 입력 뒤에 proxy override를 추가한다. 설정 검사 후 Nginx만 재생성한다.

   ```bash
   export SAKEZUKI_PROXY_DIR SAKEZUKI_PROXY_TEMPLATE
   blue_proxy=("${legacy[@]}" -f "$RELEASE_CHECKOUT/deploy/blue-green/proxy.override.yaml")
   "${blue_proxy[@]}" config --quiet
   "${blue_proxy[@]}" up -d --no-deps nginx
   docker exec sakezuki-nginx nginx -t
   sudo /opt/sakezuki-release/release.py status
   curl --fail --silent --show-error "https://$PUBLIC_HOST/api/health/ready"
   curl --fail --silent --show-error "https://$PUBLIC_HOST/__sakezuki_release"
   curl --fail --silent --show-error --output /dev/null "https://$PUBLIC_HOST/api/sake/list"
   ```

3. 외부 HTTPS에서 메인·readiness·목록·릴리스 표식을 확인하고 루프백과 같은 릴리스인지 대조한다. 기존 로그인과 추천 기록 열람을 승인된 방식으로 확인하고 트래픽을 재개한다. 레거시 앱은 정지 상태로 두고 이미지·설정·볼륨을 보존한다. V25 Flyway tree, 두 digest, Blue 슬롯, 호환 설정과 검증 결과를 운영 기준선으로 기록한다.
4. 별도 승인 후 Jenkins CD를 활성화한다. 먼저 이미 활성인 SHA를 재배포하지 않는지 확인한다. 다음 V25 호환 릴리스가 정상 전환돼 호환 이전 슬롯이 생긴 후에만 상태와 DB 변경을 검토하고 롤백을 확인한다. 시드 직후에는 이전 V25 슬롯이 없다.

## 중단과 복구

| 경계 | 대응 |
| --- | --- |
| V19–V25 적용 전 | 이력과 쓰기 차단 상태를 확인한 뒤 승인된 절차로 기존 V18 앱을 복구할 수 있다. |
| DDL 일부 적용 또는 Blue 실패 | 쓰기를 계속 막고 Flyway 이력과 실제 스키마를 대조한다. 검토된 전진 복구 또는 전환 직전 백업을 별도 검증 후 복원한다. Flyway repair와 V18 컨테이너 재기동만으로 복구하지 않는다. |
| V25 운영 쓰기 이후 | 변경 데이터를 대사하고 전진 복구를 우선한다. 이전 V18 백업 복원에는 별도의 데이터 복구·손실 승인과 정합성 검증이 필요하다. |
| 후속 V25 Blue/Green 배포 | 호환 이전 슬롯으로 [기존 롤백 절차](JENKINS_BLUE_GREEN.md#정상-배포-복구-정리)를 따른다. DB는 역마이그레이션하지 않는다. |

MySQL·파일럿 볼륨, 네트워크와 TLS 마운트를 보존한다. 전역 prune, 볼륨 삭제 및 자동 환경 정리는 전환 절차에 포함하지 않는다.

## 격리 리허설

운영 checkout으로 보고된 V1–V18 SQL에서 MySQL 8.4.13 격리 DB를 만들고 합성 회원·세션·추천·잔액·예약을 넣었다. V19–V25 7개를 적용한 뒤 기존 체크섬과 데이터를 대조했다. V22 LEGACY 지급분과 예약 연결, V25 기존 family·Refresh 해시, 공유 JDBC 스키마, Flyway validate와 DDL 권한 없는 런타임의 V25 readiness를 확인했다. 운영 백업 복원과 실제 운영 이력 검증은 전환 단계에서 수행한다.

```bash
(cd backend && bash ./gradlew --no-daemon bootJar authE2eClasspath)
python3 -B deploy/blue-green/test_v18_cutover.py --legacy-ref "$LEGACY_V18_SHA"
```
