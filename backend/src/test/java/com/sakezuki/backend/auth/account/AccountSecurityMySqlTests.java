package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.auth.service.RefreshTokenService;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import static com.sakezuki.backend.auth.account.AccountSecurity.Operation.LINK;
import static com.sakezuki.backend.auth.account.AccountSecurity.Operation.UNLINK;
import static com.sakezuki.backend.auth.account.AccountSecurity.Provider.GOOGLE;
import static com.sakezuki.backend.auth.account.AccountSecurity.Provider.NAVER;
import static com.sakezuki.backend.auth.account.AccountSecurity.Stage.CONFIRM;
import static com.sakezuki.backend.auth.account.AccountSecurity.Stage.DONE;
import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
@EnabledIfEnvironmentVariable(named = "AUTH_TEST_JDBC_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:3308/sakezuki_auth_it(?:\\?.*)?")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=", "spring.ai.google.genai.api-key=isolated",
        "spring.security.oauth2.client.registration.google.client-id=isolated",
        "spring.security.oauth2.client.registration.google.client-secret=isolated",
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "account-security.enabled=true", "account-security.unlink-enabled=true",
        "account-security.google-reauthentication-enabled=true"
})
class AccountSecurityMySqlTests {
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("AUTH_TEST_JDBC_URL"));
        properties.add("spring.datasource.username", () -> System.getenv("AUTH_TEST_DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("AUTH_TEST_DB_PASSWORD"));
    }

    @Autowired AccountSecurity security;
    @Autowired RefreshTokenService refresh;
    @Autowired JdbcTemplate db;
    @Autowired PasswordEncoder passwords;
    @Autowired PlatformTransactionManager manager;

    @Test void databaseUniqueKeySelectsOneOwnerAndLeavesCreditUnchanged() throws Exception {
        var one = member(true);
        var two = member(true);
        var subject = UUID.randomUUID().toString();
        var first = pendingLink(one.session, subject);
        var second = pendingLink(two.session, subject);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var left = pool.submit(() -> { start.await(); return linkResult(one.session, first); });
            var right = pool.submit(() -> { start.await(); return linkResult(two.session, second); });
            start.countDown();
            assertEquals(609, left.get(10, TimeUnit.SECONDS) + right.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider_user_id=?", Integer.class, subject));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no IN (?,?)",
                Integer.class, one.session.member(), two.session.member()));
    }

    @Test void rollbackRetainsProofAndExistingFamilyCanRecoverAfterRotation() throws Exception {
        var fixture = member(true);
        var subject = UUID.randomUUID().toString();
        UUID id = pendingLink(fixture.session, subject);
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            assertEquals(DONE, security.confirm(fixture.session, id, true, true, true).stage());
            tx.setRollbackOnly();
        });
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE provider_user_id=?", Integer.class, subject));
        assertEquals(CONFIRM, security.summary(fixture.session, true, true).intents().getFirst().stage());
        var otherFamily = security.browser(refresh.issue(fixture.session.member()).rawToken());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> security.confirm(otherFamily, id, true, true, true)).getStatusCode().value());
        var rotated = refresh.rotate(fixture.raw);
        assertEquals(fixture.session, security.browser(rotated.rawToken()));
        assertEquals(DONE, security.confirm(fixture.session, id, true, true, true).stage());
        assertEquals(DONE, security.confirm(fixture.session, id, true, true, true).stage());
        refresh.revoke(rotated.rawToken());
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> security.confirm(fixture.session, id, true, true, true)).getStatusCode().value());
    }

    @Test void anEmailWithoutPasswordDoesNotCountAsALoginMethod() {
        var one = member(false).session;
        var subject = UUID.randomUUID().toString();
        db.update("INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id) VALUES (?,'NAVER',?)", one.member(), subject);
        assertFalse(security.summary(one, true, true).password());
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> security.create(one, UNLINK, NAVER, true)).getStatusCode().value());
    }

    @Test void freshGoogleProofForUnlinkKeepsLastMethodAgainstConcurrentRequests() throws Exception {
        long memberNo = member(false).session.member();
        var google = UUID.randomUUID().toString();
        db.update("INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id) VALUES (?,'GOOGLE',?), (?,'NAVER',?)",
                memberNo, google, memberNo, UUID.randomUUID().toString());
        var googleConnection = db.queryForObject("SELECT no FROM SOCIAL_ACCOUNT WHERE member_no=? AND provider='GOOGLE'", Long.class, memberNo);
        var issued = refresh.issue(memberNo, RefreshTokenService.LoginMethod.GOOGLE, googleConnection,
                com.sakezuki.backend.auth.service.ClientDevice.UNKNOWN);
        var member = new AccountSecurity.Session(memberNo, issued.familyId());
        UUID first = provedUnlink(member, google);
        UUID second = provedUnlink(member, google);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var left = pool.submit(() -> { start.await(); return linkResult(member, first); });
            var right = pool.submit(() -> { start.await(); return linkResult(member, second); });
            start.countDown();
            assertEquals(609, left.get(10, TimeUnit.SECONDS) + right.get(10, TimeUnit.SECONDS));
        }
        assertEquals("GOOGLE", db.queryForObject("SELECT provider FROM SOCIAL_ACCOUNT WHERE member_no=?", String.class, member.member()));
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> security.create(member, UNLINK, GOOGLE, true)).getStatusCode().value());
    }

    private UUID provedUnlink(AccountSecurity.Session session, String google) throws Exception {
        UUID id = security.create(session, UNLINK, NAVER, true).id();
        security.prepare(session, id, true, GOOGLE, true);
        completeOAuth(session, id, google, true);
        return id;
    }

    private UUID pendingLink(AccountSecurity.Session session, String subject) throws Exception {
        UUID id = security.create(session, LINK, GOOGLE, true).id();
        var credential = security.credential(session);
        assertTrue(security.matches(credential, "isolated-password"));
        security.password(session, id, credential, true);
        security.prepare(session, id, false, GOOGLE, true);
        completeOAuth(session, id, subject, false);
        return id;
    }

    private void completeOAuth(AccountSecurity.Session session, UUID id, String subject, boolean fresh) throws Exception {
        byte[] state = MessageDigest.getInstance("SHA-256").digest(UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII));
        security.dispatch(session, id, state, "test-nonce", "test-verifier");
        var work = security.claim(session, GOOGLE, state);
        security.oauthResult(work, subject, fresh);
    }

    private int linkResult(AccountSecurity.Session session, UUID id) {
        try {
            assertEquals(DONE, security.confirm(session, id, true, true, true).stage());
            return 200;
        } catch (ResponseStatusException conflict) {
            return conflict.getStatusCode().value();
        }
    }

    private Fixture member(boolean password) {
        String email = UUID.randomUUID() + "@example.invalid";
        db.update("INSERT INTO MEMBER(email,password,name) VALUES (?,?,'격리 계정')", email,
                password ? passwords.encode("isolated-password") : null);
        long member = db.queryForObject("SELECT no FROM MEMBER WHERE email=?", Long.class, email);
        String raw = refresh.issue(member).rawToken();
        return new Fixture(security.browser(raw), raw);
    }

    private record Fixture(AccountSecurity.Session session, String raw) {}
}
