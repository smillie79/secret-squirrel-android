# Mark-read-after-display, encrypted receipts and ledger scalability benchmark (2026-12-22)

**Branch:** `development/0.3.0-torlab` (fix branch `fix/mark-read-after-display` at `ecf8c2d`,
fast-forwarded into the lab branch)  
**Scope:** development-only lab; production tracks/vault/UI/E2EE remain frozen. After this
round, stop expanding the Tor lab feature set and proceed to hardware/live transport validation.

## 1. Mark-read-after-display fix

Applied the reviewed `mark-read-after-display.patch` on a new branch
`fix/mark-read-after-display` from `development/0.3.0-torlab` (`b0f0860`). The inline patch copy
had one whitespace difference in a context line (`action:String,body` vs
`action:String, body`); after matching the actual source the patched blob hash matched the
reviewer's `e753fca` and `git apply --check` / `git apply` succeeded cleanly.

- `PairStore` records presented inbound ids in `presented`; `Receive` no longer calls
  `markRead`. `TextLab`'s UI completion callback calls `PairStore.markPresentedRead()` only after
  the response has been placed on screen (`status.text` updated and activity not destroyed).
- Leaving the activity before display leaves the message `DELIVERED`; it reappears as
  "undisplayed delivered" and on the next Receive. A crash immediately after display may show the
  message twice rather than lose it (at-least-once presentation for displayed messages).
- The fix only changes `TextLab.kt` (plus branch CI triggers in this branch). Existing 6E ledger /
  `pendingInbound` tests remain valid.
- **CI ran on the new branch:** `fix/mark-read-after-display` at `ecf8c2d` — quality + torlab jobs
  both **PASS** (run https://github.com/smillie79/secret-squirrel-android/actions/runs/51059280360,
  ~14 min including emulator tests). The branch was then fast-forwarded into
  `development/0.3.0-torlab`.
- Manual hardware check (once gateway/Orbot running): A sends; B taps Receive and backgrounds
  immediately; re-open, re-enter token, Show test identity should show "undisplayed delivered: 1";
  tap Receive to show it; Show identity again should show 0. (No automated UI-timing test; the
  underlying pending/READ state transitions are covered by instrumentation tests.)

## 2. `.gitignore` and operational hygiene

Appended the requested block to `.gitignore`:

```gitignore
# Tor lab: gateway tokens, onion keys, databases and network captures
tor-a
tor-b
direct-a
direct-b
ss-pair-*/
hs_ed25519_*
*.tor.[0-9]*
*.direct.[0-9]*
*.db
*.db-*
*.pcap
*.pcapng
```

No already-tracked files were affected. Operational guidance updated in deploy docs: inspect
`git status` before commits, avoid `git add .` while working with gateway artifacts, enable GitHub
push protection as an extra layer (not a substitute for excluding random tokens), and use a
boring gateway hostname because publicly trusted certificates are published in Certificate
Transparency logs.

## 3. Cross-route data-loss guardrail

The earlier "may be stranded" wording was too soft: if the same MLS group is used across routes
while newer messages arrive on the active route, the group ratchet can advance beyond key
retention so an older queued message on the other route becomes undecryptable. Changes:

- `TextLab` strict-route-affinity label and direct-WSS warning now explicitly require both phones
  to stay on Tor for the first two-phone hardware test and warn that switching routes
  mid-conversation can make older messages undecryptable; messages are not migrated between
  routes.
- `tools/torlab/README.md` and the 6F verification doc record the same decision. Per-conversation
  transport preference and encrypted preference negotiation remain production design items (not
  implemented here per the stop-feature-expansion guidance).

## 4. Encrypted delivery receipts and optional read receipts

`MlsDevReceipts` defines authenticated binary control frames carried inside ordinary MLS
application messages: magic (`NUL + "SSR" + version`) + receipt type (`DELIVERY`/`READ`) + 64-hex
target envelope id. Control frames are encrypted by MLS like any message; plaintext frames are
never stored as conversation entries.

