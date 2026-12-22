# Crash recovery and metadata isolation (2026-12-22)

**Branch:** `development/0.3.0-torlab` (base `6a710cd`)  
**Scope:** development-only OpenMLS/Tor lab; production tracks, vault, chat UI and E2EE claims
remain unchanged and production is frozen.

## 6A — Crash recovery

`MlsDevMessaging` now uses an encrypted write-ahead journal (`MlsDevStateJournal`) before
replacing the MLS state, outbox and inbox files. A commit writes the complete post-operation
state plus both queue snapshots to the journal atomically, replaces the state file, replaces
the queue files, then clears the journal. On open, any remaining journal is replayed
idempotently (state sealed blob + outbox/inbox snapshots) before the MLS client is loaded.

| Failure point | Implementation | Required outcome | Result |
|---|---|---|---|
| Before MLS state save | Fault injected after `client.encrypt`, before journal write; disk untouched | Original state recoverable | PASS — 100/100 cycles |
| After MLS save, before queue append | Journal persisted first; crash between state replacement and outbox replacement | No silent message loss | PASS — 100/100 cycles; recovery completes queue append and peer decrypts exact plaintext |
| After queue append, before transmission | Fault injected after journal clear/outbox save | Message survives restart | PASS — 100/100 cycles |
| After relay acceptance, before local acknowledgement | Fake idempotent relay accepts, local session abandoned before `ackOutbox` | Safe idempotent retry | PASS — 100/100 cycles; retry returns same relay id, duplicate accepts counted, outbox drains once |
| After decryption, before inbox update | Inbound journal holds post-decrypt MLS state + inbox removal; fault injected between state and inbox replacement | No duplicate presentation | PASS — 100/100 cycles; recovery removes envelope, no duplicate plaintext, no replay rejection, fresh message still decrypts |
| After remote acknowledgement | Fault injected after `ackOutbox` removes and persists outbox removal | Consistent local state | PASS — 100/100 cycles; outbox stays empty, repeated ack is false, peer decrypts once |

Test class: `app/src/mlsSpikeAndroidTest/java/.../MlsDevCrashRecoveryInstrumentedTest.kt`. Each
test performs 100 consecutive failure/recovery cycles on API 34 emulator using real Android
Keystore-sealed MLS state and queues. No plaintext or tokens are printed or retained in
evidence.

**Inbound boundary note (superseded by 6E):** the original 6A implementation intentionally
produced no duplicate plaintext and could drop an undisplayed presentation. 6E replaces that with
an encrypted durable message ledger committed in the same journal transaction before remote ACK;
the 6A inbound scenario now verifies the undisplayed message is recovered exactly once and
transitions to READ. See `docs/verification/2026-12-22-journal-resilience-delivery-crossroute.md`;
a durable production transcript/delivery guarantee is still not claimed.

**Local run (API 34 emulator):** 9 tests, 0 failures, 43.368 s total:
- `beforeMlsStateSaveKeepsOriginalStateRecoverable` 5.648 s
- `afterMlsSaveBeforeQueueAppendPreservesMessage` 7.326 s
- `afterQueueAppendBeforeTransmissionSurvivesRestart` 6.422 s
- `afterRelayAcceptanceBeforeLocalAckRetriesIdempotently` 5.269 s
- `afterDecryptionBeforeInboxUpdateDoesNotDuplicate` 12.660 s
- `afterRemoteAcknowledgementLeavesConsistentLocalState` 5.093 s
- `TorRouteInstrumentedTest` 0.051 s; `MlsDevStoreInstrumentedTest` 0.053 s;
  `MlsDevOutboxInboxInstrumentedTest` 0.302 s

## 6B — Metadata isolation

Implemented/dev-only controls:

- **Separate transport credentials:** gateway requires four distinct 64-hex tokens (Tor A/B,
  direct A/B); tokens are rejected across routes. The lab UI clears the credential on route
  change/background and requires a fresh direct token after the explicit warning dialog.
- **Separate transport epochs and route headers:** `LabConfig` now separates the messaging
  identity epoch (`EPOCH`) from `TOR_EPOCH` and `DIRECT_EPOCH`; `TransportIsolation` rejects
  equal/zero epochs. Every request carries `X-Lab-Route` + `X-Lab-Role` and is validated against
  the gateway's route-specific epoch and token map.
