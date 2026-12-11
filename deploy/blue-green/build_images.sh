#!/usr/bin/env bash
set -euo pipefail

sha="$(git rev-parse HEAD)"
[[ "$sha" == "${GITHUB_SHA:?}" && "$sha" =~ ^[0-9a-f]{40}$ ]]
[[ "$(uname -m)" == aarch64 ]]
[[ "$(docker info --format '{{.OSType}}/{{.Architecture}}')" =~ ^linux/(aarch64|arm64)$ ]]
git diff --quiet HEAD --

work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
git archive --format=tar "$sha" | tar -xf - -C "$work"

df -h "$work" "$(docker info --format '{{.DockerRootDir}}')"
for kind in backend frontend; do
    args=()
    if [[ "$kind" == frontend ]]; then
        args+=(--build-arg "NEXT_PUBLIC_GOOGLE_MAPS_API_KEY=${NEXT_PUBLIC_GOOGLE_MAPS_API_KEY:-}")
    fi
    image="sakezuki-arm64-$kind:$sha"
    docker buildx build --platform linux/arm64 --load \
        --label "org.opencontainers.image.revision=$sha" \
        --label "org.opencontainers.image.source=https://github.com/ki-sd/SakeZuki" \
        --tag "$image" "${args[@]}" "$work/$kind"
    python3 - "$image" "$sha" <<'PYCODE'
import json
import subprocess
import sys

image, sha = sys.argv[1:]
info, = json.loads(subprocess.check_output(["docker", "image", "inspect", image]))
if (info["Os"], info["Architecture"]) != ("linux", "arm64") or (
        info["Config"]["Labels"]["org.opencontainers.image.revision"] != sha):
    raise SystemExit("Unexpected image platform or revision")
for entry in info["Config"].get("Env", []):
    name = entry.split("=", 1)[0]
    if name.startswith(("MYSQL_", "AWS_", "R2_")) or name in {
        "GEMINI_API_KEY", "GOOGLE_CLIENT_SECRET", "NAVER_CLIENT_SECRET", "JWT_SECRET", "TURNSTILE_SECRET"
    }:
        raise SystemExit("Unexpected server environment key in image configuration")
PYCODE
    df -h "$work" "$(docker info --format '{{.DockerRootDir}}')"
    docker system df
done
python3 scripts/test_public_containers.py --backend-image "sakezuki-arm64-backend:$sha" \
    --frontend-image "sakezuki-arm64-frontend:$sha"
df -h "$(docker info --format '{{.DockerRootDir}}')"
