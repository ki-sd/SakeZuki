package com.sakezuki.tools.repository;

import java.sql.Connection;
import java.sql.SQLException;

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
                              ('1','2','3','4','5','6','7','8','9','10','11','12','13','14')) THEN 1 END)
                    FROM flyway_schema_history
                    """)) {
                if (!rows.next() || rows.getInt(1) != 4 || rows.getInt(2) != 0) throw incompatible();
            }
            try (var rows = query.executeQuery("SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1")) {
                if (!rows.next()) throw incompatible();
            }
            try (var rows = query.executeQuery("""
                    SELECT COUNT(DISTINCT TABLE_NAME,INDEX_NAME) FROM INFORMATION_SCHEMA.STATISTICS
                    WHERE TABLE_SCHEMA=DATABASE() AND (
                        (TABLE_NAME='SAKE_SOURCE' AND INDEX_NAME='uq_sake_source_external')
                        OR (TABLE_NAME='BREWERY_SOURCE' AND INDEX_NAME='ix_brewery_source_legacy_key')
                        OR (TABLE_NAME='BRAND_SOURCE' AND INDEX_NAME='ix_brand_source_legacy_key'))
                    """)) {
                if (!rows.next() || rows.getInt(1) != 3) throw incompatible();
            }
        }
    }

    private static SQLException incompatible() {
        return new SQLException("Database does not support Guide catalog write contract v1");
    }
}
