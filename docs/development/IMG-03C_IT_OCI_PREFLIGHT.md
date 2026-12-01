# IMG-03C-IT OCI 사전점검과 격리 구조

2026-12-01 KST. 사용자가 Cloud 전용 네트워크 호환 기능 개발을 종료하고 기존 OCI를 실제 파일럿 후보로 검토하기로 결정했다. 제품의 DNS rebinding·SSRF·TLS 방어와 `production-private` 계약을 유지한다. [기존 Cloud 검증과 20건 범위](IMG-03C_IT_REAL_CATALOG_PILOT.md)

과거 운영 기록에는 A1 ARM64, Ubuntu 24.04, 1 OCPU, RAM 6GB, swap 2GB, Docker Compose, MySQL·Backend·Frontend·Nginx 기동이 있다. 현재 Cloud 세션에는 등록된 OCI 연결과 사용할 SSH 에이전트가 없으며 승인된 OCI 호스트 주소도 확인되지 않았다. 현재 자원량·프로세스·DB 상태·Java 설치·네트워크는 미측정이다. [운영 상태](PROJECT_STATE.md#사용자-제공-운영-기록) · [OCI 배포 문서](../oci-public-deployment.md)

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
- 권장 구성은 별도 Compose 프로젝트 `sakezuki-img03c-it`, 파일럿 전용 컨테이너·네트워크·이름 있는 볼륨 및 `sakezuki_img03c_it` 스키마다. DB는 호스트 `127.0.0.1:3387` 등 비어 있는 포트에 바인딩한다. 운영 Compose 이름·네트워크·볼륨·계정과 공유하지 않는다. Worker와 파일럿 Backend를 호스트에서 실행하면 기존 IP SAN `127.0.0.1`과 JDBC `VERIFY_IDENTITY`를 그대로 재사용할 수 있다. Backend를 Compose로 옮기려면 전용 서비스 DNS를 인증서 SAN과 JDBC에 일치시키고 다시 검증해야 한다.
- [준비 스크립트](../../scripts/prepare_catalog_image_pilot.py)는 Linux, 로컬 Docker 소켓, 미리 받은 MySQL 이미지(`--pull=never`)를 사용한다. 컨테이너마다 임의 이름을 만들고 전용 CA·TLS·권한 분리·Flyway V1–V16·dry-run·20건 적격성·빈 작업 원장을 검증한다. 현재 데이터 디렉터리는 `tmpfs`이며, 별도 Compose의 기존 DB를 초기화하는 입력이나 영속 볼륨 옵션은 없다. 승인된 일회성 격리 리허설에는 그대로 사용할 수 있다. 실제 파일럿의 중단·재개를 위해서는 별도 승인된 전용 볼륨 구성이 필요하다. 적용 시 초기화 대상의 컨테이너·볼륨·포트·스키마를 문서화하고 재시작 후 데이터·작업 원장·TLS 보존을 입증한다. CA 키는 발급 후 제거되며 인증서는 14일 유효하므로 실행 기간을 확인한다.
- 사양이 과거 기록과 같다면 **단계 실행을 기본안**으로 삼는다. 기존 운영 서비스는 유지한다. 정상/부하 시 `MemAvailable`, `vmstat`의 swap 입출력·CPU 대기, 컨테이너 사용량, Docker 볼륨·이미지·빌드 캐시가 쓰이는 파일시스템과 inode를 확인한다. 시험 DB 기동 후에 다시 측정하고 운영 readiness가 저하되거나 swap I/O가 지속되면 다음 단계 진입을 보류한다. 처음에는 격리 DB와 Worker 1개만 실행한다. Worker를 종료한 뒤 격리 DB를 보존하고 Backend·Frontend를 별도 loopback 포트에서 기동해 브라우저 확인을 진행한다. Chromium이나 빌드까지 같이 실행할 여유가 부족하면 빌드·브라우저를 별도 시점에 실행하고 기존 SSH 포워딩으로 파일럿 앱만 확인할 수 있다. 테스트 DB 포트의 외부 공개는 필요 없다.

## 계획과 시크릿 승인 경계

1. 격리 실행을 승인받은 뒤 Flyway·계정별 TLS와 읽기 권한을 확인한다. 신규 DB의 20개 `SAKE.no`·`source_id`·레거시 파일명과 적격성을 대조한다. 새 실행 UUID, 계획 SHA, 파일 SHA-256을 기록한다. 범위 SHA는 정렬된 내부 번호만 해시하므로 `03a7c3491cbb5f0edc3135118405dbf163db040b57b9039514754737b7f38772` 일치와 실제 매핑 대조를 각각 요구한다. 기존 계획은 증거로 보존하고 새 실행 승인에는 OCI에서 생성한 계획을 사용한다.
2. 승인 이후 R2 키는 기존 비밀관리 경로에서 파일럿 프로세스에만 주입한다. 별도 파일럿 키를 사용하고 Worker는 STAGING RW·PRIVATE_DELIVERY RW, Backend는 별도 PRIVATE_DELIVERY RO로 나눈다. 기존 서명 호환 변수 이름은 [역할별 주입 계약](IMG-03C_IT_REAL_CATALOG_PILOT.md#r2-서명-자격증명과-실행-단계)을 따른다. 운영 `.env` 재사용, 명령행 인자·셸 이력·Git·로그 노출은 금지한다. 기존 비밀관리 경로가 없으면 승인된 운영자가 별도 SSH 세션의 비에코 입력으로 필요한 프로세스 환경만 구성하고 종료 후 정리한다. 추적 모드와 환경 덤프도 사용하지 않는다.
3. 권리·접근 근거, 새 계획 및 실행 승인 확보 후에만 실제 다운로드와 R2 작업을 시작한다. 기존 R2 역할 테스트, Cloud MySQL·TLS·Chromium과 단위 테스트 결과는 재사용한다. 이번 검토에서는 OCI 로그인·DB 기동·이미지 다운로드·R2 요청을 수행하지 않았다.

Draft PR #32의 검토 시작 HEAD `ba5087ce8f800f6cbd27398c91c4ff8f80df26b8`에서 Windows R2 오프라인 사전점검과 전체 `verify`가 성공했다. 이 CI는 OCI 적합성이나 새 실행 계획을 승인하는 증거로 쓰지 않는다. [기준 HEAD CI](https://github.com/ki-sd/SakeZuki/actions/runs/46661427479)
