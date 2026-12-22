# Secret Squirrel — product specification

**Status:** draft, version 0.2.8 local-first preview (directory search and opt-in nearby discovery are connected; relay and calls not connected yet)
**App name:** Secret Squirrel
**Package:** `au.com.whiterabbit.secretsquirrels`

## 1. Purpose

A separate, private messaging app for people who need a private conversation rather than a business record. Content is end-to-end encrypted; the service keeps no message history once delivered or expired, does not record calls, and does not build a contact or social graph. Chats and calls are never recorded. Blocking is done in the app; the server is only involved when a user files an abuse report, which collects the reporter's local conversation for review, blocks the reported account and records/restricts the reported account's IP address.

Secret Squirrel is not Comsend. Comsend remains the professional, evidence-grade channel with its own identity and servers. Secret Squirrel has its own package, server, identity and threat model. If you need to maintain records or evidence, use Comsend; Secret Squirrel is deliberately local-only and does not offer account recovery or retention. Users may opt in to mixed Secret Squirrel ↔ Comsend chats once the Comsend bridge exists; the bridge is a shared path between the apps. **Chats with Comsend users are not end-to-end encrypted. Comsend keeps a record of everything you send.** Secret Squirrel does not send Comsend the user's own phone number, email address or other Secret Squirrel chats. Do not promise anonymity in mixed chats: content can identify the sender, the `#handle` is the same across chats, profile details shared in a mixed chat can identify them, and the bridge will see network details such as IP addresses. Before adding a Comsend contact or accepting a mixed chat the app shows a plain warning; active mixed chats show **"Not private · recorded by Comsend"** in the header; the Comsend discovery switch is off by default and repeats the warning. Comsend and Secret Squirrel are operated by White Rabbit Project (trading as Comsend). The Comsend bridge is not connected yet.

## 2. Users and identity

**Locked identity model (2026-12-21): handle plus display name, no mandatory phone/email, no recovery.**

