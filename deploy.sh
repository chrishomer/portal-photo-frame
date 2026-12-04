#!/bin/bash
# Install the ready-made Photo Frame APK (no build needed) on a Portal connected over USB.
#
#   ./deploy.sh              install on every connected Portal that doesn't have this version yet
#   ./deploy.sh --watch      wait until a Portal is plugged in, install, then exit
#   ./deploy.sh --force      reinstall even if the same version is already there
#
# Uses the newest dist/PhotoFrameForPortal-*.apk. Removes the early test build (org.local.portalframe) if present. Settings, photos and the album link on the Portal are kept
# when updating. A fresh Portal starts with no album link and its own new PIN.
set -uo pipefail
cd "$(dirname "$0")"
PKG=io.github.patm85.photoframe
APK=$(ls -t dist/PhotoFrameForPortal-*.apk 2>/dev/null | head -1)
OLD_PKG=org.local.portalframe   # early test build on our own Portals
[ -n "$APK" ] || { echo "No APK in dist/. Run ./make-release.sh first."; exit 1; }
. ./tools-env.sh   # finds the JDK and Android SDK
SDK=$ANDROID_SDK_ROOT
APK_VERSION=$("$SDK/build-tools/36.0.0/aapt2" dump badging "$APK" 2>/dev/null | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" | head -1)
WATCH=0; FORCE=0
for a in "$@"; do case "$a" in --watch) WATCH=1;; --force) FORCE=1;; esac; done

installed_version() {
  adb -s "$1" shell dumpsys package $PKG 2>/dev/null | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | head -1
}

deploy() {
  local s=$1
  local model; model=$(adb -s "$s" shell getprop ro.product.model 2>/dev/null | tr -d '\r')
  echo "== $s ($model): installing $(basename "$APK")"
  adb -s "$s" install -r -g "$APK" || return 1
  adb -s "$s" shell pm grant $PKG android.permission.CAMERA 2>/dev/null
  adb -s "$s" shell appops set $PKG SYSTEM_ALERT_WINDOW allow   # open over the Portal's idle screen
  adb -s "$s" shell appops set $PKG WRITE_SETTINGS allow        # change the idle timeout from the app
  adb -s "$s" shell appops set $PKG REQUEST_INSTALL_PACKAGES allow   # install updates from GitHub releases (after a tap)
  if adb -s "$s" shell pm list packages $OLD_PKG | grep -q "$OLD_PKG\$"; then
    echo "== $s: removing the old test build ($OLD_PKG) so the frame doesn't open twice"
    adb -s "$s" uninstall $OLD_PKG >/dev/null
  fi
  adb -s "$s" shell am start -n $PKG/org.local.portalframe.SettingsActivity >/dev/null
  echo "== $s: done, version $(installed_version "$s")"
}

# Portals that need this APK: connected, authorised, and on an older (or no) version.
pending() {
  for s in $(adb devices | awk 'NR>1 && $2=="device" {print $1}'); do
    [ -n "${ANDROID_SERIAL:-}" ] && [ "$s" != "$ANDROID_SERIAL" ] && continue
    if [ $FORCE = 1 ] || [ "$(installed_version "$s")" != "$APK_VERSION" ]; then echo "$s"; fi
  done
}

if [ $WATCH = 1 ]; then
  echo "Waiting for a Portal that needs $(basename "$APK") (version $APK_VERSION)... started $(date '+%a %H:%M')"
  while true; do
    list=$(pending)
    if [ -n "$list" ]; then
      sleep 3   # let the connection settle
      ok=0; for s in $list; do deploy "$s" && ok=1; done
      [ $ok = 1 ] && exit 0
    fi
    sleep 5
  done
fi

list=$(pending)
if [ -z "$list" ]; then
  echo "Nothing to do: no Portal connected, or every connected Portal already has version $APK_VERSION."
  echo "(Plug one in with ADB enabled, or use --force to reinstall.)"
  exit 0
fi
for s in $list; do deploy "$s"; done
