# Changelog

What changed in each version, newest first. For what the app does today, see the [README](README.md).

## 0.5.8 (testing)

- **Nearby first, relay as failsafe.** Ordinary one-to-one texts try phone-to-phone delivery over Bluetooth LE first, then the encrypted relay after a short grace window, then LoRa when a radio is connected and the relay cannot be reached. Calls, file tickets, group changes and Top Secret stay on their existing paths; Internet only disables nearby carrying and LoRa.
- **Payload sizes hidden in 512-byte blocks.** OpenMLS private messages are padded into 512-byte blocks, so a short reply and a longer paragraph look the same size; older receivers still decrypt them.
- **Rotating anonymous relay queues.** Direct-chat application messages and delivery receipts can use rotating relay queue ids and read tokens derived from the MLS exporter. Queue rows carry no sender or recipient handle; an older relay or unregistered contact falls back to the handle-addressed mailbox automatically. The relay stores an opaque queue id, a keyed hash of the read token, an optional push token, ciphertext and timestamps; registrations last at most 8 days and envelopes 7 days.
- **Friendlier look.** Warmer cream and forest palette, friendlier labels and chat wording, and clearer captions for Classic, Highlands and Full Squirrel (Full Squirrel is the default for new installs).
- **Clearer LoRa routing guidance.** A plain-language guide explains what a Meshtastic relay/mesh expects versus a MeshCore companion radio; the route policy now defaults to Nearby first, with Internet first, LoRa first and Internet only still selectable.

## 0.5.7

- **Messages and calls no longer slow down as your history grows.** Every message kept on the phone was unlocked and locked again, one at a time, each time one was sent, received or checked for during a call. Now only what changed is written, and the phone's key store is asked once. The first time you open this version it moves your messages over, which can take a little while on a phone with a lot of them.
- **Long chats open at the newest 100 messages.** Tap "Show earlier messages" for more. Group chats now open at the newest message instead of the oldest.

## 0.5.6

- **You hear ringing when their phone is ringing.** The screen says "Calling" until the other phone answers back that it is ringing, then "Ringing" with the Australian ring-ring tone. It stops as soon as the call is answered, declined or given up. If the other person has an older version, the screen stays on "Calling" and there is no tone.
- **Hide my address in calls is on for new profiles.** People already using the app keep what they have. Calls then need the call relay.
- **A signed release will not build without its push setup.** Without it, phones would not wake for messages or calls.

## 0.5.5

- **Calls ring and connect sooner.**
  - A push for a call rings after one request to the relay. The rest of the sync follows.
  - Call messages are sent straight away instead of after a full sync.
  - The call relay's details are fetched while the phone rings, and kept in memory for ten minutes.
  - A phone sends its call details soon after it finds one way through the call relay, instead of waiting up to three seconds for every server.
  - While a call is being set up the app checks every 1.5 seconds, with one small request each time.
  - After a network hiccup, sound catches up instead of staying behind.
- **Old call buttons cannot touch a new call.** Answer, Decline, and the microphone, camera and screen sharing prompts only work for the call they were shown for.
- **New menus and a voice meter.** Attach and Appearance have proper menus, Full Squirrel shows a meter while you record, and safety numbers are easier to read.

## 0.5.4

- **A new look.** Landscape banners, clearer message bubbles, bigger headings and easier-to-read buttons. Settings → Appearance has three choices: Classic, Highlands (the default) and Full Squirrel, which adds the characters and call artwork.
- **Aurora call screen.** Full Squirrel now shows the Aurora lake behind the caller’s character with rings behind it, and the call controls share one even row with new speaker and screen-share icons, a rotated end-call icon and clearer on/off colours. The artwork hides while video or screen sharing is active and on short screens.
- **Call history detail.** Each call row now shows its direction and the outcome recorded in the chat (or the duration); an entry without a recorded outcome is left neutral instead of being called missed.
- **Calls during slow sync.** An incoming call offer is checked before the separate block-list update, and periodic call polling keeps at most one request queued or running; queued polls for an ended call are skipped. Sends are unchanged.
- **Message footer and voice recorder.** The delivery footer stays the width of its own message and the Chats character is left out of it; the recorder screen scrolls on small screens and its wording is clearer (“Your voice note is encrypted on this phone before sending.”).
- **Two new avatars:** Ranger and Rescue.
- **A star on messages sent by LoRa radio.** It means sent, not delivered.
- **Push configuration check.** `scripts/check_call_push.py` checks that the local `google-services.json` (never committed) contains the application ID being built.
- The finished app and the Google Play bundle are both checked for everything calls need to start.

