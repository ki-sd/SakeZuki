"""Versioned reconciliation for approved MySQL migrations."""
import hashlib
import json
import re
import tempfile

from release import require

IDENTIFIER = re.compile(r"[A-Za-z0-9_]{1,64}")
HASH = re.compile(r"[0-9a-f]{64}")
HEX = re.compile(r"(?:[0-9A-F]{2}){0,512}")
RANK = {"LOW": 0, "MEDIUM": 1, "HIGH": 2}
INTEGER = {"tinyint", "smallint", "mediumint", "int", "bigint"}
TEXT = {"char", "varchar", "binary", "varbinary"}
LARGE_TABLE = 100_000
TABLE_SCHEMA = "tables-v1"
TOKENS = re.compile(r'''
    --(?=\s)[^\n]*|\#[^\n]*|/\*(?![!+]).*?\*/|/\*[!+]|
    '(?:''|\\.|[^'\\])*'|"(?:""|\\.|[^"\\])*"|`(?:``|[^`])*`|
    [A-Za-z_][A-Za-z0-9_]*|\S
''', re.S | re.X)


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode()).hexdigest()


def name(value):
    require(isinstance(value, str) and IDENTIFIER.fullmatch(value), "Invalid reconciliation identifier")
    return value


def qname(value):
    return f"`{name(value)}`"


def count(value):
    return type(value) is int and 0 <= value <= 10_000_000


def hex_value(value):
    return value is None or isinstance(value, str) and HEX.fullmatch(value)


def validate(contract):
    fields = {"before", "after", "risk", "max_rows", "max_seconds", "tables"}
    require(isinstance(contract, dict) and (set(contract) == fields or
            set(contract) == fields | {"schema"} and contract["schema"] == TABLE_SCHEMA)
            and all(isinstance(contract[k], str) and HASH.fullmatch(contract[k]) for k in ("before", "after"))
            and isinstance(contract["risk"], str) and contract["risk"] in RANK
            and count(contract["max_rows"]) and type(contract["max_seconds"]) is int
            and 1 <= contract["max_seconds"] <= 180 and isinstance(contract["tables"], dict), "Invalid risk contract")
    for table, rule in contract["tables"].items():
        name(table)
        require(isinstance(rule, dict) and rule, "Invalid table data contract")
        if "empty" in rule or "drop" in rule:
            require(rule == {"empty": True} and rule.get("empty") is True or
                    set(rule) == {"drop"} and count(rule["drop"]), "Invalid table creation or deletion contract")
            continue
        require(set(rule) <= {"rename", "rename_columns", "drop_columns", "drop_rows", "initial", "backfill"},
                "Unknown table data operation")
        if "rename" in rule:
            require(name(rule["rename"]) != table, "Table rename requires a new name")
        for key in ("rename_columns", "initial"):
            if key in rule:
                require(isinstance(rule[key], dict) and rule[key], "Invalid column data contract")
                for col, value in rule[key].items():
                    name(col)
                    require(name(value) != col if key == "rename_columns" else hex_value(value),
                            "Invalid column mapping or initial value")
        if "drop_columns" in rule or "drop_rows" in rule:
            cols = rule.get("drop_columns")
            require(isinstance(cols, list) and cols and len({name(col) for col in cols}) == len(cols)
                    and count(rule.get("drop_rows")), "Column deletion requires an exact affected-row count")
        if "backfill" in rule:
            backfill = rule["backfill"]
            require(isinstance(backfill, dict) and set(backfill) == {"column", "where", "equals", "value", "rows"}
                    and count(backfill["rows"]) and hex_value(backfill["equals"]) and hex_value(backfill["value"]),
                    "Invalid bounded backfill")
            name(backfill["column"])
            name(backfill["where"])


def schema_digest(metadata, rule):
    # 환경별 뷰 정의는 별도 승인 기준에 묶고, 선언한 테이블 구조는 그대로 검증한다.
    return digest(metadata["tables"] if rule.get("schema") == TABLE_SCHEMA else metadata)


