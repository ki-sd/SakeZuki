# IMG-03C 기존 카탈로그 이미지 복구 및 이관

## 범위

PR #24 병합 후 원격 main `ce7e19bf261baec9b4be7bef4f3e1cc8f768beb4`에서 시작했다. **IMG-03C-1은 인벤토리, 계획, dry-run**을 제공한다. 실제 저장·승격에는 독립된 권리 원장, V9 카탈로그 잠금, V10 객체 시도와 재시작 보호가 함께 필요하다. 이 경계를 분리해 쓰기 활성화 전에 인벤토리와 승인 입력을 검수한다.

| 단계 | 범위 |
| --- | --- |
| IMG-03C-1 | Tools 읽기 전용 조회, IMG-02 검수 후보·별도 검수 기록 대조, 계획 및 SHA-256 검사 |
| IMG-03C-2 | 신뢰된 승인 원장 연동, 명시적 실행 승인, 영속 처리 의도·임대, 이미지 검증·저장·DB 반영, 재시도 |
| IMG-03C-3 | 승인·Guide 작업과 경합, 종료·복구, 공개 UI와 운영 실행 계약의 종단간 리허설 |
| IMG-03C-IT | 사용자 승인 후 격리 개발 R2의 실제 PUT·GET, 비용·실패·정리 후보 검증 |

## 읽기 전용 인벤토리

`CatalogImageInventory`는 MySQL 읽기 전용 세션에서 단일 SELECT로 SAKE, 브랜드/양조장, V6 Guide 출처, V10 연결·객체·최신 공개 권리와 `PUBLIC_SAKE_IMAGE`를 조회한다. 원본 이미지 URL의 보유는 비공백 값으로 계산한다. 일반 HTTP(S) URL만 기록하며, 쿼리·사용자정보·프래그먼트가 있거나 파싱할 수 없는 URL은 존재 플래그와 원문 SHA-256만 남긴다. V1–V14 시드의 4,037 URL은 검토 집합이다. 실제 복구 가능성과 이용 권리가 아직 확인되지 않았다.

활성 대표 링크는 UGC 및 기타 관리 이미지를 각각 보호한다. 만료·철회 또는 객체 실패 상태에서도 보호하며 기존 연결 이력도 기본 제외한다. 마지막 권리 이벤트 ID와 현재 링크의 권리 이벤트 ID를 나란히 제공한다. `publicMetadataEligible`는 V10 뷰 조건을 만족했다는 뜻이다. `BYTES_UNCHECKED`는 저장 바이트를 조회한 적이 없다는 뜻이 아니라, **이번 조회에서** 저장소 GET을 실행하지 않았다는 뜻이다. `REPORTED_MISSING`과 `REPORTED_DAMAGED`는 기존 게이트웨이/검증 경로에서 DB에 기록한 상태이며 직접 측정과 구분한다.

## 계획 v1

출력은 `{plan, sha256}` JSON 한 줄이다. 계획에는 `schemaVersion`, `dryRun`, 실행 UUID, 생성 UTC, 정렬한 카탈로그 SHA-256, 요약 및 PK순 행이 있다. 각 행은 기존 URL 및 승인된 HTTPS URL 또는 로컬 바이트 SHA-256, 카탈로그 상태, 행 SHA-256, 출처, 검수 근거 참조, 권리 상태와 유효기간, 기존 관리 이력, 처리 분류와 재검수 필요 여부를 가진다. 로컬 입력은 승인된 바이트의 해시로만 식별한다. 실제 경로는 실행기에서 통제된 디렉터리와 연결할 예정이다.

표준 JSON의 UTF-8 압축 출력에서 객체 속성과 맵 키를 정렬해 계획을 해싱한다. 같은 스냅샷, 시간, 실행 ID와 검수 기록은 동일한 해시가 나온다. CLI는 매 생성에 새 ID와 시간을 발급한다. `--verify-plan`은 재직렬화한 해시와 버전을 검사하며 중복 키, 트레일링 토큰, 알려지지 않은 필드, 잘못된 숫자·불린 타입을 거부한다. 해시를 다시 계산할 수 있는 사람을 인증하거나 승인 시점·권한을 증명하는 서명은 아니다.

### 검수 자료 대조

