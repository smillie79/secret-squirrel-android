# Secret Squirrel · Offline Connectivity 0.2 (lab-only experimental core)

**Status:** experimental, disabled-by-default policy/queue core on branch
`experiment/7e3-offline-connectivity` (not merged; `experiment/7e2-privacy-indicator` at
`e458ecb` remains the frozen physical-testing baseline). No UI switch, radio discovery,
transmission, peer authentication, MLS endpoint integration or controller is wired yet.
`OfflineSettings.kt.example` is intentionally kept out of compilation until a real
controller exists.

**Provenance:** v0.1 came from `Secret-Squirrel-Offline-Connectivity-0.1.zip`, SHA-256
`3f28a9342473119c8dc98122615f40f8eb85ed8cb772bb2f7ba50501d83ae3f9` (local development
archive outside this repository). Review confirmed a consent-widening defect in v0.1:
restoring a `NEARBY_ONLY` snapshot under `CARRY` made previously restricted messages
eligible for courier forwarding. v0.2 fixes this and implements the required consent,
versioned-snapshot, storage and courier-cleanup hardening below.

## v0.2 changes

1. **Originating transport consent is persisted per packet.** `Packet.consent` is
   `NEARBY_ONLY` or `CARRY` (never `OFF`) and is retained through snapshot/restore. The
   legacy 4-argument constructor defaults to the most restrictive `NEARBY_ONLY`.
   `enqueue` requires the packet's consent to match the current mode, so a nearby-only
   packet cannot be silently enqueued under Carry.
2. **Snapshot format is versioned.** `SNAPSHOT_VERSION = 2` is written as the first
   integer, followed by snapshot mode, count, and per-record local/consent/IDs/expiry/len/
   sealed bytes. Version 1 (`0x53434f31`) and malformed/truncated/unknown snapshots fail
   closed with `IOException`.
3. **Restoration never widens permissions.** Local packets keep their persisted consent
   regardless of the mode passed to `restore`; a `NEARBY_ONLY` packet restored under
   `CARRY` remains ineligible for unproven courier forwarding. Cargo is restored only
   under `CARRY`, requires `CARRY` consent, and is dropped under narrower modes.
4. **Explicit renewed consent is required for broader forwarding.**
   `renewForCarry(id, explicitConsent, now)` upgrades an existing local `NEARBY_ONLY`
   packet to `CARRY` only when current mode is `CARRY`, `explicitConsent` is true, and the
   packet is unexpired and still local. Live `setMode(NEARBY_ONLY -> CARRY)` clears local
   copies and requires explicit requeue; re-snapshotting a restored packet does not upgrade
   its consent.
5. **Regression coverage** exercises all nine origin/target mode transitions across
   snapshot/restart, the live transition matrix, re-snapshot/re-restore, explicit renewal,
   v1/malformed snapshots, consent mismatch, limits/expiry, and courier cleanup.
6. **Authenticated, encrypted, atomic snapshot storage.**
   `OfflineSnapshotStore` (lab Android adapter) seals the whole snapshot with AES-256-GCM
   through `MlsDevKeystore`; AAD binds `OfflineConnectivity.SNAPSHOT_VERSION` and the file
   name; `AtomicFile` provides temp-file write/rollback and committed-file replacement.
   Corrupt/tampered bytes, wrong AAD/file name or a missing/invalidated Keystore key fail
   closed. `delete()` removes snapshot/backup/new files; `destroy()` also deletes the
   Keystore key for revocation purge.
7. **Courier cleanup following verified delivery is defined.** `retireVerified(id)` is
   called only after the app validates and commits an authenticated end-to-end recipient
   delivery receipt; it removes a locally pending original and/or courier cargo copy.
   Unauthenticated wire messages and read receipts must never call it; read still requires
   actual display. Without a verified receipt, cargo remains until expiry or `cancel`/
   revocation.

## Reproduce

From the repository root:

```sh
sh tools/torlab/offline/run.sh
```

The script compiles `OfflineConnectivity.java` (Java 11 source/target) and `Lab.java` in
a temporary directory, runs 334 policy/snapshot assertions and 9,000 simulated delivery
scenarios (seed 731), independently verifies all 9,000 outcomes with `verify.py`, and
asserts the headline optimised-transfer counts. No network, credentials or third-party
dependencies are used.

Observed results (OpenJDK 21; 9,000 outcomes and transfer counts identical to v0.1/shipped
`results.txt`):

