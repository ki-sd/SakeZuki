package com.sakezuki.backend.auth;

import com.sakezuki.backend.identity.IdentityProperties;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class SignupPolicy {
    public enum Mode { CLOSED, LEGACY, GOOGLE_BETA, SOCIAL_PREVIEW }

    private final AuthProperties auth;
    private final IdentityProperties terms;
    private final Mode mode;

    @Autowired
    public SignupPolicy(AuthProperties auth, IdentityProperties terms) {
        this(auth, terms, false);
    }

    // The isolated test classpath can exercise the future cohort. Deployable wiring always passes false.
    protected SignupPolicy(AuthProperties auth, IdentityProperties terms, boolean isolatedPreview) {
        this.auth = auth;
        this.terms = terms;
        this.mode = switch (java.util.Objects.requireNonNullElse(auth.getSignupMode(), "")) {
            case "LEGACY" -> Mode.LEGACY;
            // 운영 베타는 Google만 허용하고 격리용 NAVER 가입 경로와 분리한다.
            case "GOOGLE_BETA" -> Mode.GOOGLE_BETA;
            case "SOCIAL_PREVIEW" -> isolatedPreview ? Mode.SOCIAL_PREVIEW : Mode.CLOSED;
            default -> Mode.CLOSED;
        };
    }

    public boolean emailEnabled() {
        return mode == Mode.LEGACY && termsReady();
    }

    public boolean socialEnabled(String provider) {
        return allowsSocial(provider) && termsReady();
    }

    public boolean onboardingSignup() {
        return mode == Mode.GOOGLE_BETA || mode == Mode.SOCIAL_PREVIEW;
    }

    public void requireEmail() {
        if (mode != Mode.LEGACY) throw closed();
        requireTerms();
    }

    public void requireSocial(String provider) {
        if (!allowsSocial(provider)) throw closed();
        requireTerms();
    }

    private boolean allowsSocial(String provider) {
        return ("GOOGLE".equals(provider) && mode != Mode.CLOSED)
                || ("NAVER".equals(provider) && mode == Mode.SOCIAL_PREVIEW);
    }

    public String contract() {
        var effective = socialEnabled("GOOGLE") ? mode : Mode.CLOSED;
        List<String> termsContract = effective == Mode.CLOSED ? List.of() :
                List.of(terms.getTermsVersion(), terms.getPrivacyVersion(), terms.getTermsUrl(), terms.getPrivacyUrl());
        var canonicalTerms = termsContract.stream().map(value -> value.length() + ":" + value)
                .collect(java.util.stream.Collectors.joining());
        // 운영자 지정이 다르면 기존 슬롯 정책 비교에서 전환을 차단한다.
        if (!auth.getOperatorAccountHash().isEmpty()) canonicalTerms += "|operator=" + auth.getOperatorAccountHash();
        return "auth-next-02:" + effective + ":" + auth.isDemoLoginEnabled() + ":" +
                UUID.nameUUIDFromBytes(canonicalTerms.getBytes(StandardCharsets.UTF_8));
    }

    private boolean termsReady() {
        return terms.signupEnabled() && safeTermsUrl(terms.getTermsUrl()) && safeTermsUrl(terms.getPrivacyUrl());
    }

    private static boolean safeTermsUrl(String value) {
        try {
            var uri = URI.create(value);
            if (value.startsWith("/") && !value.startsWith("//")) return !uri.isAbsolute() && uri.getRawAuthority() == null;
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private void requireTerms() {
        if (!termsReady()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "회원가입 약관을 준비 중입니다.");
    }

    private static ResponseStatusException closed() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN,
                "현재 신규 회원가입을 받지 않습니다. 기존 계정은 로그인할 수 있습니다.");
    }
}
