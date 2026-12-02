package com.sakezuki.tools.migration;

import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageTransform;
import com.sakezuki.tools.images.GuideImageUrls;
import com.sakezuki.tools.images.ImagePipeline;

import javax.sql.DataSource;
import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

final class CatalogImageJobs {
    enum Mode { DEVELOPMENT, PRODUCTION }
    static final int MAX_ATTEMPTS = 4;
    private static final int LEASE_SECONDS = 300;

    record Run(UUID id, String planSha, String scopeSha, long owner, Mode mode, int maxJobs,
               boolean fallback, String state, long generation, int blocked, boolean delayed) {}
    record Job(Run run, CatalogExecutionPlan.Target target, UUID asset, UUID worker, long generation, int attempts) {}
    record Stored(ImageStorage.ObjectKey key, ImageTransform.Info media, long deliveryId) {}
    record Orphan(UUID asset, long sakeNo, String state) {}

    private final DataSource source;

    CatalogImageJobs(DataSource source) { this.source = source; }

    UUID approve(CatalogExecutionPlan plan, long owner, Mode mode, int cap, boolean fallback) throws Exception {
        var targets = plan.verify();
        if (owner <= 0 || cap < targets.size() || cap > CatalogExecutionPlan.MAX_JOBS)
            throw new IllegalArgumentException("invalid_approval_limit");
        UUID id = plan.envelope().plan().runId();
        write(db -> {
            update(db, """
                    INSERT INTO CATALOG_IMAGE_RUN(id,plan_sha,scope_sha,owner_no,execution_mode,max_jobs,allow_fallback)
                    VALUES(?,?,?,?,?,?,?)
                    """, id, plan.envelope().sha256(), plan.scopeSha(), owner, mode, cap, fallback);
            return null;
        });
        return id;
    }

    int enqueue(CatalogExecutionPlan plan, Mode mode) throws Exception {
        var targets = plan.verify();
        return write(db -> {
            var run = run(db, plan.envelope().plan().runId(), "FOR UPDATE");
            if (run == null || run.mode() != mode || !run.state().equals("ACTIVE")
                    || !run.planSha().equals(plan.envelope().sha256()) || !run.scopeSha().equals(plan.scopeSha())
                    || targets.size() > run.maxJobs()) throw new IllegalStateException("approved_scope_required");
            if (one(db, "SELECT COUNT(*) FROM CATALOG_IMAGE_JOB WHERE run_id=?", r -> r.getInt(1), run.id()) != 0)
                return 0;
            for (var target : targets) {
                requireCurrent(db, target);
                // A cancelled batch retains audit rows but can release unfinished product reservations.
                update(db, """
                        UPDATE CATALOG_IMAGE_JOB j JOIN CATALOG_IMAGE_RUN r ON r.id=j.run_id
                        SET j.state='CANCELLED',j.lease_owner=NULL,j.lease_until=NULL
                        WHERE j.active_sake=? AND j.state<>'SUCCEEDED' AND r.state IN ('CANCELLED','REVOKED')
                        """, target.no());
                update(db, """
                        INSERT INTO CATALOG_IMAGE_JOB(run_id,sake_no,source_id,catalog_sha,legacy_url,preferred_url,fallback_url,asset_id)
                        VALUES(?,?,?,?,?,?,?,?)
                        """, run.id(), target.no(), target.sourceId(), target.catalogSha(), target.legacy(),
                        target.urls().preferred(), target.urls().fallback(), UUID.randomUUID());
            }
            return targets.size();
        });
    }

    Job claim(UUID id, Mode mode, UUID worker) throws Exception {
        return claim(id, mode, worker, false);
    }

    Job claim(UUID id, Mode mode, UUID worker, boolean prioritizeRetry) throws Exception {
        return claim(id, mode, worker, prioritizeRetry, 1);
    }

