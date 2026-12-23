# ADR-0003 — Transport Adapters and Compact Message Profiles

- **Status:** Accepted for experimental lab design and sizing work (2026-12-24).
  Radio transmission, fragmentation, public broadcasting and persistence integration remain
  disabled/not implemented.
- **Decision owner:** Ian Smillie (release owner); engineering recommendation by Alice
- **Scope:** ADR-0002 Offline Connectivity extension, adapter capability model, compact
  MLS-envelope profiles, bounded padding/framing measurement matrix, CompactTrial sizing
  harness, and isolated Emergency Comms design
- **Branch/base:** `experiment/7e4-compact-transport`, based on
  `experiment/7e3-offline-connectivity` at `4297e74` (ADR-0002) and its v0.2 offline core
  at `877f099`. Frozen baseline `experiment/7e2-privacy-indicator` `e458ecb` and
  `development/0.3.0-torlab` `93de6db` are unchanged.
- **Related ADRs:** ADR-0001 (OpenMLS 0.9.2 library/licence gate), ADR-0002 (four
  communication modes and Offline Connectivity policy)

## Context

ADR-0002 established four communication modes (Standard, Secret, Top Secret and Offline
Connectivity), with MLS end-to-end encryption required in every mode, conversation-level
route pinning, independent consent, bounded offline storage, expiry, authenticated
delivery/read receipts and no automatic route or proximity fallback.

The first OpenMLS 0.9.2 synthetic measurements showed that a two-party application
message with `padding_size(64)` produces approximately 190 bytes of MLS envelope for
16-32 bytes of plaintext, 254 bytes for 64 bytes, 446 bytes for 256 bytes and 1,214 bytes
for 1,024 bytes. That makes single-packet emergency messaging over constrained links a
plausible experiment, but there is only two bytes of headroom against the Meshtastic
233-byte data-payload ceiling for the smallest messages, before real protocol framing is
accounted for.

At the same time, nothing may weaken MLS encryption or silently turn a private
conversation into a public broadcast. Emergency Comms therefore needs two independently
selected functions, and compact transport sizes must be measured against actual
serialised MLS messages and receipts rather than estimated from plaintext budgets.

## Review against ADR-0002

This ADR extends ADR-0002; it does not replace or narrow any of its invariants:

| ADR-0002 requirement | How ADR-0003 preserves it |
|---|---|
| MLS E2EE in all transport modes | Every compact profile and adapter carries an opaque MLS-sealed envelope. No profile reduces encryption or exposes plaintext to an adapter. |
| Four communication modes | Offline Connectivity remains the fourth mode. Transport adapters and compact profiles are capabilities under Offline Connectivity, not new modes. Emergency Comms is not a transport mode. |
| Conversation-level route pinning | A compact profile/adapter cannot change a conversation's pinned mode or session epoch. Adapter failure leaves the item queued or failed on its pinned route. |
| Independent explicit consent | Adapter use and offline messaging require independent consent. A size verdict (`FITS_MODEL`) grants no permission. Enabling a public emergency function requires separate explicit activation and never enables private or other adapters. |
| No automatic Tor-to-proximity transition | Preserved. A Top Secret/Tor-only conversation is never offered to BLE, LAN, LoRa or public broadcast by these mechanisms. |
| Bounded encrypted storage, expiry, replay, authenticated receipts | Retained. CompactTrial models sizes only; it does not alter the v0.2 queue's 128-packet/4,096-byte/24-hour bounds, consent matching, expiry, duplicate/conflict checks or receipt rules. |
| Delivery states; courier acceptance is not Delivered | Retained. No adapter or radio ACK may create Delivered or Read; only an authenticated, committed recipient receipt may do so. The ciphertext size verdict is not delivery status. |
| Snapshot v2 no-widening consent fix | Retained and explicitly regression-tested. Persistence/controller integration remains disabled. |
| Physical radio experimental and disabled by default | Retained. This milestone adds no radio, scanning, permissions, fragmentation, public broadcasting or UI activation. |

### Discrepancies found in the supplied Compact Trial package

