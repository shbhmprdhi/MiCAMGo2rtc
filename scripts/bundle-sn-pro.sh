#!/usr/bin/env bash
set -euo pipefail
# Pinned official Google Fonts SN Pro, upright variable. Runtime is offline.
dir="${1:?asset destination}"
mkdir -p "$dir"
base=https://raw.githubusercontent.com/google/fonts/bd684ecb64caaa43f27717d23c390e3a90b34694/ofl/snpro
curl --fail --silent --show-error --location --retry 3 --max-time 90 "$base/SNPro%5Bwght%5D.ttf" -o "$dir/sn-pro.ttf"
curl --fail --silent --show-error --location --retry 3 --max-time 90 "$base/OFL.txt" -o "$dir/SN-Pro-OFL.txt"
test "$(git hash-object "$dir/sn-pro.ttf")" = 846f5c7d63021b48aca3d5cc19c33569777bcd00
test "$(git hash-object "$dir/SN-Pro-OFL.txt")" = 99cea953dae2f5177e01fd0a942286e566d7aa65