    Job claim(UUID id, Mode mode, UUID worker, boolean prioritizeRetry, int slots) throws Exception {
        if (slots < 1 || slots > 2) throw new IllegalArgumentException("invalid_worker_slots");
        return write(db -> {
            var run = run(db, id, "FOR UPDATE");
            if (run == null || run.mode() != mode || !run.state().equals("ACTIVE") || run.blocked() >= 3 || run.delayed()) return null;
            if (one(db, """
                    SELECT COUNT(*)>=? OR COALESCE(SUM(lease_owner<>?),0)>0
                    FROM CATALOG_IMAGE_JOB WHERE run_id=? AND state='RUNNING'
                       AND run_generation=? AND lease_until>UTC_TIMESTAMP(6)
                    """, r -> r.getBoolean(1), slots, worker, id, run.generation())) return null;
            update(db, """
                    UPDATE CATALOG_IMAGE_JOB SET state='FAILED',failure_code='ATTEMPT_LIMIT',
                      lease_owner=NULL,lease_until=NULL,completed_at=UTC_TIMESTAMP(6)
                    WHERE run_id=? AND state='RUNNING' AND attempts>=?
                      AND (run_generation<>? OR lease_until<=UTC_TIMESTAMP(6))
                    """, id, MAX_ATTEMPTS, run.generation());
            if (prioritizeRetry && one(db, """
                    SELECT EXISTS (SELECT 1 FROM CATALOG_IMAGE_JOB
                    WHERE run_id=? AND state='RETRY' AND retry_at>UTC_TIMESTAMP(6))
                    """, r -> r.getBoolean(1), id)) return null;
            var job = one(db, """
                    SELECT sake_no,source_id,catalog_sha,legacy_url,preferred_url,fallback_url,asset_id,generation,attempts
                    FROM CATALOG_IMAGE_JOB WHERE run_id=? AND (
                      (state IN ('PENDING','RETRY') AND retry_at<=UTC_TIMESTAMP(6))
                      OR (state='RUNNING' AND (run_generation<>? OR lease_until<=UTC_TIMESTAMP(6))))
                    ORDER BY %sretry_at,sake_no LIMIT 1 FOR UPDATE SKIP LOCKED
                    """.formatted(prioritizeRetry ? "state IN ('RETRY','RUNNING') DESC," : ""), r -> new Job(run, target(r), UUID.fromString(r.getString("asset_id")), worker,
                    r.getLong("generation") + 1, r.getInt("attempts") + 1), id, run.generation());
            if (job != null) {
                update(db, """
                        UPDATE CATALOG_IMAGE_JOB SET state='RUNNING',attempts=?,lease_owner=?,
                          lease_until=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)),generation=?,run_generation=?
                        WHERE run_id=? AND sake_no=?
                        """, job.attempts(), worker, LEASE_SECONDS, job.generation(), run.generation(), id, job.target().no());
            }
            return job;
        });
    }

    boolean isLive(Job job) throws SQLException {
        try (var db = source.getConnection()) {
            var run = run(db, job.run().id(), "");
            return sameRun(job, run) && owned(db, job, "") && !withdrawn(db, job.asset());
        }
    }

    void preflight(Job job) throws Exception {
        write(db -> {
            lockCatalog(db);
            fence(db, job);
            requireCurrent(db, job.target());
            if (withdrawn(db, job.asset())) throw new Changed("RIGHTS_WITHDRAWN");
            return null;
        });
    }

    void renew(Job job) throws Exception {
        write(db -> {
            fence(db, job);
            update(db, """
                    UPDATE CATALOG_IMAGE_JOB SET lease_until=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6))
                    WHERE run_id=? AND sake_no=?
                    """, LEASE_SECONDS, job.run().id(), job.target().no());
            return null;
        });
    }

    Stored stored(Job job) throws SQLException {
        try (var db = source.getConnection()) {
            return stored(db, job);
        }
    }

