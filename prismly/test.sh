#!/usr/bin/env bash
# Compiles everything and runs the full test suite. Optional argument filters test classes, e.g. ./test.sh Store
set -euo pipefail
cd "$(dirname "$0")"
command -v javac >/dev/null 2>&1 || { echo "javac not found. Install a JDK 17+ and try again."; exit 1; }
rm -rf build && mkdir -p build/main build/test
javac --release 17 -d build/main src/main/java/prismly/*.java
javac --release 17 -cp build/main -d build/test src/test/java/prismly/*.java
exec java -cp build/main:build/test prismly.TestRunner build/test "${1:-}"
