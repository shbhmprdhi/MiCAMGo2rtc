#!/usr/bin/env bash
# Apply the ordered, reviewed HomeCam patch series to a clean upstream checkout.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
UPSTREAM="${1:?Usage: $0 UPSTREAM_CHECKOUT}"
shopt -s nullglob
patches=("$ROOT"/patches/go2rtc/*.patch)
if (( ${#patches[@]} == 0 )); then
  echo "No go2rtc patches found" >&2
  exit 1
fi
for patch in "${patches[@]}"; do
  echo "Checking $(basename "$patch")"
  git -C "$UPSTREAM" apply --check "$patch"
  git -C "$UPSTREAM" apply "$patch"
done
