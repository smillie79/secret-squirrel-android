# 2026-12-24 — 0.3.0 Tor-text production candidate verification

**Branch:** `production-candidate/0.3.0-tor-text`  
**Base:** `development/0.3.0` `b7fa71b97a89fcbbe372be8c012c8a63a6d0fabe`  
**Scope:** candidate-only minimal Tor text path; production 0.2.8 and all 7E
branches remain frozen; no Play upload and no production release claim.

## Implemented slice

See `docs/0.3.0-TOR-TEXT-CANDIDATE.md` and
`docs/adr/0010-minimal-tor-text-production-candidate.md` for scope/architecture.
In summary: production chat/vault integration with one setup screen per contact,
Tor-only OpenMLS transport, per-row encrypted SQLite message ledger replacing
the whole-file lab ledger, automatic delivery receipts, read receipts off by
default, encrypted token storage, verified identity-deletion wipe hook, and a
candidate Tor relay/gateway plus build isolation through
`-PssTorCandidate=true`.

## Local verification results (2026-12-24)

| Check | Command | Result |
|---|---|---|
| Default two clean runs | `python3 tools/ss-devtools/check.py --runs 2` | **PASS** twice: 86/86 JVM tests (20 mandatory), lint 0 errors / 41 warnings, debug APK built |
| Default lint policy | `python3 scripts/check_lint_policy.py` | **PASS** — 41 documented warnings, six reviewed issue ids |
| Default architecture gate | `python3 scripts/check_architecture.py --strict` | **PASS** — MainActivity 898 lines, 14/14 components |
| E2EE policy / validator / loop self-tests | `python3 scripts/check_e2ee_policy.py`, `validate_test_reports.py --self-test`, `loop_gate.py --self-test` | **PASS** |
| Relay host tests | `(cd tools/torrelay && python3 -B -m unittest -v test_gateway)` | **PASS** — 5/5 (auth, epoch/shape, key package/envelope/ack, validation, no raw tokens in config) |
| Candidate build, unit tests, lint | `./gradlew -PssTorCandidate=true :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest` | **PASS** — 86/86 JVM tests, lint 0 errors / 41 warnings |
| Candidate APK verification | `python3 tools/torrelay/verify_apk.py --mode candidate --apk app/build/outputs/apk/debug/app-debug.apk` | **PASS** — package `au.com.whiterabbit.secretsquirrels.candidate`, version `0.3.0-candidate` (11), arm64-v8a + x86_64 `libss_mls.so`/`libjnidispatch.so` |
| Candidate instrumentation (API 34 x86_64 emulator `wr-api34`) | `./gradlew -PssTorCandidate=true :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=...MlsMessageStoreInstrumentedTest,...TorSecureTextTransportInstrumentedTest,...SecureTextBridgeInstrumentedTest,...LocalWipeInstrumentedTest,...LaunchSmokeTest` | **PASS** — 13/13 tests, 0 failures |

Candidate debug APK (built with throwaway `relay.example` configuration for
compile/test only, not a distributable relay build):

- SHA-256 `727770faf0239dd3b21a14bf19de396156031ca61009196665b52f3dd05ab722`
- Package `au.com.whiterabbit.secretsquirrels.candidate`; version `0.3.0-candidate` (11)
- Native libs: `arm64-v8a` and `x86_64` `libss_mls.so`, `libjnidispatch.so`

The default build verification confirmed package
`au.com.whiterabbit.secretsquirrels` version 0.2.8 (10) with no `libss_mls.so`;
candidate code/dependencies are added only by `tools/torrelay/torcandidate.gradle`.

## What the instrumentation covers

- **`MlsMessageStoreInstrumentedTest`**: per-row AES-GCM SQLite storage; raw
  database bytes do not contain plaintext, handle, peer or field names; round
  trip; stale identity epoch rejection; duplicate-id rejection; per-row tamper
  fails closed; database + sidecars delete verified.
- **`TorSecureTextTransportInstrumentedTest`**: two isolated identities with an
  injected fake relay: token storage, local secure fingerprints, publish/take
  pairing, two-way Tor-protocol sync, relay acceptance, delivery receipts,
  read-receipts-off default, read-receipts-on authenticated receipt, encrypted
  files at rest, cold-restart persistence, and verified wipe of files + both
  Keystore aliases.
- **`SecureTextBridgeInstrumentedTest`**: candidate build loads the transport
  through the production reflection seam, creates a secure fingerprint and wipes
  through the bridge.
- **`LocalWipeInstrumentedTest` / `LaunchSmokeTest`**: existing production wipe
  and launch checks still pass with the secure-text wipe hook enabled.

## Not yet verified / remaining gates

- **No physical two-phone Tor test yet** — the candidate relay gateway has not
  been deployed to a Tor onion endpoint and no physical phone pair has run the
  candidate end-to-end over Tor. The instrumentation uses an injected fake relay
  and an emulator.
- **No background delivery/Doze/battery run** — candidate sync is foreground
  only.
- **Candidate relay not production-hardened** — no rate limits, abuse handling,
  server-enforced Friends-only/block consent, monitoring, rotation or backups.
- **Identity binding/key-change policy** — pairing currently relies on manual
  out-of-band fingerprint exchange and safety-number verification; MLS identity
  binding to the production directory card and key-change flow remain open.
- **Scale/crash benchmark** — per-row encrypted SQLite ledger is implemented,
  but the write-ahead journal still carries full post-operation snapshots and
  the 100k/scale and live-vault benchmark gates remain.
- **Independent security review, release signing/AAB, Play Data Safety update
  and production promotion** remain pending.