- **Delivery receipts (automatic, default enabled):** when `drainInbox` decrypts and durably
  persists a new inbound application message, it encrypts a delivery receipt for that envelope
  and queues it in the same journal commit (MLS state + inbox removal + message ledger + outbox
  receipt). `TextLab Receive` flushes queued receipts on the current route after durable commit.
  When the sender drains the control envelope, `applyReceipt` advances its outbound record from
  `RELAY_ACCEPTED` to `DELIVERED`; no conversation entry or pending inbound text is created.
- **Read receipts (optional, disabled by default):** `MlsDevMessaging(readReceiptsEnabled =
  false)` default; TextLab checkbox unchecked by default. When enabled, inbound `markRead` queues
  an encrypted read receipt in the journaled commit; it is sent on the next Receive/Retry. The
  sender advances to `READ` only if its own read-receipt option is enabled; when disabled it
  ignores incoming read receipts and keeps `DELIVERED`.
- Receipts are idempotent at state level, keyed by target envelope id, and never create duplicate
  conversation entries. Delivery receipts can be disabled explicitly via
  `deliveryReceiptsEnabled=false` for isolated tests.
- Receipt failures are non-fatal: if delivery-receipt encryption fails, the decrypted message is
  still committed `DELIVERED` (receipt simply not queued); if read-receipt encryption fails,
  `markRead` still commits `READ`. `MlsDevReceiptsInstrumentedTest` includes a simulated
  receipt-encryption failure (`MlsDevFaults.armReceiptEncryptionFailure`) covering both paths.
- Automatic delivery/read receipts also consume the five-message ratchet window; they count toward
  the same loss risk if routes are mixed, which is another reason to keep both phones on Tor.
- `MlsDevReceiptsInstrumentedTest` **5/5 PASS** on API 34 emulator: control-frame encoding/
  ambiguity, encrypted delivery receipt round-trip and sender state update, read receipt
  disabled/default and enabled paths (including sender-disabled ignore), delivery-receipt
  disabled path, and receipt-encryption failure; ciphertext/outbox canary checks confirm no
  plaintext control/id leakage.
- Caveat: receipts are MLS messages and inherit route affinity and ratchet/out-of-order limits;
  no production end-to-end delivery guarantee is claimed.

## 5. Whole-file ledger scalability benchmark

Added `MlsDevLedgerBenchmarkInstrumentedTest` (excluded from normal CI regression filter) and
`tools/torlab/test/run_ledger_benchmark.sh` + `ledger_benchmark_report.py`. The benchmark runs on
the API 34 emulator with actual Android Keystore AES-256-GCM, 64-hex envelope ids and 32-byte
synthetic plaintext payloads. **Methodology note:** each size measures one append/rewrite of
N+1 records (not N sequential appends), startup is `load(N)`, and recovery is
`journal.load(N) + ledger.save(N)`. Heap readings are approximate Runtime totals from serialized
in-memory JSON; the emulator app heap growth limit is 192 MB. The dev-only Keystore plaintext cap
was raised from 8 MB to 64 MB to allow 50k/100k runs; production must not use monolithic blobs of
this size.

| Messages | Startup/load | Whole-file write save (N+1) | Commit (load+save) | Recovery | Peak heap | Bytes/record | Storage amplification |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 1,000 | 150 ms | 177 ms | 327 ms | 180 ms | 6.5 MB | 237.5 B | 7.42x |
| 10,000 | 729 ms | 671 ms | 1.40 s | 784 ms | 113.5 MB | 237.4 B | 7.42x |
| 50,000 | 2.87 s | 2.70 s | 5.57 s | 4.38 s | 192.0 MB | 237.4 B | 7.42x |
| 100,000 | 5.22 s | 14.66 s | 19.88 s | 30.02 s | 192.0 MB | 237.4 B | 7.42x |

(Full per-size metrics including journal write/load, retained heap deltas and seed save times are
in `spike/openmls/evidence/ledger-benchmark-emulator-20261222.json`.)

**Review correction (2026-12-22):** the "Commit" column is ledger `load(N) + save(N+1)` only and
does not include the journal, which rewrites the whole history a second time. A real message send
also takes three journaled commits (queued, accepted and delivered receipt), each snapshotting
the full ledger. That makes the storage work per sent message roughly **1.3 s at 1,000** and
**5.4 s at 10,000** on the emulator (even with tiny 32-byte payloads), before counting the
journal's duplicate full-history write. The production replacement is an encrypted database
(e.g. SQLite/SQLCipher with the database key wrapped by Android Keystore) so each message is a
small write; the live app's monolithic vault file must also be benchmarked at scale during the
vault integration milestone.

