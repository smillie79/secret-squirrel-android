# Secret Squirrel — Roadmap to Signal-class Messaging

**Status date:** 2026-12-22  
**Frozen baseline:** `v0.2.8` tag / `release/0.2.8` branch at `6bef9a4` (production-signed 0.2.8 build 10 uploaded to Play production and internal tracks; see `SECRET-SQUIRREL-0.2.8-PLAY-RELEASE.md`).  
**Development line:** `development/0.3.0` branched from `6bef9a4`. `main` stays at the frozen 0.2.8 baseline until a reviewed release is promoted.

> These are engineering targets and measurable acceptance criteria. Even 10/10 against
> our own criteria would not guarantee absolute security. Signal parity also requires
> operational end-to-end encrypted communications, real-device validation and independent
> security assessment. It is not a claim we make for 0.2.8.

## 1. Engineering scorecard (current → target)

| Category | Current | Target | Priority |
|---|---:|---:|---|
| Local data protection | 8.5 | 10 | High |
| Privacy controls | 9 | 10 | High |
| Identity management | 8 | 10 | High |
| User interface | 8.5 | 10 | Medium |
| Documentation | 9 | 10 | Medium |
| Testing and QA | 8 | 10 | High |
| Code maintainability | 6 | 10 | Immediate |
| Operational messaging | 2 | 10 | Immediate |
| Signal parity | 4 | 10 | Long-term |

A target is met only when the corresponding stage criteria below pass with recorded
evidence. Scores are not self-awarded from code volume or a single automated run.

## 2. Version 0.2.9 — Finish the foundation

**Goal:** remove technical debt before adding the messaging engine. Keep existing
functionality and make every critical component independently testable.

### Required structure

Production Kotlin is split into dedicated components under
`app/src/main/java/au/com/whiterabbit/secretsquirrels/`:

```
identity/ authentication/ vault/ contacts/ discovery/ messaging/ transport/
attachments/ notifications/ calling/ privacy/ security/ deletion/ ui/
```

Existing root-level classes move incrementally; each extraction is a small commit that
keeps the mandatory tests green. Business logic and Android screen code are separated.
Repositories/ViewModels replace direct state mutation where appropriate. Cryptographic
operations remain isolated from UI code.

### Measurable acceptance criteria

| ID | Criterion | Measurement / evidence | Target |
|---|---|---|---|
| F11 | Validator rejects count-offset cheating across files and sibling suites, nested suites and misplaced test cases | `python3 scripts/validate_test_reports.py --self-test` → 13 rejection + 2 valid cases; current JVM/instrumentation reports validate | PASS |
| F12 | Interrupted marker writes are safe | Instrumented tests for lone `.new`, `.bak`, base+`.new`, uncommitted cleanup, blocked onboarding recovery and replacement-profile persistence; see `docs/verification/2026-12-22-f12-marker-interruption.md` | PASS |
| F05 | Two physical-device Nearby matrix completed | `python3 tools/ss-devtools/phones.py` 11/11 checklist results plus tested APK SHA-256 and operator notes | All 11 PASS |
| 01 | `MainActivity.kt` reduced from 4,800+ lines | `wc -l MainActivity.kt`; `python3 tools/ss-devtools/size.py` | ≤ 1,500 lines |
| 01 | Component boundaries established | Dedicated `deletion/`, `security/`, `vault/`, `ui/` and other package directories; no production file outside `MainActivity` over 1,200 lines (documented exceptions only) | 14 package areas exist as code lands |
| 01 | Crypto isolated from UI | Static check in `scripts/check_architecture.py`: no direct KeyStore/Cipher/MessageDigest/Mac/Signature/KeyPairGenerator calls in `MainActivity.kt` | 0 |
| 02 | Lifecycle/concurrency safe | Unit + instrumentation suites pass twice consecutively; deletion, sync, startup recovery and rotation covered | 2 clean runs |
| 03 | Identity/auth regression | Mandatory identity/deletion/invite/pinning tests pass; key-change and locked-vault deletion paths covered | 100% mandatory |
| 04 | E2EE library decision recorded | ADR approved; no project-written messaging protocol; licence compatibility recorded (`docs/adr/0001-e2ee-protocol-library.md`) | Decision |
| 05 | Local wipe and deletion | Verified wipe, marker recovery and F12 tests pass; no old vault opened while cleanup pending | PASS |
| 12 | Lint warnings reviewed | `lintDebug`: 0 errors; every warning in `docs/LINT.md` re-reviewed with disposition; no untriaged warnings | 0 errors; 42/42 triaged |
| 13 | Regression automation | `python3 tools/ss-devtools/check.py --runs 2` two consecutive clean runs; server tests pass twice | PASS |
| 15 | Dependencies and supply chain | `.github/workflows/ci.yml` runs validator self-test, dependency OSV check, tests/lint/debug build; Dependabot configured; no unaccepted high/critical dependency finding | CI green |
| 16 | Existing functionality survives refactor | Manual smoke on emulator + release candidate install/launch; all mandatory tests pass | PASS |

