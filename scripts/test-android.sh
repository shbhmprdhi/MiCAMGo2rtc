#!/usr/bin/env bash
set -euo pipefail
if [[ "${APK:-}" == *-debug.apk ]]; then
  ./gradlew --no-daemon :app:connectedDebugAndroidTest
fi
