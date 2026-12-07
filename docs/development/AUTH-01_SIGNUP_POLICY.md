# AUTH-01 Google 회원가입 간소화

> 이 문서는 당시 정책과 실행 절차를 보존한다. 본인·성인확인 후 최초 지급은 [AUTH-NEXT-01](AUTH-NEXT-01_POLICY.md)의 신규 정책이 승인 후 활성화되는 범위에서 대체된다. 운영 가입 활성화는 새 출시 조건을 확인한다.

기준 main은 PR #33 병합 SHA `0bcbff1024b699b16aadef1e5f766af1e2bca83d`다. 사용자 제공 운영 기준은 PR #33 배포, MySQL 8.4.13, V16과 사케 10,337건, 회원 0명이다. Google 인증은 성공했고 약관 설정 누락으로 가입 완료가 차단됐다. 이 작업에서 운영을 조회하거나 변경하지 않았다.

## 등록 및 권한

Google OIDC의 검증된 이메일과 `sub`를 기존 서버 세션에서 사용한다. 가입자가 입력하는 이름은 공백을 제외하고 1–50자, 전화번호는 선택이다. 전화번호 형식은 기존 서버 계약을 따르고 구분자를 제거한다. 전화번호의 기존 UNIQUE는 유지되며 MySQL은 미입력인 여러 NULL을 허용한다. 임의 입력 또는 중복 제약은 소유권 증명이 아니다. 향후 PASS/SMS 도입 시 검증 결과를 현재 번호에 묶고 번호 수정·삭제 시 인증 상태를 초기화하며, 기존 미인증 번호와의 충돌 처리도 별도 검토한다.

V17은 `MEMBER.address1`과 `phone`을 nullable로 전환하고 `phone_verified_at`을 nullable로 추가한다. 기존 주소·전화번호를 수정하지 않는다. 신규 가입 쿼리는 주소를 쓰지 않으며 번호가 없으면 NULL, 번호를 입력해도 인증 시각은 NULL이다. 기존 V1–V16과 이미지 이관 실행기는 그대로 사용한다. 별도 Guide 카탈로그 수집기의 Flyway 허용 목록은 V17을 추가하여 기존 쓰기 계약을 유지한다.

가입에는 현재 설정과 일치하는 약관 및 개인정보 처리방침 버전과 각각의 동의가 필요하다. 네 설정 중 하나라도 비어 있으면 가입이 차단된다. 일반 가입은 `ACTIVE`, `ROLE_USER`, 검증 전의 동의 기록을 생성하며, 본인확인·성인확인 성공이나 크레딧 계정·원장을 생성하지 않는다. 본인·성인확인 후 최초 10크레딧 지급과 기존 추천 크레딧 계약은 유지한다. PASS 및 SMS 인증은 보류했다. 본인확인 제공 전 체험 추천과 무료 크레딧 방식은 별도 결정으로 남긴다.

개인 이미지 접근에는 활성 회원과 기존 사용자 권한, Run 소유권 및 자산 검증 상태가 필요하다. 주소, 전화, 본인확인, 성인인증, 크레딧, 관리자 권한은 소유자 조건에 포함되지 않는다. 개인 이미지 제공 설정과 버킷 권한 준비는 기존 IMG-03D 절차를 따른다.

## 문서 승인과 OCI 반영

`/terms`와 `/privacy`의 공개 페이지는 검토용 초안이다. 확정할 항목은 운영자 명칭과 공식 연락처, 개인정보 보호책임자, 탈퇴·정정·삭제 요청의 접수 및 처리, 데이터·백업·동의·원장·제보별 보존 근거와 파기 기준, 적용 외부 서비스의 처리 주체·위탁·국외 이전, 문서 버전 및 시행일이다. 법률 검토 결과와 서면 승인 후 최종 문서를 안정적인 HTTPS URL로 게시한다. 외부에 승인본을 게시하면 기존 설정으로 연결할 수 있다. 앱 내 초안을 정식 문서로 사용하려면 본문과 초안 표기를 승인본으로 교체해 배포한 뒤 연결한다. 현재 초안 URL을 운영 가입 설정에 넣지 않는다.

병합 및 배포 승인 이후 운영 checkout에서 실행한다. 먼저 기존 운영 절차에 따라 DB 백업과 별도 복구 실증을 완료한다. 승인 전에는 가입 정책 네 설정을 비워 둔다. Backend와 Frontend의 새 가입 요청 계약을 함께 배포한다. Flyway V17 적용 뒤 생긴 NULL 데이터를 V16 제약으로 단순 롤백할 수 없으므로 실패 시 가입을 비활성화하고 백업 및 복구 절차를 따른다.

