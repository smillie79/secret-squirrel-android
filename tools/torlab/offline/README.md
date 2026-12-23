# Secret Squirrel · Offline Connectivity 0.1 (lab-only experimental core)

**Status:** experimental, disabled-by-default policy/queue core integrated on branch
`experiment/7e3-offline-connectivity` (not merged; `experiment/7e2-privacy-indicator` at
`e458ecb` remains the frozen physical-testing baseline). No UI switch, radio discovery,
transmission, peer authentication, MLS integration or persistence adapter is wired yet.
`OfflineSettings.kt.example` is intentionally kept out of compilation until a real
controller exists.

**Source package:** `Secret-Squirrel-Offline-Connectivity-0.1.zip`, SHA-256
`3f28a9342473119c8dc98122615f40f8eb85ed8cb772bb2f7ba50501d83ae3f9` (retained in the local
development archive outside this repository). The policy/queue core is copied verbatim
(SHA-256 `015e5bc31c95b20e695f3e50540934ca4c6e646206d7082c74edb0008bdb9e93`).

## Reproduce

From the repository root:

```sh
sh tools/torlab/offline/run.sh
```

The script compiles `OfflineConnectivity.java` (Java 11 source/target) and `Lab.java` in
a temporary directory, runs the 233 policy/snapshot assertions and 9,000 simulated
delivery scenarios (seed 731), independently verifies all 9,000 outcomes with
`verify.py`, and asserts the headline optimised-transfer counts. No network, credentials
or third-party dependencies are used.

Observed results (reproduced on OpenJDK 21; identical to the package's shipped
`results.txt`):

- 233 policy and snapshot assertions passed.
- Separate contacts: Bob received at 500 s, Alice confirmed at 900 s; courier restart and
  replay passed.
- 1% encounter chance: direct delivered 401/confirmed 324; carry delivered 462/confirmed
  334; blind transfers 1,596 vs skip-known 1,287.
- 5%: direct 932/893; carry 982/945; transfers 8,024 vs 3,303.
- 15%: direct 1,000/1,000; carry 1,000/1,000; transfers 24,471 vs 3,614.
- `9000 delivery and receipt outcomes match independent temporal reachability checks`.

These are synthetic stress cases (three devices, 512-byte placeholder, one-minute ticks,
invented distances/radios); they are not a claim about real device density, airtime,
battery or Android background scheduling.

## Core safeguards exercised by the host lab

Default `Mode.OFF`; explicit item permission and mode gates; unverified/blocked contact
rejection; duplicate detection; conflicting packet rejection; deterministic queue
snapshot/restore; expired and over-TTL packet rejection; 128 local + 128 carried packet
limits; 4 KiB packet cap; 24-hour maximum remaining lifetime; separate endpoint delivery
(`ENDPOINT`) from courier storage (`STORED`) and verified receipt retirement; revocation
via mode change/cancel; one-intermediary cooperative rule (`canOffer`/`accept`).

## Integration contract for the next milestone (when adapters exist)

1. **Do not expose a settings mode yet.** `OfflineSettings.kt.example` is only a sketch.
   Preserve the Tor route banner and show nearby activity independently.
2. **Consent and revocation.** Off is the default. Nearby only allows verified endpoint
   contacts. Carry requires consent from both sides and conversation-level permission.
   `enqueue(..., permitted, ...)` grants the current mode; widening from `NEARBY_ONLY` to
   `CARRY` clears offline copies and requires explicit requeue. Stop all sessions before
   policy changes; purge queued copies, cached snapshots and callbacks on revocation.
3. **Snapshot safety caveat (controller responsibility).** `OfflineConnectivity.snapshot`
   does not encode the previous mode, so `restore(snapshot, CARRY, ...)` cannot by itself
   tell whether local packets came from `NEARBY_ONLY`. The controller must persist the
   consent mode separately and purge/ignore a `NEARBY_ONLY` snapshot before restoring under
   `CARRY`; never restore an earlier nearby snapshot under broader consent. Snapshots must
   be authenticated and encrypted externally and written atomically.
4. **Sealed envelopes only.** The app outbox owns durable messages. Do not mutate MLS
   state for courier handoff; integrate endpoint dedupe, group epoch, replay protection
   and receipts. Route `ENDPOINT` packets through the existing authenticated validator
   before any MLS/display operation. Persist inbox/replay/MLS/receipt atomically before
   ACK; repeat arrivals resend the stored receipt without duplicate plaintext. Only a
   verified recipient receipt calls `retireVerified` (currently only removes local `own`
   packets; courier cargo cleanup needs the future receipt-return design). A read receipt
   still requires actual display.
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
