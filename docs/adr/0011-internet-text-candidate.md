# ADR-0011: Internet-only encrypted text candidate on comsend.com.au

**Date:** 2026-12-24
**Status:** Accepted for internal-testing candidate; production promotion gated.

## Context

The 0.3.0 Tor-text candidate proved OpenMLS and the encrypted SQLite ledger but
required Orbot, a manually entered relay token and manual fingerprint exchange.
The release owner asked for a working internet-only build on the existing
`comsend.com.au` domain to debug the real UI and message flow first, then
tighten and promote to production.

## Decision

1. Use `https://comsend.com.au/secret-squirrel/api/v1/relay/*` on the existing
   directory service and existing certificate-pin/privacy-logging path. Do not
   add a new domain or onion requirement for the internet candidate.
2. Authenticate relay requests with the existing Android Keystore identity key
   against the registered directory profile. Remove relay-token storage and
   token entry.
3. Exchange MLS key packages automatically; bind welcome sender identity to the
   relay-authenticated sender MLS fingerprint; remove manual fingerprint entry.
   Keep the OpenMLS safety number for out-of-band verification.
4. Keep the relay opaque: store only handles, MLS fingerprints, key packages and
   application/welcome ciphertext with TTL/rate/size limits; never store or log
   plaintext.
5. Add a content-free periodic background sync job via JobScheduler
   (~15-minute minimum) and sealed config so messages can be fetched while the
   app is backgrounded; include content-free message notifications. JobScheduler
   is used for the internal-testing build because Play requires a Console
   foreground-service declaration before any release containing FGS permissions.
6. Keep the candidate behind `-PssTorCandidate=true` (property retained for
   build/CI compatibility) with production package/version only for Play
   internal builds (`-PssTorPlayInternal=true`), versionCode 12.

## Consequences

- Internet-only text works without Orbot/token/manual fingerprints.
- The relay currently supports one MLS group per identity; multi-contact
  sessions, server-enforced Friends-only capabilities, signed key-change
  policy, push/reboot delivery, physical endurance validation, independent
  review and Play Data Safety declarations remain production gates.
- Default builds are unchanged local-only 0.2.8 (10).
