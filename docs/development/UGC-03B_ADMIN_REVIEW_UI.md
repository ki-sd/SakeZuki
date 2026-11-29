# UGC-03B 관리자 검수 화면

기준은 PR #20이 병합된 `main@154b19acef63c0016a037eacef0fecdf50bccde4`다. 사용자 제공 Antigravity 기록과 병합 증거는 [PR #20 QA](UGC-03A_QA_PR20.md#최종-독립-qa와-병합)에 보관한다.

## 화면 및 계약

`/admin`의 진입점, `/admin/submissions`의 상태·이름 검색 및 서버 페이징, `/admin/submissions/{id}`의 현재·과거 리비전 비교와 승인 작업을 제공한다. React 렌더링은 모든 사용자·관리자 입력을 텍스트로 처리한다. 명칭 두 언어, 기존 관계와 신규 제안, 없는 값과 0, 단일 수치와 범위를 구별한다. 목록의 제보자 정보는 기존 회원 번호 범위를 유지한다. 기존 후보 API가 보유하지 않는 카탈로그 용량과 변형은 UI에 비교 불가로 설명한다. 후보가 없을 때도 실무자가 동일성을 명시적으로 확인한다.

| 메서드와 경로 | 화면 동작 및 계약 |
| --- | --- |
| GET `/api/admin/sake-submissions/access` | 현재 ACTIVE·ROLE_ADMIN 확인 204. 비활성/인증 만료와 역할 부족을 각각 401·403으로 다룬다. |
| GET 관리자 루트·`/{id}` | 기존 필터·검색·페이징을 사용한다. 목록·상세 헤드에 `brewery`, `brand`, `hasAttachment`를 추가한다. 관계는 두 언어 이름 및 `proposed` 표시를 제공한다. 각 리비전도 관계 이름을 내려준다. 기존 관계 이름은 현재 카탈로그 표시값이며 제안 이름은 리비전 스냅샷에서 읽는다. |
| GET `/{id}/duplicates`, `/{id}/attachments/{asset}` | 중복 후보는 현재 버전과 리비전이 일치할 때 확인한다. 미리보기는 인증 응답에서 JPEG·PNG Blob을 만든다. |
| POST `/{id}/revisions` | 기존 제보 폼을 재사용하고 관리자 수정 사유를 추가한다. 현재 첨부·동의를 유지하거나 첨부를 제거한다. 기존 카탈로그 선택은 양조장에 속한 브랜드만 검색한다. immutable 리비전의 다음 번호를 서버가 부여한다. |
| POST `/{id}/decisions`, `/{id}/approvals` | 버전·정확한 리비전·사유 검증. 보완 요청·반려 또는 이미지 없는 공개 승인. 명시적으로 확인 화면을 열고 확정한다. |
| POST `/{id}/image-approvals` | 현재 첨부, 사용자 동의와 별도로 관리자의 GRANTED/PUBLIC_WEB 명시 선택 및 권리 근거를 필요로 한다. UTC 벽시각을 엄격히 파싱해 Z 시각으로 전송한다. 202는 접수 상태다. |
| GET `/{id}/approval-job/{job}`, POST `/{id}/approval-job/{job}/retry`·`cancel` | 현재 상세에서 지정된 최신 작업 한 건을 읽는다. 원래 요청 관리자 여부는 `requestedByCurrentAdmin` 불리언이다. RETRYABLE_FAILURE는 원래 관리자만 즉시 재시도한다. 현재 관리자는 활성 작업을 중단할 수 있다. 비활성 Worker 등의 503을 UI 오류로 취급한다. 기존 최신 작업 GET 경로도 유지한다. |
| GET `/{id}`의 `approval` | 승인 시 V13 원장의 공개 번호·리비전·관리자 번호·사유·시각을 사용한다. V14의 원장과 연결된 완료 작업으로 당시 이미지 포함 여부를 확인한다. 현재 공개 권리와 참조 상태는 작업 패널에 따로 표시한다. |

