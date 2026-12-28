#!/usr/bin/env bash
# Runs on the workflow's emulated phone: installs the test build, starts the transfer test inside the app,
# and passes only if the app reports that the file arrived intact.
set -u
PKG=io.github.sssharewave
said() { adb logcat -d -s SWAVE_TEST:I | sed 's/^.*SWAVE_TEST: //'; }
shot() { # name: a picture of the screen, also printed into the log as text so it can be read back from there
  adb exec-out screencap -p > "shots/$1.png"
  local f="shots/$1.png"
  if command -v convert > /dev/null; then convert "$f" -resize 50% -quality 80 "shots/$1.jpg" && f="shots/$1.jpg"; fi
  echo "SHOT $1 BEGIN ${f##*.}"
  base64 -w 160 "$f" | sed "s/^/SHOT $1| /"
  echo "SHOT $1 END"
}
why() { # after a failure: what is on the screen, and did the app crash
  adb shell dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | head -3
  adb logcat -d -s AndroidRuntime:E | tail -40
}

# The real screen, used the way a person would: another fsend plays the sending device, the workflow types its code
# into the app, presses Enter, and the file has to turn up in Downloads.
screen() {
  mkdir -p shots
  adb shell am start -n $PKG/.SelfTest -a $PKG.SERVE > /dev/null
  code=""
  for _ in $(seq 1 30); do
    code="$(said | grep -o 'SERVE CODE [a-z-]*' | tail -1 | cut -d' ' -f3)"
    [ -n "$code" ] && break
    sleep 1
  done
  [ -n "$code" ] || { echo "::error::screen test: the sending side gave no code"; said | tail -20; why; return 1; }
  adb shell am start -n $PKG/.MainActivity > /dev/null
  sleep 5
  shot 1-start
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null
  adb exec-out cat /sdcard/ui.xml > ui.xml
  xy="$(python3 -c '
import re, sys
m = re.search(r"class=\"android.widget.EditText\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", open(sys.argv[1]).read())
a = list(map(int, m.groups())) if m else []; print((a[0] + a[2]) // 2, (a[1] + a[3]) // 2) if a else None' ui.xml)"
  [ -n "$xy" ] || { echo "::error::screen test: the code box was not found on the screen"; why; return 1; }
  adb shell input tap $xy
  sleep 2
  adb shell input text "$code"
  sleep 1
  shot 2-code-typed
  adb shell input keyevent 66
  for _ in $(seq 1 40); do
    said | grep -q 'SERVE DONE' && break
    sleep 1
  done
  sleep 5
  shot 3-received
  want="$(said | grep -o 'SERVE sha256 [0-9a-f]\{64\}' | tail -1 | cut -d' ' -f3)"
  got="$(adb shell sha256sum /sdcard/Download/Ssshare-wave/from-the-other-device.bin | cut -d' ' -f1 | tr -d '\r')"
  said | grep -E 'SERVE|serve\|' | tail -25
  adb shell cmd uimode night yes
  adb shell am force-stop $PKG
  adb shell am start -n $PKG/.MainActivity > /dev/null
  sleep 5
  shot 4-dark
  if [ -n "$want" ] && [ "$want" = "$got" ]; then
    echo "- typed a code into the real screen and pressed Enter: the file arrived in Downloads and matches" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
    echo "SCREEN TEST PASS"
    return 0
  fi
  echo "::error::screen test: typing the code did not bring the file to Downloads (wanted $want, got $got)"
  why
  return 1
}

adb install -r app/build/outputs/apk/debug/app-debug.apk || exit 1
echo "Emulated phone: Android $(adb shell getprop ro.build.version.release | tr -d '\r'), API $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
adb shell ip -4 addr | sed 's/^/net| /'
adb logcat -c
adb shell am start -n io.github.sssharewave/.SelfTest
for _ in $(seq 1 110); do
  adb logcat -d -s SWAVE_TEST:I | grep -q 'RESULT ' && break
  sleep 2
done
adb logcat -d -s SWAVE_TEST:I | sed 's/^.*SWAVE_TEST: //' | grep -v '^-----' > selftest.log
cat selftest.log
# What happened with fsend exactly as released goes into the run's summary, whichever way it went.
plain="$(grep -o 'UNCHANGED FSEND: .*' selftest.log | head -1 | cut -c1-400)"
{
  echo "## Transfer test on an emulated phone"
  echo "- fsend as released: ${plain:-not recorded}"
  echo "- fsend as the app carries it: $(grep -o 'RESULT .*' selftest.log | head -1 | cut -c1-400)"
} >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
case "$plain" in *WORKED*) echo "::warning::fsend worked on Android without the patch. The patch may not be needed.";; esac

if grep -q 'RESULT PASS' selftest.log; then
  # The app also saved the received file to Downloads. Check that what a person would open is the file that was sent.
  want="$(grep -o 'app sha256 [0-9a-f]\{64\}' selftest.log | tail -1 | cut -d' ' -f3)"
  got="$(adb shell sha256sum /sdcard/Download/Ssshare-wave/payload.bin | cut -d' ' -f1 | tr -d '\r')"
  echo "Downloads/Ssshare-wave/payload.bin sha256 $got"
  if [ -z "$want" ] || [ "$want" != "$got" ]; then
    echo "::error::the file saved to Downloads is not the file that was sent (wanted $want)"
    exit 1
  fi
  echo "- the file in Downloads matches what was sent" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
  screen
  exit $?
fi
echo "---- other log lines that may explain it ----"
adb logcat -d | grep -i -E 'avc: +denied|sssharewave|libfsend' | grep -v SWAVE_TEST | tail -60
exit 1
