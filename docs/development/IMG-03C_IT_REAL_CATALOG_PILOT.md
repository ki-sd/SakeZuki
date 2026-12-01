# IMG-03C-IT 실제 카탈로그 이미지 파일럿 준비

2026-12-01 확인 기준 `main`은 `74a1b9cc1ed3fb793eabfa6646ab3729d1259d18`이다. [PR #28](https://github.com/ki-sd/SakeZuki/pull/28)은 `023aa0490b74a20b2b22ab60bcbc97a6d14beca2`, [PR #31](https://github.com/ki-sd/SakeZuki/pull/31)은 현재 기준과 동일한 커밋으로 병합됐다. 사용자는 세 버킷의 Public Development URL 비활성 및 Custom Domains 미연결을 확인했다. 이전 역할 검증은 GET 28·PUT 17·DELETE 6, 8,139바이트, `cleanup_pending=0`이다. [역할 버킷 실측](IMG-03C_IT_R2_ROLE_PREFLIGHT.md)

## 현재 상태

**CONDITIONAL.** Cloud의 격리 DB, 전용 역할, JDBC TLS와 DB 기반 후보 20건 검증까지 완료했다. Windows PC에는 Docker와 MySQL 서버 설치가 필요 없다. 원본 이용·접근 근거 확인과 실제 파일럿 실행 승인이 남아 있다. 과거 Windows 환경에서는 원본 DNS 조회가 실패했다. 이번에는 원본 및 R2에 요청하지 않았다.

| 우선순위 | 환경 | 사용 가능 범위 |
| --- | --- | --- |
| 1 | Codex Cloud | MySQL 8.4.13, Flyway V1-V16, 전용 역할·TLS·dry-run을 실제 검증했다. Cloud 안에서 접속하는 DB는 loopback만 사용한다. 관리형 SSH 포털이 확인됐다. Windows 클라이언트에서의 포워딩 실기는 남아 있다. 적용된 Cloud 제한 정책에는 원본과 R2의 명시적 허용 규칙이 없어 실제 Worker의 접근을 전제로 삼지 않는다. |
| 2 | 기존 OCI | ARM64·Docker 기반 내부 기동 이력이 있다. 별도 loopback 컨테이너와 SSH 터널을 사용할 후보이며 이번에는 접속하지 않았다. 현재 CPU·메모리·디스크, 서비스·MySQL 상태, 격리 컨테이너, 터널 및 인증서 연결은 미확인이다. 가용성이 확인된 Cloud를 먼저 사용한다. |
| 3 | 기존 CI | 기존 격리 MySQL 하네스는 회귀 검증과 시드 재현에 적합하다. GitHub Actions의 작업 종료 뒤 컨테이너와 세션이 지속된다는 근거가 없어 Local Worker의 DB로 잡지 않는다. |

권장 구조는 Cloud의 격리 DB와 Cloud에서 생성한 계획을 사용하고, 실제 파일럿 승인 후 필요한 경우 Windows의 Local Codex에서 Java Worker를 실행하는 방식이다. Windows에서 쓰는 DB 연결은 SSH로 전달하고 원본 접근과 R2 자격증명 입력은 Local Codex에서 검토한다. 이 구조는 별도 서버 설치나 신규 유료 인프라를 요구하지 않는다.

OCI를 선택해야 할 때는 승인된 SSH 세션에서 `uptime`, `free -h`, `df -h`, `docker stats --no-stream`, 기존 컨테이너 health 및 listen 포트를 먼저 확인한다. 승인된 별도 프로젝트·스키마·임시 볼륨과 loopback 포트를 사용하고, Windows가 접속할 터널 주소가 인증서 SAN과 일치하는지 JDBC로 확인한다. 운영 MySQL·볼륨·환경 파일은 파일럿 입력으로 사용하지 않는다. [OCI 현재 상태](PROJECT_STATE.md) · [배포 구성](../oci-public-deployment.md)

원본 사이트의 사진 이용 근거는 별도로 확인한다. 기존 공개 안내와 접근 성공 기록에서 자동 조회, 복제·변환 및 Private R2 저장에 대한 허용 범위를 확인하지 못했다. [출처 조사](IMG-SOURCE_GUIDE_IMAGE_RECOVERY.md) · [사이트 문의](https://sake-guide.com/ja/contact)

## 사전 후보 20건

최신 `main`과 동일한 V2 Git blob `fd3cd9609c568fe3b86d7c837841e143ac7ca66e`에서 10,337개 행과 레거시 이미지 URL 4,037개를 확인했다. 이전 표본 19건에 다른 양조장의 기존 PNG 경로 1건(`source_id=7891`)을 더했다. 내부 `SAKE.no`는 CLI 범위에 쓰고 `source_id`는 URL에 쓴다. 이 목록의 20쌍을 기존 Java `GuideImageUrls`와 대조했다. 앞선 독립 조사에서 이전 표본은 WebP 400×600으로 관찰됐다. 이번 요청에서 실제 포맷과 크기는 아직 측정하지 않았다. [독립 표본](IMG-03C-2A_WEBP_INPUT_COMPATIBILITY.md)

각 행에 대해 선호 주소는 `https://sake-guide.com/img/w=800/products/{source_id}/{filename}`, 제한적 대체 주소는 `https://sake-guide.com/img/w=400/products/{source_id}/{filename}`이다. DB 기반 계획으로 현재 출처 행, 검수 상태와 기존 관리 이미지 연결을 확인한 뒤 범위를 확정한다.

| SAKE.no | source_id | 파일명 |
| ---: | ---: | --- |
| 1 | 17116 | `d2026012337arur095140925498.jpg` |
| 83 | 17060 | `d20250227e4s8ew152413135697.jpg` |
| 548 | 4326 | `d20240628122mie122525369880.jpg` |
| 557 | 3664 | `d20230919b6hz7p181200112030.jpg` |
| 1114 | 5681 | `d20230919mfj8b6181328882089.jpg` |
| 1179 | 5934 | `d20230919116zqt181344031317.jpg` |
| 1447 | 8919 | `d20231101ee9vlz000646285164.jpg` |
| 2717 | 16610 | `d20231218idn4kl232005465505.jpg` |
| 2959 | 6917 | `d20230615dnlg7k214605697583.jpg` |
| 4508 | 4 | `d20231101xvre1l000445002434.jpg` |
| 4519 | 2914 | `d20231101iqpupl000426785678.jpg` |
| 7159 | 7287 | `d20230626sl2l58215412500682.jpg` |
| 7235 | 5746 | `d20230531zltsab211701427137.jpg` |
| 7412 | 1481 | `d20230317xpd52g192707752668.jpg` |
| 7666 | 7583 | `d20220121kdv42m160020661634.png` |
| 7690 | 7891 | `d20211208qhjrsh181702963713.png` |
| 7715 | 16449 | `d20220204y34cj9082504117438.png` |
| 7908 | 1029 | `d20211207zfkc62222204144741.png` |
| 7981 | 217 | `d20220202lcdzri230317024908.png` |
| 7990 | 346 | `d202202046ijp6z083953635220.png` |

## 격리 DB와 파일럿 계획 확정

Cloud Linux에서 저장소 루트로 이동하고 Java 21 환경을 활성화한 뒤 실행한다. 기존 [격리 MySQL 구성](../../compose.auth-test.yaml)의 MySQL 8.4·loopback·tmpfs 방식을 사용한다. 아래 준비 스크립트에는 승인, enqueue, Worker 실행 단계가 없다.

```bash
source /workspace/sakezuki-dev/activate.sh
python3 scripts/prepare_catalog_image_pilot.py /workspace/scratch/img03c-pilot-NEXT --port 3387
```

위 명령은 새 비공개 경로와 빈 loopback 포트를 사용할 때만 실행한다. 이미 준비된 파일럿은 아래 상태 경로를 재사용한다. Cloud 컨테이너는 종료 시 tmpfs의 DB 상태를 잃는다. 다시 준비하면 실행 UUID·계획 SHA·파일 SHA가 달라지므로 새 계획을 승인 증거와 대조한다.

- V1-V16을 전용 스키마 계정으로 적용하고 Flyway validate를 통과했다. 시드 10,337건, 기존 URL 4,037건이다. 읽기 전용 인벤토리, 승인자, Worker와 Backend 런타임 역할을 분리했다. 인벤토리·승인자·Worker의 권한 밖 SELECT는 MySQL 1142로 거부됐다.
- 세션 전용 CA와 IP SAN `127.0.0.1`을 가진 MySQL 인증서를 사용했다. `require_secure_transport=ON`에서 네 역할 모두 Connector/J `VERIFY_IDENTITY`와 `TLS_AES_256_GCM_SHA384`로 연결했다. `localhost` SAN 불일치와 신뢰되지 않은 CA 접속은 거부됐다. 인벤토리에도 `IMG03C_INVENTORY_SSL_MODE=VERIFY_IDENTITY`를 설정해 같은 검증을 적용했다. Worker의 `PRODUCTION` 연결에서 실제 읽기 전용 `status`도 통과했다.
- Cloud 상태 경로는 `/workspace/scratch/img03c-pilot-cloud-verified`이며 적용 포트는 `127.0.0.1:3387`이다. 새 계정의 환경 파일은 개인 저장 경로에서 역할별로 관리한다. DB 작업 원장의 승인·큐 행은 각 0개다. 테스트 소유자 PK는 `1`이고, 이후 브라우저 로그인 검증용 자격증명 구성은 별도다.
- 최신 DB에서 기존 20개 `SAKE.no`, `source_id` 및 레거시 파일명을 대조했다. `catalogImageExecution verify`는 적격 후보 20건을 반환했다. CLI 출력의 `approved_candidates` 값은 계획 검증 결과다. 사용자 실행 승인과 DB 승인 원장은 별도다.

| 검증 증거 | 값 |
| --- | --- |
| 실행 UUID | `54fcb7d9-a7ee-4641-8fac-b7e94683e651` |
| 계획 SHA | `bd9c601711a30a391800d100e3a959b7b6244096a9b15a2afee429af7e1f8039` |
| 범위 SHA | `03a7c3491cbb5f0edc3135118405dbf163db040b57b9039514754737b7f38772` |
| 계획 파일 SHA-256 | `abe64fcb921e481a489cc40e82b0198031916ac49d4d300954b97d08a86c0e3a` |

### Windows에서 Cloud DB를 쓰는 경우

Codex CLI의 Cloud SSH 연결을 사용할 수 있는 Windows 클라이언트에서 관리형 SSH를 통해 포워딩한다. `<Cloud 사용자>`, `<환경 ID>`, 호스트 지문은 현재 실행 환경의 값을 확인해 사용한다.

```powershell
ssh -NT -o ExitOnForwardFailure=yes -o 'ProxyCommand=codex tcp-tunnel --environment-id %n' -L 127.0.0.1:3387:127.0.0.1:3387 '<Cloud 사용자>@<환경 ID>'
```

터널의 Windows 쪽 주소도 `127.0.0.1`로 유지한다. Cloud CA 공개 인증서를 Windows JDK 기본 신뢰 저장소의 별도 복사본에 추가한다. 파일럿 JSON은 바이트 그대로 복사해 `Get-FileHash`를 위 값과 비교한다. Worker에는 Worker DB 자격증명만 노출하고 승인자 설정은 Cloud에 둔다. 시크릿은 승인된 비밀 전달 경로에서 주입한다. Windows에서 동일 규칙으로 `VERIFY_IDENTITY`와 Worker 역할의 읽기 전용 `status`를 먼저 확인한다. 이 마지막 클라이언트 경로와 실제 외부 다운로드·저장은 이번 Cloud 준비에서 실행하지 않았다. [Connector/J 서버 인증](https://dev.mysql.com/doc/connector-j/en/connector-j-server-authentication.html)

## 실행 승인 범위 제안

- 대상은 상기 범위에서 실제 DB 계획에 적격한 최대 20건이다. 권리·접근 근거, 계획 SHA·범위 SHA, 격리 DB TLS 실측, 테스트 소유자 PK와 정리 절차를 확인한 다음 사용자에게 실행 승인을 받는다.
- Worker는 `sakezuki-images-staging` RW와 `sakezuki-images-private-delivery` RW를 사용한다. `IMAGE_DELIVERY_R2_BUCKET=sakezuki-images-delivery`는 Worker에서 역할 구분에만 쓴다. Backend 프로세스는 PRIVATE_DELIVERY RO를 별도로 사용한다. 키는 [기존 마스킹 입력 방식](IMG-03C_IT_R2_ROLE_PREFLIGHT.md)에 준해 전달한다. 기존 R2 권한 스모크는 재실행 대상에서 제외한다.
- 한 Worker, 기본 1,500ms 요청 간격, 첫 5건 후 상태 확인과 `pause`·`resume`, 이후 최대 15건을 제안한다. 첫 시도는 원본 GET 20회, 폭 대체까지 발생하면 최대 40회다. 자동 재시도 건수는 승인 상한과 따로 통제하고 실패 건에 대해 추가 Worker 실행을 승인 범위에 넣지 않는다. 401·403·410, 429·Retry-After, HTML·접근 차단, TLS 불일치, 객체 무결성 또는 역할 위반을 확인하면 다음 배치를 진행하지 않는다.
- 정상 신규 저장 20건의 Worker 논리 요청 예상치는 GET 100·PUT 40이다(STAGING 3 GET·1 PUT, PRIVATE_DELIVERY 2 GET·1 PUT씩). UI 확인과 정리 GET, SDK 재시도는 별도 집계한다. 두 버킷 각 최대 20개 키에 `asset/{uuid}/{transformVersion}/{sha256}.{jpg|png}`를 사용한다. 키는 enqueue의 고정 자산 UUID와 변환 SHA가 확정된 뒤 매니페스트에 넣는다.
- 종료 정책은 **격리 파일럿 객체 정리**를 제안한다. UI 확인 후 격리 연결을 철회하고 증거를 보존한다. 파일럿에서 생성·검증한 정확한 키만 DB 참조와 매니페스트를 대조해 각 RW 권한으로 삭제하고 미존재 GET을 확인한다. 정상 20건이면 최대 DELETE 40회와 삭제 전·후 검증 GET 최대 80회다. 다른 실행의 객체, 불명확한 성공 여부, 참조가 남은 객체는 정리 실패 목록과 함께 보류한다. 운영 DB 재연결은 별도 승인과 정합성 재검증이 필요하다.

승인 후 사용하는 기존 CLI 순서는 아래와 같다. `PRODUCTION` 모드와 `production-private` 확인값은 역할 버킷 사용과 TLS 검증을 위한 실행 계약이다. 대상 DB는 격리 DB로 유지한다. 승인·제어 명령은 승인자 환경에서, enqueue·실행·상태 조회는 Worker DB 환경에서 수행한다. `status`와 `retryable`을 배치 사이에 확인한다.

```text
catalogImageExecution --args="approve '<plan>' <scope> <owner-no> 20 allow-fallback"
catalogImageExecution --args="enqueue '<plan>' <scope>"
catalogImageExecution --args="--execute <run-uuid> 5"
catalogImageExecution --args="status <run-uuid>"
catalogImageExecution --args="pause <run-uuid>"
catalogImageExecution --args="resume <run-uuid>"
catalogImageExecution --args="--execute <run-uuid> 15"
catalogImageExecution --args="status <run-uuid>"
catalogImageExecution --args="orphans <run-uuid>"
```

## 실제 실행 후 기록

중단 전후 완료 키·자산 UUID·연결·세대와 시도 수를 대조한다. 강제 종료 테스트는 기존 격리 결과를 참고한다. 기존 인증 Chromium 구조로 격리 회원 두 명을 사용하고, `IMG03C_PRIVATE_IMAGES_ENABLED=true`인 로컬 Backend와 Frontend에서 검색 및 상세의 이미지 표시, 소유자만 GET 성공, 타 회원과 비회원 거부, `private, no-store`, 로그아웃 시 Blob 해제, 직접 R2 주소 미노출을 확인한다. 공개 링크와 `PUBLIC_WEB` 기록 증가량은 0이어야 한다.

실행 시간, 성공·실패·원본 포맷, 원본·변환 크기 및 변환 시간, 실제 HTTP/SDK 재시도, RSS·heap·DB 작업 상태를 각각 기록한다. 현재 CLI의 `processed`와 DB 완료 행만으로 외부 HTTP 또는 SDK 재시도 수를 확정할 수 없다. 파일럿 전에 비밀값을 출력하지 않는 관측 방법을 확정하고, 계측이 없는 지표는 미측정으로 표시한다. 100·500·4,037건 시간과 보관량은 파일럿의 성공률·평균 크기·처리시간을 확보한 뒤 가정과 함께 계산한다.

이번 준비 중 외부 이미지 다운로드와 변환, R2 요청과 권한 스모크 재실행은 모두 0건이다. 파일럿 Backend·Frontend 및 소유자 검증, 중단·재개, 자원 지표와 전체 이관 추정은 실행 승인 후의 범위다.