- On first launch the app generates a local identity key pair and a unique **handle**. No phone number, email address, address-book access or contact upload is mandatory. Onboarding is deliberately short and simple.
- **Handle — the account address:** an auto-generated random two-word codename displayed with a hash, e.g. `#pinkelephant`. The user can reroll before confirming. If the combination is already taken, a short random numeric suffix is added (e.g. `#pinkelephant47`). After creation the handle is permanent in v1; renaming is not supported because it would break existing links and QR codes.
- **Word list:** a large, filtered list of simple, inoffensive English words; avoid hard-to-spell words and awkward combinations. No user-supplied vanity handles in v1.
- **Display name — the label:** chosen by the user (optional, e.g. `Ian Smillie`), separate from the handle, changeable at any time. Display names are not unique and are not proof of identity; several accounts may share a name. Reserved words such as `Secret Squirrel`, `admin` and `support` are blocked.
- **Avatar:** the user may choose one of the delivered mascot avatars or upload a photo from the phone. Uploaded photos are decoded, oriented, centre-cropped to a 512×512 JPEG, stripped of metadata and stored encrypted in the local vault; the mascot can be restored or the photo removed at any time. Local contacts can also have a local photo avatar. Leaving onboarding deletes an unsaved draft photo immediately, and unreferenced vault media is swept at startup.
- **No recovery or restore:** there is no server-side account recovery, no cloud backup, no recovery kit and no key escrow. The identity and all history exist only on this phone in Secret Squirrel's encrypted local storage. If the phone is lost or reset, if the app's storage is cleared in Android settings, or if the app is uninstalled, the identity, handle and chat history are gone and the handle cannot be reclaimed. The user may separately save/export a copy of chats, media or contacts from Settings; exported files leave Secret Squirrel's protection and there is no in-app restore.
- **One identity per installation:** keys are generated and held in Android Keystore; there is no in-app logout, account switching or "create another identity" button. Creating a new identity requires clearing the app's storage or reinstalling, which destroys the old history and handle.
- **Duplicate-account reduction:** unique handles; one identity per installation; server-side rate limits on new identity creation per IP; on Play installs, Play Integrity / device attestation may throttle repeated new identities without keeping a long-term device identifier; optional invite codes can be enabled if abuse appears. An optional verified phone/email badge (never compulsory, never used for login or recovery) can signal authenticity. A determined person can still wipe and reinstall or use another device; without a mandatory identifier duplicates cannot be eliminated completely.
- **Optional phone and email:** the user may add a phone number and/or email to their profile, each with an independent discoverability switch (default off). The raw values stay encrypted on the device; when discoverability is enabled the directory stores only a keyed lookup hash, not the raw value. Phone and email searches are exact-match only and results show the handle and display name, never the matched phone or email. Phone/email are never used for login or recovery. Email may also be used from the share sheet to send an invite and as an optional reply address on an abuse report.
- **Optional local contact list:** the user may keep an encrypted address book on the device (name, handle, optional phone/email). It is never uploaded in bulk and there is no automatic address-book sync. Searching a saved phone number or email performs an exact lookup only against people who opted in.
- **Nearby discovery (0.2.8, v3 encrypted reveal):** opt-in **Discoverable nearby** switch; while the app is open, same-Wi-Fi UDP probes receive only a one-time random discovery ID and challenge. A reveal request carries a fresh requester ephemeral P-256 key; the discoverable user must explicitly approve before their handle, display name, public key, key fingerprint and mascot avatar key are sent. The approved response is encrypted/authenticated with ephemeral P-256 ECDH + HKDF-SHA256 + AES-256-GCM and signed with the Keystore identity key over a transcript binding the requester's ephemeral key and nonce; tampered, replayed or redirected responses are rejected. Pending requests expire automatically (45 s), challenges are single-use (60 s), replies are rate-limited and no persistent identifier is broadcast. No server, no location permission, nothing leaves the local network. Directory search is live at `https://comsend.com.au/secret-squirrel/api/` for exact `#handle` and (when opted in) display-name, phone or email lookup, with signed registration and signed public cards, four trust labels (**Unverified identity**, **Signed profile**, **Verified contact**, **Identity changed — verification required**), automatic 90-day profile expiry, thread-safe pending-sync retry with UI-callback revalidation, deletion status (directory removal confirmed vs unconfirmed awaiting expiry), no search/IP logs and edge log/WAF exclusion persisted across configuration regeneration with hourly canary alerting.
- **Linking and discovery:** share a handle, QR code or invite link. A QR code or invite link carries the handle plus the identity key fingerprint. Exact `#handle`, phone or email search is available; name search is opt-in per user ("Discoverable by name", default off), exact or partial match, rate-limited per IP (/24 or /64 prefix) and globally, and returns a small set of results showing avatar, display name, handle and one of four distinct trust labels: **Unverified identity** (legacy unsigned/no card), **Signed profile** (valid self-signed card), **Verified contact** (independently confirmed safety number), or **Identity changed — verification required** (saved key changed). There is no public directory, no bulk listing or enumeration endpoint, and searches are not logged by the server or its edge proxy.
- **Friends only (default on):** only contacts explicitly marked as friends or admitted through a valid invite link can start a chat or call. Discovery switches only make a user findable; they do not let strangers connect. Invite links carry a random 128-bit token, expire after 7 days, and can be revoked and replaced (`Revoke & create new invite`). Existing contacts default to friends on upgrade. Removing a friend leaves existing messages readable but blocks new messages and calls until they are added back or an invite is accepted. The local preview enforces this on-device; the relay/directory must enforce the same policy server-side before accepting or delivering a connection.
- **First contact confirmation:** before a new conversation opens, show an "Is this the right person?" screen with avatar, display name, handle, key fingerprint and actions Verify safety number / Scan their code / Start chat / Cancel. Warn that anyone can use any name.
- **Verification:** a 60-digit safety number combining both people's key fingerprints (the same number on both phones; it changes if either key changes), or QR fingerprint. Trust labels are exact and never conflated: **Unverified identity** for legacy/unsigned profiles, **Signed profile** for a valid self-signed profile, **Verified contact** only after independent safety-number confirmation, and **Identity changed — verification required** when a saved contact's key changes until re-verified. Names are labels only.
- **Abuse reporting:** from an open conversation the user can report abuse: choose a reason, add an optional description and optionally provide a reply email. Sending the report causes the app to collect the conversation the reporter has with that account on this phone — messages, photos, voice notes, attachments and call events still present locally — decrypt it locally and attach it to the report for moderator review (encrypted in transit and at rest in the report store). Anything deleted or disappeared and no longer on the phone cannot be included, and there is no server chat history to draw from. The report automatically blocks the reported account from contacting the reporter again: the app blocks locally and the relay enforces a server-side block on that account (handle + identity key). The relay also records the reported account's IP address associated with the report / recent delivery session; that IP is restricted from contacting the reporter and from creating new identities or otherwise evading the block as part of the report policy. Reports are retained only for safety and legal handling; collection happens only on report and there is no continuous monitoring or automatic content scanning. Blocking without a report is local in the app and never contacts the server.
- One primary device per account for the first release; multi-device linking is deferred.

