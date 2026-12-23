# ADR-0004 — Constrained Transport Readiness

- **Status:** Accepted for experimental lab design and sizing work (2026-12-24);
  corrective verification added 2026-12-24. No radio transmission, fragmentation, public
  broadcasting or production merge.
- **Decision owner:** Ian Smillie (release owner); engineering recommendation by Alice
- **Branch/base:** corrective verification on `experiment/7e5b-receipt-verification`,
  based on `8549ccb` (7E.5), which was based on `b7f9c83` (ADR-0003) and `4297e74`
  (ADR-0002). Frozen `e458ecb` remains unchanged.
- **Related ADRs:** ADR-0001 (OpenMLS 0.9.2), ADR-0002 (four modes and Offline
  Connectivity), ADR-0003 (compact profiles and adapter design)

## Context

7E.4 established that a 16-32 byte MLS-encrypted message can fit a 233-byte single
packet only with two bytes of theoretical headroom, while the existing return receipt
uses a 70-byte frame and is larger than the smallest message it acknowledges. 7E.5
therefore evaluates compact receipts, complete authenticated metadata framing, effective
budgets of 180/200/220/230/233 bytes, pending acknowledgement with delayed receipt
reconciliation, and separate synthetic sizing for private emergency and public alert
functions.

Corrective review identified two issues in the first 7E.5 report: (1) truncating the
receipt association identifier from 256 to 128 bits appeared unnecessary because
plaintexts 1..45 share the same padding-64 envelope bucket, and (2) the reported 297-byte
Base64 frame did not match the 211-byte AAD envelope arithmetic (284 + 17 = 301). Both
were tested against OpenMLS and are corrected here: the **full 256-bit receipt identifier
is retained** (34-byte receipt, same 228-byte complete frame as the 18-byte trial), and
the **Base64 complete frame is 301 bytes**.

The 4,096-byte sealed MLS envelope cap and existing 64-byte MLS padding remain
unchanged. All prior route-pinning, independent-consent, expiry, replay, authenticated
receipt and production-exclusion rules remain in force. Public emergency functionality
stays disabled and no automatic privacy downgrade is permitted.

## Review against ADR-0002 and ADR-0003

| Existing requirement | 7E.5 treatment |
|---|---|
| MLS E2EE in every mode | Preserved. Compact receipts and emergency messages remain MLS application messages; no custom crypto or reduced protection. |
| Conversation route pinning / no automatic transition | Preserved. Receipt reconciliation may use a previously authorised route, but authorisation is explicit, never changes the conversation pin and never applies automatically to Top Secret. |
| Independent consent | Preserved. Receipt routes require explicit user consent and active mode consent; revocation removes the route and purges pending receipts for unpinned conversations. |
| Bounded storage, expiry, replay, authenticated receipts | Preserved. Pending receipts honour TTL and revocation; duplicate/conflict and expired entries are rejected; only authenticated committed receipts reach DELIVERED. |
| Delivery semantics | Extended with `PENDING_ACK`. Courier acceptance remains `CARRIED`; local radio/transport progress becomes `PENDING_ACK`; neither is delivery. Courier cargo still never becomes DELIVERED or READ. |
| 4,096-byte sealed cap and 64-byte padding | Retained; budget validation uses actual serialised envelope and complete framed lengths. No padding change in app/frozen builds. |
| Physical radio experimental/disabled | Preserved. No radio, fragmentation, public broadcasting or UI activation is added. |
| Production APK exclusion | Preserved and strengthened: `verify_apk.py` checks the 7E.5 lab class markers are absent from default APKs and present in the lab APK. |

## 1. Receipt feasibility

### Existing receipt overhead

The existing MlsDevReceipts frame is **70 bytes** of plaintext inside an MLS
application message:

| Component | Bytes |
|---|---:|
| Magic/version (`0x00 'S' 'S' 'R' 0x01`) | 5 |
| Type (0 delivery, 1 read) | 1 |
| Envelope id as 64 ASCII lowercase hex characters | 64 |
| **Total plaintext frame** | **70** |

