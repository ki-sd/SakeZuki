package com.sakezuki.backend.onboarding;

import java.net.URI;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration
public class TurnstileSlotFixture {
    @Bean @Primary
    TurnstileClient isolatedTurnstile(TurnstileProperties config, Clock clock,
                                     @Value("${sakezuki.fixture.naver-origin}") URI origin) {
        if (!("http://127.0.0.1:" + origin.getPort()).equals(origin.toString()) || origin.getPort() < 1)
            throw new IllegalArgumentException("Turnstile fixture must use the isolated loopback origin");
        return new TurnstileClient(config, clock, origin.resolve("/siteverify"));
    }
}
