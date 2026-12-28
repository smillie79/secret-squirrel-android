# Production messaging profile and relay tools

The 0.4.x production messaging profile uses **internet encrypted messaging**
through the Secret Squirrel directory/relay service at
`https://secret.comsend.com.au/` (`comsend.com.au` relay API). No Tor, Orbot,
onion, manual relay token or manual fingerprint entry is required. Top Secret
starts the embedded Tor client and shows status only; message routing over Tor
is not connected yet.

The property name `-PssTorCandidate=true` is kept for build compatibility. It
enables the production messaging profile in `tools/torrelay/torcandidate.gradle`;
CI runs it as the mandatory `production` job on `main` with all candidate
instrumentation. The Tor WebSocket gateway/configurator in this directory is
retained only as historical test harness and is not used by the production
profile.

## Build and verify

```bash
# Side-by-side debug build (separate .candidate package, 0.5.0-candidate, code 32)
./gradlew -PssTorCandidate=true :app:assembleDebug :app:testDebugUnitTest :app:lintDebug

# Production-profile build under the production application id (0.5.0, code 32)
SS_KEYSTORE=/root/wr-upload.jks \
SS_KS_ALIAS=key0 \
SS_KS_PASS="$(cat /root/.wr-upload-keystore-pass)" \
./gradlew -PssTorCandidate=true -PssTorPlayInternal=true :app:bundleRelease :app:assembleRelease

python3 tools/torrelay/verify_apk.py --mode play-internal \
  --apk app/build/outputs/apk/release/app-release.apk
```

The production profile adds OpenMLS bindings/JNA, the embedded Tor client and
source sets from `app/src/secureText/java`; default builds stay the frozen
local-only 0.2.8 preview and exclude `libss_mls.so`. No `.torcandidate-local`
configuration directory is needed. UniFFI Kotlin bindings are generated with
`[bindings.kotlin] android = true` in `spike/openmls/rust/uniffi.toml` so
minSdk 29 remains lint-clean.

## Relay service

The relay endpoints are implemented in `secret-squirrel-server/server.py` and
served by the existing CT106 `ss-directory` service through the existing
privacy-guarded `/secret-squirrel/api/` nginx/HAProxy path:

| Endpoint | Purpose |
|---|---|
| `POST /v1/relay/keypackage_put` | Publish an opaque OpenMLS key package and MLS fingerprint (signed request). |
| `POST /v1/relay/keypackage_get` | Fetch and consume one peer key package (signed request). |
| `POST /v1/relay/send` | Queue an opaque `welcome` or `application` envelope (signed request). |
| `POST /v1/relay/inbox` | List pending envelopes for the authenticated handle (signed request). |
| `POST /v1/relay/ack` | Delete an envelope after durable client persistence/decrypt (signed request). |
| `POST /v1/relay/carry_put` | Hand in up to 10 sealed parcels carried for other people. The caller need not have written them (signed by the carrier). |
| `POST /v1/relay/carry_get` | Collect parcels these senders wrote to the caller. The recipient half of each label always comes from the caller's own identity (signed request). |
| `POST /v1/relay/carry_ack` | Let collected parcels go. Only their ids are kept, until the label expires, so later copies are not delivered again (signed request). |
| `GET /v1/relay/health` | Public service health/TTL metadata. |

Authentication uses the production identity key from the directory profile:
each request carries `X-SS-Handle`, `X-SS-Timestamp`, `X-SS-Nonce` and an ECDSA
SHA-256 signature over `ss-relay-v1\n<op>\n<handle>\n<timestamp>\n<nonce>\n<raw
body>`; replay nonces are rejected in memory. Stored data is limited to relay
identities (handle + MLS fingerprint), key packages (max 5 per handle) and
opaque envelopes (max 200 pending, max 12 KiB ciphertext each, 7-day TTL).
Unregistering a profile removes its relay identity, packages and envelopes.

## Legacy Tor test harness (not used by the production messaging profile)

`gateway.py`, `configure.py`, `test_gateway.py` and `requirements.txt` are the
previous candidate-only Tor relay experiments. `gateway.py` uses per-handle
SHA-256 hashed bearer tokens, an explicit test-only wildcard token option and
`/secure-text/v1` WebSocket envelopes. They remain for host-test reference only.
