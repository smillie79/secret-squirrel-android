# Secret Squirrel — Terms & conditions

**Last updated:** 31 December 2026 (covers 0.5.8 (49))
**Canonical public version:** https://secret.comsend.com.au/terms/

By installing or using Secret Squirrel you agree to these terms.

## 1. Licence and release status

- The Secret Squirrel Android client source is published under the Business Source License 1.1 licence in
  [LICENSE](LICENSE).
- These terms cover Secret Squirrel **0.5.8 (49)** on Google Play (production and internal
  testing) and the **0.5.8-candidate (49)** testing build where it differs. The Secret
  Squirrel directory is live, and the Secret Squirrel
  relay at `secret.comsend.com.au` carries end-to-end encrypted one-to-one and multi-person
  group text messages using OpenMLS (RFC 9420), with automatic key exchange, content-free
  push wakes and a 15-minute background-check fallback. An identity can hold up to 32
  encrypted chats, with up to 16 members in a group chat.
- Testing and experimental features in the same build: the embedded Tor client
  sends relay and directory traffic through Tor when turned on (off by default); LoRa radio text delivery is a testing slice; the HF
  experimental transport is **withheld from release** because encrypted payload delivery
  has not demonstrated sufficient reliability under test conditions.
- In **0.5.8 (49)**: OpenMLS private messages are padded into 512-byte blocks, and
  direct-chat application messages and delivery receipts may use rotating anonymous relay
  queues. Calls, file tickets, group changes and Top Secret traffic stay on their existing
  paths. In the separate carry-enabled testing build (`-PssCarry=true`, not on Google Play),
  ordinary one-to-one texts try nearby phone-to-phone carrying over Bluetooth LE first,
  then the encrypted relay as a failsafe after a short grace window, then LoRa when
  connected; Google Play builds use Internet first and do not offer the Nearby first route.
  Physical two-phone testing of this carry-enabled build is planned and has not yet been run.
- Version 0.5.6 added a ringback tone once the other phone reports ringing, and turned
  Hide my address in calls on for new profiles. Version 0.5.7 sped up message history and
  opens long chats at the newest 100 messages.
- Photos, voice notes and files up to 20 MB each, and one-to-one voice and video calls with
  screen sharing, between Secret Squirrel users. Calls need a normal internet connection and
  are off while Top Secret is on.
- Not connected in this release: abuse-report transmission. Reports prepared in this build remain on the phone and are not
  transmitted. Blocked accounts sync to the relay and are enforced there.
- The older 0.2.8 build is a frozen local-only preview without a message relay; it is not
  the current production release.

## 2. Acceptable use

- Secret Squirrel is for private conversations. Do not use it for unlawful threats,
  harassment, illegal content or any other unlawful purpose.
- You are responsible for files you save, export or share outside the app. Saved copies
  are not protected by Secret Squirrel's encryption.

## 3. Your account, identity and recovery

- Your identity, keys, messages, media, contacts and settings stay encrypted on this
  phone. There is no server-side account recovery, cloud backup or restore. Encrypted
  text messages are sent through the relay as opaque ciphertext, and pending envelopes
  expire after 7 days.
- If you lose the phone, clear the app's storage, uninstall the app or forget your PIN
  (where app lock is on), your identity, handle and local history are gone.
- Your `#handle` is a routing address, not proof of identity. Your display name and
  optional avatar are labels and do not prove who someone is. What you write or send can
  identify you.
- **Friends only is on by default.** Only contacts you add as friends or people who
  accept your active invite link can start a chat or call with you. Discovery switches only make you findable and do not override Friends
  only. Invite links expire after 7 days and can be revoked and replaced. Friends only
  and invite expiry are enforced in the app; synced block lists are enforced by the relay.
- **Discovery is opt-in.** You control whether your display name, phone, email or
  nearby availability is searchable. Only the fields you turn on are shared with the
  directory; turning a switch off updates the directory (the app retries until the
  directory confirms it) and an inactive directory profile expires automatically after
  90 days. Identity deletion wipes the local identity immediately, attempts directory and
  relay removal, and tells you whether removal was confirmed or is unconfirmed and
  awaiting automatic expiry. Nearby discovery returns only a one-time random ID until you
  approve a specific reveal request; the approved reveal is encrypted, authenticated and
  signed in v3, and Nearby is not an operational end-to-end encrypted chat transport.

