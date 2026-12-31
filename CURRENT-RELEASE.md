# Secret Squirrel — current release status

**As of 2026-12-31, the current release is Secret Squirrel 0.5.8 (49).**

| Channel | Version | Notes |
|---|---|---|
| **Google Play production, internal testing and beta** | **0.5.8 (49)** | Live on Google Play. No BLE carrying; route policy defaults to Internet first and hides Nearby first. |
| **Current tagged source** | **v0.5.8 (49)** | Tag `v0.5.8` points at release source commit `d9032ef`. Current docs are on `main`. |
| **Carry-enabled testing candidate** | **0.5.8-candidate (49)** | Separate `.candidate` build (`-PssCarry=true`), not on Google Play. Nearby-first P2P physical testing is planned and has not yet been run. |
| **Previous tagged source** | **v0.5.7 (47)** | Superseded by 0.5.8; not current Play production. |
| **Town Box internal testing** | **0.6.7 (48)** | Different app (Town Box), internal testing only; not Secret Squirrel production. |
| **Older history** | 0.4.x and earlier | Historical branches, tags and commits only (for example `development/0.4.8-fixes`, `release/0.5.7`); not current releases. |

There is no production 0.4.8 release. Old branches and tags keep the README from their own release, and cached pages or search indexes may show older versions.

## What is in 0.5.8 on Google Play

- 512-byte OpenMLS payload padding blocks
- Rotating anonymous relay queues for direct-chat messages and delivery receipts, with legacy mailbox fallback
- Friendlier cream-and-forest look and clearer LoRa routing guidance
- Existing features: OpenMLS one-to-one and group text (up to 16 members, 32 encrypted chats), photos/files/voice notes up to 20 MB, one-to-one calls with screen sharing and Hide my address default for new profiles, ringback tone, faster message history, Top Secret through embedded Tor with no direct fallback, carried-message collection, LoRa testing slice; HF withheld.

## Testing candidate (not on Google Play)

`0.5.8-candidate (49)` is a side-by-side `.candidate` package built with `-PssCarry=true`. It adds nearby-first phone-to-phone carrying over Bluetooth LE with relay failsafe and LoRa fallback. **Physical two-phone testing is planned and has not yet been run.** Existing Talk and Carry lab studies remain valid for the earlier builds they tested.

## Security reports

The Mad Hatter Project (external to White Rabbit Project) has published **independent static security reports** for Secret Squirrel 0.3.2 (15) and 0.5.0 (32): a static Android assessment and a static cryptographic and encryption review. They are independent static reviews, not runtime audits or penetration tests, and do not cover 0.5.8 or the carry-enabled testing candidate.

## Links

- Repository: <https://github.com/smillie79/secret-squirrel-android>
- Tagged release page: <https://github.com/smillie79/secret-squirrel-android/releases/tag/v0.5.8>
- Changelog: [CHANGELOG.md](CHANGELOG.md)
- Website: <https://secret.comsend.com.au/>