def admit_sql(raw):
    # 복원 DB 검사를 우회할 수 있는 세션 설정·프로그램 객체를 허용 목록에서 제외한다.
    allowed = {("CREATE", "TABLE"), ("CREATE", "INDEX"), ("CREATE", "UNIQUE", "INDEX"),
               ("ALTER", "TABLE"), ("RENAME", "TABLE"), ("DROP", "TABLE"), ("UPDATE",)}
    tokens = []
    previous = ""
    script = raw.decode("utf-8-sig").replace("\r\n", "\n").replace("\r", "\n")
    require(not re.search(r"[\x00-\x08\x0B-\x1F]", script), "Unsupported SQL control character")
    for match in TOKENS.finditer(script):
        token = match.group()
        require(not token.startswith(("/*!", "/*+")), "Executable SQL comments are unsupported")
        if token.startswith(("--", "#", "/*")):
            continue
        require(token.strip("`").casefold() != "flyway_schema_history" and
                (previous, token) != ("AUTO_INCREMENT", "="), "Protected migration history or sequence")
        previous = token.upper()
        if token == ";":
            if tokens:
                require(any(tuple(tokens[:len(prefix)]) == prefix for prefix in allowed), "Unsupported migration SQL")
            tokens.clear()
        else:
            require(token not in {"'", '"', "`", "\\", "@"}, "Unsupported SQL literal or variable")
            if len(tokens) < 3:
                tokens.append(token.upper())
    if tokens:
        require(any(tuple(tokens[:len(prefix)]) == prefix for prefix in allowed), "Unsupported migration SQL")


# HEX로 감싸 mysql --batch의 백슬래시 이스케이프와 운영 문자셋의 영향을 받지 않는다.
METADATA = """
SET SESSION time_zone='+00:00';
SELECT HEX(JSON_ARRAY('table',TABLE_NAME,ENGINE,TABLE_COLLATION,ROW_FORMAT,CREATE_OPTIONS))
 FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history' AND TABLE_TYPE='BASE TABLE';
SELECT HEX(JSON_ARRAY('column',TABLE_NAME,COLUMN_NAME,ORDINAL_POSITION,DATA_TYPE,COLUMN_TYPE,IS_NULLABLE,
                      COLUMN_DEFAULT,EXTRA,GENERATION_EXPRESSION,CHARACTER_SET_NAME,COLLATION_NAME))
 FROM information_schema.COLUMNS JOIN information_schema.TABLES USING(TABLE_SCHEMA,TABLE_NAME)
 WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history' AND TABLE_TYPE='BASE TABLE';
SELECT HEX(JSON_ARRAY('index',TABLE_NAME,INDEX_NAME,SEQ_IN_INDEX,NON_UNIQUE,COLUMN_NAME,EXPRESSION,
                      COLLATION,SUB_PART,INDEX_TYPE,IS_VISIBLE))
 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history';
SELECT HEX(JSON_ARRAY('constraint',TABLE_NAME,CONSTRAINT_NAME,CONSTRAINT_TYPE,ENFORCED))
 FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history';
SELECT HEX(JSON_ARRAY('check',t.TABLE_NAME,t.CONSTRAINT_NAME,c.CHECK_CLAUSE))
 FROM information_schema.TABLE_CONSTRAINTS t JOIN information_schema.CHECK_CONSTRAINTS c
 ON t.CONSTRAINT_SCHEMA=c.CONSTRAINT_SCHEMA AND t.CONSTRAINT_NAME=c.CONSTRAINT_NAME
 WHERE t.TABLE_SCHEMA=DATABASE() AND t.CONSTRAINT_TYPE='CHECK' AND t.TABLE_NAME<>'flyway_schema_history';
SELECT HEX(JSON_ARRAY('foreign',k.TABLE_NAME,k.CONSTRAINT_NAME,k.ORDINAL_POSITION,k.COLUMN_NAME,
                       IF(k.REFERENCED_TABLE_SCHEMA=DATABASE(),'local','external'),k.REFERENCED_TABLE_NAME,
                       k.REFERENCED_COLUMN_NAME,k.POSITION_IN_UNIQUE_CONSTRAINT,r.UPDATE_RULE,r.DELETE_RULE,r.MATCH_OPTION))
 FROM information_schema.KEY_COLUMN_USAGE k JOIN information_schema.REFERENTIAL_CONSTRAINTS r
 ON k.CONSTRAINT_SCHEMA=r.CONSTRAINT_SCHEMA AND k.CONSTRAINT_NAME=r.CONSTRAINT_NAME AND k.TABLE_NAME=r.TABLE_NAME
 WHERE k.TABLE_SCHEMA=DATABASE() AND k.REFERENCED_TABLE_NAME IS NOT NULL;
SELECT HEX(JSON_ARRAY('view',TABLE_NAME,VIEW_DEFINITION,CHECK_OPTION,SECURITY_TYPE,DEFINER,
                      CHARACTER_SET_CLIENT,COLLATION_CONNECTION))
 FROM information_schema.VIEWS WHERE TABLE_SCHEMA=DATABASE();
SELECT HEX(JSON_ARRAY('partition',TABLE_NAME,PARTITION_NAME))
 FROM information_schema.PARTITIONS WHERE TABLE_SCHEMA=DATABASE() AND PARTITION_NAME IS NOT NULL;
"""


