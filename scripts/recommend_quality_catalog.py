"""Project a fixed, review-only V2 seed sample without loading or exporting a database."""
import hashlib
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
SEED = ROOT / "backend/src/main/resources/db/migration/V2__initial_seed.sql"
FIELDS = {
    "SAKE": ("no", "brewery_no", "name_ja", "name_ko", "sake_type", "rice", "rice_ko",
             "sake_meter_value", "acidity", "polishing_ratio", "alcohol_percentage"),
    "BREWERY": ("no", "prefecture"),
    "SAKE_RECOMMEND_PROFILE": ("sake_no", "sake_meter_min", "sake_meter_max", "acidity_min", "acidity_max",
                               "polishing_ratio_min", "polishing_ratio_max"),
}
STYLES = ("純米酒", "純米吟醸酒", "純米大吟醸酒", "本醸造酒")
LITERAL = re.compile(r"'(?:\\.|''|[^'\\])*'|NULL|-?\d+(?:\.\d+)?")
CONTACT = re.compile(r"https?://|www\.|@|[\x00-\x1f\x7f]|(?:\+\d{1,3}[- ])?\d{2,4}[- ]\d{2,4}[- ]\d{4}", re.I)


def value(raw):
    if raw == "NULL":
        return None
    if not raw.startswith("'"):
        return raw
    # MySQL 덤프 인용과 제어 문자를 복원해 출력 허용 필드에서 다시 검증한다.
    escapes = {"0": "\0", "b": "\b", "n": "\n", "r": "\r", "t": "\t", "Z": "\x1a"}
    return re.sub(r"''|\\.", lambda m: "'" if m[0] == "''" else escapes.get(m[0][1], m[0][1]), raw[1:-1])


def project_rows(sql):
    tables = {table: [] for table in FIELDS}
    for line in sql.splitlines():
        statement = re.fullmatch(r"INSERT INTO `(\w+)` \(([^)]+)\) VALUES (.*);", line)
        if not statement or statement[1] not in FIELDS:
            continue
        table, columns, rows = statement.groups()
        columns = re.findall(r"`(\w+)`", columns)
        keep = {columns.index(name): name for name in FIELDS[table]}
        position = 0
        while position < len(rows):
            if rows[position] != "(":
                raise ValueError("Unexpected seed tuple")
            position += 1
            result = {}
            for index in range(len(columns)):
                literal = LITERAL.match(rows, position)
                delimiter = "," if index + 1 < len(columns) else ")"
                if not literal or rows[literal.end():literal.end() + 1] != delimiter:
                    raise ValueError("Unexpected seed literal")
                if index in keep:
                    result[keep[index]] = value(literal[0])
                position = literal.end() + 1
            tables[table].append(result)
            if position < len(rows):
                if rows[position] != ",":
                    raise ValueError("Unexpected seed delimiter")
                position += 1
    if not all(tables.values()):
        raise ValueError("Missing required seed tables")
    return tables


def stratum(profile):
    lo = profile["sake_meter_min"]
    hi = profile["sake_meter_max"]
    acid_lo = profile["acidity_min"]
    acid_hi = profile["acidity_max"]
    if None in (lo, hi, acid_lo, acid_hi):
        return "missing"
    if float(hi) <= -4 and 0 < float(acid_hi) <= 1.6:
        return "sweet_signal"
    if float(lo) >= 5 and 1.3 <= float(acid_lo) <= float(acid_hi) <= 2:
        return "dry_signal"
    return "other"


def build_fixture(seed=SEED):
    raw = seed.read_bytes()
    tables = project_rows(raw.decode("utf-8"))
    profiles = {row["sake_no"]: row for row in tables["SAKE_RECOMMEND_PROFILE"]}
    breweries = {row["no"]: row["prefecture"] for row in tables["BREWERY"]}
    product_fields = set(FIELDS["SAKE"]) - {"no", "brewery_no"}
    ordered = sorted(tables["SAKE"], key=lambda row: hashlib.sha256(row["no"].encode()).digest())
    selected, brewery_counts = [], {}
    for style in STYLES:
        for bucket, size in (("sweet_signal", 1), ("dry_signal", 3), ("missing", 4), ("other", 10)):
            count = 0
            for product in ordered:
                no, brewery = product["no"], product["brewery_no"]
                profile = profiles.get(no)
                strings = [product[field] for field in sorted(product_fields)] + [breweries.get(brewery)]
                if (product["sake_type"] != style or not product["name_ja"] or not profile
                        or stratum(profile) != bucket or brewery_counts.get(brewery, 0) >= 2
                        or any(CONTACT.search(text) for text in strings if text)):
                    continue
                selected.append({**product, "prefecture": breweries.get(brewery),
                                 "profile": {k: v for k, v in profile.items() if k != "sake_no"}})
                brewery_counts[brewery] = brewery_counts.get(brewery, 0) + 1
                count += 1
                if count == size:
                    break
            if count != size:
                raise ValueError("Insufficient V2 sample coverage")
    selected.sort(key=lambda row: int(row["no"]))
    return {
        "source": "Flyway V2__initial_seed.sql",
        "sourceSha256": hashlib.sha256(raw).hexdigest(),
        "externalTransferApproval": "PENDING",
        "distribution": {
            "products": len(selected), "breweries": len(brewery_counts),
            "regions": len({row["prefecture"] for row in selected if row["prefecture"]}),
            "byStyle": {style: sum(row["sake_type"] == style for row in selected) for style in STYLES},
            "byTasteEvidence": {key: sum(stratum(row["profile"]) == key for row in selected)
                                for key in ("sweet_signal", "dry_signal", "missing", "other")},
            "missing": {key: sum(not row[key] for row in selected)
                        for key in ("name_ko", "sake_meter_value", "acidity", "polishing_ratio",
                                    "alcohol_percentage", "prefecture")},
            "profileMissing": {key: sum(row["profile"][key] is None for row in selected)
                               for key in ("sake_meter_min", "acidity_min", "polishing_ratio_min")},
        },
        "products": selected,
    }


def fixture_bytes(fixture):
    return (json.dumps(fixture, ensure_ascii=False, sort_keys=True, separators=(",", ":")) + "\n").encode("utf-8")


if __name__ == "__main__":
    # stdout에는 검토용 allowlist 필드만 쓴다. 원본 덤프와 이미지 URL은 내보내지 않는다.
    import sys
    sys.stdout.buffer.write(fixture_bytes(build_fixture()))
