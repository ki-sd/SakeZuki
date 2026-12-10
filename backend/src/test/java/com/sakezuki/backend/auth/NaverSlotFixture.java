package com.sakezuki.backend.auth;

import com.sakezuki.backend.BackendApplication;
import com.sakezuki.backend.credit.CreditTransactions;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import com.sakezuki.backend.security.oauth.NaverOAuth;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientProperties;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientPropertiesMapper;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;

@TestConfiguration
@Import({NaverSlotFixture.CreditFixture.class, com.sakezuki.backend.onboarding.TurnstileSlotFixture.class})
public class NaverSlotFixture {
    public static void main(String[] args) {
        if (!"sakezuki_bg_it".equals(System.getenv("MYSQL_DATABASE"))
                || !"127.0.0.1".equals(System.getenv("MYSQL_HOST")))
            throw new IllegalStateException("The slot fixture requires its isolated loopback database");
        new SpringApplication(BackendApplication.class, NaverSlotFixture.class).run(args);
    }

    @Bean @Primary
    ClientRegistrationRepository fixtureRegistrations(OAuth2ClientProperties properties, NaverOAuth naver,
                                                       @Value("${sakezuki.fixture.naver-origin}") URI origin) {
        if (!"http".equals(origin.getScheme()) || !"127.0.0.1".equals(origin.getHost())
                || origin.getPort() < 1 || !("http://127.0.0.1:" + origin.getPort()).equals(origin.toString())) {
            throw new IllegalArgumentException("The NAVER fixture must use an isolated loopback origin");
        }
        var registrations = new OAuth2ClientPropertiesMapper(properties).asClientRegistrations();
        registrations.put(NaverOAuth.REGISTRATION_ID, ClientRegistration.withClientRegistration(naver.registration())
                .authorizationUri(origin + "/naver/authorize").tokenUri(origin + "/naver/token")
                .userInfoUri(origin + "/naver/profile").build());
        return new InMemoryClientRegistrationRepository(registrations.values().stream().toList());
    }
    @org.springframework.boot.test.context.TestComponent
    @RestController
    @RequestMapping("/api/user/slot-credit-fixture")
    static class CreditFixture {
        private final CreditTransactions credits;

        CreditFixture(CreditTransactions credits) { this.credits = credits; }

        @PostMapping("/reserve/{key}")
        Object reserve(@AuthenticationPrincipal Jwt jwt, @PathVariable String key, @RequestParam String category) {
            var reservation = credits.reserve(member(jwt), key, "slot-fixture", "SAKE", "slot-fixture",
                    new CreditTransactions.Approval(category, 1));
            return Map.of("id", reservation.request().id(), "owner", reservation.owner());
        }

        @PostMapping("/complete/{id}")
        String complete(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
            return credits.complete(member(jwt), id, "{}");
        }

        @PostMapping("/refund/{id}")
        void refund(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
            credits.refund(member(jwt), id, false);
        }

        @PostMapping("/expire/{id}")
        void expire(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
            credits.expire(member(jwt), id);
        }

        private long member(Jwt jwt) { return Long.parseLong(jwt.getSubject()); }
    }
}
