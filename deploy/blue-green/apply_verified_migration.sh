#!/usr/bin/env bash
set +x
set -euo pipefail

[[ "${SAKEZUKI_DEPLOY_ENABLED:-}" == true && "${SAKEZUKI_SCHEMA_APPROVAL_ENABLED:-}" == true ]]
[[ -n "${SAKEZUKI_SCHEMA_APPROVERS:-}" && -n "${MIGRATION_APPROVER:-}" ]]
checked="$(mktemp)"
trap 'rm -f -- "$checked" migration-result.tmp' EXIT
python3 deploy/blue-green/github_gate.py "${RELEASE_SHA:?}" > "$checked"
cmp -s -- sakezuki-release.json "$checked"
rm -f -- migration-result.json
set +e
python3 - "$checked" <<'PY' | bash deploy/blue-green/ssh_release.sh sakezuki-apply-migration > migration-result.tmp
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
status=$?
set -e
if [[ "$status" == 255 ]]; then
    # SSH 응답이 유실돼도 쓰기 명령은 재전송하지 않는다. 이미 완료된 동일 계획만 인정한다.
    bash deploy/blue-green/ssh_release.sh sakezuki-status </dev/null |
        python3 -c '
import json, sys
state = json.load(sys.stdin)
result = state["last_schema_change"]
if state["active"] != result["target"]:
    sys.exit("Approved schema release is no longer active")
print(json.dumps(result))
' > migration-result.tmp
else
    [[ "$status" == 0 ]]
fi
python3 -c '
import json, sys
plan = json.load(open("migration-plan.json"))
result = json.load(sys.stdin)
if result.get("plan") != plan["id"] or result.get("target") != plan["target"] or result.get("phase") != "completed":
    sys.exit("No matching completed schema migration")
' < migration-result.tmp
mv migration-result.tmp migration-result.json
echo "Approved schema release is active and verified"
