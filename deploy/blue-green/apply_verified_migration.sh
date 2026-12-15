#!/usr/bin/env bash
set +x
set -euo pipefail

[[ "${SAKEZUKI_DEPLOY_ENABLED:-}" == true && "${SAKEZUKI_SCHEMA_APPROVAL_ENABLED:-}" == true ]]
[[ -n "${SAKEZUKI_SCHEMA_APPROVERS:-}" && -n "${MIGRATION_APPROVER:-}" ]]
checked="$(mktemp)"
trap 'rm -f -- "$checked"' EXIT
python3 deploy/blue-green/github_gate.py "${RELEASE_SHA:?}" > "$checked"
cmp -s -- sakezuki-release.json "$checked"
python3 - "$checked" <<'PY' | bash deploy/blue-green/ssh_release.sh sakezuki-apply-migration
import hashlib
import hmac
import json
import os
import re
import sys
from pathlib import Path

release = json.loads(Path(sys.argv[1]).read_bytes())
plan = json.loads(Path("migration-plan.json").read_bytes())
plan_id = plan.pop("id")
approver = os.environ["MIGRATION_APPROVER"]
key = Path(os.environ["MIGRATION_APPROVAL_KEY"]).read_bytes()
encode = lambda value: json.dumps(value, sort_keys=True, separators=(",", ":")).encode()
if (not re.fullmatch(r"[0-9a-f]{64}", plan_id) or hashlib.sha256(encode(plan)).hexdigest() != plan_id
        or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.@-]{0,99}", approver) or len(key) < 32
        or {k: v for k, v in plan["target"].items() if k != "slot"} != release):
    sys.exit("Migration approval does not match the verified release")
signature = hmac.digest(key, encode([plan_id, approver]), "sha256").hex()
print(json.dumps({"plan": plan_id, "approver": approver, "signature": signature, "release": release}))
PY