**Stage gate:** all mandatory tests pass, two consecutive clean runs on the clean commit,
F11/F12/F05 resolved and every critical component extracted with regression coverage.
A hard budget failure in `scripts/check_architecture.py` blocks a 0.2.9 promotion.

### 0.2.9 foundation status (2026-12-22)

- **Complete on `development/0.3.0`:**
  - `MainActivity.kt` reduced **4,809 → 869 lines** (hard budget now 1,500);
    109 screen/helper methods split into `ui/`, `messaging/`, `authentication/`
    and `calling/` extension components; business logic lives in `deletion/`,
    `vault/`, `security/`, `identity/`, `contacts/`, `discovery/`, `transport/`,
    `attachments/`, `notifications/` and `privacy/`.
  - All **14/14 component package areas** exist; `check_architecture.py --strict`
    passes; `MainActivity.kt` has **0 direct crypto primitive calls**.
  - F11 validator self-test **13 rejection + 2 valid**; F12 four mandatory marker
    tests pass; JVM **84/84**, instrumentation **15 total / 13 passed / 2 documented
    optional bridge roles skipped**, lint **0 errors / 42 reviewed warnings**.
  - CI workflow upgraded to Node 24 actions (`checkout@v7`, `setup-java@v6`,
    `setup-android@v4`, `upload-artifact@v7`) and fixed `loop_gate.py` output-directory
    handling; dependency OSV check passes; Dependabot configured.
- **Still open for the 0.2.9 release gate:**
  - F05 physical two-device Nearby checklist (`tools/ss-devtools/phones.py`) requires
    two physical phones of different manufacturers; only the API 34 emulator is
    attached here.
  - Repository/ViewModel migration remains incremental where it reduces coupling;
    existing state remains compatible pending the 0.3.0 transport work.

## 3. Version 0.3.0 — Real encrypted messaging

**Goal:** working one-to-one encrypted messaging on two devices, then scale. Concentrate
development effort here. Do not invent a protocol or write cryptographic primitives.

### Component acceptance requirements

| Component | Requirement | Measurable acceptance |
|---|---|---|
| Encryption | Established, maintained E2EE implementation with compatible licence | ADR decision; dependency pinned with checksum; no home-written ratchet/cipher; published test vectors pass |
| Session establishment | Authenticated asynchronous key agreement | Two devices establish a session while recipient is offline; tampered/invalid prekey bundle rejected |
| Forward secrecy | Fresh message keys via established ratchet | Ratchet vector tests; compromise of a message key does not decrypt another message |
| Identity verification | Safety numbers and QR verification | Both devices derive identical safety number; QR scan marks verified; mismatch blocks verification |
| Key changes | Clear warnings and verification reset | Changed identity key raises visible warning, resets verified state, never silently trusted |
| Message relay | Encrypted store-and-forward delivery | Relay stores ciphertext envelopes only; delivery works when sender and recipient are not simultaneously online |
| Offline messages | Expiring encrypted delivery queues | Queued ciphertext expires at configured TTL; expired message cannot be fetched/decrypted after expiry |
| Delivery confirmation | Authenticated acknowledgements | Receipt verified to originating authenticated session; forged receipt rejected |
| Duplicate messages | Idempotent delivery | Replayed/duplicate envelope produces one visible message and one ack |
| Network interruption | Automatic retry and recovery | Sender/recipient reconnect after interruption and pending messages arrive once |
| Notifications | No plaintext in push payloads | Captured push payload contains no message text, media name, contact name or conversation content |
| Server storage | No plaintext conversations | Relay DB, object storage and logs scanned in test: 0 plaintext message bodies, 0 private keys, 0 attachment plaintext |

