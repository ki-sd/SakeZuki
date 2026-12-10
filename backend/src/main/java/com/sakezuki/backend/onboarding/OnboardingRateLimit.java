package com.sakezuki.backend.onboarding;

import java.time.Clock;
import java.util.Arrays;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Component
@RequiredArgsConstructor
class OnboardingRateLimit {
    enum Operation {
        SAVE(60, TurnstileProperties::getSaveLimit),
        ISSUE(300, TurnstileProperties::getIssueLimit),
        READ(60, TurnstileProperties::getReadLimit),
        SUBMIT(300, TurnstileProperties::getSubmitLimit),
        COMPLETE(60, TurnstileProperties::getCompleteLimit);

        final int seconds;
        final ToIntFunction<TurnstileProperties> limit;

        Operation(int seconds, ToIntFunction<TurnstileProperties> limit) {
            this.seconds = seconds;
            this.limit = limit;
        }
    }

    static String contract(TurnstileProperties config) {
        return Arrays.stream(Operation.values())
                .map(op -> op.name() + ":" + op.limit.applyAsInt(config) + ":" + op.seconds)
                .collect(Collectors.joining(","));
    }

    private final JdbcTemplate db;
    private final Clock clock;
    private final TurnstileProperties config;

    @Transactional
    public void check(long member, Operation operation) {
        if (operation == Operation.SAVE && !config.isVerificationEnabled()) return;
        long now = clock.instant().getEpochSecond();
        long window = now - Math.floorMod(now, operation.seconds);
        db.update("""
                INSERT INTO ONBOARDING_RATE_LIMIT(member_no,operation,window_epoch,hits) VALUES (?,?,?,0)
                ON DUPLICATE KEY UPDATE hits=IF(window_epoch < ?,0,hits),window_epoch=GREATEST(window_epoch,?)
                """, member, operation.name(), window, window, window);
        int changed = db.update("""
                UPDATE ONBOARDING_RATE_LIMIT SET hits=hits+1 WHERE member_no=? AND operation=? AND hits < ?
                """, member, operation.name(), operation.limit.applyAsInt(config));
        if (changed == 0) {
            Long stored = db.queryForObject("SELECT window_epoch FROM ONBOARDING_RATE_LIMIT WHERE member_no=? AND operation=?",
                    Long.class, member, operation.name());
            throw limited(stored + operation.seconds - now);
        }
    }

    static ResponseStatusException limited(long seconds) {
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "잠시 후 다시 시도해 주세요.") {
            @Override public HttpHeaders getHeaders() {
                var headers = new HttpHeaders();
                headers.setCacheControl("no-store");
                headers.set(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, seconds)));
                return headers;
            }
        };
    }
}
