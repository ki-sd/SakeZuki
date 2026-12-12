# AUTH-NEXT-10B 회원 상태 관리와 탈퇴 보안

## 상태와 정책 경계

`MEMBER.status`에서 `ACTIVE → SUSPENDED → ACTIVE`와 `ACTIVE → WITHDRAWN`을 지원한다. 정지는 활성 family를 폐기하고 해제 뒤에는 새 로그인이 필요하다. 탈퇴는 철회나 재활성화 경로가 없다. V26은 계정 상태와 별도로 `MEMBER_WITHDRAWAL`에 확정 시각, 영속 정리 상태와 선택적인 물리 삭제 예정 시각을 둔다. 초기 정리 상태는 `PENDING`이며 삭제 예정값을 채우지 않는다.

`MEMBER_WITHDRAWAL_ENABLED`와 `MEMBER_ADMIN_ENABLED`는 기본 false다. 10C의 데이터 정리·복구 계약과 이용 정책이 준비되기 전에는 운영 탈퇴를 열지 않는다. `MEMBER_WITHDRAWAL`은 10C의 작업 대상이다. 이번 변경에 개인정보·R2 객체의 삭제 실행기, 물리 삭제, 재가입 판정, 무료 혜택 제한이나 HMAC 이력은 포함하지 않는다. 30일 물리 삭제는 검토 후보로 남긴다.

## API

| API | 계약 |
| --- | --- |
| `POST /api/auth/account-security/withdrawal` | Bearer·현재 Refresh family·CSRF·요청 제한을 적용한다. 인증 수단이 있으면 목적이 `WITHDRAW`인 intent와 조회용 비밀값을 발급한다. |
| 기존 `/api/auth/account-security/intents/{id}/password`, `/oauth`, `DELETE .../{id}` | 탈퇴 intent도 같은 비밀번호 검증, Google OIDC 인증 시각·state·nonce·PKCE, 취소 경로를 사용한다. 기존 연결 확인 API와 탈퇴 확인 API는 서로의 증적을 수락하지 않는다. |
| `POST /api/auth/account-security/withdrawal/{id}/confirm` | 명시적 동의와 같은 회원·family·목적의 증적을 재검사한다. 커밋 뒤 Refresh 쿠키와 현재 HTTP 세션을 정리하고 접수 여부만 반환한다. |
| `POST /api/auth/account-security/withdrawal/receipt` | Bearer를 생략하고 새 CSRF 토큰으로 조회할 수 있다. 본문의 256비트 비밀값을 해시로 대조하며 `accepted`만 반환한다. 별도의 개인정보 조회 권한은 없다. false 또는 일반 401로 성공을 단정할 수 없다. 유효 기간은 해당 10분 intent의 잔여 시간이며 정리 완료를 뜻하지 않는다. |
| `GET /api/admin/members`, `GET /api/admin/members/{id}` | 회원 번호 정확 일치 검색, 상태·종류 필터, 커서와 최대 100건 페이지, 로그인 수단 종류와 활성 세션 수. 이메일·외부 ID·비밀번호 해시·토큰 등은 응답에 포함하지 않는다. |
| `POST /api/admin/members/{id}/actions` | 명시적 Bearer와 현재 DB 관리자 권한을 요구한다. `SUSPEND`, `RESUME`, `REVOKE_SESSIONS` 및 허용된 사유 코드로만 조치한다. 인증 상태와 관리자 감사를 같은 트랜잭션에 기록한다. 강제 탈퇴, 권한 변경, 복구, 수동 크레딧은 범위 밖이다. |

Google은 기존 별도 재인증 설정과 실제 등록이 필요하다. NAVER 전용 회원의 일반 OAuth에는 신뢰할 재인증 시각이 없고, 정지 회원은 활성 family 검사를 통과하지 못한다. 복수 수단이 있으면 기존 비밀번호나 검증된 Google 연결을 선택할 수 있다. NAVER 전용 또는 정지 회원의 보조 절차는 승인 전에는 제공하지 않는다.

## 트랜잭션과 경합