### Proposed architecture

```mermaid
flowchart LR
    A[Secret Squirrel Android A] -- signed public keys --> D[Identity directory]
    A --> P[Public prekey service]
    A -- end-to-end encrypted messages --> R[Encrypted message relay]
    B[Secret Squirrel Android B] -- signed public keys --> D
    B --> P
    B -- end-to-end encrypted messages --> R
    R --> Q[Temporary ciphertext queue]
    R --> N[Content-free push notification]
    Q --> B
    A --> S[Encrypted attachment storage]
    B --> S
    N --> B
```

Private identity keys, session/ratchet state and message plaintext remain on devices.
The infrastructure carries encrypted envelopes and the minimum routing metadata required
for delivery. Group chats, presence, regional membership, social features and calls do
not enter 0.3.0 until encrypted 1:1 text works reliably.

### E2EE library and licensing gate

Evaluate maintained implementations, not a home-made protocol. Research date
2026-12-22 (links are external and may change):

- **libsignal** (`signalapp/libsignal`): official Signal implementation (Double Ratchet,
  PQXDH and related primitives) with Java/Swift/TypeScript bindings; actively maintained;
  **AGPL-3.0**; the project states use outside Signal is unsupported and APIs may change.
  AGPL-3.0 obligations must be resolved before adding it to an MIT-licensed app.
- **OpenMLS** (`openmls/openmls`): Rust implementation of RFC 9420 MLS; **MIT**;
  maintained by Phoenix R&D/Cryspen; SRLabs/Sovereign Tech Agency audit with fixes;
  supports forward secrecy and post-compromise security; 1:1 is a two-party MLS group;
  requires a delivery service that orders group commits; PQ is still a draft feature;
  Android targets are built in CI but not tested by upstream.
- **mls-rs** (AWS): RFC 9420 implementation, Apache-2.0 OR MIT, production use; evaluate
  Android/UniFFI integration.
- **vodozemac** (`matrix-org/vodozemac`): Olm (Double Ratchet) and Megolm, Apache-2.0,
  maintained by Matrix.org; Least Authority audit 2022; no PQXDH; Megolm has weaker
  post-compromise recovery within a session unless rotated.

**Decision:** `docs/adr/0001-e2ee-protocol-library.md` selects **OpenMLS (MIT) for the
0.3.0 implementation spike** as the licence-compatible, maintained, audited MLS option,
with libsignal rejected unless Ian explicitly accepts AGPL-3.0 obligations and the
unsupported-external-use risk. Vodozemac/mls-rs remain fallback candidates if the
OpenMLS Android/UniFFI spike fails. No protocol is written from scratch; no dependency
is committed until the ADR's spike and licence checks pass.

**Library integration status (loop 04):** library selection is complete (OpenMLS
0.9.2, MIT); licensing review, Android integration (arm64-v8a + x86_64), protocol
interoperability (RFC 9420 vectors) and production verification remain pending. Loop 04
therefore reports `PARTIAL`, not `PASS`, until all five milestones are complete. The
automated policy check only verifies the ADR and the no-home-written-protocol rule.

## 4. Version 0.3.1 — Make messaging reliable

This is where messaging applications usually fail. Require the following tests under
documented conditions:

