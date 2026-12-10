package com.sakezuki.backend.onboarding;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties("turnstile")
public class TurnstileProperties implements InitializingBean {
    private boolean enabled;
    private boolean verificationEnabled;
    private boolean grantEnabled;
    private String siteKey = "";
    private String secret = "";
    private List<String> hostnames = List.of();
    private String action = "onboarding_grant";
    private Duration attemptLifetime = Duration.ofMinutes(5);
    private Duration verifiedLifetime = Duration.ofMinutes(5);
    private Duration connectTimeout = Duration.ofSeconds(2);
    private Duration responseTimeout = Duration.ofSeconds(4);
    private int saveLimit = 60;
    private int issueLimit = 5;
    private int readLimit = 60;
    private int submitLimit = 12;
    private int completeLimit = 12;

    @Override
    public void afterPropertiesSet() {
        hostnames = hostnames.stream().map(host -> host.strip().toLowerCase(Locale.ROOT)).distinct().sorted().toList();
        if (!validLimits() || !action.matches("[A-Za-z0-9_-]{1,32}")
                || !bounded(attemptLifetime, 30, 900) || !bounded(verifiedLifetime, 30, 900)
                || !bounded(connectTimeout, 1, 10) || !bounded(responseTimeout, 1, 15)
                || (verificationEnabled && !enabled) || (grantEnabled && !verificationEnabled)
                || (enabled && (!siteKey.matches("[A-Za-z0-9_-]{1,128}") || !secret.matches("[A-Za-z0-9_-]{1,128}") || hostnames.isEmpty()
                        || siteKey.matches("[123]x0{20}[A-Z]{2}") || secret.matches("[123]x0{31}[A-Z]{2}")
                        || hostnames.stream().anyMatch(host -> !host.matches(
                                "(?=.{1,253}$)[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+"))))) {
            throw new IllegalArgumentException("Turnstile 검증 설정을 확인해 주세요.");
        }
    }

    private boolean validLimits() {
        return java.util.stream.IntStream.of(saveLimit, issueLimit, readLimit, submitLimit, completeLimit)
                .allMatch(limit -> limit >= 1 && limit <= 300);
    }

    private static boolean bounded(Duration value, long min, long max) {
        return value.getNano() == 0 && value.getSeconds() >= min && value.getSeconds() <= max;
    }

    public String contract() {
        return "auth-next-06:v23:" + policyId();
    }

    String policyId() {
        var policy = String.join("|", Boolean.toString(enabled), Boolean.toString(verificationEnabled),
                Boolean.toString(grantEnabled), siteKey, String.join(",", hostnames), action,
                attemptLifetime.toString(), verifiedLifetime.toString(), connectTimeout.toString(),
                responseTimeout.toString(), OnboardingRateLimit.contract(this));
        return UUID.nameUUIDFromBytes(policy.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
