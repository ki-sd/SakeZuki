package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.auth.withdrawal.InitialBenefit;
import com.sakezuki.backend.auth.withdrawal.WithdrawalScrub;

import com.sakezuki.backend.auth.mapper.RefreshTokenMapper;
import com.sakezuki.backend.auth.service.RefreshTokenService;
import com.sakezuki.backend.security.jwt.JwtTokenProvider;
import com.sakezuki.backend.security.oauth.SocialSubject;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
class AccountSecurity {
    enum Provider { GOOGLE, NAVER }
    enum Operation { LINK, UNLINK, WITHDRAW }
    enum Stage { REAUTH_REQUIRED, REAUTH_OAUTH, REAUTH_RUNNING, PROVED, LINK_OAUTH, LINK_RUNNING, CONFIRM, DONE, CANCELLED, EXPIRED }
    record Session(long member, String family) {}
    record Method(Provider provider, int connected, boolean available, boolean unlinkAllowed) {}
    record Summary(boolean enabled, boolean password, boolean googleReauthentication, List<Method> methods, List<View> intents) {}
    record View(UUID id, Operation operation, Provider provider, Stage stage, long expiresAt, boolean currentRevoked) {}
    record OAuthWork(Session session, UUID id, Provider provider, boolean reauth, long dispatched,
                     String nonce, String verifier) {}
    private record Member(boolean active, boolean demo, String email, String password) {
        boolean passwordAvailable() {
            return email != null && !email.isBlank() && email.length() <= 255 && password != null
                    && password.matches("\\$2[aby]\\$(?:0[4-9]|[12][0-9]|3[01])\\$[./A-Za-z0-9]{53}");
        }
    }
    private record Connection(long no, Provider provider, String subject) {}
    private record Intent(UUID id, Operation operation, Provider provider, Stage stage, long expires,
                          Long proofUntil, String proofProvider, Long proofConnection, Long targetConnection,
                          String targetSubject, String oauthProvider, String nonce, String verifier, Long dispatch, byte[] passwordStamp) {
        View view(long now) {
            boolean terminal = stage == Stage.DONE || stage == Stage.CANCELLED;
            boolean expired = !terminal && (expires <= now || proofUntil != null && proofUntil <= now);
            return new View(id, operation, provider, expired ? Stage.EXPIRED : stage, expires, false);
        }
    }

    private static final String COLUMNS = """
            SELECT id,operation,provider,status,expires_epoch,proof_until_epoch,proof_provider,proof_connection,
                   target_connection,target_subject,oauth_provider,nonce,verifier,dispatched_epoch,proof_password_stamp
            FROM ACCOUNT_SECURITY_INTENT
            """;
    private final JdbcTemplate db;
    private final Clock clock;
    private final RefreshTokenService refresh;
    private final RefreshTokenMapper families;
    private final PasswordEncoder passwords;
    private final AccountSecurityProperties config;
    private final PlatformTransactionManager transactions;
    private final MemberLifecycleProperties lifecycleProperties;
    private final MemberLifecycle lifecycle;
    private final InitialBenefit initialBenefit;
    private final WithdrawalScrub withdrawalScrub;

    Session authenticate(Jwt jwt, String cookie) {
        var session = browser(cookie);
        if (!Long.toString(session.member).equals(jwt.getSubject())
                || !session.family.equals(jwt.getClaimAsString(JwtTokenProvider.FAMILY_CLAIM)))
            throw failure(HttpStatus.UNAUTHORIZED, "현재 로그인 세션을 다시 확인해 주세요.");
        return session;
    }