- 10,000 synthetic messages between test devices.
- Disconnect either phone during delivery.
- Switch between Wi-Fi and mobile data.
- Restart the relay during delivery.
- Reboot both phones.
- Prolonged offline delivery.
- Out-of-order and duplicate delivery.
- Expired messages.
- Android battery optimisation and background restrictions.
- Identity replacement and verification changes.
- Interrupted attachment uploads.
- Low storage conditions.
- Account deletion during pending delivery.

| Metric | Target |
|---|---:|
| Silent message loss | 0 |
| Visible duplicate messages | 0 |
| Plaintext messages on relay | 0 |
| Plaintext notification payloads | 0 |
| Unauthorised identity changes accepted silently | 0 |
| Mandatory regression tests passing | 100% |

Measure under documented test conditions and preserve machine-readable test evidence.
Do not claim reliability from a single happy-path run.

## 5. Version 0.4.0 — Privacy beyond message content

Required features:

- Phone-number-free registration and optional anonymous handles.
- No compulsory address-book upload; private contact discovery.
- Sender metadata minimisation.
- Optional IP address protection for calls.
- Configurable disappearing messages.
- Encrypted attachments with automatic expiry.
- Notification privacy controls and per-contact privacy settings.
- Hardware-backed keys where supported.
- Encrypted device migration.
- Optional encrypted backups with user-controlled recovery.
- **Privacy Dashboard** showing exactly what is stored locally, what the server holds,
  and when each item expires.

Measurable criteria: dashboard inventory matches a seeded test account (every local and
server field and expiry); no contacts upload without opt-in; metadata captured at relay
contains only documented routing fields; backup/migration restore tests pass; no
plaintext in notification payloads or server stores.

## 6. Version 0.5.0 — Voice and video

Required features: WebRTC calling, authenticated encrypted call establishment, TURN
relay, optional always-relayed calls for IP privacy, incoming calls while locked,
Bluetooth/audio routing, network handover, interrupted-call recovery, and encrypted
group calling only after individual calling is proven.

Measurable criteria: call media keys derived through the selected E2EE call design;
forged/invalid signalling rejected; TURN-only mode verified with no peer-reflexive
candidate leak; handover and recovery tests pass on two physical devices; lockscreen
incoming-call test passes; group calling gated behind individual call acceptance.

## 7. Keep Comsend separate

| Secret Squirrel | Comsend |
|---|---|
| Private communications | Recorded communications |
| End-to-end encryption | Explicit recording policy |
| Minimal retention | Defined retention |
| Personal privacy | Business compliance |
| Private identity | Business identity |
| Independent infrastructure boundaries | Independent infrastructure boundaries |

A user must never accidentally transition from a private conversation into a recorded
conversation. Secret Squirrel has no Comsend connection. If the two are ever linked, it is
through a separate app (Anonymouse), and never presented as end-to-end encrypted.

## 8. Sixteen-loop engineering system

The loops are configured in [`engineering/loops.json`](../engineering/loops.json) and run
by `scripts/loop_gate.py`. Planned loops report `PLANNED` until their stage exists; they
are never reported as passing. A required skipped check makes the loop `SKIPPED` even if
another check passed; a check may be marked `"optional": true` only when its absence is
deliberately acceptable (a failing optional check still fails the loop). A loop with
milestones reports `PARTIAL` until every milestone is `complete`; loop 04 uses this for
the five E2EE library-integration milestones.

