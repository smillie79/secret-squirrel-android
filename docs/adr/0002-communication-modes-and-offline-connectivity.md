# ADR-0002 — Communication modes, transport policy and Offline Connectivity

- **Status:** Accepted for experimental lab design and policy (2026-12-24). Physical radio
  implementation is experimental and disabled by default; not a production E2EE claim.
- **Decision owner:** Ian Smillie (release owner); engineering recommendation by Alice
- **Scope:** Secret Squirrel 0.3.0 transport selection, conversation route pinning,
  explicit consent, delivery states, background-delivery policy and the fourth
  communication mode, Offline Connectivity
- **Baseline:** `experiment/7e3-offline-connectivity` at `877f099` (from frozen
  `experiment/7e2-privacy-indicator` `e458ecb`); `development/0.3.0-torlab` at `93de6db`
  and `e458ecb` remain untouched and unmerged
- **Policy implementation:** `app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/TransportModeStateMachine.java`
- **Host regression:** `tools/torlab/test/TransportModeStateMachineTest.java` (run by
  `test_ci_tools.py`)

## Context

The S24 physical run on frozen `e458ecb` showed that Tor is usable but slow for
interactive messaging: cold `wire_total` p50 4,363 ms versus warm p50 818 ms with
connection reuse, while local encryption (71 ms), recipient decrypt/persist (113 ms)
and gateway processing (3.5 ms) are small. The lab also has no automatic background
delivery: `TextLab` is a foreground Activity with manual Receive. Tor therefore fits
best as an **optional extreme-anonymity transport**, not as the only or default way to
send a message.

The product needs a coherent set of communication modes, all with the same content
encryption standard. Offline Connectivity is the fourth mode: opportunistic
store-carry-forward delivery using Bluetooth Low Energy and local networks when mobile
data, Wi-Fi or internet access is unavailable. Even if delivery takes hours, an
encrypted message that eventually arrives can be more useful than one that cannot leave
the phone at all (for example during Australian natural disasters, telecommunications
outages and remote travel).

## Decision

### 1. Four communication modes

All four modes are user-selectable for experimentation, subject to explicit consent.
Every mode preserves MLS end-to-end encryption; a mode changes transport, exposure and
delivery behaviour, never the content-encryption standard.

| Mode | Transport | Internet | Encryption | Relay/network sees | Background delivery design |
|---|---|---|---|---|---|
| **Standard** | Direct WSS to relay | Required | MLS E2EE | IP, timing, size, route token; not content | Content-free push or foreground connection |
| **Secret** | Direct WSS with metadata minimisation | Required | MLS E2EE | IP at relay; minimised account/contact metadata, ephemeral recipient tokens, no server-side contact graph or routine logs, padding where feasible | Metadata-minimised content-free push or foreground connection |
| **Top Secret** | Tor v3 onion service | Required | MLS E2EE | Relay and peer do not see user IP; gateway still sees timing, size and access token; Tor sees circuit metadata | No FCM push: foreground service holding Tor connection while expecting messages, periodic pull, or manual Receive |
| **Offline Connectivity** | BLE, local networks, direct nearby delivery, authorised gateways | Optional | MLS E2EE | Local radio peers may observe presence, timing and packet sizes; no relay/internet required | Experimental background BLE discovery, best effort; battery-saving option |

No mode weakens content encryption. No mode makes absolute anonymity claims; UI copy
must state exactly what is hidden (for example, `IP hidden from relay`, not `no trace`).

### 2. MLS invariant and sealed envelopes

- Every transport mode carries only MLS-sealed application envelopes. The transport
  policy and state machine never see message plaintext, keys or credentials.
- Attachments are disabled initially for Offline Connectivity; a future attachment
  design must preserve the same MLS E2EE and bounded-storage rules.
- Offline Connectivity never mutates MLS state for courier handoff. Endpoint processing
  must persist inbox/replay/MLS/receipt state atomically before acknowledging, and repeat
  arrivals resend the stored receipt without duplicate plaintext.

### 3. Conversation-level route pinning and no automatic transitions

- Every conversation is pinned to one mode for a session, identified by
  `conversationId`, `Mode` and a monotonically increasing `sessionEpoch`.
- A conversation cannot be re-pinned silently. Changing mode requires **explicit user
  consent**, a **new session epoch**, a fresh pair/session as needed, and purging of old
  queued/cached records before the new pin takes effect.
- **No automatic fallback or route switch exists.** Transport failure leaves the
  conversation pinned to its current mode and queues there. `automaticFallbackAllowed`
  is always false. In particular, **a Tor-only conversation is never automatically
  transitioned into proximity-based or Offline Connectivity delivery**.
- Top Secret and Direct routes retain their existing isolation rules: separate route
  credentials, epochs and mailboxes; no automatic Tor-to-direct fallback; direct WSS needs
  explicit consent and its own token.
- Separate credentials alone do not provide unlinkability. If the same MLS identity,
  fingerprint, ciphertext or traffic pattern appears on multiple routes, the operator can
  correlate them. Stronger Top Secret unlinkability requires separate route identities or
  mailboxes and is recorded as future work.

