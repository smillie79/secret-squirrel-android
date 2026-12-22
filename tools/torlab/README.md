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
python -B tools/torlab/test/check.py
python -B tools/torlab/test/config.py
classes=$(mktemp -d)
javac -d "$classes" app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/*.java tools/torlab/test/Probe.java
java -cp "$classes" au.com.whiterabbit.secretsquirrels.mlsdev.Probe
(cd spike/openmls/relay && python -B -m unittest -q test_relay)
```

## Dedicated gateway

Use a private lab server with the same Python environment. Set up a dedicated Android-trusted TLS certificate and full chain for your own DNS hostname. Keep the private key on the server. Use separate credentials per phone. Generate them once, outside the project, and deliver each privately to its intended tester. Use a new epoch and new tokens for each fresh pair. Example epoch 101 must match both APKs.

```sh
umask 077
mkdir -m 700 ../ss-pair-101
openssl rand -hex 32 > ../ss-pair-101/a
openssl rand -hex 32 > ../ss-pair-101/b
python tools/torlab/gateway.py --epoch 101 --ttl 3600 \
  --cert /private/fullchain.pem --key /private/key.pem \
  --token-a ../ss-pair-101/a --token-b ../ss-pair-101/b --db ../ss-pair-101/mail
```

Configure the server's Tor service using tools/torlab/torrc.example. The onion service maps port 443 to loopback port 9443. The gateway imports the existing Store directly. Leave the original HTTP relay stopped. For an optional direct test only, provide restricted TCP passthrough from the same certificate hostname on 443 to this gateway. Disable access logging. Avoid public exposure of this lab service. No rate limits or production abuse controls are supplied.

The database records lab roles, timing, fingerprints, key packages and opaque envelopes. TTL cleanup occurs during requests. Acknowledged entries remain until expiry for deduplication. TTL does not erase backups or SQLite remnants. Direct connections can expose IP and correlate activity across routes. Tor also uses the internet. The client relies on the local SOCKS provider and cannot attest which app owns the port. Infrastructure logs, keyboard, clipboard and OS behaviour are outside the gateway log test.

## Android build

Use the existing OpenMLS SDK, NDK and Rust setup. Transfer only the onion hostname file, public certificate and a second public certificate with a different backup key to the build machine. Replace relay.example with the actual certificate hostname. The onion address, pins and hostname can be extracted from the lab APK. Credentials are entered at runtime. The generator refuses to overwrite .torlab-local/LabConfig.kt. Move that file aside before reconfiguring.

```sh
bash gradlew :app:assembleDebug
python tools/torlab/configure.py --host relay.example --onion-file ../hostname \
  --cert ../leaf.pem --backup-cert ../backup.pem --socks 9050 --epoch 101
bash spike/openmls/scripts/build-android.sh
git diff --exit-code -- spike/openmls/rust/Cargo.lock
bash gradlew -PssMlsSpike=true -PssTorLab=true :app:assembleDebug :app:lintDebug
bash gradlew -PssMlsSpike=true -PssTorLab=true :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=au.com.whiterabbit.secretsquirrels.mlsdev.TorRouteInstrumentedTest
```

Check the default APK before the lab build overwrites the output. Verify no lab activity, endpoints or MLS binaries there. Verify lab arm64-v8a and x86_64 libraries including 16 KB alignment. Run the existing MLS instrumentation suite too.

## Device acceptance

1. Use an emulator and S24 for persistence checks, then two consenting test phones. Start Orbot with a loopback SOCKS port matching the APK. Configure obfs4 or WebTunnel in the provider if supported and needed. Bridge selection is manual. No automatic network downgrade.
2. Open Squirrel Text Lab on both. Leave A unchecked and tick B on the other phone. Enter each phone's own token. Check route. Compare both full fingerprints in person and enter the other phone's fingerprint. B publishes once, A pairs once, then B taps Receive to join.
3. Send short synthetic texts both ways. Tap Receive on the peer. Confirm relay acceptance and receipt separately. Queue a text offline, restart, verify the route and retry after reconnecting. A wrong token, hostname, pin or fingerprint must fail. Use a fresh epoch after a failed pairing if the one-time package was consumed.
4. With direct connectivity available, stop Orbot. Verify no DNS query for the relay host and no direct relay traffic from the lab using device network capture. Retry with a bridge. Test invalid primary and backup pins together. Never record real tokens or message contents in evidence.
5. Allow direct WSS explicitly. A Tor queue head must still block direct retry. Background the activity and verify consent and credentials clear. A direct item requires renewed direct consent. Retry processes the queue in order. Switching routes cannot retract bytes already sent.
6. Simulate lost responses, kill/restart, expired mail, duplicate sends and interrupted ACKs. Record outcomes before merging. MLS state, queue writes and remote ACKs are separate operations. A crash can lose a send or leave rejected replay entries until expiry. No durable transcript or guaranteed delivery. Rejected messages are left unacknowledged.
7. Stop the gateway, remove the test service, clear test app storage and retire credentials and test files. Keep production integration on hold pending identity wipe, vault integration and device evidence.
