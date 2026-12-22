# OpenMLS evaluation spike — verification record (2026-12-22)

**Date:** 2026-12-22  
**Branch:** `development/0.3.0`  
**Code commits:** `955bc35`, `82c2c70`, `993c8e8`, `dd37630`, `5ff2035`, `6a005fe`, `0b68915`, `807a9ec`, `4b019ab`, `e68afdd`, `a1a43c9`, `5b7ad9d`, `20dffc0`, `6e2e337`, `e87f443`, `0c7215e`, `06d2cc0`, `1c811e5`, `0a7f9f7`, `dd8d3f1` (base `18e7f66`, `8117818`, `4475dc7`)  
**Scope:** OpenMLS 0.9.2 evaluation for Secret Squirrel 0.3.0. This is a standalone
spike under `spike/openmls/`; it is not linked into `app/build.gradle` and does not
establish operational E2EE or Signal parity.

## What was built

- Rust crate `ss_mls` pinned to OpenMLS `=0.9.2`, `openmls_traits =0.6.0`,
  `openmls_rust_crypto =0.6.0`, `openmls_basic_credential =0.6.0`,
  `openmls_memory_storage =0.6.0`, plus UniFFI `=0.33.0`.
- Cipher suite: `MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519`.
- Thin UniFFI object boundary (`MlsFfiClient`) exposing KeyPackage generation, group
  creation from a peer KeyPackage, Welcome join with sender identity verification,
  encrypt/decrypt, snapshots and safety numbers. Keys and group state stay in Rust.
- Identity binding check: a KeyPackage and a Welcome sender must match the expected
  handle and 64-hex SHA-256 fingerprint. The 60-digit safety-number derivation mirrors
  the existing Kotlin `SafetyNumbers` algorithm.
- Temporary Python-stdlib relay (`spike/openmls/relay/relay.py`) storing only opaque
  MLS wire bytes with TTL, one-time KeyPackage consumption, idempotent acknowledgements
  and deterministic envelope deduplication. No access logging of bodies or handles.
- Android builds for `arm64-v8a` and `x86_64` (`libss_mls.so`), native probe and peer
  binaries, generated Kotlin bindings and a standalone Android harness project.
- `ss_mls_peer` can make its own relay HTTP requests and export/import client state, so
  the same binary runs on host, emulator or phone. `run_device_relay_spike.py` drives
  one peer per device over `adb shell` with the relay port exposed via `adb reverse`.
- Spike-only plaintext state export/import (`export_state`/`import_state`, files written
  mode 0600 and deleted after the test) for cold-restart recovery tests; production must
  use the encrypted vault/Keystore instead.

## Results

