package com.sakezuki.backend.auth;

import com.sakezuki.backend.security.oauth.NaverOAuth;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import static org.junit.jupiter.api.Assertions.*;

class NaverOAuthConfigTests {
    @Test void requiresExplicitActivationAndACompleteValidRegistration() {
        var callback = "https://example.test/login/oauth2/code/naver";
        assertFalse(new NaverOAuth(null, null, null, null).isAvailable());
        assertFalse(new NaverOAuth("false", "id", "secret", callback).isAvailable());
        assertFalse(new NaverOAuth("yes", "id", "secret", callback).isAvailable());
        assertFalse(new NaverOAuth("true", "", "secret", callback).isAvailable());
        assertFalse(new NaverOAuth("true", "id", " ", callback).isAvailable());
        assertFalse(new NaverOAuth("true", "id", "secret", "http://example.test/login/oauth2/code/naver").isAvailable());
        assertFalse(new NaverOAuth("true", "id", "secret", callback + "?code=x").isAvailable());
        assertFalse(new NaverOAuth("true", "id", "secret", "https://example.test/login/oauth2/code/google").isAvailable());
        assertTrue(new NaverOAuth("true", "id", "secret", "http://localhost:3001/login/oauth2/code/naver").isAvailable());
        var ready = new NaverOAuth("true", "id", "not-in-readiness", callback);
        assertTrue(ready.isAvailable());
        assertEquals(ClientAuthenticationMethod.CLIENT_SECRET_POST, ready.registration().getClientAuthenticationMethod());
        assertTrue(ready.registration().getScopes().isEmpty());
        assertNotEquals("off", ready.contract());
        assertNotEquals(ready.contract(), new NaverOAuth("true", "other-id", "secret", callback).contract());
        assertFalse(ready.toString().contains("not-in-readiness"));
    }
}
