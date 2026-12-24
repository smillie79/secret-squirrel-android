# Safety and Privacy Transparency

## Project-wide engineering requirement

> **Every user-visible safety or privacy claim must correspond to an implemented behaviour and a verifiable test.**

This is an engineering requirement, not only a privacy-policy statement. A claim that
cannot point to implemented behaviour and a checked test must not be shown to users.

## Plain-English disclosures

Each label below is shown with its exact short disclosure when the feature is enabled,
and remains accessible through an **Info** / **Safety & privacy information** button.
No wall of legal text and no compulsory scrolling is required.

| Feature | Plain-English disclosure |
|---|---|
| Emergency assistance | We will try to reach your nominated contacts. Assistance cannot be guaranteed. |
| Fall detection | Your phone may mistake a dropped device for a fall or miss a genuine fall. |
| Wearables | Selected readings can provide additional information during an emergency. Readings may be inaccurate. |
| Working Alone | Your nominated contacts can receive an overdue reminder even when your phone loses coverage, once registration is confirmed. |
| Offline connectivity | Messages may travel through participating devices. Delivery may be delayed or unsuccessful. |
| Location | Your location is used for the selected purpose. You control when it is shared. |
| Public emergency | Anyone receiving this transmission may read, copy or imitate it. |
| Satellite and LoRa | Compatible equipment and available services are required. Additional charges may apply. |

## Installed-build accuracy

The same short disclosure is always paired with a capability note describing exactly
what the installed build can do. In the current Tor lab build:

| Feature | Lab build status | Capability note shown |
|---|---|---|
| Emergency assistance | `LAB_DRY_RUN` | Local dry-run preview only; no live messages or monitoring service. |
| Fall detection | `LAB_DRY_RUN` | Foreground experimental test only; no physical validation or automatic dispatch. |
| Wearables | `CORE_ONLY` | Experimental host model only; no sensor, Health Connect, BLE or watch integration. |
| Working Alone | `CORE_ONLY` | Experimental host model only; no live delivery or persistent recipient timer yet. |
| Offline connectivity | `CORE_ONLY` | Experimental offline core only; disabled by default, no radio transport. |
| Location | `LAB_DRY_RUN` | Optional foreground location only when activated; no background or routine tracking. |
| Public emergency | `LAB_DRY_RUN` | Preview and encoding only; no public transmission. |
| Satellite and LoRa | `NOT_INCLUDED` | Not included; native satellite SOS and LoRa require compatible hardware and service. |

The production build contains none of these lab components; its capability status is
`NOT_INCLUDED` for every disclosure. A not-included feature cannot be enabled in the
lab enablement gate.

## Enablement and access rules

1. **Appear when enabling:** `Transparency.EnableGate` requires the disclosure to be
   shown and explicitly confirmed before a feature can be enabled. In the Assistance
   Lab, saving newly enabled location, fall-detection or emergency assistance options
   shows the corresponding disclosure dialog first; cancelling leaves the setting off.
   Opening the Public alert simulator displays the exact public-emergency disclosure.
2. **Always accessible:** the Transparency lab screen has a per-feature **Info** button;
   TextLab and the Assistance Lab menu have a **Safety & privacy information** button.
   Info remains available even when a feature is not included or already enabled.
3. **Short and honest:** disclosures are limited to 200 characters and two sentences;
   each is paired with the capability note above. No absolute safety guarantees or
   "100%" safety wording are allowed.
4. **No compulsory scrolling / legal wall:** feature rows and short Info dialogs keep
   the text concise and touch targets at least 52 dp; no giant consent document or
   mandatory scroll is used.
5. **Safe defaults:** fall detection, wearable assistance, Working Alone, public
   emergency broadcast and offline connectivity remain off/optional by default.

## Verifiable claim mapping

`tools/torlab/transparency/claims.json` maps every feature to implemented behaviour
files and checked test files, including a test marker. `TransparencyTest` verifies the
exact short text, sentence/character limits, build-capability accuracy, Info
accessibility and enable-after-disclosure gate. `scripts/check_safety_claims.py` enforces
the project-wide rule in CI: all eight disclosures/labels must match the model and this
document, behaviour/test files and markers must exist, the Activity must remain
exported-false and lab-only, and no feature may claim a capability its installed build
does not have.

## Scope limits

Transparency does not make a feature live or reliable. No live dispatch, public
transmission, sensor/Health Connect/BLE/Connect IQ integration, telephony/satellite
adapter, persistent Working Alone timer, or production merge is implied by a
disclosure. See ADR-0008 (transparency) and ADR-0009 (simple interface and validation
freeze).
