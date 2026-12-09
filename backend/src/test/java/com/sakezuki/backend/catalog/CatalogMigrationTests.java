package com.sakezuki.backend.catalog;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
class CatalogMigrationTests {
    private static final List<String> CATALOG = List.of("SAKE", "BREWERY", "BRAND");
    private static final List<String> PRESERVED = List.of("SAKE", "BREWERY", "BRAND", "SAKE_RECOMMEND_PROFILE",
            "RECOMMEND_FOOD", "RECOMMEND_SAKE", "RECOMMEND_REQUEST");
    private DriverManagerDataSource ds;
    private JdbcTemplate db;

    @BeforeEach
    void resetDisposableSchema() {
        String authUrl = System.getenv("AUTH_TEST_JDBC_URL");
        assertNotNull(authUrl);
        assertTrue(authUrl.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?"));
        ds = new DriverManagerDataSource(authUrl.replace("/sakezuki_auth_it", "/sakezuki_catalog_it"),
                System.getenv("AUTH_TEST_DB_USER"), System.getenv("AUTH_TEST_DB_PASSWORD"));
        db = new JdbcTemplate(ds);
        flyway("9").clean();
    }

    @Test
    void freshDatabaseMigratesAndBackfillsEverySeedIdentity() {
        assertEquals(9, flyway("9").migrate().migrationsExecuted);
        assertCompleteBackfill();
    }

    @Test
    void upgradesV5WithoutChangingExistingRowsOrKeys() {
        assertEquals(5, flyway("5").migrate().migrationsExecuted);
        db.update("INSERT INTO RECOMMEND_FOOD(sake_no,name,reason) VALUES(1,'fixture food','fixture')");
        db.update("INSERT INTO RECOMMEND_SAKE(food,sake_no,reason) VALUES('fixture food',1,'fixture')");
        Map<String, List<Map<String, Object>>> before = PRESERVED.stream().collect(
                Collectors.toMap(table -> table, table -> db.queryForList("SELECT * FROM " + table + " ORDER BY 1")));
        assertEquals(4, flyway("9").migrate().migrationsExecuted);
        assertCompleteBackfill();
        before.forEach((table, rows) -> assertEquals(rows, db.queryForList("SELECT * FROM " + table + " ORDER BY 1"), table));
    }

    @Test
    void conflictingBackfillStopsBeforeNullableTransitionAndCanBeRepaired() throws Exception {
        flyway("6").migrate();
        try (var physical = ds.getConnection()) {
            var reused = new SingleConnectionDataSource(physical, true);
            db = new JdbcTemplate(reused);
            var retry = Flyway.configure().dataSource(reused).target("9").load();
            Long session = db.queryForObject("SELECT CONNECTION_ID()", Long.class);
            db.update("""
                    INSERT INTO SAKE_SOURCE (sake_no, source_system, external_key)
                    SELECT (SELECT MAX(no) FROM SAKE), 'SAKE_GUIDE', CAST(source_id AS CHAR)
                    FROM SAKE ORDER BY no LIMIT 1
                    """);
            assertThrows(FlywayException.class, () -> retry.migrate());
            assertEquals("NO", db.queryForObject("""
                    SELECT IS_NULLABLE FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='SAKE' AND COLUMN_NAME='source_id'
                    """, String.class));
            assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM `flyway_schema_history` WHERE version='7' AND success=0", Long.class));
            assertEquals(1, count("SAKE_SOURCE")); // V7 DML rolled back; V6 DDL survived.
            db.update("""
                    DELETE s FROM SAKE_SOURCE s JOIN SAKE c ON c.no=s.sake_no
                    WHERE s.source_system='SAKE_GUIDE' AND s.external_key <> CAST(c.source_id AS CHAR)
                    """);
            assertEquals(session, db.queryForObject("SELECT CONNECTION_ID()", Long.class));
            retry.repair();
            assertEquals(3, retry.migrate().migrationsExecuted);
            assertEquals(session, db.queryForObject("SELECT CONNECTION_ID()", Long.class));
            assertCompleteBackfill();
        }
    }

    @Test
    void v9UpgradePreservesCatalogRowsWithoutInventingImageHistory() {
        assertEquals(9, flyway("9").migrate().migrationsExecuted);
        Map<String, List<Map<String, Object>>> before = PRESERVED.stream().collect(
                Collectors.toMap(table -> table, table -> db.queryForList("SELECT * FROM " + table + " ORDER BY 1")));
        assertEquals(1, flyway("10").migrate().migrationsExecuted);
        before.forEach((table, rows) -> assertEquals(rows, db.queryForList("SELECT * FROM " + table + " ORDER BY 1"), table));
        assertEquals(10_337, db.queryForObject("""
                SELECT COUNT(*) FROM SAKE s
                WHERE NOT EXISTS (SELECT 1 FROM SAKE_IMAGE h WHERE h.sake_no=s.no)
                """, Integer.class));
        assertCompleteBackfill();
    }

    @Test
    void freshDatabaseMigratesThroughImageAssets() {
        assertEquals(10, flyway("10").migrate().migrationsExecuted);
        assertCompleteBackfill();
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM IMAGE_ASSET", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM PUBLIC_SAKE_IMAGE", Integer.class));
    }

    @Test
    void freshDatabaseAndV10UpgradeInstallSubmissionSchema() {
        assertEquals(11, flyway("11").migrate().migrationsExecuted);
        assertCompleteBackfill();
        assertEquals(0, count("CATALOG_SUBMISSION"));
        flyway("11").clean();
        assertEquals(10, flyway("10").migrate().migrationsExecuted);
        var before = db.queryForList("SELECT * FROM SAKE ORDER BY no");
        assertEquals(1, flyway("11").migrate().migrationsExecuted);
        assertEquals(before, db.queryForList("SELECT * FROM SAKE ORDER BY no"));
        assertEquals(0, count("SUBMISSION_REVISION"));
    }

    @Test
    void freshDatabaseAndV11UpgradeInstallReviewLedger() {
        assertEquals(12, flyway("12").migrate().migrationsExecuted);
        assertCompleteBackfill();
        assertEquals(0, count("SUBMISSION_REVIEW_DECISION"));
        flyway("12").clean();
        assertEquals(11, flyway("11").migrate().migrationsExecuted);
        var before = db.queryForList("SELECT * FROM SAKE ORDER BY no");
        assertEquals(1, flyway("12").migrate().migrationsExecuted);
        assertEquals(before, db.queryForList("SELECT * FROM SAKE ORDER BY no"));
        assertEquals(0, count("SUBMISSION_REVIEW_DECISION"));
    }

    @Test
    void freshDatabaseAndV12UpgradePreserveCatalogAndProfiles() {
        assertEquals(13, flyway("13").migrate().migrationsExecuted);
        assertCompleteBackfill();
        assertEquals(0, count("SUBMISSION_APPROVAL"));
        flyway("13").clean();
        assertEquals(12, flyway("12").migrate().migrationsExecuted);
        var sake = db.queryForList("SELECT no,source_id,brewery_no,brand_no,name_ja FROM SAKE ORDER BY no");
        String profiles = """
                SELECT sake_no, CAST(sake_meter_min AS DECIMAL(8,3)) AS meterMin,
                       CAST(sake_meter_max AS DECIMAL(8,3)) AS meterMax,
                       CAST(acidity_min AS DECIMAL(7,3)) AS acidityMin,
                       CAST(acidity_max AS DECIMAL(7,3)) AS acidityMax,
                       CAST(polishing_ratio_min AS DECIMAL(7,3)) AS polishingMin,
                       CAST(polishing_ratio_max AS DECIMAL(7,3)) AS polishingMax
                FROM SAKE_RECOMMEND_PROFILE ORDER BY sake_no
                """;
        var before = db.queryForList(profiles);
        assertEquals(1, flyway("13").migrate().migrationsExecuted);
        assertEquals(sake, db.queryForList("SELECT no,source_id,brewery_no,brand_no,name_ja FROM SAKE ORDER BY no"));
        assertEquals(before, db.queryForList(profiles));
        assertEquals(0, count("SUBMISSION_APPROVAL"));
        assertEquals(0, db.queryForObject("""
                SELECT COUNT(*) FROM SAKE WHERE approval_name_key IS NOT NULL OR capacity_ml IS NOT NULL OR variant IS NOT NULL
                """, Integer.class));
        assertCompleteBackfill();
    }

    @Test
    void v13UpgradeAddsWorkerLedgerWithoutChangingCatalogOrHistory() {
        assertEquals(13,flyway("13").migrate().migrationsExecuted);
        var preserved = List.of("SAKE","BREWERY","BRAND","SAKE_SOURCE","SAKE_RECOMMEND_PROFILE",
                "CATALOG_SUBMISSION","SUBMISSION_REVISION","SUBMISSION_ATTACHMENT","SUBMISSION_APPROVAL",
                "IMAGE_RIGHTS_EVENT","IMAGE_OBJECT");
        var before = preserved.stream().collect(Collectors.toMap(table -> table,
                table -> db.queryForList("SELECT * FROM "+table+" ORDER BY 1")));
        assertEquals(1,flyway("14").migrate().migrationsExecuted);
        before.forEach((table,rows) -> assertEquals(rows,db.queryForList("SELECT * FROM "+table+" ORDER BY 1"),table));
        assertCompleteBackfill();
        assertEquals(0,count("SUBMISSION_IMAGE_APPROVAL_JOB"));
    }

    private void assertCompleteBackfill() {
        assertEquals(10_337, count("SAKE"));
        for (String table : CATALOG) {
            String fk = table.toLowerCase(java.util.Locale.ROOT) + "_no";
            assertEquals("YES", db.queryForObject("""
                    SELECT IS_NULLABLE FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=? AND COLUMN_NAME='source_id'
                    """, String.class, table));
            assertEquals(count(table), count(table + "_SOURCE"));
            assertEquals(count(table), db.queryForObject("""
                    SELECT COUNT(*) FROM %1$s c JOIN %1$s_SOURCE s ON c.no=s.%2$s
                    WHERE s.source_system='SAKE_GUIDE' AND s.external_key=CAST(c.source_id AS CHAR CHARACTER SET utf8mb4)
                    """.formatted(table, fk), Long.class));
        }
    }

    private long count(String table) {
        return db.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    @Test
    void v14ImageAndKeySurviveInstantV15AndV16Upgrade() {
        flyway("14").migrate();
        String uuid = "e25bb37c-421d-4283-b2cc-5caf4a23477d";
        String hash = "a".repeat(64);
        db.update("""
                INSERT INTO IMAGE_ASSET(id,source_type,evidence_ref,original_mime,original_bytes,original_width,
                  original_height,original_sha256,transformed_mime,transformed_bytes,transformed_width,
                  transformed_height,transformed_sha256,transform_version)
                VALUES(?,'ADMIN','fixture','image/png',128,8,8,?,'image/png',128,8,8,?,'image-v1')
                """,uuid,hash,hash);
        db.update("INSERT INTO IMAGE_OBJECT(asset_id,storage_area,object_key,object_version) VALUES(?,'STAGING',?,'image-v1')",
                uuid,"asset/"+uuid+"/image-v1/"+hash+".png");
        var asset = db.queryForList("SELECT * FROM IMAGE_ASSET");
        var objects = db.queryForList("SELECT * FROM IMAGE_OBJECT");
        var view = db.queryForObject("""
                SELECT VIEW_DEFINITION FROM INFORMATION_SCHEMA.VIEWS
                WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='PUBLIC_SAKE_IMAGE'
                """, String.class);
        assertEquals(1,flyway("15").migrate().migrationsExecuted);
        flyway("15").validate();
        assertEquals(asset, db.queryForList("SELECT * FROM IMAGE_ASSET"));
        assertEquals(objects, db.queryForList("SELECT * FROM IMAGE_OBJECT"));
        assertEquals(1,flyway("16").migrate().migrationsExecuted);
        flyway("16").validate();
        assertEquals(0, flyway("16").migrate().migrationsExecuted);
        assertEquals(0, count("CATALOG_IMAGE_RUN"));
        assertEquals(view, db.queryForObject("""
                SELECT VIEW_DEFINITION FROM INFORMATION_SCHEMA.VIEWS
                WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='PUBLIC_SAKE_IMAGE'
                """, String.class));
    }

    @Test
    void v17PreservesV16MembersAndCatalogWhileAllowingMultipleMembersWithoutContact() {
        flyway("16").migrate();
        db.update("""
                INSERT INTO MEMBER(email,name,address1,address2,phone)
                VALUES('legacy@example.invalid','기존 회원','기존 주소','상세 주소','01012345678')
                """);
        var members = db.queryForList("SELECT * FROM MEMBER");
        var counts = CATALOG.stream().collect(Collectors.toMap(table -> table, this::count));
        assertEquals(10_337L, counts.get("SAKE"));

        assertEquals(1, flyway("17").migrate().migrationsExecuted);
        flyway("17").validate();
        assertEquals(members, db.queryForList("""
                SELECT no,email,password,name,address1,address2,phone,status,created_at,updated_at FROM MEMBER
                """));
        assertEquals(counts, CATALOG.stream().collect(Collectors.toMap(table -> table, this::count)));
        assertEquals(2, db.update("""
                INSERT INTO MEMBER(email,name) VALUES('first@example.invalid','첫 회원'),('second@example.invalid','둘째 회원')
                """));
        assertEquals(2, db.queryForObject("""
                SELECT COUNT(*) FROM MEMBER WHERE address1 IS NULL AND address2 IS NULL
                AND phone IS NULL AND phone_verified_at IS NULL
                """, Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM MEMBER WHERE phone_verified_at IS NOT NULL", Integer.class));
    }

    @Test
    void v18PreservesExistingMembersAndCatalog() {
        flyway("17").migrate();
        db.update("INSERT INTO MEMBER(email,name) VALUES('legacy@example.invalid','기존 회원')");
        var members = db.queryForList("SELECT no,email,name,status FROM MEMBER ORDER BY no");
        var counts = CATALOG.stream().collect(Collectors.toMap(table -> table, this::count));

        assertEquals(1, flyway("18").migrate().migrationsExecuted);
        flyway("18").validate();
        assertEquals(members, db.queryForList("SELECT no,email,name,status FROM MEMBER ORDER BY no"));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM MEMBER WHERE demo_expires_at_epoch IS NOT NULL", Integer.class));
        assertEquals(10_337L, counts.get("SAKE"));
        assertEquals(counts, CATALOG.stream().collect(Collectors.toMap(table -> table, this::count)));
    }

    @Test
    void v19KeepsLegacyMembershipAndCreditData() {
        flyway("18").migrate();
        db.update("INSERT INTO MEMBER(email,name) VALUES('v19-legacy@example.invalid','기존 회원')");
        var member = db.queryForObject("SELECT no FROM MEMBER WHERE email='v19-legacy@example.invalid'", Long.class);
        db.update("INSERT INTO CREDIT_ACCOUNT(member_no,balance) VALUES(?,7)", member);
        db.update("""
                INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch)
                VALUES(?,'INITIAL','GRANT',10,10,100)
                """, member);
        var ledger = db.queryForList("SELECT * FROM CREDIT_LEDGER WHERE member_no=?", member);

        assertEquals(1, flyway("19").migrate().migrationsExecuted);
        flyway("19").validate();
        assertFalse(db.queryForObject("SELECT onboarding_signup FROM MEMBER WHERE no=?", Boolean.class, member));
        assertEquals(7L, db.queryForObject("SELECT balance FROM CREDIT_ACCOUNT WHERE member_no=?", Long.class, member));
        assertEquals(ledger, db.queryForList("SELECT * FROM CREDIT_LEDGER WHERE member_no=?", member));
    }

    @Test
    void v22PreservesCreditBaselineAndAttributesOnlyLegacyReservationsWithDebitEvidence() {
        flyway("21").migrate();
        db.update("""
                INSERT INTO MEMBER(email,name,onboarding_signup) VALUES
                    ('v22-legacy@example.invalid','기존 회원',FALSE),
                    ('v22-zero@example.invalid','기존 소진',FALSE),
                    ('v22-onboard@example.invalid','신규 대기',TRUE),
                    ('v22-demo@example.invalid','체험',FALSE)
                """);
        Long legacy = db.queryForObject("SELECT no FROM MEMBER WHERE email='v22-legacy@example.invalid'", Long.class);
        Long zero = db.queryForObject("SELECT no FROM MEMBER WHERE email='v22-zero@example.invalid'", Long.class);
        Long onboarding = db.queryForObject("SELECT no FROM MEMBER WHERE email='v22-onboard@example.invalid'", Long.class);
        Long demo = db.queryForObject("SELECT no FROM MEMBER WHERE email='v22-demo@example.invalid'", Long.class);
        db.update("UPDATE MEMBER SET demo_expires_at_epoch=9999999999 WHERE no=?", demo);
        db.update("INSERT INTO CREDIT_ACCOUNT VALUES (?,7),(?,0),(?,0)", legacy, zero, onboarding);
        db.update("INSERT INTO MEMBER_ONBOARDING(member_no,stage) VALUES (?,'EXPERIENCE')", onboarding);
        db.update("INSERT INTO SOCIAL_ACCOUNT(member_no,provider,provider_user_id) VALUES (?,'NAVER','SyntheticV22')", legacy);

        String reserved = java.util.UUID.randomUUID().toString();
        String completed = java.util.UUID.randomUUID().toString();
        String demoRequest = java.util.UUID.randomUUID().toString();
        for (var entry : java.util.Map.of(reserved, legacy, completed, legacy, demoRequest, demo).entrySet()) {
            boolean done = completed.equals(entry.getKey());
            db.update("""
                    INSERT INTO RECOMMEND_REQUEST(id,member_no,idempotency_key,payload_hash,kind,status,result_snapshot,created_at_epoch)
                    VALUES (?,?,?,REPEAT('a',64),'SAKE',?,?,100)
                    """, entry.getKey(), entry.getValue(), entry.getKey(), done ? "COMPLETED" : "RESERVED", done ? "{}" : null);
        }
        db.update("""
                INSERT INTO CREDIT_LEDGER(member_no,reference_id,kind,delta,balance_after,created_at_epoch)
                VALUES (?,'INITIAL','GRANT',10,10,80),(?,'INITIAL','GRANT',10,10,80),(?,?,'RESERVE',-1,7,100)
                """, legacy, zero, legacy, reserved);
        String ledgerProjection = "SELECT id,member_no,reference_id,kind,delta,balance_after,created_at_epoch FROM CREDIT_LEDGER ORDER BY id";
        var ledger = db.queryForList(ledgerProjection);
        var membership = db.queryForList("SELECT * FROM MEMBER ORDER BY no");
        var socials = db.queryForList("SELECT * FROM SOCIAL_ACCOUNT ORDER BY member_no,provider");
        var requests = db.queryForList("SELECT id,member_no,status,result_snapshot FROM RECOMMEND_REQUEST ORDER BY id");

        assertEquals(1, flyway("22").migrate().migrationsExecuted);
        assertEquals(0, flyway("22").migrate().migrationsExecuted);
        assertEquals(ledger, db.queryForList(ledgerProjection));
        assertEquals(membership, db.queryForList("SELECT * FROM MEMBER ORDER BY no"));
        assertEquals(socials, db.queryForList("SELECT * FROM SOCIAL_ACCOUNT ORDER BY member_no,provider"));
        assertEquals(requests, db.queryForList("SELECT id,member_no,status,result_snapshot FROM RECOMMEND_REQUEST ORDER BY id"));
        assertEquals(8L, db.queryForObject("SELECT issued_amount FROM CREDIT_GRANT WHERE member_no=?", Long.class, legacy));
        assertEquals(7L, db.queryForObject("SELECT baseline_balance FROM CREDIT_RECONCILIATION WHERE member_no=?", Long.class, legacy));
        assertEquals(7L, db.queryForObject("SELECT remaining FROM CREDIT_GRANT WHERE member_no=?", Long.class, legacy));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM CREDIT_GRANT WHERE remaining=0 AND expires_at_epoch IS NULL AND NOT daily_limited", Integer.class));
        assertNotNull(db.queryForObject("SELECT credit_grant_id FROM RECOMMEND_REQUEST WHERE id=?", Long.class, reserved));
        assertNull(db.queryForObject("SELECT credit_grant_id FROM RECOMMEND_REQUEST WHERE id=?", Long.class, demoRequest));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM CREDIT_DAILY_USAGE", Integer.class));
    }

    private Flyway flyway(String target) {
        return Flyway.configure().dataSource(ds).cleanDisabled(false).target(target).load();
    }
}