At padding 64 the serialised MLS envelope for that frame is **254 bytes** (MLS adds 184
bytes of authenticated framing/ratchet/padding overhead over the 70-byte plaintext).
With the complete framing below (21-byte MLS AAD authenticated metadata + 17-byte outer
routing hint), the legacy receipt is **292 bytes**, which exceeds the 233-byte budget by
59 bytes. It is also larger than the smallest encrypted message (228 bytes complete).

### Compact receipt representation — full identifier retained

`CompactReceipt` (lab-only sizing/format model) uses **34 bytes**:

| Component | Bytes |
|---|---:|
| Magic (`0x00`, avoids collision with normal text framing) | 1 |
| Version/type nibble (`0x10` delivery, `0x11` read) | 1 |
| Association identifier: complete 32-byte (256-bit) binary envelope id | 32 |
| **Total plaintext frame** | **34** |

A test-only 18-byte trial (first 16 raw bytes of the identifier) was serialised through
the identical OpenMLS pipeline, padding, AAD and framing. Measured results at padding 64,
group size 2:

| Receipt variant | Plaintext | Base MLS envelope | With 21-B AAD | Complete framed |
|---|---:|---:|---:|---:|
| Legacy MlsDevReceipts | 70 B | 254 | 275 | 292 |
| 18-byte truncated-identifier trial | 18 B | 190 | 211 | 228 |
| **34-byte full-identifier CompactReceipt** | **34 B** | **190** | **211** | **228** |

Both 18-byte and 34-byte receipts occupy the same 1..45-byte padding-64 bucket; truncating
the identifier saves **zero transmitted bytes** while weakening message association. The
full 256-bit identifier is therefore retained and truncation is removed. The 18-byte trial
remains only as a comparison row in the matrix to prevent regression.

It retains the existing protections without adding cryptography:

- **Authentication/confidentiality:** the compact frame is still encrypted/authenticated
  by MLS; MLS sender authentication and confidentiality are unchanged.
- **Message association:** the full 256-bit envelope identifier travels in the receipt;
  no truncated-tag ambiguity or collision handling is needed.
- **Replay protection/duplicate suppression:** MLS ratchet replay rejection plus
  state-machine idempotence (repeated delivery/read receipts do not duplicate or regress
  state). Courier/radio acknowledgements never create delivery.
- **Semantics:** delivery receipt requires durable recipient persistence; read receipt
  remains optional and only after display.

At padding 64, the full 34-byte compact receipt produces a 190-byte base MLS envelope,
211 bytes with AAD metadata, and **228 bytes complete framed** — fitting 230 and 233
(5 bytes headroom at 233) and not fitting 180/200/220. Base64 encoding of the 211-byte
AAD envelope is **284 bytes**; with the 17-byte outer hint the complete Base64 frame is
**301 bytes** (see §3 correction).

## 2. Complete authenticated transport framing

Measured model (implemented in `ConstrainedTransport`):

| Layer | Bytes | Notes |
|---|---:|---|
| Outer routing hint | 17 | format version (1) + opaque destination token (16). Hint only; never trusted for policy/delivery. |
| MLS AAD authenticated metadata | 21 | version/kind (1) + message id (16) + expiry seconds (4). Passed to OpenMLS AAD; carried in the serialised MLS envelope and authenticated by AEAD. |
| MLS payload / compact receipt | variable | existing MLS application message with unchanged padding 64. |
| **Complete overhead** | **38** | `completeFrameBytes(baseMlsEnvelope) = baseMlsEnvelope + 38`. |

OpenMLS 0.9.2 measured AAD overhead is exactly one serialized envelope byte per AAD byte
at the retained padding (base 190 -> 211 for 21-byte AAD; verified with
`decrypt_with_aad` round trips for every matrix row).

### Base64 arithmetic correction

Standard padded Base64 of the 211-byte AAD envelope is `4 * ceil(211 / 3) = 284` bytes.
Adding the 17-byte outer hint gives **301 bytes**, not 297. The previous narrative figure
297 came from the older unauthenticated 190-byte envelope + 41-byte header model
(`256 + 41`). The matrix calculation was already correct (`encoded_envelope_bytes=284`,
`complete_framed_bytes=301`); documentation and regression assertions now match it.
Base64 fails all five budgets for the smallest padding-64 message and must not be used on
constrained adapters.

