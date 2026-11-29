#!/usr/bin/env bash
set -euo pipefail
VERSION=$(sed -n 's/^homecamVersionName=//p' gradle.properties)
APK_PATH="${APK:-MiCamGo2RTC-v${VERSION}-debug.apk}"
adb install -r "$APK_PATH"
adb logcat -c
adb shell am start -W -n com.homecam.local/.MainActivity

wait_for_ready() {
  local count="$1"
  for i in $(seq 1 60); do
    logs=$(adb logcat -d -s HomeCam:I)
    if [ "$(grep -c 'Engine and login screen ready' <<<"$logs" || true)" -ge "$count" ]; then
      return 0
    fi
    sleep 2
  done
  adb logcat -d -s AndroidRuntime:E HomeCam:I
  adb shell uiautomator dump /sdcard/homecam-window.xml >/dev/null || true
  adb shell cat /sdcard/homecam-window.xml || true
  echo 'FAIL: HomeCam startup or recovery smoke test'
  return 1
}
wait_for_ready 1
adb logcat -d -s HomeCam:I | grep 'Encrypted configuration channel ready'
if [[ "$APK_PATH" == *-debug.apk ]]; then
  adb shell run-as com.homecam.local ls no_backup/credentials.v1
  adb shell run-as com.homecam.local test ! -e no_backup/engine/go2rtc.yaml
fi
adb logcat -d -s HomeCam:I | grep 'Private control ready; TCP control blocked'
adb logcat -d -s HomeCam:I | grep 'Web control handshake received'
adb logcat -d -s HomeCam:I | grep 'Native shell first draw'
adb logcat -d -s HomeCam:I | grep 'Camera dashboard ready'
echo 'PASS: installed APK, foreground engine and login screen ready'
# A release package disallows run-as; exercise process death on PR/debug APKs.
if [[ "$APK_PATH" == *-debug.apk ]]; then
  pid=$(adb shell pidof libgo2rtc.so | tr -d '\r')
  [[ "$pid" =~ ^[0-9]+$ ]]
  adb shell run-as com.homecam.local kill -9 "$pid"
  wait_for_ready 2
  new_pid=$(adb shell pidof libgo2rtc.so | tr -d '\r')
  [[ "$new_pid" =~ ^[0-9]+$ && "$new_pid" != "$pid" ]]
  echo 'PASS: supervisor restarted killed engine and Activity reattached'
fi
