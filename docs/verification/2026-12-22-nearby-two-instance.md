# Two-instance Nearby v3 test — 2026-12-22

**Result: PASS** (two independent Android emulator instances with separate Keystores,
full Nearby v3 protocol over bridged UDP).

## Scope

- Responder (`emulator-5554`, AVD `wr-api34`, Android 14 / API 34): installed debug app +
  androidTest APK from the reviewed branch; created a fresh Android Keystore EC P-256
  identity; started `NearbyDiscovery.startResponder()`; auto-approved the incoming reveal
  request in `onRevealRequested` via `NearbyDiscovery.approveReveal(requestId)`, which
  signs the transcript with `IdentityKeyStore.signSha256()`.
- Requester (`emulator-5556`, temporary AVD `wr-api34-b`, Android 14 / API 34): separate
  app/Keystore installation; sent a v3 probe, parsed the hello (one-time ID + challenge),
  sent a reveal request with a fresh requester ephemeral P-256 key, and opened/verified
  the encrypted signed response with `NearbyWire.openReveal()` / `NearbyDiscovery.requestReveal()`.
- Bridge: `emulator-5554 emu redir add udp:47821:47821`; requester addressed the emulator
  host alias `10.0.2.2:47821` (UDP). This is a host-bridged unicast path between two
  separate emulator NATs, not Wi-Fi broadcast/multicast.

## Commands and results

Responder (emulator-5554):

```text
adb -s emulator-5554 shell am instrument -w -r -e ssRole responder \
  -e class 'au.com.whiterabbit.secretsquirrels.NearbyTwoDeviceBridgeTest#responderRole' \
  au.com.whiterabbit.secretsquirrels.test/androidx.test.runner.AndroidJUnitRunner
...
OK (1 test)
Time: 5.829
```

Requester (emulator-5556):

```text
adb -s emulator-5556 shell am instrument -w -r -e ssRole requester \
  -e class 'au.com.whiterabbit.secretsquirrels.NearbyTwoDeviceBridgeTest#requesterRole' \
  au.com.whiterabbit.secretsquirrels.test/androidx.test.runner.AndroidJUnitRunner
...
OK (1 test)
Time: 0.139
```

## Assertions that passed

- Responder received a valid v3 probe and returned only an ephemeral discovery ID and
  challenge (no identity fields).
- Responder received a valid reveal request carrying the requester ephemeral public key
  and invoked the approval callback (`CountDownLatch` released).
- Responder encrypted and signed the profile using its Keystore identity key.
- Requester authenticated/decrypted the response and verified:
  - handle `#pinkelephant`, display name `Ian`;
  - a non-blank identity public key;
  - a 64-hex fingerprint matching the responder identity;
  - ECDSA signature and AES-GCM tag over the transcript bound to the requester's
    ephemeral key and nonce (`openReveal` rejects tampered/wrong-key/misdirected data).
- Both apps ran in separate emulator instances with independent Keystore identities.

Additional automated evidence on the same code:
- JVM unit tests: 58 passed (`NearbyCryptoTest`, `NearbyDiscoveryTest`,
  `DirectorySyncCoordinatorTest`, and existing suites).
- Single-instance emulator instrumentation: 2 passed (`LaunchSmokeTest` and
  `NearbyRevealInstrumentedTest` loopback Keystore reveal).

## Remaining physical-device check

The reviewer's release hold asks for two-device Nearby testing; this two-emulator test
validates the complete protocol, cryptography, Keystore signing and approval path across
two independent Android instances. A physical two-phone same-Wi-Fi test is still
recommended before Play publication to confirm LAN broadcast/multicast behaviour and
vendor Wi-Fi power-save handling; it is recorded as an outstanding pre-publication check
in `docs/RELEASE-VERIFICATION.md`.
