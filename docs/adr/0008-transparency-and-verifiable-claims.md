# ADR-0008 — Transparency and Verifiable Claims

- **Status:** 7E.10 implemented on `experiment/7e10-transparency` (2026-12-24).
  Lab-only; no production merge or live capability claimed.
- **Decision owner:** Ian Smillie (release owner); engineering recommendation by Alice
- **Base lineage:** 7E.9 `e7bd35a` → `experiment/7e10-transparency`; frozen `e458ecb`
  and prior experiment refs unchanged.
- **Related:** `docs/TRANSPARENCY.md`, ADR-0005 (assistance/wearable), ADR-0006
  (Working Alone), ADR-0007 (international emergency), ADR-0009 (simple interface and
  validation freeze)

## 1. Context

Secret Squirrel now has experimental assistance, wearable, Working Alone, offline and
international emergency cores. Safety/privacy wording must not imply capabilities the
installed build does not have (for example live dispatch, sensor access, persistent
Working Alone timers or satellite/LoRa support). The project needs transparency as an
engineering property, not just policy prose.

## 2. Decision

Adopt the project-wide requirement:

> **Every user-visible safety or privacy claim must correspond to an implemented
> behaviour and a verifiable test.**

For 7E.10:

- Use the eight short plain-English disclosures in `docs/TRANSPARENCY.md` for Emergency
  assistance, Fall detection, Wearables, Working Alone, Offline connectivity, Location,
  Public emergency, and Satellite and LoRa.
- Show the disclosure when enabling a feature; keep it accessible via per-feature Info
  buttons and a **Safety & privacy information** action in TextLab and Assistance Lab.
- Pair each disclosure with an accurate installed-build capability note
  (`LAB_DRY_RUN`, `CORE_ONLY`, `NOT_INCLUDED`). Production labels every lab feature
  `NOT_INCLUDED`; Satellite/LoRa are `NOT_INCLUDED` in the lab build.
- Keep each disclosure ≤200 characters and ≤2 sentences; no legal wall and no compulsory
  scrolling; dialogs are short and controls meet a 52 dp touch target.
- Require disclosure-shown plus explicit confirmation before enabling; disabling/cancel
  leaves the feature off. Not-included features cannot be enabled.
- Record claims in a machine-readable manifest with behaviour files, test files and test
  markers, and enforce the mapping in CI.

## 3. Implementation

- `app/src/torLab/java/.../mlsdev/transparency/Transparency.java` — eight Feature
  disclosures, build capability matrix, capability notes, dialog text, claim validator
  and `EnableGate` (beforeEnable/confirmEnable/disable/info).
- `TransparencyActivity.java` — unexported `FLAG_SECURE` lab screen listing all eight
  features with accessible Info and Enable buttons; Info shows the exact disclosure and
  capability note; Enable requires the disclosure dialog and explicit positive
  confirmation; persisted only after confirmation (`SharedPreferences` booleans).
- `AssistLabActivity.java` — menu Safety & privacy information button; saving newly
  enabled location, fall or emergency assistance options shows the corresponding
  disclosure dialog before persisting; the emergency-check confirmation and Public alert
  simulator show the exact Emergency assistance/Public emergency disclosure; ack flags
  persist inside the encrypted lab profile.
- `TextLab.kt` — Safety & privacy information launch button.
- `tools/torlab/transparency/claims.json` + `scripts/check_safety_claims.py` — CI gate
  ensuring every claim maps to implemented files and test markers, disclosures stay
  short, capability labels stay accurate, and the screen remains lab-only/exported-false.
- `TransparencyTest.java` and `TransparencyInstrumentedTest.kt` — host and emulator
  verification.

## 4. Capability labels

| Feature | Lab build | Production |
|---|---|---|
| Emergency assistance | `LAB_DRY_RUN` | `NOT_INCLUDED` |
| Fall detection | `LAB_DRY_RUN` | `NOT_INCLUDED` |
| Wearables | `CORE_ONLY` | `NOT_INCLUDED` |
| Working Alone | `CORE_ONLY` | `NOT_INCLUDED` |
| Offline connectivity | `CORE_ONLY` | `NOT_INCLUDED` |
| Location | `LAB_DRY_RUN` | `NOT_INCLUDED` |
| Public emergency | `LAB_DRY_RUN` | `NOT_INCLUDED` |
| Satellite and LoRa | `NOT_INCLUDED` | `NOT_INCLUDED` |

## 5. Verification

- `TransparencyTest`: exact disclosure/label strings, sentence/character limits,
  capability accuracy, Info availability, enable-after-disclosure gate and evidence
  references (**135 assertions**).
- `TransparencyInstrumentedTest`: all eight labels/Info/Enable controls present and
  accessible, Info shows the exact disclosure, cancel keeps feature off, positive
  disclosure confirmation enables and persists only after confirmation, not-included
  feature cannot be enabled, TextLab/AssistLab safety buttons present.
- `scripts/check_safety_claims.py`: manifest/model/doc agreement, short claims,
  capability rules, evidence file and test-marker existence, exported-false lab Activity
  and absence from production manifest.
- `test_ci_tools.py`: runs the transparency host script and claims policy checker.
- APK verification: lab APK contains transparency classes and unexported Activity;
  default APKs contain neither.

## 6. Open items before live integration

Disclosure makes no claim that these are solved: Working Alone timer persistence across
reboot/clock change/battery optimisation; registration confirmation before "watched
over" language; wearable data exclusion from persistent queues/crash reports/backups/
diagnostics; authoritative emergency directory validation and update-expiry; 228-byte
framing versus real radio overhead; and physical accessibility testing (TalkBack, large
fonts, dexterity, unavailable voice). These remain validation work under ADR-0009.
