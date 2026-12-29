#!/usr/bin/env bash
# Produce release-signed verification evidence for Secret Squirrel.
#
# Requires the release signing environment (values are never printed):
#   SS_KEYSTORE  path to the release keystore
#   SS_KS_PASS   keystore/key password
#   SS_KS_ALIAS  key alias (default key0)
#
# Optional:
#   EXPECTED_CERT_SHA256              production signing certificate SHA-256 (lowercase hex)
#   SS_RELEASE_TEST_SERIAL            adb serial to use (defaults to first attached device)
#   SS_ALLOW_REAL_DEVICE_RELEASE_TEST set to 1 to permit destructive release smoke install on
#                                     a non-emulator device (uninstalls the app first)
#
# Usage:
#   scripts/verify-release-evidence.sh [output.md]
#
# Exits 2 without side effects if signing credentials are unavailable, so an unsigned
# build can never be mistaken for release-signed evidence.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [[ -z "${SS_KEYSTORE:-}" || -z "${SS_KS_PASS:-}" ]]; then
  echo "BLOCKED: release signing environment is not set (SS_KEYSTORE/SS_KS_PASS)." >&2
  echo "No release-signed evidence was produced." >&2
  exit 2
fi

export SS_KS_ALIAS="${SS_KS_ALIAS:-key0}"

if [[ -n "$(git status --porcelain)" ]]; then
  echo "BLOCKED: working tree is dirty; commit the reviewed source before signing." >&2
  git status --short >&2
  exit 2
fi

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: adb is required for instrumented and release-candidate functional testing." >&2
  exit 1
fi
mapfile -t ADB_DEVICES < <(adb devices | awk 'NR>1 && $2=="device" {print $1}')
if [[ "${#ADB_DEVICES[@]}" -eq 0 ]]; then
  echo "ERROR: no attached Android device or emulator." >&2
  echo "Release evidence requires connectedDebugAndroidTest results and an install/launch/UI" >&2
  echo "functional smoke test of the signed release candidate." >&2
  exit 1
fi
SERIAL="${SS_RELEASE_TEST_SERIAL:-${ADB_DEVICES[0]}}"
if ! adb -s "$SERIAL" get-state >/dev/null 2>&1; then
  echo "ERROR: selected release-test device '$SERIAL' is not attached." >&2
  exit 1
fi
# Tests and the smoke install remove the app and its chats. Only an emulator is used by
# default so a personal device is never wiped implicitly.
if [[ "$SERIAL" != emulator-* && "${SS_ALLOW_REAL_DEVICE_RELEASE_TEST:-0}" != "1" ]]; then
  echo "ERROR: refusing to run release tests on non-emulator '$SERIAL'." >&2
  echo "Use an emulator or set SS_ALLOW_REAL_DEVICE_RELEASE_TEST=1 for a dedicated test device." >&2
  exit 1
fi
export ANDROID_SERIAL="$SERIAL"

COMMIT="$(git rev-parse HEAD)"
COMMIT_TIME="$(git show -s --format=%cI HEAD)"

# The encryption library is built separately and is not in git, so an old one would be
# packaged without any warning.
RUST_COMMIT_EPOCH="$(git log -1 --format=%ct -- spike/openmls/rust)"
for abi in arm64-v8a x86_64; do
  lib="spike/openmls/jniLibs/$abi/libss_mls.so"
  if [[ ! -f "$lib" ]]; then
    echo "BLOCKED: $lib is missing; run spike/openmls/scripts/build-android.sh" >&2
    exit 2
  fi
  if [[ "$(stat -c %Y "$lib")" -lt "$RUST_COMMIT_EPOCH" && "${SS_LIBRARY_CHECKED:-0}" != "1" ]]; then
    echo "BLOCKED: $lib is older than its source; run spike/openmls/scripts/build-android.sh" >&2
    echo "If you just rebuilt it and nothing changed, set SS_LIBRARY_CHECKED=1." >&2
    exit 2
  fi
done

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
BUILD_TOOLS="$(find "$SDK/build-tools" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1)"
APKSIGNER="$BUILD_TOOLS/apksigner"
JARSIGNER="${JAVA_HOME:+$JAVA_HOME/bin/}jarsigner"
KEYTOOL="${JAVA_HOME:+$JAVA_HOME/bin/}keytool"
if [[ ! -x "$APKSIGNER" ]]; then
  echo "BLOCKED: apksigner not found under $SDK/build-tools" >&2
  exit 2
fi
if ! command -v "$JARSIGNER" >/dev/null 2>&1 || ! command -v "$KEYTOOL" >/dev/null 2>&1; then
  echo "BLOCKED: jarsigner/keytool not found (set JAVA_HOME or PATH)." >&2
  exit 2