- `AccountSecurity`는 관리자 가용성 보호 행 → MEMBER → family → intent 순서로 잠근다. 증적은 목적·회원·family·기한에 묶고 현재 비밀번호 stamp 또는 Google 연결을 다시 확인한다. 상태·탈퇴 시각·정리 요청·기존 family 및 대기 intent 폐기·감사를 한 트랜잭션으로 커밋한다. 실패 시 모두 롤백되고 기존 증적을 유효 기간 안에 다시 제출할 수 있다. 이미 커밋된 요청은 재로그인이나 새 탈퇴 요청 대신 receipt로 확인한다.
- `MemberLifecycle`은 DB 공용 잠금 행을 먼저 잡고 행위자·대상 회원을 번호순으로 잠근 뒤 현재 활성 family와 역할 행을 확인한다. 관리자 자기 정지, 마지막 활성 관리자 상실, 탈퇴 회원의 정지 해제를 차단한다. 관리 화면의 권한 부여·회수는 지원 범위 밖이다. 역할을 바꾸는 후속 경로가 있다면 같은 공용 잠금 규칙이 필요하다.
- 일반 발급·Refresh, 소셜 로그인 인수, 계정 연결 확인, 온보딩·지급, 추천 예약 및 제보/첨부 생성은 기존 MEMBER 잠금·활성 검사와 함께 동작한다. 커밋 후 들어온 JWT는 기존 필터의 상태·family 검사에서 거부된다. 기존에 시작된 추천 예약은 원장 정합성을 유지하도록 완료/복구할 수 있고 결과 접근은 차단된다. 신규 본인확인 challenge 저장은 외부 응답 후 상태를 다시 잠근다. 공개 승인 경로는 관리자·제보자 행을 번호순으로 잠가 탈퇴 후 새로운 게시를 거부한다. 이미 발생한 외부 저장과 개인 이관 Tool의 개별 실행 종료, 고아 객체 정리는 10C에서 다룬다. 이 변경은 모든 진행 중 요청을 중단시키는 장치가 아니다.

## V26 및 운영 호환

기존 V1–V25 파일은 유지한다. V26은 기존 계정 보안 intent에 탈퇴 목적·비밀값 해시를 추가하고, 관리자 공용 잠금·감사 및 탈퇴 상태 테이블을 추가한다. 기존 회원 상태·로그인 식별자·family와 크레딧을 변환하지 않는다.

readiness는 V26 테이블과 공용 잠금 행을 확인한 뒤 양쪽 플래그가 포함된 수명주기 계약을 반환한다. 배포 엔진은 양 슬롯의 계약을 비교하고 기존 Flyway tree 변경 차단을 유지한다. 운영 V25에서 승인된 백업·복원 리허설과 쓰기 배수 후 별도 migrator로 전환하고, 동일 정책의 V26 호환 기준선을 검증한다. V25 바이너리는 V26 롤백 후보로 사용하지 않는다. 스키마 또는 상태 쓰기 이후에는 단순 바이너리 롤백이나 Flyway repair로 상태를 되돌리지 않는다. [운영 전환 경계](../operations/JENKINS_BLUE_GREEN.md)

## 검증 및 인수인계

10C 구현, 운영 활성화 및 데이터 파기 경계는 [탈퇴 정리와 최초 혜택](AUTH-NEXT-10_WITHDRAWAL_CLEANUP.md)을 따른다.

격리 MySQL에서 목적·소유권·만료·일회 사용, 롤백·응답 유실 판정, 모든 family와 기존 JWT, 새 토큰 발급·갱신·추천 예약 경합, 관리자 권한 및 교차 정지를 검증한다. 대표 제보 승인·목록과 기존 인증 계약을 함께 사용하며 전체 회귀는 GitHub Actions를 따른다.

10C에서는 정리 작업의 lease·재실행, 개인정보·크레딧·개인 추천·권리 이력과 연결 참조, 백업 복원 후 정리 이력 재적용, 실제 물리 삭제, 재가입 혜택 정책을 완성한다. 보존 기한, 잔여 무료 크레딧 소멸, 승인 자료의 권리 및 NAVER 전용·정지 회원의 재인증 지원이 승인 항목이다. 10D는 UI와 운영자 동선을 연결한다.
