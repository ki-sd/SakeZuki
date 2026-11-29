package com.sakezuki.tools.repository;

import com.sakezuki.catalog.CatalogName;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

enum GuideCatalogSource {
    SAKE("SAKE", "sake_no", "sake", false),
    BREWERY("BREWERY", "brewery_no", "brewery", true),
    BRAND("BRAND", "brand_no", "brand", true);

    private static final Pattern FORBIDDEN_KEY_TEXT = Pattern.compile(
            "^\\p{IsWhite_Space}|\\p{IsWhite_Space}$|[\\p{Cc}\\p{Cs}]");

    record Draft(String nameJa, Long breweryNo, Long brandNo) {}

    private final boolean textKey;
    private final String ownerPredicate;
    private final String lockRequestedOwners;
    private final String register;
    private final String verifyOwner;
    private final String anySource;

    GuideCatalogSource(String table, String foreignKey, String indexSuffix, boolean legacyTextId) {
        textKey = legacyTextId;
        // Match the ID actually stored by the legacy upsert, preserving its collation and spelling.
        String sameIdentity = """
                src.%2$s = %1$s.no AND src.source_system = 'SAKE_GUIDE'
                AND src.external_key = CAST(%1$s.source_id AS CHAR CHARACTER SET utf8mb4)
                    COLLATE utf8mb4_0900_bin
                """.formatted(table, foreignKey).strip();
        ownerPredicate = "EXISTS (SELECT 1 FROM " + table + "_SOURCE src WHERE " + sameIdentity + ")";
        // A current read avoids using an older REPEATABLE READ snapshot after an upsert.
        verifyOwner = "SELECT 1 FROM " + table + " JOIN " + table + "_SOURCE src ON " + sameIdentity
                + " WHERE " + table + ".no = ? FOR SHARE";
        anySource = "SELECT 1 FROM " + table + "_SOURCE WHERE " + foreignKey + "=? LIMIT 1 FOR SHARE";
        String keyColumn = legacyTextId ? "legacy_key" : "external_key";
        String index = legacyTextId ? "ix_" + indexSuffix + "_source_legacy_key"
                : "uq_" + indexSuffix + "_source_external";
        String collation = legacyTextId ? "utf8mb4_0900_ai_ci" : "utf8mb4_0900_bin";
        lockRequestedOwners = """
                SELECT %s FROM %s_SOURCE FORCE INDEX (%s)
                WHERE source_system = 'SAKE_GUIDE'
                  AND %s = CAST(? AS CHAR CHARACTER SET utf8mb4) COLLATE %s
                ORDER BY %s FOR SHARE
                """.formatted(foreignKey, table, index, keyColumn, collation, foreignKey);
        register = """
                INSERT INTO %1$s_SOURCE (%2$s, source_system, external_key)
                SELECT no, 'SAKE_GUIDE', CAST(source_id AS CHAR CHARACTER SET utf8mb4)
                FROM %1$s WHERE no = ?
                ON DUPLICATE KEY UPDATE %2$s = %1$s_SOURCE.%2$s
                """.formatted(table, foreignKey);
    }

    String predicate() {
        return ownerPredicate;
    }

    @FunctionalInterface
    interface CatalogWrite {
        long save() throws SQLException;
    }

    long save(Connection connection, String requestedKey, Draft draft, CatalogWrite write) throws SQLException {
        if (requestedKey == null || requestedKey.isEmpty()
                || requestedKey.codePointCount(0, requestedKey.length()) > 255
                || FORBIDDEN_KEY_TEXT.matcher(requestedKey).find()) {
            throw new SQLException("Invalid SAKE_GUIDE external key");
        }
        int isolation = connection.getTransactionIsolation();
        if (isolation != Connection.TRANSACTION_REPEATABLE_READ && isolation != Connection.TRANSACTION_SERIALIZABLE) {
            throw new SQLException("SAKE_GUIDE writes require REPEATABLE READ or SERIALIZABLE");
        }
        boolean ownsTransaction = connection.getAutoCommit();
        if (ownsTransaction) {
            connection.setAutoCommit(false);
        }
        var checkpoint = ownsTransaction ? null : connection.setSavepoint();
        long no;
        try {
            // Serialize Guide writers before any catalog write. Register before the range read
            // so a fresh identity never upgrades its own missing-key gap lock into an insert.
            try (var statement = connection.prepareStatement(
                    "SELECT id FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id = 1 FOR UPDATE");
                 var lock = statement.executeQuery()) {
                if (!lock.next()) {
                    throw new SQLException("Guide catalog write mutex is missing");
                }
            }
            review(connection, requestedKey, draft);
            no = write.save();
            try (var statement = connection.prepareStatement(register)) {
                statement.setLong(1, no);
                statement.executeUpdate();
            }
            try (var statement = connection.prepareStatement(lockRequestedOwners)) {
                statement.setString(1, requestedKey);
                try (var owners = statement.executeQuery()) {
                    var conflicts = new ArrayList<Long>();
                    while (owners.next()) {
                        long candidate = owners.getLong(1);
                        if (candidate != no) conflicts.add(candidate);
                    }
                    if (!conflicts.isEmpty()) {
                        throw required(requestedKey, draft, conflicts, "EXTERNAL_KEY_OWNER_MISMATCH");
                    }
                }
            }
            try (var statement = connection.prepareStatement(verifyOwner)) {
                statement.setLong(1, no);
                try (var result = statement.executeQuery()) {
                    if (!result.next()) {
                        throw required(requestedKey, draft, List.of(no), "EXTERNAL_KEY_OWNER_MISMATCH");
                    }
                }
            }
            if (ownsTransaction) {
                connection.commit();
            } else {
                connection.releaseSavepoint(checkpoint);
            }
        } catch (SQLException | RuntimeException | Error failure) {
            // InnoDB already rolled back the caller's entire deadlocked transaction.
            if (!ownsTransaction && failure instanceof SQLException sql && CatalogTransaction.isDeadlock(sql)) {
                throw failure;
            }
            try {
                if (ownsTransaction) {
                    connection.rollback();
                    connection.setAutoCommit(true);
                } else {
                    connection.rollback(checkpoint);
                    connection.releaseSavepoint(checkpoint);
                }
            } catch (SQLException | RuntimeException | Error cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
                discard(connection, failure);
            }
            throw failure;
        }
        if (ownsTransaction) {
            try {
                connection.setAutoCommit(true);
            } catch (SQLException | RuntimeException | Error failure) {
                discard(connection, failure);
                throw failure;
            }
        }
        return no;
    }

