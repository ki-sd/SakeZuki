# AUTH-NEXT-14 공개 베타 약관과 개인정보 처리방침

기준 main은 PR #73 병합본 `b6cf8620abc243ba9728bca41b6bd8938afc91b8`이다. 운영자가 확인한 A1-2 Green 108·V29는 CLOSED, 데모 OFF다. GOOGLE_BETA 지원 release.py 설치와 Search Console 인증 경로 구성을 마쳤다. 운영자가 전용 Google 프로젝트의 OAuth 클라이언트 발급·게시와 Turnstile 위젯 발급을 확인했다. 신규 자격증명은 서버 미적용이며 실제 인증과 검증은 미실행이다. 이 PR은 공개 전 초안이다.

## 구현과 안내 대조

- [가입 원칙](AUTH-NEXT-01_POLICY.md)과 [베타 계약](AUTH-NEXT-13_GOOGLE_BETA.md) 기준으로 SignupPolicy가 이메일·NAVER 신규 가입을 거부한다. OAuth2LoginSuccessHandler는 Google subject와 검증된 경우의 이메일, 이름을 가입 흐름에 전달한다. 가입 화면에서 이름을 바꿀 수 있고 AuthServiceImpl은 제출한 이름·선택 전화번호, 두 동의 버전과 시각을 기록한다. 사진을 회원 프로필로 저장한다고 안내하지 않는다. 기존 로그인은 유지한다. PASS·성인인증·PG를 제공하지 않는다.
- OnboardingService의 표시 이름, 취향과 목적, 개인화 선택, 고정 예시 확인을 거친다. OnboardingVerification이 토큰 재사용, hostname·action·cData와 유효성을 검사한다. CreditTransactions.completeOnboarding이 현재 동의 버전과 진행·검증 상태를 재검사한다. 가입 시 0, 최초 지급 10, 지급 후 14일·한국 날짜 기준 하루 3회는 신규 지급분 기준이다. 기존 회원의 잔액과 지급분을 바꾸지 않는다. 새 추천은 공용 캐시 적중 시에도 1개를 예약하며 실패 시 원래 지급분과 날짜 슬롯으로 복구한다. 복구 시 이미 만료된 지급분은 다시 사용할 수 없다. 완료 기록 무료 열람 30일(CREDITS_HISTORY_RETENTION=30d)은 전체 기록·백업의 파기 기한이 아니다.
- [Gemini 요청 대조](../qa/RECOMMEND-QUALITY-01A_PREPARATION.md)와 GeminiRecommendServiceImpl 기준으로 음식→사케 생성 시 기존 방식은 자유 문구와 상품명·번호·분류·수치 등을 전송한다. 새 방식은 PairingFood 정제 조건과 후보 번호·분류·수치만 보내며 개인화는 서버에서 처리한다. 사케→음식은 상품명·양조장·제품 특성을 사용한다. 공용 결과 재사용과 고정 예시는 추가 생성이 없다. 실제 활성 엔진은 미확인이다. 기존 공용 캐시의 음식명·추천 이유에 섞인 개인정보는 탈퇴만으로 제거되지 않는다. 신고 시 접근을 제한하고 해당 캐시와 복원 시 재처리 범위를 확인한다.
- OCI에서 서비스와 DB를 운영한다. ClientDevice는 브라우저와 OS를 구분한다. nginx/policies.conf는 IP로 요청을 제한하며 접근 기록에 메서드·일부 가린 경로·상태·소요 시간을 쓴다. 쿼리 문자열·IP·쿠키를 이 형식에 넣지 않는다. 경로에 식별자가 남을 수 있고 다른 로그까지 비식별을 보장하지 않는다.
- AttachmentService와 이미지 승인 경로는 비공개 STAGING과 공개용 DELIVERY를 구분한다. R2에는 저장용 키와 이미지가 전달될 수 있다. 공개 권리 중단은 파일 삭제와 구분한다. 이미지 접수 및 역할별 실제 운영 설정은 미확인이다.

