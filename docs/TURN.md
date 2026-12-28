# To do: connect the call relay (TURN)

**Owner: Ian. Not done yet. Do this before 0.5.0 goes out.**

Two phones on the same Wi-Fi can call each other without it. Phones on different networks
(mobile data, Starlink, another house) mostly can't, because each network blocks calls coming
in from outside. The PBX already has a TURN server that can join them.

## What to do

1. On the PBX, turn on shared-secret sign-in. In coturn that is `use-auth-secret`, plus a
   long random `static-auth-secret`. A fixed user and password also works but is weaker:
   every phone gets the same one, and anyone with the app could use up your bandwidth.
2. Allow the ports through the firewall: 3478 UDP and TCP, 5349 for TLS, and coturn's relay
   range (49152 to 65535 UDP unless you changed it).
3. Stop it reaching your own network: `no-multicast-peers`, and `denied-peer-ip` for
   10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16 and 127.0.0.0/8. Without this, somebody could
   use it to reach machines behind the PBX.
4. On all three relay nodes, add to the `ss-directory` service, with your own name in place
   of `pbx.example`, and restart it:

       SS_TURN_URLS=turn:pbx.example:3478?transport=udp,turns:pbx.example:5349?transport=tcp
       SS_TURN_SECRET=the same secret as on the PBX

   For a fixed login, leave out `SS_TURN_SECRET` and set `SS_TURN_USER` and
   `SS_TURN_PASSWORD`.

The secret stays on the servers. Phones get a login that lasts 4 hours and does not say who
they are. **Never put the secret in this repository: it is public.**

## How to tell it works

Turn on **Hide my address in calls** on one phone. That forces the call through the relay. Put
one phone on Wi-Fi and the other on mobile data, and call.

## How much it uses

A voice call through the relay is roughly 100 kbit/s in and the same out. Video is about 1.5
to 3 Mbit/s each way. Those are estimates; measure on the real thing.