1. The supplied package was tested against the older v0.1 reference fixture
   (`fixture/OfflineConnectivity.java.ref`) because the latest branch was unavailable at
   preparation time. Current HEAD is v0.2 with per-packet `consent`, snapshot v2, no-widen
   restore, `renewForCarry` and `retireVerified`. The supplied `CompactTest.java` still
   compiles and passes unchanged against current v0.2 because v0.2 retains the legacy
   4-argument `Packet` constructor defaulting to the most restrictive `NEARBY_ONLY`
   consent. CI and host tests explicitly select the repository core with `CORE_SOURCE`;
   the `.ref` file is kept only under `tools/torlab/compact/fixture/` as historical
   provenance and is never used by CI or included in the app. Supplied package
   `Secret-Squirrel-Compact-Trial.zip` SHA-256
   `c375a135b0d8e8ed23e4f81acee80e1c7113a7dffb9e5f1938e57fc0b4fc8089`; its
   `CompactTrial.java`, `CompactTest.java`, `run.sh`, `observed.csv`, `results.csv` and
   `.ref` fixture are preserved byte-for-byte.
2. The supplied proposal file was `docs/ADR-0003-compact-trial.md` and focused on compact
   sizing and public alerts. This ADR relocates it to the repository's `docs/adr/`
   convention, adds the adapter capability model, OpenMLS measurement results and the
   explicit two-function Emergency Comms isolation required for review against ADR-0002.
3. `CompactTrial.assess` checks null/clock, expiry/TTL, payload length and adapter budget,
   but intentionally does not inspect `Packet.consent` or grant authorisation. The caller
   remains the policy owner. The 41-byte fixture representation is unauthenticated and
   must never be transmitted as a protocol; any future wire metadata must be bound to the
   authenticated message by a reviewed protocol.
4. Supplied `results.csv`/`observed.csv` include a 8,192-byte plaintext row marked
   `OVER_CAP`; current `OfflineConnectivity.Packet` itself rejects payloads outside
   1..4,096 bytes, so 4,096 bytes is a sealed-envelope cap, not a promise that a
   4,096-byte plaintext fits (it produces a 4,286-byte MLS envelope at padding 64).
5. The supplied proposal correctly says no fragmentation, metadata authentication, link
   headers or port encoding are included. The measurement matrix below therefore labels
   `complete_framed_bytes` as modelled MLS envelope (binary or Base64) plus the 41-byte
   CompactTrial header, and `fragment_count_233` as a hypothetical Meshtastic-budget
   calculation only. No fragmentation code is implemented.
6. Point 6 review request: the v0.1 snapshot consent-widening defect is already fixed in
   `877f099`, and is now covered by a dedicated 16-assertion host regression
   (`tools/torlab/test/OfflineSnapshotConsentRegressionTest.java`) and a dedicated Android
   instrumentation test (`nearbyOnlySnapshotRestoredUnderCarryDoesNotWidenConsent`) in
   addition to the existing host lab and Android tests. Aggregate assertion counts are not
   treated as proof of this regression.

## Decisions

### 1. Retain the 4,096-byte sealed-envelope cap and 64-byte MLS padding

- `OfflineConnectivity.MAX_BYTES = 4096` remains the maximum binary MLS sealed envelope.
  No increase is made merely to fit an arbitrary plaintext size.
- Existing MLS padding `64` remains unchanged for app/lab/frozen builds. Alternative
  padding values are measured only in isolated host benchmarks; changing padding changes
  length-metadata exposure and is not part of this milestone.
- Budgets are defined against **actual serialised encrypted envelope length** and
  adapter-advertised capabilities. A 4,096-byte plaintext is not assumed to fit; the
  maximum plaintext under the sealed cap is measured dynamically (3,948 bytes at padding
  64 produces a 4,094-byte envelope). Do not hardcode 3,900 bytes.
- Unknown adapter capacity, expired items or oversized frames leave a valid message queued
  with a reason. Never truncate, re-encrypt, change route, send plaintext or treat
  `FITS_MODEL` as permission.