## 공개 전 운영자 결정

공식 주소는 https://sakezuki.duckdns.org 이며 서비스·개인정보 문의는 sakezuki.contact@gmail.com 으로 통일한다. 운영자는 메일 수신과 응답 담당, 표시할 운영자 정보, 실제 개시일, 문서 원본과 최종 버전을 확정한다. 현재 페이지에 표시한 후보와 시행일 안내를 확정 문구로 바꿔 CLOSED 상태로 먼저 배포한다. 페이지는 정적 문구이며 아래 서버 설정을 바꿔도 자동 갱신되지 않는다.

탈퇴 메뉴가 없거나 재인증이 어려우면 메일로 접수한다. 요청 범위와 최소한의 회신 정보를 확인하고 비밀번호·인증 코드·신분증 원본은 요청하지 않는다. 메일 주소만으로 소유자를 확정하지 않는다. 기존 인증 경로로 확인할 수 있으면 마이페이지 재인증과 확정으로 안내한다. 불가능하면 운영자가 대체 확인 수단과 안전한 처리 절차를 결정해 진행 상황을 회신한다. 이메일 자동 처리나 관리자 강제 탈퇴 기능은 없다. 확인 없이 DB를 직접 지우거나 완료로 회신하지 않는다. 처리 후 접근 차단과 정리 상태, 남는 자료·보존 근거를 확인해 안내한다. 문의 메일 자체의 접근·파기 기준도 정한다.

## 공급자 공식 정책 확인

적용 프로젝트·계약과 최신 공식 문서를 대조한다. 아래 링크는 확인 대상이며 실제 계약이나 이전 국가를 확정한 근거가 아니다.