An AAD-only variant (41-byte metadata inside MLS AAD, no separate outer hint) measures
231 bytes and fits 233 with 2 bytes headroom; duplicating a 41-byte outer header plus
41-byte AAD measures 272 and fails. The chosen 17+21 model keeps a routing hint while
authenticating metadata, at 228 bytes for the minimal message and full-id compact receipt.

### AAD visibility and privacy implications

MLS additional authenticated data provides integrity and authenticity, **not
confidentiality**. In RFC 9420 `PrivateMessage`, `authenticated_data` is serialized
outside the encrypted content and is observable to anyone who sees the envelope (and to
transports/couriers). In this model the following fields are externally observable:

| Field | Bytes | Visibility / privacy implication |
|---|---:|---|
| Outer version | 1 | Routing format; low sensitivity. |
| Outer destination token | 16 | Visible on the wire. Must be a fresh random per-envelope token, never an account/contact ID, and must not be reused across transports. |
| AAD version/kind | 1 | Visible; leaks control/data traffic class if used to distinguish message vs receipt. |
| AAD message id | 16 | Visible; a stable or reused id across routes/transports allows correlation. Must be generated fresh per envelope and never reused across transports. |
| AAD expiry seconds | 4 | Visible; leaks intended lifetime and approximate send/expiry window. Consider coarse buckets in future profiles. |
| MLS group id/epoch, ciphertext size, timing | MLS layer | Also observable for traffic analysis; padding 64 reduces but does not eliminate length leakage. |

Consequences for implementation and review:

- AAD authenticates the metadata but does not hide it; UI/threat-model copy must not claim
  metadata confidentiality.
- The receiver must verify AAD matches the expected version/kind/id/expiry for the
  envelope and reject mismatches; FITS_MODEL grants no authorisation.
- Top Secret must use separate anonymous identity/mailbox/route metadata tokens; never
  reuse the same message id, destination token or expiry metadata across Tor and clearnet
  or proximity transports.
- No plaintext content, contact names, location or attachment names may be placed in AAD.
- Further privacy work may batch/round expiry, avoid distinguishable kind values on the
  wire, and evaluate padding/cover traffic; none of these are implemented here.

Reference: RFC 9420 (MLS), PrivateMessage and authenticated data:
<https://www.rfc-editor.org/rfc/rfc9420.html>.

## 3. Measured matrix (`tools/torlab/compact/openmls-7e5-matrix.csv`)

`spike/openmls/rust/src/bin/ss_mls_7e5_matrix.rs` generates 645 rows (plus header) using
actual OpenMLS messages and actual legacy/compact delivery and read receipt frames across
padding 0/16/32/64/128 and group sizes 2/5/10, binary and Base64, with AAD round-trip
verification. It measures base envelope, AAD envelope, complete framed size, effective
budget fit flags, and dynamically found budget boundaries with next-byte overflow.

Key measured results at retained padding 64 (binary, group size 2; group sizes 2/5/10
have identical application/receipt sizes):

| Payload | Base MLS envelope | With 21-B AAD | Complete framed | Fits 230/233? |
|---|---:|---:|---:|---|
| 18 B data | 190 | 211 | 228 | Yes (2 B / 5 B headroom) |
| 32 B data | 190 | 211 | 228 | Yes |
| 34 B data | 190 | 211 | 228 | Yes |
| 44 B data | 190 | 211 | 228 | Yes |
| 45 B data (max fit) | 190 | 211 | 228 | Yes |
| 46 B data (boundary +1) | 254 | 275 | 292 | No |
| 64 B data | 254 | 275 | 292 | No |
| 256 B data | 446 | 467 | 484 | No |
| 1,024 B data | 1,214 | 1,235 | 1,252 | No |
| 2,048 B data | 2,238 | 2,259 | 2,276 | No |
| 4,096 B data | 4,286 | 4,307 | 4,324 | No (over 4,096 cap) |
| Legacy receipt (70 B) | 254 | 275 | 292 | No |
| 18-B truncated-identifier trial | 190 | 211 | 228 | Yes (comparison only) |
| **34-B full-identifier CompactReceipt** | **190** | **211** | **228** | **Yes** |

