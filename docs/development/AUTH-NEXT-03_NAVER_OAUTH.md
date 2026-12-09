# AUTH-NEXT-03 네이버 로그인과 독립 QA

기준 main은 `7c5a50e4a1d07123715fe6626d8a20bba71832af`이며 PR #45의 병합 커밋이다. 신규 공개 가입은 AUTH-NEXT-02~06의 검증 및 승인까지 닫는다. [DEC-014](DECISIONS.md) · [신규 가입 게이트](AUTH-NEXT-02_SIGNUP_GATE.md)

이 문서는 AUTH-NEXT-03 당시 계약을 기록한다. V20 이메일 및 외부 ID 계약과 Secret 운영 절차는 [AUTH-NEXT-03A 회원 식별 구조](AUTH-NEXT-03A_MEMBER_IDENTITY.md)를 따른다.

## 제공자 계약

- Google은 Spring OIDC의 기존 state·nonce·서명·issuer·audience·만료 검증을 유지한다. 검증된 이메일과 ID 토큰의 `sub`를 읽는다.
- 네이버는 OAuth 2.0 Authorization Code 흐름을 사용한다. `https://nid.naver.com/oauth2.0/authorize`에서 인증하고, `https://nid.naver.com/oauth2.0/token`에 서버가 `client_id`, `client_secret`, `code`, `state`를 폼으로 전송한다. Bearer access token으로 `https://openapi.naver.com/v1/nid/me`를 조회하고, 성공 코드 `00`과 비어 있지 않은 문자열 `response.id`를 확인한다. 토큰·프로필 호출에는 각각 5초 접속 및 읽기 제한을 둔다. 토큰을 세션이나 서버의 authorized-client 저장소에 보관하지 않는다. 네이버는 별도의 `/oauth2/authorize`와 `openid` 스코프를 사용하는 OIDC 계약도 문서화한다. 현재 연동은 `/oauth2.0/authorize`와 프로필 계약을 사용한다. [공식 개발 가이드](https://github.com/naver/naver-openapi-guide/blob/0eb10b1647e9b9387229011e595d35be6ba7734d/ko/login/devguide/devguide.md) · [API 예제](https://github.com/naver/naver-openapi-guide/blob/0eb10b1647e9b9387229011e595d35be6ba7734d/ko/login/api/api.md) · [프로필 계약](https://github.com/naver/naver-openapi-guide/blob/0eb10b1647e9b9387229011e595d35be6ba7734d/ko/login/profile/profile.md)
- 콜백에서 세션의 등록 ID와 경로를 비교한다. 회원 식별 키는 서버가 확정한 `(provider, provider_user_id)`이다. 기존 연결은 네이버 이메일 등의 프로필 값이 바뀌거나 누락되어도 내부 회원 ID로 로그인한다. 같은 이메일의 기존 계정으로 연결하거나 기존 이메일을 바꾸는 동작은 수행하지 않는다.
- `MEMBER.email`은 필수·고유다. 네이버 프로필에 이메일이 있어도 소유권 확인으로 사용하지 않는다. 격리 테스트 전용 `SOCIAL_PREVIEW`에서만 유효한 형식의 합성 프로필 이메일로 가입을 검증한다. 이메일 누락이나 이메일 충돌은 가입을 거부한다. 실제 신규 가입의 이메일 정책은 별도 결정이 필요하다. 가입 완료 요청에 보낸 제공자·이메일은 식별 정보로 사용하지 않는다.
- 기본 `CLOSED`는 모든 신규 가입을 차단한다. `LEGACY`는 기존 이메일·Google 계약을 유지하고 네이버 신규 가입은 차단한다. `SOCIAL_PREVIEW`에서 Google·네이버 신규 회원에는 V19 cohort와 초기 잔액 0을 적용한다. 최초 지급과 온보딩 완료 전 추천·UGC 쓰기를 차단한다. 배포 바이너리에서 `SOCIAL_PREVIEW`를 설정하면 `CLOSED`로 동작한다.
- 기존 `SOCIAL_ACCOUNT` 제약 `sa_pro_uk`와 V19를 재사용한다. NAVER ID의 조회에는 바이트 일치 조건도 적용한다. 현재 DB의 대소문자 비구분 고유 제약에서 동등하게 비교되는 서로 다른 NAVER ID는 두 번째 가입이 충돌하며 기존 계정으로 해석되지는 않는다. 앱을 변경하거나 이 제약을 확대할 경우 ID 범위 및 기존 데이터 검증이 필요하다. Flyway 변경은 없다.

## 등록과 Blue/Green

1. 관리자가 네이버 개발자 센터에서 별도 승인 후 네이버 로그인 이용 API와 웹 서비스 URL을 등록한다. 제공 정보와 동의 화면을 확인하며 서비스 검수 및 테스트 계정 절차를 따른다.
2. 서비스와 같은 공개 HTTPS origin에 `/login/oauth2/code/naver`를 붙인 정확한 URL을 콜백으로 등록한다. 격리 로컬 테스트에만 루프백 HTTP를 사용한다. 네이버 앱마다 외부 식별자 범위가 달라질 수 있으므로 앱 변경은 별도 검토한다.
3. 양 슬롯의 백엔드 환경에 `NAVER_LOGIN_ENABLED=true`, `NAVER_CLIENT_ID`, `NAVER_CLIENT_SECRET`, `NAVER_REDIRECT_URI`를 같은 값으로 구성한다. 기본값과 누락·형식 오류는 비활성화로 처리한다. 로그인 화면은 백엔드의 활성 상태에 따라 버튼을 표시한다. 비밀은 백엔드 Secret 경로에만 둔다.
4. Readiness의 `oauthProviderContract`는 배포 계약 버전과 활성화 상태 또는 공개 등록 ID·콜백의 비교 식별값을 전달한다. 전환 및 롤백은 활성 슬롯과 후보 슬롯의 가입 정책과 제공자 계약이 모두 일치해야 가능하다. Secret 일치 여부는 환경 공급 단계에서 검증한다. 이전 바이너리는 이 계약을 제공하지 않으므로 자동 교차 전환 및 롤백이 차단된다. 호환 기준선 설정은 승인된 운영 절차로 다룬다. [Blue/Green 런북](../operations/JENKINS_BLUE_GREEN.md)

## 개발·QA 재현

- 구현 진입점은 `SecurityConfig`, `NaverOAuth`, `ProviderBoundOAuthRequests`, `OAuth2LoginSuccessHandler`, `SignupPolicy`, `AuthServiceImpl`이다. 공유 세션은 기존 문자열 기반 `SocialSignupDTO`와 `SocialLoginState`를 사용하며 직렬화 허용 목록을 확대하지 않는다. state, CSRF, 회원 ID 기반 JWT, refresh rotation은 기존 구조를 사용한다.
- `python3 -B scripts/test_auth_integration.py --e2e`로 격리 MySQL, 기존 인증, Google·네이버 cohort 초기 잔액 및 중복 가입을 확인한다. `(cd backend && bash ./gradlew bootJar authE2eClasspath)` 후 `python3 -B deploy/blue-green/test_auth_slots.py`와 `python3 -B deploy/blue-green/test_release.py`를 실행한다. 합성 OAuth 제공자로 양방향 콜백, 교차 슬롯 일회 소비, state·코드 실패, 누락·변경 이메일, 설정 및 구 슬롯 전환 차단을 확인한다.
- 로그인은 기존 컴포넌트 위에 네이버 공식 녹색·흰색과 지정 로고를 쓴다. 로고 픽셀은 공식 가이드의 녹색 버튼 예시에서 그대로 추출했다. Playwright의 320·768·1440px 케이스에서 버튼 숨김·노출, 포커스·키보드 탐색, 가입 제목 줄바꿈과 오류 상태를 검토한다. [공식 브랜드 가이드](https://github.com/naver/naver-openapi-guide/blob/0eb10b1647e9b9387229011e595d35be6ba7734d/ko/login/bi/bi.md)
- 공유 환경에서 기존 Impeccable 4.13.0·엔진 0.1.34를 재사용한다. 로그인 및 소셜 가입 파일에 `context --target`을 적용하고 `detect --json`을 실행한 뒤 Chromium에서 제목, 명암, 터치 영역, 키보드 표식을 별도로 확인한다. [Impeccable 실행 안내](IMPECCABLE.md)

AUTH-NEXT-04는 제공자와 독립적인 내부 회원 ID 및 V19 cohort를 사용해 프로필과 온보딩 진행을 저장한다. 미완료 회원의 추천·UGC 제한과 기존 회원의 잔액·기록은 유지한다. 제공자 이메일 기반 복구, 연결·해제 및 계정 이동은 이후 AUTH-NEXT-07과 정책 결정으로 이어진다.
