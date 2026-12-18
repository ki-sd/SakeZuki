# OPS-NEXT-05 A1-2 로그 순환과 정기 백업

운영자 보고 기준 PR #76 `c1b479f1121ed43a19ca6804c43420004d13b20c`, Blue 111·V29·MySQL 8.4.13·UP·CLOSED. 기존 json-file 무제한, Journal 194.6MB, 스키마 백업 약 26MB, 전용 정기 작업 미확인. 아래는 설치 전 절차다. 운영 접근·삭제·전환은 실행하지 않았다.

## 적용 범위와 한계

- release.py가 매번 읽는 slot.yaml의 Backend·Frontend와 기존 공유 Compose의 마지막 proxy.override.yaml에 있는 Nginx·MySQL에 json-file, max-size 10m, max-file 3 적용. 기존 컨테이너에는 재시작만으로 적용되지 않는다. 앱은 일반 전환으로 순차 교체한다. 공유 서비스는 설정이 다를 때만 계획 점검에서 한 번씩 재생성한다. Docker 전역 설정과 호스트 logrotate를 건드리지 않는다.
- nginx/policies.conf의 접근 로그는 메서드, 일부 구간을 가린 URI 경로, 상태와 시간이다. 쿼리·쿠키·IP는 이 형식에 없지만 경로에 식별자가 남을 수 있고 crit 오류는 별개다. 공식 Nginx 이미지의 stdout/stderr 링크와 실제 마운트를 확인한다. 앱은 주로 건수·분류·단계·지연을 기록한다. 라이브러리 예외, Next 오류, MySQL 오류·general/slow 로그와 별도 호스트 프록시는 실제 설정 확인이 필요하다. 요청 본문·토큰·쿠키·SQL 파라미터·OAuth query·Spring JSON·전체 inspect/config 출력을 Jenkins나 진단 기록에 남기지 않는다. 임시 DB 클라이언트는 --log-driver none으로 덤프 stdout의 Docker 로그 복제를 막는다.
- Journal 설정은 호스트 전체 영속 저널에 영향을 준다. SystemMaxUse와 MaxRetentionSec은 회전·보관 단위로 작동하며 활성 파일, 휘발성 저널과 Docker 로그의 초 단위 파기를 보증하지 않는다. **개인정보 포함 서비스 로그 최대 30일은 현재 미입증**이다. 용량 순환만으로 저유량 컨테이너의 오래된 기록을 지울 수 없다. 운영자가 원문 없이 채널·가장 오래된 시각·회전 여부를 점검한다. 우선 개인 식별 경로를 마스킹하고 디버그·일반 쿼리 기록을 배제한다. 잔존 가능 채널은 30일 이전 여유를 두고(예: 28일) 해당 컨테이너만 아래 절차로 교체하고 잔존 여부를 재확인한다. 중지 슬롯과 별도 파일도 포함한다. DB는 해당 로그가 없다면 기간만으로 반복 재시작하지 않는다. 이 운영 절차가 어렵다면 시간 기반 수집·파기를 별도 검토한다. Docker 내부 파일 직접 수정·삭제 금지.
- 매일 한국 시각 04:20 한 번. 저부하 예상 시간대로 자정 정산과 정각 작업을 피한 제안이며 실측 부하는 미확인이다. Persistent=true는 중단 중 지난 일정을 기동 시 보충한다. 동일 호스트·디스크 전체 유실은 복구할 수 없다. 외부 인프라나 추가 비용은 요구하지 않는다.
- 기존 Driver의 backup(SELECT·SHOW VIEW), inspect(용량), fence(객체 점검) 설정과 보호된 옵션 파일·CA·VERIFY_IDENTITY·DB UUID·버전·계정, 고정 MySQL 이미지 재사용. 신규 계정·권한 불필요. InnoDB만 허용하고 routine/event/trigger가 있으면 중단한다. 단일 트랜잭션·quick·skip-lock-tables로 서비스 쓰기를 유지한다. 스키마 DDL은 배포 잠금으로 배제하며 수동 병행 DDL 금지. 덤프와 메타데이터를 0700 임시 경로에서 0600으로 만들고 종료 표식·길이·SHA-256 대조 후 동일 파일시스템에서 디렉터리 이름을 원자적으로 바꾼다. .pending-와 .work- 잔재는 성공본이 아니다.
- 정기 daily-24자리hex/ 안의 같은 이름 SQL·JSON은 14일, 기존 rehearsal-/final-24자리hex SQL·JSON은 30일이다. 캡처와 관련 파일 최종 수정 중 늦은 시각부터 각 24시간 단위로 계산해 다음 성공 실행에서 파기한다. 이름·UUID·크기·해시·소유권·유형·권한·단일 링크를 확인하며 연결된 리허설 및 최종 영수증도 검증 후 함께 정리한다. writers/applied 운영 증적, 탈퇴·이미지 복구 번들, 별도 보호본 및 임의 파일은 대상이 아니다. SQL과 무관한 증적의 보존은 별도 관리한다.
- 배포 lock → driver.lock 순서로 비차단 선점한다. 미완료 전환·유지보수·유효한 승인 계획·중단된 드라이버 컨테이너·복구 보류가 있으면 중단한다. 24시간 이내 정상 정기본이 없거나 검증·생성이 실패하면 파기하지 않는다. 이 경우 및 복구 중에는 기한을 넘길 수 있다. 상태 확인 후 수동 재시도한다. dry-run은 생성·삭제 없이 검사한다(잠금 파일은 만들 수 있다).