## 3. Core features

### Messaging
- 1:1 text messages with a vetted end-to-end encryption protocol.
- Delivered over a relay that stores only encrypted envelopes and deletes them after delivery or expiry.
- No chats are recorded: there is no server-side history, search index or backup. The only time a conversation is collected for review is when a user files an abuse report; the app then submits the local conversation it has with the reported account.
- Optional disappearing messages with a user-selected timer. Expired messages and their media are removed across all chats while the app is open (checked every 15 seconds and on every screen change) and before any export, preview or abuse-report snapshot.
- Delivery/read receipt visibility controlled by the user; default minimal.
- Blocking is immediate and local in the app (no server round-trip); after a report the relay also enforces the block.

### Photos and attachments
- Camera capture inside the app (no automatic gallery sync).
- Attachments selected through the Android file picker.
- Each attachment encrypted on the device with its own key; encrypted blob uploaded to the relay and deleted after download or expiry.
- Media metadata stripped before encryption unless the user chooses to keep it.

### Voice memos
- Record a voice memo in the app from the conversation composer, up to 5 minutes per note.
- Live waveform while recording, then a review state with play, re-record, optional caption and send.
- Encrypted on the device before upload; deleted from the relay after delivery or expiry.
- Playback in the message bubble with play/pause, waveform seek and speed control; no automatic transcription or recording archive.
- Saving a received voice memo to the phone is an explicit user action only.

### Calls and video
- 1:1 encrypted voice and video calls, app-to-app (peer-to-peer WebRTC) wherever the network allows.
- WebRTC media with DTLS-SRTP; call keys authenticated through the encrypted message channel. The relay/TURN server is used only for call setup/signalling and NAT traversal fallback, never to join or record a call.
- No call recording path in the app or server; no call log uploaded to the server.
- Blocking stops calls and messages in the app; after an abuse report the relay refuses call signalling and message delivery from the reported account/IP.
- Group calls are deferred until after the 1:1 release.

### On-device protection
- **Local message cache:** messages, photos, voice notes, files, call events and contacts are cached only in Secret Squirrel's encrypted private storage on this phone. There is no server copy, cloud backup or hidden second copy.
- Clearing Secret Squirrel's storage in Android settings (or uninstalling the app) deletes the local cache and chat history together with the identity and keys. This is permanent and cannot be undone; only files the user explicitly saved/exported remain.
- Implementation note: keep the local message database and cached media inside Secret Squirrel's private app storage (files directory, not the cache directory, which Android may empty on its own) and do not keep a hidden archive elsewhere on the device. If the local store is cleared, the next launch starts as a new identity with no history.
- Local message database encrypted at rest; keys protected by Android Keystore. Media is encrypted under the same storage. Voice notes are recorded into memory and played from memory, so they never touch disk unencrypted. The one exception is a photo from the system camera, which the camera app must write to a file: it goes in a dedicated folder (the only one the FileProvider exposes), is deleted as soon as it is encrypted, and the folder is swept on every launch.
- `FLAG_SECURE` screen-capture protection.
- App lock with biometric or device credential.
- Cloud backup and device transfer disabled.
- No analytics, advertising or crash reporting that includes message content.

