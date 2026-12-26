# Secret Squirrel — threat model

**Status:** draft for the 0.2.8 local-first preview (directory search is live; the message relay and transport are not implemented yet).

**0.4.1 update — MLS messaging and group chats (26 Dec 2026):** encrypted one-to-one text messaging and multi-person MLS group chats (RFC 9420, OpenMLS 0.9.2; up to 16 members per group, up to 8 encrypted chats per identity) are live over the `secret.comsend.com.au` relay. Undelivered ciphertext envelopes expire after 7 days. Group names are chosen locally and never sent to the relay. From 0.4.1, MLS group state and ratchets are stored on the phone in a Rust-owned transactional SQLCipher database; its random 32-byte database key is wrapped by Android Keystore AES-256-GCM, and the 0.4.0 sealed state blob is migrated once and deleted. **Group membership is inferable from envelope fan-out:** the relay sees one envelope per recipient per group message (from/to handles, size and timing), so it can tell which handles belong to a group, roughly how many members it has and when membership changes, even though it cannot read message content, group names or MLS keys.

**Friends only and invite links (0.2.5):** the threat is an unsolicited connection, message or call from someone the user has not chosen. Controls:

- **Friends only is on by default.** Only a contact marked `isFriend` or admitted through an active invite (`invited`) may start a chat or call; blocked always wins. Existing contacts load as friends on upgrade so upgrades are not cut off. Discovery switches only make a user findable and never bypass Friends only.
- **Invite links** carry a random 128-bit token and a 7-day expiry, stored encrypted in the vault. `Revoke & create new invite` revokes all active grants and issues a new token. Expired, revoked and malformed token links must be rejected; in this preview the app rejects expired/malformed links locally.
- **UI enforcement:** non-friends trigger an Add friend prompt before a chat or call; an existing conversation becomes read-only with an Add friend action; contact rows show Friend, Invited or "Friends only · can't connect"; the Settings switch and Contact settings Friend toggle control the policy.
- **Limitations:** this build has no relay/network, so the policy is enforced only on-device and by the app UI. A modified client could bypass local UI checks. The future directory/relay must enforce Friends only, friend status and invite expiry server-side before accepting registration/lookup/delivery, and must not treat possession of a handle as permission to connect. An active invite link is a bearer token: anyone who obtains it before expiry can use it, so share it privately and revoke/replace it if leaked.

**Directory and nearby search (0.2.8):** the Secret Squirrel directory at `https://comsend.com.au/secret-squirrel/api/` is connected for people search only.

- **Enumeration and scraping:** exact `#handle` lookup is always available; display-name search requires the profile's Discoverable by name switch and at least two characters, returns at most 20 results, and is limited in memory to 30 requests/minute per IP, 120/minute per IPv4 /24 or IPv6 /64 prefix, and 600/minute globally. Phone and email are exact-match only and only for profiles that opted in. There is no bulk listing and no contact upload. The directory service stores no search log or client IP, and the edge and web proxies redact/exclude the API from normal access logs, error logs and CrowdSec/ModSecurity WAF body inspection. HAProxy/nginx guards reapply those exclusions after configuration regeneration, and an hourly synthetic privacy-canary test alerts if redaction disappears while retaining request validation/resource limits and privacy-preserving monitoring.
- **Impersonation and handle takeover:** registration and updates, plus a separate public identity card, are signed by the Android Keystore ECDSA P-256 identity key, and the server checks that the fingerprint matches the submitted public key. A different key cannot overwrite an existing handle. Search results carry the signed public card; clients verify it locally and drop invalid signatures. Trust labels are distinct: **Unverified identity** (legacy unsigned/no card), **Signed profile** (valid self-signed card), **Verified contact** (independently confirmed safety number), and **Identity changed — verification required** (saved key changed). Display names remain non-unique; safety-number verification is the trust anchor, and a changed key on a saved contact requires explicit confirmation.
- **Directory data minimisation and deletion:** the directory stores handle, public key, fingerprint, optional mascot avatar key, discovery flags, the public card signature, the display name only when name discovery is on, and HMAC-SHA256 phone/email hashes only when that discovery is on. Raw phone/email values are not stored or logged. Profiles expire after 90 days without a signed refresh and are purged by the service; an explicit identity deletion immediately wipes the local identity, attempts signed removal, and reports directory removal confirmed or unconfirmed awaiting automatic expiry. The client persists a pending-sync flag until the directory confirms a discovery/profile change; completion callbacks revalidate the thread-safe generation and identity epoch immediately before clearing the flag, so delayed responses cannot override newer privacy changes or deletion. Operational backups are root-only snapshots retained for at most 30 days, and restored snapshots purge expired rows on startup; a deleted or expired row may remain in an older snapshot until rotated out. A compromised directory cannot read chats or decrypt message content.
- **Nearby discovery (v3):** opt-in and off by default; probes receive only a one-time random discovery ID and challenge, never the handle, display name, fingerprint or mascot avatar key. A reveal request carries a fresh requester ephemeral P-256 public key. The discoverable user must approve before the identity is sent; the approved response is encrypted and authenticated with ephemeral P-256 ECDH + HKDF-SHA256 + AES-256-GCM and signed with the Keystore identity key over a transcript binding the requester's ephemeral key and nonce. Tampered, replayed, misdirected or wrong-key responses fail authentication; plaintext identity data is not exposed on the wire. Challenges are single-use (60-second expiry), prompts expire after 45 seconds and replies are rate-limited. A local attacker can still attempt to spam reveal prompts or block/interfere with UDP; explicit approval, first-contact confirmation and safety-number verification mitigate this. Same-network client isolation blocks discovery; nothing leaves the local network. No location permission is used.
- **Limitations:** the directory is a search service, not a relay; enforcement of Friends only and blocks remains for the message relay. IP rate limiting is best-effort behind NAT/CGNAT and resets when the service restarts.