| Check | Result | Evidence |
|---|---|---|
| `cargo fmt --check`, `cargo clippy --all-targets -- -D warnings`, `cargo test` | PASS — 6 integration tests (group establishment, bidirectional encryption, tamper/replay/wrong-group rejection, identity mismatch rejection, provider-storage reload, cold-restart state export/import recovery, safety-number determinism) | `spike/openmls/rust/tests/mls_roundtrip.rs` |
| Host native probe | PASS — 14/14 checks | `spike/openmls/evidence/host-probe.json` |
| Temporary relay unit tests | PASS — 4/4 (one-time KeyPackage, envelope ack/dedup, TTL expiry, validation) | `spike/openmls/relay/test_relay.py` |
| Two-process relay/offline-recovery spike | PASS — 15/15 checks, including queued envelopes surviving a relay restart, in-order recovery, ack drain, replay rejection, duplicate idempotency, TTL expiry and plaintext canary absent from relay DB/logs | `spike/openmls/evidence/relay-spike-host.json` |
| Android emulator + host independent peers via relay | PASS — 21/21 checks; each peer makes its own HTTP requests (emulator via `adb reverse`), offline queue survives relay restart, both peer processes are terminated and cold-restarted from saved state, identities/groups restored, post-reboot bidirectional messages decrypt and replay is rejected | `spike/openmls/evidence/device-relay-emulator-host.json` |
| Galaxy S24 + host independent peers via relay | PASS — 21/21 checks on physical S24 (`SM-S928B`, Android 17, arm64-v8a) via wireless ADB + `adb reverse` and host peer: same offline queue/relay restart/cold-restart/post-restart/replay checks all pass; peer binary SHA-256 `99a029f1...` | `spike/openmls/evidence/device-relay-s24-host.json` |
| Official RFC 9420 test vectors | PASS — OpenMLS v0.9.2 KAT suite 15/15 (13 `read_test_vectors` + 2 `test_read_vectors`, covering messages, welcome, passive client, key schedule, PSK secret, transcript hashes, tree math/operations/validation/TreeKEM, secret tree, message protection, crypto basics, deserialization and encryption) against pinned IETF `mls-implementations` commit `66e31c5`; all 16 vector SHA-256 values verified | `spike/openmls/evidence/rfc9420-vectors.json` |
| Direct cross-implementation interop (OpenMLS <-> mls-rs) | PASS — 13/13 checks; OpenMLS 0.9.2 accepts an mls-rs 0.58.2 (RustCrypto 0.24.0) KeyPackage, mls-rs joins the OpenMLS Welcome, group IDs match, bidirectional application messages and follow-up decrypt, replays are rejected by both sides, ciphertexts contain no plaintext canary, and OpenMLS snapshot has both members. Test-only host crate, not shipped; IETF `mls-interop` gRPC harness and reverse creator role not yet run | `spike/openmls/interop/mls-rs/`, `spike/openmls/evidence/cross-impl-mls-rs.json` |
| 10,000-message protocol reliability (host) | PASS — 10,000/10,000 application messages alternating Alice/Bob sent, decrypted and byte-matched with 0 failures; 10/10 sampled replay and 10/10 tampered messages rejected; group ID/epoch/members preserved; 64–512 byte payloads; ~0.8–1.3 s (~8k–13k msg/s). Scope: in-memory two-client host protocol reliability; 10k sustained relay/two-device delivery still pending | `spike/openmls/rust/src/bin/ss_mls_stress.rs`, `spike/openmls/scripts/run_10k_reliability.sh`, `spike/openmls/evidence/host-10k-reliability.json` |
| Android ABI build — `arm64-v8a` and `x86_64` | PASS — ELF64 AArch64 and x86-64; LOAD alignment `0x4000` (16 KB) on both `.so` and probe binaries | `spike/openmls/scripts/build-android.sh` output |
| Android x86_64 native probe (API 34 emulator) | PASS — 14/14 checks | `spike/openmls/evidence/android-x86_64-probe.json` |
| Android arm64 native probe — Galaxy S24 | PASS — 14/14 checks on physical `SM-S928B` (Android 17, arm64-v8a), probe binary SHA-256 `60ff11f9...` | `spike/openmls/evidence/android-arm64-s24-probe.json` |
| UniFFI Kotlin bridge instrumentation test (API 34 emulator) | PASS — 1/1; `SS_MLS_BRIDGE_PASS ... mls=0.9.2` in logcat | `spike/openmls/evidence/android-x86_64-bridge-test.xml` |
| Development-only app build (`-PssMlsSpike=true`) | PASS — debug-only `au.com.whiterabbit.secretsquirrels.mlsdev` 0.2.8-mlsdev APK (25,745,690 bytes), ABIs arm64-v8a + x86_64, `libss_mls.so` + JNA `libjnidispatch.so`, zipalign 16 KB PASS; default build (`au.com.whiterabbit.secretsquirrels` 0.2.8) contains no dev native libs (verified after rebuild) | `app/build.gradle`, `spike/openmls/evidence/android-dev-app-integration.json` |
| Development-only app Keystore state test (emulator + Galaxy S24) | PASS — 1/1 on API 34 emulator and 1/1 on S24 (`SM-S928B`, Android 17). `MlsDevStore` seals exported MLS state with Android Keystore AES-256-GCM (AAD bound to handle) via AtomicFile; group exchange and safety numbers pass; tampered and cross-handle state rejected; encrypted reload restores identities/group; post-reload bidirectional messages pass and replay is rejected; disk contains no handle/schema/plaintext canary | `spike/openmls/evidence/android-dev-app-mlsdev-emulator-test.xml`, `android-dev-app-mlsdev-s24-test.xml`, `app/src/mlsSpike/`, `app/src/mlsSpikeAndroidTest/` |
| Dev-only outbox/inbox cold-restart test | PASS — 1/1 on API 34 emulator (`MlsDevOutboxInboxInstrumentedTest`, 0.833 s). Keystore-sealed outbox/inbox queues hold only wire envelopes while `MlsDevStore` remains the only MLS state owner. Welcome + 2 offline messages queued; cold restart drains in order and restores identity/group/safety numbers; post-restart reply works; pre-restart replay rejected across a second restart; fresh message afterwards decrypts; stale identity epoch rejected before decryption; queue files contain no handle/canary/schema | `app/src/mlsSpike/java/.../MlsDevMessaging.kt`, `MlsDevQueueStore.kt`, `MlsDevEnvelope.kt`, `spike/openmls/evidence/android-dev-app-outbox-inbox.json`, `evidence/android-dev-app-outbox-inbox-emulator-test.xml` |
| APK packaging of both ABIs and 16 KB alignment | PASS — `lib/arm64-v8a/libss_mls.so` and `lib/x86_64/libss_mls.so` present; `zipalign -c -P 16 -v 4` successful | Harness debug APK (build output; not committed) |
| Dependency licensing review | **Complete for spike** — release owner approved 2026-12-22: MPL-2.0 accepted for `hpke-rs` + UniFFI families, JNA Apache-2.0 elected; full notices generated (159 entries, 106 unique licence texts) | `spike/openmls/LICENSING.md`, `spike/openmls/THIRD-PARTY-NOTICES.md`, `spike/openmls/evidence/cargo-licenses.txt` |

