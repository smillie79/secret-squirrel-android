# Call relay (TURN)

**Done 2026-12-28 — shared TURN pool live on all three relay nodes.**

Phones on different networks (mobile data, Starlink, another house) use this pool to join a
call when their own networks would block it. Two phones on the same Wi-Fi can call each
other without it.

## What is deployed

- Three `coturn` instances, one on each Secret Squirrel relay node (HQ, Peter, Atherton),
  sharing one long random `static-auth-secret` kept on the servers only — never in this
  repository. Sign-in is `use-auth-secret` (`lt-cred-mech`).
- Ports: 3478 UDP and TCP; relay range 49152–51151 UDP. TURN over TLS (5349) is not enabled
  yet.
- Each instance refuses private, link-local and multicast peers (`denied-peer-ip` for
  10/8, 172.16/12, 192.168/16, 127/8, 169.254/16, 100.64/10, …), with
  `no-multicast-peers`, `no-loopback-peers`, `no-cli`, `external-ip=<wan>/<lan>`, user/total
  quotas and a bandwidth cap.
- All three relay nodes' `ss-directory` services carry the pool in `SS_TURN_URLS` (three
  `turn:…:3478?transport=udp` and three `…?transport=tcp` URLs) and `SS_TURN_SECRET`
  (`/etc/ss-directory.env`, 0600 root). A phone asks the relay (signed `turn` request) and
  gets an `expiry:random` username with an HMAC-SHA1 credential valid 4 hours; the username
  says nothing about who the caller is.
- **Hide my address in calls** (Settings) forces the call through this pool. Calls are off
  while Top Secret is on, because Tor cannot carry them.

## How to tell it works

Turn on **Hide my address in calls** on one phone. That forces the call through the relay. Put
one phone on Wi-Fi and the other on mobile data, and call.

## How much it uses

A voice call through the relay is roughly 100 kbit/s in and the same out. Video is about 1.5
to 3 Mbit/s each way. Those are estimates; measure on the real thing.
