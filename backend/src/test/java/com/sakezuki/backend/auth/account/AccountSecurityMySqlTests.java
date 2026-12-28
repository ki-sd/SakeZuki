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
        "account-security.google-reauthentication-enabled=true",
        "member-lifecycle.withdrawal-enabled=true", "member-lifecycle.admin-enabled=true",
        "member-cleanup.enabled=true", "member-cleanup.poll-ms=3600000"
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

    @Autowired MemberLifecycle lifecycle;
    @Autowired MemberAdminRead memberRead;
    @Autowired com.sakezuki.backend.credit.CreditTransactions credits;
    @Autowired com.sakezuki.backend.security.jwt.JwtTokenProvider tokens;
    @Autowired com.sakezuki.backend.security.CustomUserDetailsService users;
    @Autowired org.springframework.security.oauth2.jwt.JwtDecoder decoder;
    @org.springframework.boot.test.web.server.LocalServerPort int port;

    @Test void withdrawalProofIsScopedAndRollbackLeavesEveryFamilyAndTheIntentUsable() throws Exception {
        var fixture = member(true);
        long member = fixture.session.member();
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES (?,'ROLE_USER')", member);
        var second = refresh.issue(member);
        var original = token(fixture);
        assertEquals(200, get("/api/user/me", original));
        var request = security.beginWithdrawal(fixture.session, false);
        assertEquals(AccountSecurity.Stage.REAUTH_REQUIRED, security.withdrawalStatus(fixture.session, request.id()).stage());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> security.withdrawalStatus(security.browser(second.rawToken()), request.id())).getStatusCode().value());
        var initialProof = security.credential(fixture.session);
        assertTrue(security.matches(initialProof, "isolated-password"));
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> security.password(security.browser(second.rawToken()), request.id(), initialProof, true))
                .getStatusCode().value());
        security.password(fixture.session, request.id(), initialProof, true);
        assertEquals(AccountSecurity.Stage.PROVED, security.withdrawalStatus(fixture.session, request.id()).stage());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> security.confirm(fixture.session, request.id(), true, true, true)).getStatusCode().value());
        db.update("UPDATE ACCOUNT_SECURITY_INTENT SET proof_until_epoch=0 WHERE id=?", request.id().toString());
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> security.confirmWithdrawal(fixture.session, request.id(), true, false)).getStatusCode().value());
        var retry = security.beginWithdrawal(fixture.session, false);
        security.password(fixture.session, retry.id(), initialProof, true);
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            security.confirmWithdrawal(fixture.session, retry.id(), true, false);
            tx.setRollbackOnly();
        });
        assertTrue(refresh.currentFamily(fixture.raw) != null);
        assertTrue(refresh.currentFamily(second.rawToken()) != null);
        assertFalse(security.withdrawalAccepted(retry.receipt()));

        var entered = new CountDownLatch(3);
        try (var workers = Executors.newFixedThreadPool(3)) {
            var pending = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            new TransactionTemplate(manager).executeWithoutResult(tx -> {
                security.confirmWithdrawal(fixture.session, retry.id(), true, false);
                pending.add(workers.submit(() -> {
                    entered.countDown();
                    assertThrows(org.springframework.security.authentication.DisabledException.class, () -> refresh.issue(member));
                }));
                pending.add(workers.submit(() -> {
                    entered.countDown();
                    assertThrows(com.sakezuki.backend.auth.service.InvalidRefreshTokenException.class, () -> refresh.rotate(second.rawToken()));
                }));
                pending.add(workers.submit(() -> {
                    entered.countDown();
                    assertEquals(401, assertThrows(ResponseStatusException.class,
                            () -> credits.reserve(member, "isolated-key", "isolated", "SAKE", "fixture"))
                            .getStatusCode().value());
                }));
                try { assertTrue(entered.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
            });
            for (var task : pending) task.get(10, TimeUnit.SECONDS);
        }
        assertEquals(401, get("/api/user/me", original));
        assertNull(refresh.currentFamily(fixture.raw));
        assertNull(refresh.currentFamily(second.rawToken()));
        assertTrue(security.withdrawalAccepted(retry.receipt()));
        assertFalse(security.withdrawalAccepted(request.receipt()));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM MEMBER WHERE no=? AND email IS NULL AND password IS NULL",
                Integer.class, member));
        assertThrows(ResponseStatusException.class,
                () -> security.confirmWithdrawal(fixture.session, retry.id(), true, false));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM MEMBER_WITHDRAWAL WHERE member_no=? AND cleanup_status='PENDING'",
                Integer.class, member));
    }

    @Test void googleProofUsesTheExistingProviderContractAndNaverAloneCannotStart() throws Exception {
        var fixture = member(false);
        var subject = UUID.randomUUID().toString();
        db.update("INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id) VALUES (?,'NAVER',?)",
                fixture.session.member(), UUID.randomUUID().toString());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> security.beginWithdrawal(fixture.session, true)).getStatusCode().value());
        db.update("INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id) VALUES (?,'GOOGLE',?)",
                fixture.session.member(), subject);
        var intent = security.beginWithdrawal(fixture.session, true);
        security.prepare(fixture.session, intent.id(), true, GOOGLE, true);
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> completeOAuth(fixture.session, intent.id(), subject, false)).getStatusCode().value());
        security.prepare(fixture.session, intent.id(), true, GOOGLE, true);
        completeOAuth(fixture.session, intent.id(), subject, true);
        security.confirmWithdrawal(fixture.session, intent.id(), true, true);
        assertTrue(security.withdrawalAccepted(intent.receipt()));
    }

    @Test void concurrentAdministratorsCannotSuspendEachOtherAndResumeRequiresNewLogin() throws Exception {
        var left = member(true);
        var right = member(true);
        var ordinary = member(true);
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES (?,'ROLE_USER')", ordinary.session.member());
        assertEquals(403, get("/api/admin/members", token(ordinary)));
        for (var admin : java.util.List.of(left, right))
            db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES (?,'ROLE_ADMIN')", admin.session.member());
        var a = token(left);
        var b = token(right);
        assertEquals(200, get("/api/admin/members?limit=1&status=ACTIVE&kind=STANDARD", a));
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { start.await(); return suspend(a, right.session.member()); });
            var two = pool.submit(() -> { start.await(); return suspend(b, left.session.member()); });
            start.countDown();
            assertTrue(one.get(10, TimeUnit.SECONDS) ^ two.get(10, TimeUnit.SECONDS));
        }
        long suspended = refresh.currentFamily(left.raw) == null ? left.session.member() : right.session.member();
        String survivor = suspended == left.session.member() ? b : a;
        String old = suspended == left.session.member() ? a : b;
        assertEquals(401, get("/api/admin/members", old));
        assertThrows(org.springframework.security.authentication.DisabledException.class, () -> refresh.issue(suspended));
        assertEquals("ACTIVE", lifecycle.change(decoder.decode(survivor), suspended, MemberLifecycle.Action.RESUME,
                MemberLifecycle.Reason.SUPPORT, 1L, null).status());
        assertEquals(401, get("/api/admin/members", old));
        assertEquals(1, lifecycle.change(decoder.decode(survivor), ordinary.session.member(), MemberLifecycle.Action.REVOKE_SESSIONS,
                MemberLifecycle.Reason.SECURITY, 0L, null).sessionsRevoked());
        assertNull(refresh.currentFamily(ordinary.raw));
        assertNotNull(refresh.issue(suspended));
        db.update("DELETE FROM MEMBER_AUTHORITY WHERE member_no=? AND authority='ROLE_ADMIN'",
                Long.parseLong(decoder.decode(survivor).getSubject()));
        assertEquals(403, get("/api/admin/members", survivor));
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> lifecycle.change(decoder.decode(survivor), ordinary.session.member(), MemberLifecycle.Action.SUSPEND,
                        MemberLifecycle.Reason.ABUSE, 1L, null)).getStatusCode().value());
    }

    @Test void memberClassificationIsVersionedAndPairingsStayWithinOwnerAndRetention() throws Exception {
        var admin = member(true);
        var target = member(true);
        var other = member(true);
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES (?,'ROLE_ADMIN')", admin.session.member());
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES (?,'ROLE_USER')", target.session.member());
        long no = target.session.member();
        String nickname = "검증-" + UUID.randomUUID();
        db.update("INSERT INTO MEMBER_ONBOARDING(member_no,display_name,stage,taste) VALUES(?,?,'PREFERENCES','DRY')", no, nickname);
        db.update("INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id) VALUES(?,'GOOGLE',UUID()),(?,'NAVER',UUID())", no, no);
        var jwt = decoder.decode(token(admin));
        var search = new MemberLifecycle.Search(nickname, MemberLifecycle.Status.ACTIVE, MemberLifecycle.Kind.STANDARD,
                MemberLifecycle.AccountClass.UNCLASSIFIED, MemberLifecycle.Method.GOOGLE, false, false,
                null, null, MemberLifecycle.Sort.NEWEST, null);
        assertEquals(java.util.List.of(no), lifecycle.search(jwt, search).items().stream().map(MemberLifecycle.MemberView::id).toList());
        assertEquals("DRY", memberRead.preferences(jwt, no).taste());

        db.execute("ALTER TABLE MEMBER_ADMIN_AUDIT ADD CONSTRAINT fixture_class_rollback CHECK (target_no<>" + no + ")");
        try {
            assertThrows(org.springframework.dao.DataAccessException.class, () -> lifecycle.change(jwt, no,
                    MemberLifecycle.Action.CLASSIFY, MemberLifecycle.Reason.POLICY, 0L, MemberLifecycle.AccountClass.OPERATIONS));
        } finally { db.execute("ALTER TABLE MEMBER_ADMIN_AUDIT DROP CHECK fixture_class_rollback"); }
        assertEquals(MemberLifecycle.AccountClass.UNCLASSIFIED, lifecycle.detail(jwt, no).accountClass());
        lifecycle.change(jwt, no, MemberLifecycle.Action.CLASSIFY, MemberLifecycle.Reason.POLICY, 0L,
                MemberLifecycle.AccountClass.OPERATIONS);
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> lifecycle.change(jwt, no,
                MemberLifecycle.Action.CLASSIFY, MemberLifecycle.Reason.POLICY, 0L, MemberLifecycle.AccountClass.TEST))
                .getStatusCode().value());
        lifecycle.change(jwt, no, MemberLifecycle.Action.CLASSIFY, MemberLifecycle.Reason.POLICY, 1L,
                MemberLifecycle.AccountClass.OPERATIONS);
        var audit = memberRead.audit(jwt, no, 0).items();
        assertEquals(1, audit.size());
        assertEquals("UNCLASSIFIED", audit.getFirst().beforeClass());
        assertEquals("OPERATIONS", audit.getFirst().afterClass());
        assertEquals(java.util.List.of("ROLE_USER"), memberRead.profile(jwt, no).roles());

        UUID request = UUID.randomUUID();
        db.update("""
                INSERT INTO RECOMMEND_REQUEST(id,member_no,idempotency_key,payload_hash,kind,status,input_value,
                    result_snapshot,created_at_epoch,expires_at_epoch)
                VALUES(?,?,UUID(),REPEAT('0',64),'SAKE','COMPLETED','생선구이',?,UNIX_TIMESTAMP(),UNIX_TIMESTAMP()+3600)
                """, request.toString(), no,
                "{\"personalized\":true,\"recommendations\":[{\"no\":999999999,\"nameKo\":\"추천 당시 상품\",\"reason\":\"합성 이유\"}]}");
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> memberRead.pairing(jwt, other.session.member(), request)).getStatusCode().value());
        assertEquals("추천 당시 상품", memberRead.pairing(jwt, no, request).results().getFirst().nameKo());
        assertFalse(memberRead.pairing(jwt, no, request).results().getFirst().catalogExists());
        assertEquals(Boolean.TRUE, memberRead.pairings(jwt, no, 0).requests().items().getFirst().personalized());
        assertTrue(memberRead.credit(jwt, no, 0).ledger().items().isEmpty());
        assertEquals(0, memberRead.submissions(jwt, no, 0, null, null, null).totals().total());

        db.update("UPDATE RECOMMEND_REQUEST SET expires_at_epoch=1 WHERE id=?", request.toString());
        var expired = memberRead.pairing(jwt, no, request);
        assertNull(expired.request().input());
        assertTrue(expired.results().isEmpty());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=?", Integer.class, no));
        db.update("UPDATE MEMBER SET status='WITHDRAWN' WHERE no=?", no);
        var masked = lifecycle.detail(jwt, no);
        assertNull(masked.email());
        assertNull(masked.name());
        assertEquals(410, assertThrows(ResponseStatusException.class,
                () -> memberRead.pairings(jwt, no, 0)).getStatusCode().value());
    }

    private String token(Fixture fixture) {
        return tokens.createAccessToken(users.loadUserByMemberNo(fixture.session.member()), fixture.session.family());
    }

    private boolean suspend(String actor, long target) {
        try {
            return "SUSPENDED".equals(lifecycle.change(decoder.decode(actor), target, MemberLifecycle.Action.SUSPEND,
                    MemberLifecycle.Reason.ABUSE, 0L, null).status());
        } catch (ResponseStatusException denied) {
            assertEquals(401, denied.getStatusCode().value());
            return false;
        }
    }

    private int get(String path, String bearer) throws Exception {
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + path))
                    .header("Authorization", "Bearer " + bearer).build();
            return client.send(request, java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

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