### 2. Compact message profiles (measured at existing padding 64)

| Profile | Plaintext budget | Measured MLS envelope | Modelled 41-byte framed size | Single 233-byte packet? |
|---|---:|---:|---:|---|
| Micro | 16 B | 190 B | 231 B | Yes, with only 2 B headroom |
| Compact | 32 B | 190 B | 231 B | Yes, with only 2 B headroom |
| Short | 64 B | 254 B | 295 B | No (would need 2 fragments) |
| Standard | 256 B | 446 B | 487 B | No (would need 3 fragments) |
| Message | 1,024 B | 1,214 B | 1,255 B | No (would need 6 fragments) |
| Extended | 2,048 B | 2,238 B | 2,279 B | No (would need 10 fragments) |
| Maximum | Dynamically validated | 4,096 B maximum | — | No |

- The Micro and Compact profiles target **single-packet constrained transports**. They
  retain binary encoding; Base64 is measured for comparison and is not used on constrained
  adapters because it adds ~33% before framing (190-byte envelope becomes 256 bytes and
  framed 297 bytes, already over 233).
- Actual Meshtastic protobuf/firmware packaging overhead is not included in the 231-byte
  model. Pin protobuf and firmware versions in the hardware report; verify actual encoded
  size on hardware before claiming single-packet delivery. The Meshtastic 233-byte
  `DATA_PAYLOAD_LEN` is a ceiling for this experiment, not an app guarantee.
- Actual MlsDevReceipts frames are 70 bytes (5-byte magic/version + 1-byte type + 64-byte
  ASCII envelope id). At padding 64 they encrypt to a 254-byte MLS envelope and a 295-byte
  modelled frame, so **a receipt does not fit one 233-byte packet** under this model.
  Reducing receipt metadata or accepting multi-packet receipts needs its own reviewed
  design (fragmentation is not enabled here).
- Group establishment is much larger than application data: at padding 64 binary
  KeyPackage is 283 B; Commit is 702/1,662/3,134 B and Welcome is 801/1,939/3,677 B for
  2/5/10 members. Pair over a capable link or out of band before constrained delivery;
  do not attempt MLS group creation on a 233-byte link.

### 3. OpenMLS padding/framing measurement matrix

Implemented as an isolated Rust probe in the existing OpenMLS spike:
`spike/openmls/rust/src/bin/ss_mls_matrix.rs`, using actual OpenMLS 0.9.2 serialised
messages and actual encrypted delivery/read receipt frames. It records only configuration
and byte counts, never keys, plaintext or ciphertext bytes.

Matrix parameters and outputs (committed CSV:
`tools/torlab/compact/openmls-padding-matrix.csv`, 750 data rows + header; CI regenerates
and diffs it):

- Padding: 0, 16, 32, 64, 128 bytes.
- Group sizes: 2, 5, 10 members.
- Plaintext/boundary sizes: 1, 4, 8, 16, 24, 31, 32, 33, 48, 63, 64, 65, 96, 128, 256,
  512, 1,024, 2,048, 4,096 bytes, plus a dynamically found maximum plaintext fitting the
  4,096-byte sealed envelope for each padding/group combination.
- Message kinds: `data`, `delivery_receipt`, `read_receipt`, `key_package`, `commit`,
  `welcome`, and `data_max_plaintext_fits_4096`.
- Encodings: binary and standard padded Base64.
- Columns: padding, group size, kind, plaintext bytes, encoding, raw envelope bytes,
  encoded envelope bytes, modelled header bytes (41 for data/receipts, 0 for group setup),
  complete modelled framed bytes, hypothetical 233-byte fragment count, whether it fits one
  233-byte packet, and whether the raw envelope fits the 4,096-byte sealed cap.

Measured highlights:

- Padding 64: 16/32 B data -> 190 B envelope, framed 231 B (fits 233); 64 B -> 254 B
  envelope, framed 295 B; 256 B -> 446 B; 1,024 B -> 1,214 B; 2,048 B -> 2,238 B;
  4,096 B plaintext -> 4,286 B envelope (over sealed cap).