- 기존 `productMappingDryRun` JSON v1의 `mapping`을 사용한다. `ONE_TO_ONE_REVIEW` 단독으로는 `MAPPING_REVIEW_REQUIRED`다. 별도 승인 행의 내부 PK, Guide source ID, 경로와 후보 근거, 행 해시, 검수 주체와 시각을 확인한다. 실제 카탈로그에 알려진 일본어 상품·양조장·브랜드·종류·정미율·변형 정보를 기존 IMG-02 정규화로 대조한다. 숫자 충돌, 중복 승인, 출처 불일치 또는 갱신된 행은 후보로 올리지 않는다. DB에 용량 정보가 있으면 행 해시에 포함되며, 표시 용량 단위나 이미지 내용과의 대응은 검토자가 확인한다.
- 권리 기록은 동일 PK·source ID·승인 참조·매체를 가리키고, 현재 시간에 유효한 `REPRODUCE`, `TRANSFORM`, `STORE`, `REDISTRIBUTE` 권리를 요구한다. 미확인·거부·철회·만료·시작 전 상태를 구분한다. 이 입력의 `APPROVAL_RECORDED` 및 `GRANT_RECORDED`는 제출 자료의 내부 일관성을 뜻한다. 인증된 승인 원장 및 실행 승인 연결은 IMG-03C-2의 선행 조건이다.
- `CANDIDATE_FOR_EXECUTION_REVIEW`도 `requiresReview=true`다. 계획과 해시, CLI 명령만으로 네트워크·저장·공개 실행 권한을 얻을 수 없다.

## 실행 방법

마이그레이션을 적용한 **로컬 격리 복제 DB**에 SELECT 전용 계정을 준비한다. 기존 공식 테스트용 스키마 `sakezuki_auth_it`, `sakezuki_catalog_it` 또는 별도 복제 스키마 `sakezuki_img03c_it`를 사용할 수 있다. 루프백 JDBC URL만 사용하며 포트 포워딩으로 운영 DB를 연결하지 않는다. 비밀번호는 셸 히스토리나 명령 인수 대신 현 세션의 `IMG03C_DB_PASSWORD` 환경으로 공급한다. 사용자와 URL은 `IMG03C_DB_USER`, `IMG03C_JDBC_URL`을 사용한다. 예시 URL은 `jdbc:mysql://127.0.0.1:3308/sakezuki_img03c_it`다.

```bash
cd tools
bash ./gradlew --no-daemon -q catalogImageDryRun > /tmp/inventory.json
bash ./gradlew --no-daemon -q catalogImageDryRun --args='--dry-run /tmp/mapping-v1.json /tmp/reviews.json' > /tmp/image-plan.json
bash ./gradlew --no-daemon -q catalogImageDryRun --args='--verify-plan /tmp/image-plan.json'
```

Windows Native PowerShell은 `tools`에서 `.\gradlew.bat --no-daemon -q catalogImageDryRun`을 사용한다. UTF-8 파일이 필요하면 PowerShell 7의 `Set-Content -Encoding utf8` 또는 기본 `>`로 저장한다. JDBC 자격증명과 계획 파일은 저장소 밖에서 관리한다. `--verify-plan`은 DB 환경 없이 실행된다.

`reviews.json`은 `mappings[]`와 `rights[]`를 갖는다. `mappings[]` 필드는 `no`, `sourceId`, `catalogRowSha256`, `approved`, `pathKey`, `detailUrl`, `candidateEvidenceRef`, `approvalRef`, `reviewedBy`, `reviewedAt`, `media`다. `rights[]`는 `no`, `sourceId`, `mappingApprovalRef`, 같은 `media`, `status`, `revoked`, `evidenceRef`, `uses`, `validFrom`, `validUntil`을 사용한다. `media`는 `httpsUrl` 또는 `localSha256` 중 하나만 지정한다. 참조와 검토 주체에는 시스템의 불투명 ID를 사용한다. 샘플 권한 상태를 실데이터에 옮기지 않는다.

## 실행기와 운영 리허설 인수인계

- Tools의 `ImageApproval.Authority`와 `SecureImageDownload`는 검수, 리디렉션·DNS·연결 보호, 제한·재시도를 제공한다. `ImagePipeline`의 Tools 전용 `sake/{no}` 키는 V10 자산 키와 다르다. IMG-03C-2는 `ImageTransform`, `VerifiedImageStorage`, `R2ImageStorage` 및 Backend의 검증 저장을 조합해 V10 `asset/{uuid}` 의도와 실제 GET 검사를 유지한다.
- UGC의 `ImageApprovalWorker`와 V14 행은 제출·관리자·리비전에 연결된다. 이관 작업은 별도 영속 의도 및 세대로 설계한다. 검증된 자산 UUID·객체 키를 재사용하며, 상태 쓰기는 현재 세대와 V10 시도를 모두 검사한다. 같은 객체의 PUT 응답 유실 후 GET이 일치하면 기존 바이트를 재사용한다. 고아 후보는 조회·보고에 한하고 삭제는 별도 심사한다.
- UGC 완료 경로는 관리자·제보·작업을 확인하고 V9 잠금 아래 자산과 권리를 다시 검사한다. 이관 완료는 V9 → 대상 카탈로그 재검사 → 작업 세대·객체·유효한 권리·현재 대표 연결의 일관된 검사를 이용해야 한다. 이관 실행기와 UGC가 서로의 작업 행을 잠그지 않도록 하고, 실제 락 순서는 동일 상품 경합·타임아웃 시험에서 확정한다. 외부 I/O와 변환 중 DB 트랜잭션 또는 V9 잠금을 유지하지 않는다.
- 공개 조건은 V10 뷰·Backend 게이트웨이·추천 응답 투영이 계속 관장한다. 대표 이미지가 이미 등록된 상품은 복구나 교체를 명시 승인하는 별도 작업으로 처리한다. 권리 철회 뒤 레거시 URL로 복귀하지 않는 정책과 추천 스냅샷·크레딧 원장을 유지한다.
- OCI ARM64 운영 전에는 승인된 복제 환경에서 동시성 1, 다운로드 바이트·건수·시간 한도, 지연과 백오프·체크포인트를 설정하고 API 지연·UGC 입장 거부·DB 잠금·JVM 메모리를 관찰한다. 실제 처리량과 비용은 미측정이다. Windows Native와 OCI ARM64 실기는 IMG-03C-3/IT에 둔다. SLF4J 어댑터는 실행기 관측성 설계 때 검토한다. [운영 전환](../operations/UGC_ROLLOUT_RUNBOOK.md) · [백업 및 복구](../operations/UGC_BACKUP_RECOVERY_RUNBOOK.md)

