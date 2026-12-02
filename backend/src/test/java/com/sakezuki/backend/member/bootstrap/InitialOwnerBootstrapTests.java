package com.sakezuki.backend.member.bootstrap;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class InitialOwnerBootstrapTests {
    @Test void onlyExplicitMatchingProductionTargetWithClosedSignupIsEligible() {
        var env = new HashMap<>(Map.of("MYSQL_DATABASE", "sakezuki", "MYSQL_HOST", "mysql", "MYSQL_PORT", "3306",
                "MYSQL_USER", "synthetic", "MYSQL_PASSWORD", "synthetic"));
        String[] approved = {"--production", "sakezuki"};
        assertEquals("sakezuki", InitialOwnerBootstrap.productionSchema(approved, env));
        assertThrows(IllegalStateException.class, () -> InitialOwnerBootstrap.productionSchema(new String[0], env));
        assertThrows(IllegalStateException.class, () ->
                InitialOwnerBootstrap.productionSchema(new String[]{"--production", "other"}, env));
        env.put("MYSQL_DATABASE", "sakezuki_owner_it");
        assertThrows(IllegalStateException.class, () ->
                InitialOwnerBootstrap.productionSchema(new String[]{"--production", "sakezuki_owner_it"}, env));
        env.put("MYSQL_DATABASE", "sakezuki");
        env.put("MYSQL_HOST", "localhost");
        assertThrows(IllegalStateException.class, () -> InitialOwnerBootstrap.productionSchema(approved, env));
        env.put("MYSQL_HOST", "mysql");
        env.put("IDENTITY_TERMS_VERSION", "test");
        env.put("IDENTITY_PRIVACY_VERSION", "test");
        env.put("IDENTITY_TERMS_URL", "/terms");
        env.put("IDENTITY_PRIVACY_URL", "/privacy");
        assertThrows(IllegalStateException.class, () -> InitialOwnerBootstrap.productionSchema(approved, env));
    }
}
