# OpenMLS evaluation spike (Secret Squirrel 0.3.0)

Standalone evaluation of **OpenMLS 0.9.2 (MIT, RFC 9420 MLS)** as the messaging
protocol foundation for Secret Squirrel 0.3.0. This directory is not linked into
`app/build.gradle` and is not production code. No operational E2EE or Signal-parity
claim is made.

## Current status

| Gate | Status | Evidence |
|---|---|---|
| Library selection | Complete | ADR-0001 selects OpenMLS 0.9.2 (MIT) |
| Host protocol prototype | Complete for this slice | Rust crate: two-party group, Welcome join, bidirectional application messages, safety-number parity, tamper/replay/wrong-group/identity-mismatch rejection, provider-storage reload |
| Android arm64-v8a + x86_64 builds | Complete | `libss_mls.so` (UniFFI) and `ss_mls_probe` built for both ABIs; ELF64 AArch64 / x86-64; LOAD alignment `0x4000` (16 KB) |
| Android x86_64 runtime | Complete | Native probe PASS on API 34 emulator; UniFFI Kotlin bridge instrumentation test PASS on emulator |
| Android arm64 runtime | PASS on Galaxy S24 | Native ARM64 probe PASS 14/14 on Ian's S24 (`SM-S928B`, Android 17, arm64-v8a) — `evidence/android-arm64-s24-probe.json`; build/peers verified 16 KB alignment |
| Temporary relay and offline recovery | Prototype PASS on host | Two independent Rust peer processes through the temporary HTTP relay: encrypted exchange, offline queue, relay restart recovery, replay rejection, dedup, TTL expiry, plaintext-canary scan = 0 |
| Android device + host peer via relay | PASS on emulator + host and Galaxy S24 + host | Independent peers each talk HTTP to the relay via `adb reverse`: 21 checks including cold process restart, state restore, post-reboot bidirectional messages and replay rejection — `evidence/device-relay-emulator-host.json`, `evidence/device-relay-s24-host.json` (S24 `SM-S928B`, Android 17, arm64-v8a) |
| Persistent session recovery | PASS for process restart | `export_state`/`import_state` restores identity, signing key and MLS group; Rust test 6/6 plus emulator+host and S24+host cold-restart tests. Full device reboot test pending |
| Development-only app integration | PASS on emulator + Galaxy S24 | `-PssMlsSpike=true` builds a debug-only `au.com.whiterabbit.secretsquirrels.mlsdev` APK (production package untouched) with `libss_mls.so` + JNA for arm64-v8a/x86_64 (16 KB aligned). `MlsDevStore` seals exported state with Android Keystore AES-256-GCM (AAD bound to handle) via AtomicFile; instrumentation test passes emulator + S24 (`SM-S928B`, Android 17): group exchange, safety numbers, tamper and cross-handle AAD rejection, encrypted reload restores identity/group, post-reload bidirectional messages and replay rejection — `evidence/android-dev-app-integration.json`, `evidence/android-dev-app-mlsdev-*.xml`. Default build contains no dev native libs |
| Dev-only outbox/inbox + offline drain | PASS on API 34 emulator | `MlsDevMessaging`/`MlsDevQueueStore`/`MlsDevEnvelope` add Keystore-sealed outbox/inbox queues while `MlsDevStore` remains the only MLS state owner (production vault/UI untouched). Test: Welcome + 2 application messages queued offline, cold restart drains in order and restores identity/group/safety numbers, post-restart reply works, pre-restart replay rejected across a second restart, fresh message still decrypts, stale identity epoch refused before decryption, queue files leak no handle/canary/schema — `evidence/android-dev-app-outbox-inbox.json`, `evidence/android-dev-app-outbox-inbox-emulator-test.xml` |
| Two physical devices through the relay | On hold | Harness supports `--device-a <serial> --device-b <serial>`; holding for spouse permission before using the second S24 |
| Official RFC 9420 test vectors | PASS | OpenMLS v0.9.2 KAT suite: 13 + 2 tests pass against the pinned IETF `mls-implementations` vectors (commit `66e31c5`), all 16 vector SHA-256 values verified — `evidence/rfc9420-vectors.json` |
| Cross-implementation live interop | PASS on host (direct) | OpenMLS 0.9.2 <-> mls-rs 0.58.2 (RustCrypto 0.24.0): OpenMLS creates the group from an mls-rs KeyPackage, mls-rs joins the OpenMLS Welcome, bidirectional application messages and follow-up decrypt, replays rejected, plaintext canaries absent — 13/13 checks, `evidence/cross-impl-mls-rs.json`. IETF `mls-interop` gRPC harness and reverse group-creator role not yet run |
| 10,000-message protocol reliability (host) | PASS | 10,000/10,000 application messages alternating Alice/Bob decrypted and matched (0 failures), 10/10 sampled replay and 10/10 tamper attempts rejected, group state preserved; ~0.8–1.3 s (~8k–13k msg/s). Scope: host in-memory two-client protocol reliability; 10k through relay/two physical devices pending — `evidence/host-10k-reliability.json` |
| Licensing review | Complete for this spike | Release-owner approval 2026-12-22: MPL-2.0 accepted for `hpke-rs` + UniFFI families; JNA Apache-2.0 elected; full notices at [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md) (159 entries, 106 licence texts) and [`LICENSING.md`](LICENSING.md) |
| Production verification | Pending | Independent review and 0.3.0/0.3.1 reliability gates |

