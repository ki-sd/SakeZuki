package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.auth.service.RefreshTokenService;
import com.sakezuki.backend.recommend.observation.ObservationStore;
import com.sakezuki.backend.recommend.observation.RecommendationObservation.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
    @Autowired RecommendationAdminRead recommendations;
    @Autowired ObservationStore observations;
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
        String nickname = "검증-" + no;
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

    @Test void recommendationAdminEndpointsCheckRoleAndLiveSession() throws Exception {
        var admin = member(true);
        var ordinary = member(true);
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES (?,'ROLE_ADMIN'),(?,'ROLE_USER')",
                admin.session.member(), ordinary.session.member());
        String route = "/api/admin/recommendations";
        String bearer = token(admin);
        for (String path : List.of(route + "/analytics", route + "/" + UUID.randomUUID())) {
            assertEquals(401, recommendationHttp(path, null).statusCode());
            assertEquals(403, recommendationHttp(path, token(ordinary)).statusCode());
        }
        var analytics = recommendationHttp(route + "/analytics", bearer);
        assertEquals(200, analytics.statusCode());
        assertTrue(analytics.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertEquals(200, recommendationHttp(route + "/analytics?from=2023-01-05&through=2023-01-05", bearer).statusCode());
        assertEquals(400, recommendationHttp(route + "/analytics?from=2020-01-01", bearer).statusCode());
        assertEquals(400, recommendationHttp(route + "/analytics?from=invalid", bearer).statusCode());
        assertEquals(401, recommendationHttp(route + "/search", null).statusCode());
        var read = recommendationHttp(route + "/search", bearer);
        assertEquals(200, read.statusCode());
        assertTrue(read.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertEquals(403, recommendationHttp(route + "/search", token(ordinary)).statusCode());
        refresh.revoke(admin.raw);
        assertEquals(401, recommendationHttp(route + "/analytics", bearer).statusCode());
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void recommendationAnalyticsUseRetainedSnapshotsAndLedgerWithKstKeysets() {
        var admin = member(true);
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES (?,'ROLE_ADMIN')", admin.session.member());
        var jwt = decoder.decode(token(admin));
        long general = recommendationMember("GENERAL", "ACTIVE");
        long ops = recommendationMember("OPERATIONS", "ACTIVE");
        long test = recommendationMember("TEST", "SUSPENDED");
        long unclassified = recommendationMember("UNCLASSIFIED", "ACTIVE");
        long withdrawn = recommendationMember("GENERAL", "WITHDRAWN");
        long demo = recommendationMember("GENERAL", "ACTIVE");
        db.update("UPDATE MEMBER SET demo_expires_at_epoch=UNIX_TIMESTAMP()+3600 WHERE no=?", demo);
        var date = java.time.LocalDate.of(2023, 1, 5);
        long boundary = date.atStartOfDay(java.time.ZoneId.of("Asia/Seoul")).toEpochSecond();
        long later = java.time.Instant.now().getEpochSecond() + 3600;
        String snapshot = """
                {"personalized":false,"recommendations":[{"no":9999991,"nameKo":"당시 사케","reason":"당시 설명"},
                   {"no":9999992,"nameKo":"두 번째 사케"},{"no":9999991,"nameKo":"당시 사케"}]}
                """;
        UUID paid = recommendation(general, boundary, "SAKE", "COMPLETED", "야키토리 소금", snapshot, later);
        UUID failed = recommendation(general, boundary + 1, "SAKE", "FAILED", null, null, null);
        recommendation(general, boundary + 2, "SAKE", "TIMED_OUT", null, null, null);
        recommendation(general, boundary + 3, "SAKE", "RESERVED", "닭꼬치 소금", null, null);
        UUID expired = recommendation(general, boundary + 4, "SAKE", "COMPLETED", "만료 음식",
                "{\"recommendations\":[{\"no\":9999993}]}", 1L);
        UUID exempt = recommendation(general, boundary + 5, "FOOD", "COMPLETED", "9999994",
                "{\"sake\":{\"no\":9999994},\"recommends\":[{\"name\":\"음식\"}]}", later);
        recommendation(general, boundary - 1, "SAKE", "RESERVED", "초밥", null, null);
        recommendation(general, boundary + 86400, "SAKE", "RESERVED", "초밥", null, null);
        recommendation(ops, boundary, "SAKE", "COMPLETED", "야키토리 소금", snapshot, later);
        recommendation(test, boundary, "SAKE", "RESERVED", "초밥", null, null);
        recommendation(unclassified, boundary, "SAKE", "RESERVED", "초밥", null, null);
        UUID masked = recommendation(withdrawn, boundary, "SAKE", "COMPLETED", "탈퇴 음식", snapshot, later);
        recommendation(demo, boundary, "SAKE", "RESERVED", "초밥", null, null);
        db.update("""
                INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch)
                VALUES (?,?,'RESERVE',-1,9,?),(?,?,'COMMIT',0,9,?),
                       (?,?,'RESERVE',-1,8,?),(?,?,'REFUND',1,9,?)
                """, general, paid.toString(), boundary, general, paid.toString(), boundary + 2,
                general, failed.toString(), boundary + 1, general, failed.toString(), boundary + 2);
        db.update("""
                INSERT INTO RECOMMEND_CANDIDATE_EVALUATION(evaluation_namespace,food_key,generation,
                    food_label,model,prompt_version,retrieval_version,payload,generated_at,expires_at)
                VALUES (REPEAT('a',64),REPEAT('a',64),UUID(),'합성 음식','isolated','test','test',
                    JSON_OBJECT('candidates',JSON_ARRAY(1,2,3)),?,?),
                       (REPEAT('a',64),REPEAT('b',64),UUID(),'선점 음식','isolated','test','test',NULL,NULL,?),
                       (REPEAT('a',64),REPEAT('c',64),UUID(),'만료 음식','isolated','test','test',NULL,NULL,1)
                """, later - 3600, later, later);
        var scope = RecommendationAdminRead.Scope.GENERAL;
        var report = recommendations.analytics(jwt, date, date, scope);
        assertEquals(new RecommendationAdminRead.Totals(6,3,1,1,1,1,1), report.totals());
        assertEquals(List.of(new RecommendationAdminRead.Day(date,6,3,1,1,1)), report.days());
        assertEquals(5, report.foodRequests());
        assertTrue(report.cache().ready() >= 1 && report.cache().pending() >= 1 && report.cache().expired() >= 1);
        assertEquals(List.of(new RecommendationAdminRead.Food("야키토리 소금",2,1)), report.foods());
        assertEquals(List.of(new RecommendationAdminRead.Sake(9999991,"당시 사케",false,2,1,1,2),
                new RecommendationAdminRead.Sake(9999992,"두 번째 사케",false,1,1,0,2)), report.sakes());
        assertEquals(new RecommendationAdminRead.Timing(3,2.0,2L,2L), report.timing());
        for (var extra : List.of(RecommendationAdminRead.Scope.OPERATIONS, RecommendationAdminRead.Scope.TEST,
                RecommendationAdminRead.Scope.UNCLASSIFIED)) {
            var cohort = recommendations.analytics(jwt, date, date, extra).totals();
            assertEquals(1, cohort.requested());
            assertEquals(0, cohort.spent());
        }
        assertEquals(10, recommendations.analytics(jwt, date, date, RecommendationAdminRead.Scope.ALL).totals().requested());
        assertEquals(new RecommendationAdminRead.Timing(0,null,null,null),
                recommendations.analytics(jwt, date.minusDays(2), date.minusDays(2), scope).timing());
        var detail = recommendations.detail(jwt, paid);
        assertEquals("당시 설명", detail.pairing().results().getFirst().reason());
        assertEquals(Boolean.FALSE, detail.pairing().request().personalized());
        assertEquals(Integer.valueOf(1), detail.pairing().request().charged());
        assertEquals(List.of("RESERVE","COMMIT"), detail.events().stream().map(RecommendationAdminRead.LedgerEvent::kind).toList());
        var refunded = recommendations.detail(jwt, failed);
        assertTrue(refunded.pairing().request().refunded());
        assertNull(refunded.pairing().request().charged());
        assertEquals(Integer.valueOf(0), recommendations.detail(jwt, exempt).pairing().request().charged());
        assertEquals(List.of("RESERVE","REFUND"), refunded.events().stream()
                .map(RecommendationAdminRead.LedgerEvent::kind).toList());
        assertEquals(2L, detail.completedSeconds());
        assertNull(recommendations.detail(jwt, expired).pairing().request().input());
        assertTrue(recommendations.detail(jwt, expired).pairing().results().isEmpty());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> recommendations.detail(jwt, masked))
                .getStatusCode().value());
        assertEquals(4, db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=?", Integer.class, general));

        // 동일 초의 여러 요청과 조회 기간 밖의 다수 행으로 keyset 정렬과 인덱스 접근 확인.
        db.update("""
                INSERT INTO RECOMMEND_REQUEST(id,member_no,idempotency_key,payload_hash,kind,status,input_value,created_at_epoch)
                SELECT UUID(),?,UUID(),REPEAT('0',64),'SAKE','RESERVED','야키토리 소금',
                    IF(i.n<=32,?,?-86400)
                FROM JSON_TABLE(CONCAT('[',REPEAT('0,',1499),'0]'),'$[*]' COLUMNS (n FOR ORDINALITY)) i
                """, general, boundary + 6, boundary);
        var first = recommendations.search(jwt, new RecommendationAdminRead.Search(date,date,scope,
                RecommendationAdminRead.Status.RESERVED,general,"야키토리",null,null));
        var second = recommendations.search(jwt, new RecommendationAdminRead.Search(date,date,scope,
                RecommendationAdminRead.Status.RESERVED,general,"야키토리",null,first.next()));
        assertEquals(30, first.items().size());
        assertEquals(2, second.items().size());
        assertTrue(second.items().stream().noneMatch(row -> first.items().stream().anyMatch(item -> item.id().equals(row.id()))));
        assertNull(second.next());
        assertEquals(30, first.items().stream().map(RecommendationAdminRead.Row::id).distinct().count());
        var paidSearch = new RecommendationAdminRead.Search(date,date,scope,
                RecommendationAdminRead.Status.COMPLETED,general,"야키토리",paid,null);
        var exact = recommendations.search(jwt, paidSearch);
        assertEquals(List.of(paid.toString()), exact.items().stream().map(RecommendationAdminRead.Row::id).toList());
        assertEquals("COMMITTED", exact.items().getFirst().creditState());
        var plan = db.queryForObject("""
                EXPLAIN FORMAT=JSON SELECT id FROM RECOMMEND_REQUEST
                WHERE status='RESERVED' AND member_no=? AND created_at_epoch>=? AND created_at_epoch<?
                ORDER BY created_at_epoch DESC,id DESC LIMIT 31
                """, String.class, general, boundary, boundary + 86400);
        assertTrue(plan.contains("status") && plan.contains("created_at_epoch"), plan);
        System.out.println("Recommendation directory EXPLAIN: " + plan);

        // 정상 확정 요청에 환불도 기록된 비정상 원장 조합을 격리 픽스처에서 재현한다.
        db.update("""
                INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch)
                VALUES (?,?,'REFUND',1,10,?)
                """, general, paid.toString(), boundary + 3);
        var refundedRow = recommendations.search(jwt, paidSearch).items().getFirst();
        assertEquals("REFUNDED", refundedRow.creditState());
        assertNull(refundedRow.charged());
        var refundedDetail = recommendations.detail(jwt, paid).pairing().request();
        assertTrue(refundedDetail.refunded());
        assertNull(refundedDetail.charged());
        assertEquals(0, recommendations.analytics(jwt, date, date, scope).totals().spent());
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void recommendationObservationsUseKstScopeRetentionAndDistinctTransportSamples() {
        var admin = member(true);
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES (?,'ROLE_ADMIN')", admin.session.member());
        var jwt = decoder.decode(token(admin));
        long member = recommendationMember("GENERAL", "ACTIVE");
        var date = java.time.LocalDate.of(2024, 8, 14);
        long midnight = date.atStartOfDay(java.time.ZoneId.of("Asia/Seoul")).toEpochSecond();
        long retained = java.time.Instant.now().plusSeconds(3600).getEpochSecond();
        var empty = new Metrics(Cache.HIT, false, true, 4, java.util.Map.of(), null, List.of());
        UUID hit = recommendation(member, midnight, "SAKE", "COMPLETED", null, null, retained);
        UUID miss = recommendation(member, midnight + 1, "SAKE", "COMPLETED", null, null, retained);
        UUID old = recommendation(member, midnight + 2, "SAKE", "FAILED", null, null, null);
        UUID earlier = recommendation(member, midnight - 1, "SAKE", "COMPLETED", null, null, retained);
        observations.save(hit.toString(), empty);
        observations.save(earlier.toString(), empty);
        observations.save(miss.toString(), new Metrics(Cache.MISS, false, true, 12, java.util.Map.of(), null,
                List.of(new Attempt("fixture-model", 429, 2, false, false, null),
                        new Attempt("fixture-model", 200, 4, true, false, new Tokens(3, 2, 5, null, 1)))));
        observations.save(miss.toString(), empty);
        assertNull(recommendations.detail(jwt, old).observation());
        assertTrue(recommendations.detail(jwt, hit).observation().attempts().isEmpty());
        var scope = RecommendationAdminRead.Scope.GENERAL;
        var report = recommendations.analytics(jwt,date,date,scope).observation();
        assertEquals(2, report.coverage().observed());
        assertEquals(1, report.coverage().withoutCalls());
        assertEquals(1, report.coverage().reusedWithoutCalls());
        assertEquals(2, report.usage().attempts());
        assertEquals(1, report.usage().retries());
        assertEquals(1, report.usage().limited());
        assertEquals(1, report.usage().missingUsage());
        assertEquals(Long.valueOf(3), report.usage().inputTokens());
        assertNull(report.usage().cachedTokens());
        assertEquals(List.of(new RecommendationObservationRead.FailureCount("UNOBSERVED",1)),report.failures());
        assertEquals(List.of(new RecommendationObservationRead.UsageDay(date,2,2)),report.days());
        assertEquals("fixture-model",report.models().getFirst().model());
        assertEquals(2, report.latency().stream().filter(x -> x.metric().equals("PROVIDER")).findFirst().orElseThrow().samples());
        db.update("UPDATE RECOMMEND_OBSERVATION SET expires_at_epoch=1 WHERE request_id=?", miss.toString());
        assertNull(recommendations.detail(jwt, miss).observation());
        assertEquals(1,recommendations.analytics(jwt,date,date,scope).observation().coverage().observed());
        db.update("UPDATE MEMBER SET status='WITHDRAWN' WHERE no=?",member);
        assertEquals(0,recommendations.analytics(jwt,date,date,scope).observation().coverage().observed());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> recommendations.detail(jwt, hit)).getStatusCode().value());
    }

    private java.net.http.HttpResponse<String> recommendationHttp(String path, String bearer) throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + path));
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        if (path.endsWith("/search")) request.header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{}"));
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            return client.send(request.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        }
    }

    private long recommendationMember(String classification, String status) {
        String name = UUID.randomUUID().toString();
        db.update("INSERT INTO MEMBER(name,status,account_class) VALUES(?,?,?)", name, status, classification);
        return db.queryForObject("SELECT no FROM MEMBER WHERE name=?", Long.class, name);
    }

    private UUID recommendation(long member, long at, String kind, String status, String input, String snapshot, Long expiry) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO RECOMMEND_REQUEST (id,member_no,idempotency_key,payload_hash,kind,status,input_value,
                   result_snapshot,created_at_epoch,completed_at_epoch,expires_at_epoch)
                VALUES (?,?,UUID(),REPEAT('0',64),?,?,?,?,?,IF(?='COMPLETED',?+2,NULL),?)
                """, id.toString(), member, kind, status, input, snapshot, at, status, at, expiry);
        return id;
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
