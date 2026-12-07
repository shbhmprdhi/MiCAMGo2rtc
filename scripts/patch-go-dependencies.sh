#!/usr/bin/env bash
# Resolve only the scanner-identified module fixes against the pinned upstream.
# Go's normal public checksum database remains enabled; no floating @latest.
set -euo pipefail
upstream="${1:?usage: patch-go-dependencies.sh upstream}"
cd "$upstream"
test "$(go env GOSUMDB)" = 'sum.golang.org'
test "$(go env GOTOOLCHAIN)" = 'local'
test -z "$(go env GONOSUMDB)"
test -z "$(go env GOPRIVATE)"
test -z "$(go env GOINSECURE)"
pins=(
  'golang.org/x/net@v0.62.0'
  'golang.org/x/crypto@v0.58.1-0.20261009181718-2f1f834330b2'
  'github.com/gorilla/websocket@v1.5.4-0.20240701034025-d67f41855da4'
)
# One invocation so minimum-version selection can resolve compatible requirements.
# An unexpected selected direct version or changed toolchain requirement fails CI.
go get "${pins[@]}"
for pin in "${pins[@]}"; do
  module="${pin%@*}"
  version="${pin##*@}"
  test "$(go list -m -f '{{.Version}}' "$module")" = "$version"
done
go mod verify
go list -m all
