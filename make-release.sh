#!/bin/bash
# Build a release: dist/PhotoFrameForPortal-<version>.apk and a zip with the installers, for GitHub
# releases and forum posts. Needs signing/release.keystore (keep it safe; see README).
set -euo pipefail
cd "$(dirname "$0")"
[ -f signing/release.keystore ] || { echo "signing/release.keystore is missing: releases must use the release key."; exit 1; }
./build.sh
SDK=${ANDROID_SDK_ROOT:-/usr/local/share/android-commandlinetools}
VER=$("$SDK/build-tools/36.0.0/aapt2" dump badging build/photoframe.apk | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")
NAME=PhotoFrameForPortal-$VER
mkdir -p dist
cp build/photoframe.apk "dist/$NAME.apk"

STAGE=build/release/$NAME
rm -rf build/release && mkdir -p "$STAGE"
cp "dist/$NAME.apk" "$STAGE/"
cp "installer/Install on Mac or Linux.command" "$STAGE/"
# Windows wants CRLF line endings in .bat and .txt files.
sed 's/$/\r/' "installer/Install on Windows.bat" > "$STAGE/Install on Windows.bat"
sed 's/$/\r/' "installer/READ ME FIRST.txt" > "$STAGE/READ ME FIRST.txt"
chmod +x "$STAGE/Install on Mac or Linux.command"
rm -f "dist/$NAME.zip"
(cd build/release && zip -q -r -X "../../dist/$NAME.zip" "$NAME")
(cd dist && shasum -a 256 "$NAME.apk" "$NAME.zip" > "$NAME-SHA256.txt")
echo "Release ready:"; ls -la dist/ | grep "$NAME"
cat "dist/$NAME-SHA256.txt"