def schema(query):
    tables, views = {}, {}
    for line in query(METADATA).splitlines():
        kind, table, *values = json.loads(bytes.fromhex(line.decode()))
        name(table)
        if kind == "view":
            require(values[0] is not None, "Reconciliation requires readable view definitions")
            views[table] = values
            continue
        require(kind != "partition", "Partitioned tables require a separate review")
        entry = tables.setdefault(table, {"columns": {}, "indexes": {}, "constraints": []})
        if kind == "table":
            require(values[0] == "InnoDB", "Unsupported table engine")
            entry["options"] = values
        elif kind == "column":
            column, ordinal, data_type, column_type, nullable, default, extra, generated, charset, collation = values
            if isinstance(default, str) and "DEFAULT_GENERATED" in extra.upper() and re.fullmatch(
                    r"current_timestamp(?:\([0-6]?\))?", default, re.I):
                default = default.lower().removesuffix("()").removesuffix("(0)")
            entry["columns"][name(column)] = [ordinal, data_type.lower(), column_type, nullable == "YES",
                                               default, extra.lower(), generated, charset, collation]
        elif kind == "index":
            idx, pos, unique, *rest = values
            entry["indexes"].setdefault(name(idx), []).append([pos, unique, *rest])
        else:
            require(kind != "foreign" or values[3] == "local", "Cross-schema references are unsupported")
            entry["constraints"].append([kind, *values])
    for table, data in tables.items():
        require("options" in data and data["columns"], "Incomplete information_schema metadata")
        if table == "SUBMISSION_IMAGE_EDIT":
            columns = data["columns"]
            source, generated = columns.get("source_id"), columns.get("source_key")
            # V28의 ASCII COALESCE 열은 MySQL 덤프·복원에서 빈 문자열의 introducer만 바뀐다.
            if (source and generated and source[1:3] == generated[1:3] == ["char", "char(36)"] and
                    source[7:] == generated[7:] == ["ascii", "ascii_bin"] and
                    re.fullmatch(r"coalesce\(`source_id`,_(?:ascii|utf8mb4)\\?'\\?'\)", generated[6])):
                generated[6] = "coalesce(`source_id`,_ascii'')"
        for parts in data["indexes"].values():
            parts.sort(key=lambda part: part[0])
        data["constraints"].sort(key=lambda item: json.dumps(item, sort_keys=True))
    return {"tables": tables, "views": views}


def rows(query, projection):
    statements = ["SET SESSION time_zone='+00:00'; START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;"]
    for marker, (table, expressions) in sorted(projection.items()):
        statements += [f"SELECT '{name(marker)}';",
                       f"SELECT SHA2(CAST(JSON_ARRAY({','.join(expressions)}) AS CHAR CHARACTER SET utf8mb4),256) row_hash "
                       f"FROM {qname(table)} ORDER BY row_hash;"]
    result, current = {}, None
    with tempfile.TemporaryFile() as stream:
        query("\n".join([*statements, "COMMIT;"]), stdout=stream)
        stream.seek(0)
        for line in stream:
            value = line.rstrip(b"\r\n")
            if re.fullmatch(rb"[0-9a-f]{64}", value):
                require(current is not None, "Data reconciliation marker missing")
                result[current][0].update(value)
                result[current][1] += 1
            else:
                current = value.decode()
                require(current in projection and current not in result, "Unexpected data reconciliation marker")
                result[current] = [hashlib.sha256(), 0]
    require(result.keys() == projection.keys(), "Incomplete data reconciliation")
    return {table: [state.hexdigest(), total] for table, (state, total) in result.items()}


