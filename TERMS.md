# Secret Squirrel — Terms & conditions

**Last updated:** 22 December 2026 (version 0.2.8)
**Canonical public version:** https://comsend.com.au/secret-squirrel/terms/

By installing or using Secret Squirrel you agree to these terms.

## 1. Licence and preview status

- The Secret Squirrel Android client source is published under the Business Source License 1.1 licence in
  [LICENSE](LICENSE).
- Secret Squirrel is a local-first preview. The Secret Squirrel directory is connected
  for people search; the message relay, end-to-end transport protocol, Comsend bridge and
  peer-to-peer calls are not connected yet. Reports prepared in this build remain on the
  phone and are not transmitted.

## 2. Acceptable use

- Secret Squirrel is for private conversations. Do not use it for unlawful threats,
  harassment, illegal content or any other unlawful purpose.
- You are responsible for files you save, export or share outside the app. Saved copies
  are not protected by Secret Squirrel's encryption.

## 3. Your account, identity and recovery

- Your identity, keys, messages, media, contacts and settings stay encrypted on this
  phone. There is no server-side account recovery, cloud backup or restore.
- If you lose the phone, clear the app's storage, uninstall the app or forget your PIN
  (where app lock is on), your identity, handle and local history are gone.
- Your `#handle` is a routing address, not proof of identity. Your display name and
  optional avatar are labels and do not prove who someone is. What you write or send can
  identify you.
- **Friends only is on by default.** Only contacts you add as friends or people who
  accept your active invite link can start a chat or call with you. Discovery switches
  only make you findable and do not override Friends only. Invite links expire after
  7 days and can be revoked and replaced.
- **Discovery is opt-in.** You control whether your display name, phone, email or
  nearby availability is searchable. Only the fields you turn on are shared with the
  directory; turning a switch off updates the directory (the app retries until the
  directory confirms it) and an inactive directory profile expires automatically after
  90 days. Identity deletion wipes the local identity immediately, attempts directory
  removal, and tells you whether directory removal was confirmed or is unconfirmed and
  awaiting automatic expiry. Nearby discovery returns only a one-time random ID until you
  approve a specific reveal request; the approved reveal is encrypted, authenticated and
  signed in v3, and Nearby is not an operational end-to-end encrypted chat transport.

## 4. End-to-end encryption and Comsend mixed chats

- Secret Squirrel is designed to be end-to-end encrypted between Secret Squirrel users
  once the message transport is connected. In this 0.2.8 preview messages stay on this
  phone and no transport is connected, so the app must not be presented as providing
  operational end-to-end encrypted messaging or Signal-equivalent security. Secret
  Squirrel does not keep server-side chat history and never records calls.
- **Chats with Comsend users are not end-to-end encrypted. Comsend keeps a record of
  everything you send.** This includes messages, photos, files, voice notes and other
  content sent in a mixed chat.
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

- Chats are not recorded by Secret Squirrel. When the relay is connected, if you report
  an abuse contact your app will collect the local conversation you have with that
  account and send it for review, block the contact and record and restrict the reported
  account's IP address as described in the Privacy policy and product specification.
  Comsend mixed-chat records are held separately by Comsend.
- Blocking without a report stays on your phone.

## 6. Privacy

- Secret Squirrel does not require a phone number, email address or contact upload.
- Optional profile phone/email and local contacts stay encrypted on the phone unless you
  turn on the matching discovery switch (see the Privacy policy, sections 4 and 4b).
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