    Stored intent(Job job, ImagePipeline.Prepared media) throws Exception {
        var original = media.output().original();
        var result = media.output().transformed();
        var key = ImageStorage.ObjectKey.forAsset(job.asset(), media.output().version(), result);
        return write(db -> {
            fence(db, job);
            if (!matchesCandidate(job, media.requested()) || !media.requested().equals(media.resolved()))
                throw new Changed("UNAPPROVED_MEDIA");
            var existing = stored(db, job);
            if (existing != null) {
                boolean matches = Boolean.TRUE.equals(one(db, """
                        SELECT original_sha256=? AND original_mime=? AND original_bytes=?
                        FROM CATALOG_MIGRATION_ASSET WHERE id=?
                        """, row -> row.getBoolean(1), original.sha256(), original.mimeType(), original.byteLength(), job.asset()));
                if (!matches || !existing.media().equals(result) || !existing.key().equals(key))
                    throw new Changed("SOURCE_CHANGED_AFTER_INTENT");
                return existing;
            }
            update(db, """
                    INSERT INTO CATALOG_MIGRATION_ASSET(id,source_type,evidence_ref,original_mime,original_bytes,original_width,
                      original_height,original_sha256,transformed_mime,transformed_bytes,transformed_width,
                      transformed_height,transformed_sha256,transform_version)
                    VALUES(?,'SAKE_GUIDE',?,?,?,?,?,?,?,?,?,?,?,?)
                    """, job.asset(), "personal-run:" + job.run().id(), original.mimeType(), original.byteLength(),
                    original.width(), original.height(), original.sha256(), result.mimeType(), result.byteLength(),
                    result.width(), result.height(), result.sha256(), media.output().version());
            for (String area : List.of("STAGING", "DELIVERY")) {
                update(db, """
                        INSERT INTO CATALOG_MIGRATION_OBJECT(asset_id,storage_area,object_key,object_version) VALUES(?,?,?,?)
                        """, job.asset(), area, key.value(), media.output().version());
            }
            update(db, "UPDATE CATALOG_IMAGE_JOB SET requested_url=?,final_url=? WHERE run_id=? AND sake_no=?",
                    media.requested(), media.resolved(), job.run().id(), job.target().no());
            return stored(db, job);
        });
    }

    void verified(Job job, Stored stored, String area) throws Exception {
        write(db -> {
            fence(db, job);
            int count = update(db, """
                    UPDATE CATALOG_MIGRATION_OBJECT SET storage_state='VERIFIED',stored_bytes=?,stored_sha256=?,
                      verified_at=UTC_TIMESTAMP(6),attempt=attempt+1,failure_code=NULL
                    WHERE asset_id=? AND storage_area=? AND object_key=? AND storage_state IN ('PENDING','VERIFIED')
                    """, stored.media().byteLength(), stored.media().sha256(), job.asset(), area, stored.key().value());
            if (count != 1) throw new Changed("OBJECT_INTENT_CHANGED");
            return null;
        });
    }

    void complete(Job job, Stored stored) throws Exception {
        complete(job, stored, false);
    }

    void complete(Job job, Stored stored, boolean parallel) throws Exception {
        write(db -> {
            lockCatalog(db);
            fence(db, job);
            one(db, "SELECT no FROM SAKE WHERE no=? FOR SHARE", r -> r.getLong(1), job.target().no());
            requireCurrent(db, job.target());
            if (withdrawn(db, job.asset())) throw new Changed("RIGHTS_WITHDRAWN");
            int verified = one(db, """
                    SELECT COUNT(*) FROM IMAGE_OBJECT WHERE asset_id=? AND object_key=? AND storage_state='VERIFIED'
                       AND stored_sha256=? AND stored_bytes=?
                       AND (storage_area='STAGING' OR (storage_area='DELIVERY' AND id=?))
                    """, r -> r.getInt(1), job.asset(), stored.key().value(), stored.media().sha256(),
                    stored.media().byteLength(), stored.deliveryId());
            if (verified != 2) throw new Changed("OBJECT_VERIFICATION_MISSING");
            update(db, """
                    UPDATE CATALOG_IMAGE_JOB SET state='SUCCEEDED',delivery_id=?,completed_at=UTC_TIMESTAMP(6),
                      failure_code=NULL,lease_owner=NULL,lease_until=NULL WHERE run_id=? AND sake_no=?
                    """, stored.deliveryId(), job.run().id(), job.target().no());
            if (!parallel) update(db, "UPDATE CATALOG_IMAGE_RUN SET blocked_count=0 WHERE id=?", job.run().id());
            return null;
        });
    }

