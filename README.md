# Secret Squirrel

Private messaging, calls, photos and attachments for Android. Production is 0.4.5 (27) on Google Play: encrypted one-to-one text messaging and multi-person group chats over the internet (OpenMLS, RFC 9420), plus testing slices for Top Secret (embedded Tor) and a LoRa radio link (Meshtastic + MeshCore) that can carry short encrypted one-to-one texts. HF experimental transport is withheld from release: encrypted payload delivery has not demonstrated sufficient reliability under test conditions, and further validation is required before integration into production. 0.4.2 added only the HF-first channel-hopping engine and bearer placeholder as groundwork, with no live HF radio; 0.4.3 tightened LoRa fallback/delivery-state handling, the Top Secret disclosure and Android lint. 0.4.4 made the production messaging profile a mandatory CI job on `main`, fixed production-profile lint/UniFFI cleaner issues and rechecked the route preference before any radio transmission. 0.4.5 fixes group membership delivery and outbox blocking, purges deleted/disappearing/left-group message copies from the MLS ledger, supports multiple private chats with correct private routing, clears the Verified shield on an unchecked MLS key, authenticates MLS senders against envelope headers, and corrects the terms and Android 10/11 location-permission privacy disclosure. The 0.4.x line is active development.

## Release status

| Channel | Git ref | Version | What it is |
|---|---|---|---|
| **Production** | `main`, tag `v0.4.5` | **0.4.5 (27)** on Play production | Encrypted one-to-one text and multi-person group chats (up to 16 members, up to 8 encrypted chats per identity) over the internet (OpenMLS, RFC 9420; push wakes; three-node failover; relay-synced blocks); MLS state in a Rust-owned transactional SQLCipher database; secret.comsend.com.au only. 0.4.2 added route selection (Auto / Prefer LoRa / Internet only) for short one-to-one texts over a LoRa radio (fixed channel, 2048-byte cap), plus the HF-first channel-hopping engine and bearer placeholder as groundwork; HF experimental transport is withheld from release (see [HF experimental transport (withheld from release)](#hf-experimental-transport-withheld-from-release); no live HF radio). 0.4.3 restricted LoRa fallback to eligible one-to-one texts, added a `LORA_SENT` state with outbox retry until a delivery receipt, and made the Top Secret disclosure explicit that routing is not connected yet. 0.4.4 rechecks current policy at flush time before radio use and requires the production messaging profile in CI on `main` with all candidate instrumentation. 0.4.5 delivers and acknowledges group commit/proposal notices, rotates the group epoch on removal and notifies the removed member, isolates per-envelope outbox failures, supports multiple private chats with incoming private messages kept out of group chats, purges deleted/disappearing/left-group ledger copies, clears the Verified shield on a new unchecked key, authenticates MLS senders against envelope headers, and corrects terms/privacy claims. Testing slices: Top Secret (embedded Tor) switch + status; LoRa radio. No in-app agree screens. |
| **Testing (beta / internal)** | same commit as production | 0.4.5 (27) | Same build on Play open testing (beta) and internal testing. |
| **Feature branches** | `development/0.4.5-fixes` | 0.4.5 fixes | Group control delivery/removal, ledger purge and plaintext scrubbing, multiple private chats, Verified shield reset, authenticated MLS sender headers, terms/privacy corrections. Earlier branches: `development/0.4.4-fixes`, `development/0.4.3-fixes`, `development/0.4.2-radio-hopping`. |
| **Frozen 0.2.8 preview** | `release/0.2.8`, tag `v0.2.8` (`6bef9a4`) | 0.2.8 (10) | Local-first preview: encrypted on-device vault, local chats, directory search and Nearby discovery. No message relay. |
| **Tor lab / experiments** | `development/0.3.0-torlab`, `experiment/*` | lab only | Tor text lab, offline connectivity and other experiments — not released. |

- **App name:** Secret Squirrel
- **Package:** `au.com.whiterabbit.secretsquirrels`
- **Production status:** 0.4.5 (27) on Google Play production (also beta and internal) — encrypted one-to-one text messaging and multi-person group chats (up to 16 members, up to 8 encrypted chats per identity) over the internet with OpenMLS (RFC 9420), automatic key exchange, content-free push wakes with a 15-minute fallback, three-node Australian relay/directory failover, relay-synced blocks, a 60-digit safety number, and secret.comsend.com.au only (certificate pinning for secret.comsend.com.au only). From 0.4.1, MLS group state and ratchets live in a Rust-owned transactional SQLCipher database on the phone; its random 32-byte key is wrapped by Android Keystore AES-256-GCM, and the 0.4.0 sealed state blob is migrated once and deleted. From 0.4.2, a route policy (Auto by default; optional Prefer LoRa or Internet only) lets short one-to-one encrypted texts travel as MLS ciphertext over a connected LoRa radio (Meshtastic/MeshCore, fixed channel — no RF channel hopping) with relay fallback; group chat, welcomes and commits stay internet-only, receipts follow the incoming route, and LoRa text is capped at 2048 bytes. From 0.4.3, LoRa fallback is restricted to eligible one-to-one application texts only (Internet only and group chats never fall back), a LoRa hand-off records `LORA_SENT` and remains in the outbox until a delivery receipt or 60-second retry, and Top Secret clearly states that the embedded Tor client starts but onion-gateway routing is not connected yet (messages still use the standard internet route). From 0.4.4, the current route preference is re-read for every outbox envelope before any radio use: `Internet only` never touches LoRa, including messages queued while `Prefer LoRa` was selected, and the production messaging profile is verified by a mandatory CI job on `main`. From 0.4.5, group add/remove/leave control notices (`commit`/`proposal`) are accepted by the client and relay and acknowledged after processing; removing a member sends the Commit to every other member including the removed member, rotates the epoch for the remaining members and makes the removed member drop its local group state and messages. One failed envelope no longer blocks messages queued behind it. Multiple private chats are supported (one direct MLS group per contact); incoming private messages route to the private contact chat and inherit its disappearing timer. Deleted conversations, expired disappearing messages and left/removed groups purge their MLS ledger and queue copies; outbound plaintext is not stored and inbound plaintext is scrubbed after import/read. The Verified shield clears whenever an unchecked MLS key arrives, and MLS sender leaf identity is checked against the envelope sender handle/fingerprint (blocking spoofed sender names over LoRa). On Android 10/11 the location permission required for LoRa Bluetooth scanning is explicitly disclosed as not used for location. HF experimental transport is withheld from release: encrypted payload delivery has not demonstrated sufficient reliability under test conditions, further validation is required before integration into production, and TEKs/KEKs must be handled separately; the app contains only the HF-first channel-hopping engine and bearer placeholder and there is no HF radio stack. Testing slices in the same build: Settings → Top Secret (embedded Tor client, status only — onion gateway routing not connected yet) and Settings → LoRa radio (Meshtastic + MeshCore companion radios over BLE; lab test messages and encrypted text route; LoRa hardware required).
- **Development strategy:** `docs/ROADMAP-TO-SIGNAL.md` (stage acceptance criteria and 16-loop mapping) and `docs/adr/0001-e2ee-protocol-library.md` (E2EE library/licence decision gate).
- **Platform:** Android 10+ (minSdk 29), compile/target SDK 36
- **Licence:** [Business Source License 1.1](LICENSE) (Change License: MIT on 2030-12-26)
- **Source:** https://github.com/smillie79/secret-squirrel-android
- **Policies:** https://secret.comsend.com.au/

## Purpose

Secret Squirrel is a separate, private messaging app for conversations that should leave no server-side record: messages, photos taken in the app, attachments, voice calls and video calls, with no recording and no back-to-base archive. Production 0.4.x uses OpenMLS (RFC 9420) over HTTPS to the Secret Squirrel relay for end-to-end encrypted one-to-one and group text; the frozen 0.2.8 preview remains local-only without a message relay. It does not require a phone number, email address or contact upload. The only published static APK security assessment covers 0.3.2 (15), not 0.4.x; see [Security assessment](#security-assessment) below.

It has its own identity, keys, contact list and local vault, separate from Comsend. Users may opt in to mixed Secret Squirrel ↔ Comsend chats once the Comsend bridge exists; the bridge is a shared path between the two apps. **Chats with Comsend users are not end-to-end encrypted. Comsend keeps a record of everything you send.** Secret Squirrel does not send Comsend your own phone number, email address or other Secret Squirrel chats. Do not rely on anonymity in a mixed chat: what you send can identify you, your `#handle` is the same across chats, and the bridge will see network details needed to deliver messages. The app warns before adding a Comsend contact or accepting a mixed chat, shows **"Not private · recorded by Comsend"** in the chat header, and repeats the warning on the Comsend discovery switch. See the [Terms & conditions](https://comsend.com.au/secret-squirrel/terms/) and [Comsend mixed chats notice](https://comsend.com.au/secret-squirrel/comsend-mixed-chats/).

## Screenshots

| Your identity | Private chat | Chats |
|---|---|---|
| ![Secret Squirrel identity](docs/screenshots/01-identity.png) | ![Private chat preview](docs/screenshots/02-chat.png) | ![Chats list](docs/screenshots/03-chats.png) |

| Calls | Settings & policies | Comsend warning |
|---|---|---|
| ![Calls screen](docs/screenshots/04-calls.png) | ![Settings and privacy](docs/screenshots/05-settings.png) | ![Comsend mixed-chat warning](docs/screenshots/06-comsend-warning.png) |

## Security architecture (production 0.4.x, inherited from the 0.2.8 local vault)

- The local vault (identity, settings, contacts, chats, call history and reports) is encrypted with AES-256-GCM using a key held in Android Keystore, and stored only in the app's private files directory (removed by "Clear storage" or uninstalling, not by "Clear cache"). Attached media is encrypted with the same Keystore key.
- Clearing Secret Squirrel's storage in Android settings, or uninstalling the app, deletes the local chat history, media and identity together. There is no server copy, cloud backup or recovery.
- The identity key pair is generated in Android Keystore (EC P-256); only its public SHA-256 fingerprint is stored in the vault.
- Uploaded avatar photos (profile and local contacts) are decoded, oriented, centre-cropped to 512×512 JPEG (metadata stripped) and stored in encrypted vault media; the mascot avatars remain available and can be restored at any time. A photo chosen during onboarding is deleted if onboarding is abandoned, and unreferenced vault media is swept at startup.
- Chats and media are encrypted with a random per-vault data key (AES-256-GCM); the whole vault file is then sealed again with the Android Keystore key. With app lock on, the data key is wrapped with a key derived from the 6-digit PIN (PBKDF2-HMAC-SHA256, 310,000 iterations, random salt), so the vault cannot be opened without the PIN. After 4 wrong PINs the unlock screen locks for 30 seconds, doubling up to 1 hour. An optional setting (off by default) erases everything after 10 wrong PINs in a row; changing or turning off the PIN asks for the current one. No PIN hint or recovery question.
- Cloud backup and device transfer are disabled (`allowBackup="false"` and all domains excluded from extraction rules).
- Cleartext traffic is disabled (`usesCleartextTraffic="false"`). `res/xml/network_security_config.xml` pins `white-rabbit.com.au` and `comsend.com.au` (including subdomains) to the Let's Encrypt ISRG Root X2 and ISRG Root X1 SPKI SHA-256 hashes with a pin-set expiry of 2027-12-31; `CertificatePinner.kt` mirrors the policy and has unit tests. Android applies the platform pin set, and `CertificatePinner.pinnedSocketFactory()` enforces the same pins on the directory connection fail-closed: a mismatch, or any connection after 2027-12-31 until the pin set is rotated, is refused. This remains CA-root pinning until a dedicated relay endpoint exists. The app requests `INTERNET` for the directory, the encrypted message relay (`secret.comsend.com.au`) and opt-in same-Wi-Fi nearby discovery; it has no location or contacts permission. The production relay is live across three Australian nodes and carries opaque MLS ciphertext only, deleted on acknowledgement or after 7 days.
- **Directory (people search):** the app registers its `#handle`, public key fingerprint, optional mascot avatar key, opt-in discovery flags and a self-signed public identity card with the Secret Squirrel directory at `https://comsend.com.au/secret-squirrel/api/v1/` using ECDSA P-256 signatures from the Android Keystore identity key. Display name is stored only when Discoverable by name is on; phone and email are sent only when their switch is on and stored only as HMAC-SHA256 lookup hashes, with `+61` and leading-`0` Australian phone forms treated as equivalent. Profiles expire automatically after 90 days without refresh. Identity deletion (including Forgot PIN from a cold-start locked vault and automatic PIN-failure erasure) runs asynchronously with a visible pending state, attempts signed removal before local keys are destroyed, and reports removed, already absent, unconfirmed, unavailable, or not applicable. A locked vault uses key-only signed removal because the handle is encrypted; unconfirmed or unavailable outcomes warn that the profile expires within 90 days. The local wipe runs on an IO dispatcher and verifies vault/media/temporary file removal and absence of both Keystore key aliases before reporting success; failures list remaining items and keep a persistent cleanup marker so startup resumes the wipe before opening any old vault. When the marker cannot be saved, deletion does not start and local data is left untouched. A lone `.new` sidecar from an interrupted marker write is treated as uncommitted and removed on startup; committed base or `.bak` markers still block onboarding and recover the wipe. Any failed or interrupted cleanup replaces onboarding with a dedicated retry screen until a fully verified wipe completes, so a later startup recovery cannot erase a newly created identity; Nearby discovery is also stopped while cleanup is blocked. Discovery/profile changes are tracked as pending until the directory confirms them and retry from app launch, unlock and while the app is open; a thread-safe coordinator revalidates the sync generation and identity epoch inside the UI completion callback before clearing pending state. Handle collisions receive a bounded suffixed retry instead of retrying forever. Search results use exact trust labels: **Unverified identity**, **Signed profile**, **Verified contact**, or **Identity changed — verification required**; photo-avatar profiles are verified against the raw signed avatar value so their signed cards are not dropped. Search queries, request bodies, client IP addresses and error-log lines are excluded from edge/web logs and the CrowdSec/ModSecurity WAF body inspection; an hourly synthetic privacy canary alerts if redaction disappears, and guards persist the exclusions across HAProxy/nginx regeneration. The directory service itself stores no search or IP logs. Rate limits and request validation/resource limits cover per-IP, per-/24 or /64 prefix and global windows.
- **Nearby discovery (off by default, v3):** while the app is open, a user who turns on Discoverable nearby answers UDP probes on the local network with only a one-time random discovery ID and challenge. A requester can then ask to reveal their identity, sending a fresh one-time ephemeral P-256 public key; the discoverable user must explicitly approve the request before their handle, display name, public key, fingerprint and mascot avatar key are sent. The approved response is encrypted and authenticated with ephemeral P-256 ECDH + HKDF-SHA256 + AES-256-GCM and signed by the identity key over a transcript binding the requester's ephemeral key and nonce; tampered, replayed or misdirected responses are rejected. Pending requests expire after 45 seconds, challenges are single-use, replies are rate-limited, and no persistent identifier is broadcast. No server or location permission is involved; nothing leaves the local network.
- Screenshot and screen-recording protection (`FLAG_SECURE`) is on by default and toggleable in Settings.
- Release builds enable R8 minification and resource shrinking; release signing uses APK Signature Scheme v3 (minSdk 29; v2 may be omitted by AGP) and file sharing uses a non-exported FileProvider.
- Advisory device checks cover root indicators, hooking/tracing, debugger attachment, emulator indicators, release-signature verification and Android Keystore key attestation.
- No advertising, analytics or third-party tracking SDKs.
- A release build embeds provenance naming the clean git commit that produced it.
- Comsend mixed chats: opt-in only; plain warning before adding a Comsend contact or accepting a mixed chat; persistent red/amber **"Not private · recorded by Comsend"** header; the Comsend discovery switch is off by default and repeats the warning. The UI and terms promise only what is withheld (Secret Squirrel does not send Comsend your own phone number, email or other Secret Squirrel chats), not anonymity.
- **Friends only (on by default):** only contacts explicitly marked as friends or admitted through an invite link can start a chat or call. Discovery switches only make a user findable; they do not override Friends only. Contacts discovered through the directory, Nearby or a bare handle start as non-friends and are not admitted until explicitly added. Invite links carry a 128-bit random token, expire after 7 days, and can be revoked and replaced; an invite whose fingerprint differs from an existing saved contact requires explicit confirmation and never silently replaces the saved key. Existing contacts are treated as friends on upgrade so no existing conversation is cut off. Friends only is enforced on-device in the app; synced block lists are enforced at the relay, while server-side Friends-only enforcement and invite expiry remain planned.

## Historical: implemented in 0.2.8 local vault

- Privacy hardening for the live directory: profiles expire after 90 days without refresh; discovery/profile changes are persisted as pending until confirmed and retry from app launch, unlock and while the app is open; UI completion callbacks revalidate the thread-safe sync generation and identity epoch immediately before clearing pending state; search results use the four trust labels (**Unverified identity**, **Signed profile**, **Verified contact**, **Identity changed — verification required**); rate limits cover per-IP, per-prefix and global windows; the directory server trusts proxy IP headers only from loopback; identity deletion distinguishes removed, already absent, unconfirmed, unavailable and not applicable, and works from a cold-start locked vault via key-only signed removal.
- Nearby v3: probes receive only a one-time random ID and challenge; identity is revealed only after the discoverable user explicitly approves (45-second expiry); the approved response is encrypted and signed with ephemeral P-256 ECDH + HKDF-SHA256 + AES-256-GCM + ECDSA over a transcript binding the requester's ephemeral key and nonce, with unit and emulator loopback tests; challenges are single-use, replies are rate-limited and no persistent identifier is broadcast.
- Privacy operations: HAProxy and nginx guards persist directory API redaction/exclusion settings across configuration regeneration; an hourly host privacy-canary test checks static config, performs synthetic GET/POST canaries, scans access/error and journal logs for leaks, and alerts through the fleet notification path. Lint warnings are triaged in `docs/LINT.md`.
- Fail-closed pinning: the directory connection enforces the SPKI pin set via `CertificatePinner.pinnedSocketFactory()`, rejecting mismatches and refusing pinned connections after the 2027-12-31 pin-set expiry until rotated. The edge proxy excludes the directory API from normal request logging and CrowdSec body inspection.
- Onboarding: welcome, optional display name and mascot or uploaded photo avatar, generated two-word `#handle` with reroll, optional 6-digit PIN lock and a one-tap local-only notice.
- Chats / Calls / Settings navigation using the delivered design assets and light/dark palette.
- Local encrypted conversations with text, photos from the phone or system camera, files and recorded voice notes (up to 5 minutes); local disappearing-message timers, mute and delete.
- Optional local contacts and search by name, `#handle`, phone or email, including local contact photos; paste-invite parsing; first-contact confirmation and safety-number screens.
- Friends-only access control: default-on switch in Settings → Privacy & security; per-contact Friend toggle in Contact settings; "Friend", "Invited" and "Friends only · can't connect" labels; non-friends get a prompt to add as friend before starting a chat or call, and an existing chat becomes read-only with an Add friend action; expiring/revocable invite links with a random token (`Revoke & create new invite`).
- New launcher icon: the cream Luminous secret squirrel swirl artwork used on the Play listing, with an adaptive icon and a monochrome vector for themed icons (the Shadow mascot remains available as an in-app avatar).
- Certificate pinning policy: `CertificatePinner.kt` and `res/xml/network_security_config.xml` with ISRG Root X2 primary and ISRG Root X1 backup SPKI pins, expiry 2027-12-31, fail-closed enforcement in the directory client, and unit tests for host matching, pin matching, expiry and fail-closed outcomes.
- People search directory: exact `#handle` lookup always; display-name, phone and email lookup only for people who turned on the matching discovery switch, with Australian `+61` and leading-`0` phone forms matched equivalently; results show avatar, display name, handle, key fingerprint and one of the four trust labels (photo-avatar signed cards are verified against the raw signed value); tapping a result opens first contact as a non-friend with the safety number and warns **Identity changed — verification required** when a saved contact's key changes from the directory, Nearby or an invite. Registration and the public identity card are signed by the Keystore identity key; handle collisions retry with a bounded suffixed handle; discovery switches sync to the directory with persistent retry; Settings shows Directory sync confirmed/pending status.
- Nearby search: opt-in Discoverable nearby switch; the Find someone screen has a Search nearby action that probes the local Wi-Fi network for one-time discovery IDs, then asks the other person to approve a reveal before showing their authenticated encrypted signed profile; settings/documentation state that this is not operational E2EE messaging.
- Settings: long values on About rows wrap beneath the title instead of squeezing the title into a vertical column.
- Opt-in Comsend contact groundwork: add a Comsend contact by email/phone, a plain one-time warning before adding or accepting, a Comsend discovery switch (off by default) that repeats the warning, a **"Not private · recorded by Comsend"** label in the chat header and contact screens, and accurate Terms & conditions, privacy, security and threat-model text. The Comsend bridge and transport are not connected yet.
- Report abuse flow that builds the local conversation snapshot, records the report on this phone for relay submission and blocks the contact locally (no relay is connected yet, so nothing is transmitted).
- Save a copy: export chats as text, contacts as vCard and stored media as a ZIP through the Android system file picker; no restore or import.
- Settings: profile (optional phone/email), screen-capture protection, discovery switches, read receipts, notification previews, auto-download, app lock, blocked contacts, storage information, security explainer, policy links to comsend.com.au and delete identity.
- Calls tab and call screen are local UI shells; peer-to-peer calling is not connected yet and calls are never recorded.

## Implemented in 0.4.5

- **Group membership notices delivered and acknowledged.** `InternetRelayClient` and the relay now accept and return all four MLS envelope kinds (`welcome`, `application`, `commit`, `proposal`), and the transport ACKs every consumed control row. Removing a member queues the Commit to every other member *including* the removed member: remaining members merge the Commit and rotate the epoch, while the removed member processes self-removal, emits a `removed` event, drops its local MLS group state and purges the group's ledger/queue rows. Leaves (proposal → owner commit) and additions work through the same path. Outbox flushing also isolates a failed envelope instead of blocking messages queued behind it.
- **Deleted, disappearing and left-group messages really go.** `MlsMessaging` no longer stores outbound plaintext (only byte length and group-chat flag), scrubs legacy outbound and already-read inbound plaintext, scrubs inbound plaintext after UI vault import, and prunes pending rows for groups that no longer exist. Deleting a conversation, expiring disappearing messages, or leaving/being removed from a group purges the matching ledger rows and outbox/inbox envelopes so messages cannot reappear on the next sync.
- **Multiple private chats and correct private routing.** `ensureGroup` resolves or creates a separate two-member direct MLS group per contact (up to 8 encrypted chats), and direct messages use the group's own MLS ciphertext and receipts. Incoming direct messages are flagged as private and routed to the private contact chat (with its disappearing timer), not a synthetic “Group chat”. Group chats now require at least two selected contacts (three members including the owner); a group that later shrinks to two members stays a group chat via its registry flag.
- **Verified shield reset on unchecked keys.** `ContactPolicy.applySecureTextFingerprint` clears `verified` and sets `keyChanged` whenever a saved MLS key changes, or when a new MLS key arrives for a contact verified against an earlier/profile key; the same key keeps verification. Pairing and sync use this rule.
- **Authenticated MLS sender headers.** The Rust FFI returns the MLS leaf sender handle/fingerprint for every processed message; `MlsMessaging` rejects envelopes whose plaintext `from`/`senderFingerprint` does not match the authenticated MLS sender, blocking spoofed sender names over LoRa (or relay) by another group member.
- **Terms, privacy and location permission corrected.** `TERMS.md` now describes live 0.4.x messaging/groups and unconnected features; `PRIVACY.md` and public policy pages disclose that on Android 10/11 `ACCESS_FINE_LOCATION` (`maxSdkVersion 30`) is requested only for LoRa Bluetooth scanning and is never used to derive or share location, while Android 12+ uses `BLUETOOTH_SCAN` with `neverForLocation`.

## Implemented in 0.4.4

- **Queued messages recheck the current route policy before any radio use.** Flush-time dispatch now reads `SecureRouteStore.get(context)` per outbox envelope and re-evaluates `PREFER_LORA` / `AUTO` / `INTERNET_ONLY`, radio connection and eligibility. A text queued under Prefer LoRa is sent via the relay if the user switches to Internet only; Internet only never touches LoRa (including control receipts), AUTO relays first, and group/ineligible envelopes stay relay-only. `SecureTextTransportImpl` now accepts injectable radio-connected/send hooks for deterministic tests. Regression coverage: `HopEngineTest#queuedPreferLoRaRouteRechecksCurrentPolicyBeforeRadioUse` and `SecureTextTransportInstrumentedTest#queuedPreferLoRaMessageUsesRelayAfterSwitchingToInternetOnly` (select Prefer LoRa → queue → switch to Internet only → resume → radio sends remain 0).
- **Production messaging profile is mandatory CI on `main`.** The GitHub Actions `production` job runs the 0.4.x profile (`-PssTorCandidate=true -PssTorPlayInternal=true`) on `main` and PRs to `main`: rebuilds/validates committed OpenMLS Kotlin bindings, runs two clean production verification runs, verifies the production APK identity/native libraries, lints, and runs **all** candidate instrumentation on API 34 (including `SecureTextLoRaBridgeInstrumentedTest` and `MlsStateMigrationInstrumentedTest`, now also mandatory in the report validator). The `quality` job remains the default local-only preview check and also verifies that preview excludes OpenMLS.
- **OpenMLS Android cleaner/lint fixed.** `spike/openmls/rust/uniffi.toml` now sets `[bindings.kotlin] android = true` and the committed `ss_mls.kt` is regenerated from it, replacing API-33 `java.lang.ref.Cleaner` calls with the Android-safe JNA/SystemCleaner implementation. Production-profile lint drops from 3 errors to **0 errors, 48 warnings** (same reviewed set as the default preview); `Recycle`, `ImplicitSamInstance`, `UseKtx` and `SetTextI18n` warnings were fixed in code and `docs/LINT.md` updated.
- **Documentation reconciled.** README no longer describes OpenMLS as unfinished work, the 0.3.0 production-candidate branch as internal-only, or the 0.2.8 preview as the current security baseline. The published static assessment is explicitly scoped to 0.3.2 and is not presented as covering 0.4.x.

## Implemented in 0.4.3

- **LoRa fallback is policy-correct.** Auto falls back to LoRa only for short one-to-one application texts when the relay send fails and a radio is connected. `Internet only` never uses or falls back to LoRa, and group chats/welcomes/commits never use LoRa (ledger `groupId` and plaintext size are checked before fallback).
- **No premature LoRa acknowledgement.** A successful LoRa hand-off records the new `LORA_SENT` state ("Sent via LoRa"), keeps the envelope in the outbox and retries after 60 seconds until a delivery receipt arrives; it is no longer marked `RELAY_ACCEPTED` or displayed as delivered on local radio hand-off. Receipts with no ledger row are removed from the outbox after hand-off.
- **Top Secret disclosure fixed.** App UI, website and Play copy now state that the switch starts the embedded Tor client and shows status only; onion-gateway routing is not connected yet, messages still use the standard internet route, and the IP is not hidden from the relay yet. The Settings row and status card show "not routing yet".
- **CI fixed.** 17 `MissingPermission`/`WrongConstant` errors in `MeshtasticBle`/`MeshCoreBle` fixed with explicit `BLUETOOTH_CONNECT` callback checks, permission-gated callback suppressions and `BluetoothStatusCodes.SUCCESS`. The Google Services plugin is now applied only when the gitignored `app/google-services.json` exists, so clean public checkouts and GitHub CI build and pass without the unpublished Firebase config (runtime FCM registration is already guarded and falls back to periodic sync).

## Implemented in 0.4.2

- **Bearer selection and route policy:** Settings → LoRa radio has an encrypted-text route selector (Auto / Prefer LoRa / Internet only, default Auto). Auto uses the internet relay first; if the relay send fails and a LoRa radio is connected, a short one-to-one application envelope may fall back to LoRa (same MLS ciphertext, route re-labelled on the wire so the recipient's delivery receipt returns over the same route). Prefer LoRa uses a connected radio first for eligible texts; **Internet only never uses or falls back to LoRa, and group chats never use LoRa** (group chat, welcomes, commits and proposals stay internet-only). A LoRa hand-off is recorded as `LORA_SENT` ("Sent via LoRa"), stays in the outbox for retry and is not reported as delivered until a delivery receipt arrives.
- **Encrypted MLS text over LoRa:** short one-to-one texts (≤ 2048 UTF-8 bytes) between already-paired contacts on the same build/companion-radio family travel as MLS ciphertext over the connected LoRa radio; fixed channel, no RF hopping. Incoming LoRa envelopes are consumed by `SecureTextLoRaBridge` and decrypted through the normal MLS inbox path; plain LoRa lab test payloads still appear in the LoRa log.
- **MLS exporter hop keys:** `MlsClient::group_hop_key` / FFI `groupHopKey(groupId, purpose, length)` derives purpose-bound keys (`channel`, `offset`) from the current MLS epoch exporter; both group members derive identical bytes with nothing sent over the air, and keys rotate on epoch change.
- **HF-first hopping engine (groundwork only):** `HopClock` (1–106 Hz logical slots), `HopSchedule` (HMAC-SHA256 keyed channel choice with rejection sampling and shared mask skip, deterministic TX offset), `RadioFrames` (Semtech AN1200.13 LoRa airtime and whole-slot dwell clamp), `ChannelQualityTracker` (EWMA success/SNR, mask on repeated failure), `ChannelPlan`/`HfHoppingBeta` (3–30 MHz placeholder, not a licensed transmit plan) and `BearerRouter` (Internet, LoRa, HF placeholder; HF never selected live). 13 new JVM tests including a keyed two-endpoint host simulation that avoids a jammed channel. **HF experimental transport is withheld from release — see below.**
- **Not implemented in 0.4.5:** HF experimental transport (withheld from release; no live HF radio stack, HF transmit/receive or RF hopping); LoRa RF channel hopping; BLE bearer; cold start, unpaired rendezvous or mixed companion firmware; group chat over LoRa; LoRa payloads above 2048 bytes; onion-gateway message routing over Tor; encrypted attachments and voice-note sending over the relay.

## HF experimental transport (withheld from release)

**HF experimental transport — withheld from release.** Encrypted payload delivery has not demonstrated
sufficient reliability under test conditions. Further validation is required before integration into
production.

This is a bandwidth decision: the current HF approach is not utilising the correct frequencies for the
payload required for encryption over HF. With a suitable HF stack it would be a good option. External
testing on a separate stack from 5 W to 50 W worked well and was very secure, with rotating encryption
and a required sync exchange.

**TEKs and KEKs must be handled separately.** Even where broadcasting TEKs is convenient, shipping
KEKs over the same device that is doing the encrypting is not good practice. KEK/TEK rotation can be
programmed by a firmware update; otherwise rotate KEK daily at 10:00 and TEK every 2 hours.

The current app contains only the HF-first channel-hopping engine and HF bearer placeholder; there is
no HF radio stack, and HF is never selected for live traffic. Nothing in this section claims the app
currently transmits or receives over HF.

## Security assessment

The only published static APK security assessment is the Mad Hatter Project assessment of **Secret Squirrel 0.3.2 (15)**, carried out by the Mad Hatter Project, which is external to White Rabbit Project. It does **not** cover 0.3.3–0.4.5 (LoRa radio, Top Secret embedded-Tor status slice, group chats, SQLCipher state, route policy or the 0.4.4–0.4.5 fixes). A 0.4.x delta review is not published; do not cite the 0.3.2 assessment as an assessment of 0.4.5 or treat 0.3.2 as the current security baseline.

## Still to connect

See [docs/SPEC.md](docs/SPEC.md) and [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md).

- Top Secret onion-gateway message routing (only the embedded Tor client start/status slice exists; messages still use the standard internet route).
- HF experimental transport remains withheld from release pending reliability validation, correct frequency/bandwidth selection for encrypted payloads and TEK/KEK separation and rotation; no live HF radio stack exists. See [HF experimental transport (withheld from release)](#hf-experimental-transport-withheld-from-release).
- LoRa RF channel hopping, offline LoRa rendezvous and group chat over LoRa.
- Abuse-report transmission, IP recording/restriction and server-side reports (reports stay on the phone in 0.4.5; blocked accounts sync to the relay and relay-enforced block lists are live).
- Server-side enforcement of Friends only and invite expiry at the relay (currently enforced in the app; synced blocks are enforced at the relay).
- Comsend bridge and Comsend-side opt-in discovery, with enforced Comsend-side recording of mixed chats and only the documented data withheld.
- Encrypted attachments and voice-note sending over the relay; peer-to-peer WebRTC voice/video calls with authenticated signalling (no recording anywhere).
- QR code generation/scanning for invites and safety numbers.

## Build and checks

Requirements: JDK 17 or newer, Android SDK platform 36 and build-tools 36, and the included Gradle wrapper (Gradle 8.11.1).

`app/google-services.json` is **not** committed (it carries project-specific Firebase configuration). A clean public checkout and CI build without it: the Google Services plugin is applied only when that file is present, Firebase messaging registration is guarded, and the app falls back to periodic background sync. Release builds that need Play FCM push wakes supply `app/google-services.json` locally before building.

The default Gradle build is the **local-only 0.2.8 preview** and excludes OpenMLS. The 0.4.x production messaging profile is selected with `-PssTorCandidate=true` (`-PssTorPlayInternal=true` for the production package id); CI's mandatory `production` job runs it on `main` with all candidate instrumentation.

```bash
# Default local-only preview
./gradlew testDebugUnitTest lintDebug assembleDebug

# 0.4.x production messaging profile (same configuration as Play production)
# On a clean checkout first run: spike/openmls/scripts/build-android.sh
python3 tools/ss-devtools/check.py --runs 2 --production
./gradlew -PssTorCandidate=true -PssTorPlayInternal=true :app:connectedDebugAndroidTest
python3 tools/torrelay/verify_apk.py --mode play-internal --apk app/build/outputs/apk/debug/app-debug.apk
```

The OpenMLS/SQLCipher native library (`libss_mls.so`, arm64-v8a + x86_64) is rebuilt with vendored OpenSSL on Android:

```bash
ANDROID_HOME=/opt/android-sdk PATH="$HOME/.cargo/bin:$PATH" spike/openmls/scripts/build-android.sh
```

Release signing material is supplied only through environment variables (`SS_KEYSTORE`, `SS_KS_PASS`, `SS_KS_ALIAS`), never committed:

```bash
SS_KEYSTORE=/path/to/secret-squirrel.jks \
SS_KS_ALIAS=key0 \
SS_KS_PASS="$(cat /path/to/keystore-password)" \
./gradlew -PssTorCandidate=true -PssTorPlayInternal=true :app:assembleRelease :app:bundleRelease
```

## Documentation and policies

**Published on comsend.com.au:**

- [All Secret Squirrel policies](https://comsend.com.au/secret-squirrel/)
- [Terms & conditions](https://comsend.com.au/secret-squirrel/terms/)
- [Privacy policy](https://comsend.com.au/secret-squirrel/privacy/)
- [Security policy](https://comsend.com.au/secret-squirrel/security/)
- [Threat model](https://comsend.com.au/secret-squirrel/threat-model/)
- [Comsend mixed chats notice](https://comsend.com.au/secret-squirrel/comsend-mixed-chats/)

**In this repository:**

- [Product specification](docs/SPEC.md)
- [UI and UX specification — every screen](docs/UI-UX-SPEC.md)
- [Brand and graphic asset brief](docs/BRAND-AND-ASSETS.md)
- [Threat model](docs/THREAT_MODEL.md)
- [Terms & conditions](TERMS.md)
- [Privacy policy](PRIVACY.md)
- [Security policy](SECURITY.md)
