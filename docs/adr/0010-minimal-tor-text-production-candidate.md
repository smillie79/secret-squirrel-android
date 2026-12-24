# ADR-0010 — Minimal Tor-text production candidate

- **Status:** Proposed — candidate implementation on
  `production-candidate/0.3.0-tor-text`; not released, not uploaded to Play
- **Date:** 2026-12-24
- **Decision owner:** Ian Smillie
- **Scope:** first 0.3.0 production-candidate slice for one-to-one text messaging
- **Related:** ADR-0001 (OpenMLS selection/licensing), `docs/0.3.0-TOR-TEXT-CANDIDATE.md`

## Decision

Promote the tested Tor text-lab capability toward production in a deliberately
narrow candidate branch while leaving production 0.2.8 and all 7E branches frozen:

1. **Text only, one-to-one only, Tor only.** No direct-WSS fallback, attachments,
   voice notes, calls, groups, Comsend bridge, offline carry, emergency/wearable
   or public-broadcast features are included in this slice.
2. **OpenMLS remains the protocol library** under ADR-0001; no custom messaging
   protocol or crypto primitive is introduced.
3. **Production UI/vault integration:** paired contacts use the existing chat
   composer and message list; pairing happens once in a single setup screen per
   contact; unpaired chats remain local-only. Read receipts remain off by default
   and delivery receipts are automatic. Attachments/voice notes are explicitly
   blocked on paired chats until a later reviewed change.
4. **Foreground delivery only for the candidate.** Sync runs on chat open/app
   foreground/send/manual Sync. No background service or push claim is made.
5. **Encrypted per-row ledger:** replace the whole-file lab ledger with an SQLite
   database containing one Keystore-sealed record per row (AAD bound to handle +
   envelope id), transactional writes and verified wipe. Sealed MLS state,
   queues and write-ahead journal remain under Android Keystore; relay tokens are
   in a separate sealed file.
6. **Candidate relay protocol:** Tor-only WebSocket gateway with per-handle
   bearer tokens stored in config as SHA-256 hashes, opaque KeyPackages/envelopes
   with TTL, persistent connections and a generic multi-handle protocol. It is
   candidate test infrastructure, not a production service.
7. **Build isolation:** candidate code/dependencies/native libraries are enabled
   only by `-PssTorCandidate=true` through `tools/torrelay/torcandidate.gradle`.
   Candidate builds use a separate `.candidate` application id and
   `0.3.0-candidate` (11); default builds remain the local-only 0.2.8 boundary.
8. **No release claim:** this ADR authorises engineering validation of the
   candidate slice, not a production release or operational E2EE claim.

## Required gates before promotion

- Two physical phones over Tor: pairing, bidirectional text, outage queue,
  network transitions, screen-off/Doze, forced Tor failure with zero direct
  fallback, 24h endurance/battery and physical capture.
- Production relay deployment and hardening: credential provisioning/rotation,
  rate limits, abuse handling, retention/deletion, monitoring, backups and
  domain/onion/certificate plan.
- Identity binding to the production identity/directory card, key-change and
  reinstall policy, and server-enforced Friends-only/block consent.
- Scale/crash benchmark of the encrypted SQLite ledger and journal; close the
  live vault benchmark gate.
- Independent security review and claims review.
- Clean reviewed commit, production-signed AAB, release evidence, versionCode ≥11
  production build (without `.candidate` suffix), updated Data Safety/privacy/
  threat-model/Play declarations, and testing-track validation before promotion.

## Consequences

- This is the shortest path to an installable build that actually sends and
  receives encrypted text without carrying the experimental 7E surface.
- Foreground-only delivery, manual pairing/fingerprint exchange and a candidate
  relay mean it is not yet a replacement for Signal-class background messaging.
- Default CI/local-only production behaviour and 0.2.8 claims remain unchanged.
