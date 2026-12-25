#!/usr/bin/env bash
# JVM tests of the real Prefs state machine (fake clock, stub Android).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# Respect JAVA_HOME if set; otherwise use the local toolchain if
# present, else fall back to javac/java on PATH.
if [ -n "${JAVA_HOME:-}" ]; then
  JAVAC="$JAVA_HOME/bin/javac"; JAVA="$JAVA_HOME/bin/java"
elif [ -x "$HOME/workspace/android-toolchain/jdk17/bin/javac" ]; then
  JAVAC="$HOME/workspace/android-toolchain/jdk17/bin/javac"
  JAVA="$HOME/workspace/android-toolchain/jdk17/bin/java"
else
  JAVAC="javac"; JAVA="java"
fi
rm -rf "$ROOT/tests/classes" && mkdir -p "$ROOT/tests/classes"
"$JAVAC" -encoding UTF-8 -d "$ROOT/tests/classes" \
  "$ROOT"/tests/stubs/android/content/*.java \
  "$ROOT/app/src/com/ronnie/gatekeeper/Prefs.java" \
  "$ROOT/app/src/com/ronnie/gatekeeper/OverlaySafety.java" \
  "$ROOT/app/src/com/ronnie/gatekeeper/ShortFormDetector.java" \
  "$ROOT/app/src/com/ronnie/gatekeeper/ForegroundPicker.java" \
  "$ROOT/app/src/com/ronnie/gatekeeper/Diagnostics.java" \
  "$ROOT/tests/src/com/ronnie/gatekeeper/TestMain.java"
"$JAVA" -cp "$ROOT/tests/classes" com.ronnie.gatekeeper.TestMain
