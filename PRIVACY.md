# Secret Squirrel — Privacy policy

**Last updated:** 31 December 2026 (covers 0.5.8 (49))
**Canonical public version:** https://secret.comsend.com.au/privacy/

Secret Squirrel is a separate, local-first private messaging app from White Rabbit
Project (trading as Comsend), Cairns, Queensland, Australia. This policy explains what
the app stores, what it does not collect, and what the Secret Squirrel directory, relay
and nearby discovery receive.

## 1. Summary

- **No account and no mandatory identity.** No phone number, email address, address-book
  upload or account registration is required to use Secret Squirrel.
- **On-device storage.** Your identity, keys, messages, media, contacts and settings are
  encrypted on this phone. There is no cloud backup, server-side chat archive or restore.
  Encrypted one-to-one and multi-person group texts use OpenMLS over the Secret Squirrel
  relay; imported messages leave only delivery metadata in the MLS ledger, and deleted
  conversations, expired disappearing messages and left/removed groups purge their ledger
  and queue copies.
- **No ads, analytics or third-party tracking SDKs.** The app uses the internet for the
  Secret Squirrel directory, the encrypted message relay at `secret.comsend.com.au`, Google
  Firebase Cloud Messaging content-free wake signals (`{"wake":"1"}` only; a 15-minute
  background check is the fallback), and — when you turn it on — same-Wi-Fi nearby
  discovery. When you select Prefer LoRa or Auto fallback and pair a compatible radio, short
  one-to-one texts may be sent over that local LoRa broadcast; Internet only never uses LoRa.
  Top Secret (off by default) sends relay and directory traffic through the built-in Tor
  client, so those servers do not see the phone's IP address. They still see the handle, who
  a message is for, its size and the time. Google push wakes do not go through Tor.
- **0.5.8.** Private messages are padded into 512-byte blocks, and direct-chat application
  envelopes and delivery receipts can use rotating anonymous relay queues derived from the
  MLS exporter. Queue rows store an opaque queue id, a keyed hash of the read token, an
  optional push token, ciphertext and timestamps — no handle — and registrations last at
  most 8 days (envelopes 7 days). An older relay or unregistered contact falls back to the
  handle-addressed mailbox. This reduces handle exposure on the relay but does not make
  you anonymous: timing, push-wake metadata, network metadata and queue ids remain visible.
  In the carry-enabled testing build only (`-PssCarry=true`; physical two-phone testing
  planned, not yet run), ordinary direct-chat messages also try nearby phone-to-phone
  carrying over Bluetooth LE first and fall back to the relay after a short grace window
  (LoRa when connected and the relay is unreachable).
- **Satellite.** On supported phones and plans, relay traffic can travel over the carrier's phone-to-satellite service. It is encrypted and pinned the same way; the carrier and satellite operator can see that the phone is using it.
- **Keys are swapped when a contact is added.** Adding a contact with a handle sends them an
  encrypted chat invitation straight away, so the relay learns of the contact at that point
  instead of at the first message. Blocked and phone-only contacts are not included.
- **Reports stay on the phone.** Abuse-report transmission is not connected; blocked
  accounts sync to the relay so relay-enforced block lists can reject new envelopes.
- **Nothing is sent to Comsend.** Secret Squirrel does not connect to it. See section 5.

## 2. What Secret Squirrel stores on this phone

- Identity: your generated `#handle`, optional display name, optional mascot or uploaded
  photo avatar, and a public fingerprint. The identity private key is generated in and
  held by Android Keystore.
- Messages and media: chats, photos, files, voice notes, call events, disappearing-message
  timers, and local reports are stored encrypted in the app's private files directory
  using AES-256-GCM and a random per-vault data key sealed by Android Keystore (and wrapped
  by the PIN when app lock is on). The MLS outbox/inbox and message ledger persist only
  sealed envelope/status records; outbound plaintext is not retained, and inbound plaintext
  is scrubbed after import into the vault or when read/deleted/expired.
- Contacts: local contacts you add, including optional local phone/email and contact
  photos, stay encrypted on the phone.
