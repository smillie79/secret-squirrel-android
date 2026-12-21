# Secret Squirrel

Private, end-to-end encrypted messaging, calls, photos and attachments for Android.

- **App name:** Secret Squirrel
- **Package:** `au.com.whiterabbit.secretsquirrels`
- **Status:** 0.2.3 (5) local-first preview. Onboarding, encrypted on-device storage, local chats, photo/file/voice-note messages, contacts, search, first-contact confirmation, reporting flow, save-a-copy and PIN lock are implemented. 0.2.1 made the PIN protect the data key, added lockout after wrong PINs, moved the vault to private files storage and wrote it atomically. 0.2.2 added global disappearing-message cleanup with media deletion, in-memory AAC voice notes, a restricted camera capture folder, duplicate-free handles with a suffix helper, Signal-style 60-digit safety numbers requiring full fingerprints, and the remaining smaller security fixes. 0.2.3 adds optional photo avatars for your profile and local contacts, opt-in Comsend contact groundwork for mixed chats, and the Terms & conditions disclosure covering Comsend mixed chats. The relay, directory, end-to-end transport protocol, Comsend bridge and peer-to-peer calls are not connected yet.
- **Platform:** Android 10+ (minSdk 29), compile/target SDK 36
- **Licence:** [MIT](LICENSE)
- **Source:** https://github.com/smillie79/secret-squirrel-android

## Purpose

Secret Squirrel is a separate, anonymous messaging app. It is intended for conversations that leave no server-side record: messages, photos taken in the app, attachments, voice calls and video calls, end-to-end encrypted, with no recording and no back-to-base archive.

It is separate from Comsend: the two apps do not share identity, keys, contact lists or servers. Users can opt in to mixed Secret Squirrel ↔ Comsend chats. As set out in the [Terms & conditions](TERMS.md), end-to-end encryption does not extend to Comsend: mixed conversations and the files sent in them are logged by Comsend, while the Secret Squirrel identity stays anonymous and is not disclosed.

## Security baseline in 0.2.3

- The local vault (identity, settings, contacts, chats, call history and reports) is encrypted with AES-256-GCM using a key held in Android Keystore, and stored only in the app's private files directory (removed by "Clear storage" or uninstalling, not by "Clear cache"). Attached media is encrypted with the same Keystore key.
- Clearing Secret Squirrel's storage in Android settings, or uninstalling the app, deletes the local chat history, media and identity together. There is no server copy, cloud backup or recovery.
- The identity key pair is generated in Android Keystore (EC P-256); only its public SHA-256 fingerprint is stored in the vault.
- Uploaded avatar photos (profile and local contacts) are decoded, oriented, centre-cropped to 512×512 JPEG (metadata stripped) and stored in encrypted vault media; the mascot avatars remain available and can be restored at any time.
- Chats and media are encrypted with a random per-vault data key (AES-256-GCM); the whole vault file is then sealed again with the Android Keystore key. With app lock on, the data key is wrapped with a key derived from the 6-digit PIN (PBKDF2-HMAC-SHA256, 310,000 iterations, random salt), so the vault cannot be opened without the PIN. After 4 wrong PINs the unlock screen locks for 30 seconds, doubling up to 1 hour. An optional setting (off by default) erases everything after 10 wrong PINs in a row; changing or turning off the PIN asks for the current one. No PIN hint or recovery question.
- Cloud backup and device transfer are disabled (`allowBackup="false"` and all domains excluded from extraction rules).
- Cleartext traffic is disabled (`usesCleartextTraffic="false"`); the app currently requests no network permission.
- Screenshot and screen-recording protection (`FLAG_SECURE`) is on by default and toggleable in Settings.
- Release builds enable R8 minification and resource shrinking; release signing uses V2/V3 schemes and file sharing uses a non-exported FileProvider.
- Advisory device checks cover root indicators, hooking/tracing, debugger attachment, emulator indicators, release-signature verification and Android Keystore key attestation.
- No advertising, analytics or third-party tracking SDKs.
- A release build embeds provenance naming the clean git commit that produced it.

## Implemented in 0.2.3

- Onboarding: welcome, optional display name and mascot or uploaded photo avatar, generated two-word `#handle` with reroll, optional 6-digit PIN lock and a one-tap local-only notice.
- Chats / Calls / Settings navigation using the delivered design assets and light/dark palette.
- Local encrypted conversations with text, photos from the phone or system camera, files and recorded voice notes (up to 5 minutes); local disappearing-message timers, mute and delete.
- Optional local contacts and search by name, `#handle`, phone or email, including local contact photos; paste-invite parsing; first-contact confirmation and safety-number screens.
- Opt-in Comsend contact groundwork: add a Comsend contact by email/phone for mixed chats, a Comsend discovery switch (off by default), a neutral "Comsend · mixed chat" label, and Terms & conditions disclosure. The Comsend bridge and transport are not connected yet.
- Report abuse flow that builds the local conversation snapshot, records the report on this phone for relay submission and blocks the contact locally (no relay is connected yet, so nothing is transmitted).
- Save a copy: export chats as text, contacts as vCard and stored media as a ZIP through the Android system file picker; no restore or import.
- Settings: profile (optional phone/email), screen-capture protection, discovery switches, read receipts, notification previews, auto-download, app lock, blocked contacts, storage information, security explainer and delete identity.
- Calls tab and call screen are local UI shells; peer-to-peer calling is not connected yet and calls are never recorded.

## Still to connect

See [docs/SPEC.md](docs/SPEC.md) and [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md).

- Choose and integrate the vetted E2EE protocol and its licence.
- Relay/directory service for handle lookup, encrypted envelope delivery, abuse-report transmission, IP recording/restriction and server-enforced blocks.
- Peer-to-peer WebRTC voice/video calls with authenticated signalling; no recording anywhere.
- QR code generation/scanning for invites and safety numbers.

## Build and checks

Requirements: JDK 17 or newer, Android SDK platform 36 and build-tools 36, and the included Gradle wrapper (Gradle 8.11.1).

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
./gradlew connectedDebugAndroidTest   # requires an emulator or device
```

Release signing material is supplied only through environment variables (`SS_KEYSTORE`, `SS_KS_PASS`, `SS_KS_ALIAS`), never committed:

```bash
SS_KEYSTORE=/path/to/secret-squirrel.jks \
SS_KS_ALIAS=key0 \
SS_KS_PASS="$(cat /path/to/keystore-password)" \
./gradlew assembleRelease bundleRelease
```

## Documentation

- [Product specification](docs/SPEC.md)
- [UI and UX specification — every screen](docs/UI-UX-SPEC.md)
- [Brand and graphic asset brief](docs/BRAND-AND-ASSETS.md)
- [Threat model](docs/THREAT_MODEL.md)
- [Terms & conditions](TERMS.md)
- [Security policy](SECURITY.md)
