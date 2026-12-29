# Android lint review by build profile

Commands:

```bash
./gradlew --console=plain lintDebug   # default local-only preview
./gradlew -PssTorCandidate=true -PssTorPlayInternal=true --console=plain lintDebug   # production messaging profile
```

## Expected lint results

- Preview: **0 errors, 48 warnings**
- Production: **0 errors, 49 warnings**

Run `python3 scripts/check_lint_policy.py --profile preview` after the default build.
Use `--profile production` immediately after the messaging build. They overwrite
the same report. These expected counts are based on reviewed source sets.
Confirm them against clean reports before release.

The preview omits the secureText source set, including TopSecretTor.kt (one UseKtx warning).

## Review history

(2026-12-30: AndroidX Core 1.18.0, AppCompat 1.8.0 and ConstraintLayout 2.2.2 clear two
`GradleDependency` warnings (10 → 8; preview 50 → 48, production 51 → 49). `core-ktx` stays at
1.18.0 because 1.19.0 and later need `compileSdk` 37 and Android Gradle plugin 9.x; Dependabot now
ignores `androidx.core:core-ktx` 1.19.0 and later. Earlier 2026-12-29 for
Android Gradle plugin 8.13.2: its newer lint adds `AndroidGradlePluginVersion` and `OldTargetApi`,
both reviewed below, and reports one fewer of the older warnings, so each profile goes up by one.
The older section counts below were taken with 8.9.1. CI now lists the count for each issue on the
run page; correct the section that dropped from that list. Earlier updated 2026-12-29 for
0.5.1: `TopSecretTor.kt` now uses the platform `edit().putBoolean(...).commit()` so a failed
disk write is detected; the KTX `edit {}` helper returns no commit result, so the extra
`UseKtx` warning is accepted. Earlier updated 2026-12-28 for
0.5.0: the call UI is back so `ss_call`, `ss_camera` and `ss_video` are used again
(`UnusedResources` 25 → 22); the new calls/files code adds one reviewed `StaticFieldLeak`
(`Calls.kt`, application context) and one reviewed `Wakelock` warning (`CallActivity.kt`,
see below). Earlier updated 2026-12-26 for
0.4.9: the call buttons were hidden, leaving `ss_call` and `ss_video` as reviewed
`UnusedResources`, and the QR scanner's `fullSensor` orientation suppresses the generic
`DiscouragedApi` fixed-orientation warning with a comment; earlier updated for
0.4.3 after the LoRa/BLE, Top Secret and secure-text additions; 17
`MissingPermission`/`WrongConstant` errors in the BLE clients were fixed by adding explicit
`BLUETOOTH_CONNECT` callback checks, `@SuppressLint("MissingPermission")` on
permission-gated callbacks and `BluetoothStatusCodes.SUCCESS` for API 33+ characteristic
writes. The production profile adds the OpenMLS bindings; regenerating them with
`[bindings.kotlin] android = true` in `spike/openmls/rust/uniffi.toml` fixed three
`NewApi` errors from `java.lang.ref.Cleaner`, and the remaining profile-specific
`Recycle`/`ImplicitSamInstance`/`UseKtx`/`SetTextI18n` warnings were fixed in that earlier review).

This file records the review of every lint warning and the disposition of each
outstanding exception. Re-run lint before release; new warnings should be fixed or
added here with a rationale.

## 0.2.9 branch review (2026-12-22)

Re-ran `lintDebug` on `development/0.3.0` after the deletion-workflow extraction and
F12 changes: **0 errors, 42 warnings**, unchanged from the 0.2.8 review. All six issue
ids (`GradleDependency`, `IconLauncherShape`, `MonochromeLauncherIcon`, `ObsoleteSdkInt`,
`UnusedResources`, `VectorPath`) remain dispositioned below; `scripts/check_lint_policy.py`
now fails CI if an untriaged warning id appears or the documented count drifts. Dependency
upgrades remain a separate reviewed PR (Dependabot + OSV check now configured); the
test-only `org.json:json` dependency was updated to `20261213` to clear the OSV advisory
without changing app runtime dependencies.

### 0.3.0 internet-candidate update (2026-12-24)