    // All matching reads are current reads under V9, including when the caller already has a snapshot.
    private void review(Connection connection, String key, Draft draft) throws SQLException {
        String name = CatalogName.normalize(draft.nameJa());
        if (name == null || name.isEmpty()) throw required(key, draft, List.of(), "NAME_REQUIRED");
        Long owner = null;
        String previousName = null;
        String relations = this == BREWERY ? "NULL,NULL" : this == BRAND ? "brewery_no,NULL" : "brewery_no,brand_no";
        try (var lookup = connection.prepareStatement("SELECT no,name_ja," + relations
                + ",approval_name_key IS NOT NULL FROM " + name() + " WHERE source_id=? FOR SHARE")) {
            if (textKey) lookup.setString(1, key);
            else lookup.setLong(1, Long.parseLong(key));
            try (var row = lookup.executeQuery()) {
                if (row.next()) {
                    owner = row.getLong(1);
                    if (row.getBoolean(5)) {
                        throw required(key, draft, List.of(owner), "EXTERNAL_KEY_PROTECTED_OWNER");
                    }
                    if (!Objects.equals(draft.breweryNo(), row.getObject(3, Long.class))
                            || !Objects.equals(draft.brandNo(), row.getObject(4, Long.class))) {
                        throw required(key, draft, List.of(owner), "EXTERNAL_KEY_RELATION_MISMATCH");
                    }
                    previousName = row.getString(2);
                }
            }
        }

        if (this == SAKE && draft.brandNo() != null) {
            try (var lookup = connection.prepareStatement("SELECT 1 FROM BRAND WHERE no=? AND brewery_no=? FOR SHARE")) {
                lookup.setLong(1, draft.brandNo());
                lookup.setLong(2, draft.breweryNo());
                try (var row = lookup.executeQuery()) {
                    if (!row.next()) throw required(key, draft, owner == null ? List.of() : List.of(owner), "BRAND_BREWERY_MISMATCH");
                }
            }
        }

        if (owner != null) {
            // Keep the legacy backfill only for a row with no source evidence at all.
            if (!sourceExists(connection, verifyOwner, owner) && sourceExists(connection, anySource, owner)) {
                throw required(key, draft, List.of(owner), "EXTERNAL_KEY_PROTECTED_OWNER");
            }
            if (Objects.equals(draft.nameJa(), previousName)) return;
        }

        var matches = new ArrayList<Long>();
        try (var statement = connection.prepareStatement(candidateSql())) {
            statement.setString(1, draft.nameJa());
            if (this != BREWERY) statement.setLong(2, draft.breweryNo());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    long candidate = rows.getLong(1);
                    if (!Objects.equals(owner, candidate)
                            && (rows.getBoolean(3) || name.equals(CatalogName.normalize(rows.getString(2))))) {
                        matches.add(candidate);
                    }
                }
            }
        }
        if (!matches.isEmpty()) {
            throw required(key, draft, matches, matches.size() == 1 ? "NAME_COLLISION" : "AMBIGUOUS_NAME");
        }
    }

    private static boolean sourceExists(Connection connection, String sql, long owner) throws SQLException {
        try (var lookup = connection.prepareStatement(sql)) {
            lookup.setLong(1, owner);
            try (var result = lookup.executeQuery()) {
                return result.next();
            }
        }
    }

    String candidateSql() {
        // Every actual rename is reviewed against other rows, including spelling changes in a legacy group.
        String scope = this == BREWERY ? "" : " WHERE brewery_no=?";
        return "SELECT no,name_ja,name_ja=? AS collated_match FROM " + name() + scope + " ORDER BY no FOR SHARE";
    }

    private GuideReviewRequired required(String key, Draft draft, List<Long> candidates, String reason) {
        return new GuideReviewRequired(key, name(), draft.breweryNo(), draft.brandNo(), draft.nameJa(), candidates, reason);
    }

    private static void discard(Connection connection, Throwable failure) {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException | RuntimeException | Error abortFailure) {
            failure.addSuppressed(abortFailure);
            try {
                connection.close();
            } catch (SQLException | RuntimeException | Error closeFailure) {
                failure.addSuppressed(closeFailure);
            }
        }
    }
}