def predicate(column, value):
    sql = qname(column)
    return f"{sql} IS NULL" if value is None else f"HEX(CAST({sql} AS BINARY)) <=> '{value}'"


def prepare(query, source, rule):
    tables = source["tables"]
    mappings, transformed, originals, counts = {}, {}, {}, {}
    require(schema_digest(source, rule) == rule["before"], "Unexpected schema before migration")
    require(all(table in tables or item == {"empty": True} for table, item in rule["tables"].items()),
            "Declared source table does not exist")
    for table, meta in tables.items():
        item = rule["tables"].get(table, {})
        require("empty" not in item, "Declared new table already exists")
        columns = meta["columns"]
        dropping = set(item.get("drop_columns", []))
        renames = item.get("rename_columns", {})
        require(dropping | renames.keys() <= columns.keys() and not dropping & renames.keys(),
                "Invalid source column projection")
        target = item.get("rename", table)
        surviving = {old: renames.get(old, old) for old in columns if old not in dropping}
        require(len(set(surviving.values())) == len(surviving) and surviving, "Ambiguous target column mapping")
        originals[table] = (table, [f"HEX(CAST({qname(col)} AS BINARY))" if columns[col][1] not in ("float", "double")
                                    else f"CAST({qname(col)} AS DOUBLE)" for col in sorted(columns)])
        if "drop" in item:
            continue
        require(target not in mappings, "Ambiguous target table mapping")
        mappings[target] = (table, surviving)
        expressions = dict(zip(sorted(columns), originals[table][1]))
        if backfill := item.get("backfill"):
            col, where = backfill["column"], backfill["where"]
            require(col in surviving and where in columns and not columns[col][6]
                    and columns[col][1] in INTEGER | TEXT, "Unsupported backfill column")
            change = f"({predicate(where, backfill['equals'])}) AND NOT ({predicate(col, backfill['value'])})"
            affected = int(query(f"SET SESSION time_zone='+00:00'; SELECT COUNT(*) FROM {qname(table)} WHERE {change}"))
            require(affected == backfill["rows"], "Backfill affected-row count changed")
            counts.setdefault(table, {})["backfill"] = affected
            literal = "NULL" if backfill["value"] is None else "'" + backfill["value"] + "'"
            expressions[col] = f"CASE WHEN {change} THEN {literal} ELSE {expressions[col]} END"
        transformed[target] = (table, [expressions[old] for old in sorted(surviving, key=surviving.get)])
    hashes = rows(query, originals)
    for table, item in rule["tables"].items():
        if "drop" in item or "drop_rows" in item:
            expected = item.get("drop", item.get("drop_rows"))
            require(hashes[table][1] == expected, "Deletion affected-row count changed")
            operation = "drop-table" if "drop" in item else "drop-columns"
            counts.setdefault(table, {})[operation] = expected
    if transformed == originals:
        expected_data = hashes
    else:
        expected_data = rows(query, transformed)
    return mappings, hashes, expected_data, counts


