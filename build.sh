#!/usr/bin/env bash
# Builds NaszeAnime TV (pl.naszeanime.tv) without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Needs the Android SDK (platform 35, build-tools 35.0.0), JDK 17+ and Python 3. Linux, macOS or Git Bash on Windows.
# The signing key lives outside the repo in ~/.naszeanime-tv (created on the first build). Keep a backup:
# Android only installs updates signed with the same key.
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$LOCALAPPDATA/Android/Sdk}}"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
KEY_DIR="$HOME/.naszeanime-tv"
KEYSTORE="$KEY_DIR/release.jks"
OUT="build"
# Windows ships the SDK tools as .bat scripts
D8="$BT/d8"; [ -f "$BT/d8.bat" ] && D8="$BT/d8.bat"
APKSIGNER="$BT/apksigner"; [ -f "$BT/apksigner.bat" ] && APKSIGNER="$BT/apksigner.bat"
PYTHON="$(command -v python3 || command -v python)"
APK="$OUT/naszeanime-tv.apk"

# The SDK's d8/apksigner scripts run "java" from PATH, which may be an old Java 8: use the javac's JDK
JDK_BIN="$(dirname "$(command -v javac)")"
export PATH="$JDK_BIN:$PATH"
export JAVA_HOME="$(dirname "$JDK_BIN")"

rm -rf "$OUT" && mkdir -p "$OUT/res" "$OUT/classes" "$OUT/dex"

if [ ! -f "$KEYSTORE" ]; then
    mkdir -p "$KEY_DIR"
    PASS="$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24)"
    echo "$PASS" > "$KEY_DIR/password"
    keytool -genkeypair -keystore "$KEYSTORE" -alias naszeanime-tv -keyalg RSA -keysize 4096 -validity 36500 \
        -storepass "$PASS" -keypass "$PASS" -dname "CN=NaszeAnime TV, O=NaszeAnime, C=PL" >/dev/null
    echo "Created a new signing key in $KEY_DIR (back it up)"
fi
PASS="$(cat "$KEY_DIR/password")"

"$BT/aapt2" compile --dir res -o "$OUT/res/compiled.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$ANDROID_JAR" --manifest AndroidManifest.xml \
    --min-sdk-version 21 --target-sdk-version 35 "$OUT/res/compiled.zip"

javac --release 11 -classpath "$ANDROID_JAR" -d "$OUT/classes" $(find src -name '*.java')
"$D8" --release --min-api 21 --lib "$ANDROID_JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

"$PYTHON" -c "import sys, zipfile; zipfile.ZipFile(sys.argv[1], 'a', zipfile.ZIP_DEFLATED).write(sys.argv[2], 'classes.dex')" "$OUT/unsigned.apk" "$OUT/dex/classes.dex"
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass "pass:$PASS" --out "$APK" "$OUT/aligned.apk"

echo "Built $APK ($(du -h "$APK" | cut -f1))"