## 4. End-to-end encryption

- Text messages between Secret Squirrel users are end-to-end encrypted using OpenMLS
  (RFC 9420): message content is encrypted on the sender's phone and decrypted only on the
  recipient's phone. The Secret Squirrel relay at `secret.comsend.com.au` stores only
  opaque ciphertext envelopes, key packages, handles and MLS fingerprints, expires them
  after 7 days (or on acknowledgement or unregister), and does not receive plaintext or
  MLS keys. Secret Squirrel does not keep a server-side chat archive and never records
  calls.
- Photos, voice notes and files are encrypted on the sender's phone with a key of their own.
  The key travels inside the encrypted message. The relay holds the locked file until it is
  collected, or for 7 days.
- Calls are encrypted from phone to phone. Anyone who can see your screen while you share it
  sees what is on it.
- **Secret Squirrel is not for emergency calls.** It cannot call 000 or any phone number.
- **Limits in this release:** one-to-one and group chats up to 16
  members are supported, with a maximum of 32 encrypted chats per identity. Group
  membership changes use MLS proposals and commits; removing a member rotates the group
  epoch so the removed member cannot read later messages. Deleting a message or
  conversation, or a disappearing message expiring, removes the local copy on this phone
  only and does not delete the other person's copy. LoRa radio text delivery is a testing
  slice, 0.5.8 adds 512-byte padding and rotating anonymous queues, the carry-enabled testing
  build adds nearby-first carrying (physical two-phone testing planned and not yet run; Top Secret stays Tor-only), and the HF experimental
  transport is withheld from release.
- **Messages carried by other phones.** If a sender has no signal, another person's phone may
  carry their sealed message and hand it to the relay. The carrier cannot read it. Delivery
  is not guaranteed, and a carried message expires if it is not collected in time.
- **Comsend is a separate app.** Secret Squirrel does not connect to it, and nothing is sent
  to it. Both are operated by White Rabbit Project (trading as Comsend), Cairns, Queensland,
  Australia.

## 5. Reports and abuse

- Chats are not recorded by Secret Squirrel. In this release an abuse report stays on the phone
  and is not transmitted: it blocks the contact locally, and blocks sync to the relay so
  new encrypted envelopes from that handle are discarded. Report transmission, server-side
  report handling and reported-account IP recording/restriction are not connected yet.
- Blocking without a report also syncs to the relay and is enforced there after the next
  sync.

## 6. Privacy

- Secret Squirrel does not require a phone number, email address or contact upload.
- Optional profile phone/email and local contacts stay encrypted on the phone unless you
  turn on the matching discovery switch (see the Privacy policy, sections 4 and 4b).
- On Android 10 and 11 only, the app requests the location permission because Android
  requires it to scan Bluetooth for a LoRa radio; the app does not use it to derive or
  share location and does not request background location. Android 12 and later use the
  Bluetooth scan permission with `neverForLocation`. See the Privacy policy for the full
  permission list.
- See the [Privacy policy](https://secret.comsend.com.au/privacy/),
  [Security policy](https://secret.comsend.com.au/security/) and
  [Threat model](https://secret.comsend.com.au/threat-model/).
  Source copies are in [SECURITY.md](SECURITY.md), [docs/SPEC.md](docs/SPEC.md) and
  [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md).

## 7. No warranty and consumer rights

- The app is provided "as is", without warranty of any kind, to the extent permitted by
  law. You use it at your own risk.
- Nothing in these terms excludes, restricts or modifies any guarantee, right or remedy
  you have under the Australian Consumer Law or any other law that cannot be excluded,
  restricted or modified.

## 8. Changes and contact

- These terms may be updated as Secret Squirrel develops. The current version is
  published at <https://secret.comsend.com.au/terms/> and kept in the source
  repository with the app.
- Questions or complaints: <https://secret.comsend.com.au/complaints/> · 1300 010 396 ·
  enquiries@comsend.com.au.
