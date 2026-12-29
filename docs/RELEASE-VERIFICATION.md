# Release-signed verification evidence — 0.2.8 gate

> **Historical document.** This page records the 0.2.8 gate. For the current release gates — including the 2027-12-31 TLS pin expiry, the build-time Top Secret dex check, and the 0.5.0 review and residual tracking — use [RELEASE-CHECKLIST.md](RELEASE-CHECKLIST.md).

**Current status (2026-12-22): BLOCKED — no release-signed 0.2.8 artifact or evidence yet.**

The release-signing environment is not present in this workspace (`SS_KEYSTORE` and
`SS_KS_PASS` are unset; `SS_KS_ALIAS` defaults to `key0`). The release keystore/password
must not be read or copied into logs. Therefore the 0.2.8 Play release must remain on
hold until a person/CI job with the production signing credentials runs the evidence
script below.

> The current release build outputs are **unsigned** (`app-release-unsigned.apk` and an
> unsigned AAB); they are not release evidence and must not be published.

## How to produce the signed evidence

From a clean checkout of the reviewed branch commit (no uncommitted files), with an
Android emulator or dedicated test device attached, and the production signing
environment set:

```bash
export SS_KEYSTORE=/path/to/release.keystore   # value is never printed
export SS_KS_PASS='…'                          # value is never printed
export SS_KS_ALIAS=key0                        # optional default
scripts/verify-release-evidence.sh
```

Optional settings:

- `SS_RELEASE_TEST_SERIAL=<adb-serial>` selects a specific attached device/emulator.
- `EXPECTED_CERT_SHA256=<hex>` is only for a documented key rotation.
- `SS_ALLOW_REAL_DEVICE_RELEASE_TEST=1` permits the destructive release smoke install on
  a non-emulator device; by default the script refuses to uninstall the app on a
  physical device and only smoke-tests an emulator.

The script:

1. refuses to run if signing credentials are missing or the tree is dirty, and refuses
   to produce evidence without an attached Android device/emulator;
2. runs `clean testDebugUnitTest lintDebug assembleRelease bundleRelease
   connectedDebugAndroidTest` on the selected serial;
3. explicitly validates the reports after the build with
   `scripts/validate_test_reports.py`: unit test XML and connected instrumentation XML
   must exist, contain at least one test, report zero failures and zero errors, and have
   at least one test that actually passed (`tests - failures - errors - skipped > 0`).
   The validator rejects any individual failure/error `<testcase>` regardless of summary
   totals and reconciles counts within each flat suite and against wrapper totals
   (rejecting count offsets across files/siblings, nested suites and misplaced cases).
   Only the two documented optional manual two-instance bridge roles may be skipped, and
   mandatory named regression test cases must be present and passing. The validator's
   own synthetic self-tests (13 rejection cases + 2 valid cases) cover missing reports,
   entirely skipped suites, hidden failure/error elements, count offsets, summary/
   testcase mismatches, unexpected skips and missing mandatory tests. The lint report
   must exist and contain zero errors;
4. verifies the APK with `apksigner verify --verbose --print-certs`, requiring a valid
   APK Signature Scheme v3 signature (the app's minSdk is 29 and AGP emits v3-only when
   both v2/v3 are enabled; the script records the actual v1/v2/v3 statuses) and the
   expected production certificate SHA-256
   `b46d37be7376d7d9d4cfbfaf70839be5cb353ab248d612f0bfca60050d4a6f94`
   (override only for a documented key rotation);
5. verifies the AAB with `jarsigner -verify -certs` (self-signed release certificates
   make `-strict` report a signer error even for a valid JAR) and reads the AAB signing
   certificate fingerprint with `keytool -printcert -jarfile`, requiring it to match the
   APK/production certificate;
6. extracts `assets/build-provenance.txt` from the APK and
   `base/assets/build-provenance.txt` from the AAB, requires the two copies to be
   identical, and requires `git_commit` to equal `HEAD` and `git_dirty=0`;
7. performs a functional smoke test of the actual signed release candidate: uninstalls
   the app on the test emulator, installs the signed release APK, launches
   `MainActivity`, verifies the process is alive and the activity is resumed, dumps the
   UI hierarchy and requires the first-run Welcome screen (`Get started`), and fails if
   logcat recorded a crash;
8. writes Markdown evidence (commit, certificate digests, APK/AAB SHA-256, signature
   result, test and lint summaries, release smoke result, provenance, and
   pre-publication checklist) to `docs/release-evidence/0.2.8-<shortcommit>.md`.

## Evidence required before Play publication

- [ ] Signed `docs/release-evidence/0.2.8-<commit>.md` generated from the final reviewed
      commit with the script above.
- [ ] APK and AAB signature verification pass; APK and AAB certificate digests match the
      production certificate.
