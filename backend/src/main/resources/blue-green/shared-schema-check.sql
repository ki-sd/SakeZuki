-- Shared contract for the operator's installer and the candidate slot's readiness check.
WITH expected AS (
    SELECT contract.table_name, contract.signature
    FROM JSON_TABLE('[
        ["SPRING_SESSION", "table:BASE TABLE:INNODB:DYNAMIC"],
        ["SPRING_SESSION", "column:1:PRIMARY_ID:char(36):NO:<null>::table"],
        ["SPRING_SESSION", "column:2:SESSION_ID:char(36):NO:<null>::table"],
        ["SPRING_SESSION", "column:3:CREATION_TIME:bigint:NO:<null>::"],
        ["SPRING_SESSION", "column:4:LAST_ACCESS_TIME:bigint:NO:<null>::"],
        ["SPRING_SESSION", "column:5:MAX_INACTIVE_INTERVAL:int:NO:<null>::"],
        ["SPRING_SESSION", "column:6:EXPIRY_TIME:bigint:NO:<null>::"],
        ["SPRING_SESSION", "column:7:PRINCIPAL_NAME:varchar(100):YES:<null>::table"],
        ["SPRING_SESSION", "index:PRIMARY:0:1:PRIMARY_ID::A:BTREE:YES"],
        ["SPRING_SESSION", "index:SPRING_SESSION_IX1:0:1:SESSION_ID::A:BTREE:YES"],
        ["SPRING_SESSION", "index:SPRING_SESSION_IX2:1:1:EXPIRY_TIME::A:BTREE:YES"],
        ["SPRING_SESSION", "index:SPRING_SESSION_IX3:1:1:PRINCIPAL_NAME::A:BTREE:YES"],
        ["SPRING_SESSION", "constraint:PRIMARY:PRIMARY KEY:YES"],
        ["SPRING_SESSION", "constraint:SPRING_SESSION_IX1:UNIQUE:YES"],
        ["SPRING_SESSION_ATTRIBUTES", "table:BASE TABLE:INNODB:DYNAMIC"],
        ["SPRING_SESSION_ATTRIBUTES", "column:1:SESSION_PRIMARY_ID:char(36):NO:<null>::table"],
        ["SPRING_SESSION_ATTRIBUTES", "column:2:ATTRIBUTE_NAME:varchar(200):NO:<null>::table"],
        ["SPRING_SESSION_ATTRIBUTES", "column:3:ATTRIBUTE_BYTES:blob:NO:<null>::"],
        ["SPRING_SESSION_ATTRIBUTES", "index:PRIMARY:0:1:SESSION_PRIMARY_ID::A:BTREE:YES"],
        ["SPRING_SESSION_ATTRIBUTES", "index:PRIMARY:0:2:ATTRIBUTE_NAME::A:BTREE:YES"],
        ["SPRING_SESSION_ATTRIBUTES", "constraint:PRIMARY:PRIMARY KEY:YES"],
        ["SPRING_SESSION_ATTRIBUTES", "constraint:SPRING_SESSION_ATTRIBUTES_FK:FOREIGN KEY:YES"],
        ["SPRING_SESSION_ATTRIBUTES", "fk:SPRING_SESSION_ATTRIBUTES_FK:1:SESSION_PRIMARY_ID:local:SPRING_SESSION:PRIMARY_ID:RESTRICT:CASCADE"],
        ["SAKEZUKI_GENERATION_BUDGET", "table:BASE TABLE:INNODB:"],
        ["SAKEZUKI_GENERATION_BUDGET", "column:1:utc_day:date:NO:<null>::"],
        ["SAKEZUKI_GENERATION_BUDGET", "column:2:attempts:int:NO:<null>::"],
        ["SAKEZUKI_GENERATION_BUDGET", "index:PRIMARY:0:1:utc_day::A:BTREE:YES"],
        ["SAKEZUKI_GENERATION_BUDGET", "constraint:PRIMARY:PRIMARY KEY:YES"],
        ["SAKEZUKI_OAUTH_REQUEST", "table:BASE TABLE:INNODB:"],
        ["SAKEZUKI_OAUTH_REQUEST", "column:1:state_hash:binary(32):NO:<null>::"],
        ["SAKEZUKI_OAUTH_REQUEST", "column:2:expires_at:timestamp(3):NO:<null>::"],
        ["SAKEZUKI_OAUTH_REQUEST", "index:PRIMARY:0:1:state_hash::A:BTREE:YES"],
        ["SAKEZUKI_OAUTH_REQUEST", "index:SAKEZUKI_OAUTH_EXPIRY:1:1:expires_at::A:BTREE:YES"],
        ["SAKEZUKI_OAUTH_REQUEST", "constraint:PRIMARY:PRIMARY KEY:YES"]
    ]', '$[*]' COLUMNS (
        table_name VARCHAR(64) PATH '$[0]',
        signature VARCHAR(512) PATH '$[1]'
    )) AS contract
), targets AS (
    SELECT DISTINCT table_name FROM expected
), shared_tables AS (
    SELECT t.TABLE_NAME AS actual_name, targets.table_name, t.TABLE_TYPE, t.ENGINE, t.ROW_FORMAT, t.TABLE_COLLATION
    FROM information_schema.TABLES t
    JOIN targets ON CAST(UPPER(t.TABLE_NAME) AS BINARY) = CAST(targets.table_name AS BINARY)
    WHERE t.TABLE_SCHEMA = DATABASE()
), actual AS (
    SELECT t.table_name, CONCAT('table:', t.TABLE_TYPE, ':', COALESCE(UPPER(t.ENGINE), ''), ':',
           IF(t.table_name LIKE 'SPRING%', COALESCE(UPPER(t.ROW_FORMAT), ''), ''),
           IF(@@lower_case_table_names = 0 AND CAST(t.actual_name AS BINARY) <> CAST(t.table_name AS BINARY),
              CONCAT(':name=', t.actual_name), '')) AS signature
    FROM shared_tables t
    UNION ALL
    SELECT t.table_name, CONCAT_WS(':', 'column', c.ORDINAL_POSITION, c.COLUMN_NAME, c.COLUMN_TYPE,
           c.IS_NULLABLE, IF(c.COLUMN_DEFAULT IS NULL, '<null>', '<default-present>'), c.EXTRA,
           CASE WHEN c.COLLATION_NAME IS NULL THEN '' WHEN c.COLLATION_NAME = t.TABLE_COLLATION THEN 'table'
                ELSE c.COLLATION_NAME END)
    FROM information_schema.COLUMNS c
    JOIN shared_tables t ON CAST(t.actual_name AS BINARY) = CAST(c.TABLE_NAME AS BINARY)
    WHERE c.TABLE_SCHEMA = DATABASE()
    UNION ALL
    SELECT t.table_name, CONCAT_WS(':', 'index', i.INDEX_NAME, i.NON_UNIQUE, i.SEQ_IN_INDEX,
           COALESCE(i.COLUMN_NAME, '<expression>'), COALESCE(i.SUB_PART, ''), COALESCE(i.COLLATION, ''),
           i.INDEX_TYPE, i.IS_VISIBLE)
    FROM information_schema.STATISTICS i
    JOIN shared_tables t ON CAST(t.actual_name AS BINARY) = CAST(i.TABLE_NAME AS BINARY)
    WHERE i.TABLE_SCHEMA = DATABASE()
    UNION ALL
    SELECT t.table_name, CONCAT_WS(':', 'constraint', c.CONSTRAINT_NAME, c.CONSTRAINT_TYPE, c.ENFORCED)
    FROM information_schema.TABLE_CONSTRAINTS c
    JOIN shared_tables t ON CAST(t.actual_name AS BINARY) = CAST(c.TABLE_NAME AS BINARY)
    WHERE c.TABLE_SCHEMA = DATABASE()
    UNION ALL
    SELECT t.table_name, CONCAT_WS(':', 'fk', k.CONSTRAINT_NAME, k.ORDINAL_POSITION, k.COLUMN_NAME,
           IF(k.REFERENCED_TABLE_SCHEMA = DATABASE(), 'local', 'external'),
           IF(@@lower_case_table_names = 0, k.REFERENCED_TABLE_NAME, UPPER(k.REFERENCED_TABLE_NAME)),
           k.REFERENCED_COLUMN_NAME, IF(r.UPDATE_RULE = 'NO ACTION', 'RESTRICT', r.UPDATE_RULE), r.DELETE_RULE)
    FROM information_schema.KEY_COLUMN_USAGE k
    JOIN shared_tables t ON CAST(t.actual_name AS BINARY) = CAST(k.TABLE_NAME AS BINARY)
    JOIN information_schema.REFERENTIAL_CONSTRAINTS r
      ON r.CONSTRAINT_SCHEMA = k.CONSTRAINT_SCHEMA AND r.CONSTRAINT_NAME = k.CONSTRAINT_NAME
     AND r.TABLE_NAME = k.TABLE_NAME
    WHERE k.TABLE_SCHEMA = DATABASE() AND k.REFERENCED_TABLE_NAME IS NOT NULL
)
SELECT CONCAT('MISSING ', targets.table_name) AS issue
FROM targets
WHERE NOT EXISTS (SELECT 1 FROM shared_tables t WHERE t.table_name = targets.table_name)
UNION ALL
SELECT CONCAT('MISMATCH ', e.table_name, ' expected ', e.signature)
FROM expected e
WHERE EXISTS (SELECT 1 FROM shared_tables t WHERE t.table_name = e.table_name)
  AND NOT EXISTS (SELECT 1 FROM actual a WHERE a.table_name = e.table_name
    AND CAST(a.signature AS BINARY) = CAST(e.signature AS BINARY))
UNION ALL
SELECT CONCAT('MISMATCH ', a.table_name, ' unexpected ', a.signature)
FROM actual a
WHERE NOT EXISTS (SELECT 1 FROM expected e WHERE e.table_name = a.table_name
    AND CAST(e.signature AS BINARY) = CAST(a.signature AS BINARY))
ORDER BY issue;
