# Tor secure-text candidate relay

This directory holds the candidate-only relay, build configuration generator,
APK verifier and tests for the minimal 0.3.0 Tor text path. It is **test/candidate
infrastructure**, not a production deployment.

## Pieces

| File | Purpose |
|---|---|
| `gateway.py` | Tor-only WebSocket relay (`/secure-text/v1`): per-handle bearer tokens stored as SHA-256 hashes, OpenMLS KeyPackage/envelope queues with TTL, persistent connections, no request/body/handle logging. |
| `configure.py` | Generates `.torcandidate-local/TorRelayConfig.kt` from a public TLS hostname, v3 onion address and two certificate pins. Refuses to overwrite; never stores relay tokens. |
| `torcandidate.gradle` | Applied by `app/build.gradle` only with `-PssTorCandidate=true`; adds candidate source set, OpenMLS bindings/native libs, JNA/OkHttp and candidate package/version. |
| `verify_apk.py` | Verifies the candidate APK package/version/native libs and that the default APK excludes `libss_mls.so`. |
| `test_gateway.py` | Host tests for authentication, epoch/shape enforcement, key-package/envelope/ack flow, validation and no raw tokens in config. |
| `requirements.txt` | `websockets==16.0` for serving the relay. |

## Test relay setup (candidate only)

1. Issue each test phone a 64-hex relay token and its own Secret Squirrel
   `#handle` (for example `#alphaotter`). Create a root-only config containing
   **SHA-256 hashes**, never raw tokens:

   ```json
   {
     "#alphaotter": "<sha256 hex of alpha's raw token>",
     "#betaotter": "<sha256 hex of beta's raw token>"
   }
   ```

   For an internal-testing round before tester handles are known, the gateway
   also accepts an explicit test-only wildcard entry `"*": "<sha256>"` that
   authenticates any valid handle with one shared test token. Never use the
   wildcard in a production deployment.

2. Generate a publicly trusted TLS certificate for the relay hostname and a
   second certificate with a different backup key (the client pins both SPKI
   hashes). Point a v3 onion service to `127.0.0.1:9443`.
3. Start the relay on loopback behind Tor:

   ```bash
   python3 tools/torrelay/gateway.py \
     --cert /etc/ss-torrelay/fullchain.pem \
     --key /etc/ss-torrelay/key.pem \
     --db /var/lib/ss-torrelay/relay.db \
     --config /etc/ss-torrelay/tokens.json \
     --tor-epoch 303 --ttl 604800 --port 9443
   ```

4. On the build machine, generate the APK config from the onion file and the
   primary/backup public certificates:

   ```bash
   tools/torrelay/configure.py --host relay.example \
     --onion-file /etc/ss-torrelay/hostname \
     --cert /etc/ss-torrelay/fullchain.pem \
     --backup-cert /etc/ss-torrelay/backup.pem \
     --socks 9050 --epoch 303
   ```

5. Build the candidate APK (`-PssTorCandidate=true`), install Orbot on both
   test phones with loopback SOCKS 9050 and connect. Enter each phone's own
   token once in the **Secure text** setup screen (stored encrypted).
   For a Play internal-testing build under the production application id and
   version `0.3.0` (11), add `-PssTorPlayInternal=true` with release signing
   environment set and verify with
   `tools/torrelay/verify_apk.py --mode play-internal`.

## Relay limits and security notes

- **Tor-only:** the relay accepts only `X-Relay-Route: TOR`; there is no direct
  WSS route or fallback.
- **No plaintext:** only opaque KeyPackages/envelopes are stored; message
  plaintext and MLS keys never leave the phones.
- **Metadata:** the relay sees handles, bearer tokens (on authenticated TLS
  connections), timing, envelope sizes/counts and Tor hidden-service traffic; it
  does not see client IP addresses directly. Tokens are stored only as SHA-256
  hashes in config, but are presented as bearer tokens over each connection.
- **TTL:** default candidate TTL is 7 days (604800 s); adjust per test round and
  document.
- **Not production hardened yet:** no rate limits, abuse-report handling,
  server-enforced Friends-only consent/revocation, monitoring, key rotation or
  production backup/restore process. Do not expose publicly or reuse production
  secrets/domains. For production promotion, deploy a dedicated hardened relay
  with its own domain/onion/certificate plan and re-review the threat model.
- **Teardown:** stop the service, delete `/var/lib/ss-torrelay` and tokens/config,
  retire the onion/certs, clear test app storage and revoke test tokens/epochs.
