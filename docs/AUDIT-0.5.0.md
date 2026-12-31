# Security review of 0.5.0

28 December 2026. App commit `d1f0675`, and the relay as running that day (`server.py`, 36 tests).

**This is White Rabbit Project's internal review, separate from the Mad Hatter Project's independent reports.** It was done by Claude (an AI), which also wrote some of the code reviewed. Do not treat this internal review as the independent report; the Mad Hatter Project's independent 0.3.2 and 0.5.0 reports are published at <https://secret.comsend.com.au/security-assessment/>. [AUDIT-SCOPE.md](AUDIT-SCOPE.md) lists the later scope we still want independently reviewed.

## Result

No way was found to read messages between two people who have compared safety numbers and whose keys have not changed since.

Five weaknesses were found and shown to work against `d1f0675` or the relay in a test setup. No live service was attacked. All five have fixes with tests. **0.5.0 should not be released without them.**

| # | Severity | What | Fixed in |
|---|---|---|---|
| 1 | High | A stranger could stop somebody receiving messages | Relay and app |
| 2 | Medium | After a contact's key changed, the next message went to the new key without asking | App |
| 3 | Medium | A scanned invite did not say which message key to expect | App |
| 4 | Medium | A stranger could stop new people starting a chat with somebody | Relay and app |
| 5 | Low | A group member with a changed app could add people | Encryption library |
| 6 | Low | The PIN wait can be skipped by changing the phone's clock | Not fixed |
| 7 | Low | The PIN does not protect the message database | Not fixed, by design |
| 8 | Info | Library advisories, none reachable | Not fixed |
| 9 | Info | Documents named an old server address and old pins | Documents |

## 1. A stranger could stop somebody receiving messages (High)

- **Where:** `server.py`, `send` and `inbox`; `SecureTextTransportImpl.sync`.
- **How:** Anyone can register and send to a known `#handle`. A mailbox held 200 items and handed out the oldest 100. The app skips items from people who are not contacts and does not remove them, so they stayed for 7 days.
- **Shown:** One stranger sent 200 junk items. A real contact's message stayed queued through six syncs. The person was told nothing. Repeating it once a week would keep them cut off.
- **Fix:** One sender may have 100 items waiting for one person, and a mailbox holds 1,000. The relay hands out each sender's oldest item before anyone's second. The app keeps 3 items per stranger and 30 altogether, and lets the rest go.
- **After:** The same attack; the real message arrived on the next sync. The relay fix alone also protects phones still on the older app.
- **What is left:** Somebody with many accounts can still slow a mailbox down. Rate limits per address apply.

## 2. The next message went to a changed key without asking (Medium)

- **Where:** `SecureTextTransportImpl.sync`, `ContactPolicy.applySecureTextFingerprint`, `handleSecureSend`.
- **How:** An invitation with a new key is accepted for an existing contact, because people do change phones. The app cleared Verified and showed a small label, but still sent. A handle becomes free 90 days after its owner was last seen, or when they delete their identity, and somebody else can then register it. A hostile relay could do the same at any time.
- **Shown:** A stranger took over a freed handle. Their message appeared in the existing chat, and they could read the reply.
- **Fix:** Nothing is sent to a changed key until the user answers "Is this still Mum?". The chat shows a card until then. Saying yes allows sending but does not bring back the Verified shield.
- **What is left:** The stranger's message is still shown, under the card. Old messages cannot be read by the new key. Freed handles can still be registered by somebody else; holding them back would mean keeping a record of deleted accounts, which is a choice for the owner.

## 3. An invite did not say which message key to expect (Medium)

- **Where:** `Invites`, `findOrCreateContact`, `ensureGroup`.
- **How:** An invite named the profile key. Messages use a different key, which came from the relay with nothing to check it against. A hostile relay could sit in the middle of a new chat until the two people compared safety numbers.
- **Fix:** Invites now carry the message key too, and the app refuses to start a chat with any other. Older apps ignore the extra part.
- **What is left:** It protects the person who opened the invite, and only if the invite reached them safely; scanning it in person is best. Adding somebody by typing their `#handle` still trusts the relay until safety numbers are compared.

## 4. A stranger could use up somebody's single-use keys (Medium)

- **Where:** `server.py`, `keypackage_get`; `KeyPackageShelf`.
- **How:** Starting a chat takes one of the keys a phone leaves on the relay. Anyone could take all of them. The phone only counted keys used by invitations it received, so it did not notice for up to a week.
- **Shown:** One stranger took all 4 keys. After the phone synced again, a new person still could not start a chat.
- **Fix:** The relay tells a phone how many of its keys are left, and the phone replaces them on every sync. One account can take 4 keys per person per day from each server. That count is hashed and kept in memory only.
- **What is left:** Many accounts working together could keep the shelf empty between syncs. Existing chats are not affected.