| Loop | Responsibility | Primary automated evidence / gate | Stage |
|---|---|---|---|
| 01 | Architecture and modularity | `scripts/check_architecture.py`, `tools/ss-devtools/size.py`; directory/line/crypto-isolation budgets | 0.2.9 |
| 02 | Android lifecycle and concurrency | `tools/ss-devtools/check.py`; deletion/startup/recovery tests | 0.2.9 |
| 03 | Identity and authentication | mandatory unit/instrumentation cases; validator `unit`/`instrumentation` | 0.2.9 |
| 04 | Cryptographic library integration | ADR + `scripts/check_e2ee_policy.py` (policy and decision only); five milestones; vectors and binding tests; reports `PARTIAL` until all are complete | 0.3.0 |
| 05 | Local storage and deletion | F12/LocalWipe tests; wipe verification evidence | 0.2.9 |
| 06 | Message delivery correctness | 0.3.0 relay/ack/idempotency/offline matrix | 0.3.0 |
| 07 | Network reliability | 0.3.1 interruption/retry/restart/10k matrix | 0.3.1 |
| 08 | Metadata and privacy | privacy dashboard/relay metadata scans; policy checks | 0.3.1/0.4.0 |
| 09 | Server reliability and access controls | directory server tests; relay auth/rate-limit/access tests | 0.3.0 |
| 10 | Attachment handling | encrypted attachment upload/expiry/interruption tests | 0.3.0 |
| 11 | Notifications and background execution | content-free push payload capture; background/battery tests | 0.3.0/0.3.1 |
| 12 | User experience and accessibility | lint review, screen/flows tests, accessibility checks | 0.2.9+ |
| 13 | Automated regression testing | `tools/ss-devtools/check.py --runs 2`; validator reports; server tests | all |
| 14 | OWASP MASVS compliance | Echo Chamber/MASVS assessment and mandatory checks | release |
| 15 | Build integrity and software supply chain | `scripts/check_dependencies.py` (OSV), release evidence script, CI | all |
| 16 | Independent release verification | human review, production-signed evidence, physical devices, release-owner sign-off | release |

**Standing rules:** two consecutive clean automated runs are required for a promotion;
physical-device testing is separately required for hardware/network behaviour; an
independent human security review is required before production security claims. An
automated clean run alone cannot establish Signal equivalence.

## 9. Immediate execution order and current status

1. **Freeze 0.2.8 baseline** — done: tag `v0.2.8`, branch `release/0.2.8`, `main` at
   `6bef9a4`; production-signed 0.2.8 (10) archived and uploaded.
2. **Resolve F11 and test F12** — F11 patch applied and cleaned, validator self-test
   15/15 (13 rejection + 2 valid); F12 decision/tests implemented (see verification doc).
3. **Complete physical two-device Nearby testing** — tooling available at
   `tools/ss-devtools/phones.py`; still blocked on two physical phones and operator
   responses (emulator-only host).
4. **Create `development/0.3.0` branch** — done.
5. **Refactor `MainActivity` incrementally** — completed for 0.2.9 source:
   deletion coordinator extraction, 14 component packages, screens split out, and
   `MainActivity.kt` at 869 lines (target ≤ 1,500).
6. **Select maintained E2EE implementation and resolve licensing** — ADR-0001 recorded;
   library selection, licensing review, spike Android integration and protocol
   interoperability complete; production verification pending; loop 04 reports
   `PARTIAL`. Release owner approved MPL-2.0 (`hpke-rs` + UniFFI) and elected
   Apache-2.0 for JNA on 2026-12-22; full notices at
   `spike/openmls/THIRD-PARTY-NOTICES.md` (generator
   `spike/openmls/scripts/generate_third_party_notices.py`). `spike/openmls/` holds
   the OpenMLS 0.9.2 Rust/UniFFI prototype, arm64-v8a/x86_64 builds, x86_64 emulator
   probe and Kotlin bridge test, temporary relay, emulator+host and Galaxy S24
   (`SM-S928B`, Android 17, arm64-v8a) + host independent-peer offline/recovery +
   cold-restart evidence, S24 ARM64 probe 14/14, official RFC 9420 vector KATs
   (15/15), direct OpenMLS <-> mls-rs 0.58.2 interop (13/13, test-only host crate),
   host 10,000-message reliability (10,000/10,000, 0 failures), development-only app
   build integration (`-PssMlsSpike=true`, separate `.mlsdev` id) with Android
   Keystore AES-256-GCM sealed-state instrumentation passing on emulator and S24, and
   dev-only outbox/inbox cold-restart drain with replay and stale-identity-epoch
   rejection passing on API 34 emulator; default build contains no dev native libs.
   Next: fold state sealing into the production vault/Keystore path as a sibling
   sealed file with handle + identity-epoch AAD, extend identity deletion wipe to
   remove and verify absent MLS state/queues, then wire chat UI behind the dev flag.
   Two physical phones (holding for spouse permission), IETF `mls-interop` harness /
   reverse group-creator role, sustained relay/device 10k, physical matrix and
   independent review remain pending.
