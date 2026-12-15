#!/usr/bin/env bash
# Install root-owned and use an authorized_keys forced command on a dedicated account.
set -euo pipefail
case "${SSH_ORIGINAL_COMMAND:-}" in
    sakezuki-deploy) exec sudo -n /opt/sakezuki-release/release.py deploy ;;
    sakezuki-status) exec sudo -n /opt/sakezuki-release/release.py check ;;
    sakezuki-plan-migration) exec sudo -n /opt/sakezuki-release/release.py plan-migration ;;
    sakezuki-apply-migration) exec sudo -n /opt/sakezuki-release/release.py apply-migration ;;
    *) printf 'Only SakeZuki deployment commands are accepted\n' >&2; exit 1 ;;
esac
