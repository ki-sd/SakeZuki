# Jenkins와 Nginx Blue/Green 운영 런북

## 구성

PR #42의 배포 엔진과 격리 QA를 바탕으로 GitHub Actions가 이미지를 발행하고 Jenkins가 배포를 조율한다. A1-2에 앱 슬롯·MySQL·Nginx·TLS를 배치한다. A1-1과 Controller의 실측 후 Agent 위치를 결정한다. [하이브리드 CI/CD ADR](../adr/hybrid-cicd-native-arm64.md)

1. GitHub Actions `verify.yml`은 기존 PR 및 main 검증을 실행한다. PR에서는 표준 ARM64 Runner로 이미지를 빌드하고 격리 HTTP·HTTPS를 확인한다. Windows와 Ubuntu 필수 검증이 모두 성공한 정확한 main push에서만 승인된 환경으로 발행한다.
2. Jenkins는 최신 main과 일치하는 발행 매니페스트의 검증을 마친 뒤 배포된 SHA를 확인한다. 이미 활성인 SHA는 건너뛴다. OCI는 두 이미지의 digest와 OCI revision label을 확인한다.
3. 공개 포트는 공용 Nginx에만 남긴다. 기존 Compose 네트워크의 `mysql` 별칭은 그대로 사용한다. 슬롯마다 내부 Backend와 Frontend가 한 쌍이며, 슬롯 프로젝트에는 DB·볼륨이나 공용 Nginx가 없다.
4. OCI에서 잠금, 자원 및 변경 불가 조건을 확인하고 비활성 슬롯에 이미지를 내려받는다. Nginx 네트워크를 통해 Backend DB readiness, 공개 카탈로그와 Frontend HTML을 확인한다. 단일 Nginx include에 두 upstream과 릴리스 표식을 함께 기록하고 `nginx -t` 후 graceful reload한다. 루프백 TLS와 공개 HTTPS 모두에서 표식, 카탈로그, readiness, HTML을 확인한다.
5. 새 상태는 디스크에 원자적으로 기록한다. 이전 Nginx worker의 PID와 시작 시각이 사라진 후 기존 슬롯을 정지한다. 제한 시간 내에 drain되지 않으면 두 슬롯을 보존하고 다음 점검에서 확인한다. 후속 HTTPS 오류는 이전 슬롯으로 즉시 되돌리고 동일한 경로로 검증한다. 프로세스 종료 후 `recover`는 미완료 전환을 취소한다. 상태와 실제 라우팅이 알려진 두 값에서 벗어나면 컨테이너를 건드리지 않는다.

SSH 접속은 핀으로 고정한 서버 키를 검증한다. Job에서는 동시 배포를 직렬화하고 OCI에서는 프로세스 잠금과 Git `main` first-parent 순번을 사용한다. 자동 전환이 완료되면 최신 순번을 커밋하며, 수동 롤백으로도 낮아지지 않는다. `main`의 강제 갱신은 운영 브랜치 보호로 금지한다.

## 인증, 추천, 백그라운드 작업

