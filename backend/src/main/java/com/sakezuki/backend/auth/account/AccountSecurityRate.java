package com.sakezuki.backend.auth.account;

import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Component
@RequiredArgsConstructor
class AccountSecurityRate {
    enum Operation {
        READ(60), CREATE(8), PASSWORD(5), OAUTH_PREPARE(8), OAUTH_START(8), CALLBACK(16), CHANGE(10),
        SESSION_READ(60), SESSION_CHANGE(10);

        final int limit;

        Operation(int limit) { this.limit = limit; }
    }

    private final JdbcTemplate db;
    private final Clock clock;
    private final AccountSecurityProperties config;
    private final MemberLifecycleProperties lifecycle;

    @Transactional(noRollbackFor = RateLimited.class)
    public void check(long member, Operation operation) {
        if (!config.enabled() && !lifecycle.isWithdrawalEnabled() && operation != Operation.SESSION_READ && operation != Operation.SESSION_CHANGE) return;
        long now = clock.instant().getEpochSecond();
        long window = now - Math.floorMod(now, 60);
        db.update("""
                INSERT INTO ACCOUNT_SECURITY_RATE(member_no,operation,window_epoch,hits) VALUES (?,?,?,0)
                ON DUPLICATE KEY UPDATE hits=IF(window_epoch < ?,0,hits),window_epoch=GREATEST(window_epoch,?)
                """, member, operation.name(), window, window, window);
        if (db.update("""
                UPDATE ACCOUNT_SECURITY_RATE SET hits=hits+1 WHERE member_no=? AND operation=? AND hits<?
                """, member, operation.name(), operation.limit) == 1) return;
        long stored = db.queryForObject("SELECT window_epoch FROM ACCOUNT_SECURITY_RATE WHERE member_no=? AND operation=?",
                Long.class, member, operation.name());
        if (db.update("""
                UPDATE ACCOUNT_SECURITY_RATE SET hits=hits+1 WHERE member_no=? AND operation=? AND hits=?
                """, member, operation.name(), operation.limit) == 1) {
            db.update("""
                    INSERT INTO ACCOUNT_SECURITY_AUDIT(member_no,operation,outcome,event_epoch)
                    VALUES (?,?,'RATE_LIMITED',?)
                    """, member, operation.name(), now);
        }
        // The caller receives the exception after this short transaction commits.
        throw new RateLimited(stored + 60 - now);
    }

    static final class RateLimited extends ResponseStatusException {
        private final long seconds;

        RateLimited(long seconds) {
            super(HttpStatus.TOO_MANY_REQUESTS, "잠시 후 다시 시도해 주세요.");
            this.seconds = seconds;
        }

        @Override public HttpHeaders getHeaders() {
            var headers = new HttpHeaders();
            headers.setCacheControl("no-store");
            headers.set(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, seconds)));
            return headers;
        }
    }
}
