# IMG-03C-IT OCI 사전점검과 격리 구조

2026-12-01 KST. 사용자가 Cloud 전용 네트워크 호환 기능 개발을 종료하고 기존 OCI를 실제 파일럿 후보로 검토하기로 결정했다. 제품의 DNS rebinding·SSRF·TLS 방어와 `production-private` 계약을 유지한다. [기존 Cloud 검증과 20건 범위](IMG-03C_IT_REAL_CATALOG_PILOT.md)

과거 운영 기록에는 A1 ARM64, Ubuntu 24.04, 1 OCPU, RAM 6GB, swap 2GB, Docker Compose, MySQL·Backend·Frontend·Nginx 기동이 있다. 현재 OCI 실측은 아래의 사용자 제공 기록으로 갱신한다. [운영 상태](PROJECT_STATE.md#사용자-제공-운영-기록) · [OCI 배포 문서](../oci-public-deployment.md)

## 운영자 읽기 전용 점검

Windows PowerShell에서 기존 SSH 프로필로 로그인한다. 프로필을 쓰지 않는 경우 평소 검증된 접속 명령을 그대로 쓴다. 최초 접속이라면 기존 신뢰 경로를 통해 호스트 키를 비교한다. PC에는 Docker나 MySQL이 필요하지 않다.

```powershell
ssh -o StrictHostKeyChecking=yes '기존-OCI-SSH-별칭'
```

접속한 OCI 셸에서 다음을 실행한다. 운영 .env, 컨테이너 환경, DB 행과 로그는 읽을 필요가 없다. Docker 권한이 부족하면 기존 운영자에게 해당 항목만 확인받는다.

```bash
uname -m
uptime
nproc
free -m
vmstat 1 5
docker info --format 'arch={{.Architecture}} docker_root={{.DockerRootDir}}'
docker compose version
docker_root="$(docker info --format '{{.DockerRootDir}}' 2>/dev/null)"
df -h / "$HOME" ${docker_root:+"$docker_root"}
df -i / "$HOME" ${docker_root:+"$docker_root"}
docker compose ls
docker ps -a --format '{{.Names}} {{.Status}} {{.Ports}}'
docker stats --no-stream --format '{{.Name}} CPU={{.CPUPerc}} RAM={{.MemUsage}}'
docker inspect --format '{{.Name}} {{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{end}}' \
  sakezuki-mysql sakezuki-backend sakezuki-frontend sakezuki-nginx
ss -ltn '( sport = :3387 or sport = :8387 or sport = :3087 )'
java -version
javac -version
java -XshowSettings:properties -version 2>&1 | awk '/^[[:space:]]+os.arch = /'
docker image inspect --format '{{.Os}}/{{.Architecture}} {{join .RepoDigests " "}}' mysql:8.4.13
```

MySQL은 Docker health에 `healthy`가 표시되는지 확인한다. 앱은 기존 운영자가 사용하는 신뢰된 readiness 및 화면 URL에서 HTTP와 Backend `UP`을 점검한다. 공개 HTTPS 운영 경로가 있으면 다음처럼 그 경로를 사용한다. 내부 운영 경로는 기존에 검증한 로컬 주소를 사용한다.

```bash
read -r -p '기존 앱의 확인된 HTTPS URL(예: https://서비스호스트): ' app_base
curl -q --max-time 15 -fsS "${app_base%/}/api/health/ready"
curl -q --max-time 15 -sS -o /dev/null -w 'app HTTP=%{http_code}\n' "${app_base%/}/"
```

원본과 R2는 OCI 호스트에서 직접 DNS/HTTPS를 확인한다. 다음 요청은 홈페이지 HEAD 1회와 계정 엔드포인트 루트의 무서명 HEAD 1회로 제한한다. R2 호스트명만 입력하고 토큰·버킷·객체 경로는 사용하지 않는다.

```bash
getent ahosts sake-guide.com
curl -q --noproxy '*' --proto '=https' --head --connect-timeout 5 --max-time 15 \
  -sS -o /dev/null -w 'origin HTTP=%{http_code} TLS verify=%{ssl_verify_result}\n' \
  'https://sake-guide.com/'
read -r -p '파일럿 R2 계정 엔드포인트 호스트명: ' r2_host
if [[ "$r2_host" =~ ^[a-f0-9]{32}\.r2\.cloudflarestorage\.com$ ]]; then
  getent ahosts "$r2_host" | awk 'END {print "R2 resolver records=" NR; exit (NR==0)}'
  curl -q --noproxy '*' --proto '=https' --head --connect-timeout 5 --max-time 15 \
    -sS -o /dev/null -w 'R2 HTTP=%{http_code} TLS verify=%{ssl_verify_result}\n' "https://$r2_host/"
else
  printf '%s\n' 'R2 계정 호스트 형식 확인 필요'
fi
unset r2_host
```

HTTP 000, DNS 실패 또는 TLS 오류는 연결 미확인이다. 인증서 검증을 마친 R2의 HTTP 4xx는 HTTPS 도달 증거다. 원본 401·403·429가 나오면 실행을 보류하고 접근 근거를 확인한다. 이 점검과 실제 Worker의 Java DNS/IP 고정 및 SigV4 실행 검증은 별도다. 원격 결과를 공유할 때 자원 수치, 아키텍처, 상태와 HTTP 코드면 충분하다.

## ARM64 준비와 자원 배치

- Docker Hub의 `mysql:8.4.13` 인덱스에서 `linux/arm64/v8` 매니페스트 `sha256:ca75bd73d5bdbd296b5a2136f5b9cc24ef59e79231dfd7cd86b05a075bb0f2b5`를 확인했다. OCI 로컬 이미지와 Java 21 JDK, Python 3, OpenSSL, Docker 소켓, Gradle 의존성 접근을 현장에서 확인한다. WebP는 순수 Java TwelveMonkeys를 쓰며 OCI ARM64 실기 결과는 없다. [WebP 구현](IMG-03C-2A_WEBP_INPUT_COMPATIBILITY.md#디코더와-보안-경계)
- OCI 구성과 Linux ARM64용 준비 명령은 아래의 격리 실행 도구 절을 따른다. 전용 CA는 발급 후 서명 키를 제거하며 서버 인증서는 14일 유효하다.
- 사양이 과거 기록과 같다면 **단계 실행을 기본안**으로 삼는다. 기존 운영 서비스는 유지한다. 정상/부하 시 `MemAvailable`, `vmstat`의 swap 입출력·CPU 대기, 컨테이너 사용량, Docker 볼륨·이미지·빌드 캐시가 쓰이는 파일시스템과 inode를 확인한다. 시험 DB 기동 후에 다시 측정하고 운영 readiness가 저하되거나 swap I/O가 지속되면 다음 단계 진입을 보류한다. 처음에는 격리 DB와 Worker 1개만 실행한다. Worker를 종료한 뒤 격리 DB를 보존하고 Backend·Frontend를 별도 loopback 포트에서 기동해 브라우저 확인을 진행한다. Chromium이나 빌드까지 같이 실행할 여유가 부족하면 빌드·브라우저를 별도 시점에 실행하고 기존 SSH 포워딩으로 파일럿 앱만 확인할 수 있다. 테스트 DB 포트의 외부 공개는 필요 없다.

## 계획과 시크릿 승인 경계

1. 격리 실행을 승인받은 뒤 Flyway·계정별 TLS와 읽기 권한을 확인한다. 신규 DB의 20개 `SAKE.no`·`source_id`·레거시 파일명과 적격성을 대조한다. 새 실행 UUID, 계획 SHA, 파일 SHA-256을 기록한다. 범위 SHA는 정렬된 내부 번호만 해시하므로 `03a7c3491cbb5f0edc3135118405dbf163db040b57b9039514754737b7f38772` 일치와 실제 매핑 대조를 각각 요구한다. 기존 계획은 증거로 보존하고 새 실행 승인에는 OCI에서 생성한 계획을 사용한다.
2. 승인 이후 R2 키는 기존 비밀관리 경로에서 파일럿 프로세스에만 주입한다. 별도 파일럿 키를 사용하고 Worker는 STAGING RW·PRIVATE_DELIVERY RW, Backend는 별도 PRIVATE_DELIVERY RO로 나눈다. 기존 서명 호환 변수 이름은 [역할별 주입 계약](IMG-03C_IT_REAL_CATALOG_PILOT.md#r2-서명-자격증명과-실행-단계)을 따른다. 운영 `.env` 재사용, 명령행 인자·셸 이력·Git·로그 노출은 금지한다. 기존 비밀관리 경로가 없으면 승인된 운영자가 별도 SSH 세션의 비에코 입력으로 필요한 프로세스 환경만 구성하고 종료 후 정리한다. 추적 모드와 환경 덤프도 사용하지 않는다.
3. 새 계획 검토 및 실행 승인 후에만 실제 다운로드와 R2 작업을 시작한다. 기존 R2 역할 테스트, Cloud MySQL·TLS·Chromium과 단위 테스트 결과는 재사용한다. 이번 검토에서는 OCI 로그인·DB 기동·이미지 다운로드·R2 요청을 수행하지 않았다.

Draft PR #32의 검토 시작 HEAD `ba5087ce8f800f6cbd27398c91c4ff8f80df26b8`에서 Windows R2 오프라인 사전점검과 전체 `verify`가 성공했다. 이 CI는 OCI 적합성이나 새 실행 계획을 승인하는 증거로 쓰지 않는다. [기준 HEAD CI](https://github.com/ki-sd/SakeZuki/actions/runs/46661427479)

## 사용자 제공 OCI 실측 (2026-12-01 KST)

운영자 SSH 출력으로 `alwaysfree-a1-2`의 aarch64, 1 OCPU, RAM 5,903 MiB 중 MemAvailable 4,345 MiB, swap 2,047 MiB 및 I/O 0을 확인했다. CPU idle 98–100%, 부하 평균 0.08/0.02/0.01, 루트 디스크 가용 38 GB, inode 사용률 5%였다. Compose v5.8.0이며 `ubuntu` 사용자의 `sudo docker` 접속은 정상이다. 호스트 Java·javac 및 3387/8387/3087 리스너는 없었다.

기존 프로젝트는 `sakezuki`이며 `/home/ubuntu/SakeZuki/docker-compose.yaml`과 `/home/ubuntu/sakezuki-local.yaml`을 사용한다. 네 컨테이너는 4일간 기동했고 MySQL은 healthy였다. Nginx/Frontend/Backend/MySQL 메모리는 각각 2.973/50.55/294.7/479.9 MiB(약 828 MiB)였다. Nginx와 MySQL은 127.0.0.1:80 및 :3307이다. Docker 이미지 2.083 GB, 로컬 볼륨 239.5 MB, 빌드 캐시 3.112 GB로 보고됐다. `mysql:8.4`가 있었으며 파일럿 고정 태그 `mysql:8.4.13`과 Java 이미지는 별도로 받는다.

같은 OCI 셸에서 원본과 R2 계정 엔드포인트의 IPv4/IPv6 DNS 및 무프록시 TLS 검증이 성공했다. 원본 홈페이지 HEAD 200, R2 무인증 계정 루트 HEAD 400, 양쪽 TLS verify 0이다. 이 결과는 사용자 제공 실측이다. Java 컨테이너의 실제 원본 IP 고정 연결과 실제 SigV4는 실행 단계의 확인 사항이다.

## 격리 실행 도구

[전용 Compose](../../compose.img03c-pilot.yaml)와 [관리 스크립트](../../scripts/manage_catalog_image_pilot.py)는 운영 프로젝트와 다른 checkout, Compose 프로젝트, 볼륨, 네트워크, 스키마 및 계정을 쓴다. 기존 운영 checkout이나 .env를 경유하지 않는다. Docker는 명시적인 로컬 소켓을 사용하고 `--sudo`는 Docker 명령에만 적용한다. `setup`은 새 상태 디렉터리와 빈 전용 프로젝트, 가용 포트, 호스트와 일치하는 로컬 이미지를 요구한다. 프로젝트 리소스의 소유 라벨을 점검한다.

| 서비스 | 제한 | 실행 |
| --- | --- | --- |
| MySQL 8.4.13 | 메모리·memswap 1 GiB, InnoDB 버퍼 256 MiB, 최대 연결 24 | 파일럿 전용 영속 볼륨·127.0.0.1:3387. Compose의 별도 파일에서 부트스트랩 비밀번호를 읽는다. |
| Java 21 준비·인벤토리 | 메모리·memswap 1,152 MiB, Gradle worker 1 | 같은 JDK 이미지를 사용한다. 인벤토리에서만 격리 DB 네트워크 namespace를 공유해 기존 loopback 정책을 유지한다. |
| Java 21 Worker | 메모리·memswap 768 MiB, Java heap 최대 384 MiB, JVM 1 CPU 인식 | 전용 브리지에서 `pilot-db:3306`과 DNS SAN을 검증한다. 읽기 전용 checkout·classpath·Worker 역할 파일만 마운트한다. |
| 격리 Backend·Frontend | 후속 예산 약 512·256 MiB | 이 도구에서 기동하지 않는다. 별도 검증 단계를 승인한 뒤 Worker를 종료한 상태에서 8387/3087 등 loopback 포트를 사용한다. |

CPU shares는 서비스당 128이며 소진 시 강제로 작업을 끊는 CPU 쿼터를 두지 않는다. 1 OCPU에서 준비와 Worker는 순차 실행한다. OCI 실기에서 Docker 제한 적용, 실제 peak RSS와 운영 readiness를 다시 측정한다.

운영자 SSH에서 **리뷰한 PR 커밋을 별도 디렉터리에 checkout**한 후 해당 checkout의 루트에서 실행한다. 호스트의 Python 3·OpenSSL과 Docker만 사용한다. 사전점검에서 태그가 이미 확인되면 해당 pull은 생략할 수 있다.

```bash
sudo -n docker --host=unix:///var/run/docker.sock pull mysql:8.4.13
sudo -n docker --host=unix:///var/run/docker.sock pull eclipse-temurin:21-jdk
pilot_state="$HOME/img03c-pilot-state"
python3 scripts/manage_catalog_image_pilot.py --sudo check "$pilot_state"
python3 scripts/manage_catalog_image_pilot.py --sudo setup "$pilot_state"
python3 scripts/manage_catalog_image_pilot.py --sudo verify "$pilot_state"
python3 scripts/manage_catalog_image_pilot.py --sudo status "$pilot_state"
```

`setup`은 Flyway 및 역할·TLS 검증, DB 기반 20건 계획 작성, MySQL 컨테이너 재생성과 시드·검증용 회원·Flyway 및 작업 원장 상태 비교를 수행한다. 새 UUID·계획 SHA·계획 파일 SHA와 기존 범위 SHA를 기록한다. `verify`는 영속 DB를 시작하고 768 MiB Worker에서 기존 CLI의 읽기 전용 `status`를 실행하며 Worker를 종료한다. `stop`은 같은 상태 경로를 지정하며 파일럿 컨테이너만 정지하고 DB 볼륨과 상태 파일을 유지한다. 운영 서비스는 명령 대상에서 제외된다.

DB 자격증명과 CA 자료는 장비의 0700 상태 디렉터리에 남는다. 파일럿 실행은 별도 승인 단계다. 승인 뒤 기존 비밀관리 경로 또는 SSH 비에코 입력을 사용하고, Worker 프로세스에만 시크릿을 전송한다. Docker 서비스 환경, 명령 인자, 셸 이력 또는 로그에는 실키를 넣지 않는다. 이 도구는 R2 키 입력·승인 기록·큐 등록·실제 이미지 처리·객체 삭제를 제공하지 않는다. 쓰기 실행 전 대상 UUID와 역할을 뒷받침하는 승인 증거 및 작업 원장과 저장 객체를 연결한 정확한 버킷·키 매니페스트 기록 절차를 확정한다. 기존 `orphans` 출력의 자산 ID만으로 삭제 대상을 확정할 수 없다.

### Cloud 실측 범위

Cloud Linux amd64에서 Docker Compose 설정, Java 21.0.13.1, MySQL 8.4.13, Flyway V1–V16, 네 JDBC 역할의 TLS, SAN 불일치·신뢰되지 않은 CA 거부, 기존 시드 10,337건 및 레거시 URL 4,037건을 확인했다. Cloud의 기존 Gradle 캐시는 별도 준비 디렉터리에 사본으로 재사용했다. OCI의 ARM64 기동, 신규 Gradle 캐시 초기화 속도, 컨테이너 직접 원본 경로, SigV4와 실제 이미지 작업은 미검증이다. Eclipse Temurin 21 JDK의 ARM64 매니페스트도 확인했다(`sha256:35c2a7e18b72eb4e5c9c6d3fbaf453129f163f640117f1a0c18d8bae3c5eacb9`).

같은 리허설에서 20건 매핑과 범위 SHA를 대조했다. MySQL 컨테이너를 새 ID로 재생성한 뒤 기존 볼륨에서 데이터·계정·빈 원장을 다시 읽었다. `stop → verify → status → stop`이 끝났고, 768 MiB Worker의 TLS 상태 조회는 빈 작업 상태를 반환했다. 다른 상태 디렉터리에서 같은 Compose 프로젝트를 조회하면 소유 라벨 불일치로 거부된다.

## OCI ARM64 첫 setup 실패와 기존 상태 복구 (2026-12-02 KST)

사용자의 OCI 실행에서 네이티브 ARM64 이미지와 MySQL readiness 및 OpenJDK 21.0.13.1 확인까지 통과했다. 이후 기준 HEAD `bde9268`은 최상위 프로세스 이름인 `sudo 1`만 표시했다. 기존 파일럿 볼륨과 상태는 남아 있고 운영 컨테이너는 계속 기동 중이었다. `sudo -v`는 암호를 요구했으며 실제 실행에 필요한 `sudo -n docker`는 동작했다. 호스트 sudo 정책 변경은 필요 없다.

이전 출력으로는 정확한 실패 단계나 원인을 확정할 수 없다. Java 버전 확인에 이어 실행되는 첫 단계는 Backend `authE2eClasspath`다. OCI의 신규 Gradle 사용자 홈은 캐시가 없었고 이전 Cloud 성공 실측은 캐시를 재사용했다. 별도 Cloud amd64 빈 캐시 검사는 Gradle 9.7.1 Wrapper가 `services.gradle.org`을 해석하지 못해 실패했다. 이는 Cloud 컨테이너에서 직접 재현한 결과다. OCI의 컨테이너 DNS·TLS 및 아티팩트 경로, UID/GID 쓰기 권한, checkout 경로, 메모리와 후속 DB 단계는 아래 재실행의 진단 결과로 판별한다. 후속 OCI 실측으로 직접 원인을 아래에서 확정했다. 기준 HEAD의 [전체 CI](https://github.com/ki-sd/SakeZuki/actions/runs/46670992006)는 성공했다.

관리 도구는 각 단계의 START/OK/FAIL과 실패한 명령 종류, 종료 코드 및 분류를 출력한다. `setup-diagnostics.log`에는 이 요약만 이어 쓴다. Wrapper·의존성 실패에서 DNS/TLS, 아티팩트 HTTP 상태, 권한, Java heap 부족 또는 daemon 종료 신호를 구분한다. SQL, 환경변수, 명령행이나 자식 프로세스의 로그 원문은 출력하지 않는다. Backend·Tools 클래스패스 준비는 DB 역할 생성과 Flyway 이전에 실행한다.

기준 HEAD를 실행한 **기존 파일럿 checkout과 상태 경로를 유지**한다. 최신 PR 커밋으로 갱신한 뒤 아래 명령을 실행한다. `recover`는 소유 라벨과 DB 시크릿 마운트, 미완료 표식, 컨테이너 정지 상태를 확인한다. 격리 DB만 잠시 시작해 스키마, 파일럿 계정 및 승인·작업 원장을 읽는다. 초기 상태에서만 같은 볼륨으로 준비를 이어간다. DB에 작업·승인 또는 부분 초기화 데이터가 있으면 멈추고 볼륨을 보존한다. `setup-ready` 표식이 생성되면 `verify`를 사용한다.

```bash
cd /home/ubuntu/SakeZuki-pilot
pilot_state=/home/ubuntu/img03c-pilot-state
python3 scripts/manage_catalog_image_pilot.py --sudo recover "$pilot_state"
# recover 성공 후
python3 scripts/manage_catalog_image_pilot.py --sudo verify "$pilot_state"
```

실패하면 단계의 `[FAIL]`과 `Pilot setup:` 분류 한 줄만 공유하면 된다. 승인·작업 이력 또는 부분 초기화 때문에 거부된 환경은 자동 초기화 대상에서 제외한다. 진단·복구는 Compose 변경에 따라 Java 컨테이너를 재생성할 수 있으며 볼륨·캐시·실패 증거를 보존한다.

사용자가 원본 이미지 이용 허가를 받았다고 확인했다. Codex는 증빙을 직접 검토하지 않았다. PRIVATE_DELIVERY 구조를 유지하며 이 작업에서는 실제 원본 이미지 다운로드나 R2 쓰기를 하지 않았다.

Cloud 전체 setup도 빈 캐시에서 `Gradle authE2eClasspath`의 `exit=1 (dns-resolution)`으로 중단됐다. 기존 Cloud 캐시 사본을 해당 파일럿에 채운 후 같은 상태 디렉터리와 볼륨에서 `recover`가 성공했다. Flyway V1–V16, 20건 범위 SHA, 영속 DB 재생성 및 Worker TLS 상태를 확인했다. 완료 표식이 있거나 초기화된 테이블이 있는 경우는 모두 재초기화를 거부했다. 기존 Cloud 준비 스크립트도 캐시를 사용해 별도 격리 DB에서 검증했다. Cloud 빈 캐시 빌드 완주와 OCI ARM64 재시도는 아직 검증되지 않았다.


### OCI 상위 디렉터리 권한 원인 확정 및 마운트 수정

사용자 OCI 재현에서 스키마·원장 검증, MySQL readiness 및 Java 21 버전 확인은 통과했다. 그 뒤 쓰기 사전점검은 Gradle을 실행하기 전에 실패했다. 양쪽 bind mount는 쓰기 가능으로 설정돼 있었고, 컨테이너 실행 UID:GID와 실제 호스트 파일 소유자는 1001:1001이었다. 컨테이너 내부의 상위 디렉터리 `/home/ubuntu`는 이미지의 1000:1000 소유이며 모드는 0750이었다. 절대경로를 탐색할 때 실행 사용자가 이 디렉터리를 통과할 수 없는 것이 직접 원인이다. 위 Cloud DNS 결과는 별도의 빈 캐시 실측이다.

| 호스트에서 유지하는 경로 | Java 컨테이너의 고정 경로 |
| --- | --- |
| 파일럿 checkout | `/workspace/repo` |
| 상태 디렉터리의 `gradle` | `/workspace/gradle` |
| 상태 디렉터리의 `java-bootstrap` | `/workspace/bootstrap` |
| 상태 디렉터리의 `pilot-worker.env` | `/workspace/credentials/worker.env` |

Gradle과 Flyway는 `/workspace/repo` 아래에서 실행한다. JVM은 컨테이너에서 생성한 classpath를 그대로 사용한다. Python은 호스트에서 helper 및 계획 파일을 쓰고 읽으며 JDBC helper, CA, truststore와 계획을 JVM에 넘길 때는 `/workspace/bootstrap`을 사용한다. 인벤토리의 DB loopback 접근, Worker의 읽기 전용 마운트와 JDBC TLS는 유지한다. 기존 OCI의 실패 상태에서는 위 `recover` 명령을 같은 checkout 및 상태 경로로 실행한다. 초기화 이전의 실패 상태인지 점검하고, 새 Compose에 맞춰 Java를 재생성하며 기존 MySQL 볼륨은 보존한다.

Cloud amd64의 Temurin 21 컨테이너에서도 이미지의 `/home/ubuntu`가 1000:1000·0750인 상태로 실행 UID:GID 1001:1001을 지정했다. 호스트 마운트 원본도 1001:1001로 맞췄다. 기존 절대경로 접근 실패를 재현했고, 고정 경로에서는 실행 UID가 checkout·Gradle 캐시·bootstrap에 실제로 파일을 쓸 수 있었다. Worker는 역할 파일을 읽었으며 checkout·캐시·bootstrap 쓰기는 차단됐다. 같은 UID의 빈 캐시에서 실제 Wrapper 다운로드 단계까지 도달했고, Cloud DNS가 `services.gradle.org`을 해석하지 못해 완주하지 못했다.

별도의 Cloud amd64 통합 리허설에서는 기준 HEAD `cde1c66`이 남긴 미완료 DB를 새 도구로 복구했다. 호스트 UID 1000과 기존 캐시 사본을 사용했다. Java 컨테이너 ID가 바뀌고 MySQL 볼륨의 이름과 생성 시각은 일치했다. Flyway V1–V16, 20건 계획과 범위 SHA, TLS가 적용된 Worker 조회 및 정지를 확인했다. 고정 경로에서 생성된 Backend·Tools classpath는 모두 `/workspace/repo` 또는 `/workspace/gradle` 아래였다. 수정 버전의 OCI ARM64 통합 재실행은 대기 상태다.

## 검증된 OCI 20건 실행

**사용자 제공 ARM64 실측.** 기준 `b224a5f`의 고정 마운트 경로로 recover의 14단계가 모두 통과했다. OpenJDK 21.0.13.1, MySQL 8.4.13, 빈 Gradle 캐시에서 Backend와 Tools 초기 빌드, Flyway V1–V16, 카탈로그 10,337건·레거시 4,037건 및 빈 승인·작업 원장을 확인했다. 네 역할은 TLS_AES_256_GCM_SHA384를 사용했고 권한 밖 읽기는 1142로 차단됐다. JDBC VERIFY_IDENTITY에서 잘못된 SAN과 CA를 거부했다. MySQL 재생성 후 기존 영속 볼륨과 계획을 유지했고 독립 `verify`는 `Worker (TLS verified) job status: {}`를 반환했다. 운영 readiness는 UP이며 네 운영 컨테이너가 계속 기동했다. 파일럿 MySQL 459.5 MiB/1 GiB·CPU 0.17%, 호스트 MemAvailable 3,864 MiB·swap 0 MiB는 Worker 상태 조회 종료 후 표본이다. Codex는 OCI에 접속하지 않았다.

기존 파일럿 MySQL을 기동 상태로 유지한다. [아래 실행 도구](../../scripts/catalog_image_pilot_run.py)는 기존 `setup-ready`, 전용 네트워크·DB 마운트, 만료까지 하루 이상 남은 CA/인증서, 새 Java 실행 코드와 classpath, 기존 파일·계획·범위 SHA를 대조한다. classpath는 최초 실행이나 검증 커밋 변경 시 Tools만 갱신한다. 초기 상태에서 기존 상품 매핑을 읽기 전용으로 대조하고 등록 후에는 작업 원장을 계획과 대조한다. 개인 이용을 위한 소유자 1, 원래 UUID `c22aa0c3-615b-4623-a3e6-740b9c7b4944`, 후보 20건을 사용한다. `setup`, `recover`, DB와 계획 재생성은 이 절차에서 생략한다.

| 고정 증거 | 값 |
| --- | --- |
| Plan SHA | `8f45fb0dd37d316f78d709494d40adf152e9e031e38caeb1e3d4910f7104157a` |
| Scope SHA | `03a7c3491cbb5f0edc3135118405dbf163db040b57b9039514754737b7f38772` |
| Plan 파일 SHA-256 | `a6cf90728f57074edc47b55a58bd8fae4f5cf4e9bda8b2e28e63baff8c006738` |

기존 파일럿 checkout에 리뷰한 커밋을 받은 뒤 OCI SSH의 대화형 터미널에서 실행한다. `register`는 승인자와 Worker를 분리해 DB만 갱신한다. 같은 승인 계약과 정확한 작업 범위가 이미 있으면 재사용한다. `first`와 `remaining`만 실제 원본 요청 및 R2 저장을 시작하므로 해당 작업을 진행할 때 각각 호출한다.

```bash
cd /home/ubuntu/SakeZuki-pilot
pilot() { python3 scripts/manage_catalog_image_pilot.py --sudo pilot /home/ubuntu/img03c-pilot-state "$@"; }
pilot preflight
pilot register
pilot first
pilot report
# 첫 5건이 모두 VERIFIED이고 운영 상태를 검토한 후 진행
pilot pause
pilot resume
pilot remaining
pilot report
```

Worker는 R2 HTTPS 계정 엔드포인트와 STAGING RW, PRIVATE_DELIVERY RW의 서로 다른 토큰을 비에코 입력으로 받는다. 입력값은 Docker exec의 표준입력에서 Java 자식 프로세스로만 전달된다. DELIVERY는 이름만 사용한다. 기존 공개 연결 차단·요청 간격 1,500ms·DNS/IP 고정·TLS·형식 및 크기 제한·fencing을 유지한다. 첫 오류에서 해당 호출을 멈춘다. `report`에서 원인과 원장의 retry 상태를 확인한다. live lease와 cooldown 동안 재실행하지 않는다. 재시도 가능한 상태에서 같은 배치 명령을 호출하면 완료 건을 제외하고 기존 retry를 우선한다. 영구 실패, 제외, 취소 또는 반복 차단이 있으면 해당 원장을 보존하고 후속 배치를 중단한다. 운영 readiness가 UP인 경우에만 실제 배치를 시작한다.

상태 디렉터리의 `pilot-manifest.json`에는 원장에 등록된 정확한 버킷·키, 상품·출처·자산 ID, MIME·치수·크기·SHA, 변환 버전, 객체 검증과 작업·실패·재시도 상태가 들어간다. DB의 저장 영역 DELIVERY는 이 개인 실행에서 PRIVATE_DELIVERY다. 조건부 PUT 결과가 확인된 경우에만 CREATED 또는 REUSED를 기록한다. 중단 직전에 PUT이 완료됐을 가능성과 같이 증거가 부족한 경우 UNKNOWN으로 남긴다. `pilot-events.log`의 요청 수는 원본 요청 시도와 SDK 전송 시도이며 성공 응답이나 과금 내역과 구분한다. 프로세스 강제 종료로 관측이 남지 않은 시도도 가능하다. 정리에는 이 자료와 참조·소유권의 별도 검토가 필요하다. 이 도구에는 객체 삭제가 없다.

`pilot-resources.log`는 배치 전후 운영 readiness, 배치 경과시간, 실행 중 Worker·DB CPU/메모리, 호스트 가용 메모리·swap·스왑 I/O 카운터를 남긴다. 컨테이너 메모리 표본의 최댓값은 프로세스 peak RSS와 구분한다. 개별 이미지 처리 시간 및 요청은 매니페스트의 시도 기록을 사용한다. 파일럿 종료 후 `docker ps`에서 운영 네 컨테이너 상태를 재확인한다.

### 후속 조회 및 UI

Worker를 정지하고 동일한 파일럿 DB·TLS CA를 사용한다. OCI의 별도 파일럿 Backend에 기존 파일럿 Backend DB 역할, `SPRING_FLYWAY_ENABLED=false`, 별도 JWT 키와 `IMG03C_PRIVATE_IMAGES_ENABLED=true`를 적용한다. `IMAGE_PRIVATE_DELIVERY_R2_*`에는 Backend 전용 PRIVATE_DELIVERY RO 자격증명을 전달한다. 운영 환경 파일은 읽지 않는다. Backend 8387/약 512 MiB, Frontend 3087/약 256 MiB를 loopback에만 두고 필요 시 기존 SSH 포워딩을 사용한다. 실제 조회 전에 테스트 소유자 번호 1 및 비교 회원의 로그인 수단을 격리 환경에서 준비한다. 목록·상세·이미지 실패 fallback, 소유자만 성공, 비회원·타 회원 거부, private/no-store, 로그아웃 Blob 제거, 직접 R2 URL·공개 링크 미생성을 확인한다. 기존 [Chromium 및 검증 계약](IMG-03C_IT_REAL_CATALOG_PILOT.md#실제-실행-후-기록)을 재사용한다. 이 PR에서 해당 앱을 실제 OCI에 기동하지 않았다.

사용자 확인 원본 이미지 이용 허가와 PRIVATE_DELIVERY 범위를 기록했다. 실제 Java 원본 DNS/IP 고정, ARM64 이미지 변환, SigV4와 PUT/GET, 요청량·자원 최댓값 및 격리 UI 실물 검증은 사용자 실행 이후 확인한다. 20건의 포맷·fallback·시간·저장량을 측정한 뒤 표본 한계를 적어 4,037건을 추정한다.

## 실제 OCI 이관 결과 및 격리 UI

**REAL CATALOG PILOT MIGRATION PASS - 20/20.** 실행 기준 `f8243bcfc26431f6f87936249a0ceceb1eb2d1bd`의 [CI](https://github.com/ki-sd/SakeZuki/actions/runs/46687770090)는 성공했다. 아래 수치는 사용자가 제공한 OCI 터미널과 매니페스트 분석이다. Codex가 OCI에 접속하거나 실제 매니페스트 파일을 읽은 기록은 없다.

- UUID `c22aa0c3-615b-4623-a3e6-740b9c7b4944`, 소유자 1, PERSONAL. 상품 20건 SUCCEEDED, STAGING 20과 PRIVATE_DELIVERY 20 모두 VERIFIED·CREATED. 각 1회 시도, 실패 및 live lease 0, 공개 링크 0. generation 2, block/cooldown 0.
- 원본 WebP 20건을 image-v2 JPEG 400×600으로 변환했다. w800 20건, w400 fallback 0건. SDK 및 원본 전송 시도는 원본 20·R2 GET 100·PUT 40이다. 청구 집계는 확인하지 않았다.
- 5건 19.40초, 15건 43.40초로 배치 합계 62.80초였다. 이미지 작업 합계 55.746초, 평균 2.7873초, 최솟값 1.999초, 최댓값 5.961초. 원본 합계 188,794B, 변환본 합계 499,483B(평균 24,974.15B), 두 버킷 합계 998,966B.
- 1 OCPU에서 Worker 최대 관측 170.6 MiB/768 MiB 및 CPU 102.35%, MySQL 480.1 MiB/1 GiB였다. 최저 MemAvailable 3,665,080 KiB, swap 사용 72 KiB, pswpin 0·pswpout 21 누적값 변화 없음. 메모리는 컨테이너 표본이며 peak RSS 실측과 구분한다. 운영 readiness는 배치 전후 및 최종 UP이었다.
- 완료 후 Run이 ACTIVE인 것은 정상이다. 작업 완료는 `CATALOG_IMAGE_JOB`의 SUCCEEDED 및 검증된 delivery ID로 기록한다. Run은 관리 수명주기의 ACTIVE 상태를 유지한다. 개인 조회는 REVOKED 여부와 소유권 및 객체 검증 상태를 확인하므로 강제 상태 변경이나 revoke로 이관 완료를 표시하지 않는다. [실행기](../../tools/src/main/java/com/sakezuki/tools/migration/CatalogImageJobs.java) · [개인 제공 조회](../../backend/src/main/java/com/sakezuki/backend/image/ImageAssetRepository.java)

### 운영자 명령

기존 파일럿 checkout을 검토한 최신 커밋으로 갱신한 다음, OCI의 대화형 SSH에서 실행한다. 기존 파일럿 MySQL은 기동 상태로 유지한다. `preflight`는 완료 계획, 영속 볼륨, 전용 네트워크 및 매니페스트와 현재 DB의 20건 키·해시를 대조한다. 기존 Worker·준비 컨테이너는 정지 상태여야 한다. setup/recover/register/first/remaining을 다시 실행할 필요가 없다.

```bash
cd /home/ubuntu/SakeZuki-pilot
ui() { python3 scripts/manage_catalog_image_pilot.py --sudo ui /home/ubuntu/img03c-pilot-state "$@"; }
ui preflight
ui start
ui api
ui status
# 브라우저 확인 후
ui stop
```

`start`는 Java 21 컨테이너에서 Backend jar를 빌드하고 기존 Dockerfile로 standalone Frontend를 빌드한다. 호스트 Java 및 Windows Docker/MySQL은 필요 없다. 파이프라인과 앱을 동시에 구동하지 않는다. Backend 512 MiB(힙 288 MiB, JVM 1 CPU)·Frontend 256 MiB·Nginx 64 MiB를 사용한다. Backend 8387과 UI edge 3087은 loopback에만 바인딩한다. Next.js의 production 서버는 edge를 통해 같은 출처의 API를 호출한다. 격리 edge는 이미지·API 외부 연결을 막고 기존 레거시 URL과 직접 R2 주소에서 브라우저가 이미지를 다운로드하지 않게 한다. 앱 시작에 실패하면 이 세 서비스만 정지한다. `status`는 운영 및 격리 컨테이너, readiness, 메모리·CPU·swap 표본을 확인한다. `stop`은 파일럿 MySQL과 볼륨을 유지한다.

`start`에 서로 다른 16–72자 테스트 비밀번호를 비에코 입력한다. 기존 두 파일럿 fixture의 권한과 소유자 1을 확인한 뒤 Spring BCrypt로 생성한 해시만 격리 DB에 저장한다. 일반 이메일 로그인·CSRF·JWT를 사용한다. 역할 파일의 기존 Backend DB 계정·VERIFY_IDENTITY와 전용 truststore, Flyway 비활성 상태를 적용한다. PRIVATE_DELIVERY RO 키만 비에코 입력하고, Docker exec 표준입력과 컨테이너 내 FIFO를 거쳐 JVM 환경에 전달한다. 키와 JWT 서명 키를 영속화하지 않는다. `ui api`에는 두 테스트 비밀번호를 다시 입력한다. 20건을 순차로 확인하며 소유자 응답의 MIME·바이트 수·SHA 및 private/no-store, 타 회원 404, 비회원 401, 공개 경로 404를 검사한다. 첫 후보의 목록과 전체 상세에서 개인 경로와 직접 R2 URL 비노출을 대조한다. 목록 JSON에 상대 개인 경로가 있어도 이미지 자체는 정상 인증 및 소유권 검사가 필요하다.

사용자 PC에서는 아래 터널을 열고 `http://localhost:3087`에 접속한다. 8387은 직접 Backend 진단 전용이므로 브라우저 검증에 포워딩할 필요가 없다.

```powershell
ssh -N -L 3087:127.0.0.1:3087 sakezuki
```

1. 별도 브라우저 프로필에서 `pilot-owner@example.invalid`로 로그인한다. 홈 목록과 `/sake/1`의 이미지가 로딩을 마치고 개발자 도구에서 400×600, 같은 출처의 200·image/jpeg·private/no-store를 확인한다. 검색어를 바꿨다가 복귀해 카드와 상세를 다시 확인한다.
2. 로그아웃·계정 전환 후 개인 이미지가 기존 대체 이미지로 돌아가고 이전 Blob이 남지 않는지 확인한다. `pilot-other@example.invalid`와 비로그인 상태에서 반복한다. Network에서 직접 R2 주소와 불필요한 동시 재요청을 확인하되 Authorization이나 쿠키를 내보내지 않는다.
3. 리소스 오류 주입이 필요하면 브라우저에서 해당 이미지 GET만 일시 차단해 fallback을 확인한다. 객체와 DB를 변경하지 않는다. 스크린샷을 공유할 때 로그인 폼·토큰·시크릿을 포함하지 않는다.

### 전체 4,037건 단순 환산

20건 표본 기준 약 3시간 15분–3시간 31분, 원본 시도 4,037·GET 20,185·PUT 8,074, 두 버킷 약 192.3 MiB(각 96.15 MiB)와 객체 8,074개다. 실제 형식·크기 분포와 재시도·장시간 실행 영향을 확인하지 않았다. 전체 이관과 운영 DB 반영은 별도다.


### Cloud 검증 범위

Cloud amd64에서 기존 파일럿 복제 DB, 실제 Spring Boot 및 비root Nginx, Cloud에서 빌드한 standalone Next.js를 사용했다. 합성 회원 두 명의 일반 로그인·로그아웃, 비회원 개인 객체 조회 401, 앱만 종료 후 DB 보존을 확인했다. 같은 격리 스택의 Chromium 이미지 회귀 6건은 합성 페이로드로 통과했다. 오프라인 UI 설정·매니페스트·응답 검사 5건과 실행 도구 회귀 4건이 통과했다. JWT·DB 비밀번호·R2 값이 Docker 컨테이너의 Config.Env에 없음을 확인했다. 기존 Alpine Dockerfile의 직접 빌드는 Cloud의 npm 프록시 인증서 신뢰 제한으로 완료하지 못했고, 해당 스택에는 호스트에서 빌드한 동일 프로젝트의 standalone 산출물을 별도 Debian Node 이미지로 패키징했다. 후속 실제 OCI 기동과 GET·해시 결과 및 사용자 육안 확인 범위는 아래에 기록했다.

## OCI API 실측과 PR 32 최종 QA

2026-12-02 KST. OCI 실행 HEAD `83f12c9ce6162c9b7f7146e51801eda5fddaa64a`의 [GitHub Actions](https://github.com/ki-sd/SakeZuki/actions/runs/46811308758)가 성공했다. 이 절은 사용자 OCI 실측을 반영한 최신 상태다. 앞 절의 Cloud 인증서 및 ARM64 재실행 대기 기록은 당시 환경에 한정된다.

**REAL CATALOG PILOT MIGRATION PASS - 20/20**

**REAL CATALOG PILOT API PASS - 20/20**

사용자가 기존 파일럿 DB 및 실제 PRIVATE_DELIVERY 객체로 OCI ARM64 Backend·Frontend·Nginx를 빌드·기동했다. RO 역할을 사용한 `ui api`는 소유자 JPEG 20건의 MIME·바이트 수·SHA-256·private/no-store와 타 회원 404, 비회원 401, 공개 경로 404를 각각 20건씩 확인했다. 목록·상세의 개인 이미지 제공 계약과 직접 R2 주소 비노출을 확인했다. 이 실행은 사용자 제공 결과이며 Codex는 OCI나 실제 매니페스트에 접속하지 않았다.

실제 브라우저에서 사용자가 확인한 범위는 **소유자 로그인 시 실제 이미지 표시, 비교 회원 로그인 시 미표시**다. 목록·상세 각각의 육안 검수, 로그아웃 직후 Blob 회수, 재로그인, 검색 변경 및 fallback 실기는 추가 브라우저 확인으로 남긴다. 합성 이미지의 계정 전환·Blob 회수·retry·fallback은 Cloud Chromium 근거를 사용한다.

| 서비스 또는 자원 | 최종 OCI API 이후 관측 |
| --- | --- |
| 파일럿 Backend | 266.3 MiB / 512 MiB, CPU 0.12%, loopback 8387 |
| 파일럿 Frontend | 35.91 MiB / 256 MiB, CPU 0.00% |
| 파일럿 MySQL | 484 MiB / 1 GiB, CPU 0.16%, loopback 3387 |
| 파일럿 Nginx | 5.852 MiB / 64 MiB, CPU 0.00%, loopback 3087 |
| 합계·호스트 | 격리 앱과 DB 약 792.1 MiB, MemAvailable 3,488,352 KiB |
| swap | 총 2,097,148 KiB, 가용 2,097,072 KiB, 사용 76 KiB. pswpin 0·pswpout 22, API 직후부터 최종 표본까지 변화 0 |
| 운영 | Nginx·Frontend·Backend·MySQL 모두 계속 Up, MySQL healthy |

부하 한도나 peak RSS를 의미하지 않는 단일 운영자 검증 표본이다.

### 코드 QA

`main` `74a1b9cc1ed3fb793eabfa6646ab3729d1259d18` 대비 Draft PR #32의 런타임·테스트·문서 전체 diff를 검토했다. P0/P1 차단 결함을 발견하지 않았다. 코드 변경은 없다.

| 경계 | 코드 및 검토 결과 |
| --- | --- |
| 개인 객체 | Spring 인증에 이어 현재 활성 소유자, 성공 작업, VERIFIED 객체, 정확한 키·해시와 철회 조건을 확인한다. 저장소 읽기 후 조회 조건을 다시 검증한다. 공개 조회는 별도 공개 권리·연결을 요구한다. 상대경로와 `private, no-store`를 쓰며 세션 generation 변경·해제 시 Blob을 회수한다. |
| 역할과 시크릿 | 파일럿 계정 두 개만 BCrypt로 설정하고 기존 CSRF·JWT 경로를 사용한다. Worker는 두 쓰기 역할, UI Backend는 PRIVATE_DELIVERY RO 역할 입력만 제공한다. 비에코 입력, stdin, 앱 컨테이너 내부 FIFO를 사용한다. 운영 환경 파일·JWT 및 Docker Config.Env에 해당 자격증명을 보관하지 않는다. |
| 이관 무결성 | 파일·계획·범위 해시, UUID와 후보를 고정한다. 같은 승인과 작업을 재사용하며 lease·generation fencing으로 오래된 실행을 차단한다. R2 조건부 PUT, 검증된 STAGING의 복사 재사용, 첫 실패 중단, retry 우선 및 첫 5건 이후 pause/resume 조건을 검토했다. 매니페스트에는 정확한 역할별 키와 CREATED·REUSED·UNKNOWN을 구분하며 자동 삭제가 없다. |
| 외부 연결 | 원본 호스트·경로 허용 목록, DNS IP 검사 및 고정, 리다이렉트·TLS 검증, 입력 및 픽셀 한도, MIME·바이트 무결성이 유지된다. 새 코드는 전송 시도 집계와 파일럿 실행 제어를 추가한다. |
| 운영 격리 | Compose는 별도 프로젝트·라벨·영속 볼륨을 검증한다. 컨테이너 UID/GID와 고정 마운트, loopback 포트 및 한도가 설정돼 있다. UI는 앞 단계 컨테이너가 정지했을 때만 시작되며 `ui stop`은 격리 앱만 종료한다. 일반 운영 Compose·Flyway·Backend/Frontend 제품 파일은 diff에 없다. |

**P2 비차단 항목.** 순차 실행은 UI 시작 시 활성 Worker를 확인한다. 이관 명령 쪽에는 반대 방향의 활성 UI 확인이 없으므로 운영자가 런북 순서를 유지한다. 완료된 20건에는 추가 실행 대상이 없고 전체 이관의 동시 실행 차단은 별도 검토한다. 또한 갑작스러운 중단 사이의 전송 관측은 누락될 수 있고 RO 여부는 발급한 실제 키 정책으로 관리한다. UNKNOWN 객체를 자동 정리하지 않는다.

**병합 조건.** 사용자 브라우저 확인 범위를 위와 같이 제한한다. 최신 문서 HEAD의 CI와 실제 브라우저 잔여 확인 이후에 병합 판정을 갱신한다. 독립 Codex Review 또는 Antigravity 검토는 수행하지 않았다.

**선택 독립 검토 프롬프트.** “PR #32에서 현재 head의 전체 SHA와 base `74a1b9cc1ed3fb793eabfa6646ab3729d1259d18`를 확인하라. 기존 Backend 이미지 권한 및 Blob 수명, Compose/DB 격리, 자격증명 전달, 계획/lease/매니페스트와 실패·정리 경계를 검토하라. P0/P1/P2, 파일 근거, 실제 실행한 합성 검증, 미검증 범위를 반환하라. 실제 OCI·R2·원본·운영 DB에는 접근하지 말고 이미 확인된 OCI의 결과는 사용자 제공 증거로 분리하라.”

**종료 및 보존.** OCI 파일럿 checkout에서 `python3 scripts/manage_catalog_image_pilot.py --sudo ui /home/ubuntu/img03c-pilot-state stop`을 실행한다. 이미 정의된 셸에서는 `ui stop`으로 동일하다. 파일럿 MySQL, 볼륨, 계획, 매니페스트, Run, R2 객체를 유지한다. 전체 4,037건에는 별도 권리·매핑 검토와 운영 범위 승인, 백업·복구, 격리 단계별 부하·retry·요청량과 장시간 계측, 전환 및 정리 검토가 필요하다.
