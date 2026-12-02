package com.sakezuki.tools.migration;

import com.sakezuki.tools.mapping.ProductMappingDryRun;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

public final class CatalogImageDryRun {
    private static final int MAX_INPUT_BYTES = 64 * 1024 * 1024;

    private CatalogImageDryRun() {}

    public static void main(String[] args) {
        try {
            if (args.length == 2 && "--operating-preflight".equals(args[0])) {
                try (var db = connect(true)) {
                    System.out.println(CatalogImagePlan.JSON.writeValueAsString(operatingPreflight(db, Long.parseLong(args[1]))));
                }
                return;
            }
            if (args.length == 2 && "--operating-plan".equals(args[0])) {
                try (var db = connect(true)) {
                    operatingPreflight(db, Long.parseLong(args[1]));
                    var result = CatalogImagePlan.create(CatalogImageInventory.read(db), null,
                            new CatalogImagePlan.Reviews(List.of(), List.of()), UUID.randomUUID(), Instant.now());
                    System.out.println(CatalogImagePlan.JSON.writeValueAsString(result));
                }
                return;
            }
            if (args.length == 2 && "--operating-candidates".equals(args[0])) {
                var envelope = read(args[1], CatalogImagePlan.Envelope.class);
                if (!CatalogImagePlan.intact(envelope)) throw new IllegalArgumentException("plan_integrity_check_failed");
                var eligible = new java.util.ArrayList<Long>();
                var excluded = new java.util.TreeMap<Long, String>();
                for (var item : envelope.plan().items()) {
                    var row = item.catalog();
                    if (!row.hasLegacyUrl()) continue;
                    if (item.disposition() != CatalogImagePlan.Disposition.MAPPING_REVIEW_REQUIRED) {
                        excluded.put(row.no(), item.disposition().name());
                        continue;
                    }
                    try {
                        CatalogExecutionPlan.target(row, item.catalogRowSha256());
                        eligible.add(row.no());
                    } catch (IllegalArgumentException rejected) {
                        excluded.put(row.no(), "INVALID_GUIDE_MAPPING");
                    }
                }
                System.out.println(CatalogImagePlan.JSON.writeValueAsString(java.util.Map.of(
                        "eligible", eligible, "excluded", excluded)));
                return;
            }
            if (args.length == 2 && "--verify-plan".equals(args[0])) {
                var plan = read(args[1], CatalogImagePlan.Envelope.class);
                if (!CatalogImagePlan.intact(plan)) throw new IllegalArgumentException("plan_integrity_check_failed");
                System.out.println("plan_integrity_ok");
                return;
            }
            if (args.length > 3 || (args.length > 0 && !"--dry-run".equals(args[0])))
                throw new IllegalArgumentException("usage_dry_run_or_verify_plan");
            var mapping = args.length >= 2 ? read(args[1], ProductMappingDryRun.Output.class) : null;
            var reviews = args.length == 3 ? read(args[2], CatalogImagePlan.Reviews.class)
                    : new CatalogImagePlan.Reviews(List.of(), List.of());
            if ((args.length >= 2 && (mapping == null || mapping.mapping() == null))
                    || reviews == null || reviews.mappings() == null || reviews.rights() == null)
                throw new IllegalArgumentException("incomplete_input");
            var result = CatalogImagePlan.create(inventory(), mapping == null ? null : mapping.mapping(),
                    reviews, UUID.randomUUID(), Instant.now());
            System.out.println(CatalogImagePlan.JSON.writeValueAsString(result));
        } catch (IOException | SQLException ex) {
            // Jackson and JDBC messages can embed source data or credentials; CI and shells only receive a category.
            throw new IllegalStateException(ex instanceof SQLException ? "inventory_database_failed" : "plan_input_or_output_failed");
        } catch (IllegalArgumentException ex) {
            String reason = ex.getMessage();
            throw new IllegalArgumentException(reason != null && reason.matches("[a-z_]+") ? reason : "invalid_plan_request");
        }
    }

    private static List<CatalogImageInventory.Row> inventory() throws SQLException {
        try (var db = connect(false)) {
            return CatalogImageInventory.read(db);
        }
    }