- Padding boundaries for maximum plaintext fitting a 4,096-byte binary envelope:
  padding 0 -> 3,950 B (envelope 4,096); padding 16/32/64 -> 3,948 B (envelope 4,094);
  padding 128 -> 3,884 B (envelope 4,030).
- Smaller padding reduces envelope bytes (for example 16 B data is 161/174/190/190/190
  bytes for padding 0/16/32/64/128) but exposes more length information; production keeps
  padding 64 for now.
- Application-message envelope size is unaffected by group size 2/5/10; group size affects
  group-establishment messages only.
- Any future wire metadata, authentication binding, link headers or port encoding adds
  further bytes and must be re-measured before hardware work.

### 4. CompactTrial integration (size experiment only)

`CompactTrial.java` is integrated into the lab-only offline package
(`app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/offline/CompactTrial.java`).
It models a version byte, two 16-byte opaque identifiers, an 8-byte expiry and sealed
payload: 41 bytes of overhead, `CAP = 4096`, and verdicts `INVALID`, `EXPIRED`,
`UNKNOWN_LIMIT`, `TOO_LARGE`, `FITS_MODEL`. It has no transport, route selection, MLS
operation, receipt or radio code.

The supplied host harness is under `tools/torlab/compact/` (`CompactTest.java`,
`run.sh`, `observed.csv`, `results.csv`, plus historical `.ref` fixture). CI explicitly
sets `CORE_SOURCE` to the repository's current `OfflineConnectivity.java`, runs all
16,421 supplied checks (including every permitted synthetic envelope length 1..4,096),
and requires its CSV output to match `results.csv` exactly. It also verifies production
APK exclusion: `verify_apk.py` now checks the `CompactTrial` dex marker is absent from
default APKs and present in the lab APK.

### 5. Extensible Offline Connectivity adapters

Adapter implementation order for future milestones:

1. Bluetooth LE
2. Local LAN/hotspot
3. Google Nearby Connections (Android first; Android/iOS transport parity still needs
   device-pair validation)
4. Wi-Fi Aware
5. LoRa / Meshtastic (highest strategic value for remote Australian coverage; LoRa
   hardware spike can run in parallel)
6. Carrier satellite data
7. Authorised third-party IoT relay networks (for example Amazon Sidewalk where certified
   hardware, service terms and Australian availability are confirmed later; phones are
   not Sidewalk endpoints)

Every adapter must:

- accept only an opaque MLS-sealed envelope and never receive decryption keys or plaintext;
- advertise capabilities (maximum envelope bytes, fragmentation support, store-carry
  support, internet required/optional, background capability, link/platform scope);
- sit beneath policy ownership: consent, route pinning, expiry, replay protection,
  storage bounds and delivery states remain in `TransportModeStateMachine` and the
  OfflineConnectivity core;
- never create `Delivered`/`Read` from a courier acceptance, radio ACK or adapter receipt;
- never auto-switch a conversation's mode, never downgrade Top Secret to proximity or
  public broadcast, and never trust unauthenticated courier metadata;
- be optional and explicitly consented; external networks must disclose metadata exposure
  and are never required for the core product or Top Secret.

The product direction remains a consenting Secret Squirrel opportunistic network first,
with supported external networks as optional adapters and a possible future LoRa/BLE
store-and-forward accessory that holds only sealed envelopes.

### 6. Emergency Comms — two independently selected functions

Emergency Comms has its own isolated design and is disabled by default. It has two
functions that must never blend or automatically fall back into each other:

| Function | Encryption | Recipient | Prior pairing | Location | Sender authenticity | Automatic fallback |
|---|---|---|---|---|---|---|
| Private emergency | MLS E2EE | Previously paired contact | Yes | Optional (off by default) | MLS authentication | Never |
| Public emergency | Public plaintext | Any compatible participant | No | Explicit consent (off by default) | Unverified unless separately authenticated | Never |

