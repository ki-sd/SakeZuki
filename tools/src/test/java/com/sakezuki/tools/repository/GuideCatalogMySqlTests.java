package com.sakezuki.tools.repository;

import com.sakezuki.catalog.CatalogName;
import com.sakezuki.tools.model.BrandData;
import com.sakezuki.tools.model.BreweryData;
import com.sakezuki.tools.model.SakeData;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
class GuideCatalogMySqlTests {
    private static final long GUIDE_ID = 7_000_000_001L;

    @Test
    void preflightRejectsRealIndexAndKeyDrift() throws Exception {
        try (var db = connect(); var guide = role("guide")) {
            GuideWritePreflight.verify(guide);
            String drop = "ALTER TABLE SAKE_SOURCE DROP INDEX uq_sake_source_external";
            String restore = "ALTER TABLE SAKE_SOURCE ADD UNIQUE INDEX uq_sake_source_external(source_system,external_key)";
            execute(db, "ALTER TABLE SAKE_SOURCE ALTER INDEX uq_sake_source_external INVISIBLE");
            try {
                assertThrows(SQLException.class, () -> GuideWritePreflight.verify(guide));
            } finally {
                execute(db, "ALTER TABLE SAKE_SOURCE ALTER INDEX uq_sake_source_external VISIBLE");
            }
            for (String definition : List.of("", "UNIQUE INDEX uq_sake_source_external(source_system,sake_no)",
                    "UNIQUE INDEX uq_sake_source_external(external_key,source_system)",
                    "INDEX uq_sake_source_external(source_system,external_key)",
                    "UNIQUE INDEX uq_sake_source_external(source_system,external_key(64))")) {
                execute(db, drop + (definition.isEmpty() ? "" : ", ADD " + definition));
                try {
                    assertThrows(SQLException.class, () -> GuideWritePreflight.verify(guide), definition);
                } finally {
                    execute(db, definition.isEmpty() ? restore : drop + ", ADD UNIQUE INDEX uq_sake_source_external(source_system,external_key)");
                }
            }
            String legacy = "ALTER TABLE BRAND_SOURCE MODIFY legacy_key VARCHAR(255) COLLATE utf8mb4_0900_ai_ci GENERATED ALWAYS AS (%s) VIRTUAL";
            execute(db, legacy.formatted("LOWER(external_key)"));
            try {
                assertThrows(SQLException.class, () -> GuideWritePreflight.verify(guide));
            } finally {
                execute(db, legacy.formatted("external_key"));
            }
            db.setAutoCommit(false);
            try {
                execute(db, "UPDATE flyway_schema_history SET success=0 WHERE version='14'");
                assertThrows(SQLException.class, () -> GuideWritePreflight.verify(db));
                db.rollback();
                execute(db, "UPDATE flyway_schema_history SET version='999' WHERE version='28'");
                assertThrows(SQLException.class, () -> GuideWritePreflight.verify(db));
                db.rollback();
                execute(db, "DELETE FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1");
                assertThrows(SQLException.class, () -> GuideWritePreflight.verify(db));
            } finally {
                db.rollback();
                db.setAutoCommit(true);
            }
            GuideWritePreflight.verify(guide);
        }
    }

    @Test
    void existingAndNewSakeBothCheckBrandBeforeAnyNameShortcut() throws Exception {
        try (var db = connect()) {
            db.setAutoCommit(false);
            try {
                long brand = scalar(db, "SELECT MIN(no) FROM BRAND");
                long brewery = scalar(db, "SELECT brewery_no FROM BRAND WHERE no=" + brand);
                long other = scalar(db, "SELECT MIN(no) FROM BREWERY WHERE no<>" + brewery);
                var repository = new SakeRepository(db);
                var damaged = SakeData.builder().sourceId(GUIDE_ID+940).nameJa("Damaged Brand Sake").build();
                long record = repository.save(damaged,brewery,brand);
                execute(db,"UPDATE SAKE SET brewery_no="+other+" WHERE no="+record);
                assertEquals("BRAND_BREWERY_MISMATCH",assertThrows(GuideReviewRequired.class,
                        () -> repository.save(damaged,other,brand)).finding().reason());
                var fresh = SakeData.builder().sourceId(GUIDE_ID+941).nameJa("Fresh Wrong Brand Sake").build();
                assertEquals("BRAND_BREWERY_MISMATCH",assertThrows(GuideReviewRequired.class,
                        () -> repository.save(fresh,other,brand)).finding().reason());
                long brandless = repository.save(fresh,other,null);
                fresh.setRice("Fixture rice");
                assertEquals(brandless,repository.save(fresh,other,null));
                assertEquals(1,scalar(db,"SELECT COUNT(*) FROM SAKE WHERE no="+brandless+" AND brand_no IS NULL AND rice='Fixture rice'"));
            } finally {
                db.rollback();
            }
        }
    }