- [Google OAuth](https://developers.google.com/identity/protocols/oauth2/policies)에서 실제 범위·브랜딩·도메인·정책 URL 및 외부 접근 확인
- [Gemini](https://ai.google.dev/gemini-api/terms)에서 사용 프로젝트의 과금 구분, 모델 개선 활용·검토·보관, 이용 지역 및 미성년 접근 제한 확인
- [Turnstile](https://www.cloudflare.com/turnstile-privacy-policy/) 브라우저 신호와 검증 처리, [R2](https://developers.cloudflare.com/r2/reference/data-location/) 버킷 위치와 삭제 조건, [Oracle](https://www.oracle.com/legal/privacy/services-privacy-policy.html) OCI 리전·백업 및 서비스 처리 조건 확인

## 법률 검토

[출시 검토](AUTH-NEXT-11_RELEASE_READINESS.md)의 성인 이용 범위와 미성년 접근 가능성은 Google 인증으로 해소되지 않는다. 운영자 표시 의무, 선택 전화번호 수집 목적·최소화, 동의와 고지 구분, 제보 권리, 권리 행사·탈퇴 처리, 보존 근거와 기간을 검토한다. 공급자별 위탁·제3자 제공·국외 이전 해당 여부와 필요한 고지(수신자·국가·항목·목적·시점·방법·기간·거부 방법과 영향)를 확인해 반영한다. 법률 검토나 적합성 확정 전이다.

## 공개 베타 설정 후보

현재 문자열 버전 비교 방식과 상대 경로 계약에 맞춘 제안이다. 확정 전 적용하지 않는다.

```dotenv
IDENTITY_TERMS_VERSION=beta-terms-v1
IDENTITY_PRIVACY_VERSION=beta-privacy-v1
IDENTITY_TERMS_URL=/terms
IDENTITY_PRIVACY_URL=/privacy
AUTH_SIGNUP_MODE=GOOGLE_BETA
DEMO_LOGIN_ENABLED=false
TURNSTILE_ENABLED=true
TURNSTILE_VERIFICATION_ENABLED=true
TURNSTILE_GRANT_ENABLED=true
TURNSTILE_HOSTNAMES=sakezuki.duckdns.org
TURNSTILE_ACTION=onboarding_grant
```

문서가 바뀌면 버전을 올린다. 가입 후 완료 전 버전이 바뀌면 기존 동의로 최초 지급이 거부될 수 있으므로 진행 중 회원과 재동의 동선을 사전에 확인한다. 기존 동의를 임의 갱신하지 않는다. Turnstile 세 값은 위젯 사용·서버 검증·지급을 연결한다. 보호된 backend.env에 TURNSTILE_SITE_KEY·TURNSTILE_SECRET, GOOGLE_CLIENT_ID·GOOGLE_CLIENT_SECRET을 적용하고 GOOGLE_REDIRECT_URI=https://sakezuki.duckdns.org/login/oauth2/code/google 을 대조한다. [13의 설정과 유지보수 절차](AUTH-NEXT-13_GOOGLE_BETA.md)에서 이미 설치한 실행기의 재설치는 생략한다. 정책 일치 검사와 스키마 변경 시 CLOSED 조건을 유지한다. 별도 운영 승인 후 공개 링크, 기존 로그인, 테스트 가입과 검증·지급 1회, 실패 시 CLOSED 복구를 확인한다.

## 별도 기능과 후속 개선

[탈퇴·복원 계약](AUTH-NEXT-10_WITHDRAWAL_CLEANUP.md)을 따른다. 다음은 가입의 필수 스위치가 아니다. 모두 기존 기본값과 실제 운영값을 구분한다.

- MEMBER_INITIAL_BENEFIT_ENABLED=false가 기본이다. 회원 내 INITIAL 중복 방지와 달리 탈퇴 후 같은 소셜 계정 제한은 true일 때 적용한다. InitialBenefit은 MEMBER_INITIAL_BENEFIT_CURRENT_KEY에 대응하는 member-cleanup.keys.<버전>에 JWT와 분리한 32바이트 이상 무작위 키의 Base64 값을 요구한다. 활성·미만료 기록의 이전 키도 유지한다. 소셜 계정별 HMAC은 개인정보로 보호한다. MEMBER_INITIAL_BENEFIT_DAYS=365는 탈퇴 후 기본 설정이며 법정 기간이 아니다.
- MEMBER_WITHDRAWAL_ENABLED=false와 MEMBER_CLEANUP_ENABLED=false가 기본이다. 자동 접수에는 정리 Worker와 지원되는 재인증 구성이 필요하다. 접수를 닫아도 기존 작업 처리는 유지한다. WithdrawalScrub과 Worker는 세션·회원 식별 정보·개인 기록 정리, 예약 정산과 잔액 소멸, 미승인 첨부 정리 후 회원 삭제를 처리한다. 승인 자료와 유효한 공개 참조는 보호한다.
- MEMBER_CLEANUP_POLICY_VERSION=withdrawal-v1, MEMBER_CLEANUP_TARGET_DAYS=30, MEMBER_CLEANUP_EVIDENCE_DAYS=90, MEMBER_CLEANUP_BACKUP_DAYS=30은 기술적 목표와 증적 설정이다. 실제 백업 회전·법적 보존 기한을 뜻하지 않는다. 복원 시 공개 전에 최신 탈퇴·혜택 제한·권리 중단 내역을 재적용하고 재노출 여부를 검증한다. PASS·PG 도입과 재인증 보조 수단은 별도 과제다.

## 검증 기록

로컬 TypeScript, 변경 경로 ESLint와 인증·크레딧 Node 테스트 31건이 통과했다. Impeccable 변경 경로 검출은 0건이다. auth.spec.ts의 비로그인 320px 검사는 두 문서의 공개 접근·연락처·가로 넘침과 무료 지급 안내를 확인한다. 기존 가입 링크·동의·버전 전달 검사와 서버 검증은 유지한다. 최종 SHA의 실제 CI 결과는 PR 본문에 기록한다.
