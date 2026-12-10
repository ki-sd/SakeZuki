# AUTH-NEXT-03A 회원 식별 구조

기준 main은 PR #46 병합 커밋 `23769ee0f9dc24b50b2b485dabe25b0bfa93cc9f`다. 신규 공개 가입은 AUTH-NEXT-04~06 검증과 승인 전까지 `CLOSED`다. [DEC-014 및 후속 승인](DECISIONS.md)

## 이메일과 인증

- 비밀번호 로그인, 일반 이메일 신규 가입, 초기 운영자 생성은 유효한 이메일을 요구한다. 기존 이메일, 비밀번호, 정규화·비교 방식과 고유 제약은 유지한다. 기존 운영 데이터를 가정해 비밀번호·이메일 결합 CHECK를 추가하지 않았다. 서버의 이메일 가입 및 초기 운영자 진입점이 이를 검사한다. 새 DEMO는 생성된 회원 번호와 만료 시각을 사용한다. 기존 DEMO와 합성 주소는 보존한다.
- 소셜 콜백은 제공자와 외부 ID로 연결된 회원 번호를 먼저 조회한다. Google은 OIDC 서명·issuer·audience·만료와 nonce·state를 유지한다. Google의 검증된 이메일은 선택 속성으로 쓸 수 있다. 기존 연결과 격리 `SOCIAL_PREVIEW`는 이메일 누락 또는 미검증이어도 검증된 subject로 진행한다. `LEGACY`의 신규 Google 가입은 기존대로 검증 이메일과 유일성을 요구한다. 이메일 중복은 자동 연결로 이어지지 않는다.
- NAVER 이메일은 콜백과 가입 완료에서 모두 버린다. 연락처 테이블에 따로 저장하면 미검증 값을 보유하는 책임이 생기고, 검증 후 등록은 연락처 인증 정책이 필요하다. 현재는 미저장으로 기존 주소 선점과 복구 수단 오인을 막는다. 격리 신규 회원은 여러 명이 이메일 없이 가입할 수 있다. 이어받은 NAVER 임시 세션의 이메일도 사용하지 않는다.
- 신규 가입 후 인증 주체를 회원 번호로 읽는다. 비밀번호 인증의 입력 식별자는 이메일이며, 인증된 Principal과 JWT `sub`는 회원 번호다. JWT는 DB 이메일이 있을 때만 기존 `email` claim을 포함한다. 서명, TTL, 역할, 갱신·회전·폐기 및 CSRF는 기존 계약이다. `/api/user/me`는 활성 회원 필터가 읽은 현재 이메일을 사용하며 미보유 상태를 JSON `null`로 응답한다. 세션 DTO의 직렬화 형식은 유지한다.
- 회원 번호를 사용하는 활성 회원 인가, 관리자 권한·감사, 본인확인, 크레딧과 추천 기록, UGC 및 이미지 업로드에 이메일 키를 도입하지 않는다. 카탈로그 도구는 Flyway 버전과 회원 PK를 검사한다. Guide 쓰기 사전점검에 V20을 허용했으며 미검토 버전 차단은 유지한다. 프런트 인증 세대·쿼리 키도 회원 번호를 유지한다. 마이페이지는 기존 회원명을 표시하고 주소가 있을 때만 이메일을 표시한다. 헤더의 계정 메뉴는 이메일에 의존하지 않는다. 소셜 가입에서 미제공 이메일은 안내 문구로 표현한다.

## V20과 외부 ID

V20은 `MEMBER.email`의 NULL을 허용하고 `SOCIAL_ACCOUNT`의 두 키 열을 `utf8mb4_0900_bin`으로 바꾼다. PK·FK·`sa_pro_uk`·기존 값·V19 cohort는 그대로다. 일반 이메일 주소의 고유 비교 규칙은 바뀌지 않는다. MySQL 고유 인덱스는 여러 NULL을 허용하며 빈 문자열은 별도 값이다.

| 후보 | 검토 |
| --- | --- |
| `utf8mb4_0900_bin` | MySQL 8.4에서 NO PAD인 utf8mb4 이진 collation. 대소문자, 악센트, 코드포인트 배열과 후행 공백을 구분하며 Unicode 정규화가 없다. 기존 VARCHAR(100), Java String과 MyBatis의 문자열 바인딩을 유지한다. |
| `utf8mb4_bin` | PAD SPACE여서 후행 공백을 구분해야 하는 계약에 맞지 않는다. |
| VARBINARY | 바이트 비교가 가능하다. 최대 100자를 보존하려면 UTF-8 바이트 제한과 변환·JDBC 매핑을 따로 관리해야 한다. |
| VARCHAR에 CAST 또는 별도 키 | 조회 CAST만으로는 DB UNIQUE 계약을 맞출 수 없다. 별도 비교 키는 이행과 매 쿼리의 비용을 추가한다. |

