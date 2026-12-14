package com.sakezuki.backend.recommend.service;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

final class EvaluationProvider implements AutoCloseable {
    enum Scenario { NORMAL, THROTTLED, UNAVAILABLE, REDIRECT, TIMEOUT, LOST, INVALID_JSON, SCHEMA_NULL,
        USAGE_UNKNOWN, USAGE_LIMIT, WRONG_MODEL, TOO_FEW }
    private static final JsonMapper JSON = new JsonMapper();
    private static final String ANALYSIS = """
            {"sakeTypes":["純米酒"],"sakeMeterMin":-10,"sakeMeterMax":10,"acidityMin":1,
             "acidityMax":2,"polishingRatioMin":50,"polishingRatioMax":70,"reason":"합성 페어링 조건"}
            """;
    private final HttpServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.NORMAL);
    private final java.util.concurrent.CountDownLatch delayedResponse = new java.util.concurrent.CountDownLatch(1);
    private static final java.util.regex.Pattern LEGACY_IDS = java.util.regex.Pattern.compile("\\[sakeNo=(\\d+)]");
    private static final java.util.regex.Pattern NEW_IDS = java.util.regex.Pattern.compile("(?m)^(\\d+) \\| 종류=");
    private volatile boolean useOfferedIds;
    private volatile List<Long> candidates = List.of(12L, 13L, 14L);

    EvaluationProvider() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", this::respond);
        server.start();
    }

    int port() { return server.getAddress().getPort(); }
    int requests() { return requests.get(); }
    boolean delayedResponseAttempted() throws InterruptedException {
        return delayedResponse.await(5, java.util.concurrent.TimeUnit.SECONDS);
    }
    void scenario(Scenario value) { scenario.set(value); }
    void candidates(List<Long> ids) { candidates = List.copyOf(ids); }
    void useOfferedIds() { useOfferedIds = true; }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.incrementAndGet();
            if (!exchange.getRequestURI().getPath().equals(EvaluationTransport.ENDPOINT)) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            byte[] input = exchange.getRequestBody().readNBytes(LiveEvaluationPolicy.BODY_LIMIT + 1);
            if (input.length > LiveEvaluationPolicy.BODY_LIMIT) {
                exchange.sendResponseHeaders(413, -1);
                return;
            }
            Scenario mode = scenario.get();
            if (mode == Scenario.REDIRECT || mode == Scenario.THROTTLED || mode == Scenario.UNAVAILABLE) {
                exchange.getResponseHeaders().set("Location", "http://127.0.0.1:" + port() + "/follow-up");
                exchange.getResponseHeaders().set("Retry-After", "0");
                exchange.sendResponseHeaders(switch (mode) {
                    case REDIRECT -> 307;
                    case THROTTLED -> 429;
                    default -> 503;
                }, -1);
                return;
            }
            if (mode == Scenario.TIMEOUT) {
                try {
                    Thread.sleep(1_500);
                    write(exchange, "{\"late\":true}");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    delayedResponse.countDown();
                }
                return;
            }
            if (mode == Scenario.LOST) {
                exchange.sendResponseHeaders(200, 50);
                return;
            }
            if (mode == Scenario.INVALID_JSON) {
                write(exchange, "{");
                return;
            }
            String prompt = JSON.readTree(input).path("contents").path(0).path("parts").path(0).path("text").asString();
            String result = prompt.contains("1차 검색조건:") ? legacy(offered(prompt, LEGACY_IDS, 3)) : prompt.contains("evidence는")
                    ? ratings(offered(prompt, NEW_IDS, 10), mode == Scenario.TOO_FEW) : mode == Scenario.SCHEMA_NULL
                    ? ANALYSIS.replace("\"sakeMeterMin\":-10", "\"sakeMeterMin\":null") : ANALYSIS;
            var envelope = JSON.createObjectNode().put("modelVersion",
                    mode == Scenario.WRONG_MODEL ? "different-fixture" : EvaluationTransport.MODEL + "-fixture")
                    .put("serviceTier", "standard");
            envelope.putArray("candidates").addObject().put("finishReason", "STOP")
                    .putObject("content").put("role", "model").putArray("parts").addObject().put("text", result);
            if (mode != Scenario.USAGE_UNKNOWN) envelope.putObject("usageMetadata").put("promptTokenCount", 800)
                    .put("candidatesTokenCount", mode == Scenario.USAGE_LIMIT ? 2_000 : 120)
                    .put("thoughtsTokenCount", 80).put("cachedContentTokenCount", 300).put("totalTokenCount", 1000);
            write(exchange, JSON.writeValueAsString(envelope));
        }
    }

    private List<Long> offered(String prompt, java.util.regex.Pattern pattern, int limit) {
        if (!useOfferedIds) return candidates;
        var offered = pattern.matcher(prompt).results().map(match -> Long.parseLong(match.group(1))).distinct().toList();
        if (offered.size() != 40 || !candidates.containsAll(offered))
            throw new IllegalStateException("Seed rehearsal must offer 40 allowlisted products");
        return offered.subList(0, limit);
    }

    private String legacy(List<Long> ids) {
        var result = JSON.createObjectNode();
        var items = result.putArray("recommendations");
        for (long id : ids.subList(0, 3)) items.addObject().put("sakeNo", id).put("reason", "합성 사케 페어링");
        return JSON.writeValueAsString(result);
    }

    private String ratings(List<Long> ids, boolean tooFew) {
        var result = JSON.createObjectNode();
        var items = result.putArray("candidates");
        for (int i = 0; i < (tooFew ? 2 : ids.size()); i++)
            items.addObject().put("sakeNo", ids.get(i)).put("grade", "STRONG").put("rank", i + 1)
                    .put("reason", "SALT").putArray("evidence").add("STYLE");
        return JSON.writeValueAsString(result);
    }

    private static void write(HttpExchange exchange, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