- [ ] Embedded provenance is identical in APK and AAB, its commit matches the reviewed
      GitHub branch commit, and it reports `git_dirty=0`.
- [ ] Unit tests, lint, connected instrumentation (including approval, decline and
      timeout Nearby paths), and the signed release-candidate install/launch/first-run
      UI smoke test have present passing reports.
- [ ] Two-device **physical** Nearby test results attached/recorded (Wi-Fi discovery,
      background/foreground, approval/rejection, cancellation, different manufacturers,
      network changes).
- [ ] Play Data Safety declaration applied/verified against `PLAY-DATA-SAFETY.md`,
      including Nearby transmissions, optional search history and ephemeral processing.
- [ ] Release held until the reviewer lifts the hold and 0.2.8 is approved; no
      operational E2EE/Signal-equivalent claims.

## Interim verification completed without signing credentials

- JVM unit tests: 84 passed (including verified local-wipe result/message tests,
  blocked-cleanup marker/onboarding messages, deletion target/status tests for cold-start
  locked vaults and automatic PIN erasure, invite key-swap policy, photo-avatar
  signed-card verification, handle-collision policy, phone normalisation, Nearby
  crypto/tamper tests, DirectorySync coordinator tests, and directory/pinning/model
  tests).
- Instrumented tests on `emulator-5554` (API 34): 15 total — 13 passed (launch smoke;
  Nearby v3 approved/declined/timed-out reveal paths; real Keystore/file wipe
  verification; persistent cleanup-marker recovery; activity startup recovery before
  opening the old vault; failed-cleanup onboarding block with restart recovery and new
  identity preservation; cleanup-marker write failure block and retry completion; F12
  lone-`.new` uncommitted marker, `.bak` recovery, base+`.new` precedence and
  uncommitted-cleanup preservation) and 2 documented optional manual two-instance bridge
  roles skipped during normal connected runs. F12 marker semantics are documented in
  `docs/verification/2026-12-22-f12-marker-interruption.md`.
- Two-instance Nearby v3 test (`docs/verification/2026-12-22-nearby-two-instance.md`):
  responder on `emulator-5554` and requester on a separate `emulator-5556` AVD, each with
  an independent Keystore identity, full probe/hello/reveal/decrypt/verify exchange over
  bridged UDP — PASS on both roles.
- Android lint: 0 errors, 42 warnings, triaged in `docs/LINT.md`.
- Unsigned R8 release check: `./gradlew assembleRelease bundleRelease` succeeded, producing
  `app-release-unsigned.apk` and an unsigned AAB (provenance version 0.2.8); R8/resource
  shrinking compiles, but these are not release-signed evidence.
- Directory server unit tests: 16 passed, including key-only unregister for locked-vault
  deletion and `+61`/leading-`0` phone search equivalence.
- Report validator self-test: `scripts/validate_test_reports.py --self-test` passed
  (13 rejection cases + 2 valid cases), covering missing JVM/instrumentation reports,
  entirely skipped JVM/instrumentation suites, missing mandatory named tests, unexpected
  optional skips, individual failure/error elements hidden behind zero summary totals,
  count offsets across files/sibling suites, nested suites, summary/testcase count
  mismatches, and valid reports with only the two documented bridge-role skips.
- Release evidence script self-test: ran end-to-end against a clean commit using a
  throwaway self-test keystore with `EXPECTED_CERT_SHA256` overridden and output kept
  outside the repo. Build, report validation, APK v3 signature, AAB certificate and
  provenance equality, and the signed-release install/launch/first-run UI smoke passed.
  This proves the script mechanics only and is **not** production-signed evidence.
- Physical two-phone same-Wi-Fi broadcast/multicast test and physical test matrix:
  pending hardware; do not mark complete until run on two real devices on the same LAN
  (the two-emulator bridge test does not exercise Wi-Fi broadcast/multicast across vendor
  stacks, background/foreground transitions, approval/rejection UI, or network changes).

## 0.3.0 foundation architecture check (2026-12-22)

- `python3 scripts/check_architecture.py --strict`: **PASS**.
  - `MainActivity.kt`: **869 lines** (0.2.9 target ≤ 1,500; frozen baseline 4,809).
  - 14/14 component areas present: `identity`, `authentication`, `vault`, `contacts`,
    `discovery`, `messaging`, `transport`, `attachments`, `notifications`, `calling`,
    `privacy`, `security`, `deletion`, `ui`.
  - Direct crypto primitive calls in `MainActivity.kt`: **0**.
  - Largest file: `messaging/ChatsScreens.kt` 1,075 lines (budget 1,200).
- F11/F12 validator and marker regressions still pass; JVM 84/84; instrumentation
  15 total (13 passed, 2 documented optional bridge roles skipped); lint 0 errors,
  42 reviewed warnings.
