#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT_DIR"

if ! command -v python3 >/dev/null 2>&1; then
  echo "python3 is required to run APKSim smoke tests." >&2
  exit 2
fi

if ! command -v android >/dev/null 2>&1 && [[ -x "$HOME/.local/bin/android" ]]; then
  export PATH="$HOME/.local/bin:$PATH"
fi

BUILD_FLAG="--build"
PASS_ARGS=()
for arg in "$@"; do
  if [[ "$arg" == "--no-build" ]]; then
    BUILD_FLAG=""
  else
    PASS_ARGS+=("$arg")
  fi
done

exec python3 "$ROOT_DIR/tools/apksim/run_smoke.py" ${BUILD_FLAG:+$BUILD_FLAG} ${PASS_ARGS[@]+"${PASS_ARGS[@]}"}