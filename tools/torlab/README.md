# Secret Squirrel 0.3.0 • two-phone Tor text lab

Target development/0.3.0 at b7fa71b. Work in a clean checkout. From its root, with the unpacked patch in the parent directory, run

```sh
git apply --check ../torlab-b7fa71b.patch
git apply ../torlab-b7fa71b.patch
```

The lab has a separate launcher and debug application ID ending in .mlsdev.torlab. Use synthetic data on dedicated test devices only. No production chat, vault, attachment, call, push or discovery integration. The other launcher in the development APK still has the original behaviour. Only the lab screen uses these routes. There is no background sync.

## Host checks

Use Python 3.12, OpenSSL and JDK 17. Run from the project root.

```sh
python3 -m venv ../ss-lab-env
. ../ss-lab-env/bin/activate
python -m pip install -r tools/torlab/requirements.txt
python -B tools/torlab/test/test_ci_tools.py
python -B tools/torlab/test/check.py
python -B tools/torlab/test/config.py
classes=$(mktemp -d)
javac -d "$classes" app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/*.java tools/torlab/test/Probe.java
java -cp "$classes" au.com.whiterabbit.secretsquirrels.mlsdev.Probe
(cd spike/openmls/relay && python -B -m unittest -q test_relay)
```

## Dedicated gateway

Use a private lab server with the same Python environment. Set up a dedicated Android-trusted TLS certificate and full chain for your own DNS hostname. Keep the private key on the server. Use four separate credentials: one Tor token and one direct token per phone. Generate them once, outside the project, and deliver each privately to its intended tester. All four must be distinct 64-hex values; the gateway refuses shared or equal tokens and requires a distinct transport epoch for each route. Use a new epoch set and new tokens for each fresh pair. The APK's messaging identity epoch (`--epoch`) is independent of the Tor/direct transport epochs. Keep the Tor/direct gateway epochs matching the APK's `TOR_EPOCH`/`DIRECT_EPOCH`.

```sh
umask 077
mkdir -m 700 ../ss-pair-101
for name in tor-a tor-b direct-a direct-b; do
  openssl rand -hex 32 > "../ss-pair-101/$name"
done
python tools/torlab/gateway.py --tor-epoch 303 --direct-epoch 404 --ttl 3600 \
  --cert /private/fullchain.pem --key /private/key.pem \
  --token-a ../ss-pair-101/tor-a --token-b ../ss-pair-101/tor-b \
  --direct-token-a ../ss-pair-101/direct-a --direct-token-b ../ss-pair-101/direct-b \
  --db ../ss-pair-101/mail
```

For a reproducible dedicated deployment (systemd unit, token bootstrap script and hardening checklist), use `tools/torlab/deploy/README.md`. Configure the server's Tor service using tools/torlab/torrc.example. The onion service maps port 443 to loopback port 9443. The gateway imports the existing Store directly. Tor and direct each use their own route-scoped Store and transport epoch; a request must carry the matching `X-Lab-Route`, `X-Lab-Role` and `Authorization` headers. Leave the original HTTP relay stopped. For an optional direct test only, provide restricted TCP passthrough from the same certificate hostname on 443 to this gateway. Disable access logging. Avoid public exposure of this lab service. No rate limits or production abuse controls are supplied.

The database records lab roles, timing, fingerprints, key packages and opaque envelopes. TTL cleanup occurs during requests. Acknowledged entries remain until expiry for deduplication. TTL does not erase backups or SQLite remnants. Direct connections can expose IP and correlate activity across routes. Tor also uses the internet. The client relies on the local SOCKS provider and cannot attest which app owns the port. Infrastructure logs, keyboard, clipboard and OS behaviour are outside the gateway log test.

## Metadata isolation and its limits

- Tor and direct use separate transport credentials (four tokens), separate transport epochs, a route header, route-scoped gateway mailboxes and separate connection pools. `Wire` creates and destroys a fresh OkHttp client, connection pool, dispatcher and DNS/SOCKS stack for every request; there are no shared cookies, caches, redirects, retries or persistent network identifiers between routes.
- Direct WSS requires an explicit per-session warning and confirmation, clears any previous token and requires the direct token. Leaving the screen resets consent and clears credentials. A Tor-queued envelope blocks direct retry; there is no automatic route switching or fallback.
- The verified messaging identity (MLS state, fingerprint and safety number) is kept independently of transport credentials and transport epochs. The identity epoch is separate from the Tor/direct transport epochs.
- **Limitation:** separate credentials alone cannot guarantee unlinkability. If both routes expose the same mailbox, the same public MLS identity/fingerprint, the same group/ciphertexts, or recognisable message sizes/timing/connection patterns, an observer or relay can still correlate them. Route-scoped lab stores and separate credentials reduce accidental reuse; they do not make Tor/direct activity anonymous or unlinkable. Stronger unlinkability would require separate identities/mailboxes and gateway infrastructure per route, padding/traffic-shape defences and operational separation, none of which this lab claims. Direct WSS reveals device IP to the relay and network observers.

