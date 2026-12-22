# Security policy

**Canonical public version:** https://comsend.com.au/secret-squirrel/security/

## Reporting a vulnerability

Report security issues **privately** to **ian@white-rabbit.com.au**.

Please include a clear description, affected version and reproduction steps. Do not include live user secrets, credentials or production data, and do not open a public issue for a security report.

## Scope

This repository contains the Android client for Secret Squirrel. The relay service, production configuration, signing keys and Play credentials are separate and are not published here.

Secret Squirrel is pre-release: the Secret Squirrel directory is live at `https://comsend.com.au/secret-squirrel/api/` for people search; the message relay, Comsend bridge and end-to-end transport are not implemented yet. The app requests `INTERNET` for directory lookups and opt-in same-Wi-Fi nearby discovery, and has no location or contacts permission. Do not test any White Rabbit service without permission.

## Local data and cache

- Messages, photos, voice notes, files, call events and contacts are cached only in Secret Squirrel's encrypted private storage on the phone. There is no server copy, cloud backup or hidden second copy.
- Clearing Secret Squirrel's storage in Android settings, or uninstalling the app, deletes the local chat history together with the identity and keys. It cannot be undone; only files the user explicitly saved or exported remain.
- There is no account recovery and no backup restore. Once the relay is connected, reports are the only time conversation content leaves the phone for review.
- An encrypted photo chosen during onboarding is removed if onboarding is abandoned: leaving onboarding deletes it immediately and startup cleanup removes any unreferenced encrypted media.

## Certificate pinning and rotation plan

- The app requests `INTERNET` permission for HTTPS directory lookups to `comsend.com.au` and for opt-in local-network nearby discovery. The message relay is not connected. Android applies the platform pin set below, and `CertificatePinner.pinnedSocketFactory()` additionally enforces the same pins fail-closed on the directory connection.
- `app/src/main/res/xml/network_security_config.xml` (referenced from `AndroidManifest.xml`) sets `cleartextTrafficPermitted="false"` and a SHA-256 SPKI `<pin-set>` with expiry **2027-12-31** for `white-rabbit.com.au` and `comsend.com.au` (including subdomains). `CertificatePinner.kt` mirrors the same pin set in code and is shown in Settings → "How Secret Squirrel protects you".
- The two pins are the Let's Encrypt root SPKI hashes: **ISRG Root X2** (primary) `diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=` and **ISRG Root X1** (backup) `C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=`. This is CA-set root pinning until a dedicated relay endpoint exists; a root pin limits trust to the Let's Encrypt hierarchies but is broader than a service-specific leaf or intermediate pin.
- **Fail-closed expiry:** Android's platform pin-set stops enforcing after its expiration date. The app's own trust manager checks the validated chain (including the trust anchor) and **refuses** a pin mismatch or any pinned connection after `2027-12-31T00:00:00Z` until an app update rotates the pin set.
- **Rotation plan:** review the pin set before the 2027-12-31 expiry. When the relay is deployed on a dedicated domain, add its leaf or intermediate SPKI as an additional primary pin alongside at least one backup pin, and remove a root pin only after the new pins are verified against the live relay chain. Never ship a single-pin set. Update `network_security_config.xml`, `CertificatePinner.kt`, its unit tests and this document together; test the pinned chain for both domains before release.

## People search and Nearby

