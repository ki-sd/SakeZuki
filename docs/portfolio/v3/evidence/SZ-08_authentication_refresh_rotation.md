# SZ-08 · Authentication & Refresh Token Rotation

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af`

[원본](../source/SZ-08_authentication_refresh_rotation.mmd) · [SVG](../rendered/svg/SZ-08_authentication_refresh_rotation.svg) · [PNG](../rendered/png/SZ-08_authentication_refresh_rotation.png)

## 01 · 로그인과 전달

- 비밀번호 로그인은 [AuthController](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/controller/AuthController.java).login → [AuthServiceImpl](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/service/AuthServiceImpl.java).login → AuthenticationManager 순서다. [SecurityConfig](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/config/SecurityConfig.java)의 BCryptPasswordEncoder와 [CustomUserDetailsService](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/security/CustomUserDetailsService.java).loadUserByUsername이 자격 증명과 ACTIVE 상태를 확인한다. 소셜 로그인은 외부 인증을 마친 뒤 POST `/api/auth/social/token`에서 [SocialLoginState](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/security/oauth/SocialLoginState.java).consumeLogin으로 일회성 로그인 정보를 꺼낸다. socialLogin은 회원을 잠그고 기존 연결 번호와 제공자를 재확인한다. [외부 인증과 신규 가입](SZ-08_authorization_boundaries.md)을 참조한다.
- 공통 issue 경로의 [RefreshTokenService](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/service/RefreshTokenService.java).issue는 ACTIVE 회원 행을 잠그고 로그인 한 건을 나타내는 UUID family와 첫 Refresh Token을 저장한다. 비밀번호 경로는 issue의 트랜잭션을 사용하고 socialLogin은 바깥 트랜잭션을 가진다. 로그인 성공 시 revokePrevious가 요청에 실렸던 이전 Refresh Cookie의 family를 폐기하고 complete가 기존 Servlet 세션을 무효화한다.
- [JwtTokenProvider](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/security/jwt/JwtTokenProvider.java).createAccessToken이 HS256 JWT에 issuer, 회원 번호 sub, iat, exp, roles, refresh_family와 존재하는 경우 email을 넣는다. [LoginResponseDTO](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/dto/LoginResponseDTO.java)의 JSON에는 accessToken, tokenType, expiresIn이 포함된다. refreshToken은 JsonIgnore이며 tokenResponse가 Set-Cookie로 전달하고 no-store를 지정한다.

| 데이터 | 저장 위치 및 수명 |
| --- | --- |
| Access Token | [application.yaml](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/application.yaml) 기준 15분. 브라우저의 [auth.ts](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/frontend/app/api/auth.ts) 모듈 메모리에서만 인증 상태로 보관한다. |
| Refresh Token | SecureRandom 32바이트를 패딩 없는 Base64URL 43자로 인코딩한다. 브라우저는 원문을 HttpOnly Cookie로 받는다. MySQL에는 원문에 대한 SHA-256 64자리 hex만 저장한다. |
| 로그인 family | 일반 로그인 기본 30일 절대 만료다. 데모 로그인은 별도 플래그와 24시간 만료를 적용한다. 재발급 시 Cookie Max-Age를 다시 설정해도 DB 만료가 연장되지 않는다. |
| Servlet 세션 | CSRF와 OAuth 요청 등 단기 상태를 보관한다. 기본 세션 타임아웃과 소셜 상태 수명은 각 10분이다. family와 독립적이다. |

## 02 · 보호 API

[auth.ts](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/frontend/app/api/auth.ts)의 accept는 후보 JWT로 GET `/api/user/me`를 호출하고 인증 세대와 회원 번호를 확인한 뒤 메모리에 반영한다. [axios.ts](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/frontend/app/api/axios.ts)의 공용 인스턴스에 등록한 요청 인터셉터는 회원 요청에 Authorization Bearer를 붙인다. [JwtConfig](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/security/jwt/JwtConfig.java)의 서명·시각·issuer·필수 클레임 검증과 요청별 SecurityContext 구성 뒤 [ActiveMemberFilter](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/security/ActiveMemberFilter.java)가 회원 및 family를 DB에서 확인한다. JWT만으로 접근이 결정되지 않는다. [경로별 권한과 소유권](SZ-08_authorization_boundaries.md)을 참조한다.

## 03 · Rotation 성공 경로

1. 현재 Bearer에 대한 첫 유효 401이면 클라이언트가 CSRF 헤더와 Refresh Cookie로 POST `/api/auth/refresh`를 보낸다. 다른 요청이 이미 JWT를 교체했다면 그 JWT로 재시도한다.
2. [RefreshTokenService](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/service/RefreshTokenService.java).rotate는 원문 형식과 해시를 확인하고 [RefreshTokenMapper](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/mapper/RefreshTokenMapper.java).findToken / findFamily로 소유자를 찾는다. [MemberMapper](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/member/mapper/MemberMapper.java).lockStatus, lockFamily, lockToken 순서로 잠금 조회한다. ACTIVE, 미폐기, 미만료, 미사용이 필요하다.
3. 같은 트랜잭션에서 useToken으로 이전 행을 사용 처리하고 refreshFamily로 마지막 갱신 시각을 바꾼 뒤 같은 family에 새 해시를 INSERT한다. [V4](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V4__add_refresh_tokens.sql)의 AUTH_TOKEN_FAMILY.id는 PK, member_no는 MEMBER FK다. AUTH_REFRESH_TOKEN.token_hash는 PK, family_id는 삭제 연쇄 FK다. [V25](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V25__auth_session_management.sql)가 login_method, login_connection_no, last_refresh_at_epoch와 폐기 정보를 추가한다.
4. [AuthServiceImpl](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/service/AuthServiceImpl.java).refresh는 rotate 커밋 **후** 데모 정책과 회원·권한을 다시 읽고 새 JWT를 생성한다. Cookie 응답 및 브라우저 반영도 DB 트랜잭션 밖이다. 응답 유실이 기존 토큰을 되살리지 않는다. [동시 요청과 재사용](SZ-08_refresh_concurrency.md)을 참조한다.
5. accept 성공 후 원 요청을 한 번만 재시도한다. 최초 페이지 로딩의 bootstrap은 별도 복구 경로다.

## Cookie와 요청 출처

[AuthCookies](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/auth/controller/AuthCookies.java).refresh는 sakezuki_refresh에 HttpOnly, SameSite=Lax, Path=/api/auth를 지정하며 Domain을 지정하지 않는다. Secure는 AUTH_SECURE_COOKIES에 따라 달라진다. 기본 false이고 [compose.https.yaml](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/compose.https.yaml) 및 [slot.yaml](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/slot.yaml)은 true다. Servlet 세션 Cookie도 HttpOnly, Lax, 같은 Secure 설정을 사용한다. 이는 배포 파일 기준이며 실제 운영 응답은 확인하지 않았다.

[SecurityConfig](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/config/SecurityConfig.java).apiChain은 기본 CSRF 대상 메서드와 `/api/auth/**`의 교집합에 HttpSessionCsrfTokenRepository를 적용한다. 로그인·refresh·logout도 포함한다. 인증 전용 Axios는 withCredentials를 켜고 GET `/api/auth/csrf`에서 받은 헤더 이름과 토큰을 POST에 사용한다. 정상 refresh는 CSRF 세션을 유지한다. 일반 보호 API는 명시적 Bearer를 사용한다.

[WebConfig](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/config/WebConfig.java).addCorsMappings의 MVC 정책은 /api/**에 설정한 프런트엔드 출처 하나, GET·POST·PUT·PATCH·DELETE·OPTIONS, 모든 헤더를 허용한다. allowCredentials(true)는 지정하지 않았다. 동일 출처 상대 경로를 사용하며 임의의 교차 출처 Cookie 요청이나 모든 preflight 성공을 보장하지 않는다. HttpOnly는 스크립트의 Cookie 직접 읽기를 제한하지만 XSS나 CSRF 위험 전체를 없애지 않는다.

## 검증과 생략

[AuthSecurityTests](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/AuthSecurityTests.java)의 loginRequiresCsrfAndRefreshIsNeverInJson, refreshPreservesCsrfForRequestQueuedBeforeAnotherRotation 및 [AuthMySqlIntegrationTests](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/test/java/com/sakezuki/backend/auth/AuthMySqlIntegrationTests.java)의 emailLoginCsrfCookiesRotationReplayAndLogoutOverRealHttp를 정적 대조했다. 주도식은 정상 흐름에 집중해 데모·신규 가입과 실패 분기를 생략했다.

## 재현과 자체 QA

Cloud 번들 Mermaid(artifact-tool 2.8.184, mermaid.core-PF6TU7J5) 및 Chromium 156.0.8078.79를 사용했다. docs/portfolio/v3에서 [B02 어댑터](../reports/B02.md)를 추출한다.

```bash
export NODE_PATH=/opt/codex/runtimes/codex-primary-runtime/dependencies/node/node_modules
adapter=$(mktemp --suffix=.cjs)
sed -n '/^const { chromium }/,/^JS$/{ /^JS$/d; p; }' reports/B02.md > "$adapter"
node "$adapter" source/SZ-08_authentication_refresh_rotation.mmd rendered/svg/SZ-08_authentication_refresh_rotation.svg flowchart-v2 rendered/png/SZ-08_authentication_refresh_rotation.png
```

고정 코드·SQL 대조, 구문, SVG 직접 열기, PNG 판독은 PASS다. 프런트엔드 모의 테스트 27건은 PASS다. 백엔드 테스트 신규 실행, 실제 토큰·운영 환경·외부 인증 검증은 UNVERIFIED다. [B05](../reports/B05.md)에 자체 QA 항목을 기록했다.
