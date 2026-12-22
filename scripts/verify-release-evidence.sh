#!/usr/bin/env bash
# Produce release-signed verification evidence for Secret Squirrel.
#
# Requires the release signing environment (values are never printed):
#   SS_KEYSTORE  path to the release keystore
#   SS_KS_PASS   keystore/key password
#   SS_KS_ALIAS  key alias (default key0)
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

COMMIT="$(git rev-parse HEAD)"
COMMIT_TIME="$(git show -s --format=%cI HEAD)"
OUT="${1:-$ROOT/docs/release-evidence/0.2.8-${COMMIT:0:12}.md}"
mkdir -p "$(dirname "$OUT")"

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
BUILD_TOOLS="$(find "$SDK/build-tools" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1)"
APKSIGNER="$BUILD_TOOLS/apksigner"
JARSIGNER="${JAVA_HOME:+$JAVA_HOME/bin/}jarsigner"
if [[ ! -x "$APKSIGNER" ]]; then
  echo "BLOCKED: apksigner not found under $SDK/build-tools" >&2
  exit 2
fi

echo "Running tests, lint and signed release builds..."
./gradlew --console=plain clean testDebugUnitTest lintDebug assembleRelease bundleRelease

if command -v adb >/dev/null 2>&1 && [[ -n "$(adb devices | awk 'NR>1 && $2==\"device\" {print $1}')" ]]; then
  echo "Running instrumented tests on attached device(s)..."
  ./gradlew --console=plain connectedDebugAndroidTest
  INSTRUMENTED="passed on $(adb devices | awk 'NR>1 && $2==\"device\" {print $1}' | paste -sd, -)"
else
  INSTRUMENTED="not run (no attached device)"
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
grep -q "Verified using v2 scheme (APK Signature Scheme v2): true" <<<"$APKSIGNER_OUT" || {
  echo "ERROR: APK is not v2 signed" >&2; exit 1; }
grep -q "Verified using v3 scheme (APK Signature Scheme v3): true" <<<"$APKSIGNER_OUT" || {
  echo "ERROR: APK is not v3 signed" >&2; exit 1; }

CERT_SHA256="$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' <<<"$APKSIGNER_OUT" | head -n 1)"
EXPECTED_CERT_SHA256="${EXPECTED_CERT_SHA256:-b46d37be7376d7d9d4cfbfaf70839be5cb353ab248d612f0bfca60050d4a6f94}"
if [[ "$CERT_SHA256" != "$EXPECTED_CERT_SHA256" ]]; then
  echo "ERROR: signing certificate mismatch." >&2
  echo "  got:      $CERT_SHA256" >&2
  echo "  expected: $EXPECTED_CERT_SHA256" >&2
  echo "Set EXPECTED_CERT_SHA256 if a documented key rotation occurred." >&2
  exit 1
fi

JARSIGNER_OUT="$("$JARSIGNER" -verify -strict -certs "$AAB" 2>&1)"
if ! grep -q "jar verified" <<<"$JARSIGNER_OUT"; then
  echo "ERROR: AAB signature verification failed" >&2
  echo "$JARSIGNER_OUT" >&2
  exit 1
fi

PROVENANCE="$(unzip -p "$APK" assets/build-provenance.txt)"
PROV_COMMIT="$(sed -n 's/^git_commit=//p' <<<"$PROVENANCE")"
PROV_DIRTY="$(sed -n 's/^git_dirty=//p' <<<"$PROVENANCE")"
PROV_CODE="$(sed -n 's/^version_code=//p' <<<"$PROVENANCE")"
PROV_NAME="$(sed -n 's/^version_name=//p' <<<"$PROVENANCE")"
[[ "$PROV_COMMIT" == "$COMMIT" ]] || { echo "ERROR: APK provenance commit mismatch ($PROV_COMMIT != $COMMIT)" >&2; exit 1; }
[[ "$PROV_DIRTY" == "0" ]] || { echo "ERROR: APK provenance reports dirty tree ($PROV_DIRTY)" >&2; exit 1; }

UNIT_COUNT="$(python3 - <<'PY'
import glob, xml.etree.ElementTree as ET
tests = failures = errors = skipped = 0
for path in glob.glob('app/build/test-results/testDebugUnitTest/*.xml'):
    root = ET.parse(path).getroot()
    tests += int(root.attrib.get('tests', 0))
    failures += int(root.attrib.get('failures', 0))
    errors += int(root.attrib.get('errors', 0))
    skipped += int(root.attrib.get('skipped', 0))
print(f"{tests} total, {failures} failures, {errors} errors, {skipped} skipped")
PY
)"
LINT_COUNT="$(grep -c 'Warning:' app/build/reports/lint-results-debug.txt || true)"
LINT_ERRORS="$(grep -c 'Error:' app/build/reports/lint-results-debug.txt || true)"
APK_SHA="$(sha256sum "$APK" | awk '{print $1}')"
AAB_SHA="$(sha256sum "$AAB" | awk '{print $1}')"

cat > "$OUT" <<EOF
# Release-signed verification evidence — Secret Squirrel 0.2.8 (10)

- Generated (UTC): $(date -u +%Y-%m-%dT%H:%M:%SZ)
- Git commit: \`$COMMIT\`
- Commit time: \`$COMMIT_TIME\`
- Working tree at build: clean (\`git_dirty=$PROV_DIRTY\`)
- Version: \`$PROV_NAME\` (build \`$PROV_CODE\`)
- Instrumented tests: $INSTRUMENTED
- JVM unit tests: $UNIT_COUNT
- Android lint: $LINT_ERRORS errors, $LINT_COUNT warnings (triage: \`docs/LINT.md\`)
- Release signing certificate SHA-256: \`$CERT_SHA256\`
- APK signature schemes: v2=true, v3=true; v1=false (per \`build.gradle\`)
- AAB jar signature: verified (\`jarsigner -verify -strict -certs\`)
- APK SHA-256: \`$APK_SHA\`
- AAB SHA-256: \`$AAB_SHA\`
- Provenance asset: \`schema=echo-chamber-build-provenance-v1\`, commit and clean state match HEAD.

## apksigner output

\`\`\`
$APKSIGNER_OUT
\`\`\`

## Provenance embedded in APK

\`\`\`
$PROVENANCE
\`\`\`

## Pre-publication confirmation

- [ ] Signature verified against the production certificate above (script enforces v2/v3 and cert digest).
- [ ] Provenance commit matches the reviewed branch commit and reports clean tree.
- [ ] Play Data Safety declaration reviewed against \`PLAY-DATA-SAFETY.md\` (Nearby transmissions, optional search, ephemeral processing included).
- [ ] Release is held until outstanding two-device physical Nearby testing is signed off.
- [ ] Do not claim operational E2EE or Signal-equivalent security for 0.2.8.
EOF

echo "Wrote release-signed evidence to $OUT"