fi

echo "Running unit tests, lint, signed release builds and device instrumentation on $SERIAL (production messaging profile)..."
./gradlew --console=plain -PssTorCandidate=true -PssTorPlayInternal=true clean testDebugUnitTest lintDebug assembleRelease bundleRelease connectedDebugAndroidTest

# Validate reports explicitly: missing/empty/all-skipped reports, unexpected skips and
# missing mandatory named test cases must all fail evidence generation.
python3 scripts/validate_test_reports.py --self-test || {
  echo "ERROR: test-report validator self-test failed." >&2
  exit 1
}
UNIT_SUMMARY="$(python3 scripts/validate_test_reports.py unit --production)" || {
  echo "ERROR: JVM unit test report validation failed." >&2
  exit 1
}
CONNECTED_SUMMARY="$(python3 scripts/validate_test_reports.py instrumentation --production)" || {
  echo "ERROR: connected instrumentation report validation failed." >&2
  exit 1
}

LINT_REPORT="$ROOT/app/build/reports/lint-results-debug.txt"
if [[ ! -s "$LINT_REPORT" ]]; then
  echo "ERROR: lint report missing or empty: $LINT_REPORT" >&2
  exit 1
fi
LINT_COUNT="$(grep -c 'Warning:' "$LINT_REPORT" || true)"
LINT_ERRORS="$(grep -c 'Error:' "$LINT_REPORT" || true)"
if [[ "$LINT_ERRORS" != "0" ]]; then
  echo "ERROR: lint report contains $LINT_ERRORS errors." >&2
  exit 1
fi

APK="$ROOT/app/build/outputs/apk/release/app-release.apk"
AAB="$ROOT/app/build/outputs/bundle/release/app-release.aab"
[[ -f "$APK" ]] || { echo "ERROR: signed release APK missing: $APK" >&2; exit 1; }
[[ -f "$AAB" ]] || { echo "ERROR: release AAB missing: $AAB" >&2; exit 1; }

APKSIGNER_OUT="$("$APKSIGNER" verify --verbose --print-certs "$APK" 2>&1)"
echo "$APKSIGNER_OUT"
if ! grep -q "Verifies" <<<"$APKSIGNER_OUT"; then
  echo "ERROR: APK signature verification failed" >&2
  exit 1
fi
V1_SCHEME="$(sed -n 's/^Verified using v1 scheme (JAR signing): //p' <<<"$APKSIGNER_OUT" | head -n 1)"
V2_SCHEME="$(sed -n 's/^Verified using v2 scheme (APK Signature Scheme v2): //p' <<<"$APKSIGNER_OUT" | head -n 1)"
V3_SCHEME="$(sed -n 's/^Verified using v3 scheme (APK Signature Scheme v3): //p' <<<"$APKSIGNER_OUT" | head -n 1)"
# minSdk 29 supports APK Signature Scheme v3; AGP signs v3-only when both v2 and v3
# are enabled. Require v3 (and record the actual v1/v2/v3 statuses in evidence).
if [[ "$V3_SCHEME" != "true" ]]; then
  echo "ERROR: APK is not v3 signed" >&2
  exit 1
fi

CERT_SHA256="$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' <<<"$APKSIGNER_OUT" | head -n 1)"
EXPECTED_CERT_SHA256="${EXPECTED_CERT_SHA256:-b46d37be7376d7d9d4cfbfaf70839be5cb353ab248d612f0bfca60050d4a6f94}"
if [[ "$CERT_SHA256" != "$EXPECTED_CERT_SHA256" ]]; then
  echo "ERROR: APK signing certificate mismatch." >&2
  echo "  got:      $CERT_SHA256" >&2
  echo "  expected: $EXPECTED_CERT_SHA256" >&2
  echo "Set EXPECTED_CERT_SHA256 if a documented key rotation occurred." >&2
  exit 1
fi

# AAB JAR signature and certificate must match the APK's production certificate.
# -strict is deliberately omitted: Android release certificates are self-signed, which
# jarsigner -strict treats as a signer error even when the JAR is correctly signed.
JARSIGNER_OUT="$("$JARSIGNER" -verify -certs "$AAB" 2>&1 || true)"
if ! grep -q '^jar verified\.' <<<"$JARSIGNER_OUT"; then
  echo "ERROR: AAB signature verification failed" >&2
  echo "$JARSIGNER_OUT" >&2
  exit 1
