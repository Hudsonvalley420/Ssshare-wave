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

- **Send**: pick a file, and the app shows a code to type on the other device.
- **Receive**: type the code the sending device shows. Files land in Downloads, in a folder named Ssshare-wave.
- **Same Wi-Fi only** (on by default): fsend runs with `--local`, so the two devices find each other on the local
  network and nothing goes to an outside server. Switched off, fsend may use its author's public server to connect
  the two across the internet.

On the computer, use the same fsend version, 1.24.1:

```
fsend --local abc-defg-jkm        # receive what the phone sends
fsend --local report.pdf          # send to the phone, then type the code it prints into the app
```

Keep the app open while a transfer runs. Unlike P-Wave, this app has network access: that is its whole job.
It asks for three permissions and no others: internet, Wi-Fi state, and hearing the "who is on this network" packets
that device discovery uses.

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
   - drives the real screen: types a code into the box, presses Enter, and checks that the file turns up in Downloads.
3. Only then builds the app for phones, checks its permissions and that the fsend inside is the one just tested,
   signs it with the permanent key and checks the signature.

The signing key is the repository secret `SWAVE_SIGNING`. It is never in the repository.

## Where it stands

- Step 1, done: fsend builds for Android phones.
- Step 2, done (28 Dec 2026): transfers between a real Android phone and a Linux computer on the same Wi-Fi, in both
  directions, with the app's fsend on one side and stock fsend 1.24.1 on the other. Both went over the local network
  and were verified by fsend. A received file lands in Downloads, in the Ssshare-wave folder.
- Next: share to the app from other apps, keep a transfer going when the app is left, and replace the example code in
  the Receive box, which reads like a real one.