V20 이후 두 열의 직접 동등 비교와 복합 UNIQUE가 같은 규칙을 쓴다. 외부 ID는 trim, 대소문자 변환 또는 Unicode 정규화 없이 보존한다. 애플리케이션은 공백·제어문자·잘못된 surrogate 및 100 코드포인트 초과 입력을 거부한다. MySQL 테스트는 대소문자·악센트·결합 문자·후행 공백, 중복·길이 경계·동시 가입을 검증하며 EXPLAIN의 `sa_pro_uk` 선택을 확인한다. 인덱스가 선택됐다는 사실을 성능 수치로 해석하지 않는다.

## 배포 호환성과 Secret

Readiness는 V20 스키마의 이메일 nullable 설정과 소셜 키 collation을 확인하며 `memberIdentityContract=auth-next-03a:v20`을 반환한다. Blue/Green 전환과 롤백에는 활성·후보의 신규 인증 세대, 가입 정책 및 기존 OAuth 제공자 계약이 모두 필요하다. V19에서 새 바이너리는 준비되지 않으며 V20 적용 후에도 이전 바이너리는 호환 슬롯 후보가 될 수 없다. V20의 MySQL DDL과 인덱스 재구축은 유지보수 시간·검증된 백업·복원 계획을 요구한다. 호환 슬롯으로 기준선을 다시 세우고 교차 검증한 뒤 전환한다. V20 이후 이메일 없는 회원 및 서로 다른 대소문자의 ID가 생성될 수 있으므로 단순 역마이그레이션과 구버전 라우팅은 안전한 롤백 방법이 아니다. [Blue/Green 런북](../operations/JENKINS_BLUE_GREEN.md)

Antigravity는 슬롯의 NAVER Client Secret 설정을 일부러 다르게 두면 공개 readiness가 차이를 표시하지 않는 점을 확인했다. 현재 동일 호스트의 양 슬롯은 하나의 backend.env를 공유한다. 파일 변경은 실행 중인 컨테이너에 자동 반영되지 않는다. 승인된 교체 시 같은 파일로 양 슬롯을 재생성하고 적용 상태와 롤백 후보의 재기동 가능성을 확인한다. 공개 readiness에는 Secret 원문과 해시를 싣지 않는다. 슬롯별 파일 또는 다중 서버로 바꾸면 비공개 배포 사전점검을 별도 검토한다.

## Antigravity 재현 및 후속 작업

- `V20__member_identity.sql`, `MemberMapper.xml`, `AuthServiceImpl`, `OAuth2LoginSuccessHandler`, `JwtTokenProvider`, `MemberController`를 검토한다. `python3 -B scripts/test_auth_integration.py --e2e`로 MySQL 보존·비교, 무이메일 가입과 토큰, 기존 로그인, 동시 가입, Chromium을 재현한다. `(cd backend && bash ./gradlew bootJar authE2eClasspath)` 후 `python3 -B deploy/blue-green/test_auth_slots.py`, `test_release.py`와 `test_nginx_slots.py`로 V19→V20, 공유 세션, 무이메일 교차 슬롯 로그인·갱신·로그아웃과 이전 세대 차단을 확인한다.
- 공유 Impeccable 4.13.0과 엔진 0.1.34로 소셜 가입과 마이페이지를 검토한다. Chromium 320·768·1440px에서 두 제공자의 제목, 이메일 있음·없음, 헤더 탐색과 키보드 포커스를 비교한다. [UI 실행 안내](IMPECCABLE.md)
- AUTH-NEXT-04는 회원 번호와 V19 cohort를 온보딩·닉네임의 기준으로 사용한다. AUTH-NEXT-07의 연결·복구에는 명시적 재인증이 필요하며 미검증 이메일을 사용하지 않는다. AUTH-NEXT-10의 탈퇴·감사는 회원 번호와 제공자별 고유 키를 기준으로 처리하고 원장·UGC 보존 정책을 별도로 적용한다.

[AUTH-NEXT-07 계정 연결·해제 및 복구](AUTH-NEXT-07_ACCOUNT_SECURITY.md)에 V24, 로그인 수단 변경, 독립 QA 및 운영 승인 조건을 기록한다.
