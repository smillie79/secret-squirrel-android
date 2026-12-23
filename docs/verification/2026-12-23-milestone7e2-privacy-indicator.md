# Milestone 7E.2 — Privacy indicator (2026-12-23)

**Branch:** `experiment/7e2-privacy-indicator`, created from Milestone 7E.1 commit
`765963c` (not merged). Baseline `development/0.3.0-torlab` remains at `93de6db`.

**Source package:** `Secret-Squirrel-Privacy-7E2.zip` (SHA-256
`bea33a2281bb66dbc823718cca9f34637a17cf2502abb3cd150a2a098ac7310a`, retained in the local
development archive outside this repository). The package was adapted to the current
`TextLab.kt` at `765963c` and to the reviewer's connection-status/message-delivery status
split.

## Implementation

- Pure Java `PrivacyState` state machine (no Android UI, network, credentials or
  addresses) plus lab-only `PrivacyIndicator` header and details dialog.
- `TextLab` attaches the privacy header above the scrollable conversation and keeps it
  permanently pinned at the top.
- Every existing `wire.call` (health, publish, take, send, ack, inbox, including receipt
  traffic) is wrapped by `PrivacyIndicator.Scope.observe(ticket)`; no extra network
  requests or telemetry are generated.
- A separate **Message delivery** section below the conversation summary shows local
  per-message indicators from the encrypted ledger: `○ queued`, `◐ relay accepted`,
  `● delivered`, `✓ read` (with sent/received and route labels). The privacy header reports
  only how the last relay request travelled; it never claims message delivery.
- `PersistentWire` now preserves sanitised typed failure causes (fixed messages only) for:
  - `SSLPeerUnverifiedException` / `CertificateException` → Security verification failed;
  - `ConnectException` / `NoRouteToHostException` / `SocketTimeoutException` → Offline.
  No error text or credentials are exposed.

### Indicator states

| State | Colour | Meaning |
|---|---|---|
| `●  Tor verified` | green `#74E5A6` | Recent successful Tor request; earned only after an authenticated verified reply |
| `▲  Direct · relay can see your IP` | amber `#FFD082` | Recent successful direct-WSS request; relay can see the device IP |
| `!  Security verification failed` | red `#FF9A94` | Typed certificate/peer verification failure; sticky until a verified success or reset |
| `…  Connecting` | blue `#8ED6FF` | Request in flight establishing/awaiting verification; selecting Tor alone never turns green |
| `○  Offline · waiting for connectivity` | grey `#DEE7EA` | Initial/no connectivity, or connection/timeout failure |
| `?  Unconfirmed · previous verification expired` | grey `#DEE7EA` | Tor/Direct verification expired after 15 s, or an unknown/unconfirmed result |

Tap opens a details dialog with the state explanation and explicit wording that contact
verification, message encryption and delivery (queued/accepted/delivered/read) are
separate checks. The bar is focusable with a content description for accessibility.

### Protections

- **15-second expiry:** `PrivacyState.current(now)` turns Tor/Direct into Unconfirmed at
  15 s; `PrivacyIndicator` checks local state every 500 ms while showing Tor/Direct.
- **Stale response protection:** the worker captures a `Scope(generation)` on the main
  thread; `reset()` increments both generation and request ids. Late replies after HOME,
  role/credential edits or route changes are ignored. Overlapping requests accept only the
  latest request id.
- **Session and credential changes:** `TextLab.reset()` clears on route/role changes and
  background; `onPause()` pauses/clears; a `TextWatcher` clears on token edits.
- **Security red is typed only:** `PrivacyState.finish()` walks up to 12 causes for
  `SSLPeerUnverifiedException` or `CertificateException`; arbitrary `IOException` never
  turns red. Red persists across later errors until a verified success or reset.
- **No extra traffic/telemetry:** `PrivacyState` and `PrivacyIndicator` import no network
  APIs and write no logs; they only wrap existing requests and display local state.

## Verification

- **Host Java state regression:** `tools/torlab/test/PrivacyStateTest.java` compiled and
  run by `tools/torlab/test/test_ci_tools.py`; **11/11 host tests PASS** (state expiry,
  stale scopes/replies, overlapping requests, offline/unconfirmed classification, typed
  TLS failure, sticky security, reset).
