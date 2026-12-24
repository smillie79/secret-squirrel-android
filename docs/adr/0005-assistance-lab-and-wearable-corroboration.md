# ADR-0005 — Assistance Lab Integration and Wearable Corroboration

- **Status:** 7E.6 Assistance Lab accepted for experimental lab use (2026-12-24).
  7E.7 wearable integration is a design proposal only; no wearable code or live
  dispatch is included. No radio transmission, public broadcast, monitoring service or
  production merge.
- **Decision owner:** Ian Smillie (release owner); engineering recommendation by Alice
- **Branch/base:** `experiment/7e6-assistance-lab`, based on corrected 7E.5b commit
  `6cd3731`; frozen `e458ecb` and all prior experiment refs remain unchanged.
- **Related ADRs:** ADR-0002 (four modes and Offline Connectivity), ADR-0003 (compact
  profiles/adapter design), ADR-0004 (constrained transport readiness and 7E.5b
  correction)

## 1. 7E.6 Assistance Lab — integrated scope

The supplied `Secret-Squirrel-7E6-Assistance-Lab.zip` (SHA-256
`66782884aca9ee4ba7e86a8776324ffa6494f4c6682f4747a1c68a23e2702d22`) was integrated
into the Tor lab debug source set only:

- `app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/assist/` — `Assist`,
  `AssistLabActivity`, `Fanout`, `Pickup`, `ProfileStore`, `PublicTest`.
- `tools/torlab/assist/` — supplied `assistant.py`, `check.py`, `Lab.java`, `run.sh`,
  README/TESTS plus a new `AssistSizingTest.java` and OpenMLS matrix CSV.
- `app/src/torLab/AndroidManifest.xml` — merged lab-only permissions
  (`RECORD_AUDIO`, `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`), optional
  microphone/GPS features, speech/TTS service queries and unexported
  `AssistLabActivity`.
- `TextLab.kt` — internal "Assistance lab (test only)…" launch button.
- `app/src/torLabTest/.../assist/AssistLabInstrumentedTest.kt` — Android Keystore
  profile round-trip/encryption/clear, dry-run Activity start and TextLab launch action.

No production source, manifest, permission or dependency was changed. Default
debug/release APK badging and manifest XML tree remained byte-identical to the 7E.5b
baseline; `verify_apk.py` now also fails a default APK that contains assistance classes,
`AssistLabActivity`, or the two location permissions, and requires them in the lab APK.

**Dry run only:** no live emergency messages are transmitted, no radio/carrier/LoRa/
satellite dependency exists, public alerts are preview/encoding only, and there is no
monitoring service. In Australia call 000 for an emergency.

## 2. Feature review and implementation discrepancies

| Area | Review result / discrepancy |
|---|---|
| Foreground activity | Unexported, `FLAG_SECURE`, single scroll screen, no background service, boot receiver, persistent queue or lock-screen operation. Active flow/pickup is cancelled/discarded on pause or process death, matching README. No UI state restoration. |
| Local speech recognition | API 31+ `createOnDeviceSpeechRecognizer`, `EXTRA_PREFER_OFFLINE=true`, gated by `RECORD_AUDIO` and `isOnDeviceRecognitionAvailable`; no cloud recogniser fallback. Touch answers are always available. TTS selects a non-network English voice. Device voice/speech-pack behaviour and real recognition accuracy remain physical validation items. |
| Profile storage | `ProfileStore` uses AndroidKeyStore AES-256-GCM, random 12-byte IV, `AtomicFile` under `noBackupFilesDir`, max 16 KiB; `clear()` deletes file and key. Instrumentation confirms plaintext synthetic alias is absent from the raw file. Key is not user-auth-bound; lab-only data should never contain real sensitive data. |
| GPS permissions | Lab manifest only; runtime permission button requests audio + coarse/fine location. `startGps` uses `GPS_PROVIDER` and requires `ACCESS_FINE_LOCATION`; a coarse-only grant produces no fixes (documented discrepancy; strict precision retained for lab). Fixes older than 120 s or accuracy >65,535 m are rejected; capture time and accuracy are shown. No background location. |
| Emergency contact distribution | UI accepts four distinct synthetic aliases; `Fanout` supports up to eight independent sessions. Host scenario is exactly `{Dad=WAIT_ROUTE, Mum=DELIVERED, Alex=RESPONDING}`. `DELIVERED` (authenticated receipt) remains distinct from `RESPONDING` (explicit human action). Live verified contact/session bindings and durable independent outbox rows are not implemented. |
| Fall detection | Opt-in foreground accelerometer model only on main menu: low acceleration → impact → 5 s steady magnitude → prompt; separate `manual` and `autoFall` timeout opt-ins; 60 s cancellation; cooldown. Experimental thresholds; phone drops may trigger and real falls may be missed; no physical fall testing; never escalate automatically without separate consent. |
| Pickup workflow | Requires exact alias, fresh point, explicit confirmation and rechecks freshness before sealing. One recipient only; map URL is constructed locally on the recipient side (`https://www.google.com/maps/search/?api=1&query=<lat>%2C<lon>`); no URL/name on the compact wire payload. Emergency answer diverts to the main menu for deliberate emergency start; no timeout escalation. |
| Public preview | Separate constructor takes only kind, fresh optional point, UTC time and usable byte budget; no profile/contact/callback/private fields. Refuses truncation. Activity is preview-only; the default 45-byte budget is an input "after link overhead" and no real link framing exists. Unencrypted and unverifiable; never automatically selected after private failure. |
| Private payload/MLS | `Assist.Alert` encodes 16/24/30/38-byte v1 payloads (network byte order; optional E7 position + accuracy/time; optional packed BCD callback). Actual OpenMLS matrix confirms all four map to 190-byte base envelope, 211 with 21-byte AAD and 228 complete framed, fitting 230/233 only. Full 256-bit receipt association retained (34-byte receipt also 228). **No host application-type dispatch or live MLS send is wired in 7E.6**: the supplied README's "distinct authenticated application type in the host" remains a handoff requirement; the matrix seals payload bytes as ordinary MLS application plaintext only. |
| Python simulator discrepancies | `simulate_group` is a route/capacity preview (`FITS_MODEL`/`WAIT_CAPACITY`/`WAIT_ROUTE`) and does not model DELIVERED/RESPONDING; Java `Fanout`/`Lab` is authoritative for the independent-ack scenario. Python `pickup` returns `None` for "emergency" rather than Android's `OFFER_HELP` route; Android remains authoritative. Existing 17 pickup-path checks cover lift/cancel/unrecognised paths, not the emergency branch. |
| Fanout revocation | `revoke()` replaces any row state, including terminal DELIVERED/RESPONDING, with REVOKED. This gives consent revocation precedence but post-delivery revocation is not separately tested; keep in review backlog. |
| Activity local preview | Preview lists recipients as "simulated queue only" and does not call `Fanout.localResult`/`verified`; per-contact state transitions exist only in the pure host model/tests. That is consistent with dry run but means the screen is not a live delivery tracker. |