- API 체인은 `STATELESS`이며 서명된 Bearer JWT와 DB의 활성 회원 상태를 사용한다. 기존 두 슬롯은 동일한 `JWT_SECRET`, OAuth 등록, 쿠키·도메인 설정을 사용한다. Refresh Token 원문은 `HttpOnly`, `Secure`, `SameSite=Lax`, `Path=/api/auth` 쿠키에 있고 MySQL에는 해시와 회전/폐기 상태가 있다. 로그아웃은 Refresh Token 계열을 폐기한다. 이미 발급한 Access Token은 기존 15분 검증 계약을 따르며, 프런트는 로그아웃 시 보유 토큰을 제거한다.
- OAuth 체인은 `IF_REQUIRED`이고 기본 Spring Security AuthorizationRequest 저장소는 `HttpSession`에 state와 nonce 검증용 요청을 저장한다. 로그인 후 발급 전의 소셜 상태 및 `/api/auth/*`의 CSRF 토큰 역시 세션에 있다. 두 슬롯에서는 Spring Session JDBC가 이를 기존 MySQL에 공유하며, 로그인 세션 쿠키는 `JSESSIONID`, host-only, `Path=/`, `HttpOnly`, `Secure`, `SameSite=Lax`, 기본 10분을 사용한다. 쿠키 ID별 DB 락으로 인증 요청을 직렬화하고, 유효한 OAuth state의 해시를 DB에서 한 번만 소비한 뒤 토큰 교환을 요청한다. 잠금을 얻거나 DB에서 상태를 읽을 수 없으면 요청은 실패한다.
- V20 회원 식별 스키마 및 인증 계약은 활성 슬롯과 후보 슬롯에서 모두 필요하다. V19 바이너리를 자동 전환·롤백 대상으로 삼지 않는다. 두 슬롯은 공유 backend.env를 사용하고 Secret 교체 후에는 양 슬롯 컨테이너를 재생성한 뒤 적용 상태를 확인한다. 공개 readiness에 Secret 원문이나 해시를 싣지 않는다. 슬롯별 환경 파일이나 다중 서버 전개 시에는 비공개 사전점검을 별도로 검토한다. [V20 및 Secret 절차](../development/AUTH-NEXT-03A_MEMBER_IDENTITY.md)
- Redis는 추가하지 않는다. JDBC는 기존 DB를 사용하고 추가 메모리·네트워크 서비스가 필요 없다. 세션 속성은 서버에서 생성하며 Java 역직렬화에 범위 및 허용 클래스 제한을 둔다. `SocialLoginState`와 `SocialSignupDTO`는 첫 슬롯 배포본의 Java 직렬화 UID를 명시한다. UID가 같아도 필드 타입·의미 및 중첩 클래스나 Spring Security 버전이 달라지면 두 버전이 같은 세션을 읽지 못할 수 있다. 슬롯을 교차 운영하기 전에 두 방향을 검증한다. 레거시 JVM 메모리에 남은 일회성 OAuth·CSRF 흐름은 최초 전환 시 다시 시작해야 할 수 있다. JWT와 DB Refresh 계열을 유지하려면 서명키와 동일 도메인을 유지한다.
- 기존 Gemini 보호는 JVM당 1회 동시 호출, UTC 당일 시도 한도, 실패도 시도 소비 방식이었다. 슬롯 프로필에서는 공유 MySQL named lock과 날짜별 행의 원자 갱신으로 양쪽의 합산 한도를 적용한다. 캐시 재조회는 한도를 소비하지 않는다. DB 오류는 외부 호출 전에 실패한다. 연결 종료 시 MySQL이 잠금을 반환한다. 공급자가 이미 수락한 호출은 JVM 종료나 연결 손실로 취소된다고 가정할 수 없다. 추천 캐시, 요청 멱등성, 차감·환불은 기존 MySQL 계약을 유지한다. UTC 당일 기존 로컬 카운터를 복원할 수 없으므로 첫 전환의 남은 한도를 운영자가 확인한다.
- 만료 및 크레딧 정리 작업은 DB 상태 조건과 트랜잭션을 따르고, 이미지 승인 Worker는 DB claim/lease와 작업 세대로 중복 처리를 제어한다. 두 JVM의 부하가 잠시 중첩될 수 있다. 최초 전환 전 워커 활성 플래그와 처리 중 작업을 점검한다. 재시도와 lease 복구는 [UGC 운영 런북](UGC_ROLLOUT_RUNBOOK.md)을 따른다.

## 최초 구축과 승인 경계

### Controller와 Agent

