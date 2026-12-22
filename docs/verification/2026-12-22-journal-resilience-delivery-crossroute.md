# Journal resilience (6D), delivery guarantees (6E) and cross-route behaviour (6F)

**Branch:** `development/0.3.0-torlab` (base `01e8c6b`)  
**Scope:** development-only OpenMLS/Tor lab; production tracks/vault/UI/E2EE remain frozen and
unchanged. All results below are local API 34 emulator and host checks; branch CI verification
is recorded after the commit (see evidence JSON / CI run).

## 6D — Journal resilience

`MlsDevStateJournal` (schema 2) now snapshots MLS state, outbox, inbox and the encrypted message
ledger. Commits are journal-first; recovery replays idempotently; corrupt/truncated journals and
missing/invalidated Keystore keys fail closed. `MlsDevFaults` supports crash points and simulated
storage failures at every commit write/clear boundary. Identity wipe writes a pending marker
first, deletes the journal before any recovery can run, deletes data files and the Keystore key,
then clears the marker last; an interrupted wipe makes open fail closed until wipe is resumed.

| Failure mode | Test coverage | Result |
|---|---|---|
| Interrupted journal replay | 100 cycles: crash after MLS state save, then `RECOVERY_AFTER_STATE_WRITE` interruption, then normal open; verify message exactly once and journal cleared | **PASS 100/100** |
| Insufficient storage during commit | 120 cycles across 6 storage points: journal write, state write, outbox write, messages ledger write, journal clear, inbox write; verify no silent loss, original state recoverable, journal replay restores consistency | **PASS 120/120** |
| Corrupted/truncated journal | 20 cycles cycling truncation, empty file, mid-file bit flip, and valid-AEAD invalid JSON; open throws `MlsDevJournalCorruptException`, all state/queue/ledger/journal bytes unchanged, Keystore key untouched | **PASS 20/20 fail-closed** |
| Keystore key invalidation | 20 cycles: normal state and pending-journal cases; deleting the Keystore key causes `MlsDevKeystoreUnavailableException`, no replacement key is generated, sealed state/journal bytes unchanged | **PASS 20/20 fail-closed** |
| Identity deletion during pending recovery | 20 cycles: direct wipe and wipes interrupted after journal delete, data-file delete, or key delete; marker blocks open, retry completes wipe, new identity fingerprint differs, old queue/messages never resurrect | **PASS 20/20** |
| Repeated process termination during recovery | 25 cycles x 4 recovery termination points (`state`, `outbox`, `inbox`, `before journal clear`) = 100 terminations; final open recovers exactly once, duplicate redelivery creates no second entry | **PASS 100 terminations** |

Implementation hardening:
- `MlsDevKeystore.open()` uses an existing key only and wraps missing/permanently-invalidated
  keys into `MlsDevKeystoreUnavailableException`; decrypt never silently creates a new key.
- `MlsDevStateJournal.load()` distinguishes Keystore-unavailable, stale-epoch and corrupt/invalid
  payload failures; corrupt journals are preserved untouched rather than discarded.
- Storage-fault hooks are inside AtomicFile write windows so `failWrite()` cleanup is exercised.
- `MlsDevMessaging.wipeIdentity()` uses a pending marker and deletes journal first,
  outbox/inbox/state/message files (including backups), then the Keystore key; verifies absence.

## 6E — Message delivery guarantees

`MlsDevMessageStore` is a whole-file Android Keystore AES-256-GCM sealed ledger keyed by stable
envelope id (`MlsDevMessageRecord`). It stores encrypted plaintext (never clear on disk) and
explicit states:

- **QUEUED:** outbound envelope in outbox + ledger record.
- **RELAY_ACCEPTED:** outbox removed with gateway relay id recorded.
- **DELIVERED:** recipient decrypted and durably persisted the message in its sealed ledger, then
  returned an encrypted delivery receipt which advances the sender's outbound record; outbound
  `markDelivered` remains available for explicit local tests.
