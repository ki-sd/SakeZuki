package com.sakezuki.backend.commons;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequiredArgsConstructor
public class HealthController {
    private final JdbcTemplate database;
    @Value("${sakezuki.blue-green.enabled:false}")
    private boolean sharedState;
    @GetMapping("/api/health/ready")
    public ResponseEntity<?> ready() {
        try {
            database.queryForObject("SELECT 1", Integer.class);
            if (sharedState) {
                database.queryForList("SELECT 1 FROM SPRING_SESSION LIMIT 0");
                database.queryForList("SELECT 1 FROM SPRING_SESSION_ATTRIBUTES LIMIT 0");
                database.queryForList("SELECT 1 FROM SAKEZUKI_GENERATION_BUDGET LIMIT 0");
                database.queryForList("SELECT 1 FROM SAKEZUKI_OAUTH_REQUEST LIMIT 0");
            }
            return ResponseEntity.ok().header("Cache-Control", "no-store").body(Map.of("status", "UP"));
        } catch (RuntimeException error) {
            return ResponseEntity.status(503).header("Cache-Control", "no-store").body(Map.of("status", "DOWN"));
        }
    }
}
