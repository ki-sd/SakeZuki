# SZ-08 · Concurrent Refresh & Reuse · 보조

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af`

[원본](../source/SZ-08_refresh_concurrency.mmd) · [SVG](../rendered/svg/SZ-08_refresh_concurrency.svg) · [PNG](../rendered/png/SZ-08_refresh_concurrency.png)

## 브라우저에서 줄이는 중복 요청

[AuthProvider.tsx](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/frontend/components/auth/AuthProvider.tsx)는 authStore를 구독하고 bootstrap 및 watchAccountChanges를 실행한다. 세대가 바뀌면 비공개 쿼리를 취소하고 캐시에서 제거한다. [auth.ts](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/frontend/app/api/auth.ts)에서 다음 범위를 구분한다.

| 범위 | 동작 |
| --- | --- |
| 한 탭 | refreshSession은 같은 generation의 진행 중 Promise를 반환한다. 완료 후 참조를 해제한다. |
| 같은 출처의 협력 탭 | locked는 지원 환경의 Web Locks를 이용해 Cookie 변경을 직렬화한다. 대기 탭은 이후 새 Cookie로 다시 회전할 수 있다. Web Locks가 없으면 모듈 내부 Promise 큐만 사용한다. |
| 상태 동기화 | BroadcastChannel이 있으면 계정 변경·세션 폐기·목록 변경을 통지한다. JWT를 탭 사이에 복제하지 않는다. |
| 원 요청 | 취소, Bearer 없음, 401 이외 응답 또는 _authRetried이면 자동 재발급하지 않는다. 세대·회원·취소 상태를 재확인하고 JWT가 이미 바뀌었으면 추가 refresh 없이 한 번 재요청한다. changeLoginSessions 같은 별도 변경 요청은 자동 재생하지 않는다. |
| 복구 실패 | 초기 익명 로딩 실패는 익명 상태로 정리한다. 일반 실패는 같은 세대의 메모리 토큰을 지우고 진행 요청을 중단한다. 만료 조건에 맞는 사케 목록·검색·상세 및 추천 예제 GET만 익명 재시도가 가능하다. |
| 페이지 복원 | bootstrap은 초기 세대에서 한 번 refresh를 시도한다. 미확인 로그아웃, OAuth 콜백, 소셜 가입 화면 등은 건너뛴다. logout은 먼저 로컬 세션을 닫고 sessionStorage에 미확인 표시만 저장한다. 서버 성공 시 표시를 지우며 실패 시 자동 복원을 보류한다. |

## 시퀀스 판독 · 같은 원문이 서버에 두 번 도착한 경우

그림은 클라이언트 직렬화를 벗어나 양쪽이 CSRF와 초기 조회를 통과한 한 가지 순서다. A와 B는 요청을 나타내며 별도 서버를 필요로 하지 않는다. HTTP 응답 도착 순서는 달라질 수 있다.

1. A가 [MemberMapper](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/member/mapper/MemberMapper.java).lockStatus → [RefreshTokenMapper](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/mapper/RefreshTokenMapper.java).lockFamily → lockToken 순으로 SELECT FOR UPDATE를 수행한다. B는 회원 잠금부터 기다린다. 최초 비잠금 조회 결과는 사용 여부의 최종 판정이 아니다.
2. A가 AUTH_REFRESH_TOKEN.used를 TRUE로 바꾸고 AUTH_TOKEN_FAMILY.last_refresh_at_epoch와 새 해시를 같은 트랜잭션에 기록한다. 먼저 커밋한 요청은 새 JWT와 Cookie를 받을 수 있다.
3. B는 잠금으로 다시 읽어 사용된 토큰을 확인한다. [RefreshTokenService](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/service/RefreshTokenService.java).rotate는 유효한 해당 family 하나에 REFRESH_REUSE_DETECTED를 적용한다. revokeFamily는 revoked, revoked_at_epoch, revoke_reason을 바꾸고 ACCOUNT_SECURITY_AUDIT.session_id에 폐기 이력을 남긴다([V4](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V4__add_refresh_tokens.sql), [V24](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V24__account_security.sql), [V25](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V25__auth_session_management.sql)). **정상 경쟁과 탈취를 구분하는 유예 시간이나 이전 성공 응답 재전송은 없다.**
4. InvalidRefreshTokenException에 대한 noRollbackFor로 폐기가 커밋된다. [AuthController](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/controller/AuthController.java).refresh는 인증 예외에 Refresh Cookie Max-Age=0을 보내고 [ControllerException](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/commons/ControllerException.java).authentication이 401을 반환한다. 누락·형식 오류·미등록·이미 폐기·만료는 재사용으로 새롭게 기록하지 않는다.
5. [ActiveMemberFilter](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/security/ActiveMemberFilter.java)와 findSessionMember는 다음 요청에서 같은 family의 기존 JWT와 방금 받은 JWT를 모두 거절한다. 다른 로그인 family는 이 재사용 처리의 대상이 아니다. 이미 필터를 통과한 요청의 취소나 응답 도착 순서는 보장하지 않는다.

## 폐기 범위

- 정상 logout은 Refresh Cookie로 찾은 family를 폐기하고 [AuthCookies](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/controller/AuthCookies.java).clear로 Cookie 삭제와 Servlet 세션 무효화를 수행한다. 원문이 없거나 매핑이 없으면 서버가 폐기할 family를 특정하지 못한다. 204 응답만으로 모든 기기의 폐기를 뜻하지 않는다.
- [SessionManagement](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/account/SessionManagement.java).revoke / revokeMany는 현재 회원·JWT family와 Cookie를 확인한 뒤 본인 세션 하나, 다른 세션들 또는 전체를 대상으로 한다. 연결 해제 시 revokeByConnection은 해당 연결과 LEGACY_UNKNOWN을 대상으로 한다.
- [MemberLifecycle](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/account/MemberLifecycle.java)의 정지와 관리자 일괄 폐기, [AccountSecurity](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/account/AccountSecurity.java).confirmWithdrawal의 WITHDRAWN 전환은 해당 회원의 활성 family들을 폐기한다([V26](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V26__member_lifecycle.sql)). 복구 후에도 폐기된 family가 다시 활성화되지 않는다. 만료는 조회 시 차단하고 cleanup은 86400000ms 고정 지연으로 만료 행을 정리한다.
- [발급·Cookie·CSRF](SZ-08_authentication_refresh_rotation.md)와 [Blue/Green 및 역할 검사](SZ-08_authorization_boundaries.md)를 함께 참조한다. 서버 인스턴스 사이의 보호는 같은 MySQL에 접근한다는 조건에 의존한다.

## 검증과 생략

[AuthMySqlIntegrationTests](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/AuthMySqlIntegrationTests.java).concurrentRotationCommitsReplayRevocationUnderMySqlRepeatableRead, [RefreshTokenServiceTests](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/RefreshTokenServiceTests.java)의 만료·폐기 및 logoutRevokesEntireFamilyIncludingRotatedTokens, [auth.test.mjs](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/frontend/tests/auth.test.mjs)의 동시 병합·401 재시도·늦은 응답·미확인 로그아웃 사례를 정적 검토했다. 도식에서는 CSRF 사전 요청, 잠금 대기 오류, 네트워크 응답 순서 변형을 생략했다.

## 재현과 자체 QA

Cloud 번들 Mermaid(artifact-tool 2.8.184, mermaid.core-PF6TU7J5) 및 Chromium 156.0.8078.79를 사용했다. docs/portfolio/v3에서 [B02 어댑터](../reports/B02.md)를 추출한다.

```bash
export NODE_PATH=/opt/codex/runtimes/codex-primary-runtime/dependencies/node/node_modules
adapter=$(mktemp --suffix=.cjs)
sed -n '/^const { chromium }/,/^JS$/{ /^JS$/d; p; }' reports/B02.md > "$adapter"
node "$adapter" source/SZ-08_refresh_concurrency.mmd rendered/svg/SZ-08_refresh_concurrency.svg sequence rendered/png/SZ-08_refresh_concurrency.png
```

고정 코드·SQL 대조, 구문, SVG 직접 열기, PNG 판독은 PASS다. 프런트엔드 모의 테스트 27건은 PASS다. 백엔드 테스트 신규 실행, 실제 토큰·운영 환경·외부 인증 검증은 UNVERIFIED다. [B05](../reports/B05.md)에 자체 QA 항목을 기록했다.
