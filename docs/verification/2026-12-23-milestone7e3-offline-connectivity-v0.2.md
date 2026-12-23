# Milestone 7E.3 — Offline Connectivity 0.2 consent, snapshot and storage hardening (2026-12-23)

**Branch:** `experiment/7e3-offline-connectivity` (isolated experimental branch; **not
merged**). `experiment/7e2-privacy-indicator` remains frozen at `e458ecb` for the physical
two-phone baseline; `development/0.3.0-torlab` remains at `93de6db`. Offline Connectivity
stays disabled by default and isolated; no UI switch, radio discovery, peer
authentication, transmission, MLS endpoint integration or controller is wired.

**Supersedes v0.1 on this branch:** commit `8f0b26f` integrated the original
`Secret-Squirrel-Offline-Connectivity-0.1.zip` core; review then experimentally confirmed
that restoring a `NEARBY_ONLY` snapshot under `CARRY` made previously restricted messages
eligible for courier forwarding. v0.2 fixes that defect and implements the required
hardening.

## v0.2 requirements implemented

1. **Originating consent persisted per packet.** `Packet.consent` (`NEARBY_ONLY` or
   `CARRY`, never `OFF`) is retained through snapshots and restores. The legacy 4-arg
   constructor defaults to the most restrictive `NEARBY_ONLY`. `enqueue` requires
   `packet.consent == current mode`, so a nearby-only packet cannot be silently enqueued
   under Carry; `withConsent` returns a copy and never mutates the original.
2. **Versioned snapshot format.** `OfflineConnectivity.SNAPSHOT_VERSION = 2` is written as
   the first integer; the snapshot records the mode, count, and per-record
   local/cargo flag, originating consent, IDs, expiry, length and sealed bytes. Version 1
   (`0x53434f31`), unknown versions, invalid ordinals, malformed cargo consent, truncated
   and trailing-data snapshots fail closed with `IOException`.
3. **Restoration never widens permissions.** `restore` keeps every local packet's
   persisted consent independent of the current mode. Restoring a `NEARBY_ONLY` snapshot
   under `CARRY` leaves the packet restricted (`canOffer(..., recipientProven=false)` is
   false); re-snapshotting under `CARRY` and restoring again preserves the restriction.
   Cargo is restored only under `CARRY` and requires `CARRY` consent; cargo is dropped
   under narrower modes.
4. **Explicit renewed consent required before broader forwarding.** `renewForCarry(id,
   explicitConsent, now)` upgrades a local `NEARBY_ONLY` packet to `CARRY` only when the
   current mode is `CARRY`, `explicitConsent` is true, the packet is local and unexpired,
   and it is not already `CARRY`. Live `setMode(NEARBY_ONLY -> CARRY)` clears local
   copies and requires explicit requeue.
5. **Regression tests for every mode transition across restarts.** Host lab now runs 334
   policy/snapshot assertions (up from 233), covering all nine origin/target mode pairs
   across snapshot/restore, repeated re-snapshot/restore under `CARRY`, live transition
   matrix, explicit renewal gating, cargo cleanup, v1/malformed snapshots, consent/mode
   mismatch, limits/expiry and existing behavior. All 9,000 simulation outcomes and
   headline transfer counts remain identical and independently verified.
6. **Authenticated, encrypted, atomic snapshot storage.** Added lab-only
   `OfflineSnapshotStore.kt`: seals the whole snapshot with AES-256-GCM through Android
   Keystore (`MlsDevKeystore`), binds AAD to `ss-offline-snapshot-v2:<fileName>`, writes
   with `AtomicFile` (`startWrite`/`finishWrite`/`failWrite` rollback), validates envelope
   and payload size, fails closed on tampering, wrong file/AAD or missing/invalidated key,
   and provides `delete()` (snapshot/backup/new) and `destroy()` (also removes Keystore
   key) for revocation purge. No plaintext or snapshot bytes appear in the stored file.
7. **Courier cleanup defined after verified delivery.** `retireVerified(id)` removes both
   a locally pending original (`own`) and courier cargo (`cargo`) for the packet id. The
   Javadoc and integration README require calling it only after the app validates and
   commits an authenticated end-to-end recipient delivery receipt; unauthenticated wire
   data and read receipts must not call it, and read still requires actual display.
   Without a verified receipt, cargo remains until expiry or `cancel`/revocation.

## Verification

- **Host lab (`sh tools/torlab/offline/run.sh`):**
  - `334 policy and snapshot assertions passed`.
  - `9000 delivery and receipt outcomes match independent temporal reachability checks`.
  - Transfer counts unchanged: 1,596→1,287; 8,024→3,303; 24,471→3,614; delivery/confirm
    counts identical to v0.1.
- **Android instrumentation (API 34 emulator, lab APK):**
  - `OfflineConnectivityInstrumentedTest` 1/1 PASS: default OFF, consent gates,
    snapshot restore under `CARRY` does not widen, explicit renewal required, live
    widening clears local copies.
  - `OfflineSnapshotStoreInstrumentedTest` 1/1 PASS: AES-GCM encrypted storage hides
    plaintext canary; authenticated tamper fails; wrong file/AAD fails; missing Keystore
    key fails closed; invalid save preserves committed snapshot; `destroy()` removes
    snapshot and key; restored Nearby-only snapshot remains non-forwardable until
    explicit renewal.
- **Build/exclusion:**
  - Host tests `test_ci_tools.py` 11/11 PASS; `check.py` PASS.
  - Default `:app:assembleDebug :app:assembleRelease` PASS; `verify_apk --mode default`
    PASS with `has_mlsdev_dex=false`, `has_offline_dex=false`.
  - Lab `:app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug` PASS;
    `verify_apk --mode lab` PASS with `has_mlsdev_dex=true`, `has_offline_dex=true`.
- **CI:** `torlab` job runs the Offline Connectivity host lab/verifier step and both
  offline Android test classes; branch CI result is recorded in the handover/status.

## Remaining work / gates

- No controller or settings UI: `OfflineSettings.kt.example` remains out of compilation;
  no mode is exposed until discovery/auth/persistence/MLS integration exists.
- Android radio discovery/transmission, authenticated peer matching, MLS endpoint
  integration, delayed receipt return and multi-intermediary design remain future work.
- `OfflineSnapshotStore` is a lab adapter; controller must still handle trusted time,
  rollback policy, expiry scheduling without contacts and purge of cached/in-memory state
  on revocation; never load snapshots from peers.
- Physical two-phone Tor baseline on frozen `e458ecb` remains the next milestone;
  Offline Connectivity stays isolated and disabled; WireGuard remains separate;
  production eligibility remains on hold until physical trials and review.
