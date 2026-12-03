#!/bin/bash
# Builds build/photoframe.apk without Gradle (aapt2 -> javac -> d8 -> zipalign -> apksigner).
set -euo pipefail
cd "$(dirname "$0")"
. ./tools-env.sh   # finds the JDK and Android SDK
SDK=$ANDROID_SDK_ROOT
BT=$SDK/build-tools/36.0.0
JAR=$SDK/platforms/android-29/android.jar
APP_ID=io.github.patm85.photoframe   # the app's permanent public ID; never change it after release
# Release key (kept out of git in signing/); falls back to the development key if it's missing.
if [ -f signing/release.keystore ]; then
  KEY=signing/release.keystore; KEY_ALIAS=photoframe; KEY_PASS=$(cat signing/keystore-password.txt)
else
  KEY=debug.keystore; KEY_ALIAS=frame; KEY_PASS=android
fi

rm -rf build && mkdir -p build/res build/classes build/dex

"$BT/aapt2" compile --dir res -o build/res/
"$BT/aapt2" link -o build/unsigned.apk -I "$JAR" --manifest AndroidManifest.xml --rename-manifest-package "$APP_ID" -A assets --java build/gen build/res/*.flat

javac --release 8 -Xlint:-options -encoding UTF-8 -classpath "$JAR" -d build/classes $(find src build/gen -name '*.java')
"$BT/d8" --release --min-api 28 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -q ../unsigned.apk classes.dex)

"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
[ -f "$KEY" ] || keytool -genkeypair -keystore "$KEY" -storepass android -keypass android \
  -alias frame -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Photo Frame" >/dev/null 2>&1
"$BT/apksigner" sign --ks "$KEY" --ks-key-alias "$KEY_ALIAS" --ks-pass "pass:$KEY_PASS" --key-pass "pass:$KEY_PASS" \
  --out build/photoframe.apk build/aligned.apk 2>/dev/null
echo "Built build/photoframe.apk"
