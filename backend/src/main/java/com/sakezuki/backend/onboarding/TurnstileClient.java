package com.sakezuki.backend.onboarding;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
class TurnstileClient {
    enum Outcome {
        VERIFIED, HTTP_ERROR, TIMEOUT, UNAVAILABLE, MALFORMED, CONFIGURATION, PROVIDER_ERROR,
        REJECTED, TIMEOUT_OR_DUPLICATE, HOSTNAME, ACTION, CDATA, CHALLENGE_TIME;

        boolean retryable() {
            return switch (this) {
                case HTTP_ERROR, TIMEOUT, UNAVAILABLE, MALFORMED, PROVIDER_ERROR -> true;
                default -> false;
            };
        }
    }

    private static final URI SITEVERIFY = URI.create("https://challenges.cloudflare.com/turnstile/v0/siteverify");
    private final TurnstileProperties config;
    private final Clock clock;
    private final URI endpoint;
    private final HttpClient client;
    private final ObjectMapper json = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    @Autowired
    TurnstileClient(TurnstileProperties config, Clock clock) {
        this(config, clock, SITEVERIFY);
    }

    // Alternate endpoints can only be supplied from Java test code.
    TurnstileClient(TurnstileProperties config, Clock clock, URI endpoint) {
        this.config = config;
        this.clock = clock;
        this.endpoint = endpoint;
        this.client = HttpClient.newBuilder().connectTimeout(config.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    Outcome verify(String token, UUID key, UUID attempt, long issuedEpoch) {
        if (!config.isVerificationEnabled() || config.getSecret().isBlank()) return Outcome.CONFIGURATION;
        try {
            String body = json.writeValueAsString(Map.of("secret", config.getSecret(), "response", token,
                    "idempotency_key", key.toString()));
            var request = HttpRequest.newBuilder(endpoint).timeout(config.getResponseTimeout())
                    .header("Content-Type", "application/json").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            try {
                var response = pending.get(config.getResponseTimeout().toMillis(), TimeUnit.MILLISECONDS);
                if (response.statusCode() != 200) return Outcome.HTTP_ERROR;
                if (response.body().length() > 8192) return Outcome.MALFORMED;
                return validate(json.readTree(response.body()), attempt, issuedEpoch);
            } catch (TimeoutException timeout) {
                pending.cancel(true);
                return Outcome.TIMEOUT;
            } catch (ExecutionException failed) {
                return failed.getCause() instanceof java.net.http.HttpTimeoutException
                        ? Outcome.TIMEOUT : Outcome.UNAVAILABLE;
            } catch (InterruptedException interrupted) {
                pending.cancel(true);
                Thread.currentThread().interrupt();
                return Outcome.UNAVAILABLE;
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
            return Outcome.MALFORMED;
        }
    }

    private Outcome validate(JsonNode result, UUID attempt, long issuedEpoch) {
        if (result == null || !result.path("success").isBoolean()) return Outcome.MALFORMED;
        if (!result.path("success").booleanValue()) {
            for (var code : result.path("error-codes")) {
                if ("timeout-or-duplicate".equals(code.asText())) return Outcome.TIMEOUT_OR_DUPLICATE;
                if ("internal-error".equals(code.asText())) return Outcome.PROVIDER_ERROR;
                if ("invalid-input-secret".equals(code.asText()) || "missing-input-secret".equals(code.asText()))
                    return Outcome.CONFIGURATION;
            }
            return Outcome.REJECTED;
        }
        var host = result.path("hostname").textValue();
        if (host == null || !config.getHostnames().contains(host.toLowerCase(Locale.ROOT))) return Outcome.HOSTNAME;
        if (!config.getAction().equals(result.path("action").textValue())) return Outcome.ACTION;
        if (!attempt.toString().equals(result.path("cdata").textValue())) return Outcome.CDATA;
        try {
            var value = result.path("challenge_ts").textValue();
            if (value == null) return Outcome.CHALLENGE_TIME;
            var challenge = Instant.parse(value);
            var now = clock.instant();
            if (challenge.isAfter(now.plusSeconds(10)) || challenge.isBefore(Instant.ofEpochSecond(issuedEpoch - 10))
                    || !now.isBefore(challenge.plusSeconds(300))) return Outcome.CHALLENGE_TIME;
        } catch (DateTimeParseException malformed) {
            return Outcome.CHALLENGE_TIME;
        }
        return Outcome.VERIFIED;
    }
}
