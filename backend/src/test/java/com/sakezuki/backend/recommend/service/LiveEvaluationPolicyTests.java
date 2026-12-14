package com.sakezuki.backend.recommend.service;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LiveEvaluationPolicyTests {
    private static final String URL = LiveEvaluationPolicy.ORIGIN + EvaluationTransport.ENDPOINT;
    private static final String BODY = """
            {"generationConfig":{"maxOutputTokens":2048,"temperature":0.4,"candidateCount":1,
                "thinkingConfig":{"thinkingLevel":"MINIMAL"}},"contents":[]}
            """;

    @Test void checksExactDeveloperApiEndpointAndResponseContractOffline() {
        assertTrue(LiveEvaluationPolicy.acceptsEndpoint(request(URL)));
        for (String invalid : List.of(URL.replace("https:", "http:"), URL.replace(".com/", ".com:8443/"),
                URL.replace(".com/", ".com.invalid/"), URL.replace("https://", "https://name@"),
                URL + "?key=fixture", URL + "#unexpected", URL.replace("generateContent", "countTokens"),
                URL.replace(EvaluationTransport.MODEL, "another-model"))) {
            assertFalse(LiveEvaluationPolicy.acceptsEndpoint(request(invalid)));
        }
        assertFalse(LiveEvaluationPolicy.acceptsEndpoint(new Request.Builder().url(URL).get().build()));
        assertTrue(LiveEvaluationPolicy.acceptsResponse(EvaluationTransport.MODEL, "STANDARD"));
        assertFalse(LiveEvaluationPolicy.acceptsResponse(EvaluationTransport.MODEL, "flex"));
        assertFalse(LiveEvaluationPolicy.acceptsResponse(EvaluationTransport.MODEL + "-unexpected", "standard"));
    }

    @Test void bindsProofToExactBytesAndRejectsMissingProofBeforeSdkConnects() {
        var json = new JsonMapper();
        byte[] body = BODY.getBytes(StandardCharsets.UTF_8);
        var digest = LiveEvaluationPolicy.digest(body);
        var proof = new LiveEvaluationPolicy(Map.of(digest, 12000));
        assertTrue(proof.acceptsPayload(body, json.readTree(body)));
        assertFalse(proof.acceptsPayload((BODY + " ").getBytes(StandardCharsets.UTF_8), json.readTree(body)));
        assertThrows(IllegalArgumentException.class, () -> new LiveEvaluationPolicy(Map.of(digest, 12001)));
        assertThrows(IllegalArgumentException.class, () -> new LiveEvaluationPolicy(Map.of()));

        // 승인 증거에 없는 SDK 직렬화 요청은 DNS와 TLS를 시작하기 전에 실패한다.
        var transport = EvaluationTransport.live(proof, 16, EvaluationTransport.BUDGET);
        try (var sdk = transport.liveSdk("unused-test-fixture")) {
            assertThrows(IllegalStateException.class, () -> transport.service(sdk).analyzeFood("야키토리 소금"));
        }
        assertEquals(0, transport.totals().attempts());
        assertTrue(transport.totals().blocked() >= 1);
    }

    private static Request request(String url) {
        return new Request.Builder().url(url).post(RequestBody.create(BODY, MediaType.get("application/json"))).build();
    }
}
