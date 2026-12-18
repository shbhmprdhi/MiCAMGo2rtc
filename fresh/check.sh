#!/bin/bash
set -eu
cd "$(dirname "$0")"
mkdir -p build
dest=$(mktemp -d build/check.XXXXXXXX)
trap 'rm -rf "$dest"' EXIT
java -m jdk.compiler/com.sun.tools.javac.Main -Xlint:all -Werror -d "$dest" src/main/java/lab/preview/Experiment.java check/Checks.java
java -ea -cp "$dest" lab.preview.Checks
