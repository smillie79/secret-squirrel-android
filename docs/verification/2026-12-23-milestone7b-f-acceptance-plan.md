# Milestone 7B–7F — physical-device acceptance plan (recorded 2026-12-23)

**Branch:** `development/0.3.0-torlab`

**Status:** 7B–7F pending until the two test phones are available. 7A (live Tor emulator
validation) is complete; see `docs/verification/2026-12-23-milestone7-live-tor.md`.

**Scope:** development-only Tor Text Lab, synthetic messages only. Production tracks,
vault, chat UI and production E2EE integration remain frozen.

## 7B — Physical two-phone validation

Keep **both devices on Tor throughout the messaging tests**. Test direct WSS separately
with a fresh test conversation.

| Test | Proposed target |
|---|---|
| Bidirectional messaging | 100 messages each way |
| Unexplained message loss | Zero |
| Duplicate conversation entries | Zero |
| Messages queued during outage | 25 delivered in order after recovery |
| Wi-Fi/mobile transitions | 20 successful transitions |
| Forced Tor failures | Zero observed direct fallback |
| Read receipts disabled | Zero read receipts transmitted |
| Endurance | 24 hours |
| Battery consumption | Record against an idle baseline |

## 7C — Network transition and recovery

- Record messages successfully delivered during each of the 20 network transitions.
- Record recovery time after interrupted connectivity and after forced Tor failure.
- Confirm no observed direct fallback when Tor is unavailable.

## 7D — Battery and endurance

- Run a 24-hour endurance test with a documented idle baseline.
- Record battery consumption and data consumption per message.

## 7E — Capacity and performance

Use the stage timing instrumentation already in the lab branch (`SS_LATENCY` logcat records
and `tools/torlab/test/latency_report.py`) on the physical devices. Record:

- Cold and warm connection latency.
- Median and p95 message delivery time.
- Delivery and read-receipt latency.
- Time in each stage: local encryption/persistence; Tor connection establishment; TLS and
  WebSocket negotiation; gateway acceptance; recipient retrieval/decryption; delivery
  receipt return.
- Bytes/message, recovery time after connectivity interruption, and 24-hour battery/data.

The emulator baseline in `docs/verification/2026-12-23-milestone7e-latency-baseline.md`
is a starting point only; physical-device figures are required before drawing capacity
conclusions.

## 7F — WebTunnel validation

- Validate a WebTunnel bridge when a supported Orbot/provider configuration is available.
  The emulator Orbot build used for 7A did not offer WebTunnel in its built-in bridge list;
  custom bridge configuration remains untested.

## Production freeze

The whole-file encrypted message ledger remains a lab-only design and must not be integrated
into production. Production integration stays frozen until the ledger is replaced with an
encrypted database or chunked append-only encrypted store (with the key protected by Android
Keystore), and the live monolithic vault is benchmarked at scale alongside the replacement.