- 334 policy and snapshot assertions passed.
- Separate contacts: Bob received at 500 s, Alice confirmed at 900 s; courier restart and
  replay passed.
- 1%: direct 401/324, carry 462/334; transfers blind 1,596 vs skip-known 1,287.
- 5%: direct 932/893, carry 982/945; transfers 8,024 vs 3,303.
- 15%: direct 1,000/1,000, carry 1,000/1,000; transfers 24,471 vs 3,614.
- `9000 delivery and receipt outcomes match independent temporal reachability checks`.

Android instrumentation additionally covers:
- `OfflineConnectivityInstrumentedTest`: default OFF, consent gating, snapshot restore
  no-widening, explicit renewal and live widening clear.
- `OfflineSnapshotStoreInstrumentedTest`: plaintext canary absent from stored file,
  authenticated tamper failure, wrong-file AAD failure, missing-key fail-closed, invalid
  save preserving committed snapshot, and `destroy()` key/file purge.

These are synthetic stress cases (three devices, 512-byte placeholder, one-minute ticks,
invented distances/radios); they are not a claim about real device density, airtime,
battery or Android background scheduling.

## Core safeguards exercised by the host lab

Default `Mode.OFF`; explicit item permission and mode/consent gates; unverified/blocked
contact rejection; duplicate detection; conflicting packet rejection; versioned queue
snapshot/restore with no consent widening; expired and over-TTL packet rejection; 128
local + 128 carried packet limits; 4 KiB packet cap; 24-hour maximum remaining lifetime;
separate endpoint delivery (`ENDPOINT`) from courier storage (`STORED`); cargo CARRY-only
consent; explicit renewal; verified receipt cleanup for own and cargo; revocation via
mode change/cancel; one-intermediary cooperative rule (`canOffer`/`accept`).

## Remaining integration contract (when adapters/controller exist)

1. **Do not expose a settings mode yet.** `OfflineSettings.kt.example` is only a sketch.
   Preserve the Tor route banner and show nearby activity independently.
2. **Consent and revocation.** Off is the default. Nearby only allows verified endpoint
   contacts. Carry requires consent from both sides and conversation-level permission.
   Stop all sessions before policy changes; purge queued copies, cached snapshots and
   pending callbacks on revocation. Calls to `renewForCarry` are the only way to widen
   an existing local packet's consent, and must be backed by a fresh user approval.
3. **Snapshot/storage controller.** Use `OfflineSnapshotStore` for sealed atomic
   persistence; call `restore(currentMode, now)` with the current consent. The core now
   persists and enforces per-packet consent, but a controller is still responsible for
   trusted time/rollback handling, scheduling expiry without contacts, and purging
   cached/in-memory snapshots on revocation. Never load snapshots from peers.
4. **Sealed envelopes only.** The app outbox owns durable messages. Do not mutate MLS
   state for courier handoff; integrate endpoint dedupe, group epoch, replay protection
   and receipts. Route `ENDPOINT` packets through the existing authenticated validator
   before any MLS/display operation. Persist inbox/replay/MLS/receipt atomically before
   ACK; repeat arrivals resend the stored receipt without duplicate plaintext.
5. **Privacy.** Never broadcast pending lists, account IDs or stable identifiers. Use
   fresh per-envelope UUIDs/destination tokens. Treat model booleans and IDs as trusted
   inputs from authenticated sessions, never from the wire. Timing, size and encounter
   correlation remain unsolved; no anonymity or malicious-courier resistance claim.
6. **Radios and first trial.** Implement one foreground transport first (e.g. isolated
   LAN with paired peers), bind to the selected local network, authenticate the session,
   then evaluate hotspot, Wi-Fi Direct and BLE separately. Gate permissions by OS/features.
   No Samsung dependency and no automatic internet validation/fallback. Start with one
   intermediary per path; add quotas, rate limits, backoff, clock-skew and abuse testing
   before wider trials.
7. **Physical test.** Three consenting phones with cellular disabled, internet physically
   disconnected and radios enabled: Alice/courier/Bob; transfer once, power-cycle courier,
   meet Bob; drop first return receipt, repeat contact, return to Alice; record packet
   counts/time/battery/outcomes without message bodies or stable peer IDs; require one
   inbox insertion, no premature delivery/read state, no unintended network traffic,
   eventual receipt, and no forwarding after expiry or opt-out. Repeat storage-full,
   permission-revoked and screen-off cases.
