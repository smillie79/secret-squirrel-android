# F12 — Interrupted cleanup-marker write verification

**Date:** 2026-12-22  
**Baseline:** `development/0.3.0` from frozen v0.2.8 (`6bef9a4`)  
**Scope:** `VaultStore` cleanup marker (`ss_cleanup_pending.json`) across process death
before marker commit, after commit, and during cleanup. Emulator instrumentation uses
the existing API 34 AVD; no physical-phone claim is made here (F05 remains separate).

## Marker states and decision

Android `AtomicFile` writes the replacement to `ss_cleanup_pending.json.new` and only
renames it to the committed base after a previous base (if any) is moved to `.bak`.
The deletion workflow never starts directory removal, file deletion or Keystore
deletion unless `markCleanupPending` returned true with the base committed.

| Files present after interruption | Meaning | Decision / behaviour |
|---|---|---|
| none | No deletion intent | Open normally |
| `.new` only | Interrupted marker write before commit; no deletion began | **Uncommitted** — `hasPendingCleanup()` false, `readPendingCleanup()` null; startup deletes the stale `.new`; old vault/data is preserved |
| base only | Committed marker | **Pending cleanup** — recovery wipes before opening any vault and clears marker only after verification |
| `.bak` only | Committed base moved aside during AtomicFile replacement before new base rename | **Pending cleanup** — read `.bak`, wipe, clear all marker files |
| base + `.new` | Committed base plus uncommitted sidecar | Read committed base (ignore `.new`); wipe clears base, `.bak` and `.new` |
| `.bak` + `.new` | Interrupted replacement of an existing committed marker | Read committed `.bak`; `.new` is uncommitted; wipe clears all |
| leftover `.bak`/`.new` after cleanup | Interrupted cleanup | Committed marker state still blocks onboarding; retry completes wipe and clears all |

`hasPendingCleanup()` and `readPendingCleanup()` now consider only committed base and
`.bak` markers. `cleanupUncommittedCleanupMarker()` removes only the `.new` sidecar on
startup when no committed marker exists. `clearPendingCleanup()` still deletes and
verifies absence of all three files after a fully successful wipe.

## Regression tests

Instrumentation (`LocalWipeInstrumentedTest`, API 34 emulator):

- `loneNewMarkerIsUncommittedAndDoesNotWipeVault` — writes a valid `.new` marker only;
  confirms no pending cleanup, old vault/media/Keystore keys survive; startup deletes
  the stale `.new`.
- `backupMarkerRecoversASWipe` — writes `.bak` only; confirms it counts as committed and
  startup recovery wipes and clears base/`.bak`/`.new`.
- `baseMarkerWinsOverNewSidecarAndWipeClearsAllMarkerFiles` — base `REMOVED` + `.new`
  `UNAVAILABLE`; confirms base status wins and wipe clears all marker files.
- `cleanupUncommittedMarkerPreservesCommittedBase` — removes only `.new`, preserving the
  committed base and its status.
- Existing `failedCleanupBlocksOnboardingAndRestartPreservesNewIdentity` covers blocked
  onboarding through recovery, restart recovery, and persistence of a replacement
  profile after another restart.

The validators list all four new instrumentation tests as mandatory named cases.
Results on the development commit are recorded by the normal two-consecutive-run check
(`python3 tools/ss-devtools/check.py --runs 2`) and the `connectedDebugAndroidTest`
report validation.
