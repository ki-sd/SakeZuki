package com.sakezuki.backend.member.bootstrap;

import com.sakezuki.backend.config.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=", "identity.terms-version=", "identity.privacy-version=",
        "identity.terms-url=", "identity.privacy-url=",
        "spring.security.oauth2.client.registration.google.client-id=isolated-owner-test",
        "spring.security.oauth2.client.registration.google.client-secret=isolated-owner-test",
        "spring.ai.google.genai.api-key=isolated-owner-test",
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
class InitialOwnerBootstrapMySqlTests {
    private static final String SCHEMA = "sakezuki_owner_it";
    private static final String EMAIL = "owner-bootstrap@example.invalid";
    private static final String PASSWORD = "Synthetic-bootstrap-42!";

    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired PasswordEncoder encoder;
    private final ObjectMapper json = new ObjectMapper();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", InitialOwnerBootstrapMySqlTests::url);
        properties.add("spring.datasource.username", () -> System.getenv("AUTH_TEST_DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("AUTH_TEST_DB_PASSWORD"));
    }

    private static String url() {
        String original = System.getenv("AUTH_TEST_JDBC_URL");
        if (original == null || !original.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?"))
            throw new IllegalStateException("Use the isolated MySQL test harness");
        return original.replace("/sakezuki_auth_it", "/" + SCHEMA);
    }

    @BeforeEach void resetDedicatedFixture() {
        assertEquals(SCHEMA, db.queryForObject("SELECT DATABASE()", String.class));
        db.update("DELETE FROM CATALOG_IMAGE_RUN");
        db.update("DELETE FROM AUTH_TOKEN_FAMILY");
        db.update("DELETE FROM MEMBER_GRADE");
        db.update("DELETE FROM MEMBER_AUTHORITY");
        db.update("DELETE FROM MEMBER");
    }

    private long create(String email) throws SQLException {
        return create(SCHEMA, email);
    }

    private long create(String schema, String email) throws SQLException {
        var source = new DriverManagerDataSource(url(), System.getenv("AUTH_TEST_DB_USER"), System.getenv("AUTH_TEST_DB_PASSWORD"));
        return InitialOwnerBootstrap.create(source, schema, email, "운영 소유자", PASSWORD.toCharArray(),
                SecurityConfig.newPasswordEncoder());
    }

    @Test void defaultUserCanLogInAndOwnAnImageRunWithoutSignupOrVerification() throws Exception {
        long owner = create(EMAIL);
        var member = db.queryForMap("""
                SELECT email,name,password,status,address1,address2,phone,phone_verified_at FROM MEMBER WHERE no=?
                """, owner);
        assertEquals(EMAIL, member.get("email"));
        assertEquals("운영 소유자", member.get("name"));
        assertEquals("ACTIVE", member.get("status"));
        for (String column : List.of("address1", "address2", "phone", "phone_verified_at"))
            assertNull(member.get(column));
        assertNotEquals(PASSWORD, member.get("password"));
        assertTrue(encoder.matches(PASSWORD, (String) member.get("password")));
        assertEquals(List.of("ROLE_USER"), db.queryForList(
                "SELECT authority FROM MEMBER_AUTHORITY WHERE member_no=?", String.class, owner));
        assertEquals("일반회원", db.queryForObject("SELECT grade FROM MEMBER_GRADE WHERE member_no=?", String.class, owner));
        assertNoInventedRecords();

        try (var browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build()) {
            var policy = browser.send(request("/api/auth/signup-policy").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertFalse(json.readTree(policy.body()).path("emailEnabled").asBoolean());
            assertFalse(json.readTree(policy.body()).path("socialEnabled").asBoolean());
            var csrf = browser.send(request("/api/auth/csrf").GET().build(), HttpResponse.BodyHandlers.ofString());
            var token = json.readTree(csrf.body());
            var login = browser.send(request("/api/auth/login").header("Content-Type", "application/json")
                    .header(token.get("headerName").asString(), token.get("token").asString())
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, login.statusCode());
            String bearer = json.readTree(login.body()).path("accessToken").asString();
            var account = browser.send(request("/api/user/account").header("Authorization", "Bearer " + bearer)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, account.statusCode());
            assertFalse(json.readTree(account.body()).path("verified").asBoolean());
            assertEquals(0, json.readTree(account.body()).path("balance").asInt());
            assertEquals(403, browser.send(request("/api/admin/sake-submissions").header("Authorization", "Bearer " + bearer)
                    .GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        }

        assertEquals(1, db.update("""
                INSERT INTO CATALOG_IMAGE_RUN(id,plan_sha,scope_sha,owner_no,execution_mode,max_jobs,allow_fallback)
                SELECT ?,?,?,no,'DEVELOPMENT',1,FALSE FROM MEMBER WHERE no=? AND status='ACTIVE'
                """, UUID.randomUUID().toString(), "a".repeat(64), "b".repeat(64), owner));
        assertNoInventedRecords();
    }

    @Test void refusesWrongSchemaAndDoesNotOverwriteExistingMember() throws Exception {
        assertThrows(IllegalStateException.class, () -> create("wrong_schema", EMAIL));
        long owner = create(EMAIL);
        var before = db.queryForList("SELECT * FROM MEMBER");
        assertThrows(IllegalStateException.class, () -> create("second@example.invalid"));
        assertEquals(before, db.queryForList("SELECT * FROM MEMBER"));
        assertEquals(owner, db.queryForObject("SELECT member_no FROM MEMBER_AUTHORITY", Long.class));
    }

    @Test void concurrentBootstrapCreatesOnlyOneAccount() throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Boolean> attempt = () -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                try {
                    create(UUID.randomUUID() + "@example.invalid");
                    return true;
                } catch (IllegalStateException expected) {
                    return false;
                }
            };
            var first = executor.submit(attempt);
            var second = executor.submit(attempt);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, count("MEMBER"));
        assertEquals(1, count("MEMBER_AUTHORITY"));
    }

    @Test void authoritySqlFailureRollsBackMemberAndAllowsRetry() throws Exception {
        db.execute("""
                ALTER TABLE MEMBER_AUTHORITY ADD CONSTRAINT test_reject_bootstrap_authority CHECK (authority <> 'ROLE_USER')
                """);
        try {
            assertThrows(SQLException.class, () -> create(EMAIL));
            assertEquals(0, count("MEMBER"));
            assertEquals(0, count("MEMBER_AUTHORITY"));
            assertEquals(0, count("MEMBER_GRADE"));
        } finally {
            db.execute("ALTER TABLE MEMBER_AUTHORITY DROP CHECK test_reject_bootstrap_authority");
        }
        assertTrue(create(EMAIL) > 0);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    }

    private int count(String table) {
        return db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private void assertNoInventedRecords() {
        for (String table : List.of("SOCIAL_ACCOUNT", "MEMBER_VERIFICATION", "IDENTITY_CLAIM",
                "IDENTITY_CHALLENGE", "CREDIT_ACCOUNT", "CREDIT_LEDGER")) {
            assertEquals(0, count(table), table);
        }
    }
}
