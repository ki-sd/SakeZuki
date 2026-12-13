# UGC-NEXT-01B 이미지 편집과 자료별 이용허락

기준은 AUTH-NEXT-10D 병합 main `d2f36e294d0906cb578d2b915d88a96abc72a547`의 V27이다. 기존 신규 등록, `ADMIN_REVISION`, 명시적 중복 확인, 이미지 승인 영수증과 V10 권리 공개 게이트를 사용한다. 기존 카탈로그 상품 수정 및 대표 이미지 교체는 UGC-NEXT-02 후보로 남긴다.

## 01C API 인수인계

관리자 제보 루트는 `/api/admin/sake-submissions/{id}/review-image`다. 기존 관리자 권한 경계와 CSRF·Bearer를 적용한다. 모든 쓰기는 현재 관리자 권한을 DB에서 재검사한다. 읽기와 Blob은 `private, no-store`이며 R2 키를 노출하지 않는다.

| 메서드 | 계약 |
| --- | --- |
| `GET` 루트 | `revision`, `version`, `userAttachment`, `selectedAsset`, `enabled`, `policyVersion`. `userAttachment`와 승인 초안의 `selectedAsset`은 독립이다. |
| `POST /edits` | UUID `Idempotency-Key`. JSON `expectedVersion`, `sourceAsset`, `rotation` (0/90/180/270), 선택 `crop` (`x`, `y`, `width`, `height`), `reason`. 현재 사용자 첨부나 현재 리비전에서 선택한 관리자 업로드를 편집한다. 사용자 원천의 편집·공개 이용허락을 확인한다. |
| `POST /uploads` | UUID `Idempotency-Key`. multipart `file` 한 개와 `edit` 문자열(JSON), `sourceAsset` 생략. 새 관리자 원천으로 계산한다. 편집 설정을 바꾸려면 원본 파일과 새 설정을 다시 보낼 수 있다. |
| `GET /edits/{asset}` | 인증 JPEG 미리보기와 `X-Image-SHA256`. JSON 생성 응답에는 `asset`, `sha256`, `transformVersion`이 있다. 승인용 R2 복제는 이 바이트를 그대로 사용한다. |
| `POST /selection` | JSON `expectedVersion`, `mode`, `reason`. `SELECT`에는 후보 `asset`. `KEEP`은 기존 사용자 첨부를 선택, `EXCLUDE`는 현재 선택과 사용자 첨부를 제외. 셋 모두 관리자 리비전을 만들므로 저장 후 상세와 중복 후보를 다시 조회한다. 텍스트 수정은 별도 `EXCLUDE`가 없는 한 선택본을 다음 관리자 리비전에 유지한다. |
| 기존 `POST /image-approvals` | 기존 JSON의 `attachmentId`에 선택한 자산의 UUID를 넣는다. 현재 리비전에서 선택한 정확한 UUID, 버전, 확인 사유, `rights`를 보낸다. 202 이후 기존 작업 폴링 및 영수증 경로를 사용한다. |
| `POST /api/admin/sake-submissions/image-rights/stop` | JSON `asset`, 선택 `sakeNo`, `reason` (`RIGHTS`, `PRIVACY`, `REPORT`). 상품 번호가 있으면 해당 링크 범위, 생략하면 원천과 모든 파생 범위. 같은 범위의 재시도는 최초 정지 레코드를 보존한다. |
| `POST /api/user/sake-submissions/{id}/material-licenses` | 제보자 본인의 `expectedVersion`, 서버 문구의 `policyVersion`, `accepted=true`, `material=IMAGE` 또는 `INFORMATION`. IMAGE는 현재 사용자 첨부 UUID를 `sourceAsset`으로 보낸다. 응답은 문구 버전·동의/만료 시각·범위이며 자체적으로 공개 grant를 만들지 않는다. 같은 리비전의 다른 정책 버전은 별도의 동의로 기록한다. |

