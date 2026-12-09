package com.sakezuki.backend.commons;

import lombok.RequiredArgsConstructor;
import com.sakezuki.backend.config.SharedSchema;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequiredArgsConstructor
public class HealthController {
    private final JdbcTemplate database;
    private final ObjectProvider<SharedSchema> sharedSchema;
    private final com.sakezuki.backend.auth.SignupPolicy signupPolicy;
    private final com.sakezuki.backend.security.oauth.NaverOAuth naver;

    private final com.sakezuki.backend.recommend.examples.PublicRecommendationExamples examples;

    @GetMapping("/api/health/ready")
    public ResponseEntity<?> ready() {
        try {
            database.queryForObject("SELECT 1", Integer.class);
            sharedSchema.ifAvailable(SharedSchema::verify);
            database.queryForList("SELECT onboarding_signup FROM MEMBER LIMIT 1", Boolean.class);
            var identityColumns = database.queryForObject("""
                    SELECT COUNT(*) FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = DATABASE() AND (
                        (TABLE_NAME = 'MEMBER' AND COLUMN_NAME = 'email' AND IS_NULLABLE = 'YES')
                        OR (TABLE_NAME = 'SOCIAL_ACCOUNT' AND COLUMN_NAME IN ('provider', 'provider_user_id')
                            AND COLLATION_NAME = 'utf8mb4_0900_bin' AND IS_NULLABLE = 'NO')
                    )
                    """, Integer.class);
            if (!Integer.valueOf(3).equals(identityColumns)) throw new IllegalStateException("Member identity schema is incompatible");
            database.queryForList("SELECT stage,version,experience_id,example_version,completed_epoch FROM MEMBER_ONBOARDING LIMIT 0");
            return ResponseEntity.ok().header("Cache-Control", "no-store").body(Map.of("status", "UP", "signupPolicy", signupPolicy.contract(),
                    "oauthProviderContract", "auth-next-03:" + naver.contract(),
                    "memberIdentityContract", "auth-next-03a:v20",
                    "onboardingContract", "auth-next-04:v21:" + examples.contract()));
        } catch (RuntimeException error) {
            return ResponseEntity.status(503).header("Cache-Control", "no-store").body(Map.of("status", "DOWN"));
        }
    }
}
