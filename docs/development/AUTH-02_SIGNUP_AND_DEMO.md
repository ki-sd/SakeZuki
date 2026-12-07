# AUTH-02 이메일 가입과 체험

> 이 문서는 당시 정책과 실행 절차를 보존한다. 이메일 신규 가입과 가입 즉시 지급은 [AUTH-NEXT-01](AUTH-NEXT-01_POLICY.md)의 신규 정책이 승인 후 활성화되는 범위에서 대체된다. 운영 가입 활성화는 새 출시 조건을 확인한다.

이메일 가입과 Google 신규 가입은 같은 약관 버전과 실제 동의를 요구한다. 이름과 이메일은 필수이고 전화번호는 선택이며 미인증으로 남는다. 일반 이메일의 소유 확인은 보류했다. Google은 검증된 이메일과 provider subject를 사용한다. 주소·생년월일은 수집하지 않는다. 이메일이 동일한 기존 계정에 Google 계정을 자동 연결하지 않는다.

가입은 ACTIVE와 ROLE_USER를 부여한다. 이메일 비밀번호는 확인 일치, 최소 8자, UTF-8 최대 72바이트이며 기존 BCrypt로 저장한다. 회원·권한·동의·최초 크레딧·refresh 발급은 하나의 DB 트랜잭션에 속한다. DB의 고유 키와 409 처리가 동시에 들어온 중복 가입을 방지한다. 가입 또는 체험 발급은 기존 CSRF 검사를 사용하고 Nginx의 IP별 로그인 제한을 공유한다.

## 체험과 비용

`DEMO_LOGIN_ENABLED=true`이면 로그인 화면에 체험 메뉴가 표시된다. 각 발급은 새 ROLE_USER와 난수로 생성한 내부 식별자를 사용한다. 실제 이메일·전화번호·비밀번호를 받지 않는다. 24시간의 절대 만료가 JWT 접근과 refresh에 적용된다. 비활성화는 기존 체험 세션도 차단한다. 다른 회원의 추천 이력 및 비공개 이미지 접근은 기존 소유권 정책을 사용한다. 현재 제품에는 회원 정보·비밀번호 변경 API가 없고, 체험 회원은 본인확인 시작 API도 사용할 수 없다. 만료된 회원 행은 유지되며 추천 결과의 보존 기간은 기존 설정을 따른다.

일반 가입 시 `CREDITS_INITIAL_GRANT` 기본값 10을 사용한다. 원장의 `INITIAL/GRANT`가 실제 본인확인 후 지급 경로에도 공유되므로 같은 회원에게 한 번만 지급한다. 일반 회원의 새 추천은 기존 1크레딧 예약·확정·실패 복구를 사용한다. 체험은 추천 요청·결과를 기존 구조에 별도로 저장하되 잔액이나 원장 행을 만들지 않는다. 기존 캐시, 요청 제한, 한 JVM에서 동시 생성 1건 및 UTC 일별 Gemini 생성 시도 한도(기본 100건)가 일반 및 체험 계정에 공통 적용된다. 일일 카운터는 기존 인메모리 값이므로 프로세스 재시작 시 초기화된다.

V18은 `MEMBER.demo_expires_at_epoch` nullable 컬럼만 추가한다. 이전 회원과 카탈로그 행 및 V1–V17은 유지한다. 이미지 이관 운영 사전점검은 V18을 인식하고 기존 TLS 및 역할 검증을 적용한다.

## 운영 설정

약관과 개인정보 처리방침의 제공자 표시 이름, 문의·탈퇴 연락처, 보존·삭제 처리 방식과 적용일을 운영자가 확정한다. 외부 제공자 처리와 개인정보 처리방침은 실제 운영과 대조한다. `/terms`와 `/privacy`는 공개할 수 있는 문구로 준비했으며 확정 전에는 가입 정책 환경 변수를 비워 둔다. 문서 승인 후 아래 값을 운영 `.env`에 입력한다.

```dotenv
IDENTITY_TERMS_VERSION=<승인한 이용약관 버전>
IDENTITY_PRIVACY_VERSION=<승인한 개인정보 처리방침 버전>
IDENTITY_TERMS_URL=https://sakezuki.duckdns.org/terms
IDENTITY_PRIVACY_URL=https://sakezuki.duckdns.org/privacy
CREDITS_INITIAL_GRANT=10
DEMO_LOGIN_ENABLED=true
```

체험을 끄려면 `DEMO_LOGIN_ENABLED=false`로 설정한다. 가입 활성화와 체험 활성화는 독립적이다. 익명 검색·이미지는 두 기능이 비활성인 상태에서도 제공된다. 이메일 발송, 안전한 계정 연동, 비밀번호 재설정, PASS·SMS는 후속 작업이다.