- 기존 Job과 별도로 SakeZuki Pipeline from SCM을 생성한다. 저장소는 `ki-sd/SakeZuki`, 브랜치는 `*/main`, Script Path는 `Jenkinsfile`로 설정한다. shallow checkout을 해제한다. Controller의 이 Job에는 executor를 배정하지 않는다. Pipeline Declarative, Git, Credentials Binding 및 SSH Credentials 플러그인의 설치 여부와 Jenkins LTS 호환성을 Plugin Manager에서 확인한다. 운영 접속 전에 별도 Job에서 Jenkinsfile 검증기를 실행한다.
- 전용 노드 라벨은 `sakezuki-deploy-agent`다. Jenkins LTS 호환 Java, Git, Bash, Python 3.10+, OpenSSH Client와 HTTPS API 접근을 준비한다. [전용 Agent 설치 스크립트](../../scripts/setup-jenkins-deploy-agent.sh)는 Docker 권한이 없는 별도 계정과 root 전용 inbound secret 파일을 사용한다. Remoting의 파일 시크릿 지원과 systemd `LoadCredential`을 확인한다. 설치 후 노드와 권한을 검토하고 승인된 점검 시간대에 전용 unit만 시작한다. [기존 EC2 스크립트](../../scripts/setup-jenkins.sh)는 이전 구성의 기록이다.
- Job의 `sakezuki-github-verify`는 저장소 Contents/Actions 읽기 권한을 사용한다. `sakezuki-oci-deploy-key`와 `sakezuki-oci-known-hosts`는 전용 제한 SSH 계정과 확인된 서버 키용이다. OCI의 GHCR 읽기 권한은 별도로 설정한다. Controller에서 이 작업을 직접 실행하거나 개인 SSH 키를 재사용하지 않는다.
- 최초 구축 전에는 `SAKEZUKI_PUBLISH_ENABLED`와 Jenkins Job의 `SAKEZUKI_DEPLOY_ENABLED`를 비워 둔다. 독립 QA와 발행 승인 후 GitHub에서 `sakezuki-release` 환경을 보호하고 main만 허용한다. 기존 패키지 공개 범위는 유지하고 해당 워크플로의 쓰기 접근을 확인한 뒤 발행 변수를 활성화한다. 공개 브라우저 지도 키가 필요하면 GitHub 변수 `NEXT_PUBLIC_GOOGLE_MAPS_API_KEY`를 사용한다. 운영 서버 키나 DB 인증정보는 런타임에서만 주입한다.
- 이미지 태그에는 SHA·Run ID·Attempt를 포함한다. 매니페스트 Artifact는 실행 시도별로 14일 보관한다. Jenkins는 성공 Job과 Artifact의 실행·브랜치·SHA·체크섬 및 매니페스트의 경로·digest·revision·Flyway tree·순번을 검증한다. 발행 실패·부분 성공·만료·삭제·중복 또는 실행 시도 불일치 시 배포를 보류한다. 재실행 시 **모든 Job 재실행**을 사용한다. 이전 시도의 성공 Job이나 Artifact가 다음 시도의 발행을 승인하지 않는다.

### OCI 사전점검 및 레거시에서 첫 전환