### Fixed during integration

1. `AssistLabActivity.publicPage()` referenced local `preview` in a listener before its
   declaration; reordered declaration so the Activity compiles.
2. Lint `MissingPermission` on `requestLocationUpdates` was resolved with an explicit
   `checkSelfPermission(ACCESS_FINE_LOCATION)` guard in `startGps()` (also documents
   the coarse-only limitation).
3. `onSensorChanged()` now posts a possible-fall start to the main `Handler` and
   rechecks `home && monitoring && resumed`, avoiding UI/listener mutation inside the
   sensor callback.

## 3. OpenMLS validation (7E.6)

`spike/openmls/rust/src/bin/ss_mls_assist_matrix.rs` drives a real two-member OpenMLS
group at padding 64 with 21-byte AAD metadata and 17-byte outer hint, including
`encrypt_with_aad`/`decrypt_with_aad` round trips. Committed output:
`tools/torlab/assist/openmls-assist-matrix.csv`.

| Input | Plaintext | Base envelope | With 21-B AAD | Complete framed | Fits 230/233 |
|---|---:|---:|---:|---:|---|
| Private alert base | 16 | 190 | 211 | 228 | Yes |
| Private alert + callback | 24 | 190 | 211 | 228 | Yes |
| Private alert + location | 30 | 190 | 211 | 228 | Yes |
| Private alert + location + callback | 38 | 190 | 211 | 228 | Yes |
| Full 256-bit compact receipt | 34 | 190 | 211 | 228 | Yes |
| Padding-64 boundary | 45 | 190 | 211 | 228 | Yes |
| Boundary +1 | 46 | 254 | 275 | 292 | No |

All four private payload sizes and the full-ID receipt sit in the same padding-64
bucket as the 7E.5b matrix. The 38-byte private alert therefore fits 228 complete with
seven bytes of plaintext headroom to the 45-byte bucket edge; it does not fit
180/200/220. Existing transport consent, route pinning, expiry, full-ID receipt
association and no-automatic-downgrade rules are unchanged. No live send path is wired.

## 4. 7E.7 Wearable Integration and Emergency Corroboration — design for consideration

No wearable implementation is included in 7E.6. The following is recorded for 7E.7.

### A. Problem: no-wear vs inactivity

A watch left on a bedside table can look like prolonged inactivity. Wear detection,
sensor freshness and connection/battery state are therefore required before attributing
any observation to a person. Wearable data may **inform** the assessment but must
**never automatically suppress** a distress alert or delay a user-initiated SOS. A
normal heart rate cannot establish safety.

### B. Integration order and licensing

1. **Manufacturer-independent wearable interface** (normalised observations, freshness,
   wear state, availability flags, errors).
2. **Android Health Connect** — historical/synchronised readings first; potential
   delays and missing recent samples must be shown as reading age, never treated as
   real-time.
