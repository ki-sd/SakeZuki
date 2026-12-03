#!/usr/bin/env bash
set -euo pipefail

# Based on the verified SakeZuki standalone installer (SHA-256 below).
# 04ca2e146f1c712972f82f38d6897ba8c1b125489a2b0ce58f887430121f33b1
if [[ -d /workspace/sakezuki-dev ]]; then
    default_parent=/workspace/sakezuki-dev/impeccable
else
    default_parent=${XDG_CACHE_HOME:-"$HOME/.cache"}/sakezuki/impeccable
fi
parent=${1:-"$default_parent"}
repo=${2:-.}
skill_version=4.13.0
engine_version=0.1.34
skill_sha=5a807fd27cc5fee9cca1a9c5894cd1198ab76c0e4d620b4754cd9018467a0c26
release=https://github.com/pbakaus/impeccable/releases/download
phase="platform and repository check"
stage=""

cleanup() {
    local status=$?
    if [[ -n "$stage" ]]; then rm -rf -- "$stage"; fi
    if (( status != 0 )); then
        printf 'Impeccable setup stopped at %s (exit %s). Repair that step and rerun.\n' "$phase" "$status" >&2
        printf 'See docs/development/IMPECCABLE.md for network diagnostics and manual review.\n' >&2
    fi
}
trap cleanup EXIT

case "$(uname -s):$(uname -m)" in
    Linux:x86_64)  platform=linux-x64;    engine_sha=dddba483298f6c8f9c816983576aa0b9c6df2e6d65037871c750e724618da12f ;;
    Linux:aarch64|Linux:arm64)
                   platform=linux-arm64;  engine_sha=e3fea33c3726a8cb962edd69dc058bece2c41f35e7036f16bffca91728cc87f9 ;;
    Darwin:x86_64) platform=darwin-x64;   engine_sha=d055ceb45a201c82f233c8d1ac29c74eee3d8176af2c5d21709db3ae113116e5 ;;
    Darwin:arm64)  platform=darwin-arm64; engine_sha=da9307c7501f3678dbd8f55dcdae031f7742c730e9a3e40695af7019aa4b7284 ;;
    *)
        printf 'Use Linux or macOS on x64/arm64. On Windows, run this installer in WSL.\n' >&2
        exit 1
        ;;
esac
asset="impeccable-$platform"
for tool in python3 git; do
    command -v "$tool" >/dev/null || { printf 'Required command: %s\n' "$tool" >&2; exit 1; }
done
repo="$(git -C "$repo" rev-parse --show-toplevel)"
parent="$(python3 - "$parent" "$repo" <<'PY'
import sys
from pathlib import Path

parent, repo = (Path(value).resolve() for value in sys.argv[1:])
if parent == repo or repo in parent.parents:
    raise SystemExit("Choose an Impeccable cache directory outside the repository.")
print(parent)
PY
)"
target="$parent/skill-$skill_version-engine-$engine_version"

verify_checksum() {
    python3 - "$1" "$2" <<'PY'
import hashlib
import sys

expected, path = sys.argv[1:]
digest = hashlib.sha256()
with open(path, "rb") as artifact:
    for chunk in iter(lambda: artifact.read(1024 * 1024), b""):
        digest.update(chunk)
actual = digest.hexdigest()
if actual != expected:
    raise SystemExit(f"SHA-256 mismatch for {path}: expected {expected}, got {actual}")
PY
}

verify_distribution() {
    local base=$1
    phase="official skill ZIP SHA-256"
    verify_checksum "$skill_sha" "$base/universal.zip"
    phase="official $asset SHA-256"
    verify_checksum "$engine_sha" "$base/engine"
}