**Transport pinning (0.2.8):** `res/xml/network_security_config.xml` and `CertificatePinner.kt` pin `white-rabbit.com.au` and `comsend.com.au` (including subdomains) to SHA-256 SPKI hashes of the Let's Encrypt ISRG Root X2 (primary) and ISRG Root X1 (backup) roots, with cleartext traffic disabled and a pin-set expiry of 2027-12-31. Android applies the platform pin set, and `CertificatePinner.pinnedSocketFactory()` enforces the same pins fail-closed on the directory connection: a mismatch, or any pinned connection after the expiry until the pin set is rotated, is rejected rather than falling back to normal CA trust. Root pinning is CA-set pinning until a dedicated relay endpoint exists; the relay deployment must add a leaf or intermediate SPKI pin and keep a backup pin, per the `SECURITY.md` rotation plan. Pinning limits the damage of a mis-issued certificate from another CA but does not protect a compromised device or a compromised Let's Encrypt account.

**Comsend mixed chats (opt-in):** Secret Squirrel ↔ Secret Squirrel is designed to be end-to-end encrypted with no records once the transport is connected (not connected in this preview). Mixed chats with Comsend are different and are opt-in only:

- **Not end-to-end encrypted:** **chats with Comsend users are not end-to-end encrypted. Comsend keeps a record of everything you send** — messages, photos, files, voice notes and other content in the mixed chat.
- **What Secret Squirrel withholds:** Secret Squirrel does not send Comsend the user's own phone number, email address or other Secret Squirrel chats. Do not claim or promise anonymity: what a user sends can identify them by content, the `#handle` links their mixed chats to the same account, profile details shared in a mixed chat (display name, photo) can identify them, and the Comsend bridge will see network details such as IP addresses needed to deliver messages.
- **UI controls:** before adding a Comsend contact or accepting a mixed chat the app shows a plain warning ("Chats with Comsend users are not end-to-end encrypted. Comsend keeps a record of everything you send."); an active mixed chat shows **"Not private · recorded by Comsend"** in the header and contact screens; the Comsend discovery switch is off by default and repeats the warning; adding the contact or toggling discovery on requires confirming the warning.
- **Operator and records:** Comsend and Secret Squirrel are operated by White Rabbit Project (trading as Comsend), so mixed-chat records are held by the same operator. The Terms & conditions and published policy pages state this plainly. Legal/consumer-law review is recommended before launch; do not rely on Terms-only disclosure for mixed chats.
- **Bridge not connected:** this build has no Comsend bridge (internet access is used for the people-search directory and opt-in local nearby discovery only). Any future bridge must implement Comsend-side recording, withhold only the data listed above, and preserve these UI warnings.

## 1. Assets