    void failure(Job job, String reason, boolean retry, boolean excluded, boolean blocked, Duration delay,
                 Duration retryAfter) throws Exception {
        failure(job, reason, retry, excluded, blocked, delay, retryAfter, false);
    }

    void failure(Job job, String reason, boolean retry, boolean excluded, boolean blocked, Duration delay,
                 Duration retryAfter, boolean parallel) throws Exception {
        write(db -> {
            fence(db, job);
            String state = excluded ? "EXCLUDED" : retry && job.attempts() < MAX_ATTEMPTS ? "RETRY" : "FAILED";
            update(db, """
                    UPDATE CATALOG_IMAGE_JOB SET state=?,failure_code=?,retry_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)),
                      completed_at=IF(?='RETRY',NULL,UTC_TIMESTAMP(6)),lease_owner=NULL,lease_until=NULL
                    WHERE run_id=? AND sake_no=?
                    """, state, reason, Math.max(1, Math.min(delay.toSeconds(), 86400)), state,
                    job.run().id(), job.target().no());
            long cooldown = retryAfter == null ? 0 : Math.max(1, retryAfter.toSeconds());
            update(db, """
                    UPDATE CATALOG_IMAGE_RUN
                      SET blocked_count=IF(?,3,IF(?,blocked_count+1,IF(?,blocked_count,0))),
                          not_before=IF(?,GREATEST(not_before,TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6))),
                                            TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)))
                    WHERE id=?
                    """, cooldown > 86400, blocked, parallel, parallel, Math.min(cooldown, 86400),
                    Math.min(cooldown, 86400), job.run().id());
            return null;
        });
    }

    void control(UUID id, String action) throws Exception {
        control(id, action, false);
    }

    void control(UUID id, String action, boolean preserveCooldown) throws Exception {
        String next = switch (action) {
            case "pause" -> "PAUSED";
            case "resume" -> "ACTIVE";
            case "cancel" -> "CANCELLED";
            case "revoke" -> "REVOKED";
            default -> throw new IllegalArgumentException("unknown_control");
        };
        write(db -> {
            int count = update(db, """
                    UPDATE CATALOG_IMAGE_RUN SET state=?,generation=generation+1,blocked_count=0,not_before=IF(?,not_before,UTC_TIMESTAMP(6))
                    WHERE id=? AND (state IN ('ACTIVE','PAUSED') OR (?='REVOKED' AND state='CANCELLED'))
                    """, next, preserveCooldown, id, next);
            if (count != 1) throw new IllegalStateException("invalid_run_transition");
            return null;
        });
    }

    void requireFullScope(CatalogExecutionPlan plan, long owner) throws Exception {
        var targets = plan.verify();
        var id = plan.envelope().plan().runId();
        try (var db = source.getConnection()) {
            var run = run(db, id, "");
            if (run == null || run.owner() != owner || run.mode() != Mode.PRODUCTION
                    || run.maxJobs() != targets.size() || !run.planSha().equals(plan.envelope().sha256())
                    || !run.scopeSha().equals(plan.scopeSha()) || !run.state().equals("ACTIVE")
                    || !run.fallback() || run.delayed() || run.blocked() >= 3)
                throw new IllegalStateException("operating_scope_not_ready");
            try (var query = statement(db, """
                    SELECT sake_no,source_id,catalog_sha FROM CATALOG_IMAGE_JOB
                    WHERE run_id=? ORDER BY sake_no
                    """, id); var rows = query.executeQuery()) {
                for (var target : targets) {
                    if (!rows.next() || rows.getLong(1) != target.no() || rows.getLong(2) != target.sourceId()
                            || !rows.getString(3).equals(target.catalogSha()))
                        throw new IllegalStateException("operating_jobs_mismatch");
                }
                if (rows.next()) throw new IllegalStateException("operating_jobs_mismatch");
            }
        }
    }

