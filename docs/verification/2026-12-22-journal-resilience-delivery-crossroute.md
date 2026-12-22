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
- **DELIVERED:** recipient decrypted and persisted the message in its sealed ledger, or outbound
  local transition after relay acceptance.
- **READ:** explicitly marked after presentation; invalid/regressive transitions are rejected.

Guarantees implemented and tested:
- **Encrypted durable persistence before acknowledgement:** `drainInbox()` writes the decrypted
  record (`DELIVERED`) plus inbox removal and MLS state in one journal commit before returning;
  `TextLab Receive` sends remote ACK only after `drainInbox()` succeeds. A crash before ACK leaves
  the delivered record durable.
- **Recovery of received but undisplayed messages:** `pendingInbound()` returns DELIVERED
  inbound records (copies) after restart; `TextLab Receive` shows them once and marks READ.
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

Production caveat: outbound `DELIVERED`/`READ` transitions are explicit local APIs in the lab;
end-to-end delivery/read receipts between peers are not implemented yet and remain a production
integration requirement. No durable production transcript or guaranteed end-to-end delivery is
claimed. `TextLab` marks a message READ after constructing the displayed response, so the very
small window between READ commit and on-screen render remains documented for production UI work.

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
| Does either party need to change routes? | **Yes.** Both phones must use the same route (default Tor). Switching is manual after the direct warning/credential step or returning to Tor; there is no automatic switching or fallback. |
| Can messages become stranded? | **Yes, temporarily/by TTL.** A message sent on a route stays in that route's mailbox until the recipient uses that route or TTL expiry. Sender state shows relay accepted, not delivered, while the recipient is on the other route; the route-bound queue head blocks sending a Tor item via direct. |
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
