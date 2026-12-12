#!/usr/bin/env python3
"""Verify a v2 recovery export and emit SQL for an offline restore on the revised V27 schema."""
import argparse
import hashlib
import json
import re
from pathlib import Path


def token(value, pattern=r"[A-Za-z0-9._-]{1,32}"):
    if not isinstance(value, str) or not re.fullmatch(pattern, value):
        raise ValueError("Invalid recovery identifier")
    return "'" + value + "'"


def epoch(value, nullable=False):
    if nullable and value is None:
        return "NULL"
    if type(value) is not int or not 0 < value < 2**63:
        raise ValueError("Invalid recovery number")
    return str(value)


def data(raw):
    lines = raw.decode("utf-8").splitlines()
    if not lines:
        raise ValueError("Missing recovery header")
    header = json.loads(lines[0])
    if header.get("kind") != "header" or header.get("version") != 2:
        raise ValueError("Expected recovery format v2")
    return epoch(header.get("captured")), [json.loads(line) for line in lines[1:]]


def prepare(raw, digest, fallback_days, not_before):
    if hashlib.sha256(raw).hexdigest() != digest.lower():
        raise ValueError("Recovery checksum mismatch")
    captured, records = data(raw)
    if int(captured) < int(epoch(not_before)):
        raise ValueError("Recovery export predates the trusted watermark")
    if not 1 <= fallback_days <= 3660:
        raise ValueError("Invalid recovery fallback period")
    lines = ["""
CREATE TEMPORARY TABLE replay_withdrawal (
    member_no BIGINT PRIMARY KEY, lifecycle_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin UNIQUE, confirmed BIGINT,
    policy VARCHAR(32), benefit_until BIGINT, evidence_until BIGINT, target BIGINT
);
CREATE TEMPORARY TABLE replay_benefit (
    provider VARCHAR(8), key_version VARCHAR(24), digest BINARY(32),
    lifecycle_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    until_epoch BIGINT, policy VARCHAR(32), PRIMARY KEY(provider,key_version,digest,lifecycle_id)
);
CREATE TEMPORARY TABLE replay_assertion (valid BOOLEAN NOT NULL CHECK(valid=TRUE));
START TRANSACTION;
"""]
    for row in records:
        if row["kind"] == "withdrawal":
            values = [epoch(row["member"]), token(row["lifecycle"], r"[a-fA-F0-9]{64}"), epoch(row["confirmed"]),
                      "NULL" if row["policy"] is None else token(row["policy"]),
                      *(epoch(row[field], True) for field in ("benefit_until", "evidence_until", "target"))]
            lines.append(f"INSERT INTO replay_withdrawal VALUES ({','.join(values)});")
        elif row["kind"] == "benefit":
            values = [token(row["provider"], r"GOOGLE|NAVER"), token(row["key_version"], r"[a-z0-9]{1,24}"),
                      "UNHEX(" + token(row["digest"], r"[a-fA-F0-9]{64}") + ")",
                      token(row["lifecycle"], r"[a-fA-F0-9]{64}"),
                      epoch(row["until"], True), token(row["policy"])]
            lines.append(f"INSERT INTO replay_benefit VALUES ({','.join(values)});")
        else:
            raise ValueError("Unknown recovery record")
    fallback = int(captured) + fallback_days * 86400
    lines.append(f"""
-- A member number from a different restore lineage must never be treated as the erased member.
INSERT INTO replay_assertion
SELECT NOT EXISTS(SELECT 1 FROM replay_withdrawal r JOIN MEMBER m ON m.no=r.member_no
    WHERE m.lifecycle_id<>r.lifecycle_id);
INSERT INTO replay_assertion
SELECT NOT EXISTS(SELECT 1 FROM replay_withdrawal r JOIN MEMBER_WITHDRAWAL w USING(member_no)
    WHERE w.lifecycle_id<>r.lifecycle_id);
UPDATE MEMBER m JOIN replay_withdrawal r ON r.member_no=m.no AND r.lifecycle_id=m.lifecycle_id
SET m.status='WITHDRAWN';
UPDATE AUTH_TOKEN_FAMILY f JOIN replay_withdrawal r ON r.member_no=f.member_no
SET f.revoked=TRUE,f.revoked_at_epoch=COALESCE(f.revoked_at_epoch,UNIX_TIMESTAMP()),f.revoke_reason='MEMBER_WITHDRAWAL';
INSERT INTO MEMBER_WITHDRAWAL(member_no,lifecycle_id,confirmed_epoch,receipt_expires_epoch,policy_version,
                              benefit_until,evidence_until,physical_delete_after_epoch)
SELECT r.member_no,r.lifecycle_id,r.confirmed,r.confirmed,r.policy,r.benefit_until,r.evidence_until,r.target
FROM replay_withdrawal r JOIN MEMBER m ON m.no=r.member_no AND m.lifecycle_id=r.lifecycle_id
ON DUPLICATE KEY UPDATE benefit_until=COALESCE(r.benefit_until,MEMBER_WITHDRAWAL.benefit_until),
    cleanup_status='PENDING',stage='SCRUB',generation=MEMBER_WITHDRAWAL.generation+1,
    lease_owner=NULL,lease_until=NULL,attempts=0,due_epoch=0,failure_code=NULL,completed_epoch=NULL;
-- Replace the historic snapshot with the sealed current benefit state. Already expired rows stay expired.
DELETE FROM SOCIAL_INITIAL_BENEFIT;
INSERT INTO SOCIAL_INITIAL_BENEFIT(provider,key_version,digest,member_lifecycle_id,expires_epoch,policy_version)
SELECT provider,key_version,digest,lifecycle_id,expires_epoch,policy FROM (
    SELECT b.provider,b.key_version,b.digest,b.lifecycle_id,b.policy,
           CASE WHEN b.until_epoch IS NOT NULL THEN b.until_epoch
                WHEN m.no IS NOT NULL AND w.member_no IS NULL THEN NULL
                ELSE COALESCE(w.benefit_until,{fallback}) END AS expires_epoch
    FROM replay_benefit b LEFT JOIN MEMBER m ON m.lifecycle_id=b.lifecycle_id
    LEFT JOIN replay_withdrawal w ON w.lifecycle_id=b.lifecycle_id
) restored
WHERE expires_epoch IS NULL OR expires_epoch>UNIX_TIMESTAMP();
COMMIT;
SELECT w.cleanup_status,COUNT(*) FROM MEMBER_WITHDRAWAL w
JOIN replay_withdrawal r ON r.lifecycle_id=w.lifecycle_id GROUP BY w.cleanup_status;
""")
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    parser.add_argument("--sha256", required=True, help="Digest from the separately verified manifest")
    parser.add_argument("--not-before-epoch", required=True, type=int,
                        help="Latest required activity watermark from the independently verified manifest")
    parser.add_argument("--active-fallback-days", required=True, type=int,
                        help="Approved maximum for bindings whose owner was created after the restored snapshot")
    args = parser.parse_args()
    try:
        print(prepare(args.bundle.read_bytes(), args.sha256, args.active_fallback_days, args.not_before_epoch), end="")
    except (ValueError, TypeError, KeyError, OSError) as error:
        parser.exit(2, f"Recovery export rejected: {type(error).__name__}\n")


if __name__ == "__main__":
    main()