Base64 at padding 64, group size 2: 211-byte AAD envelope encodes to 284 bytes; adding
the 17-byte outer hint gives **301 bytes** (fails all budgets). The same applies to the
34-byte receipt and 16-byte data rows.

The exact padding-64 envelope bucket boundary is **45/46 plaintext bytes**: 1..45 bytes
-> 190 base envelope; 46 -> 254. Budget boundaries (group size 2):

| Padding | Budget 180 | 200 | 220 | 230 | 233 |
|---:|---|---|---|---|---|
| 0 | none (next 184) | max 17, exact 200 | max 37, exact 220 | max 47, exact 230 | max 50, exact 233 |
| 16 | none (next 196) | max 13, 196 | max 29, 212 | max 45, 228 | max 45, 228 |
| 32 | none (next 196) | max 13, 196 | max 13, 196 | max 45, 228 | max 45, 228 |
| 64 | none (next 228) | none (next 228) | none (next 228) | max 45, 228 | max 45, 228 |
| 128 | none (next 228) | none (next 228) | none (next 228) | max 45, 228 | max 45, 228 |

Consequences:

- Under retained padding 64 and complete authenticated framing, **180/200/220-byte
  budgets cannot carry any private MLS message**; 230 and 233 can carry messages up to 45
  plaintext bytes and full-id compact receipts, but not legacy receipts or 64-byte
  messages.
- Padding 0/16/32 can fit smaller budgets (with different metadata-exposure trade-offs),
  but changing padding is not authorised; the data is measurement-only.
- Unknown/non-positive capacity is unavailable (`UNKNOWN_CAPACITY`), never treated as a
  fit. Exact fit succeeds and one byte over fails in both sizing policy and pending
  receipt send tests.

## 4. Asymmetric delivery and pending acknowledgement

The state machine supports sending an otherwise deliverable message even when its
return receipt cannot immediately fit the available transport:

- `DeliveryState` adds `PENDING_ACK`. `markTransmitted(id, localTransportProgress, now)`
  moves QUEUED/CARRIED to PENDING_ACK after local transport/radio progress. It is never
  DELIVERED. Interrupted progress (`false`) retains the previous state and queued packet.
- Courier acceptance remains CARRIED; courier cargo can never become DELIVERED/READ.
- `queuePendingReceipt` stores a delivery or read receipt when the return transport is
  unavailable, unknown, or too small. Duplicate/conflict entries are rejected.
- `sendPendingReceipt` returns SENT only on a completed local handoff over an authorised
  route with known sufficient budget. Unknown capacity returns UNKNOWN_CAPACITY; oversized
  returns TOO_LARGE; interrupted returns INTERRUPTED_REMAINS_PENDING; all retain the
  pending receipt. Exact-fit succeeds; one byte over is TOO_LARGE; expiry returns EXPIRED
  and purges.
- Delayed receipt reconciliation is allowed only over routes previously authorised for
  the conversation. Each pin starts with only its pinned mode; `authoriseReceiptRoute`
  requires explicit user consent and active mode consent, never changes the conversation
  pin/epoch, and is rejected for Top Secret unless the route is Tor. Revoking a mode
  removes it from authorised receipt routes; revoking a pinned mode purges the
  conversation and its pending receipts.
- `applyDeliveryReceipt`/`applyReadReceipt` over an unauthorised or revoked route return
  false and leave PENDING_ACK unchanged. Authenticated committed receipts over an
  authorised route advance to DELIVERED; repeated receipts are idempotent and never
  regress; expired messages/receipts are purged and rejected.

## 5. Emergency Comms synthetic sizing

- **Private emergency** uses the same MLS-sealed complete framing and full-id compact
  receipt rules as private messages: at padding 64, 228-byte complete frame fits 230/233
  with a compact receipt (228) or remains PENDING_ACK with a legacy receipt (292); it
  cannot fit 180/200/220. `usesMlsE2ee` is always true. The measured 45-byte plaintext
  allowance can hold useful preset text plus an 8-byte location pair before application
  framing, subject to real serialisation verification.
- **Public emergency** is built by a separate constructor from preset/flags/expiry/
  optional location/custom payload (7-byte header; +8 bytes if location included; custom
  1..64 bytes). It accepts no MLS envelope, conversation, contact or private chat input.
