package com.sakezuki.tools.migration;

import java.net.URI;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

final class CatalogImageInventory {
    enum ManagedObject { NONE, METADATA_PENDING, REPORTED_MISSING, REPORTED_DAMAGED, METADATA_FAILED, METADATA_INCONSISTENT, BYTES_UNCHECKED }
    enum CurrentRights { NONE, UNKNOWN, NOT_YET_VALID, AUTHORIZED, EXPIRED, DENIED, REVOKED }

    record Row(long no, Long sourceId, String sourceSystem, Long sourceRow, String sourceReviewStatus,
               String name, long breweryNo, String brewery, Long brandNo, String brand,
               String designation, String polishingRatio, Integer capacityMl, String variant, String updatedAt,
               boolean hasLegacyUrl, String legacyUrl, String legacyUrlSha256,
               long managedLinks, long primaryHistory, Long primaryLink, String primaryAsset,
               String primarySource, Long linkedRightsEvent, Long latestRightsEvent, CurrentRights primaryRights,
               ManagedObject managedObject, boolean publicMetadataEligible) {}

    // Read from one consistent SQL statement. Restrict the historical aggregate to the catalog links.
    static List<Row> read(Connection db) throws SQLException {
        if (!db.isReadOnly()) throw new IllegalArgumentException("read_only_connection_required");
        return read(db, null);
    }

    static Row current(Connection db, long no) throws SQLException {
        return read(db, no).stream().findFirst().orElse(null);
    }

    private static List<Row> read(Connection db, Long no) throws SQLException {
        String historyFilter = no == null ? "" : "WHERE sake_no=?";
        String sakeFilter = no == null ? "" : "WHERE s.no=?";
        try (var statement = db.prepareStatement("""
                WITH history AS (
                    SELECT sake_no, COUNT(*) AS links, SUM(is_primary) AS primary_links
                    FROM SAKE_IMAGE %s GROUP BY sake_no
                )
                SELECT s.no, s.source_id, src.source_system, src.no AS source_row, src.review_status,
                       s.name_ja, s.brewery_no, b.name_ja AS brewery_name, s.brand_no, br.name_ja AS brand_name,
                       s.sake_type, s.polishing_ratio, s.capacity_ml, s.variant, s.updated_at, s.image_url,
                       COALESCE(h.links,0) AS links, COALESCE(h.primary_links,0) AS primary_links,
                       si.id AS primary_link, si.asset_id, a.source_type, si.rights_event_id,
                       r.id AS latest_rights, p.link_id IS NOT NULL AS public_eligible,
                       CASE
                         WHEN si.id IS NULL THEN 'NONE'
                         WHEN r.id IS NULL THEN 'UNKNOWN'
                         WHEN r.decision IN ('DENIED','REVOKED') THEN r.decision
                         WHEN r.valid_until <= UTC_TIMESTAMP(6) THEN 'EXPIRED'
                         WHEN r.valid_from > UTC_TIMESTAMP(6) THEN 'NOT_YET_VALID'
                         ELSE 'AUTHORIZED'
                       END AS rights,
                       CASE
                         WHEN si.id IS NULL THEN 'NONE'
                         WHEN o.id IS NULL OR a.id IS NULL OR o.storage_area <> 'DELIVERY' THEN 'METADATA_INCONSISTENT'
                         WHEN o.failure_code = 'object_missing' THEN 'REPORTED_MISSING'
                         WHEN o.failure_code = 'integrity_or_payload_invalid' THEN 'REPORTED_DAMAGED'
                         WHEN o.storage_state = 'PENDING' THEN 'METADATA_PENDING'
                         WHEN o.storage_state <> 'VERIFIED' THEN 'METADATA_FAILED'
                         WHEN o.stored_sha256 <> a.transformed_sha256 OR o.stored_bytes <> a.transformed_bytes
                           OR o.object_version <> a.transform_version
                           OR o.object_key <> CONCAT('asset/', a.id, '/', a.transform_version, '/',
                              a.transformed_sha256, IF(a.transformed_mime='image/png','.png','.jpg'))
                           THEN 'METADATA_INCONSISTENT'
                         ELSE 'BYTES_UNCHECKED'
                       END AS object_health
                FROM SAKE s
                JOIN BREWERY b ON b.no=s.brewery_no
                LEFT JOIN BRAND br ON br.no=s.brand_no
                LEFT JOIN SAKE_SOURCE src ON src.source_system='SAKE_GUIDE'
                  AND src.external_key=CAST(s.source_id AS CHAR) AND src.sake_no=s.no
                LEFT JOIN history h ON h.sake_no=s.no
                LEFT JOIN SAKE_IMAGE si ON si.active_primary_sake=s.no
                LEFT JOIN IMAGE_ASSET a ON a.id=si.asset_id
                LEFT JOIN IMAGE_OBJECT o ON o.id=si.object_id
                LEFT JOIN IMAGE_RIGHTS_EVENT r ON r.id=(
                    SELECT MAX(event.id) FROM IMAGE_RIGHTS_EVENT event WHERE event.asset_id=si.asset_id
                )
                LEFT JOIN PUBLIC_SAKE_IMAGE p ON p.active_primary_sake=s.no
                %s
                ORDER BY s.no
                """.formatted(historyFilter, sakeFilter))) {
            if (no != null) {
                statement.setLong(1, no);
                statement.setLong(2, no);
            }
            statement.setQueryTimeout(30);
            try (var rows = statement.executeQuery()) {
                var result = new ArrayList<Row>();
                while (rows.next()) result.add(row(rows));
                return List.copyOf(result);
            }
        }
    }

    private static Row row(ResultSet row) throws SQLException {
        String url = row.getString("image_url");
        boolean hasUrl = url != null && !url.isBlank();
        return new Row(row.getLong("no"), row.getObject("source_id", Long.class),
                row.getString("source_system"), row.getObject("source_row", Long.class), row.getString("review_status"),
                row.getString("name_ja"), row.getLong("brewery_no"), row.getString("brewery_name"),
                row.getObject("brand_no", Long.class), row.getString("brand_name"), row.getString("sake_type"),
                row.getString("polishing_ratio"), row.getObject("capacity_ml", Integer.class),
                row.getString("variant"), row.getString("updated_at"), hasUrl,
                hasUrl ? readableUrl(url) : null, hasUrl ? CatalogImagePlan.hashText(url) : null,
                row.getLong("links"), row.getLong("primary_links"),
                row.getObject("primary_link", Long.class), row.getString("asset_id"), row.getString("source_type"),
                row.getObject("rights_event_id", Long.class), row.getObject("latest_rights", Long.class),
                CurrentRights.valueOf(row.getString("rights")), ManagedObject.valueOf(row.getString("object_health")),
                row.getBoolean("public_eligible"));
    }

    // Legacy data may carry credentials or signed query parameters. Only ordinary, queryless URLs appear in reports.
    static String readableUrl(String value) {
        try {
            URI uri = URI.create(value);
            if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null) return value;
        } catch (IllegalArgumentException ignored) {
            // Keep the presence flag and a fingerprint instead of printing invalid or sensitive input.
        }
        return null;
    }

    private CatalogImageInventory() {}
}
