#!/usr/bin/env bash
# Runs on the workflow's emulated phone: installs the test build, starts the transfer test inside the app,
# and passes only if the app reports that the file arrived intact.
set -u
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
  if [ -n "$want" ] && [ "$want" = "$got" ]; then
    echo "- the file in Downloads matches what was sent" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
    exit 0
  fi
  echo "::error::the file saved to Downloads is not the file that was sent (wanted $want)"
  exit 1
fi
echo "---- other log lines that may explain it ----"
adb logcat -d | grep -i -E 'avc: +denied|sssharewave|libfsend' | grep -v SWAVE_TEST | tail -60
exit 1
