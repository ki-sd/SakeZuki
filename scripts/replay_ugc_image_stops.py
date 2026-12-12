#!/usr/bin/env python3
"""Verify a UGC stop bundle and generate SQL for an isolated V28 restore."""
import argparse
import datetime
import hashlib
import json
from pathlib import Path
import re


def statements(bundle, expected_sha256):
    if hashlib.sha256(bundle).hexdigest() != expected_sha256:
        raise ValueError("bundle checksum mismatch")
    records = [json.loads(line) for line in bundle.decode("utf-8").splitlines()]
    if not records or records[0] != {"format": "sakezuki-ugc-image-stops", "version": 1}:
        raise ValueError("unsupported bundle format")
    keys = set()
    result = ["START TRANSACTION;"]
    for row in records[1:]:
        if set(row) != {"asset", "sakeNo", "reason", "stoppedAt"}:
            raise ValueError("invalid stop record")
        asset, sake, reason, stopped = (row[name] for name in ("asset", "sakeNo", "reason", "stoppedAt"))
        if not isinstance(asset, str) or not re.fullmatch(r"[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}", asset):
            raise ValueError("invalid asset UUID")
        if type(sake) is not int or not 0 <= sake <= 2**63 - 1 or reason not in ("RIGHTS", "PRIVACY", "REPORT"):
            raise ValueError("invalid scope or reason")
        if not isinstance(stopped, str) or not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{6}", stopped):
            raise ValueError("invalid stop timestamp")
        if datetime.datetime.fromisoformat(stopped).year < 1000 or (asset, sake) in keys:
            raise ValueError("invalid or repeated stop record")
        keys.add((asset, sake))
        result.append("INSERT INTO UGC_IMAGE_STOP(root_or_asset,sake_no,reason_code,stopped_at) "
                      f"VALUES ('{asset}',{sake},'{reason}','{stopped}') "
                      "ON DUPLICATE KEY UPDATE stopped_at=LEAST(stopped_at,VALUES(stopped_at));")
    result.append("COMMIT;")
    return "\n".join(result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    parser.add_argument("--sha256", required=True)
    args = parser.parse_args()
    try:
        print(statements(args.bundle.read_bytes(), args.sha256))
    except (OSError, ValueError, TypeError) as failure:
        parser.exit(1, f"Invalid recovery export: {failure}\n")


if __name__ == "__main__":
    main()
