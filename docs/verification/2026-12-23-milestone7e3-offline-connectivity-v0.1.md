# Milestone 7E.3 — Offline Connectivity 0.1 experimental core (2026-12-23)

**Branch:** `experiment/7e3-offline-connectivity`, created from the frozen Milestone 7E.2
physical-testing baseline `experiment/7e2-privacy-indicator` at `e458ecb`. **Not merged.**
`e458ecb` and `development/0.3.0-torlab` (`93de6db`) were not modified. Per review, this
work remains separate until the physical two-phone baseline is recorded.

**Source package:** `Secret-Squirrel-Offline-Connectivity-0.1.zip`, SHA-256
`3f28a9342473119c8dc98122615f40f8eb85ed8cb772bb2f7ba50501d83ae3f9` (archived in the local
development archive outside this repository). The package README and core were reviewed
before integration.

## What was integrated

- Copied the policy/queue core **verbatim** into the lab-only Tor source set:
  `app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/offline/OfflineConnectivity.java`
  (SHA-256 `015e5bc31c95b20e695f3e50540934ca4c6e646206d7082c74edb0008bdb9e93`).
- Added the host simulation and independent verifier under `tools/torlab/offline/`:
  `Lab.java` (copied verbatim), `verify.py` (copied verbatim), and `run.sh` (adapted to
  compile into a temp directory, assert the 233 assertions/9,000 verifier outcomes and
  headline transfer counts).
- Kept `OfflineSettings.kt.example` under `tools/torlab/offline/` and **out of
  compilation**. No settings switch, radio discovery, peer authentication, transmission,
  MLS integration or persistence adapter is wired. The core defaults to `Mode.OFF`.
- Added `OfflineConnectivityInstrumentedTest` (torLabTest) to verify on Android runtime
  that default is OFF, explicit consent gates work, unverified contacts are rejected,
  snapshot/restore works, and widening from nearby-only to carry clears local copies.
- Extended `tools/torlab/test/verify_apk.py` with an explicit offline DEX marker check:
  `has_offline_dex` must be false in default APKs and true in the lab APK. Updated APK
  policy fixtures/tests accordingly and allowed `has_offline_dex` in redacted evidence.
- Added a separate `Offline Connectivity host lab and independent verifier` step to the
  `torlab` CI job, and added `OfflineConnectivityInstrumentedTest` to the API 34 Tor lab
  instrumentation list.
- Documented the integration contract and caveats in `tools/torlab/offline/README.md`
  and linked it from `tools/torlab/README.md`.

## Review notes and caveats

- The Java core contains no network, crypto or persistence implementation. Its `Packet`
  payload is opaque sealed bytes; callers must pass immutable sealed application
  envelopes, never plaintext or Tor credentials.
- **Snapshot consent caveat:** `OfflineConnectivity.snapshot()` does not encode the
  previous mode. A controller that restores a `NEARBY_ONLY` snapshot under `CARRY` would
  otherwise resurrect local copies without explicit requeue. The future controller must
  persist consent mode separately and purge/ignore earlier `NEARBY_ONLY` snapshots when
  widening to `CARRY`. This is documented in the integration contract; it is not wired
  yet because no persistence adapter exists.
- `retireVerified(UUID)` currently removes only locally originated (`own`) packets;
  courier cargo cleanup on verified return receipts needs the future receipt-return
  design. `cancel(UUID)` removes both queues.
- Snapshot bytes are unencrypted and unauthenticated in the core; the future controller
  must seal/authenticate them externally in an atomic store and never load snapshots from
  peers.
- Model booleans (`forMe`, `recipientProven`, `verified`, `permitted`) are trusted inputs
  from an authenticated session; they must never be taken directly from wire data.
- No claim of anonymity, malicious-courier resistance or real-world delivery improvement;
  the simulations use invented contact schedules, 512-byte placeholder payloads, constant
  link labels and no airtime/Android scheduling/battery model.

## Verification

- **Package reproduction (OpenJDK 21, Python 3.13):** `sh tools/torlab/offline/run.sh`
  passed and reproduced the package's shipped results exactly:
  - 233 policy and snapshot assertions passed; separate contacts Bob received at 500 s,
    Alice confirmed at 900 s; courier restart/replay passed.
  - 1%: direct 401/324, carry 462/334; transfers blind 1,596 vs skip-known 1,287.
  - 5%: direct 932/893, carry 982/945; transfers 8,024 vs 3,303.
  - 15%: direct 1,000/1,000, carry 1,000/1,000; transfers 24,471 vs 3,614.
  - `9000 delivery and receipt outcomes match independent temporal reachability checks`.
- **Existing host tests:** `test_ci_tools.py` **11/11 PASS** (including updated APK
  policy tests for offline markers); `check.py` PASS; E2EE policy, validator self-test,
  loop self-test and dependency self-test PASS.
- **Default APK exclusion (real builds):** `:app:assembleDebug :app:assembleRelease`
  **PASS**; `verify_apk.py --mode default` PASS for debug and release APKs with
  `has_mlsdev_dex=false`, `has_offline_dex=false`.
- **Lab APK (real toolchain):** `:app:assembleDebug :app:assembleDebugAndroidTest
  :app:lintDebug` with `-PssMlsSpike=true -PssTorLab=true` **PASS**; `verify_apk.py
  --mode lab` PASS with `has_mlsdev_dex=true`, `has_offline_dex=true`.
- **Android instrumentation:** `OfflineConnectivityInstrumentedTest` **1/1 PASS** on API
  34 (`defaultOffConsentGatesAndSnapshotRoundTripWorkOnAndroid`).
- **CI:** branch push triggers both quality and `torlab` jobs via the expanded
  `experiment/**` filters; CI result is recorded in the run linked in the handover/status.

## Pending (not in this branch)

- Radio discovery, authenticated peer matching, encrypted persistent storage, MLS endpoint
  integration, delayed receipt return, single-courier hardware trial, multi-intermediary
  design and physical battery/throughput evaluation.
- Offline settings exposure (switch stays hidden until a controller implements consent,
  persistence and transport).
- Physical two-phone baseline on frozen `e458ecb`, Wi-Fi/mobile handover, battery,
  TalkBack/insets/landscape and independent review. WireGuard remains separate.
