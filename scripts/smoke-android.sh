#!/usr/bin/env bash
set -euo pipefail
VERSION=$(sed -n 's/^homecamVersionName=//p' gradle.properties)
adb install -r "${APK:-HomeCam-v${VERSION}-debug.apk}"
adb logcat -c
adb shell am start -W -n com.homecam.local/.MainActivity
for i in $(seq 1 45); do
  if adb logcat -d -s HomeCam:I | grep -q 'Engine and login screen ready'; then
    echo "PASS: installed APK, launched activity, started packaged engine and reached Xiaomi account API."
    exit 0
  fi
  sleep 2
done
adb logcat -d -s AndroidRuntime:E HomeCam:I
adb shell uiautomator dump /sdcard/homecam-window.xml >/dev/null || true
adb shell cat /sdcard/homecam-window.xml || true
echo 'FAIL: HomeCam startup smoke test'
exit 1
