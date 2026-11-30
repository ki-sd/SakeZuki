package com.sakezuki.tools.migration;

import com.mysql.cj.jdbc.MysqlDataSource;
import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageTransform;
import com.sakezuki.tools.images.ImagePipeline;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static com.sakezuki.tools.migration.CatalogImageJobs.Mode.DEVELOPMENT;
import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
class CatalogImageWorkerMySqlTest {
    @Test
    void roleScopedBatchIsFencedAndResumesAnImmutableDeliveryAfterCrash() throws Exception {
        var admin = db(null);
        var approve = new CatalogImageJobs(db("approver"));
        var work = new CatalogImageJobs(db("migrator"));
        long owner;
        CatalogExecutionPlan plan;
        try (var connection = admin.getConnection(); var query = connection.createStatement();
             var member = query.executeQuery("SELECT no FROM MEMBER WHERE status='ACTIVE' ORDER BY no LIMIT 1")) {
            assertTrue(member.next());
            owner = member.getLong(1);
            connection.setReadOnly(true);
            var rows = CatalogImageInventory.read(connection).stream()
                    .filter(row -> row.no() <= 10_337 && row.managedLinks() == 0 && row.sourceRow() != null && row.legacyUrl() != null
                            && row.legacyUrl().startsWith("https://sake-guide.com/images/sake/main/big_"))
                    .toList();
            assertEquals(4037, rows.size());
            var envelope = CatalogImagePlan.create(rows, null, new CatalogImagePlan.Reviews(java.util.List.of(), java.util.List.of()),
                    UUID.randomUUID(), Instant.now());
            plan = new CatalogExecutionPlan(envelope, rows.stream().map(CatalogImageInventory.Row::no).toList());
            var wrong = new CatalogImagePlan.Plan(1, true, envelope.plan().runId(), envelope.plan().createdAt(),
                    "0".repeat(64), envelope.plan().summary(), envelope.plan().items());
            var rehashed = new CatalogImagePlan.Envelope(wrong, CatalogImagePlan.digest(wrong));
            assertThrows(IllegalArgumentException.class, () -> new CatalogExecutionPlan(rehashed, plan.scope()).verify());
        }

        assertThrows(IllegalStateException.class, () -> work.enqueue(plan, DEVELOPMENT));
        assertThrows(IllegalArgumentException.class, () -> approve.approve(plan, owner, DEVELOPMENT, 4036, true));
        UUID id = approve.approve(plan, owner, DEVELOPMENT, 4037, true);
        assertEquals(4037, work.enqueue(plan, DEVELOPMENT));
        assertEquals(0, work.enqueue(plan, DEVELOPMENT));
        assertEquals(Map.of("PENDING:", 4037L), work.status(id));
        assertThrows(IllegalStateException.class, () ->
                work.enqueue(new CatalogExecutionPlan(plan.envelope(), plan.scope().subList(0, 4036)), DEVELOPMENT));
        var firstRow = plan.envelope().plan().items().getFirst().catalog();
        var overlapping = new CatalogExecutionPlan(CatalogImagePlan.create(java.util.List.of(firstRow), null,
                new CatalogImagePlan.Reviews(java.util.List.of(), java.util.List.of()), UUID.randomUUID(), Instant.now()),
                java.util.List.of(firstRow.no()));
        approve.approve(overlapping, owner, DEVELOPMENT, 1, false);
        assertEquals(1062, assertThrows(SQLException.class, () -> work.enqueue(overlapping, DEVELOPMENT)).getErrorCode());
        assertThrows(SQLException.class, () -> work.approve(plan, owner, DEVELOPMENT, 4037, true));
        assertPermissionDenied(db("migrator"), "SELECT * FROM MEMBER LIMIT 1");
        assertPermissionDenied(db("migrator"), "SELECT * FROM CREDIT_ACCOUNT LIMIT 1");
        assertPermissionDenied(db("migrator"), "UPDATE IMAGE_RIGHTS_EVENT SET decision='GRANTED' WHERE id=0");
        assertPermissionDenied(db("migrator"), "UPDATE IMAGE_OBJECT SET attempt=0 WHERE id=0");
        assertPermissionDenied(db("migrator"), "CREATE TABLE image_migrator_inadmissible(id INT)");
        assertPermissionDenied(db("approver"), "SELECT * FROM IMAGE_OBJECT LIMIT 1");
        assertEquals("`catalog_image_migrator`@`%`", currentRole(db("migrator")));

        var stage = new MemoryStorage();
        var delivery = new MemoryStorage();
        var crashed = new AtomicReference<CatalogImageJobs.Job>();
        delivery.afterWrite = () -> { throw new AbruptStop(); };
        var worker = new CatalogImageWorker(work, stage, delivery, (job, admitted) -> {
            assertTrue(admitted.getAsBoolean());
            crashed.set(job);
            assertOutsideTransaction(admin, work, id);
            return prepared(job, alphaWebp());
        });
        assertThrows(AbruptStop.class, () -> worker.execute(id, DEVELOPMENT, 1));
        var old = crashed.get();
        assertEquals(1, stage.writes);
        assertEquals(1, delivery.writes);
        assertEquals(1L, work.status(id).get("RUNNING:"));
        assertNull(work.claim(id, DEVELOPMENT, UUID.randomUUID()));
        try (var connection = admin.getConnection(); var statement = connection.prepareStatement("""
                UPDATE CATALOG_IMAGE_JOB SET lease_until=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE run_id=? AND state='RUNNING'
                """)) {
            statement.setString(1, id.toString());
            assertEquals(1, statement.executeUpdate());
        }
        var stored = work.stored(old);
        assertThrows(CatalogImageJobs.LeaseLost.class, () -> work.verified(old, stored, "DELIVERY"));
        delivery.afterWrite = () -> {};
        var restarted = new CatalogImageWorker(new CatalogImageJobs(db("migrator")), stage, delivery,
                (job, admitted) -> fail("verified staging should avoid a second download"));
        assertEquals(1, restarted.execute(id, DEVELOPMENT, 1));
        assertEquals(1L, work.status(id).get("SUCCEEDED:"));
        assertEquals(1, stage.writes);
        assertEquals(1, delivery.writes);
        assertTrue(stored.key().value().contains("/image-v2/"));
        assertTrue(stored.key().value().endsWith(".png"));
        try (var connection = admin.getConnection(); var statement = connection.prepareStatement("""
                SELECT original_mime,original_sha256,transformed_mime,
                       (SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id=a.id) AS rights,
                       (SELECT COUNT(*) FROM PUBLIC_SAKE_IMAGE WHERE asset_id=a.id) AS public_images
                FROM IMAGE_ASSET a WHERE a.id=?
                """)) {
            statement.setString(1, old.asset().toString());
            try (var row = statement.executeQuery()) {
                assertTrue(row.next());
                assertEquals("image/webp", row.getString(1));
                assertEquals(ImageTransform.sha256(alphaWebp()), row.getString(2));
                assertEquals("image/png", row.getString(3));
                assertEquals(0, row.getInt(4));
                assertEquals(0, row.getInt(5));
            }
        }

        byte[] opaque = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(
                "../backend/image-core/src/test/resources/webp/label-vp8.webp"));
        var normal = new CatalogImageWorker(work, stage, delivery, (job, admitted) -> prepared(job, opaque));
        assertEquals(24, normal.execute(id, DEVELOPMENT, 24));
        assertEquals(25L, work.status(id).get("SUCCEEDED:"));
        assertEquals(25, stage.writes);
        assertEquals(25, delivery.writes);
        assertEquals(24, delivery.content.keySet().stream().filter(key -> key.value().endsWith(".jpg")).count());

