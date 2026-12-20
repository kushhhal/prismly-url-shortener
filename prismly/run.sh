#!/usr/bin/env bash
# Compiles and starts Prismly. Needs a JDK 17 or newer (javac + java).
set -euo pipefail
cd "$(dirname "$0")"
command -v javac >/dev/null 2>&1 || { echo "javac not found. Install a JDK 17+ (e.g. https://adoptium.net) and try again."; exit 1; }
mkdir -p build/main
javac --release 17 -d build/main src/main/java/prismly/*.java
exec java -cp build/main prismly.Main
