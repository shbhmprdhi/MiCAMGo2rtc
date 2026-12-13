#!/usr/bin/env bash
set -euo pipefail
# Disposable signed-verification CI emulator only. Each test is an in-place
# upgrade; the uninstall BETWEEN independent baselines is not an app step.
test -n "${PREVIOUS_SIGNED_APK:-}"
test -n "${CURRENT_BASELINE_APK:-}"
test -n "${APK:-}"
bash scripts/upgrade-android.sh
bash scripts/smoke-android.sh
adb shell am force-stop com.homecam.local
adb uninstall com.homecam.local
if adb shell pm path com.homecam.local | grep -q '^package:'; then
    echo 'FAIL: emulator baseline reset incomplete'
    exit 1
fi
PREVIOUS_SIGNED_APK="$CURRENT_BASELINE_APK" bash scripts/upgrade-android.sh
bash scripts/smoke-android.sh