## 4. Privacy requirements

- No mandatory phone number, email, contact list or address-book access; no automatic contact upload or bulk sync.
- Optional profile phone/email with independent discoverability switches (default off). Raw values stay encrypted on device; when enabled, the directory stores only a keyed lookup hash mapped to the handle.
- Optional local contact list stays encrypted on the device and is never uploaded in bulk.
- Name search is opt-in and default off; exact-handle, phone and email lookups are rate-limited by IP, prefix and globally; no public directory, no bulk enumeration, no server-side search logs, and the edge proxy redacts/excludes the API from access logs and WAF body inspection.
- Directory stores only the handle, public identity key, fingerprint, public identity card signature, opt-in discoverability flags, and the display name only when the user enables name search; profiles expire after 90 days without refresh, and there is no raw phone number, email or contact graph.
- Relay keeps only undelivered encrypted envelopes and minimal routing metadata; deletes on delivery or expiry.
- No plaintext, message content, call content or contact graph in routine server logs. The sole exception is an abuse report: the reporter's local conversation with the reported account, the report details and the reported account's recorded IP are stored in the report evidence store for review.
- Push wake messages contain no message content; UnifiedPush with a self-hosted ntfy server is preferred, with FCM only as an explicit fallback.
- No server-side key escrow, no account recovery, no cloud backup and no restore.
- Abuse reports: the reporting app collects the local conversation with the reported account (whatever remains on the phone), blocks the account locally and triggers a relay-side block; the relay records the reported account's IP address and restricts it from contacting the reporter and from creating new identities/evading the block. Reports are retained only for safety and legal handling; no automatic content scanning and no routine chat recording.
- No recording or retention of call audio or video; calls are app-to-app and the server never joins them.
- Normal blocking is local to the app; server-side blocking/IP restriction applies only after a report.
- Clear retention statement: local history is cached only in the app's encrypted storage on the user's device; clearing the app's storage in Android settings, uninstalling the app, or wiping the phone deletes it. The server keeps no archive except report snapshots. Any export or saved copy is the user's own responsibility and is outside Secret Squirrel's protection.

## 5. Out of scope for the first release

- Group messaging and group calls
- Multi-device sync
- Account recovery, backup/restore, password reset or cloud key escrow
- Mandatory phone-number or email registration or verification
- Automatic address-book upload or bulk contact discovery
- Routine server-side chat archives, call recording, message scanning or routine IP logging
- Tor / anonymity-network transport
- Cross-app identity or shared contacts with Comsend
- Desktop or web clients

## 6. Open decisions

1. **Encryption protocol:** Signal-style double ratchet (copyleft implementations) versus Matrix/MLS (permissive-friendly). Must be vetted and not home-grown.
2. **Licence:** to be fixed before public source publication and aligned with the chosen protocol and media libraries.
3. **Push transport:** self-hosted UnifiedPush/ntfy versus FCM fallback policy.
4. **Group calls:** mesh versus SFU with frame-level encryption, deferred.
5. **Release signing and Play App Signing:** key custody and rotation plan.
6. **Branding and icon:** app icon, feature graphic and store listing copy.
7. **Handle generation details:** word-list size, suffix length, reroll limit and search rate limits.
8. **Duplicate-account throttling:** Play Integrity/device-attestation limits versus optional invite codes; choose the default and fallback for sideloaded installs.
9. **Optional phone/email lookup:** normalization, keyed-hash scheme and rate limits.
10. **Abuse reports:** moderation workflow, report/evidence retention period, optional reply email handling, and how the relay captures the reported account's recent/current IP for the report.
11. **Reported-IP restriction:** scope and duration — blocked from contacting the reporter only, or also blocked from new identities/service for a period; how to handle shared NAT/CGNAT and VPN evasion.

See [UI-UX-SPEC.md](UI-UX-SPEC.md) for the complete screen list, visual design system,
voice memo flow, accessibility requirements and copy tone, and
[BRAND-AND-ASSETS.md](BRAND-AND-ASSETS.md) for the mascot, icon set, illustrations and
Play Store asset checklist.
