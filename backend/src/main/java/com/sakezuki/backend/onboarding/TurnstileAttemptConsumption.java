package com.sakezuki.backend.onboarding;

import static com.sakezuki.backend.onboarding.OnboardingVerification.PROVIDER;
import static com.sakezuki.backend.onboarding.OnboardingVerification.PURPOSE;

import java.time.Clock;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
class TurnstileAttemptConsumption implements VerifiedOnboardingAttempts {
    private final JdbcTemplate db;
    private final Clock clock;
    private final TurnstileProperties config;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean consume(long member, UUID attemptId, long progressVersion) {
        if (!config.isGrantEnabled()) return false;
        long now = clock.instant().getEpochSecond();
        return db.update("""
                UPDATE ONBOARDING_VERIFICATION_ATTEMPT SET state='CONSUMED',consumed_epoch=?
                WHERE attempt_id=? AND member_no=? AND progress_version=? AND purpose=? AND provider=?
                    AND policy_id=? AND state='VERIFIED' AND verified_until_epoch>? AND verified_epoch<=?
                """, now, attemptId.toString(), member, progressVersion, PURPOSE, PROVIDER, config.policyId(), now, now) == 1;
    }

}
