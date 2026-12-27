# Patch 0004 • Talk lab

The upstream base is 34a5c414129b9074b6577a57cc412ea0b07bb8a0. Use a clean experimental branch. Choose one route.

* Already running patches 0001–0003 from the Field package — apply only 0004.
* On the uploaded pair 0001–0002 — apply 0003 then 0004.
* On the clean upstream base — apply all four in numeric order.

    git switch -c experiment/0.5.0-talk
    git am /path/to/patches/0004-*.patch

For a plain file named 0004-Talk.patch, use git am /path/to/0004-Talk.patch instead. Stop on a conflict and check the base. Do not reapply prior patches or use Play signing. The original 0.5.0 README-FIRST is historical. The debug-only restrictions in 0003 and 0004 take priority.

## Android candidate

Use the JDK, Android SDK/NDK, Rust and cargo-ndk prerequisites from the existing CI. The shared Field build instructions in tools/field/BUILD.md apply. Run tools/field/candidate.sh. In the candidate, go to LoRa radio → Offline field tests → Talk lab. Internet only prevents local Talk sessions. Test with your lab identities, leave the integrated Bluetooth service off or disable Bluetooth to isolate the radio under test. The launcher and Talk classes only enter the carry-enabled candidate debug variant.

The standalone test package is separate from the candidate and shares the Talk sources. Run tools/field/build-local.sh to rebuild it with the local Android 36 jar, Android 35 tools, D8 8.12.14 and Kotlin dependencies documented in BUILD.md. It needs the same lab signing key to update a previous build in place. Keep generated keys outside Git. tools/field/test.sh also requires g++, JDK keytool and JUnit 4.13.2. See TALK.txt for the phone sequence.

## Transport design

The field screen hands off Wi-Fi Direct and Wi-Fi Aware sockets to a TLS 1.3 session with an explicit in-person check. The nRF bridge uses the same authenticated conversation over a separate local hotspot on each node. No application payload is offered until both sides send READY after comparing the code. The session is independent of MLS. Voice uses Android MediaCodec Opus with 48 kHz mono PCM, 20 ms input blocks, target 12 kbit/s. Live voice streams immediately. A voice note is one bounded batch. The player and recorder share the floor by convention. Backpressure, interference, simultaneous speech and codec buffering can cause audible loss. Screen-off, locking, scarce bandwidth and latency require physical testing.

## Optional ESP32-S3 + nRF24L01+ bench trial

The example sketch is in tools/field/NrfBridge. This is uncompiled hardware-test source. It defaults to disabled. Use two boards, one configured as A and one as B. Check the example SPI pins against your specific board and peripherals before connecting. Verify module voltage, supply under load, antenna, permitted settings and local spectrum conditions before enabling. Configure an authorised bench channel identically on both boards. Use Arduino ESP32 3.x and RF24 1.4.x. The sketch requests the lowest radio power setting and 1 Mbit/s. It makes no automatic range or legal compliance assumptions.

Read each node's temporary AP passphrase on its own serial console at 115200 on startup. Connect one test phone to Squirrel-04-A and one to Squirrel-04-B, accepting the lack of internet. Disable mobile data. Choose Node B first then Node A promptly. Node A initiates TLS. Check both screens and repeat small text, probe, note and live speech tests in that order. Reboot both nodes before a clean restart. Avoid multiple pairs in one area since the pipe identifiers are shared.

The radios transport opaque stream bytes in 32-byte packets, 19 bytes available after session and sequence fields. A polls and B replies. Duplicate suppression and retransmission are in Link.h. The C++ host model exercises this exact header with dropped and duplicated frames. It does not emulate ESP32 timing, Wi-Fi contention, actual transceiver sensitivity or voice latency. A TLS connection is not a throughput guarantee. Start with text. If speech stalls, collect logs and compare notes before increasing distance.

## Verification boundaries

The host tests include a TLS 1.3 loopback using temporary JDK key pairs, two-way framing, bounds checks, malformed data, backlog limits, note packing, and the previous carry and routing suite. The Android Keystore and Android audio pipeline need phone testing. The full Rust/Android deliverable needs the native build environment. No carrier or HF radio interface was activated.
