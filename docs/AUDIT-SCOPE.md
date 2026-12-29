# What we want audited in 0.5.0

For an independent reviewer. The only published assessment covers 0.3.2 and predates almost everything below.

Our own review of 0.5.0 is in [AUDIT-0.5.0.md](AUDIT-0.5.0.md). It is not independent.

## Not ours, and not in scope on its own

OpenMLS (RFC 9420), SQLCipher, tor-android, TLS and the Android Keystore. How we **use** them is in scope.

## Encryption

| Area | Where | Questions |
|---|---|---|
| MLS use and storage | `spike/openmls/rust/src/lib.rs`, `ffi.rs` | Can a failed or hostile message leave a half-changed state? Are used keys really gone? Is accepting messages up to 64 places late reasonable? |
| Who sent it | `process_incoming_from`, `MlsMessaging.kt` | Can one contact, group member or the relay pass a message or a Delivered tick off as someone else's? |
| First contact | `KeyPackageShelf.kt`, `SecureTextTransportImpl.kt` | The relay hands out key packages. What can a hostile relay do before two people compare safety numbers, and is the app honest about that? |
| Safety numbers and QR codes | `SafetyNumbers`, `ScanCodes.kt` | Do they cover the key that is really in use? |
| Storage on the phone | `vault/`, `MlsKeystore.kt` | Vault key, PIN (6 digits, PBKDF2 310,000), Keystore wrapping, and what someone holding the phone can do. |
| Carried messages | `carry/CarryParcel.kt`, `Mailbag.kt` | Labels are worked out from public fingerprints. What can a carrier, a crowd of accounts or the relay learn or block? |
| Relay requests | `InternetRelayClient.kt`, and the relay (separate, available on request) | Signing, replay, who may collect carried messages. |
| Photos, files, voice notes | `attachments/SharedFile.kt`, `messaging/MessageBody.kt`, relay `file_*` | Can the relay, or a contact with a changed app, read, swap or misuse one? |
| Town boxes | `town/`, `AllDoors.kt`, `RelayLink.kt`, `TownDoors.kt`, `townbox/` | Can somebody running a box act as a person elsewhere, read anything, or lose or repeat a message unnoticed? |
| Abuse reports | `reports/ReportSeal.kt`, relay `report` | Can anybody but the key holder open one? |
| Calls | `calling/`, `transport/secure/calls/`, relay `turn` | Can anyone but a friend make a phone ring, listen, or learn an address before the call is answered? |
| Nearby and LoRa | `NearbyCrypto.kt`, `lora/` | What is visible over the air. |

## Tor (Top Secret)

| Area | Where | Questions |
|---|---|---|
| One way out | `InternetRoute.kt` | Relay and directory connections all open here. Is there any other path, including DNS? |
| No fallback | `TopSecretTor.kt`, `SquirrelApp.kt` | Is nothing sent directly at start-up, after a crash, when Tor stops, or while the switch is changing? |
| What is left | `PRIVACY.md` | Google push wakes and policy links opened in the browser do not use Tor. The servers still see the handle. Is that explained well enough? |

`tools/tor-check` checks an emulator capture for direct contact with the servers.

## Known limits

Listed in the [threat model](THREAT_MODEL.md). A finding that one is worse than described is welcome.