Build artifacts at time of recording (not committed; regenerated by the build script):

- `arm64-v8a/libss_mls.so` SHA-256 `7f2b00d89b313c7bd8cd2d99c1bf4610838ab9895879db8c34cbabaf0c14d02b`
- `x86_64/libss_mls.so` SHA-256 `81bed1b472f68792f8946e68baf3275fe9abbbd4285f82348687606e93490f01`
- `arm64-v8a/ss_mls_probe` SHA-256 `334bd96609a29dca90a20c7c137d06d005c1f87cb520af4b130f149d9dbf51bd`
- `x86_64/ss_mls_probe` SHA-256 `55464b2f4bc450c14be5b9a836120783884ee053ae91936802a85a9d381e01a7`
- `arm64-v8a/ss_mls_peer` SHA-256 `e787a49b4f39178fd2febc0e403419d4d5ad3bac390456b1e3b52be871f90c6c`
- `x86_64/ss_mls_peer` SHA-256 `224e15bad3160290b2b3722eb5d7293eb75c70994f90cb88eb61f73ad8bc4bfa`
- Generated Kotlin `ss_mls.kt` SHA-256 `75b12a2388a82ad6aa0a0ec4acc168b960e6488cc2604f32f0e9c5808309b1f7`

## Remaining gates before dependency commit

- Licensing review is complete for the spike: release owner approved MPL-2.0 for
  `hpke-rs` + UniFFI and elected Apache-2.0 for JNA on 2026-12-22; full notices are in
  `spike/openmls/THIRD-PARTY-NOTICES.md`. Re-run the generator when app dependencies
  change and before any Play release.
- ARM64 physical runtime, S24+host relay, development-only app integration and the
  dev-only outbox/inbox cold-restart test pass (S24 `SM-S928B`, Android 17; queue test
  on API 34 emulator). Next development step: fold state sealing into the production
  vault/Keystore path with the design below; chat UI remains untouched until that
  fold and its deletion-wipe tests pass.
