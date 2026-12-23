# Milestone 7E.1 follow-up verification — reviewer-requested gates (2026-12-23)

**Branch:** `experiment/7e1-persistent-tor` (not merged)

**Baseline:** `development/0.3.0-torlab` at `93de6db` (unchanged)

**Scope:** emulator-only follow-up tests requested before promoting persistent transport.
Physical S24 performance/battery and physical Wi-Fi↔mobile handover remain pending
device availability.

## Follow-up code changes

- `PersistentWire` now logs distinct close reasons: `idle_timeout` (idle bound) and
  `max_age` (5-minute lifetime bound).
- `PersistentTransportPolicy` exposes `idleTimeoutMs()` and a lab-instrumentation-only
  override (`setIdleTimeoutForTest` / `resetIdleTimeoutForTest`); the default UI idle
  timeout remains **30 s** and the 5-minute maximum age is unchanged.
- Added manual (non-CI) instrumentation probes:
  `PersistentPinProbeInstrumentedTest` (`SS_PINPROBE`),
  `PersistentLifecycleInstrumentedTest` (`SS_LIFECYCLE`),
  `PersistentRouteIsolationInstrumentedTest` (`SS_ISOLATION`) and
  `MlsBidirectional100InstrumentedTest` (`SS_MLS100`).
- `PersistentTransportPolicyInstrumentedTest` extended with idle-override coverage.
- `tools/torlab/README.md` documents the probes, defaults and lab-harness requirements.

## 1. Live certificate rejection and rotation with persistent connections

The gateway served the real primary and backup Let's Encrypt certificates in turn while
four lab APK pin sets were tested over the real Orbot/Tor onion route with
`PersistentWire`. `mode=open` performs two health requests on one connection; reconnect
rows start on primary, swap the gateway to backup during a >30 s pause, then reopen.

| Row | Gateway cert | Client pin set | Observed | Result |
|---|---|---|---|---|
| 1 | primary | primary + backup (good) | first+second ok; 1 open; reused | PASS |
| 2 | primary | wrong primary + correct backup | open failed (0 opens, failure close) | PASS (rejected) |
| 3 | primary | correct primary + wrong backup | first+second ok; matched primary | PASS |
| 4 | backup | primary + backup (good) | first+second ok; matched backup | PASS |
| 5 | backup | wrong primary + correct backup | first+second ok; matched backup | PASS |
| 6 | backup | correct primary + wrong backup | open failed (0 opens, failure close) | PASS (rejected) |
| 7 | backup | both wrong | open failed (0 opens, failure close) | PASS (rejected) |
| 8 | primary → backup | good | first ok; 2 opens; second ok on backup | PASS (reconnect accepted) |
| 9 | primary → backup | correct primary + wrong backup | first ok; second rejected; 1 open; both closes failure | PASS (pin revalidated on reconnect) |
| 10 | restored primary | primary + backup (good) | first+second ok; 1 open | PASS |

After the matrix the gateway was restored to the primary certificate (hash verified
against the safety copy) and the good-pin APK was reinstalled. The temporary wrong-pin
APKs were kept outside the repository.

## 2. Direct and Tor persistent isolation matrix

`PersistentRouteIsolationInstrumentedTest` ran with Orbot active plus a temporary
loopback-only direct-WSS test harness through the real gateway (TLS pin checks still
enforced; harness removed afterwards).

| Check | Observed | Result |
|---|---|---|
| Direct token on TOR route | rejected (`failed=true`) | PASS |
| Tor token on DIRECT route | rejected (`failed=true`) | PASS |
| Valid Tor persistent connection | cold 3777.7 ms; 1 TOR pool entry | PASS |
| Valid Direct persistent connection | 98.2 ms over loopback harness; 1 DIRECT pool entry while TOR remained 1 | PASS |
| Tor reuse | 678.1 ms, no new open | PASS |
| Direct reuse | 2.8 ms, no new open | PASS |
| Stale route ticket | `IllegalStateException`; both TOR and DIRECT pools closed (`connection_closed cancelled` ×2) | PASS |
| Fresh Tor after route-change closure | new open 3717.0 ms; succeeded | PASS |

The temporary lab-gateway TCP passthrough, host forwarder, emulator DNAT rule and `adb
reverse` were removed; no public direct path was retained.

## 3. Full 100-message bidirectional MLS test with encrypted receipts

`MlsBidirectional100InstrumentedTest` ran two independent MLS identities with separate
Keystores/files in one Android process, each using its own `PersistentWire` over the real
Tor gateway (one emulator). Result:

- **100 messages A→B and 100 messages B→A**: 200/200 decrypted with matching plaintext.
- **100 encrypted delivery receipts in each direction**: 200/200 receipt control frames
  encrypted as MLS application messages, processed, and all 200 outbound message records
  advanced to `DELIVERED`.
- **0 rejected envelopes, 0 transport retries**, 0 crashes; total test time **413.7 s**.
- **408 Wire requests**: gateway round trip p50 716.8 ms / p95 1220.7 ms; Wire total p50
  717.5 ms; gateway processing p50 5.48 ms; 5 connection opens (idle reconnects between
  batch phases).
