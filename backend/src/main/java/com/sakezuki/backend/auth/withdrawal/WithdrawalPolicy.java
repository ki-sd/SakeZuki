package com.sakezuki.backend.auth.withdrawal;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("member-cleanup")
public record WithdrawalPolicy(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("false") boolean benefitEnabled,
        @DefaultValue("withdrawal-v1") String version,
        @DefaultValue("365") int benefitDays,
        @DefaultValue("90") int evidenceDays,
        @DefaultValue("30") int targetDays,
        @DefaultValue("30") int backupDays,
        @DefaultValue("") String currentKey,
        Map<String, String> keys) {

    public WithdrawalPolicy {
        keys = keys == null ? Map.of() : Map.copyOf(keys);
        if (!version.matches("[a-zA-Z0-9._-]{1,32}") || benefitDays < 1 || evidenceDays < 1
                || targetDays < 1 || backupDays < 1 || !keys.keySet().stream().allMatch(k -> k.matches("[a-z0-9]{1,24}"))) {
            throw new IllegalArgumentException("Invalid member cleanup policy");
        }
    }

    public long deadline(long epoch, int days) {
        return Math.addExact(epoch, days * 86_400L);
    }

    public String contract() {
        String keyVersions = benefitEnabled ? currentKey + "." + String.join(".", new java.util.TreeSet<>(keys.keySet())) : "off";
        return "auth-next-10c:v27:" + enabled + ":" + benefitEnabled + ":" + version + ":" + targetDays
                + ":" + benefitDays + ":" + evidenceDays + ":" + backupDays + ":" + keyVersions;
    }

    @Override
    public String toString() {
        return "WithdrawalPolicy[redacted]";
    }
}
