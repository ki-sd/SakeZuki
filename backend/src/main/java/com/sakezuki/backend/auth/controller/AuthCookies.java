package com.sakezuki.backend.auth.controller;

import com.sakezuki.backend.auth.AuthProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.http.ResponseCookie;

public final class AuthCookies {
    private AuthCookies() {}

    public static ResponseCookie refresh(AuthProperties properties, String value, Duration lifetime) {
        return ResponseCookie.from(AuthController.REFRESH_COOKIE, value).httpOnly(true).secure(properties.isSecureCookies())
                .sameSite("Lax").path("/api/auth").maxAge(lifetime).build();
    }

    public static ResponseCookie clear(AuthProperties properties, HttpServletRequest request) {
        invalidate(request);
        return refresh(properties, "", Duration.ZERO);
    }

    static void invalidate(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null) session.invalidate();
    }
}
