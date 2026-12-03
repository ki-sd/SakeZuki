#!/usr/bin/env bash
set -euo pipefail

sha="$(git rev-parse HEAD)"
[[ "$sha" == "${RELEASE_SHA:?}" ]]
[[ "$(git rev-parse --is-shallow-repository)" == false ]]
[[ "$sha" == "$(git ls-remote --exit-code origin refs/heads/main | cut -f1)" ]]
git diff --quiet HEAD --
generation="$(git rev-list --first-parent --count "$sha")"
migration="$(git rev-parse "$sha:backend/src/main/resources/db/migration")"
: "${SAKEZUKI_BUILDER:?Set the preconfigured Buildx builder name}"
prefix=ghcr.io/ki-sd/sakezuki

export DOCKER_CONFIG
DOCKER_CONFIG="$(mktemp -d)"
trap 'rm -rf -- "$DOCKER_CONFIG"' EXIT
# The builder belongs to the agent. Retain its connection metadata while isolating registry login.
export BUILDX_CONFIG="${BUILDX_CONFIG:-${HOME}/.docker/buildx}"
printf '%s' "${GHCR_TOKEN:?}" | docker login ghcr.io -u "${GHCR_USER:?}" --password-stdin
docker buildx inspect "$SAKEZUKI_BUILDER" --bootstrap
work="$(mktemp -d)"
trap 'rm -rf -- "$DOCKER_CONFIG" "$work"' EXIT
git archive --format=tar "$sha" | tar -xf - -C "$work"
for kind in backend frontend; do
    args=()
    if [[ "$kind" == frontend ]]; then
        args+=(--build-arg "NEXT_PUBLIC_GOOGLE_MAPS_API_KEY=${NEXT_PUBLIC_GOOGLE_MAPS_API_KEY:-}")
    fi
    docker buildx build --builder "$SAKEZUKI_BUILDER" --platform linux/arm64 --push \
        --label "org.opencontainers.image.revision=$sha" --label "org.opencontainers.image.source=https://github.com/ki-sd/SakeZuki" \
        --tag "$prefix-$kind:$sha" --metadata-file "$work/$kind.json" "${args[@]}" "$work/$kind"
done
python3 - "$sha" "$generation" "$migration" "$work" <<'PY'
import json
import re
import sys
from pathlib import Path

sha, generation, migration, root = sys.argv[1:]
release = {"sha": sha, "generation": int(generation), "migration": migration}
for kind in ("backend", "frontend"):
    digest = json.loads((Path(root) / f"{kind}.json").read_text())["containerimage.digest"]
    if not re.fullmatch(r"sha256:[0-9a-f]{64}", digest):
        raise SystemExit("Buildx did not report a registry digest")
    release[kind] = digest
Path("sakezuki-release.json").write_text(json.dumps(release) + "\n")
PY
