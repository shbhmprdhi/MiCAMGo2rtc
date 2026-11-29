#!/usr/bin/env bash
set -euo pipefail
# The uninstall below is ONLY on the disposable CI emulator, after its
# debug/instrumentation tests. The signed upgrade itself never uninstalls.
if [[ "${TRUSTED_UPDATE:-false}" == true ]]; then
    test -n "${DEBUG_APK:-}"
    # smoke-android.sh recognizes *-debug.apk for run-as and crash recovery.
    debug="$RUNNER_TEMP/HomeCam-ci-debug.apk"
    cp "$DEBUG_APK" "$debug"
    APK="$debug" bash scripts/smoke-android.sh
    APK="$debug" bash scripts/test-android.sh
    adb shell am force-stop com.homecam.local
    adb uninstall com.homecam.local
    bash scripts/upgrade-android.sh
    bash scripts/smoke-android.sh
else
    bash scripts/smoke-android.sh
    bash scripts/test-android.sh
fi
