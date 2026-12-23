# Milestone 7E.1 — experimental persistent Tor transport (2026-12-23)

**Branch:** `experiment/7e1-persistent-tor` (created from the verified baseline
`development/0.3.0-torlab` at `93de6db`; baseline branch unchanged)

**Status:** experimental; not merged. Production tracks, vault, chat UI and production E2EE
integration remain frozen. The whole-file encrypted ledger remains a lab-only design.

## What changed

- The lab gateway accepts multiple sequential request/response frames on one WebSocket
  connection (server idle timeout 60 s) while remaining compatible with single-request
  clients. Each accepted response still includes `processing_ms`.
- New experimental `PersistentWire` reuses one WebSocket per active session instead of
  creating a fresh OkHttp client and connection for every request.
- `TextLab` uses `PersistentWire` on this branch. The original per-request `Wire` remains
  available for the A/B benchmark and as the verified baseline reference.
- New `PersistentTransportPolicy` defines session keys and connection lifetime bounds.

## Privacy protections implemented

| Requirement | Implementation | Verification |
|---|---|---|
| Separate Tor and direct connection pools | Distinct `torPool` and `directPool` maps; session key includes route | `PersistentTransportPolicyInstrumentedTest` |
| Never reuse connections across identities or routes | Key = route + role + identity scope + SHA-256 token hash; using a different key in the same route closes the old connection | Policy test; code review |
| Close connections immediately on route changes | `TextLab.reset()` (route change/background) calls `wire.cancel()`; stale `Route.Ticket` in `call` closes both pools and throws | Policy test; lifecycle flow |
| Revalidate certificate pins on every reconnection | Every connection open builds a fresh OkHttp client and `CertificatePinner` with primary + backup SPKI pins; connections are never pooled across reconnects | Code path; existing pin matrix on baseline |
| Preserve explicit direct consent | Direct WSS still requires the session dialog and `Route.confirmDirect()` ticket; direct pool only created with a direct ticket | Policy test; UI flow |
| Preserve fail-closed behaviour | Failed/open-rejected/timed-out connections close and throw; no automatic retry or cross-route fallback | Host/UI failure tests |
| Bound idle connection lifetimes | Idle timeout 30 s and maximum connection age 5 min; scheduler closes stale connections | Policy test; idle expiry test |
| Evaluate traffic-correlation risk | Persistent connections link multiple operations in time/volume to one Tor circuit (and direct IP); guards reduce accidental reuse but do not claim unlinkability | Analysis below |

### Traffic-correlation risk

The fresh-per-request baseline deliberately pays a connection setup cost on every request
to avoid reusing a network identity between operations. A persistent connection improves
latency by keeping one Tor stream (and one TLS session) open across multiple sends, inbox
fetches, ACKs and receipts. That also gives the gateway/guard a longer-lived correlation
window: message count, timing, sizes and ordering are visibly associated with one circuit
and, on the direct route, one device IP. The implementation limits the window with route-
and identity-scoped pools, immediate closure on route change/background, 30 s idle and
5 min maximum age, and fail-closed reconnects; it does not make activity unlinkable across
routes or against an observer who can correlate the same MLS identity/ciphertexts. This
trade-off must be reviewed before any production adoption.

## A/B benchmark method

- Two API 34 x86_64 emulator instances with independent Keystores and real Orbot
  `17.9.5-RC-4-tor-0.4.9.11` Direct Connection over the Tor network to the private lab
  gateway.
- Each emulator runs one benchmark role (`A` or `B`) with its own route token and performs
  50 iterations per configuration. Each iteration sends one 256-byte synthetic application
  message and one encoded delivery-receipt frame, giving **100 messages and 100 receipts
  per configuration** across the two devices.
- Configurations: `fresh` (existing `Wire`, a new connection for every request) and
  `persistent` (`PersistentWire`, one reused connection after a warm-up cold open).
- Per-request wall time is logged as `SS_BENCHMARK` records; `benchmark_report.py`
  reports count, failures, min/mean/p50/p95/p99/max and p50/p95/p99 speedups.
- Local MLS encryption/decryption are excluded from this transport benchmark and are
  measured separately in the stage-timing baseline.

## Results

Both instrumentation runs passed (`A` 565.7 s, `B` 554.3 s). The clean run produced:

| Configuration | Kind | n | Failures | Retries | p50 (ms) | p95 (ms) | p99 (ms) | max (ms) |
|---|---|---|---:|---:|---:|---:|---:|---:|
| fresh | message | 100 | 0 | 0 | 4601.095 | 5160.886 | 5389.451 | 5525.707 |
| fresh | receipt | 100 | 0 | 0 | 4721.273 | 5217.270 | 7250.450 | 9566.199 |
| persistent | message | 100 | 0 | 0 | 735.665 | 1085.509 | 1277.596 | 1283.991 |
| persistent | receipt | 100 | 0 | 0 | 739.463 | 1085.177 | 1258.566 | 1438.205 |

