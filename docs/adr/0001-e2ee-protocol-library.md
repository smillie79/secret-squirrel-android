# ADR-0001 — E2EE protocol library selection and licensing gate

- **Status:** Accepted for the 0.3.0 evaluation spike; licensing review, Android integration and production verification remain pending (protocol interoperability has direct RFC 9420 and mls-rs host evidence)
- **Date:** 2026-12-22
- **Decision owner:** Ian Smillie (release owner); engineering recommendation by Alice
- **Scope:** Secret Squirrel 0.3.0 one-to-one encrypted messaging
- **Baseline:** `development/0.3.0` from commit `6bef9a4`

## Library integration status

Loop 04 reports **PARTIAL** until every milestone below is complete. The automated policy
check verifies the ADR and the no-home-written-protocol rule only; it is not evidence of
Android integration, ABI compatibility or protocol interoperability.

| Milestone | Status | Evidence or remaining work |
|---|---|---|
| Library selection | Complete | OpenMLS 0.9.2 (MIT) selected for the 0.3.0 evaluation spike |
| Licensing review | Pending | Draft inventory in `spike/openmls/LICENSING.md` (159 Rust crates + JNA); MPL-2.0 items (hpke-rs, UniFFI) and JNA Apache-2.0 election flagged; release-owner/legal approval pending; no dependency committed yet |
| Android integration | Pending | `spike/openmls`: arm64-v8a and x86_64 builds; x86_64 emulator probe, UniFFI Kotlin bridge and emulator+host relay peers pass (21 checks including cold restart); ARM64 physical run pending |
| Protocol interoperability | Complete for this spike | Official RFC 9420 vector KATs pass (15/15, pinned IETF vectors); host round-trip, tamper, replay and identity-binding tests pass; direct OpenMLS 0.9.2 <-> mls-rs 0.58.2 (RustCrypto 0.24.0) interop passes 13/13 (`spike/openmls/evidence/cross-impl-mls-rs.json`); IETF `mls-interop` gRPC harness and reverse creator role not yet run |
| Production verification | Pending | Temporary relay offline/recovery pass on host; emulator+host peers and cold-restart state recovery pass; host 10k message reliability pass; two physical phones, sustained relay/device 10k, physical matrix and independent review pending |

## Context

Secret Squirrel has a local-first encrypted vault and Nearby discovery but no message
relay, session protocol, or E2EE transport yet. Version 0.2.8 must not be described as
an operational E2EE messenger. To compete with Signal-class messaging we need a
maintained, reviewed E2EE implementation with authenticated asynchronous session
establishment, forward secrecy, identity verification, key-change handling, offline
delivery, acknowledgements and idempotency. We must **not invent our own messaging
protocol or cryptographic primitives**.

The Android client is MIT-licensed. The chosen library's licence, maintenance model,
Android/Kotlin integration path and security properties must be compatible with that
position or a deliberate licence decision must be made.

## Options evaluated (research snapshot 2026-12-22)

