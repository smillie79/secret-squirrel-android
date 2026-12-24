# Verification — 2026-12-24 internet encrypted text candidate

**Branch:** `production-candidate/0.3.0`
**Build version:** 0.3.0 (versionCode 12) for Play internal-testing package; candidate
debug uses `.candidate` / `0.3.0-candidate`.

## Server and relay

- `python3 -m unittest -v test_server.py` in
  `/root/secret-squirrel-server`: **20/20 PASS**, including new relay tests:
  signed key-package publish/single-use take, send/inbox/ack flow,
  no-store-plaintext canary, auth bad-signature/replay/stale/oversize/self-target
  rejection, unregistered sender/recipient, 7-day TTL cleanup, unregister purge,
  and separate relay rate limit.
- Deployed `server.py` to CT106 `/opt/lmv-ss-directory/server.py` with pre-change
  backup `/root/backups/ss-directory-20261224-relay/server-pre-relay.py`;
  `ss-directory.service` active; `lmv-ss-nginx-guard` PASS.
- Live public health:
  `GET https://comsend.com.au/secret-squirrel/api/v1/relay/health` → 200
  `{"ok":true,"service":"secret-squirrel-relay","v":1,"relay_ttl_days":7}`.
- Live signed smoke test against `https://comsend.com.au/secret-squirrel/api/v1`:
  two temporary profiles registered, key packages published/taken, envelope
  sent/inboxed/acked, sender MLS fingerprint matched, both profiles and relay
  rows unregistered/cleaned up — PASS.

## Android candidate

- `./gradlew -PssTorCandidate=true :app:assembleDebug :app:testDebugUnitTest`:
  **BUILD SUCCESSFUL**; JVM tests 86/86 PASS.
- `./gradlew -PssTorCandidate=true :app:assembleDebugAndroidTest :app:lintDebug`:
  **BUILD SUCCESSFUL**, lint **0 errors, 40 warnings** (reviewed in
  `docs/LINT.md`; no new untriaged ids).
- API 34 emulator (`wr-api34`) instrumentation:
  - `MlsMessageStoreInstrumentedTest` (encrypted rows, raw-disk canary, tamper,
    epoch/duplicate/delete) — PASS.
  - `SecureTextTransportInstrumentedTest` (two isolated identities + fake
    relay: automatic key-package pairing with no token/fingerprint, welcome
    binding, send/receive, delivery/read receipts, background pending inbound
    replay, cold restart, encrypted-at-rest canaries, wipe) — PASS.
  - `SecureTextBridgeInstrumentedTest` — PASS.
  - `SecureSyncConfigStoreInstrumentedTest` (sealed config round-trip, no
    plaintext on disk, delete removes file/key/sidecars) — PASS.
  - `LocalWipeInstrumentedTest` (all 7) + `LaunchSmokeTest` — PASS.
  - Combined run: 13/13 PASS; config store test separate 1/1 PASS (14/14 total
    across the listed suites).
- Default build checks: `python3 tools/ss-devtools/check.py --runs 2` → **PASS**
  both runs, **86/86 JVM tests**, lint **0 errors, 40 warnings**; architecture
  gate PASS (`MainActivity.kt` 902 lines, 14/14 components); E2EE policy PASS.
- Default APK excludes `libss_mls.so` (verified by `verify_apk.py --mode default`).
- Candidate APK verify (`verify_apk.py --mode candidate`): production-candidate
  package `.candidate`, version 0.3.0-candidate (12), arm64-v8a/x86_64 native
  libraries present.

## Not yet verified / remaining gates

- Physical two-phone baseline over internet, Wi-Fi/mobile transitions, Doze and
  24-hour battery/endurance; background service survival under OS kill/reboot.
- Multi-contact MLS groups, server-enforced Friends-only/block capabilities,
  signed key-change/reinstall policy, relay backup/restore/monitoring/abuse
  workflow.
- Independent security review, Play Data Safety/privacy/threat-model update and
  production acceptance declarations.
- Current candidate is for internal testing; production remains 0.2.8 (10).
