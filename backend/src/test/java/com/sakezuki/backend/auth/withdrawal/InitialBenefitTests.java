package com.sakezuki.backend.auth.withdrawal;

import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InitialBenefitTests {
    @Test
    void enabledPolicyRequiresVersionedIndependentKey() {
        var db = mock(JdbcTemplate.class);
        assertThrows(IllegalArgumentException.class, () -> new InitialBenefit(db, policy(true, Map.of()), Clock.systemUTC()));
        assertThrows(IllegalArgumentException.class, () ->
                new InitialBenefit(db, policy(true, Map.of("test", "c2hvcnQ=")), Clock.systemUTC()));
        var disabled = new InitialBenefit(db, policy(false, Map.of()), Clock.systemUTC());
        assertTrue(disabled.ready());
        assertTrue(disabled.claim(1, true));
        verifyNoInteractions(db);
    }

    private WithdrawalPolicy policy(boolean enabled, Map<String, String> keys) {
        return new WithdrawalPolicy(false, enabled, "fixture", 365, 90, 30, 30, "test", keys);
    }
}