- **Android build/lint:** `-PssMlsSpike=true -PssTorLab=true :app:assembleDebug
  :app:assembleDebugAndroidTest :app:lintDebug` **PASS**.
- **Android instrumentation:** `PrivacyIndicatorInstrumentedTest` verifies the pinned
  structure (header TextView above ScrollView), initial Offline label, grey colour
  `#DEE7EA`, dark background `Color.rgb(9,48,48)` (#093030), focusability and
  content description. **PASS** (1 test, 3.1 s; `PersistentTransportPolicyInstrumentedTest`
  also re-run 4/4 PASS on this branch).
- **Manual UI/visual verification (API 34 emulator, real Orbot/gateway where noted):**
  - Initial launch: header pinned at top bounds `[0,63][1080,195]`, text
    `○ Offline · waiting for connectivity`, details dialog opens and states transport
    versus delivery distinction.
  - Token edit clears indicator to Offline; role toggle clears to Offline.
  - **Local Queue text without network:** header stays `○ Offline` while Message delivery
    shows `Summary: ○ queued 1 · ◐ relay accepted 0 · ● delivered 1 · ✓ read 0` and an
    individual `02 sent via TOR — ○ queued` row. This demonstrates the privacy/delivery
    distinction directly.
  - `Check route` through real Tor: header shows `… Connecting` while working, then
    `● Tor verified` after the authenticated reply; after 16 s it automatically becomes
    `? Unconfirmed · previous verification expired`; content description updates.
  - Background HOME during an in-flight `Check route`: reopening shows `○ Offline`; the
    late reply did not turn it green.
  - Orbot stopped + `Check route`: header `○ Offline` (status "Could not confirm… No
    automatic route change"); after restarting Orbot, `Check route` returns to
    `● Tor verified`.
  - Wrong-pin lab APK against the live gateway: `Check route` shows
    `! Security verification failed` (red), proving typed TLS failure survives
    `PersistentWire`; restoring the good-pin APK recovers `● Tor verified`.
  - Temporary direct-WSS harness: after explicit direct consent and authenticated direct
    reply, header shows `▲ Direct · relay can see your IP` (amber); harness removed.
  - Header stays pinned at identical bounds when the content is scrolled.
  - Font scale 1.3: header remains fully visible (height increases to `[0,63][1080,210]`).
  - `FLAG_SECURE` is retained, so emulator screenshots are intentionally black; visual
    layout verification used UI hierarchy bounds/text/accessibility plus instrumentation
    view assertions rather than screenshots.
- **Full acknowledgement lifecycle MLS re-validation (reviewer qualification):**
  `MlsBidirectional100InstrumentedTest` was updated to ACK every accepted envelope after
  the durable `drainInbox` commit and to assert both mailboxes are empty. Full run
  (`count=100`) **PASS** in 729.1 s:
  - 100 messages A→B + 100 messages B→A (200 total), 200 encrypted delivery receipts
    (100 each way); 0 rejected, 0 transport retries, all delivery states `DELIVERED`.
  - **401 accepted envelopes ACKed** (1 welcome + 100 phase-1 messages + 200 phase-2
    receipts/messages + 100 phase-3 receipts), **0 unacked**, final inbox checks returned
    0 envelopes for both A and B.
  - Phase timings: 278.7 s + 344.1 s + 87.9 s; **810 Wire requests**; gateway processing
    p50 4.10 ms / p95 8.36 ms (one 1086.9 ms outlier); gateway round trip p50 749.4 ms /
    p95 1073.6 ms; Wire total p50 750.3 ms / p95 1077.6 ms; 6 persistent connection
    opens across batch phases.
  - Lab mailboxes were rotated after the run; this closes the reviewer's unacknowledged
    bulk-envelope qualification.

## Limits and merge gates

- Emulator-only verification; physical S24 performance/battery, physical Wi-Fi/mobile
  handover and physical-device repetition remain pending.
- Full TalkBack traversal and physical-device font/inset/landscape checks were not
  performed headlessly; accessibility attributes and font scaling were verified.
- Branch is not merged; temporary direct harness was removed, gateway remains on primary
  cert with default server configuration, and lab tokens were cleaned from emulator
  storage after testing.
