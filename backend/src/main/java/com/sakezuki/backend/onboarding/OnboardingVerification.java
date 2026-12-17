package com.sakezuki.backend.onboarding;

import com.sakezuki.backend.auth.AuthProperties;
import com.sakezuki.backend.credit.CreditMapper;
import com.sakezuki.backend.credit.CreditSummary;
import com.sakezuki.backend.credit.CreditTransactions;
import com.sakezuki.backend.identity.IdentityMapper;
import com.sakezuki.backend.identity.IdentityProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
@Slf4j
public class OnboardingVerification {
    static final String PURPOSE = "INITIAL_GRANT";
    static final String PROVIDER = "TURNSTILE";
    private static final int MAX_SUBMISSIONS = 3;
    private static final String SELECT = """
            SELECT attempt_id,state,issued_epoch,expires_epoch,token_hash,provider_key,
                   lease_epoch,execution_id,submissions,verified_until_epoch
            FROM ONBOARDING_VERIFICATION_ATTEMPT
            WHERE member_no=? AND progress_version=? AND purpose=? AND provider=? AND policy_id=?
            """;

    enum State { ISSUED, PROCESSING, VERIFIED, REJECTED, CONSUMED, EXPIRED }
    record Policy(boolean enabled, boolean grantEnabled, String siteKey, String action) {}
    record View(UUID id, State state, long expiresAt, Long retryAt, boolean retrySameToken) {}
    private record Attempt(UUID id, State state, long issued, long expiry, byte[] hash, UUID key,
                           Long lease, String execution, int submissions, Long verifiedUntil) {
        View view(long now) {
            long expiresAt = state == State.VERIFIED ? verifiedUntil : expiry;
            State effective = state != State.CONSUMED && now >= expiresAt ? State.EXPIRED : state;
            return new View(id, effective, expiresAt, effective == State.PROCESSING ? lease : null,
                    effective == State.PROCESSING && submissions < MAX_SUBMISSIONS);
        }
    }
    private record Submission(Attempt attempt, UUID execution, View view) {}

    private final JdbcTemplate db;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final TurnstileProperties config;
    private final TurnstileClient provider;
    private final OnboardingService onboarding;
    private final CreditMapper credits;
    private final CreditTransactions payments;
    private final IdentityMapper identities;
    private final IdentityProperties terms;
    private final OnboardingRateLimit limits;

    OnboardingVerification(JdbcTemplate db, PlatformTransactionManager manager, Clock clock,
                           TurnstileProperties config, TurnstileClient provider, OnboardingService onboarding,
                           CreditMapper credits, CreditTransactions payments, IdentityMapper identities,
                           IdentityProperties terms, OnboardingRateLimit limits, AuthProperties auth) {
        if (config.isGrantEnabled() && "LEGACY".equals(auth.getSignupMode()))
            throw new IllegalArgumentException("신규 온보딩 지급은 LEGACY 가입 모드에서 사용할 수 없습니다.");
        // 가입 후 검증과 최초 지급이 막히는 설정은 기동 단계에서 거부한다.
        if ("GOOGLE_BETA".equals(auth.getSignupMode()) && (!config.isGrantEnabled() || auth.isDemoLoginEnabled()))
            throw new IllegalArgumentException("Google 베타는 Turnstile 지급을 켜고 데모 로그인을 꺼야 합니다.");
        this.db = db;
        this.transaction = new TransactionTemplate(manager);
        this.clock = clock;
        this.config = config;
        this.provider = provider;
        this.onboarding = onboarding;
        this.credits = credits;
        this.payments = payments;
        this.identities = identities;
        this.terms = terms;
        this.limits = limits;
    }

    Policy policy() {
        boolean enabled = config.isVerificationEnabled();
        return new Policy(enabled, config.isGrantEnabled(), enabled ? config.getSiteKey() : null,
                enabled ? config.getAction() : null);
    }

    View issue(long member, long version, boolean renew) {
        enabled();
        limits.check(member, OnboardingRateLimit.Operation.ISSUE);
        return transaction.execute(status -> {
            eligible(member, version);
            long now = now();
            var old = find(member, version, null);
            if (old != null) {
                var view = old.view(now);
                if (view.state == State.VERIFIED || (view.state == State.PROCESSING && now < old.lease)
                        || (!renew && (view.state == State.ISSUED || view.state == State.PROCESSING))) return view;
                if (old.state != State.REJECTED && old.state != State.CONSUMED)
                    db.update("""
                            UPDATE ONBOARDING_VERIFICATION_ATTEMPT SET state='EXPIRED',outcome='SUPERSEDED'
                            WHERE attempt_id=?
                            """, old.id.toString());
            }
            var id = UUID.randomUUID();
            long expiry = now + config.getAttemptLifetime().getSeconds();
            db.update("""
                    INSERT INTO ONBOARDING_VERIFICATION_ATTEMPT(attempt_id,member_no,purpose,provider,
                        progress_version,policy_id,state,issued_epoch,expires_epoch,provider_key)
                    VALUES(?,?,?,?,?,?,'ISSUED',?,?,?)
                    """, id.toString(), member, PURPOSE, PROVIDER, version, config.policyId(), now, expiry,
                    UUID.randomUUID().toString());
            return new View(id, State.ISSUED, expiry, null, false);
        });
    }

    View read(long member, long version, UUID id) {
        enabled();
        limits.check(member, OnboardingRateLimit.Operation.READ);
        return transaction.execute(status -> {
            eligible(member, version);
            var attempt = find(member, version, id);
            return attempt == null && id == null ? null : requireAttempt(attempt).view(now());
        });
    }