- Two physical Android phones through the temporary relay:
  `run_device_relay_spike.py --device-a <serial-A> --device-b <serial-B>`. On hold
  pending spouse permission for the second S24; S24+host and emulator+host already
  pass.
- Direct OpenMLS <-> mls-rs 0.58.2 host interoperability passes (13/13). The IETF
  `mls-interop` gRPC harness and the reverse group-creator role (mls-rs creates the
  group, OpenMLS joins) remain follow-ups before any broad cross-client interop claim;
  the official RFC 9420 vector corpus also passes through OpenMLS v0.9.2's KAT suite.
- 10,000-message reliability passes at the host protocol layer (10,000/10,000, 0
  failures). Sustained 10k delivery through the relay and between two physical devices
  remains pending as part of the 0.3.x reliability gate.
- Physical-device test matrix and independent security review before any production
  E2EE claim. Default and production release builds remain unchanged; OpenMLS/JNA code
  is only included when the development build is requested with `-PssMlsSpike=true`.

## Production vault fold — next design step (not yet implemented)

- **Placement:** keep MLS state in a **sibling sealed file** owned by the vault
  key hierarchy rather than inside the chat JSON envelope. Ratchet updates then avoid
  rewriting the whole vault JSON, a failed MLS write cannot corrupt chat data, and
  lock/unlock stays clean. The file is sealed with AES-256-GCM under the vault data
  key (or an MLS key wrapped by the same PIN/Keystore flow), not a separate ad-hoc
  alias.
- **Handle / identity epoch binding:** retain handle + persisted identity epoch as
  additional AAD. On handle reroll or identity deletion, advance the epoch and remove
  the old MLS state instead of trying to migrate it; queued envelopes bound to the
  old epoch fail closed.
- **Identity deletion:** extend `LocalWipe` / `DeletionCoordinator` to remove MLS
  state and dev queue files and verify they are absent alongside Keystore aliases;
  add an instrumentation test proving group keys/state are gone post-wipe.
- **Chat UI:** only after the vault fold, deletion wipe and epoch tests pass should
  the dev-only chat outbox/inbox call `MlsDevMessaging`/the vault-backed store.
  Production E2EE stays on hold until the full gate and independent review complete.

## Reproduce

```bash
export PATH="$HOME/.cargo/bin:$PATH"
spike/openmls/scripts/run_host_checks.sh

# official RFC 9420 vectors (pinned OpenMLS and IETF vector commits)
python3 spike/openmls/scripts/run_rfc9420_vectors.py \
  --evidence spike/openmls/evidence/rfc9420-vectors.json

# direct cross-implementation interop (OpenMLS <-> mls-rs, host only)
spike/openmls/scripts/run_cross_impl_interop.sh

# 10,000-message host reliability assessment (included in run_host_checks.sh)
spike/openmls/scripts/run_10k_reliability.sh

export ANDROID_HOME=/path/to/android-sdk
spike/openmls/scripts/build-android.sh
spike/openmls/scripts/run_android_probe.sh x86_64 <emulator-serial>
spike/openmls/scripts/run_android_probe.sh arm64-v8a <phone-serial>

# independent peers through the relay, including cold-restart state recovery
python3 spike/openmls/scripts/run_device_relay_spike.py \
  --device-a <emulator-or-phone-serial> --device-b <host-or-second-phone-serial> \
  --evidence spike/openmls/evidence/device-relay-emulator-host.json

# development-only app build (separate .mlsdev id; omitted from default/production builds)
./gradlew -PssMlsSpike=true :app:assembleDebug
ANDROID_SERIAL=<emulator-or-s24-serial> ./gradlew -PssMlsSpike=true :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevStoreInstrumentedTest
ANDROID_SERIAL=<emulator-serial> ./gradlew -PssMlsSpike=true :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevOutboxInboxInstrumentedTest
```

See `spike/openmls/README.md` for prerequisites and the Android harness command.