- Directory registration sends the handle, public key, ECDSA-SHA256 profile signature, a self-signed public identity card signature, opt-in discovery flags, display name only when name discovery is on, and phone/email only when the matching switch is on. Phone and email are stored only as HMAC-SHA256 lookup hashes with a server-side pepper; raw values are never stored or logged. The edge and web proxies exclude the API from normal request logging, error logs and CrowdSec/ModSecurity WAF body inspection; guards persist those exclusions across configuration regeneration, and an hourly synthetic canary check alerts if redaction disappears.
- Profiles expire automatically after 90 days without a signed refresh and are purged by the service. An explicit identity deletion, including Forgot PIN from a cold-start locked vault and automatic PIN-failure erasure, first attempts signed directory removal asynchronously with a visible pending state and a bounded timeout, then destroys local storage and keys on an IO dispatcher only after that attempt completes or times out. A locked vault uses key-only signed removal because the handle is encrypted; the server deletes profiles bound to that public key. Results distinguish removed, already absent, unconfirmed, unavailable, and not applicable; unconfirmed or unavailable outcomes explicitly warn that the profile expires automatically within 90 days. Local deletion is verified: the app checks that vault files, media, temporary captures, PIN state, lock preferences and both Keystore key aliases are absent before reporting success. A persistent cleanup marker is written before any directory removal or local wipe and retained if any step fails; if the marker cannot be saved, deletion does not start and existing local data is left untouched. A lone `.new` sidecar is an uncommitted marker write: it never triggers deletion and is removed on startup; committed base or `.bak` markers still recover before any vault is opened. The next launch completes cleanup before opening any vault, and user-facing messages list remaining items rather than claiming success. Failed or interrupted cleanup blocks onboarding and nearby discovery behind a dedicated retry screen until a fully verified wipe completes, preventing a pending cleanup marker from later erasing a newly created identity. The TTL remains the backstop if the phone is offline or the app is uninstalled. The client persists a pending-sync flag for discovery/profile changes and retries from launch, unlock and while open; UI completion callbacks revalidate both the privacy generation and identity epoch under a thread-safe coordinator immediately before clearing the flag, so delayed responses cannot override newer privacy changes or deletions.
- Search accepts exact `#handle` lookups (always) and exact/partial display-name, phone or email lookups only for profiles that opted in. Australian phone lookups treat `+61` and leading-`0` forms as equivalent on both the client and server. Results include the stored public key and public card signature; the client verifies the card against the raw stored avatar value (a blank avatar represents an uploaded photo) and rejects invalid signatures. Trust states are distinct: **Unverified identity** (legacy/no card), **Signed profile** (valid self-signed card), **Verified contact** (safety number independently confirmed), and **Identity changed — verification required** (saved key changed). Search results never include phone or email values; queries are processed ephemerally and declared in Play Data Safety even though they are not stored or logged. The directory service stores no search log and no client IP; rate limiting combines per-IP (30/min), per-/24 or /64 prefix (120/min) and global (600/min) in-memory windows, and request validation/resource limits remain enforced.
- Handle ownership is bound to the identity public key (ECDSA P-256, SHA-256 fingerprint checked against the submitted public key); a different key cannot overwrite an existing handle. On a `409 handle_taken` collision the client retries with a bounded number of suffixed handles and stops to inform the user if the cap is reached. Safety-number verification remains the trust anchor; a changed key on an existing saved contact from the directory, Nearby or an invite link requires explicit confirmation, never silently replaces the saved fingerprint, and marks the contact **Identity changed — verification required** until re-verified.
- Discoverable nearby is off by default. Probes receive only a one-time random discovery ID and challenge; a reveal request also carries a fresh requester ephemeral P-256 public key. The app sends the handle, display name, public key, key fingerprint and mascot avatar key only after explicit approval, encrypted and authenticated with ephemeral P-256 ECDH + HKDF-SHA256 + AES-256-GCM and signed by the Keystore identity key over a transcript binding the requester's ephemeral key and nonce. Tampered, replayed, misdirected or wrong-key responses fail authentication. Challenges are single-use (60-second expiry), pending requests expire after 45 seconds, replies are rate-limited, and no persistent identifier is broadcast. It uses no server and no location permission, and stops when the app is closed, backgrounded or the switch is off.
- Operational directory backups are root-only snapshots retained for at most 30 days; the service purges expired rows on startup after any restore. A deleted or expired record can remain in a pre-deletion snapshot until that snapshot is rotated out. Backup handling is also recorded in the directory service documentation.

## Friends only and invites

- **Friends only** is on by default. Only contacts marked as friends or admitted through an invite link can start a chat or call; discovery switches do not override this. Contacts discovered through the directory, Nearby or a bare handle are created as non-friends and are not admitted until the user explicitly adds them as a friend.
- Invite links carry a random 128-bit token and expire after 7 days. "Revoke & create new invite" marks old invites revoked and creates a fresh token. Expired or malformed token links are rejected. An invite that names a saved handle with a different fingerprint must be explicitly confirmed before the saved key changes.
- Existing saved contacts default to friends on upgrade so existing conversations are not cut off. Removing a friend leaves existing messages readable but blocks new messages and calls until they are added back or an invite is accepted.
- In this local preview the policy is enforced on-device. The future relay/directory must enforce Friends only and invite expiry server-side before accepting a connection.

## Comsend mixed chats

- Secret Squirrel ↔ Secret Squirrel conversations are stored locally on-device in this preview. The E2EE message transport is not connected yet (planned for 0.3.0); do not treat 0.2.8 as providing operational end-to-end encrypted messaging or Signal-equivalent security.
- **Chats with Comsend users are not end-to-end encrypted. Comsend keeps a record of everything you send.**
- Mixed Comsend chats are opt-in. The app shows a plain warning before adding a Comsend contact or accepting a mixed chat, shows **"Not private · recorded by Comsend"** in the chat header, and repeats the warning on the Comsend discovery switch (off by default).
- Secret Squirrel does not send Comsend your own phone number, email address or other Secret Squirrel chats. Do not rely on anonymity in a mixed chat: what you send can identify you, your `#handle` is the same across chats, and the bridge will see network details such as IP addresses needed to deliver messages.
- The Comsend bridge is not connected in this build. The full notice is at <https://comsend.com.au/secret-squirrel/comsend-mixed-chats/>.

## Status

- Current version: **0.2.8** (local-first preview; directory live, message relay not connected)
- Package: `au.com.whiterabbit.secretsquirrels`
- All Secret Squirrel policies: <https://comsend.com.au/secret-squirrel/>