- Public broadcasting remains disabled (`PUBLIC_BROADCAST_ENABLED=false`), private
  emergency is disabled by default, and automatic privacy downgrade is always false.

## 6. Implementation artifacts and verification

- Lab-only Java: `CompactReceipt.java` (34-byte full-id layout), `ConstrainedTransport.java`
  (17+21 framing and privacy note), `EmergencyComms.java`; pending-ack/receipt-route
  extensions in `TransportModeStateMachine.java`.
- OpenMLS Rust: `encrypt_with_aad`/`decrypt_with_aad` (measurement/test methods; default
  `new()` still uses padding 64), and `ss_mls_7e5_matrix.rs`.
- Host tests: `ConstrainedTransportTest` (91 assertions), `EmergencyCommsTest` (49),
  `ConstrainedDeliveryTest` (115), wired into `test_ci_tools.py` and CI; all prior
  regressions retained (CompactTrial 16,421 checks, offline 334 assertions + 9,000
  outcomes, snapshot consent regression 16 focused assertions, existing 750-row padding
  matrix, 6 Rust tests).
- Production exclusion: `has_readiness_dex` marker check requires CompactReceipt,
  ConstrainedTransport and EmergencyComms markers absent from default APKs and present in
  the lab APK.
- CI regenerates both measurement CSVs and writes them plus markers to `build/evidence`.

## 7. Review discrepancies / notes

1. ADR-0003's 41-byte header model was unauthenticated; 7E.5 replaces it with complete
   authenticated framing (17-byte hint + 21-byte MLS AAD) for measurement. The legacy
   41-byte comparison is retained as `LEGACY_OUTER_HEADER_BYTES`.
2. The padding-64 minimum envelope bucket holds plaintext 1..45, not only 1..33; the new
   matrix measures the exact 45/46 boundary.
3. Legacy receipt complete framed size is 292 under this model (vs 295 under the old
   41-byte header model); it still fails 233 by 59 bytes.
4. **Corrected:** the earlier 128-bit receipt-identifier truncation was unnecessary. The
   34-byte full-identifier receipt measures the same 228-byte complete frame as the
   18-byte trial; full identifier retained, truncation removed from `CompactReceipt`.
5. **Corrected:** Base64 complete frame is **301 bytes** (284 encoded + 17 hint), not 297.
   The matrix already contained 301; the prior narrative used the old unauthenticated
   190+41 model. Regression assertions now pin 301.
6. MLS AAD is integrity-protected but externally observable; AAD field visibility and
   privacy implications are documented above, and message ids/tokens must be fresh and
   never reused across transports.
7. The supplied 7E.4 matrix and tests remain untouched; 7E.5 uses a separate CSV/bin so
   the 750-row regression stays stable.
8. At padding 64, budgets 180/200/220 are unavailable for encrypted MLS messages; this is
   an expected measured result, not a bug. No padding change or encryption weakening is
   authorised.

## Consequences and next steps

- The two-byte headroom at 230 bytes (and five at 233) still excludes real Meshtastic
  protobuf/firmware overhead; the next hardware milestone (7E.9) must measure actual
  encoded size, pair two endpoints, test exact-fit and one-byte-over instead of assuming
  fit, and verify the full message + receipt round trip with drop/replay.
- Full-identifier compact receipts make a single-packet encrypted acknowledgement
  plausible at 233 bytes without truncating association; fragmentation remains
  unimplemented and deferred until the first radio round trip works.
- Public emergency functionality stays disabled; any future composer requires separate
  product/security review and must never auto-downgrade private traffic.

## References

- ADR-0002: `docs/adr/0002-communication-modes-and-offline-connectivity.md`
- ADR-0003: `docs/adr/0003-transport-adapters-and-compact-message-profiles.md`
- Legacy receipt implementation: `app/src/mlsSpike/java/.../MlsDevReceipts.kt`
- 7E.5 corrective matrix CSV: `tools/torlab/compact/openmls-7e5-matrix.csv`
- 7E.4 matrix CSV (unchanged): `tools/torlab/compact/openmls-padding-matrix.csv`
- MLS RFC 9420 (PrivateMessage / authenticated_data): `https://www.rfc-editor.org/rfc/rfc9420.html`
