# SZ-07 · Approval Job Recovery · 보조 도식

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af`

[원본](../source/SZ-07_image_processing_recovery.mmd) · [SVG](../rendered/svg/SZ-07_image_processing_recovery.svg) · [PNG](../rendered/png/SZ-07_image_processing_recovery.png)

## 승인 작업 한 건의 생명주기

보조 시퀀스의 A와 B는 같은 MySQL을 보는 두 실행 예다. 정상 등록과 공개 조건은 [주도식 증빙](SZ-07_image_processing_worker.md)에 있다. [V14](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V14__submission_image_approval_jobs.sql)의 SUBMISSION_IMAGE_APPROVAL_JOB과 [ImageApprovalJobs](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/ugc/ImageApprovalJobs.java)의 JDBC SQL이 기준이다.

| 전이 | 조건과 실행 주체 |
| --- | --- |
| 생성 → PENDING | [ImageApprovalService](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/ugc/ImageApprovalService.java).request가 권리와 작업을 함께 저장한다. active_submission UNIQUE가 제출별 활성 작업을 하나로 제한한다. |
| PENDING / RETRYABLE_FAILURE / 임대 만료 PROCESSING → PROCESSING | claim이 DB UTC 현재 시각까지 due_at이 도래한 작업을 due_at, id 순으로 한 건 잠근다. attempts가 4 미만이면 generation과 attempts를 1씩 올리고 due_at을 240초 뒤로 옮긴다. |
| PROCESSING → RETRYABLE_FAILURE | fail이 유효한 임대에서 재시도 가능 오류를 기록한다. 1·2·3회차 후 각각 30·60·120초다. change의 수동 retry는 기능 활성 시 원 승인자가 최신 RETRYABLE_FAILURE의 due_at만 앞당긴다. |
| PROCESSING → REQUIRES_REVIEW | 재시도 불가 또는 4번째 실패. 중단으로 4회 소진된 도래 작업도 claim이 세대를 올려 검토로 종료한다. |
| PROCESSING → COMPLETED | complete가 유효 세대·임대와 delivery_object_id를 확인하고 result_sake_no를 기록한다. |
| 활성 세 상태 → CANCELLED | 관리자 취소는 최신 작업과 제출 버전·리비전을 확인하고 세대를 올려 진행 중인 결과도 무효화한다. 종료 세 상태는 due_at이 NULL이고 같은 행의 자동 재개는 없다. |

[ImageApprovalWorker](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/ugc/ImageApprovalWorker.java).poll은 단일 스케줄러 스레드에서 초기·고정 지연 `ugc.image-approval.poll-ms` 기본 5000ms로 돈다. `ugc.image-approval.enabled` 기본 false이며 종료 이벤트는 신규 선점을 막는다. hasDueWork는 힌트다. runOnce가 JVM 내 Semaphore(1)를 얻지 못하면 시도를 소비하지 않는다. READ_COMMITTED 트랜잭션의 `FOR UPDATE SKIP LOCKED`가 실제 선점이다.

**세대 1 → 2 사례**에서 A의 외부 PUT 이후 임대가 만료된다. B는 재선점 후 STAGING·권리·의도를 다시 확인한다. [ImageAssetService](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/image/ImageAssetService.java).promoteSubmission의 각 DB 구간에서 fence는 id 행을 잠그고 PROCESSING, generation, 미래 due_at을 요구한다. A의 늦은 호출은 Superseded로 무시되거나 조건부 쓰기가 0행에 그친다. [ImageAssetRepository](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/image/ImageAssetRepository.java).verified / failed는 별도로 IMAGE_OBJECT.id, attempt, storage_state를 대조한다. 최종 승인 트랜잭션의 complete와 실패 UPDATE도 작업 세대와 임대를 검사한다. Blue/Green이 DB를 공유하면 이 조건은 JVM을 넘어 적용된다. 임대 만료 전후 외부 I/O 중첩과 재실행은 가능하다.

## 장애별 대응

| 상황 | 고정 구현에서의 결과 |
| --- | --- |
| 1. 다운로드 실패 | 승인 워커가 읽는 원본은 변환된 STAGING이다. 일시 I/O는 재시도, STAGING 부재는 검토다. 외부 수집은 아래 개인 도구에 한정해 비교한다. |
| 2. 무효 파일 | [AttachmentService](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/ugc/AttachmentService.java).upload의 형식·크기 거절은 작업 생성 전이다. 등록 후 INVALID_IMAGE 또는 IMAGE_ABSENT는 [V11](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V11__catalog_submissions.sql) 첨부 INVALID가 된다. |
| 3. 변환 오류 | uploadAdmitted의 기타 ImageFailure는 첨부 RETRYABLE_FAILURE다. 승인 작업의 재시도 예산과 독립이다. |
| 4. R2 오류 | [VerifiedImageStorage](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/image-core/src/main/java/com/sakezuki/imagecore/VerifiedImageStorage.java).storeCopy의 일시 GET/PUT 오류와 DELIVERY 누락은 재시도 대상이다. 손상은 객체 PERMANENT_FAILURE 및 작업 검토 대상으로 분리한다. 이미 VERIFIED인 객체의 단순 일시 오류는 해당 검증 상태를 유지한다. |
| 5. PUT 뒤 DB 실패 | 의도는 먼저 커밋된다. 이후 객체 검증과 공개는 각각 별도 트랜잭션이다. MySQL 잠금 오류 1205·1213은 재시도, 기타 처리된 데이터 접근 오류는 단계별 검토다. 실패 기록까지 실패하면 남은 PROCESSING은 임대 만료 대상이다. 자동 PUT 취소는 없다. |
| 6. 프로세스 중단 | 스케줄러가 다시 실행되어야 만료 행을 처리한다. 만료 시각 자체가 완료나 즉시 재실행을 뜻하지 않는다. |
| 7. 늦은 완료 | 같은 세대여도 임대가 끝나면 완료할 수 없다. 다른 세대의 성공을 과거 실패로 덮지 않는다. |
| 8. 동일 작업 | 자산·변환 버전·해시 기반 키로 기존 객체를 검증한다. 없을 때만 조건부 생성하고 재조회한다. 공개 조회에서 누락 또는 손상이 확인되면 reportVerifiedReadFailure가 조건부로 RETRYABLE_FAILURE 또는 PERMANENT_FAILURE를 기록한다. 조회 자체가 복구 업로드를 예약하지 않는다. |
| 9. 권리 변경 | grant·첨부 버전 불일치, 관리자 권한 상실이나 허락 오류는 공개를 막고 유효 작업은 검토로 보낸다. 이미 공개된 결과도 [V28](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V28__ugc_image_review.sql)의 현재 권리와 중지 조건을 따른다. |
| 10. 잔존 객체 | 취소·실패 후 미연결 객체가 남을 수 있다. 도구의 orphans 보고와 탈퇴 삭제는 대상과 동작이 다르다. |

## 별도 경로 · 개인 카탈로그 수집

- [V16](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V16__private_catalog_image_runs.sql)의 CATALOG_IMAGE_RUN은 PERSONAL 범위의 ACTIVE, PAUSED, CANCELLED, REVOKED다. [CatalogImageExecution](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/tools/src/main/java/com/sakezuki/tools/migration/CatalogImageExecution.java)이 [SecureImageDownload](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/tools/src/main/java/com/sakezuki/tools/images/SecureImageDownload.java)의 HTTPS 호스트 허용 목록, 최대 12 MiB 읽기와 [ImagePipeline](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/tools/src/main/java/com/sakezuki/tools/images/ImagePipeline.java).preparePersonal의 대체 URL 허용 정책을 사용한다. [ImageTransform](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/image-core/src/main/java/com/sakezuki/imagecore/ImageTransform.java).convertExternal은 JPEG·PNG 외 WebP 입력도 처리한다([V15](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V15__image_asset_original_webp.sql)). [CatalogImageWorker](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/tools/src/main/java/com/sakezuki/tools/migration/CatalogImageWorker.java).process는 기존 STAGING이 없으면 수집하고, 객체 의도 저장 → STAGING 검증 → 비공개 DELIVERY 복사·검증 → 완료로 진행한다. 공개 승인과 별개다.
- [CatalogImageJobs](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/tools/src/main/java/com/sakezuki/tools/migration/CatalogImageJobs.java).claim은 실행 행을 잠그고 ACTIVE, 지연·차단, 유효 임대의 소유자와 슬롯을 검사한다. CATALOG_IMAGE_JOB의 active_sake UNIQUE는 PENDING, RUNNING, RETRY, SUCCEEDED를 포함한다. 도래한 PENDING·RETRY 또는 세대가 바뀌거나 임대가 만료된 RUNNING을 SKIP LOCKED로 선점한다. 300초 임대, lease_owner UUID, generation·run_generation을 확인한다. executeFull은 1~2 슬롯과 단계별 갱신을 사용한다.
- 직렬 다운로드·변환 실패는 RETRY 대상이다. 병렬 경로에서는 무효 이미지·변환 실패를 개별 실패로 종료한다. 객체 I/O는 재시도 가능하며 무결성 오류는 실패, 대상 변경은 EXCLUDED다. 재시도 지연은 10·20·40초에 0~4초를 더하고 더 긴 Retry-After를 반영한다. 최대 4회, 소진 시 FAILED다. 실행 중지나 blocked_count ≥ 3이면 자동 진행을 기대할 수 없다. 취소·철회된 실행의 미완료 예약은 후속 예약 시 CANCELLED로 해제할 수 있다.
- report의 orphans는 IMAGE_ASSET이 존재하는 비성공 행 중 FAILED·EXCLUDED·CANCELLED 또는 취소·철회 실행을 보고한다. 버킷 전체 탐색·자동 삭제·주기적 대조는 확인되지 않았다.

## 회원 탈퇴 시 삭제

[V27](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V27__withdrawal_cleanup.sql), [WithdrawalAssets](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/withdrawal/WithdrawalAssets.java)와 [WithdrawalWorker](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/withdrawal/WithdrawalWorker.java).erase는 공개 링크나 승인 작업이 참조하는 객체를 제외하고 봉인한 자산의 MEMBER_OBJECT_ERASURE를 처리한다. [ImageErasureFence](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/image/ImageErasureFence.java).transfer 안에서 대상을 재검증하고 DB 봉인 커밋 뒤 외부 삭제, 이후 objectErased 순서다. 응답 유실 시 같은 키로 재시도한다. `member-cleanup.enabled`와 별도 삭제 권한이 필요하다. 기본 폴링 5초, 유지보수 60초다. [WithdrawalQueue](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/withdrawal/WithdrawalQueue.java)는 120초 임대, 단계별 최대 8회, 30초부터 두 배씩 최대 3600초 지연을 적용한다. 소진 시 FAILED로 자동 재시도를 멈춘다.

## 검증 범위

[UgcMySqlTests](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/ugc/UgcMySqlTests.java)의 lateStagingReadCannotCreateDeliveryIntentAfterNewWorkerClaims, automaticRetryBudgetReleasesSubmissionAfterFourStorageFailures 및 잠금 시간 초과 사례, [CatalogImageWorkerMySqlTest](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/tools/src/test/java/com/sakezuki/tools/migration/CatalogImageWorkerMySqlTest.java)의 프로세스 복구·병렬 실행, [WithdrawalMySqlTests](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/withdrawal/WithdrawalMySqlTests.java)의 삭제 응답 유실·공개 파생물 보존을 정적 검토했다. 도식에서는 B의 STAGING 재확인·의도 저장과 관리자 취소 호출을 생략했다.

## 재현 및 자체 QA

Cloud 번들 Mermaid(artifact-tool 2.8.184, mermaid.core-PF6TU7J5)와 Chromium 156.0.8078.79를 사용했다. docs/portfolio/v3에서 [B02 어댑터](../reports/B02.md)를 추출한다.

```bash
export NODE_PATH=/opt/codex/runtimes/codex-primary-runtime/dependencies/node/node_modules
adapter=$(mktemp --suffix=.cjs)
sed -n '/^const { chromium }/,/^JS$/{ /^JS$/d; p; }' reports/B02.md > "$adapter"
node "$adapter" source/SZ-07_image_processing_recovery.mmd rendered/svg/SZ-07_image_processing_recovery.svg sequence rendered/png/SZ-07_image_processing_recovery.png
```

정적 코드·SQL 대조, 파싱, SVG 직접 열기 및 PNG 판독은 PASS다. 운영 활성화, 실제 외부 I/O, 서비스 테스트 실행은 UNVERIFIED다. [B04 검수표](../reports/B04.md)를 참조한다.
