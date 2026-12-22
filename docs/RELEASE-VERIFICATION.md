# Release-signed verification evidence — 0.2.8 gate

**Current status (2026-12-22): BLOCKED — no release-signed 0.2.8 artifact or evidence yet.**

The release-signing environment is not present in this workspace (`SS_KEYSTORE` and
`SS_KS_PASS` are unset; `SS_KS_ALIAS` defaults to `key0`). The release keystore/password
must not be read or copied into logs. Therefore the 0.2.8 Play release must remain on
hold until a person/CI job with the production signing credentials runs the evidence
script below.

> The current release build outputs are **unsigned** (`app-release-unsigned.apk` and an
> unsigned AAB) from an R8 compile check of the dirty working tree; they are not release
> evidence and must not be published. A stale 0.2.7 (9) signed APK from commit `c9d4c25`
> was previously in `app/build/outputs`; it was also not 0.2.8 evidence and is no longer
> present after the release build.

## How to produce the signed evidence

From a clean checkout of the reviewed branch commit (no uncommitted files) with the
production signing environment set:

```bash
export SS_KEYSTORE=/path/to/release.keystore   # value is never printed
export SS_KS_PASS='…'                          # value is never printed
export SS_KS_ALIAS=key0                        # optional default
scripts/verify-release-evidence.sh
```

The script:

1. refuses to run if signing credentials are missing or the tree is dirty;
2. runs `clean testDebugUnitTest lintDebug assembleRelease bundleRelease` and, when an
   Android device/emulator is attached, `connectedDebugAndroidTest`;
3. verifies the APK with `apksigner verify --verbose --print-certs`, requiring v2 and
   v3 signatures (v1 disabled per `app/build.gradle`) and the expected production
   certificate SHA-256
   `b46d37be7376d7d9d4cfbfaf70839be5cb353ab248d612f0bfca60050d4a6f94`
   (override only for a documented key rotation);
4. verifies the AAB with `jarsigner -verify -strict -certs`;
5. reads `assets/build-provenance.txt` from the APK and requires
   `git_commit` to equal `HEAD` and `git_dirty=0`;
6. writes Markdown evidence (commit, certificate digest, APK/AAB SHA-256, signature
   result, test counts, lint summary, provenance, and pre-publication checklist) to
   `docs/release-evidence/0.2.8-<shortcommit>.md`.

## Evidence required before Play publication

- [ ] Signed `docs/release-evidence/0.2.8-<commit>.md` generated from the final reviewed
      commit with the script above.
- [ ] APK and AAB signature verification pass, certificate digest matches production.
- [ ] Embedded provenance commit matches the reviewed GitHub branch commit and
      `git_dirty=0`.
- [ ] Unit tests, lint, instrumented loopback Nearby test and (separately)
      two-device physical Nearby test results attached/recorded.
- [ ] Play Data Safety declaration applied/verified against `PLAY-DATA-SAFETY.md`,
      including Nearby transmissions, optional search history and ephemeral processing.
- [ ] Release held until the reviewer lifts the hold and 0.2.8 is approved; no
      operational E2EE/Signal-equivalent claims.

## Interim verification completed without signing credentials

- JVM unit tests: 58 passed (including Nearby crypto/tamper tests, DirectorySync
  coordinator tests, directory/pinning/model tests).
- Instrumented tests on `emulator-5554` (API 34): 2 passed, including full loopback
  discovery + approved encrypted reveal signed by Android Keystore.
- Two-instance Nearby v3 test (`docs/verification/2026-12-22-nearby-two-instance.md`):
  responder on `emulator-5554` and requester on a separate `emulator-5556` AVD, each with
  an independent Keystore identity, full probe/hello/reveal/decrypt/verify exchange over
  bridged UDP — PASS on both roles.
- Android lint: 0 errors, 42 warnings, triaged in `docs/LINT.md`.
- Unsigned R8 release check: `./gradlew assembleRelease bundleRelease` succeeded, producing
  `app-release-unsigned.apk` and an unsigned AAB (provenance version 0.2.8, dirty tree);
  R8/resource shrinking compiles, but these are not release-signed evidence.
- Directory server unit tests: 12 passed.
- Physical two-phone same-Wi-Fi broadcast/multicast test: pending hardware; do not mark
  complete until run on two real devices on the same LAN (the two-emulator bridge test
  does not exercise Wi-Fi broadcast/multicast across vendor stacks).