The default local-only build and the internet secure-messaging candidate now report
**0 errors, 40 warnings**: `ss_sent` is used by the delivery indicator and
`ss_notification` by the content-free message notification, clearing two
`UnusedResources` warnings, while the reviewed issue ids below remain unchanged.
The unused `ObsoleteSdkInt` checks in the new sync service were removed and the
implicit-SAM warning was fixed. The 0.4.x production messaging profile (OpenMLS source
sets/bindings, JNA and embedded Tor dependencies) lives in
`tools/torrelay/torcandidate.gradle` and is applied with `-PssTorCandidate=true`
(`-PssTorPlayInternal=true` for the production package id). CI runs lint on both the
default preview and the production messaging profile. The current counts are listed above.

## Fixed during this review (10 warnings removed)

| Issue | Fixed in | Resolution |
|---|---|---|
| `ExifInterface` (1) | `app/build.gradle`, `MainActivity.kt` | Replaced deprecated `android.media.ExifInterface` with `androidx.exifinterface:exifinterface:1.4.2` for image orientation handling. |
| `CustomX509TrustManager` (1) | `CertificatePinner.kt` | Suppressed on `pinnedSocketFactory()` with justification: the custom manager delegates chain/hostname validation to Android's default `X509TrustManager` through `X509TrustManagerExtensions` and only adds the SPKI pin-set/expiry check; there is no validation bypass. |
| `UseKtx` (2) | `MainActivity.kt` | Replaced `Uri.parse(url)` with `url.toUri()` and `Bitmap.createScaledBitmap(...)` with `cropped.scale(...)`. |
| `SetTextI18n` (6) | `res/values/strings.xml`, `MainActivity.kt` | Moved the six literal `setText` strings into string resources (`pin_enter_six`, `pin_checking`, `call_relay_not_configured`, `report_ack`, `delete_ack`, `delete_identity_button`). |

## Production exceptions (49 warnings)

### UnusedResources — 22 warnings

**Decision: accepted for 0.2.8; remove or use in the 0.3.0 UI build.**

Resources flagged:

- `values/ss.xml`: `ss_honey` colour, `ss_message` and `ss_time` dimens;
- `drawable/`: `ss_incoming`, `ss_mono`, `ss_moon`, `ss_outgoing`, `ss_people`,
  `ss_plus`, `ss_smile`, `ss_type`;
- `mipmap-hdpi/`: `ss_chatter`, `ss_chatter_fg`, `ss_dash`, `ss_dash_fg`, `ss_pip`,
  `ss_pip_fg`, `ss_professor`, `ss_professor_fg`, `ss_vix`, `ss_vix_fg`;
- `values/strings.xml`: `skeleton_subtitle`.

(`ss_call`, `ss_camera` and `ss_video` are used again by the 0.5.0 call UI and dropped off
this list.)

These are delivered brand/mascot assets and design-token stubs kept for the remaining
screens and fallback mascots. They contain no user data, code, permissions or network
surface. Removing them during a privacy-hardening review would add asset churn with no
security benefit; they are scheduled for pruning/usage during 0.3.0 UI work.

### GradleDependency — 8 warnings

**Decision: accepted; pinned versions are intentional for this reviewed build.**

Newer versions are available for `androidx.core:core-ktx` (1.20.0; 1.19.0 and later need
`compileSdk` 37 and Android Gradle plugin 9.x, so Dependabot ignores it),
`com.google.android.material:material`, `com.google.firebase:firebase-bom`,
`androidx.lifecycle:lifecycle-runtime-ktx`, and the four `androidx.test` artifacts.
`androidx.appcompat:appcompat` 1.8.0 and `androidx.constraintlayout:constraintlayout` 2.2.2
are at the current stable release.
Dependency upgrades are kept out of the privacy-hardening commit so the verified test
results are attributable to the reviewed code. Re-evaluate and run the full unit,
instrumented and lint suites before the Play release (or in a dedicated dependency PR).
`androidx.exifinterface:exifinterface:1.4.2` was added only to fix the security-relevant
`ExifInterface` warning and is at the current stable release.

### AndroidGradlePluginVersion — 1 warning

**Decision: accepted; 8.13.2 is chosen on purpose.**

Lint suggests a newer Android Gradle plugin. The 9.x versions replace the Kotlin plugin and need a
newer Gradle, so that move is its own change with its own testing. This affects the build only.

