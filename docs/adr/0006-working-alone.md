# ADR-0006 — Working Alone

- **Status:** 7E.8 hardware/transport-independent core implemented (2026-12-24) on
  `experiment/7e8-working-alone`. No live dispatch, network transport, persistent queue,
  routine location tracking or production merge.
- **Decision owner:** Ian Smillie (release owner); engineering recommendation by Alice
- **Base lineage:** 7E.6b corrections `3479ab7` → 7E.7 wearable core `16fa187` →
  `experiment/7e8-working-alone`; frozen `e458ecb` and prior experiment refs remain
  unchanged.
- **Related ADRs:** ADR-0002 (four modes/Offline Connectivity), ADR-0005 (Assistance Lab
  and wearable corroboration)

## 1. Purpose

Working Alone lets a person register a planned solo activity before departure and lets
each nominated recipient hold an independent, locally evaluated overdue timer. It is
intended to remain useful when the originating phone is destroyed, loses power or has no
connectivity, and it must not become routine location tracking or a monitoring service.

## 2. Implemented model

Location: `app/src/torLab/java/au/com/whiterabbit/secretsquirrels/mlsdev/alone/WorkingAlone.java`.

- **Pre-departure registration** — `WorkingAlone.Plan.register(id, owner, expectedReturn,
  graceSeconds, contacts, now)` requires a non-empty id/owner, a future expected return,
  grace in `[60, 86400]` seconds, 1–8 distinct contact aliases, and overflow-safe
  deadline arithmetic (`expectedReturn + grace`). There is no location parameter or
  location field.
- **Recipient acknowledgement** — each `RecipientTimer` starts `PENDING`; only an
  explicit `acknowledge(now)` makes that recipient eligible for overdue evaluation.
  `decline(now)` permanently excludes that recipient from overdue evaluation. A
  `PENDING` or `DECLINED` recipient is never overdue.
- **Independent recipient-side timer** — `Plan.recipientCopy(contact, receivedAt)` gives
  a recipient a copy containing only that recipient, owner, expected return, grace and
  deadline; it contains no list of the other nominated contacts. `overdue(now)` is a pure
  local clock comparison against `expectedReturn + graceSeconds`; it requires no owner
  device, connection or network. `overdueFor(now)` exposes the elapsed interval. The
  originating device can be destroyed/lose power after acknowledgement without stopping
  the recipient timer.
- **Owner coordination** — `Coordination` creates independent timers for every nominated
  contact, tracks each recipient's acknowledgement state (`PENDING`, `ACKNOWLEDGED`,
  `DECLINED`) and evaluates each recipient independently (`overdueRecipients(now)`).
  One unavailable, declining, or safe recipient never blocks or clears another.
- **Cancellation** — a recipient timer can be stopped only by an authenticated owner
  cancellation (`applyOwnerCancel(true)`); unauthenticated calls are rejected. Owner
  coordination cancellation also requires `cancel(true)`. A recipient resolving a
  welfare check as safe clears only that recipient's overdue state via
  `recordSafeCheckIn(now)`.
- **Voice-assisted welfare check** — `WelfareCheck` is a local state machine:
  `IDLE → PROMPT → SAFE | NEEDS_HELP | NO_RESPONSE | CANCELLED`. The prompt is
  "Are you okay? Say I'm safe or need help." Exact/unambiguous answers are accepted;
  unrecognised input leaves the prompt active until the 60-second local timeout becomes
  `NO_RESPONSE`. `helpNow()` provides an immediate touch/assistance outcome when voice
  recognition is unavailable or fails. A welfare check can start only after that
  recipient's timer is overdue. It makes no public broadcast or network call.
- **No routine location / continuous connectivity** — constants explicitly record
  `ROUTINE_LOCATION_TRACKING_ALLOWED=false`, `REQUIRES_CONTINUOUS_CONNECTIVITY=false`
  and `OWNER_DEVICE_REQUIRED_FOR_RECIPIENT_TIMER=false`. The core performs no network
  I/O, has no GPS/location fields (verified by reflection in the host test), and does not
  persist history.

## 3. Security and privacy review notes

- **Authentication boundary:** owner cancellation/extension updates must arrive over an
  authenticated, authorised conversation/route (existing MLS transport consent rules);
  the host passes `authenticatedOwnerAction=true` only after validation. The core does
  not implement message transport or signature verification.
- **Recipient copy minimisation:** per-recipient copies exclude the other contacts.
  Live delivery must use the existing per-conversation MLS writer and fresh outer
  identifiers, never a shared recipient list or reused route tokens.
- **No silent escalation:** `NO_RESPONSE` and `NEEDS_HELP` are local outcomes for the
  recipient/authorised policy; nothing is sent to emergency services or broadcast
  publicly automatically. Any live notification must be explicitly reviewed and
  authorised.
- **Clock skew:** recipient evaluation uses the device clock. A wrong device clock could
  delay or hasten local overdue evaluation; future UI must show the expected return and
  deadline and avoid claiming a remote signal is proof of safety.
- **No connectivity requirement:** lack of connectivity or owner power loss is expected
  and does not suppress the recipient timer. Conversely, absence of a check-in is not
  proof of harm; the welfare prompt and authorised escalation policy decide.
- **No routine tracking:** no GPS, background location, step history or health history
  is collected for Working Alone.

## 4. Not yet implemented / review items

- No Android Activity/UI yet; the core is host-tested and compiled into the lab package.
- No TTS/on-device SpeechRecognizer wiring yet; the prompt/answer/timeout state machine
  and immediate-help option are ready for the existing local voice pattern from 7E.6.
- No MLS check-in registration/ack/cancel message encoding or live route delivery yet;
  future integration must preserve route pinning, consent, expiry, full 256-bit receipt
  association and no automatic public fallback.
- No persistent encrypted queue/registration storage or reboot recovery yet; no
  multi-device clock reconciliation or duplicate/stale update handling yet.
- No manual-time/battery-loss tests on physical S24 yet.

## 5. Test evidence

`tools/torlab/alone/run.sh` compiles and runs `WorkingAloneTest`: **83 assertions PASS**,
covering registration validation and bounds, expected return + configurable grace,
recipient copy minimisation, independent acknowledgement/decline/overdue states,
owner-device-loss survival, authenticated cancellation, safe check-in clearing only one
recipient, multi-recipient independence, welfare prompt/answers/timeout/immediate help,
and reflection checks that no location/coordinate fields exist.

## References

- 7E.7 wearable core: `docs/adr/0005-assistance-lab-and-wearable-corroboration.md`
- Existing transport/consent rules: ADR-0002 and ADR-0004
