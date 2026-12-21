# Security policy

## Reporting a vulnerability

Report security issues **privately** to **ian@white-rabbit.com.au**.

Please include a clear description, affected version and reproduction steps. Do not include live user secrets, credentials or production data, and do not open a public issue for a security report.

## Scope

This repository contains the Android client for Secret Squirrel. The relay service, production configuration, signing keys and Play credentials are separate and are not published here.

Secret Squirrel is pre-release: no production service is live, and the relay, directory and end-to-end transport are not implemented yet. Local vault encryption and safety-number helpers are present for testing only. Do not test any White Rabbit service without permission.

## Local data and cache

- Messages, photos, voice notes, files, call events and contacts are cached only in Secret Squirrel's encrypted private storage on the phone. There is no server copy, cloud backup or hidden second copy.
- Clearing Secret Squirrel's storage in Android settings, or uninstalling the app, deletes the local chat history together with the identity and keys. It cannot be undone; only files the user explicitly saved or exported remain.
- There is no account recovery and no backup restore. Once the relay is connected, reports are the only time conversation content leaves the phone for review.

## Status

- Current version: **0.2.2** (local-first preview, unreleased)
- Package: `au.com.whiterabbit.secretsquirrels`
