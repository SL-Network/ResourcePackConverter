#!/usr/bin/env bash
# Launch a real Minecraft client against one resource pack and score logs/latest.log.
# Usage:
#   ./harness/run_client.sh <version> <pack-dir-or-zip>
#   ./harness/run_client.sh --self-test <version>
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VENV="$ROOT/.cache/client-venv"
REQ="$ROOT/harness/requirements-client.txt"
PY="$VENV/bin/python"

usage() {
  echo "Usage: $0 <version> <pack-dir-or-zip>" >&2
  echo "       $0 --self-test <version>" >&2
  exit 2
}

if [[ $# -lt 1 ]]; then
  usage
fi

SELF=0
if [[ "$1" == "--self-test" ]]; then
  [[ $# -eq 2 ]] || usage
  SELF=1
  VERSION="$2"
elif [[ $# -eq 2 ]]; then
  VERSION="$1"
  PACK="$2"
else
  usage
fi

if [[ ! -x "$PY" ]]; then
  python3 -m venv "$VENV"
fi
if ! "$PY" -c "import minecraft_launcher_lib" >/dev/null 2>&1; then
  "$PY" -m pip install -r "$REQ"
fi

run_py() {
  if [[ -z "${DISPLAY:-}" ]]; then
    if [[ "$VERSION" == 26.* ]]; then
      echo "[client] 26.x needs a real DISPLAY (Vulkan). Refusing software Vulkan." >&2
      exit 2
    fi
    if ! command -v xvfb-run >/dev/null 2>&1; then
      echo "[client] no DISPLAY and xvfb-run is not installed" >&2
      exit 2
    fi
    xvfb-run -a -s "-screen 0 854x480x24" \
      env LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null \
      "$PY" "$ROOT/harness/client_launch.py" "$@"
  else
    ALSOFT_DRIVERS="${ALSOFT_DRIVERS:-null}" \
      "$PY" "$ROOT/harness/client_launch.py" "$@"
  fi
}

if [[ "$SELF" -eq 1 ]]; then
  run_py --self-test --version "$VERSION"
else
  run_py --version "$VERSION" --pack "$PACK"
fi