- **Separate mailboxes and connection pools:** gateway has separate route-scoped SQLite `Store`
  instances/epochs. `Wire` creates and destroys a fresh OkHttp client, connection pool,
  dispatcher and DNS/SOCKS stack per request; `CookieJar.NO_COOKIES`, no cache, no redirects,
  no automatic retry and no persistent network identifiers. There is no automatic route
  switching/fallback; a Tor queue head still blocks direct retry.
- **Explicit direct warning:** the dialog states that direct WSS exposes IP, keeps the same
  messaging identity, can link identity/mailbox/traffic patterns and requires a direct token.
- **Identity independence:** MLS state/fingerprint/safety number remain bound to the
  `identityEpoch` files and are unaffected by transport credentials, transport epochs or route
  tickets; `TorRouteInstrumentedTest` verifies the fingerprint survives reopen and route state
  changes.
- **Host policy tests:** `Probe.java` checks route header separation, epoch selection, equal
  epoch/credential rejection; gateway `check.py` checks cross-route token/epoch/header rejection,
  separate mailboxes and ACKs; `config.py` checks distinct transport epochs and generated
  constants; architecture/E2EE policy gates remain green.

**Explicit limitation (not an anonymity claim):** separate credentials alone cannot guarantee
unlinkability if both routes expose the same mailbox, public MLS identity/fingerprint, group
ciphertexts or recognisable traffic patterns, or if gateway databases/infrastructure correlate
roles/timing/IPs. The lab's route-scoped stores and credentials reduce accidental client-side
reuse and mailbox mixing, but do not make Tor/direct activity anonymous or unlinkable. Strong
unlinkability would require separate identities/mailboxes/gateway infrastructure per route,
padding/traffic-shape defences and operational separation. Direct WSS still reveals device IP
to the relay and network observers.

## 6C — CI changes

- **Crash-recovery tests run automatically:** branch-gated `torlab` job now runs an API 34
  Android emulator step (KVM-enabled `reactivecircus/android-emulator-runner@v2`) executing
  `MlsDevCrashRecoveryInstrumentedTest` (600 cycles) plus Tor route and existing MLS dev tests.
- **Production APK exclusion on relevant builds:** `tools/torlab/test/verify_apk.py` verifies
  default debug and release APKs (package, exact launcher activity, no dev native libs, no
  mlsdev classes in dex) and lab APK isolation (package, two launchers, arm64-v8a/x86_64 libs,
  dex presence, 16 KB zipalign). Hooked into both `quality` (debug) and `torlab` jobs.
- **Transient-only dependency retries:** `tools/torlab/test/retry_transient.py` wraps Gradle
  build/test steps; only transient network/download patterns (HTTP 408/425/429/5xx, timeouts,
  connection reset, DNS/unreachable, download errors) are retried; compile/lint/test failures
  fail immediately. Unit-tested in `test_ci_tools.py`.
- **Per-commit redacted evidence:** `tools/torlab/test/redact_evidence.py` parses instrumentation
  XML without retaining failure text, system-out or stack traces and combines safe APK/check
  marker JSON into `build/torlab-ci-evidence.json`; artifacts are named by `github.sha`
  (`secret-squirrel-torlab-ci-<sha>` and `secret-squirrel-ci-evidence-<sha>`). Redaction is
  unit-tested against embedded canaries. Lint reports/check logs remain separately uploaded;
  no tokens, plaintext messages or raw instrumentation output are uploaded by the lab job.

**CI verification:** branch run on `1d6fa5a`
(https://github.com/smillie79/secret-squirrel-android/actions/runs/51042633549) passed both
`quality` and `torlab` jobs, including the API 34 emulator crash-recovery suite (600 cycles),
Tor route and existing MLS dev tests, default debug/release APK exclusion checks, lab APK
build/lint/isolation checks, and per-commit redacted evidence artifacts
`secret-squirrel-torlab-ci-1d6fa5a06288da9a0380cc3ae0a0b8dd464a5bb7` and
`secret-squirrel-ci-evidence-1d6fa5a06288da9a0380cc3ae0a0b8dd464a5bb7`.

Details/evidence: `spike/openmls/evidence/android-torlab-crash-metadata.json`. Live Tor,
Orbot/bridges, packet capture, pin rejection/rotation, network transitions, battery/sleep,
S24 and two-phone tests remain pending hardware/infrastructure access. Production integration
and production E2EE remain on hold.