JSON은 기존 엄격 검증과 16KiB 정책을 쓴다. 관리자 업로드만 Nginx·Spring 11MiB multipart, 파일 10MiB를 적용한다. 기존 IP 속도 제한과 JVM multipart/이미지 처리 허용량을 재사용한다. 409/503이면 현재 상세를 확인하고 같은 입력의 저장 재시도는 기존 요청 키를 재사용한다. 같은 제보·소스에서 MIME·입력 해시·변환 설정이 같으면 기존 후보를 재사용한다. 각 관리자와 요청 키별로 제보·기대 버전·소스·입력·설정·수정 사유를 포함한 요청 해시를 별도로 보존한다. 동일 키의 다른 요청은 409다. 같은 키의 재시도에도 제보 상태·버전·권한 검사를 적용한다. 결과물은 제보당 24개, 요청 영수증은 제보당 96개와 관리자당 분당 8개로 제한한다. 제보 소유자 정리 시 해당 결과물의 키를 함께 삭제하고, 관리자 탈퇴 시 해당 관리자의 키만 삭제한다. 422에서는 편집 좌표와 출력 용량을 확인한다. 미리보기 URL은 역할·회원 세대·리비전 변경 시 Blob과 요청을 폐기한다.

## 이미지와 데이터

편집 좌표는 EXIF 방향과 사용자 시계 방향 회전 이후의 정수 픽셀 사각형이다. 과거 첨부는 검증된 변환 STAGING으로 시작한다. 신규 JPEG/PNG의 방향 IFD만 안전하게 읽으며 GPS를 비롯한 메타데이터를 출력에 전달하지 않는다. 800×1200 sRGB 흰색 캔버스에 비율을 유지하고 확대 없이 중앙 배치한다. JPEG 품질 .90/.86/.82 중 400KiB 이내에서 가장 높은 후보를 쓴다. 기존 image-v1/v2 및 레거시 URL의 변환은 유지한다. 미리보기 생성 경로는 원본 업로드 바이트를 영속 저장하지 않는다.

V28은 `SUBMISSION_IMAGE_EDIT`(원천·부모·입력 해시·편집 설정·수정 사유·세대), `SUBMISSION_IMAGE_SELECTION`(불변 리비전·정확한 자산), `SUBMISSION_MATERIAL_LICENSE` 및 `UGC_IMAGE_STOP`을 추가한다. V28의 `SUBMISSION_IMAGE_EDIT_REQUEST`는 편집 결과와 요청 키를 다대일로 연결한다. V14 승인 작업은 첨부 또는 선택 중 하나를 FK로 고정하며 접수 시 적용된 자료 이용허락 정책 버전을 남긴다. 기존 자산·객체와 grant의 무결성 검사는 유지한다. ADMIN 직접 교체의 관리자 grant는 독립 증빙을 사용한다. 사용자 사진 파생본은 승인 시 편집·공개 범위를 확인하고 grant 만료를 이용허락 만료 시각으로 제한한다. 공개용 권리 이력에는 회원과 제보를 분리한 뒤에도 필요한 정책 버전·범위와 출처 루트가 남는다.

### 승인에 필요한 이용허락

정책이 켜져 있으면 이미지 포함 여부와 관계없이 INFORMATION 이용허락이 필요하다. 사용자 보완으로 정보가 변경되면 재동의를 받아야 하며, 관리자 정정은 CORRECT 범위 안에서 동의를 승계한다. 이미지만 제외한 리비전은 정보 정정으로 취급하지 않는다. KEEP에는 현재 원천의 공개 범위, 파생본에는 편집·공개 범위가 필요하다. 사용자 원천의 공개 grant 만료는 이용허락보다 늦을 수 없다. 독립 교체 이미지는 관리자 권리 근거를 사용한다. 이미지 없는 승인에는 INFORMATION만 확인한다.

동의가 없거나 만료됐으면 HTTP 409 본문이 `INFORMATION_LICENSE_REQUIRED:` 또는 `IMAGE_LICENSE_REQUIRED:`로 시작한다. 01C에서는 해당 재동의 또는 보완 요청 동선을 제공한다. 작업이 공개 직전 동의 검사에 실패하면 `REQUIRES_REVIEW`와 같은 분류의 `failureCode`를 반환한다. 이미지 grant가 먼저 만료된 경우에는 기존 권리 오류로 중단될 수 있다.

