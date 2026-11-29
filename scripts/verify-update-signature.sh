#!/usr/bin/env bash
set -euo pipefail
# Public certificate fingerprint of the signed main APK from run 46033551408.
# This is not a private key. Do not change it merely to make a build pass.
expected=2338c560e1520bea50f2d4d4ec20f03bd35f4ec1c409f1957a7e319014d4ffe2
apk="${1:?APK path required}"
signer="$ANDROID_HOME/build-tools/35.0.0/apksigner"
report="$("$signer" verify --verbose --print-certs "$apk")"
mapfile -t fingerprints < <(sed -n 's/^Signer #[0-9]* certificate SHA-256 digest: //p' <<<"$report")
if [[ "${#fingerprints[@]}" != 1 || "${fingerprints[0]:-}" != "$expected" ]]; then
    echo "::error::APK signer is not the established HomeCam update certificate. Refusing incompatible APK."
    exit 1
fi
echo "PASS: established HomeCam signing certificate $expected"
