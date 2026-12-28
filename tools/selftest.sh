#!/usr/bin/env bash
# Runs on the workflow's emulated phone: installs the test build, starts the transfer test inside the app,
# and passes only if the app reports that the file arrived intact.
set -u
adb install -r app/build/outputs/apk/debug/app-debug.apk || exit 1
echo "Emulated phone: Android $(adb shell getprop ro.build.version.release | tr -d '\r'), API $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
adb shell ip -4 addr | sed 's/^/net| /'
adb logcat -c
adb shell am start -n io.github.sssharewave/.SelfTest
for _ in $(seq 1 90); do
  adb logcat -d -s SWAVE_TEST:I | grep -q 'RESULT ' && break
  sleep 2
done
adb logcat -d -s SWAVE_TEST:I | sed 's/^.*SWAVE_TEST: //' | grep -v '^-----' > selftest.log
cat selftest.log
if grep -q 'RESULT PASS' selftest.log; then exit 0; fi
echo "---- other log lines that may explain it ----"
adb logcat -d | grep -i -E 'avc: +denied|sssharewave|libfsend' | grep -v SWAVE_TEST | tail -60
exit 1
