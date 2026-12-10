package com.sakezuki.backend.onboarding;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static com.sakezuki.backend.onboarding.TurnstileClient.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class TurnstileClientTests {
    private static final Instant NOW = Instant.parse("2026-12-10T08:00:00Z");
    private static final UUID ATTEMPT = UUID.randomUUID();
    private static final UUID KEY = UUID.randomUUID();
    private final AtomicReference<String> body = new AtomicReference<>();
    private final AtomicReference<String> request = new AtomicReference<>();
    private final AtomicReference<Integer> status = new AtomicReference<>(200);
    private HttpServer server;
    private TurnstileClient client;

    @BeforeEach void setup() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                if (status.get() == 408) slow();
                byte[] response = body.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status.get(), response.length);
                if (status.get() == 206) slow();
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        client = new TurnstileClient(config(), Clock.fixed(NOW, ZoneOffset.UTC),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
        body.set("""
                {"success":true,"hostname":"app.example.test","action":"onboarding_grant",
                "cdata":"%s","challenge_ts":"2026-12-10T07:59:58Z"}
                """.formatted(ATTEMPT));
    }

    private static void slow() {
        try { Thread.sleep(1600); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    private static TurnstileProperties config() {
        var config = new TurnstileProperties();
        config.setEnabled(true);
        config.setVerificationEnabled(true);
        config.setSiteKey("fixture-site-key");
        config.setSecret("fixture-secret");
        config.setHostnames(List.of("app.example.test"));
        config.setResponseTimeout(Duration.ofSeconds(1));
        config.afterPropertiesSet();
        return config;
    }

    @AfterEach void stop() { server.stop(0); }

    @Test void verifiesBindingAndSendsStableKeyWithoutIp() throws Exception {
        assertEquals(VERIFIED, verify());
        var parsed = new tools.jackson.databind.ObjectMapper().readTree(request.get());
        assertEquals(KEY.toString(), parsed.path("idempotency_key").asText());
        assertEquals("fixture-token", parsed.path("response").asText());
        assertEquals("fixture-secret", parsed.path("secret").asText());
        assertFalse(parsed.has("remoteip"));
        assertEquals(VERIFIED, verify());
        assertEquals(parsed, new tools.jackson.databind.ObjectMapper().readTree(request.get()));
        var otherKey = UUID.randomUUID();
        assertEquals(VERIFIED, client.verify("fixture-token", otherKey, ATTEMPT, NOW.getEpochSecond() - 299));
        assertEquals(otherKey.toString(), new tools.jackson.databind.ObjectMapper().readTree(request.get())
                .path("idempotency_key").asText());
    }

    @ParameterizedTest
    @CsvSource(value = {
            "true|false|REJECTED", "true|null|MALFORMED",
            "app.example.test|app.example.test.invalid|HOSTNAME",
            "app.example.test||HOSTNAME",
            "onboarding_grant|other_action|ACTION", "onboarding_grant||ACTION",
            "cdata|other_field|CDATA", "challenge_ts|other_field|CHALLENGE_TIME",
            "2026-12-10T07:59:58Z|bad|CHALLENGE_TIME",
            "2026-12-10T07:59:58Z|2026-12-10T07:55:00Z|CHALLENGE_TIME",
            "2026-12-10T07:59:58Z|2026-12-10T08:00:11Z|CHALLENGE_TIME"
    }, delimiter = '|')
    void rejectsMalformedAndMismatchedSuccess(String from, String to, TurnstileClient.Outcome expected) {
        body.set(body.get().replace(from, to == null ? "" : to));
        assertEquals(expected, verify());
    }

    @Test void handlesProviderFailures() {
        body.set("{");
        assertEquals(MALFORMED, verify());
        body.set("{}");
        assertEquals(MALFORMED, verify());
        body.set("{\"success\":false,\"error-codes\":[\"timeout-or-duplicate\"]}");
        assertEquals(TIMEOUT_OR_DUPLICATE, verify());
        body.set("{\"success\":false,\"error-codes\":[\"invalid-input-secret\"]}");
        assertEquals(CONFIGURATION, verify());
        body.set("{\"success\":false,\"error-codes\":[\"internal-error\"]}");
        assertEquals(PROVIDER_ERROR, verify());
        status.set(429);
        assertEquals(HTTP_ERROR, verify());
        status.set(503);
        assertEquals(HTTP_ERROR, verify());
        status.set(408);
        assertEquals(TIMEOUT, verify());
    }

    @Test void responseDeadlineIncludesAnAnnouncedButStalledBody() {
        status.set(206);
        assertEquals(TIMEOUT, verify());
    }

    @Test void rejectsMissingAndDummySettingsAndKeepsSecretsOutOfContract() {
        var config = config();
        var contract = config.contract();
        config.setSecret("rotated-fixture-secret");
        assertEquals(contract, config.contract());
        config.setSecret("1x0000000000000000000000000000000AA");
        assertThrows(IllegalArgumentException.class, config::afterPropertiesSet);
        config.setSecret("");
        assertThrows(IllegalArgumentException.class, config::afterPropertiesSet);
        config.setSecret("fixture-secret");
        config.setHostnames(List.of());
        assertThrows(IllegalArgumentException.class, config::afterPropertiesSet);
    }

    private TurnstileClient.Outcome verify() {
        return client.verify("fixture-token", KEY, ATTEMPT, NOW.getEpochSecond() - 299);
    }
}