## 1. 변경 전 확인과 설치

가입을 CLOSED로 유지한다. 일반 Job의 자동 반영 전에 필요하면 잠시 중지한다. 진행 중 Job·승인 계획·장애 복구가 없어야 한다. 기존 운영자 root Bash에서 실행한다. RELEASE_CHECKOUT은 승인한 병합 main의 깨끗한 검토본, APPROVED_MAIN은 CI 통과 SHA다. 설치 전 기존 실행기와 해당 버전의 호환성 및 파일 차이를 검토한다. 운영 비밀을 checkout에 복사하지 않는다.

```bash
set -euo pipefail
set +x
umask 077
test "$(id -u)" = 0
test "$(git -C "${RELEASE_CHECKOUT:?}" rev-parse HEAD)" = "${APPROVED_MAIN:?}"
test -z "$(git -C "$RELEASE_CHECKOUT" status --porcelain)"
src="$RELEASE_CHECKOUT/deploy/blue-green"
app=/opt/sakezuki-release
root=/var/lib/sakezuki-release
store=/var/lib/sakezuki-schema-backup
"$app/release.py" status
df -h "$store"
df -i "$store"
stat -c '%U %G %a %n' "$store" /etc/sakezuki/migration/driver.json
journalctl --disk-usage
systemctl list-timers --all | grep -E 'sakezuki|backup' || true
docker exec sakezuki-nginx ls -l /var/log/nginx/access.log /var/log/nginx/error.log
docker inspect -f '{{range .Mounts}}{{.Name}} {{.Destination}}{{println}}{{end}}' sakezuki-mysql
docker volume inspect sakezuki_sakezuki-mysql-data -f '{{.Name}}'
saved=$(mktemp -d "$root/ops05.XXXXXXXX")
echo "$saved"
journal=/etc/systemd/journald.conf.d/60-sakezuki.conf
units=/etc/systemd/system
exec 9>>"$root/lock"
flock -n 9
for file in "$app"/{migration_driver.py,retention.py,slot.yaml,proxy.override.yaml} "$journal" "$units"/sakezuki-backup.{service,timer}; do
  if test -e "$file"; then cp -a --parents "$file" "$saved"; fi
done
install -m 0644 "$src"/{migration_driver.py,retention.py,slot.yaml,proxy.override.yaml} "$app/"
install -D -m 0644 "$src/60-sakezuki.conf" "$journal"
install -m 0644 "$src"/sakezuki-backup.{service,timer} "$units/"
flock -u 9
exec 9>&-
systemd-analyze verify "$units"/sakezuki-backup.{service,timer}
systemd-analyze calendar '*-*-* 04:20:00 Asia/Seoul'
systemctl daemon-reload
```

기존 timer가 있다면 중복 설치하지 말고 먼저 범위를 대조한다. 기존 공유 Compose 입력의 경로와 보호본을 보관한다. 이미 설치한 변경되지 않은 release.py·slot-tls.yaml·인증 설정은 유지한다. Journal 재기동 및 로그 순환 적용 시 기존 로그가 만료될 수 있어 필요한 장애 증적의 보존 여부를 먼저 확인한다.