materialize_skill() {
    python3 - "$1" "$2" <<'PY'
import os
import stat
import sys
import zipfile
from pathlib import Path, PurePosixPath

base = Path(sys.argv[1])
mode = sys.argv[2]
prefix = ".agents/skills/impeccable/"
skill_root = base / "skill"
expected_files = set()
expected_dirs = {skill_root}
with zipfile.ZipFile(base / "universal.zip") as release:
    for entry in release.infolist():
        if entry.is_dir() or not entry.filename.startswith(prefix):
            continue
        relative = PurePosixPath(entry.filename[len(prefix):])
        if not relative.parts or relative.is_absolute() or ".." in relative.parts:
            raise SystemExit(f"Invalid skill archive path: {entry.filename}")
        if stat.S_ISLNK(entry.external_attr >> 16):
            raise SystemExit(f"Unexpected symlink in skill archive: {entry.filename}")
        path = skill_root.joinpath(*relative.parts)
        data = release.read(entry)
        if mode == "extract":
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        else:
            expected_files.add(path)
            parent = path.parent
            while parent != skill_root:
                expected_dirs.add(parent)
                parent = parent.parent
            if path.resolve() != path.absolute() or not path.is_file() or path.read_bytes() != data:
                raise SystemExit(f"Installed skill file differs from the verified release: {relative}")

if mode == "verify":
    if skill_root.is_symlink() or not skill_root.is_dir():
        raise SystemExit("Installed skill directory is missing or is a symlink.")
    expected_top = {"universal.zip", "engine", "run", "skill", "state"}
    for entry in base.iterdir():
        if entry.is_symlink():
            raise SystemExit(f"Unexpected symlink in cached installation: {entry.name}")
        if entry.name not in expected_top:
            raise SystemExit(f"Unexpected entry in cached installation: {entry.name}")
    for root, dirs, files in os.walk(skill_root, followlinks=False):
        root_path = Path(root)
        for name in dirs:
            dir_path = root_path / name
            if dir_path.is_symlink():
                raise SystemExit(f"Unexpected symlink in installed skill directory: {dir_path.relative_to(skill_root)}")
            if dir_path not in expected_dirs:
                raise SystemExit(f"Unexpected directory in installed skill directory: {dir_path.relative_to(skill_root)}")
        for name in files:
            file_path = root_path / name
            if file_path.is_symlink():
                raise SystemExit(f"Unexpected symlink in installed skill directory: {file_path.relative_to(skill_root)}")
            if file_path not in expected_files:
                raise SystemExit(f"Unexpected file in installed skill directory: {file_path.relative_to(skill_root)}")
PY
}

write_runner() {
    cat <<'RUN'
#!/usr/bin/env bash
set -euo pipefail
directory="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
unset IMPECCABLE_SKILL_DIR IMPECCABLE_SELF
export IMPECCABLE_BIN="$directory/engine"
export IMPECCABLE_HOME="$directory/state"
export DO_NOT_TRACK=1
exec "$directory/skill/scripts/impeccable" "$@"
RUN
}

if [[ ! -e "$target" && ! -L "$target" ]]; then
    phase="create installation staging directory"
    command -v curl >/dev/null || { printf 'Required command for download: curl\n' >&2; exit 1; }
    mkdir -p "$parent"
    stage="$(mktemp -d "$parent/.install.XXXXXX")"
    phase="download official skill $skill_version"
    curl --proto '=https' --proto-redir '=https' --fail --silent --show-error --location \
        --retry 2 --connect-timeout 10 --max-time 120 \
        "$release/skill-v$skill_version/universal.zip" -o "$stage/universal.zip"
    phase="download official engine $engine_version ($asset)"
    curl --proto '=https' --proto-redir '=https' --fail --silent --show-error --location \
        --retry 2 --connect-timeout 10 --max-time 120 \
        "$release/engine-v$engine_version/$asset" -o "$stage/engine"
    verify_distribution "$stage"

    phase="extract official skill"
    materialize_skill "$stage" extract
    mkdir "$stage/state"
    write_runner > "$stage/run"
    chmod 0755 "$stage/skill/scripts/impeccable" "$stage/engine" "$stage/run"

    phase="publish verified files to the developer cache"
    python3 - "$stage" "$target" <<'PY'
import errno
import os
import sys

try:
    os.rename(sys.argv[1], sys.argv[2])
except OSError as error:
    # A completed concurrent installation already occupies this path.
    if error.errno not in (errno.EEXIST, errno.ENOTEMPTY):
        raise
PY
fi

phase="cached installation integrity"
[[ ! -L "$target" && -d "$target" && ! -L "$target/engine" && ! -L "$target/run" && ! -L "$target/state" && -d "$target/state" ]]
verify_distribution "$target"
materialize_skill "$target" verify
write_runner | cmp -s - "$target/run"

phase="skill and engine compatibility check"
grep -Fxq "  version: $skill_version" "$target/skill/SKILL.md"
[[ "$(< "$target/skill/scripts/VERSION")" == "$engine_version" ]]
grep -Fxq "$engine_version $asset $engine_sha" "$target/skill/scripts/engine-checksums.txt"
[[ -x "$target/run" && -x "$target/engine" && -x "$target/skill/scripts/impeccable" ]]
[[ "$("$target/run" engine-probe)" == "impeccable-engine $engine_version" ]]
printf '%s/run\n' "$target"
