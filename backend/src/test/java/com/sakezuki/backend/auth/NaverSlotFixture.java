package com.sakezuki.backend.auth;

import com.sakezuki.backend.BackendApplication;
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
public class NaverSlotFixture {
    public static void main(String[] args) {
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
}
