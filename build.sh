#!/usr/bin/env bash
# Builds Gatekeeper.apk from source, no Gradle.
# Toolchain: JDK 17 + Android platform 34 + build-tools 34.0.0.
# Set JAVA_HOME and ANDROID_HOME, or keep the local default below.
# Signing: set GATEKEEPER_KEYSTORE to your own keystore path.
# Never commit a keystore. Without one, a throwaway debug key is
# generated locally (fine for testing, not for release updates).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
TC="$HOME/workspace/android-toolchain"
export JAVA_HOME="${JAVA_HOME:-$TC/jdk17}"
ANDROID_HOME="${ANDROID_HOME:-$TC/sdk}"
export PATH="$JAVA_HOME/bin:$PATH"
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:--Xmx512m}"

ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
BT="$ANDROID_HOME/build-tools/34.0.0"
KEYSTORE="${GATEKEEPER_KEYSTORE:-$ROOT/debug.keystore}"
APP="$ROOT/app"
BUILD="$ROOT/build"
OUT_APK="$ROOT/Gatekeeper.apk"

# Restore PNG assets from base64 copies if missing (the repo was
# uploaded through a text-only channel; PNGs live in assets-base64/).
if [ -d "$ROOT/assets-base64" ]; then
    (cd "$ROOT/assets-base64" && find . -name '*.png.b64' -print0) |
    while IFS= read -r -d '' f; do
        dest="$ROOT/${f%.b64}"
        if [ ! -f "$dest" ]; then
            mkdir -p "$(dirname "$dest")"
            base64 -d "$ROOT/assets-base64/$f" > "$dest"
            echo "restored $dest"
        fi
    done
fi

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

echo "== aapt2 compile resources =="
"$BT/aapt2" compile --dir "$APP/res" -o "$BUILD/res.zip"

echo "== aapt2 link (manifest + resources -> unsigned apk + R.java) =="
"$BT/aapt2" link \
    -o "$BUILD/unsigned.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$APP/AndroidManifest.xml" \
    --java "$BUILD/gen" \
    --min-sdk-version 26 \
    --target-sdk-version 34 \
    "$BUILD/res.zip"

echo "== javac (Java 8 bytecode against android.jar) =="
find "$APP/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
javac -source 8 -target 8 -nowarn -encoding UTF-8 \
    -classpath "$ANDROID_JAR" \
    -d "$BUILD/classes" \
    @"$BUILD/sources.txt"

echo "== d8 (classes -> dex) =="
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 \
    --output "$BUILD/dex" \
    @"$BUILD/classes.txt"

echo "== pack dex into apk =="
(cd "$BUILD/dex" && zip -q -j "$BUILD/unsigned.apk" classes.dex)

echo "== zipalign =="
"$BT/zipalign" -p -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "== sign (debug keystore, generated once) =="
if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -keystore "$KEYSTORE" \
        -alias androiddebugkey -storepass android -keypass android \
        -dname "CN=Android Debug,O=Android,C=US" \
        -keyalg RSA -keysize 2048 -validity 10000
fi
"$BT/apksigner" sign \
    --ks "$KEYSTORE" \
    --ks-pass pass:android --key-pass pass:android \
    --out "$OUT_APK" \
    "$BUILD/aligned.apk"

echo "== verify =="
"$BT/apksigner" verify --verbose "$OUT_APK"
echo "-- badging --"
"$BT/aapt2" dump badging "$OUT_APK" | awk 'NR<=8'
echo "-- permissions --"
"$BT/aapt2" dump permissions "$OUT_APK" || true
ls -la "$OUT_APK"
echo "BUILD OK: $OUT_APK"