```bash
cd /home/ubuntu/SakeZuki
git status --short
git switch main
git pull --ff-only origin main
dc() { sudo -n docker compose -p sakezuki -f docker-compose.yaml -f /home/ubuntu/sakezuki-local.yaml "$@"; }
dc config --quiet
dc build backend frontend
dc up -d --no-deps --no-build --pull never backend frontend
dc exec -T nginx nginx -t
dc exec -T nginx nginx -s reload
```

승인본을 게시한 후 기존 운영 `.env`를 편집하고 아래 실제 값을 설정한다. 버전은 각각 50자 이하다. 최초 배포 시 승인 정보가 이미 확정됐다면 빌드 전에 설정해 구성 반영 단계를 합칠 수 있다.

```dotenv
IDENTITY_TERMS_VERSION=<승인 약관 버전>
IDENTITY_PRIVACY_VERSION=<승인 개인정보 처리방침 버전>
IDENTITY_TERMS_URL=<승인 약관 HTTPS URL>
IDENTITY_PRIVACY_URL=<승인 개인정보 처리방침 HTTPS URL>
```

```bash
dc config --quiet
dc up -d --no-deps --no-build --pull never --force-recreate backend
dc exec -T nginx nginx -t
dc exec -T nginx nginx -s reload
curl -fsS "${SAKEZUKI_URL:?운영 HTTPS URL 필요}/api/health/ready"
curl -fsS "$SAKEZUKI_URL/api/auth/signup-policy"
```

가입 정책 응답의 `enabled: true`와 버전·URL을 승인 기록과 대조한다. 운영자는 본인 Google 계정으로 들어가 이름을 확인하거나 편집하고 두 승인 문서에 동의한다. 전화번호를 비워도 된다. 가입 후 `/account`에서 일반 회원과 크레딧 0을 확인하고 로그아웃·재로그인한다. 번호를 입력했다면 인증이 완료된 상태로 표시하지 않는다.

## IMG-03D 재개

운영 승인 후 등록한 이메일에 연결된 실제 회원 번호를 읽기 전용으로 확인한다. 아래 SQL의 이메일은 운영자 본인의 가입 이메일로 바꾼다.

```bash
sudo -n docker exec -it sakezuki-mysql sh -ec \
  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --database="$MYSQL_DATABASE"'
```

```sql
START TRANSACTION READ ONLY;
SELECT DISTINCT m.no
FROM MEMBER m
JOIN MEMBER_AUTHORITY a ON a.member_no=m.no AND a.authority='ROLE_USER'
JOIN SOCIAL_ACCOUNT s ON s.member_no=m.no AND s.provider='GOOGLE'
WHERE m.status='ACTIVE' AND m.email='가입한 Google 이메일';
COMMIT;
```

결과가 정확히 한 건이면 해당 번호를 `VERIFIED_OWNER_NO`로 사용한다. 기존 파일럿 계정 번호를 재사용하지 않는다. 이관은 [운영 런북](IMG-03D_OPERATING_IMAGE_MIGRATION.md)의 전용 checkout과 상태 디렉터리에서 `configure → preflight → backup → plan → register → run` 순서로 별도 승인한다. 실행 중단 후에는 동일 Run의 `resume` 계약을 따른다.

## 검증

`python3 scripts/test_auth_integration.py --e2e`의 격리 MySQL과 Chromium에서 확인한다. Backend 테스트는 Google이 검증한 세션 정보를 합성 입력으로 주입한다. 실제 Google 로그인은 호출하지 않는다. Chromium은 가입 정책과 일회성 가입 세션을 스텁으로 제공해 폼·동의·모바일·요청 본문을 검증한다. 개인 이미지 시스템 통합 테스트는 신규 가입자가 받은 JWT와 모의 저장소를 사용한다.

## AUTH-02 후속 범위

이메일·비밀번호 가입, 이메일 소유 확인, 무료 발송량이 있는 메일 서비스 검토, 비밀번호 재설정, Google과 이메일 계정의 안전한 연결, 중복 가입과 크레딧 남용 방지를 별도 작업으로 다룬다. 이메일이 같다는 이유만으로 자동 병합하지 않는다. PASS와 SMS 인증 도입은 필요성과 비용을 검토한 뒤 선택한다. 일반 이메일 가입 및 신규 인증 사업자 연동은 이 작업 범위에 포함되지 않는다.
