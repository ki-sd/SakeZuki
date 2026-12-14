package com.sakezuki.backend.recommend.service;

import com.sakezuki.backend.recommend.PairingFood;
import com.sakezuki.backend.recommend.dto.CandidateFacts;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static com.sakezuki.backend.recommend.service.EvaluationTransport.*;
import static org.junit.jupiter.api.Assertions.*;

class EvaluationTransportTests {
    @Test void scopeCannotBeReopened(@TempDir Path temp) throws Exception {
        UUID run = UUID.randomUUID();
        claimRun(temp, run);
        assertThrows(FileAlreadyExistsException.class, () -> claimRun(temp, run));
    }

    @Test void validatesDestinationAndSerializedLimitsBeforeConnecting() throws Exception {
        try (var provider = new EvaluationProvider()) {
            var gate = new EvaluationTransport(provider.port(), 16, BUDGET);
            for (var address : List.of("http://invalid.invalid" + ENDPOINT,
                    "http://127.0.0.1:" + (provider.port() == 1 ? 2 : 1) + ENDPOINT,
                    url(provider.port()).replace(MODEL, "other-model"), url(provider.port()).replace("generateContent", "countTokens"),
                    url(provider.port()) + "?key=synthetic")) {
                assertThrows(IllegalStateException.class, () -> request(gate, address, validBody()));
            }
            assertThrows(IllegalStateException.class, () -> request(gate, url(provider.port()), "a".repeat(INPUT + 1)));
            assertThrows(IllegalStateException.class, () -> request(gate, url(provider.port()),
                    validBody().replace("2048", "2049")));
            assertEquals(0, gate.totals().attempts());
            assertEquals(0, provider.requests());
        }
    }

    @Test void exactReservationAndAtomicWireLimit() throws Exception {
        try (var provider = new EvaluationProvider(); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var gate = new EvaluationTransport(provider.port(), 16, BUDGET);
            var work = IntStream.range(0, 24).mapToObj(i -> pool.submit(() -> {
                try { request(gate, url(provider.port()), validBody()); }
                catch (IllegalStateException blocked) { /* 제한 경쟁에 진 요청 */ }
            })).toList();
            for (var future : work) future.get();
            assertEquals(16, provider.requests());
            assertEquals(16, gate.totals().events().size());
            assertEquals(16 * 659_000, gate.totals().committedNanoUsd());
            var usage = gate.totals().events().getFirst().usage();
            assertEquals(new Usage(800, 120, 80, 300, 1000L), usage);
        }
        try (var provider = new EvaluationProvider()) {
            var gate = new EvaluationTransport(provider.port(), 16, RESERVATION * 2 - 1);
            provider.scenario(EvaluationProvider.Scenario.USAGE_UNKNOWN);
            request(gate, url(provider.port()), validBody());
            assertThrows(IllegalStateException.class, () -> request(gate, url(provider.port()), validBody()));
            assertEquals(1, provider.requests());
            assertEquals(RESERVATION, gate.totals().committedNanoUsd());
        }
    }

    @ParameterizedTest
    @EnumSource(value = EvaluationProvider.Scenario.class, names = {
            "THROTTLED", "UNAVAILABLE", "REDIRECT", "TIMEOUT", "LOST", "INVALID_JSON", "SCHEMA_NULL", "WRONG_MODEL", "USAGE_LIMIT"
    })
    void sdkSpringAndSchemaFailuresNeverResend(EvaluationProvider.Scenario scenario) throws Exception {
        try (var provider = new EvaluationProvider()) {
            var gate = new EvaluationTransport(provider.port(), 16, BUDGET);
            provider.scenario(scenario);
            try (var sdk = gate.sdk(scenario == EvaluationProvider.Scenario.TIMEOUT ? Duration.ofMillis(900) : Duration.ofSeconds(5))) {
                assertThrows(IllegalStateException.class, () -> gate.service(sdk).analyzeFood("야키토리 소금"));
                assertEquals(1, provider.requests());
                assertEquals(1, gate.totals().attempts());
                String state = gate.totals().events().getFirst().state();
                assertEquals(switch (scenario) {
                    case THROTTLED, UNAVAILABLE -> "HTTP_ERROR";
                    case SCHEMA_NULL -> "OK"; // 사용량은 확정됐고 Spring Schema 후속 전송이 차단된다.
                    case WRONG_MODEL -> "MODEL_MISMATCH";
                    case LOST -> "RESPONSE_LOST";
                    default -> scenario.name();
                }, state);
                if (scenario == EvaluationProvider.Scenario.SCHEMA_NULL) assertTrue(gate.totals().blocked() >= 1);
                else assertEquals(RESERVATION, gate.totals().committedNanoUsd());
            }
        }
    }

    @Test void acceptsMockUsageUnknownAndSeparatesProductCandidateValidation() throws Exception {
        try (var provider = new EvaluationProvider()) {
            var gate = new EvaluationTransport(provider.port(), 16, BUDGET);
            try (var sdk = gate.sdk(Duration.ofSeconds(5))) {
                var service = gate.service(sdk);
                provider.scenario(EvaluationProvider.Scenario.USAGE_UNKNOWN);
                assertNotNull(service.analyzeFood("야키토리 소금"));
                assertEquals("USAGE_UNKNOWN", gate.totals().events().getFirst().state());
                assertEquals(RESERVATION, gate.totals().committedNanoUsd());
                provider.scenario(EvaluationProvider.Scenario.TOO_FEW);
                var items = service.assessCandidates(PairingFood.parse("야키토리 소금"),
                        List.of(new CandidateFacts(12, "純米酒", null, null, null, null, null, null, "fixture")));
                assertThrows(IllegalStateException.class, () -> CandidateRanker.validate(items, java.util.Map.of()));
                assertEquals(2, provider.requests());
            }
        }
    }

    @Test void connectionFailureHasNoProviderResponseAndReservesBudget() throws Exception {
        var provider = new EvaluationProvider();
        var gate = new EvaluationTransport(provider.port(), 16, BUDGET);
        provider.close();
        assertThrows(IllegalStateException.class, () -> request(gate, url(provider.port()), validBody()));
        assertEquals(0, provider.requests());
        assertEquals("CONNECTION_FAILED", gate.totals().events().getFirst().state());
        assertEquals(RESERVATION, gate.totals().committedNanoUsd());
    }

    private static String validBody() { return "{\"generationConfig\":{\"maxOutputTokens\":2048}}"; }
    private static String url(int port) { return "http://127.0.0.1:" + port + ENDPOINT; }

    private static void request(EvaluationTransport gate, String url, String body) {
        gate.one(Stage.ANALYSIS, () -> {
            var req = new Request.Builder().url(url).post(RequestBody.create(body, MediaType.get("application/json"))).build();
            try (var response = gate.client(Duration.ofSeconds(10)).newCall(req).execute()) {
                assertEquals(200, response.code());
            } catch (IOException error) {
                throw new IllegalStateException(error);
            }
            return null;
        });
    }
}