7. **Build encrypted relay and offline delivery service** — planned after 0.3.0 library
   and protocol boundary are fixed.
8. **Two physical Android phones exchanging encrypted text** — acceptance gate for 0.3.0.
9. **Prove delivery across restarts and network interruptions** — acceptance gate for 0.3.1.
10. **Independent security assessment** — required before production security claims.

## 10. Verification commands

```bash
# validator and F11/F12 marker tests
python3 tools/ss-devtools/check.py --apply-f11 --self-test
python3 scripts/validate_test_reports.py --self-test
./gradlew --console=plain testDebugUnitTest connectedDebugAndroidTest
python3 scripts/validate_test_reports.py unit
python3 scripts/validate_test_reports.py instrumentation

# two consecutive clean runs (locally; no release signing/publishing)
python3 tools/ss-devtools/check.py --runs 2 --server ../secret-squirrel-server

# architecture, lint review and dependency checks
python3 scripts/check_architecture.py
python3 scripts/check_dependencies.py
python3 scripts/check_lint_policy.py
python3 tools/ss-devtools/size.py

# loop gate semantics self-test and 16-loop report
python3 scripts/loop_gate.py --self-test
python3 scripts/loop_gate.py --all --json-out /tmp/ss-loops.json

# physical F05 checklist (two physical phones, different manufacturers)
python3 tools/ss-devtools/phones.py
```

## 11. 0.5.8 — padding, rotating queues and testing nearby-first transport

0.5.8 (49) builds on 0.5.7 (47) and adds:

- **Nearby-first transport (Mura/Briar-style bearer order, in-app; carry-enabled testing candidate only).** Ordinary one-to-one texts try phone-to-phone carrying over Bluetooth LE first (ciphertext up to 1,024 bytes), the encrypted relay as failsafe after a short grace window, then LoRa when connected. Calls, file tickets, group changes, welcomes and commits remain immediate; Top Secret stays Tor-only and never uses nearby or LoRa; Internet only disables nearby and LoRa. Google Play builds do not include carrying; they default to Internet first and hide the Nearby first route.
- **512-byte payload padding.** OpenMLS private messages are padded into 512-byte blocks (wire-transparent to older receivers).
- **Rotating anonymous relay queues (SimpleX-style identifier rotation).** Direct-chat application envelopes and delivery receipts use daily-rotated queue ids and read tokens derived from the MLS exporter; the relay stores no handle on those rows and falls back to the handle-addressed mailbox when the relay or contact is older.
- **Friendly UI and LoRa routing clarity.** Warm palette, friendlier labels and copy, default Full Squirrel look for new installs, and a MeshCore versus Meshtastic routing guide.

Status: 0.5.8 (49) padding, rotating queues, friendlier UI and LoRa guidance are in the Google Play build (production and internal testing); nearby-first BLE carrying remains in the carry-enabled testing candidate; its physical two-phone field testing is planned and has not yet been run. The queue API is additive on the three-node relay (`server.py`; SHA-256 `e251ed0145f8d40c7a8b3eae9022fd4121c35f5daa1fd9e2f788a335543229d0`).

Verification: `scripts/verify-release-evidence.sh` (release-signed APK/AAB, clean provenance, unit/instrumentation/lint and first-run smoke), `tools/ss-devtools/check.py --runs 2 --production`, `tools/torrelay/verify_apk.py --mode play-internal`, `scripts/check_architecture.py --strict`, `scripts/check_e2ee_policy.py`.