## 5. A group member with a changed app could add people (Low)

- **Where:** `process_incoming_inner` in `spike/openmls/rust/src/lib.rs`.
- **How:** Only the owner may change a group, but only the sending app checked. Other phones accepted a change from any member.
- **Shown:** A member who is not the owner added a stranger, and another member's phone accepted it. The stranger did appear in the member list. A member can already pass messages on by other means, so this is low.
- **Fix:** Every phone refuses a group change that does not come from the owner.

## 6. The PIN wait can be skipped by changing the clock (Low, not fixed)

The wait after wrong PINs uses the phone's clock. Somebody holding the phone, already past its own lock screen, could move the clock forward and guess again. There are a million PINs and each guess is by hand. "Erase after 10 wrong PINs" does stop it. A later version should use the time since the phone started.

## 7. The PIN does not protect the message database (Low, by design)

The PIN locks the vault: contacts, chats and media. The message keys, and messages received but not yet opened in the app, are encrypted with a key held by the Android Keystore, with no PIN. Without that the app could not receive while locked. It matters only if the phone itself is broken into.

## 8. Library advisories

`Cargo.lock` (307 packages) was compared with the RustSec advisory database of 27 December 2026. Eight entries matched. None is reachable in this app:

| Package | Why it does not apply |
|---|---|
| `libsqlite3-sys` 0.35.0 (RUSTSEC-2026-0459) | Needs a database file written by an attacker. Ours are private to the app and encrypted. |
| `crypto-bigint` 0.5.5 (RUSTSEC-2026-0387) | Used for P-256. Our messages use X25519 and Ed25519. |
| `curve25519-dalek` 4.1.3 (RUSTSEC-2026-0620) | Only affects AVX-512 on PC processors. |
| `libcrux-kem` 0.0.9 (RUSTSEC-2026-0330 and 0331) | Listed but not built in. |
| `url` 2.5.4 (RUSTSEC-2026-0592) | Used by the database set-up code, which opens no outside links. |
| `basic-toml`, `proc-macro-error2` | No longer maintained. Build tools only. |

Update them when OpenMLS allows it.

## Looked sound

- Messages: MLS (RFC 9420) through OpenMLS. The sender is checked before anything changes, and a failed message leaves nothing half done.
- Receipts are tied to the person, chat and key they came from.
- Vault: AES-256-GCM with a fresh random value each time, PBKDF2 at 310,000 rounds, sealed again by the Keystore.
- Tor: every relay and directory connection in the code opens through `InternetRoute`, and nothing is sent when Tor is not ready. This was read, not measured on a network.
- Relay requests are signed, expire after 5 minutes and cannot be replayed on the same server.
- Nearby reveals are signed, encrypted and tied to one request.
- Backups are off, one screen is exported, notifications show no content, and no secrets were found in the repository.

## Tests

| Tests | Result with the fixes |
|---|---|
| App messaging (real Kotlin and Rust, run on a PC with stand-ins for Android) | 38 of 38 |
| Contact and invite rules | 33 of 33 |
| Encryption library | 5 of 5 |
| Relay, on SQLite and on rqlite | 39 of 39 on each |
| Update from 0.4.9 with chats and a group already on the phone | Passed, one phone first and then all |

## Added after this review

Photos, files, voice notes and calls were added the same day, by the same reviewer, and are **not** covered above. They have tests, but nobody has reviewed them. An outside review should include `attachments/`, `calling/`, `transport/secure/calls/` and the relay's `file_*` and `turn` requests.

## Not covered

- The screens were not run or seen. They were not compiled here either, so the project's own build must pass first.
- Nothing was run on a real phone, radio, satellite or live Tor network.
- The live servers' set-up (HAProxy, nginx, rqlite, firewalls, logs) was not looked at.
- Android library versions were not checked against advisories, because that service could not be reached.
- LoRa code was only read where it hands messages to the encryption code. Test-only Bluetooth carrying was read less closely than the rest.
- OpenMLS, SQLCipher, tor-android and Android itself were taken as they are.

## Next

1. Put in the fixes, relay first, then rebuild the encryption library and the app.
2. Run `tools/tor-check` on a real network capture.
3. Have somebody outside the project review [the scope](AUDIT-SCOPE.md).
