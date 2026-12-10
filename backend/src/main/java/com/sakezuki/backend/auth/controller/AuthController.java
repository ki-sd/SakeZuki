package com.sakezuki.backend.auth.controller;

import com.sakezuki.backend.auth.AuthProperties;
import com.sakezuki.backend.auth.dto.*;
import com.sakezuki.backend.auth.service.AuthService;
import com.sakezuki.backend.security.oauth.SocialLoginState;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.Duration;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService aService;
    private final AuthProperties properties;
    private final com.sakezuki.backend.identity.IdentityProperties identityPolicy;
    private final com.sakezuki.backend.auth.SignupPolicy signupPolicy;
    private final com.sakezuki.backend.security.oauth.NaverOAuth naver;
    public static final String REFRESH_COOKIE = "sakezuki_refresh";

    @GetMapping("/signup-policy")
    public ResponseEntity<?> signupPolicy() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.ofEntries(
                Map.entry("termsVersion", identityPolicy.getTermsVersion()),
                Map.entry("privacyVersion", identityPolicy.getPrivacyVersion()),
                Map.entry("termsUrl", identityPolicy.getTermsUrl()),
                Map.entry("privacyUrl", identityPolicy.getPrivacyUrl()),
                Map.entry("enabled", signupPolicy.emailEnabled()),
                Map.entry("emailEnabled", signupPolicy.emailEnabled()),
                Map.entry("socialEnabled", signupPolicy.socialEnabled("GOOGLE")),
                Map.entry("initialCreditOnSignup", signupPolicy.emailEnabled()),
                Map.entry("demoEnabled", properties.isDemoLoginEnabled()),
                Map.entry("naverLoginEnabled", naver.isAvailable()),
                Map.entry("naverSignupEnabled", naver.isAvailable() && signupPolicy.socialEnabled("NAVER"))));
    }

    @GetMapping("/csrf")
    public Map<String, String> csrf(CsrfToken token, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
    }

    @PostMapping("/login")
    public ResponseEntity<LoginResponseDTO> login(@RequestBody LoginRequestDTO dto, HttpServletRequest request) {
        var result = aService.login(dto);
        revokePrevious(request);
        return complete(result, request);
    }

    @PostMapping("/signup")
    public ResponseEntity<LoginResponseDTO> emailSignup(@RequestBody EmailSignupRequestDTO dto, HttpServletRequest request) {
        return completeSignup(() -> aService.emailSignup(dto), request);
    }

    @PostMapping("/demo")
    public ResponseEntity<LoginResponseDTO> demo(HttpServletRequest request) {
        var result = aService.demoLogin();
        revokePrevious(request);
        return complete(result, request, Duration.ofHours(24));
    }

    private ResponseEntity<LoginResponseDTO> completeSignup(java.util.function.Supplier<LoginResponseDTO> operation,
                                                            HttpServletRequest request) {
        LoginResponseDTO result;
        try {
            result = operation.get();
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 등록된 가입 정보입니다.");
        }
        revokePrevious(request);
        return complete(result, request);
    }

    @GetMapping("/social/signup-info")
    public ResponseEntity<SocialSignupResponseDTO> signupInfo(HttpServletRequest request) {
        var info = SocialLoginState.read(request, false).signup();
        if (info == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "가입 정보가 없습니다.");
        requireSocial(info.getProvider());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new SocialSignupResponseDTO(info.getProvider(), "NAVER".equals(info.getProvider()) ? null : info.getEmail(), info.getName()));
    }

    @PostMapping("/social/signup")
    public ResponseEntity<LoginResponseDTO> signup(@RequestBody SocialSignupRequestDTO dto, HttpServletRequest request) {
        var info = SocialLoginState.read(request, true).signup();
        if (info == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "가입 정보가 없습니다.");
        requireSocial(info.getProvider());
        return completeSignup(() -> aService.socialSignup(info, dto), request);
    }

    private void requireSocial(String provider) {
        signupPolicy.requireSocial(provider);
        if ("NAVER".equals(provider) && !naver.isAvailable())
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,
                    "현재 네이버 회원가입을 받지 않습니다.");
    }

    @PostMapping("/social/token")
    public ResponseEntity<LoginResponseDTO> socialToken(HttpServletRequest request) {
        var login = SocialLoginState.consumeLogin(request);
        var result = aService.socialLogin(login.memberNo(), login.connectionNo());
        revokePrevious(request);
        return complete(result, request);
    }

    @PostMapping("/refresh")
    public ResponseEntity<LoginResponseDTO> refresh(@CookieValue(name = REFRESH_COOKIE, required = false) String token,
                                                   HttpServletResponse response) {
        try { return tokenResponse(aService.refresh(token), properties.getRefreshExpiration()); }
        catch (org.springframework.security.core.AuthenticationException e) {
            response.addHeader(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString());
            throw e;
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@CookieValue(name = REFRESH_COOKIE, required = false) String token,
                                       HttpServletRequest request) {
        aService.logout(token);
        invalidate(request);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store").build();
    }

    private void revokePrevious(HttpServletRequest request) {
        if (request.getCookies() == null) return;
        for (var cookie : request.getCookies()) {
            if (REFRESH_COOKIE.equals(cookie.getName())) {
                try { aService.logout(cookie.getValue()); }
                catch (com.sakezuki.backend.auth.service.InvalidRefreshTokenException ignored) { }
            }
        }
    }

    private ResponseEntity<LoginResponseDTO> complete(LoginResponseDTO result, HttpServletRequest request) {
        return complete(result, request, properties.getRefreshExpiration());
    }

    private ResponseEntity<LoginResponseDTO> complete(LoginResponseDTO result, HttpServletRequest request, Duration lifetime) {
        invalidate(request);
        return tokenResponse(result, lifetime);
    }

    private ResponseEntity<LoginResponseDTO> tokenResponse(LoginResponseDTO result, Duration lifetime) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.SET_COOKIE, cookie(result.getRefreshToken(), lifetime).toString())
                .body(result);
    }

    private ResponseCookie cookie(String value, Duration duration) {
        return ResponseCookie.from(REFRESH_COOKIE, value).httpOnly(true).secure(properties.isSecureCookies())
                .sameSite("Lax").path("/api/auth").maxAge(duration).build();
    }

    private void invalidate(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null) session.invalidate();
    }
}
