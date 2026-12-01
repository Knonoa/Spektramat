#!/usr/bin/env bash
# Build the pinned PRoot image on Linux (or WSL's Linux filesystem), not in the APK build.
set -euo pipefail
if [[ $# != 2 ]]; then
  printf 'Usage: %s PATH_TO_DSH_GO OUTPUT_DIR\n' "$0" >&2
  exit 2
fi
source_repo="$(realpath "$1")"
output_dir="$(realpath -m "$2")"
revision=d73c679c37b40466827e22a55b46f3e0c74ca7a1
if [[ "$(git -C "$source_repo" rev-parse HEAD)" != "$revision" ]] ||
   [[ -n "$(git -C "$source_repo" status --porcelain --untracked-files=normal -- runtime)" ]]; then
  printf 'Use a clean dsh-Go runtime tree at %s\n' "$revision" >&2
  exit 1
fi
build_cache="${XDG_CACHE_HOME:-$HOME/.cache}/spektramat/dsh-go-$revision"
mkdir -p "$build_cache" "$output_dir"
# Keep the archives/cache on Linux: WSL's Windows mount is much slower for npm and tar.
# git archive also excludes untracked user data and previously built images.
git -C "$source_repo" archive "$revision" runtime | tar -xf - -C "$build_cache"
export RUNTIME_OUT="$build_cache/out"
export UBUNTU_EXTRA=tzdata
export COMPRESS=xz
export RUNTIME_LAYERS=0
for abi in x86_64 arm64-v8a; do
  bash "$build_cache/runtime/build-runtime.sh" "$abi"
  cp -a "$RUNTIME_OUT/$abi" "$output_dir/"
done
