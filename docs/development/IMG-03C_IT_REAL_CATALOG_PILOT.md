# IMG-03C-IT 실제 카탈로그 이미지 파일럿 준비

2026-12-01 확인 기준 `main`은 `74a1b9cc1ed3fb793eabfa6646ab3729d1259d18`이다. [PR #28](https://github.com/ki-sd/SakeZuki/pull/28)은 `023aa0490b74a20b2b22ab60bcbc97a6d14beca2`, [PR #31](https://github.com/ki-sd/SakeZuki/pull/31)은 현재 기준과 동일한 커밋으로 병합됐다. 사용자는 세 버킷의 Public Development URL 비활성 및 Custom Domains 미연결을 확인했다. 이전 역할 검증은 GET 28·PUT 17·DELETE 6, 8,139바이트, `cleanup_pending=0`이다. [역할 버킷 실측](IMG-03C_IT_R2_ROLE_PREFLIGHT.md)

## 현재 상태

**Cloud 내부 구성 검증 완료 · 실제 파일럿 차단.** 동일 Codex Cloud 세션에 격리 MySQL과 계획 파일이 남아 있고, 20건의 계획·범위 SHA가 이전과 일치한다. 향후 Worker, Backend, Frontend, Chromium도 같은 Cloud 세션에서 실행한다. 원본 이용·접근 근거와 실행 승인은 대기 상태다.

- MySQL 8.4.13은 `127.0.0.1:3387`에서 계속 기동 중이다. Flyway V1-V16, 전용 역할, TLS SAN 검증은 이전 준비 결과를 재사용했다. 이번에 Worker 역할의 `PRODUCTION` 읽기 전용 status를 다시 확인했다. 원장은 비어 있다.
- 같은 세션의 TLS DB에서 Spring Boot(`127.0.0.1:8387`)와 Next.js(`127.0.0.1:3087`)를 기동했다. 양쪽 HTTP 200, 목록 API의 10,337건, Chromium 156의 홈·상세 표시, 익명 개인 이미지 API 401을 확인했다. 브라우저의 비로컬 요청 13건은 전달 전에 차단했다. 스모크 앱 프로세스는 정리했고 DB는 유지했다. 권리 승인·업로드·소유자 실물 이미지 표시는 파일럿 단계다.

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

### Cloud 인터넷 및 런타임 자격증명

환경 상태 관측은 현재 세션에 적용된 제한 정책을 반환했다. `sake-guide.com`과 R2 계정 엔드포인트가 허용 목록에 없었다. 원본 홈페이지에 이미지 없는 `HEAD /`를 시도했을 때 Cloud 프록시의 CONNECT가 403이며 원본 HTTP 응답은 없었다. Worker JVM의 `InetAddress.getAllByName`도 `UnknownHostException`이었다. 현재 원본 다운로드 클라이언트는 OkHttp에서 `Proxy.NO_PROXY`와 검증한 공인 IP 고정을 사용한다. 일반 프록시의 호스트 허용만으로 Worker의 DNS와 직접 연결이 해결되는지는 확인되지 않았다. Cloud에서 승인된 직접 DNS·TLS 경로의 지원 여부를 확인하고 기존 IP 고정·호스트 검사·TLS 검증을 유지한다.

R2 래퍼는 AWS SDK v2 `UrlConnectionHttpClient`를 사용한다. 합성 자격증명과 예약된 `.test` 호스트를 쓴 로컬 프록시에서 HTTP/HTTPS JVM 프록시 설정을 함께 제공했을 때 SDK의 HTTPS CONNECT를 관측했다. 프록시는 요청을 현장에서 종료했다. 기존 `R2ImageStorageTest`의 로컬 모의 S3 테스트는 5/5 통과했다. 실제 Cloud 프록시를 통과하는 R2 SigV4 요청은 미검증이다.

채팅에서 **Edit Environment → Internet Access → Restricted**의 Allowed Domains를 편집할 수 있으면 기존 항목을 보존하고 아래 정확한 호스트만 추가한다. 채팅 편집이 없는 경우 저장된 환경 설정에서 같은 항목을 확인한다. 적용 후 관측 상태를 다시 확인한다.

| 추가할 HTTPS 호스트 | 파일럿에서 필요한 메서드 |
| --- | --- |
| `sake-guide.com` | `GET`으로 승인된 원본 다운로드. `HEAD`는 이미지 본문 없는 연결 확인에만 쓴다. |
| `<실제 32자리 계정 ID>.r2.cloudflarestorage.com` | `GET`으로 저장 검증과 Backend 전달, `PUT`으로 조건부 저장, `DELETE`로 파일럿에서 만든 정확한 키 정리. |

이 환경의 정확한 호스트 허용 규칙은 메서드에도 적용된다. 실제 R2 도메인은 기존 역할 버킷의 `*_R2_ENDPOINT`에 사용한 호스트를 확인해 입력한다. 전체 인터넷, R2 계정 전체 와일드카드, 공개 버킷 도메인은 추가하지 않는다. 현재 R2의 실제 메서드 허용과 SigV4 통과는 확인되지 않았다.

**Environment variables**에는 엔드포인트·버킷·리전처럼 공개 가능한 값만 둔다. 현재 적용된 상태에는 R2 Secret 바인딩과 outbound identity가 없다. Cloud의 도메인 대상 **Secrets**가 HTTPS 네트워크 프록시의 요청 단계 치환만 제공하는 경우, 프로세스 시작 시 `AwsBasicCredentials`로 SigV4를 서명하는 기존 Worker·Backend에 사용할 수 없다. 이 실행에는 실제 값을 JVM 프로세스에 직접 전달하는 플랫폼 지원 비밀 주입 경로가 필요하다. 해당 옵션이 제공될 때 아래 항목을 프로세스별로 바인딩하고 값이 아닌 준비 상태만 확인한다.

- Worker 프로세스에는 STAGING RW의 `IMAGE_STAGING_R2_ACCESS_KEY_ID`, `IMAGE_STAGING_R2_SECRET_ACCESS_KEY`와 PRIVATE_DELIVERY RW의 `IMAGE_PRIVATE_DELIVERY_R2_ACCESS_KEY_ID`, `IMAGE_PRIVATE_DELIVERY_R2_SECRET_ACCESS_KEY`가 필요하다.
- Backend 프로세스에는 PRIVATE_DELIVERY RO를 동일한 PRIVATE_DELIVERY 변수 이름으로 별도 주입한다. Worker와 Backend가 같은 자격증명 바인딩을 공유하지 않도록 한다.

직접 주입 경로가 제공되지 않으면 현재 구현에서 실제 Cloud 파일럿을 진행할 수 없다. 평문 환경 변수나 파일, 채팅, Git, setup 단계 파일을 통한 대체 저장은 사용하지 않는다. 원본 이용·접근 근거와 사용자 실행 승인이 확보될 때까지 외부 이미지 다운로드 및 실제 R2 읽기·쓰기·정리와 권한 검증은 실행하지 않는다.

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

중단 전후 완료 키·자산 UUID·연결·세대와 시도 수를 대조한다. 강제 종료 테스트는 기존 격리 결과를 참고한다. 기존 인증 Chromium 구조로 격리 회원 두 명을 사용하고, `IMG03C_PRIVATE_IMAGES_ENABLED=true`인 Cloud Backend와 Frontend에서 검색 및 상세의 이미지 표시, 소유자만 GET 성공, 타 회원과 비회원 거부, `private, no-store`, 로그아웃 시 Blob 해제, 직접 R2 주소 미노출을 확인한다. 공개 링크와 `PUBLIC_WEB` 기록 증가량은 0이어야 한다.

실행 시간, 성공·실패·원본 포맷, 원본·변환 크기 및 변환 시간, 실제 HTTP/SDK 재시도, RSS·heap·DB 작업 상태를 각각 기록한다. 현재 CLI의 `processed`와 DB 완료 행만으로 외부 HTTP 또는 SDK 재시도 수를 확정할 수 없다. 파일럿 전에 비밀값을 출력하지 않는 관측 방법을 확정하고, 계측이 없는 지표는 미측정으로 표시한다. 100·500·4,037건 시간과 보관량은 파일럿의 성공률·평균 크기·처리시간을 확보한 뒤 가정과 함께 계산한다.

이번 준비 중 외부 이미지 다운로드와 변환, 실제 R2 요청 및 권한 스모크 재실행은 모두 0건이다. 실물 이미지 소유자 검증, 중단·재개, 자원 지표와 전체 이관 추정은 실행 승인 후의 범위다.
