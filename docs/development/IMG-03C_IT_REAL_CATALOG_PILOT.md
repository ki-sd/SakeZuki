# IMG-03C-IT 실제 카탈로그 이미지 파일럿 준비

2026-12-01 확인 기준 `main`은 `74a1b9cc1ed3fb793eabfa6646ab3729d1259d18`이다. [PR #28](https://github.com/ki-sd/SakeZuki/pull/28)은 `023aa0490b74a20b2b22ab60bcbc97a6d14beca2`, [PR #31](https://github.com/ki-sd/SakeZuki/pull/31)은 현재 기준과 동일한 커밋으로 병합됐다. 사용자는 세 버킷의 Public Development URL 비활성 및 Custom Domains 미연결을 확인했다. 이전 역할 검증은 GET 28·PUT 17·DELETE 6, 8,139바이트, `cleanup_pending=0`이다. [역할 버킷 실측](IMG-03C_IT_R2_ROLE_PREFLIGHT.md)

## 현재 상태

**CONDITIONAL.** V2 시드에서 후보 20건과 두 폭의 URL을 준비했다. 이번 Windows x64 환경에는 MySQL 서버와 Docker가 없고 WSL 배포판도 설치되지 않았다. `sake-guide.com` DNS 조회는 실패했다(`curl` 종료 코드 6). MySQL 기동·Flyway 적용·TLS 연결, DB 기반 계획 파일과 계획 SHA, 원본 승인 범위는 대기 중이다. 파일럿 실행 승인은 아직 없다.

격리용 로컬 CA와 서버 인증서(`localhost`, `127.0.0.1` SAN)를 생성했다. 인증서 체인과 SAN을 검증하고 JDK 기본 신뢰 저장소의 복사본에 CA를 추가했다. 생성 파일은 로컬 작업 공간에만 보관했다. MySQL `VERIFY_IDENTITY` 실제 연결의 증거는 후속 실행에 남긴다. [Connector/J 서버 인증](https://dev.mysql.com/doc/connector-j/en/connector-j-server-authentication.html)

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

1. 기존 [격리 MySQL 구성](../../compose.auth-test.yaml)의 MySQL 8.4·loopback·tmpfs 방식을 재사용한다. 별도 Compose 프로젝트와 비어 있는 loopback 포트, 전용 `sakezuki_img03c_it` 스키마를 사용한다. 운영 볼륨·운영 `.env`는 연결하지 않는다. 시드로 전체 카탈로그를 복제한다. 승인된 로컬 카탈로그 복제본을 쓰는 경우 현재 상품과 출처 해시를 다시 검증한다.
2. 로컬 CA와 MySQL 서버 키·인증서를 MySQL의 `ssl_ca`, `ssl_cert`, `ssl_key`로 지정하고 `require_secure_transport=ON`을 설정한다. 개인 키는 로컬에서만 보호한다. CLI의 JVM에는 독립 신뢰 저장소를 사용한다. JDK 기본 CA들도 복사해 같은 JVM의 R2 HTTPS 신뢰 경로를 보존한다. 격리 연결에서 `VERIFY_IDENTITY`, 실제 TLS cipher, 신뢰되지 않은 인증서 또는 SAN 불일치 접속 거부를 검증한다.
3. V1-V16 Flyway 이력의 성공 여부와 카탈로그 10,337건 및 URL 4,037건을 확인한다. 선행 역할 적용 순서는 [기존 격리 하네스](../../scripts/test_auth_integration.py)를 따른다. 전용 인벤토리 조회자, `catalog_image_approver`, `catalog_image_migrator`, Backend 런타임을 구분한다. 승인자와 실행자의 `CURRENT_ROLE()` 결과는 각각 해당 기본 역할 한 개여야 한다. [역할 SQL](../../scripts/catalog-image-db-roles.sql)
4. 인벤토리 환경은 `IMG03C_JDBC_URL`, `IMG03C_DB_USER`, `IMG03C_DB_PASSWORD`다. 실행기 환경은 `IMG03C_EXECUTION_JDBC_URL`, `IMG03C_APPROVER_DB_USER/DB_PASSWORD`, `IMG03C_WORKER_DB_USER/DB_PASSWORD`다. 격리 스키마와 포트를 지정한다. JVM 인증서 값과 시크릿은 로컬 프로세스에 전달한다.
5. 개인 실행용 인벤토리 전용 계획을 아래와 같이 생성한다. `verify` 성공 시 보고된 `plan_sha`, `scope_sha`, 실행 UUID와 파일 자체 SHA-256을 각각 기록한다. 계정 정보나 전체 인벤토리 계획 파일은 Git에 올리지 않는다.

```powershell
$scope = '1,83,548,557,1114,1179,1447,2717,2959,4508,4519,7159,7235,7412,7666,7690,7715,7908,7981,7990'
$plan = '<로컬 전용 절대 경로>/catalog-pilot-plan.json'
$inventory = & .\tools\gradlew.bat -p tools -q --console=plain catalogImageDryRun --args='--dry-run'
if ($LASTEXITCODE -ne 0) { throw 'catalog dry-run failed' }
$inventory | Set-Content -Encoding utf8 -LiteralPath $plan
& .\tools\gradlew.bat -p tools -q --console=plain catalogImageExecution "--args=verify '$plan' $scope"
if ($LASTEXITCODE -ne 0) { throw 'scope verification failed' }
Get-FileHash -Algorithm SHA256 -LiteralPath $plan
```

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

이번 준비 중 다운로드·이미지 변환·R2 요청·R2 저장·삭제는 0건이다. DB 연결, Backend·Frontend 및 소유자 검증, 중단·재개, 자원 지표와 전체 이관 추정은 아직 실행하지 않았다.
