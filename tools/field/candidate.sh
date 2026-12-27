#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
bash spike/openmls/scripts/build-android.sh
./gradlew -PssTorCandidate=true -PssCarry=true :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
