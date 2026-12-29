# Secret Squirrel

Private, end-to-end encrypted messaging and calls for Android. One-to-one and group chats, with no phone number or email address needed.

**Current testing release:** 0.6.0 (34) on Google Play internal testing, Android 10 or newer. Production is 0.5.1 (33).

> **Please read this first.** Secret Squirrel is a young app with few users and no independent audit of the current version. It does not hide your IP address unless you turn on Top Secret. If your safety depends on your messages staying private, use an audited app such as Signal.

<img src="docs/screenshots/01-identity.png" alt="Choosing a name and handle in Secret Squirrel" width="260">

## What works today

- **One-to-one text chats**, end-to-end encrypted with [OpenMLS](https://github.com/openmls/openmls) (the RFC 9420 standard).
- **Group text chats** with up to 16 people. You can have up to 32 encrypted chats at once, groups included.
- **Adding people** by `#handle`, invite link or QR code, and checking a safety number to make sure it's really them.
- **Friends only**, on by default: people you haven't added or invited can't start a chat with you.
- **Photos, files and voice notes**, up to 20 MB each. Each is locked on your phone first, and photos lose their location data.
- **Voice and video calls with screen sharing**, one to one, encrypted from phone to phone. They need a normal internet connection or a town box, and can't call 000 or any phone number.
- **Town boxes.** A community can run a small relay on its own router. People on that Wi-Fi can message, send photos and call with no internet. See [town boxes](docs/TOWN-BOX.md).
- **Disappearing messages**, blocking, mute, app lock with a 6-digit PIN, and screenshot protection.
- **Top Secret**, off by default: sends your messages and contact lookups through Tor, so our servers don't see your IP address. If Tor can't connect (or the saved setting can't be read), messages wait rather than going out the normal way.
- **Collecting carried messages.** If somebody with no signal gives their message to another phone, it reaches you once that phone finds internet. Carrying is in test builds only; collecting carried messages is in normal builds.
- **Short one-to-one texts over a LoRa radio**, if both people have a Meshtastic or MeshCore radio of the same kind and have already started a chat.

## What doesn't work yet

| Feature | Where it's at |
|---|---|
| Group calls | Calls are between two people for now. |
| Reporting abuse | Reports stay on your phone and aren't sent to anyone. Blocking does work. |
| HF radio | Not in the app. See [HF transport](docs/HF-TRANSPORT.md). |

## What's private, and what isn't

**Private**

- Only you and the people in the chat can read your messages. The server carries them sealed and can't open them.
- Messages are deleted from the server once delivered, or after 7 days. Carried messages have their own limit, below.
- Your chats, contacts and keys are stored encrypted on your phone. There is no cloud backup, so if you delete the app, they're gone.
- No ads, analytics or tracking.

**Not hidden**

- While a message is waiting, the server can see which handle sent it, which handle it's for, its size and the time. It can work out who is in a group the same way.
- The server sees your IP address when you connect, unless Top Secret is on. It uses it to limit abuse and does not store it.
- With Top Secret on, your network can tell you're using Tor, and the server still sees your handle, who your messages are for, their size and the time. Google's wake-ups and links you open in your browser don't go through Tor.
- Carried messages are kept on the server under a label that changes daily, derived from the two public fingerprints and the day (no names), for up to about 9 days. The relay can see the day and the ciphertext length; the label is not a secret.
- Whoever runs a town box you join can see your handle, who you message and when, while you use it. They can't read or hear anything.
- **Hide my address in calls** sends calls through our relay, so the other person's phone can't see your IP address. It is on for new profiles, and people who already had the app keep the setting they had. With it off, each person's phone learns the other's IP address.
- Your handle and public key are listed in the directory so people can find you. Your name, phone and email are only searchable if you turn that on.
- Google delivers the "you have a message" wake-up. It contains no message and no sender.
- Over LoRa, anyone nearby with a radio can see the handles, size and timing, but not the message.

**Permissions:** camera for QR codes, photos and video calls, microphone for voice notes and calls, Bluetooth for LoRa radios. On Android 10 and 11, using a LoRa radio also needs location permission, because Android requires it to find Bluetooth devices. The app doesn't read your location, and never asks for your contacts.

More: [security details](docs/SECURITY-DETAILS.md), [threat model](docs/THREAT_MODEL.md), [privacy policy](PRIVACY.md).

## Security assessment

Secret Squirrel 0.6.0 has **not** had an independent audit, and no outside review of what is new in it.

The 0.5.0 review is a **static cryptographic and encryption review only**. It did not test runtime behaviour, the live relay, directory or call relay, and it does not cover the two 0.5.0 functional fixes (starting a chat when you already have one, and messages arriving out of order); those rest on our own regression tests and CI, not on an external review. Do not read it as a full audit or as verification of the whole app.

The published assessments by the Mad Hatter Project, which is external to White Rabbit Project, are:

- A **static cryptographic and encryption review of 0.5.0 (32)** (29 December 2026): <https://secret.comsend.com.au/security-assessment/0.5.0-crypto/>. It reviewed the 0.5.0 (32) APK built from commit `8b67798` (SHA-256 `a19fc3e406e01dd01d19e1a845253645eb87b799a83f8b9c4616c6b494090a6c`). The shipped 0.5.0 (32) build is commit `99ba454` (Play App Bundle SHA-256 `9ce79129ce01cd49ae40e8861e9ee386910f705d0da2541f95353d282b092b7e`; upload-signed release APK SHA-256 `cff3aa1220f34bb27e3d66bf9d0a0532eb856206ac1b2015d013dc31cfe26fad`), which adds photos/files/voice notes, calls/screen sharing and the Top Secret fix after the reviewed APK. The static review therefore does not cover the final release binary or those later additions; a follow-up delta review of them did not complete. Results on the reviewed build: standard, vetted cryptography; one high finding (the Top Secret Tor route could fail open after the release shrinker renamed a class) was rectified before release with a keep rule, fail-closed preference handling and a build-time APK dex check kept in CI; one low design note (the carried-parcel label is computable from public fingerprints) was accepted as a limit, not fixed. Two residuals remain open/accepted: replay-suppression ordering in native MLS (the review's check was incomplete) and carrier-layer authentication of the carried-parcel label. No unresolved cryptographic finding was confirmed.
- A static review of **0.3.2 (15)**: <https://secret.comsend.com.au/security-assessment/>. It does not cover anything since, including group chats, files, calls, Top Secret and the current message storage, so please don't quote it for the current version.

Our own review of part of 0.5.0 is [here](docs/AUDIT-0.5.0.md), and what we want audited is in the [audit scope](docs/AUDIT-SCOPE.md). Open items from the 0.5.0 review are tracked in [SECURITY.md](SECURITY.md) and [CHANGELOG.md](CHANGELOG.md).

Found a problem? See [SECURITY.md](SECURITY.md).

## What's next

- A completed external review of the 0.5.0 feature additions (files, calls) and the shipped build, then an independent audit of the encryption, Tor and calls.
- Phones carrying messages for other people, in the normal app.
- Group calls.
- Sending abuse reports.

The longer plan is in the [roadmap](docs/ROADMAP-TO-SIGNAL.md). Past versions are in the [changelog](CHANGELOG.md).

## Comsend and Anonymouse

[Comsend](https://comsend.com.au/) is a separate app from the same developer, and it keeps records. Secret Squirrel does not connect to Comsend, and there are no plans to add a connection. Nothing is sent to Comsend.

Anonymouse is planned as a separate app that could pass messages between the two. It is not part of Secret Squirrel, and is not available today. Anything passed on to Comsend would leave Secret Squirrel's end-to-end encryption and be recorded by Comsend.

## Build and checks

Requirements: JDK 17 or newer, Android SDK platform 36 and build-tools 36, and the included Gradle wrapper (Gradle 8.11.1).

`app/google-services.json` is **not** committed (it carries project-specific Firebase configuration). A clean public checkout and CI build without it: the Google Services plugin is applied only when that file is present, Firebase messaging registration is guarded, and the app falls back to periodic background sync. Release builds that need Play FCM push wakes supply `app/google-services.json` locally before building.

The default Gradle build is the **local-only 0.2.8 preview** and excludes OpenMLS. The 0.5.x production messaging profile is selected with `-PssTorCandidate=true` (`-PssTorPlayInternal=true` for the production package id); CI's mandatory `production` job runs it on `main` with all candidate instrumentation. CI also builds the minified release APK and runs `verify_apk.py` so a shrinker-renamed reflection target fails before release.

```bash
# Default local-only preview
./gradlew testDebugUnitTest lintDebug assembleDebug

# 0.5.x production messaging profile (same configuration as Play production)
# On a clean checkout first run: spike/openmls/scripts/build-android.sh
python3 tools/ss-devtools/check.py --runs 2 --production
./gradlew -PssTorCandidate=true -PssTorPlayInternal=true :app:connectedDebugAndroidTest
python3 tools/torrelay/verify_apk.py --mode play-internal --apk app/build/outputs/apk/debug/app-debug.apk
# Minified release APK and build-time Top Secret dex check
./gradlew -PssTorCandidate=true -PssTorPlayInternal=true :app:assembleRelease
python3 tools/torrelay/verify_apk.py --mode play-internal --apk app/build/outputs/apk/release/app-release-unsigned.apk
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

## Documentation

- [Changelog](CHANGELOG.md)
- [Release checklist](docs/RELEASE-CHECKLIST.md)
- [Security details](docs/SECURITY-DETAILS.md), [threat model](docs/THREAT_MODEL.md) and [security policy](SECURITY.md)
- [Privacy policy](PRIVACY.md) and [terms](TERMS.md)
- [Product specification](docs/SPEC.md), [screens](docs/UI-UX-SPEC.md) and [brand](docs/BRAND-AND-ASSETS.md)
- [Encryption library decision](docs/adr/0001-e2ee-protocol-library.md)
- Published policies: [secret.comsend.com.au](https://secret.comsend.com.au/)

## Licence

[Business Source License 1.1](LICENSE), changing to MIT on 2030-12-26. Made by White Rabbit Project. Package name: `au.com.whiterabbit.secretsquirrels`.
