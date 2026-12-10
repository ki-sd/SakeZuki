# AUTH-NEXT-08 세션 및 기기 관리

## Refresh와 CSRF

기존 `POST /api/auth/refresh`는 로그인 응답을 만드는 `complete`를 호출했다. `complete`는 Refresh 쿠키를 반환하기 전에 HttpSession을 무효화한다. Spring Security의 `HttpSessionCsrfTokenRepository`도 이 세션을 사용하므로, 먼저 저장해 둔 CSRF 값은 정상 Refresh가 완료되는 순간 유효성을 잃었다. 새 Refresh 쿠키를 가진 다음 요청도 이때 403을 받을 수 있었다.

| 순서 | 수정 전 | 수정 후 |
| --- | --- | --- |
| 요청 A가 CSRF 값을 확보하고 대기 | 현재 HttpSession에 저장 | 현재 HttpSession에 저장 |
| 요청 B가 정상 Refresh | 200, Refresh 쿠키 회전, HttpSession 무효화 | 200, Refresh 쿠키 회전, HttpSession 유지 |
| 요청 A가 현재 쿠키와 이전에 확보한 CSRF로 Refresh | 403, Refresh 서비스 진입 전 거부 | 200, 같은 family에서 다음 Refresh 쿠키 발급 |

`AuthSecurityTests.refreshPreservesCsrfForRequestQueuedBeforeAnotherRotation`에서 수정 전 `sessionInvalidated=true`, `refreshServiceCalls=1`, HTTP 403을 확인했다. 수정 후 같은 테스트가 통과했다. 이 재현의 403은 CSRF 필터에서 발생했다. Refresh 소비·재사용 및 폐기된 family 검사는 요청이 필터를 통과한 뒤 서비스에서 수행한다.

첫 수정 뒤 Chromium에서 기존 Refresh 403이 다시 발생했다. 기존 CSRF 쿠키를 가진 `GET /api/user/me`가 별도의 `JSESSIONID`를 반환하는 것을 프록시를 거치지 않은 Tomcat에서도 확인했다. API 체인의 `sessionCreationPolicy(STATELESS)`는 Spring Security 7.1에서 암묵적인 `SessionManagementFilter`를 활성화한다. 인증 정보를 세션에 저장하지 않는 API에서도 이 필터가 Bearer 요청을 세션 로그인으로 처리하여 세션 ID를 변경하고 CSRF 값을 지웠다. `AuthSecurityTests.bearerReadDoesNotRotateSessionOrClearCsrfBeforeQueuedRefresh`는 쿠키로 성립한 세션에서 Bearer 읽기를 기존 CSRF 발급과 다음 Refresh 사이에 배치한다. 수정 전에는 `bearerReadChangedSessionId=true`와 HTTP 403을 확인했다.

API 체인은 `requireExplicitAuthenticationStrategy(true)`로 암묵적인 세션 처리를 끈다. 기존 `NullSecurityContextRepository`, `NullRequestCache`, Bearer 요청 범위 인증 및 `/api/auth/**`의 CSRF 검증을 유지한다. 일반 OAuth의 `changeSessionId()`와 로그인·로그아웃 처리의 명시적인 HttpSession 무효화는 계속 적용한다.

| 대안 | 판단 |
| --- | --- |
| 정상 Refresh에 한해 HttpSession 유지 | 채택. 토큰 회전의 수명을 CSRF 세션과 분리한다. 로그인, OAuth 교환 및 로그아웃에서는 기존 경계에서 세션을 무효화한다. |
| CSRF에 별도의 수명과 세션 경계 적용 | 채택한 구조가 회전과 경계를 분리하므로 추가 수명 설정이 필요하지 않다. |
| CSRF 저장소 교체 | 기존 JDBC 공유 HttpSession과 직렬화 계약을 재사용한다. 별도 저장소는 OAuth state와 계정 전환 경계에 대한 추가 검증이 필요하다. |
| 서버 동작 유지 및 브라우저 재시도 | 탭 간 Web Locks와 동일 탭 single-flight는 쿠키 갱신 순서를 제어하는 데 사용한다. 세션 무효화 원인은 서버에서 수정한다. 일반 403과 응답 유실은 자동 재시도하지 않는다. |

Spring Security의 CSRF 검사, 로그인 시 세션 교체, OAuth state와 OIDC nonce, JWT 만료 및 Refresh Token Rotation은 기존 계약을 따른다. 소유한 family의 정상 회전은 기존 계정 변경 intent의 결합을 유지한다. 기존 토큰의 재사용은 허용 유예 없이 처리한다.

인증 요청은 Web Lock을 획득한 뒤 현재 인증 세대를 검사하고 CSRF를 발급받는다. 쿠키가 바뀌는 HTTP 응답과 `/me` 확인까지 같은 잠금 안에서 처리한다. 탭 간 메시지는 계정 변경 알림 한 종류만 사용하고 수신 탭은 기존 인증 상태와 비공개 캐시를 버린다. BroadcastChannel이 없는 브라우저는 이 알림을 받을 수 없다. Web Locks가 없는 브라우저에는 탭 내부 큐만 적용되며, 탭 간 동시 요청에 대한 서버의 엄격한 재사용 검사는 계속 적용된다.

로그아웃은 서버 응답을 기다리는 동안에도 현재 탭의 비공개 상태를 닫는다. 응답을 받지 못하면 서버 폐기를 확인할 수 없다는 실패 메시지를 표시한다. 현재 탭의 `sessionStorage`에는 완료 확인이 필요한지 여부만 기록한다. 이 탭을 새로고침해도 기존 쿠키로 자동 복원하지 않으며, 명시적인 로그인이나 로그아웃 성공 시 표시를 지운다. 세대가 먼저 바뀐 대기 요청은 실행하지 않으며, 실패한 로그아웃을 자동으로 다시 전송하지 않는다.

재현에는 `cd backend && bash ./gradlew test --tests '*AuthSecurityTests.refreshPreservesCsrfForRequestQueuedBeforeAnotherRotation'`를 사용한다. `python3 -B deploy/blue-green/test_auth_slots.py`는 격리 MySQL에 연결한 두 JVM에서 동일 CSRF 값과 HttpSession으로 양쪽 Refresh를 실행하고, 쿠키 회전 및 이전 토큰 재사용 거부를 검사한다. 계정 변경 검증도 포함하므로 일반 Refresh 이후 기존 intent를 이어서 사용할 수 있는지 확인한다. `python3 -B scripts/test_auth_integration.py --e2e`는 Chromium에서 Web Lock 대기, 서로 다른 탭의 정상 Refresh, 로그아웃 전파 및 로그아웃 응답 유실을 검증한다.
