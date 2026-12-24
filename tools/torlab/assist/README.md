# Secret Squirrel 7E.6 • Assistance lab

**Dry run only. Nothing is dispatched. There is no monitoring service.** Do not depend on this for assistance. In Australia call 000 for an emergency. Use synthetic contacts in testing. The optional external map action shares the selected position with the handler you open.

## Try it on a laptop

Unzip and open a terminal in this folder. Python 3.10+ has all dependencies.

    python3 tools/torlab/assist/assistant.py

For a test type lift, then lift, Dad, use this point, send pickup. The printed Maps link uses a fictional pickup at a fixed demonstration coordinate. No link is opened automatically. Also try fall, emergency and public preview. The Python CLI uses typed responses and simulated silence. The Android Activity has the actual speech and sensor integration source.

To run the automated host suite with a full JDK 17+ and Python 3.10+ use

    sh tools/torlab/assist/run.sh

TESTS.txt records the original results. Test cases cover timers, permission-independent cancellation, possible fall patterns, byte encoding, pickup selection, malformed/truncated frames, expiry, route failure, independent delivery, revocation and public preview. These synthetic tests do not measure fall sensitivity, recognition accuracy or real delivery.

## Integrate on an experimental branch

Suggested base is the corrected 7E.5b work at 6cd3731. This is a new additive source tree, not a checkout or a merged patch. Check the app namespace before integrating. No modifications to existing MLS or transport classes are necessary to try the screen.

1. Copy app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist and tools/torlab/assist into the matching locations. Merge the declarations in manifest-fragment.xml into app/src/torLab/AndroidManifest.xml only. Keep android:exported false. Target an API 34+ lab device. Use compileSdk 34+.
2. Add an internal launch action in the lab Activity. For example in Kotlin in an Activity

       startActivity(android.content.Intent(this, au.com.whiterabbit.secretsquirrels.mlsdev.assist.AssistLabActivity::class.java))

3. Add the shell host test to CI and extend the existing APK checks to require the assist package in lab only. Check the merged production manifest for unchanged permissions and no assistance components. Do not ship this test screen.
4. Build and lint on the repository runner. Android SDK and repository HEAD were unavailable on the authoring host. Only Java syntax was checked for the Activity and profile store. The host suite executes the platform-independent classes. Verify layout, permission handling, Android Keystore, device voices, actual GNSS and sensor behaviour on the S24.
5. Configure test aliases under Trusted contacts. Enable desired settings and save. Grant only wanted permissions. Voice uses a local English TTS voice and on-device recognition on supported devices. No cloud recogniser fallback. Verify speech packs offline. Prompt recording, recognition results and GPS are not saved by this lab. Test with the device offline. Check the OS speech provider separately before using sensitive data. Editing the profile suspends motion testing. The profile uses Android Keystore AES-GCM and AtomicFile under noBackupFilesDir. There is no boot service, persistent queue or lock-screen operation.

## Modes and boundaries

- Emergency check uses one prompt at a time. Touch is always available. After a deliberate start the initial check waits 60 seconds. Only the separately enabled no-response option creates an unconfirmed local preview. A failure to recognise speech can count as no recognised answer. Yes moves to structured questions and disables that timeout fallback. Later silence closes the test. Explicit send now bypasses remaining questions. Cancel, leaving the screen or process death discards an active test. A real deployment needs independently reviewed lifecycle and cancellation behaviour.
- Possible fall is an opt-in experimental accelerometer check on the main lab screen only. It looks for low acceleration, an impact, then a steady magnitude for five seconds. The numbers in Assist.Motion are synthetic test thresholds. It cannot tell whether the phone is worn. Phone drops may trigger and real falls may be missed. Never test by falling. Use Simulate possible fall, then exercise both timer settings. Automatic escalation is a separate opt-in from monitoring. No background or unattended claim.
- Each saved contact represents a test destination. The UI accepts four aliases. Fanout supports up to eight individual sessions. The UI shows local previews only. Lab.java exercises mixed outcomes. The fanout model expects verified events from the real host. It never makes the assertion that a person is helping based on receipt alone.
- Need a lift requires a single exact alias, a current point and explicit confirmation. Recheck position age before sealing. Asking for emergency help exits to the main menu where the user can deliberately start an emergency. No timeout escalation. The map button is a recipient-side simulation. Never put the external URL or name in a compact message. Build it from decoded coordinates locally and warn before opening. Arrival time can differ from capture time by hours. Show capture time and accuracy, and offer offline coordinates.
- Public preview is a separately constructed human-readable ASCII alert. It has no reference to private profile fields. A fresh point with UTC date and minute is optional. No silent removal of a requested point on overflow. Adjust the usable body budget after subtracting link framing. Anyone could read or forge an unencrypted transmission. No automated public escalation, no radio, and no implication of contact with a public authority. Do not transmit test alerts to real operators.

## Byte contract and handoff

Private format v1 uses network byte order. Byte 0 is version 1. Byte 1 contains type 0 SOS, 1 medical, 2 fall, 3 fire, 4 stranded, 5 pickup in low three bits. Bits 3, 4 and 5 indicate user confirmation, location and callback. High bits must be zero. Byte 2 is person count, zero unknown. Byte 3 flags mobility, speech and hearing assistance. Bytes 4–11 are random incident correlation within the authenticated sender scope. Bytes 12–15 are creation time, unsigned UTC seconds. Optional position adds signed latitude and longitude E7, unsigned two-byte accuracy metres and four-byte UTC fix time. Callback adds eight packed BCD bytes, international digits high nibble first, F padding. Lengths 16, 24, 30 or 38 bytes. No private notes, names or contact lists on the wire. Use a distinct authenticated application type in the host. Never treat the incident number as an envelope ID or credential.

Use the supplied 7E.5b evidence only for initial planning. With measured padding 64, 38 bytes may fit the 45-byte plaintext bucket, leaving seven bytes for inner framing. Verify the real data, application discriminator, full-ID receipts, link and accessory headers before authorising any route. At a usable budget below 228 bytes that private model cannot fit. Wait for an authorised link. A small public text may fit only when intentionally composed for that purpose. No automatic switch. The 42-byte example is body only. Link reliability remains unknown.

For live integration replace aliases with verified contact/session bindings and require separate explicit recipient selections for pickup and emergency alerts. Snapshot the approved emergency list at activation. In a single durable transaction create independent outbox rows for all authorised recipients. Use the existing per-conversation MLS writer to seal once per recipient with fresh outer identifiers. Keep the shared incident ID inside private content. Start independent workers with bounded concurrency, per-recipient retry and expiry. Check consent and revocation before each attempt. Never send a recipient list or reuse route tokens. Missing routes do not block other rows. A local handoff only permits pending acknowledgement. Verify the full 256-bit envelope association and sender before calling Fanout.verified. Responding requires a separate explicit authenticated human action. Unavailable is a response, not receipt failure. Do not silently cancel other contacts when one replies. Before enabling real sends add durable dedupe, cancellation/update messages, stale-alert handling, late receipts, accessibility testing, device reboot tests and review of false triggers.

The test code deliberately has no carrier, LoRa or satellite dependency. Optional attachments need their own authorised adapter, effective capacity and round-trip validation.
