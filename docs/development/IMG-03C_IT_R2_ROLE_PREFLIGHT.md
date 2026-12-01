# IMG-03C-IT 역할별 R2 사전점검

기준 `main`은 `023aa0490b74a20b2b22ab60bcbc97a6d14beca2`다. [PR #28](https://github.com/ki-sd/SakeZuki/pull/28)은 검증 HEAD `598a688f9330af626dd489bec6267b11826ff84e`에서 병합됐다. 이 사전점검은 합성 이미지로 저장 계약과 토큰 범위를 확인한다. 카탈로그 이관과 DB 작업은 별도 승인 단계다.

## 자격증명 배치

| 설정 계열 | 버킷 | Backend | 이관 Worker |
| --- | --- | --- | --- |
| `IMAGE_STAGING_R2_` | `sakezuki-images-staging` | RW | RW |
| `IMAGE_DELIVERY_R2_` | `sakezuki-images-delivery` | RW | `BUCKET` 값만 사용 |
| `IMAGE_PRIVATE_DELIVERY_R2_` | `sakezuki-images-private-delivery` | RO | RW |

각 계열은 `ENDPOINT`, `BUCKET`, `REGION`(기본값 `auto`), `ACCESS_KEY_ID`, `SECRET_ACCESS_KEY`를 사용한다. `ENDPOINT`는 Cloudflare의 계정별 S3 HTTPS 주소다. Backend와 Worker를 서로 다른 프로세스 환경에서 구성한다. 기존 로컬 설정이나 추적 제외 파일을 사용하는 경우 두 프로세스에 해당하는 값만 각각 넣는다. Compose의 Backend `.env`를 이관 Worker에 그대로 로드하면 PRIVATE_DELIVERY 권한이 섞인다. Frontend와 GitHub Actions에는 R2 키를 전달하지 않는다. 본 도구는 Backend나 Worker 환경을 변경하지 않는다.

스모크 하나에서 서로 다른 네 토큰을 사용하기 위해 PRIVATE_DELIVERY RW는 실제 Worker 변수, RO는 기존 검증 전용 `R2_READONLY_ACCESS_KEY_ID`, `R2_READONLY_SECRET_ACCESS_KEY`로 전달한다. 실제 Backend의 RO 변수명은 표의 `IMAGE_PRIVATE_DELIVERY_R2_` 계열이다. 버킷별로 발급한 S3 Access Key ID와 Secret Access Key를 사용한다. [Cloudflare 토큰 설정](https://developers.cloudflare.com/r2/api/tokens/)

## Windows PowerShell 실행

저장소 루트에서 Java 21로 실행한다.

```powershell
& .\scripts\test_r2_role_preflight.ps1 -OfflineCheck
& .\scripts\test_r2_role_preflight.ps1
```

첫 명령은 합성 JPEG·PNG 생성과 손상 바이트·메타데이터 거부를 확인하며 R2 요청은 0건이다. Gradle 의존성이 캐시에 없다면 빌드에 인터넷 연결이 필요하다.

두 번째 명령도 자격증명을 받기 전에 같은 오프라인 자체 검증을 실행한다. 클래스 로딩과 자체 검증이 통과하면 계정 S3 주소, 확인 문자열 `sakezuki-service-role-buckets`, 토큰 네 쌍을 순서대로 받는다. 키 입력에는 `Read-Host -AsSecureString`을 사용한다. 주소와 확인 문자열은 평문으로 입력한다. 키는 명령 인수나 파일을 거치지 않고 테스트용 Java 프로세스에만 전달된다. 실행 전 Cloudflare 대시보드에서 세 버킷의 **Public Development URL**과 **Custom Domains**가 모두 비활성인지 확인한다. 오브젝트 토큰으로는 대시보드 공개 설정을 판정할 수 없다. [Cloudflare 공개 접근 설정](https://developers.cloudflare.com/r2/buckets/public-buckets/)

## 검증과 정리

- 각 포맷을 STAGING에 조건부 PUT하고 반복 PUT의 412를 확인한다. 실제 GET으로 검증한 바이트를 각 DELIVERY에 저장하고 MIME, 캐시 헤더, 메타데이터 SHA-256, 바이트 크기, 바이트 SHA-256, 해상도를 대조한다. PRIVATE_DELIVERY RO로 두 결과를 다시 읽는다.
- 교차 버킷 GET은 이 실행에서 확인한 키를 사용한다. 교차 PUT과 RO PUT은 매번 별도 UUID를 사용한다. 권한 확인은 HTTP 403과 S3 `AccessDenied`가 함께 있어야 통과한다. 다른 포맷의 오류, 인증 실패, 미존재는 실패로 기록한다. 새 키에 PUT이 성공하거나 허용되지 않은 GET이 성공하면 남은 권한 검사를 중단하고 정리 단계로 이동한다.
- 매니페스트는 `tools/build/r2-role-preflight/<run-uuid>.tsv`에 생성된다. 성공 응답을 받은 이번 실행의 키는 동일 버킷의 RW 토큰으로 무결성을 다시 확인한 뒤 정확한 키만 삭제하고 다시 GET한다. `PUT_UNCONFIRMED`나 마지막 상태가 `PUT_ATTEMPTED`인 항목은 응답 유실 가능성이 있으므로 자동 삭제하지 않는다. 생성 또는 삭제가 불확실하면 매니페스트의 해당 키와 SHA-256을 확인한 후 해당 버킷에서만 정리한다. 매니페스트와 자격증명은 Git에 올리지 않는다.
- 정상 흐름은 SDK 재시도 없이 GET 28회, PUT 17회, DELETE 6회다. 성공 저장량은 JPEG와 PNG 바이트 합계의 세 배다. 실행 결과는 SDK HTTP 시도 횟수를 사용하며 추정치를 실측 결과로 기록하지 않는다.
- 예상 밖 403이나 PUT 허용이 발생하면 해당 토큰의 대상 버킷과 권한 설정부터 확인한다.

## 실제 R2 검증 결과

2026-12-01 사용자 제공 Windows PowerShell 실행 로그([PR #31](https://github.com/ki-sd/SakeZuki/pull/31), 실행 기준 `65f1d384c0871574984404212c76ae5df59f4d87`)에서 세 역할 버킷의 검증이 통과했다. 이 로그의 R2 요청은 사용자가 실행했다.

```text
role_preflight=PASS
GET=28 PUT=17 DELETE=6 HTTP412=2 acknowledged_stored_bytes=8139 cleanup_pending=0
```

- STAGING RW, DELIVERY RW, PRIVATE_DELIVERY RW는 각 대상에서 GET·PUT을 통과했다. PRIVATE_DELIVERY RO는 두 포맷의 GET을 통과하고 PUT이 차단됐다. 교차 버킷 접근 16건과 RO PUT 1건 모두 HTTP 403 `AccessDenied`였다.
- 조건부 중복 PUT에서 HTTP 412 두 건을 확인했다. STAGING에서 두 DELIVERY 버킷으로 검증된 JPEG·PNG 바이트를 각각 전달하고 SHA-256을 대조했다. 손상 바이트와 불일치 메타데이터의 로컬 검증을 통과했다.
- 생성한 테스트 객체 6개를 삭제하고 GET으로 삭제를 확인했다. 로컬 매니페스트는 `build/r2-role-preflight/ae77148d-6942-44ac-a35b-72a08df0d81e.tsv`다.

| MIME | 해상도 | 바이트 | SHA-256 |
| --- | --- | ---: | --- |
| `image/jpeg` | 48×32 | 819 | `66938ab47f3432e0a6e1857c24a7c9b200d2c1846e90c9bbc37a9078aec26d29` |
| `image/png` | 48×32 | 1,894 | `6eaf18e2c8de76cb1effaa6aa008a7958c2085df2815a8add6ba47eadb7b3525` |

세 버킷의 Public Development URL 및 Custom Domains 상태는 확인 대기다. 실제 카탈로그 이미지 이관은 미실행이다.

## Windows 클래스패스 결함

사용자의 새 worktree에서 최초 실행 시 `ImageStorage$IntegrityMismatch`를 로딩하지 못했다. `r2RolePreflightClasspath`가 `testClasses`까지만 의존했고, 실행 시점에 읽는 `runtimeClasspath.asPath`에는 Composite Build의 산출물 경로가 들어가도 JAR 파일을 만드는 작업은 예약되지 않았다. 사용자는 `image-core` 및 `catalog-identity`의 `jar`를 수동 실행한 후 오프라인과 실제 사전점검을 통과했다.

현재 클래스패스 작업은 테스트 런타임 파일 컬렉션을 의존성으로 선언한다. Gradle이 두 포함 빌드의 런타임 JAR 생산 작업을 먼저 예약하므로 별도 `jar` 실행이 필요 없다. PowerShell은 주소와 키를 받기 전에 같은 클래스패스로 `--self-test`를 실행하고 실패하면 종료한다. SLF4J NOP 경고는 클래스 로딩 실패와 무관하다.

## 이미지 파일럿 선행 조건

Backend의 개인 이미지 경로는 JWT 소유자·활성 회원, V10 연결 및 검증된 객체를 확인하고 PRIVATE_DELIVERY에서 읽은 뒤 연결을 재검사한다. 개인 응답은 `private, no-store`로 제공하며 브라우저에는 Backend 이미지 경로만 반환한다. `IMG03C_PRIVATE_IMAGES_ENABLED`는 기본 비활성이다. [기존 구현과 검증](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md)

`r2DevSmoke`의 `sakezuki-images-dev` 제한은 유지한다. 기존 이관 CLI의 `DEVELOPMENT`는 `development-private` 확인값과 두 쓰기 버킷의 `-dev` 접미사가 필요하다. 실제 역할 버킷은 현재 `PRODUCTION`과 `IMG03C_EXECUTE_CONFIRM=production-private` 경로에서만 사용할 수 있다. 이 모드는 격리 DB에도 JDBC `VERIFY_IDENTITY`를 적용한다. 전용 승인자·실행자 DB 계정과 역할, 승인 원장, 승인한 상품 ID, 입력 범위·상한도 적용한다. CLI 호출 한도는 최대 100건 또는 10분이며 파일럿은 사용자 승인으로 정한 더 작은 범위에서 시작한다.

세 역할 버킷의 권한 검증을 마쳤다. 파일럿 전 세 버킷의 직접 공개 설정이 비활성인지 확인한다. 별도 승인 후 TLS 호스트 검증이 되는 격리 MySQL, 실행 전용 범위 및 정리 계획을 사용한다. 그 구성을 마련하기 어렵다면 실제 버킷과 격리 DB를 명시적으로 허용하는 소량 파일럿 정책을 별도 검토한다. DB TLS 확인, 독립 승인 및 실행 권한, 상품별 승인과 건수 한도를 보존한다.
