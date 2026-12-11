#!/usr/bin/env bash
set +x
set -euo pipefail

[[ "${SAKEZUKI_DEPLOY_ENABLED:-}" == true ]]
checked="$(mktemp)"
trap 'rm -f -- "$checked"' EXIT

# Publication and manifest validation must precede even the read-only status request.
python3 deploy/blue-green/github_gate.py "${RELEASE_SHA:?}" > "$checked"
cmp -s -- sakezuki-release.json "$checked"
state="$(bash deploy/blue-green/ssh_release.sh sakezuki-status </dev/null)"
active="$(python3 -c 'import json, sys; print(json.loads(sys.stdin.read().splitlines()[-1])["active"]["sha"])' <<< "$state")"
if [[ "$active" == "$RELEASE_SHA" ]]; then
    echo "Release is already active"
    exit 0
fi

python3 deploy/blue-green/github_gate.py "$RELEASE_SHA" > "$checked"
cmp -s -- sakezuki-release.json "$checked"
bash deploy/blue-green/ssh_release.sh sakezuki-deploy < "$checked"