## 2. 최초 백업과 파기 검토

```bash
backup=(/usr/bin/python3 -B -E -s "$app/retention.py")
"${backup[@]}" backup
"${backup[@]}" dry-run
stat -c '%U %a %s %n' "$store"/daily-*/{*.json,*.sql}
```

backup은 파기 없이 한 벌을 생성한다. dry-run의 Would expire 목록과 기존 복구 필요성을 검토한다. 설치·최초 검증 단계에서 run이나 service 시작 금지. 해시 검증은 손상 탐지용이다. 실제 복원 증거는 별도 격리 MySQL에서 확보한다.

## 3. 로그 설정과 공유 컨테이너

```bash
systemctl restart systemd-journald
systemctl is-active systemd-journald
systemd-analyze cat-config systemd/journald.conf | grep -E '^(SystemMaxUse|MaxRetentionSec)='
journalctl --disk-usage
check_logs() {
  docker ps -aq --filter name=sakezuki | xargs -r docker inspect -f '{{.Name}} {{.Created}} {{json .HostConfig.LogConfig}}'
}
check_logs
```

기존 [최초 전환](OCI_FIRST_CUTOVER.md)의 실제 절대 경로와 동일한 LEGACY_CHECKOUT, LEGACY_ENV_FILE, LOCAL_COMPOSE_OVERRIDE, SAKEZUKI_PROXY_DIR, SAKEZUKI_PROXY_TEMPLATE를 사용한다. 기존 보호된 환경설정과 TLS, 프록시 템플릿은 변경하지 않는다. 아래 마지막 override를 향후에도 유지한다. 실행 전 이미지 ID·기존 네트워크·TLS 마운트·DB 볼륨 일치를 확인한다. 로컬 태그가 다른 이미지를 가리키면 중단한다. 기존 사용자 override를 포함한 Compose 검토에서 예상 외 변경이 있으면 실행하지 않는다.

```bash
cd "${LEGACY_CHECKOUT:?}"
export SAKEZUKI_PROXY_DIR SAKEZUKI_PROXY_TEMPLATE
shared=(docker compose --env-file "${LEGACY_ENV_FILE:?}" -p sakezuki
  -f docker-compose.yaml -f "${LOCAL_COMPOSE_OVERRIDE:?}" -f compose.https.yaml -f "$app/proxy.override.yaml")
"${shared[@]}" config --quiet
for service in mysql nginx; do
  image=$("${shared[@]}" config --no-env-resolution --format json | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["services"][sys.argv[1]]["image"])' "$service")
  test "$(docker image inspect "$image" -f '{{.Id}}')" = "$(docker inspect "sakezuki-$service" -f '{{.Image}}')"
done
```

공유 서비스 재생성은 최초 백업 검증 후 승인된 점검 시간대에 실행한다. Jenkins가 멈췄고 다른 쓰기 작업이 없으며 현재 앱이 정상임을 확인한다. 아래는 두 서비스 모두 설정이 다른 최초 적용 예다. 이미 적용한 서비스는 생략하고 MySQL이 같으면 Backend 중지와 DB 재생성을 건너뛴다. 볼륨 삭제·down -v·전체 프로젝트 up 금지.

```bash
exec 9>>"$root/lock"
flock -n 9
slot_op() {
  /usr/bin/python3 -I -B - "$1" <<'PY'
from pathlib import Path
import sys
sys.path.insert(0, "/opt/sakezuki-release")
from release import Deployment, require
d = Deployment(Path("/var/lib/sakezuki-release"))
active = d.state["active"]
require(not any(d.state.get(k) for k in ("pending", "retiring", "schema_change")), "Unfinished release")
if sys.argv[1] == "enter":
    require(not (d.proxy / "maintenance.flag").exists(), "Existing maintenance")
    d.active_matches(active)
    workers = d.workers()
    require(workers, "No proxy workers")
    d.maintenance(True)
    d.reload()
    d.drain(workers)
elif sys.argv[1] == "stop":
    d.compose(active, "stop", "-t", "60", "slot-backend")
elif sys.argv[1] == "resume":
    d.stage(active, pull=False)
    workers = d.workers()
    d.reload()
    d.drain(workers)
    try:
        d.maintenance(False)
        d.run("status")
    except BaseException:
        d.maintenance(True)
        raise
PY
}
slot_op enter
"${shared[@]}" up -d --no-build --pull never --no-deps nginx
docker exec sakezuki-nginx nginx -t
test "$(curl -sS -o /dev/null -w '%{http_code}' https://sakezuki.duckdns.org/api/health/ready)" = 503
slot_op stop
"${shared[@]}" up -d --no-build --pull never --no-deps --wait --wait-timeout 150 mysql
test "$(docker inspect sakezuki-mysql -f '{{range .Mounts}}{{if eq .Destination "/var/lib/mysql"}}{{.Name}}{{end}}{{end}}')" = sakezuki_sakezuki-mysql-data
slot_op resume
flock -u 9
exec 9>&-
check_logs
```

