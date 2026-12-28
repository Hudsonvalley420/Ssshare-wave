# Ssshare-wave

An experiment: running [fsend](https://github.com/polius/fsend) on Android, as a sibling to P-Wave.

## Credit

**The file transfer here is fsend's work, not ours.** fsend is written by Pol Alzina and released under the MIT License.
This repository only adds what is needed to build fsend for Android and to run it from an app.
It is not affiliated with fsend or its author, and not endorsed by them.

- fsend: <https://github.com/polius/fsend>, © 2026 Pol Alzina, MIT License. A copy of its license is in [`licenses/fsend-LICENSE.txt`](licenses/fsend-LICENSE.txt).
- The build takes fsend from its own repository at release v1.24.1 (commit `b499aff3`).
- fsend stands on other open-source work, among it quic-go and Pion. The build collects the license of every part that
  ends up inside the app, and the app shows the full list under **Credits and licenses**.

### What is changed, and why

fsend is used as its author released it, with one small change, made at build time by the two files in [`patches/`](patches):

Android does not let an app list the phone's network connections the standard way. fsend needs that list to find the
other device on the same network, and without it the lookup stops before it starts. The patches replace that one call,
in fsend and in the [pion/mdns](https://github.com/pion/mdns) library it uses (MIT License, [`licenses/pion-mdns-LICENSE.txt`](licenses/pion-mdns-LICENSE.txt)),
with [anet](https://github.com/wlynxg/anet) (BSD 3-Clause License, [`licenses/anet-LICENSE.txt`](licenses/anet-LICENSE.txt)),
a library fsend already contains, which asks Android in the way it allows. Nothing else in fsend is touched:
the codes, the encryption and the transfer are fsend's own.

The app reports this itself: its fsend says `build b499aff+android`.

## The app

A bare test screen, for Android 12 and later:

- **Send**: pick one file or several, and the app shows a code to type on the other device.
- **Share to Ssshare-wave** from any other app: files become a send, text (a link, say) becomes a note.
- **Receive**: type the code the sending device shows. Files land in Downloads, in a folder named Ssshare-wave.
  A note is shown on the screen.
- **Leave it running**: a transfer goes on when the app is left or the screen turns off. A notification shows its
  progress and has a Stop button.
- **Paired phones**: pair two phones once, with one code, for 24 hours, 48 hours or a week. Until then either can send
  to the other without a code: the sender sends as usual, and the other phone shows what is on offer with a
  **Receive it** button. Both people still say yes to every transfer. Either phone can unpair at any time.
- **Same Wi-Fi only** (on by default): fsend runs with `--local`, so the two devices find each other on the local
  network and nothing goes to an outside server. Switched off, fsend may use its author's public server to connect
  the two across the internet.

On the computer, use the same fsend version, 1.24.1:

```
fsend --local abc-defg-jkm        # receive what the phone sends
fsend --local report.pdf          # send to the phone, then type the code it prints into the app
```

Unlike P-Wave, this app has network access: that is its whole job. It asks for seven permissions and no others:

- internet;
- Wi-Fi state, and hearing the "who is on this network" packets that device discovery uses;
- running in the foreground, the data-transfer kind of it, showing a notification, and keeping the phone awake.
  These four are what Android requires of an app that keeps working after it is left.

## How pairing works

Pairing is this app's own addition, on top of fsend. It changes nothing in fsend: every transfer between paired phones
is still an ordinary fsend transfer with a fresh one-time code. Pairing only spares people the typing.

1. One phone taps **Pair with another phone** and picks how long. The app makes a long random key (256 bits) and sends
   it as a small file through fsend, with a code typed once on the other phone. fsend encrypts that transfer end to
   end, so nobody on the network sees the key.
2. The other phone recognises the offer and asks its owner to agree. Nothing is kept unless they do.
3. From then on, when either phone sends, it also passes the new one-time code to the other in a sealed message on
   the local network. The other phone shows what is on offer; one tap receives it.
4. When the time is up, each phone forgets the key. Unpairing forgets it at once and tells the other phone.

Why a key and not a longer-lived code: an fsend code is ten letters, made to be used once within the hour. Kept for a
week it could be guessed. A 256-bit key cannot.

The sealed messages use standard encryption only: AES-256-GCM, under a key taken from the pairing key with HKDF-SHA256
(RFC 5869). They go to everyone on the local network at once (UDP broadcast, port 47893). Anyone there can see that a
message went by; only the paired phone can open it, and an altered or made-up message is thrown away. Replaying an old
message gains nothing: the code in it has been used up.

Limits, on purpose for now: paired phones must be on the same Wi-Fi, and the receiving phone must have the app open.
It does not listen in the background. Whoever holds a paired phone can receive what the other sends while the pairing
lasts, which is why pairings end on their own.

## How it is built and checked

Every push runs the workflow in the **Actions** tab:

1. Fetches fsend at the fixed commit, applies the patches and builds it with Android's own toolkit. It also collects
   the license of every part inside the program, and stops if any part comes without one.
2. Installs a test build on two emulated Android phones (Android 14 and Android 16) and, inside the app:
   - runs fsend **exactly as released** and records what happens. It stops with
     `netlinkrib: permission denied`, which is Android refusing the standard way to list network connections.
     This is the reason for the patches;
   - sends a file from the app to itself with the fsend the app carries, over the local-network path, and passes only
     if the file that arrives is byte for byte the file that was sent;
   - saves the received file to Downloads the way the app does, and checks it there;
   - drives the real screen: types a code into the box, presses Enter, and checks that the file turns up in Downloads;
   - shares text to the app from outside and checks that the other side gets exactly that text;
   - shares a file to the app, goes to the home screen, turns the screen off and forces the phone into its deepest
     sleep, and only then lets the other side connect. The file still has to arrive byte for byte.
   The pairing core is also checked without a phone: the key derivation against the published test vector, and that
   sealed messages open only with the right key and are thrown away when altered anywhere.
   On the emulated phones a second phone, played inside the test build with its own pairings, pairs with the app in
   both directions, sends to it and receives from it without a typed code, and is dropped when the app unpairs.
3. Only then builds the app for phones, checks its permissions and that the fsend inside is the one just tested,
   signs it with the permanent key and checks the signature.

The signing key is the repository secret `SWAVE_SIGNING`. It is never in the repository.

## Where it stands

- Step 1, done: fsend builds for Android phones.
- Step 2, done (28 Dec 2026): transfers between a real Android phone and a Linux computer on the same Wi-Fi, in both
  directions, with the app's fsend on one side and stock fsend 1.24.1 on the other. Both went over the local network
  and were verified by fsend. A received file lands in Downloads, in the Ssshare-wave folder.
- Step 3, done (28 Dec 2026): share to the app from other apps, several files at once, text notes, and transfers that
  keep going when the app is left. Checked on real hardware: two Android phones from different makers sent to each
  other in both directions over the local network, including with the sending phone locked and its screen off.
- Step 4, built, waiting for two real phones: pairing. Passes on the emulated phones, where both "phones" share one
  device; two real phones on a real router are the real test.