fi
# keytool may exit non-zero after printing the certificate when no default keystore
# exists; parse and validate its output explicitly.
KEYTOOL_OUT="$("$KEYTOOL" -printcert -jarfile "$AAB" 2>&1 || true)"
AAB_CERT_SHA256="$(sed -n 's/^[[:space:]]*SHA256: //p' <<<"$KEYTOOL_OUT" | head -n 1 | tr -d ':[:space:]' | tr '[:upper:]' '[:lower:]')"
if [[ -z "$AAB_CERT_SHA256" ]]; then
  echo "ERROR: could not read the AAB signing certificate SHA-256 fingerprint." >&2
  echo "$KEYTOOL_OUT" >&2
  exit 1
fi
if [[ "$AAB_CERT_SHA256" != "$EXPECTED_CERT_SHA256" ]]; then
  echo "ERROR: AAB signing certificate mismatch." >&2
  echo "  got:      $AAB_CERT_SHA256" >&2
  echo "  expected: $EXPECTED_CERT_SHA256" >&2
  exit 1
fi

# Provenance must be identical in both release artifacts and match HEAD.
PROVENANCE="$(unzip -p "$APK" assets/build-provenance.txt)"
AAB_PROVENANCE="$(unzip -p "$AAB" base/assets/build-provenance.txt)"
if [[ -z "$PROVENANCE" ]]; then
  echo "ERROR: APK build-provenance asset is missing or empty." >&2
  exit 1
fi
if [[ -z "$AAB_PROVENANCE" ]]; then
  echo "ERROR: AAB build-provenance asset is missing or empty." >&2
  exit 1
fi
if [[ "$AAB_PROVENANCE" != "$PROVENANCE" ]]; then
  echo "ERROR: AAB embedded provenance does not match the APK provenance." >&2
  exit 1
fi
PROV_COMMIT="$(sed -n 's/^git_commit=//p' <<<"$PROVENANCE")"
PROV_DIRTY="$(sed -n 's/^git_dirty=//p' <<<"$PROVENANCE")"
PROV_CODE="$(sed -n 's/^version_code=//p' <<<"$PROVENANCE")"
PROV_NAME="$(sed -n 's/^version_name=//p' <<<"$PROVENANCE")"
[[ "$PROV_COMMIT" == "$COMMIT" ]] || { echo "ERROR: APK provenance commit mismatch ($PROV_COMMIT != $COMMIT)" >&2; exit 1; }
[[ "$PROV_DIRTY" == "0" ]] || { echo "ERROR: APK provenance reports dirty tree ($PROV_DIRTY)" >&2; exit 1; }

# Build-time dex check on the minified release APK: the reflection-loaded Top Secret
# class must survive R8, or Top Secret fails open to a direct connection.
if ! VERIFY_APK_JSON="$(python3 tools/torrelay/verify_apk.py --mode play-internal --apk "$APK")"; then
  echo "ERROR: verify_apk failed on the release APK:" >&2
  echo "$VERIFY_APK_JSON" >&2
  exit 1
fi

# Functional smoke test of the actual signed release candidate.
echo "Running release-candidate install/launch/first-run UI smoke test on $SERIAL..."
adb -s "$SERIAL" uninstall au.com.whiterabbit.secretsquirrels >/dev/null 2>&1 || true
adb -s "$SERIAL" install "$APK" >/dev/null
adb -s "$SERIAL" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
adb -s "$SERIAL" shell wm dismiss-keyguard >/dev/null 2>&1 || true
adb -s "$SERIAL" logcat -c
START_OUT="$(adb -s "$SERIAL" shell am start -W -n au.com.whiterabbit.secretsquirrels/.MainActivity)"
if ! grep -q "Status: ok" <<<"$START_OUT"; then
  echo "ERROR: release candidate MainActivity failed to start:" >&2
  echo "$START_OUT" >&2
  exit 1
fi
sleep 2
RELEASE_PID="$(adb -s "$SERIAL" shell pidof au.com.whiterabbit.secretsquirrels | tr -d '\r' | awk '{print $1}')"
if [[ -z "$RELEASE_PID" ]]; then
  echo "ERROR: release candidate process is not running after launch." >&2
  exit 1
fi
TOP_OUT="$(adb -s "$SERIAL" shell dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | head -n 5 || true)"
if ! grep -q "au.com.whiterabbit.secretsquirrels" <<<"$TOP_OUT"; then
  echo "ERROR: release candidate is not the resumed foreground activity." >&2
  echo "$TOP_OUT" >&2
  exit 1
fi
UI_DUMP=""
for _attempt in 1 2 3; do
  if adb -s "$SERIAL" shell uiautomator dump /sdcard/ss-release-ui.xml >/dev/null 2>&1; then
    UI_DUMP="$(adb -s "$SERIAL" shell cat /sdcard/ss-release-ui.xml 2>/dev/null || true)"
    if grep -q 'text="Get started"' <<<"$UI_DUMP"; then
      break
    fi
  fi
  sleep 1