## 0.5.3

- **Calling no longer closes the app.** Making or answering a call closed the app in every Google Play build since calls were added. The step that shrinks the app for release removed a few classes the calling library needs to start. Test builds are not shrunk, so our tests did not see it. The finished app file is now checked for those classes.

## 0.5.2

- **Encryption library housekeeping.** Three small building blocks are updated: `base64` 0.23.1, `sha2` 0.11.3 and `thiserror` 2.0.24. Nothing changes in how messages are encrypted. Chats made with the old library were checked to open with the new one.

## 0.5.1

- **Top Secret fails safe in two more cases.** If Tor is missing from the build, or your choice could not be saved, relay and directory connections stop and the app says so. Tests: `TorGateTest`.
- **Changing the phone's clock no longer shortens the wait after wrong PINs.** The wait is counted in time the phone has been on. After a restart only the time since then counts. Tests: `PinWaitTest`.
- **A message can no longer be lost if the phone dies while opening it.** The encryption library now keeps an opened message until the app has saved it. The same tests answer the open 0.5.0 review question about repeats: a repeated message is refused straight away, later, and after a restart.
- **Settings shows the number of wrong PINs that erases everything.** It showed a piece of code instead.
- **Old wording in the app is corrected.** It still said calls, files and reviews did not exist.
- **Build checks.** Every Maven and Rust dependency is checked weekly, the packaged encryption library is compared with the one that was built, and a weekly check warns before the certificate pins expire.

## 0.5.0