## Android build

Use the existing OpenMLS SDK, NDK and Rust setup. Transfer only the onion hostname file, public certificate and a second public certificate with a different backup key to the build machine. Replace relay.example with the actual certificate hostname. The onion address, pins, hostname and transport epochs can be extracted from the lab APK. Credentials are entered at runtime. The generator refuses to overwrite .torlab-local/LabConfig.kt. Move that file aside before reconfiguring.

```sh
bash gradlew :app:assembleDebug
python tools/torlab/configure.py --host relay.example --onion-file ../hostname \
  --cert ../leaf.pem --backup-cert ../backup.pem --socks 9050 \
  --epoch 101 --tor-epoch 303 --direct-epoch 404
bash spike/openmls/scripts/build-android.sh
git diff --exit-code -- spike/openmls/rust/Cargo.lock
bash gradlew -PssMlsSpike=true -PssTorLab=true :app:assembleDebug :app:lintDebug
bash gradlew -PssMlsSpike=true -PssTorLab=true :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevCrashRecoveryInstrumentedTest,au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevJournalResilienceInstrumentedTest,au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevDeliveryGuaranteeInstrumentedTest,au.com.whiterabbit.secretsquirrels.mlsdev.TorRouteInstrumentedTest,au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevStoreInstrumentedTest,au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevOutboxInboxInstrumentedTest
```

Check the default APK before the lab build overwrites the output. Verify no lab activity, endpoints or MLS binaries there (including the release APK via `tools/torlab/test/verify_apk.py`). Verify lab arm64-v8a and x86_64 libraries including 16 KB alignment. Run the existing MLS instrumentation suite too.

## Stage timing and capacity measurement

Lab builds log structured `SS_LATENCY` records to logcat (tag `SS_LATENCY`); records contain
only numeric timings and fixed route/op labels, never message content, credentials or
envelope ids. The gateway also returns `processing_ms` in each accepted response.

- `local_encrypt_persist` — sender MLS encryption plus outbox/journal persistence.
- `tor_connect` — local SOCKS connect and onion stream establishment (`OnionSockets`).
- `tls_websocket` — TLS handshake and WebSocket upgrade after the Tor stream opens.
- `gateway_processing` — gateway server time for the accepted request (from `processing_ms`).
- `gateway_roundtrip` — client send to response received (gateway plus return path).
- `recipient_decrypt_persist` — receiver MLS decrypt plus durable ledger commit (including receipt queueing).
- `recipient_retrieval_decrypt_total` — inbox request through decrypt/persist.
- `receipt_flush_total` / `receipt_return_fetch` — delivery receipt send and receipt fetch.
- `local_ack_persist` / `ack_requests_total` / `flush_total` — local acknowledgement and flush timings.
- `ws_open_total` / `wire_total` / `op_total` — totals for orientation.

Clear logcat before a measurement run, then capture both devices and summarise:

```sh
adb -s emulator-5554 logcat -c
adb -s emulator-5554 logcat -d -v brief -s SS_LATENCY:I > a.log
adb -s emulator-5556 logcat -d -v brief -s SS_LATENCY:I > b.log
python3 tools/torlab/test/latency_report.py a.log b.log --out latencies.json
```

`latency_report.py` outputs count, min, mean, p50, p95 and max by stage and by
phase/stage/op/route/role. Percentiles are nearest-rank. Use the same capture on physical
devices for Milestone 7E; emulator measurements are a baseline only.

## Experimental persistent transport (Milestone 7E.1)

On the separate `experiment/7e1-persistent-tor` branch, `PersistentWire` reuses one
WebSocket per active `(route, role, identity scope, token hash)` session instead of
creating a fresh client and connection for every request. The gateway accepts multiple
sequential request/response frames on one WebSocket while remaining compatible with
single-request clients. `TextLab` uses `PersistentWire` on this branch; the original
per-request `Wire` is retained for A/B comparison.

Required guards implemented in the experiment:

- **Separate pools:** Tor and Direct use distinct connection maps and require distinct
  session keys (route, role, identity scope, hashed token).
- **No cross-identity/route reuse:** a session key is bound to the role, identity epoch and
  token hash; using a different identity in the same route closes the old connection.
- **Route changes close immediately:** `TextLab.reset()` calls `wire.cancel()` on route
  change/background; a stale `Route.Ticket` in `call` closes both pools and fails closed.
- **Revalidate pins on reconnect:** every connection open builds a fresh OkHttp client and
  `CertificatePinner` with the host's primary and backup SPKI pins; connections are never
  pooled across reconnects.
- **Direct consent and fail-closed:** Direct WSS still requires the explicit per-session
  dialog/ticket; failures close the connection and throw without automatic retry or
  route fallback.