**Conclusion:** the current whole-file Keystore-sealed JSON ledger + full-snapshot journal scales
acceptably only to ~1k messages on the lab emulator. At 10k it is noticeable; at 50k/100k it hits
the 192 MB heap limit with GC thrash, takes seconds to tens of seconds per write/recovery, and has
~7.4x storage amplification for small payloads. **Do not use this ledger design in production.**
Production vault integration requires an append-only/chunked encrypted store (per-chunk or
per-record sealing, compaction, O(1) message append, incremental load/recovery and bounded memory,
e.g. SQLite/chunk files under the vault key hierarchy) with the same crash-consistency and
receipt semantics.

## 6. Local verification

- `tools/torlab/test/test_ci_tools.py`: **8/8 PASS** (includes new benchmark-report parser test).
- Lab build (`-PssMlsSpike=true -PssTorLab=true :app:assembleDebug :app:lintDebug`): **PASS**
  (includes patched `TextLab.kt` and receipt UI checkbox).
- API 34 emulator lab suite: **24 tests, 0 failures** after review follow-ups (6A 6, 6D 6, 6E 3,
  receipts 5, route 1, store 2, outbox/inbox 1).
- Ledger benchmark (`run_ledger_benchmark.sh` on API 34 emulator): **PASS**, results above and in
  `spike/openmls/evidence/ledger-benchmark-emulator-20261222.json`.
- Default/production build flags untouched (`app/build.gradle` unchanged); production remains
  frozen (`main`/`release/0.2.8`/`v0.2.8` = `6bef9a4`).

## 7. Next: Milestone 7 — live transport validation (stop feature expansion)

The lab feature set is now frozen for hardware validation. Priority order:

1. Deploy dedicated onion gateway with DNS/TLS certificate and four-route tokens/epochs.
2. S24 real Orbot connection (fresh Wireless debugging port), both phones on Tor for first test.
3. Forced Tor failure + packet/DNS capture proving zero direct relay connections/queries.
4. Incorrect primary/backup certificate pin rejection and rotation.
5. Two-phone encrypted messaging (second phone with owner consent), including mark-read display
   count check and delivery/read receipt behavior with both phones on Tor.
6. Wi-Fi/mobile handover; Doze/battery restrictions; obfs4/WebTunnel; 24-hour reliability.

Production integration (vault fold, deletion wipe, chat UI, scalable ledger, route preference
negotiation, end-to-end receipts hardening) remains frozen/on hold.

## 8. Post-review follow-ups (2026-12-22)

- **Failed receipt encryption no longer drops a good message.** `drainInbox` catches receipt
  creation failure inside the delivery transaction and still commits the decrypted message as
  `DELIVERED`, simply omitting the receipt from the outbox; `markRead` likewise commits `READ`
  even if read-receipt encryption fails. Tested with the dev-only
  `MlsDevFaults.armReceiptEncryptionFailure` hook in `MlsDevReceiptsInstrumentedTest`.
- **Automatic receipts consume the five-message ratchet window.** Documented in `TextLab` and the
  lab README: five automatic receipts across routes can advance the ratchet far enough to make an
  older message on the other route undecryptable; Milestone 7 keeps both phones exclusively on
  Tor.
- **Missing state file no longer silently creates a new identity.** `MlsDevStore.loadOrCreate()`
  now fails closed with `MlsDevStateMissingException` when the state file is absent while its
  Keystore key exists; a new identity is only created when both state and key are absent.
  Instrumented test `missingStateFileWithExistingKeyFailsClosedInsteadOfNewIdentity` verifies the
  state file is not recreated and the key is preserved. (The production vault still needs an
  explicit identity lifecycle for the fully-absent case; that remains vault-integration work.)
- **Benchmark interpretation corrected.** Ledger "commit" time excludes the journal's full-history
  rewrite and a real message send spans three journaled commits; see the review correction in
  section 5. Production vault storage will use an encrypted database (e.g. SQLCipher keyed via
  Android Keystore) and will benchmark the live monolithic vault file during the vault milestone.
