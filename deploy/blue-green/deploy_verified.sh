#!/usr/bin/env bash
set +x
set -euo pipefail

[[ "${SAKEZUKI_DEPLOY_ENABLED:-}" == true ]]
rm -f -- migration-plan.json migration-plan.tmp
checked="$(mktemp)"
trap 'rm -f -- "$checked" migration-plan.tmp' EXIT

# Publication and manifest validation must precede even the read-only status request.
python3 deploy/blue-green/github_gate.py "${RELEASE_SHA:?}" > "$checked"
cmp -s -- sakezuki-release.json "$checked"
state="$(bash deploy/blue-green/ssh_release.sh sakezuki-status </dev/null)"
read -r active current_tree < <(python3 -c 'import json, sys; a=json.loads(sys.stdin.read().splitlines()[-1])["active"]; print(a["sha"], a["migration"])' <<< "$state")
if [[ "$active" == "$RELEASE_SHA" ]]; then
    echo "Release is already active"
    exit 0
fi

python3 deploy/blue-green/github_gate.py "$RELEASE_SHA" > "$checked"
cmp -s -- sakezuki-release.json "$checked"
target_tree="$(python3 -c 'import json,sys; print(json.load(sys.stdin)["migration"])' < "$checked")"
if [[ "$current_tree" == "$target_tree" ]]; then
    bash deploy/blue-green/ssh_release.sh sakezuki-deploy < "$checked"
    exit 0
fi
if [[ "${SAKEZUKI_SCHEMA_APPROVAL_ENABLED:-}" != true || -z "${SAKEZUKI_SCHEMA_APPROVERS:-}" ]]; then
    echo "Migration tree changed; approved schema pipeline is disabled" >&2
    exit 1
fi
bash deploy/blue-green/ssh_release.sh sakezuki-plan-migration < "$checked" > migration-plan.tmp
python3 -c 'import json,sys; p=json.load(sys.stdin); sys.exit(0 if p["target"]["sha"] == sys.argv[1] and p["target"]["migration"] == sys.argv[2] else 1)' "$RELEASE_SHA" "$target_tree" < migration-plan.tmp
mv migration-plan.tmp migration-plan.json
