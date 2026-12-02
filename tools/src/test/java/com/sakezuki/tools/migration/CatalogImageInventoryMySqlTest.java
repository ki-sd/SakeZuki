package com.sakezuki.tools.migration;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.sakezuki.tools.migration.CatalogImageInventory.*;
import static com.sakezuki.tools.migration.CatalogImagePlan.Disposition.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
class CatalogImageInventoryMySqlTest {
    @Test
    void operatingPlannerReadsOnlyTheApprovedInventoryAndChecksOwner() throws Exception {
        long owner;
        try (var db = open(); var query = db.createStatement();
             var rows = query.executeQuery("SELECT no FROM MEMBER WHERE status='ACTIVE' ORDER BY no LIMIT 1")) {
            assertTrue(rows.next());
            owner = rows.getLong(1);
        }
        try (var planner = DriverManager.getConnection(System.getenv("AUTH_TEST_JDBC_URL"),
                "catalog_it_image_planner", System.getenv("AUTH_TEST_IMAGE_PLANNER_PASSWORD"))) {
            planner.setReadOnly(true);
            var status = CatalogImageDryRun.operatingPreflight(planner, owner);
            assertTrue(((Integer) status.get("items")) >= 10337);
            assertTrue(((Integer) status.get("legacy")) >= 4037);
            assertTrue(((Integer) status.get("flyway")) >= 16);
            assertFalse(CatalogImageInventory.read(planner).isEmpty());
            assertThrows(IllegalArgumentException.class,
                    () -> CatalogImageDryRun.operatingPreflight(planner, Long.MAX_VALUE));
            try (var forbidden = planner.createStatement()) {
                assertThrows(SQLException.class, () -> forbidden.executeQuery("SELECT password FROM MEMBER"));
            }
        }
    }

    @Test
    void readOnlyInventoryMatchesMigratedCatalogAndLeavesTablesUnchanged() throws Exception {
        try (var observer = open()) {
            assertThrows(IllegalArgumentException.class, () -> CatalogImageInventory.read(observer));
            long total = count(observer, "SELECT COUNT(*) FROM SAKE");
            long legacy = count(observer, "SELECT COUNT(*) FROM SAKE WHERE NULLIF(TRIM(image_url),'') IS NOT NULL");
            assertTrue(total >= 10_337);
            assertTrue(legacy >= 4_037);
            observer.setReadOnly(true);
            var before = CatalogImageInventory.read(observer);
            var plan = CatalogImagePlan.create(before, null, new CatalogImagePlan.Reviews(List.of(), List.of()),
                    UUID.randomUUID(), Instant.now()).plan();
            assertEquals(total, plan.summary().total());
            assertEquals(legacy, plan.summary().withLegacyUrl());
            assertEquals(total - legacy, plan.summary().withoutLegacyUrl());
            assertFalse(plan.summary().dispositions().containsKey(CANDIDATE_FOR_EXECUTION_REVIEW));
            assertEquals(before, CatalogImageInventory.read(observer));
        }
    }

