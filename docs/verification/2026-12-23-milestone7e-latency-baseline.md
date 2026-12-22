# Milestone 7E groundwork — stage timing instrumentation and emulator baseline (2026-12-23)

**Branch:** `development/0.3.0-torlab`  
**Status:** **7E — Capacity and performance remains PENDING** for physical devices. This note
records the instrumentation and an emulator-only baseline to locate where latency originates.

**Scope:** development-only Tor Text Lab. Production tracks, vault, chat UI, whole-file
encrypted ledger and production E2EE integration remain frozen/out of scope.

## Instrumentation added

- Lab builds log structured `SS_LATENCY` records to logcat. Records contain numeric timings
  and fixed route/op labels only; they never contain message plaintext, ciphertext,
  credentials or envelope ids.
- The gateway now returns `processing_ms` for request execution time; the client records it
  separately from the client-observed round trip.
- `tools/torlab/test/latency_report.py` parses one or more logcat captures and reports
  count/min/mean/p50/p95/max by stage and by phase/stage/op/route/role. Percentiles are
  nearest-rank.

Stages measured:

| Reviewer stage | Metric(s) | Boundary |
|---|---|---|
| Local encryption and persistence | `local_encrypt_persist`, `local_ack_persist`, `flush_total` | Sender MLS encrypt + outbox/journal commit; outbox acknowledgement |
| Tor connection establishment | `tor_connect` | Local SOCKS connect and onion stream establishment (`OnionSockets`) |
| TLS and WebSocket negotiation | `tls_websocket`, `ws_open_total` | TLS handshake + WebSocket upgrade; plus total from request start to `onOpen` |
| Gateway acceptance | `gateway_processing`, `gateway_roundtrip` | Gateway `lab.execute` time; client send to response received |
| Recipient retrieval and decryption | `recipient_decrypt_persist`, `recipient_retrieval_decrypt_total` | Receiver decrypt + durable ledger commit; full inbox request through commit |
| Delivery receipt return | `receipt_flush_total`, `receipt_return_fetch` | Receiver receipt queue+send; sender receipt fetch/decrypt |

Totals: `wire_total` (one request through response and validation) and `op_total` (one
TextLab button operation, including local work and all network exchanges it triggers).

## Emulator baseline

- **Environment:** two API 34 x86_64 emulator instances with independent Keystores;
  real Orbot `17.9.5-RC-4-tor-0.4.9.11` using Direct Connection; dedicated private lab
  gateway over its Tor onion service; synthetic hyphenated messages only.
- **Sample:** 281 timing records covering **33 Wire requests**, **5 application sends**,
  **5 messages received**, **4 delivery/read receipts processed**, and **1 group join**.
  The driver was stopped after its fourth completed cycle plus one additional completed
  send, so one receipt was not fetched; all 5 sent messages were received.
- **Evidence:** `spike/openmls/evidence/android-torlab-m7e-latency-baseline.json`.

| Stage | n | p50 (ms) | p95 (ms) | max (ms) |
|---|---:|---:|---:|---:|
| Local encryption + persistence (`local_encrypt_persist`) | 5 | 80.1 | 88.4 | 88.4 |
| Local outbox acknowledgement (`local_ack_persist`) | 11 | 41.4 | 69.5 | 69.5 |
| Tor connection establishment (`tor_connect`) | 33 | 1165.0 | 4372.4 | 5026.1 |
| TLS + WebSocket negotiation (`tls_websocket`) | 33 | 3011.3 | 8140.6 | 12348.7 |
| Open total (`ws_open_total`) | 33 | 4233.0 | 11715.4 | 13817.1 |
| Gateway processing (`gateway_processing`, server) | 33 | 4.1 | 101.9 | 189.3 |
| Gateway round trip (`gateway_roundtrip`, client) | 33 | 934.7 | 3850.8 | 4042.5 |
| Recipient decrypt + persistence (`recipient_decrypt_persist`) | 9 | 55.1 | 171.3 | 171.3 |
| Recipient retrieval + decrypt total (`recipient_retrieval_decrypt_total`) | 9 | 4996.6 | 10541.3 | 10541.3 |
| Receipt flush (`receipt_flush_total`) | 5 | 5462.9 | 9861.7 | 9861.7 |
| Receipt return fetch (`receipt_return_fetch`) | 4 | 4996.6 | 9502.0 | 9502.0 |
| One Wire request total (`wire_total`) | 33 | 5087.6 | 13816.7 | 16651.8 |
| One TextLab operation total (`op_total`) | 20 | 9470.0 | 23344.5 | 44282.1 |

Cold vs warm `tor_connect`: the first connection per device after Orbot was ready took
**5026 ms** (A) and **4372 ms** (B); the median of subsequent connections was **1173 ms**
(A) and **1059 ms** (B).

## Findings

1. **Connection establishment dominates on the emulator.** Median `wire_total` was ~5.09 s:
   Tor connection establishment (~1.17 s) plus TLS/WebSocket negotiation (~3.01 s) account
   for ~4.18 s of that median. The client deliberately builds a fresh OkHttp client and
   opens a new connection for every request (metadata isolation), so each send, inbox fetch,
   ACK and receipt pays this setup cost.
2. **Gateway processing is small in this sample.** Median `gateway_processing` was ~4.1 ms
   (p95 ~101.9 ms); client-observed roundtrip (~934.7 ms median) is dominated by the Tor
   return path, not gateway execution.
3. **Local encryption and persistence are sub-100 ms at this message count.** Median sender
   encryption+queue persistence was ~80.1 ms, local outbox acknowledgement ~41.4 ms, and
   recipient decrypt+ledger commit ~55.1 ms. This does **not** validate the whole-file ledger
   at scale: the separate ledger benchmark already shows it is unsuitable beyond ~1k messages
   and it remains excluded from production integration.
4. **Tail latency is real.** p95 values are several times the median for connection setup
   (`tor_connect` p95 ~4.4 s; `tls_websocket` p95 ~8.1 s), consistent with variable Tor
   circuit construction and emulator scheduling noise.
5. **Next measurement step (7E, physical devices):** repeat with the same instrumentation on
   the two test phones, recording cold/warm connection latency, delivery and receipt
   p50/p95, bytes per message, network-transition delivery count, recovery time, and 24-hour
   battery/data consumption. Compare emulator vs phone numbers before drawing capacity
   conclusions.

## Reproduce

```sh
# clear logcat before the run, then after the run:
adb -s emulator-5554 logcat -d -v brief -s SS_LATENCY:I > a.log
adb -s emulator-5556 logcat -d -v brief -s SS_LATENCY:I > b.log
python3 tools/torlab/test/latency_report.py a.log b.log --out latencies.json
```

## Limitations

- Emulator-only baseline; absolute values reflect emulator/host scheduling and are not a
  physical-device performance claim.
- Small sample (33 Wire requests, 5 sends); not a statistical capacity assessment.
- Direct Connection only; obfs4/WebTunnel, Wi-Fi/mobile handover, Doze and 24-hour endurance
  remain pending (7C/7D/7F).
- Separate Tor/direct credentials, epochs and mailboxes do not by themselves make the same
  MLS identity unlinkable across routes; any connection-reuse optimisation must be assessed
  against that metadata-isolation goal.