### 4. Independent consent

- Each mode has its own consent flag, default **off**. Selecting a mode requires both
  that mode consent and explicit user confirmation for the conversation.
- Direct WSS keeps its IP-exposure warning and per-session token. Top Secret requires an
  explicit opt-in to Tor-only transport.
- Offline Connectivity has its own master switch and sub-policies (below). Enabling it
  never enables another mode; revoking it purges offline queues, carried cargo, cached
  snapshots and pending callbacks and returns the queue to `Mode.OFF`.
- Revoking a mode removes conversation pins for that mode, purges its queued/held
  records and stops new operations without affecting other modes' consent.

### 5. Offline Connectivity policy (fourth mode)

Offline Connectivity is an independent, explicitly authorised transport policy supporting
Bluetooth-only opportunistic store-carry-forward messaging, local networks and direct
nearby delivery. It is not a route for Tor-only conversations and is not enabled by
default.

Proposed initial configuration (experimental, synthetic-data lab only):

| Component | Initial configuration |
|---|---|
| Discovery | Bluetooth Low Energy; rotating temporary discovery identifiers |
| Advertising | Legacy BLE advertising only for discovery (31-byte payload limit); encrypted envelopes transfer over a subsequent Bluetooth connection |
| Local networks | LAN / hotspot / Wi-Fi Direct as separate local-link experiments |
| Message size | Maximum 4 KiB encrypted payload |
| Attachments | Disabled initially |
| Courier storage | Maximum 128 packets (bounded memory/storage) |
| Message lifetime | Configurable, maximum 24 hours |
| GPS / SIM / Wi-Fi | None required for BLE delivery |
| Participation | Explicit opt-in; no automatic participation |
| Background operation | Experimental Android BLE discovery; best effort, subject to OS/Doze/OEM limits |
| Delivery guarantee | Best effort; no guarantee unless Bluetooth is enabled and enough participating devices are encountered |

No Samsung dependency or Galaxy finding-network API is used; the model is our own
network of consenting Secret Squirrel installations. No account IDs, stable peer IDs or
pending-message lists are broadcast. Discovery identifiers rotate and are temporary.
The single-courier rule, rates, quotas, backoff, clock-skew handling and abuse testing
must be evaluated before wider trials.

**Offline Connectivity settings (design; UI remains hidden until a real controller
exists):**

- Enable offline messaging
- Allow nearby direct delivery
- Carry encrypted messages for others
- Allow delivery through authorised gateways
- Battery-saving mode
- Maximum storage allocation (bounded packets and sealed bytes)
- Message expiry (bounded at 24 hours)
- Clear carried messages

`OfflinePolicy` in the state machine models these settings with safe defaults: disabled,
no channels, 128-packet / 512 KiB ceilings, 24-hour maximum expiry. Enabling
`carryForOthers` maps to the v0.2 `OfflineConnectivity.Mode.CARRY` queue; otherwise the
queue stays `NEARBY_ONLY`. `allowAuthorisedGateways` permits the optional-internet
gateway path and does not itself trigger any network activity. Gateway wording must
note that a direct-internet gateway could observe the user IP unless a privacy transport
is chosen.

### 6. Delivery states and authenticated receipts

The four delivery states are:

1. **Queued** — stored locally and awaiting a delivery opportunity.
2. **Carried** — accepted by another participating device (or an authenticated courier
   handoff was confirmed). **A courier accepting a message never generates a Delivered
   status.** Courier cargo remains `CARRIED` and can be cleared or retired without ever
   appearing delivered.
3. **Delivered** — only after the app validates and commits an **authenticated
   end-to-end recipient delivery receipt** for that envelope. Unauthenticated wire data
   and read receipts never advance to Delivered. For offline messages, cleanup
   (`retireVerified`) runs only after this validated committed receipt.
4. **Read** — optional, only after actual on-screen display and only from Delivered via
   an authenticated read receipt. It cannot be reached from Queued or Carried.

Transitions are monotonic, idempotent for repeated receipts, and rejected after expiry.
A receipt for an expired message does not deliver it. Courier-side cargo retirement
requires authenticated, committed recipient confirmation and removes cargo without
converting courier acceptance into a user-visible Delivered state.

### 7. Offline storage, expiry, replay protection and v0.2 snapshot gate

The v0.1 snapshot consent defect — restoring a `NEARBY_ONLY` snapshot under `CARRY`
widened courier forwarding — was fixed in v0.2 (`877f099`):

- `Packet.consent` persists originating consent per packet; legacy 4-arg construction
  defaults to the most restrictive `NEARBY_ONLY`; `enqueue` requires
  `packet.consent == current mode`.
- Snapshot format `SNAPSHOT_VERSION = 2` records mode and per-packet consent; v1 and
  malformed/truncated/trailing snapshots fail closed.
- Restore never widens permissions; repeated re-snapshot/restore preserves restriction;
  cargo restores only under `CARRY` with `CARRY` consent.
- `renewForCarry(id, explicitConsent, now)` is the only widening path and requires
  current `CARRY` mode plus fresh explicit approval.