def verify(query, source, target, rule, prepared):
    mappings, hashes, expected_data, counts = prepared
    require(schema_digest(target, rule) == rule["after"], "Unexpected schema after migration")
    require(source["views"] == target["views"], "View changes require a separate review")
    created = {table for table, data in rule["tables"].items() if data == {"empty": True}}
    require(set(target["tables"]) == mappings.keys() | created and not mappings.keys() & created,
            "Unexpected table creation, rename or deletion")
    rank, touched, effects, projections = 0, set(), [], {}

    def effect(table, level, operation, source_name=None, **detail):
        nonlocal rank
        rank = max(rank, RANK[level])
        if source_name is not None:
            touched.add(source_name)
        effects.append({"table": table, "operation": operation, **detail})

    for table in sorted(created):
        require(int(query(f"SELECT COUNT(*) FROM {qname(table)}")) == 0, "New table is not empty")
        effect(table, "LOW", "empty-table")
    for table, item in rule["tables"].items():
        if "drop" in item:
            effect(table, "HIGH", "drop-table", table, rows=counts[table]["drop-table"])
    for target_name, (old_name, names) in sorted(mappings.items()):
        old = source["tables"][old_name]
        new = target["tables"][target_name]
        item = rule["tables"].get(old_name, {})
        require(old["options"] == new["options"], "Table option changes require a separate review")
        if old_name != target_name:
            effect(old_name, "HIGH", "rename-table", old_name, target=target_name)
        if item.get("drop_columns"):
            effect(old_name, "HIGH", "drop-columns", old_name,
                   columns=sorted(item["drop_columns"]), rows=counts[old_name]["drop-columns"])
        if item.get("rename_columns"):
            effect(old_name, "HIGH", "rename-columns", old_name, columns=item["rename_columns"])
        if item.get("backfill"):
            effect(old_name, "MEDIUM", "backfill", old_name,
                   column=item["backfill"]["column"], rows=counts[old_name]["backfill"])
        initial = item.get("initial", {})
        require(new["columns"].keys() == set(names.values()) | initial.keys() and
                not set(names.values()) & initial.keys(), "Unexpected column creation, rename or deletion")
        if initial:
            conditions = " OR ".join(f"NOT ({predicate(col, value)})" for col, value in sorted(initial.items()))
            require(query(f"SET SESSION time_zone='+00:00'; SELECT NOT EXISTS(SELECT 1 FROM "
                          f"{qname(target_name)} WHERE {conditions})").strip() == b"1", "Unexpected new-column values")
            effect(old_name, "LOW", "initial-columns", old_name)
        for old_col, new_col in sorted(names.items()):
            a, b = old["columns"][old_col], new["columns"][new_col]
            require(a[5:7] == b[5:7] or a[5].replace("default_generated", "").strip() ==
                    b[5].replace("default_generated", "").strip() and a[6] == b[6],
                    "Existing generated or AUTO_INCREMENT behavior changed")
            require(a[7:] == b[7:], "Existing character set or collation changes require a separate review")
            if a[1:3] != b[1:3]:
                require(a[1] in INTEGER and b[1] in INTEGER or a[1] == b[1] and a[1] in TEXT,
                        "Unsupported type conversion")
                effect(old_name, "HIGH", "value-preserving-type", old_name, column=old_col,
                       old_type=a[2], new_type=b[2])
            if a[3:5] != b[3:5]:
                effect(old_name, "MEDIUM", "null-or-default", old_name)
        old_order = [names[col] for col in sorted(names, key=lambda col: old["columns"][col][0])]
        new_order = sorted(names.values(), key=lambda col: new["columns"][col][0])
        if old_order != new_order:
            effect(old_name, "MEDIUM", "column-order", old_name)
        if old["constraints"] != new["constraints"]:
            require(not any(row[0] == "constraint" and row[-2:] == ["CHECK", "NO"] and
                            row not in old["constraints"] for row in new["constraints"]),
                    "A new CHECK constraint must enforce the condition")
            effect(old_name, "MEDIUM", "constraints", old_name)
        if old["indexes"] != new["indexes"]:
            added_only = all(new["indexes"].get(k) == v for k, v in old["indexes"].items())
            ordinary = all(index[0][1] == 1 for key, index in new["indexes"].items() if key not in old["indexes"])
            effect(old_name, "LOW" if added_only and ordinary else "MEDIUM", "indexes", old_name)
        projections[target_name] = (target_name, [
            f"CAST({qname(col)} AS DOUBLE)" if new["columns"][col][1] in ("float", "double")
            else f"HEX(CAST({qname(col)} AS BINARY))" for col in sorted(names.values())])
    require(rows(query, projections) == expected_data, "Protected rows differ from declared migration effect")
    affected = sum(hashes[t][1] for t in touched)
    require(affected <= rule["max_rows"], "Migration affected-table row limit exceeded")
    if any(hashes[t][1] >= LARGE_TABLE for t in touched):
        rank = max(rank, RANK["MEDIUM"])
    require(rank == RANK[rule["risk"]], "Declared migration risk differs from observed risk")
    # MEDIUM/HIGH 범위의 행 식별과 값은 비공개 증적으로만 유지한다.
    private_scope = {t: hashes[t] for t in sorted(touched)} if rank else {}
    # 삭제 행 집합은 테이블 전체이므로 같은 테이블의 백필 행을 요약에 중복 합산하지 않는다.
    declared_rows = {table: max(operations.values()) for table, operations in counts.items()}
    return {"risk": rule["risk"], "effects": effects, "affected_rows": affected, "declared_data_rows": declared_rows}, private_scope