3. **Direct Bluetooth heart-rate broadcast** — investigate immediately; live HR only on
   supported watches/sensors.
4. **Garmin Connect IQ companion app** — highest-priority interaction (vibration,
   `ARE YOU OK?`, `I'M SAFE` / `NEED ASSISTANCE` / `SEND SOS`, 45-second check-in,
   manual SOS subject to device capabilities).
5. **Pulse / Gadgetbridge** — investigate direct local Garmin integration. Pulse is a
   Garmin-specific Gadgetbridge fork under **AGPL-3.0-only**; do not copy source until
   licence obligations/approval are reviewed.
6. **Garmin Health SDK** — future commercial option for real-time sensor streams;
   licensing/cost review required.

### C. Minimal data with separate consent

Collect with explicit consent only: heart rate and recent trend, accelerometer, wrist
movement, step count, wear detection, SpO2 where available, blood pressure only from
supported external monitors (do not assume watch support), last sensor timestamp and
watch battery. Collection consent and emergency-disclosure consent are separate. Keep a
short encrypted rolling local history with configurable deletion. Exclude all wearable
health data from public plaintext alerts and any unencrypted display.

### D. Corroboration, not suppression

Compare independent phone and wrist observations (e.g. phone impact + continued wrist
movement → possible dropped phone; simultaneous impacts → corroborated incident; phone
stationary + watch moving → phone left behind; missing/stale watch data → insufficient
information). Initially record observations and user-confirmed outcomes for consented,
non-dangerous tests; evaluate false-alarm rates later. Never use a normal reading to
auto-cancel or auto-suppress.

### E. Emergency display to authorised recipients

Independent contacts may receive the same incident independently, e.g.:
`UNCONFIRMED EMERGENCY — Incident: Possible fall; User response: None received;
Location accuracy: 8 m; Phone impact: Detected; Wrist impact: Detected; Movement since
incident: None detected; Last reported heart rate: 96 bpm; Reading age: 12 s; Wearable:
Connected — Consumer wearable observations. Medical condition unknown.` Actions:
Call / Navigate / Responding / Unable to assist. Responding remains a separate explicit
authenticated human action.

### F. Packet-space hypothesis

Proposed 7-byte extension: heart rate (1), SpO2 (1), sensor availability flags (1),
movement/impact flags (1), reading age (2), wearable battery (1). Appending to the
38-byte private alert gives **45 bytes plaintext**, expected to remain in the same
padding-64 bucket (190 base / 211 AAD / 228 complete, no extra transmitted bytes under
the current padding). This is a hypothesis only: verify actual OpenMLS serialisation,
application discriminator, any internal framing, full-ID receipt, link and accessory
headers before authorising a route. Below a 228-byte usable budget the private model
cannot fit; wait for an authorised link with no automatic switch to public.

### G. Open item

The exact Garmin watch model and supported sensors/Connect IQ version must be provided
by the device owner. No Garmin watch is known to the development agent from the fleet
inventory; do not assume live movement, SpO2, wrist HR or watch interaction until the
model is confirmed.

## 5. Test evidence (7E.6)

- Supplied host suite: **241 Java checks PASS**, **41 Java/Python byte-for-byte
  encodings**, **17 pickup paths + public preview PASS**, synthetic contacts
  `{Dad=WAIT_ROUTE, Mum=DELIVERED, Alex=RESPONDING}`, medical+location public preview
  **42 ASCII bytes**.
- New `AssistSizingTest`: **23 assertions PASS** (16/24/30/38 payload lengths, framing
  fits, map URL, 42-byte no-truncation public preview).
- OpenMLS assist matrix: 16/24/30/38 and 34-byte full-ID receipt -> 190/211/228;
  45 -> 228; 46 -> 292.
- `test_ci_tools.py`: **24 host tests PASS**, including new Assistance and matrix
  invariants.
- Android lab build/lint PASS; lab APK verification PASS (`has_assist_dex=true`,
  `manifest_has_assist_activity=true`, location permissions present); default debug/
  release verification PASS (`has_assist_dex=false`, no assistance permissions or
  component; production manifest unchanged); default lint policy PASS.
- Emulator (API 34) `AssistLabInstrumentedTest`: **4/4 PASS** (encrypted profile
  round-trip/clear, dry-run Activity start, public preview page and TextLab launch
  action). Physical S24 run remains pending while the device is offline/unreachable;
  retry with a fresh wireless debugging port over WireGuard or HQ LAN. Live network
  transmission, physical speech/voice/GPS, physical fall testing and real emergency
  dispatch are intentionally not enabled.

## References

- 7E.5b corrective evidence: `docs/adr/0004-constrained-transport-readiness.md`
- Assistance host instructions: `tools/torlab/assist/README.md`
- OpenMLS assist matrix: `tools/torlab/assist/openmls-assist-matrix.csv`
- 7E.4/7E.5 matrices: `tools/torlab/compact/openmls-padding-matrix.csv`,
  `tools/torlab/compact/openmls-7e5-matrix.csv`
