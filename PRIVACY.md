# Secret Squirrel — Privacy policy

**Last updated:** 22 December 2026 (version 0.2.8)
**Canonical public version:** https://comsend.com.au/secret-squirrel/privacy/

Secret Squirrel is a separate, local-first private messaging app from White Rabbit
Project (trading as Comsend), Cairns, Queensland, Australia. This policy explains what
the app stores, what it does not collect, what the Secret Squirrel directory and
nearby discovery receive, and the one place where message content can leave Secret
Squirrel's end-to-end protection: optional mixed chats with Comsend users.

## 1. Summary

- **No account and no mandatory identity.** No phone number, email address, address-book
  upload or account registration is required to use Secret Squirrel.
- **On-device storage.** Your identity, keys, messages, media, contacts and settings are
  encrypted on this phone. There is no cloud backup, server-side chat archive or restore.
- **No ads, analytics or third-party tracking SDKs.** The app uses the internet only
  for Secret Squirrel directory lookups (HTTPS) and, when you turn it on, same-Wi-Fi
  nearby discovery. The message relay is not connected.
- **Reports are the only exception.** When the relay is connected, filing an abuse report
  sends the reporter's local conversation with the reported account for review. In this
  preview, reports stay on the phone and are not transmitted.
- **Mixed Comsend chats are not private from Comsend.** Chats with Comsend users are not
  end-to-end encrypted and Comsend keeps a record of everything you send. See section 5.

## 2. What Secret Squirrel stores on this phone

- Identity: your generated `#handle`, optional display name, optional mascot or uploaded
  photo avatar, and a public fingerprint. The identity private key is generated in and
  held by Android Keystore.
- Messages and media: chats, photos, files, voice notes, call events, disappearing-message
  timers, and local reports are stored encrypted in the app's private files directory
  using AES-256-GCM and a random per-vault data key sealed by Android Keystore.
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
- It does not upload your messages or media to a server in this preview. Directory
  search queries and request bodies are not logged or stored by the directory service
  or recorded by its edge proxy; the proxy logs only a redacted placeholder, status and
  byte count without the query or client IP.

## 4. Optional profile details and discovery switches

You may optionally add a phone number or email to your profile. They stay encrypted on the
phone. Discovery switches (display name, phone, email, nearby and Comsend discovery) are
off by default. The Secret Squirrel directory is connected for people search; turning a
discovery switch on shares only that field as described in section 4b.

## 4a. Friends only and invite links

**Friends only** is on by default. Only contacts you add as friends or people who accept
your active invite link can start a chat or call with you; discovery switches only make
you findable and do not let strangers connect. Invite links include a random token, are
kept encrypted on this phone with their expiry, expire after 7 days, and can be revoked
and replaced at any time. Existing contacts are treated as friends on upgrade. In this
local preview the policy is enforced on-device; when the relay is connected, the
directory/relay must enforce the same rule before delivering a connection or message.

## 4b. People search directory and Nearby discovery

**Directory.** To let people find you, the app registers your `#handle`, public key
fingerprint, optional mascot avatar key, your discovery switch settings and a self-signed
public identity card with the Secret Squirrel directory at
`https://comsend.com.au/secret-squirrel/api/v1/` over HTTPS. Registration is signed with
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
broadcast. No server is involved and no location permission is requested; nothing leaves
the local network. The responder stops when the app is closed, backgrounded or the switch
is turned off.

**Permissions.** The app requests `INTERNET` for the directory and local-network search,
and Wi-Fi state/multicast permissions for nearby discovery. It does not request
location, contacts or background location access.

## 5. Comsend mixed chats (not end-to-end encrypted)

Secret Squirrel users may opt in to mixed chats with Comsend users once the Comsend
bridge is connected. Those chats are different from Secret Squirrel ↔ Secret Squirrel
chats:

- **Chats with Comsend users are not end-to-end encrypted. Comsend keeps a record of
  everything you send**, including messages, photos, files, voice notes and other content
  in the mixed chat.
- **We do not send Comsend your own phone number, email address or your other Secret
  Squirrel chats.**
- **Do not rely on anonymity in a mixed chat.** What you send can identify you from its
  content. Your `#handle` is the same across chats, and profile details you share in a
  mixed chat can identify you. When connected, the Comsend bridge will receive network
  details such as IP addresses needed to deliver the messages.
- Mixed Comsend chats are opt-in. The app warns you before adding a Comsend contact or
  accepting a mixed chat, shows **"Not private · recorded by Comsend"** in the chat
  header, and repeats the warning on the Comsend discovery switch (off by default).
- Comsend and Secret Squirrel are operated by White Rabbit Project (trading as Comsend).
  Comsend keeps its records under the Comsend privacy policy at
  <https://comsend.com.au/privacy>.
- The bridge is not connected in this preview; nothing is sent to Comsend.

## 6. Reports and abuse

Secret Squirrel does not record chats. When the relay is connected, if you file an abuse
report the app collects the local conversation you have with the reported account and
sends it for review, blocks the contact locally and records/restricts the reported
account's IP address. That snapshot can include your own messages and personal details in
the conversation. In this preview reports stay on the phone. Sealed Comsend mixed-chat
records are held separately by Comsend.

## 7. Permissions, exports and backups

- Camera and microphone are used only when you take a photo or record a voice note.
- The system file picker is used to attach or save files; Secret Squirrel does not read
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

## 9. Contact and complaints

- Privacy questions or complaints: <https://comsend.com.au/complaints> · 1300 010 396 ·
  enquiries@comsend.com.au.
- Full policies: <https://comsend.com.au/secret-squirrel/>.
- Security reports: **ian@white-rabbit.com.au** (see [SECURITY.md](SECURITY.md)).