done
adb -s "$SERIAL" shell rm -f /sdcard/ss-release-ui.xml >/dev/null 2>&1 || true
if ! grep -q 'text="Get started"' <<<"$UI_DUMP"; then
  echo "ERROR: release-candidate first-run UI did not show the expected Get started screen." >&2
  exit 1
fi
CRASH_LOG="$(adb -s "$SERIAL" logcat -d -v brief | grep -E 'FATAL EXCEPTION|Process: au\.com\.whiterabbit\.secretsquirrels' || true)"
if [[ -n "$CRASH_LOG" ]]; then
  echo "ERROR: release candidate logged a crash during the functional smoke test." >&2
  echo "$CRASH_LOG" >&2
  exit 1
fi
RELEASE_SMOKE="passed on $SERIAL — signed release APK installed, MainActivity launched (PID $RELEASE_PID), first-run Welcome UI ('Get started') rendered, no crash logged"

APK_SHA="$(sha256sum "$APK" | awk '{print $1}')"
AAB_SHA="$(sha256sum "$AAB" | awk '{print $1}')"

OUT="${1:-$ROOT/docs/release-evidence/$PROV_NAME-${COMMIT:0:12}.md}"
mkdir -p "$(dirname "$OUT")"
LIBRARY_SHA="$(sha256sum spike/openmls/jniLibs/arm64-v8a/libss_mls.so | awk '{print $1}')"

cat > "$OUT" <<EOF
# Release-signed verification evidence — Secret Squirrel $PROV_NAME ($PROV_CODE)

- Generated (UTC): $(date -u +%Y-%m-%dT%H:%M:%SZ)
- Git commit: \`$COMMIT\`
- Commit time: \`$COMMIT_TIME\`
- Working tree at build: clean (\`git_dirty=$PROV_DIRTY\`)
- Version: \`$PROV_NAME\` (build \`$PROV_CODE\`)
- JVM unit tests: $UNIT_SUMMARY
- Connected instrumentation tests (debug app): $CONNECTED_SUMMARY
- Release-candidate functional smoke test: $RELEASE_SMOKE
- Android lint: $LINT_ERRORS errors, $LINT_COUNT warnings (triage: \`docs/LINT.md\`)
- Release signing certificate SHA-256 (APK and AAB): \`$CERT_SHA256\`
- APK signature schemes: v1=$V1_SCHEME, v2=$V2_SCHEME, v3=$V3_SCHEME (v3 required; minSdk 29 permits v3-only signing)
- AAB jar signature: verified (\`jarsigner -verify -certs\`; self-signed certificate warning expected)
- AAB signing certificate SHA-256: \`$AAB_CERT_SHA256\` (matches APK and expected production certificate)
- Encryption library SHA-256 (arm64-v8a, before packaging): \`$LIBRARY_SHA\`
- APK SHA-256: \`$APK_SHA\`
- AAB SHA-256: \`$AAB_SHA\`
- Provenance asset: \`schema=echo-chamber-build-provenance-v1\`, identical in APK and AAB, commit and clean state match HEAD.
- Build-time APK identity and Top Secret dex check: PASS (\`verify_apk.py --mode play-internal\`, \`TopSecretTor\` present in the minified release dex).

## apksigner output

\`\`\`
$APKSIGNER_OUT
\`\`\`

## verify_apk output

\`\`\`
$VERIFY_APK_JSON
\`\`\`

## Provenance embedded in APK and AAB

\`\`\`
$PROVENANCE
\`\`\`

## Pre-publication confirmation

- [ ] Signature verified against the production certificate above (script enforces APK v3, AAB certificate, and cert digest).
- [ ] Provenance commit matches the reviewed branch commit, reports clean tree, and is identical in APK and AAB.
- [ ] Unit, instrumentation, lint, and release-candidate functional reports are present and passing.
- [ ] Top Secret dex check passed on the minified release APK (\`verify_apk.py\` — \`TopSecretTor\` present).
- [ ] TLS pin-set expiry **2027-12-31** reviewed; rotation scheduled and tested well before expiry (see \`docs/RELEASE-CHECKLIST.md\`).
- [ ] Published review scope is precise (static crypto review only, not a full audit), reviewed and shipped artifact hashes are pinned, and open residuals are tracked.
- [ ] Play Data Safety declaration reviewed against \`PLAY-DATA-SAFETY.md\` (Nearby transmissions, optional search, ephemeral processing included).
- [ ] One phone updated from the previous Play version, with its old chats still there.
- [ ] Top Secret checked with \`tools/tor-check\`.
- [ ] No claim of an independent audit or Signal-equivalent security for this version.
EOF

echo "Wrote release-signed evidence to $OUT"
