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

첫 Chromium 전체 실행에서는 70건이 통과했고, 두 가지 403 경합 수정 중 첫 수정만 적용된 상태에서 기존 실패 사례와 새 다중 탭 세션 동일성 단언이 실패했다. 두 번째 수정 후 같은 세 가지 브라우저 회귀가 모두 통과했다. 격리 Chromium에서 기존 실패 사례를 `--repeat-each 30 --workers 5`로 실행해 30회 모두 통과했다. 이는 이 환경의 관측값이다.

## 로그인 세션 조회와 폐기

세션 한 개는 Refresh family 한 개다. 물리적인 기기 한 대에서 브라우저나 브라우저 프로필마다 여러 family를 만들 수 있다. 최초 인증 시 실제 로그인 수단과 소셜 계정의 내부 연결 번호를 기록한다. 정상 회전은 마지막 갱신 시각만 변경한다. V24 이전 family는 출처를 추정하지 않고 `LEGACY_UNKNOWN`으로 유지한다.

브라우저와 운영체제는 최대 512자이며 제어문자가 없는 User-Agent를 열거형 값으로 분류한다. 원본 헤더, IP, 위치, 기기 고유 ID 및 OAuth 제공자 식별자를 세션 목록이나 감사에 저장하지 않는다. 시작이나 갱신 시각을 모르는 경우 화면에 알 수 없음으로 표시한다. 갱신 시각은 방문 기록의 의미를 갖지 않는다.

| 요청 | 동작 |
| --- | --- |
| `GET /api/auth/sessions` | 같은 회원·family를 가리키는 JWT와 활성 Refresh 쿠키로 현재 세션 및 다른 활성 세션을 조회한다. |
| `DELETE /api/auth/sessions/{id}` | 본인 세션만 폐기한다. 이미 종료됐지만 행이 남아 있으면 부수 효과 없이 처리한다. 타인·미존재 ID는 404를 반환한다. |
| `POST /api/auth/sessions/revoke-others` | 현재 family를 보존하고 다른 활성 family를 폐기한다. |
| `POST /api/auth/sessions/revoke-all` | 현재 family를 포함해 활성 family를 폐기한다. |

변경에 기존 CSRF 검사를 적용한다. 일괄 폐기에는 확인값을 요구한다. 로그인 수단을 변경하는 작업과 동일한 재인증을 요구하지 않으므로 NAVER 단독 회원도 분실 기기의 세션을 종료할 수 있다. 읽기 분당 60회, 변경 분당 10회는 공유 MySQL 구현의 기술 기본값이다. 초과 응답은 `429`와 `Retry-After`를 반환한다. 운영 임계값과 추가 Nginx 정책은 운영 데이터와 승인 후 결정한다.

서버가 현재 family를 폐기한 응답에서 HttpSession 및 Refresh 쿠키를 정리한다. 프런트엔드는 쿠키에 영향을 줄 수 있는 변경을 Web Lock에서 처리하고, 성공 시 다른 탭에는 토큰이 없는 상태 알림만 보낸다. 응답 유실 시 같은 변경을 재전송하지 않고 목록 또는 연결 상태를 다시 확인한다. 현재 family가 폐기됐으면 남은 수단으로 로그인한 뒤 확인한다.

## 폐기 보장과 잠금

Bearer 요청에서 MEMBER와 JWT가 가리키는 활성 family를 한 쿼리에서 확인한다. 이전 경로는 회원 행과 역할을 읽었다. 새 쿼리는 MEMBER와 family의 기본 키를 사용하며, 역할을 별도로 읽던 호출을 제거한다. 온보딩 완료 확인과 관리자 기능의 현재 권한 검사는 각각 필요한 위치에서 유지한다. 폐기 커밋 이후 들어오는 `/api/user/**`, `/api/recommend/**`, UGC와 관리자·첨부 요청은 거부한다. 커밋 전에 인가가 완료된 작업은 서비스별 기존 동작을 따른다.

서명은 유효하지만 `refresh_family`가 없는 기존 JWT는 API 인증에서 401을 받는다. 유효한 기존 Refresh 쿠키로 회전하면 같은 family에 claim이 있는 토큰을 발급한다. 기존 Refresh 수명, JWT 기본 15분 및 엄격한 재사용 폐기 정책을 유지한다. JWT 키 회전, `kid` 및 복수 서명키 정책은 별도 변경에서 다룬다.

