# Secure-text candidate build tools

The 0.3.0 production candidate now uses **internet-only encrypted messaging**
through the Secret Squirrel directory/relay service at
`https://comsend.com.au/secret-squirrel/api/v1/relay/`. No Tor, Orbot, onion,
manual relay token or manual fingerprint entry is required.

The Tor WebSocket gateway/configurator in this directory is retained only as
historical test harness and is not used by the 0.3.0 internet candidate.

## Build and verify

```bash
# Candidate debug build (separate .candidate package, version 0.3.0-candidate, code 12)
./gradlew -PssTorCandidate=true :app:assembleDebug :app:testDebugUnitTest :app:lintDebug

# Play internal-testing build under the production application id (0.3.0, code 12)
SS_KEYSTORE=/root/wr-upload.jks \
SS_KS_ALIAS=key0 \
SS_KS_PASS="$(cat /root/.wr-upload-keystore-pass)" \
./gradlew -PssTorCandidate=true -PssTorPlayInternal=true :app:bundleRelease :app:assembleRelease

python3 tools/torrelay/verify_apk.py --mode play-internal \
  --apk app/build/outputs/apk/release/app-release.apk
```

The candidate adds OpenMLS bindings/JNA and source sets from
`app/src/secureText/java`; default builds stay local-only and exclude
`libss_mls.so`. No `.torcandidate-local` configuration directory is needed.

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
| `GET /v1/relay/health` | Public service health/TTL metadata. |

Authentication uses the production identity key from the directory profile:
each request carries `X-SS-Handle`, `X-SS-Timestamp`, `X-SS-Nonce` and an ECDSA
SHA-256 signature over `ss-relay-v1\n<op>\n<handle>\n<timestamp>\n<nonce>\n<raw
body>`; replay nonces are rejected in memory. Stored data is limited to relay
identities (handle + MLS fingerprint), key packages (max 5 per handle) and
opaque envelopes (max 200 pending, max 12 KiB ciphertext each, 7-day TTL).
Unregistering a profile removes its relay identity, packages and envelopes.

## Legacy Tor test harness (not used by 0.3.0 internet candidate)

`gateway.py`, `configure.py`, `test_gateway.py` and `requirements.txt` are the
previous candidate-only Tor relay experiments. `gateway.py` uses per-handle
SHA-256 hashed bearer tokens, an explicit test-only wildcard token option and
`/secure-text/v1` WebSocket envelopes. They remain for host-test reference only.
