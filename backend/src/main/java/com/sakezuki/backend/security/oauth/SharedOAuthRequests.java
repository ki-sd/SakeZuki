package com.sakezuki.backend.security.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

@Component
@ConditionalOnProperty(name = "sakezuki.blue-green.enabled", havingValue = "true")
public class SharedOAuthRequests implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    private final HttpSessionOAuth2AuthorizationRequestRepository session =
            new HttpSessionOAuth2AuthorizationRequestRepository();
    private final JdbcTemplate database;

    public SharedOAuthRequests(JdbcTemplate database) {
        this.database = database;
    }

    @Override
    public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        return session.loadAuthorizationRequest(request);
    }

    @Override
    public void saveAuthorizationRequest(OAuth2AuthorizationRequest authorization, HttpServletRequest request,
                                         HttpServletResponse response) {
        if (authorization != null) {
            database.update("DELETE FROM SAKEZUKI_OAUTH_REQUEST WHERE expires_at <= CURRENT_TIMESTAMP(3) LIMIT 100");
            database.update("""
                    INSERT INTO SAKEZUKI_OAUTH_REQUEST (state_hash, expires_at)
                    VALUES (?, CURRENT_TIMESTAMP(3) + INTERVAL 10 MINUTE)
                    """, hash(authorization.getState()));
        }
        session.saveAuthorizationRequest(authorization, request, response);
    }

    @Override
    public OAuth2AuthorizationRequest removeAuthorizationRequest(HttpServletRequest request, HttpServletResponse response) {
        var authorization = session.removeAuthorizationRequest(request, response);
        if (authorization == null) return null;
        // Claim matching state once across both JVMs, before contacting the identity provider.
        int consumed = database.update("""
                DELETE FROM SAKEZUKI_OAUTH_REQUEST WHERE state_hash = ? AND expires_at > CURRENT_TIMESTAMP(3)
                """, hash(authorization.getState()));
        return consumed == 1 ? authorization : null;
    }

    private static byte[] hash(String state) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(state.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
