package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.auth.AuthProperties;
import com.sakezuki.backend.auth.controller.AuthController;
import com.sakezuki.backend.security.oauth.OAuth2LoginSuccessHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
@RequiredArgsConstructor
public class AccountOAuth implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    public static final String BASE = "/api/auth/account-security";
    public static final String CALLBACK = BASE + "/oauth/callback";
    private static final String WORK = AccountOAuth.class.getName();
    private final AccountSecurity account;
    private final AccountSecurityRate limits;
    private final AuthProperties auth;
    private final ClientRegistrationRepository registrations;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    boolean available(AccountSecurity.Provider provider) {
        return provider != null && registrations.findByRegistrationId(registrationId(provider)) != null;
    }

    void dispatch(UUID id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        var session = account.browser(cookie(request));
        limits.check(session.member(), AccountSecurityRate.Operation.OAUTH_START);
        String state = randomValue();
        var work = account.dispatch(session, id, digest(state), randomValue(), randomValue());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.sendRedirect(authorization(work, state).getAuthorizationRequestUri());
    }

    @Override public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) { return null; }

    @Override public void saveAuthorizationRequest(OAuth2AuthorizationRequest request, HttpServletRequest servlet,
                                                    HttpServletResponse response) {
        if (request != null) throw new IllegalStateException("Account OAuth requests start through an authenticated intent");
    }

    @Override
    public OAuth2AuthorizationRequest removeAuthorizationRequest(HttpServletRequest request, HttpServletResponse response) {
        var path = request.getRequestURI();
        var provider = path.equals(CALLBACK + "/google") ? AccountSecurity.Provider.GOOGLE
                : path.equals(CALLBACK + "/naver") ? AccountSecurity.Provider.NAVER : null;
        var values = request.getParameterValues("state");
        if (!"GET".equals(request.getMethod()) || provider == null || values == null || values.length != 1
                || !values[0].matches("[A-Za-z0-9_-]{43}")) return null;
        try {
            var session = account.browser(cookie(request));
            limits.check(session.member(), AccountSecurityRate.Operation.CALLBACK);
            var work = account.claim(session, provider, digest(values[0]));
            request.setAttribute(WORK, work);
            return authorization(work, values[0]);
        } catch (ResponseStatusException denied) {
            if (denied.getStatusCode().value() == 429) {
                response.setStatus(429);
                response.setHeader(HttpHeaders.RETRY_AFTER, denied.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
            }
            return null;
        }
    }

    public void success(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        var work = (AccountSecurity.OAuthWork) request.getAttribute(WORK);
        var identity = OAuth2LoginSuccessHandler.authenticatedIdentity(authentication);
        try {
            if (work == null || identity == null || !work.provider().name().equals(identity.getProvider())) {
                failure(request, response, null);
                return;
            }
            account.oauthResult(work, identity.getProviderUserId(), !work.reauth() || fresh(authentication, work));
            back(response, false);
        } catch (ResponseStatusException denied) {
            back(response, true);
        }
    }

    public void failure(HttpServletRequest request, HttpServletResponse response,
                        org.springframework.security.core.AuthenticationException error) throws IOException {
        var work = (AccountSecurity.OAuthWork) request.getAttribute(WORK);
        if (work != null) {
            try { account.oauthFailure(work); }
            catch (ResponseStatusException denied) { /* Expired or cancelled while the provider was contacted. */ }
        }
        if (response.getStatus() == 429) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            return;
        }
        back(response, true);
    }

    private boolean fresh(Authentication authentication, AccountSecurity.OAuthWork work) {
        if (!(authentication instanceof OAuth2AuthenticationToken token) || !(token.getPrincipal() instanceof OidcUser oidc))
            return false;
        try {
            var time = oidc.getIdToken().getAuthenticatedAt();
            return time != null && time.getEpochSecond() >= work.dispatched() - 5
                    && !time.isAfter(clock.instant().plusSeconds(5));
        } catch (RuntimeException invalidClaim) {
            return false;
        }
    }

    private void back(HttpServletResponse response, boolean error) throws IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.sendRedirect(auth.getFrontendUrl() + "/account" + (error ? "?security=oauth-error" : "") + "#login-security");
    }

    private OAuth2AuthorizationRequest authorization(AccountSecurity.OAuthWork work, String state) {
        var id = registrationId(work.provider());
        var registration = registrations.findByRegistrationId(id);
        if (registration == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        boolean google = work.provider() == AccountSecurity.Provider.GOOGLE;
        return OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri(registration.getProviderDetails().getAuthorizationUri())
                .clientId(registration.getClientId()).scopes(registration.getScopes())
                .redirectUri(auth.getFrontendUrl() + CALLBACK + "/" + id)
                .state(state)
                .attributes(attributes -> {
                    attributes.put(OAuth2ParameterNames.REGISTRATION_ID, id);
                    if (google) {
                        attributes.put("nonce", work.nonce());
                        attributes.put("code_verifier", work.verifier());
                    }
                })
                .additionalParameters(parameters -> {
                    if (google) {
                        parameters.put("nonce", encode(digest(work.nonce())));
                        parameters.put("code_challenge", encode(digest(work.verifier())));
                        parameters.put("code_challenge_method", "S256");
                        parameters.put("prompt", "select_account");
                        if (work.reauth()) {
                            parameters.put("max_age", "0");
                            parameters.put("claims", "{\"id_token\":{\"auth_time\":{\"essential\":true}}}");
                        }
                    }
                }).build();
    }

    private static String registrationId(AccountSecurity.Provider provider) {
        return provider.name().toLowerCase(Locale.ROOT);
    }

    static String cookie(HttpServletRequest request) {
        if (request.getCookies() != null)
            for (var cookie : request.getCookies())
                if (AuthController.REFRESH_COOKIE.equals(cookie.getName())) return cookie.getValue();
        return null;
    }

    private String randomValue() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return encode(bytes);
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