- Phase timings: A→B+receipts 197.2 s; B→A+receipts 186.5 s; final receipt/dedup fetch
  17.4 s.

Scope note: this is two identities in one app process, not two physical devices. In this
initial run bulk envelopes were deliberately not ACKed to keep the run bounded; the lab
mailboxes were rotated after the test. This qualification was subsequently closed by the
full acknowledgement-lifecycle rerun in
`2026-12-23-milestone7e2-privacy-indicator.md` (401 ACKs, both mailboxes empty).

## 4. Sustained traffic beyond the 5-minute connection lifetime

`PersistentLifecycleInstrumentedTest` mode `age` kept one Tor connection active with
12-second health calls for **337.7 s** (27 calls):

- 0 failures; `reused` changed from false (initial open) to true for 23 consecutive
  calls, then false (reopened) at the 5-minute boundary, then true again.
- 2 `ws_open_total` events; `connection_closed` reasons **`max_age`** and final `cancelled`.
- `reopensAfterAgeClose = 1`; maximum call time 3890.1 ms (the bounded reopen).
- Confirms the 5-minute max lifetime closes the WebSocket even under continuous traffic
  and that the next call transparently reconnects with a fresh pinned client.

## 5. Physical S24 performance and battery measurements

**Pending — not run.** No physical S24 was connected in this session (`adb devices` showed
only the API 34 emulator). Emulator battery level remained static at 100% and cannot
represent S24 radio/CPU battery drain. Physical S24 timing, battery and handover must be
measured before changing defaults or merging.

## 6. Wi-Fi ↔ mobile handover during an active conversation

**Pending physical devices.** Emulator forced-Tor-failure tests already demonstrate
fail-closed behaviour and queue recovery; an emulator network toggle is not a substitute
for physical Wi-Fi/mobile radio handover and carrier NAT behaviour.

## Idle-timeout comparison and default recommendation

Client idle timeouts were compared by overriding the lab probe timeout and measuring
whether a connection was retained (`openBeforeSecond=1`, ~0.7 s request) or closed and
reconnected (~3.8–3.9 s cold open). The lab gateway's WebSocket server idle timeout is
now configurable (`--ws-idle-timeout`, default 60 s).

Initial run against the default 60 s server timeout:

| Client idle | Pause | Observed pool before second call | Close reason | Second call |
|---:|---:|---:|---|---:|
| 30 s | 35 s | 0 | `idle_timeout` | 3848 ms (new connection) |
| 60 s | 35 s | 1 | — | 696 ms (reused) |
| 60 s | 65 s | 0 | `idle_timeout` | 3900 ms (new connection) |
| 120 s | 35 s | 1 | — | 699 ms (reused) |
| 120 s | 65 s | 0 | **`peer_closing` (gateway 60 s)** | reconnect (test expected reuse) |
| 120 s | 125 s | 0 | **`peer_closing` (gateway 60 s)** | 3769 ms (new connection) |

Finding: a 120 s client timeout cannot be evaluated against the default 60 s server
timeout — the gateway closes first with `peer_closing`. A 60 s client timeout also races
the default 60 s server boundary.

Rerun with the gateway server idle timeout temporarily raised to 150 s:

| Client idle | Pause | Observed pool before second call | Close reason | Second call |
|---:|---:|---:|---|---:|
| 60 s | 65 s | 0 | `idle_timeout` | 4172 ms (new connection) |
| 120 s | 65 s | 1 | — | 755 ms (reused) |
| 120 s | 125 s | 0 | `idle_timeout` | 4041 ms (new connection) |

With the server above the client timeout, the client bound is decisive: 60 s retains a
35 s pause and closes at 65 s; 120 s retains a 65 s pause and closes at 125 s. The gateway
was restored to its default 60 s server timeout after the comparison.

Resource/battery observations on the emulator:

- Emulator battery level stayed static at 100% throughout; this cannot represent S24
  radio/CPU battery drain. `tun0` counters were dominated by unrelated emulator/Tor
  background traffic (0–290 KB over 35 s pauses) and app-UID traffic deltas were small
  (≈2–12 KB across the pause, mostly the final health exchange). Physical S24 battery
  measurement is therefore still required before changing the default.
- The measured user-visible cost of an expired connection is the cold reconnect
  (~3.8–3.9 s on emulator) versus ~0.7 s for reuse; a 35 s conversation pause pays that
  penalty at 30 s idle but not at 60 s or 120 s.
- Privacy trade-off: 60 s and 120 s keep the same Tor circuit/stream (and long-lived
  correlation window) open longer across pauses; 120 s roughly doubles the idle
  linkability window relative to 60 s, though the 5-minute `max_age` bound still applies.

**Recommendation:** keep the default client idle timeout at **30 s** until physical S24
battery measurements are available. If a longer idle timeout is desired for everyday
conversation pauses, **60 s** is the smallest candidate that avoids a reconnect after a
30–60 s pause, but the gateway server timeout must be raised above 60 s (for example
90 s) and the privacy/correlation trade-off reviewed. 120 s requires raising the server
timeout above 120 s (150 s was used for this comparison) and should not be adopted
without physical battery evidence.
