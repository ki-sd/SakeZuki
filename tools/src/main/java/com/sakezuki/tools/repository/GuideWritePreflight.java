package com.sakezuki.tools.repository;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** Read-only admission check before the collector makes any external request. */
public final class GuideWritePreflight {
    private GuideWritePreflight() {}

    public static void requireMode(String[] args) {
        if (args.length != 1 || !"--write-guide-v1".equals(args[0])) {
            throw new IllegalArgumentException("Guide catalog writes require --write-guide-v1");
        }
    }

    public static void verify(Connection connection) throws SQLException {
        try (var query = connection.createStatement()) {
            try (var rows = query.executeQuery("""
                    SELECT COUNT(DISTINCT CASE WHEN success AND version IN ('8','9','13','14')
                                               THEN version END),
                           COUNT(CASE WHEN NOT success OR (version IS NOT NULL AND version NOT IN
                              ('1','2','3','4','5','6','7','8','9','10','11','12','13','14','15','16','17','18','19','20','21','22','23','24','25','26','27','28','29','30','31','32','33')) THEN 1 END)
                    FROM flyway_schema_history
                    """)) {
                if (!rows.next() || rows.getInt(1) != 4 || rows.getInt(2) != 0) throw incompatible();
            }
            try (var rows = query.executeQuery("SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1")) {
                if (!rows.next()) throw incompatible();
            }
            verifyIndexes(query);
            verifyKeyColumns(query);
        }
    }

    private record IndexColumn(String name, int position, boolean nonUnique, boolean visible,
                               boolean fullLength, String type) {}

    private static void verifyIndexes(Statement query) throws SQLException {
        var expected = List.of(
                new IndexColumn("source_system", 1, false, true, true, "BTREE"),
                new IndexColumn("external_key", 2, false, true, true, "BTREE"),
                new IndexColumn("source_system", 1, true, true, true, "BTREE"),
                new IndexColumn("legacy_key", 2, true, true, true, "BTREE"));
        for (String table : List.of("SAKE", "BREWERY", "BRAND")) {
            String suffix = table.toLowerCase(java.util.Locale.ROOT);
            String unique = "uq_" + suffix + "_source_external";
            String legacy = "ix_" + suffix + "_source_legacy_key";
            try (var rows = query.executeQuery("""
                    SELECT COLUMN_NAME,SEQ_IN_INDEX,NON_UNIQUE,IS_VISIBLE,SUB_PART,INDEX_TYPE
                    FROM INFORMATION_SCHEMA.STATISTICS
                    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='%s_SOURCE'
                      AND INDEX_NAME IN ('%s','%s')
                    ORDER BY INDEX_NAME='%s' DESC, SEQ_IN_INDEX
                    """.formatted(table, unique, legacy, unique))) {
                var actual = new ArrayList<IndexColumn>();
                while (rows.next()) {
                    actual.add(new IndexColumn(rows.getString(1), rows.getInt(2), rows.getBoolean(3),
                            "YES".equals(rows.getString(4)), rows.getObject(5) == null, rows.getString(6)));
                }
                if (!actual.equals(table.equals("SAKE") ? expected.subList(0, 2) : expected)) {
                    throw incompatible(table + "_SOURCE index definition");
                }
            }
        }
    }

    private static void verifyKeyColumns(Statement query) throws SQLException {
        try (var rows = query.executeQuery("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
                WHERE TABLE_SCHEMA=DATABASE() AND DATA_TYPE='varchar' AND CHARACTER_MAXIMUM_LENGTH=255
                  AND ((TABLE_NAME IN ('SAKE_SOURCE','BREWERY_SOURCE','BRAND_SOURCE')
                        AND COLUMN_NAME='external_key' AND COLLATION_NAME='utf8mb4_0900_bin' AND EXTRA='')
                    OR (TABLE_NAME IN ('BREWERY_SOURCE','BRAND_SOURCE')
                        AND COLUMN_NAME='legacy_key' AND COLLATION_NAME='utf8mb4_0900_ai_ci'
                        AND EXTRA='VIRTUAL GENERATED'
                        AND REPLACE(GENERATION_EXPRESSION,'`','')='external_key'))
                """)) {
            if (!rows.next() || rows.getInt(1) != 5) throw incompatible("source key columns");
        }
    }

    private static SQLException incompatible() {
        return incompatible("Flyway history or V9 mutex");
    }

    private static SQLException incompatible(String detail) {
        return new SQLException("Database does not support Guide catalog write contract v1: " + detail);
    }
}
