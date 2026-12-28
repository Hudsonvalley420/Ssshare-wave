#!/usr/bin/env bash
# Runs on the workflow's emulated phone: installs the test build, runs the transfer test inside the app, then uses
# the real screen the way a person would. It passes only if every file and note arrives intact.
set -u
PKG=io.github.sssharewave
said() { adb logcat -d -s SWAVE_TEST:I | sed 's/^.*SWAVE_TEST: //'; }
note() { echo "- $1" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"; }
shot() { # name: a picture of the screen, also printed into the log as text so it can be read back from there
  adb exec-out screencap -p > "shots/$1.png"
  local f="shots/$1.png"
  if command -v convert > /dev/null; then convert "$f" -resize 50% -quality 80 "shots/$1.jpg" && f="shots/$1.jpg"; fi
  echo "SHOT $1 BEGIN ${f##*.}"
  base64 -w 160 "$f" | sed "s/^/SHOT $1| /"
  echo "SHOT $1 END"
}
why() { # after a failure: what is on the screen, what the app said last, and whether it crashed
  adb shell dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | head -3
  said | tail -25
  adb logcat -d -s AndroidRuntime:E | tail -40
}
until_said() { # text, seconds: wait until the app's test log holds the text
  for _ in $(seq 1 "$2"); do
    said | grep -q "$1" && return 0
    sleep 1
  done
  return 1
}
catch() { # the app's helper plays "the other device" and receives whatever the app is sending right now
  for _ in $(seq 1 10); do   # asks again if the app is not showing a code yet
    adb shell am broadcast -n $PKG/.SelfTestReceiver -a $PKG.CATCH > /dev/null
    sleep 2
    said | grep 'CATCH' | tail -1 | grep -q 'CATCH NO CODE' || return 0
  done
  return 1
}

# 1. Receive by typing. Another fsend plays the sending device; the workflow types its code into the app's box,
#    presses Enter, and the file has to turn up in Downloads.
typed() {
  adb shell am start -n $PKG/.SelfTest -a $PKG.SERVE > /dev/null
  code=""
  for _ in $(seq 1 30); do
    code="$(said | grep -o 'SERVE CODE [a-z-]*' | tail -1 | cut -d' ' -f3)"
    [ -n "$code" ] && break
    sleep 1
  done
  [ -n "$code" ] || { echo "::error::typing test: the sending side gave no code"; why; return 1; }
  adb shell am start -n $PKG/.MainActivity > /dev/null
  sleep 5
  shot 1-start
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null
  adb exec-out cat /sdcard/ui.xml > ui.xml
  xy="$(python3 -c '
import re, sys
m = re.search(r"class=\"android.widget.EditText\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", open(sys.argv[1]).read())
a = list(map(int, m.groups())) if m else []; print((a[0] + a[2]) // 2, (a[1] + a[3]) // 2) if a else None' ui.xml)"
  [ -n "$xy" ] || { echo "::error::typing test: the code box was not found on the screen"; why; return 1; }
  adb shell input tap $xy
  sleep 2
  adb shell input text "$code"
  sleep 1
  shot 2-code-typed
  adb shell input keyevent 66
  until_said 'SERVE DONE' 40
  sleep 5
  shot 3-received
  want="$(said | grep -o 'SERVE sha256 [0-9a-f]\{64\}' | tail -1 | cut -d' ' -f3)"
  got="$(adb shell sha256sum /sdcard/Download/Ssshare-wave/from-the-other-device.bin | cut -d' ' -f1 | tr -d '\r')"
  if [ -n "$want" ] && [ "$want" = "$got" ]; then
    note "typed a code into the real screen and pressed Enter: the file arrived in Downloads and matches"
    return 0
  fi
  echo "::error::typing test: typing the code did not bring the file to Downloads (wanted $want, got $got)"
  why
  return 1
}

# 2. Share text to the app, the way a browser shares a link. The app has to send it as a note, and the other side
#    has to get exactly that text.
shared_text() {
  adb logcat -c
  adb shell am start -n $PKG/.MainActivity -a android.intent.action.SEND -t text/plain \
    --es android.intent.extra.TEXT "hello-from-the-share-test" > /dev/null
  sleep 5
  catch
  until_said 'CATCH DONE' 40 || { echo "::error::share test: the shared text was never received"; why; return 1; }
  sleep 3
  shot 4-note-sent
  if said | grep -q 'CATCH TEXT hello-from-the-share-test' && said | grep -q 'CATCH DONE true'; then
    note "shared text to the app from outside: the other side received exactly that text"
    return 0
  fi
  echo "::error::share test: the text that arrived is not the text that was shared"
  why
  return 1
}

# 3. Share a file to the app, then leave it alone: go to the home screen, turn the screen off, and force the phone
#    into its deepest sleep. Only then does the other device show up. The file still has to arrive intact.
left_alone() { # sha256 of the file being shared
  adb logcat -c
  id="$(adb shell content query --uri content://media/external/downloads --projection _id:_display_name \
        | grep 'payload.bin' | sed -n 's/.*_id=\([0-9]*\).*/\1/p' | head -1)"
  [ -n "$id" ] || { echo "::error::background test: the file to share was not found in Downloads"; return 1; }
  adb shell am start -n $PKG/.MainActivity -a android.intent.action.SEND -t application/octet-stream \
    --eu android.intent.extra.STREAM "content://media/external/downloads/$id" > /dev/null
  sleep 6
  adb shell cmd statusbar expand-notifications
  sleep 2
  shot 5-notification
  adb shell cmd statusbar collapse
  adb shell input keyevent 3      # home: the app is off the screen
  adb shell input keyevent 223    # sleep: the screen is off
  adb shell dumpsys battery unplug > /dev/null
  adb shell dumpsys deviceidle force-idle
  sleep 20
  echo "Phone state: $(adb shell dumpsys deviceidle get deep | tr -d '\r'), screen $(adb shell dumpsys power | grep -o 'mWakefulness=[A-Za-z]*' | head -1)"
  echo "Service kept in the foreground: $(adb shell dumpsys activity services $PKG | grep -c 'isForeground=true')"
  catch
  until_said 'CATCH DONE' 60
  result=$?
  said | grep -E '^CATCH' | cut -c1-200
  echo "Finished notices: $(adb shell dumpsys notification | grep -c "$PKG.*channel=results")"
  adb shell dumpsys deviceidle unforce > /dev/null
  adb shell dumpsys battery reset > /dev/null
  adb shell input keyevent 224    # wake
  adb shell input keyevent 82     # unlock
  [ "$result" = 0 ] || { echo "::error::background test: the transfer did not finish once the app was left alone"; why; return 1; }
  got="$(said | grep -o 'CATCH FILE payload.bin [0-9a-f]\{64\}' | tail -1 | cut -d' ' -f4)"
  if [ -n "$1" ] && [ "$1" = "$got" ] && said | grep -q 'CATCH STATE phase=WORKING visible=false' && said | grep -q 'CATCH DONE true'; then
    note "shared a file, left the app, turned the screen off and forced the phone to doze: the file still arrived and matches"
    return 0
  fi
  echo "::error::background test: wrong file, or the app was not really in the background (wanted $1, got $got)"
  why
  return 1
}

adb install -r app/build/outputs/apk/debug/app-debug.apk || exit 1
# A person is asked once whether the app may show notifications. Nobody is here to answer, so answer yes up front.
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
echo "Emulated phone: Android $(adb shell getprop ro.build.version.release | tr -d '\r'), API $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
adb shell ip -4 addr | sed 's/^/net| /'
adb logcat -c
adb shell am start -n $PKG/.SelfTest
for _ in $(seq 1 110); do
  adb logcat -d -s SWAVE_TEST:I | grep -q 'RESULT ' && break
  sleep 2
done
said | grep -v '^-----' > selftest.log
cat selftest.log
# What happened with fsend exactly as released goes into the run's summary, whichever way it went.
plain="$(grep -o 'UNCHANGED FSEND: .*' selftest.log | head -1 | cut -c1-400)"
{
  echo "## Transfer test on an emulated phone"
  echo "- fsend as released: ${plain:-not recorded}"
  echo "- fsend as the app carries it: $(grep -o 'RESULT .*' selftest.log | head -1 | cut -c1-400)"
} >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
case "$plain" in *WORKED*) echo "::warning::fsend worked on Android without the patch. The patch may not be needed.";; esac

if ! grep -q 'RESULT PASS' selftest.log; then
  echo "---- other log lines that may explain it ----"
  adb logcat -d | grep -i -E 'avc: +denied|sssharewave|libfsend' | grep -v SWAVE_TEST | tail -60
  exit 1
fi

# The app also saved the received file to Downloads. Check that what a person would open is the file that was sent.
sent="$(grep -o 'app sha256 [0-9a-f]\{64\}' selftest.log | tail -1 | cut -d' ' -f3)"
got="$(adb shell sha256sum /sdcard/Download/Ssshare-wave/payload.bin | cut -d' ' -f1 | tr -d '\r')"
echo "Downloads/Ssshare-wave/payload.bin sha256 $got"
if [ -z "$sent" ] || [ "$sent" != "$got" ]; then
  echo "::error::the file saved to Downloads is not the file that was sent (wanted $sent)"
  exit 1
fi
note "the file in Downloads matches what was sent"

mkdir -p shots
typed || exit 1
shared_text || exit 1
left_alone "$sent" || exit 1
adb shell cmd uimode night yes
adb shell am force-stop $PKG
adb shell am start -n $PKG/.MainActivity > /dev/null
sleep 12   # a cold start on the emulator is slow, and the picture should show the app, not its opening fade
shot 6-dark
echo "SCREEN TESTS PASS"