**Security review:** [Mad Hatter Project — Secret Squirrel 0.5.0 (32) static cryptographic and encryption review](https://secret.comsend.com.au/security-assessment/0.5.0-crypto/) (29 December 2026). It is a **static cryptographic and encryption review only**: it does not cover runtime behaviour, the live relay/directory/call relay, or the two functional fixes below. The reviewed APK was built from `8b67798` (SHA-256 `a19fc3e406e01dd01d19e1a845253645eb87b799a83f8b9c4616c6b494090a6c`). The shipped 0.5.0 (32) build is `99ba454` (Play App Bundle SHA-256 `9ce79129ce01cd49ae40e8861e9ee386910f705d0da2541f95353d282b092b7e`; upload-signed release APK SHA-256 `cff3aa1220f34bb27e3d66bf9d0a0532eb856206ac1b2015d013dc31cfe26fad`), which adds photos/files/voice notes, calls and the Top Secret fix after the reviewed APK. The static review therefore does not cover those later additions or the final release binary, and the follow-up delta review did not complete.

- **A second person can start a chat with you after you already have one** (one of the two 0.4.9 known problems). The app used to put up a new single-use key package only while it had no chats; it now keeps four waiting on the relay and replaces taken keys on the next sync. Regression tests: `aWholeFamilyCanAddTheSamePerson` and `takenKeysAreReplacedOnTheNextSync` (Android instrumentation). This is our own test evidence, not covered by the static crypto review.
- **A message that arrives up to 64 places out of order is no longer lost** (the other 0.4.9 known problem; the limit was 5 places). Keys for messages that have not yet arrived are kept until used, including in existing chats. Regression test: `aMessageManyPlacesLateStillOpens` (Android instrumentation). This is our own test evidence, not covered by the static crypto review.
- **Keys are swapped as soon as a contact is added**, so a first message can be written with no signal (regression test `aContactCanBeMessagedForTheFirstTimeWithNoSignal`).
- **32 encrypted chats** (was 8), groups included.
- **Phone-to-satellite data (Android 16+, needs testing).** The app declares itself ready for satellite data, sends waiting messages as soon as any connection appears, and does less on a satellite connection. Push wakes only arrive over satellite if the server sets `"bandwidth_constrained_ok": true` in the message's `android` block. Whether a carrier lets the app through is up to the carrier.
- **An open chat refreshes** when a background sync brings in a message.
- **Top Secret sends relay and directory traffic through Tor.** No direct fallback. Off by default; needs testing on phones and against the live relay.
- **High-severity Top Secret fix before release.** The 0.5.0 static crypto review found that the release shrinker (R8) had renamed the reflection-loaded `TopSecretTor` class, so the lookup failed and Top Secret could fall back to a direct connection. Fixed before release by keeping `au.com.whiterabbit.secretsquirrels.transport.topsecret.**`, making the saved Top Secret preference fail closed (an unreadable or corrupt preference is treated as on), and adding a build-time APK dex check to `tools/torrelay/verify_apk.py` that fails if the class is missing or renamed. The dex check runs in CI on the production build. Verification of this fix is the project's build-time check and regression tests, not a completed external delta review.
- **Photos, files and voice notes**, up to 20 MB each, in private chats and groups. Take a photo, pick from the gallery, or choose any file. Each is locked on the phone before it is uploaded. Photos lose their location data first. Needs the matching relay update.
- **Voice and video calls with screen sharing**, one to one. Encrypted from phone to phone. Calls ring with the app closed, and carry on through a change of network. The camera or screen can be turned on part way through. Calls between different networks use the shared call relay (TURN, live since 28 December 2026); see `docs/TURN.md`.
- **Hide my address in calls**, off by default, sends calls through the call relay only.
- **Calls do not fall back to a direct call if the saved call-privacy settings cannot be read** — the call is not started and the screen says why.
- **Phone-to-phone carrying over Bluetooth, test builds only** (`-PssCarry=true`, Android 12+). When a message cannot go out, nearby phones carry it, sealed, until one meets the person it is for. New links plug in through `CarryLink` and `CarrySession`. The code, service and permissions are absent from normal builds. The 0.5.0 review records carrying as test-builds-only; the relay collects carried items in production builds.
- **Messages somebody else carried are collected from the relay**, in every production-profile build. A carrying phone hands them in when it finds internet. Handing in is in test builds only.
- **Accepted design limit (low) — carried-parcel label.** The carried-parcel label is a 16-byte HMAC computed from the two public fingerprints and the UTC epoch day; anyone who knows both public fingerprints and the day can compute it, and the relay sees the day and ciphertext length. No message content or plaintext is exposed. Recorded as an accepted limit, not fixed; carrying is in test builds only.
- **Open residuals from the 0.5.0 static crypto review (not resolved):**
  - Replay-suppression ordering in native MLS — the assessor's check was incomplete; not a confirmed finding.
  - Carrier-layer authentication of the carried-parcel label — accepted limit; the label is not authenticated at the carrier layer.
- **The unfinished Comsend link is gone.** You can no longer add a Comsend contact or turn on Comsend discovery; neither was ever connected. Ones already saved stay readable.
- **The terms and privacy text inside the app is up to date.** It still said you could only have one encrypted contact.
- **If a contact's security key changes, the app asks before it sends anything else.** It used to show only a small label. A card in the chat explains why, and "It's them" carries on.
- **Invites and their QR codes now name the message key**, so the first chat can only be with the person who made the invite. Both people need 0.5.0 for this; older invites still work.
- **Strangers cannot fill your mailbox.** A little post from people you have not added may wait; the rest is let go. Needs the matching relay update.
- **Taken single-use keys are replaced on the next sync**, using the relay's own count.
- **Only a group's owner can change it, and every phone now checks.** Before, only the sending app did.
- Phones still on 0.4.9 show "Update Secret Squirrel to open it", with some code under it, for files and calls. They keep the limit of 8, so update both sides before testing.

See [SECURITY.md](SECURITY.md) for the open items and [docs/RELEASE-CHECKLIST.md](docs/RELEASE-CHECKLIST.md) for the release gates, including the 2027-12-31 TLS pin expiry.

## 0.4.9

- **QR codes for invites and safety numbers.** The Invite screen shows the invite link as a QR code, and Verify shows this phone's safety number as one. Scanning an invite follows the same path as pasting the link, including the key-change warning. Scanning a matching safety number sets Verified; a mismatch clears it. A code from a different person, a non-contact, or made from a different type of key changes nothing. Codes are made and read on the phone, without Google Play services.
- **Camera permission.** `CAMERA` is requested only when the user scans a code or takes a photo.
- **Mute now suppresses background notifications.** Muted direct and group chats are stored in the sealed background-sync config so a content-free wake skips the notification for them; the messages still sync and appear unread inside the app.
- **Dead controls removed or hidden.** The non-functional "Notification previews" and "Auto-download media" settings are removed (notifications remain content-free), and the call buttons and Calls tab are hidden until calling is connected.
- **Group owners can delete their own group.** `Delete group` in Group info removes the other members and drops the local MLS group, messages and registry entry, freeing the encrypted-chat slot; the other members learn they were removed on their next sync. Non-owners keep `Leave group`, and group chats can be muted.

## 0.4.8

- **Forged senders are rejected before anything changes.** Kotlin passes the sender reported by the relay or radio into the new Rust call `process_incoming_from`, which compares it with the authenticated MLS sender inside the transaction. A mismatch rolls back, so a contact with a modified app cannot replace or disturb someone else's chat, and cannot use up a real message.
- **Two people can start a chat at the same moment.** A new private chat no longer deletes the previous one. The newest is used for sending, and the last two per person stay readable. Older ones, and chats made with a key that person no longer uses, are dropped once they have no unfinished messages. This supersedes the 0.4.7 replacement behaviour described below.
- **The 8-chat limit never drops a chat in use.** Only replaced duplicates and private conversations the user deleted can make way for a new chat. A deleted conversation counts as in use again when a new message is sent or received. If nothing can make way, the app says the limit has been reached.

## 0.4.7

- **Delete conversation wipes messages but keeps MLS keys.** `MlsMessaging.purgeConversation` again removes only local ledger/outbox/inbox rows; it no longer drops the MLS group or registry entry. The other person keeps using the existing keys and this phone still decrypts; a regression test deletes A's chat, has B send, and asserts A receives it.
- **Keys drop only on contact deletion or slot pressure.** A new `dropConversationKeys` path (`SecureTextBridge`/transport/`MlsMessaging`) drops local MLS group(s) and registry entries only when a saved contact is deleted, when a new private chat replaces the old direct group, or when starting a new chat at the 8-chat limit (`ensureChatSlot` prefers conversations with no ledger messages, direct chats first). `DELETE conversation` never calls it. `Delete saved contact` in `ContactsScreens` now calls `deleteChat(..., navigate = false)` (standard media/ledger cleanup) and then `dropConversationKeys` for the contact's handle, and refreshes the background sync config.
- **New private chat replaces the old direct group.** Rust `process_incoming` handles a direct Welcome by deleting the existing direct group recorded for that peer (freeing its slot before the 8-chat cap check); Kotlin `refreshGroupRegistry` also drops stale direct groups, purges stale direct ledger/queue rows, and removes stale registry entries so both phones always reply on the newest keys.

## 0.4.6

- **Owner confirms departures on every sync, including background wakeups.** `SecureTextTransportImpl.sync` now walks owned group chats and tries `commitPendingGroup` on each sync (foreground, FCM wake or JobScheduler job), not only when a `proposal` event reaches the open UI. A pending leave/remove proposal is committed, the Commit is queued to the remaining members and flushed without requiring any UI callback. This also recovers a group that was left stuck by an earlier background wake that consumed the proposal event and discarded it.
- **Background-observed contact keys reach the shield.** Every `sync` re-reads direct MLS group leaves and returns them as `pairedPeers`, so a new unchecked key is reported even when a Welcome was consumed in the background and no message/reply follows. `SecureBackgroundSync` persists observed fingerprints into the sealed sync config for existing contacts (`SecureSyncConfigStore.mergePeers`) and wakes an open UI (`SecureSyncWake`) to re-sync immediately; `ContactPolicy.applySecureTextFingerprint` then clears `verified`/sets `keyChanged` on the next sync.
- **Deleting a chat frees its encrypted-chat slot.** `MlsMessaging.purgeConversation` now drops the corresponding local MLS group(s) and registry entry as well as purging ledger/queue rows. Deleting a private chat drops its two-member direct group; deleting a group chat drops that group. The 8-encrypted-chat limit therefore counts live chats, so a new (ninth) contact/group can be started after a deletion.

## 0.4.5

- **Group membership notices delivered and acknowledged.** `InternetRelayClient` and the relay now accept and return all four MLS envelope kinds (`welcome`, `application`, `commit`, `proposal`), and the transport ACKs every consumed control row. Removing a member queues the Commit to every other member *including* the removed member: remaining members merge the Commit and rotate the epoch, while the removed member processes self-removal, emits a `removed` event, drops its local MLS group state and purges the group's ledger/queue rows. Leaves (proposal → owner commit) and additions work through the same path. Outbox flushing also isolates a failed envelope instead of blocking messages queued behind it.
- **Deleted, disappearing and left-group messages really go.** `MlsMessaging` no longer stores outbound plaintext (only byte length and group-chat flag), scrubs legacy outbound and already-read inbound plaintext, scrubs inbound plaintext after UI vault import, and prunes pending rows for groups that no longer exist. Deleting a conversation, expiring disappearing messages, or leaving/being removed from a group purges the matching ledger rows and outbox/inbox envelopes so messages cannot reappear on the next sync.
- **Multiple private chats and correct private routing.** `ensureGroup` resolves or creates a separate two-member direct MLS group per contact (up to 8 encrypted chats), and direct messages use the group's own MLS ciphertext and receipts. Incoming direct messages are flagged as private and routed to the private contact chat (with its disappearing timer), not a synthetic “Group chat”. Group chats now require at least two selected contacts (three members including the owner); a group that later shrinks to two members stays a group chat via its registry flag.
- **Verified shield reset on unchecked keys.** `ContactPolicy.applySecureTextFingerprint` clears `verified` and sets `keyChanged` whenever a saved MLS key changes, or when a new MLS key arrives for a contact verified against an earlier/profile key; the same key keeps verification. Pairing and sync use this rule.
- **Authenticated MLS sender headers.** The Rust FFI returns the MLS leaf sender handle/fingerprint for every processed message; `MlsMessaging` rejects envelopes whose plaintext `from`/`senderFingerprint` does not match the authenticated MLS sender, blocking spoofed sender names over LoRa (or relay) by another group member.
- **Terms, privacy and location permission corrected.** `TERMS.md` now describes live 0.4.x messaging/groups and unconnected features; `PRIVACY.md` and public policy pages disclose that on Android 10/11 `ACCESS_FINE_LOCATION` (`maxSdkVersion 30`) is requested only for LoRa Bluetooth scanning and is never used to derive or share location, while Android 12+ uses `BLUETOOTH_SCAN` with `neverForLocation`.

## 0.4.4

- **Queued messages recheck the current route policy before any radio use.** Flush-time dispatch now reads `SecureRouteStore.get(context)` per outbox envelope and re-evaluates `PREFER_LORA` / `AUTO` / `INTERNET_ONLY`, radio connection and eligibility. A text queued under Prefer LoRa is sent via the relay if the user switches to Internet only; Internet only never touches LoRa (including control receipts), AUTO relays first, and group/ineligible envelopes stay relay-only. `SecureTextTransportImpl` now accepts injectable radio-connected/send hooks for deterministic tests. Regression coverage: `HopEngineTest#queuedPreferLoRaRouteRechecksCurrentPolicyBeforeRadioUse` and `SecureTextTransportInstrumentedTest#queuedPreferLoRaMessageUsesRelayAfterSwitchingToInternetOnly` (select Prefer LoRa → queue → switch to Internet only → resume → radio sends remain 0).
- **Production messaging profile is mandatory CI on `main`.** The GitHub Actions `production` job runs the 0.4.x profile (`-PssTorCandidate=true -PssTorPlayInternal=true`) on `main` and PRs to `main`: rebuilds/validates committed OpenMLS Kotlin bindings, runs two clean production verification runs, verifies the production APK identity/native libraries, lints, and runs **all** candidate instrumentation on API 34 (including `SecureTextLoRaBridgeInstrumentedTest` and `MlsStateMigrationInstrumentedTest`, now also mandatory in the report validator). The `quality` job remains the default local-only preview check and also verifies that preview excludes OpenMLS.
- **OpenMLS Android cleaner/lint fixed.** `spike/openmls/rust/uniffi.toml` now sets `[bindings.kotlin] android = true` and the committed `ss_mls.kt` is regenerated from it, replacing API-33 `java.lang.ref.Cleaner` calls with the Android-safe JNA/SystemCleaner implementation. Production-profile lint drops from 3 errors to **0 errors, 48 warnings** (same reviewed set as the default preview); `Recycle`, `ImplicitSamInstance`, `UseKtx` and `SetTextI18n` warnings were fixed in code and `docs/LINT.md` updated.
- **Documentation reconciled.** README no longer describes OpenMLS as unfinished work, the 0.3.0 production-candidate branch as internal-only, or the 0.2.8 preview as the current security baseline. The published static assessment is explicitly scoped to 0.3.2 and is not presented as covering 0.4.x.

## 0.4.3

- **LoRa fallback is policy-correct.** Auto falls back to LoRa only for short one-to-one application texts when the relay send fails and a radio is connected. `Internet only` never uses or falls back to LoRa, and group chats/welcomes/commits never use LoRa (ledger `groupId` and plaintext size are checked before fallback).
- **No premature LoRa acknowledgement.** A successful LoRa hand-off records the new `LORA_SENT` state ("Sent via LoRa"), keeps the envelope in the outbox and retries after 60 seconds until a delivery receipt arrives; it is no longer marked `RELAY_ACCEPTED` or displayed as delivered on local radio hand-off. Receipts with no ledger row are removed from the outbox after hand-off.
- **Top Secret disclosure fixed.** App UI, website and Play copy now state that the switch starts the embedded Tor client and shows status only; onion-gateway routing is not connected yet, messages still use the standard internet route, and the IP is not hidden from the relay yet. The Settings row and status card show "not routing yet".
- **CI fixed.** 17 `MissingPermission`/`WrongConstant` errors in `MeshtasticBle`/`MeshCoreBle` fixed with explicit `BLUETOOTH_CONNECT` callback checks, permission-gated callback suppressions and `BluetoothStatusCodes.SUCCESS`. The Google Services plugin is now applied only when the gitignored `app/google-services.json` exists, so clean public checkouts and GitHub CI build and pass without the unpublished Firebase config (runtime FCM registration is already guarded and falls back to periodic sync).

## 0.4.2

- **Bearer selection and route policy:** Settings → LoRa radio has an encrypted-text route selector (Auto / Prefer LoRa / Internet only, default Auto). Auto uses the internet relay first; if the relay send fails and a LoRa radio is connected, a short one-to-one application envelope may fall back to LoRa (same MLS ciphertext, route re-labelled on the wire so the recipient's delivery receipt returns over the same route). Prefer LoRa uses a connected radio first for eligible texts; **Internet only never uses or falls back to LoRa, and group chats never use LoRa** (group chat, welcomes, commits and proposals stay internet-only). A LoRa hand-off is recorded as `LORA_SENT` ("Sent via LoRa"), stays in the outbox for retry and is not reported as delivered until a delivery receipt arrives.
- **Encrypted MLS text over LoRa:** short one-to-one texts (≤ 2048 UTF-8 bytes) between already-paired contacts on the same build/companion-radio family travel as MLS ciphertext over the connected LoRa radio; fixed channel, no RF hopping. Incoming LoRa envelopes are consumed by `SecureTextLoRaBridge` and decrypted through the normal MLS inbox path; plain LoRa lab test payloads still appear in the LoRa log.
- **MLS exporter hop keys:** `MlsClient::group_hop_key` / FFI `groupHopKey(groupId, purpose, length)` derives purpose-bound keys (`channel`, `offset`) from the current MLS epoch exporter; both group members derive identical bytes with nothing sent over the air, and keys rotate on epoch change.
- **HF-first hopping engine (groundwork only):** `HopClock` (1–106 Hz logical slots), `HopSchedule` (HMAC-SHA256 keyed channel choice with rejection sampling and shared mask skip, deterministic TX offset), `RadioFrames` (Semtech AN1200.13 LoRa airtime and whole-slot dwell clamp), `ChannelQualityTracker` (EWMA success/SNR, mask on repeated failure), `ChannelPlan`/`HfHoppingBeta` (3–30 MHz placeholder, not a licensed transmit plan) and `BearerRouter` (Internet, LoRa, HF placeholder; HF never selected live). 13 new JVM tests including a keyed two-endpoint host simulation that avoids a jammed channel. **HF experimental transport is withheld from release — see below.**
- **Not implemented in 0.4.9:** HF experimental transport (withheld from release; no live HF radio stack, HF transmit/receive or RF hopping); LoRa RF channel hopping; BLE bearer; cold start, unpaired rendezvous or mixed companion firmware; group chat over LoRa; LoRa payloads above 2048 bytes; onion-gateway message routing over Tor; encrypted attachments and voice-note sending over the relay.

## 0.2.8 (local-only preview)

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
- Settings: profile (optional phone/email), screen-capture protection, discovery switches, read receipts, app lock, blocked contacts, storage information, security explainer, policy links to secret.comsend.com.au and delete identity.
- Calls were shown but not connected. The call buttons and Calls tab have been hidden since 0.4.9.
