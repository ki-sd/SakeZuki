package com.sakezuki.backend.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Component
@ConditionalOnProperty(name = "sakezuki.blue-green.enabled", havingValue = "true")
public class SharedSchema {
    private final JdbcTemplate database;
    private final String check;

    public SharedSchema(JdbcTemplate database) throws IOException {
        this.database = database;
        check = new ClassPathResource("blue-green/shared-schema-check.sql")
                .getContentAsString(StandardCharsets.UTF_8);
    }

    public void verify() {
        var issues = database.queryForList(check, String.class);
        if (!issues.isEmpty()) {
            throw new IllegalStateException("Invalid Blue/Green shared schema: " + String.join("; ", issues));
        }
        database.queryForList("SELECT 1 FROM SPRING_SESSION LIMIT 0");
        database.queryForList("SELECT 1 FROM SPRING_SESSION_ATTRIBUTES LIMIT 0");
        database.queryForList("SELECT 1 FROM SAKEZUKI_GENERATION_BUDGET LIMIT 0");
        database.queryForList("SELECT 1 FROM SAKEZUKI_OAUTH_REQUEST LIMIT 0");
    }
}