## Layout

```text
spike/openmls/
  rust/                    # crate ss_mls: OpenMLS adapter, UniFFI exports, tests, probe/peer binaries
  interop/mls-rs/          # host-only OpenMLS <-> mls-rs RFC 9420 interop test crate
  relay/                   # temporary zero-knowledge HTTP relay + unit tests
  scripts/                 # build, host checks, relay/device harness, RFC vectors, cross-impl interop
  android-harness/         # standalone Android Gradle project for the UniFFI bridge test
  evidence/                # machine-readable results from the runs recorded in this commit
  LICENSING.md             # dependency licence inventory and recorded decisions
  THIRD-PARTY-NOTICES.md   # generated full licence texts for dependencies + JNA
  bindings/                # generated Kotlin (gitignored; regenerated by build-android.sh)
  jniLibs/                 # built .so files (gitignored; regenerated by build-android.sh)
```

## Pinned components

- OpenMLS `=0.10.0`, `openmls_traits =0.7.0`, `openmls_rust_crypto =0.7.0`,
  `openmls_basic_credential =0.7.0`, `openmls_sqlite_storage =0.4.0`. These five, and `rusqlite`,
  must move together. The results above were recorded with 0.9.2.
- UniFFI `=0.33.0` (MPL-2.0 — licence review pending)
- JNA `5.19.1` in the Android harness (bindings code only)
- Host-only interop test: `mls-rs =0.58.2` + `mls-rs-crypto-rustcrypto =0.24.0`
  (test only, not shipped)
- Cipher suite: `MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519`

## Prerequisites

- Rust 1.91 or newer, with targets `aarch64-linux-android` and `x86_64-linux-android`
- Android SDK platform 36, build-tools 36, NDK r28 or newer (`ndk;28.2.13676358` tested)
- `cargo-ndk`, `clippy`, `rustfmt`
- Python 3.10+ (stdlib only) for the relay and harness scripts
- Git and network access for the pinned OpenMLS source and IETF vector download
- JDK 17+ and an API 29+ emulator or device for the Android harness

## Commands

Host-side checks (Rust tests, clippy, host probe, relay tests, two-process relay
spike and the 10,000-message reliability assessment):

```bash
export PATH="$HOME/.cargo/bin:$PATH"
spike/openmls/scripts/run_host_checks.sh

# or run only the 10k reliability assessment
spike/openmls/scripts/run_10k_reliability.sh
```

Run the official RFC 9420 test vectors through OpenMLS v0.9.2's KAT suite (verifies
the pinned IETF vector hashes and records evidence; first build takes a few minutes):

