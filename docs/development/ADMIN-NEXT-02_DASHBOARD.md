# 관리자 대시보드

`/admin`에서 진입 또는 새로고침 시 `GET /api/admin/dashboard` 호출. 기존 관리자 경계, Spring Security ROLE_ADMIN, AdminReviewAccess의 현재 활성 계정·권한 재확인 적용. 기능별 바로가기는 기존 노출 정책 유지. 개인 행과 추천 원문은 응답에서 제외하며 no-store 적용. 권한 확인 주기와 별개로 통계 폴링 없음.

## 집계 정의

현재 보관 중인 행 기준. 탈퇴 정리로 요청·원장·제보·온보딩이 삭제되고 회원이 물리 삭제되면 과거 집계도 감소한다. 영구 누적 실적이나 순이용자 수로 해석하지 않는다.

| 영역 | 원천 및 계산 |
|---|---|
| 회원 | MEMBER 전체(운영자·체험·정지·물리 삭제 전 탈퇴 포함). 활성은 status=ACTIVE로 최근 방문과 무관. MEMBER_ONBOARDING.member_no PK로 연결한 stage=COMPLETE 수 |
| 신규 가입 | MEMBER.created_at이 있는 행. 가입 시 DB CURRENT_TIMESTAMP로 기록한 DATETIME을 같은 MySQL 세션 시간대 기준으로 해석. 과거 저장 시간대가 달랐거나 시각이 없으면 정확한 재구성 불가 |
| 사케 | SAKE와 BREWERY 각 전체 행 수. CatalogImageMapper.catalogUrl을 재사용해 관리 이력과 공개 권리, 회원용 이미지, 레거시 순서에 따라 비어 있지 않은 표시 URL이 있는 상품을 한 번만 계산. 나머지는 이미지 없음. 객체 실재·외부 응답은 검사하지 않음 |
| 추천 | RECOMMEND_REQUEST.created_at_epoch 기준으로 양 방향 예약 요청 한 행당 한 건. 30일 요청 중 COMPLETED 성공, FAILED와 TIMED_OUT 실패, RESERVED 처리 중. 면제·캐시 적중 포함. 회원별 동일 멱등 키 재시도와 재열람은 새 행 없음. 예약 전 거부·무료 예시는 제외 |
| 크레딧 | CREDIT_LEDGER의 GRANT 합, COMMIT과 같은 회원·참조의 RESERVE 차감액 합, EXPIRE와 WITHDRAW_EXPIRE 소멸액 합. COMMIT 자체 delta는 0. 미확정·환불·면제는 사용량에서 제외. CREDIT_GRANT.remaining 중 만료 없음 또는 expires_at_epoch가 기준 초보다 큰 금액 합. 예약 차감 반영, 일일 한도 적용 전. 만료 처리가 지연되면 잔액에서 먼저 빠짐. V22 이전 이관 잔액은 신규 지급으로 가산하지 않음 |
| 검수 | CATALOG_SUBMISSION.status별 현재 PENDING, NEEDS_REVISION, APPROVED, REJECTED 행 수. CANCELLED 제외. 리비전·결정 건수와 구분 |

가입·요청은 KST 오늘 0시, 6일 전 0시, 29일 전 0시부터 조회 기준 초(asOfEpoch)까지 양 끝 포함. 한국 시간 일별 30칸에 빈 날만 0으로 채우며 조회 오류는 별도로 표시. 캐시 적중·생성 여부와 실제 처리 지연은 요청별로 기록되지 않는다. completed_at_epoch는 성공 건의 초 단위 완료 시각으로 전체 처리 시간의 대용치로 사용하지 않는다. Gemini 호출 수 및 비용도 제외.

## 비용과 검증

읽기 전용 REPEATABLE READ에서 권한 1회와 집계 6회. 요청은 (status,created_at_epoch), 원장 대조는 (member_no,reference_id,kind) 유일 키, 이미지 조회는 기존 대표 이미지 키 활용 가능. 회원 가입일 전용 인덱스 없음. 전체 현황과 원장 합산은 데이터 증가에 따라 스캔 비용 증가 가능. 상품별 URL 판정은 기존 SQL 내부 서브쿼리로 처리하며 추가 왕복 없음. 운영 실행 계획·지연 미측정. 스키마 변경 없음.

DashboardMySqlTests는 격리 DB에서 KST 자정·기간 경계, 상태별 집계와 환불·면제·만료를 검증한다. UgcMySqlTests에서 HTTP 접근 및 권한 회수 확인. search-home과 member-lifecycle Playwright 시나리오에서 실제 API 연결 및 모의 오류·빈 기간·새로고침을 구분한다.
