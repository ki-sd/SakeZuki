package com.sakezuki.tools.migration;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class CatalogImagePilotReport {
    private CatalogImagePilotReport() {}

    static Map<String, Object> read(DataSource source, UUID id) throws SQLException {
        try (var db = source.getConnection()) {
            db.setReadOnly(true);
            db.setAutoCommit(false);
            var runs = rows(db, """
                    SELECT id,plan_sha,scope_sha,owner_no,execution_mode,use_scope,max_jobs,allow_fallback,
                           state,generation,blocked_count,not_before>UTC_TIMESTAMP(6) AS cooldown_active
                    FROM CATALOG_IMAGE_RUN WHERE id=?
                    """, id);
            var objects = rows(db, """
                    SELECT j.sake_no,j.source_id,j.asset_id,j.state,j.attempts,j.failure_code,j.requested_url,
                           (j.state='RUNNING' AND j.run_generation=r.generation
                               AND j.lease_until>UTC_TIMESTAMP(6)) AS live_lease,
                           a.original_mime,a.original_bytes,a.transformed_mime,a.transformed_bytes,
                           a.transformed_width,a.transformed_height,a.transformed_sha256,a.transform_version,
                           o.storage_area,o.object_key,o.storage_state,o.stored_bytes,o.stored_sha256,CAST(o.verified_at AS CHAR) AS verified_at,
                           EXISTS(SELECT 1 FROM PUBLIC_SAKE_IMAGE p WHERE p.asset_id=j.asset_id) AS public_link
                    FROM CATALOG_IMAGE_JOB j JOIN CATALOG_IMAGE_RUN r ON r.id=j.run_id
                    LEFT JOIN CATALOG_MIGRATION_ASSET a ON a.id=j.asset_id
                    LEFT JOIN IMAGE_OBJECT o ON o.asset_id=j.asset_id
                    WHERE j.run_id=? ORDER BY j.sake_no,o.storage_area
                    """, id);
            db.commit();
            return Map.of("run", runs, "objects", objects);
        }
    }

    private static List<Map<String, Object>> rows(java.sql.Connection db, String sql, UUID id) throws SQLException {
        try (var query = db.prepareStatement(sql)) {
            query.setString(1, id.toString());
            try (ResultSet result = query.executeQuery()) {
                var rows = new ArrayList<Map<String, Object>>();
                var metadata = result.getMetaData();
                while (result.next()) {
                    var row = new LinkedHashMap<String, Object>();
                    for (int i = 1; i <= metadata.getColumnCount(); i++) {
                        row.put(metadata.getColumnLabel(i), result.getObject(i));
                    }
                    rows.add(row);
                }
                return rows;
            }
        }
    }
}
