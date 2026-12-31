package com.sakezuki.backend.recommend.observation;

import com.google.genai.Client;
import com.google.genai.types.ClientOptions;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import com.sakezuki.backend.recommend.service.GeminiRecommendServiceImpl;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import static org.junit.jupiter.api.Assertions.*;

class RecommendationObservationTest {
    @Test
    void sdkRetriesCountAsSeparateExchangesAndOnlyReturnedTokensAreRecorded() throws Exception {
        var exchanges = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/models/fixture-model:generateContent", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                int count = exchanges.incrementAndGet();
                String usage = count == 2 ? """
                        ,"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":3,
                            "totalTokenCount":17,"cachedContentTokenCount":2,"thoughtsTokenCount":4}
                        """ : "";
                String payload = """
                        {"modelVersion":"fixture-model","candidates":[{"finishReason":"STOP","content":{"role":"model","parts":[
                        {"text":"{\\"sakeTypes\\":[],\\"sakeMeterMin\\":-3.0,\\"sakeMeterMax\\":5.0,\\"acidityMin\\":1.0,\\"acidityMax\\":2.0,\\"polishingRatioMin\\":45.0,\\"polishingRatioMax\\":70.0,\\"reason\\":\\"fixture\\"}"}]}}]%s}
                        """.formatted(usage);
                if (count == 1) payload = """
                        {"error":{"code":429,"message":"synthetic fixture","status":"RESOURCE_EXHAUSTED"}}
                        """;
                byte[] body = payload.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(count == 1 ? 429 : 200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var http = new OkHttpClient.Builder().addNetworkInterceptor(GeminiObservationTransport::observe).build();
        try (var sdk = Client.builder().apiKey("isolated-fixture").clientOptions(ClientOptions.builder().customHttpClient(http).build())
                .httpOptions(HttpOptions.builder().baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                        .timeout(3000).retryOptions(HttpRetryOptions.builder().attempts(2).build()).build()).build()) {
            var model = GoogleGenAiChatModel.builder().genAiClient(sdk)
                    .options(GoogleGenAiChatOptions.builder().model("fixture-model").build()).build();
            var service = new GeminiRecommendServiceImpl(ChatClient.builder(model));
            try (var scope = RecommendationObservation.open()) {
                assertEquals("fixture", service.analyzeFood("야키토리").getReason());
                assertEquals("fixture", service.analyzeFood("야키토리").getReason());
                var attempts = scope.snapshot().attempts();
                assertEquals(3, exchanges.get());
                assertEquals(3, attempts.size());
                assertEquals(Integer.valueOf(429), attempts.getFirst().httpStatus());
                assertTrue(attempts.get(1).retry());
                assertFalse(attempts.getLast().retry());
                assertEquals(new RecommendationObservation.Tokens(10,3,17,2,4),attempts.get(1).tokens());
                assertNull(attempts.getLast().tokens());
                assertTrue(scope.snapshot().transportComplete());
            }
            assertNull(RecommendationObservation.current());
        } finally { server.stop(0); }
    }

    @Test
    void zeroCallsAndMissingTransportAreDifferent() {
        try (var scope = RecommendationObservation.open()) {
            RecommendationObservation.cache(RecommendationObservation.Cache.HIT);
            assertTrue(scope.snapshot().transportComplete());
            assertTrue(scope.snapshot().attempts().isEmpty());
            scope.modelFinished(scope.beginModel(), null,
                    new IllegalStateException(new java.net.SocketTimeoutException()));
            assertFalse(scope.snapshot().transportComplete());
            assertEquals(RecommendationObservation.Failure.PROVIDER_TIMEOUT, scope.snapshot().failure());
        }
    }
}
