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
- API 34 emulator (`wr-api34`) instrumentation: **14/14 PASS** across
  - `MlsMessageStoreInstrumentedTest` (encrypted rows, raw-disk canary, tamper,
    epoch/duplicate/delete).
  - `SecureTextTransportInstrumentedTest` (two isolated identities + fake
    relay: automatic key-package pairing with no token/fingerprint, welcome
    binding, send/receive, delivery/read receipts, background pending inbound
    replay, cold restart, encrypted-at-rest canaries, wipe).
  - `SecureTextBridgeInstrumentedTest`.
  - `SecureSyncConfigStoreInstrumentedTest` (sealed config round-trip, no
    plaintext on disk, delete removes file/key/sidecars/notification dedup state).
  - `LocalWipeInstrumentedTest` (7 tests) + `LaunchSmokeTest`.
- Temporary live Android smoke instrumentation (not committed; keeps CI offline)
  on the emulator: Android Keystore `DirectoryClient.register` → signed
  `SecureTextBridge.publishPairing` (`InternetRelayClient` keypackage_put) →
  `sync` → signed `DirectoryClient.unregister` against the live
  `https://comsend.com.au/secret-squirrel/api/v1` endpoint — **PASS**.
- Background sync switched from a foreground service to **JobScheduler**
  (`SecureSyncJobService`, 15-minute periodic, network-constrained, persisted,
  no foreground-service permission) after Play rejected the new internal release
  with: “You must let us know whether your app uses any Foreground Service
  permissions.” Content-free message notifications and notification de-dup
  state remain; JobScheduler scheduling is deferred by Doze.
- Default build checks after the JobScheduler switch:
  `python3 tools/ss-devtools/check.py --runs 2` → **PASS** both runs, **86/86
  JVM tests**, lint **0 errors, 40 warnings**; architecture gate PASS
  (`MainActivity.kt` 902 lines, 14/14 components); E2EE policy PASS.
- Default APK excludes `libss_mls.so` (verified by `verify_apk.py --mode default`).
- Candidate APK verify (`verify_apk.py --mode candidate`): production-candidate
  package `.candidate`, version 0.3.0-candidate (12), arm64-v8a/x86_64 native
  libraries present.

## Internal-testing release artifact

- Build: `-PssTorCandidate=true -PssTorPlayInternal=true`, clean commit
  `d3baf65d4cc82c703bfcc853d93e84a557173856`.
- Package/version: `au.com.whiterabbit.secretsquirrels` 0.3.0 (12); signing cert
  `b46d37be7376d7d9d4cfbfaf70839be5cb353ab248d612f0bfca60050d4a6f94`.
- AAB SHA-256:
  `73963f7dfd249775b6876a1c9a7841d1a67bf3d183dd4f26d3f1d120f294c2b6`.
- Release APK SHA-256:
  `35ee59ae8acbff37c7ef87b4cbec494208ea41aa189bea0f60f479f70d4909db`.
- Embedded provenance: package production, version 12 / 0.3.0, commit `d3baf65…`,
  `git_dirty=0`. Release APK installed and launched cleanly on API 34 emulator;
  release manifest has no `FOREGROUND_SERVICE` permission.
- Play edit `15093176482914565370`: bundle 12 uploaded, internal track committed
  `completed`; read-back internal `0.3.0 (12)`, production unchanged
  `0.2.8 (10)`.

## Not yet verified / remaining gates

- Physical two-phone baseline over internet, Wi-Fi/mobile transitions, Doze and
  24-hour battery/endurance; JobScheduler timing/OS-kill/reboot survival.
- Multi-contact MLS groups, server-enforced Friends-only/block capabilities,
  signed key-change/reinstall policy, relay backup/restore/monitoring/abuse
  workflow.
- Independent security review, Play Data Safety/privacy/threat-model update and
  production acceptance declarations. Play Data Safety has no working
  `androidpublisher.applications.dataSafety` API endpoint in the current
  discovery document (GET returned 404), so the 0.3.0 relay/messages declaration
  must be submitted by the release owner in Play Console before production
  promotion.
- Current candidate is on internal testing only; production remains 0.2.8 (10).
