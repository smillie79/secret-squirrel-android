# Milestone 7E.2 fix — first-setup recovery, early Receive display and Orbot label (2026-12-23)

**Branch:** `fix/setup-display-label`, created from `fix/direct-warning-and-cancel` at
`9d455dd` (not merged at time of writing). Parent 7E.2 branch:
`experiment/7e2-privacy-indicator` at `a9cf3bd`.

## Reviewer patch applied

`setup-display-label.patch` was not present on the supplied laptop, so it was
reconstructed from the provided diff. `git apply --check` and `git apply` passed, and
every patched file matched the reviewer's new-side git blob hash:

- `MlsDevMessaging.kt` → `fc1ac84687c715158f014c0dc535ae285f162c0d`
- `MlsDevStore.kt` → `aa7008d1ec993848837dd5a4ebd86023ad0e49d4`
- `MlsDevStoreInstrumentedTest.kt` → `b5a08b69caffdfb4ebf38ce2817e41e9c940e8e0`
- `PrivacyIndicator.kt` → `8de6760cea3e69d7a9f1e0540ef211099def59d4`
- `TextLab.kt` → `ce0b24e17fe24aaadce39f105ee596c99dfdbb48`
- `tools/torlab/README.md` → `52fe5fa03151fcf30c4e7d931aa0ec08d348bd03`

Reconstructed patch archive SHA-256:
`533cf8770289aabfdd6056507eff6f3b6e5af9e70ca67861a731ea671e39c90f`.

## Changes

1. **First-setup lockout fix (`MlsDevStore`, `MlsDevMessaging`, store test):**
   - Writes `<state>.setup-pending` via `AtomicFile` before creating the Keystore key
     and removes it once sealed state is on disk. Marker write/existence and removal are
     checked.
   - If setup is interrupted, the next `loadOrCreate()` discards the unused key and
     starts setup again. A complete state with a leftover marker is reopened as the same
     identity and finishes marker removal. A finished identity that later loses its state
     file without the marker still throws `MlsDevStateMissingException`.
   - Wipe path and test cleanup include the marker.
2. **Messages shown before ACK/receipt completion (`TextLab`):**
   - `PairStore.run` takes an `onMessages` callback invoked immediately after
     `drainInbox` for durably saved inbound messages, before ACK and receipt relay rounds.
     `pendingInbound()` recovery avoids showing an envelope twice; presented ids are
     recorded for post-display READ marking.
   - Activity displays `Received N. Saved on this phone. Confirming with the relay…` plus
     the message lines during confirmation, then the final summary. `markPresentedRead()`
     is queued on the single worker behind the active Receive, and only runs after the
     UI callback actually showed the text. If confirming fails after display, the error
     is appended and received text is retained for retry.
3. **Honest Tor label (`PrivacyIndicator`, README):**
   - `● Tor verified` → `● Reached via Orbot`; details now state the reply came through
     the Orbot port and that the app cannot check which app owns that port or prove Orbot
     / the Tor network itself is working correctly. `Checking` details updated too.
4. **CI branch triggers (`.github/workflows/ci.yml`):**
   - Added `'experiment/**'` and `'fix/**'` to `on.push.branches`.
   - Changed both long branch `if:` conditions (`Verify production APK excludes dev/Tor
     lab code` and the `torlab` job) to include
     `startsWith(github.ref, 'refs/heads/experiment/')` and
     `startsWith(github.ref, 'refs/heads/fix/')`, while keeping
     `development/0.3.0-torlab`. This ensures CI cannot skip the Tor job on these
     branches while still reporting green.

## Verification

- Host tests: `python3 -B tools/torlab/test/test_ci_tools.py` **11/11 PASS**;
  `tools/torlab/test/check.py` **PASS**.
- Lab Android build/lint with real current toolchain: `:app:assembleDebug
  :app:assembleDebugAndroidTest :app:lintDebug` with `-PssMlsSpike=true -PssTorLab=true`
  **PASS**.
- `MlsDevStoreInstrumentedTest`: **3/3 PASS**, including
  `interruptedFirstSetupStartsAgainInsteadOfLockingOut` (marker left after interrupted
  key creation, restart succeeds, leftover marker after saved state keeps the same
  identity, later missing state without marker still fails closed) and
  `missingStateFileWithExistingKeyFailsClosedInsteadOfNewIdentity`.
- Emulator Receive display verification (API 34, fresh paired A/B lab identities over
  real Tor/Orbot/gateway):
  - Sent 5 messages as A, then Receive as B: within the Receive operation the UI showed
    `Received 5. Saved on this phone. Confirming with the relay…` with all five message
    texts; the final summary
    `Joined 0 • received 5 • already delivered 0 • receipts 0 • rejected 0 • unconfirmed ACKs 0`
    appeared later (approx. 8 s later in polling), followed by all five messages and
    `Relay accepted 5` receipts. Delivery statuses updated to `✓ read 5` after display.
  - Sent 5 more messages (`leave-test-01..05`), tapped Receive, observed the confirming
    state with all five texts, then pressed HOME while still confirming. After reopening
    and switching to role B, Receive returned
    `received 0 • already delivered 2` and no `leave-test-*` lines were shown as new;
    B's delivery summary later showed all 15 received messages as `✓ read`.
  - Sent 5 more messages (`stop-test-01..05`), tapped Receive, observed the confirming
    state, then stopped Orbot. The screen kept all five message texts and completed to
    `Joined 0 • received 5 … unconfirmed ACKs 2` with
    `Receipts queued; use Retry queue.` and header `○ Offline · waiting for connectivity`.
    No received text was lost or replaced by an error.
- `● Reached via Orbot` label verified live after `Check route` through Tor; details
  dialog includes the caveat that the app cannot check which app owns the Orbot port and
  cannot prove the Tor network itself is working correctly.
- CI YAML parsed successfully; `push.branches` includes `'experiment/**'` and `'fix/**'`;
  both long `if:` lines include the new branch prefixes. GitHub Actions execution is
  verified in the push notification/run log (and required to be green before merging to
  the 7E.2 branch).

## Remaining gates

- Merge to `experiment/7e2-privacy-indicator` only after the CI run on
  `fix/setup-display-label` is green with the `torlab` job actually executing; leave
  `development/0.3.0-torlab` untouched.
- Real two-phone Tor test (both phones on Tor) and the physical S24
  performance/battery, Wi-Fi/mobile handover, TalkBack/inset/landscape and independent
  review gates remain pending.
- Separate onion-service gateway port for stronger transport proof remains deferred.