- Message content, photos, attachments and call media
- Identity keys and device private keys
- Local message history and contact names
- Handles, display names and the mapping between them (identity-directory metadata)
- Optional profile phone/email, optional local contact list and optional abuse-report details
- Communication metadata: who contacted whom, when, message sizes, IP addresses
- Abuse-report snapshot (the reporter's local conversation with the reported account) and the reported account's recorded IP address
- Verification material

## 2. Adversaries

| Adversary | Capability | Required outcome |
|---|---|---|
| Network observer | Sees traffic between device and relay or TURN; can drop, delay or correlate | Cannot read content; learns only unavoidable traffic metadata |
| Relay operator | Stores and forwards encrypted envelopes; sees routing and timing metadata; on a report records the reported account's IP and enforces the block | Cannot read content or retain chat history normally; no IP logging except for a report; cannot record calls; only the reporter's explicitly submitted conversation snapshot leaves E2EE |
| Malicious correspondent | Controls their device and messages | Cannot impersonate another identity without a key-change warning; safety-number verification available |
| Directory scraper / enumerator | Tries to enumerate handles, names, phones or emails | Name/phone/email search is opt-in and default off; exact lookups are rate-limited; no bulk listing and no search logs; only keyed hashes stored for optional phone/email |
| Impersonator | Copies another person's display name | Display names are not identity; handle plus safety-number verification, verified state and first-contact warning; reserved names blocked |
| Duplicate-account / spam operator | Mass-creates identities or reinstall accounts | One identity per installation; server rate limits and optional Play Integrity throttling/invite codes; determined duplicates cannot be fully prevented without a mandatory identifier |
| Report moderator | Receives abuse reports, the reporter's local conversation with the reported account, report details and the reported IP | Sees only the conversation snapshot the reporting app collected plus submitted details/IP; no automatic content scanning; reports retained only for safety/legal handling |
| Reported abuser evading a block | Tries to contact the reporter again, reinstall or create a new identity, or change IP via VPN | Server-side block on the reported account (handle + key) plus reporter-side local block; reported IP recorded and restricted from contacting the reporter and from new identities; rate limits and optional attestation; VPN/shared-NAT limitations documented |
| Device thief | Has the unlocked or locked phone | Local database encrypted; app lock; no plaintext backups or cloud copies; no recovery |
| Compromised endpoint | Malware or hostile OS on the device | Explicitly outside the guarantee; document clearly |
| Passive observer of push service | Sees push delivery metadata | Push wake carries no message content; self-hosted push preferred |

## 3. Security properties targeted

- End-to-end confidentiality and integrity for messages, attachments and 1:1 call media.
- Forward secrecy and post-compromise recovery according to the chosen vetted protocol.
- No server-side message archive, call recording or routine content logging. The sole content exception is an abuse report: the reporting app collects the local conversation it has with the reported account and submits it for review.
- Calls are app-to-app (peer-to-peer WebRTC) wherever possible; the relay/TURN server only helps with signalling/NAT traversal and never joins or records a call.
- Blocking is local in the app and immediate; only an abuse report triggers a server-side block on the reported account plus recording/restricting the reported IP.
- No account recovery, cloud backup, restore or key escrow: local-only by design.
- Minimal metadata: no mandatory phone/email/contact upload; optional phone/email only with explicit opt-in and keyed-hash lookup; no address book upload and no persistent call log on the server. No routine IP logging; reported-account IP is recorded only on a report.
- Minimal directory: handle and public key only; display name and optional phone/email exposed only when the user opts in; no public list, no bulk enumeration and no search logging.
- Authenticated key exchange with visible key-change warnings and out-of-band verification; display names are labels, not identity.
- Local data protected at rest by Android Keystore-backed keys and an app lock.
- No plaintext in cloud backup or device transfer.
- User-initiated exports and abuse reports are explicit; exported files leave protection; a report snapshot is one-sided (only the reporter's copy on that phone) and only happens on report.

## 4. Assumptions

- The Android operating system and Keystore are not compromised.
- Users who face high-risk adversaries verify safety numbers out of band.
- The relay server is operated honestly for availability and deletion, but is not trusted for confidentiality.
- The device clock is approximately correct; expiry enforcement is best-effort against a modified client.
- Users accept that losing the phone, clearing Secret Squirrel's storage in Android settings, or uninstalling/reinstalling the app destroys the identity and all cached history; there is no recovery.
- Report moderators are trusted to review submitted conversation snapshots and reported IP addresses only for safety/legal handling.
- A report can contain only what still exists on the reporting phone; deleted, disappeared or never-received messages cannot be recovered from the server.

## 5. Known limitations and non-goals

- End-to-end encryption does not hide traffic analysis, IP addresses from the relay or TURN server, or device-level compromise.
- A relay can observe that a connection exists and approximate message sizes and timing, even when content is encrypted.
- **Group membership is inferable from envelope fan-out.** For every group message the relay delivers one envelope per recipient, so it sees the from/to handles, sizes and timing and can infer which handles belong to a group, roughly group size and membership changes. Group names are local-only and never sent; message content and MLS keys are opaque to the relay.
- **Bearer metadata (0.4.2–0.4.4).** The route policy (Auto / Prefer LoRa / Internet only) is enforced on-device: Auto tries the relay first and falls back to LoRa only for a short one-to-one application envelope when the relay send fails and a radio is connected; **Internet only never falls back to LoRa, and group chats never use LoRa** (group messages are excluded from fallback). From 0.4.4 the current preference is re-read for every outbox envelope before any radio use: a message queued under Prefer LoRa is sent via the relay if the user switches to Internet only, and `sendViaLoRa` also fails closed if the current policy is Internet only. A LoRa hand-off is recorded as `LORA_SENT` ("Sent via LoRa") and stays in the outbox for retry until the recipient's delivery receipt arrives; it is not reported as relay accepted or delivered on local radio hand-off. A LoRa transmission is a local broadcast: anyone within radio range (and anyone with access to the companion radio's channel) can observe that a transmission occurred, its size, timing, fragmentation and the Meshtastic/MeshCore node identifiers, and the MLS envelope header on that route carries sender/recipient handles, message id, kind and identity epoch in clear — only the message payload is MLS-encrypted. LoRa is therefore not metadata-private; use it only where that exposure is acceptable. 0.4.2 does not hop LoRa RF channels (fixed channel) and does not hop between bearers mid-message.
- **HF experimental transport — withheld from release (since 0.4.2 groundwork).** Encrypted payload delivery has not demonstrated sufficient reliability under test conditions; further validation is required before integration into production. This is a bandwidth decision: the current HF approach is not utilising the correct frequencies for the payload required for encryption over HF. With a suitable HF stack it would be a good option; external testing on a separate stack from 5 W to 50 W worked well and was very secure, with rotating encryption and a required sync exchange. TEKs and KEKs must be handled separately: even where broadcasting TEKs is convenient, shipping KEKs over the same device that is doing the encrypting is not good practice; KEK/TEK rotation can be programmed by a firmware update, otherwise rotate KEK daily at 10:00 and TEK every 2 hours. The app includes only the HF-first hopping engine (MLS-exporter hop key, slot clock, keyed schedule, channel quality/mask, HF channel-plan placeholder) and the `HF` bearer placeholder; no HF radio stack exists, `HF` is never selected for live traffic, and there is no claim of HF transmit/receive, anti-jam or frequency-hopping capability.
- **LoRa limits (0.4.2).** Only short one-to-one application texts between already-paired contacts on the same build/radio family are eligible (≤ 2048 UTF-8 bytes, fixed channel); group chat, welcomes, commits and proposals remain internet-only. Delivery receipts follow the incoming envelope's route, so a LoRa receipt is also broadcast. LoRa delivery has no store-and-forward or receipt guarantee; the radio peer must be connected and listening.
- Push services may see device tokens and wake times; this is why self-hosted UnifiedPush is preferred.
- No claim of plausible deniability or anonymity against a global passive adversary in the first release.
- **Top Secret (embedded Tor) is not connected to message routing.** The app can start an embedded Tor client and show its status (0.3.4+ testing slice), but onion-gateway routing is not connected yet: messages still use the standard internet route and the relay sees the connection IP. There is no VPN mode.
- Messages are cached only in the app's encrypted local storage. There is no cloud or server copy to restore.
- No recovery: losing the device, clearing the app's storage or uninstalling/reinstalling permanently loses the identity, handle and local history; only user-exported files survive.
- Duplicate accounts cannot be eliminated without a mandatory phone/email or identity proof; one-identity-per-install, rate limits and optional attestation are friction only.
- Display names are not unique and can be copied; safety-number verification is the trust anchor.
- Exact-handle lookup can confirm whether a known handle exists; optional phone/email discoverability similarly confirms a match to someone who already knows the value.
- Optional phone/email fields and local contacts increase the sensitive data on the device; they are encrypted at rest and never uploaded in bulk.
- Abuse reports collect the conversation the reporter has on the phone with the reported account (one side only) and send it to moderators; E2EE does not protect reported content from those moderators, and deleted/disappeared messages are not recoverable.
- A report snapshot can expose the reporter's own messages and any personal details in the conversation, not just the reported person's.
- Reported-IP restriction is best-effort: shared NAT/CGNAT or a household IP can affect innocent users, and a determined abuser can evade it with a VPN or new IP; IP restrictions are not identity.
- Server-side blocking applies only after a report; ordinary local blocking can be bypassed only by the blocked party creating a new identity (limited by rate limits/attestation).
- No protection if the user saves, exports, screenshots or shares content outside the app; saved copies are outside Secret Squirrel's protection.
- The server does not record calls; the app provides no recording feature.

## 6. Open questions

1. Which vetted protocol and library satisfy both the security and licence requirements?
2. How are group keys managed if group messaging is added later?
3. What is the relay retention window for undelivered envelopes, and how is deletion verified?
4. What abuse-report retention period and moderation workflow keep reports useful without becoming a content archive?
5. What duplicate-account throttling (Play Integrity, rate limits, invite codes) works without a mandatory identifier and without harming sideloaded users?
6. What word-list size, suffix length and search rate limits make handle enumeration impractical without making handles ugly?
7. What keyed-hash scheme and rate limits should protect optional phone/email lookup values?
8. How long and how broadly should a reported IP be restricted (reporter-only contact vs new identities/service-wide), and how should the relay capture a recent IP for the reported account without routine IP logging?
9. Should the reporting app always attach the full local conversation with the reported account, or let the reporter preview/redact their own personal messages before sending?
