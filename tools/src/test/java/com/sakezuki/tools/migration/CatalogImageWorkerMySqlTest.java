package com.sakezuki.tools.migration;

import com.mysql.cj.jdbc.MysqlDataSource;
import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageTransform;
import com.sakezuki.imagecore.VerifiedImageStorage;
import com.sakezuki.tools.images.ImagePipeline;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.concurrent.atomic.AtomicReference;

import static com.sakezuki.tools.migration.CatalogImageJobs.Mode.DEVELOPMENT;
import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
class CatalogImageWorkerMySqlTest {
    @Test
    void roleScopedBatchIsFencedAndResumesAnImmutableDeliveryAfterCrash(@TempDir Path fixture) throws Exception {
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
        UUID id = plan.envelope().plan().runId();
        verifyAndEnqueueWithCli(fixture, plan, owner, id);
        assertEquals(0, work.enqueue(plan, DEVELOPMENT));
        assertEquals(Map.of("PENDING:", 4037L), work.status(id));
        var initialReport = CatalogImagePilotReport.read(db("migrator"), id);
        assertEquals(4037, ((List<?>) initialReport.get("objects")).size());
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
                (job, admitted) -> fail("verified staging should avoid a second download"),
                new CatalogImagePilotMetrics());
        assertEquals(1, restarted.execute(id, DEVELOPMENT, 1));
        assertEquals(1L, work.status(id).get("SUCCEEDED:"));
        assertEquals(1, stage.writes);
        assertEquals(1, delivery.writes);
        assertTrue(stored.key().value().contains("/image-v2/"));
        assertTrue(stored.key().value().endsWith(".png"));
        var report = CatalogImagePlan.JSON.valueToTree(CatalogImagePilotReport.read(db("migrator"), id));
        int objects = 0;
        for (var row : report.path("objects")) {
            if (!old.asset().toString().equals(row.path("asset_id").asText())) continue;
            assertEquals(stored.key().value(), row.path("object_key").asText());
            assertEquals("VERIFIED", row.path("storage_state").asText());
            assertEquals(stored.media().sha256(), row.path("stored_sha256").asText());
            objects++;
        }
        assertEquals(2, objects);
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

        var pilotDenied = new CatalogImageWorker(work, stage, delivery, (job, admitted) ->
                new ImagePipeline.PersonalPreparation(null, ImagePipeline.Status.ACCESS_RESTRICTED, "source_html", null),
                new CatalogImagePilotMetrics());
        assertEquals(1, pilotDenied.execute(id, DEVELOPMENT, 10));
        var denied = new CatalogImageWorker(work, stage, delivery, (job, admitted) ->
                new ImagePipeline.PersonalPreparation(null, ImagePipeline.Status.ACCESS_RESTRICTED, "source_html", null));
        assertEquals(2, denied.execute(id, DEVELOPMENT, 10));
        assertEquals(3L, work.status(id).get("FAILED:SOURCE_HTML"));
        assertNull(work.claim(id, DEVELOPMENT, UUID.randomUUID()));
        approve.control(id, "resume");
        verifyProcessRecovery(fixture, admin, work, stage, delivery, id);

