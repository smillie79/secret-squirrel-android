# Secret Squirrel

Private, end-to-end encrypted messaging and calls for Android. One-to-one and group chats, with no phone number or email address needed.

**Current release:** 0.5.0 (32) on Google Play, Android 10 or newer.

> **Please read this first.** Secret Squirrel is a young app with few users and no independent audit of the current version. It does not hide your IP address unless you turn on Top Secret. If your safety depends on your messages staying private, use an audited app such as Signal.

<img src="docs/screenshots/01-identity.png" alt="Choosing a name and handle in Secret Squirrel" width="260">

## What works today

- **One-to-one text chats**, end-to-end encrypted with [OpenMLS](https://github.com/openmls/openmls) (the RFC 9420 standard).
- **Group text chats** with up to 16 people. You can have up to 32 encrypted chats at once, groups included.
- **Adding people** by `#handle`, invite link or QR code, and checking a safety number to make sure it's really them.
- **Friends only**, on by default: people you haven't added or invited can't start a chat with you.
- **Photos, files and voice notes**, up to 20 MB each. Each is locked on your phone first, and photos lose their location data.
- **Voice and video calls with screen sharing**, one to one, encrypted from phone to phone. They need a normal internet connection, and can't call 000 or any phone number.
- **Disappearing messages**, blocking, mute, app lock with a 6-digit PIN, and screenshot protection.
- **Top Secret**, off by default: sends your messages and contact lookups through Tor, so our servers don't see your IP address. If Tor can't connect, messages wait rather than going out the normal way.
- **Collecting carried messages.** If somebody with no signal gives their message to another phone, it reaches you once that phone finds internet. Phones that do the carrying are in test builds only.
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
- Messages are deleted from the server once delivered, or after 7 days.
- Your chats, contacts and keys are stored encrypted on your phone. There is no cloud backup, so if you delete the app, they're gone.
- No ads, analytics or tracking.

**Not hidden**

- While a message is waiting, the server can see which handle sent it, which handle it's for, its size and the time. It can work out who is in a group the same way.
- The server sees your IP address when you connect, unless Top Secret is on. It uses it to limit abuse and does not store it.
- With Top Secret on, your network can tell you're using Tor, and the server still sees your handle and who your messages are for. Google's wake-ups and links you open in your browser don't go through Tor.
- Carried messages are kept on the server by a label that changes daily, without names, for up to about 9 days.
- In a call, each person's phone learns the other's IP address. **Hide my address in calls** sends calls through our relay instead.
- Your handle and public key are listed in the directory so people can find you. Your name, phone and email are only searchable if you turn that on.
- Google delivers the "you have a message" wake-up. It contains no message and no sender.
- Over LoRa, anyone nearby with a radio can see the handles, size and timing, but not the message.

**Permissions:** camera for QR codes, photos and video calls, microphone for voice notes and calls, Bluetooth for LoRa radios. On Android 10 and 11, using a LoRa radio also needs location permission, because Android requires it to find Bluetooth devices. The app doesn't read your location, and never asks for your contacts.

More: [security details](docs/SECURITY-DETAILS.md), [threat model](docs/THREAT_MODEL.md), [privacy policy](PRIVACY.md).

## Security assessment

Secret Squirrel 0.5.0 has **not** had an independent audit.

The published assessments by the Mad Hatter Project, which is external to White Rabbit Project, are:

- A static cryptographic and encryption review of **0.5.0 (32)** (29 December 2026): <https://secret.comsend.com.au/security-assessment/0.5.0-crypto/>. Standard, vetted cryptography; one high finding (the Top Secret Tor route could fail open after the release shrinker renamed a class) was rectified before release, one low design note was accepted; no unresolved cryptographic finding.
- A static review of **0.3.2 (15)**: <https://secret.comsend.com.au/security-assessment/>. It does not cover anything since, including group chats, files, calls, Top Secret and the current message storage, so please don't quote it for the current version.

Our own review of part of 0.5.0 is [here](docs/AUDIT-0.5.0.md), and what we want audited is in the [audit scope](docs/AUDIT-SCOPE.md).

Found a problem? See [SECURITY.md](SECURITY.md).

## What's next

- An independent audit of the encryption, Tor and calls.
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

## Documentation

- [Changelog](CHANGELOG.md)
- [Security details](docs/SECURITY-DETAILS.md), [threat model](docs/THREAT_MODEL.md) and [security policy](SECURITY.md)
- [Privacy policy](PRIVACY.md) and [terms](TERMS.md)
- [Product specification](docs/SPEC.md), [screens](docs/UI-UX-SPEC.md) and [brand](docs/BRAND-AND-ASSETS.md)
- [Encryption library decision](docs/adr/0001-e2ee-protocol-library.md)
- Published policies: [secret.comsend.com.au](https://secret.comsend.com.au/)

## Licence

[Business Source License 1.1](LICENSE), changing to MIT on 2030-12-26. Made by White Rabbit Project. Package name: `au.com.whiterabbit.secretsquirrels`.
