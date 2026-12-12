#!/usr/bin/env bash
set -euo pipefail

sha="$(git rev-parse HEAD)"
[[ "${GITHUB_EVENT_NAME:-}" == push && "${GITHUB_REF:-}" == refs/heads/main ]]
[[ "${GITHUB_REPOSITORY,,}" == ki-sd/sakezuki && "$sha" == "${GITHUB_SHA:?}" ]]
[[ "${GITHUB_RUN_ID:?}" =~ ^[1-9][0-9]*$ && "${GITHUB_RUN_ATTEMPT:?}" =~ ^[1-9][0-9]*$ ]]
[[ "$(git rev-parse --is-shallow-repository)" == false ]]
git diff --quiet HEAD --

check_main() {
    [[ "$sha" == "$(git ls-remote --exit-code origin refs/heads/main | cut -f1)" ]]
}

check_main
export DOCKER_CONFIG
DOCKER_CONFIG="$(mktemp -d)"
trap 'rm -rf -- "$DOCKER_CONFIG"' EXIT
printf '%s' "${GHCR_TOKEN:?}" | docker login ghcr.io -u "${GITHUB_ACTOR:?}" --password-stdin
unset GHCR_TOKEN

generation="$(git rev-list --first-parent --count "$sha")"
migration="$(git rev-parse "$sha:backend/src/main/resources/db/migration")"
for kind in backend frontend; do
    check_main
    target="ghcr.io/ki-sd/sakezuki-$kind:$sha-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
    docker tag "sakezuki-arm64-$kind:$sha" "$target"
    docker push "$target" | tee "$DOCKER_CONFIG/$kind.log"
done
check_main
python3 - "$sha" "$generation" "$migration" <<'PYCODE'
import json
import os
from pathlib import Path
import re
import sys

sha, generation, migration = sys.argv[1:]
release = {"sha": sha, "generation": int(generation), "migration": migration}
images = {}
for kind in ("backend", "frontend"):
    log = (Path(os.environ["DOCKER_CONFIG"]) / f"{kind}.log").read_text()
    digests = re.findall(r"^\S+: digest: (sha256:[0-9a-f]{64}) size: \d+$", log, re.MULTILINE)
    if len(digests) != 1:
        raise SystemExit("Registry did not report a supported digest")
    digest, = digests
    release[kind] = digest
    images[kind] = {"ref": f"ghcr.io/ki-sd/sakezuki-{kind}@{digest}", "revision": sha}
manifest = {"schema": 1, "repository": os.environ["GITHUB_REPOSITORY"],
            "run_id": int(os.environ["GITHUB_RUN_ID"]), "run_attempt": int(os.environ["GITHUB_RUN_ATTEMPT"]),
            "release": release, "images": images}
Path("release-manifest.json").write_text(json.dumps(manifest) + "\n")
PYCODE