    Map<String, Long> status(UUID id) throws SQLException {
        Map<String, Long> result = new TreeMap<>();
        try (var db = source.getConnection(); var sql = statement(db, """
                SELECT IF(r.state IN ('CANCELLED','REVOKED') AND j.state IN ('PENDING','RUNNING','RETRY'),
                          'CANCELLED',j.state) AS effective_state,COALESCE(j.failure_code,'') AS reason,COUNT(*) AS n
                FROM CATALOG_IMAGE_JOB j JOIN CATALOG_IMAGE_RUN r ON r.id=j.run_id
                WHERE j.run_id=? GROUP BY effective_state,reason
                """, id); var rows = sql.executeQuery()) {
            while (rows.next()) result.put(rows.getString(1) + ":" + rows.getString(2), rows.getLong(3));
        }
        return result;
    }

    void report(UUID id, boolean orphans, java.util.function.Consumer<Orphan> consumer) throws SQLException {
        try (var db = source.getConnection(); var sql = statement(db, orphans ? """
                SELECT j.asset_id,j.sake_no,j.state FROM CATALOG_IMAGE_JOB j JOIN IMAGE_ASSET a ON a.id=j.asset_id
                JOIN CATALOG_IMAGE_RUN r ON r.id=j.run_id
                WHERE j.run_id=? AND j.state<>'SUCCEEDED'
                  AND (j.state IN ('FAILED','EXCLUDED','CANCELLED') OR r.state IN ('CANCELLED','REVOKED'))
                ORDER BY j.sake_no
                """ : """
                SELECT j.asset_id,j.sake_no,j.state FROM CATALOG_IMAGE_JOB j JOIN CATALOG_IMAGE_RUN r ON r.id=j.run_id
                WHERE j.run_id=? AND j.state='RETRY' AND r.state IN ('ACTIVE','PAUSED') ORDER BY j.sake_no
                """, id); var rows = sql.executeQuery()) {
            while (rows.next()) consumer.accept(new Orphan(UUID.fromString(rows.getString(1)), rows.getLong(2), rows.getString(3)));
        }
    }

    private static boolean matchesCandidate(Job job, URI url) {
        return url.equals(job.target().urls().preferred())
                || (job.run().fallback() && url.equals(job.target().urls().fallback()));
    }

    private static CatalogExecutionPlan.Target target(ResultSet row) throws SQLException {
        var legacy = URI.create(row.getString("legacy_url"));
        long sourceId = row.getLong("source_id");
        var targets = GuideImageUrls.candidates(legacy, sourceId);
        if (!targets.preferred().toString().equals(row.getString("preferred_url"))
                || !targets.fallback().toString().equals(row.getString("fallback_url")))
            throw new IllegalStateException("job_urls_changed");
        return new CatalogExecutionPlan.Target(row.getLong("sake_no"), sourceId, row.getString("catalog_sha"), legacy, targets);
    }

    void checkCurrent(CatalogExecutionPlan plan) throws Exception {
        try (var db = source.getConnection()) {
            db.setReadOnly(true);
            for (var target : plan.verify()) requireCurrent(db, target);
        }
    }

    private static void requireCurrent(Connection db, CatalogExecutionPlan.Target target) throws Exception {
        var current = CatalogImageInventory.current(db, target.no());
        if (current == null || current.sourceId() == null || current.sourceId() != target.sourceId()
                || !target.legacy().toString().equals(current.legacyUrl()) || current.managedLinks() != 0
                || !target.catalogSha().equals(CatalogImagePlan.digest(current)))
            throw new Changed("CATALOG_OR_IMAGE_CHANGED");
    }

    private static boolean withdrawn(Connection db, UUID asset) throws SQLException {
        return Boolean.TRUE.equals(one(db, """
                SELECT EXISTS (SELECT 1 FROM IMAGE_RIGHTS_EVENT
                   WHERE asset_id=? AND decision IN ('DENIED','REVOKED'))
                """, row -> row.getBoolean(1), asset));
    }

