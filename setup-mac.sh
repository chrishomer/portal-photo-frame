#!/bin/bash
# Installs everything needed to build Photo Frame for Portal and install it on a Portal (macOS).
#
#   ./setup-mac.sh             install what's missing, then do a test build
#   ./setup-mac.sh --no-build  install only
#   ./setup-mac.sh --emulator  also set up an Android 9 emulator shaped like a Portal+ (~2 GB)
#
# Installs with Homebrew: a JDK (openjdk@17), the Android SDK command-line tools, adb
# (android-platform-tools), then the SDK parts build.sh uses (build-tools 36, platform 29).
# Safe to run again: anything already installed is skipped.
# The Android SDK asks you to accept Google's license the first time; answer y to continue.
set -euo pipefail
cd "$(dirname "$0")"

BUILD_TOOLS="36.0.0"
PLATFORM="android-29"
BUILD=1; EMULATOR=0
for a in "$@"; do case "$a" in --no-build) BUILD=0;; --emulator) EMULATOR=1;; *) echo "unknown option: $a"; exit 2;; esac; done

say() { printf '\n== %s\n' "$*"; }

[ "$(uname)" = "Darwin" ] || { echo "This script is for macOS."; exit 1; }
if ! command -v brew >/dev/null 2>&1; then
  echo "Homebrew is needed. Install it from https://brew.sh, then run this script again."
  exit 1
fi

say "Java (openjdk@17)"
if brew list --formula openjdk@17 >/dev/null 2>&1; then echo "already installed"
else brew install openjdk@17; fi

for cask in android-commandlinetools android-platform-tools; do
  say "$cask"
  if brew list --cask "$cask" >/dev/null 2>&1; then echo "already installed"
  else brew install --cask "$cask"; fi
done

# Same lookup build.sh uses, so what we install here is what it finds.
# shellcheck source=tools-env.sh
. ./tools-env.sh
SDK=$ANDROID_SDK_ROOT
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
[ -x "$SDKMANAGER" ] || { echo "sdkmanager not found at $SDKMANAGER"; exit 1; }

say "Android SDK: build-tools $BUILD_TOOLS, platform $PLATFORM"
if [ -x "$SDK/build-tools/$BUILD_TOOLS/aapt2" ] && [ -f "$SDK/platforms/$PLATFORM/android.jar" ]; then
  echo "already installed"
else
  "$SDKMANAGER" --sdk_root="$SDK" "build-tools;$BUILD_TOOLS" "platforms;$PLATFORM"
fi

say "Checking"
ok=1
check() { if "$@" >/dev/null 2>&1; then echo "  ok    $*"; else echo "  FAIL  $*"; ok=0; fi; }
check javac -version
check keytool -help
check adb version
check test -x "$SDK/build-tools/$BUILD_TOOLS/aapt2"
check test -x "$SDK/build-tools/$BUILD_TOOLS/d8"
check test -f "$SDK/platforms/$PLATFORM/android.jar"
[ $ok = 1 ] || { echo "Something is missing; see FAIL above."; exit 1; }
echo "  java: $(javac -version 2>&1)"
echo "  sdk:  $SDK"

if [ $EMULATOR = 1 ]; then
  say "Android 9 emulator (Portal+ shape)"
  ./emulator.sh create
fi

if [ $BUILD = 1 ]; then
  say "Test build"
  ./build.sh
fi

cat <<'EOF'

Ready. Next:
  1. On the Portal: Settings > Debug > ADB Enabled.
  2. Connect it to this Mac with a USB-C data cable; tap Allow on "Allow USB debugging?".
  3. ./install.sh
EOF
