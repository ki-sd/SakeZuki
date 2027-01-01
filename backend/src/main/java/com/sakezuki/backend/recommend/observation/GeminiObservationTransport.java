package com.sakezuki.backend.recommend.observation;

import com.google.genai.Client;
import com.google.genai.types.ClientOptions;
import java.io.IOException;
import java.time.Duration;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiChatAutoConfiguration;
import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiConnectionProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spring.ai.model.chat", havingValue = "google-genai")
class GeminiObservationTransport {
    @Bean
    Client observedGoogleGenAiClient(GoogleGenAiConnectionProperties properties) throws IOException {
        // 비운영 Vertex 구성은 기존 자동 설정을 그대로 쓰며 전송 표본은 불완전으로 표시한다.
        if (properties.isVertexAi() || !StringUtils.hasText(properties.getApiKey()))
            return new GoogleGenAiChatAutoConfiguration().googleGenAiClient(properties);
        // SDK 1.72 기본 전송의 0ms 제한을 보존한다. SDK가 기존 RetryInterceptor를 뒤에 붙인다.
        var http = new OkHttpClient.Builder()
                .connectTimeout(Duration.ZERO).readTimeout(Duration.ZERO).writeTimeout(Duration.ZERO)
                .addNetworkInterceptor(GeminiObservationTransport::observe).build();
        return Client.builder().apiKey(properties.getApiKey())
                .clientOptions(ClientOptions.builder().customHttpClient(http).build()).build();
    }

    static Response observe(Interceptor.Chain chain) throws IOException {
        var observation = RecommendationObservation.current();
        var request = chain.request();
        var segments = request.url().pathSegments();
        String target = segments.getLast();
        String suffix = ":generateContent";
        if (observation == null || !"POST".equals(request.method()) || !target.endsWith(suffix)
                || segments.size() < 2 || !"models".equals(segments.get(segments.size() - 2)))
            return chain.proceed(request);
        String model = target.substring(0, target.length() - suffix.length());
        if (!model.matches("[A-Za-z0-9._-]{1,128}")) model = null;
        boolean retry = observation.retry();
        long start = System.nanoTime();
        try {
            var response = chain.proceed(request);
            observation.append(model, response.code(), RecommendationObservation.elapsed(start), retry, false);
            return response;
        } catch (IOException error) {
            observation.append(model, null, RecommendationObservation.elapsed(start), retry, RecommendationObservation.timeout(error));
            throw error;
        }
    }
}