- Settings: app lock state (PIN derived with PBKDF2-HMAC-SHA256; only a wrapped key and
  salt are stored), privacy switches, notification preferences and blocked contacts.
- Uploaded avatar photos are decoded, oriented, centre-cropped to 512×512 JPEG, stripped of
  metadata and stored in encrypted vault media. An abandoned onboarding photo is deleted.

## 3. What Secret Squirrel does not collect

- It does not require or upload your phone number, email address or address book.
- It does not use advertising networks, third-party analytics or tracking SDKs.
- It does not sell, rent or trade personal information.
- It does not record calls and the app provides no call recording feature.
- It does not upload readable messages, media or contacts to the Secret Squirrel relay.
  Photos, voice notes and files you send are locked on your phone first (section 4c).
  The relay stores only opaque MLS ciphertext and routing metadata (handles, or an opaque
  rotating queue id in 0.5.8, ciphertext sizes and timing) for pending
  envelopes, deleted on acknowledgement, identity deletion or after 7 days; queue
  registrations last at most 8 days and hold only an opaque id, a keyed hash of the read
  token, an optional push token and timestamps. It keeps no chat archive. MLS group state and ratchets are stored on the
  phone in a SQLCipher database whose key is wrapped by Android Keystore. Directory search
  queries and request bodies are not logged or stored by the directory service or recorded
  by its edge proxy; the proxy logs only a redacted placeholder, status and byte count
  without the query or client IP.
- **Messages carried by other phones.** When somebody has no signal, another phone may carry
  their sealed message and hand it to the relay. The relay stores it by a label that changes
  daily, with no names, plus a daily keyed hash of who handed it in, used only to limit
  flooding. Collecting it blanks the message. The relay knows registered key fingerprints, so
  it could work out which two people a label belongs to; it does not store that. In memory
  only, it notes which account asked about which labels so it can wake the right phone.
  Deleting your identity cannot find carried messages still waiting; they expire within
  about 9 days.
- **Padding and rotating queues (0.5.8) and nearby-first carrying (carry-enabled testing
  build; physical testing planned).** In 0.5.8, private messages are padded into 512-byte blocks. Direct-chat
  application envelopes and delivery receipts may use rotating queue ids derived from the
  MLS exporter; the relay sees the opaque queue id, ciphertext size, timing and push token
  but no handle on those rows, and still processes your IP address in memory for rate
  limiting (Top Secret hides it). In the carry-enabled testing build only (`-PssCarry=true`; physical testing planned, not
  yet run), ordinary one-to-one texts try phone-to-phone delivery over Bluetooth LE first
  (ciphertext up to 1,024 bytes, carried by the app), then the relay failsafe after a short
  grace window, then LoRa when connected. Nearby scanners can tell that a phone runs
  Secret Squirrel and can observe a handoff's timing and size, but not the message. Physical two-phone testing of this nearby carrying is planned and has not yet been run.
  Calls, file tickets, group changes and Top Secret traffic do not use nearby carrying.
- Where the LoRa radio route is selected, transmissions are local broadcasts: nearby
  listeners can observe timing, size, node identifiers and the MLS envelope header (handles,
  message id, kind and identity epoch) in clear, while the message payload stays MLS
  encrypted. LoRa is not metadata-private.

## 4. Optional profile details and discovery switches

You may optionally add a phone number or email to your profile. They stay encrypted on the
phone. Discovery switches (display name, phone, email and nearby) are
off by default. The Secret Squirrel directory is connected for people search; turning a
discovery switch on shares only that field as described in section 4b.

## 4a. Friends only and invite links

**Friends only** is on by default. Only contacts you add as friends or people who accept
your active invite link can start a chat or call with you; discovery switches only make
you findable and do not let strangers connect. Invite links include a random token, are
kept encrypted on this phone with their expiry, expire after 7 days, and can be revoked
and replaced at any time. Existing contacts are treated as friends on upgrade. Friends only
and invite expiry are enforced on-device in the app; relay-synced block lists are enforced
at the relay, while server-side Friends-only enforcement and invite expiry remain planned.

## 4b. People search directory and Nearby discovery

