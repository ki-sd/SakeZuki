package com.sakezuki.backend.auth;

import com.sakezuki.backend.identity.IdentityProperties;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SignupPolicyTests {
    @Test void operatorBindingChangesSlotContractWithoutOpeningSignup() {
        var auth = new AuthProperties();
        var policy = new SignupPolicy(auth, new IdentityProperties());
        String original = policy.contract();
        auth.setOperatorAccountHash("a".repeat(64));
        auth.afterPropertiesSet();
        assertNotEquals(original, policy.contract());
        assertFalse(policy.contract().contains(auth.getOperatorAccountHash()));
        assertFalse(policy.emailEnabled());
        assertFalse(policy.socialEnabled("GOOGLE"));
        assertFalse(auth.isDemoLoginEnabled());
        auth.setOperatorAccountHash("invalid");
        assertThrows(IllegalArgumentException.class, auth::afterPropertiesSet);
    }

    @Test void onlyExplicitLegacyOpensEmailRegistrationWhenTermsAreReady() {
        var auth = new AuthProperties();
        var terms = new IdentityProperties();
        terms.setTermsVersion("approved");
        terms.setPrivacyVersion("approved");
        terms.setTermsUrl("/terms");
        terms.setPrivacyUrl("/privacy");
        var closed = new SignupPolicy(auth, terms);
        assertFalse(closed.emailEnabled());
        assertFalse(closed.socialEnabled("GOOGLE"));
        assertFalse(closed.socialEnabled("NAVER"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> closed.requireSocial("NAVER"));
        for (String invalid : new String[] {"", "legacy", "INVALID", "SOCIAL_PREVIEW"}) {
            auth.setSignupMode(invalid);
            var policy = new SignupPolicy(auth, terms);
            assertFalse(policy.emailEnabled());
            assertFalse(policy.socialEnabled("GOOGLE"));
            assertEquals(closed.contract(), policy.contract());
        }
        auth.setSignupMode("SOCIAL_PREVIEW");
        var preview = new SignupPolicy(auth, terms, true);
        assertTrue(preview.socialEnabled("NAVER"));
        assertTrue(preview.socialEnabled("GOOGLE"));
        assertFalse(preview.emailEnabled());
        assertFalse(preview.socialEnabled("naver"));

        auth.setSignupMode("GOOGLE_BETA");
        var beta = new SignupPolicy(auth, terms);
        assertTrue(beta.onboardingSignup());
        assertTrue(beta.socialEnabled("GOOGLE"));
        assertFalse(beta.emailEnabled());
        assertFalse(beta.socialEnabled("NAVER"));
        assertTrue(beta.contract().startsWith("auth-next-02:GOOGLE_BETA:false:"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class, beta::requireEmail);
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> beta.requireSocial("NAVER"));

        auth.setSignupMode("LEGACY");
        var legacy = new SignupPolicy(auth, terms);
        assertTrue(legacy.emailEnabled());
        assertTrue(legacy.socialEnabled("GOOGLE"));
        assertFalse(legacy.socialEnabled("NAVER"));
        var previous = legacy.contract();
        terms.setTermsVersion("next");
        assertNotEquals(previous, legacy.contract());
        for (String invalidUrl : new String[] {"", "//invalid.example", "javascript:void(0)"}) {
            terms.setPrivacyUrl(invalidUrl);
            assertFalse(beta.socialEnabled("GOOGLE"));
            assertEquals(closed.contract(), beta.contract());
            assertFalse(legacy.emailEnabled());
            assertFalse(legacy.socialEnabled("GOOGLE"));
        }
    }
}
