#!/usr/bin/env bash
set -euo pipefail
case "${1:-}" in sakezuki-status|sakezuki-deploy|sakezuki-plan-migration|sakezuki-apply-migration) ;; *) exit 2 ;; esac
exec ssh -T -o BatchMode=yes -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes \
    -o UserKnownHostsFile="${OCI_KNOWN_HOSTS:?}" -o GlobalKnownHostsFile=/dev/null \
    -o ConnectTimeout=10 -o ServerAliveInterval=15 -o ServerAliveCountMax=3 \
    -i "${OCI_KEY:?}" -l "${OCI_USER:?}" "${SAKEZUKI_OCI_HOST:?}" "$1"
