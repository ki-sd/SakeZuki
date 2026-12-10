package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.auth.AuthProperties;
import com.sakezuki.backend.auth.controller.AuthCookies;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(SessionManagementController.PATH)
@RequiredArgsConstructor
public class SessionManagementController {
    public static final String PATH = "/api/auth/sessions";
    private final SessionManagement sessions;
    private final AccountSecurity account;
    private final AccountSecurityRate limits;
    private final AuthProperties properties;

    record Confirmation(boolean confirmed) {}

    @GetMapping
    ResponseEntity<SessionManagement.Sessions> list(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var session = account.authenticate(jwt, AccountOAuth.cookie(request));
        limits.check(session.member(), AccountSecurityRate.Operation.SESSION_READ);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(sessions.list(session));
    }

    @DeleteMapping("/{id}")
    ResponseEntity<SessionManagement.Change> revoke(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request, @PathVariable UUID id) {
        String cookie = AccountOAuth.cookie(request);
        return response(request, sessions.revoke(caller(jwt, cookie), cookie, id));
    }

    @PostMapping("/revoke-others")
    ResponseEntity<SessionManagement.Change> revokeOthers(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
                                                           @RequestBody Confirmation confirmation) {
        return revokeMany(jwt, request, false, confirmation);
    }

    @PostMapping("/revoke-all")
    ResponseEntity<SessionManagement.Change> revokeAll(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
                                                        @RequestBody Confirmation confirmation) {
        return revokeMany(jwt, request, true, confirmation);
    }

    private ResponseEntity<SessionManagement.Change> revokeMany(Jwt jwt, HttpServletRequest request, boolean includeCurrent,
                                                                  Confirmation confirmation) {
        String cookie = AccountOAuth.cookie(request);
        return response(request, sessions.revokeMany(caller(jwt, cookie), cookie, includeCurrent, confirmation.confirmed()));
    }

    private AccountSecurity.Session caller(Jwt jwt, String cookie) {
        var session = account.authenticate(jwt, cookie);
        limits.check(session.member(), AccountSecurityRate.Operation.SESSION_CHANGE);
        return session;
    }

    private ResponseEntity<SessionManagement.Change> response(HttpServletRequest request, SessionManagement.Change change) {
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (change.currentRevoked()) response.header(HttpHeaders.SET_COOKIE, AuthCookies.clear(properties, request).toString());
        return response.body(change);
    }
}
