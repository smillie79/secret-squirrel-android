#!/usr/bin/env bash
# Push and run the OpenMLS native probe on a connected Android device.
# Usage: scripts/run_android_probe.sh [abi] [serial]
#   abi: arm64-v8a (default if a physical ARM64 device is attached) or x86_64
set -euo pipefail

SPIKE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUST_DIR="$SPIKE_DIR/rust"
ABI="${1:-arm64-v8a}"
SERIAL="${2:-}"

case "$ABI" in
  arm64-v8a) BIN="$RUST_DIR/target/aarch64-linux-android/release/ss_mls_probe" ;;
  x86_64) BIN="$RUST_DIR/target/x86_64-linux-android/release/ss_mls_probe" ;;
  *) echo "ERROR: abi must be arm64-v8a or x86_64" >&2; exit 2 ;;
esac
[[ -f "$BIN" ]] || { echo "ERROR: missing $BIN; run scripts/build-android.sh first" >&2; exit 1; }

ADB=(adb)
if [[ -n "$SERIAL" ]]; then
  ADB+=(-s "$SERIAL")
fi
REMOTE="/data/local/tmp/ss_mls_probe_${ABI//-/_}"
"${ADB[@]}" push "$BIN" "$REMOTE" >/dev/null
"${ADB[@]}" shell chmod 755 "$REMOTE"
"${ADB[@]}" shell "$REMOTE"
