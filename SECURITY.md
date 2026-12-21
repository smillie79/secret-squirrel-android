# Security policy

**Canonical public version:** https://comsend.com.au/secret-squirrel/security/

## Reporting a vulnerability

Report security issues **privately** to **ian@white-rabbit.com.au**.

Please include a clear description, affected version and reproduction steps. Do not include live user secrets, credentials or production data, and do not open a public issue for a security report.

## Scope

This repository contains the Android client for Secret Squirrel. The relay service, production configuration, signing keys and Play credentials are separate and are not published here.

Secret Squirrel is pre-release: no production service is live, and the relay, directory, Comsend bridge and end-to-end transport are not implemented yet. Local vault encryption and safety-number helpers are present for testing only. Do not test any White Rabbit service without permission.

## Local data and cache

- Messages, photos, voice notes, files, call events and contacts are cached only in Secret Squirrel's encrypted private storage on the phone. There is no server copy, cloud backup or hidden second copy.
- Clearing Secret Squirrel's storage in Android settings, or uninstalling the app, deletes the local chat history together with the identity and keys. It cannot be undone; only files the user explicitly saved or exported remain.
- There is no account recovery and no backup restore. Once the relay is connected, reports are the only time conversation content leaves the phone for review.
- An encrypted photo chosen during onboarding is removed if onboarding is abandoned: leaving onboarding deletes it immediately and startup cleanup removes any unreferenced encrypted media.

## Certificate pinning and rotation plan

- This preview requests no `INTERNET` permission and makes no network connections. The pinning policy below is in place for the future relay and directory client.
- `app/src/main/res/xml/network_security_config.xml` (referenced from `AndroidManifest.xml`) sets `cleartextTrafficPermitted="false"` and a SHA-256 SPKI `<pin-set>` with expiry **2027-12-31** for `white-rabbit.com.au` and `comsend.com.au` (including subdomains). `CertificatePinner.kt` mirrors the same pin set in code and is shown in Settings → "How Secret Squirrel protects you".
- The two pins are the Let's Encrypt root SPKI hashes: **ISRG Root X2** (primary) `diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=` and **ISRG Root X1** (backup) `C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=`. This is CA-set root pinning until the relay endpoint exists.
- **Rotation plan:** review the pin set before the 2027-12-31 expiry. When the relay is deployed, add the relay leaf or intermediate SPKI as an additional primary pin alongside at least one backup pin, and remove a root pin only after the new pins are verified against the live relay chain. Never ship a single-pin set. Update `network_security_config.xml`, `CertificatePinner.kt`, its unit tests and this document together; test the pinned chain for both domains before release.

## Friends only and invites

- **Friends only** is on by default. Only contacts marked as friends or admitted through an invite link can start a chat or call; discovery switches do not override this.
- Invite links carry a random 128-bit token and expire after 7 days. "Revoke & create new invite" marks old invites revoked and creates a fresh token. Expired or malformed token links are rejected.
- Existing saved contacts default to friends on upgrade so existing conversations are not cut off. Removing a friend leaves existing messages readable but blocks new messages and calls until they are added back or an invite is accepted.
- In this local preview the policy is enforced on-device. The future relay/directory must enforce Friends only and invite expiry server-side before accepting a connection.

## Comsend mixed chats

- Secret Squirrel ↔ Secret Squirrel conversations are end-to-end encrypted.
- **Chats with Comsend users are not end-to-end encrypted. Comsend keeps a record of everything you send.**
- Mixed Comsend chats are opt-in. The app shows a plain warning before adding a Comsend contact or accepting a mixed chat, shows **"Not private · recorded by Comsend"** in the chat header, and repeats the warning on the Comsend discovery switch (off by default).
- Secret Squirrel does not send Comsend your own phone number, email address or other Secret Squirrel chats. Do not rely on anonymity in a mixed chat: what you send can identify you, your `#handle` is the same across chats, and the bridge will see network details such as IP addresses needed to deliver messages.
- The Comsend bridge is not connected in this build. The full notice is at <https://comsend.com.au/secret-squirrel/comsend-mixed-chats/>.

## Status

- Current version: **0.2.6** (local-first preview, unreleased)
- Package: `au.com.whiterabbit.secretsquirrels`
- All Secret Squirrel policies: <https://comsend.com.au/secret-squirrel/>
