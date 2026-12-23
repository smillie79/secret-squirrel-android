# Milestone 7E.2 fix — direct IP warning and cancellation race (2026-12-23)

**Branch:** `fix/direct-warning-and-cancel`, created from Milestone 7E.2 commit `a9cf3bd`
(not merged). **Parent branch:** `experiment/7e2-privacy-indicator` at `a9cf3bd`.

## Reviewer patch applied

The reviewer's `direct-warning-and-cancel.patch` was not present in the supplied laptop
Downloads folder, so it was reconstructed from the provided diff. Two omitted/truncated
context lines were restored to match the `a9cf3bd` baseline before application. After
application, every patched file matched the reviewer's new-side git blob hash:

- `PersistentWire.kt` → `94f59e4a876fd5fdf1fd6de362665fa6ec9e8050`
- `PrivacyIndicator.kt` → `3bf5a686b86b7c783ffb0ae7a60850ae09233d7b`
- `PrivacyState.java` → `fb953cf0fffec1a5c31cf8b8c2312d5d847160ed`
- `TextLab.kt` → `711b63012659389ad3cd48eda776055b85fa9eb9`
- `tools/torlab/README.md` → `e6a03e635c760c5eb0deea7f9a02d7c33a200fd7` (before the
  supplementary clarification added below)
- `PrivacyStateTest.java` → `48050ed3917dbee31435086cdaedd8ec184dc494`

`git apply --check` and `git apply` passed. Reconstructed patch archive hash:
`54d69f50c7214195b13bccaa1bdb45d9b21608e648ed6bb8b9a0d0c652d1943c`.

## Changes

1. **Direct IP warning no longer disappears** while direct remains selected:
   - `PrivacyState.selectRoute(direct)` / `directSelected()` track the selected route;
     `directSelected` survives `reset()` and `clear()` (credential edits), but is cleared
     by selecting Tor, route changes and background (`TextLab.reset()` calls
     `privacyBar.routeSelected(false)`).
   - `PrivacyIndicator.copy()` keeps the amber `#FFD082` warning for any state while direct
     is selected: `no connection confirmed` (offline/failure), `connecting`, or
     `last reply not recent` after expiry. A typed security failure stays red and appends
     `· direct, relay can see your IP`, with the IP exposure explanation in the dialog.
   - The 15 s expiry still applies to Tor verified (greens go to grey Unconfirmed); the
     direct warning never expires until Tor is selected or the screen is left.

2. **Direct socket cancellation race fixed** in `PersistentWire`:
   - Direct connections use `GatedSockets`, a socket factory that re-checks the connection's
     closed state under the `lifecycle` lock immediately before dialling.
   - `open(op, ticket)` checks `closed` and the route ticket under `lifecycle` just before
     creating the WebSocket; `onOpen` re-checks `closed` under the same lock; a ticket
     invalidated by a route switch then `cancel()` cannot start a new direct dial.
   - `failConnection()` atomically marks closed and captures the socket/client under
     `lifecycle` before cancelling/evicting outside the lock.
   - Pool copies use `ArrayList(pool.values)` / `ArrayList(entries)` instead of `toList()`
     to avoid a same-instant close crash while a route/app change is closing pools.

## Verification

- **Host tests:** `python3 -B tools/torlab/test/test_ci_tools.py` — **11/11 PASS**,
  including the new direct-warning/expiry/failure/credential-edit/stale-reply cases in
  `PrivacyStateTest.java`; `tools/torlab/test/check.py` **PASS**.
- **Real Android build/lint (current SDK/Toolchain):** `:app:assembleDebug`,
  `:app:assembleDebugAndroidTest`, `:app:lintDebug` with `-PssMlsSpike=true -PssTorLab=true`
  **PASS** (reviewer had compiled only against older Android/OkHttp/Kotlin stand-ins).
- **Android instrumentation:**
  - `PrivacyIndicatorInstrumentedTest` **2/2 PASS**, including a new view-level test that
    asserts the amber `#FFD082` colour/text after `routeSelected(true)`, after credential
    `clear()`, and grey `#DEE7EA` Offline after `routeSelected(false)`.
  - `PersistentTransportPolicyInstrumentedTest` **4/4 PASS**.
  - `PersistentRouteIsolationInstrumentedTest` **1/1 PASS** with Orbot + temporary direct
    harness: cross-route tokens rejected, separate TOR/DIRECT pools (1 each) coexist and
    reuse, stale ticket closes both pools (0 each), fresh Tor reopens
    (`torMs=5004.2`, `directMs=66.6`, `torReuseMs=982.5`, `directReuseMs=3.2`,
    `freshAfterRouteCloseMs=5286.8`).
- **Emulator direct-warning checks (API 34, temporary direct harness):**
  - Selecting direct immediately shows amber
    `▲ Direct · relay can see your IP · no connection confirmed`.
  - Entering the direct token (credential edit) keeps the amber warning.
  - `Check route` succeeds via DIRECT; after **31 s** idle the header remains amber
    `▲ Direct · relay can see your IP · last reply not recent` (not grey Unconfirmed).
  - Failed direct attempt (forwarder down): header remains amber with
    `last reply not recent`; status reports `Could not confirm… No automatic route change.`
  - Tapping `Use Tor only` immediately clears amber to grey
    `○ Offline · waiting for connectivity`.
  - HOME during a direct `Check route` reopens Offline with no fatal exception.
- **Wrong-pin regression:**
  - Wrong-primary APK, Tor route: red `! Security verification failed`.
  - Wrong-primary APK, direct route: red
    `! Security verification failed · direct, relay can see your IP`.
  - Restoring the good-pin patched APK returned `● Tor verified` via real Tor/Orbot.
- **Tor regression:** `Check route` through Tor works on the patched connection code;
  Connecting → Tor verified, then 15 s expiry → Unconfirmed as before.
- **Race test note:** the reviewer separately ran 4,800 sub-3 ms direct→Tor switches with
  433 connections left open before the fix and 0 after. That dedicated stress harness is
  not in the patch or this repository; this verification relies on the reviewer's race
  test plus the route-isolation, lifecycle, and manual switch checks above.

## Deferred items and gates

Not in this fix branch (“worth fixing soon” from review):

- Rename `Tor verified` to the safer `Reached via Orbot`; stronger proof requires a
  separate onion-service gateway port.
- Display persisted messages before ACK/receipt rounds complete so 10 messages do not wait
  ~16 s behind receipt traffic.
- Reproduce and fix first-setup crash/lockout when the key exists but the state file does
  not.
- The earlier public history exposure of the lab gateway's private address/network/firewall
  details is low risk and was intentionally not rewritten; no private identifiers are in
  this patch or its docs.

Still pending before merge: physical S24 performance/battery, physical Wi-Fi/mobile
handover, full TalkBack traversal and physical inset/landscape checks, and independent
review (the patch author is a second pair of eyes, not an independent reviewer).