## OCI 반영

승인·병합 후 기존 운영 체크아웃과 기존 Compose 프로젝트에서 실행한다. `git status --short`에서 충돌할 변경이 없는지 확인하고 V17 운영 DB 백업을 확보한 뒤 진행한다.

```bash
cd /home/ubuntu/SakeZuki
git pull --ff-only origin main
dc() { sudo -n docker compose -p sakezuki -f docker-compose.yaml -f /home/ubuntu/sakezuki-local.yaml -f compose.https.yaml "$@"; }
dc config --quiet
dc build backend frontend
dc up -d --no-deps --no-build --pull never backend frontend
dc up -d --no-deps --pull never --force-recreate nginx
dc exec -T nginx nginx -t
curl -fsS --retry 20 --retry-all-errors --retry-delay 2 https://sakezuki.duckdns.org/api/health/ready
curl -fsS https://sakezuki.duckdns.org/api/auth/signup-policy
```

Backend가 V18을 적용한다. Nginx는 변경된 인증 요청 제한 파일을 새로 마운트한다. MySQL 컨테이너, 볼륨과 HTTPS 인증서 설정은 기존 상태를 유지한다. 정책 응답의 `enabled`와 `demoEnabled`를 확인한다. 신규 회원의 실제 로그인·잔액 및 체험 로그인·추천 화면이 필요한 설정대로 동작하는지 확인한다.

### 기존 1번 운영자 계정 최초 크레딧

실제 운영 DB와 로그인한 운영자의 회원 번호가 1임을 먼저 확인한다. 본인확인·동의 기록을 생성하지 않는다. AUTH-02 배포 후 운영자가 직접 승인한 경우 한 번만 실행한다. 잠금 순서는 앱과 같은 회원 → 잔액이다. MySQL batch가 오류에 중단되면 접속 종료 시 미커밋 변경이 롤백된다.

```bash
grant_owner_once() {
  local grant
  grant="$(dc exec -T backend sh -ec 'printf "%s\n" "${CREDITS_INITIAL_GRANT:-10}"')" || return
  [[ "$grant" =~ ^([0-9]{1,4}|10000)$ ]] || return 1
  test "$(dc exec -T mysql sh -ec 'printf "%s\n" "$MYSQL_DATABASE"')" = sakezuki || return 1
  {
    printf 'SET @grant = %s;\n' "$grant"
    cat <<'SQL'
START TRANSACTION;
SELECT no FROM MEMBER WHERE no=1 AND status='ACTIVE' AND demo_expires_at_epoch IS NULL FOR UPDATE;
SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=1 FOR UPDATE;
SET @eligible = EXISTS(SELECT 1 FROM MEMBER WHERE no=1 AND status='ACTIVE' AND demo_expires_at_epoch IS NULL)
  AND NOT EXISTS(SELECT 1 FROM CREDIT_LEDGER WHERE member_no=1 AND reference_id='INITIAL' AND kind='GRANT');
INSERT INTO CREDIT_ACCOUNT (member_no,balance)
  SELECT 1,@grant WHERE @eligible ON DUPLICATE KEY UPDATE balance=balance+@grant;
INSERT INTO CREDIT_LEDGER (member_no,reference_id,kind,delta,balance_after,created_at_epoch)
  SELECT 1,'INITIAL','GRANT',@grant,balance,UNIX_TIMESTAMP()
  FROM CREDIT_ACCOUNT WHERE member_no=1 AND @eligible;
SET @newly_granted = ROW_COUNT();
COMMIT;
SELECT @newly_granted AS newly_granted;
SQL
  } | dc exec -T mysql sh -ec 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --batch --skip-force --database="$MYSQL_DATABASE"'
}
grant_owner_once
```

`newly_granted=1`은 지급 결과이고 `0`이면 이미 최초 지급 이력이 있거나 대상 회원이 적격 상태에 없다.

## 검증

`python3 scripts/test_auth_integration.py --e2e`로 격리 MySQL의 이메일·Google 가입과 중복 거부, 기존 로그인, 동의, 최초 지급 및 차감, 두 브라우저 세션의 체험 격리, 체험 비활성화, 일일 한도 및 V17→V18 데이터 보존을 확인할 수 있다. Google 회원가입 검증은 테스트 서버의 검증된 OAuth 결과 fixture를 사용한다. Gemini와 실제 운영 서비스에 접속하지 않는다.

UGC 운영 스모크는 V5 백업의 기존 회원 필드를 보존한 채 V18로 업그레이드한다. 현재 Backend 기동과 전체 V18 덤프의 복구 검증은 `python3 -B scripts/test_ugc_operational.py --seconds 2 3 2`를 사용한다.