- **Persistent cold connection** (first warm-up request including Tor, TLS/WSS and
  gateway round trip, n=2): 6344.4 ms and 6455.3 ms, both under 8 s total.
- **Speedup** (fresh ÷ persistent): messages p50 6.25×, p95 4.75×, p99 4.22×;
  receipts p50 6.38×, p95 4.81×, p99 5.76×.
- **Gateway processing** (402 requests): p50 0.285 ms, p95 0.411 ms, max 3.301 ms.
  Gateway round trip p50 742.8 ms, p95 1117.8 ms.
- **Connection accounting:** 202 opens = 2 persistent cold opens + 200 fresh per-request
  connections. Each client's 100 persistent sends reused its single connection after the
  cold open; only the two end-of-phase `cancelled` closes were logged.
- **Route accounting:** all recorded Wire requests used `TOR`; zero `DIRECT` records and
  zero automatic fallbacks.

| Target | Observed | Result |
|---|---|---|
| Cold connection < 8 s total | 6.34 s / 6.46 s | PASS |
| Warm message submission < 1 s | p50 0.736 s (p95 1.086, p99 1.278) | PASS at p50; tail above 1 s |
| Warm delivery receipt transmission < 1 s | p50 0.739 s (p95 1.085, p99 1.259) | PASS at p50; tail above 1 s |
| Gateway processing < 20 ms | p50 0.285 ms, p95 0.411 ms, max 3.301 ms | PASS |
| Unexplained message loss | 0 failed, 0 retried across 200 messages + 200 receipts | PASS |
| Automatic direct fallback | 0 observed; all requests TOR | PASS |

## Privacy / failure regression tests on the experiment branch

All tests below ran on the rebuilt experiment APK after the idle-timer fix:

- `PersistentTransportPolicyInstrumentedTest`: **PASS (3 tests)** — session keys differ
  by route, role, identity scope and token hash; invalid tokens rejected; idle (30 s) and
  maximum-age (5 min) reuse bounds enforced.
- Host gateway `check.py`: **PASS**, including three sequential health requests over one
  TLS WSS connection; host `test_ci_tools.py`: **PASS (10 tests)**; Gradle build + lint:
  **PASS**.
- **Persistent UI flow:** pairing, encrypted application message and delivery receipt
  completed over `PersistentWire`; consecutive Wire operations reused the connection
  (`reused:true`). One transient connection-open failure during `Send text` left the
  message queued ("Send unconfirmed"); the next `Receive`/flush delivered it and the
  delivery receipt returned to the sender, demonstrating no message loss and no route
  fallback.
- **Background reset:** pressing HOME immediately logged `connection_closed`
  `reason=cancelled`; reopening showed Tor-only mode with token and message fields cleared.
- **Idle expiry and reconnect:** after 30 s idle the connection closed with
  `reason=idle_timeout`; the next `Check route` built a new connection (new
  `ws_open_total` = 3.16 s) and succeeded.
- **Forced Tor failure:** stopping Orbot and tapping `Check route` failed closed in
  19.4 ms with "No automatic route change." Guest `tcpdump` showed only loopback
  `127.0.0.1:9050` SYN→RST plus unrelated emulator Google services traffic; zero
  gateway/onion DNS queries and zero TCP 443/9443 traffic.
- **Cross-route token isolation:** a direct token was rejected on the TOR route
  ("Could not confirm… No automatic route change."); the Tor token then succeeded via
  TOR.
- **Explicit direct consent:** the direct-WSS dialog was required; declining kept
  Tor-only mode and left the connection state untouched; accepting switched to
  "Direct WSS • relay can see IP • enter direct token" and cleared the token; returning
  to Tor-only restored Tor-only mode.
- **Pin revalidation:** every connection open/reconnect constructs a new
  `OkHttpClient` and `CertificatePinner`; the idle-expiry reconnect succeeded. The live
  wrong-pin rejection/rotation matrix and direct/Tor persistent isolation matrix were
  subsequently completed on the experiment branch — see
  `2026-12-23-milestone7e1-followup.md`.

## Limitations and merge gates

- Emulator measurements only; physical-device 7E/7B–7F remain pending.
- Benchmark covers transport-level synthetic message and receipt submissions; a full
  100-message bidirectional MLS delivery/receipt test was completed in
  `2026-12-23-milestone7e1-followup.md`.
- The experiment branch is not merged. Physical S24 performance/battery measurements,
  physical Wi-Fi↔mobile handover, and physical-device repetition of the follow-up tests
  remain gates; review the correlation-risk trade-off and idle-timeout recommendation in
  the follow-up document.
- Whole-file encrypted ledger remains excluded from production integration.
