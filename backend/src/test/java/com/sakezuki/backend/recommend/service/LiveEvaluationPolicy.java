package com.sakezuki.backend.recommend.service;

import okhttp3.HttpUrl;
import okhttp3.Request;
import tools.jackson.databind.JsonNode;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

record LiveEvaluationPolicy(Map<String, Integer> exactBodyTokenProofs) {
    static final String HOST = "generativelanguage.googleapis.com";
    static final String ORIGIN = "https://" + HOST;
    static final int BODY_LIMIT = 64 * 1024;

    LiveEvaluationPolicy {
        exactBodyTokenProofs = Map.copyOf(exactBodyTokenProofs);
        if (exactBodyTokenProofs.isEmpty() || exactBodyTokenProofs.size() > 16
                || exactBodyTokenProofs.entrySet().stream().anyMatch(entry -> !entry.getKey().matches("[0-9a-f]{64}")
                || entry.getValue() < 1 || entry.getValue() > EvaluationTransport.INPUT)) {
            throw new IllegalArgumentException("Exact LIVE body token proof required");
        }
    }

    boolean acceptsPayload(byte[] body, JsonNode data) {
        if (!exactBodyTokenProofs.containsKey(digest(body))) return false;
        var config = data.path("generationConfig");
        return config.path("candidateCount").isIntegralNumber() && config.path("candidateCount").asInt() == 1
                && config.path("maxOutputTokens").asLong() == EvaluationTransport.OUTPUT
                && config.path("temperature").isNumber() && config.path("temperature").asDouble() == 0.4
                && "MINIMAL".equals(config.path("thinkingConfig").path("thinkingLevel").asString())
                && !data.has("toolConfig");
    }

    static boolean acceptsEndpoint(Request request) {
        HttpUrl url = request.url();
        String hostHeader = request.header("Host");
        return (hostHeader == null || hostHeader.equalsIgnoreCase(HOST)) && url.isHttps()
                && url.host().equals(HOST) && url.port() == 443
                && url.toString().equals(ORIGIN + EvaluationTransport.ENDPOINT)
                && request.method().equals("POST");
    }

    static boolean acceptsResponse(String model, String tier) {
        return EvaluationTransport.MODEL.equals(model) && "standard".equalsIgnoreCase(tier);
    }

    static String digest(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
