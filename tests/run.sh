#!/usr/bin/env bash
# JVM tests of the real Prefs state machine (fake clock, stub Android).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JAVA_HOME="$HOME/workspace/android-toolchain/jdk17"
rm -rf "$ROOT/tests/classes" && mkdir -p "$ROOT/tests/classes"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -d "$ROOT/tests/classes" \
  "$ROOT"/tests/stubs/android/content/*.java \
  "$ROOT/app/src/com/ronnie/gatekeeper/Prefs.java" \
  "$ROOT/app/src/com/ronnie/gatekeeper/OverlaySafety.java" \
  "$ROOT/app/src/com/ronnie/gatekeeper/ShortFormDetector.java" \
  "$ROOT/app/src/com/ronnie/gatekeeper/ForegroundPicker.java" \
  "$ROOT/tests/src/com/ronnie/gatekeeper/TestMain.java"
"$JAVA_HOME/bin/java" -cp "$ROOT/tests/classes" com.ronnie.gatekeeper.TestMain
