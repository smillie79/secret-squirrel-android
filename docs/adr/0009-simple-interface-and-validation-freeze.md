# ADR-0009 — Simple Interface and Validation Freeze

- **Status:** Design target and sequencing decision (2026-12-24). Not implemented in
  7E.10; no production UI changes.
- **Decision owner:** Ian Smillie (release owner); engineering recommendation by Alice
- **Related:** ADR-0008 (Transparency and verifiable claims), ADR-0002, ADR-0005,
  ADR-0006, ADR-0007

## 1. Product direction

Secret Squirrel should look and feel like a simple messaging application whose advanced
capabilities stay under the bonnet. Complexity is configured once and then largely
forgotten; there should not be a wall of feature buttons, technical terminology or
constant interaction.

**Design target:** simple enough for an 85-year-old to use, capable enough for someone
travelling across the Simpson Desert.

Secret Squirrel is not claimed to have beaten Signal. Reliability, security and
usability must still be demonstrated before any comparison; the aim is a companion app
alongside Signal for capabilities Signal does not offer (coverage beyond conventional
internet, optional encrypted opportunistic forwarding, decentralised welfare checks,
emergency assistance without mandatory subscriptions, wearable context without a central
health database, explicit user control over connectivity/privacy trade-offs).

## 2. Main screen

Only five elements on the main screen:

1. Conversations
2. New message
3. Small connectivity indicator (discreet; tap for details; no permanent alarm bar)
4. One prominent **SOS** button
5. Settings

Everything else stays out of sight until needed. No technology jargon unless the user
deliberately opens Advanced settings.

## 3. SOS interaction

- One prominent button; press and hold → request assistance → send.
- Voice questions where appropriate, with immediate assistance always available and a
  visible cancellation countdown where applicable.
- The application determines which authorised communication methods are available and
  follows the user's configured preferences and consent; it does not ask the user to
  choose Tor/relay/BLE/LoRa steps in an emergency.
- Public emergency broadcast is never selected automatically after private failure.
- The exact short disclosures from ADR-0008 apply when enabling each capability and stay
  reachable through Info/Safety & privacy.

## 4. Settings — configure once

| Setting | Default |
|---|---|
| Private messaging | Enabled |
| Offline connectivity | Optional |
| Emergency contacts | Unconfigured |
| Fall detection | Off |
| Wearable assistance | Off |
| Working Alone | Off |
| Public emergency broadcast | Off |
| Advanced connectivity | Collapsed |

Advanced connectivity is collapsed and holds technical route credentials, relay/onion
configuration and diagnostic details. Privacy/connectivity indicators are discreet and
expand on tap. Enabling a safety/privacy feature shows its short disclosure and
recorded confirmation; no pre-ticked consent.

## 5. Feature freeze and validation priorities

After completing 7E.10 Transparency, temporarily freeze new experimental features and
concentrate on validating the underlying platform. Required validation, in priority
order:

1. **Two physical phones communicating over Tor** (not emulator only).
2. **Battery consumption and 24-hour endurance** on physical devices.
3. **Network interruption and recovery** (Wi-Fi/mobile handover, relay/Tor loss,
   background/Doze, queued-message drain).
4. **Real Bluetooth offline messaging** between physical devices.
5. **Independent security review** of protocol integration, key handling, storage,
   consent and privacy boundaries.

Supporting validation work already identified:

- Working Alone recipient-timer persistence across reboot, app termination, clock
  changes and battery optimisation; registration confirmation before any "watched
  over" indication.
- Wearable retention audit: prove health observations cannot enter persistent queues,
  crash reports, backups or diagnostic logs.
- Emergency directory validation against authoritative sources and an update-expiry
  policy; remove demo data from any live path.
- Real radio framing validation for the 228-byte envelope (only two bytes headroom
  against the smallest tested 230-byte limit).
- Accessibility testing with TalkBack, large fonts, impaired dexterity and unavailable
  voice recognition.

Until these are complete, the project must not claim production readiness, Signal
equivalence or live emergency/dispatch capability.
