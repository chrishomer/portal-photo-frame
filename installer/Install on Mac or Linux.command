#!/bin/bash
# Photo Frame for Portal - installer for macOS and Linux.
# Double-click it (Mac: if blocked, right-click > Open), or run:  bash "Install on Mac or Linux.command"
cd "$(dirname "$0")" || exit 1
PKG=io.github.patm85.photoframe
APK=$(ls PhotoFrameForPortal-*.apk 2>/dev/null | tail -1)
fail() { echo; echo "Installation failed: $1"; echo; read -r -p "Press Return to close." _; exit 1; }
[ -n "$APK" ] || fail "the .apk file is missing. Keep all files from the zip together in one folder."

echo "Photo Frame for Portal installer"
echo "================================"
if command -v adb >/dev/null 2>&1; then
  ADB=adb
elif [ -x platform-tools/adb ]; then
  ADB=platform-tools/adb
else
  case "$(uname -s)" in Darwin) OS=darwin;; Linux) OS=linux;; *) fail "unsupported system $(uname -s)";; esac
  echo "Downloading Google's ADB tools (about 10 MB, one time only)..."
  curl -fL --progress-bar -o platform-tools.zip "https://dl.google.com/android/repository/platform-tools-latest-$OS.zip" \
    || fail "could not download the ADB tools. Check the internet connection."
  unzip -q -o platform-tools.zip && rm -f platform-tools.zip || fail "could not unpack the ADB tools."
  ADB=platform-tools/adb
fi

"$ADB" start-server >/dev/null 2>&1
echo
echo "Connect the Portal with a USB-C cable. On the Portal: Settings > Debug > turn on 'ADB Enabled'."
echo "If the Portal asks to allow USB debugging, tap Allow."
echo "Waiting for the Portal..."
until "$ADB" devices | awk 'NR>1 && $2=="device"' | grep -q .; do
  if "$ADB" devices | grep -q unauthorized; then echo "  The Portal is waiting for you to tap Allow on its screen..."; sleep 3; fi
  sleep 2
done
echo "Portal found. Installing $APK ..."
"$ADB" install -r -g "$APK" || fail "the Portal refused the app (see the message above)."
"$ADB" shell pm grant $PKG android.permission.CAMERA >/dev/null 2>&1
"$ADB" shell appops set $PKG SYSTEM_ALERT_WINDOW allow || fail "could not allow the app to show over the idle screen."
"$ADB" shell appops set $PKG WRITE_SETTINGS allow || fail "could not allow the app to change the idle timeout."
"$ADB" shell am start -n $PKG/org.local.portalframe.SettingsActivity >/dev/null 2>&1
echo
echo "Done! Photo Frame is open on the Portal."
echo "It shows the address and PIN of its upload page: open that address in a browser on the same Wi-Fi to add photos."
echo "You can unplug the Portal now."
echo
read -r -p "Press Return to close." _