    private static Stored stored(Connection db, Job job) throws SQLException {
        return one(db, """
                SELECT a.transformed_mime,a.transformed_bytes,a.transformed_width,a.transformed_height,
                       a.transformed_sha256,a.transform_version,o.id
                FROM CATALOG_MIGRATION_ASSET a JOIN IMAGE_OBJECT o ON o.asset_id=a.id AND o.storage_area='DELIVERY'
                WHERE a.id=? AND a.source_type='SAKE_GUIDE' AND a.evidence_ref=?
                """, row -> {
            var media = new ImageTransform.Info(row.getString(1),row.getInt(2),row.getInt(3),row.getInt(4),row.getString(5));
            return new Stored(ImageStorage.ObjectKey.forAsset(job.asset(), row.getString(6), media), media, row.getLong(7));
        }, job.asset(), "personal-run:" + job.run().id());
    }

    private static void lockCatalog(Connection db) throws SQLException {
        if (one(db, "SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1 FOR UPDATE", r -> r.getInt(1)) == null)
            throw new IllegalStateException("catalog_write_lock_missing");
    }

    private static Run run(Connection db, UUID id, String locking) throws SQLException {
        return one(db, """
                SELECT plan_sha,scope_sha,owner_no,execution_mode,max_jobs,allow_fallback,state,generation,blocked_count,not_before>UTC_TIMESTAMP(6)
                FROM CATALOG_IMAGE_RUN WHERE id=? AND use_scope='PERSONAL'
                """ + locking, r -> new Run(id,r.getString(1),r.getString(2),r.getLong(3),Mode.valueOf(r.getString(4)),
                r.getInt(5),r.getBoolean(6),r.getString(7),r.getLong(8),r.getInt(9),r.getBoolean(10)), id);
    }

    private static boolean sameRun(Job job, Run run) {
        return run != null && run.state().equals("ACTIVE") && run.generation() == job.run().generation();
    }

    private static boolean owned(Connection db, Job job, String locking) throws SQLException {
        return one(db, """
                SELECT 1 FROM CATALOG_IMAGE_JOB WHERE run_id=? AND sake_no=? AND state='RUNNING'
                  AND generation=? AND run_generation=? AND lease_owner=? AND lease_until>UTC_TIMESTAMP(6)
                """ + locking, r -> r.getInt(1), job.run().id(), job.target().no(), job.generation(),
                job.run().generation(), job.worker()) != null;
    }

    private static void fence(Connection db, Job job) throws SQLException {
        if (!sameRun(job, run(db, job.run().id(), "FOR UPDATE")) || !owned(db, job, "FOR UPDATE"))
            throw new LeaseLost();
    }

    static final class LeaseLost extends IllegalStateException {}
    static final class Changed extends IllegalStateException {
        Changed(String reason) { super(reason); }
    }

    @FunctionalInterface private interface Transaction<T> { T execute(Connection db) throws Exception; }
    @FunctionalInterface private interface Mapping<T> { T read(ResultSet row) throws SQLException; }

    private <T> T write(Transaction<T> action) throws Exception {
        try (var db = source.getConnection()) {
            db.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            db.setAutoCommit(false);
            try {
                T result = action.execute(db);
                db.commit();
                return result;
            } catch (Exception ex) {
                try { db.rollback(); }
                catch (SQLException rollback) { ex.addSuppressed(rollback); }
                throw ex;
            }
        }
    }

    private static PreparedStatement statement(Connection db, String query, Object... args) throws SQLException {
        var sql = db.prepareStatement(query);
        try {
            sql.setQueryTimeout(30);
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                sql.setObject(i+1, arg instanceof UUID || arg instanceof URI || arg instanceof Enum<?> ? arg.toString() : arg);
            }
            return sql;
        } catch (SQLException ex) {
            sql.close();
            throw ex;
        }
    }

    private static int update(Connection db, String query, Object... args) throws SQLException {
        try (var sql = statement(db, query, args)) { return sql.executeUpdate(); }
    }

    private static <T> T one(Connection db, String query, Mapping<T> mapper, Object... args) throws SQLException {
        try (var sql = statement(db, query, args); var rows = sql.executeQuery()) {
            return rows.next() ? mapper.read(rows) : null;
        }
    }
}