향후 키를 회전할 때 두 슬롯이 구·신 검증 키를 받아들이는 상태에서 발급 키만 먼저 변경한다. `kid`로 검증 키를 선택하고, 알 수 없는 키 ID와 알고리즘을 거부한다. 구 키로 발급할 수 있는 마지막 시각부터 JWT 최대 수명과 허용 시계 오차를 지난 뒤 구 검증 키를 제거한다. 전환이나 롤백으로 폐기된 family가 다시 활성화되면 안 된다.

회원 변경은 MEMBER 잠금으로 직렬화하며 family와 토큰을 뒤에서 잠근다. 같은 회원의 일괄 폐기는 family ID 순서로 적용한다. 전체 로그아웃과 경합한 로그인은 회원 잠금에서 선형화된다. 폐기 트랜잭션 뒤에 정상 인증되어 발급된 새 family는 그 폐기 대상에 포함되지 않는다. 외부 OAuth 교환은 DB 잠금 밖에서 수행한다. 이미 실행된 외부 작업이 있을 수 있는 오류는 자동 재실행하지 않는다.

소셜 해제는 다른 로그인 수단, 현재 family, 확인된 연결 번호와 재인증을 다시 검증한 뒤 대상 연결에서 시작한 family와 `LEGACY_UNKNOWN` family를 폐기한다. 해제, 폐기, intent 완료 및 성공 감사는 같은 MySQL 트랜잭션에 속한다. 비밀번호 세션과 해제 대상이 아닌 연결에서 발급한 알려진 family는 유지된다. 폐기된 family는 계정 변경 증적을 다시 사용할 수 없다. 정리 작업은 기능 비활성 중에도 만료·폐기된 intent의 임시 데이터를 100건씩 지우고 감사 행을 유지한다.

관리자 정지 UI는 후속 작업이다. `RefreshTokenService.suspendMember`는 상태 변경과 현재 활성 family의 폐기를 원자적으로 처리한다. 정지 상태에서 새 로그인·Refresh·인증 API를 거부하고, 정지 해제가 기존 family를 복원하지 않는다. 운영 감사 및 세션 데이터의 보존 기간과 회원 삭제 시 FK 처리 정책은 AUTH-NEXT-10에 남긴다.

## QA와 운영 전환

- 로컬·Cloud에서는 격리 MySQL과 모의 공급자로만 검증한다. 기존 전 테스트와 함께 결정적 CSRF 재현, Chromium의 다중 탭·로그아웃·세션 관리, 교차 JVM의 연결 해제 롤백과 성공 후 폐기, V24→V25 및 회원·연결·원장 보존을 우선한다.
- Antigravity는 동일 head에서 같은 명령을 실행한다. 브라우저에서 320·390·768·1440px의 세션 화면과 확인 대화상자, 재로그인 경로를 확인한다. 핵심 경합 외 장시간 장애 및 기기 조합은 AUTH-NEXT-11에서 점검한다.
- 새 계약이 적용되면 V24 이하의 슬롯은 폐기된 JWT를 수용할 수 있다. 기존 슬롯 배수와 새 호환 기준선 준비는 [Blue/Green 운영 런북](../operations/JENKINS_BLUE_GREEN.md)을 따른다.
- AUTH-NEXT-09의 개인화 작업에도 회원 및 family에 의한 비공개 데이터 격리가 적용된다. AUTH-NEXT-10은 상태 변경 서비스, 삭제 및 보존 정책을 이어받는다. 실제 OCI ARM64 자원, 공급자 콘솔·계정 연결·해제 플래그, 운영 임계값과 CI/CD 구축은 별도 승인 대상이다.

격리 MySQL 8.4의 `EXPLAIN`에서 인증 조회는 `MEMBER`와 `AUTH_TOKEN_FAMILY`의 `PRIMARY`를 각각 한 행 조회했다. 세션 목록은 `atf_member_active`의 범위 조회를 사용하고 마지막 갱신 기준 정렬은 `filesort`로 수행했다. 이 조회 계획은 운영 지연이나 풀 수용량의 측정값으로 사용하지 않는다.
