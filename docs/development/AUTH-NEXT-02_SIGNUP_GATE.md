# AUTH-NEXT-02 신규 가입 게이트

기준 main은 89d103501edebd326c83c740f58521e823bc180e다. [DEC-014](DECISIONS.md)와 [AUTH-NEXT-01 정책](AUTH-NEXT-01_POLICY.md)을 따른다. AUTH-NEXT-03~06 구현·교차 검증과 사용자 승인까지 신규 공개 가입은 닫는다.

## 실행 계약

| 설정 | 이메일 신규 가입 | Google 신규 가입 | 기존 로그인 |
| --- | --- | --- | --- |
| AUTH_SIGNUP_MODE 미설정, CLOSED, 알 수 없는 값 또는 운영 바이너리의 SOCIAL_PREVIEW | 닫힘 | 닫힘 | 유지 |
| AUTH_SIGNUP_MODE=LEGACY 및 사용 가능한 약관 설정과 버전 | 열림 | 열림 | 유지 |
| 격리 테스트 클래스패스의 SOCIAL_PREVIEW | 닫힘 | 새 정책 회원, 초기 잔액 0 | 유지 |

LEGACY는 호환 검증용 기존 계약이며 당장 운영 적용하지 않는다. 약관 정보가 빠지거나 URL이 지원되지 않으면 가입은 닫힌다. 기존 Google은 subject로 회원을 먼저 찾는다. 새 계정에만 콜백·가입 정보·가입 완료 게이트를 적용한다. NAVER는 향후 검증한 제공자 subject를 사용해 동일한 서버 정책 경계에 참가한다. 기존 비밀번호·계정·권한·JWT·refresh·세션 직렬화는 유지한다. DEMO는 기존 플래그와 권한 계약을 따르며 신규 cohort를 생성하거나 최초 지급을 받지 않는다. 기존 DEMO에서 UGC를 사용할 수 있는 위험은 후속 별도 검토 대상이다.

## 데이터와 인가

V19는 MEMBER.onboarding_signup 한 컬럼만 추가한다. 기존 및 운영 초기 계정은 기본 FALSE다. 신규 정책 cohort는 별도 값이며 현재 단계에서는 모두 온보딩 미완료로 처리한다. 온보딩 및 개인화의 진행 자료는 AUTH-NEXT-04에서 분리한다. 회원·소셜 연결·동의·0원 잔액과 refresh 발급은 한 트랜잭션에 속한다. 신규 cohort에는 기존 최초 지급 호출이 적용되지 않는다. 본인확인 HTTP 및 일반 지급 경로를 제한하고 크레딧 서비스도 회원 잠금 후 새 cohort의 최초 지급과 예약을 차단한다.

공통 Bearer 인가의 허용 목록은 공개 카탈로그·정적 예시, 본인 계정·본인 식별 조회, CSRF·갱신·로그아웃이다. UGC 제출·수정·첨부·업로드 권한, 유료 추천 및 캐시 적중 신규 추천, 본인확인 지급, 관리자 기능과 그 밖의 신규 cohort 쓰기는 차단된다. 후속 온보딩 및 계정 관리 API가 생기면 해당 본인 기능을 명시적으로 인가한다. 기존 회원과 관리자에게 이 경계를 적용하지 않는다.

## 슬롯 호환성과 복구

readiness는 스키마 및 cohort 컬럼을 확인하고 유효한 가입 모드와 약관의 동일성을 비교할 정책 식별값을 제공한다. 전환 도구는 활성·후보 슬롯의 계약 존재와 일치를 요구한다. 일반 UP만 반환하는 구버전, 정책 불일치, 불완전한 격리 모드는 전환과 롤백 후보에서 제외된다. V19는 기존 migration-tree 자동 전환 차단 규칙을 통과하지 않는다. 기존 바이너리와 자동 교차 전환하지 말고 [승인된 유지보수 및 기준선 재검증](../operations/JENKINS_BLUE_GREEN.md#정상-배포-복구-정리)을 따른다. 구 정책 슬롯으로 라우팅하거나 역마이그레이션하지 않는다.

## UI와 Antigravity QA

로컬 Chromium으로 320px·1440px 로그인 및 직접 가입 화면을 확인했고, 닫힘 상태에서 두 로그인 방식, 안내문, 폼 숨김, 화면 폭 및 키보드 초점을 점검했다. 좁은 화면에서 한국어 단어가 중간에 잘리지 않도록 안내문의 줄바꿈을 조정했다. 검출기 결과는 별도로 기록하며 운영 시각 검증과 Antigravity 독립 QA는 후속 검수 대상이다.

[공통 디자인](../../DESIGN.md), [Impeccable](IMPECCABLE.md) 기존 스킬 4.13.0과 엔진 0.1.34를 사용한다. 닫힌 상태의 로그인과 이메일 가입 URL, Google 미등록 콜백 오류를 확인한다. 이메일 및 Google 기존 로그인은 유지되며 NAVER 버튼은 노출되지 않는다. 신규 소셜 테스트 화면에는 즉시 지급 안내를 표시하지 않는다.

1. 격리 환경에서 저장소 CI와 동일하게 루트에서 `python3 scripts/test_auth_integration.py --e2e`를 실행한다. 신규 cohort 생성·잔액·원장과 두 번의 동시 소셜 가입, V18→V19 이행 및 기존 인증·추천·UGC 결과를 확인한다.
2. backend bootJar를 만든 후 `python3 -B deploy/blue-green/test_release.py`, `python3 -B deploy/blue-green/test_nginx_slots.py`, `python3 -B deploy/blue-green/test_auth_slots.py`를 실행한다. 격리 Google 모의 제공자와 MySQL만 사용한다.
3. 기존 Impeccable 래퍼에서 변경 UI 파일의 `detect --json`을 실행한다. Chromium에서 320px 및 1440px의 로그인, 직접 가입 URL, 소셜 가입 약관을 확인한다. 가입 제한 안내, 스크롤 폭, 로그인 키보드 초점, 오류 안내를 검토하고 화면 확인과 검출 결과를 구분한다.
4. 실제 운영 트래픽이나 외부 인증·Gemini·R2는 사용하지 않는다. 격리 검증 후에도 AUTH-NEXT-03~06과 운영 승인 전 신규 정책은 닫혀 있다.