목록 SQL은 기존 LIMIT 파생 테이블의 행과 순서를 유지한다. 양조장·브랜드 PK 조인과 최신 작업 ID 탐색은 최대 한 페이지와 다음 페이지 확인 행에 적용한다. 리비전 표시는 이미 읽는 리비전 목록에서 조인하며 승인 영수증은 APPROVED 상세의 PK 한 건을 읽는다. V9 카탈로그 잠금, V14 임대·세대, V1–V14 및 사용자 API 계약을 유지한다.

격리 MySQL에서 합성 제보 200건으로 기존과 변경 후 51행의 ID·정렬이 같은 것을 확인했다. `EXPLAIN ANALYZE`에서 양조장과 브랜드는 LIMIT 바깥에서 PRIMARY 단건 조회를 사용했다. 동일 JDBC 환경에서 전체 결과를 25회 읽은 중앙값은 기존 1.146 ms, 관계 표시 포함 1.566 ms였다. 측정은 이 합성 페이지의 조회 비용이며 운영 부하와 특정 제보에 이력이 몰린 경우의 MAX 비용은 별도 검증 대상이다.

## 권한과 응답 수명

JWT의 관리자 역할을 먼저 확인하고 backend 현재 상태 검증이 성공한 세대만 화면을 마운트한다. 관리자 영역 전용 query cache는 권한 오류·경로 종료·계정 변경 때 취소·폐기한다. Axios가 요청과 응답의 원래 회원과 세대를 검증한다. 다른 탭의 명시적 계정 변경 알림에는 역할·회원 번호·토큰이 없다. 앱 외부에서 쿠키를 바꾼 경우 기존 refresh 후보 검증을 적용한다. 권한 확인은 관리자 영역에서 15초 간격과 페이지 초점 복귀 때 수행한다. 미리보기 요청은 직접 취소하며 Blob 주소는 전환·해제 시 폐기한다.

승인 작업은 활성 상태에서만 5초 간격으로 갱신하며 연속 오류에는 최대 40초까지 완화한다. 작업 완료는 원장을 확인한 뒤 공개 링크를 표시한다. 동시 실행은 Ref로 차단한다. UUID가 필요한 세 mutation은 요청을 직렬화한 고정 본문과 키를 메모리에 보관한다. 네트워크 또는 서버 오류에 현재 상태를 확인하고 조건이 유지되면 같은 키와 본문으로 명시 재시도한다. 버전 충돌 시 최신 상세를 가져와 재검토한다. 리비전과 작업 제어는 서버의 기존 버전·작업 상태 계약을 사용한다. 새로고침 시 원장과 현재 작업의 조회로 시작한다.

## 재현

Cloud에서는 `source /workspace/sakezuki-dev/activate.sh`를 적용한다. `frontend`의 `npm ci`, `npm run test:auth`, `npx tsc --noEmit`, `npm run lint`, `npm audit --audit-level=low`, `npm run build`를 사용한다. `python3 scripts/test_auth_integration.py --e2e`는 MySQL, 실제 Spring·Next 프록시·Chromium과 합성 계정을 기동한다. `admin-review.spec.ts`는 실제 작업과 원장을 쓰고 장애 주입은 격리 서버의 Fake Delivery와 Playwright 응답 지연으로 수행한다. E2E 전용 Spring 클래스는 운영 JAR 밖에 있으며 미리보기·승인 캡처는 합성 첨부만 사용한다. `tools`의 `bash ./gradlew --no-daemon :image-core:cleanTest cleanTest test`, `backend`의 `bash ./gradlew --no-daemon bootJar`, 루트의 `python3 scripts/test_public_containers.py`를 별도로 실행한다.

검증 개수·정확한 HEAD·원격 CI는 [PR #21](https://github.com/ki-sd/SakeZuki/pull/21)에 남긴다. 독립 QA는 실제 401과 지연된 200·202 순서, 승인 원장·권리·감사 숫자, 역할 철회 동안 Blob·polling 처리, 복수 관리자 stale 확인과 상태 새로고침을 집중 검증한다. 운영 활성화 전에는 기존 추천 SQL, 구버전 Tools 제어, V9 잠금과 V14 Worker 운영·자격증명 최소화 조건을 검토한다. 실제 R2·OCI 및 운영 DB는 별도 검증 범위다.
