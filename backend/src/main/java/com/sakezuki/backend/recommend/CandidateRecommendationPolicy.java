package com.sakezuki.backend.recommend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

@Component
public class CandidateRecommendationPolicy {
    public static final int INPUT_LIMIT=40;
    public static final int OUTPUT_LIMIT=10;
    public static final String PROMPTS="pairing-analysis-v1+candidate-assessment-v1";
    public static final String RETRIEVAL="mysql-3-2-2-1-v1";
    private final boolean enabled;
    private final boolean personalization;
    private final long ttl;
    private final int rise;
    private final String model;
    private final String namespace;

    public CandidateRecommendationPolicy(
            @Value("${recommend.candidates.enabled:false}") boolean enabled,
            @Value("${recommend.personalization.enabled:false}") boolean personalization,
            @Value("${recommend.candidates.ttl:7d}") Duration ttl,
            @Value("${recommend.candidates.max-rise:1}") int rise,
            @Value("${spring.ai.google.genai.chat.model:gemini-3.5-flash-lite}") String model,
            @Value("${spring.ai.google.genai.chat.temperature:0.4}") String temperature) {
        if (ttl.toSeconds()<60 || ttl.compareTo(Duration.ofDays(30))>0 || rise<1 || rise>2)
            throw new IllegalArgumentException("추천 후보 평가 정책 설정을 확인해 주세요.");
        this.enabled=enabled;
        this.personalization=personalization;
        this.ttl=ttl.toSeconds();
        this.rise=rise;
        this.model=model;
        this.namespace=digest(String.join("\n","sake-ko-assessment-v1",PairingFood.VERSION,PROMPTS,RETRIEVAL,model,temperature,
                String.valueOf(INPUT_LIMIT),String.valueOf(OUTPUT_LIMIT)));
    }

    public boolean enabled() { return enabled; }
    public int rise() { return rise; }
    public String model() { return model; }
    public String namespace() { return namespace; }

    public long expires(long generated,String key) {
        return generated+ttl+Long.parseUnsignedLong(key.substring(0,8),16)%86400;
    }

    public String contract() {
        return enabled ? "recommend-next-01b:v29:"+digest(namespace+"\nwithin-grade-v1\n"+rise+"\n"+ttl+"\n"+personalization)
                : "recommend-next-01b:v29:off";
    }

    public static String digest(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
