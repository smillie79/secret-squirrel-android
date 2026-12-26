# Secret Squirrel — Terms & conditions

**Last updated:** 26 December 2026 (version 0.4.7 (29))
**Canonical public version:** https://comsend.com.au/secret-squirrel/terms/

By installing or using Secret Squirrel you agree to these terms.

## 1. Licence and release status

- The Secret Squirrel Android client source is published under the Business Source License 1.1 licence in
  [LICENSE](LICENSE).
- Secret Squirrel is in production on Google Play as **0.4.7 (29)**. The Secret Squirrel
  directory is live, and the Secret Squirrel relay at `secret.comsend.com.au` carries
  end-to-end encrypted one-to-one and multi-person group text messages using OpenMLS
  (RFC 9420), with automatic key exchange, content-free push wakes and a 15-minute
  background-check fallback. An identity can hold up to 8 encrypted chats, with up to 16
  members in a group chat.
- Testing and experimental features in the same build: the embedded Tor client starts and
  shows status only (onion-gateway message routing is **not connected**; messages still
  use the standard internet route); LoRa radio text delivery is a testing slice; the HF
  experimental transport is **withheld from release** because encrypted payload delivery
  has not demonstrated sufficient reliability under test conditions.
- Not connected in this release: the Comsend bridge, encrypted attachments, voice-note
  sending over the relay, peer-to-peer calls, onion-gateway routing and abuse-report
  transmission. Reports prepared in this build remain on the phone and are not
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
  accept your active invite link can start a chat with you (calls are not connected in
  this release). Discovery switches only make you findable and do not override Friends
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

## 4. End-to-end encryption and Comsend mixed chats

- Text messages between Secret Squirrel users are end-to-end encrypted using OpenMLS
  (RFC 9420): message content is encrypted on the sender's phone and decrypted only on the
  recipient's phone. The Secret Squirrel relay at `secret.comsend.com.au` stores only
  opaque ciphertext envelopes, key packages, handles and MLS fingerprints, expires them
  after 7 days (or on acknowledgement or unregister), and does not receive plaintext or
  MLS keys. Secret Squirrel does not keep a server-side chat archive and never records
  calls; calls are not connected in this release.
- **Limits in this release:** encrypted messaging is text only (photos, files and voice
  notes are not sent over encrypted messaging yet). One-to-one and group chats up to 16
  members are supported, with a maximum of 8 encrypted chats per identity. Group
  membership changes use MLS proposals and commits; removing a member rotates the group
  epoch so the removed member cannot read later messages. Deleting a message or
  conversation, or a disappearing message expiring, removes the local copy on this phone
  only and does not delete the other person's copy. LoRa radio text delivery is a testing
  slice and the HF experimental transport is withheld from release.
- **Chats with Comsend users are not end-to-end encrypted. Comsend keeps a record of
  everything you send.** This includes messages, photos, files, voice notes and other
  content sent in a mixed chat. The Comsend bridge is not connected in this release.
- **What is not sent to Comsend:** Secret Squirrel does not send Comsend your own phone
  number, your email address or your other Secret Squirrel chats.
- **Do not rely on anonymity in a mixed Comsend chat.** What you send can identify you
  from its content. Your `#handle` is the same across chats, and any profile details you
  share in a mixed chat (such as a display name or photo) can identify you. When the
  Comsend bridge is connected, it will receive network details such as IP addresses
  needed to deliver the messages.
- **Mixed Comsend chats are opt-in and warned.** Before you add a Comsend contact or
  accept a mixed chat, the app shows a plain warning: "Chats with Comsend users are not
  end-to-end encrypted. Comsend keeps a record of everything you send." An active mixed
  chat shows **"Not private · recorded by Comsend"** in the chat header. The Comsend
  discovery switch is off by default and repeats the same warning. By opting in you
  accept that Comsend records the mixed chat.
- Comsend is the professional, evidence-oriented app and is not an end-to-end encrypted
  service. Comsend and Secret Squirrel are operated by White Rabbit Project (trading as
  Comsend), Cairns, Queensland, Australia. Records Comsend keeps for mixed chats are held
  by Comsend under the Comsend privacy policy at <https://comsend.com.au/privacy>.

## 5. Reports and abuse

- Chats are not recorded by Secret Squirrel. In 0.4.7 an abuse report stays on the phone
  and is not transmitted: it blocks the contact locally, and blocks sync to the relay so
  new encrypted envelopes from that handle are discarded. Report transmission, server-side
  report handling and reported-account IP recording/restriction are not connected yet.
  Comsend mixed-chat records are held separately by Comsend.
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
- See the [Privacy policy](https://comsend.com.au/secret-squirrel/privacy/),
  [Security policy](https://comsend.com.au/secret-squirrel/security/),
  [Threat model](https://comsend.com.au/secret-squirrel/threat-model/) and
  [Comsend mixed chats notice](https://comsend.com.au/secret-squirrel/comsend-mixed-chats/).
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
  published at <https://comsend.com.au/secret-squirrel/terms/> and kept in the source
  repository with the app.
- Questions or complaints: <https://comsend.com.au/complaints> · 1300 010 396 ·
  enquiries@comsend.com.au.