    @Transactional(propagation = Propagation.NEVER)
    public View submit(long member, long version, UUID id, String token) {
        enabled();
        limits.check(member, OnboardingRateLimit.Operation.SUBMIT);
        if (token == null || token.isEmpty() || token.length() > 2048
                || token.chars().anyMatch(value -> value < 33 || value > 126))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "검증 응답을 확인해 주세요.");
        var hash = hash(token);
        Submission submission;
        try {
            submission = transaction.execute(status -> receive(member, version, id, hash));
        } catch (DuplicateKeyException replay) {
            log.info("onboarding_verification outcome=TOKEN_REUSE");
            throw new ResponseStatusException(HttpStatus.CONFLICT, "새 보안 검증을 시작해 주세요.");
        }
        if (submission.execution == null) return submission.view;
        var result = provider.verify(token, submission.attempt.key, id, submission.attempt.issued);
        log.info("onboarding_verification outcome={}", result);
        var view = transaction.execute(status -> record(member, version, id, submission.execution, result));
        if (result.retryable() && view.state == State.PROCESSING && view.retrySameToken && view.retryAt <= now())
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "검증 연결에 실패했습니다. 잠시 후 다시 시도해 주세요.");
        return view;
    }

    private Submission receive(long member, long version, UUID id, byte[] hash) {
        eligible(member, version);
        var attempt = requireAttempt(find(member, version, id));
        long now = now();
        var view = attempt.view(now);
        if (view.state == State.CONSUMED || (attempt.hash != null && !MessageDigest.isEqual(attempt.hash, hash)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "새 보안 검증을 시작해 주세요.");
        if (view.state != State.ISSUED && (!view.retrySameToken || now < attempt.lease))
            return new Submission(attempt, null, view);
        var execution = UUID.randomUUID();
        long lease = now + config.getConnectTimeout().getSeconds() + config.getResponseTimeout().getSeconds() + 5;
        db.update("""
                UPDATE ONBOARDING_VERIFICATION_ATTEMPT SET state='PROCESSING',token_hash=?,lease_epoch=?,
                    execution_id=?,submissions=submissions+1,outcome=NULL WHERE attempt_id=?
                """, hash, lease, execution.toString(), id.toString());
        return new Submission(attempt, execution, null);
    }

    private View record(long member, long version, UUID id, UUID execution, TurnstileClient.Outcome result) {
        eligible(member, version);
        var attempt = requireAttempt(find(member, version, id));
        long now = now();
        if (attempt.state != State.PROCESSING || !execution.toString().equals(attempt.execution))
            return attempt.view(now);
        if (now >= attempt.expiry) {
            db.update("UPDATE ONBOARDING_VERIFICATION_ATTEMPT SET state='EXPIRED' WHERE attempt_id=?", id.toString());
        } else if (result == TurnstileClient.Outcome.VERIFIED) {
            db.update("""
                    UPDATE ONBOARDING_VERIFICATION_ATTEMPT SET state='VERIFIED',verified_epoch=?,
                        verified_until_epoch=?,outcome=? WHERE attempt_id=?
                    """, now, now + config.getVerifiedLifetime().getSeconds(), result.name(), id.toString());
        } else {
            State next = result.retryable() && attempt.submissions < MAX_SUBMISSIONS ? State.PROCESSING : State.REJECTED;
            db.update("UPDATE ONBOARDING_VERIFICATION_ATTEMPT SET state=?,lease_epoch=?,outcome=? WHERE attempt_id=?",
                    next.name(), now, result.name(), id.toString());
        }
        return requireAttempt(find(member, version, id)).view(now);
    }

    CreditSummary complete(long member, long version, UUID id) {
        boolean replay = id != null && id.toString().equals(credits.completedAttempt(member, version))
                && credits.onboardingCreditComplete(member);
        if (!replay) {
            if (!config.isGrantEnabled()) throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "현재 최초 크레딧을 받을 수 없습니다.");
            limits.check(member, OnboardingRateLimit.Operation.COMPLETE);
        }
        return payments.completeOnboarding(member, version, id);
    }

    private void eligible(long member, long version) {
        onboarding.requireCreditCompletionEligibility(member, version);
        if (credits.hasInitialGrant(member))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "최초 지급 이력이 이미 있습니다.");
        var consent = identities.profile(member);
        if (consent == null || consent.consentedAtEpoch() <= 0 || terms.getTermsVersion().isBlank()
                || terms.getPrivacyVersion().isBlank() || !terms.getTermsVersion().equals(consent.termsVersion())
                || !terms.getPrivacyVersion().equals(consent.privacyVersion()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "현재 약관 동의를 확인해 주세요.");
    }

    private Attempt find(long member, long version, UUID id) {
        String suffix = id == null ? " ORDER BY sequence_no DESC LIMIT 1" : " AND attempt_id=?";
        Object[] args = id == null ? new Object[]{member, version, PURPOSE, PROVIDER, config.policyId()}
                : new Object[]{member, version, PURPOSE, PROVIDER, config.policyId(), id.toString()};
        // Every attempt mutation already holds the MEMBER lock, including credit consumption.
        return db.query(SELECT + suffix, (rs, row) -> new Attempt(
                UUID.fromString(rs.getString(1)), State.valueOf(rs.getString(2)), rs.getLong(3), rs.getLong(4),
                rs.getBytes(5), UUID.fromString(rs.getString(6)), rs.getObject(7, Long.class), rs.getString(8),
                rs.getInt(9), rs.getObject(10, Long.class)), args).stream().findFirst().orElse(null);
    }

    private static Attempt requireAttempt(Attempt attempt) {
        if (attempt == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "검증 시도를 찾을 수 없습니다.");
        return attempt;
    }

    private void enabled() {
        if (!config.isVerificationEnabled()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "현재 보안 검증을 이용할 수 없습니다.");
    }

    private long now() {
        return clock.instant().getEpochSecond();
    }

    private static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
