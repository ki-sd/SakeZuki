package com.sakezuki.backend.ugc;

import com.sakezuki.backend.image.ImageStores;
import com.sakezuki.backend.security.CustomUserDetails;
import com.sakezuki.backend.security.jwt.JwtTokenProvider;
import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageTransform;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doReturn;

@Tag("mysql-integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=", "spring.ai.google.genai.api-key=test",
        "spring.security.oauth2.client.registration.google.client-id=test",
        "spring.security.oauth2.client.registration.google.client-secret=test",
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "auth.signup-mode=LEGACY", "identity.terms-version=test-v1", "identity.privacy-version=test-v1",
        "identity.terms-url=/terms", "identity.privacy-url=/privacy",
        "IMG03C_PRIVATE_IMAGES_ENABLED=true", "ugc.open-submissions=2", "ugc.uploads-per-day=2",
        "ugc.image-review.development=true", "ugc.image-approval.enabled=true", "ugc.image-approval.poll-ms=3600000",
        "spring.datasource.hikari.connection-init-sql=SET SESSION innodb_lock_wait_timeout = 4"})
class UgcMySqlTests {
    private static final String ROOT = UgcController.ROOT;
    private static final String ADMIN = AdminReviewController.ROOT;
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired JwtTokenProvider tokens;
    @Autowired com.sakezuki.backend.auth.service.RefreshTokenService sessions;
    @Autowired com.sakezuki.backend.auth.service.AuthService auth;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("uploadFixtureStore") FakeStore staging;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("deliveryFixtureStore") FakeStore delivery;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("privateFixtureStore") FakeStore privateDelivery;
    @MockitoSpyBean ReviewImagePolicy reviewPolicy;
    @Autowired ReviewImages reviewImages;
    @Autowired AdminSakeImages sakeImages;
    @Autowired ImageApprovalJobs imageJobs;
    @Autowired ImageApprovalWorker imageWorker;
    @Autowired com.sakezuki.backend.image.ImagePublicationService publication;
    @Autowired ImageApprovalService imageApprovals;
    @Autowired AttachmentRepository attachments;
    @Autowired SubmissionRepository submissions;
    @Autowired SubmissionLimits limits;
    @Autowired com.sakezuki.backend.image.ImageAssetService images;
    @Autowired ImageStores stores;
    @Autowired PlatformTransactionManager manager;
    @Autowired com.sakezuki.backend.recommend.mapper.RecommendMapper recommendations;
    private final HttpClient http = HttpClient.newHttpClient();
    private final Set<String> imageApprovalFixtures = new HashSet<>();

