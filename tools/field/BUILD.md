# 0.5.0 field branch

Use the supplied patches in order on a clean checkout of 34a5c414129b9074b6577a57cc412ea0b07bb8a0. With 0001 and 0002 already applied, apply only 0003. The source snapshot includes all three. No changes were pushed.

    git switch -c experiment/0.5.0-all-links 34a5c414129b9074b6577a57cc412ea0b07bb8a0
    git am /path/to/patches/000*.patch
    bash tools/field/candidate.sh

Use a disposable emulator or lab handset for instrumentation. The candidate script builds the changes and runs the host-side Gradle tests. To run device tests after connecting an isolated test target, use the following command.

    ./gradlew -PssTorCandidate=true -PssCarry=true :app:connectedDebugAndroidTest

The integrated build needs the existing Rust/UniFFI toolchain, cargo-ndk, Android NDK 28.2.13676358, SDK 36 and Gradle dependencies described in .github/workflows/ci.yml. A full build could not run here. The separate lab APK uses the same BluetoothLink, Wi-Fi and parcel implementation with its own in-memory synthetic environment. It has different discovery IDs, Direct port and stream magic. It cannot exchange parcels with the candidate.

## Local verification

On Linux with JDK 21, set JARS to an absolute folder containing Kotlin compiler and stdlib 2.2.10, script runtime 2.2.10, reflect 1.6.10, kotlinx-coroutines-core-jvm 1.8.0, annotations 13.0, junit-4.13.2.jar and hamcrest-core-1.3.jar. For the lab APK add android-36/android.jar, android-15/ containing Android build-tools 35.0.0, and r8.jar from com.android.tools:r8:8.12.14. Dependencies are not bundled. Set OUT to a private absolute build directory. Keep its generated test signing key and password out of Git.

    tools/field/test.sh
    tools/field/build-local.sh

The first script compiles the JVM sources directly, excluding Android preference code from the route enum. It runs the carried-message, pairing format, codec, routing, audio and negative tests. The scenario CSV models a single original parcel in a randomly shuffled population over 24 rounds, one seed. Holders includes the sender. A destination round of -1 means no arrival by the end. Congestion thins opportunities, battery removes selected participants, partition splits the population, outage skips twelve rounds. No geographic or physical range is implied.

## Candidate checklist

Use throwaway identities. Only debug builds with ssCarry=true include service, UI, radio sources and additional manifest permissions. The callable mailbag core remains present in the secure candidate. A Play internal build with ssCarry=true must fail. Build release separately without the flag, inspect the merged manifest and verify no CarryService, CarryBootReceiver, FieldActivity or Bluetooth advertising permission. Confirm the candidate package ends in .candidate before installation. Don't use the standalone APK for these tests.

1. Follow the uploaded README-FIRST for upgrade, relay, 32-chat, notification, Tor, LoRa, screen-off, restart, duplicate delivery and three-phone receipt cases. Run Internet only with a pre-existing mailbag as well. Queue in Auto while offline, switch to Internet only before meeting a new peer. No new inventory or parcels should leave. Switch back to resume. Already-sent copies cannot be recalled. A transmission already handed to the OS may finish.
2. Open LoRa radio → Offline field tests on Android 13+ for Direct/Aware. No LoRa hardware required. Keep Bluetooth off to isolate each Wi-Fi route. Use a fresh short test message in an existing chat. Confirm delivery on the recipient, then reconnect to carry back the receipt. Handshake success and a message tick are different events. Carrying accepts at most 1024 bytes of MLS ciphertext. BLE alone is available on Android 12+ with the service. The app can also use its internet relay, so isolate that route when collecting evidence.
3. Offline first chat is experimental. Start with two newly approved local friends (or accepted invites), no existing MLS chat, no Internet, Bluetooth off. Select each other on the field screen. Use a fresh Aware code exchanged in person. A uses Pair • A publishes, B uses Pair • B joins. This exchanges a KeyPackage and Welcome over the protected Aware path. It does not mark a contact verified. Return to chat, run sync and independently compare safety numbers before any substantive messages. Use regular Aware exchanges for queued messages. Reject wrong codes, wrong contacts, changed pins and previously established chats. A lost Welcome or acknowledgement can leave one phone ahead. This prototype does not automatically repair that state. Use new test identities after an interrupted pairing. Keep production data out.
4. Verify BLE service is paused under Internet only. Test no advertising, no exchanges, then resume Auto. Test foreground, screen locked, restart/unlock, airplane mode and one-hour sleep. The separate standalone APK deliberately stops its foreground trial on leaving its screen.
5. HF and PC5 remain unavailable. No carrier modem controls or live HF added. LoRa uses the existing companion transport. The datagram lab uses LoraProtocol for fragmentation at different synthetic budgets. It cannot establish device support. The optional acoustic test sends a code only. The auto selector is confined to synthetic testing to protect production privacy settings. No emergency delivery is promised.
