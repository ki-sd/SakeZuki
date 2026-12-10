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
import java.util.Map;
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
        var subject = UUID.randomUUID().toString();
        var token = auth.socialSignup(new SocialSignupDTO(provider, subject, email, "테스트"),
                agreement()).getAccessToken();
        var member = db.queryForObject("""
                SELECT m.no FROM MEMBER m JOIN SOCIAL_ACCOUNT s ON s.member_no=m.no
                WHERE s.provider=? AND s.provider_user_id=? AND m.onboarding_signup=TRUE
                """, Long.class, provider, subject);
        assertEquals("NAVER".equals(provider) ? null : email,
                db.queryForObject("SELECT email FROM MEMBER WHERE no=?", String.class, member));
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

    @Test void onboardingResumesPerMemberAndExperienceNeverSpendsCredits() throws Exception {
        var subject = UUID.randomUUID().toString();
        var token = auth.socialSignup(new SocialSignupDTO("NAVER", subject, null, "원래 이름"), agreement()).getAccessToken();
        var other = auth.socialSignup(new SocialSignupDTO("NAVER", subject + "-other", null, "다른 회원"), agreement()).getAccessToken();
        var json = new tools.jackson.databind.ObjectMapper();
        var balance = db.queryForObject("SELECT SUM(balance) FROM CREDIT_ACCOUNT", Long.class);
        var ledger = db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER", Long.class);
        var history = db.queryForObject("SELECT COUNT(*) FROM RECOMMEND_REQUEST", Long.class);
        try (var client = HttpClient.newHttpClient(); var second = HttpClient.newHttpClient()) {
            var base = "/api/user/onboarding";
            assertEquals("PROFILE", json.readTree(onboard(client, token, "GET", "", null, 200)).path("stage").asText());
            onboard(client, token, "PUT", "/preferences", Map.of("version", 0, "taste", "NONE", "purpose", "PAIRING", "personalization", false), 409);
            onboard(client, token, "PUT", "/profile", Map.of("version", 0, "displayName", "  "), 400);
            for (String invisible : List.of("\u200B", "사케\u202E", "\u200D"))
                onboard(client, token, "PUT", "/profile", Map.of("version", 0, "displayName", invisible), 400);
            var profile = Map.of("version", 0, "displayName", "사케 日本 𠮷", "memberNo", 999);
            assertEquals("PREFERENCES",
                json.readTree(onboard(client, token, "PUT", "/profile", profile, 200)).path("stage").asText());
            assertEquals(1, json.readTree(onboard(second, token, "PUT", "/profile", profile, 200)).path("version").asInt());
            onboard(second, token, "PUT", "/profile", Map.of("version", 0, "displayName", "오래된 입력"), 409);
            onboard(second, token, "PUT", "/preferences", Map.of("version", 1, "taste", "BAD", "purpose", "PAIRING", "personalization", false), 400);
            onboard(second, token, "PUT", "/preferences", Map.of("version", 1, "taste", "NONE", "purpose", "UNSURE", "personalization", false), 200);
            onboard(client, token, "POST", "/experience", Map.of("version", 2, "exampleSlug", "missing"), 404);
            var first = json.readTree(onboard(client, token, "POST", "/experience",
                    Map.of("version", 2, "exampleSlug", "grilled-fish"), 200));
            assertEquals("SAKE", first.path("experience").path("example").path("kind").asText());
            var response = onboard(second, token, "POST", "/experience", Map.of("version", 3, "exampleSlug", "junmai-food"), 200);
            var resumed = json.readTree(onboard(client, token, "GET", "", null, 200));
            assertEquals(json.readTree(response), resumed);
            var experience = resumed.path("experience");
            assertEquals("FOOD", experience.path("example").path("kind").asText());
            var proof = Map.of("version", 4, "experienceId", experience.path("id").asText(),
                    "exampleVersion", experience.path("version").asText());
            onboard(client, other, "POST", "/experience/confirm", proof, 409);
            onboard(client, token, "POST", "/experience/confirm", Map.of("version", 4, "experienceId", experience.path("id").asText(),
                    "exampleVersion", "wrong"), 409);
            var waiting = onboard(second, token, "POST", "/experience/confirm", proof, 200);
            assertEquals("VERIFICATION_PENDING", json.readTree(waiting).path("stage").asText());
            assertEquals(waiting, onboard(client, token, "POST", "/experience/confirm", proof, 200));
            onboard(second, token, "PUT", "/preferences", Map.of("version", 5, "taste", "DRY", "purpose", "EXPLORING",
                    "personalization", true, "stage", "COMPLETE"), 200);
            assertEquals("VERIFICATION_PENDING", json.readTree(onboard(client, token, "GET", "", null, 200)).path("stage").asText());
            assertEquals(403, request(client, "/api/recommend/food", token, true));
            assertEquals(403, request(client, "/api/user/sake-submissions/uploads/intent", token, true));
            assertEquals("PROFILE", json.readTree(onboard(client, other, "GET", "", null, 200)).path("stage").asText());
        }
        assertEquals(balance, db.queryForObject("SELECT SUM(balance) FROM CREDIT_ACCOUNT", Long.class));
        assertEquals(ledger, db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER", Long.class));
        assertEquals(history, db.queryForObject("SELECT COUNT(*) FROM RECOMMEND_REQUEST", Long.class));
        assertEquals("가입 정책 검증", db.queryForObject("""
                SELECT m.name FROM MEMBER m JOIN SOCIAL_ACCOUNT s ON m.no=s.member_no
                WHERE s.provider='NAVER' AND s.provider_user_id=?
                """, String.class, subject));
    }

    private String onboard(HttpClient client, String token, String method, String suffix,
                           java.util.Map<String, ?> payload, int expected) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/user/onboarding" + suffix))
                .header("Authorization", "Bearer " + token);
        if (payload != null) request.header("Content-Type", "application/json").method(method,
                HttpRequest.BodyPublishers.ofString(new tools.jackson.databind.ObjectMapper().writeValueAsString(payload)));
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), method + " " + suffix + " " + response.body());
        return response.body();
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
        var before = db.queryForObject("SELECT COUNT(*) FROM MEMBER", Long.class);
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(signupAtBarrier(barrier, provider, subject, first));
            var b = executor.submit(signupAtBarrier(barrier, provider, subject, second));
            assertNotEquals(a.get(25, TimeUnit.SECONDS), b.get(25, TimeUnit.SECONDS));
        }
        assertEquals(before + 1, db.queryForObject("SELECT COUNT(*) FROM MEMBER", Long.class));
        var member = db.queryForObject("SELECT member_no FROM SOCIAL_ACCOUNT WHERE provider=? AND provider_user_id=?",
                Long.class, provider, subject);
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider_user_id=?", Long.class, subject));
        assertEquals(0L, db.queryForObject("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=?", Long.class, member));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=?", Long.class, member));
    }

    @Test void naverDiscardsEvenConflictingEmailAndScopesExternalIdByProvider() {
        var subject = UUID.randomUUID().toString();
        var email = subject + "@example.invalid";
        auth.socialSignup(new SocialSignupDTO("GOOGLE", subject, email, "Google"), agreement());
        auth.socialSignup(new SocialSignupDTO("NAVER", subject, email, "NAVER"), agreement());
        auth.socialSignup(new SocialSignupDTO("NAVER", subject.toUpperCase(java.util.Locale.ROOT), null, "NAVER"), agreement());
        auth.socialSignup(new SocialSignupDTO("GOOGLE", "no-email-" + subject, null, "Google"), agreement());
        assertEquals(2L, db.queryForObject("SELECT COUNT(DISTINCT member_no) FROM SOCIAL_ACCOUNT WHERE provider_user_id=?",
                Long.class, subject));
        assertEquals(email, db.queryForObject("""
                SELECT m.email FROM MEMBER m JOIN SOCIAL_ACCOUNT s ON s.member_no=m.no
                WHERE s.provider='GOOGLE' AND s.provider_user_id=?
                """, String.class, subject));
        assertEquals(2L, db.queryForObject("""
                SELECT COUNT(*) FROM MEMBER m JOIN SOCIAL_ACCOUNT s ON s.member_no=m.no
                WHERE s.provider='NAVER' AND s.provider_user_id IN (?,?) AND m.email IS NULL
                """, Long.class, subject, subject.toUpperCase(java.util.Locale.ROOT)));
    }

    @Test void exactSqlIdentityUsesNoPadCollationAndCompositeIndex() {
        assertEquals("NO PAD", db.queryForObject("""
                SELECT PAD_ATTRIBUTE FROM information_schema.COLLATIONS WHERE COLLATION_NAME='utf8mb4_0900_bin'
                """, String.class));
        var member = auth.socialSignup(new SocialSignupDTO("NAVER", "AbC123", null, "NAVER"), agreement());
        assertNotNull(member.getAccessToken());
        long owner = db.queryForObject("SELECT member_no FROM SOCIAL_ACCOUNT WHERE provider='NAVER' AND provider_user_id='AbC123'", Long.class);
        for (String id : List.of("aBc123", "AbC123 ", "é", "e", "e\u0301", "x".repeat(100))) {
            db.update("INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id) VALUES (?,'NAVER',?)", owner, id);
            assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider='NAVER' AND provider_user_id=?", Long.class, id));
        }
        assertThrows(DuplicateKeyException.class, () ->
                db.update("INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id) VALUES (?,'NAVER','AbC123')", owner));
        var plan = db.queryForMap("EXPLAIN SELECT member_no FROM SOCIAL_ACCOUNT WHERE provider='NAVER' AND provider_user_id='AbC123'");
        assertEquals("sa_pro_uk", plan.get("key"));
        assertThrows(IllegalArgumentException.class, () ->
                auth.socialSignup(new SocialSignupDTO("NAVER", "x".repeat(101), null, "NAVER"), agreement()));
        assertThrows(IllegalArgumentException.class, () ->
                auth.socialSignup(new SocialSignupDTO("NAVER", "AbC123 ", null, "NAVER"), agreement()));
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
