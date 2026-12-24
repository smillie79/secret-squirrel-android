# ADR-0007 — International Emergency Support

- **Status:** 7E.9 hardware/transport-independent core implemented (2026-12-24) on
  `experiment/7e9-international-emergency`. No live calling, SMS, satellite, network or
  production integration is included.
- **Decision owner:** Ian Smillie (release owner); engineering recommendation by Alice
- **Base lineage:** 7E.6b corrections `3479ab7` → 7E.7 wearable core `16fa187` →
  7E.8 Working Alone core `31d70c2` → `experiment/7e9-international-emergency`; frozen
  `e458ecb` and prior experiment refs remain unchanged.
- **Related ADRs:** ADR-0002 (four modes/consent), ADR-0005 (Assistance Lab/wearable),
  ADR-0006 (Working Alone)

## 1. Critical correction

**112 is not a satellite service.** 112 is a terrestrial mobile emergency number and
still requires compatible terrestrial coverage. Native satellite SOS is a separate
capability on supported devices and regions (for example certain Google Pixel phones in
Australia). The model records `GSM_112_REQUIRES_TERRESTRIAL_COVERAGE = true` and
`SATELLITE_SOS_IS_SEPARATE_FROM_112 = true`; the satellite option never presents 112 as
a satellite service.

## 2. Purpose

Make Secret Squirrel internationally aware, especially for travellers in remote areas,
without White Rabbit maintaining a database of anyone's whereabouts. The app should
surface the fastest available emergency path immediately rather than waiting for each
preceding method, and must never delay access to emergency calling while acquiring GPS
or attempting its own delivery.

## 3. Information sources and resolution

`InternationalEmergency.resolve(...)` consumes only caller-supplied offline inputs:

| Source | Role |
|---|---|
| Android emergency number database (`TelephonyManager.getEmergencyNumberList()` in future host adapter) | Primary number identification; Android-supplied numbers take precedence over bundled numbers |
| Connected mobile network (`NetworkInfo.servingIso`) | Current country identification |
| SIM country (`NetworkInfo.simIso`) | Secondary country identifier; disagreement with serving network is treated as ambiguity |
| GPS fix (only when activated) | Geographic confirmation through offline country boundaries |
| Offline country boundaries (`Directory.countriesNear`) | Identify country without internet |
| Bundled offline directory (`Directory.bundled()`) | Offline reference numbers/languages/coarse regions (illustrative snapshot, not authoritative) |
| Signed directory updates (`applySignedUpdate`) | Maintain current directory data; signature required, strict version increase, malformed/rollback rejected |
| Manual country selection | Resolve uncertainty near borders, roaming disagreement or conflicting sources |

Resolution rules implemented:

- Manual country selection (known ISO) wins and resolves ambiguity; unknown selection is
  rejected.
- Otherwise candidate countries are gathered from Android numbers, serving network, SIM
  and (only if `locationActivated=true`) offline boundary matches for the fix.
- A single GPS boundary match confirms a matching candidate; a GPS/border match returning
  multiple countries, a GPS/network disagreement, SIM/network disagreement or multiple
  Android countries yields multiple candidates, `unambiguous=false`,
  `manualSelectionRequired=true`, `primaryIso=null` and `primaryNumber()=null`.
- A location fix passed with `locationActivated=false` is ignored: no passive or
  continuous tracking.
- Numbers are deduplicated per `(country, number)`; Android-derived primary numbers are
  retained over bundled duplicates; bundled numbers supplement where Android has none.
- Even when ambiguous/unresolved, candidate numbers remain available for immediate
  display; the screen labels local calling generically and flags manual selection rather
  than silently picking a country.

No White Rabbit location database, network lookup or routine location persistence is
implemented (`WHITE_RABBIT_LOCATION_DATABASE=false`,
`ROUTINE_GPS_TRACKING_REQUIRED=false`).

## 4. Signed directory updates

`Directory.exportPayload()` produces a versioned ASCII payload (`ss-intl-directory-v1`,
one `COUNTRY|iso|name|languages|minLat|maxLat|minLon|maxLon|numbers` line per country).
`applySignedUpdate(newVersion, payload, signature, verifier)` requires:

1. A non-null verifier.
2. `newVersion > currentVersion` (prevents rollback).
3. A valid signature over the exact payload bytes.
4. A well-formed payload with valid ISO/name/languages/coordinates/number syntax and no
   duplicate ISO entries.

`EcdsaVerifier` uses standard JCA `SHA256withECDSA` with a host-supplied/pinned public
key; no network fetch is performed here. Bundled entries (AU, NZ, GB, DE, FR, ES, IT, JP,
US, CA) and coarse bounding boxes are demo/reference data for the lab, not an
authoritative emergency-number publication; production requires an authoritative,
reviewed, signed source and key-management process.

## 5. Emergency connectivity options and screen

`Screen` presents all options immediately with independent availability flags; nothing
waits for a preceding method to fail:

1. `CALL_LOCAL` — local emergency number over compatible telephone service; first and
   available independently of GPS/satellite/other delivery.
2. `SATELLITE_SOS` — native satellite SOS only when the supported-device/region flag is
   true; separate from 112.
3. `NOTIFY_EMERGENCY_CONTACTS` — authorised available transport.
4. `BLUETOOTH_RELAY` — nearby participants.
5. `LORA` — compatible radio accessory.
6. `SATELLITE_ACCESSORY` — supported hardware/service.
7. `OFFLINE_ASSISTANCE_REQUEST` — authorised offline request.
8. `DISPLAY_COORDINATES` — only when an activated fix exists.
9. `OVERDUE_WELFARE_ALERT` — independently scheduled recipient notification.

Model fields include country, mobile coverage, optional GPS accuracy from an already
provided fix, battery percentage, primary local number and all action states. The
Australia example produces: country Australia, mobile coverage unavailable, GPS accuracy
12 metres, battery 23%, `Call 000`, satellite SOS only if supported, notify contacts,
offline assistance request, display coordinates and bilingual phrases. Emergency calling
availability is computed without waiting for GPS or own delivery
(`CALL_DELAY_FOR_GPS_OR_DELIVERY=false`).

## 6. Bilingual emergency information

`Screen.phrases` includes four key phrases (`emergency_assistance`, `need_help`,
`injured`, `cannot_speak_local`) in both the user's preferred language and the local
country language(s) (first local language from the directory). Bundled demo phrases
cover English, French, German, Spanish, Japanese, Māori and Italian; caller-supplied
downloaded packs override bundled preferred-language text while retaining the local text.
Unknown preferred languages fall back to English. No network or persistent health/
location data is involved.

## 7. Review items before live operation

- Android host adapter for `TelephonyManager.getEmergencyNumberList()`, network/SIM
  country, activated GPS/offline boundaries, battery and dialer/SMS intents is not yet
  wired; no `CALL_PHONE` permission or automatic calling exists.
- No live satellite/SOS, Bluetooth/LoRa/satellite-accessory, emergency-contact or
  overdue-welfare transport is wired.
- Bundled directory and coarse bounding boxes are demo/reference only; production needs
  authoritative data, licence review, update distribution/signature key pinning,
  antimeridian/border accuracy and stale-update handling.
- Downloaded language packs/screen localization and physical device/airplane-mode testing
  remain future work.
- No centralised or White Rabbit location/health database is created; any future
  emergency transport must preserve existing consent/route-pinning/full-ID receipt rules.

## 8. Test evidence

`tools/torlab/intl/run.sh` compiles with UTF-8 and runs `IntlEmergencyTest`:
**86 assertions PASS**, covering the 112/satellite correction, bundled directory and
offline boundaries, manual selection, Android/network/SIM/GPS resolution, border and
roaming ambiguity, conflicting-source uncertainty, no passive GPS when not activated,
signed ECDSA updates/rollback/tamper/wrong-key rejection, directory payload roundtrip
and malformed inputs, immediate connectivity-option presentation, Australia/Pixel-like
satellite screen examples, no-GPS immediate calling, all-options-unavailable safety,
preferred/local language phrases and downloaded-pack override.

## References

- 7E.6 Assistance Lab / 7E.7 wearable: `docs/adr/0005-assistance-lab-and-wearable-corroboration.md`
- 7E.8 Working Alone: `docs/adr/0006-working-alone.md`
- Existing route/consent rules: ADR-0002, ADR-0004