**Directory.** To let people find you, the app registers your `#handle`, public key
fingerprint, optional mascot avatar key, your discovery switch settings and a self-signed
public identity card with the Secret Squirrel directory at
`https://secret.comsend.com.au/secret-squirrel/api/v1/` over HTTPS. Registration is signed with
your on-device identity key. If **Discoverable by name** is on, the directory stores your
display name; if it is off, no display name is stored. If **Discoverable by phone** or
**Discoverable by email** is on, the raw value is sent over HTTPS to the directory only to
compute a keyed HMAC-SHA256 lookup hash; the raw phone number and email address are not
stored or logged, and the edge and web proxies exclude the directory API from request
logging and the CrowdSec/ModSecurity WAF body inspection. Search queries are sent over
HTTPS and processed in memory, are not stored or logged, and results never show a matched
phone number or email address. Even though search queries are ephemeral, they are included
in the Play Data Safety declaration as App activity → In-app search history (optional,
processed ephemerally). Search results include the identity's self-signed public card so
your app can verify that the directory did not alter the handle, display name, avatar or
fingerprint. The app uses four distinct trust labels: legacy entries without a card are
**Unverified identity**; a valid self-signed card is **Signed profile**; a contact whose
safety number you have independently confirmed is **Verified contact**; and a saved key
that has changed is **Identity changed — verification required**. The directory processes
your IP address in memory for rate limiting only and does not store or log it; limits
apply per IP, per IPv4 /24 or IPv6 /64 prefix and globally. There is no bulk listing or
contact upload. When you turn a discovery switch off, your next sync updates the directory
and removes the corresponding hash. The app keeps a pending-sync flag until the directory
confirms the change and retries after launch, after unlock and while the app is open;
completion callbacks re-check the privacy generation and identity epoch before clearing
the flag, so a delayed response cannot override a newer change. If the directory cannot be
reached, the stored profile expires automatically after 90 days without a refresh.
Deleting your identity immediately erases the local identity and attempts signed directory
removal; the app tells you whether directory removal was confirmed or is unconfirmed and
awaiting automatic expiry. Operational directory backups are root-only snapshots retained
for at most 30 days; expired rows are purged when a snapshot is restored, and a deleted or
expired row may remain in an older snapshot until that snapshot is rotated out.

**Nearby.** **Discoverable nearby** is off by default. While it is on and the app is
open, the app answers same-Wi-Fi discovery probes with only a one-time random discovery
ID and challenge; it does not send your handle, display name, fingerprint or avatar in
response to a probe. A nearby user can send a reveal request tied to that one-time ID and
challenge, carrying a fresh one-time ephemeral public key. Your phone shows a confirmation
prompt, and your `#handle`, display name, public key, key fingerprint and mascot avatar key
are sent only if you approve. The approved response is encrypted and authenticated with
ephemeral P-256 ECDH, HKDF-SHA256 and AES-256-GCM, and signed with your identity key over a
transcript that binds the approval to the requester's one-time key and nonce; tampered,
replayed or redirected responses are rejected. Pending requests expire after 45 seconds,
challenges are single-use, replies are rate-limited, and no persistent identifier is
broadcast. No server is involved and Nearby itself does not request location permission;
nothing leaves the local network. The responder stops when the app is closed, backgrounded or
the switch is turned off.

**Permissions.** The app requests `INTERNET` for the directory, encrypted relay and
local-network search; `ACCESS_WIFI_STATE` and `CHANGE_WIFI_MULTICAST_STATE` for nearby
discovery; `POST_NOTIFICATIONS` on Android 13+ for content-free new-message alerts;
`RECEIVE_BOOT_COMPLETED` to reschedule periodic sync after a restart; `RECORD_AUDIO` only
for voice notes and calls; the foreground service, full-screen notification, vibration, audio
and wake permissions to ring for calls and keep them going; and Bluetooth permissions when scanning or connecting a LoRa radio and, in the carry-enabled
testing build (physical testing planned), for nearby phone-to-phone carrying. **On Android 10 and 11 (API 29–30) only, `ACCESS_FINE_LOCATION`
(maxSdkVersion 30) is declared and requested when you use the LoRa radio**, because those
Android versions require location permission for Bluetooth device scanning. The app does
not use that permission to derive, store or share your location, never requests background
location, and on Android 12+ uses `BLUETOOTH_SCAN` with `neverForLocation` instead. The app
does not request contacts permission.

