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

Configure the server's Tor service using tools/torlab/torrc.example. The onion service maps port 443 to loopback port 9443. The gateway imports the existing Store directly. Tor and direct each use their own route-scoped Store and transport epoch; a request must carry the matching `X-Lab-Route`, `X-Lab-Role` and `Authorization` headers. Leave the original HTTP relay stopped. For an optional direct test only, provide restricted TCP passthrough from the same certificate hostname on 443 to this gateway. Disable access logging. Avoid public exposure of this lab service. No rate limits or production abuse controls are supplied.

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
  -Pandroid.testInstrumentationRunnerArguments.class=au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevCrashRecoveryInstrumentedTest,au.com.whiterabbit.secretsquirrels.mlsdev.TorRouteInstrumentedTest,au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevStoreInstrumentedTest,au.com.whiterabbit.secretsquirrels.mlsdev.MlsDevOutboxInboxInstrumentedTest
```

Check the default APK before the lab build overwrites the output. Verify no lab activity, endpoints or MLS binaries there (including the release APK via `tools/torlab/test/verify_apk.py`). Verify lab arm64-v8a and x86_64 libraries including 16 KB alignment. Run the existing MLS instrumentation suite too.

## Crash recovery

`MlsDevMessaging` commits MLS state plus queue snapshots through an encrypted write-ahead journal (`MlsDevStateJournal`) before replacing the individual state/outbox/inbox files; recovery replays the journal idempotently then clears it. `MlsDevCrashRecoveryInstrumentedTest` injects one crash per persistence boundary and requires 100 consecutive successful recovery cycles per scenario: before MLS state save, after MLS save before queue append, after queue append before transmission, after relay acceptance before local acknowledgement, after decryption before inbox update, and after remote acknowledgement. The lab client acknowledges only relay acceptance; end-to-end delivery remains unconfirmed and the inbound boundary is intentionally at-most-once for plaintext presentation (a crash after decryption can consume a message without showing it, but never shows it twice).

## Device acceptance

1. Use an emulator and S24 for persistence checks, then two consenting test phones. Start Orbot with a loopback SOCKS port matching the APK. Configure obfs4 or WebTunnel in the provider if supported and needed. Bridge selection is manual. No automatic network downgrade.
2. Open Squirrel Text Lab on both. Leave A unchecked and tick B on the other phone. Enter each phone's Tor token. Check route. Compare both full fingerprints in person and enter the other phone's fingerprint. B publishes once, A pairs once, then B taps Receive to join.
3. Send short synthetic texts both ways. Tap Receive on the peer. Confirm relay acceptance and receipt separately. Queue a text offline, restart, verify the route and retry after reconnecting. A wrong token, hostname, pin or fingerprint must fail. Use a fresh epoch after a failed pairing if the one-time package was consumed.
4. With direct connectivity available, stop Orbot. Verify no DNS query for the relay host and no direct relay traffic from the lab using device network capture. Retry with a bridge. Test invalid primary and backup pins together. Never record real tokens or message contents in evidence.
5. Allow direct WSS explicitly and verify the warning, credential clearing and requirement for a direct token. A Tor queue head must still block direct retry. Tor tokens must be rejected on direct and direct tokens on Tor. Background the activity and verify consent and credentials clear. A direct item requires renewed direct consent. Retry processes the queue in order. Switching routes cannot retract bytes already sent.
6. Simulate lost responses, kill/restart, expired mail, duplicate sends and interrupted ACKs. Record outcomes before merging. MLS state, queue writes and remote ACKs are separate operations; the journal removes the known outbound silent-loss window, while rejected messages remain unacknowledged until expiry and no durable transcript or guaranteed delivery is claimed.
7. Stop the gateway, remove the test service, clear test app storage and retire credentials and test files. Keep production integration on hold pending identity wipe, vault integration and device evidence.