    private static java.sql.Connection connect(boolean operating) throws SQLException {
        String target = System.getenv("IMG03C_JDBC_URL");
        String user = System.getenv("IMG03C_DB_USER");
        String password = System.getenv("IMG03C_DB_PASSWORD");
        String database = operating ? "(?!sakezuki_(?:auth|catalog|img03c)_it$)[a-zA-Z0-9_]+"
                : "sakezuki_(?:auth|catalog|img03c)_it";
        if (target == null || !target.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):[0-9]{1,5}/" + database)
                || user == null || user.isBlank() || password == null || password.isBlank()) {
            throw new IllegalArgumentException(operating ? "inventory_database_required" : "isolated_inventory_database_required");
        }
        var properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        properties.setProperty("connectTimeout", "5000");
        properties.setProperty("socketTimeout", "35000");
        String tlsMode = System.getenv("IMG03C_INVENTORY_SSL_MODE");
        if (operating && !"VERIFY_IDENTITY".equals(tlsMode))
            throw new IllegalArgumentException("operating_tls_required");
        if (tlsMode != null) {
            if (!"VERIFY_IDENTITY".equals(tlsMode)) throw new IllegalArgumentException("invalid_inventory_ssl_mode");
            properties.setProperty("sslMode", tlsMode);
        }
        // Use the app's UTC convention when reading catalog timestamps.
        properties.setProperty("connectionTimeZone", "UTC");
        properties.setProperty("forceConnectionTimeZoneToSession", "true");
        var db = DriverManager.getConnection(target, properties);
        try {
            db.setReadOnly(true);
            return db;
        } catch (SQLException failure) {
            db.close();
            throw failure;
        }
    }

    static java.util.Map<String, Object> operatingPreflight(java.sql.Connection db, long owner) throws SQLException {
        var result = new java.util.LinkedHashMap<String, Object>();
        try (var check = db.prepareStatement("""
                SELECT DATABASE(), CURRENT_ROLE(),
                  (SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1),
                  (SELECT COUNT(*) FROM flyway_schema_history WHERE success=0),
                  (SELECT COUNT(*) FROM MEMBER WHERE no=? AND status='ACTIVE'),
                  (SELECT COUNT(*) FROM SAKE),
                  (SELECT COUNT(*) FROM SAKE WHERE image_url IS NOT NULL AND TRIM(image_url)<>''),
                  (SELECT COUNT(*) FROM IMAGE_ASSET WHERE source_type='USER_SUBMISSION'),
                  (SELECT COUNT(*) FROM SAKE_IMAGE),
                  (SELECT COUNT(*) FROM SAKE WHERE source_id IS NOT NULL)
                    -(SELECT COUNT(DISTINCT source_id) FROM SAKE WHERE source_id IS NOT NULL)
                """)) {
            check.setLong(1, owner);
            try (var row = check.executeQuery()) {
                if (!row.next() || !"`catalog_image_planner`@`%`".equals(row.getString(2))
                        || row.getInt(3) < 16 || row.getInt(4) != 0 || row.getInt(5) != 1)
                    throw new IllegalArgumentException("operating_schema_owner_or_role_invalid");
                result.put("database", row.getString(1));
                result.put("flyway", row.getInt(3));
                result.put("items", row.getInt(6));
                result.put("legacy", row.getInt(7));
                result.put("userAssets", row.getInt(8));
                result.put("links", row.getInt(9));
                result.put("duplicateSourceIds", row.getInt(10));
            }
        }
        try (var query = db.createStatement(); var rows = query.executeQuery("""
                SELECT DISTINCT j.sake_no FROM CATALOG_IMAGE_JOB j JOIN CATALOG_IMAGE_RUN r ON r.id=j.run_id
                WHERE j.state='SUCCEEDED' OR (j.active_sake IS NOT NULL AND r.state IN ('ACTIVE','PAUSED'))
                ORDER BY j.sake_no
                """)) {
            var reserved = new java.util.ArrayList<Long>();
            while (rows.next()) reserved.add(rows.getLong(1));
            result.put("reserved", reserved);
        }
        return result;
    }

    static <T> T read(String path, Class<T> type) throws IOException {
        try (var stream = Files.newInputStream(Path.of(path))) {
            var bytes = stream.readNBytes(MAX_INPUT_BYTES + 1);
            if (bytes.length > MAX_INPUT_BYTES) throw new IllegalArgumentException("plan_input_too_large");
            return CatalogImagePlan.JSON.readValue(bytes, type);
        }
    }
}
