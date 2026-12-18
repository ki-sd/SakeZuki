package com.sakezuki.backend.auth.withdrawal;

import com.sakezuki.backend.credit.CreditTransactions;
import com.sakezuki.backend.image.ImageStores;
import com.sakezuki.backend.image.ImagePublicationService;
import com.sakezuki.backend.onboarding.TurnstileProperties;
import com.sakezuki.backend.recommend.examples.PublicRecommendationExamples;
import com.sakezuki.imagecore.ImageStorage;
import java.io.IOException;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.HashSet;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
@EnabledIfEnvironmentVariable(named = "AUTH_TEST_JDBC_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:3308/sakezuki_auth_it(?:\\?.*)?")
@SpringBootTest(properties = {
        "spring.config.import=", "spring.ai.google.genai.api-key=isolated",
        "spring.security.oauth2.client.registration.google.client-id=isolated",
        "spring.security.oauth2.client.registration.google.client-secret=isolated",
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "identity.terms-version=fixture-v1", "identity.privacy-version=fixture-v1",
        "turnstile.enabled=true", "turnstile.verification-enabled=true", "turnstile.grant-enabled=true",
        "turnstile.site-key=fixture-site", "turnstile.secret=fixture-secret", "turnstile.hostnames[0]=example.test",
        "member-cleanup.enabled=true", "member-cleanup.poll-ms=3600000", "member-cleanup.benefit-enabled=true",
        "member-cleanup.current-key=fixturev1", "member-cleanup.keys.fixturev1=BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=",
        "member-cleanup.keys.fixturev2=CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC="
})
class WithdrawalMySqlTests {
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("AUTH_TEST_JDBC_URL"));
        properties.add("spring.datasource.username", () -> System.getenv("AUTH_TEST_DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("AUTH_TEST_DB_PASSWORD"));
    }

    @Autowired JdbcTemplate db;
    @Autowired WithdrawalQueue queue;
    @Autowired WithdrawalCleanup cleanup;
    @Autowired WithdrawalWorker worker;
    @Autowired CreditTransactions credits;
    @Autowired InitialBenefit benefit;
    @Autowired WithdrawalPolicy policy;
    @Autowired MemoryErase storage;
    @Autowired PlatformTransactionManager manager;
    @Autowired TurnstileProperties turnstile;
    @Autowired PublicRecommendationExamples examples;
    @Autowired ImagePublicationService publication;

    @Test
    void scrubsBeforeSettlementAndPreservesReceiptAcrossPhysicalDeletionAndLostObjectResponse() {
        String subject = UUID.randomUUID().toString();
        long member = member(subject);
        long other = member(null);
        credits.grantInitial(member);
        var reservation = credits.reserve(member, UUID.randomUUID().toString(), "fixture", "FOOD", "private fixture");
        var asset = attachment(member);
        markWithdrawn(member);
        step(member);
        assertEquals(1, count("SELECT COUNT(*) FROM MEMBER WHERE no=? AND email IS NULL AND password IS NULL AND name=''", member));
        assertEquals(0, count("SELECT COUNT(*) FROM SOCIAL_ACCOUNT WHERE member_no=?", member));
        assertEquals(1, count("SELECT COUNT(*) FROM MEMBER WHERE no=? AND email IS NOT NULL", other));
        step(member);
        assertEquals("SETTLE", state(member));
        assertEquals(1, count("SELECT COUNT(*) FROM RECOMMEND_REQUEST WHERE member_no=? AND status='RESERVED'", member));
        credits.complete(member, reservation.request().id(), "{\"temporary\":true}");
        assertEquals(1, count("SELECT COUNT(*) FROM RECOMMEND_REQUEST WHERE member_no=? AND result_snapshot IS NULL", member));
        int priorDeletes = storage.deletes;
        storage.failAfterDelete = true;
        step(member);
        assertEquals("OBJECTS", state(member));
        assertEquals(1, count("SELECT COUNT(*) FROM IMAGE_ASSET WHERE id=? AND erasure_sealed", asset));
        step(member);
        assertEquals("OBJECT_IO", db.queryForObject("SELECT failure_code FROM MEMBER_WITHDRAWAL WHERE member_no=?", String.class, member));
        assertFalse(storage.objects.stream().anyMatch(key -> key.startsWith("asset/" + asset + "/")));
        step(member);
        step(member);
        step(member);
        assertEquals("DONE", state(member));
        assertEquals(0, count("SELECT COUNT(*) FROM MEMBER WHERE no=?", member));
        assertEquals(0, count("SELECT COUNT(*) FROM IMAGE_ASSET WHERE id=?", asset));
        assertEquals(1, count("SELECT COUNT(*) FROM MEMBER_WITHDRAWAL WHERE member_no=? AND receipt_hash IS NOT NULL", member));
        assertEquals(priorDeletes + 2, storage.deletes);
        assertEquals(1, count("""
                SELECT COUNT(*) FROM MEMBER_WITHDRAWAL_EVIDENCE e JOIN MEMBER_WITHDRAWAL w USING(lifecycle_id)
                WHERE w.member_no=? AND e.category='CREDIT' AND e.facts->>'$.kind'='WITHDRAW_EXPIRE'
                    AND e.facts->>'$.balance'='0'
                """, member));
        long rejoined = member(subject);
        long confirmed = db.queryForObject("SELECT confirmed_epoch FROM MEMBER_WITHDRAWAL WHERE member_no=?", Long.class, member);
        var cutoff = java.time.Instant.ofEpochSecond(confirmed).plus(365, java.time.temporal.ChronoUnit.DAYS);
        // 만료 행이 아직 파기되지 않아도 경계 시각부터는 제한에 사용하지 않는다.
        assertFalse(checkClaim(rejoined, new InitialBenefit(db, policy, Clock.fixed(cutoff.minusSeconds(1), java.time.ZoneOffset.UTC))));
        assertTrue(checkClaim(rejoined, new InitialBenefit(db, policy, Clock.fixed(cutoff, java.time.ZoneOffset.UTC))));
        var attempt = prepareOnboarding(rejoined);
        var summary = credits.completeOnboarding(rejoined, 5, attempt);
        assertTrue(summary.initialBenefitLimited());
        assertFalse(summary.grantPending());
        assertEquals(0, summary.balance());
        assertEquals(summary, credits.completeOnboarding(rejoined, 5, attempt));
        assertTrue(benefit.ready());
        db.update("UPDATE SOCIAL_INITIAL_BENEFIT SET expires_epoch=0 WHERE member_lifecycle_id=(SELECT lifecycle_id FROM MEMBER_WITHDRAWAL WHERE member_no=?)", member);
        benefit.expire(queue.now());
        assertEquals(0, count("SELECT COUNT(*) FROM SOCIAL_INITIAL_BENEFIT WHERE expires_epoch=0"));
    }

    @Test
    void publicCatalogAndLicensedDeliverySurvivePrivateAttachmentErasure() {
        long member = member(null);
        String asset = attachment(member);
        String submission = UUID.randomUUID().toString();
        String sakeName = "Withdrawal " + UUID.randomUUID();
        db.update("INSERT INTO SAKE(brewery_no,name_ja) VALUES (1,?)", sakeName);
        long sake = db.queryForObject("SELECT no FROM SAKE WHERE name_ja=?", Long.class, sakeName);
        db.update("""
                INSERT INTO SAKE_SOURCE(sake_no,source_system,canonical_url,evidence_ref)
                VALUES (?,'USER_SUBMISSION','https://example.test/synthetic?ref=fixture',CONCAT('submission:',?,'/revision:1'))
                """, sake, submission);
        db.update("""
                INSERT INTO CATALOG_SUBMISSION(id,owner_no,status,creation_key,payload_hash)
                VALUES (?,?,'APPROVED',UUID(),'fixture')
                """, submission, member);
        db.update("UPDATE SUBMISSION_ATTACHMENT SET submission_id=? WHERE id=?", submission, asset);
        db.update("""
                INSERT INTO SUBMISSION_REVISION(submission_id,revision_no,author_no,author_role,revision_kind,schema_version,payload,attachment_id)
                VALUES (?,1,?,'MEMBER','INITIAL',1,JSON_OBJECT('private','synthetic'),?)
                """, submission, member, asset);
        db.update("UPDATE CATALOG_SUBMISSION SET current_revision_no=1 WHERE id=?", submission);
        db.update("""
                INSERT INTO SUBMISSION_APPROVAL(submission_id,revision_no,sake_no,actor_no,expected_version,result_version,request_key,request_hash,reason)
                VALUES (?,1,?,?,0,1,UUID(),'fixture','synthetic')
                """, submission, sake, member);
        db.update("""
                INSERT INTO IMAGE_OBJECT(asset_id,storage_area,object_key,object_version,storage_state,stored_bytes,stored_sha256,verified_at)
                SELECT asset_id,'DELIVERY',object_key,object_version,'VERIFIED',10,REPEAT('a',64),UTC_TIMESTAMP()
                FROM IMAGE_OBJECT WHERE asset_id=? AND storage_area='STAGING'
                """, asset);
        db.update("""
                INSERT INTO IMAGE_RIGHTS_EVENT(asset_id,decision,scope,evidence_ref,decided_by,valid_from)
                VALUES (?,'GRANTED','PUBLIC_WEB','fixture-grant',CONCAT('member:',?),UTC_TIMESTAMP()-INTERVAL 1 DAY)
                """, asset, member);
        db.update("""
                INSERT INTO SAKE_IMAGE(sake_no,asset_id,object_id,rights_event_id,is_primary)
                SELECT ?,o.asset_id,o.id,g.id,TRUE FROM IMAGE_OBJECT o JOIN IMAGE_RIGHTS_EVENT g ON g.asset_id=o.asset_id
                WHERE o.asset_id=? AND o.storage_area='DELIVERY'
                """, sake, asset);
        markWithdrawn(member);
        for (int i = 0; i < 5; i++) step(member);
        assertEquals("DONE", state(member));
        assertEquals(0, count("SELECT COUNT(*) FROM SUBMISSION_REVISION WHERE submission_id=?", submission));
        assertEquals(0, count("SELECT COUNT(*) FROM IMAGE_OBJECT WHERE asset_id=? AND storage_area='STAGING'", asset));
        assertEquals(1, count("SELECT COUNT(*) FROM SAKE_SOURCE WHERE sake_no=? AND canonical_url IS NULL", sake));
        assertEquals(1, count("SELECT COUNT(*) FROM PUBLIC_SAKE_IMAGE WHERE sake_no=? AND asset_id=?", sake, asset));
        assertEquals("withdrawn", db.queryForObject("SELECT decided_by FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?", String.class, asset));
        publication.recordRights(UUID.fromString(asset), ImagePublicationService.Decision.REVOKED, "fixture-revocation",
                "fixture-operator", null, null);
        assertEquals(0, count("SELECT COUNT(*) FROM PUBLIC_SAKE_IMAGE WHERE sake_no=? AND asset_id=?", sake, asset));
    }

    @Test
    void withdrawalErasesReviewStagingAndPreservesDerivativeUsedByTwoCatalogEntries() {
        long owner=member(null), editor=member(null);
        String root=attachment(owner), submission=UUID.randomUUID().toString(), output=UUID.randomUUID().toString();
        db.update("INSERT INTO CATALOG_SUBMISSION(id,owner_no,status,creation_key,payload_hash) VALUES (?,?,'APPROVED',UUID(),'fixture')",submission,owner);
        db.update("UPDATE SUBMISSION_ATTACHMENT SET submission_id=? WHERE id=?",submission,root);
        db.update("""
                INSERT INTO SUBMISSION_REVISION(submission_id,revision_no,author_no,author_role,revision_kind,payload,attachment_id)
                VALUES (?,1,?,'MEMBER','INITIAL',JSON_OBJECT(),?)
                """,submission,owner,root);
        db.update("UPDATE CATALOG_SUBMISSION SET current_revision_no=1 WHERE id=?",submission);
        db.update("""
                INSERT INTO IMAGE_ASSET(id,source_type,evidence_ref,original_mime,original_bytes,original_width,original_height,
                    original_sha256,transformed_mime,transformed_bytes,transformed_width,transformed_height,transformed_sha256,
                    transform_version,ugc_root_asset_id)
                VALUES (?,'ADMIN','fixture','image/png',10,8,8,REPEAT('a',64),'image/jpeg',10,800,1200,REPEAT('a',64),'image-v3',?)
                """,output,root);
        db.update("""
                INSERT INTO SUBMISSION_IMAGE_EDIT(id,submission_id,base_revision,actor_no,fingerprint,source_id,
                    root_id,input_hash,edit_spec,reason,ready)
                VALUES (?,?,1,?,REPEAT('a',64),?,?,REPEAT('a',64),JSON_OBJECT(),'fixture',TRUE)
                """,output,submission,editor,root,root);
        for (long actor : new long[]{owner,editor}) db.update("""
                INSERT INTO SUBMISSION_IMAGE_EDIT_REQUEST(actor_no,request_key,request_hash,submission_id,edit_id)
                VALUES (?,UUID(),REPEAT('b',64),?,?)
                """,actor,submission,output);
        db.update("INSERT INTO SUBMISSION_IMAGE_SELECTION VALUES (?,1,?)",submission,output);
        db.update("""
                INSERT INTO SUBMISSION_MATERIAL_LICENSE (submission_id,revision_no,material,source_asset_id,policy_version,scope_flags)
                VALUES (?,1,'IMAGE',?,'fixture-v1',55)
                """,submission,root);
        for (String area : java.util.List.of("STAGING","DELIVERY")) db.update("""
                INSERT INTO IMAGE_OBJECT(asset_id,storage_area,object_key,object_version,storage_state,stored_bytes,stored_sha256,verified_at)
                VALUES (?,?,CONCAT('asset/',?,'/image-v3/',REPEAT('a',64),'.jpg'),'image-v3','VERIFIED',10,REPEAT('a',64),UTC_TIMESTAMP())
                """, output,area,output);
        db.update("""
                INSERT INTO IMAGE_RIGHTS_EVENT(asset_id,decision,scope,evidence_ref,decided_by,valid_from,ugc_policy_version,ugc_scope_flags)
                VALUES (?,'GRANTED','PUBLIC_WEB','fixture',CONCAT('member:',?),UTC_TIMESTAMP()-INTERVAL 1 DAY,'fixture-v1',55)
                """,output,editor);
        for (int i=0;i<2;i++) {
            String name="Shared review "+UUID.randomUUID();
            db.update("INSERT INTO SAKE(brewery_no,name_ja) VALUES (1,?)",name);
            db.update("""
                    INSERT INTO SAKE_IMAGE(sake_no,asset_id,object_id,rights_event_id,is_primary)
                    SELECT s.no,o.asset_id,o.id,r.id,TRUE FROM SAKE s
                    JOIN IMAGE_OBJECT o ON o.asset_id=? AND o.storage_area='DELIVERY'
                    JOIN IMAGE_RIGHTS_EVENT r ON r.asset_id=o.asset_id WHERE s.name_ja=?
                    """,output,name);
        }
        markWithdrawn(editor);
        for (int i=0;i<8 && !"DONE".equals(state(editor));i++) step(editor);
        assertEquals("DONE",state(editor));
        assertEquals(1,count("SELECT COUNT(*) FROM SUBMISSION_IMAGE_EDIT_REQUEST WHERE edit_id=? AND actor_no=?",output,owner));
        assertEquals(0,count("SELECT COUNT(*) FROM SUBMISSION_IMAGE_EDIT_REQUEST WHERE edit_id=? AND actor_no=?",output,editor));
        markWithdrawn(owner);
        for (int i=0;i<8 && !"DONE".equals(state(owner));i++) step(owner);
        assertEquals("DONE",state(owner));
        assertEquals(0,count("SELECT COUNT(*) FROM SUBMISSION_IMAGE_EDIT_REQUEST WHERE edit_id=?",output));
        assertEquals(0,count("SELECT COUNT(*) FROM SUBMISSION_IMAGE_EDIT WHERE submission_id=?",submission));
        assertEquals(0,count("SELECT COUNT(*) FROM IMAGE_OBJECT WHERE asset_id=? AND storage_area='STAGING'",output));
        assertEquals(2,count("SELECT COUNT(*) FROM PUBLIC_SAKE_IMAGE WHERE asset_id=?",output));
        assertEquals("fixture-v1",db.queryForObject("SELECT ugc_policy_version FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?",String.class,output));
    }

    @Test
    void replacementLeaseRejectsStaleCheckpointWrites() throws Exception {
        long member = member(null);
        markWithdrawn(member);
        prioritize(member);
        var start = new CountDownLatch(1);
        WithdrawalQueue.Lease first;
        try (var workers = Executors.newFixedThreadPool(2)) {
            var one = workers.submit(() -> { start.await(); return claimOnly(member); });
            var two = workers.submit(() -> { start.await(); return claimOnly(member); });
            start.countDown();
            var a = one.get(8, TimeUnit.SECONDS);
            var b = two.get(8, TimeUnit.SECONDS);
            assertTrue((a != null && a.member() == member) ^ (b != null && b.member() == member));
            first = a != null && a.member() == member ? a : b;
        }
        db.update("UPDATE MEMBER_WITHDRAWAL SET lease_until=0,due_epoch=-1 WHERE member_no=?", member);
        var replacement = queue.claim();
        assertEquals(member, replacement.member());
        assertTrue(replacement.generation() > first.generation());
        assertNull(cleanup.step(first));
        assertEquals("SCRUB", state(member));
        worker.process(replacement);
        assertEquals("SETTLE", state(member));
        for (int i = 0; i < 3; i++) step(member);
        assertEquals("DONE", state(member));
    }

    @Test
    void grantAndUnlinkKeepBenefitHistoryEvenBeforeWithdrawal() throws Exception {
        String subject = UUID.randomUUID().toString();
        long member = member(subject);
        var entered = new CountDownLatch(1);
        var tx = new TransactionTemplate(manager);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var unlink = tx.execute(status -> {
                credits.grantInitial(member);
                var pending = pool.submit(() -> {
                    entered.countDown();
                    tx.executeWithoutResult(state -> {
                        db.queryForObject("SELECT no FROM MEMBER WHERE no=? FOR UPDATE", Long.class, member);
                        benefit.unlinking(member, "GOOGLE", subject);
                        db.update("DELETE FROM SOCIAL_ACCOUNT WHERE member_no=?", member);
                    });
                });
                try { assertTrue(entered.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException failure) { throw new AssertionError(failure); }
                return pending;
            });
            unlink.get(8, TimeUnit.SECONDS);
        }
        long newMember = member(subject);
        credits.grantInitial(newMember);
        assertTrue(credits.summary(newMember).initialBenefitLimited());
        assertEquals(1, count("SELECT COUNT(*) FROM SOCIAL_INITIAL_BENEFIT WHERE member_lifecycle_id=? AND expires_epoch IS NULL", lifecycle(member)));
        var altered = new WithdrawalPolicy(false, true, "fixture", 365, 90, 30, 30, "fixturev1",
                Map.of("fixturev1", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="));
        assertFalse(new InitialBenefit(db, altered, Clock.systemUTC()).ready());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSharedNaverIdentityRetainsEachPaidMembersIndependentDeadline(boolean bWithdrawsFirst) {
        String subject = UUID.randomUUID().toString();
        long a = member(null);
        long b = member(null);
        long unpaid = member(null);
        credits.grantInitial(a);
        credits.grantInitial(b);
        linkNaver(a, subject, benefit);
        unlinkNaver(a, subject, benefit);
        linkNaver(b, subject, benefit);
        assertEquals(2, count("""
                SELECT COUNT(*) FROM SOCIAL_INITIAL_BENEFIT
                WHERE provider='NAVER' AND expires_epoch IS NULL AND member_lifecycle_id IN (?,?)
                """, lifecycle(a), lifecycle(b)));

        var rotated = new InitialBenefit(db, new WithdrawalPolicy(false, true, "fixture-rotation", 365, 90, 30, 30,
                "fixturev2", Map.of("fixturev1", "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=",
                        "fixturev2", "CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC=")), Clock.systemUTC());
        unlinkNaver(b, subject, rotated);
        assertTrue(rotated.ready());
        assertEquals(1, count("""
                SELECT COUNT(*) FROM SOCIAL_INITIAL_BENEFIT
                WHERE provider='NAVER' AND member_lifecycle_id=? AND key_version='fixturev2'
                """, lifecycle(b)));
        linkNaver(unpaid, subject, rotated);
        assertEquals(0, count("SELECT COUNT(*) FROM SOCIAL_INITIAL_BENEFIT WHERE member_lifecycle_id=?", lifecycle(unpaid)));
        assertFalse(checkClaim(unpaid, rotated));

        long first = bWithdrawsFirst ? b : a;
        long second = bWithdrawsFirst ? a : b;
        String firstId = lifecycle(first);
        String secondId = lifecycle(second);
        long firstUntil = queue.now() + 120;
        long secondUntil = firstUntil + 120;
        finishWithdrawal(first, firstUntil);
        assertEquals(0, count("SELECT COUNT(*) FROM MEMBER WHERE no=?", first));
        assertEquals(0, count("SELECT COUNT(*) FROM SOCIAL_INITIAL_BENEFIT WHERE member_lifecycle_id=? AND NOT (expires_epoch <=> ?)", firstId, firstUntil));
        assertTrue(count("SELECT COUNT(*) FROM SOCIAL_INITIAL_BENEFIT WHERE member_lifecycle_id=? AND expires_epoch IS NULL", secondId) > 0);
        benefit.expire(firstUntil);
        assertEquals(0, count("SELECT COUNT(*) FROM SOCIAL_INITIAL_BENEFIT WHERE member_lifecycle_id=?", firstId));
        assertFalse(checkClaim(unpaid, rotated));

        finishWithdrawal(second, secondUntil);
        assertEquals(0, count("SELECT COUNT(*) FROM MEMBER WHERE no=?", second));
        assertEquals(0, count("SELECT COUNT(*) FROM SOCIAL_INITIAL_BENEFIT WHERE member_lifecycle_id=? AND NOT (expires_epoch <=> ?)", secondId, secondUntil));
        assertTrue(count("SELECT COUNT(*) FROM SOCIAL_INITIAL_BENEFIT WHERE member_lifecycle_id=? AND expires_epoch=?", secondId, secondUntil) > 0);
        assertFalse(checkClaim(unpaid, rotated));
        benefit.expire(secondUntil);
        assertEquals(0, count("SELECT COUNT(*) FROM SOCIAL_INITIAL_BENEFIT WHERE member_lifecycle_id=?", secondId));
        credits.grantInitial(unpaid);
        assertTrue(credits.summary(unpaid).balance() > 0);
    }

    private String lifecycle(long member) {
        return db.queryForObject("SELECT lifecycle_id FROM MEMBER WHERE no=?", String.class, member);
    }

    private boolean checkClaim(long member, InitialBenefit configured) {
        return Boolean.TRUE.equals(new TransactionTemplate(manager).execute(status -> {
            db.queryForObject("SELECT no FROM MEMBER WHERE no=? FOR UPDATE", Long.class, member);
            boolean allowed = configured.claim(member, true);
            status.setRollbackOnly();
            return allowed;
        }));
    }

    private void linkNaver(long member, String subject, InitialBenefit configured) {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            db.queryForObject("SELECT no FROM MEMBER WHERE no=? FOR UPDATE", Long.class, member);
            db.update("INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id) VALUES (?,'NAVER',?)", member, subject);
            configured.linked(member, "NAVER", subject);
        });
    }

    private void unlinkNaver(long member, String subject, InitialBenefit configured) {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            db.queryForObject("SELECT no FROM MEMBER WHERE no=? FOR UPDATE", Long.class, member);
            configured.unlinking(member, "NAVER", subject);
            db.update("DELETE FROM SOCIAL_ACCOUNT WHERE member_no=? AND provider='NAVER'", member);
        });
    }

    private void finishWithdrawal(long member, long until) {
        markWithdrawn(member);
        db.update("UPDATE MEMBER_WITHDRAWAL SET benefit_until=? WHERE member_no=?", until, member);
        for (int i = 0; i < 4; i++) step(member);
        assertEquals("DONE", state(member));
    }

    private WithdrawalQueue.Lease claimOnly(long member) {
        var transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction.execute(status -> {
            var owned = queue.claim();
            if (owned == null || owned.member() == member) return owned;
            status.setRollbackOnly();
            return null;
        });
    }

    private UUID prepareOnboarding(long member) {
        var attempt = UUID.randomUUID();
        var example = examples.find("grilled-fish");
        db.update("UPDATE MEMBER SET onboarding_signup=TRUE WHERE no=?", member);
        db.update("INSERT INTO MEMBER_VERIFICATION(member_no,terms_version,privacy_version,consented_at_epoch) VALUES (?,'fixture-v1','fixture-v1',UNIX_TIMESTAMP())", member);
        db.update("""
                INSERT INTO MEMBER_ONBOARDING(member_no,display_name,taste,purpose,stage,version,experience_id,
                    example_slug,example_kind,example_version,started_epoch,completed_epoch)
                VALUES (?,'Synthetic','DRY','PAIRING','VERIFICATION_PENDING',5,UUID(),?,?,?,UNIX_TIMESTAMP()-10,UNIX_TIMESTAMP()-1)
                """, member, example.slug(), example.kind(), examples.version(example));
        db.update("""
                INSERT INTO ONBOARDING_VERIFICATION_ATTEMPT(attempt_id,member_no,purpose,provider,progress_version,
                    policy_id,state,issued_epoch,expires_epoch,token_hash,provider_key,verified_epoch,verified_until_epoch)
                VALUES (?,?,'INITIAL_GRANT','TURNSTILE',5,?,'VERIFIED',UNIX_TIMESTAMP()-10,UNIX_TIMESTAMP()+300,
                    UNHEX(SHA2(?,256)),UUID(),UNIX_TIMESTAMP()-1,UNIX_TIMESTAMP()+300)
                """, attempt.toString(), member, turnstile.contract().substring("auth-next-06:v23:".length()), attempt.toString());
        return attempt;
    }

    private long member(String subject) {
        String email = UUID.randomUUID() + "@example.test";
        db.update("INSERT INTO MEMBER(email,password,name) VALUES (?, 'fixture-hash', 'Synthetic')", email);
        long id = db.queryForObject("SELECT no FROM MEMBER WHERE email=?", Long.class, email);
        if (subject != null) db.update("INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id) VALUES (?,'GOOGLE',?)", id, subject);
        return id;
    }

    private void markWithdrawn(long member) {
        db.update("UPDATE MEMBER SET status='WITHDRAWN' WHERE no=?", member);
        db.update("""
                INSERT INTO MEMBER_WITHDRAWAL(member_no,lifecycle_id,confirmed_epoch,receipt_hash,receipt_expires_epoch)
                SELECT no,lifecycle_id,UNIX_TIMESTAMP(),UNHEX(REPLACE(UUID(),'-','')),UNIX_TIMESTAMP()+600 FROM MEMBER WHERE no=?
                """, member);
    }

    private String attachment(long member) {
        String asset = UUID.randomUUID().toString();
        String hash = "a".repeat(64);
        db.update("""
                INSERT INTO IMAGE_ASSET(id,source_type,evidence_ref,original_mime,original_bytes,original_width,original_height,
                    original_sha256,transformed_mime,transformed_bytes,transformed_width,transformed_height,transformed_sha256,transform_version)
                VALUES (?,'USER_SUBMISSION',CONCAT('submission-upload:',?),'image/png',10,1,1,?,
                    'image/png',10,1,1,?,'image-v1')
                """, asset, asset, hash, hash);
        String key = "asset/" + asset + "/image-v1/" + hash + ".png";
        db.update("INSERT INTO IMAGE_OBJECT(asset_id,storage_area,object_key,object_version) VALUES (?,'STAGING',?,'image-v1')",
                asset, key);
        storage.objects.add(key);
        db.update("""
                INSERT INTO SUBMISSION_ATTACHMENT(id,owner_no,asset_id,request_key,request_hash,reserved_bytes,status,generation,expires_at)
                VALUES (?,?,?,UUID(),'fixture',10,'READY',1,UTC_TIMESTAMP()+INTERVAL 1 DAY)
                """, asset, member, asset);
        return asset;
    }

    private void prioritize(long member) {
        db.update("UPDATE MEMBER_WITHDRAWAL SET due_epoch=-1 WHERE member_no=?", member);
    }

    private void step(long member) {
        prioritize(member);
        var work = queue.claim();
        assertNotNull(work);
        assertEquals(member, work.member());
        worker.process(work);
    }

    private String state(long member) {
        return db.queryForObject("SELECT stage FROM MEMBER_WITHDRAWAL WHERE member_no=?", String.class, member);
    }

    private int count(String query, Object... args) {
        return db.queryForObject(query, Integer.class, args);
    }

    @TestConfiguration
    static class StorageFixture {
        @Bean @Primary MemoryErase memoryErase() { return new MemoryErase(); }
    }

    static class MemoryErase implements ImageStores {
        final HashSet<String> objects = new HashSet<>();
        boolean failAfterDelete;
        int deletes;
        @Override public Optional<ImageStorage.Readable> storage(Area area) { return Optional.empty(); }
        @Override public void erase(Area area, ImageStorage.ObjectKey key) throws IOException {
            assertEquals(Area.STAGING, area);
            deletes++;
            objects.remove(key.value());
            if (failAfterDelete) {
                failAfterDelete = false;
                throw new IOException("Synthetic lost response");
            }
        }
    }
}
