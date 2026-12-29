# Town boxes

**Status: built and tested on computers. Not yet run on a router, or on real phones.**

A town box is a community's own message relay on its own Wi-Fi. With no internet and no tower,
people in town can still message, send photos and call. How to run one: [townbox](../townbox/README.md).

## How it works

- **The phone does the joining up.** Boxes never talk to each other or to the main relay. A phone
  sends through every relay it can reach, and collects from every relay it can reach. Copies
  are recognised and shown once.
- **Nothing is stranded.** If only the box took a message or photo, the sender's phone also
  passes it to the main relay once that is in reach, so it follows somebody who has left town.
- **There is no switch.** Once joined, the box is used whenever the phone is on its Wi-Fi.
- **Joining is a QR code** holding the town's name, the box's local address and the fingerprint of
  its key. The phone trusts that one key for that box and nothing else. Only local addresses are
  accepted.
- **Ringing without Google.** The app keeps a connection to the box open and the box answers the
  moment something arrives. Android shows a small notice while it is on. This can be turned off.
- **Top Secret wins.** While it is on, no box is used.

- **Hidden addresses still work.** With Hide my address in calls on, a call normally needs the call
  relay. With no internet it uses local network addresses only. If one phone still has mobile
  data and the other does not, that call will not connect until both are alike.

## What was tested

The app's own relay, encryption and storage code was run against a real box and the real relay
server, over TLS:

- two people who have never had internet start a chat, message both ways and send a 1 MB photo;
- internet returns: nothing shows twice, and both relays end up empty;
- one person leaves town before a message is sent, and still gets it;
- the app restarts between two copies of a message arriving;
- the box's clock is 40 days wrong;
- a box with a different key at the same address is refused.

## Still to prove

- Real phones on a real router, including two phones calling with no internet.
- Ringing while a phone sleeps. Some makers stop background work whatever the app asks. The Town box screen links to the battery setting.
- Whether Android holds on to a Wi-Fi network with no internet. It may ask; the answer is to stay connected.
- Android 17 is expected to ask permission before an app may talk to the local network. That needs handling when the app targets it.

## Google Play

The connection uses a foreground service of type `specialUse`, which has to be declared in the
Play Console (App content, Foreground service permissions). The wording is in the manifest.
