#!/usr/bin/env bash
set -euo pipefail
if [[ -z "${PREVIOUS_SIGNED_APK:-}" ]]; then
    echo 'CI debug build: signed upgrade test not applicable'
    exit 0
fi
package=com.homecam.local
aapt="$ANDROID_HOME/build-tools/35.0.0/aapt"
old="$PREVIOUS_SIGNED_APK"
new="${APK:?APK path required}"
bash scripts/verify-update-signature.sh "$old"
bash scripts/verify-update-signature.sh "$new"
old_badging="$("$aapt" dump badging "$old")"
new_badging="$("$aapt" dump badging "$new")"
old_version=$(sed -n "s/^package: name='com.homecam.local' versionCode='\([0-9]*\)'.*/\1/p" <<<"$old_badging")
new_version=$(sed -n "s/^package: name='com.homecam.local' versionCode='\([0-9]*\)'.*/\1/p" <<<"$new_badging")
[[ "$old_version" =~ ^[0-9]+$ && "$new_version" =~ ^[0-9]+$ && "$new_version" -gt "$old_version" ]]
adb install "$old"
adb shell am start -W -n "$package/.MainActivity"
# Let the legacy app create its initial configuration on this clean emulator.
sleep 10
adb shell am force-stop "$package"
before="$(adb shell dumpsys package "$package")"
first_before="$(grep -m1 'firstInstallTime=' <<<"$before" | tr -d '\r')"
uid_before="$(grep -m1 'userId=' <<<"$before" | tr -d '\r' || true)"
test -n "$first_before"
# Never uninstall or clear data. Android verifies signer compatibility itself.
adb install -r "$new"
after="$(adb shell dumpsys package "$package")"
first_after="$(grep -m1 'firstInstallTime=' <<<"$after" | tr -d '\r')"
uid_after="$(grep -m1 'userId=' <<<"$after" | tr -d '\r' || true)"
[[ "$first_before" == "$first_after" && "$uid_before" == "$uid_after" ]]
echo "PASS: same-signed in-place Android upgrade $old_version -> $new_version; first installation retained"
# smoke-android.sh subsequently launches the updated app and checks vault startup.
