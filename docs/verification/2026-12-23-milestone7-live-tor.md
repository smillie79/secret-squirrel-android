# Milestone 7 live Tor validation (emulator, no phone-to-phone) — 2026-12-23

**Branch:** `development/0.3.0-torlab` at `d80f10a` (evidence committed at `db643fd`, redacted at `e85538e`)

**Milestone status:** **7A — Live Tor emulator validation: COMPLETE**. Pending: **7B** physical two-phone validation, **7C** network transition and recovery, **7D** battery and endurance, **7E** capacity and performance, **7F** WebTunnel validation.

**Scope:** development-only Tor Text Lab validation without physical phone-to-phone testing.
Production tracks, vault, chat UI and production E2EE claims are unchanged. The development
whole-file encrypted ledger remains out of scope for production integration.

## Environment

- **Gateway:** dedicated, private, non-production lab host on an isolated network, with no
  public inbound service. A hardened gateway service listens on loopback `127.0.0.1:9443`;
  Tor 0.4.9.15 runs a v3 onion service mapping 443 to that loopback port. Four distinct
  route token files and separate TOR/DIRECT transport epochs are configured; host firewall
  rules permit only the egress the gateway and Tor require.
- **Certificates:** two publicly trusted Let's Encrypt ECDSA P-384 certificates for the lab
  hostname (primary and backup, different keys, valid to 2027-03-22); the gateway served the
  primary cert at the start and end of testing.
- **Clients:** two API 34 x86_64 Android emulator instances (`emulator-5554` A and a fresh
  temporary `emulator-5556` B) with independent Android Keystores. Orbot
  `17.9.5-RC-4-tor-0.4.9.11` (real Orbot/Tor, not a mock SOCKS proxy) was installed on both.
  Credentials were entered at runtime from the root-only lab secret files and are not recorded
  here.
- **Onion/TLS smoke from the gateway host:** `curl` through the gateway's Tor SOCKS with
  `--connect-to` to the onion address returned `http=403 ssl_verify=0` (expected rejection for
  an unauthenticated path; TLS chain and hostname verification passed).

## Results

| Check | Result | Evidence |
|---|---|---|
| Live Tor route on A and B | PASS | `Check route` → `Relay reached via TOR` on both emulators |
| MLS pairing over Tor | PASS | B `Publish B key`; A `Pair A with B` → `Relay accepted 1`; B `Receive` → `Joined 1` |
| Bidirectional messages over Tor | PASS | A→B `M7-A2B-1` delivered; B→A `M7-B2A-1` delivered; delivery receipts processed (`receipts 1` each) |
| Optional read receipt path | PASS | with read receipts enabled on B, display queued a read receipt; A received `receipts 1` |
| Offline queue survives Tor failure and restart | PASS | Orbot stopped; A queued 2 messages (local, route TOR); activity restart preserved `Queued: 2 • next route: TOR`; after Orbot reconnected `Retry queue` → `Relay accepted 2`; B received `M7-OFFLINE-1`, `M7-OFFLINE-2` in order and A processed `receipts 2` |
| Forced Tor failure: no direct fallback or DNS leak | PASS | While Orbot was stopped, A `Retry queue` and `Check route` failed closed (`Could not confirm… No automatic route change.`). Guest `tcpdump` captured **2 packets total**: `127.0.0.1:58128 → 127.0.0.1:9050` SYN and `127.0.0.1:9050 → 127.0.0.1:58128` RST. Zero DNS queries and zero packets to the relay hostname or gateway IP. |
| Direct WSS consent and route check | PASS | consent dialog "Expose this connection’s IP?" shown; after explicit `USE DIRECT WSS`, direct token → `Relay reached via DIRECT`; mode label shows `Direct WSS • relay can see IP • enter direct token` |
| Cross-route credential rejection | PASS | TOR token used on DIRECT route → rejected; DIRECT token used on TOR route → rejected |
| Background clears consent and credentials | PASS | HOME/reopen returned mode to `Tor only • Orbot SOCKS on 127.0.0.1:9050` and cleared the token field |
| Strict route affinity in UI | PASS | with a TOR-queued envelope in DIRECT mode, `Retry queue` → `Stopped. Next envelope requires TOR.`; queue unchanged |
| Direct WSS messaging between two emulators | PASS | A→B `M7-DIRECT-1` delivered over DIRECT; B `Receive` → `received 1`; A processed the delivery receipt (`receipts 1`) |
| Orbot built-in obfs4 bridge | PASS | Orbot connected with `Set Transport: Built-in Bridges (obfs4)`; TextLab `Check route` → `Relay reached via TOR` |

### Certificate pin matrix (live, direct WSS path)

Real Let's Encrypt primary and backup certificates were served in turn while the Android client
used lab APKs with different pin sets. All runs used the same real-lab hostname certificate
chain, so the failures are pin-set failures rather than untrusted-chain failures.

| Gateway serves | Client pin set | Result |
|---|---|---|
| Primary cert | primary pin + backup pin (good APK) | PASS |
| Primary cert | primary pin + **wrong** backup pin | PASS (matched primary pin) |
| Primary cert | **wrong** primary pin + correct backup pin | FAIL |
| Backup cert | primary pin + backup pin (good APK) | PASS |
| Backup cert | **wrong** primary pin + correct backup pin | PASS (matched backup pin) |
| Backup cert | correct primary pin + **wrong** backup pin | FAIL |
| Backup cert | **wrong** primary pin + **wrong** backup pin | FAIL |

After the matrix the gateway was restored to the primary certificate and the good-pin APK was
reinstalled. The temporary wrong-pin APKs were kept only outside the repository.

## Scope and remaining gates

- Two-instance validation used **two Android emulators**, not two physical phones. Physical
  two-phone Tor pairing/messaging, the S24 physical run and the physical two-phone Nearby matrix
  (F05) remain pending device availability and owner consent.
- Direct WSS was reached through a temporary restricted TCP passthrough on the lab gateway
  plus an emulator `iptables` DNAT/`adb reverse` test harness; it was **not** exposed on the
  public WAN. The passthrough, host forwarder, DNAT rules and reverse tunnels were removed
  after testing.
- Not yet exercised: WebTunnel (not offered in this Orbot build's built-in bridge list; custom
  bridges would be needed), Wi-Fi ↔ mobile-network handover, Doze/battery optimisation, a
  24-hour reliability run, and physical-device Keystore/backup behaviour.
- Stage timing instrumentation and an emulator-only **7E** baseline are recorded separately in
  `docs/verification/2026-12-23-milestone7e-latency-baseline.md`; 7E remains pending physical
  devices, and the whole-file encrypted ledger remains excluded from production integration.
- The 7B–7F physical-device acceptance plan is recorded in
  `docs/verification/2026-12-23-milestone7b-f-acceptance-plan.md`.
- The documented metadata-isolation limit still stands: separate Tor/direct credentials,
  epochs and mailboxes reduce accidental reuse but do not make the same MLS identity
  unlinkable across routes; direct WSS exposes the tester IP.
- Production integration (vault fold, deletion wipe, chat UI, scalable encrypted ledger,
  route preference negotiation) remains on hold; this is not an operational E2EE claim.