1. 변경 승인을 받고 점검 시간대를 정한다. [기존 백업·복구 런북](UGC_BACKUP_RECOVERY_RUNBOOK.md)으로 복원이 검증된 백업을 준비하고 운영 Flyway 적용 버전, Compose 프로젝트명, MySQL 볼륨, 네트워크 `mysql` 별칭, TLS 인증서 및 기존 컨테이너 이미지 ID를 기록한다. 후보 슬롯은 Backend 1,200 MiB와 Frontend 384 MiB로 제한하며 Backend JVM 최대 힙 비율은 60%다. 공용 MySQL·Nginx와 호스트 리소스 여유는 별도로 확보한다. [설정 상한과 배포 전 여유 공간 기준](OCI_A1_PREFLIGHT.md#bluegreen-리소스-검토)을 실제 OCI 자원 사용량과 대조한다.
2. 검증 SHA에 해당하는 배포 번들의 `release.py`, `slot.yaml`, `receive.sh`를 root 소유로 `/opt/sakezuki-release`에 설치한다. `/var/lib/sakezuki-release` 아래 `proxy/`와 설정을 준비한다. `config.example.json`을 참고하여 실제 호스트, 네트워크, Nginx 컨테이너명과 root 전용 Backend env 파일을 지정한다. 로컬 Docker Unix socket을 사용한다. 운영자가 공유 상태 테이블과 권한을 검토한 뒤 아래 공유 스키마 절차를 수행한다.
3. 전용 SSH 계정은 Docker 그룹에 넣지 않는다. 별도 `authorized_keys` 키에 `restrict,command="/opt/sakezuki-release/receive.sh"`를 설정한다. sudoers는 정확히 `/opt/sakezuki-release/release.py deploy` 및 `/opt/sakezuki-release/release.py check`만 root로 허용하고 `visudo -c`로 검증한다. 배포 스크립트·Compose·설정 디렉터리는 해당 계정 쓰기를 금지한다. Docker socket, 임의 sudo, 상호작용 셸 및 포트 포워딩 접근을 부여하지 않는다.
4. 발행 승인 후 최신 main의 GitHub 성공 실행에서 `python3 deploy/blue-green/github_gate.py "$(git rev-parse HEAD)" > sakezuki-release.json`으로 최초 배포 입력을 확보한다. 이 명령은 전체 Git 이력과 읽기 전용 GitHub 토큰을 사용한다. 생성된 `sakezuki-release.json`을 운영자에게 전달하고 Flyway tree가 승인된 기준선과 같은지 확인한다. 기존 Compose와 Nginx는 유지한 상태에서 `sudo /opt/sakezuki-release/release.py seed < release.json`으로 Blue를 내부에 기동한다. `prepare_proxy.py <승인된 저장소> <새 템플릿 경로>`로 HTTPS 템플릿을 생성한다. 원래 템플릿·정책·인증서를 보관하고 별도 Nginx 검증으로 인증서 읽기, named upstream과 정적 에셋을 확인한다.
5. 기존과 같은 Compose 프로젝트명과 env 설정을 사용한다. `SAKEZUKI_PROXY_DIR`에 준비한 `proxy/`, `SAKEZUKI_PROXY_TEMPLATE`에 생성한 템플릿 절대 경로를 설정한다. 기존 `docker-compose.yaml`, `compose.https.yaml`, 필요한 승인된 운영 override 뒤에 `proxy.override.yaml`을 적용하여 `docker compose ... config --quiet` 후 `up -d --no-deps nginx`로 **Nginx만** 재생성한다. Compose v2.24.4 이상에서 `!reset` 병합을 확인한다. `release.py status`와 외부 HTTPS를 확인한 뒤 레거시 Backend/Frontend만 정지한다. 동일 인증서·도메인을 사용한다. 최초 프록시 재생성 중 연결이 짧게 끊길 수 있다.
6. 최초 전환 실패 시 레거시 두 컨테이너를 유지하고 원래 Compose 파일 세트로 Nginx만 다시 생성한다. 레거시 정지 이후에는 원래 앱 두 컨테이너를 시작해 readiness를 확인한 후 되돌린다. MySQL과 볼륨을 대상으로 `down`, `--remove-orphans`, 볼륨 정리를 사용하지 않는다. Seed 도중 중단됐다면 Nginx가 여전히 레거시인지 확인한 뒤, Blue의 리소스와 남은 초기화 파일을 검토하고 초기화 절차를 재개한다.

### 공유 스키마 설치와 재실행

승인된 저장소 체크아웃에서 MySQL 8.4 클라이언트의 보호된 로그인 프로필을 사용한다. 대상 기존 앱 DB와 승인된 스키마 관리자 계정은 실행 전에 확인한다. 초기 설치에는 누락된 테이블을 생성할 권한과 참조 테이블의 `REFERENCES` 권한이 필요하다. 슬롯 계정에는 공유 테이블 DML 및 Flyway 이력 조회 권한을 부여한다.

```bash
python3 deploy/blue-green/apply_shared_schema.py --login-path "$SCHEMA_ADMIN_LOGIN" --database "$SAKEZUKI_DATABASE"
python3 deploy/blue-green/apply_shared_schema.py --verify-only --login-path "$RUNTIME_LOGIN" --database "$SAKEZUKI_DATABASE"
```

설치 도구는 기존 테이블의 컬럼, 타입, 기본값, 인덱스와 제약조건을 먼저 비교한다. 전체가 정상이면 DDL 없이 성공하고 일부가 없으면 해당 테이블을 추가한다. MySQL DDL은 문장마다 암묵적으로 커밋되므로 중단 시 완료된 테이블이 남을 수 있다. 오류를 해소하고 같은 명령을 재실행한다. 기존 테이블의 인덱스 누락 또는 구조 불일치는 자동 적용을 차단한다. 이전 설치가 테이블 생성과 별도 인덱스 생성 사이에 중단된 경우에도 같은 차단이 적용된다. 출력에 표시된 차이를 승인된 유지보수 절차로 먼저 교정한다. 설치 도구는 기존 테이블이나 데이터를 삭제하거나 다시 만들지 않는다.

신규 슬롯의 readiness는 같은 읽기 전용 구조 검사를 사용한다. Nginx 전환 전 503이 지속되면 기존 활성 슬롯을 유지한다. 테스트와 운영 점검에서 Flyway 이력, 대상 DB, 공유 스키마, 런타임 계정 권한을 차례로 확인한다.

## 정상 배포, 복구, 정리

개인화 추천은 공용 생성 캐시를 그대로 사용하며 추가 스키마 작업이 없다. 두 슬롯의 Backend env에서 `RECOMMEND_PERSONALIZATION_ENABLED`를 기본 `false`로 유지한다. 운영 검증과 승인 뒤에만 활성화하며, 해제 시 새 추천은 기본 순서를 사용하고 취향과 기록은 보존된다. [AUTH-NEXT-09 운영 조건](../development/AUTH-NEXT-09_PERSONALIZED_RECOMMENDATION.md)

- Jenkins는 매니페스트를 받은 뒤 제한 SSH 상태 조회와 배포 직전에 최신 main 및 발행 결과를 다시 확인한다. 이미 활성인 SHA면 배포 요청을 생략한다. 최초 시드와 배포 승인을 받은 뒤 Job의 `SAKEZUKI_DEPLOY_ENABLED=true`와 전용 노드의 `SAKEZUKI_OCI_HOST`를 설정한다. 운영 로그에는 릴리스·단계·성공 여부를 남기고 인증 및 접속 비밀값은 기록하지 않는다.
- `sudo /opt/sakezuki-release/release.py status`로 디스크와 실제 Nginx를 대조한다. 강제 종료나 연결 중단 이후 `recover`는 인식 가능한 미완료 전환을 정리한다. `rollback`은 보존된 이전 로컬 digest를 기동하고 똑같은 readiness, HTTPS, drain 절차를 거친다. 롤백 후 같은 오래된 자동 배포 작업은 차단된다. 표식 불명, 롤백 실패 또는 drain 보류 시 두 슬롯을 유지한다. 확인은 Nginx 표식, `nginx -t`, 상태 JSON, 슬롯 컨테이너 상태를 조합해 수행한다.
- Flyway는 슬롯 시작 시 적용 이력만 검증한다. 자동 전환은 마이그레이션 디렉터리 Git tree 변경을 전부 차단한다. 변경이 필요한 경우 먼저 추가와 이중 호환을 검토해 승인된 유지보수에서 expand 스키마를 적용한다. 양쪽 버전으로 호환성을 검증한 뒤 새 기준선을 운영자가 설정한다. 삭제 및 비호환 변경은 이전 슬롯이 필요 없는 별도 contract 작업으로 진행한다. 애플리케이션 롤백은 DB를 역마이그레이션하지 않는다.
- Next의 `/_next/static/` 해시 파일은 전환 전 공용 정적 디렉터리에 추가한다. 같은 경로의 바이트가 다르면 새 슬롯 배포를 막는다. 이전 브라우저가 로드할 코드와 API 계약은 검증 대상이다. 지속적인 저장 공간 관리를 위해 승인된 유예 기간 후 활성 및 롤백 이미지 파일과 현재 접근 기록을 대조하고, 참조가 사라진 해시·이미지만 명시적으로 정리한다. 자동 전역 prune을 실행하지 않는다.
- 전용 Deploy Job 부팅, OCI 최초 전환, TLS 경로, 배포 중 A1-2 부하 실측 및 백업 복구는 운영 승인 이후의 검증이다. 단일 호스트, 공용 DB·Nginx 장애나 무한 연결은 슬롯 전환으로 해결되지 않는다.

## 독립 QA

발행과 CD 게이트는 `python3 -B deploy/blue-green/test_hybrid_release.py`로 검증한다. 실제 GHCR 발행 및 운영 Agent를 통한 Artifact 전달은 별도 승인 후 확인한다.

Cloud에서 `source /workspace/sakezuki-dev/activate.sh` 후 `python3 -B deploy/blue-green/test_release.py`, `python3 -B deploy/blue-green/test_nginx_slots.py`, `(cd backend && bash ./gradlew bootJar)`, `python3 -B deploy/blue-green/test_auth_slots.py`를 실행한다. 공유 세션의 이전 바이트 형식은 `(cd backend && bash ./gradlew test --tests "*SharedSessionSerializationTests")`로 확인한다. 기존 통합·브라우저 검증은 `python3 scripts/test_auth_integration.py --e2e`를 이용한다. 계정, MySQL, HTTPS 인증서, OAuth 발급자 및 테스트 데이터는 격리용이다. QA를 시작하기 전에 head SHA를 확인하고 실패 주입 유형, 상태 파일, HTTP 샘플 수/오류/중앙값/p95/최댓값 및 정리 결과를 해당 SHA에 기록한다. [독립 검토 지침](../qa/README.md)

검토 시 실제 OCI 디스크 및 JVM 여유, ARM64 빌드·기동, 프록시 전환/롤백, 로그인·OAuth·기존 정적 파일과 운영 API 호환성, Worker claim 회복 및 Gemini 호출 잠금의 장애 경계를 중점 확인한다. 운영 SSH, R2, Google 및 Gemini에는 테스트 중 접근하지 않는다.


### Antigravity 독립 QA 기준

기준 HEAD는 `af8e8ced912b53baef5bdf10a2a2a31c94aa0a7e`다. 사용자 제공 독립 결과는 배포 회귀 9/9, Nginx 및 자동·수동 롤백, SIGKILL 복구, 이전 자산·공유 볼륨, Backend bootJar, 두 슬롯 인증, MySQL 사용량 제한과 연결 중단 후 잠금 회복을 통과했다. HTTP 607/607, 실패 0건, 중앙값 11.7ms, p95 23.6ms, 최대 46.8ms였다. P0–P2는 0건이며 P3 두 건은 직렬화 UID와 공유 스키마 재실행이었다. 이 결과와 성능 수치는 해당 HEAD의 기록이다. ARM64 실기와 운영 전환은 독립 QA 범위에 포함되지 않았다.

## V21에서 V22로 수동 전환

V21은 CREDIT_ACCOUNT만 변경할 수 있어 V22 지급분과 불일치를 만들 수 있다. V22 readiness는 새 지급분·귀속·사용량·기준점 스키마를 확인한다. `creditContract`에 v22, Asia/Seoul, 최초 지급량·유효 초·일일 한도·기존 최초 지급량을 표시한다. 전환은 활성·후보의 가입, OAuth, 회원 식별, 온보딩, 크레딧 계약 모두의 일치를 요구한다. 자동 배포 및 롤백에서 V21과 V22의 혼용을 차단하며 Flyway tree 변경은 수동 승인 절차를 따른다.

1. 운영 변경 승인을 받은 뒤 격리 복원과 미완료 추천을 포함한 리허설을 수행한다. 쓰기 차단과 검증된 전환 직전 백업을 준비한다. V21 두 슬롯과 예약·환불 스케줄러를 정지하고 활성 연결이 남아 있는지 확인한다.
2. 유지보수 창에서 잔액, INITIAL, 진행 중 예약의 `RESERVE` 대응 여부, DEMO 데이터를 조사한다. 기존 정상 예약은 V22 이행에서 기존 지급분에 귀속되므로 미완료 요청을 일괄 실패 처리할 필요가 없다. 불일치는 승인된 진단·복구 절차에서 개별 확인한다.
3. 승인된 마이그레이션 계정으로 V22를 적용하고 Flyway 검증, 기존 데이터 및 예약 귀속, 잔액 대사를 확인한다. 적용 후 두 슬롯을 동일한 V22 정책으로 준비하고 readiness와 합성 트래픽을 검증한다. 새 기준선은 운영자가 설정한다. 그 뒤 호환되는 슬롯에만 트래픽을 연다.
4. 중간 DDL 실패 시 쓰기를 계속 차단하고 적용된 테이블·컬럼·제약·Flyway 이력을 조사한다. MySQL DDL은 부분 적용될 수 있다. Flyway repair는 DDL을 복원하지 않는다. 변경 창 이전 백업으로 복구하거나 별도 승인된 전진 복구 계획을 적용하고 재검증한다. V22 트래픽을 받은 뒤 V21 바이너리만 복구하는 방식은 사용하지 않는다.

[크레딧 대사와 테스트 계약](../development/AUTH-NEXT-05_CREDIT_LIFECYCLE.md)

## V22에서 V23으로 수동 전환

V23은 검증 시도 및 회원별 속도 제한 테이블을 추가한다. readiness의 `verificationContract`는 V23, 검증·지급 활성화, 공개 Site Key, hostname/action, 시도 수명, 타임아웃과 회원별 제한 정책을 결합한다. 전환·롤백은 기존 가입·OAuth·식별·온보딩·크레딧 계약과 V23 계약이 모두 일치해야 한다. Secret의 원문과 해시는 공개 readiness에 포함하지 않는다.

1. 별도 승인된 유지보수 창에서 신규 가입 및 지급 플래그가 비활성인지 확인한다. 쓰기 진입을 닫고 작업을 배수한 뒤 V22 백업과 복구를 확인한다.
2. 마이그레이션 권한으로 V23을 수동 적용한다. Flyway validate, 회원·잔액·원장·추천 예약·온보딩 증적 보존 및 대사를 확인하고 양 슬롯을 같은 V23 설정으로 준비한다. V22와 V23을 섞어 매끄럽게 전환하는 대신 기존 절차대로 새 기준선을 설정한다.
3. 양 슬롯은 동일한 접근 제한된 `SAKEZUKI_BACKEND_ENV` 파일을 사용한다. Secret은 Jenkins Credential 및 운영 파일로 서버에만 주입하며 Site Key는 같은 파일에서 서버를 통해 위젯에 전달한다. Secret 교체 시 양 슬롯을 배수하고 검증·지급을 잠근 뒤 동일한 Secret으로 두 슬롯을 교체한다. 활성·후보 컨테이너에서 값의 일치는 승인된 비공개 사전 점검에서 확인하고 값·해시는 출력하지 않는다.
4. 운영 트래픽 재개 전 ARM64 이미지의 기동과 준비 상태, 기존 로그인·카탈로그, CPU·RAM·디스크 실측을 확인한다. 실제 Turnstile hostname·위젯과 OAuth 콜백은 승인된 환경에서 따로 검증한다. 검증·가입·최초 지급 플래그 활성화에는 별도 승인이 필요하다. [상태 및 QA](../development/AUTH-NEXT-06_TURNSTILE.md)

## V23에서 V24로 수동 전환

V24는 재인증·계정 작업 intent, 회원별 제한과 감사 테이블을 추가한다. readiness의 `accountSecurityContract`는 V24와 계정 변경·해제·Google 재인증 플래그의 일치를 확인한다. V23과 V24를 함께 활성 슬롯으로 사용하지 않는다. 기존 수동 스키마 변경 순서에서 쓰기를 배수하고 백업·복구와 기존 회원·연결·원장 보존을 확인한 뒤 기준선을 교체한다.

운영 플래그는 기본 비활성이다. 승인된 Google 및 NAVER 콘솔에서 별도 계정 변경 콜백을 등록하고, Google 서명 `auth_time` 지원과 실제 보안 강도를 확인한다. 해제 활성화에는 AUTH-NEXT-08의 세션 폐기 정책 승인이 필요하다. Oracle Support는 비용 정책에 회신했다. 실제 CI/CD 구축은 ARM64 이미지·운영 자원 실측, DB 복구와 비밀 관리 준비를 확인한 뒤 진행한다. [계정 보안과 독립 QA](../development/AUTH-NEXT-07_ACCOUNT_SECURITY.md)

## V24에서 V25로 수동 전환

V25는 기존 family와 Refresh 해시를 보존하고 출처 불명 기본값으로 메타데이터를 추가한다. 새 슬롯은 DB에서 회원과 family가 활성인지 확인하는 `auth-next-08:v25:family-required` 계약을 광고한다. V24 이하 슬롯에는 폐기된 JWT가 여전히 유효할 수 있으므로 운영 트래픽과 롤백 후보에서 배제한다.

1. 승인된 점검 시간대에 새 쓰기 유입을 막고 기존 슬롯을 배수한다. DB 백업 복구를 확인하고 회원·연결·세션·크레딧 데이터를 대사한다.
2. 격리 사전점검에서 V24→V25를 재현한다. 운영에서는 승인된 마이그레이션 계정으로 V25를 적용하고 `AUTH_TOKEN_FAMILY` 메타데이터·인덱스와 `ACCOUNT_SECURITY_AUDIT.session_id`를 확인한다. MySQL DDL이 부분 실행되면 실제 객체와 Flyway 기록을 대조한다. `flyway repair`는 실행된 DDL을 되돌리지 않는다. 복구 또는 검토된 정합화 후에만 다시 진행한다.
3. 두 슬롯을 같은 V25 보안 계약과 운영 플래그로 기동한다. 구 JWT는 유효한 Refresh 쿠키로 새 토큰을 발급받으며, 갱신이 불가능한 경우 재로그인한다. 교차 슬롯에서 폐기 후 인증이 거부되는지 확인하고 호환 롤백 기준선을 확보한 뒤 트래픽을 재개한다.
4. 운영 계정 연결·해제, 보존 기간, 요청 제한 및 OCI 실측은 각각 별도의 승인 절차를 따른다. [세션 관리 및 QA](../development/AUTH-NEXT-08_SESSION_MANAGEMENT.md)
