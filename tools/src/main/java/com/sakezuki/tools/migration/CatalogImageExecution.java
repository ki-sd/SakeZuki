package com.sakezuki.tools.migration;

import com.mysql.cj.jdbc.MysqlDataSource;
import com.sakezuki.imagecore.R2ImageStorage;
import com.sakezuki.tools.images.ImagePipeline;
import com.sakezuki.tools.images.SecureImageDownload;
import java.io.IOException;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class CatalogImageExecution {
    private CatalogImageExecution() {}

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception failure) {
            // JDBC, S3 and input exceptions can contain local paths, URLs, credentials or other sensitive data.
            System.err.println("catalog_image_execution_failed:" + failure.getClass().getSimpleName());
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("Read only by default. Use catalogImageDryRun or verify PLAN ID,ID.");
            return;
        }
        String action = args[0];
        if ("verify".equals(action)) {
            requireLength(args, 3);
            var plan = plan(args[1], args[2]);
            System.out.println("plan_sha=" + plan.envelope().sha256() + " scope_sha=" + plan.scopeSha()
                    + " approved_candidates=" + plan.verify().size() + " run=" + plan.envelope().plan().runId());
            return;
        }
        boolean approval = Set.of("approve", "pause", "resume", "cancel", "revoke", "pilot-approver-check", "full-pause", "full-resume").contains(action);
        String requiredRole = approval ? "catalog_image_approver" : "catalog_image_migrator";
        var mode = CatalogImageJobs.Mode.valueOf(setting("IMG03C_EXECUTION_MODE"));
        var source = makeSource(approval ? "IMG03C_APPROVER_" : "IMG03C_WORKER_", mode);
        try (var db = source.getConnection(); var query = db.createStatement();
             var active = query.executeQuery("SELECT CURRENT_ROLE()")) {
            if (!active.next() || !active.getString(1).equals("`" + requiredRole + "`@`%`"))
                throw new IllegalStateException("dedicated_catalog_role_required");
        }
        var jobs = new CatalogImageJobs(source);
        switch (action) {
            case "approve" -> {
                requireLength(args, 6);
                if (!Set.of("preferred-only", "allow-fallback").contains(args[5]))
                    throw new IllegalArgumentException("invalid_width_scope");
                System.out.println(jobs.approve(plan(args[1], args[2]), Long.parseLong(args[3]), mode,
                        Integer.parseInt(args[4]), "allow-fallback".equals(args[5])));
            }
            case "enqueue" -> {
                requireLength(args, 3);
                System.out.println("enqueued=" + jobs.enqueue(plan(args[1], args[2]), mode));
            }
            case "pause", "resume", "cancel", "revoke" -> {
                requireLength(args, 2);
                jobs.control(UUID.fromString(args[1]), action);
            }
            case "full-pause", "full-resume" -> {
                requireLength(args, 2);
                if (mode != CatalogImageJobs.Mode.PRODUCTION) throw new IllegalArgumentException("operating_mode_required");
                try (var lock = source.getConnection()) {
                    requireOperatingLock(lock);
                    jobs.control(UUID.fromString(args[1]), action.substring(5), true);
                }
            }
            case "status" -> {
                requireLength(args, 2);
                System.out.println(CatalogImagePlan.JSON.writeValueAsString(jobs.status(UUID.fromString(args[1]))));
            }
            case "pilot-approver-check" -> requireLength(args, 1);
            case "pilot-plan-check" -> {
                requireLength(args, 3);
                jobs.checkCurrent(plan(args[1], args[2]));
            }
            case "pilot-report" -> {
                requireLength(args, 2);
                System.out.println(CatalogImagePlan.JSON.writeValueAsString(
                        CatalogImagePilotReport.read(source, UUID.fromString(args[1]))));
            }
            case "retryable", "orphans" -> {
                requireLength(args, 2);
                jobs.report(UUID.fromString(args[1]), "orphans".equals(action), item ->
                        System.out.printf("%s %d %s%n", item.asset(), item.sakeNo(), item.state()));
            }
            case "--execute" -> {
                requireLength(args, 3);
                execute(jobs, UUID.fromString(args[1]), mode, Integer.parseInt(args[2]), 0, null);
            }
            case "--execute-full" -> {
                requireLength(args, 5);
                if (mode != CatalogImageJobs.Mode.PRODUCTION
                        || !setting("IMG03C_EXECUTION_JDBC_URL").matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):[0-9]{1,5}/(?!sakezuki_(?:auth|catalog|img03c)_it$)[a-zA-Z0-9_]+"))
                    throw new IllegalArgumentException("operating_database_required");
                int slots = Integer.parseInt(args[4]);
                if (slots < 1 || slots > 2) throw new IllegalArgumentException("invalid_worker_slots");
                var plan = plan(args[1], args[2]);
                // Keep the advisory lock on a dedicated connection for the lifetime of this JVM execution.
                try (var lock = source.getConnection()) {
                    requireOperatingLock(lock);
                    jobs.requireFullScope(plan, Long.parseLong(args[3]));
                    execute(jobs, plan.envelope().plan().runId(), mode, 0, slots,
                            new CatalogImageWorker.Stop(java.nio.file.Path.of(setting("IMG03D_STOP_FILE"))));
                }
            }
            default -> throw new IllegalArgumentException("unknown_command");
        }
    }

    private static void requireOperatingLock(java.sql.Connection lock) throws java.sql.SQLException {
        try (var statement = lock.prepareStatement(
                "SELECT GET_LOCK(CONCAT('sakezuki-img03d:',LEFT(SHA2(DATABASE(),256),40)),0)");
             var rows = statement.executeQuery()) {
            if (!rows.next() || rows.getInt(1) != 1) throw new IllegalStateException("operating_worker_active");
        }
    }

    private static void execute(CatalogImageJobs jobs, UUID id, CatalogImageJobs.Mode mode, int limit, int slots,
                                CatalogImageWorker.Stop stop) throws Exception {
        String confirmation = mode == CatalogImageJobs.Mode.PRODUCTION ? "production-private" : "development-private";
        if (!confirmation.equals(setting("IMG03C_EXECUTE_CONFIRM"))) throw new IllegalStateException("execute_not_enabled");
        String stage = "IMAGE_STAGING_R2_", privateDelivery = "IMAGE_PRIVATE_DELIVERY_R2_";
        String stageBucket = setting(stage + "BUCKET"), privateBucket = setting(privateDelivery + "BUCKET");
        String publicBucket = setting("IMAGE_DELIVERY_R2_BUCKET");
        if (Set.of(stageBucket, privateBucket, publicBucket).size() != 3
                || setting(stage + "ACCESS_KEY_ID").equals(setting(privateDelivery + "ACCESS_KEY_ID"))
                || (mode == CatalogImageJobs.Mode.DEVELOPMENT
                    && (!stageBucket.endsWith("-dev") || !privateBucket.endsWith("-dev"))))
            throw new IllegalArgumentException("isolated_storage_areas_required");
        var clock = Clock.systemUTC();
        long minGap = Long.parseLong(System.getenv().getOrDefault("IMG03C_MIN_INTERVAL_MS", "1500"));
        if (minGap < (slots == 0 ? 500 : 1500) || minGap > 30_000) throw new IllegalArgumentException("invalid_request_interval");
        var metrics = slots != 0 || "true".equals(System.getenv("IMG03C_PILOT_REPORT")) ? new CatalogImagePilotMetrics() : null;
        var download = SecureImageDownload.direct(Set.of("sake-guide.com"), clock, Duration.ofMillis(minGap),
                metrics == null ? () -> {} : stop == null ? metrics::originAttempt : metrics::operatingOriginAttempt,
                stop == null ? () -> {} : () -> stop.signal("SOURCE_STOP"), stop != null);
        try (var staging = storage(stage, metrics); var delivery = storage(privateDelivery, metrics)) {
            var worker = new CatalogImageWorker(jobs, staging, delivery, (job, allowed) ->
                    ImagePipeline.preparePersonal(download, job.target().urls(), job.run().fallback(), allowed), metrics);
            System.out.println("processed=" + (stop == null ? worker.execute(id, mode, limit)
                    : worker.executeFull(id, mode, slots, stop)));
            System.out.println(CatalogImagePlan.JSON.writeValueAsString(jobs.status(id)));
        }
    }

    private static R2ImageStorage storage(String prefix, CatalogImagePilotMetrics metrics) {
        return R2ImageStorage.connect(setting(prefix + "ENDPOINT"), setting(prefix + "BUCKET"),
                System.getenv().getOrDefault(prefix + "REGION", "auto"), setting(prefix + "ACCESS_KEY_ID"),
                setting(prefix + "SECRET_ACCESS_KEY"), metrics);
    }

    private static MysqlDataSource makeSource(String prefix, CatalogImageJobs.Mode mode) throws Exception {
        String url = setting("IMG03C_EXECUTION_JDBC_URL");
        if (!url.matches("jdbc:mysql://[a-zA-Z0-9.-]+:[0-9]{1,5}/[a-zA-Z0-9_]+"))
            throw new IllegalArgumentException("invalid_execution_database_url");
        boolean local = url.matches("jdbc:mysql://(?:127\\.0\\.0\\.1|localhost):[0-9]{1,5}/sakezuki_(?:auth|catalog|img03c)_it");
        var db = new MysqlDataSource();
        db.setURL(url + "?connectionTimeZone=UTC");
        db.setUser(setting(prefix + "DB_USER"));
        db.setPassword(setting(prefix + "DB_PASSWORD"));
        db.setSslMode(mode == CatalogImageJobs.Mode.DEVELOPMENT && local ? "DISABLED" : "VERIFY_IDENTITY");
        db.setConnectTimeout(5000);
        db.setSocketTimeout(35000);
        db.setForceConnectionTimeZoneToSession(true);
        return db;
    }

    private static CatalogExecutionPlan plan(String path, String scope) throws IOException {
        var ids = parseScope(scope);
        return new CatalogExecutionPlan(CatalogImageDryRun.read(path, CatalogImagePlan.Envelope.class), ids);
    }

    static List<Long> parseScope(String scope) {
        if (scope.length() > 81_000) throw new IllegalArgumentException("invalid_scope");
        String[] tokens = scope.split(",", -1);
        var ids = new ArrayList<Long>(tokens.length);
        for (String token : tokens) {
            if (token.isEmpty() || token.charAt(0) < '1' || token.charAt(0) > '9')
                throw new IllegalArgumentException("invalid_scope");
            for (int i = 1; i < token.length(); i++) {
                char digit = token.charAt(i);
                if (digit < '0' || digit > '9') throw new IllegalArgumentException("invalid_scope");
            }
            ids.add(Long.parseLong(token));
        }
        return ids;
    }

    private static String setting(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("missing_execution_configuration");
        return value;
    }

    private static void requireLength(String[] args, int length) {
        if (args.length != length) throw new IllegalArgumentException("invalid_command_arguments");
    }
}