```bash
export PATH="$HOME/.cargo/bin:$PATH"
python3 spike/openmls/scripts/run_rfc9420_vectors.py \
  --evidence spike/openmls/evidence/rfc9420-vectors.json
```

Run the direct cross-implementation interoperability check (OpenMLS <-> mls-rs):

```bash
spike/openmls/scripts/run_cross_impl_interop.sh
```

Build Android artifacts and regenerate Kotlin bindings:

```bash
ANDROID_HOME=/path/to/android-sdk spike/openmls/scripts/build-android.sh
```

Build and test the **development-only** app integration (requires the artifacts
above; omitted unless `-PssMlsSpike=true`; uses a separate `.mlsdev` application id
so it can be installed beside production):

```bash
# debug-only APK with OpenMLS + JNA + Keystore-sealed MlsDevStore
ANDROID_HOME=/path/to/android-sdk ./gradlew -PssMlsSpike=true :app:assembleDebug

# instrumentation test on emulator or a selected device (S24 used with ANDROID_SERIAL)
ANDROID_HOME=/path/to/android-sdk ANDROID_SERIAL=<serial> \
  ./gradlew -PssMlsSpike=true :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevStoreInstrumentedTest

# offline outbox/inbox drain + cold restart + replay + identity-epoch revalidation test
ANDROID_HOME=/path/to/android-sdk ANDROID_SERIAL=<serial> \
  ./gradlew -PssMlsSpike=true :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevOutboxInboxInstrumentedTest
```

The default `./gradlew :app:assembleDebug` build remains unchanged and contains no
`libss_mls.so` or JNA libraries.

Run the ARM64 native probe on a connected physical phone:

```bash
spike/openmls/scripts/run_android_probe.sh arm64-v8a <adb-serial>
```

Run the two-peer relay + offline recovery + cold-restart harness. Any peer can be
`host` or an adb serial; two physical phones use both serials (the relay port is
exposed on each device with `adb reverse`):

```bash
# Emulator + host
python3 spike/openmls/scripts/run_device_relay_spike.py \
  --device-a emulator-5554 --device-b host \
  --evidence spike/openmls/evidence/device-relay-emulator-host.json

# Two physical phones once available
python3 spike/openmls/scripts/run_device_relay_spike.py \
  --device-a <serial-A> --device-b <serial-B> \
  --evidence spike/openmls/evidence/device-relay-two-phones.json
```

Run the UniFFI Kotlin bridge test on an emulator (uses the main repo's Gradle wrapper):

```bash
cd spike/openmls/android-harness
ANDROID_HOME=/path/to/android-sdk ../../../gradlew -p . :app:connectedDebugAndroidTest
```

## Security notes and limits

- The spike uses synthetic in-memory identities and a short-lived temporary relay.
- Application messages are MLS private messages; the spike rejects non-application
  content in `decrypt()` and bounds input sizes (256 KiB MLS message, 64 KiB plaintext).
- The relay is HTTP on localhost/LAN with no production authentication or TLS. It never
  logs request bodies or handles and scans for plaintext canaries, but it is **test
  infrastructure only**, not a production delivery service.
- OpenMLS storage in this spike is in-memory (`OpenMlsRustCrypto`) plus a plaintext
  **spike-only** state export (`export_state`/`import_state`) for cold-restart tests.
  The harness writes state files with mode 0600 and deletes them after the test; the
  blob contains private key material and must never be logged, transmitted or
  committed. Production persistence must wrap state in the encrypted vault /
  Android Keystore identity instead.
- The dependency licensing inventory is in [`LICENSING.md`](LICENSING.md); final
  owner/legal approval is still pending.
- The safety-number derivation mirrors the existing Kotlin `SafetyNumbers` algorithm so
  the 60-digit user-facing scheme stays unchanged. Production must bind the OpenMLS
  signing key to the existing Keystore identity fingerprint.
- No post-quantum protection is claimed; PQ ciphersuites remain draft and disabled.
- No custom ratchet, key agreement, framing or cryptographic primitives are implemented
  here; protocol operations come from OpenMLS and the RustCrypto provider.
