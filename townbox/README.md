# Town box

A small message relay for a community's own Wi-Fi. People in town can message, send photos and
files, and call each other with no internet and no mobile tower. It is one program that runs
on a router.

It speaks the same language as the main Secret Squirrel relay, plus one extra request that
lets a phone ring without Google. Everything it holds was locked by the phone that sent it.

## Putting it on an OpenWrt router

```sh
./build.sh                                   # makes dist/, needs Go 1.24 or newer
scp -O -r dist root@192.168.1.1:/tmp/townbox
ssh root@192.168.1.1 'sh /tmp/townbox/install.sh "Aurukun"'
```

The last step shows a QR code. Anyone who scans it in Secret Squirrel is joined. To see it
again, run `/etc/init.d/townbox join`, or print `/etc/townbox/join.png`.

- **Photos and files** need a USB drive. Set its folder in `/etc/config/townbox`
  (`option files '/mnt/usb/townbox'`), then `/etc/init.d/townbox restart`.
- **Back up `/etc/townbox/box-key.pem`.** Phones trust that key and nothing else. If it is lost,
  everybody has to scan a new code. Keep it private: with it, somebody could pretend to be the box.
- **Give the router a fixed local address.** It is part of the QR code. If it changes, people scan again.
- **Several access points** are fine as long as they are all on the one network. Turn off "client
  isolation" on them, or calls cannot connect. A guest network needs a firewall rule letting it
  reach port 8470 on the router.

## Size

Measured on a PC, not a router: 11 MB of memory just started, 43 MB with 10,000 messages
waiting, 61 MB with 500 phones connected at once. The program is about 7 MB.

## What it knows

- It can see who is joined, who is sending to whom, when, and how big. It cannot read or hear anything.
- It never learns a display name, phone number or email address, and writes no log of who connected.
- Messages go once delivered, or after 7 days. People it has not seen for 90 days are forgotten.
- A phone's requests are signed for one box only. Whoever runs a box cannot reuse them on the
  main relay or on another box.
- Anybody on the Wi-Fi can register a `#name` nobody in town has yet. Compare safety numbers, as always.

## Time

Routers have no battery for their clock. After a blackout with no internet the time is wrong.
The box keeps its own time, never lets a jump throw messages out, and phones adjust to it.

## Backing up and stopping

Waiting messages live in memory and are written to storage every 5 minutes (30 without a USB
drive) and when stopped properly. If the power is cut, messages since the last write are lost
from the box. Phones that also reached the internet have sent them there as well.