### OldTargetApi — 1 warning

**Decision: accepted; the app targets API 36 until a newer one is tested on phones.**

Raising `targetSdk` changes how Android treats the app (background work, permissions and
notifications), which affects messages and calls arriving. It needs phone testing first, so it is
not part of a build-tool update.

### IconLauncherShape — 5 warnings

**Decision: accepted visual exception; follow-up with design.**

`AndroidManifest.xml` uses `@mipmap/ss_shadow` as the round icon, and the five density
PNGs are not circular. Launchers on Android 8+ use the adaptive icon; the non-circular
round fallback is visible only on legacy/round-mask surfaces. A circular/adaptive round
asset is a design follow-up, not a privacy or security issue.

### MonochromeLauncherIcon — 1 warning

**Decision: accepted; design follow-up.**

`mipmap-anydpi-v26/ss_shadow.xml` has no `<monochrome>` layer, so themed-icon devices
fall back to the normal adaptive icon. Adding a monochrome layer requires design sign-off
on the themed rendering; it has no security impact.

### VectorPath — 1 warning

**Decision: accepted; static brand asset.**

`drawable/ss_mono_swirl.xml` contains a 1,356-character vector path. It is a static
brand/mascot vector, not an animated or repeated per-frame draw; performance impact is
negligible. Re-optimize or rasterize only if profiling shows a problem.

### ObsoleteSdkInt — 1 warning

**Decision: accepted; conventional Android resource layout.**

`mipmap-anydpi-v26/` is redundant with `minSdkVersion 29`, but it is the standard
adaptive-icon folder emitted by Android Studio and tools. Merging folders is harmless
busywork with no runtime or security effect; accepted.

### StaticFieldLeak — 3 warnings

**Decision: accepted; application context only.**

`LoraRadio` is a process-lifetime object holding `MeshtasticBle` and `MeshCoreBle`; both are
constructed with `context.applicationContext` from `LoraRadio.ensureBle`, so the held
`Context` is the application context and cannot leak an Activity. Lint cannot infer the
application context through the constructor; accepted. `Calls` (0.5.0) is the process-lifetime
call controller (it lets a call ring with the app closed) and stores only
`context.applicationContext` in `Calls.app`; accepted.

### UnusedAttribute — 1 warning

**Decision: accepted; version-gated manifest attribute.**

`BLUETOOTH_SCAN` declares `android:usesPermissionFlags="neverForLocation"`, an API 31+
attribute ignored on Android 10–11 (minSdk 29). It is required on Android 12+ to state that
the scan is not used to derive location; accepted.

### UseKtx — 5 warnings

**Decision: accepted; LoRa and Top Secret preferences use the platform API.**

Four `SharedPreferences.edit().put…().apply()` calls remain in `LoraRadio.kt`; the calls are
functionally equivalent to the KTX extension and are covered by the LoRa radio tests. No
security or correctness impact; accepted. In 0.5.1 the production-only `TopSecretTor.kt`
`setEnabled()` uses `edit().putBoolean(...).commit()` deliberately so it can detect a failed
disk write; the KTX `edit {}` helper returns Unit and would hide that result, so the warning
is accepted. The remaining `GroupChatScreens.kt` literal `setText("Group")` moved to the
`group_default_name` string resource.

### Wakelock — 1 warning

**Decision: accepted; proximity screen-off lock driven by call state.**

`CallActivity.holdToEar()` acquires or releases the proximity-screen-off `PowerManager.WakeLock`
as the call UI state changes: it is held only while a voice call is at the ear, and released
when that state clears and from `leave()` on hang-up. Lint wants a `try/finally` around an
acquire/release pair in one method, but the lock is deliberately held across those state
changes (and it is a proximity screen-off lock, not a CPU wake lock); every exit path calls
`holdToEar(false)`.

## Verification expectations

- No `lint` warning is allowed to mask a security/privacy issue; the security-relevant
  warnings found in earlier rounds (`ExifInterface`, `CustomX509TrustManager`, `UseKtx` /
  `SetTextI18n`) were fixed or explicitly justified, and the 0.4.x production profile has
  no `NewApi`, `MissingPermission` or `WrongConstant` errors.
- Run both `lintDebug` profiles before release and update this file if the count or issue
  ids change.