        var changedDuringIo = new AtomicReference<CatalogImageJobs.Job>();
        delivery.afterWrite = () -> assertDoesNotThrow(() -> {
            try (var connection = admin.getConnection();
                 var statement = connection.prepareStatement("UPDATE SAKE SET name_ja=CONCAT(name_ja,' fixture') WHERE no=?")) {
                statement.setLong(1, changedDuringIo.get().target().no());
                assertEquals(1, statement.executeUpdate());
            }
        });
        var stale = new CatalogImageWorker(work, stage, delivery, (job, admitted) -> {
            changedDuringIo.set(job);
            return prepared(job, opaque);
        });
        assertEquals(1, stale.execute(id, DEVELOPMENT, 1));
        delivery.afterWrite = () -> {};
        assertEquals(1L, work.status(id).get("EXCLUDED:CATALOG_OR_IMAGE_CHANGED"));
        var orphans = new java.util.ArrayList<CatalogImageJobs.Orphan>();
        work.report(id, true, orphans::add);
        assertEquals(java.util.List.of(changedDuringIo.get().asset()),
                orphans.stream().map(CatalogImageJobs.Orphan::asset).toList());

        var denied = new CatalogImageWorker(work, stage, delivery, (job, admitted) ->
                new ImagePipeline.PersonalPreparation(null, ImagePipeline.Status.ACCESS_RESTRICTED, "source_html", null));
        assertEquals(3, denied.execute(id, DEVELOPMENT, 10));
        assertEquals(3L, work.status(id).get("FAILED:SOURCE_HTML"));
        assertNull(work.claim(id, DEVELOPMENT, UUID.randomUUID()));
        approve.control(id, "resume");

