#!/usr/bin/env bash
# Run the whole-file encrypted ledger scalability benchmark on a connected emulator/device.
# Usage: run_ledger_benchmark.sh [OUTPUT_JSON]
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../../.."
: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
export ANDROID_HOME
export ANDROID_SDK_ROOT="$ANDROID_HOME"
OUT="${1:-ledger-benchmark.json}"
./gradlew -PssMlsSpike=true :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevLedgerBenchmarkInstrumentedTest \
  --console=plain
python3 tools/torlab/test/ledger_benchmark_report.py \
  --logcat-dir app/build/outputs/androidTest-results/connected/debug \
  --out "$OUT"