    @Test
    void mapsRealV10ViewRightsAndRecordedObjectFailuresAndProtectsHistory() throws Exception {
        try (var writer = open(); var readOnly = open()) {
            readOnly.setReadOnly(true);
            long no = CatalogImageInventory.read(readOnly).stream()
                    .filter(row -> row.sourceRow() != null && row.managedLinks() == 0).findFirst().orElseThrow().no();
            String asset = UUID.randomUUID().toString();
            String hash = "a".repeat(64);
            long object;
            long grant;
            writer.setAutoCommit(false);
            try {
                update(writer, """
                        INSERT INTO IMAGE_ASSET(id,source_type,evidence_ref,original_mime,original_bytes,original_width,
                          original_height,original_sha256,transformed_mime,transformed_bytes,transformed_width,
                          transformed_height,transformed_sha256,transform_version)
                        VALUES (?,'USER_SUBMISSION','fixture','image/png',128,8,8,?,'image/png',128,8,8,?,'image-v1')
                        """, asset, hash, hash);
                update(writer, """
                        INSERT INTO IMAGE_OBJECT(asset_id,storage_area,object_key,object_version,stored_bytes,stored_sha256,
                          storage_state,verified_at)
                        VALUES (?,'DELIVERY',?,'image-v1',128,?,'VERIFIED',UTC_TIMESTAMP(6))
                        """, asset, "asset/" + asset + "/image-v1/" + hash + ".png", hash);
                object = count(writer, "SELECT LAST_INSERT_ID()");
                update(writer, """
                        INSERT INTO IMAGE_RIGHTS_EVENT(asset_id,decision,scope,evidence_ref,decided_by,valid_from,valid_until)
                        VALUES (?,'GRANTED','PUBLIC_WEB','fixture','fixture',UTC_TIMESTAMP(6)-INTERVAL 1 DAY,
                          UTC_TIMESTAMP(6)+INTERVAL 1 DAY)
                        """, asset);
                grant = count(writer, "SELECT LAST_INSERT_ID()");
                update(writer, "INSERT INTO SAKE_IMAGE(sake_no,asset_id,object_id,rights_event_id,is_primary) VALUES(?,?,?,?,TRUE)",
                        no, asset, object, grant);
                writer.commit();

                var healthy = item(readOnly, no);
                assertEquals(PROTECT_UGC_IMAGE, healthy.disposition());
                assertEquals(CurrentRights.AUTHORIZED, healthy.catalog().primaryRights());
                assertTrue(healthy.catalog().publicMetadataEligible());
                assertEquals(ManagedObject.BYTES_UNCHECKED, healthy.catalog().managedObject());
                for (String failure : List.of("object_missing", "integrity_or_payload_invalid")) {
                    update(writer, """
                            UPDATE IMAGE_OBJECT SET storage_state='RETRYABLE_FAILURE', failure_code=?, verified_at=NULL,
                            stored_bytes=NULL, stored_sha256=NULL WHERE id=?
                            """, failure, object);
                    writer.commit();
                    var failed = item(readOnly, no);
                    assertFalse(failed.catalog().publicMetadataEligible());
                    assertEquals(failure.equals("object_missing") ? ManagedObject.REPORTED_MISSING : ManagedObject.REPORTED_DAMAGED,
                            failed.catalog().managedObject());
                    assertEquals(PROTECT_UGC_IMAGE, failed.disposition());
                }

                update(writer, """
                        INSERT INTO IMAGE_RIGHTS_EVENT(asset_id,decision,scope,evidence_ref,decided_by)
                        VALUES (?,'REVOKED','PUBLIC_WEB','fixture','fixture')
                        """, asset);
                writer.commit();
                var revoked = item(readOnly, no);
                assertEquals(CurrentRights.REVOKED, revoked.catalog().primaryRights());
                assertNotEquals(revoked.catalog().linkedRightsEvent(), revoked.catalog().latestRightsEvent());

                update(writer, "UPDATE SAKE_IMAGE SET withdrawn_at=UTC_TIMESTAMP(6) WHERE asset_id=?", asset);
                writer.commit();
                var withdrawn = item(readOnly, no);
                assertEquals(PROTECT_MANAGED_HISTORY, withdrawn.disposition());
                assertEquals(1, withdrawn.catalog().primaryHistory());
                assertFalse(withdrawn.catalog().publicMetadataEligible());
            } finally {
                writer.rollback();
                update(writer, "DELETE FROM SAKE_IMAGE WHERE asset_id=?", asset);
                update(writer, "DELETE FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?", asset);
                update(writer, "DELETE FROM IMAGE_OBJECT WHERE asset_id=?", asset);
                update(writer, "DELETE FROM IMAGE_ASSET WHERE id=?", asset);
                writer.commit();
            }
        }
    }

    private static CatalogImagePlan.Item item(Connection db, long no) throws Exception {
        var row = CatalogImageInventory.read(db).stream().filter(value -> value.no() == no).findFirst().orElseThrow();
        return CatalogImagePlan.create(List.of(row), null, new CatalogImagePlan.Reviews(List.of(), List.of()),
                UUID.randomUUID(), Instant.now()).plan().items().getFirst();
    }

    private static Connection open() throws SQLException {
        String url = System.getenv("AUTH_TEST_JDBC_URL");
        assertNotNull(url);
        assertTrue(url.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?"));
        return DriverManager.getConnection(url, System.getenv("AUTH_TEST_DB_USER"), System.getenv("AUTH_TEST_DB_PASSWORD"));
    }

    private static void update(Connection db, String sql, Object... values) throws SQLException {
        try (var statement = db.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            statement.executeUpdate();
        }
    }

    private static long count(Connection db, String sql) throws SQLException {
        try (var statement = db.createStatement(); var result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getLong(1);
        }
    }
}