- **Bounded lifetime:** idle connections close after 30 s (`reason=idle_timeout`) and no
  connection is reused beyond 5 minutes (`reason=max_age`) via `PersistentTransportPolicy`.
  Instrumentation probes may override the idle timeout in-process for comparison; the lab
  UI default remains 30 s. The gateway WebSocket server idle timeout is configurable with
  `--ws-idle-timeout` (default 60 s); for client idle timeouts of 60 s or more, the server
  timeout must be set above the client timeout or the server closes first with
  `peer_closing`.

**Correlation risk:** keeping a connection open links multiple operations in time and
volume to one Tor circuit (and, for Direct, to the device IP), giving the gateway/guard
more opportunity to correlate a session than the fresh-connection baseline. The guards
above reduce accidental reuse but do not claim unlinkability. Persistent transport stays
experimental pending physical-device verification and review.

Manual A/B benchmark (requires connected Orbot, app/test APKs installed, and a 64-hex
token written to the app's `files/bench-token`):

```sh
adb -s emulator-5554 shell am instrument -w -r \
  -e class au.com.whiterabbit.secretsquirrels.mlsdev.PersistentTransportBenchmarkInstrumentedTest \
  -e role A -e iterations 50 \
  au.com.whiterabbit.secretsquirrels.mlsdev.torlab.test/androidx.test.runner.AndroidJUnitRunner
# role B on the second device, then:
adb -s emulator-5554 logcat -d -v brief -s SS_BENCHMARK:I > a.log
adb -s emulator-5556 logcat -d -v brief -s SS_BENCHMARK:I > b.log
python3 tools/torlab/test/benchmark_report.py a.log b.log --out benchmark.json
```

Two devices each running 50 iterations produce 100 message and 100 receipt samples per
configuration (fresh vs persistent). The benchmark uses synthetic application envelopes
and encoded receipt frames over the real Tor/gateway path; local MLS crypto is measured
separately in the stage-timing baseline. Each operation is attempted at most twice on the
same route after a transport failure; retries are logged and included in elapsed time,
while gateway envelope ids keep retries idempotent.

Additional manual follow-up probes (not in the normal CI class list; all require a
connected Orbot and token files in the app's private `files/` directory):

- `PersistentPinProbeInstrumentedTest` (`SS_PINPROBE`): `mode=open|reconnect`, optional
  `pauseMs`/`expectSecondOk`; uses `files/bench-token`. Pair with pin-variant APKs and
  gateway cert swaps for rejection/rotation/reconnect-pin-revalidation evidence.
- `PersistentLifecycleInstrumentedTest` (`SS_LIFECYCLE`): `mode=idle` with `label`, `idleMs`
  and `pauseMs` verifies retained vs expired connections via `PersistentWire`; `mode=age`
  with `durationMs`/`intervalMs` sustains traffic past the 5-minute max lifetime and
  verifies the bounded reopen. Uses `files/bench-token`.
- `PersistentRouteIsolationInstrumentedTest` (`SS_ISOLATION`): uses `persist-token-tor` and
  `persist-token-direct`; requires the temporary direct-WSS lab harness and Orbot. Verifies
  cross-route token rejection, simultaneous separate TOR/DIRECT pools, reuse in both, and
  stale-route ticket closure of both pools.
- `MlsBidirectional100InstrumentedTest` (`SS_MLS100`): uses `persist-token-a` and
  `persist-token-b`; `count` defaults to 100. Runs two independent MLS identities in one
  app process through the real Tor gateway, exchanges `count` messages each way with
  automatic encrypted delivery receipts, ACKs every accepted envelope after the durable
  `drainInbox` commit, verifies all delivery states and asserts both mailboxes are empty.
  Rotate lab mailboxes afterwards.

## Privacy indicator (Milestone 7E.2)

The lab UI has a permanently visible privacy header above the conversation, backed by
`PrivacyState` (pure Java state machine) and `PrivacyIndicator` (lab-only Android view).
It explains **how the last relay request travelled**, separately from the **message
delivery** section below it, which shows local per-message states (`○ queued`,
`◐ relay accepted`, `● delivered`, `✓ read`) from the encrypted ledger.

Indicator states (colours are set in `PrivacyIndicator`):

| State | Meaning |
|---|---|
| `● Reached via Orbot` (green) | Recent authenticated reply through the local Orbot SOCKS port; the app cannot attest which app owns that port |
| `▲ Direct · relay can see your IP` (amber) | Direct is selected. Stays up until Tor is selected, including while connecting, idle or after a failure; the text after it shows the last request's state |
| `! Security verification failed` (red) | Typed certificate/peer verification failure in the cause chain; sticky until success or reset |
| `… Connecting` (blue) | A request is establishing/awaiting verification; selecting a route alone never turns green |
| `○ Offline · waiting for connectivity` (grey) | Initial/no connectivity or connection/timeout failure |
| `? Unconfirmed · previous verification expired` (grey) | Tor verification expired after 15 s (or an unknown/unconfirmed result) |

Protection rules:

- **15 s expiry:** Reached via Orbot turns into Unconfirmed automatically. The direct IP warning
  never expires, because an idle connection can outlive 15 s. The header
  polls only local state every 500 ms and adds no network requests or telemetry.
- **Direct IP warning:** while direct is selected the amber warning remains through
  expiry, failed attempts and token edits; only selecting Tor (route change/background)
  clears it. A typed security failure stays red and appends `direct, relay can see your IP`.
- **Direct cancellation race:** direct sockets use a gated factory that re-checks the
  connection's closed state under the lifecycle lock immediately before TCP connect;
  `open` checks closed and the route ticket before creating the WebSocket, `onOpen`
  re-checks closed under the same lock, and `failConnection` atomically captures the
  socket/client before cancelling outside the lock. Pool iterators are copied with
  `ArrayList(...)` to avoid a concurrent-close crash.
- **Stale responses:** `PrivacyIndicator.Scope` captured on the main thread before worker
  dispatch; `PrivacyState.reset()` advances generation and request ids, so results after
  HOME, role/credential changes or route resets are ignored.
- **Session/credential changes:** `TextLab.reset()` clears on route/role/background;
  `privacyBar.pause()` clears on pause; a `TextWatcher` clears last verification on token
  edits while retaining the direct-selected IP warning.
- **Typed failures only:** red requires a typed `SSLPeerUnverifiedException` or
  `CertificateException` in the cause chain (`PersistentWire` preserves sanitised typed
  failures with fixed messages; no error text or credentials are displayed). Timeouts and
  connect/no-route failures map to Offline; other failures to Unconfirmed.
- **No extra traffic:** only existing `wire.call` requests are wrapped by `Scope.observe`;
  the header itself never calls the network or writes telemetry/logs.
- Tap the header for an accessible details dialog (content description and focusable
  header); the lab activity keeps `FLAG_SECURE`, so device screenshots are intentionally
  black and layout verification uses UI hierarchy + instrumentation view assertions.

Host regression: `tools/torlab/test/PrivacyStateTest.java` is compiled and run by
`test_ci_tools.py` (expiry, stale scopes/replies, overlapping requests, failure
classification, sticky security state). `PrivacyIndicatorInstrumentedTest` verifies the
pinned header structure, initial Offline text/colour, background colour and accessibility
in the lab emulator suite.

## Offline Connectivity 0.2 (Milestone 7E.3 experimental branch)

On `experiment/7e3-offline-connectivity` (separate from the frozen 7E.2 physical-testing
baseline `e458ecb`), the Offline Connectivity 0.2 policy/queue core lives in the lab-only
source set at
`app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/offline/OfflineConnectivity.java`
with the lab Android snapshot adapter in `OfflineSnapshotStore.kt`. It is **not wired
into the UI, discovery, authentication, MLS or any radio**; the core defaults to
`Mode.OFF`, `OfflineSettings.kt.example` remains outside compilation, and no settings mode
is exposed yet. Production APK verification explicitly asserts the offline package is
absent from default APKs and present in the lab APK.

v0.2 fixes the confirmed v0.1 consent-widening defect: every packet persists its
originating consent; snapshot format v2 is versioned and v1 is rejected; restoration never
widens consent; `renewForCarry` requires explicit approval; courier cargo cleanup follows
verified delivery (`retireVerified`); and `OfflineSnapshotStore` provides Android
Keystore AES-256-GCM authenticated, encrypted, AtomicFile snapshot storage.

Host simulation and independent verifier (separate CI step):

```sh
sh tools/torlab/offline/run.sh
```

Runs 334 policy/snapshot assertions including all nine origin/target mode transitions
across restarts, plus 9,000 synthetic delivery scenarios (seed 731) and `verify.py`,
reproducing the v0.1 outcomes/transfer counts (1,596→1,287, 8,024→3,303, 24,471→3,614).
`OfflineConnectivityInstrumentedTest` and `OfflineSnapshotStoreInstrumentedTest`
re-verify default-off consent gating, no-widening restore, explicit renewal and encrypted
atomic storage on Android. See `tools/torlab/offline/README.md` for the full integration
contract and remaining controller/radio/MLS requirements.

**Communication modes and transport policy (ADR-0002):** the four modes — Standard,
Secret, Top Secret (Tor onion service) and Offline Connectivity — and their consent,
conversation pinning, delivery-state, background-delivery and bounded-storage rules are
recorded in `docs/adr/0002-communication-modes-and-offline-connectivity.md`. The pure
Java policy/state machine is
`app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/TransportModeStateMachine.java`
with host regression `tools/torlab/test/TransportModeStateMachineTest.java` run by
`test_ci_tools.py`. It preserves MLS E2EE across every mode, requires explicit consent
and a new session epoch to change a conversation's mode, never automatically transitions
a Tor-only conversation into proximity delivery, uses the v0.2 offline consent-safe
queue, and keeps physical radio implementation experimental and disabled by default.

**Compact transport sizing and Emergency Comms design (ADR-0003):** recorded in
`docs/adr/0003-transport-adapters-and-compact-message-profiles.md`. The 4,096-byte
sealed MLS envelope cap and existing 64-byte MLS padding are retained; profiles are
measured against actual serialised envelopes (padding 64: 16/32 B plaintext -> 190 B
envelope, 16 B + 41-byte modelled header -> 231 B, only 2 B below the 233-byte Meshtastic
data ceiling; 64 B -> 254 B; receipts are 70-byte frames -> 254 B envelope -> 295 B
framed, so they do not fit a single 233-byte packet). `CompactTrial.java` is lab-only and
size-only; no radio, fragmentation or wire protocol.

The supplied host harness runs against the repository's current v0.2 core:

```sh
CORE_SOURCE=app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/offline/OfflineConnectivity.java \
  sh tools/torlab/compact/run.sh > /tmp/compact.csv
diff -u tools/torlab/compact/results.csv /tmp/compact.csv
```

It passes 16,421 checks including all 4,096 synthetic envelope lengths. The OpenMLS
padding/receipt/framing matrix (`spike/openmls/rust/src/bin/ss_mls_matrix.rs`) generates
`tools/torlab/compact/openmls-padding-matrix.csv` (padding 0/16/32/64/128, group sizes
2/5/10, binary and Base64, actual data and delivery/read receipt messages plus dynamic
4 KiB boundary discovery); CI regenerates and diffs it. A focused 16-assertion snapshot
consent-widening regression and a dedicated Android instrumentation test confirm
v0.1's no-widen fix. Emergency Comms is designed as two separate functions (private MLS
vs explicit public plaintext broadcast), disabled by default, with no automatic
downgrade, public broadcasting, fragmentation or radio transmission at this milestone.

**Constrained transport readiness (Milestone 7E.5, ADR-0004; corrective verification):**
recorded in `docs/adr/0004-constrained-transport-readiness.md`. The existing 70-byte
receipt frame (5-byte magic/version + 1-byte type + 64-byte ASCII hex id) becomes a
254-byte MLS envelope and 292-byte complete frame at padding 64, exceeding 233 bytes. The
lab-only `CompactReceipt` model retains the **full 256-bit identifier in 34 bytes** (magic
+ version/type + 32-byte binary id), encrypted/authenticated by MLS as usual, giving a
190-byte envelope and 228-byte complete frame (fits 230/233, not 180/200/220). A test-only
18-byte truncated-identifier trial measured the identical 190/211/228 bytes, proving
truncation saved nothing; it remains only as a matrix comparison row. Complete framing is
17-byte outer routing hint + 21-byte authenticated metadata carried as MLS AAD + MLS
payload/receipt; the matrix measures actual OpenMLS AAD round trips and exact padding-64
boundaries (plaintext 1..45 -> 228 complete; 46 -> 292). Base64 of the 211-byte AAD
envelope is 284 bytes, so the complete Base64 frame is **301 bytes** (not the earlier
misreported 297); binary framing remains required. AAD metadata (version/kind, message id,
expiry) and the outer destination hint are integrity-protected but externally observable;
message ids/tokens must be fresh and never reused across transports, and Top Secret needs
separate anonymous route metadata. The state machine supports `PENDING_ACK`, pending return
receipts, exact-fit/one-byte overflow, unknown capacity as unavailable, interrupted sends,
expiry/consent revocation, and delayed receipt reconciliation only over explicitly
authorised routes (Top Secret receipts remain Tor-only). Emergency Comms has separate
synthetic sizing for private MLS messages and public plaintext alerts; public broadcasting
remains disabled and no automatic downgrade exists.

```sh
cargo run --locked --manifest-path spike/openmls/rust/Cargo.toml \
  --bin ss_mls_7e5_matrix -- tools/torlab/compact/openmls-7e5-matrix.csv
```

Host tests: `ConstrainedTransportTest` (91 assertions), `EmergencyCommsTest` (49) and
`ConstrainedDeliveryTest` (115), run by `test_ci_tools.py`. `verify_apk.py` checks
`has_readiness_dex` for CompactReceipt/ConstrainedTransport/EmergencyComms so production
APKs exclude them and the lab APK includes them. No radio, fragmentation or public
broadcast is implemented.

**Assistance lab (Milestone 7E.6 + review corrections, ADR-0005):** integrated the
supplied `Secret-Squirrel-7E6-Assistance-Lab.zip` into the Tor lab debug source set only.
Launch it from TextLab's "Assistance lab (test only)…" action. The screen is an
unexported, `FLAG_SECURE`, foreground dry run: local TTS + on-device speech recognition
(API 31+, English, no cloud recogniser fallback), opt-in foreground possible-fall
detector, optional GPS with accuracy/age, four synthetic trusted-contact aliases,
independent fanout delivery states (`WAIT_ROUTE`/`DELIVERED`/`RESPONDING`) with separate
authorisation state (`ACTIVE`/`REVOKED`), need-a-lift flow with recipient-side Google
Maps URL, Keystore AES-GCM profile storage, and preview-only public plaintext alerts. No
live emergency dispatch, radio, monitoring service or automatic public fallback exists;
use synthetic contacts.

7E.6 review corrections are applied: `Fanout.revoke()` blocks future transmission
without overwriting historical delivery/responding outcomes; Python `EmergencyFlow` and
pickup `OFFER_HELP` reconcile with Android escalation behaviour; voice-recognition
failure keeps touch controls and an explicit **Get help now (skip remaining questions)**
button; approximate-location-only permission is tested independently; post-delivery
revocation and late receipt reconciliation are host-tested. The corrected wearable
budget drops the battery field and includes one application-type byte (38 + 1 app type +
1 HR + 1 SpO2 + 1 availability + 1 movement/impact + 2 reading age = 45 B); retention
policy is no routine GPS/historical health database/centralised health storage, volatile
heart-rate/movement only, raw accelerometer processed and discarded, observations
captured only on authorised activation.

Lab manifest adds `RECORD_AUDIO`, coarse/fine location, optional microphone/GPS
features, speech/TTS service queries and export-false `AssistLabActivity`; production
manifest and permissions remain unchanged. Host verification: supplied
`tools/torlab/assist/run.sh` passes **249 Java checks**, **41 Java/Python encodings**,
**17 pickup paths** and the **42-byte** public medical+location preview; new
`AssistSizingTest` passes **27 assertions**; `review_test.py` passes **59 Python
checks**; `test_ci_tools.py` runs **29 host tests**. Actual OpenMLS serialisation
(`ss_mls_assist_matrix`) measures 16/24/30/38-byte private payloads, the 34-byte
full-256-bit-ID receipt and the **45-byte complete wearable profile** at 190 base /
211 AAD / **228 complete** (fits 230/233 only; 46 -> 292).

**Wearable integration (Milestone 7E.7 hardware-independent core, ADR-0005):**
`app/src/torLab/java/.../mlsdev/wearable/Wearable.java` provides normalised wearable
observations, strict retention policy (`Wearable.retention`; no routine GPS, no raw
accelerometer retention, heart-rate/wearable movement volatile memory only, no
historical health database, no centralised health storage, emergency observations only
on authorised activation), stateless accelerometer sample processing, phone/wrist
corroboration that never suppresses distress, and the corrected 45-byte maximum packet
profile (application type `0x57` + existing 38-byte Assist payload + HR + SpO2 +
availability + movement/impact + 2-byte reading age; battery field dropped). Capture
requires authorised activation, PICKUP alerts are rejected, and decoding validates
length/application type/fields/payload. `tools/torlab/wearable/run.sh` passes **103
assertions**. No Health Connect, BLE, Connect IQ, Garmin or live sensor code is included.

**Working Alone (Milestone 7E.8 core, ADR-0006):**
`app/src/torLab/java/.../mlsdev/alone/WorkingAlone.java` implements pre-departure
registration (expected return + configurable grace 60–86400 s, up to 8 distinct
contacts), per-recipient copies with no other-contact list, independent recipient
acknowledgement/decline and recipient-side overdue timers evaluated locally without the
owner device or connectivity, authenticated owner cancellation, multi-recipient
coordination, and a local voice/touch welfare-check state machine (safe / needs help /
no response after 60 s / immediate help). There are no location fields, no routine
location tracking, no network calls and no continuous-connectivity dependency.
`tools/torlab/alone/run.sh` passes **83 assertions**. No UI, live MLS transport or
Android TTS/recogniser wiring is included yet.

**International Emergency Support (Milestone 7E.9 core, ADR-0007):**
`app/src/torLab/java/.../mlsdev/intl/InternationalEmergency.java` resolves local
emergency numbers from Android emergency database inputs, serving/SIM country,
activated GPS + offline country boundaries, bundled directory and explicit manual country
selection; border/roaming/conflicting-source cases stay ambiguous for manual resolution.
It rejects unsigned/rollback/tampered directory updates using a host-pinned ECDSA
verifier, presents all nine connectivity options immediately (local call first, native
satellite SOS separate from terrestrial 112, contacts/relay/LoRa/satellite accessory/
offline request/coordinates/overdue welfare), never waits for GPS or own delivery before
showing calling, and provides bilingual preferred/local-language phrases with
downloaded-pack override. No location database, live telephony/SMS/satellite integration
or network calls are included. `tools/torlab/intl/run.sh` passes **86 assertions**.

**Transparency (Milestone 7E.10, ADR-0008 / ADR-0009):** short plain-English
disclosures for Emergency assistance, Fall detection, Wearables, Working Alone, Offline
connectivity, Location, Public emergency and Satellite and LoRa live in
`mlsdev/transparency/Transparency.java` with accurate installed-build capability notes
(`LAB_DRY_RUN`, `CORE_ONLY`, `NOT_INCLUDED`). `TransparencyActivity` is an unexported
lab screen with per-feature Info and Enable controls: Info always shows the exact short
disclosure plus capability note; Enable requires the disclosure dialog and explicit
confirmation, persists only after confirmation, and not-included features stay disabled.
Assistance Lab shows disclosures when newly enabling location/fall/emergency assistance
and on emergency/public preview screens; TextLab and Assistance Lab expose
**Safety & privacy information** buttons. The project-wide rule
`Every user-visible safety or privacy claim must correspond to an implemented behaviour
and a verifiable test` is enforced by `scripts/check_safety_claims.py` against
`tools/torlab/transparency/claims.json` (behaviour files, test files and markers).
`tools/torlab/transparency/run.sh` passes **135 assertions**. ADR-0009 records the
simple-interface target and feature freeze for physical validation.

```sh
sh tools/torlab/assist/run.sh
python3 -B tools/torlab/assist/review_test.py
sh tools/torlab/wearable/run.sh
sh tools/torlab/alone/run.sh
sh tools/torlab/intl/run.sh
sh tools/torlab/transparency/run.sh
python3 -B scripts/check_safety_claims.py
cargo run --locked --manifest-path spike/openmls/rust/Cargo.toml \
  --bin ss_mls_assist_matrix -- tools/torlab/assist/openmls-assist-matrix.csv
```

```sh
# compiled host sizing contract
classes=$(mktemp -d)
javac -d "$classes" app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/{Assist,Pickup,PublicTest}.java tools/torlab/assist/AssistSizingTest.java
java -cp "$classes" au.com.whiterabbit.secretsquirrels.mlsdev.assist.AssistSizingTest
```

`verify_apk.py` additionally requires `has_assist_dex`, manifest
`AssistLabActivity` and the two location permissions in the lab APK, requires
`has_wearable_dex` for the 7E.7 wearable core, `has_alone_dex` for the 7E.8 Working
Alone core, `has_intl_dex` for the 7E.9 international emergency core and
`has_transparency_dex` plus unexported `TransparencyActivity` for 7E.10, and rejects all
of them in default APKs.
Emulator API 34 `AssistLabInstrumentedTest` covers encrypted profile round-trip/clear,
dry-run launch, public preview, approximate-location-only permission and the TextLab
launch action. Review discrepancies, corrected 45-byte allocation and the 7E.7 wearable
design (Health Connect, BLE heart rate, Connect IQ watch prompt, Pulse/Gadgetbridge
AGPL gate) are in ADR-0005.

## Crash recovery, journal resilience and delivery states

`MlsDevMessaging` commits MLS state, outbox, inbox and the encrypted message ledger through an encrypted write-ahead journal (`MlsDevStateJournal`) before replacing the individual files; recovery replays the journal idempotently then clears it. `MlsDevCrashRecoveryInstrumentedTest` injects one crash per persistence boundary and requires 100 consecutive successful recovery cycles per scenario: before MLS state save, after MLS save before queue append, after queue append before transmission, after relay acceptance before local acknowledgement, after decryption before inbox update, and after remote acknowledgement.

`MlsDevJournalResilienceInstrumentedTest` additionally proves the recovery mechanism itself: interrupted replay (100 cycles), insufficient-storage failures at each commit write/clear boundary (120 cycles across six points), truncated/empty/bit-flipped/sealed-invalid journals fail closed without mutating files (20 cycles), missing/invalidated Keystore keys fail closed without creating a replacement key (20 cycles), identity deletion while recovery is pending does not resurrect messages (20 cycles, including interrupted wipe markers), and repeated process terminations during recovery complete exactly once (25 cycles x 4 termination points = 100 terminations).

`MlsDevDeliveryGuaranteeInstrumentedTest` covers the 6E delivery model. A successful application decrypt is persisted in the encrypted message ledger (`MlsDevMessageStore`: whole-file Keystore AES-GCM) and removed from the inbox in the same journal commit before `drainInbox()` returns, so the lab client cannot send the remote ACK until encrypted durable persistence exists. Inbound records are keyed by envelope id (`DELIVERED` until displayed/read; `READ` afterwards), so replay/duplicate delivery never creates a duplicate conversation entry, and received-but-undisplayed messages survive repeated process restarts and can be recovered via `pendingInbound()`. Outbound states advance `QUEUED` -> `RELAY_ACCEPTED` (relay id stored) -> `DELIVERED` -> `READ`; invalid transitions are rejected.

Encrypted receipts are implemented in `MlsDevReceipts` as authenticated binary control frames inside MLS application messages. Delivery receipts are automatic (default enabled) in the same durable-receive journal commit and are flushed by `TextLab Receive`, advancing the sender from RELAY_ACCEPTED to DELIVERED; receipt control frames never create conversation entries. Read receipts are optional and disabled by default (`readReceiptsEnabled=false`, TextLab checkbox unchecked); when enabled, display/read queues an encrypted read receipt sent on the next Receive/Retry, and a sender only advances to READ when it also has read receipts enabled. Receipt encryption failures are non-fatal: a decrypted message still commits DELIVERED and a displayed message still commits READ; only the receipt is not queued. Automatic receipts also consume the same five-message ratchet window, so keep both phones on Tor. `MlsDevReceiptsInstrumentedTest` covers these paths, including simulated receipt-encryption failure. Receipts inherit route affinity and ratchet/out-of-order limits; no durable production transcript or guaranteed delivery is claimed.

Mark-read timing: `TextLab Receive` no longer marks messages read; the activity calls `markPresentedRead()` only after the response is on screen. If the screen is left before display, the message remains DELIVERED and appears next time; a crash immediately after display may show it twice rather than lose it.

Ledger scalability: the whole-file ledger is a lab-only design. The emulator benchmark (`tools/torlab/test/run_ledger_benchmark.sh`) measured ~150 ms load / 177 ms rewrite at 1k, ~729 ms / 671 ms at 10k, ~2.87 s / 2.70 s at 50k and ~5.22 s / 14.66 s at 100k, peaking at the 192 MB heap limit and 7.42x storage amplification. Those "commit" figures are ledger load+save only; a real send has three journaled commits (queued, accepted, delivered) and each commit also writes a full journal snapshot, so the true per-send storage work is roughly 1.3 s at 1k and 5.4 s at 10k on the emulator before journal history duplication. Production integration must replace this with an encrypted database (for example SQLCipher with its key protected by Keystore; each message a small write) and benchmark the live monolithic vault too; see `docs/verification/2026-12-22-mark-read-receipts-ledger-benchmark.md`.

## Cross-route behaviour (6F)

**Architectural decision: strict route affinity with manual route switching.** Tor and direct WSS are separate mailbox namespaces with separate credentials, transport epochs and gateway stores. Both phones must use the same route to exchange messages; pairing key packages are also route-scoped. Alice on Tor and Bob on direct cannot see each other's envelopes and cannot pair or ACK across routes. Either/both must switch manually to the same route (fresh warning, direct token, route-bound queue). Messages sent on a route stay in that route's mailbox: they are retrieved when the recipient uses that route or expire under TTL; while the recipient is on the other route they remain queued/relay-accepted and can become undecryptable if newer group traffic on the active route advances the MLS ratchet beyond key retention. **For the first two-phone hardware test keep both phones on Tor; do not switch routes mid-conversation.** Retrieving mail on one route does not expose the other route's mailbox or envelope ids. Same MLS verified identity/group is preserved across route switches by design, so the linkability limitation above still applies; the gateway operator/infrastructure could correlate if both routes are operated together.

## First setup and Receive order

First setup writes a `<state>.setup-pending` marker before creating the Keystore key and removes it once the sealed state is on disk. If setup stops in between, the next open discards that unused key and starts again. A missing state file without the marker still fails closed.

Receive shows messages as soon as they are in the encrypted ledger, then sends relay ACKs and receipts. A message is marked READ only after it was on screen. If confirming fails, the text stays on screen and Receive can be repeated safely.

## Device acceptance

1. Use an emulator and S24 for persistence checks, then two consenting test phones. Start Orbot with a loopback SOCKS port matching the APK. Configure obfs4 or WebTunnel in the provider if supported and needed. Bridge selection is manual. No automatic network downgrade. For the first two-phone test keep **both phones on Tor** and do not switch routes mid-conversation.
2. Open Squirrel Text Lab on both. Leave A unchecked and tick B on the other phone. Enter each phone's Tor token. Check route. Compare both full fingerprints in person and enter the other phone's fingerprint. B publishes once, A pairs once, then B taps Receive to join.
3. Send short synthetic texts both ways. Tap Receive on the peer. Confirm relay acceptance and receipt separately. Queue a text offline, restart, verify the route and retry after reconnecting. A wrong token, hostname, pin or fingerprint must fail. Use a fresh epoch after a failed pairing if the one-time package was consumed.
4. With direct connectivity available, stop Orbot. Verify no DNS query for the relay host and no direct relay traffic from the lab using device network capture. Retry with a bridge. Test invalid primary and backup pins together. Never record real tokens or message contents in evidence.
5. Allow direct WSS explicitly and verify the warning, credential clearing and requirement for a direct token. A Tor queue head must still block direct retry. Tor tokens must be rejected on direct and direct tokens on Tor. Background the activity and verify consent and credentials clear. A direct item requires renewed direct consent. Retry processes the queue in order. Switching routes cannot retract bytes already sent.
6. Simulate lost responses, kill/restart, expired mail, duplicate sends and interrupted ACKs. Record outcomes before merging. MLS state, queue writes and remote ACKs are separate operations; the journal and encrypted message ledger remove the known outbound and inbound silent-loss windows and the client acknowledges only after encrypted durable persistence. Rejected messages remain unacknowledged until expiry; no durable production transcript or end-to-end delivery guarantee is claimed.
7. Stop the gateway, remove the test service, clear test app storage and retire credentials and test files. Keep production integration on hold pending identity wipe, vault integration and device evidence.
