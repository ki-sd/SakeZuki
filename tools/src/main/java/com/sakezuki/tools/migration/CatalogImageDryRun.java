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
        String target = System.getenv("IMG03C_JDBC_URL");
        String user = System.getenv("IMG03C_DB_USER");
        String password = System.getenv("IMG03C_DB_PASSWORD");
        if (target == null || !target.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):[0-9]{1,5}/sakezuki_(?:auth|catalog|img03c)_it")
                || user == null || user.isBlank() || password == null || password.isBlank()) {
            throw new IllegalArgumentException("isolated_inventory_database_required");
        }
        var properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        properties.setProperty("connectTimeout", "5000");
        properties.setProperty("socketTimeout", "35000");
        String tlsMode = System.getenv("IMG03C_INVENTORY_SSL_MODE");
        if (tlsMode != null) {
            if (!"VERIFY_IDENTITY".equals(tlsMode)) throw new IllegalArgumentException("invalid_inventory_ssl_mode");
            properties.setProperty("sslMode", tlsMode);
        }
        // Use the app's UTC convention when reading catalog timestamps.
        properties.setProperty("connectionTimeZone", "UTC");
        properties.setProperty("forceConnectionTimeZoneToSession", "true");
        try (var db = DriverManager.getConnection(target, properties)) {
            db.setReadOnly(true);
            return CatalogImageInventory.read(db);
        }
    }

    static <T> T read(String path, Class<T> type) throws IOException {
        try (var stream = Files.newInputStream(Path.of(path))) {
            var bytes = stream.readNBytes(MAX_INPUT_BYTES + 1);
            if (bytes.length > MAX_INPUT_BYTES) throw new IllegalArgumentException("plan_input_too_large");
            return CatalogImagePlan.JSON.readValue(bytes, type);
        }
    }
}