    @Test
    void exactHistoricalHomonymsSurviveButRenamesCannotJoinOtherIdentities() throws Exception {
        try (var db = connect()) {
            db.setAutoCommit(false);
            try {
                long brewery = scalar(db,"SELECT MIN(no) FROM BREWERY");
                long other = scalar(db,"SELECT MIN(no) FROM BREWERY WHERE no<>"+brewery);
                var repo = new SakeRepository(db);
                var existing = SakeData.builder().sourceId(GUIDE_ID+950).nameJa("Historical Sake").build();
                long no = repo.save(existing,brewery,null);
                execute(db,"INSERT INTO SAKE(source_id,brewery_no,name_ja) VALUES(7000000952,"+brewery+",'Historical Sake')");
                long historical = scalar(db,"SELECT LAST_INSERT_ID()");
                var historicalDraft = SakeData.builder().sourceId(7000000952L).nameJa("Historical Sake").build();
                assertEquals(historical,repo.save(historicalDraft,brewery,null));
                assertEquals(no,repo.save(existing,brewery,null));
                assertEquals(1,scalar(db,"SELECT COUNT(*) FROM SAKE_SOURCE WHERE sake_no="+historical+" AND external_key='7000000952'"));

                var different = SakeData.builder().sourceId(GUIDE_ID+956).nameJa("Different Guide Sake").build();
                long differentNo = repo.save(different,brewery,null);
                different.setNameJa("Historical Sake");
                var multiple = assertThrows(GuideReviewRequired.class, () -> repo.save(different,brewery,null)).finding();
                assertEquals("AMBIGUOUS_NAME",multiple.reason());
                assertEquals(List.of(no,historical),multiple.candidateNos());
                assertEquals(1,scalar(db,"SELECT COUNT(*) FROM SAKE WHERE no="+differentNo+" AND name_ja='Different Guide Sake'"));

                execute(db,"INSERT INTO SAKE(brewery_no,name_ja) VALUES("+brewery+",'Approved User Sake')");
                long approved = scalar(db,"SELECT LAST_INSERT_ID()");
                execute(db,"INSERT INTO SAKE_SOURCE(sake_no,source_system) VALUES("+approved+",'USER_SUBMISSION')");
                different.setNameJa("Approved User Sake");
                assertEquals(List.of(approved),assertThrows(GuideReviewRequired.class,
                        () -> repo.save(different,brewery,null)).finding().candidateNos());

                for (String rename : List.of("Ｈistorical Sake","Historicál Sake")) {
                    existing.setNameJa(rename);
                    assertEquals(List.of(historical),assertThrows(GuideReviewRequired.class,
                            () -> repo.save(existing,brewery,null)).finding().candidateNos());
                }
                execute(db,"INSERT INTO SAKE(brewery_no,name_ja) VALUES("+brewery+",'Keyless Collision')");
                long keyless = scalar(db,"SELECT LAST_INSERT_ID()");
                existing.setNameJa("Keyless Collision");
                assertEquals(List.of(keyless),assertThrows(GuideReviewRequired.class,
                        () -> repo.save(existing,brewery,null)).finding().candidateNos());

                existing.setNameJa("Revised Unique Sake");
                assertEquals(no,repo.save(existing,brewery,null));
                existing.setNameJa("Ｒevised Unique Sake");
                assertEquals(no,repo.save(existing,brewery,null)); // only its own row matches
                var distinct = SakeData.builder().sourceId(GUIDE_ID+953).nameJa(existing.getNameJa()).build();
                assertNotEquals(no,repo.save(distinct,other,null));

                execute(db,"INSERT INTO SAKE_SOURCE(sake_no,source_system) VALUES("+keyless+",'ADMIN')");
                execute(db,"UPDATE SAKE SET source_id=7000000955 WHERE no="+keyless);
                var protectedDraft = SakeData.builder().sourceId(7000000955L).nameJa("Keyless Collision").build();
                assertEquals("EXTERNAL_KEY_PROTECTED_OWNER",assertThrows(GuideReviewRequired.class,
                        () -> repo.save(protectedDraft,brewery,null)).finding().reason());
                assertEquals(0,scalar(db,"SELECT COUNT(*) FROM SAKE_SOURCE WHERE sake_no="+keyless+" AND source_system='SAKE_GUIDE'"));
            } finally {
                db.rollback();
            }
        }
    }

    @Test
    void competingRenamesReadTheWinningNameAfterV9Wait() throws Exception {
        try (var first = connect(); var second = connect(); var observer = connect();
             var executor = Executors.newSingleThreadExecutor()) {
            long brewery = scalar(first, "SELECT MIN(no) FROM BREWERY");
            var a = SakeData.builder().sourceId(GUIDE_ID+960).nameJa("Concurrent Rename First").build();
            var b = SakeData.builder().sourceId(GUIDE_ID+961).nameJa("Concurrent Rename Second").build();
            long aNo = new SakeRepository(first).save(a,brewery,null);
            long bNo = new SakeRepository(second).save(b,brewery,null);
            try {
                first.setAutoCommit(false);
                second.setAutoCommit(false);
                assertEquals(0,scalar(second,"SELECT COUNT(*) FROM SAKE WHERE name_ja='Concurrent Rename Target'"));
                a.setNameJa("Concurrent Rename Target");
                b.setNameJa(a.getNameJa());
                assertEquals(aNo,new SakeRepository(first).save(a,brewery,null));

                var entered = new CountDownLatch(1);
                var loser = executor.submit(() -> {
                    entered.countDown();
                    return assertThrows(GuideReviewRequired.class, () -> new SakeRepository(second).save(b,brewery,null));
                });
                try {
                    assertTrue(entered.await(5,TimeUnit.SECONDS));
                    assertThrows(java.util.concurrent.TimeoutException.class, () -> loser.get(150,TimeUnit.MILLISECONDS));
                    first.commit();
                } finally {
                    first.rollback();
                }
                var finding = loser.get(10,TimeUnit.SECONDS).finding();
                assertEquals("NAME_COLLISION",finding.reason());
                assertEquals(List.of(aNo),finding.candidateNos());
                assertEquals(1,scalar(observer,"SELECT COUNT(*) FROM SAKE WHERE name_ja='Concurrent Rename Target'"));
                assertEquals(1,scalar(observer,"SELECT COUNT(*) FROM SAKE WHERE no="+bNo+" AND name_ja='Concurrent Rename Second'"));
                assertEquals(2,scalar(observer,"SELECT COUNT(*) FROM SAKE_SOURCE WHERE sake_no IN ("+aNo+","+bNo+")"));
            } finally {
                first.rollback();
                second.rollback();
                execute(observer,"DELETE FROM SAKE_SOURCE WHERE sake_no IN ("+aNo+","+bNo+")");
                execute(observer,"DELETE FROM SAKE WHERE no IN ("+aNo+","+bNo+")");
            }
        }
    }

