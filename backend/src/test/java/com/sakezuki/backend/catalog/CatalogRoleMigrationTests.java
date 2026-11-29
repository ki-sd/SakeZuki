package com.sakezuki.backend.catalog;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
class CatalogRoleMigrationTests {
    private final DriverManagerDataSource migrator = role("migrator");
    private final JdbcTemplate migration = new JdbcTemplate(migrator);
    private final JdbcTemplate backend = new JdbcTemplate(role("backend"));

    @BeforeEach
    void cleanIsolatedRoleSchema() {
        flyway("14").clean();
    }

    @Test
    void migratorAppliesAllVersionsAndRuntimeCanReadDefinerViews() throws Exception {
        assertEquals(14, flyway("14").migrate().migrationsExecuted);
        verifySchema();

        try (var connection = migrator.getConnection(); var statement = connection.createStatement()) {
            statement.execute("CREATE TEMPORARY TABLE role_tmp (id INT PRIMARY KEY)");
            assertEquals(1, statement.executeUpdate("INSERT INTO role_tmp VALUES(1)"));
            try (var rows = statement.executeQuery("SELECT id FROM role_tmp")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
            denied(statement, 1142, "SELECT * FROM mysql.user LIMIT 1");
            denied(statement, 1227, "CREATE USER 'fixture_forbidden'@'localhost'");
            denied(statement, 1227, "SET GLOBAL max_connections=@@GLOBAL.max_connections");
        }
        try (var connection = role("backend").getConnection(); var statement = connection.createStatement()) {
            denied(statement, 1142, "CREATE TABLE forbidden_runtime (id INT)");
        }
    }

    @Test
    void migratorUpgradesV5AndPreservesSeedAndProfiles() {
        assertEquals(5, flyway("5").migrate().migrationsExecuted);
        var seed = migration.queryForList("SELECT no,source_id,name_ja,brewery_no,brand_no FROM SAKE ORDER BY no");
        int profiles = migration.queryForObject("SELECT COUNT(*) FROM SAKE_RECOMMEND_PROFILE", Integer.class);
        assertEquals(9, flyway("14").migrate().migrationsExecuted);
        verifySchema();
        assertEquals(seed, migration.queryForList("SELECT no,source_id,name_ja,brewery_no,brand_no FROM SAKE ORDER BY no"));
        assertEquals(profiles, migration.queryForObject("SELECT COUNT(*) FROM SAKE_RECOMMEND_PROFILE", Integer.class));
    }

    private void verifySchema() {
        flyway("14").validate();
        assertEquals(14, migration.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success", Integer.class));
        assertEquals("14", migration.queryForObject("SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1", String.class));
        assertEquals(10_337, migration.queryForObject("""
                SELECT COUNT(*) FROM SAKE s JOIN SAKE_SOURCE src ON src.sake_no=s.no
                  AND src.source_system='SAKE_GUIDE' AND src.external_key=CAST(s.source_id AS CHAR)
                """, Integer.class));
        for (String view : List.of("IMAGE_CURRENT_PUBLIC_GRANT", "IMAGE_DELIVERY_CANDIDATE", "PUBLIC_SAKE_IMAGE", "UGC_VERIFIED_STAGING")) {
            assertEquals(0, backend.queryForObject("SELECT COUNT(*) FROM " + view, Integer.class));
            assertEquals("catalog_it_migrator@%:DEFINER", migration.queryForObject("""
                    SELECT CONCAT(DEFINER,':',SECURITY_TYPE) FROM INFORMATION_SCHEMA.VIEWS
                    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=?
                    """, String.class, view));
        }
        for (String type : List.of("CHECK", "FOREIGN KEY", "UNIQUE")) {
            assertTrue(migration.queryForObject("""
                    SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS
                    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='SUBMISSION_IMAGE_APPROVAL_JOB' AND CONSTRAINT_TYPE=?
                    """, Integer.class, type) > 0, type);
        }
        assertEquals(1, migration.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
                WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='SUBMISSION_IMAGE_APPROVAL_JOB'
                  AND COLUMN_NAME='active_submission' AND EXTRA='STORED GENERATED'
                """, Integer.class));
        assertEquals(2, migration.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
                WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='SUBMISSION_IMAGE_APPROVAL_JOB'
                  AND INDEX_NAME='idx_image_approval_poll'
                """, Integer.class));
    }

    private Flyway flyway(String version) {
        return Flyway.configure().dataSource(migrator).target(version).cleanDisabled(false).load();
    }

    private static DriverManagerDataSource role(String role) {
        String url = System.getenv("AUTH_TEST_JDBC_URL");
        assertNotNull(url);
        assertTrue(url.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?"));
        return new DriverManagerDataSource(url.replace("/sakezuki_auth_it", "/sakezuki_roles_it"),
                "catalog_it_" + role,
                System.getenv("AUTH_TEST_CATALOG_" + role.toUpperCase(java.util.Locale.ROOT) + "_PASSWORD"));
    }

    private static void denied(java.sql.Statement statement, int code, String sql) {
        assertEquals(code, assertThrows(SQLException.class, () -> statement.execute(sql)).getErrorCode());
    }
}