        verifyParallel(approve, work, id, opaque);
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
        assertEquals(3506L, work.status(id).get("CANCELLED:"));
        approve.control(id, "revoke");
        assertThrows(IllegalStateException.class, () -> approve.control(id, "resume"));
    }

    private static void verifyParallel(CatalogImageJobs approve, CatalogImageJobs work, UUID id, byte[] opaque) throws Exception {
        var stage = new MemoryStorage();
        var delivery = new MemoryStorage();
        var started = new java.util.concurrent.CountDownLatch(2);
        var unique = ConcurrentHashMap.<Long>newKeySet();
        var stop = new CatalogImageWorker.Stop(null);
        var output = ImageTransform.convertExternal("image/webp", opaque, Set.of());
        stage.afterWrite = () -> {
            started.countDown();
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS), "R2 writes must overlap");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            throw new AbruptStop();
        };
        var worker = new CatalogImageWorker(work, stage, delivery, (job, admitted) -> {
            assertTrue(unique.add(job.target().no()), "same job was claimed twice");
            assertNull(assertDoesNotThrow(() -> work.claim(id, DEVELOPMENT, UUID.randomUUID(), true, 2)),
                    "other process cannot claim on this run");
            var url = job.target().urls().preferred();
            return new ImagePipeline.PersonalPreparation(new ImagePipeline.Prepared(url, url, output), null, null, null);
        }, new CatalogImagePilotMetrics());
        var stopped = assertThrows(java.util.concurrent.ExecutionException.class,
                () -> worker.executeFull(id, DEVELOPMENT, 2, stop));
        if (!(stopped.getCause() instanceof AbruptStop)) throw stopped;
        assertEquals(2, unique.size());
        assertEquals(2, stage.content.size());
        assertEquals(0, delivery.content.size());
        assertTrue(stop.reasons().contains("WORKER_AbruptStop"));

        long completed = work.status(id).get("SUCCEEDED:");
        approve.control(id, "resume", true);
        stage.afterWrite = () -> fail("already verified bytes must not be uploaded again");
        var resumeStop = new CatalogImageWorker.Stop(null);
        var recovery = new CatalogImageWorker(work, stage, delivery, (job, admitted) -> {
            assertFalse(unique.contains(job.target().no()), "staged bytes should be recovered without a new download");
            resumeStop.signal("STOP_REQUESTED");
            return new ImagePipeline.PersonalPreparation(null, ImagePipeline.Status.APPROVAL_PENDING, "stopped", null);
        });
        assertEquals(3, recovery.executeFull(id, DEVELOPMENT, 1, resumeStop));
        assertEquals(completed + 2, work.status(id).get("SUCCEEDED:"));
        assertEquals(2, stage.content.size());
        assertEquals(2, delivery.content.size());
    }

    private static void verifyAndEnqueueWithCli(Path root, CatalogExecutionPlan plan, long owner, UUID id) throws Exception {
        Path file = root.resolve("plan.json");
        CatalogImagePlan.JSON.writeValue(file.toFile(), plan.envelope());
        for (int count : new int[]{1187, 1188, 4037}) {
            String scope = cliScope(plan.scope().subList(0, count));
            assertTrue(cli(root, "verify", file.toString(), scope).contains("approved_candidates=" + count + " "));
            System.out.println("R16 CLI verified " + count + " IDs");
        }
        // Initialize both fresh caching_sha2_password test accounts over Connector/J's TLS path.
        // The production CLI uses plaintext only for this explicitly isolated development URL.
        assertEquals("`catalog_image_approver`@`%`", currentRole(db("approver")));
        assertEquals("`catalog_image_migrator`@`%`", currentRole(db("migrator")));
        String scope = cliScope(plan.scope());
        var start = System.nanoTime();
        assertTrue(cli(root, "approve", file.toString(), scope, Long.toString(owner), "4037", "allow-fallback")
                .lines().anyMatch(id.toString()::equals));
        System.out.println("R16 CLI approved=4037 elapsed_ms=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        start = System.nanoTime();
        assertTrue(cli(root, "enqueue", file.toString(), scope).lines().anyMatch("enqueued=4037"::equals));
        System.out.println("R16 CLI enqueued=4037 elapsed_ms=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
    }

    private static String cliScope(List<Long> ids) {
        return ids.reversed().stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    private static String cli(Path root, String... args) throws Exception {
        var command = child(CatalogImageExecution.class, root.resolve(args[0] + ".log"), args);
        var env = command.environment();
        env.put("IMG03C_EXECUTION_MODE", "DEVELOPMENT");
        env.put("IMG03C_EXECUTION_JDBC_URL", "jdbc:mysql://127.0.0.1:3308/sakezuki_auth_it");
        env.put("IMG03C_APPROVER_DB_USER", "catalog_it_image_approver");
        env.put("IMG03C_APPROVER_DB_PASSWORD", System.getenv("AUTH_TEST_IMAGE_APPROVER_PASSWORD"));
        env.put("IMG03C_WORKER_DB_USER", "catalog_it_image_migrator");
        env.put("IMG03C_WORKER_DB_PASSWORD", System.getenv("AUTH_TEST_IMAGE_MIGRATOR_PASSWORD"));
        return finish(command.start(), root.resolve(args[0] + ".log"), 90);
    }

    private static void verifyProcessRecovery(Path root, MysqlDataSource admin, CatalogImageJobs jobs,
                                              MemoryStorage memoryStage, MemoryStorage memoryDelivery, UUID id) throws Exception {
        Path file = root.resolve("interrupted-object");
        Path firstLog = root.resolve("before-kill.log");
        // The previous 25 successes are kept. Stop during the 201st delivery, after 200 completed jobs.
        var first = child(CatalogImageProcessFixture.class, firstLog, id.toString(), root.toString(), "500", "176").start();
        var started = System.nanoTime();
        try {
            while (!Files.exists(file) && first.isAlive() && System.nanoTime() - started < TimeUnit.SECONDS.toNanos(240))
                Thread.sleep(25);
            assertTrue(Files.exists(file) && first.isAlive(), "Child failed before PUT checkpoint: "
                    + readLog(firstLog) + " status=" + jobs.status(id));
            assertEquals(200L, jobs.status(id).get("SUCCEEDED:"));
            assertEquals(1L, jobs.status(id).get("RUNNING:"));
            assertNull(jobs.claim(id, DEVELOPMENT, UUID.randomUUID()));
        } finally {
            stop(first);
        }
        assertNotEquals(0, first.exitValue());
        var key = new ImageStorage.ObjectKey(Files.readString(file));
        var recoveredAsset = UUID.fromString(key.value().split("/")[1]);
        var diskStage = new CatalogImageProcessFixture.FileStorage(root.resolve("stage"));
        var diskDelivery = new CatalogImageProcessFixture.FileStorage(root.resolve("delivery"));
        var original = diskDelivery.readPayload(key, ImageTransform.MAX_BYTES).orElseThrow();
        var before = Files.getLastModifiedTime(diskDelivery.root.resolve(key.value()));
        var stageBefore = Files.getLastModifiedTime(diskStage.root.resolve(key.value()));
        try (var db = admin.getConnection(); var query = db.prepareStatement("""
                UPDATE CATALOG_IMAGE_JOB SET lease_until=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND
                WHERE run_id=? AND asset_id=? AND state='RUNNING' AND generation=1
                """)) {
            query.setString(1, id.toString());
            query.setString(2, recoveredAsset.toString());
            assertEquals(1, query.executeUpdate());
        }
        System.out.println("R16 killed first JVM after 200 committed jobs, exit=" + first.exitValue());
        Path restartLog = root.resolve("after-restart.log");
        var restart = child(CatalogImageProcessFixture.class, restartLog,
                id.toString(), root.toString(), "325", "0").start();
        String result = finish(restart, restartLog, 300);
        assertTrue(result.contains("processed=325 downloaded=324 "), result);
        assertEquals(before, Files.getLastModifiedTime(diskDelivery.root.resolve(key.value())));
        assertEquals(stageBefore, Files.getLastModifiedTime(diskStage.root.resolve(key.value())));
        assertArrayEquals(original.bytes(), diskDelivery.readPayload(key, ImageTransform.MAX_BYTES).orElseThrow().bytes());
        assertEquals(Map.of("SUCCEEDED:", 525L, "PENDING:", 3508L,
                "EXCLUDED:CATALOG_OR_IMAGE_CHANGED", 1L, "FAILED:SOURCE_HTML", 3L), jobs.status(id));

        try (var db = admin.getConnection(); var query = db.prepareStatement("""
                SELECT j.sake_no,j.asset_id,j.generation,j.attempts,a.transformed_mime,a.transformed_bytes,
                       a.transformed_width,a.transformed_height,a.transformed_sha256,d.object_key,
                       j.lease_owner,j.lease_until, j.delivery_id,
                       (SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id=j.asset_id) AS rights,
                       (SELECT COUNT(*) FROM SAKE_IMAGE WHERE asset_id=j.asset_id) AS public_links
                FROM CATALOG_IMAGE_JOB j
                JOIN IMAGE_ASSET a ON a.id=j.asset_id
                JOIN IMAGE_OBJECT d ON d.id=j.delivery_id AND d.asset_id=a.id AND d.storage_area='DELIVERY'
                    AND d.storage_state='VERIFIED' AND d.stored_sha256=a.transformed_sha256 AND d.stored_bytes=a.transformed_bytes
                JOIN IMAGE_OBJECT s ON s.asset_id=a.id AND s.storage_area='STAGING'
                    AND s.storage_state='VERIFIED' AND s.stored_sha256=a.transformed_sha256 AND s.stored_bytes=a.transformed_bytes
                    AND s.object_key=d.object_key
                WHERE j.run_id=? AND j.state='SUCCEEDED'
                """)) {
            query.setString(1, id.toString());
            try (var rows = query.executeQuery()) {
                var products = new java.util.HashSet<Long>();
                var assets = new java.util.HashSet<UUID>();
                var deliveries = new java.util.HashSet<Long>();
                int onDisk = 0;
                while (rows.next()) {
                    assertTrue(products.add(rows.getLong("sake_no")));
                    UUID asset = UUID.fromString(rows.getString("asset_id"));
                    assertTrue(assets.add(asset));
                    assertTrue(deliveries.add(rows.getLong("delivery_id")));
                    assertNull(rows.getString("lease_owner"));
                    assertNull(rows.getTimestamp("lease_until"));
                    assertEquals(0, rows.getInt("rights"));
                    assertEquals(0, rows.getInt("public_links"));
                    if (asset.equals(recoveredAsset)) {
                        assertEquals(2, rows.getInt("generation"));
                        assertEquals(2, rows.getInt("attempts"));
                    }
                    var object = new ImageStorage.ObjectKey(rows.getString("object_key"));
                    var media = new ImageTransform.Info(rows.getString("transformed_mime"), rows.getInt("transformed_bytes"),
                            rows.getInt("transformed_width"), rows.getInt("transformed_height"), rows.getString("transformed_sha256"));
                    boolean persistent = !memoryStage.content.containsKey(object);
                    if (persistent) onDisk++;
                    assertArrayEquals(VerifiedImageStorage.readVerified(persistent ? diskStage : memoryStage, object, media),
                            VerifiedImageStorage.readVerified(persistent ? diskDelivery : memoryDelivery, object, media));
                }
                assertEquals(525, products.size());
                assertTrue(assets.contains(recoveredAsset));
                assertEquals(500, onDisk);
            }
        }
        System.out.println("R16 " + result.lines().filter(line -> line.startsWith("processed=")).findFirst().orElseThrow()
                + " total_verified=525 reused_staging_and_delivery=1");
    }

    private static ProcessBuilder child(Class<?> entry, Path log, String... args) {
        String classpath = System.getProperty("catalog.integration.classpath");
        assertNotNull(classpath);
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var command = new ArrayList<>(List.of(java, "-cp", classpath, entry.getName()));
        command.addAll(List.of(args));
        return new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
    }

    private static String finish(Process process, Path log, int seconds) throws Exception {
        try {
            assertTrue(process.waitFor(seconds, TimeUnit.SECONDS), () -> "Child time limit: " + readLog(log));
            String output = Files.readString(log);
            assertEquals(0, process.exitValue(), output);
            return output;
        } finally {
            if (process.isAlive()) stop(process);
        }
    }

    private static void stop(Process process) throws InterruptedException {
        if (process.isAlive()) process.destroyForcibly();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
    }

    private static String readLog(Path log) {
        try { return Files.readString(log); } catch (IOException ignored) { return "unavailable"; }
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

    static MysqlDataSource db(String role) throws SQLException {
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