| Option | Licence | Protocol / properties | Maintenance / audit | Android/Kotlin fit | Assessment |
|---|---|---|---|---|---|
| **signalapp/libsignal** | AGPL-3.0 | Signal Protocol incl. Double Ratchet and PQXDH; strongest direct Signal parity | Active, official Signal implementation; project states external use is unsupported and APIs may change without notice | Rust core with official Java/Android, Swift and TypeScript bindings | Technically strongest Signal parity, but AGPL-3.0 conflicts with an MIT-only distribution unless Ian accepts AGPL obligations/legal review; unsupported external-use risk |
| **OpenMLS** (`openmls/openmls`) | MIT | RFC 9420 MLS; forward secrecy and post-compromise security; 1:1 is a two-party MLS group; PQ ciphersuites still draft/tracked | Active maintainers (Phoenix R&D / Cryspen); SRLabs audit funded by Sovereign Tech Agency, issues largely fixed in 0.8.1/0.7.3 | Rust crate; Android targets built in CI but not tested upstream; thin UniFFI binding feasible | Best licence-compatible, audited, standards-based foundation; requires delivery-service ordering and Android binding validation |
| **mls-rs** | Apache-2.0 OR MIT | RFC 9420 MLS | AWS-maintained, used in production systems | Rust; check UniFFI/Android toolchain during spike | Strong fallback if OpenMLS Android/binding suitability fails |
| **vodozemac** (`matrix-org/vodozemac`) | Apache-2.0 | Olm (Double Ratchet-like) + Megolm (group); no PQXDH; Megolm recovery after compromise weaker unless sessions rotated | Active Matrix.org project; Least Authority audit 2022 | Rust; no official Kotlin binding; UniFFI feasible; used by Matrix Rust SDK/Element | Practical 1:1 fallback with licence fit; weaker long-term Signal parity and no PQ |

References (external, accessed 2026-12-22):

- Signal libsignal: <https://github.com/signalapp/libsignal>
- Signal PQXDH specification: <https://signal.org/docs/specifications/pqxdh/>
- Signal Double Ratchet specification: <https://signal.org/docs/specifications/doubleratchet/>
- OpenMLS: <https://github.com/openmls/openmls> and <https://crates.io/crates/openmls>
- mls-rs: <https://github.com/aws/mls-rs>
- Vodozemac: <https://github.com/matrix-org/vodozemac>
- OWASP MASVS baseline: <https://mas.owasp.org/MASVS/>

## Decision

1. **Do not add libsignal to Secret Squirrel at this stage.** It is technically the
   closest Signal-parity option, but its AGPL-3.0 licence and unsupported external-use
   policy require an explicit legal/licence decision. If Ian later chooses AGPL-3.0
   relicensing or a legally reviewed integration model, re-open this ADR before adding
   it.
2. **Run the 0.3.0 cryptography integration spike with OpenMLS (MIT)** through a thin
   Rust/UniFFI boundary, because it fits the existing MIT project licence, is a
   maintained implementation of an IETF standard, has had an independent audit, and
   provides forward secrecy and post-compromise security for two-party and future group
   messaging.
3. **Do not commit the dependency to `app/build.gradle` until the spike gate passes:**
   - reproducible build for `arm64-v8a` and `x86_64` Android targets with the pinned
     OpenMLS version and checksums;
   - UniFFI/JNI bridge compiles and runs under JDK 17 / minSdk 29;
   - official RFC 9420 test vectors and local round-trip/tamper/replay tests pass;
   - identity/safety-number mapping and key-change detection are demonstrated;
   - licence/NOTICE obligations are documented and compatible with MIT distribution;
   - an independent review confirms no home-written ratchet or crypto primitives.
4. **mls-rs (Apache-2.0 OR MIT)** is the first fallback and **vodozemac (Apache-2.0)**
   the second fallback if OpenMLS fails the Android spike. Switching requires reopening
   this ADR and recording the security-property trade-offs (including PQ and
   post-compromise recovery).
5. **Never implement a custom Double Ratchet/PQXDH/MLS protocol in this repository.**
   Existing local vault keys and Nearby crypto remain local primitives; the messaging
   protocol comes from the reviewed library boundary.

## Consequences

- 0.3.0 delivery-service work must support ordered MLS commits and key-package/welcome
  delivery; the relay remains zero-knowledge for message content.
- PQXDH/MLS PQ support is a tracked future upgrade; we will not claim post-quantum
  protection until the selected library and release support it and tests prove it.
- The `socket`/relay design, metadata minimisation and content-free push work can proceed
  before the library dependency lands, but no production E2EE claim is allowed until
  the library spike, two-device tests, reliability matrix and independent assessment
  pass.
- Signal parity remains a separate long-term milestone; licence and audit evidence must
  be recorded before any parity claim.