## 4. 활성화와 사후 확인

파기 대상 승인 후에만 timer를 활성화한다. Persistent로 즉시 기동할 수도 있다. 일반 Job을 재개하고 새 main 발행·배포 후 앱과 공유 컨테이너에 json-file·10m·3이 유지되는지 확인한다. 이전 중지 슬롯은 다음 생성 때 반영된다. 날짜가 바뀌면 개시 전에 두 정책 페이지와 auth.spec.ts의 시행일을 함께 조정한다.

```bash
systemctl enable --now sakezuki-backup.timer
systemctl list-timers --all sakezuki-backup.timer
systemctl show sakezuki-backup.service -p Result -p ExecMainStatus -p ExecMainStartTimestamp
journalctl -u sakezuki-backup.service -n 15 --no-pager
"$app/release.py" status
curl -fsS https://sakezuki.duckdns.org/api/health/ready
check_logs
```

기존 docker-compose.yaml의 MySQL healthcheck는 root 비밀번호를 mysqladmin 인자에 확장한다. 백업 경로에서는 사용하지 않는다. 전체 프로세스 인자·healthcheck 결과의 공개를 피하고 별도 점검에서 비밀번호가 노출되지 않는 검사로 변경을 검토한다.

실제 첫 예약 시각 뒤 성공 기록과 새 daily 묶음·dry-run, 양 슬롯 계약, CLOSED, HMAC 버전과 HTTPS를 확인한다. 개인정보처리방침은 운영 적용·검증 후 시행한다. 운영자 확인 유료 Gemini의 개선 목적 미사용과 악용 방지 55일은 [16의 공급자 근거](../development/AUTH-NEXT-16_BETA_RELEASE_FINALIZATION.md)를 따른다. 별도 공유 설정·처리국·국외 이전은 미확인이다.

## 장애와 복구

- 실패 시 서비스 종료 코드 1과 예외 종류를 확인한다. systemctl disable --now sakezuki-backup.timer 후 실행 중 service 종료 여부를 확인한다. 용량·시간·락·보호 경로·TLS·이전 중단 컨테이너와 남은 파일을 조사한다. 중간 실패로 남은 불완전한 묶음은 보호본과 대조하고 개별 복구한다. 임의 삭제나 일괄 정리 금지. 정상화 후 backup과 dry-run부터 재개한다.
- 수동 복원 전 timer를 멈추고 배포 lock을 잡아 `touch "$store/recovery.hold"`를 실행한다. 복구 동안 lock과 표식을 유지한다. 기존 잠금 내에서 다른 잠금 명령을 중첩하지 않는다. 복원본은 네트워크와 쓰기 계정을 분리한 MySQL에서 해시·UUID 분리·Flyway·원장·회원 대사와 [탈퇴·혜택·이미지 공개 중단 재적용](../development/AUTH-NEXT-15_BETA_FINAL_READINESS.md)을 확인한다. 복구 완료 승인 후에만 `unlink "$store/recovery.hold"`하고 잠금을 해제한다.
- 공유 재생성 중 장애는 maintenance를 유지한다. Jenkins·timer를 중지하고 잠금 확보 후 저장해 둔 경로와 이전 이미지·볼륨·TLS·설정을 대조한다. 이전 파일은 `cp -a "$saved$app/slot.yaml" "$app/slot.yaml"`과 같은 방식으로 기존 경로에 복원한다. 신규 파일은 이전 파일과 구분해 비활성화하고 daemon-reload를 수행한다. 이전 공유 override를 사용해 대상만 재생성한 뒤 nginx -t·DB health·slot_op resume을 확인한다. 설정 롤백은 이미 만료된 로그나 백업을 되살리지 못한다.
