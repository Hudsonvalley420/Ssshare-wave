# Ssshare-wave

An experiment: running [fsend](https://github.com/polius/fsend) on Android, as a sibling to P-Wave.

## Credit

**The file transfer here is fsend's work, not ours.** fsend is written by Pol Alzina and released under the MIT License.
This repository only adds what is needed to build fsend for Android and to run it from an app.
It is not affiliated with fsend or its author, and not endorsed by them.

- fsend: <https://github.com/polius/fsend>, © 2026 Pol Alzina, MIT License. A copy of its license is in [`licenses/fsend-LICENSE.txt`](licenses/fsend-LICENSE.txt).
- The build takes fsend from its own repository, unchanged, at one fixed commit: `3c03f885` (27 December 2026).
- fsend stands on other open-source work, among it quic-go and Pion. Its `go.mod` lists all of it. Before any release from this repository, the licenses of everything inside the built program will be listed here too.

## Where it stands

Step 1: does fsend build for Android at all? The **Actions** tab has the answer for every push.