    @Test
    void restrictedRolesAllowOnlyTheirIntendedWork() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> GuideWritePreflight.requireMode(new String[0]));
        assertThrows(IllegalArgumentException.class, () -> GuideWritePreflight.requireMode(new String[]{"--read-only"}));
        assertDoesNotThrow(() -> GuideWritePreflight.requireMode(new String[]{"--write-guide-v1"}));
        try (var reader = role("reader"); var guide = role("guide"); var backend = role("backend")) {
            assertTrue(scalar(reader, "SELECT COUNT(*) FROM SAKE") >= 10_337);
            denied(reader, "INSERT INTO BREWERY(name_ja) VALUES('Role fixture')");
            denied(reader, "UPDATE SAKE SET name_ja=name_ja WHERE no=1");
            denied(reader, "DELETE FROM SAKE WHERE no=-1");
            denied(guide, "SELECT no FROM MEMBER LIMIT 1");
            denied(guide, "SELECT * FROM CREDIT_LEDGER LIMIT 1");
            denied(guide, "SELECT * FROM AUTH_REFRESH_TOKEN LIMIT 1");
            denied(guide, "UPDATE SUBMISSION_APPROVAL SET reason='denied' WHERE sake_no=-1");
            denied(guide, "DELETE FROM CATALOG_SUBMISSION WHERE version=-1");
            denied(backend, "CREATE TABLE fixture_backend_ddl(id INT)");
            denied(guide, "CREATE TABLE fixture_guide_ddl(id INT)");
            assertEquals(0,scalar(backend,"SELECT COUNT(*) FROM sakezuki_roles_it.IMAGE_CURRENT_PUBLIC_GRANT"));
            assertEquals(0,scalar(backend,"SELECT COUNT(*) FROM sakezuki_roles_it.UGC_VERIFIED_STAGING"));

            GuideWritePreflight.verify(guide);
            assertThrows(SQLException.class, () -> GuideWritePreflight.verify(reader));
            guide.setAutoCommit(false);
            try {
                long brewery = new BreweryRepository(guide).save(BreweryData.builder()
                        .sourceId("RoleFixtureBrewery").nameJa("Role Fixture Brewery").build());
                long brand = new BrandRepository(guide).save(BrandData.builder()
                        .sourceId("RoleFixtureBrand").nameJa("Role Fixture Brand").build(), brewery);
                long sake = new SakeRepository(guide).save(SakeData.builder()
                        .sourceId(GUIDE_ID + 900).nameJa("Role Fixture Sake").build(), brewery, brand);
                assertEquals(sake, scalar(guide, "SELECT sake_no FROM SAKE_SOURCE WHERE external_key='7000000901'"));
            } finally {
                guide.rollback();
            }
        }
        var locked = assertThrows(SQLException.class, () -> {
            try (var ignored = role("legacy")) {
                fail("Locked legacy account connected");
            }
        });
        assertEquals(3118, locked.getErrorCode());
        var migratorLocked = assertThrows(SQLException.class, () -> {
            try (var ignored = role("migrator")) {
                fail("Locked view definer connected");
            }
        });
        assertEquals(3118, migratorLocked.getErrorCode());
    }

    @Test
    void reviewReportsNormalizedBreweryCollatedBrandAndAmbiguousSakeWithoutWrites() throws Exception {
        try (var db = connect()) {
            db.setAutoCommit(false);
            try {
                execute(db, "INSERT INTO BREWERY(name_ja) VALUES('逆順 ＡＢＣ　蔵')");
                long brewery = scalar(db, "SELECT LAST_INSERT_ID()");
                execute(db, "INSERT INTO BREWERY_SOURCE(brewery_no,source_system) VALUES("+brewery+",'USER_SUBMISSION')");
                var b = assertThrows(GuideReviewRequired.class, () -> new BreweryRepository(db).save(
                        BreweryData.builder().sourceId("ReverseBreweryFixture").nameJa("逆順 abc 蔵").build())).finding();
                assertEquals("NAME_COLLISION", b.reason());
                assertEquals("REVIEW_REQUIRED", b.result());
                assertEquals("SAKE_GUIDE", b.sourceSystem());
                assertEquals(CatalogName.VERSION, b.policy());
                assertEquals(List.of(brewery), b.candidateNos());

                execute(db, "INSERT INTO BRAND(brewery_no,name_ja) VALUES("+brewery+",'Reverse Café')");
                long brand = scalar(db, "SELECT LAST_INSERT_ID()");
                execute(db, "INSERT INTO BRAND_SOURCE(brand_no,source_system) VALUES("+brand+",'USER_SUBMISSION')");
                var r = assertThrows(GuideReviewRequired.class, () -> new BrandRepository(db).save(
                        BrandData.builder().sourceId("ReverseBrandFixture").nameJa("Reverse Cafe").build(), brewery)).finding();
                assertEquals("NAME_COLLISION", r.reason());
                assertEquals(List.of(brand), r.candidateNos());
                assertEquals(brewery, r.breweryNo());

                execute(db, "INSERT INTO SAKE(brewery_no,name_ja) VALUES("+brewery+",'逆順 酒'),("+brewery+",'逆順　酒')");
                long first = scalar(db, "SELECT LAST_INSERT_ID()");
                execute(db, "INSERT INTO SAKE_SOURCE(sake_no,source_system) VALUES("+first+",'USER_SUBMISSION')");
                var s = assertThrows(GuideReviewRequired.class, () -> new SakeRepository(db).save(
                        SakeData.builder().sourceId(GUIDE_ID+910).nameJa("逆順 酒").build(), brewery, brand)).finding();
                assertEquals("AMBIGUOUS_NAME", s.reason());
                assertEquals(List.of(first, first+1), s.candidateNos());
                assertEquals(brand, s.brandNo());
                assertEquals(0, scalar(db, "SELECT COUNT(*) FROM SAKE WHERE source_id=7000000911"));
                assertEquals(0, scalar(db, "SELECT COUNT(*) FROM BRAND WHERE source_id='ReverseBrandFixture'"));
                assertEquals(0, scalar(db, "SELECT COUNT(*) FROM BREWERY WHERE source_id='ReverseBreweryFixture'"));
            } finally {
                db.rollback();
            }
        }
    }

    @Test
    void guideUsesCurrentCatalogAfterConcurrentSubmissionCommitUnderV9() throws Exception {
        try (var approving = connect(); var guide = connect(); var observer = connect();
             var executor = Executors.newSingleThreadExecutor()) {
            long brewery = scalar(approving, "SELECT MIN(no) FROM BREWERY");
            long brand = scalar(approving, "SELECT MIN(no) FROM BRAND WHERE brewery_no="+brewery);
            approving.setAutoCommit(false);
            guide.setAutoCommit(false);
            long sake = 0;
            try {
                assertEquals(0, scalar(guide, "SELECT COUNT(*) FROM SAKE WHERE name_ja='Reverse Racing Sake'"));
                scalar(approving, "SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1 FOR UPDATE");
                execute(approving, "INSERT INTO SAKE(brewery_no,name_ja) VALUES("+brewery+",'Reverse Racing Sake')");
                sake = scalar(approving, "SELECT LAST_INSERT_ID()");
                execute(approving, "INSERT INTO SAKE_SOURCE(sake_no,source_system) VALUES("+sake+",'USER_SUBMISSION')");
                var started = new CountDownLatch(1);
                var result = executor.submit(() -> {
                    started.countDown();
                    return assertThrows(GuideReviewRequired.class, () -> new SakeRepository(guide).save(
                            SakeData.builder().sourceId(GUIDE_ID+920).nameJa(" Reverse Racing Sake ").build(), brewery, brand));
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertThrows(java.util.concurrent.TimeoutException.class, () -> result.get(150, TimeUnit.MILLISECONDS));
                approving.commit();
                assertEquals(List.of(sake), result.get(10, TimeUnit.SECONDS).finding().candidateNos());
                assertEquals(0, scalar(observer, "SELECT COUNT(*) FROM SAKE WHERE source_id=7000000921"));
                assertEquals(1, scalar(observer, "SELECT COUNT(*) FROM SAKE_SOURCE WHERE sake_no="+sake+" AND source_system='USER_SUBMISSION'"));
            } finally {
                approving.rollback();
                guide.rollback();
                if (sake != 0) {
                    execute(observer, "DELETE FROM SAKE_SOURCE WHERE sake_no="+sake);
                    execute(observer, "DELETE FROM SAKE WHERE no="+sake);
                }
            }
        }
    }

    @Test
    void sakeNameConflictRollsBackNewParentAndKeepsSubmissionSource() throws Exception {
        try (var fixture = connect()) {
            long brewery = scalar(fixture,"SELECT MIN(no) FROM BREWERY");
            execute(fixture,"INSERT INTO SAKE(brewery_no,name_ja) VALUES("+brewery+",'Rollback Reverse Sake')");
            long sake = scalar(fixture,"SELECT LAST_INSERT_ID()");
            try {
                execute(fixture,"INSERT INTO SAKE_SOURCE(sake_no,source_system) VALUES("+sake+",'USER_SUBMISSION')");
                var rejected = assertThrows(GuideReviewRequired.class, () ->
                        CatalogTransaction.run(GuideCatalogMySqlTests::connect, db -> {
                            long brand = new BrandRepository(db).save(BrandData.builder()
                                    .sourceId("ReverseRollbackBrand").nameJa("Rollback Reverse Brand").build(),brewery);
                            new SakeRepository(db).save(SakeData.builder().sourceId(GUIDE_ID+930)
                                    .nameJa("Rollback Reverse Sake").build(),brewery,brand);
                        }, attempt -> fail("Permanent conflict retried")));
                assertEquals(List.of(sake),rejected.finding().candidateNos());
                assertEquals(0,scalar(fixture,"SELECT COUNT(*) FROM BRAND WHERE source_id='ReverseRollbackBrand'"));
                assertEquals(0,scalar(fixture,"SELECT COUNT(*) FROM BRAND_SOURCE WHERE external_key='ReverseRollbackBrand'"));
                assertEquals(0,scalar(fixture,"SELECT COUNT(*) FROM SAKE WHERE source_id=7000000931"));
                assertEquals(1,scalar(fixture,"SELECT COUNT(*) FROM SAKE_SOURCE WHERE sake_no="+sake+" AND source_system='USER_SUBMISSION'"));
            } finally {
                execute(fixture,"DELETE FROM SAKE_SOURCE WHERE sake_no="+sake);
                execute(fixture,"DELETE FROM SAKE WHERE no="+sake);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints={128,512,2048})
    void measuresGuideWritesUnderV9WithConcentratedCatalog(int size) throws Exception {
        try (var db = connect()) {
            long universe = scalar(db, "SELECT COUNT(*) FROM BREWERY");
            execute(db, "INSERT INTO BREWERY(name_ja) VALUES('Scoped Performance Brewery')");
            long brewery = scalar(db, "SELECT LAST_INSERT_ID()");
            long key = GUIDE_ID + 980;
            var repo = new SakeRepository(db);
            try {
                execute(db, """
                        INSERT INTO SAKE(brewery_no,name_ja)
                        SELECT %d, CONCAT('Scoped Performance Sake ',no) FROM SAKE ORDER BY no LIMIT %d
                        """.formatted(brewery,size-1));
                var current = SakeData.builder().sourceId(key).nameJa("Performance Exact").build();
                long owner = repo.save(current,brewery,null);
                String collision = "Scoped Performance Sake 1";

                try (var explain = db.prepareStatement("EXPLAIN ANALYZE "+GuideCatalogSource.SAKE.candidateSql())) {
                    explain.setString(1,collision);
                    explain.setLong(2,brewery);
                    try (var rows = explain.executeQuery()) {
                        assertTrue(rows.next());
                        String plan = rows.getString(1);
                        assertTrue(plan.contains("rows="+size) && plan.contains("Index lookup"),plan);
                        System.out.println("Guide collision plan ("+size+" / breweries "+universe+"): "+plan);
                    }
                }

                for (String mode : List.of("exact","insert","rename","conflict")) {
                    var samples = new java.util.ArrayList<Long>();
                    long sourceId = mode.equals("insert") ? key+1 : key;
                    String name = switch (mode) {
                        case "exact" -> current.getNameJa();
                        case "conflict" -> collision;
                        default -> "Alternative Performance Name";
                    };
                    var draft = SakeData.builder().sourceId(sourceId).nameJa(name).build();
                    for (int sample=0; sample<18; sample++) {
                        db.setAutoCommit(false);
                        try {
                            scalar(db,"SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1 FOR UPDATE");
                            long start = System.nanoTime();
                            if (mode.equals("conflict")) {
                                assertEquals("NAME_COLLISION",assertThrows(GuideReviewRequired.class,
                                        () -> repo.save(draft,brewery,null)).finding().reason());
                            } else if (mode.equals("insert")) {
                                assertNotEquals(owner,repo.save(draft,brewery,null));
                            } else {
                                assertEquals(owner,repo.save(draft,brewery,null));
                            }
                            db.rollback();
                            if (sample>=3) samples.add(System.nanoTime()-start);
                        } finally {
                            db.rollback();
                            db.setAutoCommit(true);
                        }
                    }
                    samples.sort(Long::compare);
                    System.out.printf(java.util.Locale.ROOT,
                            "V9 %d %s (15 samples, includes rollback): median %.3f ms, p95 %.3f ms%n",
                            size,mode,samples.get(7)/1e6,samples.getLast()/1e6);
                }
            } finally {
                execute(db,"DELETE FROM SAKE_SOURCE WHERE sake_no IN (SELECT no FROM SAKE WHERE brewery_no="+brewery+")");
                execute(db,"DELETE FROM SAKE WHERE brewery_no="+brewery);
                execute(db,"DELETE FROM BREWERY WHERE no="+brewery);
            }
        }
    }

    private static Connection role(String name) throws SQLException {
        return DriverManager.getConnection(System.getenv("AUTH_TEST_JDBC_URL"), "catalog_it_"+name,
                System.getenv("AUTH_TEST_CATALOG_"+name.toUpperCase(java.util.Locale.ROOT)+"_PASSWORD"));
    }

    private static void denied(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            assertEquals(1142, assertThrows(SQLException.class, () -> statement.execute(sql)).getErrorCode(), sql);
        }
    }

    @Test
    void recrawlRetainsInternalIdsAndOriginalGuideKeySpelling() throws Exception {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                var breweries = new BreweryRepository(connection);
                var brands = new BrandRepository(connection);
                var sakes = new SakeRepository(connection);
                var brewery = BreweryData.builder().sourceId("CatalogTestBrewery").nameJa("合成蔵").build();
                var brand = BrandData.builder().sourceId("CatalogTestBrand").nameJa("合成銘柄").build();
                var sake = SakeData.builder().sourceId(GUIDE_ID).nameJa("合成酒").build();
                long breweryNo = breweries.save(brewery);
                long brandNo = brands.save(brand, breweryNo);
                long sakeNo = sakes.save(sake, breweryNo, brandNo);

                brewery.setSourceId("catalogtestbrewery");
                brand.setSourceId("catalogtestbrand");
                sake.setNameJa("合成酒更新");
                assertEquals(breweryNo, breweries.save(brewery));
                assertEquals(brandNo, brands.save(brand, breweryNo));
                assertEquals(sakeNo, sakes.save(sake, breweryNo, brandNo));
                assertEquals(1, scalar(connection, "SELECT COUNT(*) FROM BREWERY_SOURCE WHERE external_key='CatalogTestBrewery'"));
                assertEquals(1, scalar(connection, "SELECT COUNT(*) FROM BRAND_SOURCE WHERE external_key='CatalogTestBrand'"));
                assertEquals(1, scalar(connection, "SELECT COUNT(*) FROM SAKE_SOURCE WHERE external_key='7000000001'"));
                assertEquals(1, scalar(connection, "SELECT COUNT(*) FROM SAKE WHERE source_id=7000000001 AND name_ja='合成酒更新'"));
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void existingGuideKeyCannotMoveToAnotherBreweryOrOverwriteApprovalIdentity() throws Exception {
        try (var db = connect()) {
            db.setAutoCommit(false);
            try {
                long first = scalar(db,"SELECT MIN(no) FROM BREWERY");
                long other = scalar(db,"SELECT MIN(no) FROM BREWERY WHERE no<>"+first);
                var brands = new BrandRepository(db);
                var brand = BrandData.builder().sourceId("ReviewRelationsFixture").nameJa("合成関係確認").build();
                long no = brands.save(brand, first);
                var mismatch = assertThrows(GuideReviewRequired.class, () -> brands.save(brand,other)).finding();
                assertEquals("EXTERNAL_KEY_RELATION_MISMATCH", mismatch.reason());
                assertEquals(List.of(no), mismatch.candidateNos());
                assertEquals(first, scalar(db,"SELECT brewery_no FROM BRAND WHERE no="+no));

                try (var statement = db.prepareStatement("UPDATE BRAND SET approval_name_key=? WHERE no=?")) {
                    statement.setBytes(1,CatalogName.key(CatalogName.normalize(brand.getNameJa())));
                    statement.setLong(2,no);
                    assertEquals(1,statement.executeUpdate());
                }
                assertEquals("EXTERNAL_KEY_PROTECTED_OWNER", assertThrows(GuideReviewRequired.class,
                        () -> brands.save(brand,first)).finding().reason());
            } finally {
                db.rollback();
            }
        }
    }

    @Test
    void sourceLessRowsAreExcludedFromGuideImageTranslationAndCleanup() throws Exception {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                execute(connection, "INSERT INTO BREWERY(name_ja) VALUES('UserFixtureBrewery')");
                execute(connection, """
                        INSERT INTO BRAND(brewery_no,name_ja)
                        SELECT no,'UserFixtureBrand' FROM BREWERY WHERE name_ja='UserFixtureBrewery'
                        """);
                execute(connection, """
                        INSERT INTO SAKE(brewery_no,brand_no,name_ja,rice,yeast)
                        SELECT brewery_no,no,'SameNameCatalogFixture','CatalogFixtureRice','CatalogFixtureYeast'
                        FROM BRAND WHERE name_ja='UserFixtureBrand'
                        """);
                long userNo = scalar(connection, "SELECT no FROM SAKE WHERE name_ja='SameNameCatalogFixture'");
                execute(connection, "INSERT INTO SAKE_SOURCE(sake_no, source_system) VALUES(" + userNo + ",'USER_SUBMISSION')");
                long guideBreweryNo = new BreweryRepository(connection).save(
                        BreweryData.builder().sourceId("CatalogTestBrewery").nameJa("GuideFixtureBrewery").build());
                long guideBrandNo = new BrandRepository(connection).save(
                        BrandData.builder().sourceId("CatalogTestBrand").nameJa("GuideFixtureBrand").build(), guideBreweryNo);
                var sakes = new SakeRepository(connection);
                long guideNo = sakes.save(SakeData.builder().sourceId(GUIDE_ID).nameJa("SameNameCatalogFixture")
                        .rice("CatalogFixtureRice").yeast("CatalogFixtureYeast").build(), guideBreweryNo, guideBrandNo);
                var translations = new TranslationRepository(connection);
                assertTrue(sakes.findUncheckedImageSourceIds().contains(GUIDE_ID));
                assertFalse(sakes.findUncheckedImageSourceIds().contains(0L));
                sakes.updateImageUrl(GUIDE_ID, "https://example.invalid/test.png");
                assertFalse(sakes.findUncheckedImageSourceIds().contains(GUIDE_ID));
                assertFalse(translations.findUntranslatedBrands(Integer.MAX_VALUE).stream()
                        .anyMatch(item -> item.getNameJa().equals("UserFixtureBrand")));
                assertTrue(translations.findUntranslatedSakeNames(Integer.MAX_VALUE).stream()
                        .anyMatch(item -> item.getNameJa().equals("SameNameCatalogFixture") && item.getNo() == guideNo));
                translations.updateSakeNameKo("SameNameCatalogFixture", null, "합성");
                translations.updateRiceKo("CatalogFixtureRice", "합성");
                translations.updateYeastKo("CatalogFixtureYeast", "합성");
                translations.replaceRiceValue("CatalogFixtureRice", "GuideRice");
                translations.replaceYeastValue("CatalogFixtureYeast", "GuideYeast");
                assertEquals(1, scalar(connection, """
                        SELECT COUNT(*) FROM SAKE WHERE no=%d AND name_ko IS NULL
                        AND rice_ko IS NULL AND yeast_ko IS NULL AND rice='CatalogFixtureRice'
                        AND yeast='CatalogFixtureYeast' AND image_url IS NULL AND image_checked='N'
                        """.formatted(userNo)));
                assertEquals(1, scalar(connection, """
                        SELECT COUNT(*) FROM SAKE WHERE no=%d AND name_ko='합성'
                        AND rice_ko='합성' AND yeast_ko='합성' AND rice='GuideRice'
                        AND yeast='GuideYeast' AND image_checked='Y'
                        """.formatted(guideNo)));
                long userBrand = scalar(connection, "SELECT no FROM BRAND WHERE name_ja='UserFixtureBrand'");
                translations.updateBrandNameKo(userBrand, "합성");
                assertEquals(1, scalar(connection, "SELECT COUNT(*) FROM BRAND WHERE no=" + userBrand + " AND name_ko IS NULL"));
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void sourceConstraintsAndConflictingDualWriteRejectWrongOwner() throws Exception {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                execute(connection, "INSERT INTO BREWERY(name_ja) VALUES('UserFixtureA'),('UserFixtureB')");
                long first = scalar(connection, "SELECT no FROM BREWERY WHERE name_ja='UserFixtureA'");
                long second = scalar(connection, "SELECT no FROM BREWERY WHERE name_ja='UserFixtureB'");
                String prefix = "INSERT INTO BREWERY_SOURCE(brewery_no, source_system, external_key) VALUES";
                execute(connection, prefix + "(" + first + ",'SAKE_GUIDE','ReservedFixture')");
                execute(connection, prefix + "(" + second + ",'BREWERY_OFFICIAL','ReservedFixture')");
                execute(connection, prefix + "(" + first + ",'USER_SUBMISSION',NULL)");
                execute(connection, prefix + "(" + second + ",'USER_SUBMISSION',NULL)");
                assertThrows(SQLException.class, () -> execute(connection, prefix + "(" + first + ",'USER_SUBMISSION',NULL)"));
                assertThrows(SQLException.class, () -> execute(connection, prefix + "(" + second + ",'SAKE_GUIDE','ReservedFixture')"));
                assertThrows(SQLException.class, () -> execute(connection, prefix + "(0,'ADMIN',NULL)"));
                var conflicting = BreweryData.builder().sourceId("ReservedFixture").nameJa("WrongOwner").build();
                assertThrows(SQLException.class, () -> new BreweryRepository(connection).save(conflicting));
                assertEquals(0, scalar(connection, "SELECT COUNT(*) FROM BREWERY WHERE source_id='ReservedFixture'"));
                assertEquals(first, scalar(connection, "SELECT brewery_no FROM BREWERY_SOURCE WHERE source_system='SAKE_GUIDE' AND external_key='ReservedFixture'"));
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void recrawlSeesGuideMappingCommittedAfterRepeatableReadSnapshot() throws Exception {
        try (var older = connect(); var writer = connect()) {
            older.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            older.setAutoCommit(false);
            long breweryNo = 0;
            try {
                assertEquals(0, scalar(older, "SELECT COUNT(*) FROM BREWERY_SOURCE WHERE external_key='RaceFixture'"));
                var brewery = BreweryData.builder().sourceId("RaceFixture").nameJa("合成競合蔵").build();
                breweryNo = new BreweryRepository(writer).save(brewery);
                assertTrue(writer.getAutoCommit());
                assertEquals(breweryNo, new BreweryRepository(older).save(brewery));
            } finally {
                older.rollback();
                if (breweryNo != 0) {
                    execute(writer, "DELETE FROM BREWERY_SOURCE WHERE brewery_no=" + breweryNo);
                    execute(writer, "DELETE FROM BREWERY WHERE no=" + breweryNo);
                }
            }
        }
    }

    @Test
    void detachedGuideOwnerBlocksCaseVariantAndExactRecrawl() throws Exception {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                execute(connection, "INSERT INTO BREWERY(name_ja) VALUES('DetachedFixture')");
                execute(connection, "INSERT INTO BREWERY_SOURCE(brewery_no,source_system,external_key) "
                        + "SELECT no,'SAKE_GUIDE','ReservedCaseFixture' FROM BREWERY WHERE name_ja='DetachedFixture'");
                var repository = new BreweryRepository(connection);
                assertThrows(SQLException.class, () -> repository.save(
                        BreweryData.builder().sourceId("reservedcasefixture").nameJa("UnexpectedOverwrite").build()));
                assertThrows(SQLException.class, () -> repository.save(
                        BreweryData.builder().sourceId("ReservedCaseFixture").nameJa("UnexpectedOverwrite").build()));
                assertEquals(0, scalar(connection, "SELECT COUNT(*) FROM BREWERY WHERE source_id='ReservedCaseFixture'"));
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void requestedKeyWithDifferentOwnerCannotUpdateLegacyMatch() throws Exception {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                var repository = new BreweryRepository(connection);
                repository.save(BreweryData.builder().sourceId("AlphaFixture").nameJa("OriginalFixture").build());
                execute(connection, "INSERT INTO BREWERY(name_ja) VALUES('OtherFixture')");
                execute(connection, "INSERT INTO BREWERY_SOURCE(brewery_no,source_system,external_key) "
                        + "SELECT no,'SAKE_GUIDE','alphafixture' FROM BREWERY WHERE name_ja='OtherFixture'");
                assertThrows(SQLException.class, () -> repository.save(
                        BreweryData.builder().sourceId("alphafixture").nameJa("UnexpectedOverwrite").build()));
                assertEquals(1, scalar(connection, "SELECT COUNT(*) FROM BREWERY WHERE name_ja='OriginalFixture'"));
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void accentAndKanaVariantsWithDistinctOwnersAreRejectedForBrand() throws Exception {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                long brewery = scalar(connection, "SELECT MIN(no) FROM BREWERY");
                var repository = new BrandRepository(connection);
                for (String[] keys : new String[][]{{"CaféFixture", "CafeFixture"}, {"がFixture", "かFixture"},
                        {"ガUnicodeFixture", "カ\u3099UnicodeFixture"}}) {
                    long owner = repository.save(BrandData.builder().sourceId(keys[0]).nameJa("OriginalBrand " + keys[0]).build(), brewery);
                    execute(connection, "INSERT INTO BRAND(brewery_no,name_ja) VALUES(" + brewery + ",'DetachedBrand')");
                    long detached = scalar(connection, "SELECT MAX(no) FROM BRAND");
                    try (var insert = connection.prepareStatement(
                            "INSERT INTO BRAND_SOURCE(brand_no,source_system,external_key) VALUES(?,'SAKE_GUIDE',?)")) {
                        insert.setLong(1, detached);
                        insert.setString(2, keys[1]);
                        assertEquals(1, insert.executeUpdate());
                    }
                    assertThrows(SQLException.class, () -> repository.save(
                            BrandData.builder().sourceId(keys[1]).nameJa("OverwriteBrand").build(), brewery));
                    assertEquals(1, scalar(connection, "SELECT COUNT(*) FROM BRAND WHERE no=" + owner + " AND name_ja LIKE 'OriginalBrand %'"));
                }
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void numericOwnerConflictRollsBackAutocommitAndRestoresConnection() throws Exception {
        try (var writer = connect(); var observer = connect()) {
            long brewery = scalar(writer, "SELECT MIN(no) FROM BREWERY");
            long brand = scalar(writer, "SELECT MIN(no) FROM BRAND WHERE brewery_no=" + brewery);
            execute(writer, "INSERT INTO SAKE(brewery_no,name_ja) VALUES(" + brewery + ",'DetachedSakeFixture')");
            long detached = scalar(writer, "SELECT no FROM SAKE WHERE name_ja='DetachedSakeFixture'");
            try {
                execute(writer, "INSERT INTO SAKE_SOURCE(sake_no,source_system,external_key) VALUES("
                        + detached + ",'SAKE_GUIDE','7000000002')");
                assertThrows(SQLException.class, () -> new SakeRepository(writer)
                        .save(SakeData.builder().sourceId(7_000_000_002L).nameJa("OverwriteSake").build(), brewery, brand));
                assertTrue(writer.getAutoCommit());
                assertEquals(0, scalar(observer, "SELECT COUNT(*) FROM SAKE WHERE source_id=7000000002"));
                assertEquals(detached, scalar(observer, "SELECT sake_no FROM SAKE_SOURCE WHERE external_key='7000000002'"));
            } finally {
                execute(writer, "DELETE FROM SAKE_SOURCE WHERE sake_no=" + detached);
                execute(writer, "DELETE FROM SAKE WHERE no=" + detached);
            }
        }
    }

    @Test
    void invalidKeysAreRejectedByRepositoriesAndDatabaseWithoutChangingSpelling() throws Exception {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                long brewery = scalar(connection, "SELECT MIN(no) FROM BREWERY");
                long brand = scalar(connection, "SELECT MIN(no) FROM BRAND");
                long sake = scalar(connection, "SELECT MIN(no) FROM SAKE");
                for (String key : new String[]{"", "\t", "　", "\u00a0", " PaddedKey ", "　前", "後\u00a0", "内\t部", "内\u0085部"}) {
                    assertThrows(SQLException.class, () -> new BreweryRepository(connection)
                            .save(BreweryData.builder().sourceId(key).nameJa("Invalid").build()));
                    assertThrows(SQLException.class, () -> new BrandRepository(connection)
                            .save(BrandData.builder().sourceId(key).nameJa("Invalid").build(), brewery));
                    for (Object[] fixture : new Object[][]{{"BREWERY", "brewery_no", brewery}, {"BRAND", "brand_no", brand},
                            {"SAKE", "sake_no", sake}}) {
                        try (var insert = connection.prepareStatement("INSERT INTO " + fixture[0] + "_SOURCE("
                                + fixture[1] + ",source_system,external_key) VALUES(?,'ADMIN',?)")) {
                            insert.setLong(1, (Long) fixture[2]);
                            insert.setString(2, key);
                            assertThrows(SQLException.class, insert::executeUpdate);
                        }
                    }
                }
                for (Long invalidId : new Long[]{null, 0L, -1L}) {
                    assertThrows(SQLException.class, () -> new SakeRepository(connection)
                            .save(SakeData.builder().sourceId(invalidId).nameJa("Invalid").build(), brewery, brand));
                }
                new BrandRepository(connection).save(BrandData.builder().sourceId("酒蔵 Café").nameJa("Valid").build(), brewery);
                assertEquals(1, scalar(connection, "SELECT COUNT(*) FROM BRAND_SOURCE WHERE external_key='酒蔵 Café'"));
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void pendingOwnerClaimSerializesContendingGuideWriteAndKeepsCallerWorkUncommitted() throws Exception {
        try (var owner = connect(); var contender = connect(); var observer = connect();
             var workers = Executors.newSingleThreadExecutor()) {
            execute(owner, "INSERT INTO BREWERY(name_ja) VALUES('QaRaceFixture')");
            long no = scalar(owner, "SELECT no FROM BREWERY WHERE name_ja='QaRaceFixture'");
            try {
                owner.setAutoCommit(false);
                execute(owner, "INSERT INTO BREWERY_SOURCE(brewery_no,source_system,external_key) VALUES("
                        + no + ",'SAKE_GUIDE','QaClaimFixture')");
                contender.setAutoCommit(false);
                execute(contender, "INSERT INTO BREWERY(name_ja) VALUES('QaCallerWork')");
                var starting = new CountDownLatch(1);
                var result = workers.submit(() -> {
                    starting.countDown();
                    return assertThrows(SQLException.class, () -> new BreweryRepository(contender).save(
                            BreweryData.builder().sourceId("qaclaimfixture").nameJa("OverwriteRace").build()));
                });
                assertTrue(starting.await(5, TimeUnit.SECONDS));
                owner.commit();
                var conflict = assertInstanceOf(GuideReviewRequired.class, result.get(10, TimeUnit.SECONDS));
                assertEquals("EXTERNAL_KEY_OWNER_MISMATCH", conflict.finding().reason());
                assertEquals(List.of(no), conflict.finding().candidateNos());
                assertEquals(1, scalar(contender, "SELECT COUNT(*) FROM BREWERY WHERE name_ja='QaCallerWork'"));
                assertEquals(0, scalar(observer, "SELECT COUNT(*) FROM BREWERY WHERE name_ja IN ('QaCallerWork','OverwriteRace')"));
                assertFalse(contender.getAutoCommit());
            } finally {
                owner.rollback();
                contender.rollback();
                owner.setAutoCommit(true);
                execute(owner, "DELETE FROM BREWERY_SOURCE WHERE brewery_no=" + no);
                execute(owner, "DELETE FROM BREWERY WHERE no=" + no);
            }
        }
    }

    @Test
    void previouslyAbsentExactKeyCannotBeClaimedConcurrentlyByAnotherOwner() throws Exception {
        try (var writer = connect(); var contender = connect(); var observer = connect();
             var workers = Executors.newSingleThreadExecutor()) {
            execute(contender, "INSERT INTO BREWERY(name_ja) VALUES('QaOtherOwner')");
            long other = scalar(contender, "SELECT no FROM BREWERY WHERE name_ja='QaOtherOwner'");
            long owner = 0;
            try {
                writer.setAutoCommit(false);
                owner = new BreweryRepository(writer).save(
                        BreweryData.builder().sourceId("QaFreshKey").nameJa("QaFirstOwner").build());
                assertEquals(0, scalar(observer, "SELECT COUNT(*) FROM BREWERY_SOURCE WHERE external_key='QaFreshKey'"));
                var started = new CountDownLatch(1);
                var claim = workers.submit(() -> {
                    started.countDown();
                    return assertThrows(SQLException.class, () -> execute(contender,
                            "INSERT INTO BREWERY_SOURCE(brewery_no,source_system,external_key) VALUES("
                                    + other + ",'SAKE_GUIDE','QaFreshKey')"));
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertThrows(java.util.concurrent.TimeoutException.class, () -> claim.get(150, TimeUnit.MILLISECONDS));
                writer.commit();
                assertEquals(1062, claim.get(10, TimeUnit.SECONDS).getErrorCode());
                assertEquals(owner, scalar(observer, "SELECT brewery_no FROM BREWERY_SOURCE WHERE external_key='QaFreshKey'"));
            } finally {
                writer.rollback();
                writer.setAutoCommit(true);
                execute(writer, "DELETE FROM BREWERY_SOURCE WHERE brewery_no IN (" + owner + "," + other + ")");
                execute(writer, "DELETE FROM BREWERY WHERE no IN (" + owner + "," + other + ")");
            }
        }
    }

    @Test
    void errorInOwnedWriteRollsBackWithoutReplacingOriginalError() throws Exception {
        try (var connection = connect(); var observer = connect()) {
            var failure = new AssertionError("fixture error");
            assertSame(failure, assertThrows(AssertionError.class, () ->
                    GuideCatalogSource.BREWERY.save(connection, "QaErrorFixture",
                            new GuideCatalogSource.Draft("QaErrorFixture", null, null), () -> {
                        execute(connection, "INSERT INTO BREWERY(name_ja) VALUES('QaErrorFixture')");
                        throw failure;
                    })));
            assertTrue(connection.getAutoCommit());
            assertEquals(0, scalar(observer, "SELECT COUNT(*) FROM BREWERY WHERE name_ja='QaErrorFixture'"));
        }
    }

    @Test
    void translationCountsAndNonNullKanaUpdateIgnoreSourceLessRows() throws Exception {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                var translations = new TranslationRepository(connection);
                int brandCount = translations.countUntranslatedBrands();
                int sakeCount = translations.countUntranslatedSakeNames();
                int riceCount = translations.countUntranslatedRice();
                int yeastCount = translations.countUntranslatedYeast();
                execute(connection, "INSERT INTO BREWERY(name_ja) VALUES('QaNoSourceBrewery')");
                long userBrewery = scalar(connection, "SELECT no FROM BREWERY WHERE name_ja='QaNoSourceBrewery'");
                execute(connection, "INSERT INTO BRAND(brewery_no,name_ja) VALUES(" + userBrewery + ",'QaNoSourceBrand')");
                execute(connection, """
                        INSERT INTO SAKE(brewery_no,name_ja,name_kana,rice,yeast)
                        VALUES(%d,'QaKanaSake','かな','QaUserRice','QaUserYeast')
                        """.formatted(userBrewery));
                assertEquals(brandCount, translations.countUntranslatedBrands());
                assertEquals(sakeCount, translations.countUntranslatedSakeNames());
                assertEquals(riceCount, translations.countUntranslatedRice());
                assertEquals(yeastCount, translations.countUntranslatedYeast());
                assertFalse(translations.findUntranslatedRice(Integer.MAX_VALUE).contains("QaUserRice"));
                assertFalse(translations.findUntranslatedYeast(Integer.MAX_VALUE).contains("QaUserYeast"));
                assertFalse(translations.findRiceValues().contains("QaUserRice"));
                assertFalse(translations.findYeastValues().contains("QaUserYeast"));

                long guideBrewery = new BreweryRepository(connection).save(
                        BreweryData.builder().sourceId("QaGuideBrewery").nameJa("QaGuideBrewery").build());
                long guideBrand = new BrandRepository(connection).save(
                        BrandData.builder().sourceId("QaGuideBrand").nameJa("QaGuideBrand").build(), guideBrewery);
                new SakeRepository(connection).save(SakeData.builder().sourceId(GUIDE_ID).nameJa("QaKanaSake")
                        .nameKana("かな").rice("QaGuideRice").yeast("QaGuideYeast").build(), guideBrewery, guideBrand);
                assertEquals(brandCount + 1, translations.countUntranslatedBrands());
                assertEquals(sakeCount + 1, translations.countUntranslatedSakeNames());
                assertEquals(riceCount + 1, translations.countUntranslatedRice());
                assertEquals(yeastCount + 1, translations.countUntranslatedYeast());
                assertTrue(translations.findUntranslatedRice(Integer.MAX_VALUE).contains("QaGuideRice"));
                assertTrue(translations.findUntranslatedYeast(Integer.MAX_VALUE).contains("QaGuideYeast"));
                assertTrue(translations.findRiceValues().contains("QaGuideRice"));
                assertTrue(translations.findYeastValues().contains("QaGuideYeast"));
                translations.updateSakeNameKo("QaKanaSake", "かな", "합성");
                assertEquals(1, scalar(connection, "SELECT COUNT(*) FROM SAKE WHERE source_id IS NULL "
                        + "AND name_ja='QaKanaSake' AND name_ko IS NULL"));
                assertEquals(1, scalar(connection, "SELECT COUNT(*) FROM SAKE WHERE source_id=" + GUIDE_ID + " AND name_ko='합성'"));
            } finally {
                connection.rollback();
            }
        }
    }

    static Connection connect() throws SQLException {
        String url = System.getenv("AUTH_TEST_JDBC_URL");
        assertNotNull(url);
        assertTrue(url.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3308/sakezuki_auth_it(?:\\?.*)?"));
        return DriverManager.getConnection(url, System.getenv("AUTH_TEST_DB_USER"), System.getenv("AUTH_TEST_DB_PASSWORD"));
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private static long scalar(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getLong(1);
        }
    }
}
