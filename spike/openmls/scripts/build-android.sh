#!/usr/bin/env bash
# Build the OpenMLS evaluation spike for Android arm64-v8a and x86_64 and
# regenerate production UniFFI bindings and record the build inputs.
set -euo pipefail

SPIKE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUST_DIR="$SPIKE_DIR/rust"
OUT_LIBS="$SPIKE_DIR/jniLibs"
OUT_BINDINGS="$SPIKE_DIR/bindings/kotlin"

: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-}}"
if [[ -z "$ANDROID_HOME" ]]; then
  echo "ERROR: set ANDROID_HOME (Android SDK path)" >&2
  exit 1
fi

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  NDK_CANDIDATE="$(find "$ANDROID_HOME/ndk" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -1 || true)"
  if [[ -z "$NDK_CANDIDATE" ]]; then
    echo "ERROR: no Android NDK installed under $ANDROID_HOME/ndk (install ndk;28.2.13676358 or newer)" >&2
    exit 1
  fi
  export ANDROID_NDK_HOME="$NDK_CANDIDATE"
fi

export CARGO_NDK_PLATFORM="${CARGO_NDK_PLATFORM:-29}"
export CARGO_TERM_COLOR=never

echo "NDK: $ANDROID_NDK_HOME"
echo "API level: $CARGO_NDK_PLATFORM"
mkdir -p "$OUT_LIBS" "$OUT_BINDINGS"

cd "$RUST_DIR"
cargo ndk -t arm64-v8a -t x86_64 -o "$OUT_LIBS" build --release --locked
rm -rf "$OUT_BINDINGS"
mkdir -p "$OUT_BINDINGS"
cargo run --locked --quiet --features bindgen --bin uniffi-bindgen -- \
  generate --library target/x86_64-linux-android/release/libss_mls.so \
  --language kotlin --no-format --out-dir "$OUT_BINDINGS"

READELF="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
echo "Artifacts:"
sha256sum \
  "$OUT_LIBS/arm64-v8a/libss_mls.so" \
  "$OUT_LIBS/x86_64/libss_mls.so" \
  "$RUST_DIR/target/aarch64-linux-android/release/ss_mls_probe" \
  "$RUST_DIR/target/x86_64-linux-android/release/ss_mls_probe" \
  "$RUST_DIR/target/aarch64-linux-android/release/ss_mls_peer" \
  "$RUST_DIR/target/x86_64-linux-android/release/ss_mls_peer" \
  "$OUT_BINDINGS/au/com/whiterabbit/secretsquirrels/mls/ss_mls.kt"

for file in \
  "$OUT_LIBS/arm64-v8a/libss_mls.so" \
  "$OUT_LIBS/x86_64/libss_mls.so" \
  "$RUST_DIR/target/aarch64-linux-android/release/ss_mls_probe" \
  "$RUST_DIR/target/x86_64-linux-android/release/ss_mls_probe" \
  "$RUST_DIR/target/aarch64-linux-android/release/ss_mls_peer" \
  "$RUST_DIR/target/x86_64-linux-android/release/ss_mls_peer"; do
  machine="$("$READELF" -h "$file" | awk -F: '/Machine:/ {gsub(/^ +/, "", $2); print $2}')"
  aligns="$("$READELF" -lW "$file" | awk '/LOAD/ {print $NF}' | sort -u | tr '\n' ' ')"
  python3 - "$file" "$machine" "$aligns" <<'PY'
import sys
path, machine, aligns = sys.argv[1], sys.argv[2], sys.argv[3]
values = [int(value, 16) for value in aligns.split()]
status = "16K_OK" if values and min(values) >= 0x4000 else "BELOW_16K"
print(f"ABI_CHECK {path} machine={machine} load_align={aligns.strip()} {status}")
PY
done

# Same version as android.ndkVersion in tools/torrelay/torcandidate.gradle.
STRIP_NDK="$ANDROID_HOME/ndk/28.2.13676358"
[[ -d "$STRIP_NDK" ]] || STRIP_NDK="$ANDROID_NDK_HOME"
python3 "$SPIKE_DIR/../../scripts/native_receipt.py" --record "$ANDROID_NDK_HOME" --strip-ndk "$STRIP_NDK"