    @AfterEach
    void releaseFixtureJobs() {
        for (String submission : imageApprovalFixtures) {
            db.update("""
                    UPDATE SUBMISSION_IMAGE_APPROVAL_JOB
                    SET state='CANCELLED', due_at=NULL, generation=generation+1,
                        cancelled_by=actor_no, failure_code='FIXTURE_CLEANUP'
                    WHERE active_submission=?
                    """, submission);
        }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("AUTH_TEST_JDBC_URL"));
        properties.add("spring.datasource.username", () -> System.getenv("AUTH_TEST_DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("AUTH_TEST_DB_PASSWORD"));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StorageFixture {
        @Bean FakeStore uploadFixtureStore() { return new FakeStore(); }
        @Bean FakeStore deliveryFixtureStore() { return new FakeStore(); }
        @Bean FakeStore privateFixtureStore() { return new FakeStore(); }
        @Bean @Primary ImageStores uploadFixtureAreas(
                @org.springframework.beans.factory.annotation.Qualifier("uploadFixtureStore") FakeStore storage,
                @org.springframework.beans.factory.annotation.Qualifier("deliveryFixtureStore") FakeStore delivery,
                @org.springframework.beans.factory.annotation.Qualifier("privateFixtureStore") FakeStore privateDelivery) {
            return new ImageStores() {
                private FakeStore areaStore(Area area) {
                    return switch (area) {
                        case STAGING -> storage;
                        case DELIVERY -> delivery;
                        case PRIVATE_DELIVERY -> privateDelivery;
                    };
                }
                @Override public Optional<ImageStorage.Readable> storage(Area area) {
                    return Optional.of(areaStore(area));
                }
                @Override public boolean canErase(Area area) { return true; }
                @Override public void erase(Area area, ImageStorage.ObjectKey key) {
                    assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                    areaStore(area).objects.remove(key.value());
                }
            };
        }
    }

    @Test
    void privateGuideImageIsOwnerOnlyUntilTheApprovedBatchPublishesTheSameObject() throws Exception {
        String subject = UUID.randomUUID().toString();
        String email = subject + "@example.invalid";
        var signup = new com.sakezuki.backend.auth.dto.SocialSignupRequestDTO();
        signup.setName("개인 이미지 소유자");
        signup.setTermsVersion("test-v1");
        signup.setPrivacyVersion("test-v1");
        signup.setTermsAccepted(true);
        signup.setPrivacyAccepted(true);
        var session = auth.socialSignup(new com.sakezuki.backend.security.oauth.SocialSignupDTO(
                "GOOGLE", subject, email, "테스트"), signup);
        var owner = new Member(db.queryForObject("""
                SELECT no FROM MEMBER WHERE email=? AND status='ACTIVE' AND address1 IS NULL AND phone IS NULL
                """, Long.class, email), session.getAccessToken());
        var other = member("ROLE_ADMIN");
        UUID asset = UUID.randomUUID(), run = UUID.randomUUID();
        String name = "개인 이미지 " + asset;
        db.update("""
                INSERT INTO SAKE (name_ja,brewery_no,image_url)
                SELECT ?, no, 'https://legacy.example.invalid/private-fixture.png' FROM BREWERY ORDER BY no LIMIT 1
                """, name);
        long sakeNo = db.queryForObject("SELECT no FROM SAKE WHERE name_ja=?", Long.class, name);
        long sourceId = 9_999_990_001L;
        db.update("UPDATE SAKE SET source_id=? WHERE no=?", sourceId, sakeNo);
        byte[] png = image("png");
        var converted = com.sakezuki.imagecore.ImageTransform.convert("image/png", png, Set.of());
        images.stage(asset, com.sakezuki.backend.image.ImageAssetService.Source.SAKE_GUIDE, "personal-run:"+run, "image/png", png);
        var media = converted.transformed();
        var key = ImageStorage.ObjectKey.forAsset(asset, converted.version(), media);
        com.sakezuki.imagecore.VerifiedImageStorage.store(privateDelivery, key, converted);
        db.update("""
                INSERT INTO IMAGE_OBJECT(asset_id,storage_area,object_key,object_version,stored_bytes,stored_sha256,
                  storage_state,verified_at)
                VALUES(?,'DELIVERY',?,?,?,?, 'VERIFIED',UTC_TIMESTAMP(6))
                """,asset.toString(),key.value(),converted.version(),media.byteLength(),media.sha256());
        long object = db.queryForObject("SELECT id FROM IMAGE_OBJECT WHERE asset_id=? AND storage_area='DELIVERY'", Long.class,asset.toString());
        db.update("""
                INSERT INTO CATALOG_IMAGE_RUN(id,plan_sha,scope_sha,owner_no,execution_mode,max_jobs,allow_fallback)
                VALUES(?,?,?,?,'DEVELOPMENT',1,FALSE)
                """,run.toString(),"a".repeat(64),"b".repeat(64),owner.no());
        db.update("""
                INSERT INTO CATALOG_IMAGE_JOB(run_id,sake_no,source_id,catalog_sha,legacy_url,preferred_url,fallback_url,
                  asset_id,delivery_id,state,completed_at)
                VALUES(?,?,?,?,'fixture','fixture','fixture',?,?,'SUCCEEDED',UTC_TIMESTAMP(6))
                """,run.toString(),sakeNo,sourceId,"c".repeat(64),asset.toString(),object);

        String path = "/api/user/catalog-images/"+sakeNo+"/"+asset;
        assertEquals(path, node(get(null,"/api/sake/"+sakeNo)).path("imageUrl").asString());
        assertEquals(401, get(null,path).statusCode());
        assertEquals(404, get(other,path).statusCode());
        assertEquals(404, get(null,"/api/images/sakes/"+sakeNo+"/"+asset).statusCode());
        var result = get(owner,path);
        assertEquals(200,result.statusCode());
        assertEquals("private, no-store",result.headers().firstValue("Cache-Control").orElseThrow());
        assertArrayEquals(converted.bytes(),result.body());
        db.update("UPDATE CATALOG_IMAGE_RUN SET state='REVOKED',generation=generation+1 WHERE id=?",run.toString());
        assertEquals(404,get(owner,path).statusCode());
        assertEquals(path,node(get(null,"/api/sake/"+sakeNo)).path("imageUrl").asString());

        String missingName = "공개 전환에 없는 이미지 " + asset;
        db.update("INSERT INTO SAKE (source_id,name_ja,brewery_no) SELECT ?,?,MIN(no) FROM BREWERY",
                sourceId + 1, missingName);
        long missingNo = db.queryForObject("SELECT no FROM SAKE WHERE name_ja=?", Long.class, missingName);
        db.update("UPDATE CATALOG_IMAGE_RUN SET state='ACTIVE',execution_mode='PRODUCTION',max_jobs=2 WHERE id=?", run.toString());
        db.update("""
                INSERT INTO CATALOG_IMAGE_JOB(run_id,sake_no,source_id,catalog_sha,legacy_url,preferred_url,fallback_url,
                  asset_id,state,failure_code)
                VALUES(?,?,?,?,'fixture','fixture','fixture',?,'FAILED','SOURCE_HTTP_404')
                """, run.toString(), missingNo, sourceId + 1, "d".repeat(64), UUID.randomUUID().toString());

        var script = java.nio.file.Files.readString(java.nio.file.Path.of("../scripts/publish_catalog_images.sql"));
        String publicPath = "/api/images/sakes/"+sakeNo+"/"+asset;
        publishCatalogFixture(run, owner.no(), script, false);
        assertEquals(404, get(null,publicPath).statusCode());
        publishCatalogFixture(run, owner.no(), script.replace("COMMIT;", "ROLLBACK;"), true);
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?", Integer.class, asset.toString()));
        assertEquals(404, get(null,publicPath).statusCode());

        publishCatalogFixture(run, owner.no(), script, true);
        publishCatalogFixture(run, owner.no(), script, true);
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?", Integer.class, asset.toString()));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM SAKE_IMAGE WHERE asset_id=?", Integer.class, asset.toString()));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM SAKE_IMAGE WHERE sake_no=?", Integer.class, missingNo));
        assertTrue(node(get(null,"/api/sake/"+missingNo)).path("imageUrl").asString("").isEmpty());
        assertEquals(publicPath, node(get(null,"/api/sake/"+sakeNo)).path("imageUrl").asString());
        var list = node(get(null,"/api/sake/list?fd="+java.net.URLEncoder.encode(name,StandardCharsets.UTF_8)));
        assertEquals(publicPath, list.path("list").get(0).path("imageUrl").asString());
        for (Member requester : Arrays.asList(null, other)) {
            var publicImage = get(requester, publicPath);
            assertEquals(200, publicImage.statusCode());
            assertArrayEquals(converted.bytes(), publicImage.body());
        }
        assertEquals(404, get(owner,path).statusCode());
        publication.recordRights(asset, com.sakezuki.backend.image.ImagePublicationService.Decision.REVOKED,
                "fixture-revocation", "test", null, null);
        assertEquals(404, get(null,publicPath).statusCode());
        assertThrows(org.springframework.jdbc.datasource.init.ScriptException.class,
                () -> publishCatalogFixture(run, owner.no(), script, true));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?", Integer.class, asset.toString()));
    }

    private static void publishCatalogFixture(UUID run, long owner, String script, boolean apply) throws Exception {
        try (var conn = java.sql.DriverManager.getConnection(System.getenv("AUTH_TEST_JDBC_URL"),
                System.getenv("AUTH_TEST_DB_USER"), System.getenv("AUTH_TEST_DB_PASSWORD"))) {
            try (var statement = conn.createStatement()) {
                statement.execute("SET @schema=DATABASE(), @run='"+run+"', @owner="+owner
                        +", @expected_success=1, @expected_404=1, @apply="+(apply ? 1 : 0)
                        +", @evidence='fixture-approval', @valid_until=NULL");
            }
            var sql = new org.springframework.core.io.ByteArrayResource(script.getBytes(StandardCharsets.UTF_8));
            org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(conn, sql);
        }
    }

    @Test
    void ownersOnlyAndRevisionCancellationAreAuditedAndImmutable() throws Exception {
        var owner = member("ROLE_USER");
        var other = member("ROLE_ADMIN");
        var key = UUID.randomUUID();
        var data = draft(null);
        data.put("notes", "<script>fixture()</script>");
        var create = post(owner, ROOT, key, data);
        assertEquals(201, create.statusCode(), string(create));
        assertEquals(node(create), node(post(owner, ROOT, key, data)));
        String path = ROOT + "/" + node(create).get("id").asString();
        assertEquals(401, get(null, path).statusCode());
        assertEquals(404, get(other, path).statusCode());
        assertEquals(404, post(other, path + "/cancel", null, Map.of("expectedVersion", 0)).statusCode());
        assertEquals(404, post(other, path + "/revisions", null, Map.of("expectedVersion", 0, "data", data)).statusCode());
        assertEquals(403, post(owner, "/api/admin/sake-submissions/" + node(create).get("id").asString() + "/approve",
                null, Map.of()).statusCode());
        assertEquals(422, post(owner, ROOT, UUID.randomUUID(), Map.of("role", "ADMIN")).statusCode());
        var first = node(get(owner, path)).get("revisions").get(0).get("data");
        assertTrue(first.get("acidity").isNull());
        assertEquals(-12.5, first.get("sakeMeter").get("min").doubleValue());
        assertEquals("<script>fixture()</script>", first.get("notes").asString());
        data.put("notes", "changed");
        assertEquals(409, post(owner, ROOT, key, data).statusCode());
        String id = node(create).get("id").asString();
        db.update("UPDATE CATALOG_SUBMISSION SET status='NEEDS_REVISION',version=1 WHERE id=?", id);
        assertEquals(201, post(owner, path + "/revisions", null, Map.of("expectedVersion", 1, "data", data)).statusCode());
        assertEquals(409, post(owner, path + "/revisions", null, Map.of("expectedVersion", 1, "data", data)).statusCode());
        assertEquals(200, post(owner, path + "/cancel", null, Map.of("expectedVersion", 2)).statusCode());
        assertEquals(409, post(owner, path + "/cancel", null, Map.of("expectedVersion", 3)).statusCode());
        var detail = node(get(owner, path));
        assertEquals("CANCELLED", detail.get("submission").get("status").asString());
        assertEquals(3, detail.get("events").size());
        assertEquals(first, detail.get("revisions").get(0).get("data"));

        var otherSubmission = node(post(other, ROOT, key, draft(null))).get("id").asString();
        assertThrows(DataIntegrityViolationException.class,
                () -> db.update("UPDATE CATALOG_SUBMISSION SET current_revision_no=2 WHERE id=?", otherSubmission));
        db.update("UPDATE MEMBER SET status='INACTIVE' WHERE no=?", owner.no());
        assertEquals(401, get(owner, path).statusCode());
    }

    @Test
    void catalogOptionsAndInputConstraintsUseInternalIds() throws Exception {
        var owner = member("ROLE_USER");
        assertEquals(200, get(owner, "/api/user/catalog/breweries?size=2").statusCode());
        assertEquals(200, get(owner, "/api/user/catalog/brands?breweryNo=1&size=2").statusCode());
        assertEquals(422, get(owner, ROOT + "?size=51").statusCode());
        long unrelated = db.queryForObject("SELECT MIN(no) FROM BRAND WHERE brewery_no<>1", Long.class);
        var input = draft(null);
        input.put("brand", Map.of("existingNo", unrelated));
        assertInvalid(owner, input);
        input.remove("brand");
        input.put("sourceUrl", "javascript:fixture()");
        assertInvalid(owner, input);
        input.remove("sourceUrl");
        input.put("notes", "bad\u0000control");
        assertInvalid(owner, input);
        input.put("notes", "unicode-fixture");
        String malformed = json.writeValueAsString(input).replace("unicode-fixture", "\\u" + "d800");
        var badUnicode = request(owner, ROOT).header("Idempotency-Key", UUID.randomUUID().toString())
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(malformed)).build();
        assertEquals(422, http.send(badUnicode, HttpResponse.BodyHandlers.discarding()).statusCode());
        input.put("notes", "x".repeat(2001));
        assertInvalid(owner, input);
        input.put("notes", "oversized " + "가".repeat(8000));
        assertEquals(413, post(owner, ROOT, UUID.randomUUID(), input).statusCode());
        input.remove("notes");
        input.put("alcoholPercent", Map.of("min", 100.01));
        assertInvalid(owner, input);
        input.remove("alcoholPercent");
        input.put("brewery", Map.of("proposed", Map.of("ja", "合成蔵", "ko", "합성 양조장")));
        assertEquals(201, post(owner, ROOT, UUID.randomUUID(), input).statusCode());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM SAKE WHERE name_ja='合成酒'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM BREWERY WHERE name_ja='合成蔵'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no=?", Integer.class, owner.no()));
    }

    @Test
    void bothImageFormatsArePrivateAndAttachmentIsExclusiveToOneSubmission() throws Exception {
        var owner = member("ROLE_USER");
        var other = member("ROLE_USER");
        var pngKey = UUID.randomUUID();
        var png = image("png");
        var result = upload(owner, pngKey, "image/png", png);
        assertEquals(201, result.statusCode(), string(result));
        assertEquals(node(result), node(upload(owner, pngKey, "image/png", png)));
        assertEquals(409, upload(owner, pngKey, "image/jpeg", image("jpeg")).statusCode());
        assertEquals(409, upload(owner, UUID.randomUUID(), "image/png", png).statusCode());
        var jpeg = upload(owner, UUID.randomUUID(), "image/jpeg", image("jpeg"));
        assertEquals(201, jpeg.statusCode(), string(jpeg));
        String id = node(result).get("attachmentId").asString();
        String preview = node(result).get("previewUrl").asString();
        var privateImage = get(owner, preview);
        assertEquals(200, privateImage.statusCode());
        assertEquals("image/png", privateImage.headers().firstValue("Content-Type").orElseThrow());
        assertEquals(privateImage.body().length, privateImage.headers().firstValueAsLong("Content-Length").orElseThrow());
        assertEquals("private, no-store", privateImage.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals("nosniff", privateImage.headers().firstValue("X-Content-Type-Options").orElseThrow());
        assertEquals(401, get(null, preview).statusCode());
        assertEquals(404, get(other, preview).statusCode());
        assertEquals(404, get(null, "/api/images/sakes/1/" + id).statusCode());
        assertEquals(404, post(other, ROOT, UUID.randomUUID(), draft(id)).statusCode());

        var created = post(owner, ROOT, UUID.randomUUID(), draft(id));
        assertEquals(201, created.statusCode(), string(created));
        assertEquals(404, post(owner, ROOT, UUID.randomUUID(), draft(id)).statusCode());
        String path = ROOT + "/" + node(created).get("id").asString();
        String linked = path + "/attachments/" + id;
        assertEquals(404, get(owner, preview).statusCode());
        assertEquals(404, get(other, linked).statusCode());
        assertEquals(200, get(owner, linked).statusCode());
        assertEquals(200, post(owner, path + "/cancel", null, Map.of("expectedVersion", 0)).statusCode());
        assertEquals(404, get(owner, linked).statusCode());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?", Integer.class, id));
    }

    @Test
    void validWebpIsStillRejectedAtTheUgcBoundary() throws Exception {
        var owner = member("ROLE_USER");
        byte[] webp = java.util.Base64.getDecoder().decode(
                "UklGRkgAAABXRUJQVlA4TDwAAAAvP8AHEBcgEEhxSlssEEiyH2wxgUCKIxtlgUAS6marBvRdQ00kScpJZIn4Pj/iMKL/EwAbRJv6GOPLrQ4=");
        assertEquals(415, upload(owner, UUID.randomUUID(), "image/webp", webp).statusCode());
        assertEquals(201, upload(owner, UUID.randomUUID(), "image/png", image("png")).statusCode());
    }

    @Test
    void invalidImagesCountAsIntentAndExpiredAttachmentsCannotBeClaimed() throws Exception {
        var owner = member("ROLE_USER");
        assertEquals(415, upload(owner, UUID.randomUUID(), "image/svg+xml", new byte[]{1}).statusCode());
        assertEquals(413, upload(owner, UUID.randomUUID(), "image/png", new byte[SubmissionLimits.FILE_BYTES + 1]).statusCode());
        assertEquals(422, upload(owner, UUID.randomUUID(), "image/jpeg", image("png")).statusCode());
        assertEquals(422, upload(owner, UUID.randomUUID(), "image/png", pixelBomb()).statusCode());
        assertEquals(429, upload(owner, UUID.randomUUID(), "image/png", image("png")).statusCode());

        var fresh = member("ROLE_USER");
        var valid = upload(fresh, UUID.randomUUID(), "image/png", image("png"));
        assertEquals(201, valid.statusCode(), string(valid));
        String id = node(valid).get("attachmentId").asString();
        db.update("UPDATE SUBMISSION_ATTACHMENT SET expires_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?", id);
        assertEquals(404, get(fresh, node(valid).get("previewUrl").asString()).statusCode());
        assertEquals(404, post(fresh, ROOT, UUID.randomUUID(), draft(id)).statusCode());
    }

    @Test
    void putAndDatabaseFailureRecoverWithSameRequestAndQuarantineBlocksClaim() throws Exception {
        var owner = member("ROLE_USER");
        var key = UUID.randomUUID();
        byte[] png = image("png");
        staging.writesFail = true;
        try {
            assertEquals(503, upload(owner, key, "image/png", png).statusCode());
        } finally { staging.writesFail = false; }
        String id = db.queryForObject("SELECT id FROM SUBMISSION_ATTACHMENT WHERE request_key=?", String.class, key.toString());
        assertEquals(404, post(owner, ROOT, UUID.randomUUID(), draft(id)).statusCode());
        db.execute("ALTER TABLE SUBMISSION_ATTACHMENT ADD CONSTRAINT ugc_fixture_fail CHECK (id <> '" + id + "' OR status <> 'READY')");
        try {
            assertEquals(503, upload(owner, key, "image/png", png).statusCode());
        } finally { db.execute("ALTER TABLE SUBMISSION_ATTACHMENT DROP CHECK ugc_fixture_fail"); }
        assertEquals("RETRYABLE_FAILURE", db.queryForObject("SELECT status FROM SUBMISSION_ATTACHMENT WHERE id=?", String.class, id));
        var retried = upload(owner, key, "image/png", png);
        assertEquals(201, retried.statusCode(), string(retried));
        assertEquals(id, node(retried).get("attachmentId").asString());
        String objectKey = db.queryForObject("SELECT object_key FROM IMAGE_OBJECT WHERE asset_id=?", String.class, id);
        assertEquals(1, staging.writes.get(objectKey));
        var stored = staging.objects.get(objectKey);
        staging.objects.put(objectKey, new ImageStorage.Payload(stored.contentType(), stored.cacheControl(),
                "0".repeat(64), stored.bytes()));
        String preview = node(retried).get("previewUrl").asString();
        db.execute("ALTER TABLE IMAGE_OBJECT ADD CONSTRAINT ugc_read_failure CHECK (asset_id <> '" + id
                + "' OR storage_state <> 'PERMANENT_FAILURE')");
        try {
            assertEquals(503, get(owner, preview).statusCode());
            assertEquals("VERIFIED", db.queryForObject("SELECT storage_state FROM IMAGE_OBJECT WHERE asset_id=?", String.class, id));
        } finally { db.execute("ALTER TABLE IMAGE_OBJECT DROP CHECK ugc_read_failure"); }
        assertEquals(503, get(owner, preview).statusCode());
        assertEquals(404, post(owner, ROOT, UUID.randomUUID(), draft(id)).statusCode());
        assertEquals("PERMANENT_FAILURE", db.queryForObject("SELECT storage_state FROM IMAGE_OBJECT WHERE asset_id=?", String.class, id));
    }

    @Test
    void concurrentMemberLimitsAndVersionChecksRemainAtomic() throws Exception {
        var owner = member("ROLE_USER");
        var start = new CountDownLatch(1);
        var statuses = new ArrayList<Future<Integer>>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 5; i++) {
                statuses.add(pool.submit(() -> {
                    start.await();
                    return post(owner, ROOT, UUID.randomUUID(), draft(null)).statusCode();
                }));
            }
            start.countDown();
            var codes = new ArrayList<Integer>();
            for (var future : statuses) codes.add(future.get(15, TimeUnit.SECONDS));
            assertEquals(2, Collections.frequency(codes, 201));
            assertEquals(3, Collections.frequency(codes, 429));
        }
        String id = db.queryForObject("SELECT MIN(id) FROM CATALOG_SUBMISSION WHERE owner_no=?", String.class, owner.no());
        db.update("UPDATE CATALOG_SUBMISSION SET status='NEEDS_REVISION' WHERE id=?", id);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var revision = pool.submit(() -> post(owner, ROOT + "/" + id + "/revisions", null,
                    Map.of("expectedVersion", 0, "data", draft(null))).statusCode());
            var cancel = pool.submit(() -> post(owner, ROOT + "/" + id + "/cancel", null, Map.of("expectedVersion", 0)).statusCode());
            var codes = List.of(revision.get(15, TimeUnit.SECONDS), cancel.get(15, TimeUnit.SECONDS));
            assertTrue(codes.contains(409));
            assertTrue(codes.contains(200) || codes.contains(201));
        }
    }

    @Test
    void secondServiceInstanceCannotDuplicateActiveUpload() throws Exception {
        var owner = member("ROLE_USER");
        byte[] png = image("png");
        UUID key = UUID.randomUUID();
        assertEquals(422, upload(owner, UUID.randomUUID(), "image/png", new byte[]{1}).statusCode());
        assertEquals(0, db.queryForObject("SELECT reserved_bytes FROM SUBMISSION_ATTACHMENT WHERE owner_no=?",
                Integer.class, owner.no()));
        // A different JVM admits independently, then its image storage becomes unavailable after the DB claim.
        var otherImages = org.mockito.Mockito.mock(com.sakezuki.backend.image.ImageAssetService.class);
        var otherPermit = org.mockito.Mockito.mock(com.sakezuki.backend.image.ImageAssetService.Processing.class);
        org.mockito.Mockito.when(otherImages.admit()).thenReturn(otherPermit);
        org.mockito.Mockito.doThrow(new IOException("fixture storage unavailable")).when(otherPermit)
                .stage(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
        var another = new AttachmentService(attachments, submissions, limits, otherImages, stores, manager);
        var started = new CountDownLatch(1);
        var continueUpload = new CountDownLatch(1);
        staging.beforeWrite = () -> {
            started.countDown();
            try { if (!continueUpload.await(10, TimeUnit.SECONDS)) throw new IOException("fixture timeout"); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException(interrupted); }
        };
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> upload(owner, key, "image/png", png));
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS));
                assertEquals(409, assertThrows(ResponseStatusException.class,
                        () -> another.upload(owner.no(), key, "image/png", png)).getStatusCode().value());
                assertEquals(429, assertThrows(ResponseStatusException.class,
                        () -> another.upload(owner.no(), UUID.randomUUID(), "image/png", png)).getStatusCode().value());
                db.update("UPDATE SUBMISSION_ATTACHMENT SET lease_until=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE request_key=?",
                        key.toString());
                assertEquals(503, assertThrows(ResponseStatusException.class,
                        () -> another.upload(owner.no(), key, "image/png", png)).getStatusCode().value());
            } finally { continueUpload.countDown(); }
            assertEquals(409, first.get(15, TimeUnit.SECONDS).statusCode());
            assertEquals(201, upload(owner, key, "image/png", png).statusCode());
        } finally { staging.beforeWrite = () -> {}; }
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_ATTACHMENT WHERE owner_no=?", Integer.class, owner.no()));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_ATTACHMENT WHERE owner_no=? AND status='READY'",
                Integer.class, owner.no()));
    }

    @Test
    void previewChecksAccountAndRightsAgainAfterReadingStorage() throws Exception {
        var owner = member("ROLE_USER");
        var uploaded = upload(owner, UUID.randomUUID(), "image/png", image("png"));
        assertEquals(201, uploaded.statusCode(), string(uploaded));
        String id = node(uploaded).get("attachmentId").asString();
        String preview = node(uploaded).get("previewUrl").asString();
        staging.afterRead = () -> db.update("UPDATE MEMBER SET status='INACTIVE' WHERE no=?", owner.no());
        try {
            var response = get(owner, preview);
            assertEquals(404, response.statusCode());
            assertFalse(response.headers().firstValue("Content-Type").orElse("").startsWith("image/"));
        } finally { staging.afterRead = () -> {}; }
        db.update("UPDATE MEMBER SET status='ACTIVE' WHERE no=?", owner.no());
        staging.afterRead = () -> db.update("""
                INSERT INTO IMAGE_RIGHTS_EVENT(asset_id,decision,scope,evidence_ref,decided_by)
                VALUES (?,'REVOKED','PUBLIC_WEB','fixture','fixture')
                """, id);
        try {
            assertEquals(404, get(owner, preview).statusCode());
        } finally { staging.afterRead = () -> {}; }
        assertEquals(404, post(owner, ROOT, UUID.randomUUID(), draft(id)).statusCode());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentHttpUploadIsRejectedBeforeStorageOrQuota(boolean sameMember) throws Exception {
        var owner = member("ROLE_USER");
        var contender = sameMember ? owner : member("ROLE_USER");
        var firstKey = UUID.randomUUID();
        var secondKey = UUID.randomUUID();
        byte[] png = image("png");
        byte[] jpeg = image("jpeg");
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        staging.beforeWrite = () -> {
            started.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("fixture timeout");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
        };
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> upload(owner, firstKey, "image/png", png));
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS));
                var before = uploadUsage(contender);
                int reads = staging.readRequests.get();
                int writes = staging.writeRequests.get();
                var blocked = upload(contender, secondKey, "image/jpeg", jpeg);
                assertEquals(503, blocked.statusCode());
                assertEquals("private, no-store", blocked.headers().firstValue("Cache-Control").orElseThrow());
                assertEquals("nosniff", blocked.headers().firstValue("X-Content-Type-Options").orElseThrow());
                assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_ATTACHMENT WHERE request_key=?",
                        Integer.class, secondKey.toString()));
                assertEquals(before, uploadUsage(contender));
                assertEquals(reads, staging.readRequests.get());
                assertEquals(writes, staging.writeRequests.get());
            } finally {
                release.countDown();
            }
            assertEquals(201, first.get(15, TimeUnit.SECONDS).statusCode());
            assertEquals(201, upload(contender, secondKey, "image/jpeg", jpeg).statusCode());
        } finally {
            staging.beforeWrite = () -> {};
        }
    }

    @Test
    void multipartAndValidationErrorsReleaseHttpUploadPermit() throws Exception {
        var owner = member("ROLE_USER");
        var malformed = request(owner, ROOT + "/uploads")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("Content-Type", "multipart/form-data")
                .POST(HttpRequest.BodyPublishers.ofString("no multipart boundary")).build();
        assertEquals(422, http.send(malformed, HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(422, upload(owner, UUID.randomUUID(), "image/png", new byte[]{1}).statusCode());
        var key = UUID.randomUUID();
        byte[] png = image("png");
        staging.writesFail = true;
        try {
            assertEquals(503, upload(owner, key, "image/png", png).statusCode());
        } finally {
            staging.writesFail = false;
        }
        assertEquals(201, upload(owner, key, "image/png", png).statusCode());
    }

    @Test
    void duplicateKeysAreRejectedByEachJsonEndpointWithoutPersistedChanges() throws Exception {
        var owner = member("ROLE_USER");
        var key = UUID.randomUUID();
        var original = draft(null);
        var receipt = post(owner, ROOT, key, original);
        assertEquals(201, receipt.statusCode(), string(receipt));
        String id = node(receipt).get("id").asString();
        String path = ROOT + "/" + id;
        db.update("UPDATE CATALOG_SUBMISSION SET status='NEEDS_REVISION',version=1 WHERE id=?", id);
        var uploaded = upload(owner, UUID.randomUUID(), "image/png", image("png"));
        assertEquals(201, uploaded.statusCode(), string(uploaded));
        String asset = node(uploaded).get("attachmentId").asString();
        String payload = json.writeValueAsString(draft(asset));
        var before = node(get(owner, path));
        var usage = uploadUsage(owner);
        for (String duplicate : List.of(
                payload.replace("\"ja\":\"合成酒\"", "\"ja\":\"First\",\"ja\":\"Second\""),
                payload.replace("\"existingNo\":1", "\"existingNo\":1,\"existingNo\":1"),
                payload.replace("\"attachmentId\":", "\"attachmentId\":null,\"attachmentId\":"),
                payload.replace("\"imageConsent\":true", "\"imageConsent\":true,\"imageConsent\":true"))) {
            assertNotEquals(payload, duplicate);
            assertEquals(422, postJson(owner, ROOT, UUID.randomUUID(), duplicate, false).statusCode());
        }
        assertEquals(422, postJson(owner, path + "/revisions", null,
                "{\"expectedVersion\":1,\"expectedVersion\":1,\"data\":" + payload + "}", false).statusCode());
        assertEquals(422, postJson(owner, path + "/revisions", null,
                "{\"expectedVersion\":1,\"data\":"
                        + payload.replace("\"existingNo\":1", "\"existingNo\":2,\"existingNo\":1") + "}", false).statusCode());
        assertEquals(422, postJson(owner, path + "/cancel", null,
                "{\"expectedVersion\":1,\"reason\":\"same\",\"reason\":\"same\"}", false).statusCode());
        assertEquals(before, node(get(owner, path)));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM CATALOG_SUBMISSION WHERE owner_no=?", Integer.class, owner.no()));
        assertNull(db.queryForObject("SELECT submission_id FROM SUBMISSION_ATTACHMENT WHERE id=?", String.class, asset));
        assertEquals(usage, uploadUsage(owner));
        assertEquals(node(receipt), node(post(owner, ROOT, key, original)));
    }

    @Test
    void numbersAndConsentRequireNativeJsonTypes() throws Exception {
        var owner = member("ROLE_USER");
        var uploaded = upload(owner, UUID.randomUUID(), "image/png", image("png"));
        assertEquals(201, uploaded.statusCode(), string(uploaded));
        var data = draft(node(uploaded).get("attachmentId").asString());
        data.put("capacityMl", 720);
        data.put("acidity", Map.of("min", 1, "max", 2.75));
        String payload = json.writeValueAsString(data);
        UUID key = UUID.randomUUID();
        for (var replacement : Map.of(
                "\"existingNo\":1", "\"existingNo\":\"1\"",
                "\"capacityMl\":720", "\"capacityMl\":\"720\"",
                "\"min\":-12.5", "\"min\":\"-12.5\"",
                "\"max\":2.75", "\"max\":\"2.75\"",
                "\"imageConsent\":true", "\"imageConsent\":\"true\"").entrySet()) {
            assertTrue(payload.contains(replacement.getKey()));
            assertEquals(422, postJson(owner, ROOT, key,
                    payload.replace(replacement.getKey(), replacement.getValue()), false).statusCode());
        }
        assertEquals(422, postJson(owner, ROOT, key,
                payload.replace("\"imageConsent\":true", "\"imageConsent\":1"), false).statusCode());
        assertEquals(422, postJson(owner, ROOT, key,
                payload.replace("\"capacityMl\":720", "\"capacityMl\":720.0"), false).statusCode());
        assertEquals(422, postJson(owner, ROOT, key, payload + " {}", false).statusCode());
        var accepted = postJson(owner, ROOT, key, payload, false);
        assertEquals(201, accepted.statusCode(), string(accepted));
        String path = ROOT + "/" + node(accepted).get("id").asString();
        assertEquals(422, postJson(owner, path + "/cancel", null, "{\"expectedVersion\":\"0\"}", false).statusCode());
        assertEquals(422, postJson(owner, path + "/revisions", null,
                "{\"expectedVersion\":\"0\",\"data\":" + payload + "}", false).statusCode());
        assertEquals(node(accepted), node(postJson(owner, ROOT, key, payload, false)));
        assertEquals(200, postJson(owner, path + "/cancel", null, "{\"expectedVersion\":0}", false).statusCode());
    }

    @Test
    void descriptionsNormalizeCrLfAndDoNotGrantImageRights() throws Exception {
        var owner = member("ROLE_USER");
        var uploaded = upload(owner, UUID.randomUUID(), "image/png", image("png"));
        assertEquals(201, uploaded.statusCode(), string(uploaded));
        String asset = node(uploaded).get("attachmentId").asString();
        var data = draft(asset);
        for (String invalid : List.of(" \n\r\n", "a\tb", "a\rb", "a\u0000b", "x".repeat(2001))) {
            data.put("notes", invalid);
            assertInvalid(owner, data);
        }
        data.put("notes", "<script>fixture()</script>\r\n둘째 줄");
        data.put("imageRights", "합성 이미지\r\n제보용");
        data.put("sake", Map.of("ja", "合成\n酒", "ko", "합성 사케"));
        assertInvalid(owner, data);
        data.put("sake", draft(null).get("sake"));
        var key = UUID.randomUUID();
        var created = post(owner, ROOT, key, data);
        assertEquals(201, created.statusCode(), string(created));
        String id = node(created).get("id").asString();
        var persisted = json.readTree(db.queryForObject(
                "SELECT payload FROM SUBMISSION_REVISION WHERE submission_id=? AND revision_no=1", String.class, id));
        var returned = node(get(owner, ROOT + "/" + id)).get("revisions").get(0).get("data");
        assertEquals(persisted, returned);
        assertEquals("<script>fixture()</script>\n둘째 줄", persisted.get("notes").asString());
        assertEquals("합성 이미지\n제보용", persisted.get("imageRights").asString());
        data.put("notes", persisted.get("notes").asString());
        data.put("imageRights", persisted.get("imageRights").asString());
        assertEquals(node(created), node(post(owner, ROOT, key, data)));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?", Integer.class, asset));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void requestSizeBoundariesApplyWithLengthAndChunkedBodies(boolean chunked) throws Exception {
        var owner = member("ROLE_USER");
        String payload = json.writeValueAsString(draft(null));
        String exact = payload + " ".repeat(SubmissionLimits.JSON_BYTES - payload.getBytes(StandardCharsets.UTF_8).length);
        var key = UUID.randomUUID();
        assertEquals(201, postJson(owner, ROOT, key, exact, chunked).statusCode());
        assertEquals(413, postJson(owner, ROOT, key, exact + " ", chunked).statusCode());

        String boundary = "ugc-limit-fixture";
        byte[] file = new byte[SubmissionLimits.FILE_BYTES];
        String first = part(boundary, "file", "image/png");
        String second = part(boundary, "extra", "image/png");
        String end = "\r\n--" + boundary + "--\r\n";
        assertEquals(422, uploadBody(owner, UUID.randomUUID(), boundary, HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofString(first), HttpRequest.BodyPublishers.ofByteArray(file),
                HttpRequest.BodyPublishers.ofString(end)), chunked).statusCode(),
                "10 MiB reaches raster validation");
        assertEquals(413, uploadBody(owner, UUID.randomUUID(), boundary, HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofString(first), HttpRequest.BodyPublishers.ofByteArray(file),
                HttpRequest.BodyPublishers.ofString("a" + end)), chunked).statusCode());

        String between = "\r\n" + second;
        int padding = SubmissionLimits.MULTIPART_BYTES - file.length - first.length() - between.length() - end.length();
        byte[] extra = new byte[padding];
        HttpRequest.BodyPublisher exactMultipart = HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofString(first), HttpRequest.BodyPublishers.ofByteArray(file),
                HttpRequest.BodyPublishers.ofString(between), HttpRequest.BodyPublishers.ofByteArray(extra),
                HttpRequest.BodyPublishers.ofString(end));
        assertEquals(SubmissionLimits.MULTIPART_BYTES, exactMultipart.contentLength());
        assertEquals(422, uploadBody(owner, UUID.randomUUID(), boundary, exactMultipart, chunked).statusCode(),
                "11 MiB reaches multipart field validation");
        HttpRequest.BodyPublisher oversized = HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofString(first), HttpRequest.BodyPublishers.ofByteArray(file),
                HttpRequest.BodyPublishers.ofString(between), HttpRequest.BodyPublishers.ofByteArray(extra),
                HttpRequest.BodyPublishers.ofString("a" + end));
        assertEquals(413, uploadBody(owner, UUID.randomUUID(), boundary, oversized, chunked).statusCode());
        assertEquals(201, upload(owner, UUID.randomUUID(), "image/jpeg", image("jpeg")).statusCode());
    }

    private Map<String, Object> uploadUsage(Member member) {
        return db.queryForMap("""
                SELECT COUNT(*) AS intents,
                    COALESCE(SUM(created_at > UTC_TIMESTAMP(6) - INTERVAL 1 DAY), 0) AS daily,
                    COALESCE(SUM(reserved_bytes), 0) AS reserved
                FROM SUBMISSION_ATTACHMENT WHERE owner_no=?
                """, member.no());
    }

    @Test
    void administratorReadsAreAuthorizedByCurrentDatabaseRoleAndDoNotExposeAccountDetails() throws Exception {
        var owner = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        String id = submit(owner, draft(null));
        String path = adminPath(id);
        assertEquals(401, get(null, ADMIN).statusCode());
        assertEquals(401, get(null, ADMIN+"/access").statusCode());
        assertEquals(403, get(owner, ADMIN+"/access").statusCode());
        assertEquals(204, get(admin, ADMIN+"/access").statusCode());
        String dashboard = "/api/admin/dashboard";
        assertEquals(401, get(null, dashboard).statusCode());
        assertEquals(403, get(owner, dashboard).statusCode());
        var report = get(admin, dashboard);
        assertEquals(200, report.statusCode(), string(report));
        assertEquals(30, node(report).get("days").size());
        assertFalse(string(report).contains("example.invalid"));
        assertEquals(403, get(owner, path).statusCode());
        assertEquals(404, get(admin, adminPath(UUID.randomUUID().toString())).statusCode());
        var detail = get(admin, path);
        assertEquals(200, detail.statusCode(), string(detail));
        assertEquals("private, no-store", detail.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals(owner.no(), node(detail).get("submission").get("owner").longValue());
        assertEquals("MEMBER", node(detail).get("original").get("authorRole").asString());
        assertEquals(1, node(detail).get("current").get("number").intValue());
        assertFalse(string(detail).contains("example.invalid"));
        assertFalse(string(detail).contains("\"password\""));
        assertFalse(string(detail).contains("\"phone\""));
        assertFalse(string(detail).contains("\"address1\""));
        String search = java.net.URLEncoder.encode("合成酒", StandardCharsets.UTF_8);
        assertEquals(200, get(admin, ADMIN+"?status=PENDING&sort=CREATED&q="+search+"&size=1").statusCode());
        assertEquals(422, get(admin, ADMIN+"?size=51").statusCode());
        assertEquals(422, get(admin, ADMIN+"?status=BAD").statusCode());
        assertEquals(422, post(admin,path+"/decisions",UUID.randomUUID(),Map.of(
                "actorNo",owner.no(),"expectedVersion",0,"revisionNo",1,"decision","REJECT","reason","시험")).statusCode());
        db.update("DELETE FROM MEMBER_AUTHORITY WHERE member_no=? AND authority='ROLE_ADMIN'", admin.no());
        assertEquals(403, get(admin, ADMIN+"/access").statusCode());
        assertEquals(403, get(admin, dashboard).statusCode());
        assertEquals(403, get(admin, path).statusCode());
        assertEquals(403, postJson(admin,path+"/decisions",UUID.randomUUID(),"{",false).statusCode());
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?,'ROLE_ADMIN')",admin.no());
        db.update("UPDATE MEMBER SET status='INACTIVE' WHERE no=?",admin.no());
        assertEquals(401, get(admin,ADMIN+"/access").statusCode());
        assertEquals(401, get(admin,path).statusCode());
    }

    @Test
    void adminQueueFiltersStatusNameAndStablePagesWithoutRevisionPayloads() throws Exception {
        var owner = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        var firstDraft = draft(null);
        var secondDraft = draft(null);
        String marker = "검수" + UUID.randomUUID();
        firstDraft.put("sake",Map.of("ja",marker+" 1","ko","합성"));
        secondDraft.put("sake",Map.of("ja",marker+" 2","ko","합성"));
        firstDraft.put("brewery",Map.of("existingNo",1));
        secondDraft.put("brewery",Map.of("proposed",Map.of("ja","null","ko","합성 양조장")));
        secondDraft.put("brand",Map.of("proposed",Map.of("ja","合成銘柄","ko","합성 브랜드")));
        String first = submit(owner,firstDraft);
        String second = submit(owner,secondDraft);
        db.update("UPDATE CATALOG_SUBMISSION SET created_at='2025-01-01 00:00:00',updated_at='2025-01-01 00:00:00' WHERE id IN (?,?)",first,second);
        String url = ADMIN + "?status=PENDING&sort=UPDATED&size=1&q=" + java.net.URLEncoder.encode(marker,StandardCharsets.UTF_8);
        var front = node(get(admin,url));
        var back = node(get(admin,url+"&page=1"));
        assertTrue(front.get("hasMore").booleanValue());
        assertFalse(back.get("hasMore").booleanValue());
        assertEquals(List.of(first,second).stream().sorted(Comparator.reverseOrder()).toList(),
                List.of(front.get("items").get(0).get("id").asString(),back.get("items").get(0).get("id").asString()));
        var existing = node(get(admin,adminPath(first))).path("current").path("brewery");
        assertFalse(existing.path("proposed").booleanValue());
        assertFalse(existing.path("names").path("ja").asString().isBlank());
        var pages = List.of(front,back).stream().map(item -> item.path("items").get(0)).toList();
        var existingRow = pages.stream().filter(row -> first.equals(row.path("id").asString())).findFirst().orElseThrow();
        var proposedRow = pages.stream().filter(row -> second.equals(row.path("id").asString())).findFirst().orElseThrow();
        assertEquals(existing,existingRow.path("brewery"));
        assertEquals("null", proposedRow.path("brewery").path("names").path("ja").asString());
        assertEquals("합성 브랜드", proposedRow.path("brand").path("names").path("ko").asString());
        assertTrue(proposedRow.path("brand").path("proposed").booleanValue());
        assertFalse(proposedRow.path("hasAttachment").booleanValue());
        assertFalse(front.get("items").get(0).has("payload"));
        assertFalse(front.get("items").get(0).has("attachment"));
        assertEquals(0, node(get(admin,url.replace("PENDING","REJECTED"))).get("items").size());
    }

    @Test
    void adminDisplayJoinsStayOutsideThePageAndUsePrimaryKeyLookups() {
        var owner = member("ROLE_USER");
        var heads = new java.util.ArrayList<Object[]>();
        var revisions = new java.util.ArrayList<Object[]>();
        for (int i = 0; i < 200; i++) {
            String id = UUID.randomUUID().toString();
            heads.add(new Object[]{id,owner.no(),id});
            revisions.add(new Object[]{id,owner.no()});
        }
        db.batchUpdate("""
                INSERT INTO CATALOG_SUBMISSION(id,owner_no,status,version,creation_key,payload_hash)
                VALUES (?,?,'PENDING',0,?,REPEAT('0',64))
                """,heads);
        db.batchUpdate("""
                INSERT INTO SUBMISSION_REVISION(submission_id,revision_no,author_no,author_role,revision_kind,payload)
                VALUES (?,1,?,'MEMBER','INITIAL',
                       '{"sake":{"ja":"管理計画テスト","ko":"관리 계획 테스트"},"brewery":{"existingNo":1},"brand":{"existingNo":1}}')
                """,revisions);
        db.update("UPDATE CATALOG_SUBMISSION SET current_revision_no=1 WHERE owner_no=?",owner.no());
        String updated = AdminReviewRepository.listSql(AdminReviewRepository.Status.PENDING, AdminReviewRepository.Sort.UPDATED, false)
                .replace(":status","'PENDING'").replace(":limit","51").replace(":offset","0");
        String previous = """
                SELECT s.*, j.id AS job_id,j.state AS job_state,j.active_submission IS NOT NULL AS job_active,
                       j.attempts AS job_attempts,j.failure_code AS job_failure
                FROM (
                    SELECT s.id,s.owner_no,s.status,s.version,s.current_revision_no,s.created_at,s.updated_at,
                           CASE WHEN JSON_TYPE(r.payload->'$.sake.ja')='STRING' THEN r.payload->>'$.sake.ja' END AS name_ja,
                           CASE WHEN JSON_TYPE(r.payload->'$.sake.ko')='STRING' THEN r.payload->>'$.sake.ko' END AS name_ko
                    FROM CATALOG_SUBMISSION s
                    JOIN SUBMISSION_REVISION r ON r.submission_id=s.id AND r.revision_no=s.current_revision_no
                    WHERE s.status='PENDING'
                    ORDER BY s.updated_at DESC,s.id DESC LIMIT 51
                ) s LEFT JOIN SUBMISSION_IMAGE_APPROVAL_JOB j ON j.id=(
                    SELECT MAX(recent.id) FROM SUBMISSION_IMAGE_APPROVAL_JOB recent WHERE recent.submission_id=s.id)
                ORDER BY s.updated_at DESC,s.id DESC
                """;
        var before = db.queryForList(previous);
        var after = db.queryForList(updated);
        assertEquals(51,after.size());
        assertEquals(before.stream().map(row -> row.get("id")).toList(),after.stream().map(row -> row.get("id")).toList());
        String plan = db.queryForObject("EXPLAIN ANALYZE " + updated,String.class);
        assertNotNull(plan);
        assertTrue(plan.contains("Limit: 51") && plan.contains("index lookup on br using PRIMARY") &&
                plan.contains("index lookup on bd using PRIMARY"),plan);
        var oldTimes = new long[25];
        var newTimes = new long[25];
        for (int i = 0; i < oldTimes.length; i++) {
            long start = System.nanoTime();
            db.queryForList(previous);
            long middle = System.nanoTime();
            db.queryForList(updated);
            oldTimes[i] = middle-start;
            newTimes[i] = System.nanoTime()-middle;
        }
        java.util.Arrays.sort(oldTimes);
        java.util.Arrays.sort(newTimes);
        System.out.println("Admin queue SQL median µs (51 rows, 25 runs): previous="+oldTimes[12]/1000
                +", relation fields="+newTimes[12]/1000);
    }

    @Test
    void relationNamesPreserveLiteralNullAndIgnoreMissingOrNonStringJson() throws Exception {
        var admin = member("ROLE_ADMIN");
        for (String korean : List.of("null", "missing", "number", "literal")) {
            var owner = member("ROLE_USER");
            var draft = draft(null);
            String name = "relation-" + UUID.randomUUID();
            draft.put("sake",Map.of("ja",name,"ko",name));
            var names = Map.of("proposed",Map.of("ja","合成","ko","합성"));
            draft.put("brewery",names);
            draft.put("brand",names);
            String id = submit(owner,draft);
            String changed = switch (korean) {
                case "null" -> "JSON_SET(payload,'$.brewery.proposed.ko',CAST('null' AS JSON),'$.brand.proposed.ko',CAST('null' AS JSON))";
                case "missing" -> "JSON_REMOVE(payload,'$.brewery.proposed.ko','$.brand.proposed.ko')";
                case "number" -> "JSON_SET(payload,'$.brewery.proposed.ko',7,'$.brand.proposed.ko',JSON_ARRAY('test'))";
                default -> "JSON_SET(payload,'$.brewery.proposed.ko','null','$.brand.proposed.ko','null')";
            };
            db.update("UPDATE SUBMISSION_REVISION SET payload="+changed+" WHERE submission_id=?",id);
            var detail = node(get(admin,adminPath(id)));
            var list = node(get(admin,ADMIN+"?q="+name)).path("items").get(0);
            for (String relation : List.of("brewery","brand")) {
                var selected = detail.path("current").path(relation);
                assertEquals(selected,detail.path("original").path(relation));
                assertEquals(selected,list.path(relation));
                assertTrue(selected.path("proposed").booleanValue());
                assertEquals("合成",selected.path("names").path("ja").asString());
                if ("literal".equals(korean)) assertEquals("null",selected.path("names").path("ko").asString());
                else assertTrue(selected.path("names").path("ko").isNull(),selected.toString());
            }
        }
    }

    @Test
    void administratorRevisionPreservesOriginalAndCannotInventConsentOrMoveAttachments() throws Exception {
        var owner = member("ROLE_USER");
        var other = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        String asset = uploadedAsset(owner);
        String foreign = uploadedAsset(other);
        var original = draft(asset);
        original.put("imageRights","첫째 줄\n둘째 줄");
        String id = submit(owner, original);
        submit(other,draft(foreign));
        var changed = new LinkedHashMap<>(original);
        changed.put("notes","수정\r\n설명");
        changed.put("imageRights","다른 근거");
        assertEquals(422, reviseAsAdmin(admin,id,0,changed).statusCode());
        changed.put("imageRights","첫째 줄\n둘째 줄");
        changed.put("imageConsent",false);
        assertEquals(422, reviseAsAdmin(admin,id,0,changed).statusCode());
        changed.put("imageConsent",true);
        changed.put("attachmentId",foreign);
        assertEquals(422, reviseAsAdmin(admin,id,0,changed).statusCode());
        changed.put("attachmentId",asset);
        assertEquals(422, postJson(admin,adminPath(id)+"/revisions",null,
                "{\"expectedVersion\":0,\"expectedVersion\":0,\"reason\":\"검수\",\"data\":"
                + json.writeValueAsString(changed)+"}",false).statusCode());
        changed.put("capacityMl", "720");
        assertEquals(422, reviseAsAdmin(admin,id,0,changed).statusCode());
        changed.remove("capacityMl");
        assertEquals(409, reviseAsAdmin(admin,id,1,changed).statusCode());
        assertEquals(201, reviseAsAdmin(admin,id,0,changed).statusCode());
        var detail = node(get(admin,adminPath(id)));
        assertEquals(2,detail.get("current").get("number").intValue());
        assertEquals(1,detail.get("current").get("parent").intValue());
        assertEquals("ADMIN",detail.get("current").get("authorRole").asString());
        assertEquals(admin.no(),detail.get("current").get("authorNo").longValue());
        assertEquals("수정\n설명",detail.get("current").get("data").get("notes").asString());
        assertEquals("검수 수정",detail.get("events").get(1).get("reason").asString());
        assertEquals("VERIFIED",detail.get("current").get("attachment").get("stagingState").asString());
        assertTrue(detail.get("original").get("data").get("notes").isNull());
        var without = draft(null);
        assertEquals(201,reviseAsAdmin(admin,id,1,without).statusCode());
        assertEquals(1,node(get(admin,adminPath(id))).get("previous").size());
        assertEquals(422,reviseAsAdmin(admin,id,2,original).statusCode());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?",Integer.class,asset));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM SAKE WHERE name_ja='合成酒'",Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM CREDIT_LEDGER WHERE member_no IN (?,?)",Integer.class,owner.no(),admin.no()));
    }

    @Test
    void adminDecisionsReplayAndDoNotCarryReviewAcrossUserRevisions() throws Exception {
        var owner = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        String id = submit(owner,draft(null));
        UUID key = UUID.randomUUID();
        assertEquals(422, decideAsAdmin(admin,id,key,"APPROVE",0,1).statusCode());
        assertEquals(422, decideAsAdmin(admin,id,key,0,0,1).statusCode());
        assertEquals(409, decideAsAdmin(admin,id,key,"REJECT",0,2).statusCode());
        var change = decideAsAdmin(admin,id,key,"REQUEST_REVISION",0,1);
        assertEquals(200, change.statusCode(), string(change));
        assertEquals("NEEDS_REVISION",node(change).get("status").asString());
        assertEquals(409,reviseAsAdmin(admin,id,1,draft(null)).statusCode());
        assertEquals(201,post(owner,ROOT+"/"+id+"/revisions",null,
                Map.of("expectedVersion",1,"data",draft(null))).statusCode());
        assertEquals(node(change),node(decideAsAdmin(admin,id,key,"REQUEST_REVISION",0,1)));
        assertEquals(409,decideAsAdmin(admin,id,key,"REJECT",2,2).statusCode());
        assertEquals(409,decideAsAdmin(admin,id,UUID.randomUUID(),"REJECT",2,1).statusCode());
        assertEquals(200,decideAsAdmin(admin,id,UUID.randomUUID(),"REJECT",2,2).statusCode());
        assertEquals(409,decideAsAdmin(admin,id,UUID.randomUUID(),"REJECT",3,2).statusCode());
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_REVIEW_DECISION WHERE submission_id=?",Integer.class,id));
        assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_EVENT WHERE submission_id=?",Integer.class,id));
    }

    @Test
    void decisionLedgerWriteFailureRollsBackStateAndAudit() throws Exception {
        var owner = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        String id = submit(owner,draft(null));
        UUID key = UUID.randomUUID();
        db.execute("ALTER TABLE SUBMISSION_REVIEW_DECISION ADD CONSTRAINT fixture_review_failure CHECK (request_key <> '"+key+"')");
        try {
            var failed = decideAsAdmin(admin,id,key,"REJECT",0,1);
            assertEquals(500,failed.statusCode());
            assertFalse(string(failed).contains("fixture_review_failure"));
        } finally {
            db.execute("ALTER TABLE SUBMISSION_REVIEW_DECISION DROP CHECK fixture_review_failure");
        }
        assertEquals("PENDING",db.queryForObject("SELECT status FROM CATALOG_SUBMISSION WHERE id=?",String.class,id));
        assertEquals(0L,db.queryForObject("SELECT version FROM CATALOG_SUBMISSION WHERE id=?",Long.class,id));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_EVENT WHERE submission_id=?",Integer.class,id));
        assertEquals(200,decideAsAdmin(admin,id,key,"REJECT",0,1).statusCode());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "REVISION,CANCEL", "REJECT,CANCEL", "REQUEST_REVISION,CANCEL",
            "REJECT,REQUEST_REVISION", "REVISION,REJECT", "REJECT,RESUBMIT"
    })
    void reviewStateRacesCommitExactlyOneOperation(String firstAction, String secondAction) throws Exception {
        var owner = member("ROLE_USER");
        var first = member("ROLE_ADMIN");
        var second = member("ROLE_ADMIN");
        String id = submit(owner,draft(null));
        if ("RESUBMIT".equals(secondAction)) {
            assertEquals(200,decideAsAdmin(first,id,UUID.randomUUID(),"REQUEST_REVISION",0,1).statusCode());
        }
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> {
                gate.await();
                if ("RESUBMIT".equals(secondAction)) return decideAsAdmin(first,id,UUID.randomUUID(),"REJECT",1,1).statusCode();
                return raceAction(first,id,firstAction);
            });
            var b = pool.submit(() -> {
                gate.await();
                if ("RESUBMIT".equals(secondAction)) return post(owner,ROOT+"/"+id+"/revisions",null,
                        Map.of("expectedVersion",1,"data",draft(null))).statusCode();
                return raceAction("CANCEL".equals(secondAction)?owner:second,id,secondAction);
            });
            gate.countDown();
            var codes = List.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS));
            assertEquals(1,Collections.frequency(codes,409),codes.toString());
            assertTrue(codes.contains(200)||codes.contains(201),codes.toString());
        }
        int expected = "RESUBMIT".equals(secondAction)?2:1;
        assertEquals((long)expected,db.queryForObject("SELECT version FROM CATALOG_SUBMISSION WHERE id=?",Long.class,id));
        assertEquals(expected+1,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_EVENT WHERE submission_id=?",Integer.class,id));
    }

    @Test
    void roleRevocationCommittedWhileDecisionWaitsPreventsAuditOrStateChange() throws Exception {
        var owner = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        String id = submit(owner,draft(null));
        var revoked = new CountDownLatch(1);
        var finishRevocation = new CountDownLatch(1);
        var transaction = new org.springframework.transaction.support.TransactionTemplate(manager);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var revoke = pool.submit(() -> transaction.executeWithoutResult(status -> {
                db.update("DELETE FROM MEMBER_AUTHORITY WHERE member_no=? AND authority='ROLE_ADMIN'",admin.no());
                revoked.countDown();
                await(finishRevocation);
            }));
            assertTrue(revoked.await(10,TimeUnit.SECONDS));
            var decision = pool.submit(() -> decideAsAdmin(admin,id,UUID.randomUUID(),"REJECT",0,1));
            try {
                boolean waiting = false;
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!waiting && System.nanoTime() < deadline && !decision.isDone()) {
                    waiting = db.queryForObject("""
                            SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE ID<>CONNECTION_ID()
                            AND INFO LIKE '%MEMBER_AUTHORITY%' AND INFO LIKE '%FOR SHARE%'
                            """,Integer.class) > 0;
                    if (!waiting) Thread.sleep(20);
                }
                assertTrue(waiting, "live decision did not wait for the role row");
            } finally {
                finishRevocation.countDown();
            }
            revoke.get(10,TimeUnit.SECONDS);
            assertEquals(403,decision.get(10,TimeUnit.SECONDS).statusCode());
        }
        assertEquals("PENDING",db.queryForObject("SELECT status FROM CATALOG_SUBMISSION WHERE id=?",String.class,id));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_EVENT WHERE submission_id=?",Integer.class,id));
    }

    @Test
    void adminPreviewRechecksAuthorityAccountRightsAndIntegrityAfterRead() throws Exception {
        var owner = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        String asset = uploadedAsset(owner);
        String id = submit(owner,draft(asset));
        String other = submit(owner,draft(null));
        String path = adminPath(id)+"/attachments/"+asset;
        var ok = get(admin,path);
        assertEquals(200,ok.statusCode(),string(ok));
        assertEquals("image/png",ok.headers().firstValue("Content-Type").orElseThrow());
        assertEquals(ok.body().length,ok.headers().firstValueAsLong("Content-Length").orElseThrow());
        assertEquals("nosniff",ok.headers().firstValue("X-Content-Type-Options").orElseThrow());
        assertEquals(403,get(owner,path).statusCode());
        assertEquals(404,get(admin,adminPath(other)+"/attachments/"+asset).statusCode());
        assertEquals(404,get(admin,adminPath(id)+"/attachments/invalid").statusCode());
        staging.afterRead = () -> db.update("DELETE FROM MEMBER_AUTHORITY WHERE member_no=? AND authority='ROLE_ADMIN'",admin.no());
        try { assertImageDenied(403,get(admin,path)); }
        finally { staging.afterRead = () -> {}; }
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?,'ROLE_ADMIN')",admin.no());
        staging.afterRead = () -> db.update("UPDATE MEMBER SET status='INACTIVE' WHERE no=?",admin.no());
        try { assertImageDenied(401,get(admin,path)); }
        finally { staging.afterRead = () -> {}; }
        db.update("UPDATE MEMBER SET status='ACTIVE' WHERE no=?",admin.no());
        staging.afterRead = () -> { throw new IOException("fixture service unavailable"); };
        try { assertImageDenied(503,get(admin,path)); }
        finally { staging.afterRead = () -> {}; }
        String key = db.queryForObject("SELECT object_key FROM IMAGE_OBJECT WHERE asset_id=?",String.class,asset);
        var original = staging.objects.get(key);
        staging.objects.put(key,new ImageStorage.Payload(original.contentType(),original.cacheControl(),original.declaredSha256()+"invalid",original.bytes()));
        assertImageDenied(503,get(admin,path));
        staging.objects.put(key,original);
        images.revalidate(UUID.fromString(asset),ImageStores.Area.STAGING);
        byte[] corrupt = original.bytes().clone();
        corrupt[0] ^= 1;
        staging.objects.put(key,new ImageStorage.Payload(original.contentType(),original.cacheControl(),original.declaredSha256(),corrupt));
        assertImageDenied(503,get(admin,path));
        staging.objects.put(key,original);
        images.revalidate(UUID.fromString(asset),ImageStores.Area.STAGING);
        staging.afterRead = () -> db.update("""
                INSERT INTO IMAGE_RIGHTS_EVENT(asset_id,decision,scope,evidence_ref,decided_by)
                VALUES (?,'REVOKED','PUBLIC_WEB','fixture','fixture')
                """,asset);
        try { assertImageDenied(404,get(admin,path)); }
        finally { staging.afterRead = () -> {}; }
        assertEquals(404,get(admin,path).statusCode());
    }

    @Test
    void ownerAndAdminSharePrivatePreviewLimitAndReleaseIt() throws Exception {
        var owner = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        String asset = uploadedAsset(owner);
        String id = submit(owner,draft(asset));
        String adminPreview = adminPath(id)+"/attachments/"+asset;
        String ownerPreview = ROOT+"/"+id+"/attachments/"+asset;
        var started = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        staging.afterRead = () -> { started.countDown(); await(release); };
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> get(admin,adminPreview));
            var b = pool.submit(() -> get(owner,ownerPreview));
            try {
                assertTrue(started.await(10,TimeUnit.SECONDS));
                assertImageDenied(503,get(admin,adminPreview));
            } finally {
                release.countDown();
            }
            assertEquals(200,a.get(10,TimeUnit.SECONDS).statusCode());
            assertEquals(200,b.get(10,TimeUnit.SECONDS).statusCode());
        } finally {
            staging.afterRead = () -> {};
        }
        assertEquals(200,get(admin,adminPreview).statusCode());
        assertEquals(200,decideAsAdmin(admin,id,UUID.randomUUID(),"REJECT",0,1).statusCode());
        assertImageDenied(404,get(admin,adminPreview));
    }

    @Test
    void adminQueueSearchDistinguishesNullFromTextAndKeepsBinaryLikeAndFullNames() throws Exception {
        var admin = member("ROLE_ADMIN");
        String jsonNull = searchFixture("空欄", "비어 있음", null);
        String missing = searchFixture("省略", "생략", null);
        db.update("""
                UPDATE SUBMISSION_REVISION SET payload=JSON_REMOVE(payload,'$.sake.kana')
                WHERE submission_id=? AND revision_no=1
                """, missing);
        String upper = searchFixture("銘柄Null試験", "대문자", "カナ");
        String lower = searchFixture("銘柄試験", "한글null시험", "テスト");
        String kana = searchFixture("試飲", "시음", "かなnull試行");
        String literal = searchFixture("試験%_!末", "평범한 이름", "ひらがな");
        String wildcard = searchFixture("試験ABC!末", "비교 이름", "ヒラガナ");
        String ja = "始日" + "酒".repeat(496) + "終日";
        String ko = "첫한" + "술".repeat(996) + "끝한";
        String fullKana = "はじ" + "さ".repeat(496) + "おわ";
        String longNames = searchFixture(ja, ko, fullKana);
        var fixtures = List.of(jsonNull, missing, upper, lower, kana, literal, wildcard, longNames);
        db.update("""
                UPDATE CATALOG_SUBMISSION SET created_at='2025-01-01',updated_at='2025-01-01'
                WHERE id IN (?,?,?)
                """, upper, lower, kana);
        for (String query : List.of("null", "nu", "n")) {
            assertEquals(List.of(lower,kana).stream().sorted(Comparator.reverseOrder()).toList(),
                    queueFixtureIds(queue(admin, query, "status=PENDING&size=50"), fixtures),query);
        }
        for (String query : List.of("ul", "ll", "u", "l")) {
            assertEquals(List.of(upper,lower,kana).stream().sorted(Comparator.reverseOrder()).toList(),
                    queueFixtureIds(queue(admin, query, "status=PENDING&size=50"), fixtures),query);
        }
        assertEquals(List.of(upper), queueFixtureIds(queue(admin, "Null", "size=50"),fixtures));
        assertEquals(List.of(literal), queueFixtureIds(queue(admin, "%_!", "size=50"),fixtures));
        assertEquals(List.of(literal), queueFixtureIds(queue(admin, "ひらがな", "size=50"),fixtures));
        assertEquals(List.of(wildcard), queueFixtureIds(queue(admin, "ヒラガナ", "size=50"),fixtures));
        assertEquals(List.of(literal), queueFixtureIds(queue(admin, "평범한 이름", "size=50"),fixtures));
        for (String query : List.of("始日","終日","첫한","끝한","はじ","おわ")) {
            var page = queue(admin, query, "size=50");
            assertEquals(List.of(longNames), queueFixtureIds(page,fixtures),query);
            for (var item : page.path("items")) {
                if (longNames.equals(item.path("id").asString())) {
                    assertEquals(ja,item.path("nameJa").asString());
                    assertEquals(ko,item.path("nameKo").asString());
                }
            }
        }
        var front = queue(admin, "null", "status=PENDING&sort=UPDATED&size=1");
        var back = queue(admin, "null", "status=PENDING&sort=UPDATED&size=1&page=1");
        assertEquals(1,front.path("items").size());
        assertEquals(1,back.path("items").size());
        assertTrue(front.path("hasMore").booleanValue());
        assertFalse(back.path("hasMore").booleanValue());
        assertEquals(List.of(lower,kana).stream().sorted(Comparator.reverseOrder()).toList(),
                List.of(front.path("items").get(0).path("id").asString(),back.path("items").get(0).path("id").asString()));
        assertTrue(queueFixtureIds(queue(admin,"null","status=REJECTED&size=50"),fixtures).isEmpty());
    }

    private String searchFixture(String ja, String ko, String kana) throws Exception {
        var data = draft(null);
        var names = new LinkedHashMap<String,Object>();
        names.put("ja",ja);
        names.put("ko",ko);
        names.put("kana",kana);
        data.put("sake",names);
        return submit(member("ROLE_USER"),data);
    }

    private JsonNode queue(Member admin, String query, String params) throws Exception {
        var response = get(admin,ADMIN+"?"+params+"&q="+java.net.URLEncoder.encode(query,StandardCharsets.UTF_8));
        assertEquals(200,response.statusCode(),string(response));
        return node(response);
    }

    private static List<String> queueFixtureIds(JsonNode page, List<String> fixtures) {
        var ids = new java.util.ArrayList<String>();
        for (var item : page.path("items")) {
            String id = item.path("id").asString();
            if (fixtures.contains(id)) ids.add(id);
        }
        return ids;
    }

    @Test
    void duplicateSearchUsesCurrentRevisionAndQueriesBoundedSeedCandidates() throws Exception {
        var owner = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        var sample = db.queryForMap("SELECT name_ja,name_ko,brewery_no,brand_no,sake_type FROM SAKE WHERE no=1");
        var kana = db.queryForObject("""
                SELECT LEFT(name_kana,2) AS prefix FROM SAKE WHERE CHAR_LENGTH(name_kana)>2
                GROUP BY prefix HAVING COUNT(*)>=25 ORDER BY COUNT(*) DESC,prefix LIMIT 1
                """,String.class);
        String id = submit(owner,draft(null));
        var data = draft(null);
        data.put("sake",Map.of("ja",sample.get("name_ja"),"ko",sample.get("name_ko"),"kana",kana));
        data.put("brewery",Map.of("existingNo",sample.get("brewery_no")));
        data.put("brand",Map.of("existingNo",sample.get("brand_no")));
        data.put("designation",sample.get("sake_type"));
        data.put("capacityMl",720);
        data.put("variant","합성 에디션");
        assertEquals(201,reviseAsAdmin(admin,id,0,data).statusCode());
        var response = get(admin,adminPath(id)+"/duplicates");
        assertEquals(200,response.statusCode(),string(response));
        var result = node(response);
        assertEquals(2,result.get("currentRevision").intValue());
        assertEquals(20,result.get("candidates").size());
        var top = result.get("candidates").get(0);
        assertEquals(1L,top.get("catalog").get("no").longValue());
        assertTrue(top.get("matchReasons").toString().contains("EXACT_JA"));
        assertFalse(top.get("sourceIdentifiers").isEmpty());
        assertEquals(720,result.get("submittedCapacityMl").intValue());
        assertTrue(result.get("unavailableCatalogFields").toString().contains("variant"));

        String authUrl = System.getenv("AUTH_TEST_JDBC_URL");
        assertTrue(authUrl.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?"));
        var seed = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                authUrl.replace("/sakezuki_auth_it","/sakezuki_catalog_it"),
                System.getenv("AUTH_TEST_DB_USER"),System.getenv("AUTH_TEST_DB_PASSWORD"));
        var flyway = org.flywaydb.core.Flyway.configure().dataSource(seed).target("12").cleanDisabled(false).load();
        flyway.clean();
        flyway.migrate();
        assertEquals(10_337,new JdbcTemplate(seed).queryForObject("SELECT COUNT(*) FROM SAKE",Integer.class));
        var named = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(seed);
        SubmissionInput draft = json.readValue(json.writeValueAsString(data),SubmissionInput.class);
        var plan = named.queryForObject("EXPLAIN ANALYZE "+AdminReviewRepository.duplicatesSql(draft),
                AdminReviewRepository.duplicateParameters(draft),String.class);
        assertNotNull(plan);
        assertFalse(plan.contains("Materialize"),plan);
        assertTrue(plan.contains("Limit: 20 row(s)"),plan);
        System.out.println("Admin duplicate fixture plan (10,337 seed rows): "+plan.replace('\n',' '));
    }

    @Test
    void duplicateSearchRanksProposedBreweryAndBrandBeforeLimit() throws Exception {
        var admin = member("ROLE_ADMIN");
        var sample = db.queryForMap("""
                SELECT s.brewery_no,s.brand_no,br.name_ja AS brewery_ja,br.name_ko AS brewery_ko,
                       bd.name_ja AS brand_ja,bd.name_ko AS brand_ko
                FROM SAKE s JOIN BREWERY br ON br.no=s.brewery_no JOIN BRAND bd ON bd.no=s.brand_no
                WHERE s.no=9394
                """);
        assertTrue(db.queryForObject("SELECT COUNT(*) FROM SAKE WHERE name_kana LIKE 'でん%'",Integer.class) > 20);
        var data = draft(null);
        data.put("sake",Map.of("ja","順位検証用合成酒","ko","순위 검증용 합성주","kana","でん"));
        data.put("brewery",Map.of("existingNo",sample.get("brewery_no")));
        var existing = duplicateFixture(admin,data);
        assertEquals(20,existing.size());
        assertTrue(candidate(existing,9394).path("matchReasons").toString().contains("\"BREWERY\""));
        assertTrue(candidate(existing,9394).path("matchReasons").toString().contains("\"PREFIX_KANA\""));

        data.put("brewery",proposed(sample.get("brewery_ja"),"다른 양조장"));
        assertEquals(existing,duplicateFixture(admin,data));
        data.put("brewery",proposed("別の蔵",sample.get("brewery_ko")));
        assertEquals(existing,duplicateFixture(admin,data));
        data.put("sake",Map.of("ja","順位検証用合成酒","ko","순위 검증용 합성주","kana","  テン  "));
        assertEquals(existing,duplicateFixture(admin,data));
        data.put("sake",Map.of("ja","順位検証用合成酒","ko","순위 검증용 합성주","kana","でん"));
        data.put("brewery",proposed(sample.get("brewery_ja")+" ","다른 양조장"));
        assertNull(candidate(duplicateFixture(admin,data),9394));
        data.put("brewery",proposed("無関係の蔵","일치하지 않는 양조장"));
        var unmatched = duplicateFixture(admin,data);
        assertEquals(20,unmatched.size());
        assertNull(candidate(unmatched,9394));
        assertTrue(unmatched.get(0).path("reviewDifferences").toString().contains("\"BREWERY\""));

        data.put("brand",proposed(sample.get("brand_ja"),"다른 브랜드"));
        var brandJa = duplicateFixture(admin,data);
        assertTrue(candidate(brandJa,9394).path("matchReasons").toString().contains("\"BRAND\""));
        data.put("brand",proposed("別銘柄",sample.get("brand_ko")));
        assertEquals(brandJa,duplicateFixture(admin,data));
        assertEquals(20,brandJa.size());

        String name = "無銘柄" + UUID.randomUUID();
        long no = catalogFixture(name,sample.get("brewery_no"));
        try {
            data.put("sake",Map.of("ja",name,"ko","브랜드 없음"));
            var brandless = candidate(duplicateFixture(admin,data),no);
            assertTrue(brandless.path("catalog").path("brandNo").isNull());
            assertTrue(brandless.path("reviewDifferences").toString().contains("\"BRAND\""));
            assertFalse(brandless.path("matchReasons").toString().contains("\"BRAND\""));
        } finally {
            db.update("DELETE FROM SAKE WHERE no=?",no);
        }
    }

    @Test
    void duplicateSearchReportsWhenOrderedExternalSourcesAreTruncated() throws Exception {
        var admin = member("ROLE_ADMIN");
        String name = "出典上限" + UUID.randomUUID();
        var data = draft(null);
        data.put("sake",Map.of("ja",name,"ko","출처 한도"));
        String id = submit(member("ROLE_USER"),data);
        var empty = duplicateResult(admin,id);
        assertTrue(empty.path("candidates").isEmpty());
        assertFalse(empty.path("sourcesTruncated").booleanValue());
        long first = catalogFixture(name,1);
        long second = catalogFixture(name,1);
        try {
            assertSourceCounts(duplicateResult(admin,id),0,0,false);
            for (int i=198;i>=0;i--) addSource(first,i);
            assertSourceCounts(duplicateResult(admin,id),199,0,false);
            addSource(second,0);
            assertSourceCounts(duplicateResult(admin,id),199,1,false);
            addSource(first,199);
            assertSourceCounts(duplicateResult(admin,id),200,0,true);
            for (int i=200;i<205;i++) addSource(first,i);
            var capped = duplicateResult(admin,id);
            assertSourceCounts(capped,200,0,true);
            assertEquals(first,capped.path("candidates").get(0).path("catalog").path("no").longValue());
            assertEquals(second,capped.path("candidates").get(1).path("catalog").path("no").longValue());
            var sources = capped.path("candidates").get(0).path("sourceIdentifiers");
            assertEquals(sourceKey(first,0),sources.get(0).path("externalKey").asString());
            assertEquals(sourceKey(first,199),sources.get(199).path("externalKey").asString());
            assertEquals("BREWERY_OFFICIAL",sources.get(0).path("system").asString());
        } finally {
            db.update("DELETE FROM SAKE_SOURCE WHERE sake_no IN (?,?)",first,second);
            db.update("DELETE FROM SAKE WHERE no IN (?,?)",first,second);
        }
    }

    private JsonNode duplicateFixture(Member admin, Map<String,Object> data) throws Exception {
        return duplicateResult(admin,submit(member("ROLE_USER"),data)).path("candidates");
    }

    private JsonNode duplicateResult(Member admin,String id) throws Exception {
        var response = get(admin,adminPath(id)+"/duplicates");
        assertEquals(200,response.statusCode(),string(response));
        return node(response);
    }

    private static JsonNode candidate(JsonNode rows,long no) {
        for (var row : rows) if (row.path("catalog").path("no").longValue()==no) return row;
        return null;
    }

    private static Map<String,Object> proposed(Object ja,Object ko) {
        return Map.of("proposed",Map.of("ja",ja,"ko",ko));
    }

    private static final String SAKES = "/api/admin/sakes";

    @Test
    void imageRightsDirectoryFiltersBeforeCursorAndRequiresCurrentAdmin() throws Exception {
        var admin = member("ROLE_ADMIN");
        var user = member("ROLE_USER");
        String route = SAKES + "/image-rights";
        assertEquals(401, get(null, route).statusCode());
        assertEquals(403, get(user, route).statusCode());
        assertEquals(503, get(admin, route).statusCode());
        doReturn(true).when(reviewPolicy).enabled();
        String prefix = "権利検索" + UUID.randomUUID();
        for (int i = 0; i < 21; i++) catalogFixture(prefix + "-" + i, 1);
        long legacy = catalogFixture(prefix + "-legacy", 1);
        db.update("UPDATE SAKE SET name_ko='권리 조회 합성',image_url='https://example.invalid/old.png' WHERE no=?",legacy);
        String encoded = java.net.URLEncoder.encode(prefix, java.nio.charset.StandardCharsets.UTF_8);
        var response = get(admin, route + "?state=NONE&source=NONE&image=false&q=" + encoded);
        assertEquals(200, response.statusCode(), string(response));
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        var page = node(response);
        assertEquals(20, page.get("items").size());
        long after = page.get("next").asLong();
        var second = node(get(admin, route + "?state=NONE&source=NONE&q=" + encoded + "&after=" + after));
        assertEquals(1, second.get("items").size());
        assertTrue(second.get("items").get(0).get("no").asLong() > after);
        assertEquals(legacy, node(get(admin, route + "?q=%23" + legacy + "&source=LEGACY&state=UNKNOWN&image=true"))
                .get("items").get(0).get("no").asLong());
        assertEquals(1, node(get(admin, route + "?q=" + java.net.URLEncoder.encode("권리 조회 합성",
                java.nio.charset.StandardCharsets.UTF_8))).get("items").size());
        String brewery = db.queryForObject("SELECT name_ja FROM BREWERY WHERE no=1",String.class);
        assertFalse(node(get(admin, route + "?q=" + java.net.URLEncoder.encode(brewery,
                java.nio.charset.StandardCharsets.UTF_8))).get("items").isEmpty());
        assertEquals(0, node(get(admin, SAKES + "/" + legacy + "/image-rights")).get("events").size());
        assertEquals(422, get(admin, route + "?state=INVALID").statusCode());
        db.update("DELETE FROM MEMBER_AUTHORITY WHERE member_no=?", admin.no());
        assertEquals(403, get(admin, route).statusCode());
        assertEquals(403, get(admin, SAKES + "/" + legacy + "/image-rights").statusCode());
    }

    @Test
    void catalogImageUsesVerifiedPublicationAndProtectsSharedObjects() throws Exception {
        var admin = member("ROLE_ADMIN");
        var user = member("ROLE_USER");
        long sake = catalogFixture("代表" + UUID.randomUUID(),1);
        long other = catalogFixture("共用" + UUID.randomUUID(),1);
        String route = SAKES + "/" + sake + "/image";
        assertEquals(403,get(user,route).statusCode());
        var start = Map.of("expectedVersion", imageVersion(admin,route), "sourceUrl","https://example.invalid/source");
        UUID key = UUID.randomUUID();
        assertEquals(503,post(admin,route+"/jobs",key,start).statusCode());
        doReturn(true).when(reviewPolicy).enabled();
        var first = post(admin,route+"/jobs",key,start);
        assertEquals(200,first.statusCode(),string(first));
        assertEquals(node(first),node(post(admin,route+"/jobs",key,start)));
        String id = node(first).get("id").asString();
        assertEquals(422,catalogImageUpload(admin,id,"png",image("jpeg")).statusCode());
        assertEquals(413,catalogImageUpload(admin,id,"png",new byte[10*1024*1024+1]).statusCode());
        // 업로드 입력 해시가 예약되면 다른 바이트에는 새 작업이 필요하다.
        assertEquals(409,catalogImageUpload(admin,id,"png",image("png")).statusCode());
        sakeImages.cancel(admin.no(),sake,UUID.fromString(id));
        var next = post(admin,route+"/jobs",UUID.randomUUID(),start);
        String job = node(next).get("id").asString();
        var uploaded = catalogImageUpload(admin,job,"png",image("png"));
        assertEquals(200,uploaded.statusCode(),string(uploaded));
        assertEquals("REVIEW",node(uploaded).get("state").asString());
        assertEquals(200,catalogImageUpload(admin,job,"png",image("png")).statusCode());
        assertEquals(200,get(admin,route+"/jobs/"+job+"/preview").statusCode());
        assertEquals(404,get(null,"/api/images/sakes/"+sake+"/"+job).statusCode());
        String approve = route+"/jobs/"+job+"/approval";
        assertEquals(422,post(admin,approve,null,Map.of("decision","DENIED","scope","PUBLIC_WEB")).statusCode());

        var rights = catalogRights();
        db.execute("""
                ALTER TABLE SAKE_CHANGE_HISTORY ADD CONSTRAINT catalog_image_history_failure
                CHECK (JSON_UNQUOTE(JSON_EXTRACT(changes, '$.primaryImage.after')) <> '%s')
                """.formatted(job));
        try {
            assertEquals(500,post(admin,approve,null,rights).statusCode());
            assertEquals(404,get(null,"/api/images/sakes/"+sake+"/"+job).statusCode());
        } finally { db.execute("ALTER TABLE SAKE_CHANGE_HISTORY DROP CHECK catalog_image_history_failure"); }
        assertEquals(200,post(admin,route+"/jobs/"+job+"/retry",null,Map.of()).statusCode());
        assertEquals(200,post(admin,approve,null,rights).statusCode());
        assertEquals(200,get(null,"/api/images/sakes/"+sake+"/"+job).statusCode());
        var rightsDetail = node(get(admin, SAKES + "/" + sake + "/image-rights"));
        assertEquals("PUBLIC", rightsDetail.get("item").get("publicState").asString());
        assertEquals("ADMIN", rightsDetail.get("item").get("sourceType").asString());
        assertEquals("example.invalid", rightsDetail.get("sourceHost").asString());
        assertTrue(rightsDetail.get("events").get(0).get("hasEvidence").asBoolean());
        assertFalse(rightsDetail.toString().contains("격리 테스트 공개 허가"));
        publication.publishPrimary(other,UUID.fromString(job));
        var remove = Map.of("expectedVersion",imageVersion(admin,route),"reason","중복 대표 이미지 연결 제거");
        UUID removeKey = UUID.randomUUID();
        assertEquals(200,post(admin,route+"/remove",removeKey,remove).statusCode());
        assertEquals(200,post(admin,route+"/remove",removeKey,remove).statusCode());
        assertEquals(404,get(null,"/api/images/sakes/"+sake+"/"+job).statusCode());
        assertEquals(200,get(null,"/api/images/sakes/"+other+"/"+job).statusCode());
        sakeImages.reap();
        assertEquals(200,get(null,"/api/images/sakes/"+other+"/"+job).statusCode());
        var removed = node(get(admin, SAKES + "/" + sake + "/image-rights"));
        assertEquals("STOPPED", removed.get("item").get("publicState").asString());
        assertEquals("REMOVED", removed.get("events").get(0).get("decision").asString());
        var history = node(get(admin,SAKES+"/"+sake+"/history")).get("entries");
        assertEquals(2,history.size());
        assertEquals("ADMIN_IMAGE",history.get(0).get("origin").asString());
        var stop = Map.of("asset",job,"sakeNo",other,"reason","RIGHTS");
        assertEquals(204,post(admin,ADMIN+"/image-rights/stop",null,stop).statusCode());
        assertEquals(204,post(admin,ADMIN+"/image-rights/stop",null,stop).statusCode());
        assertEquals(1,node(get(admin,SAKES+"/"+other+"/history")).get("entries").size());
        assertEquals(404,get(null,"/api/images/sakes/"+other+"/"+job).statusCode());
        var stopped = node(get(admin, SAKES + "/" + other + "/image-rights"));
        assertEquals("STOPPED", stopped.get("item").get("publicState").asString());
        assertTrue(stopped.get("item").get("imageUrl").isNull());
        assertEquals("RIGHTS", stopped.get("events").get(0).get("reason").asString());
    }

    @Test
    void staleCatalogImageCannotPublishAfterRemovalAndExpiredBytesAreErased() throws Exception {
        doReturn(true).when(reviewPolicy).enabled();
        var admin = member("ROLE_ADMIN");
        long sake = catalogFixture("競合" + UUID.randomUUID(),1);
        db.update("UPDATE SAKE SET image_url='https://example.invalid/old.png' WHERE no=?",sake);
        String route = SAKES + "/" + sake + "/image";
        String version = imageVersion(admin,route);
        var create = post(admin,route+"/jobs",UUID.randomUUID(),Map.of("expectedVersion",version,
                "sourceUrl","https://example.invalid/source"));
        assertEquals(200,create.statusCode(),string(create));
        String job = node(create).get("id").asString();
        assertEquals(200,catalogImageUpload(admin,job,"png",image("png")).statusCode());
        var rights = catalogRights();
        String approve = route+"/jobs/"+job+"/approval";
        delivery.writesFail=true;
        try {
            assertEquals(503,post(admin,approve,null,rights).statusCode());
            assertEquals("https://example.invalid/old.png",node(get(admin,route)).get("imageUrl").asString());
        } finally { delivery.writesFail=false; }

        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        delivery.beforeWrite=() -> { entered.countDown(); await(release); };
        try (var pool = Executors.newSingleThreadExecutor()) {
            var delayed = pool.submit(() -> post(admin,approve,null,rights));
            try {
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                var conflict = post(admin,approve,null,rights);
                assertEquals(409,conflict.statusCode());
                assertEquals(200,post(admin,route+"/remove",UUID.randomUUID(),
                        Map.of("expectedVersion",version,"reason","이전 이미지 공개 중단")).statusCode());
            } finally { release.countDown(); }
            assertEquals(409,delayed.get().statusCode());
        } finally { delivery.beforeWrite=() -> {}; }
        assertTrue(node(get(admin,route)).get("imageUrl").isNull());
        String stagingKey = db.queryForObject("SELECT object_key FROM IMAGE_OBJECT WHERE asset_id=? AND storage_area='STAGING'",
                String.class,job);
        db.update("UPDATE SAKE_IMAGE_CHANGE_JOB SET expires_at=UTC_TIMESTAMP(6)-INTERVAL 1 MINUTE WHERE id=?",job);
        sakeImages.reap();
        assertFalse(staging.objects.containsKey(stagingKey));
        assertEquals("CLEANED",db.queryForObject("SELECT state FROM SAKE_IMAGE_CHANGE_JOB WHERE id=?",String.class,job));
        assertEquals(404,get(null,"/api/images/sakes/"+sake+"/"+job).statusCode());
        db.update("DELETE FROM MEMBER_AUTHORITY WHERE member_no=?",admin.no());
        assertEquals(403,get(admin,route).statusCode());
    }

    private String imageVersion(Member actor, String route) throws Exception {
        var current = get(actor,route);
        assertEquals(200,current.statusCode(),string(current));
        return node(current).get("version").asString();
    }

    private Map<String,String> catalogRights() {
        return Map.of("decision","GRANTED","scope","PUBLIC_WEB","evidence","격리 테스트 공개 허가",
                "validFrom",java.time.Instant.now().minusSeconds(60).toString());
    }

    private HttpResponse<byte[]> catalogImageUpload(Member actor,String id,String format,byte[] bytes) throws Exception {
        String boundary = "catalog-image-fixture";
        var body = HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofString("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"fixture."+format
                        +"\"\r\nContent-Type: image/"+format+"\r\n\r\n"),
                HttpRequest.BodyPublishers.ofByteArray(bytes),HttpRequest.BodyPublishers.ofString("\r\n--"+boundary+"--\r\n"));
        return http.send(request(actor,ADMIN+"/"+id+"/review-image/uploads")
                .header("Idempotency-Key",id).header("X-Image-Target","SAKE")
                .header("Content-Type","multipart/form-data; boundary="+boundary).POST(body).build(),HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> editSake(Member actor, long id, String version, Map<String,?> changes) throws Exception {
        String body = json.writeValueAsString(Map.of("version",version,"changes",changes));
        return http.send(request(actor,SAKES+"/"+id).header("Content-Type","application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private String sakeVersion(Member actor, long id) throws Exception {
        var result = get(actor,SAKES+"/"+id);
        assertEquals(200,result.statusCode(),string(result));
        return node(result).get("sake").get("version").asString();
    }

    @Test
    void adminEditsOnlyCurrentSakeAndRefreshesRecommendationEvidence() throws Exception {
        var admin = member("ROLE_ADMIN");
        var user = member("ROLE_USER");
        long id = catalogFixture("編集"+UUID.randomUUID(),1);
        db.update("INSERT INTO SAKE_RECOMMEND_PROFILE(sake_no) VALUES(?)",id);
        assertEquals(401,get(null,SAKES).statusCode());
        assertEquals(403,get(user,SAKES+"/"+id).statusCode());
        assertEquals(404,get(admin,SAKES+"/0").statusCode());
        var first = node(get(admin,SAKES));
        assertEquals(20,first.get("items").size());
        long cursor = first.get("next").asLong();
        assertTrue(node(get(admin,SAKES+"?after="+cursor)).get("items").get(0).get("no").asLong()>cursor);
        String version = sakeVersion(admin,id);
        assertEquals(403,editSake(user,id,version,Map.of("rice","x")).statusCode());
        for (var bad : List.of(Map.of("imageUrl","x"),Map.of("breweryNo","9999999999999"),
                Map.of("brandNo","9999999999999"),Map.of("nameJa",""),Map.of("acidity","0.1234"),
                Map.of("polishingRatio","101"),Map.of("sakeMeterValue","5 ~ -1"))) {
            assertEquals(422,editSake(admin,id,version,bad).statusCode(),bad.toString());
        }
        assertEquals(204,editSake(admin,id,version,Map.of()).statusCode());
        assertEquals(version,sakeVersion(admin,id));
        String fingerprint = recommendations.getCandidateFacts(List.of(id)).getFirst().fingerprint();
        String marker = "edit-"+UUID.randomUUID();
        var renamed = editSake(admin,id,version,Map.of("nameKo",marker));
        assertEquals(204,renamed.statusCode(),string(renamed));
        assertEquals(fingerprint,recommendations.getCandidateSnapshots(List.of(id)).getFirst().facts().fingerprint());
        assertEquals(marker,node(get(null,"/api/sake/"+id)).get("nameKo").asString());
        assertEquals(1,node(get(null,"/api/sake/list?fd="+marker)).get("list").size());
        assertEquals(1,node(get(admin,SAKES+"?image=false&q="+marker)).get("items").size());
        assertEquals(0,node(get(admin,SAKES+"?image=true&q="+marker)).get("items").size());
        assertEquals(409,editSake(admin,id,version,Map.of("acidity","1")).statusCode());
        String next = sakeVersion(admin,id);
        db.update("INSERT INTO RECOMMEND_FOOD(sake_no,name,reason) VALUES(?,'fixture','test')",id);
        db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES(?,?,'test'),(?,?,'test')",marker,id,marker,id);
        var update = editSake(admin,id,next,Map.of("acidity","1.125 ~ 1.5","sakeMeterValue","0","capacityMl","720"));
        assertEquals(204,update.statusCode(),string(update));
        var snapshot = recommendations.getCandidateSnapshots(List.of(id)).getFirst();
        assertNotEquals(fingerprint,snapshot.facts().fingerprint());
        assertEquals("1.125~1.5",snapshot.facts().describe(com.sakezuki.backend.recommend.dto.CandidateFacts.Evidence.ACIDITY));
        assertEquals("1.125 ~ 1.5",snapshot.acidity());
        assertEquals(marker,snapshot.nameKo());
        assertTrue(recommendations.getSakeRecommendList(marker).isEmpty());
        assertTrue(recommendations.getFoodRecommendList(id).isEmpty());
        String latest = sakeVersion(admin,id);
        db.execute("ALTER TABLE SAKE_RECOMMEND_PROFILE ADD CONSTRAINT admin_test_rollback CHECK (sake_no!="+id+" OR acidity_min!=9)");
        try {
            assertEquals(500,editSake(admin,id,latest,Map.of("acidity","9","variant","rollback")).statusCode());
            assertEquals(latest,sakeVersion(admin,id));
        } finally { db.execute("ALTER TABLE SAKE_RECOMMEND_PROFILE DROP CHECK admin_test_rollback"); }
        assertEquals(204,editSake(admin,id,latest,Collections.singletonMap("acidity", null)).statusCode());
        assertNull(recommendations.getCandidateFacts(List.of(id)).getFirst().acidityMin());
        db.update("DELETE FROM MEMBER_AUTHORITY WHERE member_no=?",admin.no());
        assertEquals(403,editSake(admin,id,latest,Map.of("rice","x")).statusCode());
    }

    @Test
    void administratorRegistrationAndHistoryUseOneTransaction() throws Exception {
        var admin = member("ROLE_ADMIN");
        var viewer = member("ROLE_ADMIN");
        var user = member("ROLE_USER");
        String name = "登録" + UUID.randomUUID();
        var fields = Map.of("nameJa", name, "nameKo", name, "breweryNo", "1", "acidity", "1.125 ~ 1.5",
                "sourceUrl", "https://example.invalid/catalog");
        var body = Map.of("fields", fields);
        assertEquals(401, post(null, SAKES, null, body).statusCode());
        assertEquals(403, post(user, SAKES, null, body).statusCode());
        assertEquals(422, post(admin, SAKES, null, Map.of("fields", Map.of("nameJa", name))).statusCode());
        for (var bad : Map.of("breweryNo", "999999999", "brandNo", "999999999", "acidity", "1.2345").entrySet()) {
            var invalid = new LinkedHashMap<>(fields);
            invalid.put(bad.getKey(), bad.getValue());
            assertEquals(422, post(admin, SAKES, null, Map.of("fields", invalid)).statusCode());
        }
        db.execute("""
                ALTER TABLE SAKE_CHANGE_HISTORY ADD CONSTRAINT admin_create_rollback
                CHECK (JSON_UNQUOTE(JSON_EXTRACT(changes, '$.nameJa.after')) <> '%s')
                """.formatted(name));
        try {
            assertEquals(500, post(admin, SAKES, null, body).statusCode());
            assertEquals(0, countCatalogName(name));
        } finally { db.execute("ALTER TABLE SAKE_CHANGE_HISTORY DROP CHECK admin_create_rollback"); }

        var first = post(admin, SAKES, null, body);
        assertEquals(201, first.statusCode(), string(first));
        long id = node(first).get("no").asLong();
        assertEquals(409, post(admin, SAKES, null, body).statusCode());
        assertEquals(1, countCatalogName(name));
        assertEquals("UNREVIEWED", db.queryForObject("SELECT review_status FROM SAKE_SOURCE WHERE sake_no=?", String.class, id));
        assertEquals("1.125~1.5", recommendations.getCandidateFacts(List.of(id)).getFirst()
                .describe(com.sakezuki.backend.recommend.dto.CandidateFacts.Evidence.ACIDITY));
        String historyPath = SAKES + "/" + id + "/history";
        assertEquals(403, get(user, historyPath).statusCode());
        String version = sakeVersion(admin, id);
        assertEquals(204, editSake(admin, id, version, Map.of()).statusCode());
        assertEquals(204, editSake(admin, id, version, Collections.singletonMap("acidity", null)).statusCode());
        var history = node(get(viewer, historyPath)).get("entries");
        assertEquals(2, history.size());
        assertEquals("ADMIN_EDIT", history.get(0).get("origin").asString());
        var changes = history.get(0).get("changes");
        assertEquals(1, changes.size());
        assertEquals("1.125 ~ 1.5", changes.get("acidity").get("before").asString());
        assertTrue(changes.get("acidity").get("after").isNull());
        assertEquals("ADMIN_CREATE", history.get(1).get("origin").asString());

        // 합성 관리자 인증 행을 먼저 정리하고 실제 회원 FK의 물리 삭제 동작을 확인한다.
        db.update("DELETE t FROM AUTH_REFRESH_TOKEN t JOIN AUTH_TOKEN_FAMILY f ON f.id=t.family_id WHERE f.member_no=?", admin.no());
        db.update("DELETE FROM AUTH_TOKEN_FAMILY WHERE member_no=?", admin.no());
        db.update("DELETE FROM MEMBER_AUTHORITY WHERE member_no=?", admin.no());
        db.update("DELETE FROM MEMBER WHERE no=?", admin.no());
        assertTrue(node(get(viewer, historyPath)).get("entries").get(0).get("actorNo").isNull());
    }

    @Test
    void directRegistrationAndSubmissionApprovalCannotPublishTheSameName() throws Exception {
        var admin = member("ROLE_ADMIN");
        var reviewer = member("ROLE_ADMIN");
        var draft = catalogDraft("登録競合");
        String name = ((Map<?,?>) draft.get("sake")).get("ja").toString();
        String submission = submit(member("ROLE_USER"), draft);
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var direct = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return post(admin, SAKES, null, Map.of("fields",
                        Map.of("nameJa", name, "nameKo", name, "breweryNo", "1"))).statusCode();
            });
            var approval = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return approve(reviewer, submission, UUID.randomUUID(), 0, 1).statusCode();
            });
            var results = List.of(direct.get(), approval.get());
            assertTrue(results.equals(List.of(201,409)) || results.equals(List.of(409,200)), results.toString());
            assertEquals(1, countCatalogName(name));
            assertEquals(1, db.queryForObject("""
                    SELECT COUNT(*) FROM SAKE_CHANGE_HISTORY h JOIN SAKE s ON s.no=h.sake_no WHERE s.name_ja=?
                    """, Integer.class, name));
        }
    }

    @Test
    void concurrentRenameAndApprovalReserveOneCatalogName() throws Exception {
        var admin = member("ROLE_ADMIN");
        var other = member("ROLE_ADMIN");
        var draft = catalogDraft("競合");
        String name = ((Map<?,?>)draft.get("sake")).get("ja").toString();
        String submission = submit(member("ROLE_USER"), draft);
        long id = catalogFixture("変更"+UUID.randomUUID(),1);
        String version = sakeVersion(admin,id);
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var rename = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return editSake(admin,id,version,Map.of("nameJa",name)).statusCode();
            });
            var approval = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return approve(other,submission,UUID.randomUUID(),0,1).statusCode();
            });
            var results = List.of(rename.get(), approval.get());
            assertTrue(results.equals(List.of(204,409)) || results.equals(List.of(409,200)),results.toString());
            assertEquals(1,countCatalogName(name));
        }
    }

    private long catalogFixture(String name,Object brewery) {
        db.update("INSERT INTO SAKE(name_ja,brewery_no) VALUES (?,?)",name,brewery);
        return db.queryForObject("SELECT MAX(no) FROM SAKE WHERE name_ja=?",Long.class,name);
    }

    private void addSource(long sake,int index) {
        db.update("INSERT INTO SAKE_SOURCE(sake_no,source_system,external_key) VALUES (?,'BREWERY_OFFICIAL',?)",
                sake,sourceKey(sake,index));
    }

    private static String sourceKey(long sake,int index) {
        return String.format(java.util.Locale.ROOT,"pr17-%d-%03d",sake,index);
    }

    private static void assertSourceCounts(JsonNode result,int first,int second,boolean truncated) {
        assertEquals(2,result.path("candidates").size());
        assertTrue(result.path("sourcesTruncated").isBoolean());
        assertEquals(truncated,result.path("sourcesTruncated").booleanValue());
        assertEquals(first,result.path("candidates").get(0).path("sourceIdentifiers").size());
        assertEquals(second,result.path("candidates").get(1).path("sourceIdentifiers").size());
    }

    @Test
    void approvesTheReviewedRevisionAndReplaysItsOriginalCatalogReceipt() throws Exception {
        var owner = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        var data = catalogDraft("承認");
        String name = ((Map<?, ?>) data.get("sake")).get("ja").toString();
        data.put("designation","合成推薦型");
        data.put("sakeMeter",Map.of("min",-1000,"max",-1.123));
        data.put("acidity",Map.of("min",2.123));
        data.put("alcoholPercent",Map.of("min",15.125));
        data.put("riceJa","合成米");
        data.put("riceKo","합성 쌀");
        data.put("yeastJa","合成酵母");
        data.put("yeastKo","합성 효모");
        data.put("capacityMl",720);
        data.put("variant","合成限定版");
        data.put("sourceUrl","https://example.invalid/catalog");
        String id = submit(owner,data);
        assertEquals(0,countCatalogName(name));
        UUID key = UUID.randomUUID();
        assertEquals(401,approve(null,id,key,0,1).statusCode());
        assertEquals(403,approve(owner,id,key,0,1).statusCode());
        assertEquals(409,approve(admin,id,key,1,1).statusCode());
        assertEquals(409,approve(admin,id,key,0,2).statusCode());
        assertEquals(422,post(admin,adminPath(id)+"/approvals",key,
                Map.of("expectedVersion",0,"revisionNo",1,"reason","검수","identityConfirmed",false)).statusCode());
        assertEquals(422,post(admin,adminPath(id)+"/approvals",key,
                Map.of("expectedVersion",0,"revisionNo",1,"reason","검수","identityConfirmed",true,"data",data)).statusCode());

        var approved = approve(admin,id,key,0,1);
        assertEquals(200,approved.statusCode(),string(approved));
        var receipt = node(approved);
        long sake = receipt.path("sakeNo").longValue();
        assertEquals("APPROVED",receipt.path("status").asString());
        assertEquals(1,receipt.path("version").intValue());
        assertEquals(1,receipt.path("currentRevision").intValue());
        assertFalse(receipt.path("approvedAt").asString().isBlank());
        var adminReceipt = node(get(admin,adminPath(id))).path("approval");
        assertEquals(sake,adminReceipt.path("sakeNo").longValue());
        assertEquals(admin.no(),adminReceipt.path("actorNo").longValue());
        assertEquals(1,adminReceipt.path("revisionNo").intValue());
        assertFalse(adminReceipt.path("includesImage").booleanValue());
        assertEquals(receipt,node(approve(admin,id,key,0,1)));
        var changes = node(get(admin, SAKES + "/" + sake + "/history")).get("entries");
        assertEquals(1, changes.size());
        assertEquals("SUBMISSION_APPROVAL", changes.get(0).get("origin").asString());
        assertEquals(id, changes.get(0).get("submissionId").asString());
        assertEquals(409,approve(admin,id,UUID.randomUUID(),0,1).statusCode());
        assertEquals(409,post(admin,adminPath(id)+"/approvals",key,
                Map.of("expectedVersion",0,"revisionNo",1,"reason","다른 사유","identityConfirmed",true)).statusCode());
        assertEquals(1,countCatalogName(name));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_EVENT WHERE submission_id=? AND next_status='APPROVED' AND actor_no=?",
                Integer.class,id,admin.no()));
        assertEquals(1,db.queryForObject("""
                SELECT COUNT(*) FROM SAKE_SOURCE WHERE sake_no=? AND source_system='USER_SUBMISSION'
                  AND external_key IS NULL AND review_status='UNREVIEWED' AND canonical_url=? AND evidence_ref=?
                """,Integer.class,sake,"https://example.invalid/catalog","submission:"+id+"/revision:1"));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM SAKE WHERE no=? AND source_id IS NULL AND image_url IS NULL AND brand_no IS NULL",Integer.class,sake));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM SAKE_IMAGE WHERE sake_no=?",Integer.class,sake));
        assertEquals("-1000 ~ -1.123",db.queryForObject("SELECT sake_meter_value FROM SAKE WHERE no=?",String.class,sake));
        assertEquals("-1.123",db.queryForObject("SELECT CAST(sake_meter_max AS CHAR) FROM SAKE_RECOMMEND_PROFILE WHERE sake_no=?",String.class,sake));
        assertEquals("2.123",db.queryForObject("SELECT CAST(acidity_max AS CHAR) FROM SAKE_RECOMMEND_PROFILE WHERE sake_no=?",String.class,sake));
        assertNull(db.queryForObject("SELECT polishing_ratio_min FROM SAKE_RECOMMEND_PROFILE WHERE sake_no=?",java.math.BigDecimal.class,sake));

        var detail = get(null,"/api/sake/"+sake);
        assertEquals(200,detail.statusCode());
        assertEquals(name,node(detail).path("nameJa").asString());
        assertEquals(720,node(detail).path("capacityMl").intValue());
        assertEquals("合成限定版",node(detail).path("variant").asString());
        assertTrue(node(detail).path("imageUrl").isNull());
        var list = get(null,"/api/sake/list?fd="+java.net.URLEncoder.encode(name,StandardCharsets.UTF_8));
        assertEquals(200,list.statusCode());
        assertTrue(string(list).contains(name));
        assertRecommendationForApprovedSake(sake);

        // Decision keys and approval keys are independent namespaces for the same administrator.
        String other = submit(member("ROLE_USER"),catalogDraft("比較"));
        assertEquals(409,approve(admin,other,key,0,1).statusCode());
        assertEquals(200,decideAsAdmin(admin,other,key,"REJECT",0,1).statusCode());
        db.update("DELETE FROM MEMBER_AUTHORITY WHERE member_no=? AND authority='ROLE_ADMIN'",admin.no());
        assertEquals(403,approve(admin,id,key,0,1).statusCode());
    }

    @Test
    void recommendationCandidatesKeepNullZeroRangePrecisionAndStableTies() throws Exception {
        var admin = member("ROLE_ADMIN");
        String type = "合成比較型"+UUID.randomUUID();
        var expected = new ArrayList<Long>();
        for (String kind : List.of("empty","zero","range","range")) {
            var draft = catalogDraft("推薦比較");
            draft.put("designation",type);
            for (String field : List.of("sakeMeter","acidity","polishingPercent","alcoholPercent")) draft.remove(field);
            if (kind.equals("empty")) {
                draft.put("brewery",proposed("無銘蔵"+UUID.randomUUID(),"무브랜드 양조장"));
            } else {
                long brand = db.queryForObject("SELECT MIN(no) FROM BRAND WHERE brewery_no=1",Long.class);
                draft.put("brand",Map.of("existingNo",brand));
                if (kind.equals("zero")) {
                    draft.put("sakeMeter", Map.of("min",0));
                } else {
                    draft.put("sakeMeter", Map.of("min",new java.math.BigDecimal("-999.123"),"max",-950));
                    draft.put("acidity", Map.of("min",new java.math.BigDecimal("99.123")));
                    draft.put("polishingPercent", Map.of("min",new java.math.BigDecimal("1.123")));
                }
            }
            var response = approve(admin,submit(member("ROLE_USER"),draft),UUID.randomUUID(),0,1);
            assertEquals(200,response.statusCode(),string(response));
            expected.add(node(response).path("sakeNo").longValue());
        }
        var condition = new com.sakezuki.backend.recommend.dto.SakeRecommendCondition();
        condition.setSakeTypes(List.of(type));
        assertEquals(expected,recommendations.getSakeRecommendCandidates(condition).stream()
                .filter(candidate -> type.equals(candidate.getSakeType())).map(candidate -> candidate.getNo()).toList());
        condition.setSakeMeterMin(-999.123);
        condition.setSakeMeterMax(-999.123);
        condition.setAcidityMin(99.123);
        condition.setAcidityMax(99.123);
        condition.setPolishingRatioMin(1.123);
        condition.setPolishingRatioMax(1.123);
        var matches = recommendations.getSakeRecommendCandidates(condition);
        assertEquals(40,matches.size());
        assertEquals(expected.subList(2,4),matches.stream().limit(2).map(candidate -> candidate.getNo()).toList());
        assertNull(db.queryForObject("SELECT sake_meter_min FROM SAKE_RECOMMEND_PROFILE WHERE sake_no=?",
                java.math.BigDecimal.class,expected.get(0)));
        assertEquals("0.000",db.queryForObject("SELECT CAST(sake_meter_min AS CHAR) FROM SAKE_RECOMMEND_PROFILE WHERE sake_no=?",
                String.class,expected.get(1)));
        assertEquals("-999.123",db.queryForObject("SELECT CAST(sake_meter_min AS CHAR) FROM SAKE_RECOMMEND_PROFILE WHERE sake_no=?",
                String.class,expected.get(2)));
    }

    @Test
    void preservesImageHistoryAndRequiresAnExplicitlyImageFreeAdminRevision() throws Exception {
        var owner = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        String image = uploadedAsset(owner);
        var data = catalogDraft("画像");
        data.putAll(Map.of("attachmentId",image,"imageRights","합성 이미지","imageConsent",true));
        String id = submit(owner,data);
        assertEquals(409,approve(admin,id,UUID.randomUUID(),0,1).statusCode());
        for (String field : List.of("attachmentId","imageRights","imageConsent")) data.remove(field);
        assertEquals(201,reviseAsAdmin(admin,id,0,data).statusCode());
        assertEquals(409,approve(admin,id,UUID.randomUUID(),1,1).statusCode());
        var approved = approve(admin,id,UUID.randomUUID(),1,2);
        assertEquals(200,approved.statusCode(),string(approved));
        assertEquals(2,node(approved).path("currentRevision").intValue());
        assertEquals(image,db.queryForObject("SELECT attachment_id FROM SUBMISSION_REVISION WHERE submission_id=? AND revision_no=1",String.class,id));
        assertNull(db.queryForObject("SELECT attachment_id FROM SUBMISSION_REVISION WHERE submission_id=? AND revision_no=2",String.class,id));
    }

    @Test
    void blocksLegacyAndNormalizedProductCollisionsAndValidatesRelationOwnership() throws Exception {
        var admin = member("ROLE_ADMIN");
        var sample = db.queryForMap("SELECT brewery_no,name_ja FROM SAKE WHERE no=1");
        var duplicate = catalogDraft("既存");
        duplicate.put("sake",Map.of("ja","　"+sample.get("name_ja")+"　","ko","다른 표시명"));
        duplicate.put("brewery",Map.of("existingNo",sample.get("brewery_no")));
        duplicate.put("variant","합성 별도 변형");
        duplicate.put("capacityMl",360);
        assertEquals(409,approve(admin,submit(member("ROLE_USER"),duplicate),UUID.randomUUID(),0,1).statusCode());

        var existingBrewery = db.queryForMap("SELECT name_ja,name_ko FROM BREWERY WHERE no=1");
        var proposedBrewery = catalogDraft("蔵競合");
        proposedBrewery.put("brewery",proposed(existingBrewery.get("name_ja"),"다른 이름"));
        assertEquals(409,approve(admin,submit(member("ROLE_USER"),proposedBrewery),UUID.randomUUID(),0,1).statusCode());
        var existingBrand = db.queryForMap("SELECT no,brewery_no,name_ja FROM BRAND ORDER BY no LIMIT 1");
        var proposedBrand = catalogDraft("銘競合");
        proposedBrand.put("brewery",Map.of("existingNo",existingBrand.get("brewery_no")));
        proposedBrand.put("brand",proposed(existingBrand.get("name_ja"),"다른 이름"));
        assertEquals(409,approve(admin,submit(member("ROLE_USER"),proposedBrand),UUID.randomUUID(),0,1).statusCode());
        var wrongBrewery = db.queryForObject("SELECT no FROM BREWERY WHERE no<>? LIMIT 1",Long.class,existingBrand.get("brewery_no"));
        proposedBrand.put("brewery",Map.of("existingNo",wrongBrewery));
        String differentOwner = submit(member("ROLE_USER"),proposedBrand);
        assertEquals(200,approve(admin,differentOwner,UUID.randomUUID(),0,1).statusCode());
        proposedBrand.put("brand",Map.of("existingNo",existingBrand.get("no")));
        assertEquals(422,post(member("ROLE_USER"),ROOT,UUID.randomUUID(),proposedBrand).statusCode());
    }

    @Test
    void guideCommitWhileApprovalWaitsPreventsDuplicateAndLeavesNoApprovalArtifacts() throws Exception {
        var admin = member("ROLE_ADMIN");
        var draft = catalogDraft("同時案内");
        String name = ((Map<?,?>) draft.get("sake")).get("ja").toString();
        String id = submit(member("ROLE_USER"), draft);
        long guideKey = 9_000_004_021L;
        var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var approval = tx.execute(status -> {
                db.queryForObject("SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1 FOR UPDATE", Integer.class);
                db.update("INSERT INTO SAKE(source_id,brewery_no,name_ja) VALUES(?,1,?)", guideKey, name);
                db.update("""
                        INSERT INTO SAKE_SOURCE(sake_no,source_system,external_key)
                        SELECT no,'SAKE_GUIDE',CAST(source_id AS CHAR) FROM SAKE WHERE source_id=?
                        """, guideKey);
                var future = pool.submit(() -> approve(admin,id,UUID.randomUUID(),0,1));
                String waiting = """
                        SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE DB=DATABASE()
                          AND ID<>CONNECTION_ID() AND INFO='SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1 FOR UPDATE'
                        """;
                long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                while (db.queryForObject(waiting,Integer.class)==0 && System.nanoTime()<deadline) {
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
                }
                assertEquals(1,db.queryForObject(waiting,Integer.class));
                return future;
            });
            assertNotNull(approval);
            assertEquals(409,approval.get(10,TimeUnit.SECONDS).statusCode());
            assertEquals(1,countCatalogName(name));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_APPROVAL WHERE submission_id=?",Integer.class,id));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_EVENT WHERE submission_id=? AND next_status='APPROVED'",
                    Integer.class,id));
        }
    }

    @Test
    void registersOneProductWhenTwoAdminsCompeteForOneIdentity() throws Exception {
        var firstAdmin = member("ROLE_ADMIN");
        var secondAdmin = member("ROLE_ADMIN");
        String suffix = UUID.randomUUID().toString();
        var one = catalogDraft("同一名称");
        var two = catalogDraft("同一名称");
        one.put("sake",Map.of("ja","Ａ  同一商品"+suffix,"ko","일본어 식별"));
        two.put("sake",Map.of("ja","a 同一商品"+suffix,"ko","다른 번역"));
        String first = submit(member("ROLE_USER"),one);
        String second = submit(member("ROLE_USER"),two);
        var lock = new org.springframework.transaction.support.TransactionTemplate(manager);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = lock.execute(status -> {
                db.queryForObject("SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1 FOR UPDATE",Integer.class);
                var a = pool.submit(() -> approve(firstAdmin,first,UUID.randomUUID(),0,1).statusCode());
                var b = pool.submit(() -> approve(secondAdmin,second,UUID.randomUUID(),0,1).statusCode());
                long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
                String waiting = """
                        SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE DB=DATABASE()
                          AND ID<>CONNECTION_ID() AND INFO='SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1 FOR UPDATE'
                        """;
                while (db.queryForObject(waiting,Integer.class)<2 && System.nanoTime()<deadline) {
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
                }
                assertEquals(2,db.queryForObject(waiting,Integer.class));
                assertFalse(a.isDone());
                assertFalse(b.isDone());
                assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_APPROVAL WHERE submission_id IN (?,?)",Integer.class,first,second));
                return List.of(a,b);
            });
            assertNotNull(results);
            assertEquals(List.of(200,409),List.of(results.get(0).get(15,TimeUnit.SECONDS),
                    results.get(1).get(15,TimeUnit.SECONDS)).stream().sorted().toList());
        }
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_APPROVAL WHERE submission_id IN (?,?)",Integer.class,first,second));
    }

    @Test
    void simultaneousSameRequestReplaysOneReceipt() throws Exception {
        var admin = member("ROLE_ADMIN");
        String id = submit(member("ROLE_USER"),catalogDraft("同一承認"));
        UUID key = UUID.randomUUID();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CountDownLatch(1);
            var a = pool.submit(() -> { await(start); return approve(admin,id,key,0,1); });
            var b = pool.submit(() -> { await(start); return approve(admin,id,key,0,1); });
            start.countDown();
            var first = a.get(15,TimeUnit.SECONDS);
            var second = b.get(15,TimeUnit.SECONDS);
            assertEquals(200,first.statusCode(),string(first));
            assertEquals(200,second.statusCode(),string(second));
            assertEquals(node(first),node(second));
        }
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_APPROVAL WHERE submission_id=?",Integer.class,id));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_EVENT WHERE submission_id=? AND next_status='APPROVED'",Integer.class,id));
    }

    @ParameterizedTest
    @ValueSource(strings={"brewery","brand"})
    void simultaneousRelationProposalsRequireTheLosingSubmissionToSelectTheExistingRelation(String relation) throws Exception {
        var firstAdmin = member("ROLE_ADMIN");
        var secondAdmin = member("ROLE_ADMIN");
        String ja = "同じ関係"+UUID.randomUUID();
        String ko = "같은 관계"+UUID.randomUUID();
        var one = catalogDraft("一");
        var two = catalogDraft("二");
        one.put(relation,proposed(ja,ko));
        two.put(relation,proposed("　"+ja+"　",ko));
        String first = submit(member("ROLE_USER"),one);
        String second = submit(member("ROLE_USER"),two);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CountDownLatch(1);
            var a = pool.submit(() -> { await(start); return approve(firstAdmin,first,UUID.randomUUID(),0,1); });
            var b = pool.submit(() -> { await(start); return approve(secondAdmin,second,UUID.randomUUID(),0,1); });
            start.countDown();
            var resultA = a.get(15,TimeUnit.SECONDS);
            var resultB = b.get(15,TimeUnit.SECONDS);
            assertEquals(List.of(200,409),List.of(resultA.statusCode(),resultB.statusCode()).stream().sorted().toList());
            boolean aWon = resultA.statusCode()==200;
            String column = relation.equals("brewery") ? "brewery_no" : "brand_no";
            long sake = node(aWon ? resultA : resultB).path("sakeNo").longValue();
            long existing = db.queryForObject("SELECT "+column+" FROM SAKE WHERE no=?",Long.class,sake);
            var losingAdmin = aWon ? secondAdmin : firstAdmin;
            String losingId = aWon ? second : first;
            var corrected = aWon ? two : one;
            corrected.put(relation,Map.of("existingNo",existing));
            assertEquals(201,reviseAsAdmin(losingAdmin,losingId,0,corrected).statusCode());
            assertEquals(200,approve(losingAdmin,losingId,UUID.randomUUID(),1,2).statusCode());
            assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM SAKE WHERE "+column+"=?",Integer.class,existing));
        }
    }

    @Test
    void rollsBackNewRelationsProductProfileAndReceiptWhenFinalAuditFails() throws Exception {
        var admin = member("ROLE_ADMIN");
        var data = catalogDraft("戻す酒");
        String name = ((Map<?, ?>) data.get("sake")).get("ja").toString();
        String brewery = name+"蔵";
        String brand = name+"銘";
        data.put("brewery",proposed(brewery,"합성 양조장 "+UUID.randomUUID()));
        data.put("brand",proposed(brand,"합성 브랜드 "+UUID.randomUUID()));
        String id = submit(member("ROLE_USER"),data);
        UUID key = UUID.randomUUID();
        db.execute("""
                ALTER TABLE SUBMISSION_EVENT ADD CONSTRAINT fail_catalog_approval_audit
                CHECK (submission_id <> '%s' OR next_status <> 'APPROVED')
                """.formatted(id));
        try {
            assertEquals(500,approve(admin,id,key,0,1).statusCode());
        } finally {
            db.execute("ALTER TABLE SUBMISSION_EVENT DROP CHECK fail_catalog_approval_audit");
        }
        assertEquals("PENDING",db.queryForObject("SELECT status FROM CATALOG_SUBMISSION WHERE id=?",String.class,id));
        assertEquals(0,countCatalogName(name));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM BREWERY WHERE name_ja=?",Integer.class,brewery));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM BRAND WHERE name_ja=?",Integer.class,brand));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_APPROVAL WHERE submission_id=?",Integer.class,id));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM SAKE_SOURCE WHERE evidence_ref=?",Integer.class,"submission:"+id+"/revision:1"));
        var retry = approve(admin,id,key,0,1);
        assertEquals(200,retry.statusCode(),string(retry));
        long sake = node(retry).path("sakeNo").longValue();
        for (String relation : List.of("BREWERY","BRAND")) {
            assertEquals(1,db.queryForObject("""
                    SELECT COUNT(*) FROM %1$s_SOURCE x JOIN SAKE s ON s.%1$s_no=x.%1$s_no
                    WHERE s.no=? AND x.source_system='USER_SUBMISSION' AND x.external_key IS NULL AND x.canonical_url IS NULL
                    """.formatted(relation),Integer.class,sake));
        }
    }

    private void assertRecommendationForApprovedSake(long sake) {
        var condition = new com.sakezuki.backend.recommend.dto.SakeRecommendCondition();
        assertEquals(40,recommendations.getSakeRecommendCandidates(condition).size());
        condition.setSakeTypes(List.of());
        assertEquals(40,recommendations.getSakeRecommendCandidates(condition).size());
        condition.setSakeTypes(List.of("合成推薦型"));
        condition.setAcidityMin(2.123);
        condition.setAcidityMax(2.123);
        var results = recommendations.getSakeRecommendCandidates(condition);
        assertEquals(sake,results.getFirst().getNo());
        assertEquals(db.queryForObject("SELECT name_ko FROM BREWERY WHERE no=1",String.class),
                results.getFirst().getBreweryNameKo());
        String food = UUID.randomUUID().toString();
        db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES(?,?,'fixture')",food,sake);
        assertEquals(results.getFirst().getBreweryNameKo(),recommendations.getSakeRecommendList(food).getFirst().getBreweryNameKo());
    }

    private HttpResponse<byte[]> approve(Member admin,String id,UUID key,long version,int revision) throws Exception {
        return post(admin,adminPath(id)+"/approvals",key,
                Map.of("expectedVersion",version,"revisionNo",revision,"reason","검수 승인","identityConfirmed",true));
    }

    private static Map<String,Object> catalogDraft(String marker) {
        var data = draft(null);
        data.put("sake",Map.of("ja",marker+UUID.randomUUID(),"ko","합성 상품"));
        return data;
    }

    private int countCatalogName(String name) {
        return db.queryForObject("SELECT COUNT(*) FROM SAKE WHERE name_ja=?",Integer.class,name);
    }

    @Test
    void editedImageUsesVerifiedPreviewAndSourceRevocationClosesPublishedDerivative() throws Exception {
        doReturn(true).when(reviewPolicy).enabled();
        var fixture=newImageApproval();
        String submission=fixture.submission();
        String root=fixture.asset();
        String review=adminPath(submission)+"/review-image";
        var edit=Map.of("expectedVersion",0,"sourceAsset",root,"rotation",90,"reason","회전 정정");
        db.update("""
                INSERT INTO SUBMISSION_MATERIAL_LICENSE (submission_id,revision_no,material,source_asset_id,policy_version,scope_flags)
                VALUES (?,1,'IMAGE',?,'older-policy',55)
                """,submission,root);
        assertEquals(409,post(fixture.admin(),review+"/edits",UUID.randomUUID(),edit).statusCode());
        var consent=Map.of("expectedVersion",0,"sourceAsset",root,"material","IMAGE","accepted",true,"policyVersion","ugc-dev-v1");
        String consentPath=ROOT+"/"+submission+"/material-licenses";
        assertEquals(404,post(fixture.admin(),consentPath,null,consent).statusCode());
        var accepted=post(fixture.owner(),consentPath,null,consent);
        assertEquals(200,accepted.statusCode());
        assertEquals("ugc-dev-v1",node(accepted).path("policy").asString());
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_MATERIAL_LICENSE WHERE submission_id=?",Integer.class,submission));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?",Integer.class,root));
        UUID key=UUID.randomUUID();
        staging.afterWrite=() -> { throw new IOException("synthetic lost staging response"); };
        try { assertEquals(503,post(fixture.admin(),review+"/edits",key,edit).statusCode()); }
        finally { staging.afterWrite=() -> {}; }
        var staged=post(fixture.admin(),review+"/edits",key,edit);
        assertEquals(200,staged.statusCode(),string(staged));
        String asset=node(staged).path("asset").asString();
        String sha=node(staged).path("sha256").asString();
        assertEquals(node(staged),node(post(fixture.admin(),review+"/edits",key,edit)));
        UUID alias=UUID.randomUUID();
        assertEquals(node(staged),node(post(fixture.admin(),review+"/edits",alias,edit)));
        var changed=new LinkedHashMap<>(edit);
        changed.put("rotation",180);
        assertEquals(409,post(fixture.admin(),review+"/edits",alias,changed).statusCode());
        changed.put("rotation",90);
        changed.put("reason","다른 수정 사유");
        assertEquals(409,post(fixture.admin(),review+"/edits",alias,changed).statusCode());
        assertEquals(node(staged),node(post(member("ROLE_ADMIN"),review+"/edits",alias,edit)));
        assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_IMAGE_EDIT_REQUEST WHERE edit_id=?",Integer.class,asset));
        var preview=get(fixture.admin(),review+"/edits/"+asset);
        assertEquals(200,preview.statusCode(),string(preview));
        assertEquals(sha,com.sakezuki.imagecore.ImageTransform.sha256(preview.body()));
        var other=newImageApproval();
        assertEquals(409,post(fixture.admin(),adminPath(other.submission())+"/review-image/edits",alias,
                Map.of("expectedVersion",0,"sourceAsset",other.asset(),"rotation",90,"reason","회전 정정")).statusCode());
        assertEquals(404,post(other.admin(),adminPath(other.submission())+"/review-image/selection",null,
                Map.of("expectedVersion",0,"mode","SELECT","asset",asset,"reason","다른 제보")).statusCode());
        assertEquals(200,post(fixture.admin(),review+"/selection",null,
                Map.of("expectedVersion",0,"mode","SELECT","asset",asset,"reason","회전 정정")).statusCode());
        changed.put("expectedVersion",1);
        changed.put("reason","회전 정정");
        assertEquals(409,post(fixture.admin(),review+"/edits",alias,changed).statusCode());
        String approvalPath=adminPath(submission)+"/image-approvals";
        assertEquals(409,post(fixture.admin(),approvalPath,UUID.randomUUID(),fixture.input()).statusCode());
        assertEquals(409,approve(fixture.admin(),submission,UUID.randomUUID(),1,2).statusCode());
        var request=new LinkedHashMap<>(fixture.input());
        request.putAll(Map.of("expectedVersion",1,"revisionNo",2,"attachmentId",asset));
        assertLicenseRequired("INFORMATION",post(fixture.admin(),approvalPath,fixture.key(),request));
        acceptInformation(fixture.owner(),submission,1);
        db.update("""
                UPDATE SUBMISSION_MATERIAL_LICENSE SET valid_until=UTC_TIMESTAMP(6)+INTERVAL 1 DAY
                WHERE submission_id=? AND material='IMAGE' AND policy_version='ugc-dev-v1'
                """,submission);
        var outside=new LinkedHashMap<>(request);
        outside.put("rights",Map.of("decision","GRANTED","scope","PUBLIC_WEB","evidence","합성",
                "validFrom","2020-01-01T00:00:00Z","validUntil","2099-01-01T00:00:00Z"));
        assertEquals(422,post(fixture.admin(),approvalPath,fixture.key(),outside).statusCode());
        var queued=post(fixture.admin(),approvalPath,fixture.key(),request);
        assertEquals(202,queued.statusCode(),string(queued));
        assertEquals(409,post(fixture.admin(),review+"/selection",null,
                Map.of("expectedVersion",1,"mode","EXCLUDE","reason","승인 작업 중")).statusCode());
        assertEquals(1,db.queryForObject("""
                SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT e
                JOIN SUBMISSION_MATERIAL_LICENSE l ON l.valid_until=e.valid_until
                WHERE e.asset_id=? AND l.submission_id=? AND l.material='IMAGE'
                """,Integer.class,asset,submission));
        imageWorker.runOnce();
        var job=jobView(fixture);
        assertEquals("COMPLETED",job.path("state").asString(),job.toString());
        long sake=job.path("approval").path("sakeNo").longValue();
        String publicPath="/api/images/sakes/"+sake+"/"+asset;
        var served=get(null,publicPath);
        assertEquals(200,served.statusCode());
        assertArrayEquals(preview.body(),served.body());
        String stop=ADMIN+"/image-rights/stop";
        assertEquals(204,post(fixture.admin(),stop,null,Map.of("asset",root,"reason","RIGHTS")).statusCode());
        assertEquals(404,get(null,publicPath).statusCode());
        // 독립 정지 원장을 재적용한 복구본은 이전 링크와 grant가 살아 있어도 공개하지 않는다.
        db.update("DELETE FROM IMAGE_RIGHTS_EVENT WHERE asset_id=? AND decision='REVOKED'",root);
        db.update("UPDATE SAKE_IMAGE SET withdrawn_at=NULL WHERE sake_no=? AND asset_id=?",sake,asset);
        assertEquals(404,get(null,publicPath).statusCode());
        assertTrue(node(get(null,"/api/sake/"+sake)).path("imageUrl").isNull());
    }

    @Test
    void revokingSourceDuringDeliveryFencesThePreparedDerivative() throws Exception {
        doReturn(true).when(reviewPolicy).enabled();
        var fixture=newImageApproval();
        String submission=fixture.submission(), root=fixture.asset(), review=adminPath(submission)+"/review-image";
        var consent=Map.of("expectedVersion",0,"sourceAsset",root,"material","IMAGE","accepted",true,"policyVersion","ugc-dev-v1");
        assertEquals(200,post(fixture.owner(),ROOT+"/"+submission+"/material-licenses",null,consent).statusCode());
        var edited=post(fixture.admin(),review+"/edits",UUID.randomUUID(),
                Map.of("expectedVersion",0,"sourceAsset",root,"reason","표준 캔버스"));
        assertEquals(200,edited.statusCode(),string(edited));
        String asset=node(edited).path("asset").asString();
        assertEquals(200,post(fixture.admin(),review+"/selection",null,
                Map.of("expectedVersion",0,"mode","SELECT","asset",asset,"reason","표준 캔버스")).statusCode());
        var request=new LinkedHashMap<>(fixture.input());
        request.putAll(Map.of("expectedVersion",1,"revisionNo",2,"attachmentId",asset));
        acceptInformation(fixture.owner(),submission,1);
        assertEquals(202,post(fixture.admin(),adminPath(submission)+"/image-approvals",fixture.key(),request).statusCode());
        delivery.beforeWrite=() -> {
            try {
                assertEquals(204,post(fixture.admin(),ADMIN+"/image-rights/stop",null,Map.of("asset",root,"reason","RIGHTS")).statusCode());
            } catch (Exception failure) { throw new IOException(failure); }
        };
        try { imageWorker.runOnce(); }
        finally { delivery.beforeWrite=() -> {}; }
        var result=jobView(fixture);
        assertEquals("REQUIRES_REVIEW",result.path("state").asString(),result.toString());
        assertEquals("RIGHTS_CHANGED",result.path("failureCode").asString(),result.toString());
        assertEquals(0,countCatalogName(fixture.name()));
    }

    @Test
    void administratorReplacementHasIndependentSourceAndCanBeExcluded() throws Exception {
        doReturn(true).when(reviewPolicy).enabled();
        var fixture=newImageApproval();
        String review=adminPath(fixture.submission())+"/review-image";
        String boundary="ugc-review-"+UUID.randomUUID();
        var uploaded=sendBody(request(fixture.admin(),review+"/uploads").header("Idempotency-Key",UUID.randomUUID().toString())
                        .header("Content-Type","multipart/form-data; boundary="+boundary),
                HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(part(boundary,"file","image/png")),
                        HttpRequest.BodyPublishers.ofByteArray(image("png")),
                        HttpRequest.BodyPublishers.ofString("\r\n--"+boundary+"\r\nContent-Disposition: form-data; name=\"edit\"\r\n\r\n"
                                +json.writeValueAsString(Map.of("expectedVersion",0,"reason","관리자 교체"))+"\r\n--"+boundary+"--\r\n")),false);
        assertEquals(200,uploaded.statusCode(),string(uploaded));
        String asset=node(uploaded).path("asset").asString();
        assertEquals(asset,db.queryForObject("SELECT ugc_root_asset_id FROM IMAGE_ASSET WHERE id=?",String.class,asset));
        assertEquals(200,post(fixture.admin(),review+"/selection",null,
                Map.of("expectedVersion",0,"mode","SELECT","asset",asset,"reason","출처 교체")).statusCode());
        var request=new LinkedHashMap<>(fixture.input());
        request.putAll(Map.of("expectedVersion",1,"revisionNo",2,"attachmentId",asset));
        String approvalPath=adminPath(fixture.submission())+"/image-approvals";
        assertLicenseRequired("INFORMATION",post(fixture.admin(),approvalPath,fixture.key(),request));
        acceptInformation(fixture.owner(),fixture.submission(),1);
        assertEquals(202,post(fixture.admin(),approvalPath,fixture.key(),request).statusCode());
        long job=jobView(fixture).path("id").longValue();
        assertEquals(200,post(fixture.admin(),jobPath(fixture)+"/"+job+"/cancel",null,Map.of()).statusCode());
        assertEquals(200,post(fixture.admin(),review+"/selection",null,
                Map.of("expectedVersion",1,"mode","EXCLUDE","reason","이미지 제외")).statusCode());
        assertEquals(asset,db.queryForObject("SELECT asset_id FROM SUBMISSION_IMAGE_SELECTION WHERE submission_id=? AND revision_no=2",
                String.class,fixture.submission()));
        assertEquals(200,approve(fixture.admin(),fixture.submission(),UUID.randomUUID(),2,3).statusCode());
    }

    @Test
    void informationLicenseFollowsAuthorizedAdminCorrectionsButChangedMemberRevisionNeedsConsent() throws Exception {
        doReturn(true).when(reviewPolicy).enabled();
        var owner=member("ROLE_USER");
        var admin=member("ROLE_ADMIN");
        var data=catalogDraft("정보 이용허락");
        String id=submit(owner,data);
        assertLicenseRequired("INFORMATION",approve(admin,id,UUID.randomUUID(),0,1));
        acceptInformation(owner,id,0);

        data.put("designation","관리자 정보 정정");
        assertEquals(201,reviseAsAdmin(admin,id,0,data).statusCode());
        assertEquals(200,decideAsAdmin(admin,id,UUID.randomUUID(),"REQUEST_REVISION",1,2).statusCode());
        data.put("designation","제보자 보완");
        assertEquals(201,post(owner,ROOT+"/"+id+"/revisions",null,Map.of("expectedVersion",2,"data",data)).statusCode());
        assertLicenseRequired("INFORMATION",approve(admin,id,UUID.randomUUID(),3,3));

        acceptInformation(owner,id,3);
        data.put("designation","최종 관리자 정정");
        assertEquals(201,reviseAsAdmin(admin,id,3,data).statusCode());
        db.update("UPDATE SUBMISSION_MATERIAL_LICENSE SET scope_flags=39 WHERE submission_id=? AND revision_no=3",id);
        assertLicenseRequired("INFORMATION",approve(admin,id,UUID.randomUUID(),4,4));
        db.update("UPDATE SUBMISSION_MATERIAL_LICENSE SET scope_flags=47 WHERE submission_id=? AND revision_no=3",id);
        assertEquals(200,approve(admin,id,UUID.randomUUID(),4,4).statusCode());
    }

    @Test
    void keepRequiresInformationAndUnexpiredImagePermissionWithoutEditScope() throws Exception {
        doReturn(true).when(reviewPolicy).enabled();
        var fixture=newImageApproval();
        String approvalPath=adminPath(fixture.submission())+"/image-approvals";
        assertLicenseRequired("INFORMATION",post(fixture.admin(),approvalPath,fixture.key(),fixture.input()));
        acceptInformation(fixture.owner(),fixture.submission(),0);
        assertLicenseRequired("IMAGE",post(fixture.admin(),approvalPath,fixture.key(),fixture.input()));
        acceptImage(fixture,0);
        db.update("""
                UPDATE SUBMISSION_MATERIAL_LICENSE SET scope_flags=39,
                    accepted_at=UTC_TIMESTAMP(6)-INTERVAL 2 DAY,valid_until=UTC_TIMESTAMP(6)-INTERVAL 1 DAY
                WHERE submission_id=? AND material='IMAGE'
                """,fixture.submission());
        assertLicenseRequired("IMAGE",post(fixture.admin(),approvalPath,fixture.key(),fixture.input()));
        db.update("UPDATE SUBMISSION_MATERIAL_LICENSE SET valid_until=NULL WHERE submission_id=? AND material='IMAGE'",fixture.submission());
        assertEquals(202,post(fixture.admin(),approvalPath,fixture.key(),fixture.input()).statusCode());
        imageWorker.runOnce();
        assertEquals("COMPLETED",jobView(fixture).path("state").asString());
    }

    @Test
    void queuedApprovalRetainsIntakePolicyAndRechecksConsentAtPublication() throws Exception {
        var legacy=newImageApproval();
        enqueue(legacy);
        doReturn(true).when(reviewPolicy).enabled();
        imageWorker.runOnce();
        var published=jobView(legacy);
        assertEquals("COMPLETED",published.path("state").asString());
        long sake=published.path("approval").path("sakeNo").longValue();
        assertEquals(200,get(null,"/api/images/sakes/"+sake+"/"+legacy.asset()).statusCode());

        var checked=newImageApproval();
        acceptInformation(checked.owner(),checked.submission(),0);
        acceptImage(checked,0);
        enqueue(checked);
        doReturn(false).when(reviewPolicy).enabled();
        delivery.beforeWrite=() -> db.update("""
                UPDATE SUBMISSION_MATERIAL_LICENSE
                SET accepted_at=UTC_TIMESTAMP(6)-INTERVAL 2 DAY,valid_until=UTC_TIMESTAMP(6)-INTERVAL 1 DAY
                WHERE submission_id=? AND material='INFORMATION'
                """,checked.submission());
        try { imageWorker.runOnce(); }
        finally { delivery.beforeWrite=() -> {}; }
        var denied=jobView(checked);
        assertEquals("REQUIRES_REVIEW",denied.path("state").asString());
        assertEquals("INFORMATION_LICENSE_REQUIRED",denied.path("failureCode").asString());
        assertEquals(0,countCatalogName(checked.name()));
    }

    @Test
    void reviewUiReadsCurrentLicensesAndTrustedRightsTargets() throws Exception {
        doReturn(true).when(reviewPolicy).enabled();
        var fixture=newImageApproval();
        String ownerPath=ROOT+"/"+fixture.submission()+"/material-licenses";
        String reviewPath=adminPath(fixture.submission())+"/review-image";
        var unauthorized=get(member("ROLE_USER"),ownerPath);
        assertEquals(404,unauthorized.statusCode(),string(unauthorized));
        assertEquals(403,get(fixture.owner(),reviewPath).statusCode());

        var policy=node(get(fixture.owner(),ROOT+"/material-policy"));
        assertTrue(policy.path("enabled").asBoolean());
        assertEquals("ugc-dev-v1",policy.path("policyVersion").asString());
        assertTrue(policy.path("terms").path("development").asBoolean());
        var before=node(get(fixture.owner(),ownerPath));
        assertTrue(before.path("writable").asBoolean());
        assertEquals(fixture.asset(),before.path("sourceAsset").asString());
        assertTrue(before.path("licenses").path("information").isNull());
        acceptInformation(fixture.owner(),fixture.submission(),0);
        acceptImage(fixture,0);
        var accepted=node(get(fixture.owner(),ownerPath));
        var admin=node(get(fixture.admin(),reviewPath));
        assertEquals(accepted.path("licenses"),admin.path("licenses"));
        assertEquals(fixture.asset(),admin.path("userAttachment").asString());

        enqueue(fixture);
        assertFalse(node(get(fixture.owner(),ownerPath)).path("writable").asBoolean());
        var pending=node(get(fixture.admin(),reviewPath)).path("pendingRightsTarget");
        assertEquals(fixture.asset(),pending.path("asset").asString());
        assertTrue(pending.path("sakeNo").isNull());
        imageWorker.runOnce();
        long sake=jobView(fixture).path("approval").path("sakeNo").asLong();
        assertTrue(sake>0);
        String rightsPath="/api/admin/sake-submissions/image-rights/targets?sakeNo="+sake;
        assertEquals(403,get(fixture.owner(),rightsPath).statusCode());
        var published=node(get(fixture.admin(),rightsPath)).get(0);
        assertEquals(fixture.asset(),published.path("asset").asString());
        assertEquals(pending.path("root"),published.path("root"));
        assertTrue(published.path("publiclyAvailable").asBoolean());
        assertFalse(published.path("rootStopped").asBoolean());
    }

    @ParameterizedTest
    @CsvSource({
            "true, qa-v1, 정보 문구, 이미지 문구, qa-v1, 200",
            "true, qa-old, 정보 문구, 이미지 문구, qa-v1, 503",
            "true, qa-v1, '', 이미지 문구, qa-v1, 503",
            "true, qa-v1, 정보 문구, ' ', qa-v1, 503",
            "false, qa-v1, 정보 문구, 이미지 문구, qa-v1, 503",
            "true, qa-v1, 정보 문구, 이미지 문구, qa-old, 422"
    })
    void materialConsentRequiresTheTermsServedByTheApprovedPolicy(boolean enabled, String termsVersion,
            String informationTerms, String imageTerms, String requestedVersion, int expectedStatus) throws Exception {
        var fixture=newImageApproval();
        var configured=new ReviewImagePolicy(enabled,"qa-v1",true,false,30,termsVersion,informationTerms,imageTerms);
        // 격리 서버의 동의 조회·기록에만 동일한 테스트 정책을 적용한다.
        ReflectionTestUtils.setField(reviewImages,"policy",configured);
        try {
            String path=ROOT+"/"+fixture.submission()+"/material-licenses";
            var presentation=node(get(fixture.owner(),ROOT+"/material-policy"));
            assertEquals(enabled,presentation.path("enabled").asBoolean());
            boolean available=expectedStatus!=503;
            assertEquals(available,node(get(fixture.owner(),path)).path("writable").asBoolean());
            if (available) {
                assertEquals("qa-v1",presentation.path("policyVersion").asString());
                var terms=presentation.path("terms");
                assertFalse(terms.path("development").asBoolean());
                assertEquals(informationTerms,terms.path("information").asString());
                assertEquals(imageTerms,terms.path("image").asString());
            } else {
                assertTrue(presentation.path("terms").isNull());
            }

            for (String material : List.of("INFORMATION","IMAGE")) {
                var request=new HashMap<String,Object>(Map.of(
                        "expectedVersion",0,"material",material,"accepted",true,"policyVersion",requestedVersion));
                if ("IMAGE".equals(material)) request.put("sourceAsset",fixture.asset());
                var response=post(fixture.owner(),path,null,request);
                assertEquals(expectedStatus,response.statusCode(),string(response));
                if (expectedStatus==200) assertEquals(requestedVersion,node(response).path("policy").asString());
                if (enabled && expectedStatus==503)
                    assertEquals("이용허락 문구를 확인할 수 없어 동의를 기록할 수 없습니다.",string(response));
            }
            assertEquals(expectedStatus==200 ? 2 : 0,db.queryForObject(
                    "SELECT COUNT(*) FROM SUBMISSION_MATERIAL_LICENSE WHERE submission_id=?",Integer.class,fixture.submission()));
        } finally {
            ReflectionTestUtils.setField(reviewImages,"policy",reviewPolicy);
        }
    }

    private void acceptInformation(Member owner,String submission,long version) throws Exception {
        var response=post(owner,ROOT+"/"+submission+"/material-licenses",null,
                Map.of("expectedVersion",version,"material","INFORMATION","accepted",true,"policyVersion","ugc-dev-v1"));
        assertEquals(200,response.statusCode(),string(response));
    }

    private void acceptImage(ImageApprovalFixture fixture,long version) throws Exception {
        var response=post(fixture.owner(),ROOT+"/"+fixture.submission()+"/material-licenses",null,
                Map.of("expectedVersion",version,"sourceAsset",fixture.asset(),"material","IMAGE","accepted",true,"policyVersion","ugc-dev-v1"));
        assertEquals(200,response.statusCode(),string(response));
    }

    private static void assertLicenseRequired(String material,HttpResponse<byte[]> response) {
        assertEquals(409,response.statusCode(),string(response));
        assertTrue(string(response).startsWith(material+"_LICENSE_REQUIRED:"),string(response));
    }

    @Test
    void imageApprovalIsPrivateUntilAtomicPublicationAndReplaysApproval() throws Exception {
        var fixture = newImageApproval();
        String approvalPath = adminPath(fixture.submission())+"/image-approvals";
        assertEquals(401,post(null,approvalPath,fixture.key(),fixture.input()).statusCode());
        assertEquals(403,post(fixture.owner(),approvalPath,fixture.key(),fixture.input()).statusCode());
        for (var invalid : List.of("rights","attachmentId","revisionNo","expectedVersion")) {
            var input = new LinkedHashMap<>(fixture.input());
            input.remove(invalid);
            assertEquals(422,post(fixture.admin(),approvalPath,fixture.key(),input).statusCode(),invalid);
        }
        var wrong = new LinkedHashMap<>(fixture.input());
        wrong.put("attachmentId",uploadedAsset(member("ROLE_USER")));
        assertEquals(409,post(fixture.admin(),approvalPath,fixture.key(),wrong).statusCode());
        wrong.putAll(fixture.input());
        wrong.put("revisionNo",2);
        assertEquals(409,post(fixture.admin(),approvalPath,fixture.key(),wrong).statusCode());
        wrong.putAll(fixture.input());
        wrong.put("expectedVersion",1);
        assertEquals(409,post(fixture.admin(),approvalPath,fixture.key(),wrong).statusCode());
        wrong.putAll(fixture.input());
        wrong.put("rights",Map.of("decision","GRANTED","scope","PUBLIC_WEB","evidence","합성",
                "validFrom","2020-01-01T00:00:00Z","validUntil","2020-02-01T00:00:00Z"));
        assertEquals(422,post(fixture.admin(),approvalPath,fixture.key(),wrong).statusCode());

        var queued = enqueue(fixture);
        long job = queued.path("id").longValue();
        assertEquals("PENDING",queued.path("state").asString());
        assertEquals(queued,enqueue(fixture));
        assertEquals(409,post(fixture.admin(),approvalPath,UUID.randomUUID(),fixture.input()).statusCode());
        wrong = new LinkedHashMap<>(fixture.input());
        wrong.put("reason","다른 사유");
        assertEquals(409,post(fixture.admin(),approvalPath,fixture.key(),wrong).statusCode());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?",Integer.class,fixture.asset()));
        assertEquals(0,countCatalogName(fixture.name()));
        assertEquals(409,post(fixture.owner(),ROOT+"/"+fixture.submission()+"/cancel",null,Map.of("expectedVersion",0)).statusCode());
        assertEquals(409,reviseAsAdmin(fixture.admin(),fixture.submission(),0,draft(null)).statusCode());
        assertEquals(409,decideAsAdmin(fixture.admin(),fixture.submission(),UUID.randomUUID(),"REJECT",0,1).statusCode());
        assertEquals(409,approve(fixture.admin(),fixture.submission(),UUID.randomUUID(),0,1).statusCode());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM PUBLIC_SAKE_IMAGE WHERE asset_id=?",Integer.class,fixture.asset()));

        imageWorker.runOnce();
        var result = jobView(fixture);
        assertEquals(job,result.path("id").longValue());
        assertEquals("COMPLETED",result.path("state").asString(),result.toString());
        assertEquals(1,result.path("attempts").intValue());
        assertTrue(result.path("requestedByCurrentAdmin").booleanValue());
        assertFalse(node(get(member("ROLE_ADMIN"),jobPath(fixture))).path("requestedByCurrentAdmin").booleanValue());
        assertTrue(node(get(fixture.admin(), adminPath(fixture.submission()))).path("approval").path("includesImage").booleanValue());
        long sake = result.path("approval").path("sakeNo").longValue();
        assertTrue(sake>0);
        var ownerSummary = node(get(fixture.owner(),ROOT+"/"+fixture.submission())).path("submission");
        assertEquals(sake,ownerSummary.path("sakeNo").longValue());
        assertFalse(ownerSummary.path("approvalInProgress").booleanValue());
        assertEquals(result,enqueue(fixture));
        String publicPath = "/api/images/sakes/"+sake+"/"+fixture.asset();
        var served = get(null,publicPath);
        assertEquals(200,served.statusCode());
        assertTrue(served.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertEquals("nosniff",served.headers().firstValue("X-Content-Type-Options").orElseThrow());
        String objectKey = db.queryForObject("SELECT object_key FROM IMAGE_OBJECT WHERE asset_id=? AND storage_area='DELIVERY'",
                String.class,fixture.asset());
        assertArrayEquals(staging.objects.get(objectKey).bytes(),served.body());
        assertEquals(1,delivery.writes.get(objectKey));
        assertEquals(publicPath,node(get(null,"/api/sake/"+sake)).path("imageUrl").asString());
        publication.recordRights(UUID.fromString(fixture.asset()),
                com.sakezuki.backend.image.ImagePublicationService.Decision.REVOKED,"합성 철회","fixture",null,null);
        assertEquals(404,get(null,publicPath).statusCode());
        assertTrue(node(get(null,"/api/sake/"+sake)).path("imageUrl").isNull());
        db.update("DELETE FROM MEMBER_AUTHORITY WHERE member_no=?",fixture.admin().no());
        assertEquals(403,post(fixture.admin(),approvalPath,fixture.key(),fixture.input()).statusCode());
    }

    @RepeatedTest(10)
    void lostDeliveryPutResponseReusesTheSameBytesAndObjectOnRetry() throws Exception {
        var fixture = newImageApproval();
        long job = enqueue(fixture).path("id").longValue();
        makeFixtureDue(job);
        String before = jobTiming(job);
        delivery.afterWrite = () -> { throw new IOException("synthetic lost response"); };
        try {
            imageWorker.runOnce();
        } finally {
            delivery.afterWrite = () -> {};
        }
        var failed = jobView(fixture);
        assertEquals("RETRYABLE_FAILURE",failed.path("state").asString(),() -> "Before: "+before+" / After: "+jobTiming(job));
        assertEquals("DELIVERY_PUT_IO",failed.path("failureCode").asString());
        assertEquals(0,countCatalogName(fixture.name()));
        imageWorker.runOnce();
        assertEquals(1,jobView(fixture).path("attempts").intValue());
        assertEquals(200,post(fixture.admin(),jobPath(fixture)+"/"+job+"/retry",null,Map.of()).statusCode());
        makeFixtureDue(job);
        imageWorker.runOnce();
        var complete = jobView(fixture);
        assertEquals("COMPLETED",complete.path("state").asString(),complete.toString());
        assertEquals(failed.path("deliveryObjectId"),complete.path("deliveryObjectId"));
        assertEquals(2,complete.path("attempts").intValue());
        String objectKey = db.queryForObject("SELECT object_key FROM IMAGE_OBJECT WHERE id=?",
                String.class,complete.path("deliveryObjectId").longValue());
        assertEquals(1,delivery.writes.get(objectKey));
        System.out.println("Lost PUT fixture: "+before+" -> "+jobTiming(job));
    }

    @ParameterizedTest
    @ValueSource(strings={"RIGHTS","ADMIN","CANCEL"})
    void changesWhileStorageIsInFlightCannotPublish(String change) throws Exception {
        var fixture = newImageApproval();
        long job = enqueue(fixture).path("id").longValue();
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        delivery.beforeWrite = () -> { entered.countDown(); await(resume); };
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = pool.submit(imageWorker::runOnce);
            try {
                assertTrue(entered.await(10,TimeUnit.SECONDS));
                assertEquals(0,countCatalogName(fixture.name()));
                if ("RIGHTS".equals(change)) {
                    publication.recordRights(UUID.fromString(fixture.asset()),
                            com.sakezuki.backend.image.ImagePublicationService.Decision.REVOKED,"합성 철회","fixture",null,null);
                } else if ("ADMIN".equals(change)) {
                    db.update("DELETE FROM MEMBER_AUTHORITY WHERE member_no=?",fixture.admin().no());
                } else {
                    assertEquals(200,post(fixture.admin(),jobPath(fixture)+"/"+job+"/cancel",null,Map.of()).statusCode());
                    assertEquals(200,post(fixture.owner(),ROOT+"/"+fixture.submission()+"/cancel",null,
                            Map.of("expectedVersion",0)).statusCode());
                }
            } finally {
                resume.countDown();
            }
            pending.get(10,TimeUnit.SECONDS);
        } finally {
            delivery.beforeWrite = () -> {};
        }
        var result = jobView(fixture,member("ROLE_ADMIN"));
        assertEquals("CANCEL".equals(change) ? "CANCELLED" : "REQUIRES_REVIEW",result.path("state").asString(),result.toString());
        assertEquals(0,countCatalogName(fixture.name()));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_APPROVAL WHERE submission_id=?",Integer.class,fixture.submission()));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM PUBLIC_SAKE_IMAGE WHERE asset_id=?",Integer.class,fixture.asset()));
    }

    @Test
    void expiredWorkerCannotAdvanceAReplacementObjectsGeneration() throws Exception {
        var fixture = newImageApproval();
        long id = enqueue(fixture).path("id").longValue();
        var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
        ImageApprovalJobs.Job first;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CountDownLatch(1);
            var one = pool.submit(() -> { await(start); return tx.execute(status -> imageJobs.claim()); });
            var two = pool.submit(() -> { await(start); return tx.execute(status -> imageJobs.claim()); });
            start.countDown();
            var claims = List.of(one.get(10,TimeUnit.SECONDS),two.get(10,TimeUnit.SECONDS));
            assertEquals(1,claims.stream().filter(Optional::isPresent).count());
            first = claims.stream().flatMap(Optional::stream).findFirst().orElseThrow();
        }
        assertEquals(id,first.id());
        db.update("UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?",id);
        var second = claimFromSeparateJvm(id);
        assertEquals(first.generation()+1,second.generation());
        try (var permit = images.admit()) {
            assertThrows(ImageApprovalJobs.Superseded.class,() -> permit.promote(first.asset(),imageApprovals.promotion(first)));
            imageJobs.fail(first,"LATE_FAILURE",false);
            assertEquals("PROCESSING",jobView(fixture).path("state").asString());
            var prepared = permit.promote(second.asset(),imageApprovals.promotion(second));
            assertThrows(ImageApprovalJobs.Superseded.class,() -> imageApprovals.complete(first,prepared));
            imageApprovals.complete(second,prepared);
        }
        assertEquals("COMPLETED",jobView(fixture).path("state").asString());
        assertEquals(2,jobView(fixture).path("attempts").intValue());
    }

    @Test
    void emptyWorkerPollingLeavesThePermitFreeEvenWhileReadingMySql() throws Exception {
        var fixture = newImageApproval();
        long id = enqueue(fixture).path("id").longValue();
        db.update("UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET due_at=UTC_TIMESTAMP(6)+INTERVAL 1 HOUR WHERE id=?",id);
        try {
            assertFalse(imageJobs.hasDueWork());
            // Control: the old order holds the same permit around an empty claim.
            var owner = member("ROLE_USER");
            var slotTaken = new CountDownLatch(1);
            var exitOldOrder = new CountDownLatch(1);
            var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var oldOrder = pool.submit(() -> {
                    try (var permit = images.admit()) {
                        slotTaken.countDown();
                        await(exitOldOrder);
                        assertTrue(tx.execute(status -> imageJobs.claim()).isEmpty());
                    }
                    return null;
                });
                try {
                    assertTrue(slotTaken.await(10,TimeUnit.SECONDS));
                    int writes = staging.writeRequests.get();
                    var response = upload(owner,UUID.randomUUID(),"image/jpeg",image("jpeg"));
                    assertEquals(503,response.statusCode(),string(response));
                    assertEquals(writes,staging.writeRequests.get());
                    assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_ATTACHMENT WHERE owner_no=?",
                            Integer.class,owner.no()));
                } finally { exitOldOrder.countDown(); }
                oldOrder.get(10,TimeUnit.SECONDS);
            }
            String plan = db.queryForObject("EXPLAIN ANALYZE "+ImageApprovalJobs.DUE_WORK_SQL,String.class);
            assertNotNull(plan);
            assertTrue(plan.contains("idx_image_approval_poll") && plan.contains("Limit: 1"),plan);
            System.out.println("Empty approval poll plan: "+plan.replace('\n',' '));
            var probed = new CountDownLatch(1);
            var finish = new CountDownLatch(1);
            var claims = new AtomicInteger();
            var observedJobs = new ImageApprovalJobs(org.springframework.jdbc.core.simple.JdbcClient.create(db)) {
                @Override boolean hasDueWork() {
                    boolean due = super.hasDueWork();
                    probed.countDown();
                    await(finish);
                    return due;
                }

                @Override Optional<Job> claim() {
                    claims.incrementAndGet();
                    return super.claim();
                }
            };
            var worker = new ImageApprovalWorker(observedJobs,imageApprovals,images,manager,true);
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var polling = pool.submit(worker::runOnce);
                try {
                    assertTrue(probed.await(10,TimeUnit.SECONDS));
                    for (int i=0; i<5; i++) {
                        var response = upload(member("ROLE_USER"),UUID.randomUUID(),"image/jpeg",image("jpeg"));
                        assertEquals(201,response.statusCode(),string(response));
                    }
                } finally { finish.countDown(); }
                polling.get(10,TimeUnit.SECONDS);
            }
            for (int i=0; i<20; i++) worker.runOnce();
            assertEquals(0,claims.get());
            var untouched = imageJobs.byId(id).orElseThrow();
            assertEquals(0,untouched.attempts());
            assertEquals(0,untouched.generation());
        } finally {
            assertEquals(200,post(fixture.admin(),jobPath(fixture)+"/"+id+"/cancel",null,Map.of()).statusCode());
        }
    }

    @Test
    void terminalHistoryIsExcludedFromTheIndexedDueRange() {
        var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
        tx.executeWithoutResult(status -> {
            db.execute("""
                    CREATE TEMPORARY TABLE fixture_due_history (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY, due_at DATETIME(6) NULL,
                        INDEX idx_image_approval_poll (due_at,id))
                    """);
            try {
                assertEquals(20000,db.update("""
                        INSERT INTO fixture_due_history(due_at)
                        SELECT NULL FROM SAKE s CROSS JOIN (SELECT 1 UNION ALL SELECT 2) copy LIMIT 20000
                        """));
                db.update("INSERT INTO fixture_due_history(due_at) VALUES(UTC_TIMESTAMP(6)+INTERVAL 1 DAY)");
                String query = ImageApprovalJobs.DUE_WORK_SQL.replace("SUBMISSION_IMAGE_APPROVAL_JOB","fixture_due_history");
                String plan = db.queryForObject("EXPLAIN ANALYZE " + query,String.class);
                assertNotNull(plan);
                assertTrue(plan.contains("idx_image_approval_poll") && plan.contains("rows=0"),plan);
                var nanos = new long[25];
                for (int i=0; i<nanos.length; i++) {
                    long start = System.nanoTime();
                    assertTrue(db.queryForList(query).isEmpty());
                    nanos[i] = System.nanoTime()-start;
                }
                Arrays.sort(nanos);
                System.out.println("No due jobs (20000 terminal index keys), 25 query median µs="+nanos[12]/1000
                        +" plan="+plan.replace('\n',' '));
            } finally { db.execute("DROP TEMPORARY TABLE fixture_due_history"); }
        });
    }

    @Test
    void expiredExhaustedWorkFinalizesWithoutAnotherAttemptOrStorageWrite() throws Exception {
        var fixture = newImageApproval();
        long id = enqueue(fixture).path("id").longValue();
        db.update("""
                UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET state='PROCESSING',generation=4,attempts=4,
                    last_attempt_at=UTC_TIMESTAMP(6)-INTERVAL 5 MINUTE,due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND
                WHERE id=?
                """,id);
        int writes = delivery.writeRequests.get();
        assertTrue(imageJobs.hasDueWork());
        imageWorker.runOnce();
        var terminal = imageJobs.byId(id).orElseThrow();
        assertEquals("REQUIRES_REVIEW",terminal.state());
        assertEquals("ATTEMPTS_EXHAUSTED",terminal.failure());
        assertEquals(4,terminal.attempts());
        assertEquals(5,terminal.generation());
        assertNull(terminal.due());
        assertEquals(writes,delivery.writeRequests.get());
    }

    @Test
    void anotherWorkerCanClaimAfterTheHintWithoutDuplicateExecution() throws Exception {
        var fixture = newImageApproval();
        long id = enqueue(fixture).path("id").longValue();
        var waiting = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var observedJobs = new ImageApprovalJobs(org.springframework.jdbc.core.simple.JdbcClient.create(db)) {
            @Override boolean hasDueWork() {
                boolean due = super.hasDueWork();
                assertTrue(due);
                waiting.countDown();
                await(resume);
                return true;
            }
        };
        var first = new ImageApprovalWorker(observedJobs,imageApprovals,images,manager,true);
        ImageApprovalJobs.Job winner;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var polling = pool.submit(first::runOnce);
            try {
                assertTrue(waiting.await(10,TimeUnit.SECONDS));
                winner = claimFromSeparateJvm(id);
                assertEquals(id,winner.id());
            } finally { resume.countDown(); }
            polling.get(10,TimeUnit.SECONDS);
        }
        assertEquals(1,imageJobs.byId(id).orElseThrow().attempts());
        try (var permit = images.admit()) {
            var prepared = permit.promote(winner.asset(),imageApprovals.promotion(winner));
            imageApprovals.complete(winner,prepared);
        }
        assertEquals("COMPLETED",jobView(fixture).path("state").asString());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_APPROVAL WHERE submission_id=?",Integer.class,fixture.submission()));
    }

    private ImageApprovalJobs.Job claimFromSeparateJvm(long id) throws Exception {
        var classpathFile = java.nio.file.Path.of(System.getProperty("sakezuki.claimProbeClasspath"));
        String classpath = java.nio.file.Files.readString(classpathFile).replace('\\','/');
        var arguments = java.nio.file.Files.createTempFile("sakezuki-claim-probe-", ".args");
        Process process = null;
        try {
            java.nio.file.Files.writeString(arguments,"-cp\n\""+classpath+"\"\n"+ImageApprovalClaimProbe.class.getName()+"\n");
            String javaBin = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            String executable = java.nio.file.Path.of(System.getProperty("java.home"),"bin",javaBin).toString();
            process = new ProcessBuilder(executable,"@"+arguments).redirectErrorStream(true).start();
            assertTrue(process.waitFor(20,TimeUnit.SECONDS),"claim probe did not exit");
            String result = new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
            assertEquals(0,process.exitValue(),result);
            assertTrue(result.lines().anyMatch(line -> line.equals("CLAIMED "+id)),result);
            return imageJobs.byId(id).orElseThrow();
        } finally {
            if (process!=null && process.isAlive()) {
                process.destroyForcibly();
                assertTrue(process.waitFor(5,TimeUnit.SECONDS),"claim probe still running");
            }
            java.nio.file.Files.deleteIfExists(arguments);
        }
    }

    @ParameterizedTest
    @ValueSource(ints={1205,1213})
    void pollDatabaseFailuresAndInterruptionsReleaseTheSinglePermit(int code) throws Exception {
        var failure = new org.springframework.dao.CannotAcquireLockException("fixture",
                new java.sql.SQLException("fixture","40001",code));
        assertTrue(ImageApprovalWorker.isLockContention(failure));
        var candidateJobs = org.mockito.Mockito.mock(ImageApprovalJobs.class);
        var worker = new ImageApprovalWorker(candidateJobs,imageApprovals,images,manager,true);
        org.mockito.Mockito.when(candidateJobs.hasDueWork()).thenThrow(failure);
        assertSame(failure,assertThrows(org.springframework.dao.DataAccessException.class,worker::runOnce));
        org.mockito.Mockito.verify(candidateJobs,org.mockito.Mockito.never()).claim();
        org.mockito.Mockito.reset(candidateJobs);
        org.mockito.Mockito.when(candidateJobs.hasDueWork()).thenReturn(true);
        org.mockito.Mockito.when(candidateJobs.claim()).thenThrow(failure);
        assertSame(failure,assertThrows(org.springframework.dao.DataAccessException.class,worker::runOnce));
        try (var permit = images.admit()) {
            assertThrows(IOException.class,images::admit);
        }
        org.mockito.Mockito.clearInvocations(candidateJobs);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            pool.submit(() -> {
                Thread.currentThread().interrupt();
                worker.runOnce();
                assertTrue(Thread.currentThread().isInterrupted());
            }).get(10,TimeUnit.SECONDS);
        }
        worker.stopClaiming();
        worker.runOnce();
        org.mockito.Mockito.verifyNoInteractions(candidateJobs);
        try (var permit = images.admit()) {
            assertThrows(IOException.class,images::admit);
        }
    }

    @Test
    void sharedAdmissionDoesNotReserveUploadQuotaOrWorkerAttempts() throws Exception {
        var fixture = newImageApproval();
        enqueue(fixture);
        var uploadEntered = new CountDownLatch(1);
        var uploadResume = new CountDownLatch(1);
        var uploader = member("ROLE_USER");
        staging.beforeWrite = () -> { uploadEntered.countDown(); await(uploadResume); };
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var uploadInProgress = pool.submit(() -> upload(uploader,UUID.randomUUID(),"image/jpeg",image("jpeg")));
            try {
                assertTrue(uploadEntered.await(10,TimeUnit.SECONDS));
                imageWorker.runOnce();
                assertEquals(0,jobView(fixture).path("attempts").intValue());
            } finally { uploadResume.countDown(); }
            assertEquals(201,uploadInProgress.get(10,TimeUnit.SECONDS).statusCode());
        } finally { staging.beforeWrite = () -> {}; }

        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        delivery.beforeWrite = () -> { entered.countDown(); await(resume); };
        var other = member("ROLE_USER");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var running = pool.submit(imageWorker::runOnce);
            try {
                assertTrue(entered.await(10,TimeUnit.SECONDS));
                for (var owner : List.of(fixture.owner(),other)) {
                    long rows = db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_ATTACHMENT WHERE owner_no=?",Long.class,owner.no());
                    long bytes = db.queryForObject("SELECT COALESCE(SUM(reserved_bytes),0) FROM SUBMISSION_ATTACHMENT WHERE owner_no=?",
                            Long.class,owner.no());
                    assertEquals(503,upload(owner,UUID.randomUUID(),"image/jpeg",image("jpeg")).statusCode());
                    assertEquals(rows,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_ATTACHMENT WHERE owner_no=?",Long.class,owner.no()));
                    assertEquals(bytes,db.queryForObject("SELECT COALESCE(SUM(reserved_bytes),0) FROM SUBMISSION_ATTACHMENT WHERE owner_no=?",
                            Long.class,owner.no()));
                }
            } finally {
                resume.countDown();
            }
            running.get(10,TimeUnit.SECONDS);
        } finally {
            delivery.beforeWrite = () -> {};
        }
        assertEquals("COMPLETED",jobView(fixture).path("state").asString());
        assertEquals(201,upload(other,UUID.randomUUID(),"image/jpeg",image("jpeg")).statusCode());
    }

    @ParameterizedTest
    @ValueSource(strings={"SAKE_IMAGE","SUBMISSION_APPROVAL","SUBMISSION_EVENT","SUBMISSION_IMAGE_APPROVAL_JOB"})
    void finalPublicationFailureRollsBackCatalogAndOnlyLeavesPrivateDelivery(String table) throws Exception {
        var fixture = newImageApproval();
        enqueue(fixture);
        String constraint = switch (table) {
            case "SAKE_IMAGE" -> "asset_id <> '"+fixture.asset()+"'";
            case "SUBMISSION_APPROVAL" -> "submission_id <> '"+fixture.submission()+"'";
            case "SUBMISSION_EVENT" -> "submission_id <> '"+fixture.submission()+"' OR next_status <> 'APPROVED'";
            default -> "submission_id <> '"+fixture.submission()+"' OR state <> 'COMPLETED'";
        };
        db.execute("ALTER TABLE "+table+" ADD CONSTRAINT fixture_image_approval_failure CHECK ("+constraint+")");
        try {
            imageWorker.runOnce();
        } finally {
            db.execute("ALTER TABLE "+table+" DROP CHECK fixture_image_approval_failure");
        }
        var failed = jobView(fixture);
        assertEquals("REQUIRES_REVIEW",failed.path("state").asString(),failed.toString());
        assertEquals(0,countCatalogName(fixture.name()));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM SAKE_IMAGE WHERE asset_id=?",Integer.class,fixture.asset()));
        assertEquals("VERIFIED",db.queryForObject("SELECT storage_state FROM IMAGE_OBJECT WHERE id=?",String.class,
                failed.path("deliveryObjectId").longValue()));
        assertEquals("PENDING",db.queryForObject("SELECT status FROM CATALOG_SUBMISSION WHERE id=?",String.class,fixture.submission()));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_APPROVAL WHERE submission_id=?",Integer.class,fixture.submission()));
        var replacement = post(fixture.admin(),adminPath(fixture.submission())+"/image-approvals",UUID.randomUUID(),fixture.input());
        assertEquals(202,replacement.statusCode(),string(replacement));
        imageWorker.runOnce();
        var reused = jobView(fixture);
        assertEquals("COMPLETED",reused.path("state").asString(),reused.toString());
        assertEquals(failed.path("deliveryObjectId"),reused.path("deliveryObjectId"));
    }

    @Test
    void realV9LockTimeoutPreservesVerifiedCopyAndRetriesTheSameJob() throws Exception {
        var fixture = newImageApproval();
        long id = enqueue(fixture).path("id").longValue();
        var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            tx.executeWithoutResult(status -> {
                db.queryForObject("SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1 FOR UPDATE",Integer.class);
                var worker = pool.submit(imageWorker::runOnce);
                try {
                    worker.get(12,TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            });
        }
        var parked = jobView(fixture);
        assertEquals("RETRYABLE_FAILURE",parked.path("state").asString(),parked.toString());
        assertEquals("DB_LOCK_CONTENTION",parked.path("failureCode").asString());
        assertEquals("VERIFIED",db.queryForObject("SELECT storage_state FROM IMAGE_OBJECT WHERE id=?",String.class,
                parked.path("deliveryObjectId").longValue()));
        assertEquals(0,countCatalogName(fixture.name()));
        assertEquals(200,post(fixture.admin(),jobPath(fixture)+"/"+id+"/retry",null,Map.of()).statusCode());
        imageWorker.runOnce();
        assertEquals("COMPLETED",jobView(fixture).path("state").asString());
    }

    @Test
    void lateStagingReadCannotCreateDeliveryIntentAfterNewWorkerClaims() throws Exception {
        var fixture = newImageApproval();
        long id = enqueue(fixture).path("id").longValue();
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        staging.afterRead = () -> { entered.countDown(); await(resume); };
        ImageApprovalJobs.Job replacement;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var old = pool.submit(imageWorker::runOnce);
            try {
                assertTrue(entered.await(10,TimeUnit.SECONDS));
                db.update("UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?",id);
                var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
                replacement = tx.execute(status -> imageJobs.claim()).orElseThrow();
            } finally {
                resume.countDown();
            }
            old.get(10,TimeUnit.SECONDS);
        } finally {
            staging.afterRead = () -> {};
        }
        assertEquals(2,replacement.generation());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM IMAGE_OBJECT WHERE asset_id=? AND storage_area='DELIVERY'",
                Integer.class,fixture.asset()));
        try (var permit = images.admit()) {
            var prepared = permit.promote(replacement.asset(),imageApprovals.promotion(replacement));
            assertEquals(0,countCatalogName(fixture.name()));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM PUBLIC_SAKE_IMAGE WHERE asset_id=?",Integer.class,fixture.asset()));
            imageApprovals.complete(replacement,prepared);
        }
        assertEquals("COMPLETED",jobView(fixture).path("state").asString());
    }

    @Test
    void jobRegistrationRollsBackGrantAndDatabaseRejectsInvalidActiveRows() throws Exception {
        var fixture = newImageApproval();
        db.execute("ALTER TABLE SUBMISSION_IMAGE_APPROVAL_JOB ADD CONSTRAINT fixture_image_registration_failure CHECK "
                +"(submission_id <> '"+fixture.submission()+"')");
        try {
            assertEquals(500,post(fixture.admin(),adminPath(fixture.submission())+"/image-approvals",fixture.key(),fixture.input()).statusCode());
        } finally {
            db.execute("ALTER TABLE SUBMISSION_IMAGE_APPROVAL_JOB DROP CHECK fixture_image_registration_failure");
        }
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?",Integer.class,fixture.asset()));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_IMAGE_APPROVAL_JOB WHERE submission_id=?",
                Integer.class,fixture.submission()));
        long first = enqueue(fixture).path("id").longValue();
        var invalid = assertThrows(org.springframework.dao.DataAccessException.class,() -> db.update(
                "UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET due_at=NULL WHERE id=?",first));
        assertEquals(3819,((java.sql.SQLException)invalid.getMostSpecificCause()).getErrorCode());
        assertThrows(DataIntegrityViolationException.class,() -> db.update(
                "UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET revision_no=99 WHERE id=?",first));
        assertEquals(200,post(fixture.admin(),jobPath(fixture)+"/"+first+"/cancel",null,Map.of()).statusCode());
        assertEquals(202,post(fixture.admin(),adminPath(fixture.submission())+"/image-approvals",UUID.randomUUID(),fixture.input()).statusCode());
        assertThrows(DataIntegrityViolationException.class,() -> db.update("""
                UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET state='PENDING',due_at=UTC_TIMESTAMP(6),
                  failure_code=NULL,cancelled_by=NULL WHERE id=?
                """,first));
        imageWorker.runOnce();
        assertEquals("COMPLETED",jobView(fixture).path("state").asString());
        var history = get(fixture.admin(),jobPath(fixture)+"/"+first);
        assertEquals(200,history.statusCode());
        assertEquals("CANCELLED",node(history).path("state").asString());
    }

    @RepeatedTest(10)
    void earlierDueJobCanLeaveTargetPendingWithoutAStorageFailure() throws Exception {
        var earlier = newImageApproval();
        var target = newImageApproval();
        long earlierId = enqueue(earlier).path("id").longValue();
        long targetId = enqueue(target).path("id").longValue();
        makeFixtureDue(targetId);
        db.update("UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 MINUTE WHERE id=?", earlierId);
        var queue = db.queryForList("""
                SELECT id,due_at,attempts,generation FROM SUBMISSION_IMAGE_APPROVAL_JOB
                WHERE id IN (?,?) ORDER BY due_at,id
                """, earlierId, targetId);
        assertEquals(earlierId, ((Number) queue.getFirst().get("id")).longValue(), queue.toString());

        imageWorker.runOnce();
        assertEquals("COMPLETED", jobView(earlier).path("state").asString(), queue.toString());
        var stillPending = jobView(target);
        assertEquals("PENDING", stillPending.path("state").asString(), queue.toString());
        assertEquals(0, stillPending.path("attempts").intValue());
        assertEquals(0L, db.queryForObject("SELECT generation FROM SUBMISSION_IMAGE_APPROVAL_JOB WHERE id=?", Long.class, targetId));

        imageWorker.runOnce();
        assertEquals("COMPLETED", jobView(target).path("state").asString(), queue.toString());
        System.out.println("Ordered fixture: "+queue+" -> "+jobTiming(targetId));
    }

    @ParameterizedTest
    @ValueSource(strings={"STAGING_MISSING","STAGING_DAMAGED","DELIVERY_DAMAGED"})
    void permanentMediaFailureNeedsReviewAndNeverOverwrites(String reason) throws Exception {
        var fixture = newImageApproval();
        long job = enqueue(fixture).path("id").longValue();
        makeFixtureDue(job);
        String key = db.queryForObject("SELECT object_key FROM IMAGE_OBJECT WHERE asset_id=? AND storage_area='STAGING'",
                String.class,fixture.asset());
        var original = staging.objects.get(key);
        byte[] changed = original.bytes().clone();
        changed[0] ^= 1;
        var corrupt = new ImageStorage.Payload(original.contentType(),original.cacheControl(),original.declaredSha256(),changed);
        switch (reason) {
            case "STAGING_MISSING" -> staging.objects.remove(key);
            case "STAGING_DAMAGED" -> staging.objects.put(key,corrupt);
            default -> delivery.objects.put(key,corrupt);
        }
        int writes = delivery.writeRequests.get();
        imageWorker.runOnce();
        var review = jobView(fixture);
        assertEquals("REQUIRES_REVIEW",review.path("state").asString(),() -> jobTiming(job));
        assertEquals(reason,review.path("failureCode").asString());
        assertEquals(writes,delivery.writeRequests.get());
        assertEquals(0,countCatalogName(fixture.name()));
        System.out.println("Permanent media fixture "+reason+": "+jobTiming(job));
    }

    @RepeatedTest(9)
    void repeatsDeliveryDamageInAnIsolatedQueue() throws Exception {
        permanentMediaFailureNeedsReviewAndNeverOverwrites("DELIVERY_DAMAGED");
    }

    private void makeFixtureDue(long job) {
        assertEquals(1,db.update("""
                UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND
                WHERE id=? AND state IN ('PENDING','RETRYABLE_FAILURE')
                """,job));
    }

    private String jobTiming(long job) {
        return db.queryForList("""
                SELECT j.id,j.state,j.created_at,j.due_at,j.attempts,j.generation,
                       j.last_attempt_at,UTC_TIMESTAMP(6) AS db_now
                FROM SUBMISSION_IMAGE_APPROVAL_JOB j
                WHERE j.id=? OR j.due_at IS NOT NULL ORDER BY j.due_at,j.id LIMIT 16
                """,job).toString();
    }

    @Test
    void futureDueBusyPermitShutdownAndStaleHintLeaveTheRealJobUnclaimed() throws Exception {
        var fixture = newImageApproval();
        long job = enqueue(fixture).path("id").longValue();
        String postpone = "UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET due_at=UTC_TIMESTAMP(6)+INTERVAL 1 HOUR WHERE id=?";
        db.update(postpone,job);
        assertFalse(imageJobs.hasDueWork());
        imageWorker.runOnce();
        assertUnclaimed(job);

        makeFixtureDue(job);
        try (var permit = images.admit()) {
            assertTrue(imageJobs.hasDueWork());
            imageWorker.runOnce();
            assertUnclaimed(job);
        }

        var closed = new ImageApprovalWorker(imageJobs,imageApprovals,images,manager,true);
        closed.stopClaiming();
        closed.runOnce();
        assertUnclaimed(job);

        var shifted = new ImageApprovalJobs(org.springframework.jdbc.core.simple.JdbcClient.create(db)) {
            @Override boolean hasDueWork() {
                String before = jobTiming(job);
                assertTrue(super.hasDueWork(),before);
                // Change only the test-owned job between the hint and the authoritative claim.
                db.update(postpone,job);
                System.out.println("Due boundary fixture: "+before+" -> "+jobTiming(job));
                return true;
            }

            @Override Optional<Job> claim() {
                var actual = super.claim();
                assertTrue(actual.isEmpty(),() -> jobTiming(job));
                return actual;
            }
        };
        new ImageApprovalWorker(shifted,imageApprovals,images,manager,true).runOnce();
        assertUnclaimed(job);
        makeFixtureDue(job);
        imageWorker.runOnce();
        assertEquals("COMPLETED",jobView(fixture).path("state").asString(),() -> jobTiming(job));
    }

    private void assertUnclaimed(long job) {
        var pending = imageJobs.byId(job).orElseThrow();
        assertEquals(0,pending.attempts(),() -> jobTiming(job));
        assertEquals(0,pending.generation(),() -> jobTiming(job));
        assertEquals("PENDING",db.queryForObject(
                "SELECT state FROM SUBMISSION_IMAGE_APPROVAL_JOB WHERE id=?",String.class,job));
    }

    @Test
    void automaticRetryBudgetReleasesSubmissionAfterFourStorageFailures() throws Exception {
        var fixture = newImageApproval();
        long id = enqueue(fixture).path("id").longValue();
        delivery.writesFail = true;
        try {
            for (int attempt=1; attempt<=4; attempt++) {
                imageWorker.runOnce();
                var result = jobView(fixture);
                assertEquals(attempt,result.path("attempts").intValue());
                if (attempt<4) {
                    assertEquals("RETRYABLE_FAILURE",result.path("state").asString());
                    assertEquals(200,post(fixture.admin(),jobPath(fixture)+"/"+id+"/retry",null,Map.of()).statusCode());
                } else {
                    assertEquals("REQUIRES_REVIEW",result.path("state").asString());
                    assertEquals(409,post(fixture.admin(),jobPath(fixture)+"/"+id+"/retry",null,Map.of()).statusCode());
                }
            }
        } finally {
            delivery.writesFail = false;
        }
        assertEquals(200,post(fixture.owner(),ROOT+"/"+fixture.submission()+"/cancel",null,Map.of("expectedVersion",0)).statusCode());
    }

    @Test
    void ownerAndAdminReadOnlyApprovalStateWithTheirOwnProjections() throws Exception {
        var fixture = newImageApproval();
        long job = enqueue(fixture).path("id").longValue();
        assertOwnerJobFlag(fixture,true);
        assertEquals(404,get(member("ROLE_USER"),ROOT+"/"+fixture.submission()).statusCode());
        var adminPage = node(get(fixture.admin(),ADMIN+"?status=PENDING&size=50"));
        var summary = item(adminPage,fixture.submission()).path("approvalJob");
        assertEquals(job,summary.path("id").longValue());
        assertTrue(summary.path("active").booleanValue());
        assertEquals("PENDING",summary.path("state").asString());
        db.update("""
                UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET state='PROCESSING',generation=1,attempts=1,
                    due_at=UTC_TIMESTAMP(6)+INTERVAL 1 MINUTE,last_attempt_at=UTC_TIMESTAMP(6) WHERE id=?
                """,job);
        assertOwnerJobFlag(fixture,true);
        db.update("""
                UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET state='RETRYABLE_FAILURE',failure_code='TEST_STORAGE'
                 WHERE id=?
                """,job);
        assertOwnerJobFlag(fixture,true);
        var adminDetail = node(get(fixture.admin(),adminPath(fixture.submission())));
        assertEquals("TEST_STORAGE",adminDetail.path("submission").path("approvalJob").path("failureCode").asString());
        assertEquals(200,post(fixture.admin(),jobPath(fixture)+"/"+job+"/cancel",null,Map.of()).statusCode());
        assertOwnerJobFlag(fixture,false);
        var next = post(fixture.admin(),adminPath(fixture.submission())+"/image-approvals",UUID.randomUUID(),fixture.input());
        assertEquals(202,next.statusCode(),string(next));
        long latest = node(next).path("id").longValue();
        db.update("""
                UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET state='REQUIRES_REVIEW',failure_code='TEST_REVIEW',due_at=NULL
                WHERE id=?
                """,latest);
        assertOwnerJobFlag(fixture,false);
        var recent = node(get(fixture.admin(),adminPath(fixture.submission()))).path("submission").path("approvalJob");
        assertEquals(latest,recent.path("id").longValue());
        assertFalse(recent.path("active").booleanValue());
    }

    @Test
    void adminQueuePagesFiftyAndFiveBeforeReadingTheLatestWork() throws Exception {
        var admin = member("ROLE_ADMIN");
        String marker = "page-fixture-"+UUID.randomUUID();
        var expected = new ArrayList<String>();
        for (int i=0;i<55;i++) {
            String id = UUID.randomUUID().toString();
            expected.add(id);
            db.update("""
                    INSERT INTO CATALOG_SUBMISSION(id,owner_no,status,creation_key,payload_hash,created_at)
                    VALUES (?,?,'PENDING',?,REPEAT('0',64),'2025-01-01 00:00:00')
                    """,id,admin.no(),id);
            db.update("""
                    INSERT INTO SUBMISSION_REVISION(submission_id,revision_no,author_no,author_role,revision_kind,payload)
                    VALUES (?,1,?,'MEMBER','INITIAL',?)
                    """,id,admin.no(),json.writeValueAsString(Map.of("sake",Map.of("ja",marker,"ko","테스트"),"brewery",Map.of("existingNo",1))));
            db.update("UPDATE CATALOG_SUBMISSION SET current_revision_no=1,updated_at='2025-02-01 00:00:00'+INTERVAL ? SECOND WHERE id=?",i,id);
        }
        for (String sort : List.of("CREATED","UPDATED")) {
            String path = ADMIN+"?q="+marker+"&size=50&status=PENDING&sort="+sort;
            var firstPage = node(get(admin,path));
            var nextPage = node(get(admin,path+"&page=1"));
            assertEquals(50,firstPage.path("items").size());
            assertTrue(firstPage.path("hasMore").booleanValue());
            assertEquals(5,nextPage.path("items").size());
            assertFalse(nextPage.path("hasMore").booleanValue());
            var actual = new ArrayList<String>();
            for (var page : List.of(firstPage,nextPage)) {
                for (var row : page.path("items")) {
                    actual.add(row.path("id").asString());
                    assertTrue(row.path("approvalJob").isNull());
                }
            }
            assertEquals(sort.equals("UPDATED") ? expected.reversed() : expected.stream().sorted(Comparator.reverseOrder()).toList(),actual);
        }
        assertEquals(0,node(get(admin,ADMIN+"?q="+marker+"&status=REJECTED")).path("items").size());
    }

    @Test
    void readyUploadReplayDoesNotNeedTheImagePermitOrUseStorage() throws Exception {
        var owner = member("ROLE_USER");
        var key = UUID.randomUUID();
        byte[] bytes = image("png");
        var first = upload(owner,key,"image/png",bytes);
        assertEquals(201,first.statusCode());
        int reads = staging.readRequests.get();
        int writes = staging.writeRequests.get();
        try (var permit = images.admit()) {
            var replay = upload(owner,key,"image/png",bytes);
            assertEquals(201,replay.statusCode(),string(replay));
            assertEquals(node(first),node(replay));
            assertEquals(409,upload(owner,key,"image/jpeg",image("jpeg")).statusCode());
            assertEquals(503,upload(owner,UUID.randomUUID(),"image/jpeg",image("jpeg")).statusCode());
        }
        assertEquals(reads,staging.readRequests.get());
        assertEquals(writes,staging.writeRequests.get());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM SUBMISSION_ATTACHMENT WHERE owner_no=?",Integer.class,owner.no()));
    }

    @Test
    void disabledWorkerRejectsRetryButKeepsExistingReadReplayAndCancellation() throws Exception {
        var fixture = newImageApproval();
        long job = enqueue(fixture).path("id").longValue();
        db.update("""
                UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET state='RETRYABLE_FAILURE',generation=1,attempts=1,
                    failure_code='TEST_STORAGE',last_attempt_at=UTC_TIMESTAMP(6) WHERE id=?
                """,job);
        Object service = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(imageApprovals);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"enabled",false);
        try {
            String retry = jobPath(fixture)+"/"+job+"/retry";
            assertEquals(403,post(fixture.owner(),retry,null,Map.of()).statusCode());
            assertEquals("RETRYABLE_FAILURE",jobView(fixture).path("state").asString());
            assertEquals(503,post(fixture.admin(),retry,null,Map.of()).statusCode());
            assertEquals(job,enqueue(fixture).path("id").longValue());
            assertEquals(200,post(fixture.admin(),jobPath(fixture)+"/"+job+"/cancel",null,Map.of()).statusCode());
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(service,"enabled",true);
        }
    }

    private void assertOwnerJobFlag(ImageApprovalFixture fixture, boolean active) throws Exception {
        var detail = get(fixture.owner(),ROOT+"/"+fixture.submission());
        assertEquals(200,detail.statusCode());
        var submission = node(detail).path("submission");
        assertTrue(submission.path("approvalInProgress").isBoolean());
        assertEquals(active,submission.path("approvalInProgress").booleanValue());
        assertEquals("PENDING",submission.path("status").asString());
        assertTrue(submission.path("sakeNo").isNull());
        for (String internal : List.of("approvalJob","failureCode","rightsEventId","leaseUntil","generation","objectKey")) {
            assertFalse(string(detail).contains(json.writeValueAsString(internal)),internal);
        }
        assertEquals(active,item(node(get(fixture.owner(),ROOT)),fixture.submission()).path("approvalInProgress").booleanValue());
    }

    private static JsonNode item(JsonNode page, String id) {
        for (var item : page.path("items")) if (id.equals(item.path("id").asString())) return item;
        throw new AssertionError("submission is missing from page");
    }

    private record ImageApprovalFixture(Member owner,Member admin,String name,String submission,String asset,UUID key,
                                        Map<String,Object> input) {}

    private ImageApprovalFixture newImageApproval() throws Exception {
        var owner = member("ROLE_USER");
        var admin = member("ROLE_ADMIN");
        String asset = uploadedAsset(owner);
        var data = catalogDraft("公開画像");
        String name = ((Map<?,?>)data.get("sake")).get("ja").toString();
        data.putAll(Map.of("attachmentId",asset,"imageRights","합성 이미지 사용 설명","imageConsent",true));
        String id = submit(owner,data);
        var input = Map.<String,Object>of("expectedVersion",0,"revisionNo",1,"reason","합성 제보 승인","identityConfirmed",true,
                "attachmentId",asset,"rights",Map.of("decision","GRANTED","scope","PUBLIC_WEB","evidence","합성 자료의 공개 근거",
                        "validFrom","2020-01-01T00:00:00Z"));
        imageApprovalFixtures.add(id);
        return new ImageApprovalFixture(owner,admin,name,id,asset,UUID.randomUUID(),input);
    }

    private JsonNode enqueue(ImageApprovalFixture fixture) throws Exception {
        var response = post(fixture.admin(),adminPath(fixture.submission())+"/image-approvals",fixture.key(),fixture.input());
        assertEquals(202,response.statusCode(),string(response));
        assertEquals(jobPath(fixture),response.headers().firstValue("Location").orElseThrow());
        return node(response);
    }

    private JsonNode jobView(ImageApprovalFixture fixture) throws Exception {
        return jobView(fixture,fixture.admin());
    }

    private JsonNode jobView(ImageApprovalFixture fixture, Member observer) throws Exception {
        var response = get(observer,jobPath(fixture));
        assertEquals(200,response.statusCode(),string(response));
        return node(response);
    }

    private static String jobPath(ImageApprovalFixture fixture) { return adminPath(fixture.submission())+"/approval-job"; }

    private static void assertImageDenied(int code,HttpResponse<?> response) {
        assertEquals(code,response.statusCode());
        assertFalse(response.headers().firstValue("Content-Type").orElse("").startsWith("image/"));
        assertEquals("private, no-store",response.headers().firstValue("Cache-Control").orElseThrow());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10,TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private int raceAction(Member actor,String id,String action) throws Exception {
        return switch (action) {
            case "REVISION" -> reviseAsAdmin(actor,id,0,draft(null)).statusCode();
            case "CANCEL" -> post(actor,ROOT+"/"+id+"/cancel",null,Map.of("expectedVersion",0)).statusCode();
            default -> decideAsAdmin(actor,id,UUID.randomUUID(),action,0,1).statusCode();
        };
    }

    private String uploadedAsset(Member owner) throws Exception {
        var response = upload(owner,UUID.randomUUID(),"image/png",image("png"));
        assertEquals(201,response.statusCode(),string(response));
        return node(response).get("attachmentId").asString();
    }

    private String submit(Member owner,Map<String,Object> draft) throws Exception {
        var response = post(owner,ROOT,UUID.randomUUID(),draft);
        assertEquals(201,response.statusCode(),string(response));
        return node(response).get("id").asString();
    }

    private HttpResponse<byte[]> reviseAsAdmin(Member admin,String id,long version,Map<String,Object> data) throws Exception {
        return post(admin,adminPath(id)+"/revisions",null,
                Map.of("expectedVersion",version,"reason","검수 수정","data",data));
    }

    private HttpResponse<byte[]> decideAsAdmin(Member admin,String id,UUID key,Object action,long version,int revision) throws Exception {
        return post(admin,adminPath(id)+"/decisions",key,
                Map.of("expectedVersion",version,"revisionNo",revision,"decision",action,"reason","검수 결정"));
    }

    private static String adminPath(String id) { return ADMIN+"/"+id; }

    private static Map<String, Object> draft(String image) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("sake", Map.of("ja", "合成酒", "ko", "합성 사케"));
        input.put("brewery", Map.of("existingNo", 1));
        input.put("sakeMeter", Map.of("min", -12.5));
        if (image != null) {
            input.put("attachmentId", image);
            input.put("imageRights", "합성 이미지");
            input.put("imageConsent", true);
        }
        return input;
    }

    private void assertInvalid(Member member, Map<String, Object> data) throws Exception {
        assertEquals(422, post(member, ROOT, UUID.randomUUID(), data).statusCode());
    }

    private Member member(String role) {
        String id = UUID.randomUUID().toString();
        String email = id + "@example.invalid";
        db.update("INSERT INTO MEMBER(email,name,address1,phone) VALUES(?,?,?,?)", email, "테스트", "테스트", id.substring(0, 20));
        long no = db.queryForObject("SELECT no FROM MEMBER WHERE email=?", Long.class, email);
        db.update("INSERT INTO MEMBER_AUTHORITY(member_no,authority) VALUES(?,?)", no, role);
        String jwt = tokens.createAccessToken(new CustomUserDetails(no, email, null, List.of(new SimpleGrantedAuthority(role))),
                sessions.issue(no).familyId());
        return new Member(no, jwt);
    }

    private record Member(long no, String jwt) {}

    private HttpRequest.Builder request(Member member, String path) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(20));
        if (member != null) builder.header("Authorization", "Bearer " + member.jwt());
        return builder;
    }

    private HttpResponse<byte[]> get(Member member, String path) throws Exception {
        return http.send(request(member, path).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> post(Member member, String path, UUID key, Object body) throws Exception {
        return postJson(member, path, key, json.writeValueAsString(body), false);
    }

    private HttpResponse<byte[]> postJson(Member member, String path, UUID key, String body, boolean chunked) throws Exception {
        var builder = request(member, path).header("Content-Type", "application/json");
        if (key != null) builder.header("Idempotency-Key", key.toString());
        return sendBody(builder, HttpRequest.BodyPublishers.ofString(body), chunked);
    }

    private HttpResponse<byte[]> upload(Member member, UUID key, String mime, byte[] bytes) throws Exception {
        String boundary = "ugc-fixture-" + UUID.randomUUID();
        return uploadBody(member, key, boundary, HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofString(part(boundary, "file", mime)),
                HttpRequest.BodyPublishers.ofByteArray(bytes),
                HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")), false);
    }

    private static String part(String boundary, String name, String mime) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name
                + "\"; filename=\"fixture\"\r\nContent-Type: " + mime + "\r\n\r\n";
    }

    private HttpResponse<byte[]> uploadBody(Member member, UUID key, String boundary, HttpRequest.BodyPublisher body,
                                           boolean chunked) throws Exception {
        var builder = request(member, ROOT + "/uploads").header("Idempotency-Key", key.toString())
                .header("Content-Type", "multipart/form-data; boundary=" + boundary);
        return sendBody(builder, body, chunked);
    }

    private HttpResponse<byte[]> sendBody(HttpRequest.Builder request, HttpRequest.BodyPublisher body,
                                         boolean chunked) throws Exception {
        if (chunked) body = HttpRequest.BodyPublishers.fromPublisher(body);
        return http.send(request.version(HttpClient.Version.HTTP_1_1).POST(body).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private JsonNode node(HttpResponse<byte[]> response) { return json.readTree(response.body()); }
    private static String string(HttpResponse<byte[]> response) { return new String(response.body(), StandardCharsets.UTF_8); }

    private static byte[] image(String format) throws IOException {
        var image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        image.setRGB(1, 1, 0xABCDE0);
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, format, bytes));
        return bytes.toByteArray();
    }

    private static byte[] pixelBomb() throws IOException {
        byte[] bytes = image("png");
        var header = java.nio.ByteBuffer.wrap(bytes);
        header.putInt(16, 5000);
        header.putInt(20, 5000);
        CRC32 crc = new CRC32();
        crc.update(bytes, 12, 17);
        header.putInt(29, (int) crc.getValue());
        return bytes;
    }

    static final class FakeStore implements ImageStorage.Readable {
        final Map<String, Payload> objects = new ConcurrentHashMap<>();
        final Map<String, Integer> writes = new ConcurrentHashMap<>();
        final AtomicInteger readRequests = new AtomicInteger();
        final AtomicInteger writeRequests = new AtomicInteger();
        volatile boolean writesFail;
        volatile Probe beforeWrite = () -> {};
        volatile Probe afterWrite = () -> {};
        volatile Probe afterRead = () -> {};

        @Override public boolean createIfAbsent(ObjectKey key, String mime, String hash, byte[] bytes) throws IOException {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            writeRequests.incrementAndGet();
            beforeWrite.run();
            if (writesFail) throw new IOException("fixture unavailable");
            boolean added = objects.putIfAbsent(key.value(), new Payload(mime, CACHE_CONTROL, hash, bytes.clone())) == null;
            if (added) writes.merge(key.value(), 1, Integer::sum);
            afterWrite.run();
            return added;
        }

        @Override public Optional<ObjectInfo> read(ObjectKey key, int max) throws IOException {
            return readPayload(key, max).map(p -> new ObjectInfo(p.contentType(), p.cacheControl(), p.declaredSha256(),
                    ImageTransform.sha256(p.bytes()), p.bytes().length));
        }

        @Override public Optional<Payload> readPayload(ObjectKey key, int max) throws IOException {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            readRequests.incrementAndGet();
            var p = objects.get(key.value());
            if (p == null) return Optional.empty();
            afterRead.run();
            if (p.bytes().length > max) throw new ReadLimitExceeded();
            return Optional.of(new Payload(p.contentType(), p.cacheControl(), p.declaredSha256(), p.bytes().clone()));
        }
    }

    @FunctionalInterface interface Probe { void run() throws IOException; }
}
