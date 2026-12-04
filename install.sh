#!/bin/bash
# Build, install on the Portal over USB, grant permissions, and start the idle watcher.
# Set ANDROID_SERIAL if more than one Android device is connected.
set -euo pipefail
cd "$(dirname "$0")"
PKG=io.github.patm85.photoframe

./build.sh
adb install -r -g build/photoframe.apk
adb shell pm grant $PKG android.permission.CAMERA
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow   # open over the Portal's idle screen
adb shell appops set $PKG WRITE_SETTINGS allow        # change the idle timeout from the app
adb shell appops set $PKG REQUEST_INSTALL_PACKAGES allow   # install updates from GitHub releases (after a tap)
adb shell mkdir -p /sdcard/Android/data/$PKG/files/Photos
adb shell am start -n $PKG/org.local.portalframe.SettingsActivity >/dev/null
echo "Installed. Add photos with: ./push-photos.sh <folder-or-files>"
