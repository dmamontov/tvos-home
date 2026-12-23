#!/bin/bash
# Modified by dmamontov for tvOS Home.
# Builds and signs build/tvos-home.apk with plain SDK tools (no Gradle).
set -euo pipefail
cd "$(dirname "$0")"

# JDK 17+ and the Android SDK (build-tools 34.0.0, platform android-34). Override with the usual
# variables: JAVA_HOME, ANDROID_HOME (or ANDROID_SDK_ROOT).
# Build-tools 34 D8 fails on some enum classes produced by macOS' default JDK 21.
if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
    JAVA_HOME="$(/usr/libexec/java_home -F -v 17 2>/dev/null || true)"
fi
if [ -n "${JAVA_HOME:-}" ]; then export JAVA_HOME; export PATH="$JAVA_HOME/bin:$PATH"; fi
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
[ -d "$SDK" ] || SDK="$HOME/Android/Sdk"  # Linux default
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
for f in "$BT/aapt2" "$BT/lib/d8.jar" "$JAR"; do
    [ -e "$f" ] || { echo "Missing $f — install build-tools 34.0.0 and platform android-34 (sdkmanager), or set ANDROID_HOME." >&2; exit 1; }
done
command -v java >/dev/null || { echo "java not found — install JDK 17+ or set JAVA_HOME." >&2; exit 1; }

rm -rf build && mkdir -p build/gen build/classes build/dex

python3 tools/build/import_tv_catalog.py
"$BT/aapt2" compile --dir src/main/res -o build/res.zip
"$BT/aapt2" link -o build/unsigned.apk -I "$JAR" --manifest src/main/AndroidManifest.xml \
    -A src/main/assets -A build/catalog --output-text-symbols build/R.txt --min-sdk-version 24 --target-sdk-version 34 \
    --version-code "${VERSION_CODE:-1}" --version-name "${VERSION_NAME:-1.0.0}" build/res.zip

python3 tools/build/airplay.py prepare "$JAR"
ENGINE=build/airplay/engine.jar
STDLIB=build/airplay/stdlib.jar
python3 tools/build/compile_home.py "$JAR"
jar cf build/classes.jar -C build/classes .
java -Xmx2g -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 --release --min-api 24 --lib "$JAR" \
    --no-data-resources --pg-conf tools/build/home.pro --output build/dex build/classes.jar "$ENGINE" "$STDLIB"
(cd build/dex && zip -q ../unsigned.apk classes*.dex)
python3 tools/build/airplay.py package
python3 tools/build/native_pixels.py "$SDK"

"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk

# Use a separate local debug key unless the release keystore is set.
if [ -n "${RELEASE_KEYSTORE:-}" ]; then
    [ -n "${RELEASE_KEYSTORE_PASS:-}" ] || { echo "Set RELEASE_KEYSTORE_PASS for $RELEASE_KEYSTORE" >&2; exit 1; }
    "$BT/apksigner" sign --ks "$RELEASE_KEYSTORE" --ks-pass env:RELEASE_KEYSTORE_PASS \
        --ks-key-alias "${RELEASE_KEY_ALIAS:-tvos-release}" --out build/tvos-home.apk build/aligned.apk
    echo "Signed with the release key"
else
    KS=debug.keystore
    if [ ! -f "$KS" ]; then
        keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias debug \
            -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=tvOS Home debug" >/dev/null
    fi
    "$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
        --out build/tvos-home.apk build/aligned.apk
    echo "Signed with the local debug key (development build)"
fi

echo "Built build/tvos-home.apk"