- `OfflineSnapshotStore` seals snapshots with Android Keystore AES-256-GCM and writes
  atomically with `AtomicFile`; `delete()`/`destroy()` purge snapshots and keys.
- `retireVerified(id)` removes own/courier copies only after a validated committed
  authenticated recipient delivery receipt.

The transport state machine refuses to initialise unless
`OfflineConnectivity.SNAPSHOT_VERSION >= 2`; its persistence gate fails closed before
v2. Persistence remains disabled until a controller uses the sealed store with trusted
time/rollback handling, expiry scheduling and revocation purge. Snapshots are never
loaded from peers.

Additional offline safeguards in the state machine: sealed payload 1..4096 bytes,
attachments rejected initially, configurable expiry capped at 24 hours, maximum packet
and byte allocation enforced before enqueue/accept, UUID idempotency/conflict detection,
MLS replay protection and authenticated receipts. Never broadcast conversation/account
IDs or stable destination identifiers; use fresh random per-envelope destination tokens.

### 8. Background delivery policy by mode

The current Text Lab has no automatic background delivery. The future controller must
design and measure this explicitly per mode:

- **Standard** — content-free push (e.g. FCM) or a foreground connection to wake/fetch
  after relay notification. Push payload contains no message text, contact name, media
  name or conversation identifier; the push provider still sees a device token and
  timing metadata.
- **Secret** — same content-free wake-up approach with metadata-minimised payloads and
  rotating identifiers; the push provider's token/timing visibility must be disclosed.
- **Top Secret** — no ordinary FCM push, because a device push token and Google service
  metadata conflict with the Tor-only anonymity goal. Options are a foreground service
  holding the persistent Tor connection while the user expects messages, periodic
  WorkManager polling (delayed, not conversational), or manual Receive. No automatic
  clearnet fallback and no automatic proximity fallback.
- **Offline Connectivity** — experimental background BLE discovery, subject to Android
  background/Doze/OEM restrictions; best effort, battery-saving mode, explicit
  participation. No delivery guarantee unless Bluetooth is enabled and participating
  devices are encountered. No SIM, Wi-Fi or GPS requirement for BLE transfer.

Adaptive connection persistence (active conversation/foreground reuse, 60/120/300 s
idle grace-period experiments, release on extended inactivity, battery measurement
alongside latency) is the next performance milestone (7E.4) and must be measured before
further optimisation. Connection reuse reduces cold connection establishment but
increases circuit correlation; both sides of the trade-off are recorded.

### 9. Experimental radio boundary

Physical radio implementation remains **experimental and disabled by default**:

- No BLE scanning/advertising/connection code, permissions, peer authentication,
  transmission, UI mode switch, controller, gateway or MLS endpoint integration is
  added by this decision.
- `OfflineConnectivity` stays default `Mode.OFF`; `OfflineSettings.kt.example` stays out
  of compilation; no settings mode is exposed until a real controller exists.
- Physical BLE encounters, encounter density, airtime, battery, Android background
  restrictions and real two/three-phone courier trials must be measured before any
  practical-range or reliability claim. Real-world Bluetooth encounter practicality is
  the next evidence question for this mode.

## Consequences and open questions

- Tor stays an optional high-anonymity tier, not the primary messaging transport.
  Standard/Secret carry everyday messaging; Top Secret carries high-risk use; Offline
  Connectivity provides best-effort encrypted eventual delivery without infrastructure.
- No claim of absolute anonymity, untraceability, malicious-courier resistance or
  guaranteed delivery. Timing, size, encounter and courier correlation remain unsolved;
  padding/batching and separate anonymous identities/mailboxes for Top Secret need
  separate evaluation.
- Natural-disaster, outage and remote-travel use cases are promising, but BLE encounter
  probability, background scan limits, battery cost and packet lifetime (maximum 24 h)
  may limit real-world usefulness; field measurements will decide.
- Background delivery trade-offs remain open: push provider metadata vs Tor anonymity,
  foreground-service battery/notification cost, and periodic polling latency.
- Next verification steps: S24 overnight battery A/B/C once fully charged; 7E.4 adaptive
  persistence experiments (60/120/300 s); two physical phones on frozen `e458ecb`; physical
  packet capture; field BLE encounter experiment with consenting phones and internet
  disabled; independent security review before production claims. Production integration
  (vault fold, deletion wipe, scalable encrypted ledger, chat UI) remains on hold.

## References

- S24 timing/verification evidence:
  `/root/secret-squirrel-archive/dev-0.3.0/s24-physical-20261224/evidence.json`
- 7E.3 Offline Connectivity v0.2:
  `docs/verification/2026-12-23-milestone7e3-offline-connectivity-v0.2.md`,
  `tools/torlab/offline/README.md`
- 7B–7F physical acceptance plan:
  `docs/verification/2026-12-23-milestone7b-f-acceptance-plan.md`
- ADR-0001 (E2EE protocol library and licensing gate):
  `docs/adr/0001-e2ee-protocol-library.md`
- Android Bluetooth LE overview (external, accessed 2026-12-24):
  <https://developer.android.com/develop/connectivity/bluetooth/ble-overview>