## 검증 및 독립 QA

- Tools `test`에서 권리 분기, 모호·오래된 매핑, 중복, 로컬/원격 매체 경계, 대표 이미지 보호, 결정적 해시와 변조·중복 키를 검증한다.
- `python3 scripts/test_auth_integration.py --e2e`에서 V1–V14 격리 DB와 기존 공개 서비스 회귀를 실행한다. 새 Tools 통합 테스트는 MySQL 인벤토리 전후 상태, V10 공개 뷰, UGC 보호, 보고된 저장소 오류, 철회 및 철회 이력을 확인한다.
- 독립 QA는 쓰기 권한 없는 MySQL 계정으로 계획 조회, 권리 철회·만료의 출력 분기, 계획 변조와 검수자료 바꿔치기, 중복 식별자, URL 출처·민감 값 노출 여부를 집중 검증한다. 이관한 상품의 목록·상세·추천·재열람, 실제 실행 중 장애·재개, R2 요청 집계는 실행기 이후 검증한다.

Cloud SELECT 전용 CLI 스모크는 공식 회귀 중인 격리 DB에 합성 시험 행이 들어간 상태에서 실행했다. 전체 10,409건, 레거시 URL 4,048건, 매핑 검수 대상 4,037건, UGC 대표 이미지 48건, 기존 관리 연결 이력에 따른 별도 보호 3건이 집계됐다. 검수 기록 없는 실행 검토 후보는 0건이다. 생성한 계획은 DB 환경값을 주지 않은 `--verify-plan`에서 검증했다. 시드 집계와 이 합성 환경 집계는 분리한다.

Cloud 직접 실행 결과는 Tools `bash ./gradlew --no-daemon :image-core:cleanTest cleanTest test`에서 공통 모듈 11건과 Tools 단위 80건, 공식 격리 하네스의 JVM 단계에서 Tools MySQL 31건과 Backend 단위 28건·MySQL 151건이다. 합계 301건이 통과했고 실패·오류·스킵은 0건이다. Backend `bootJar`, Frontend `test:auth` 40건, TypeScript, ESLint, npm audit 및 production build가 통과했다. 최초 집중 단위 테스트에서는 변조 테스트 데이터가 요약의 JSON 맵 키까지 중복으로 바꿨다. 본문 하나만 변경하도록 고쳐 중복 키 차단과 해시 검출을 각각 검증했다.

Cloud Docker 빌드는 컨테이너 내부 `services.gradle.org` DNS 조회 실패로 중단됐다. 공식 Chromium 및 동일 SHA의 원격 검증 결과는 PR에 별도로 기록한다.

## IMG-SOURCE 후속 조사

IMG-03C-2에서 기존 URL→후보 생성은 순수 함수로 두고 검증된 다운로드·승인 입력과 분리한다. 현재 카탈로그·신뢰된 승인 원장·계획 의미를 재검사하며, 공유 SHA·상품 변형은 검수 분기로 처리한다. 후보 4,037건은 복구 승인 또는 확보 건수를 뜻하지 않는다. [조사·재현 및 승인 조건](IMG-SOURCE_GUIDE_IMAGE_RECOVERY.md)

## IMG-03C-2A 입력과 저장 경계

[IMG-03C-2A WebP 입력](IMG-03C-2A_WEBP_INPUT_COMPATIBILITY.md)에서 w=800 우선·승인된 w=400 대체, WebP 정규화와 V10 원본 MIME 제약을 확인한다. 원본 WebP를 정규화된 JPEG/PNG로 치환해 원장에 기록하지 않는다. IMG-03C-2B의 DB 연결에는 원본 추적 변경 승인과 신뢰된 권리 원장이 필요하다.

## IMG-03C-2B 실행 경계

V15 원본 WebP MIME 확장 및 V16 개인 이용 실행·작업 모델을 적용한다. 사용자의 실행 승인과 제3자 공개 권리를 분리하고, 실제 외부 요청·개발 R2 실기는 별도 단계로 진행한다. [IMG-03C-2B 개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md)