## 4c. Photos, files and calls

**Photos, voice notes and files** are encrypted on your phone with a new key each time. The
key is sent inside the end-to-end encrypted message, so the relay never has it. The relay
keeps the locked file under a random name, on our Australian nodes, until the other person's
phone has collected it. In a group, or if nobody collects it, it is deleted after 7 days.
The files hold nothing about who sent them or who they are for, though the relay can see
which handle is uploading or downloading at the time, and the size. A daily total for each
sender is kept in memory only, to stop flooding. Photos are re-made before they are sent, which removes the
place and time the camera saved in them. Other files, videos included, are sent exactly as
they are, with whatever details are inside them.

**Calls** are set up with end-to-end encrypted messages, and the sound and pictures are
encrypted from phone to phone. We do not record or listen to calls, and could not. To join
two phones directly, each has to know the other's internet address, so the person you
call gets yours as their phone rings, and you get theirs if they answer. **Hide my address in calls** in Settings sends calls through our call relay
instead. It is on for new profiles from version 0.5.6; if you already had the app, your setting stays as it was. The call relay sees both addresses, how much is sent and for how long, but not what
is in it. Calls are off while Top Secret is on, because Tor cannot carry them. Your call
history stays on your phone.

**Screen sharing** starts only after you agree to it in the app and again in Android, each
time. While it is on, the other person sees everything on your screen, or in the app you
chose, including notifications. Secret Squirrel's own screens stay hidden from it unless you
have turned off screenshot protection.

## 5. Comsend

Comsend is a separate app that keeps records. Secret Squirrel does not connect to Comsend, and there are no plans to add a connection. Nothing is sent to Comsend. Both apps are
operated by White Rabbit Project (trading as Comsend).

Up to version 0.4.9 the app let you save a Comsend contact and turn on a Comsend discovery
switch. Neither was ever connected. Both have been removed. A Comsend contact you saved
earlier, and anything you wrote there, stays encrypted on your phone until you delete it.

## 6. Reports and abuse

Secret Squirrel does not record chats. An abuse report stays on the phone and is
not transmitted; it blocks the contact locally, and blocks sync to the relay. Report
transmission, server-side reports and IP recording/restriction are not connected yet.

## 7. Permissions, exports and backups

- Camera and microphone are used only when you scan a QR code, take a photo, record a
  voice note or are on a call. `CAMERA` permission is requested the first time you scan or take a photo. QR
  codes are read on the phone, and the scanner's camera picture is not saved or sent.
- The gallery and file pickers belong to Android and hand over only what you choose. The file picker is used to attach or save files; Secret Squirrel does not read
  your files or contacts in the background.
- Cloud backup and device transfer are disabled for the app.
- Copies you save or export leave Secret Squirrel's protection and are your
  responsibility.

## 8. Retention and deletion

- Local data remains on the phone until you delete chats, delete your identity, clear the
  app's storage or uninstall the app.
- There is no account recovery or server-side copy. Deleting the app or clearing storage
  removes the identity, keys, messages, media and contacts permanently.
- A directory profile is kept only while refreshed and expires automatically after 90
  days without a refresh. Deleting your identity sends a signed removal request
  immediately; if the phone is offline or the app is uninstalled before that request
  completes, the profile still expires at the end of its 90-day period and cannot be
  refreshed without the destroyed key.
- An optional setting can erase everything after 10 incorrect PINs in a row.
- Messages carried by other phones that are still waiting at the relay cannot be located
  after identity deletion; they expire within about 9 days. Rotating queue rows in 0.5.8 expire automatically (envelopes after 7 days, registrations after
  at most 8 days) and are not tied to a handle.

## 9. Contact and complaints

- Privacy questions or complaints: <https://secret.comsend.com.au/complaints/> · 1300 010 396 ·
  enquiries@comsend.com.au.
- Full policies: <https://secret.comsend.com.au/>.
- Security reports: **ian@white-rabbit.com.au** (see [SECURITY.md](SECURITY.md)).