- A failed private MLS message must **never** automatically become a public plaintext
  message. A public emergency message must never be generated from, or silently transmit,
  an existing private conversation.
- Public emergency broadcasting requires explicit activation, has its own message type and
  isolated composer/state, accepts no private chat import, uses no stable contact
  identifier and performs no automatic forwarding. It is disabled by default and not
  implemented in this milestone.
- Public packets are readable and may be forged. Display `Public • unverified` and
  `Sent locally • receipt unknown`, show payload/exposure before send, never imply an
  emergency service monitors the channel, and apply expiry, rate and duplicate-display
  limits.
- Proposed interface presets (design only, not implemented): SOS, Medical, Fire, Stranded,
  Water, Safe, Custom; private/public selector; include-location off by default;
  available-transport selection; estimated packet size; message expiry; transmission
  status. No UI or transmission is added at this milestone.
- Private emergency continues to use an existing consented conversation and pinned route;
  no new route, downgrade or public path is created.

### 7. Snapshot consent-widening correction and persistence gate

Already corrected in v0.2 (`877f099`) and retained: per-packet consent, snapshot version
2, reject v1, never widen on restore, explicit `renewForCarry`, verified-only cleanup.
Dedicated regression coverage added at host and Android levels. Persistence controller
integration remains disabled until trusted time/rollback handling, expiry scheduling and
revocation purge are wired; snapshots are never loaded from peers. No public emergency
state is persisted in the private snapshot.

### 8. Milestone sequence (experimental)

| Milestone | Scope |
|---|---|
| 7E.4 | Compact packet sizing, transport capabilities and ADR-0003 integration |
| 7E.5 | Snapshot consent correction regression verification (already fixed in v0.2) |
| 7E.6 | OpenMLS padding and envelope measurement matrix |
| 7E.7 | BLE direct delivery between physical phones |
| 7E.8 | Three-phone opportunistic delivery |
| 7E.9 | LoRa hardware and single-packet testing |
| 7E.10 | Emergency Comms experimental interface |
| Independent | Preserve physical Tor baseline work (`e458ecb`) |

## Consequences and open questions

- The two-byte headroom at 233 bytes is too small to claim Meshtastic delivery without
  hardware measurement of actual protobuf/firmware framing. If it does not fit, options
  are a reviewed compact metadata binding, reduced receipt metadata, fragmentation
  (separate milestone), or transport-specific profiles — never weaker encryption.
- Receipts (70-byte frame -> 254-byte MLS envelope -> 295-byte modelled frame) do not fit
  a single 233-byte packet; the first LoRa experiment must test both directions and a
  receipt round trip, including dropped/replayed transport packets.
- Smaller MLS padding reduces size but exposes more length information; no padding change
  is authorised for app/lab builds by this ADR.
- Public emergency broadcast is forgeable/unverified by design and raises abuse,
  impersonation, rate-limit, accessibility and trust issues; product/security review is
  required before any composer or transmission is enabled.
- Adapter/network availability (especially Amazon Sidewalk outside currently documented
  regions, Nearby Connections cross-platform radio parity, Wi-Fi Aware device support and
  satellite APIs) remains unverified and external adapters stay optional.
- First radio milestone must use two paired endpoints and a private test channel, verify
  each direction and one byte over the measured ceiling, drop/replay transport packets,
  require one inbox entry and authenticated return receipt, and treat radio ACK as local
  progress only.

## References

- ADR-0002: `docs/adr/0002-communication-modes-and-offline-connectivity.md`
- Offline Connectivity v0.2: `tools/torlab/offline/README.md`,
  `docs/verification/2026-12-23-milestone7e3-offline-connectivity-v0.2.md`
- CompactTrial host harness: `tools/torlab/compact/`
- Committed measurement CSV: `tools/torlab/compact/openmls-padding-matrix.csv`
- Meshtastic protobuf ceiling reference (pin versions before hardware test):
  `https://github.com/meshtastic/protobufs/blob/master/meshtastic/mesh.proto`
- MLS RFC 9420: `https://www.rfc-editor.org/rfc/rfc9420.html`
