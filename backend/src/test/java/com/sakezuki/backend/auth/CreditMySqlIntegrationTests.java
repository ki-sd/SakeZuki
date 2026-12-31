package com.sakezuki.backend.auth;

import com.sakezuki.backend.credit.*;
import com.sakezuki.backend.identity.*;
import com.sakezuki.backend.onboarding.VerifiedOnboardingAttempts;
import com.sakezuki.backend.recommend.CandidateRecommendationPolicy;
import com.sakezuki.backend.recommend.PairingFood;
import com.sakezuki.backend.recommend.dto.CandidateAssessment;
import com.sakezuki.backend.recommend.dto.CandidateFacts;
import com.sakezuki.backend.recommend.dto.SakeRecommendCandidate;
import com.sakezuki.backend.recommend.dto.SakeRecommendCondition;
import com.sakezuki.backend.recommend.dto.SakeRerankItem;
import com.sakezuki.backend.recommend.examples.PublicRecommendationExamples;
import com.sakezuki.backend.recommend.service.GeminiRecommendService;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("mysql-integration")
@EnabledIfEnvironmentVariable(named="AUTH_TEST_JDBC_URL", matches="jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={"spring.config.import=", "spring.ai.google.genai.api-key=test",
        "spring.security.oauth2.client.registration.google.client-id=test", "spring.security.oauth2.client.registration.google.client-secret=test",
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "identity.hash-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "identity.terms-version=test-v1", "identity.privacy-version=test-v1", "logging.level.com.zaxxer.hikari=INFO",
        "recommend.personalization.enabled=true",
        "logging.level.com.sakezuki.backend.recommend.service.CandidateRecommendationService=DEBUG"})
class CreditMySqlIntegrationTests {
    @DynamicPropertySource static void database(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url", ()->System.getenv("AUTH_TEST_JDBC_URL"));
        p.add("spring.datasource.username", ()->System.getenv("AUTH_TEST_DB_USER"));
        p.add("spring.datasource.password", ()->System.getenv("AUTH_TEST_DB_PASSWORD"));
    }
    @Autowired JdbcTemplate db;
    @Autowired IdentityTransactions verification;
    @Autowired IdentityService provider;
    @Autowired CreditTransactions transactions;
    @Autowired AuthProperties authPolicy;
    @Autowired CreditProperties creditPolicy;
    @Autowired CreditMapper mapper;
    @Autowired PaidRecommendationService paid;
    @Autowired CreditMaintenance maintenance;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired com.sakezuki.backend.security.jwt.JwtTokenProvider tokens;
    @Autowired com.sakezuki.backend.auth.service.RefreshTokenService sessions;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @Autowired PublicRecommendationExamples examples;
    @Autowired tools.jackson.databind.ObjectMapper json;
    @Autowired FixtureClock clock;
    @Autowired CatalogReadHook catalogReadHook;
    @MockitoBean GeminiRecommendService gemini;
    @MockitoSpyBean org.springframework.jdbc.core.simple.JdbcClient observationJdbc;
    @MockitoSpyBean CandidateRecommendationPolicy candidatePolicy;
    @Autowired com.sakezuki.backend.recommend.service.RecommendService recommend;
    @Autowired com.sakezuki.backend.recommend.mapper.RecommendMapper recommendMapper;
    @MockitoBean VerifiedOnboardingAttempts attempts;
    private static final CreditTransactions.Approval FREE = new CreditTransactions.Approval(CreditTransactions.FREE, 1);
    private static final CreditTransactions.Approval LEGACY = new CreditTransactions.Approval(CreditTransactions.LEGACY, 1);

    @TestConfiguration
    static class ClockConfig {
        @Bean @Primary FixtureClock fixtureClock() { return new FixtureClock(); }
        @Bean CatalogReadHook catalogReadHook() { return new CatalogReadHook(); }
    }

    @Intercepts(@Signature(type=Executor.class, method="query",
            args={MappedStatement.class,Object.class,RowBounds.class,ResultHandler.class}))
    static class CatalogReadHook implements Interceptor {
        final ThreadLocal<Runnable> after = new ThreadLocal<>();

        @Override public Object intercept(Invocation invocation) throws Throwable {
            var result=invocation.proceed();
            var statement=(MappedStatement) invocation.getArgs()[0];
            Runnable change=after.get();
            if (change!=null && (statement.getId().endsWith(".getCandidateFacts")
                    || statement.getId().endsWith(".getCandidateSnapshots"))) {
                after.remove();
                change.run();
            }
            return result;
        }
    }