        var paused = work.claim(id, DEVELOPMENT, UUID.randomUUID());
        approve.control(id, "pause");
        assertFalse(work.isLive(paused));
        assertNull(work.claim(id, DEVELOPMENT, UUID.randomUUID()));
        approve.control(id, "resume");
        CatalogImageJobs.Job renewed;
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<CatalogImageJobs.Job> claim = () -> {
                start.await();
                return new CatalogImageJobs(db("migrator")).claim(id, DEVELOPMENT, UUID.randomUUID());
            };
            var first = pool.submit(claim);
            var second = pool.submit(claim);
            start.countDown();
            var a = first.get(15, java.util.concurrent.TimeUnit.SECONDS);
            var b = second.get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue((a == null) ^ (b == null));
            renewed = a == null ? b : a;
        }
        assertEquals(paused.asset(), renewed.asset());
        assertTrue(renewed.generation() > paused.generation());
        approve.control(id, "cancel");
        assertFalse(work.isLive(renewed));
        assertEquals(4008L, work.status(id).get("CANCELLED:"));
        approve.control(id, "revoke");
        assertThrows(IllegalStateException.class, () -> approve.control(id, "resume"));
    }

    private static void assertOutsideTransaction(MysqlDataSource admin, CatalogImageJobs jobs, UUID id) {
        assertDoesNotThrow(() -> {
            assertNull(jobs.claim(id, DEVELOPMENT, UUID.randomUUID()));
            try (var connection = admin.getConnection(); var query = connection.createStatement()) {
                connection.setAutoCommit(false);
                try (var rows = query.executeQuery("SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1 FOR UPDATE NOWAIT")) {
                    assertTrue(rows.next());
                }
                connection.rollback();
            }
        });
    }

    private static ImagePipeline.PersonalPreparation prepared(CatalogImageJobs.Job job, byte[] bytes) {
        return assertDoesNotThrow(() -> {
            var output = ImageTransform.convertExternal("image/webp", bytes, Set.of());
            var url = job.target().urls().preferred();
            return new ImagePipeline.PersonalPreparation(new ImagePipeline.Prepared(url, url, output), null, null, null);
        });
    }

    private static byte[] alphaWebp() {
        return Base64.getDecoder().decode("UklGRkgAAABXRUJQVlA4TDwAAAAvP8AHEBcgEEhxSlssEEiyH2wxgUCKIxtlgUAS6marBvRdQ00kScpJZIn4Pj/iMKL/EwAbRJv6GOPLrQ4=");
    }

    private static String currentRole(MysqlDataSource source) throws Exception {
        try (var db = source.getConnection(); var stmt = db.createStatement();
             var row = stmt.executeQuery("SELECT CURRENT_ROLE()")) {
            assertTrue(row.next());
            return row.getString(1);
        }
    }

    private static void assertPermissionDenied(MysqlDataSource source, String query) throws Exception {
        try (var db = source.getConnection(); var stmt = db.createStatement()) {
            assertEquals(1142, assertThrows(SQLException.class, () -> stmt.execute(query)).getErrorCode());
        }
    }

    private static MysqlDataSource db(String role) throws SQLException {
        var db = new MysqlDataSource();
        String url = System.getenv("AUTH_TEST_JDBC_URL");
        assertNotNull(url);
        assertTrue(url.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?"));
        db.setURL(url);
        db.setUser(role == null ? System.getenv("AUTH_TEST_DB_USER") : "catalog_it_image_" + role);
        db.setPassword(System.getenv(role == null ? "AUTH_TEST_DB_PASSWORD" :
                "AUTH_TEST_IMAGE_" + role.toUpperCase(java.util.Locale.ROOT) + "_PASSWORD"));
        return db;
    }

    private static final class AbruptStop extends Error {}

    private static final class MemoryStorage implements ImageStorage.Readable {
        final Map<ObjectKey, Payload> content = new ConcurrentHashMap<>();
        Runnable afterWrite = () -> {};
        int writes;

        @Override public Optional<Payload> readPayload(ObjectKey key, int max) {
            return Optional.ofNullable(content.get(key)).map(p -> new Payload(p.contentType(), p.cacheControl(),
                    p.declaredSha256(), p.bytes().clone()));
        }

        @Override public boolean createIfAbsent(ObjectKey key, String mime, String sha, byte[] bytes) {
            if (content.putIfAbsent(key, new Payload(mime, CACHE_CONTROL, sha, bytes.clone())) != null) return false;
            writes++;
            afterWrite.run();
            return true;
        }

        @Override public Optional<ObjectInfo> read(ObjectKey key, int max) throws IOException {
            return readPayload(key, max).map(p -> new ObjectInfo(p.contentType(), p.cacheControl(), p.declaredSha256(),
                    ImageTransform.sha256(p.bytes()), p.bytes().length));
        }
    }
}