    Session browser(String cookie) {
        var family = refresh.currentFamily(cookie);
        if (family == null) throw failure(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요.");
        return new Session(family.memberNo(), family.id());
    }

    Summary summary(Session session, boolean google, boolean naver) {
        var member = member(session, false);
        var connections = connections(session);
        var methods = List.of(method(Provider.GOOGLE, google, naver, member, connections),
                method(Provider.NAVER, naver, google, member, connections));
        return new Summary(config.enabled(), member.passwordAvailable(), google && config.googleReauthenticationEnabled(), methods,
                db.query(COLUMNS + """
                    WHERE member_no=? AND family_id=? AND operation<>'WITHDRAW' AND expires_epoch>? ORDER BY expires_epoch DESC,id LIMIT 12
                    """, (row, number) -> intent(row).view(now()), session.member, session.family, now()));
    }

    private Method method(Provider provider, boolean available, boolean alternativeAvailable, Member member, List<Connection> connections) {
        int count = (int) connections.stream().filter(c -> c.provider == provider).count();
        boolean otherGoogle = config.googleReauthenticationEnabled() && provider != Provider.GOOGLE && alternativeAvailable
                && connections.stream().anyMatch(c -> c.provider == Provider.GOOGLE);
        return new Method(provider, count, available, config.enabled() && config.unlinkEnabled()
                && count == 1 && (member.passwordAvailable() || otherGoogle));
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public View create(Session session, Operation operation, Provider provider, boolean available) {
        enabled();
        var member = lock(session);
        if (operation == null || operation == Operation.WITHDRAW || provider == null) throw new IllegalArgumentException("로그인 수단과 작업을 선택해 주세요.");
        var connections = connections(session);
        var targets = connections.stream().filter(connection -> connection.provider == provider).toList();
        if (targets.size() > 1) throw failure(HttpStatus.CONFLICT, "이 제공자의 기존 연결을 확인해야 합니다.");
        Long target = targets.isEmpty() ? null : targets.getFirst().no;
        if (operation == Operation.UNLINK) {
            unlinkEnabled();
            if (target == null) throw failure(HttpStatus.CONFLICT, "연결을 찾을 수 없습니다.");
            requireAlternative(session, member, connections, target, provider);
        } else if (!available) throw failure(HttpStatus.CONFLICT, "현재 이 제공자에 연결할 수 없습니다.");
        var id = UUID.randomUUID();
        long expires = now() + 600;
        db.update("""
                INSERT INTO ACCOUNT_SECURITY_INTENT(id,member_no,family_id,operation,provider,status,expires_epoch,target_connection)
                VALUES (?,?,?,?,?,'REAUTH_REQUIRED',?,?)
                """, id.toString(), session.member, session.family, operation.name(), provider.name(), expires, target);
        audit(session, operation.name(), provider, "STARTED");
        return new View(id, operation, provider, Stage.REAUTH_REQUIRED, expires, false);
    }

    record WithdrawalStart(UUID id, String receipt, long expiresAt) {
        @Override public String toString() { return "WithdrawalStart[redacted]"; }
    }

    @Transactional
    public View withdrawalStatus(Session session, UUID id) {
        allowed(Operation.WITHDRAW);
        withdrawalScrub.requireIntakeAvailable();
        lock(session);
        var intent = intent(session, id);
        // OAuth 복귀 시 같은 회원과 세션의 탈퇴 intent만 조회한다.
        if (intent.operation != Operation.WITHDRAW)
            throw failure(HttpStatus.NOT_FOUND, "작업을 찾을 수 없습니다.");
        return intent.view(now());
    }

    @Transactional
    public WithdrawalStart beginWithdrawal(Session session, boolean google) {
        allowed(Operation.WITHDRAW);
        withdrawalScrub.requireIntakeAvailable();
        var member = lock(session);
        if (!member.passwordAvailable() && !(google && config.googleReauthenticationEnabled()
                && connections(session).stream().anyMatch(c -> c.provider == Provider.GOOGLE))) {
            throw failure(HttpStatus.FORBIDDEN, "이 계정의 탈퇴 재인증 수단을 확인해 주세요.");
        }
        var id = UUID.randomUUID();
        var entropy = new byte[32];
        RECEIPTS.nextBytes(entropy);
        String receipt = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        long expiry = now() + 600;
        db.update("""
                INSERT INTO ACCOUNT_SECURITY_INTENT
                  (id,member_no,family_id,operation,status,expires_epoch,withdrawal_receipt_hash)
                VALUES (?,?,?,'WITHDRAW','REAUTH_REQUIRED',?,?)
                """, id.toString(), session.member, session.family, expiry, receiptHash(receipt));
        audit(session, "WITHDRAW", null, "STARTED");
        return new WithdrawalStart(id, receipt, expiry);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void confirmWithdrawal(Session session, UUID id, boolean consent, boolean google) {
        allowed(Operation.WITHDRAW);
        if (!consent) throw new IllegalArgumentException("탈퇴 내용을 확인해 주세요.");
        lifecycle.guard();
        var member = lock(session);
        var intent = require(session, id, Stage.PROVED);
        if (intent.operation != Operation.WITHDRAW || !validProof(session, member, intent, google))
            throw failure(HttpStatus.FORBIDDEN, "탈퇴 목적의 재인증을 확인해 주세요.");
        lifecycle.protectLastAdmin(session.member);
        long time = now();
        var receipt = db.queryForObject("SELECT withdrawal_receipt_hash FROM ACCOUNT_SECURITY_INTENT WHERE id=?",
                byte[].class, id.toString());
        if (receipt == null) throw new IllegalStateException("Withdrawal receipt missing");
        db.update("""
                INSERT INTO MEMBER_WITHDRAWAL(member_no,confirmed_epoch,receipt_hash,receipt_expires_epoch,lifecycle_id)
                SELECT no,?,?,?,lifecycle_id FROM MEMBER WHERE no=?
                """, time, receipt, intent.expires, session.member);
        // 회원 잠금을 공유하는 발급·예약 경로는 커밋 이후 새 작업을 거부한다.
        db.update("UPDATE MEMBER SET status='WITHDRAWN' WHERE no=?", session.member);
        lifecycle.revoke(session.member, RefreshTokenService.Revocation.MEMBER_WITHDRAWAL, time);
        clear(id, Stage.DONE);
        for (String pending : db.queryForList("""
                SELECT id FROM ACCOUNT_SECURITY_INTENT WHERE member_no=?
                  AND status NOT IN ('DONE','CANCELLED','EXPIRED') ORDER BY id
                """, String.class, session.member)) clear(UUID.fromString(pending), Stage.CANCELLED);
        audit(session, "WITHDRAW", null, "SUCCESS");
        withdrawalScrub.onConfirmed(session.member, time);
    }

    boolean withdrawalAccepted(String receipt) {
        return receipt != null && receipt.matches("[A-Za-z0-9_-]{43}")
                && Boolean.TRUE.equals(db.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM MEMBER_WITHDRAWAL WHERE receipt_hash=? AND receipt_expires_epoch>?)
                    """, Boolean.class, receiptHash(receipt), now()));
    }

    private static final java.security.SecureRandom RECEIPTS = new java.security.SecureRandom();

    private static byte[] receiptHash(String receipt) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(receipt.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    MemberPassword credential(Session session) {
        if (!config.enabled() && !lifecycleProperties.isWithdrawalEnabled()) enabled();
        var member = member(session, false);
        return new MemberPassword(member.passwordAvailable() ? member.password : null);
    }

    record MemberPassword(String encoded) {
        @Override public String toString() { return "MemberPassword[redacted]"; }
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public View password(Session session, UUID id, MemberPassword credential, boolean matches) {
        var member = lock(session);
        var intent = require(session, id, Stage.REAUTH_REQUIRED);
        if (!matches || !member.passwordAvailable() || !Objects.equals(credential.encoded, member.password)) {
            audit(session, "REAUTH", null, "DENIED");
            throw failure(HttpStatus.FORBIDDEN, "비밀번호를 확인해 주세요.");
        }
        return prove(session, intent, "PASSWORD", null, passwordStamp(member.password));
    }

    boolean matches(MemberPassword credential, String input) {
        return credential.encoded != null && input != null && !input.isBlank()
                && input.getBytes(StandardCharsets.UTF_8).length <= 72 && passwords.matches(input, credential.encoded);
    }

    @Transactional
    public View prepare(Session session, UUID id, boolean reauth, Provider provider, boolean available) {
        lock(session);
        var intent = require(session, id, reauth ? Stage.REAUTH_REQUIRED : Stage.PROVED);
        if (reauth) {
            if (!config.googleReauthenticationEnabled() || provider != Provider.GOOGLE || !available
                    || connections(session).stream().noneMatch(c -> c.provider == provider
                        && !Objects.equals(c.no, intent.operation == Operation.UNLINK ? intent.targetConnection : null)))
                throw failure(HttpStatus.FORBIDDEN, "이 수단으로 재인증할 수 없습니다.");
        } else if (intent.operation != Operation.LINK || intent.provider != provider || !available) {
            throw failure(HttpStatus.CONFLICT, "연결할 제공자를 확인해 주세요.");
        }
        var stage = reauth ? Stage.REAUTH_OAUTH : Stage.LINK_OAUTH;
        db.update("""
                UPDATE ACCOUNT_SECURITY_INTENT SET status=?,oauth_provider=?,state_hash=NULL,nonce=NULL,verifier=NULL,
                dispatched_epoch=NULL WHERE id=?
                """, stage.name(), provider.name(), id.toString());
        return intent(session, id).view(now());
    }

    @Transactional
    public OAuthWork dispatch(Session session, UUID id, byte[] state, String nonce, String verifier) {
        lock(session);
        var intent = require(session, id, Stage.REAUTH_OAUTH, Stage.LINK_OAUTH);
        if (intent.dispatch != null) throw failure(HttpStatus.CONFLICT, "이미 시작한 인증입니다.");
        long time = now();
        db.update("UPDATE ACCOUNT_SECURITY_INTENT SET state_hash=?,nonce=?,verifier=?,dispatched_epoch=? WHERE id=?",
                state, nonce, verifier, time, id.toString());
        return new OAuthWork(session, id, Provider.valueOf(intent.oauthProvider), intent.stage == Stage.REAUTH_OAUTH,
                time, nonce, verifier);
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public OAuthWork claim(Session session, Provider provider, byte[] hash) {
        lock(session);
        var matches = db.query(COLUMNS + " WHERE member_no=? AND family_id=? AND oauth_provider=? AND state_hash=?",
                (row, number) -> intent(row), session.member, session.family, provider.name(), hash);
        if (matches.isEmpty()) {
            audit(session, "OAUTH", provider, "STATE_DENIED");
            throw failure(HttpStatus.FORBIDDEN, "인증 요청이 만료되었거나 이미 사용되었습니다.");
        }
        var intent = require(session, matches.getFirst().id, Stage.REAUTH_OAUTH, Stage.LINK_OAUTH);
        boolean reauth = intent.stage == Stage.REAUTH_OAUTH;
        db.update("""
                UPDATE ACCOUNT_SECURITY_INTENT SET state_hash=NULL,nonce=NULL,verifier=NULL,status=? WHERE id=?
                """, (reauth ? Stage.REAUTH_RUNNING : Stage.LINK_RUNNING).name(), intent.id.toString());
        return new OAuthWork(session, intent.id, provider, reauth, intent.dispatch, intent.nonce, intent.verifier);
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public void oauthResult(OAuthWork work, String subject, boolean fresh) {
        var session = work.session;
        lock(session);
        var intent = require(session, work.id, work.reauth ? Stage.REAUTH_RUNNING : Stage.LINK_RUNNING);
        if (!SocialSubject.isValid(subject) || work.reauth && !fresh) {
            resetOAuth(session, intent, work.reauth);
            throw failure(HttpStatus.FORBIDDEN, "새 인증을 확인할 수 없습니다.");
        }
        if (work.reauth) {
            var connection = connections(session).stream().filter(c -> c.provider == work.provider && c.subject.equals(subject))
                    .filter(c -> !Objects.equals(c.no, intent.operation == Operation.UNLINK ? intent.targetConnection : null))
                    .findFirst().orElse(null);
            if (connection == null) {
                resetOAuth(session, intent, true);
                throw failure(HttpStatus.FORBIDDEN, "현재 회원과 연결된 계정을 확인해 주세요.");
            }
            prove(session, intent, work.provider.name(), connection.no, null);
        } else {
            db.update("UPDATE ACCOUNT_SECURITY_INTENT SET status='CONFIRM',target_subject=? WHERE id=?",
                    subject, intent.id.toString());
        }
    }

    @Transactional
    public void oauthFailure(OAuthWork work) {
        lock(work.session);
        resetOAuth(work.session, require(work.session, work.id,
                work.reauth ? Stage.REAUTH_RUNNING : Stage.LINK_RUNNING), work.reauth);
    }

    private void resetOAuth(Session session, Intent intent, boolean reauth) {
        db.update("""
                UPDATE ACCOUNT_SECURITY_INTENT SET status=?,oauth_provider=NULL,dispatched_epoch=NULL WHERE id=?
                """, reauth ? Stage.REAUTH_REQUIRED.name() : Stage.PROVED.name(), intent.id.toString());
        audit(session, reauth ? "REAUTH" : "LINK_OAUTH", Provider.valueOf(intent.oauthProvider), "DENIED");
    }

    private View prove(Session session, Intent intent, String method, Long no, byte[] stamp) {
        db.update("""
                UPDATE ACCOUNT_SECURITY_INTENT SET status='PROVED',proof_until_epoch=?,proof_provider=?,proof_connection=?,proof_password_stamp=?
                WHERE id=?
                """, Math.min(intent.expires, now() + 300), method, no, stamp, intent.id.toString());
        audit(session, "REAUTH", "PASSWORD".equals(method) ? null : Provider.valueOf(method), "SUCCESS");
        return intent(session, intent.id).view(now());
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public View confirm(Session session, UUID id, boolean consent, boolean google, boolean naver) {
        enabled();
        var member = lock(session);
        if (!consent) throw new IllegalArgumentException("변경 내용을 확인해 주세요.");
        var intent = intent(session, id);
        if (intent.operation == Operation.WITHDRAW) throw failure(HttpStatus.NOT_FOUND, "작업을 찾을 수 없습니다.");
        if (intent.stage == Stage.DONE) return intent.view(now());
        var expected = intent.operation == Operation.LINK ? Stage.CONFIRM : Stage.PROVED;
        require(session, id, expected);
        var connections = connections(session);
        if (!validProof(session, member, intent, google))
            throw failure(HttpStatus.FORBIDDEN, "다시 재인증해 주세요.");
        boolean currentRevoked = false;
        if (intent.operation == Operation.LINK) {
            if (!(intent.provider == Provider.GOOGLE ? google : naver))
                throw failure(HttpStatus.CONFLICT, "현재 이 제공자에 연결할 수 없습니다.");
            link(session, intent, connections);
        } else {
            unlinkEnabled();
            var target = intent.targetConnection;
            if (target == null || connections.stream().noneMatch(c -> c.no == target))
                throw failure(HttpStatus.CONFLICT, "연결 정보가 변경됐습니다.");
            requireAlternative(session, member, connections.stream()
                    .filter(c -> c.provider == Provider.GOOGLE ? google : naver).toList(), target, intent.provider);
            currentRevoked = refresh.revokeByConnection(session.member, target, intent.provider.name(), session.family);
            var removed = connections.stream().filter(c -> c.no == target).findFirst().orElseThrow();
            initialBenefit.unlinking(session.member, removed.provider.name(), removed.subject);
            if (db.update("DELETE FROM SOCIAL_ACCOUNT WHERE no=? AND member_no=?", target, session.member) != 1)
                throw new IllegalStateException("Locked social connection no longer exists");
        }
        clear(id, Stage.DONE);
        audit(session, intent.operation.name(), intent.provider, "SUCCESS");
        return new View(id, intent.operation, intent.provider, Stage.DONE, intent.expires, currentRevoked);
    }

    private boolean validProof(Session session, Member member, Intent intent, boolean google) {
        if ("PASSWORD".equals(intent.proofProvider)) {
            return member.passwordAvailable() && intent.passwordStamp != null
                    && MessageDigest.isEqual(passwordStamp(member.password), intent.passwordStamp);
        }
        return "GOOGLE".equals(intent.proofProvider) && google && config.googleReauthenticationEnabled()
                && connections(session).stream().anyMatch(c -> Objects.equals(intent.proofConnection, c.no)
                    && c.provider == Provider.GOOGLE);
    }

    private void link(Session session, Intent intent, List<Connection> connections) {
        var existing = connections.stream().filter(c -> c.provider == intent.provider).toList();
        if (existing.size() == 1 && existing.getFirst().subject.equals(intent.targetSubject)) return;
        if (!existing.isEmpty() || Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM SOCIAL_ACCOUNT WHERE member_no=? AND provider=?)",
                Boolean.class, session.member, intent.provider.name()))) throw conflict(session, intent);
        try {
            db.update("INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id) VALUES (?,?,?)",
                    session.member, intent.provider.name(), intent.targetSubject);
        } catch (DuplicateKeyException conflict) {
            throw conflict(session, intent);
        }
        initialBenefit.linked(session.member, intent.provider.name(), intent.targetSubject);
    }

    private ResponseStatusException conflict(Session session, Intent intent) {
        audit(session, "LINK", intent.provider, "CONFLICT");
        return failure(HttpStatus.CONFLICT, "이 소셜 계정을 연결할 수 없습니다. 기존 로그인 수단을 확인해 주세요.");
    }

    private void requireAlternative(Session session, Member member, List<Connection> choices, long target, Provider provider) {
        if (member.passwordAvailable() || choices.stream().anyMatch(c -> c.no != target)) return;
        audit(session, "UNLINK", provider, "LAST_METHOD");
        throw failure(HttpStatus.CONFLICT, "마지막 로그인 수단은 해제할 수 없습니다.");
    }

    @Transactional
    public View cancel(Session session, UUID id) {
        lock(session);
        var intent = intent(session, id);
        allowed(intent.operation);
        if (intent.stage != Stage.DONE) clear(id, Stage.CANCELLED);
        return intent(session, id).view(now());
    }

    private void clear(UUID id, Stage stage) {
        db.update("""
                UPDATE ACCOUNT_SECURITY_INTENT SET status=?,proof_until_epoch=NULL,proof_provider=NULL,
                    proof_connection=NULL,proof_password_stamp=NULL,target_subject=NULL,state_hash=NULL,nonce=NULL,verifier=NULL,
                    oauth_provider=NULL,dispatched_epoch=NULL,withdrawal_receipt_hash=NULL WHERE id=?
                """, stage.name(), id.toString());
    }

    private Member lock(Session session) {
        if (!config.enabled() && !lifecycleProperties.isWithdrawalEnabled()) enabled();
        var member = member(session, true);
        var family = families.lockFamily(session.family);
        if (family == null || family.revoked() || family.memberNo() != session.member || family.expiresAt() <= now())
            throw failure(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요.");
        return member;
    }

    private Member member(Session session, boolean lock) {
        return db.query("SELECT status,demo_expires_at_epoch,email,password FROM MEMBER WHERE no=?" + (lock ? " FOR UPDATE" : ""),
                (row, index) -> new Member("ACTIVE".equals(row.getString(1)), row.getObject(2) != null,
                        row.getString(3), row.getString(4)), session.member).stream()
                .filter(m -> m.active && !m.demo).findFirst()
                .orElseThrow(() -> failure(HttpStatus.FORBIDDEN, "이 계정에서는 로그인 수단을 관리할 수 없습니다."));
    }

    private List<Connection> connections(Session session) {
        return db.query("""
                SELECT no,provider,provider_user_id FROM SOCIAL_ACCOUNT
                WHERE member_no=? AND provider IN ('GOOGLE','NAVER') ORDER BY no
                """, (row, index) -> new Connection(row.getLong(1), Provider.valueOf(row.getString(2)), row.getString(3)),
                session.member).stream().filter(c -> SocialSubject.isValid(c.subject)).toList();
    }

    private Intent intent(Session session, UUID id) {
        return db.query(COLUMNS + " WHERE id=? AND member_no=? AND family_id=? FOR UPDATE", (row, index) -> intent(row),
                id.toString(), session.member, session.family).stream().findFirst()
                .orElseThrow(() -> failure(HttpStatus.NOT_FOUND, "작업을 찾을 수 없습니다."));
    }

    private static Intent intent(java.sql.ResultSet row) throws java.sql.SQLException {
        return new Intent(UUID.fromString(row.getString(1)), Operation.valueOf(row.getString(2)),
                row.getString(3) == null ? null : Provider.valueOf(row.getString(3)), Stage.valueOf(row.getString(4)), row.getLong(5),
                row.getObject(6, Long.class), row.getString(7), row.getObject(8, Long.class),
                row.getObject(9, Long.class), row.getString(10), row.getString(11), row.getString(12), row.getString(13),
                row.getObject(14, Long.class), row.getBytes(15));
    }

    private Intent require(Session session, UUID id, Stage... stages) {
        var intent = intent(session, id);
        allowed(intent.operation);
        if (!List.of(stages).contains(intent.view(now()).stage))
            throw failure(HttpStatus.CONFLICT, "진행이 변경되었거나 만료되었습니다. 최신 상태를 확인해 주세요.");
        return intent;
    }

    private void allowed(Operation operation) {
        if (operation != Operation.WITHDRAW) enabled();
        else if (!lifecycleProperties.isWithdrawalEnabled())
            throw failure(HttpStatus.FORBIDDEN, "현재 탈퇴 기능을 이용할 수 없습니다.");
    }

    private void enabled() {
        if (!config.enabled()) throw failure(HttpStatus.FORBIDDEN, "현재 로그인 수단을 변경할 수 없습니다.");
    }

    private void unlinkEnabled() {
        if (!config.unlinkEnabled()) throw failure(HttpStatus.FORBIDDEN, "현재 로그인 수단 해제를 이용할 수 없습니다.");
    }

    private void audit(Session session, String operation, Provider provider, String outcome) {
        db.update("""
                INSERT INTO ACCOUNT_SECURITY_AUDIT(member_no,operation,provider,outcome,event_epoch) VALUES (?,?,?,?,?)
                """, session.member, operation, provider == null ? null : provider.name(), outcome, now());
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 300000)
    public void expirePendingIntents() {
        var batch = new TransactionTemplate(transactions);
        long cutoff = now();
        while (Boolean.TRUE.equals(batch.execute(status -> expireBatch(cutoff) == 100))) {
            // Commit each batch before taking more MEMBER locks.
        }
    }

    private int expireBatch(long cutoff) {
        var expired = db.query("""
                SELECT i.id,i.member_no,i.operation,i.provider FROM ACCOUNT_SECURITY_INTENT i
                LEFT JOIN AUTH_TOKEN_FAMILY f ON f.id=i.family_id AND f.member_no=i.member_no
                WHERE (i.expires_epoch<=? OR i.proof_until_epoch<=? OR f.id IS NULL OR f.revoked OR f.expires_at_epoch<=?)
                    AND i.status NOT IN ('DONE','CANCELLED','EXPIRED')
                ORDER BY i.member_no,i.id LIMIT 100
                """, (row, index) -> new Expired(row.getString(1), row.getLong(2), row.getString(3), row.getString(4)), cutoff, cutoff, cutoff);
        for (var work : expired) {
            db.queryForObject("SELECT no FROM MEMBER WHERE no=? FOR UPDATE", Long.class, work.member);
            if (db.update("""
                    UPDATE ACCOUNT_SECURITY_INTENT i LEFT JOIN AUTH_TOKEN_FAMILY f ON f.id=i.family_id AND f.member_no=i.member_no
                    SET i.status='EXPIRED',i.target_subject=NULL,i.state_hash=NULL,i.nonce=NULL,i.verifier=NULL,
                        i.proof_until_epoch=NULL,i.proof_provider=NULL,i.proof_connection=NULL,i.proof_password_stamp=NULL,
                        i.oauth_provider=NULL,i.dispatched_epoch=NULL,i.withdrawal_receipt_hash=NULL
                    WHERE i.id=? AND i.status NOT IN ('DONE','CANCELLED','EXPIRED')
                        AND (i.expires_epoch<=? OR i.proof_until_epoch<=? OR f.id IS NULL OR f.revoked OR f.expires_at_epoch<=?)
                    """, work.id, cutoff, cutoff, cutoff) == 1) {
                db.update("""
                        INSERT INTO ACCOUNT_SECURITY_AUDIT(member_no,operation,provider,outcome,event_epoch)
                        VALUES (?,?,?,'EXPIRED',?)
                        """, work.member, work.operation, work.provider, now());
            }
        }
        return expired.size();
    }

    private record Expired(String id, long member, String operation, String provider) {}

    private static byte[] passwordStamp(String stored) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(stored.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private long now() { return clock.instant().getEpochSecond(); }

    private static ResponseStatusException failure(HttpStatus status, String reason) {
        return new ResponseStatusException(status, reason);
    }
}
