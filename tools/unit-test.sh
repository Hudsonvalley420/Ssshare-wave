#!/usr/bin/env bash
# Runs the checks of the pairing core that need no phone. Plain Java, nothing to download.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
out="$(mktemp -d)"
src="$here/app/src/main/java/io/github/sssharewave"
javac -d "$out" "$src/Seal.java" "$src/Pair.java" "$here/tools/unit/UnitTest.java"
java -cp "$out" io.github.sssharewave.UnitTest
