# Aurora R3 review

Part of 0.5.5. No dependency, relay protocol or permission changes. The faster call setup that was added alongside it is described in `CHANGELOG.md`.

## Call behaviour

The serial worker still handles all signalling sends. Periodic polls wait while the local offer or answer is being prepared. Once that signal is enqueued, polls can follow it on the same worker. A queued poll from an obsolete phase becomes a no-op. An already-running sync can still delay a send. The ring, connect and reconnect timeouts, reachability checks and wake configuration remain unchanged.

Answer and decline actions use a random local Android intent identifier that expires on answer, end or replacement. Permission results are checked against the local call before enabling the microphone, camera or display sharing. The identifier contains no contact or network information.

## Local checks

Run in the checkout root.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python3 scripts/validate_test_reports.py unit
python3 scripts/check_lint_policy.py --profile preview
python3 scripts/check_architecture.py --strict
```

For hardware testing build the messaging candidate using the existing native build and signing process. The default preview cannot place live calls. Confirm the exact package with scripts/check_call_push.py and verify the installed build on both phones. A saved push registration alone does not demonstrate a wake.

## Timed trials

```sh
python3 scripts/call_trials.py --template > trials.csv
python3 scripts/call_trials.py trials.csv
```

Keep the CSV outside Git. Use one file per build. The template covers five trials per direction between Blackview and each of Pixel and S24, in two receiver states. Keep the sender foregrounded. For unlocked trials leave the receiver unlocked in another app and answer the heads-up notification. For locked trials turn the receiver screen off and answer from the incoming call UI or notification. Never force a sync during a timed trial. Record whether the phone is thermally restricted and whether the default network is available separately. Repeat with foreground chat open as a diagnostic control outside the timed dataset.

Use a single observer clock. Enter whole milliseconds from dial to first visible incoming alert in ring_ms, then from tapping Answer to confirmed two-way speech in answer_to_audio_ms. Leave unobserved timings empty. Confirm two-way speech for 30 seconds and clean hang-up before entering pass. Other results are no_ring, unanswered, stalled, one_way and dropped. Leave all three fields empty for an unrun trial. A single observed ring does not prove push was the cause.

Exit zero requires all 40 passes. Timing distributions use available observations only, with nearest-rank p95. Read misses and pending counts alongside timing. Suggested review goals are median dial-to-ring below 5 seconds, p95 below 10 seconds and median answer-to-audio below 3 seconds. The script does not certify these goals or predict reliability at scale.

## Locating delays

On a debuggable messaging build use an Android Studio system trace with app trace events enabled. These markers use static names with no message contents or identifiers. The app writes no trace file. Keep system traces private. Release builds skip the markers.

- Sender SS.dial, SS.callServers, SS.queueSignal and SS.flushSignal distinguish media preparation and the sync that sends signalling. SS.poll covers a separate poll.
- Receiver SS.pushReceived, SS.wakeSync, SS.sync and SS.ringRequested distinguish the callback, background work, transport and dispatch. A dispatch request does not prove the notification appeared.
- SS.answer and SS.connected mark answer handling and connected UI updates. Connected can appear more than once. Use the first transition and verify audible speech separately.

Do not subtract timestamps from different device traces. Background sync also handles ordinary traffic. Use isolated tests with one call in progress.

## Regression checks

1. Decline a call and immediately place another. Delayed actions from the first must not affect the second. Repeat with microphone permission, camera permission and screen share consent pending. Cancel the original call while the prompt is visible.
2. Test screen rotation during permission prompts. Check muted, blocked and unverified changed-key cases remain silent under existing policy. Keep Top Secret enabled for a separate negative test and verify calls stay disabled.
3. On a narrow screen and at large font sizes, scroll both choice menus and cancel. Try each action. Check TalkBack, Classic, Highlands, Full Squirrel, night mode and capture protection. Check all 60 digits against the other phone.
4. In Full Squirrel, record a voice note, pause speaking, cancel, repeat and send. Check duration, playback, delivery and process restart. Test photo, MP3, MP4, ZIP and TXT in both directions. Check video, screen sharing and stopping projection.
5. Compare equal-length idle periods with the same phone, charge state, network and screen state. Record battery consumption, wake frequency and thermal restrictions. Do not infer battery savings from the queue tests alone.