- **READ:** explicitly marked after presentation; when optional read receipts are enabled the
  recipient returns an encrypted read receipt which advances the sender to READ. Read receipts
  are disabled by default. Invalid/regressive transitions are rejected.

Guarantees implemented and tested:
- **Encrypted durable persistence before acknowledgement:** `drainInbox()` writes the decrypted
  record (`DELIVERED`) plus inbox removal and MLS state in one journal commit before returning;
  `TextLab Receive` sends remote ACK only after `drainInbox()` succeeds. A crash before ACK leaves
  the delivered record durable.
- **Recovery of received but undisplayed messages:** `pendingInbound()` returns DELIVERED
  inbound records (copies) after restart; `TextLab Receive` shows them once. Since the
  `fix/mark-read-after-display` patch, `TextLab` no longer marks messages READ inside `Receive`:
  the activity marks presented ids READ only after the UI has displayed the response, so leaving
  the screen early leaves the message unread and recoverable; a crash immediately after display
  may show it again rather than lose it.
  `MlsDevDeliveryGuaranteeInstrumentedTest` exercises 50 cycles with crash/reopen before
  display/ACK, 25 cycles with 3 consecutive restarts before READ, and inbound-journal crash
  recovery in `MlsDevCrashRecoveryInstrumentedTest` (100 cycles) now recovers the undisplayed
  plaintext once instead of dropping it.
- **No duplicate conversation entries:** records are unique by envelope id; replay/duplicate
  gateway delivery is reported in `DrainResult.alreadyDelivered`, removed without decryption and
  without adding a second entry; TextLab acknowledges already-delivered duplicates safely.
- **Sealed at rest:** raw message-ledger file bytes do not contain handle, plaintext canary,
  `plaintext_b64` or schema fields.
- **Explicit state distinction:** tests assert full `QUEUED -> RELAY_ACCEPTED -> DELIVERED -> READ`
  sequence, relay id retention, inbound DELIVERED -> READ, idempotent READ, and rejection of
  invalid transitions (e.g. `markDelivered` before relay acceptance, `markRead` before delivery,
  inbound `markDelivered`, regressing READ to DELIVERED).

Encrypted receipts (added 2026-12-22 after review): `MlsDevReceipts` defines authenticated binary
control frames carried inside MLS application messages (NUL+"SSR"+version + type + target
envelope id); ciphertext is ordinary MLS application data, plaintext control frames are never
stored as conversation entries, and receipts are processed by `drainInbox` with journaled ledger
state updates. Delivery receipts are generated automatically inside the same durable-receive
commit (disabled only via explicit `deliveryReceiptsEnabled=false`) and `TextLab Receive` flushes
queued receipts on the current route. Read receipts are optional, disabled by default in
`MlsDevMessaging` and via an unchecked `TextLab` checkbox; when enabled, `markRead` on an inbound
message encrypts and queues a read receipt (sent on the next Receive/Retry) and the sender applies
it only when read receipts are enabled. `MlsDevReceiptsInstrumentedTest` covers control-frame
encoding, encrypted delivery receipt round-trip, disabled/enabled read receipts, ignored read
receipts when disabled, and no duplicate conversation entries. Caveat: receipts are MLS messages
and therefore also subject to route affinity and the same group ratchet/out-of-order limits; no
production end-to-end delivery guarantee or durable transcript is claimed.

Instrumentation results (API 34 emulator, lab build):
- `MlsDevDeliveryGuaranteeInstrumentedTest`: **3/3 PASS** (50-cycle durable/undisplayed test
  10.357 s; explicit-state test 0.276 s; 25-cycle repeated-restart test 3.838 s).
- `MlsDevCrashRecoveryInstrumentedTest`: **6/6 PASS** (100 cycles/scenario; updated inbound
  scenario recovers pending plaintext once; total 32.422 s max case).
- `MlsDevJournalResilienceInstrumentedTest`: **6/6 PASS** (53.624 s suite total).
- Full native lab suite combined: **18 tests, 0 failures, 141.75 s** (includes route, store,
  outbox/inbox regression tests).