기존 정책으로 접수한 승인 작업은 접수 당시 계약을 적용하고, 정책 적용 작업은 기능 플래그 변경 이후에도 고정된 버전의 동의와 유효한 권리를 최종 공개 트랜잭션에서 확인한다. 전환 전에 기존 작업을 배수하는 것을 운영 기준으로 삼는다. 이미 승인된 카탈로그에는 소급 적용하지 않는다. 승인 이후 INFORMATION 유효기간·철회에 따른 카탈로그 정보의 처리 정책은 별도 결정한다.

회원→제보→원천/자산 순서와 기존 승인 작업·V9 카탈로그 쓰기 락을 사용한다. 자산 정지에서는 V9→원천 순으로 잠그며 작업 행을 역순으로 잠그지 않는다. 작업은 기존 grant 검사를 통과해야 저장 준비·완료·공개가 가능하다. 원천 정지는 관리 공개를 즉시 차단하고, 진행 중인 작업은 다음 grant 검사에서 중단된다. 링크 정지는 다른 상품의 같은 자산을 유지한다. 저장 의도 등록과 최종 처리는 짧은 트랜잭션이며, 외부 PUT/GET에는 `ImageErasureFence` 및 기존 확인 방식을 적용한다. 권리 정지는 물리 삭제를 수행하지 않는다.

## 탈퇴·복원과 운영 전제

제보자 탈퇴 시 신규 선택, 편집 및 이용허락의 FK를 리비전보다 먼저 정리한다. 유효한 공개 이미지, 다른 참조와 권리 이력은 기존 방식으로 보호하며 제출자 귀속을 해제한다. 관리자 탈퇴 시 타인의 제보 이미지는 보존하고 편집 작성자 정보와 사유는 제거한다. 승인 중인 작업은 기존 탈퇴 정책과 봉인 검사를 적용한다.

`export_ugc_image_stops.sql`과 `replay_ugc_image_stops.py`는 버전 2의 독립 정지 원장 계약이다. 쓰기를 차단한 신뢰 원본의 일관된 읽기 스냅샷을 사용하고 헤더에 `captured` Unix 초를 기록한다. 제보·회원 정보는 포함하지 않는다. 승인된 별도 보관소에 DB 백업과 독립적으로 최신 원장·체크섬·캡처 시간을 보관한다. 복구 DB를 비공개로 유지한 채 V28로 이행하고, `replay_ugc_image_stops.py <번들> --sha256 <신뢰된 체크섬> --not-before-epoch <신뢰된 하한>`으로 SQL을 생성해 재적용한다. 하한은 번들의 캡처 시각과 분리된 신뢰 기록에서 확보한다. 캡처 시각과 체크섬만으로 최신성이 보장되지는 않는다. 이미 적용된 범위의 중복 재생은 같은 정지 상태를 보존한다. 과거 grant·링크가 남았더라도 정지 상태는 공개 VIEW에서 우선한다. 최신성이 보장되지 않거나 삭제 객체·만료 grant 대사에 실패하면 공개 전환을 보류한다. V28 도입 전 V10 자체 철회 사건은 V28 복구 번들의 자동 입력이 아니므로 운영 전 별도 최신 권리 기준선을 확보하고 대사한다. 실제 보관소·배포는 운영 승인 사항이다.

`ugc.image-review.enabled` 기본값은 false다. 개발 테스트는 `development=true` 및 `ugc-dev-v1`을 쓰며, 운영은 승인된 별도 `policy-version` 및 `approved-policy=true`를 요구한다. `license-valid-days=0`은 정해진 만료가 없다는 뜻이고 운영에서는 승인된 기간을 사용한다. 공개 승인 작업의 기존 플래그는 별도다. 기능 활성화 전에 양 슬롯을 V28 및 동일 정책으로 맞춘다. 배포 엔진의 Flyway tree 변경 차단을 유지하고 V25부터의 전환은 기존 승인된 숫자 순서와 수동 migrator 경계에 따른다.

법적 이용허락 문구, 탈퇴 이후 유효 범위, 철회 요청 처리, 미사용 초안·증빙 보존과 안전한 정리 정책, 복구 보관소와 실제 라벨 가독성 평가는 운영 활성화 전 확인 사항이다. 01C는 정책을 자체 생성하지 않고 승인된 문구 버전, 권리 확인, 정확한 이미지 상태를 사용자에게 보여준다.
