package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.auth.AuthProperties;
import com.sakezuki.backend.auth.controller.AuthCookies;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(AccountOAuth.BASE)
@RequiredArgsConstructor
class AccountSecurityController {
    private final AccountSecurity account;
    private final AccountOAuth oauth;
    private final AccountSecurityRate limits;
    private final AuthProperties properties;

    record Begin(AccountSecurity.Operation operation, AccountSecurity.Provider provider) {}
    record Password(String password) {
        @Override public String toString() { return "Password[redacted]"; }
    }
    record Flow(boolean reauth, AccountSecurity.Provider provider) {}
    record Confirmation(boolean consent) {}
    record Start(String path) {}

    @GetMapping
    ResponseEntity<?> summary(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var session = caller(jwt, request, AccountSecurityRate.Operation.READ);
        return body(account.summary(session, oauth.available(AccountSecurity.Provider.GOOGLE),
                oauth.available(AccountSecurity.Provider.NAVER)));
    }

    record WithdrawalReceipt(String receipt) {
        @Override public String toString() { return "WithdrawalReceipt[redacted]"; }
    }
    record WithdrawalStatus(boolean accepted) {}

    @PostMapping("/withdrawal")
    ResponseEntity<?> beginWithdrawal(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var session = caller(jwt, request, AccountSecurityRate.Operation.CREATE);
        return body(account.beginWithdrawal(session, oauth.available(AccountSecurity.Provider.GOOGLE)));
    }

    @PostMapping("/withdrawal/{id}/confirm")
    ResponseEntity<?> confirmWithdrawal(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request,
                                        @PathVariable UUID id, @RequestBody Confirmation confirmation) {
        var session = caller(jwt, request, AccountSecurityRate.Operation.CHANGE);
        account.confirmWithdrawal(session, id, confirmation.consent, oauth.available(AccountSecurity.Provider.GOOGLE));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, AuthCookies.clear(properties, request).toString())
                .body(new WithdrawalStatus(true));
    }

    @GetMapping("/withdrawal/{id}")
    ResponseEntity<?> withdrawalStatus(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request, @PathVariable UUID id) {
        return body(account.withdrawalStatus(caller(jwt, request, AccountSecurityRate.Operation.READ), id));
    }

    @PostMapping("/withdrawal/receipt")
    ResponseEntity<?> receipt(@RequestBody WithdrawalReceipt input) {
        return body(new WithdrawalStatus(account.withdrawalAccepted(input.receipt)));
    }

    @PostMapping("/intents")
    ResponseEntity<?> create(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request, @RequestBody Begin begin) {
        var session = caller(jwt, request, AccountSecurityRate.Operation.CREATE);
        return body(account.create(session, begin.operation, begin.provider, oauth.available(begin.provider)));
    }

    @PostMapping("/intents/{id}/password")
    ResponseEntity<?> password(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request, @PathVariable UUID id,
                               @RequestBody Password password) {
        var session = caller(jwt, request, AccountSecurityRate.Operation.PASSWORD);
        var current = account.credential(session);
        return body(account.password(session, id, current, account.matches(current, password.password)));
    }

    @PostMapping("/intents/{id}/oauth")
    ResponseEntity<?> start(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request, @PathVariable UUID id,
                            @RequestBody Flow flow) {
        var session = caller(jwt, request, AccountSecurityRate.Operation.OAUTH_PREPARE);
        account.prepare(session, id, flow.reauth, flow.provider, oauth.available(flow.provider));
        return body(new Start(AccountOAuth.BASE + "/oauth/start/" + id));
    }

    @GetMapping("/oauth/start/{id}")
    void redirect(@PathVariable UUID id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        oauth.dispatch(id, request, response);
    }

    @PostMapping("/intents/{id}/confirm")
    ResponseEntity<?> confirm(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request, @PathVariable UUID id,
                              @RequestBody Confirmation confirmation) {
        var session = caller(jwt, request, AccountSecurityRate.Operation.CHANGE);
        var result = account.confirm(session, id, confirmation.consent, oauth.available(AccountSecurity.Provider.GOOGLE),
                oauth.available(AccountSecurity.Provider.NAVER));
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (result.currentRevoked()) response.header(HttpHeaders.SET_COOKIE, AuthCookies.clear(properties, request).toString());
        return response.body(result);
    }

    @DeleteMapping("/intents/{id}")
    ResponseEntity<?> cancel(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request, @PathVariable UUID id) {
        var session = caller(jwt, request, AccountSecurityRate.Operation.CHANGE);
        return body(account.cancel(session, id));
    }

    private AccountSecurity.Session caller(Jwt jwt, HttpServletRequest request, AccountSecurityRate.Operation operation) {
        var session = account.authenticate(jwt, AccountOAuth.cookie(request));
        limits.check(session.member(), operation);
        return session;
    }

    private static ResponseEntity<?> body(Object value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
