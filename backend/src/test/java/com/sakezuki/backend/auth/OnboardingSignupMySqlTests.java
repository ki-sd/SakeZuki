package com.sakezuki.backend.auth;

import com.sakezuki.backend.auth.dto.EmailSignupRequestDTO;
import com.sakezuki.backend.auth.dto.SocialSignupRequestDTO;
import com.sakezuki.backend.auth.service.AuthService;
import com.sakezuki.backend.credit.CreditTransactions;
import com.sakezuki.backend.identity.IdentityProperties;
import com.sakezuki.backend.security.oauth.SocialSignupDTO;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
@EnabledIfEnvironmentVariable(named = "AUTH_TEST_JDBC_URL", matches = "jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=", "spring.ai.google.genai.api-key=isolated-test",
        "spring.security.oauth2.client.registration.google.client-id=isolated-test",
        "spring.security.oauth2.client.registration.google.client-secret=isolated-test",
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "auth.signup-mode=SOCIAL_PREVIEW", "identity.terms-version=test", "identity.privacy-version=test",
        "identity.terms-url=/terms", "identity.privacy-url=/privacy"
})
@Import(OnboardingSignupMySqlTests.Preview.class)
class OnboardingSignupMySqlTests {
    @TestConfiguration
    static class Preview {
        @Bean @Primary
        SignupPolicy isolatedSignupPolicy(AuthProperties auth, IdentityProperties terms) {
            return new SignupPolicy(auth, terms, true);
        }
    }

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        AuthMySqlIntegrationTests.database(properties);
    }

    @Autowired AuthService auth;
    @Autowired JdbcTemplate db;
    @Autowired CreditTransactions credits;
    @LocalServerPort int port;

    private SocialSignupRequestDTO agreement() {
        var agreement = new SocialSignupRequestDTO();
        agreement.setName("가입 정책 검증");
        agreement.setTermsVersion("test");
        agreement.setPrivacyVersion("test");
        agreement.setTermsAccepted(true);
        agreement.setPrivacyAccepted(true);
        return agreement;
    }

    @ParameterizedTest
    @ValueSource(strings = {"GOOGLE", "NAVER"})
    void cohortStartsAtZeroAndLimitedApisDoNotWrite(String provider) throws Exception {
        var email = UUID.randomUUID() + "@example.invalid";
        var token = auth.socialSignup(new SocialSignupDTO(provider, UUID.randomUUID().toString(), email, "테스트"),
                agreement()).getAccessToken();
        var member = db.queryForObject("SELECT no FROM MEMBER WHERE email=? AND onboarding_signup=TRUE", Long.class, email);
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> auth.emailSignup(new EmailSignupRequestDTO()))
                .getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> credits.grantInitial(member))
                .getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> credits.reserve(member, "synthetic", "synthetic", "FOOD", "테스트")).getStatusCode().value());

        try (var client = HttpClient.newHttpClient()) {
            for (var path : List.of("/api/sake/list", "/api/examples/recommendations", "/api/user/me", "/api/user/account"))
                assertEquals(200, request(client, path, token, false), path);
            for (var path : List.of("/api/recommend/food", "/api/recommend/sake", "/api/user/sake-submissions",
                    "/api/user/sake-submissions/1/revisions", "/api/user/sake-submissions/uploads",
                    "/api/user/sake-submissions/uploads/intent", "/api/user/sake-submissions/uploads/authorization",
                    "/api/user/verification/start", "/api/user/verification/complete"))
                assertEquals(403, request(client, path, token, true), path);
        }
        assertEquals(0L, db.queryForObject("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=?", Long.class, member));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=?", Long.class, member));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM RECOMMEND_REQUEST WHERE member_no=?", Long.class, member));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM CATALOG_SUBMISSION WHERE owner_no=?", Long.class, member));
    }

    private int request(HttpClient client, String path, String token, boolean post) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + token);
        if (post) request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}"));
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @ParameterizedTest
    @ValueSource(strings = {"GOOGLE", "NAVER"})
    void concurrentSameSubjectRollsBackLosingMemberAndCreatesOneAccount(String provider) throws Exception {
        var subject = UUID.randomUUID().toString();
        var first = "first-" + subject + "@example.invalid";
        var second = "second-" + subject + "@example.invalid";
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(signupAtBarrier(barrier, provider, subject, first));
            var b = executor.submit(signupAtBarrier(barrier, provider, subject, second));
            assertNotEquals(a.get(25, TimeUnit.SECONDS), b.get(25, TimeUnit.SECONDS));
        }
        var rows = db.queryForList("SELECT no FROM MEMBER WHERE email IN (?,?)", Long.class, first, second);
        assertEquals(1, rows.size());
        var member = rows.getFirst();
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider_user_id=?", Long.class, subject));
        assertEquals(0L, db.queryForObject("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=?", Long.class, member));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=?", Long.class, member));
    }

    @Test void naverDoesNotLinkByEmailAndScopesExternalIdByProvider() {
        var subject = UUID.randomUUID().toString();
        var google = subject + "@example.invalid";
        var naver = "naver-" + google;
        auth.socialSignup(new SocialSignupDTO("GOOGLE", subject, google, "Google"), agreement());
        assertEquals(409, assertThrows(ResponseStatusException.class, () ->
                auth.socialSignup(new SocialSignupDTO("NAVER", subject, google, "NAVER"), agreement()))
                .getStatusCode().value());
        assertThrows(IllegalArgumentException.class, () ->
                auth.socialSignup(new SocialSignupDTO("NAVER", subject, null, "NAVER"), agreement()));
        var existingEmail = "password-" + google;
        db.update("INSERT INTO MEMBER (email, name) VALUES (?, 'Existing email login')", existingEmail);
        assertEquals(409, assertThrows(ResponseStatusException.class, () ->
                auth.socialSignup(new SocialSignupDTO("NAVER", subject, existingEmail, "NAVER"), agreement()))
                .getStatusCode().value());
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider='NAVER' AND provider_user_id=?",
                Long.class, subject));
        auth.socialSignup(new SocialSignupDTO("NAVER", subject, naver, "NAVER"), agreement());
        assertEquals(2L, db.queryForObject("SELECT COUNT(DISTINCT member_no) FROM SOCIAL_ACCOUNT WHERE provider_user_id=?",
                Long.class, subject));
    }

    private Callable<Boolean> signupAtBarrier(CyclicBarrier barrier, String provider, String subject, String email) {
        return () -> {
            barrier.await(10, TimeUnit.SECONDS);
            try {
                auth.socialSignup(new SocialSignupDTO(provider, subject, email, "테스트"), agreement());
                return true;
            } catch (DuplicateKeyException duplicate) {
                return false;
            } catch (ResponseStatusException conflict) {
                assertEquals(409, conflict.getStatusCode().value());
                return false;
            }
        };
    }
}