    static class FixtureClock extends Clock {
        final AtomicReference<Instant> fixed = new AtomicReference<>();
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() {
            var value = fixed.get();
            return value == null ? Instant.now() : value;
        }
    }
    @AfterEach void resetClock() { clock.fixed.set(null); }
    Long member;
    @BeforeEach void fixture() { member = member(); }
    Long member() {
        String id=UUID.randomUUID().toString();
        db.update("INSERT INTO MEMBER(email,name,address1,phone) VALUES(?,?,?,?)",id+"@example.invalid","테스트","테스트",id.substring(0,20));
        Long no=db.queryForObject("SELECT no FROM MEMBER WHERE email=?",Long.class,id+"@example.invalid");
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?,'ROLE_USER')",no);
        return no;
    }
    void spendUntil(long balance) {
        while (mapper.balance(member) > balance) {
            var request = transactions.reserve(member, UUID.randomUUID().toString(), "fixture", "SAKE", "fixture").request();
            transactions.complete(member, request.id(), "{}");
        }
    }

    UUID eligibleOnboarding() {
        db.update("UPDATE MEMBER SET onboarding_signup=TRUE WHERE no=?", member);
        if (mapper.balance(member) == null) transactions.initializeOnboardingAccount(member);
        var example = examples.list().getBody().getFirst();
        long started = clock.instant().getEpochSecond() - 3600;
        db.update("""
                INSERT INTO MEMBER_ONBOARDING(member_no,display_name,taste,purpose,stage,version,
                    experience_id,example_slug,example_kind,example_version,started_epoch,completed_epoch)
                VALUES (?,'테스트','NONE','UNSURE','VERIFICATION_PENDING',4,?,?,?,?,?,?)
                """, member, UUID.randomUUID().toString(), example.slug(), example.kind(), examples.version(example),
                started, started + 1);
        db.update("INSERT INTO MEMBER_VERIFICATION VALUES(?,'test-v1','test-v1',?,NULL,FALSE)",
                member, started);
        UUID attempt = UUID.randomUUID();
        db.update("INSERT INTO IDENTITY_CHALLENGE VALUES(?,?,?,?,FALSE)", attempt.toString(), member,
                "synthetic-onboarding:" + attempt, clock.instant().plusSeconds(600).getEpochSecond());
        when(attempts.consume(member, attempt, 4)).thenAnswer(invocation ->
                db.update("UPDATE IDENTITY_CHALLENGE SET consumed=TRUE WHERE id=? AND member_no=? AND NOT consumed",
                        attempt.toString(), member) == 1);
        return attempt;
    }

    private CreditMapper.Request reserve(CreditTransactions.Approval approval) {
        return transactions.reserve(member, UUID.randomUUID().toString(), "test-hash", "SAKE", "test", approval).request();
    }

    private long addGrant(String source, String ref, long amount, Long expires) {
        boolean free = expires != null;
        long now = clock.instant().getEpochSecond();
        new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            db.update("""
                    INSERT INTO CREDIT_GRANT(member_no,source,policy_version,reference_id,issued_amount,remaining,
                        issued_at_epoch,expires_at_epoch,daily_limited) VALUES(?,?,'test',?,?,?,?,?,?)
                    """, member, source, ref, amount, amount, now, expires, free);
            db.update("UPDATE CREDIT_ACCOUNT SET balance=balance+? WHERE member_no=?", amount, member);
            db.update("""
                    INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch,credit_grant_id)
                    SELECT a.member_no,?,'GRANT',?,a.balance,?,g.id FROM CREDIT_ACCOUNT a JOIN CREDIT_GRANT g
                        ON g.member_no=a.member_no AND g.reference_id=? WHERE a.member_no=?
                    """, ref, amount, now, ref, member);
        });
        return db.queryForObject("SELECT id FROM CREDIT_GRANT WHERE member_no=? AND reference_id=?", Long.class, member, ref);
    }

    @Test void onboardingConsumesAttemptAndGrantsOnceAcrossConcurrentRetries() throws Exception {
        var issued = Instant.parse("2028-01-05T00:00:00Z");
        clock.fixed.set(issued);
        UUID attempt = eligibleOnboarding();
        assertTrue(transactions.summary(member).grantPending());
        assertThrows(ResponseStatusException.class, () -> transactions.grantInitial(member));
        assertThrows(ResponseStatusException.class, () -> transactions.completeOnboarding(member, 3, attempt));
        assertThrows(ResponseStatusException.class, () -> transactions.completeOnboarding(member, 4, UUID.randomUUID()));
        CountDownLatch go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<CreditSummary> completion = () -> { go.await(); return transactions.completeOnboarding(member, 4, attempt); };
            var first = pool.submit(completion);
            var retry = pool.submit(completion);
            go.countDown();
            assertEquals(first.get(10, TimeUnit.SECONDS), retry.get(10, TimeUnit.SECONDS));
        }
        var credits = transactions.summary(member);
        assertEquals(10, credits.balance());
        assertEquals(3, credits.availableBalance());
        assertEquals(issued.plusSeconds(14 * 86400).getEpochSecond(), credits.freeExpiresAtEpoch());
        assertEquals(List.of(CreditTransactions.FREE), credits.eligibleCategories());
        assertFalse(credits.grantPending());
        assertEquals(1, mapper.entries(member, 0).size());
        assertEquals("COMPLETE", db.queryForObject("SELECT stage FROM MEMBER_ONBOARDING WHERE member_no=?", String.class, member));
        assertTrue(db.queryForObject("SELECT consumed FROM IDENTITY_CHALLENGE WHERE id=?", Boolean.class, attempt.toString()));
        org.mockito.Mockito.verify(attempts, times(1)).consume(member, attempt, 4);
        assertEquals(400, http("/api/user/onboarding/complete", member, null, "{}").statusCode());
        var replay = http("/api/user/onboarding/complete", member, null,
                "{\"version\":4,\"attemptId\":\"" + attempt + "\"}");
        assertEquals(200, replay.statusCode());
        assertEquals(10L, new tools.jackson.databind.ObjectMapper().readTree(replay.body()).path("balance").asLong());
        assertEquals(1, mapper.entries(member, 0).size());
    }

    @Test void completionRollsBackConsumedAttemptOnReconciliationFailureAndBlocksChangedExamples() {
        UUID attempt = eligibleOnboarding();
        String digest = db.queryForObject("SELECT example_version FROM MEMBER_ONBOARDING WHERE member_no=?", String.class, member);
        db.update("UPDATE MEMBER_ONBOARDING SET example_version=REPEAT('0',64) WHERE member_no=?", member);
        assertThrows(ResponseStatusException.class, () -> transactions.completeOnboarding(member, 4, attempt));
        verifyNoInteractions(attempts);
        db.update("UPDATE MEMBER_ONBOARDING SET example_version=? WHERE member_no=?", digest, member);
        db.update("UPDATE CREDIT_ACCOUNT SET balance=1 WHERE member_no=?", member);
        assertEquals(503, assertThrows(ResponseStatusException.class,
                () -> transactions.completeOnboarding(member, 4, attempt)).getStatusCode().value());
        assertFalse(db.queryForObject("SELECT consumed FROM IDENTITY_CHALLENGE WHERE id=?", Boolean.class, attempt.toString()));
        assertEquals("VERIFICATION_PENDING", db.queryForObject("SELECT stage FROM MEMBER_ONBOARDING WHERE member_no=?", String.class, member));
        assertTrue(mapper.entries(member, 0).isEmpty());
        db.update("UPDATE CREDIT_ACCOUNT SET balance=0 WHERE member_no=?", member);
        assertEquals(10, transactions.completeOnboarding(member, 4, attempt).balance());
    }

    @Test void spentInitialLedgerPreventsAnyOnboardingRegrant() {
        transactions.grantInitial(member);
        spendUntil(0);
        UUID attempt = eligibleOnboarding();
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> transactions.completeOnboarding(member, 4, attempt)).getStatusCode().value());
        verifyNoInteractions(attempts);
        assertEquals(0, transactions.summary(member).balance());
        assertTrue(transactions.summary(member).grantPending());
    }

    @Test void requestInsertFailureRollsBackGrantAndDailyUsage() {
        clock.fixed.set(Instant.parse("2028-01-10T00:00:00Z"));
        transactions.completeOnboarding(member, 4, eligibleOnboarding());
        String key = UUID.randomUUID().toString();
        assertThrows(org.springframework.dao.DataAccessException.class, () -> transactions.reserve(
                member, key, "test-hash", "SAKE", "a".repeat(201), FREE));
        assertNull(mapper.byKey(member, key));
        var summary = transactions.summary(member);
        assertEquals(10, summary.balance());
        assertEquals(0, summary.freeUsedToday());
        assertEquals(1, mapper.entries(member, 0).size());
    }

    @Test void capIsSharedAcrossGrantsAndFixedUntilKoreanMidnight() throws Exception {
        var beforeMidnight = Instant.parse("2028-02-10T14:59:59Z");
        clock.fixed.set(beforeMidnight);
        transactions.completeOnboarding(member, 4, eligibleOnboarding());
        long soonest = addGrant(CreditTransactions.FREE, "earlier", 1, beforeMidnight.plusSeconds(5000).getEpochSecond());
        long tied = addGrant(CreditTransactions.FREE, "tied", 1, beforeMidnight.plusSeconds(5000).getEpochSecond());
        addGrant(CreditTransactions.LEGACY, "legacy", 2, null);
        var first = reserve(FREE);
        assertEquals(soonest, first.creditGrantId());
        assertEquals(tied, reserve(FREE).creditGrantId());
        assertEquals(LocalDate.parse("2028-02-10"), first.creditServiceDate());
        creditPolicy.setOnboardingDailyLimit(4);
        try {
            reserve(FREE);
            int before = mapper.entries(member, 0).size();
            var denial = assertThrows(CreditApprovalChanged.class, () -> reserve(FREE));
            assertEquals(3, denial.getCredits().freeDailyLimit());
            assertEquals(0, denial.getCredits().freeRemainingToday());
            assertEquals(List.of(CreditTransactions.LEGACY), denial.getCredits().eligibleCategories());
            assertEquals(before, mapper.entries(member, 0).size());
            assertThrows(CreditApprovalChanged.class, () -> paid.recommend(member, UUID.randomUUID().toString(),
                    "SAKE", "must-not-generate", null, FREE));
            verifyNoInteractions(gemini);
            assertNull(reserve(LEGACY).creditServiceDate());
            clock.fixed.set(beforeMidnight.plusSeconds(1));
            assertEquals(4, transactions.summary(member).freeDailyLimit());
            assertEquals(LocalDate.parse("2028-02-11"), reserve(FREE).creditServiceDate());
            assertFalse(transactions.reserve(member, first.idempotencyKey(), "test-hash", "SAKE", "test", FREE).owner());
            assertThrows(ResponseStatusException.class, () -> transactions.reserve(member, first.idempotencyKey(),
                    "test-hash", "SAKE", "test", LEGACY));
            transactions.refund(member, first.id(), false);
            transactions.refund(member, first.id(), false);
            assertEquals(1, transactions.summary(member).freeUsedToday());
            assertEquals(2, db.queryForObject("SELECT used FROM CREDIT_DAILY_USAGE WHERE member_no=? AND service_date='2028-02-10'",
                    Integer.class, member));
        } finally {
            creditPolicy.setOnboardingDailyLimit(3);
        }
    }

    @Test void expiryExcludesPendingUnitsAndAllowsCompletionOrImmediateExpiryOnRefund() throws Exception {
        var issued = Instant.parse("2028-03-01T00:00:00Z");
        clock.fixed.set(issued);
        transactions.completeOnboarding(member, 4, eligibleOnboarding());
        var expires = issued.plusSeconds(14 * 86400);
        clock.fixed.set(expires.minusSeconds(1));
        var succeeds = reserve(FREE);
        var fails = reserve(FREE);
        assertEquals(8, transactions.summary(member).onboardingFreeBalance());
        clock.fixed.set(expires);
        assertEquals(0, transactions.summary(member).availableBalance());
        assertTrue(transactions.summary(member).hasExpiredGrant());
        assertThrows(CreditApprovalChanged.class, () -> reserve(FREE));
        try (var pool = Executors.newFixedThreadPool(3)) {
            var results = List.of(
                    pool.submit(() -> transactions.expire(member, succeeds.creditGrantId())),
                    pool.submit(() -> transactions.expire(member, succeeds.creditGrantId())),
                    pool.submit(() -> transactions.refund(member, fails.id(), false)));
            for (var result : results) result.get(10, TimeUnit.SECONDS);
        }
        transactions.complete(member, succeeds.id(), "{}");
        assertThrows(ResponseStatusException.class, () -> transactions.complete(member, fails.id(), "{}"));
        assertEquals(0, transactions.summary(member).balance());
        assertTrue(transactions.summary(member).hasExpiredGrant());
        assertEquals(List.of(-8L, -1L), mapper.entries(member, 0).stream().filter(e -> e.kind().equals("EXPIRE"))
                .map(CreditMapper.Entry::delta).sorted().toList());
        assertEquals(1, db.queryForObject("SELECT SUM(used) FROM CREDIT_DAILY_USAGE WHERE member_no=?", Integer.class, member));
    }

    @Test void usedUpGrantDoesNotShowExpiryUntilAnExpiredReservationIsRefunded() throws Exception {
        var issued = Instant.parse("2028-03-01T00:00:00Z");
        clock.fixed.set(issued);
        transactions.completeOnboarding(member, 4, eligibleOnboarding());
        CreditMapper.Request last = null;
        for (int index = 0; index < 10; index++) {
            clock.fixed.set(issued.plusSeconds((index / 3) * 86400L));
            var reservation = reserve(FREE);
            if (index < 9) transactions.complete(member, reservation.id(), "{}");
            else last = reservation;
        }
        clock.fixed.set(issued.plusSeconds(14 * 86400L));
        assertFalse(transactions.summary(member).hasExpiredGrant());
        transactions.expire(member, last.creditGrantId());
        assertFalse(transactions.summary(member).hasExpiredGrant());
        transactions.refund(member, last.id(), false);
        assertTrue(transactions.summary(member).hasExpiredGrant());
        assertEquals(0, transactions.summary(member).balance());
    }

    @Test void finalDailySlotAllowsOneConcurrentRequestAndIgnoresInvalidCost() throws Exception {
        clock.fixed.set(Instant.parse("2028-04-01T00:00:00Z"));
        transactions.completeOnboarding(member, 4, eligibleOnboarding());
        reserve(FREE);
        reserve(FREE);
        assertThrows(CreditApprovalChanged.class,
                () -> reserve(new CreditTransactions.Approval(CreditTransactions.FREE, 2)));
        try (var pool = Executors.newFixedThreadPool(4)) {
            CountDownLatch go = new CountDownLatch(1);
            var futures = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 4; i++) futures.add(pool.submit(() -> {
                go.await();
                try { reserve(FREE); return true; }
                catch (CreditApprovalChanged denial) { return false; }
            }));
            go.countDown();
            int accepted = 0;
            for (var future : futures) if (future.get(10, TimeUnit.SECONDS)) accepted++;
            assertEquals(1, accepted);
        }
        assertEquals(3, transactions.summary(member).freeUsedToday());
        assertEquals(7, mapper.balance(member));
    }

    String verify(Long member, String subject) {
        verification.consent(member,"test-v1","test-v1");
        String id=UUID.randomUUID().toString();
        db.update("INSERT INTO IDENTITY_CHALLENGE VALUES(?,?,?,?,FALSE)",id,member,id,Instant.now().plusSeconds(600).getEpochSecond());
        verification.finish(member,id,new IdentityProvider.Verified(id,"same-service",subject,true,Instant.now()));
        return id;
    }
    @Test void missingProviderNeverVerifiesAndDoesNotGrantCredits() {
        assertFalse(provider.available());
        assertEquals(503,assertThrows(ResponseStatusException.class,()->provider.start(member,"test-v1","test-v1")).getStatusCode().value());
        assertNull(mapper.balance(member));
    }
    @Test void signupGrantIsNotDuplicatedByLaterIdentityVerification() {
        transactions.grantInitial(member);
        transactions.grantInitial(member);
        verify(member, UUID.randomUUID().toString());
        assertTrue(mapper.verified(member));
        assertEquals(10, mapper.balance(member));
        assertEquals(1, mapper.entries(member, 0).size());
    }

    @Test void operatorExemptionUsesAuthenticatedLifecycleAndKeepsGenerationBudget() throws Exception {
        Long other = member();
        verify(other, UUID.randomUUID().toString());
        String food = "operator-" + UUID.randomUUID();
        for (Long sake : db.queryForList("SELECT no FROM SAKE ORDER BY no LIMIT 3", Long.class))
            db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES(?,?,?)", food, sake, "fixture");
        String body = "{\"food\":\"" + food + "\"}";
        String binding = db.queryForObject("SELECT SHA2(lifecycle_id,256) FROM MEMBER WHERE no=?", String.class, member);
        String previous = authPolicy.getOperatorAccountHash();
        int limit = creditPolicy.getDailyGenerationLimit();
        try {
            authPolicy.setOperatorAccountHash(binding);
            UUID attempt = eligibleOnboarding();
            assertThrows(ResponseStatusException.class, () -> reserve(null));
            transactions.completeOnboarding(member, 4, attempt);
            assertTrue(json.readTree(http("/api/user/account", member, null, null).body()).get("creditExempt").asBoolean());
            assertEquals(401, http("/api/recommend/sake", null, UUID.randomUUID().toString(), body).statusCode());
            String key = UUID.randomUUID().toString();
            assertEquals(200, http("/api/recommend/sake?creditExempt=true", other, key, body).statusCode());
            assertEquals(9, mapper.balance(other));
            for (int i = 0; i < 4; i++)
                assertEquals(200, http("/api/recommend/sake", member, UUID.randomUUID().toString(), body).statusCode());
            assertEquals(10, mapper.balance(member));
            assertEquals(0, transactions.summary(member).freeUsedToday());
            assertEquals(1, mapper.entries(member, 0).size());

            creditPolicy.setDailyGenerationLimit(0);
            String missing = "{\"food\":\"uncached-" + UUID.randomUUID() + "\"}";
            assertEquals(429, http("/api/recommend/sake", member, key, missing).statusCode());
            assertEquals("FAILED", mapper.byKey(member, key).status());
            verifyNoInteractions(gemini);

            // 설정 교체 직전의 무료 예약과 교체 직후의 유료 예약을 각각 원래 조건대로 복구한다.
            var free = reserve(null);
            authPolicy.setOperatorAccountHash("");
            transactions.refund(member, free.id(), false);
            var charged = reserve(FREE);
            assertEquals(9, mapper.balance(member));
            authPolicy.setOperatorAccountHash(binding);
            transactions.refund(member, charged.id(), false);
            assertEquals(10, mapper.balance(member));
            assertEquals(0, transactions.summary(member).freeUsedToday());
        } finally {
            authPolicy.setOperatorAccountHash(previous);
            creditPolicy.setDailyGenerationLimit(limit);
        }
    }

    @Test void demoRecommendationReplaysWithoutCreditsAndCannotBeReadByAnotherDemo() throws Exception {
        long other = member();
        db.update("UPDATE MEMBER SET demo_expires_at_epoch=? WHERE no IN (?,?)",
                Instant.now().plusSeconds(3600).getEpochSecond(), member, other);
        String food = "demo-" + UUID.randomUUID();
        for (Long sake : db.queryForList("SELECT no FROM SAKE ORDER BY no LIMIT 3", Long.class))
            db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES(?,?,?)", food, sake, "fixture");
        String key = UUID.randomUUID().toString();
        String body = "{\"food\":\"" + food + "\"}";
        authPolicy.setDemoLoginEnabled(true);
        try {
            var result = http("/api/recommend/sake", member, key, body);
            assertEquals(200, result.statusCode());
            assertEquals(result.body(), http("/api/recommend/sake", member, key, body).body());
            String id = mapper.byKey(member, key).id();
            assertEquals(200, http("/api/user/recommendations/" + id, member, null, null).statusCode());
            assertEquals(404, http("/api/user/recommendations/" + id, other, null, null).statusCode());
            assertNull(mapper.balance(member));
            assertTrue(mapper.entries(member, 0).isEmpty());
            assertEquals(403, http("/api/user/verification/start", member, null, "{}").statusCode());
            int limit = creditPolicy.getDailyGenerationLimit();
            try {
                creditPolicy.setDailyGenerationLimit(0);
                String uncached = "{\"food\":\"uncached-demo-" + UUID.randomUUID() + "\"}";
                for (Long demo : List.of(member, other)) {
                    assertEquals(429, http("/api/recommend/sake", demo, UUID.randomUUID().toString(), uncached).statusCode());
                    assertTrue(mapper.entries(demo, 0).isEmpty());
                }
                verifyNoInteractions(gemini);
            } finally {
                creditPolicy.setDailyGenerationLimit(limit);
            }
        } finally {
            authPolicy.setDemoLoginEnabled(false);
        }
    }

    @Test void samePersonCannotGrantAcrossAccountsAndConflictRollsBack() {
        String subject=UUID.randomUUID().toString(); verify(member,subject);
        Long other=member();
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->verify(other,subject));
        assertNull(mapper.balance(other)); assertFalse(mapper.verified(other));
        assertEquals(10,mapper.balance(member));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=?",Integer.class,member));
    }
    @Test void expiredWrongOwnerAndUnderageProofsNeverGrant() {
        verification.consent(member,"test-v1","test-v1");
        String id=UUID.randomUUID().toString();
        db.update("INSERT INTO IDENTITY_CHALLENGE VALUES(?,?,?,?,FALSE)",id,member,id,Instant.now().plusSeconds(600).getEpochSecond());
        var underage=new IdentityProvider.Verified(id,"test",UUID.randomUUID().toString(),false,Instant.now());
        assertEquals(403,assertThrows(ResponseStatusException.class,()->verification.finish(member,id,underage)).getStatusCode().value());
        assertThrows(ResponseStatusException.class,()->verification.finish(member(),id,underage));
        db.update("UPDATE IDENTITY_CHALLENGE SET expires_at_epoch=0 WHERE id=?",id);
        assertThrows(ResponseStatusException.class,()->verification.finish(member,id,underage));
        assertNull(mapper.balance(member));
    }
    @Test void concurrentLastCreditCannotOverspendAndRetriesAreIdempotent() throws Exception {
        verify(member,UUID.randomUUID().toString()); spendUntil(1);
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(8)) {
            var futures=new ArrayList<Future<CreditTransactions.Reservation>>();
            for(int i=0;i<8;i++) futures.add(pool.submit(()->{start.await();try{return transactions.reserve(member,UUID.randomUUID().toString(),"x","SAKE","test");}catch(ResponseStatusException e){assertEquals(402,e.getStatusCode().value());return null;}}));
            start.countDown();
            var successes=new ArrayList<CreditTransactions.Reservation>();
            for(var future:futures){var value=future.get(15,TimeUnit.SECONDS);if(value!=null)successes.add(value);}
            assertEquals(1,successes.size()); assertEquals(0,mapper.balance(member));
            var winner=successes.getFirst().request();
            assertFalse(transactions.reserve(member,winner.idempotencyKey(),"x","SAKE","test").owner());
            assertThrows(ResponseStatusException.class,()->transactions.reserve(member,winner.idempotencyKey(),"changed","SAKE","other"));
        }
    }
    @Test void completionAndRefundRaceHasExactlyOneTerminalOutcome() throws Exception {
        verify(member,UUID.randomUUID().toString());
        var request=transactions.reserve(member,UUID.randomUUID().toString(),"x","SAKE","test").request();
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var completed=pool.submit(()->{start.await();try{transactions.complete(member,request.id(),"{\"food\":\"snapshot\"}");}catch(ResponseStatusException ignored){}return null;});
            var refunded=pool.submit(()->{start.await();transactions.refund(member,request.id(),false);return null;});
            start.countDown();completed.get(15,TimeUnit.SECONDS);refunded.get(15,TimeUnit.SECONDS);
        }
        var finalRequest=mapper.byId(member,request.id());
        assertTrue(Set.of("COMPLETED","FAILED").contains(finalRequest.status()));
        assertEquals("COMPLETED".equals(finalRequest.status())?9:10,mapper.balance(member));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=? AND reference_id=? AND kind IN ('REFUND','COMMIT')",Integer.class,member,request.id()));
    }
    @Test void failureAndRestartRecoveryRefundOnlyOnceAndLateCompletionFails() {
        verify(member,UUID.randomUUID().toString());
        var request=transactions.reserve(member,UUID.randomUUID().toString(),"x","SAKE","test").request();
        db.update("UPDATE RECOMMEND_REQUEST SET created_at_epoch=0 WHERE id=?",request.id());
        maintenance.recover();maintenance.recover();
        assertEquals(10,mapper.balance(member));
        assertEquals("TIMED_OUT",mapper.byId(member,request.id()).status());
        assertThrows(ResponseStatusException.class,()->transactions.complete(member,request.id(),"{}"));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=? AND kind='REFUND'",Integer.class,member));
    }
    @Test void cachedRecommendationChargesOnceSnapshotsAndSurvivesCacheChange() {
        verify(member,UUID.randomUUID().toString());
        String food="snapshot-"+UUID.randomUUID();
        var sakes=db.queryForList("SELECT no FROM SAKE ORDER BY no LIMIT 3",Long.class);
        for(Long sake:sakes)db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES(?,?,?)",food,sake,"original");
        String key=UUID.randomUUID().toString();
        String result=paid.recommend(member,key,"SAKE",food,null);
        assertEquals(9,mapper.balance(member));
        db.update("UPDATE RECOMMEND_SAKE SET reason='changed' WHERE food=?",food);
        assertEquals(result,paid.recommend(member,key,"SAKE",food,null));
        assertTrue(result.contains("original")); assertFalse(result.contains("changed"));
        verifyNoInteractions(gemini);
        var request=mapper.byKey(member,key);
        assertNull(mapper.byId(member(),request.id()));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM RECOMMEND_OBSERVATION WHERE request_id=? "
                + "AND JSON_LENGTH(metrics,'$.attempts')=0 AND metrics->>'$.legacyReuse'='true'", Integer.class, request.id()));
        assertEquals(1,mapper.history(member,Instant.now().getEpochSecond(),0).size());
        db.update("UPDATE RECOMMEND_REQUEST SET expires_at_epoch=0 WHERE id=?",request.id());
        assertEquals(410,assertThrows(ResponseStatusException.class,()->paid.recommend(member,key,"SAKE",food,null)).getStatusCode().value());
        maintenance.recover(); assertNull(mapper.byId(member,request.id()).resultSnapshot());
        assertEquals(3,mapper.entries(member,0).size());
    }
    @Test void observationInsertFailureLeavesRecommendationAndRefundIntact() {
        verify(member, UUID.randomUUID().toString());
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic observation failure"))
                .when(observationJdbc).sql(startsWith("INSERT INTO RECOMMEND_OBSERVATION("));
        String food = "observation-" + UUID.randomUUID();
        for (Long sake : db.queryForList("SELECT no FROM SAKE ORDER BY no LIMIT 3",Long.class))
            db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES(?,?,?)",food,sake,"fixture");
        String key = UUID.randomUUID().toString();
        String snapshot = paid.recommend(member,key,"SAKE",food,null);
        assertEquals(snapshot,paid.recommend(member,key,"SAKE",food,null));
        assertEquals(9,mapper.balance(member));
        assertEquals("COMPLETED",mapper.byKey(member,key).status());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM RECOMMEND_OBSERVATION WHERE request_id=?",
                Integer.class,mapper.byKey(member,key).id()));

        when(gemini.analyzeFood(anyString())).thenThrow(new IllegalStateException("synthetic model failure"));
        String failedKey = UUID.randomUUID().toString();
        assertThrows(IllegalStateException.class,()->paid.recommend(member,failedKey,"SAKE",food+"-missing",null));
        assertEquals("FAILED",mapper.byKey(member,failedKey).status());
        assertEquals(9,mapper.balance(member));
    }

    @Test void generationFailureRefundsAndFailedKeyNeverChargesAgain() {
        verify(member,UUID.randomUUID().toString());
        when(gemini.analyzeFood(anyString())).thenThrow(new IllegalStateException("external failure"));
        String key=UUID.randomUUID().toString();String food="failure-"+UUID.randomUUID();
        assertThrows(IllegalStateException.class,()->paid.recommend(member,key,"SAKE",food,null));
        assertEquals(10,mapper.balance(member));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->paid.recommend(member,key,"SAKE",food,null)).getStatusCode().value());
        assertEquals(10,mapper.balance(member));
    }

    @Test void personalizedOrderUsesReservedConsentAndSharesGenerationWithoutSharingHistory() throws Exception {
        long other = member();
        verify(member, UUID.randomUUID().toString());
        verify(other, UUID.randomUUID().toString());
        String food = "personalization-" + UUID.randomUUID();
        var sakes = List.of(tasteFixture(food, 0, 0, 15), tasteFixture(food, 1, 7, 16), tasteFixture(food, 2, -6, 14));
        saveTaste(member, 0, "SWEET", true);
        saveTaste(other, 0, "SWEET", true);
        assertEquals(10, mapper.balance(member));
        verifyNoInteractions(gemini);

        var condition = new SakeRecommendCondition(List.of(food), null, null, null, null, null, null, "fixture");
        when(gemini.analyzeFood(food)).thenAnswer(call -> {
            // Preference writes can finish while the mock provider runs. The reserved choice stays fixed.
            saveTaste(member, 1, "SWEET", false);
            return condition;
        });
        when(gemini.rerankSake(eq(food), eq(condition), anyList())).thenAnswer(call -> {
            List<SakeRecommendCandidate> candidates = call.getArgument(2);
            assertEquals(sakes, candidates.stream().limit(3).map(SakeRecommendCandidate::getNo).toList());
            return sakes.stream().map(no -> new SakeRerankItem(no, "fixture")).toList();
        });

        String key = UUID.randomUUID().toString();
        String personalized = paid.recommend(member, key, "SAKE", " " + food + " ", null);
        assertEquals(List.of(sakes.get(0), sakes.get(2), sakes.get(1)), recommendationIds(personalized));
        assertTrue(json.readTree(personalized).path("personalized").asBoolean());
        assertEquals(9, mapper.balance(member));
        assertEquals(personalized, paid.recommend(member, key, "SAKE", food, null));
        assertEquals(9, mapper.balance(member));
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> paid.recommend(member, key, "SAKE", "different input", null)).getStatusCode().value());

        assertEquals(personalized, paid.recommend(other, UUID.randomUUID().toString(), "SAKE", food, null));
        assertEquals(9, mapper.balance(other));
        String history = mapper.byKey(member, key).id();
        assertEquals(404, http("/api/user/recommendations/" + history, other, null, null).statusCode());
        assertEquals(personalized, http("/api/user/recommendations/" + history, member, null, null).body());

        String disabled = paid.recommend(member, UUID.randomUUID().toString(), "SAKE", food, null);
        assertEquals(sakes, recommendationIds(disabled));
        assertFalse(json.readTree(disabled).has("personalized"));
        assertEquals(8, mapper.balance(member));
        var tasteCodes = List.of("DRY", "NONE", "UNSURE", "UMAMI");
        for (int i = 0; i < tasteCodes.size(); i++) {
            saveTaste(other, i + 1, tasteCodes.get(i), true);
            assertEquals(disabled, paid.recommend(other, UUID.randomUUID().toString(), "SAKE", food, null));
        }
        long unconfigured = member();
        verify(unconfigured, UUID.randomUUID().toString());
        assertEquals(disabled, paid.recommend(unconfigured, UUID.randomUUID().toString(), "SAKE", food, null));
        assertEquals(personalized, paid.recommend(member, key, "SAKE", food, null));
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM RECOMMEND_SAKE WHERE food=?", Integer.class, food));
        org.mockito.Mockito.verify(gemini).analyzeFood(food);
        org.mockito.Mockito.verify(gemini).rerankSake(eq(food), eq(condition), anyList());
        verifyNoMoreInteractions(gemini);
    }

    @Test void candidateCacheSharesEvaluationAndPreservesPaidSnapshotsAcrossRefresh() throws Exception {
        long other=member();
        verify(member,UUID.randomUUID().toString());
        verify(other,UUID.randomUUID().toString());
        saveTaste(member,0,"SWEET",true);
        String legacyKey=UUID.randomUUID().toString();
        var history=transactions.reserve(other,legacyKey,
                com.sakezuki.backend.recommend.RecommendationCondition.of("SAKE","legacy fixture",null).hash(),
                "SAKE","legacy fixture").request();
        transactions.complete(other,history.id(),"{\"recommendations\":[]}");

        doReturn(true).when(candidatePolicy).enabled();
        assertEquals("{\"recommendations\":[]}",paid.recommend(other,legacyKey,"SAKE","legacy fixture",null));
        String invalidKey=UUID.randomUUID().toString();
        assertEquals(400,assertThrows(ResponseStatusException.class,()->paid.recommend(other,invalidKey,
                "SAKE","야키토리 소금 개인 연락처",null)).getStatusCode().value());
        assertNull(mapper.byKey(other,invalidKey));
        String paddedKey=UUID.randomUUID().toString();
        assertEquals(400,assertThrows(ResponseStatusException.class,()->paid.recommend(other,paddedKey,
                "SAKE","\t야키토리 소금",null)).getStatusCode().value());
        assertNull(mapper.byKey(other,paddedKey));
        assertEquals(9,mapper.balance(other));
        verifyNoInteractions(gemini);

        var noConditions=recommendMapper.getSakeRecommendCandidates(new SakeRecommendCondition());
        var lowNumbers=db.queryForList("""
                SELECT s.no FROM SAKE s JOIN SAKE_RECOMMEND_PROFILE p ON p.sake_no=s.no
                JOIN BREWERY b ON b.no=s.brewery_no ORDER BY s.no LIMIT 40
                """,Long.class);
        assertEquals(lowNumbers,noConditions.stream().map(SakeRecommendCandidate::getNo).toList());
        var emptyFacts=recommendMapper.getCandidateFacts(lowNumbers);
        System.out.printf("빈 조건 후보 번호 %d~%d, 양조장 최대 %d, 특정명칭 최대 %d, 취향 범위 유효 %d/%d%n",
                lowNumbers.getFirst(),lowNumbers.getLast(),largestGroup(noConditions.stream().map(SakeRecommendCandidate::getBreweryNameKo).toList()),
                largestGroup(noConditions.stream().map(SakeRecommendCandidate::getSakeType).toList()),
                emptyFacts.stream().filter(row->row.has(CandidateFacts.Evidence.METER)&&row.has(CandidateFacts.Evidence.ACIDITY)).count(),emptyFacts.size());
        var ids=List.of(candidateFixture(0,0),candidateFixture(1,-6),candidateFixture(2,0),candidateFixture(3,-7));
        var condition=assessmentCondition();
        var selected=List.of(rated(ids.get(0),1),rated(ids.get(1),2),rated(ids.get(2),3),rated(ids.get(3),4));
        when(gemini.analyzeFood("야키토리 소금")).thenReturn(condition);
        when(gemini.assessCandidates(eq(PairingFood.parse("야키토리 소금")),anyList())).thenAnswer(call->{
            List<CandidateFacts> offered=call.getArgument(1);
            assertEquals(40,offered.size());
            assertTrue(offered.stream().map(CandidateFacts::sakeNo).toList().containsAll(ids));
            if (offered.stream().anyMatch(row->row.sakeNo()==ids.get(1) && !row.has(CandidateFacts.Evidence.ACIDITY))
                    && offered.stream().anyMatch(row->row.sakeNo()==ids.get(3) && !row.has(CandidateFacts.Evidence.ACIDITY)))
                return List.of(rated(ids.get(0),1),rated(ids.get(2),2),
                        new CandidateAssessment(ids.get(1),CandidateAssessment.Grade.STRONG,3,
                                CandidateAssessment.Reason.SALT,List.of(CandidateFacts.Evidence.STYLE)));
            return selected;
        });
        long missStarted=System.nanoTime();
        String key=UUID.randomUUID().toString();
        String snapshot=paid.recommend(member,key,"SAKE","야키토리 소금",null);
        long miss=System.nanoTime()-missStarted;
        assertEquals(List.of(ids.get(1),ids.get(0),ids.get(3)),recommendationIds(snapshot));
        assertTrue(json.readTree(snapshot).path("personalized").asBoolean());
        String warmKey=UUID.randomUUID().toString();
        String shared=paid.recommend(other,warmKey,"SAKE","소금으로 구운 닭꼬치",null);
        assertEquals("MISS", db.queryForObject("SELECT metrics->>'$.cache' FROM RECOMMEND_OBSERVATION WHERE request_id=?",
                String.class, mapper.byKey(member,key).id()));
        assertEquals("HIT", db.queryForObject("SELECT metrics->>'$.cache' FROM RECOMMEND_OBSERVATION WHERE request_id=? "
                + "AND JSON_LENGTH(metrics,'$.attempts')=0", String.class, mapper.byKey(other,warmKey).id()));
        assertEquals(ids.subList(0,3),recommendationIds(shared));
        assertFalse(json.readTree(shared).has("personalized"));
        String commonPayload=db.queryForObject("SELECT payload FROM RECOMMEND_CANDIDATE_EVALUATION WHERE food_label='야키토리 소금'",
                String.class);
        assertFalse(commonPayload.contains("fixture raw"));
        System.out.printf("후보 평가 JSON %d bytes, 모의 HIT 추가 생성 0회%n",
                commonPayload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        org.mockito.Mockito.verify(gemini).analyzeFood("야키토리 소금");
        org.mockito.Mockito.verify(gemini).assessCandidates(any(),anyList());
        assertEquals(8,mapper.balance(other));
        assertEquals(9,mapper.balance(member));

        var hitTimes=new long[30];
        var factTimes=new long[30];
        for (int i=0;i<hitTimes.length;i++) {
            long hitStarted=System.nanoTime();
            recommend.sakeRecommendList("야키토리 소금");
            hitTimes[i]=System.nanoTime()-hitStarted;
            long factsStarted=System.nanoTime();
            recommendMapper.getCandidateFacts(ids);
            factTimes[i]=System.nanoTime()-factsStarted;
        }
        System.out.printf("추천 모의 MISS(유료) %.2fms, HIT(엔진) %s, 근거 조회 %s%n",
                miss/1e6,percentiles(hitTimes),percentiles(factTimes));
        verifyNoMoreInteractions(gemini);

        db.update("UPDATE SAKE_RECOMMEND_PROFILE SET acidity_min=NULL WHERE sake_no=?",ids.get(3));
        assertEquals(ids.subList(0,3),recommendationIds(paid.recommend(other,UUID.randomUUID().toString(),"SAKE","야키토리 소금",null)));
        verifyNoMoreInteractions(gemini);
        db.update("UPDATE SAKE_RECOMMEND_PROFILE SET acidity_min=NULL WHERE sake_no=?",ids.get(1));
        assertEquals(List.of(ids.get(0),ids.get(2),ids.get(1)),recommendationIds(
                paid.recommend(other,UUID.randomUUID().toString(),"SAKE","야키토리 소금",null)));
        db.update("UPDATE RECOMMEND_CANDIDATE_EVALUATION SET generated_at=1,expires_at=2 WHERE food_label='야키토리 소금'");
        paid.recommend(other,UUID.randomUUID().toString(),"SAKE","야키토리 소금",null);
        org.mockito.Mockito.verify(gemini,times(3)).assessCandidates(any(),anyList());
        assertEquals(snapshot,paid.recommend(member,key,"SAKE","야키토리 소금",null));
        assertEquals(9,mapper.balance(member));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM RECOMMEND_CANDIDATE_EVALUATION WHERE food_label='야키토리 소금'",Integer.class));

        String tare = "야키토리 타레";
        when(gemini.analyzeFood(tare)).thenReturn(condition);
        when(gemini.assessCandidates(eq(PairingFood.parse(tare)),anyList())).thenReturn(List.of(
                rated(ids.get(0),1), rated(ids.get(2),2),
                new CandidateAssessment(ids.get(1), CandidateAssessment.Grade.STRONG, 3,
                        CandidateAssessment.Reason.SAUCE, List.of(CandidateFacts.Evidence.STYLE))));
        var tareKey=UUID.randomUUID().toString();
        String tareSnapshot=paid.recommend(other,tareKey,"SAKE","타레로 구운 닭꼬치",null);
        assertEquals(tareSnapshot,paid.recommend(other,tareKey,"SAKE","타레로 구운 닭꼬치",null));
        assertEquals(2,db.queryForObject("""
                SELECT COUNT(DISTINCT food_key) FROM RECOMMEND_CANDIDATE_EVALUATION
                WHERE food_label IN ('야키토리 소금','야키토리 타레') AND evaluation_namespace=?
                """,Integer.class,candidatePolicy.namespace()));
        org.mockito.Mockito.verify(gemini).analyzeFood(tare);
    }

    @ParameterizedTest
    @ValueSource(booleans={true,false})
    void candidateResponseKeepsOneCatalogReadAcrossCommittedChanges(boolean hit) throws Exception {
        verify(member,UUID.randomUUID().toString());
        doReturn(true).when(candidatePolicy).enabled();
        String food=hit ? "광어 데침" : "문어 데침";
        var ids=snapshotCandidates(hit ? 110 : 120);
        stubCandidateEvaluation(food,ids);
        long first=ids.getFirst();
        if (hit) {
            paid.recommend(member,UUID.randomUUID().toString(),"SAKE",food,null);
            clearInvocations(gemini);
        }

        // SELECT가 끝났거나 MISS가 발행된 직후, 별도 연결에서 상품과 프로필을 함께 바꾼다.
        Runnable change=()->changeSnapshotAcidity(first);
        if (hit) catalogReadHook.after.set(change);
        else doAnswer(call->{
            assertEquals(1,db.queryForObject("""
                    SELECT COUNT(*) FROM RECOMMEND_CANDIDATE_EVALUATION WHERE food_label=? AND payload IS NOT NULL
                    """,Integer.class,food));
            change.run();
            return call.callRealMethod();
        }).when(candidatePolicy).rise();

        String key=UUID.randomUUID().toString();
        String snapshot;
        try {
            snapshot=paid.recommend(member,key,"SAKE",food,null);
            assertNull(catalogReadHook.after.get(),"HIT 상품 조회 훅이 실행돼야 한다.");
        } finally {
            catalogReadHook.after.remove();
            if (!hit) doCallRealMethod().when(candidatePolicy).rise();
        }
        var displayed=json.readTree(snapshot).path("recommendations").get(0);
        assertEquals(ids.subList(0,3),recommendationIds(snapshot));
        assertTrue(displayed.path("reason").asString().contains("산도 1.4"));
        assertEquals("1.4",displayed.path("acidity").asString(),"이유에 사용한 읽기와 같은 산도를 표시해야 한다.");
        assertEquals("전 상품명",displayed.path("nameKo").asString());
        assertEquals("2.1",db.queryForObject("SELECT acidity FROM SAKE WHERE no=?",String.class,first));

        db.update("DELETE FROM SAKE_RECOMMEND_PROFILE WHERE sake_no=?",ids.get(1));
        db.update("UPDATE SAKE SET name_ko='표시만 바뀐 상품' WHERE no=?",ids.get(2));
        String refreshed=paid.recommend(member,UUID.randomUUID().toString(),"SAKE",food,null);
        assertEquals(ids.subList(2,5),recommendationIds(refreshed));
        assertEquals("표시만 바뀐 상품",json.readTree(refreshed).path("recommendations").get(0).path("nameKo").asString());
        assertEquals(snapshot,paid.recommend(member,key,"SAKE",food,null));
        if (hit) verifyNoInteractions(gemini);
        else {
            org.mockito.Mockito.verify(gemini).analyzeFood(food);
            org.mockito.Mockito.verify(gemini).assessCandidates(any(),anyList());
            verifyNoMoreInteractions(gemini);
        }
    }

    @Test void changedFactsAfterCandidateEvaluationRefundAndNeverPublish() {
        verify(member,UUID.randomUUID().toString());
        doReturn(true).when(candidatePolicy).enabled();
        String food="조개 데침";
        var ids=snapshotCandidates(130);
        stubCandidateEvaluation(food,ids);
        doAnswer(call->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            changeSnapshotAcidity(ids.getFirst());
            return ratedCandidates(ids);
        }).when(gemini).assessCandidates(eq(PairingFood.parse(food)),anyList());
        String key=UUID.randomUUID().toString();
        assertThrows(IllegalStateException.class,()->paid.recommend(member,key,"SAKE",food,null));
        assertEquals("FAILED",mapper.byKey(member,key).status());
        assertEquals(10,mapper.balance(member));
        assertEquals(0,db.queryForObject("""
                SELECT COUNT(*) FROM RECOMMEND_CANDIDATE_EVALUATION WHERE food_label=? AND payload IS NOT NULL
                """,Integer.class,food));
        org.mockito.Mockito.verify(gemini).analyzeFood(food);
        org.mockito.Mockito.verify(gemini).assessCandidates(any(),anyList());
        verifyNoMoreInteractions(gemini);
    }

    private List<Long> snapshotCandidates(int offset) {
        var ids=java.util.stream.IntStream.range(0,5).mapToObj(index->candidateFixture(offset+index,0)).toList().reversed();
        for (long id : ids) db.update("UPDATE SAKE SET acidity='1.4',name_ko='전 상품명' WHERE no=?",id);
        return ids;
    }

    private void stubCandidateEvaluation(String food, List<Long> ids) {
        when(gemini.analyzeFood(food)).thenAnswer(call->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return assessmentCondition();
        });
        when(gemini.assessCandidates(eq(PairingFood.parse(food)),anyList())).thenAnswer(call->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            List<CandidateFacts> offered=call.getArgument(1);
            assertTrue(offered.stream().map(CandidateFacts::sakeNo).toList().containsAll(ids));
            return ratedCandidates(ids);
        });
    }

    private static List<CandidateAssessment> ratedCandidates(List<Long> ids) {
        return java.util.stream.IntStream.range(0,ids.size()).mapToObj(index->rated(ids.get(index),index+1)).toList();
    }

    private static void changeSnapshotAcidity(long no) {
        try (var connection=java.sql.DriverManager.getConnection(System.getenv("AUTH_TEST_JDBC_URL"),
                System.getenv("AUTH_TEST_DB_USER"),System.getenv("AUTH_TEST_DB_PASSWORD"));
             var update=connection.prepareStatement("""
                     UPDATE SAKE s JOIN SAKE_RECOMMEND_PROFILE p ON p.sake_no=s.no
                     SET s.acidity='2.1',s.name_ko='후 상품명',p.acidity_min=2.1,p.acidity_max=2.1 WHERE s.no=?
                     """)) {
            assertTrue(connection.getAutoCommit());
            update.setLong(1,no);
            assertTrue(update.executeUpdate()>0);
        } catch (java.sql.SQLException failure) {
            throw new AssertionError("격리 카탈로그 업데이트 실패",failure);
        }
    }

    @Test void invalidCandidateEvaluationRefundsAndDoesNotPublish() {
        verify(member,UUID.randomUUID().toString());
        doReturn(true).when(candidatePolicy).enabled();
        when(gemini.analyzeFood("치즈 크림소스")).thenReturn(assessmentCondition());
        when(gemini.assessCandidates(any(),anyList())).thenReturn(List.of(rated(999_999_999L,1)));
        String key=UUID.randomUUID().toString();
        assertThrows(IllegalStateException.class,()->paid.recommend(member,key,"SAKE","치즈 크림소스",null));
        assertEquals("FAILED",mapper.byKey(member,key).status());
        assertEquals(10,mapper.balance(member));
        assertEquals(0,db.queryForObject("""
                SELECT COUNT(*) FROM RECOMMEND_CANDIDATE_EVALUATION WHERE food_label='치즈 크림소스' AND payload IS NOT NULL
                """,Integer.class));
    }

    private long candidateFixture(int index,int meter) {
        long no=tasteFixture("純米酒",index+89900,meter,14);
        db.update("UPDATE SAKE_RECOMMEND_PROFILE SET polishing_ratio_min=99.7,polishing_ratio_max=99.7 WHERE sake_no=?",no);
        return no;
    }

    private static SakeRecommendCondition assessmentCondition() {
        return new SakeRecommendCondition(List.of("純米酒"),null,null,null,null,99.7,99.7,"fixture raw");
    }

    private static CandidateAssessment rated(long no,int rank) {
        return new CandidateAssessment(no,CandidateAssessment.Grade.STRONG,rank,
                CandidateAssessment.Reason.SALT,List.of(CandidateFacts.Evidence.ACIDITY));
    }

    private static long largestGroup(List<String> values) {
        return values.stream().filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.groupingBy(java.util.function.Function.identity(),java.util.stream.Collectors.counting()))
                .values().stream().mapToLong(Long::longValue).max().orElse(0);
    }

    private static String percentiles(long[] values) {
        Arrays.sort(values);
        return String.format(java.util.Locale.ROOT,"n=%d p50=%.2fms p95=%.2fms",values.length,
                values[(int)Math.ceil(values.length*.50)-1]/1e6,values[(int)Math.ceil(values.length*.95)-1]/1e6);
    }

    private long tasteFixture(String type, int index, int meter, int acidityTenths) {
        String name = type + "-" + index;
        db.update("""
                INSERT INTO SAKE(brewery_no,name_ja,sake_type)
                SELECT MIN(no),?,? FROM BREWERY
                """, name, type);
        long no = db.queryForObject("SELECT no FROM SAKE WHERE name_ja=?", Long.class, name);
        var acidity = java.math.BigDecimal.valueOf(acidityTenths, 1);
        db.update("""
                INSERT INTO SAKE_RECOMMEND_PROFILE(sake_no,sake_meter_min,sake_meter_max,acidity_min,acidity_max)
                VALUES (?,?,?,?,?)
                """, no, meter, meter, acidity, acidity);
        return no;
    }

    private void saveTaste(long no, long version, String taste, boolean personalization) throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/api/user/onboarding/preferences"))
                .header("Authorization", "Bearer " + bearer(no)).header("Content-Type", "application/json")
                .timeout(java.time.Duration.ofSeconds(15))
                .PUT(java.net.http.HttpRequest.BodyPublishers.ofString("""
                        {"version":%d,"taste":"%s","purpose":"EXPLORING","personalization":%s}
                        """.formatted(version, taste, personalization))).build();
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
        }
    }

    private List<Long> recommendationIds(String raw) {
        return json.readTree(raw).path("recommendations").valueStream().map(sake -> sake.path("no").asLong()).toList();
    }
    @Test void concurrentSameKeyHasExactlyOneReservationOwner() throws Exception {
        verify(member,UUID.randomUUID().toString());String key=UUID.randomUUID().toString();
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(6)) {
            var futures=new ArrayList<Future<Boolean>>();
            for(int i=0;i<6;i++)futures.add(pool.submit(()->{start.await();return transactions.reserve(member,key,"same","SAKE","test").owner();}));
            start.countDown();int owners=0;
            for(var future:futures)if(future.get(15,TimeUnit.SECONDS))owners++;
            assertEquals(1,owners);assertEquals(9,mapper.balance(member));
        }
    }
    @Test void resultAndLedgerRollbackTogetherThenRecoveryIsSafe() {
        verify(member,UUID.randomUUID().toString());
        var request=transactions.reserve(member,UUID.randomUUID().toString(),"x","SAKE","test").request();
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        assertThrows(IllegalStateException.class,()->tx.executeWithoutResult(status->{transactions.complete(member,request.id(),"{\"result\":true}");throw new IllegalStateException("commit interruption");}));
        assertEquals("RESERVED",mapper.byId(member,request.id()).status());
        assertNull(mapper.byId(member,request.id()).resultSnapshot());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=? AND kind='COMMIT'",Integer.class,member));
        db.update("UPDATE RECOMMEND_REQUEST SET created_at_epoch=0 WHERE id=?",request.id());
        maintenance.recover();assertEquals(10,mapper.balance(member));
    }
    String bearer(Long no) {
        return tokens.createAccessToken(new com.sakezuki.backend.security.CustomUserDetails(no,"test@example.invalid",null,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER"))), sessions.issue(no).familyId());
    }
    @Test void duplicateLookupUsesOwnedNewestUnexpiredSnapshotWithoutCharging() throws Exception {
        verify(member,UUID.randomUUID().toString());
        String food="match-"+UUID.randomUUID();
        for(Long sake:db.queryForList("SELECT no FROM SAKE ORDER BY no LIMIT 3",Long.class))
            db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES(?,?,?)",food,sake,"matching snapshot");
        String firstKey=UUID.randomUUID().toString(),secondKey=UUID.randomUUID().toString();
        paid.recommend(member,firstKey,"SAKE",food,null);
        paid.recommend(member,secondKey,"SAKE",food,null);
        var first=mapper.byKey(member,firstKey);var second=mapper.byKey(member,secondKey);
        // 초 단위 완료 시각이 같아도 원장의 확정 순서로 가장 최근 요청을 선택한다.
        db.update("UPDATE RECOMMEND_REQUEST SET completed_at_epoch=? WHERE id IN (?,?)",Instant.now().getEpochSecond(),first.id(),second.id());
        String condition="{\"kind\":\"SAKE\",\"food\":\"  "+food+"  \"}";
        var match=http("/api/user/recommendations/match",member,null,condition);
        assertEquals(200,match.statusCode());assertTrue(match.body().contains(second.id()));
        assertTrue(match.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertEquals(8,mapper.balance(member));
        assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=? AND kind IN ('RESERVE','COMMIT')",Integer.class,member));
        assertEquals("{\"match\":null}",http("/api/user/recommendations/match",member(),null,condition).body());
        assertEquals("{\"match\":null}",http("/api/user/recommendations/match",member,null,condition.replace(food,food.toUpperCase(Locale.ROOT))).body());
        assertEquals(400,http("/api/user/recommendations/match",member,null,"{\"kind\":\"FOOD\",\"sakeNo\":0}").statusCode());
        assertEquals(401,http("/api/user/recommendations/match",null,null,condition).statusCode());
        var detail=http("/api/user/recommendations/"+second.id(),member,null,null);
        assertEquals(200,detail.statusCode());assertEquals(second.resultSnapshot(),detail.body());
        assertTrue(detail.headers().firstValue("X-Recommendation-Expires-At").isPresent());assertEquals(8,mapper.balance(member));
        db.update("UPDATE RECOMMEND_REQUEST SET expires_at_epoch=0 WHERE id=?",second.id());
        assertTrue(http("/api/user/recommendations/match",member,null,condition).body().contains(first.id()));
        assertEquals(410,http("/api/user/recommendations/"+second.id(),member,null,null).statusCode());
        db.update("UPDATE RECOMMEND_REQUEST SET result_snapshot=NULL WHERE id=?",first.id());
        assertEquals("{\"match\":null}",http("/api/user/recommendations/match",member,null,condition).body());
        verifyNoInteractions(gemini);
    }
    @Test void sakeConditionMatchingUsesProductNumberAndNeverFindsReservedOrFailedRequests() {
        verify(member,UUID.randomUUID().toString());
        var condition=com.sakezuki.backend.recommend.RecommendationCondition.of("FOOD",null,4L);
        var request=transactions.reserve(member,UUID.randomUUID().toString(),condition.hash(),"FOOD","4").request();
        assertNull(mapper.latestMatching(member,condition.hash(),Instant.now().getEpochSecond()));
        transactions.complete(member,request.id(),"{\"sake\":{\"nameKo\":\"test product\"},\"foods\":[]}");
        var found=mapper.latestMatching(member,condition.hash(),Instant.now().getEpochSecond());
        assertEquals(request.id(),found.id());assertEquals("test product",found.inputLabel());
        assertNull(mapper.latestMatching(member,com.sakezuki.backend.recommend.RecommendationCondition.of("FOOD",null,5L).hash(),Instant.now().getEpochSecond()));
        var failed=transactions.reserve(member,UUID.randomUUID().toString(),"failed-condition","FOOD","5").request();
        transactions.refund(member,failed.id(),false);
        assertNull(mapper.latestMatching(member,"failed-condition",Instant.now().getEpochSecond()));
    }
    java.net.http.HttpResponse<String> http(String path, Long no, String key, String body) throws Exception {
        return httpWithToken(path, no == null ? null : bearer(no), key, body);
    }
    private java.net.http.HttpResponse<String> httpWithToken(String path, String token, String key, String body) throws Exception {
        var builder=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+path));
        if(token!=null)builder.header("Authorization","Bearer "+token);
        if(key!=null)builder.header("Idempotency-Key",key);
        if(body!=null)builder.header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(body));else builder.GET();
        builder.timeout(java.time.Duration.ofSeconds(15));
        return java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1).build()
                .send(builder.build(),java.net.http.HttpResponse.BodyHandlers.ofString());
    }
    @Test void httpEnforcesAuthenticationVerificationCreditAndHistoryOwnership() throws Exception {
        String key=UUID.randomUUID().toString();String food="http-"+UUID.randomUUID();String body="{\"food\":\""+food+"\"}";
        assertEquals(401,http("/api/recommend/sake",null,key,body).statusCode());
        assertEquals(403,http("/api/recommend/sake",member,key,body).statusCode());
        verify(member,UUID.randomUUID().toString());
        assertEquals(400,http("/api/recommend/sake",member,null,body).statusCode());
        for(Long sake:db.queryForList("SELECT no FROM SAKE ORDER BY no LIMIT 3",Long.class))
            db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES(?,?,?)",food,sake,"http snapshot");
        var result=http("/api/recommend/sake",member,key,body);assertEquals(200,result.statusCode());
        assertTrue(result.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertEquals(result.body(),http("/api/recommend/sake",member,key,body).body());assertEquals(9,mapper.balance(member));
        var record=mapper.byKey(member,key);
        assertEquals(200,http("/api/user/recommendations/"+record.id(),member,null,null).statusCode());
        assertEquals(404,http("/api/user/recommendations/"+record.id(),member(),null,null).statusCode());
        spendUntil(0);
        assertEquals(200,http("/api/recommend/sake",member,key,body).statusCode());
        assertEquals(402,http("/api/recommend/sake",member,UUID.randomUUID().toString(),body).statusCode());
        String tokenBeforeBlock = bearer(member);
        db.update("UPDATE MEMBER SET status='BLOCKED' WHERE no=?",member);
        assertEquals(401,httpWithToken("/api/user/account",tokenBeforeBlock,null,null).statusCode());
    }
}
