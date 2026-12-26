# Android lint review — 0.2.8

Command: `./gradlew --console=plain lintDebug`  
Result at review time: **0 errors, 49 warnings** (updated 2026-12-26 for 0.4.2 after the
LoRa/BLE, Top Secret and secure-text additions; 17 `MissingPermission`/`WrongConstant`
errors in the BLE clients were fixed by adding explicit `BLUETOOTH_CONNECT` callback
checks, `@SuppressLint("MissingPermission")` on permission-gated callbacks and
`BluetoothStatusCodes.SUCCESS` for API 33+ characteristic writes).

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
`UnusedResources` warnings, while the six reviewed issue ids below remain unchanged.
The unused `ObsoleteSdkInt` checks in the new sync service were removed and the
implicit-SAM warning was fixed. Candidate-only dependencies and source sets live in
`tools/torrelay/torcandidate.gradle`, applied only with `-PssTorCandidate=true`, so the
default dependency block and Lint's dependency detector are unchanged. The candidate
adds only JNA for the OpenMLS Android binding; review its dependency warning before
production promotion.

## Fixed during this review (10 warnings removed)

| Issue | Fixed in | Resolution |
|---|---|---|
| `ExifInterface` (1) | `app/build.gradle`, `MainActivity.kt` | Replaced deprecated `android.media.ExifInterface` with `androidx.exifinterface:exifinterface:1.4.2` for image orientation handling. |
| `CustomX509TrustManager` (1) | `CertificatePinner.kt` | Suppressed on `pinnedSocketFactory()` with justification: the custom manager delegates chain/hostname validation to Android's default `X509TrustManager` through `X509TrustManagerExtensions` and only adds the SPKI pin-set/expiry check; there is no validation bypass. |
| `UseKtx` (2) | `MainActivity.kt` | Replaced `Uri.parse(url)` with `url.toUri()` and `Bitmap.createScaledBitmap(...)` with `cropped.scale(...)`. |
| `SetTextI18n` (6) | `res/values/strings.xml`, `MainActivity.kt` | Moved the six literal `setText` strings into string resources (`pin_enter_six`, `pin_checking`, `call_relay_not_configured`, `report_ack`, `delete_ack`, `delete_identity_button`). |

## Outstanding exceptions (49 warnings)

### UnusedResources — 23 warnings

**Decision: accepted for 0.2.8; remove or use in the 0.3.0 UI build.**

Resources flagged:

- `values/ss.xml`: `ss_honey` colour, `ss_message` and `ss_time` dimens;
- `drawable/`: `ss_camera`, `ss_incoming`, `ss_mono`, `ss_moon`,
  `ss_outgoing`, `ss_people`, `ss_plus`, `ss_smile`, `ss_type`;
- `mipmap-hdpi/`: `ss_chatter`, `ss_chatter_fg`, `ss_dash`, `ss_dash_fg`, `ss_pip`,
  `ss_pip_fg`, `ss_professor`, `ss_professor_fg`, `ss_vix`, `ss_vix_fg`;
- `values/strings.xml`: `skeleton_subtitle`.

These are delivered brand/mascot assets and design-token stubs kept for the remaining
screens and fallback mascots. They contain no user data, code, permissions or network
surface. Removing them during a privacy-hardening review would add asset churn with no
security benefit; they are scheduled for pruning/usage during 0.3.0 UI work.

### GradleDependency — 10 warnings

**Decision: accepted; pinned versions are intentional for this reviewed build.**

Newer versions are available for `androidx.core:core-ktx`, `androidx.appcompat:appcompat`,
`com.google.android.material:material`, `androidx.constraintlayout:constraintlayout`,
`androidx.lifecycle:lifecycle-runtime-ktx`, and the four `androidx.test` artifacts.
Dependency upgrades are kept out of the privacy-hardening commit so the verified test
results are attributable to the reviewed code. Re-evaluate and run the full unit,
instrumented and lint suites before the Play release (or in a dedicated dependency PR).
`androidx.exifinterface:exifinterface:1.4.2` was added only to fix the security-relevant
`ExifInterface` warning and is at the current stable release.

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

### StaticFieldLeak — 2 warnings

**Decision: accepted; application context only.**

`LoraRadio` is a process-lifetime object holding `MeshtasticBle` and `MeshCoreBle`; both are
constructed with `context.applicationContext` from `LoraRadio.ensureBle`, so the held
`Context` is the application context and cannot leak an Activity. Lint cannot infer the
application context through the constructor; accepted.

### UnusedAttribute — 1 warning

**Decision: accepted; version-gated manifest attribute.**

`BLUETOOTH_SCAN` declares `android:usesPermissionFlags="neverForLocation"`, an API 31+
attribute ignored on Android 10–11 (minSdk 29). It is required on Android 12+ to state that
the scan is not used to derive location; accepted.

### UseKtx — 4 warnings

**Decision: accepted; LoRa preferences use the platform API.**

Four `SharedPreferences.edit().put…().apply()` calls remain in `LoraRadio.kt`; the calls are
functionally equivalent to the KTX extension and are covered by the LoRa radio tests. No
security or correctness impact; accepted.

### SetTextI18n — 1 warning

**Decision: accepted; non-user-facing debug/status text.**

One literal `setText` remains in `GroupChatScreens.kt`; it is a non-translatable runtime
status string, not user content; accepted.

## Verification expectations

- No `lint` warning is allowed to mask a security/privacy issue; the security-relevant
  warnings found in this round (`ExifInterface`, `CustomX509TrustManager`, `UseKtx` /
  `SetTextI18n`) were fixed or explicitly justified.
- When 0.3.0 adds the relay/transport, re-run `lintDebug` and update this file.