## 6F — Cross-route behaviour

**Architectural decision: strict route affinity with manual route switching.**

| Question | Decision / verified behaviour |
|---|---|
| Can Alice on Tor and Bob on direct communicate? | **No.** Tor and direct are separate gateway mailbox stores, credentials, transport epochs and `X-Lab-Route` namespaces. Pairing key packages are route-scoped too. |
| Does either party need to change routes? | **Yes.** Both phones must use the same route (default Tor). Switching is manual after the direct warning/credential step or returning to Tor; there is no automatic switching or fallback. **For the first two-phone hardware test, keep both phones on Tor**; the direct route is reserved for isolated lab tests/fresh epochs. |
| Can messages become stranded or lost? | **Yes — loss is possible, not merely delay.** A message sent on a route stays in that route's mailbox until the recipient uses that route or TTL expiry. Sender state shows relay accepted, not delivered, while the recipient is on the other route; the route-bound queue head blocks sending a Tor item via direct. Worse, using the same MLS group across both routes while newer messages arrive on the active route can advance the group ratchet beyond the key-retention window, so an older queued message on the other route becomes undecryptable. TextLab/README now warn explicitly not to switch routes mid-conversation; route preference negotiation is a production design item, not implemented in this lab. |
| Does retrieving messages expose previously isolated activity? | **Not across route mailboxes.** Host integration test confirms direct inbox does not return Tor envelope ids, direct cannot ACK a Tor id, and Tor inbox does not return direct envelopes. Separate credentials/epochs/connection pools and route-scoped stores prevent cross-route retrieval. Same verified MLS identity/group persists across route switches by design, and the gateway operator/infrastructure could still correlate if both routes are used; the unlinkability limitation in the README remains. |

Host gateway integration test (`tools/torlab/test/check.py`) now explicitly sends Alice->Bob on
Tor while Bob checks direct (empty), verifies direct cannot ACK the Tor id, then retrieves/ACKs on
Tor; it also checks direct retrieval does not reveal the Tor envelope id and that Tor/direct
mailboxes remain separate across restart/TTL. Host result: PASS.

## Onion gateway preparation

Prepared deployment artifacts (not deployed; awaits dedicated host/DNS/TLS/Orbot hardware):
- `tools/torlab/deploy/README.md` — host layout, dedicated user, TLS/DNS, per-pair tokens/epochs,
  Tor onion service, systemd install/hardening, live verification checklist, TTL/teardown and
  retention caveats.
- `tools/torlab/deploy/ss-torlab-gateway.service` — hardened systemd unit (dedicated user,
  loopback port 9443, four token files, separate Tor/direct epochs, no capabilities).
- `tools/torlab/deploy/bootstrap_pair.sh` — creates four distinct 64-hex token files mode 600
  without printing values and refuses overwrite; unit-tested in `test_ci_tools.py`.

**CI verification:** branch run on `dc7b843`
(https://github.com/smillie79/secret-squirrel-android/actions/runs/51051724817) passed both
`quality` and `torlab` jobs, including the API 34 emulator 18-test suite (6A + 6D + 6E + route +
store/outbox), default debug/release APK exclusion checks, lab APK build/lint/isolation checks,
and per-commit redacted evidence artifacts
`secret-squirrel-torlab-ci-dc7b8431399228cd7b67f5b812408d8d86f4888c` and
`secret-squirrel-ci-evidence-dc7b8431399228cd7b67f5b812408d8d86f4888c`.

## Evidence and pending

Evidence: `spike/openmls/evidence/android-torlab-6def.json`. Host checks: gateway cross-route
integration PASS, config epoch/pin checks PASS, Probe route/epoch/credential policy PASS, relay
4/4 PASS, CI-tool unit tests 7/7 PASS (including deploy bootstrap). Live Tor/Orbot/bridges,
packet capture/DNS leak, pin rejection/rotation, network transitions, sleep/battery, S24 physical
device, two-phone messaging and actual gateway deployment remain pending infrastructure/hardware.
Production integration remains frozen/on hold.
