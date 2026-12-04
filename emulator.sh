#!/bin/bash
# An Android 9 emulator shaped like a first-gen Portal+ (landscape 1920x1080, 160 dpi), for testing
# without a Portal. install.sh, deploy.sh and push-photos.sh work on it like on a real Portal.
#
#   ./emulator.sh create   download the emulator and Android 9 image (once), create the device
#   ./emulator.sh start    start it in the background and wait until it has booted
#   ./emulator.sh idle     make it "go idle" (starts the screensaver, like the Portal's idle screen)
#   ./emulator.sh web      forward the upload page to http://localhost:8080 on this Mac
#   ./emulator.sh stop     shut it down
#
# If a real Portal is plugged in too, pick one for the other scripts with
#   export ANDROID_SERIAL=emulator-5554
#
# Can't stand in for: Meta's idle screen and timing, Messenger calls, the camera, and whether
# Meta's firmware allows the update install screen. Check those on the real Portal.
set -euo pipefail
cd "$(dirname "$0")"
. ./tools-env.sh
SDK=$ANDROID_SDK_ROOT
AVD=portal-plus
IMAGE="system-images;android-28;default;arm64-v8a"
[ "$(uname -m)" = "arm64" ] || IMAGE="system-images;android-28;default;x86_64"
EMU="$SDK/emulator/emulator"
SERIAL=emulator-5554
# Stock Android 9 screensaver, standing in for the Portal's idle screen (also a DreamService).
DREAM=com.android.dreams.basic/com.android.dreams.basic.Colors

e() { adb -s $SERIAL "$@"; }

running() { adb devices | grep -q "^$SERIAL[[:space:]]*device"; }

case "${1:-}" in
  create)
    "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" emulator platform-tools "$IMAGE"   # the emulator insists on platform-tools inside the SDK
    if "$SDK/cmdline-tools/latest/bin/avdmanager" list avd -c | grep -qx "$AVD"; then
      echo "Device $AVD already exists."
    else
      echo no | "$SDK/cmdline-tools/latest/bin/avdmanager" create avd -n "$AVD" -k "$IMAGE" >/dev/null
      echo "Created device $AVD."
    fi
    CFG="$HOME/.android/avd/$AVD.avd/config.ini"
    # Portal+ (1st gen): 1920x1080 landscape, 160 dpi, light sensor; the rest stays default.
    for kv in hw.lcd.width=1920 hw.lcd.height=1080 hw.lcd.density=160 hw.initialOrientation=landscape \
              hw.keyboard=yes hw.sensors.light=yes hw.ramSize=2048 hw.camera.front=emulated \
              showDeviceFrame=no skin.name=1920x1080 skin.path=_no_skin; do
      k=${kv%%=*}
      grep -v "^$k[ =]" "$CFG" > "$CFG.tmp" || true
      echo "$kv" >> "$CFG.tmp"
      mv "$CFG.tmp" "$CFG"
    done
    echo "Ready: ./emulator.sh start"
    ;;
  start)
    if running; then echo "Already running ($SERIAL)."; exit 0; fi
    [ -x "$EMU" ] || { echo "Run ./emulator.sh create first."; exit 1; }
    mkdir -p build
    ANDROID_SDK_ROOT="$SDK" nohup "$EMU" -avd "$AVD" -no-boot-anim -no-snapshot-save -port 5554 > build/emulator.log 2>&1 &
    PID=$!
    echo "Starting $AVD (log: build/emulator.log)..."
    until [ "$(e shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do
      kill -0 $PID 2>/dev/null || { echo "The emulator stopped; see build/emulator.log:"; tail -5 build/emulator.log; exit 1; }
      sleep 3
    done
    # Screensaver on, so "idle" behaves like the Portal's idle screen.
    e shell settings put secure screensaver_enabled 1
    e shell settings put secure screensaver_components $DREAM
    e shell settings put secure screensaver_activate_on_sleep 0
    echo "Booted ($SERIAL). Install with: ANDROID_SERIAL=$SERIAL ./install.sh"
    ;;
  idle)
    running || { echo "Not running: ./emulator.sh start"; exit 1; }
    # Somnambulator starts the configured screensaver; the app sees DREAMING_STARTED, as on a Portal.
    e shell am start -n com.android.systemui/.Somnambulator >/dev/null
    echo "Screensaver started; the slideshow should open over it."
    ;;
  web)
    running || { echo "Not running: ./emulator.sh start"; exit 1; }
    e forward tcp:8080 tcp:8080 >/dev/null
    echo "Upload page: http://localhost:8080 (PIN is shown in the app's settings)"
    ;;
  stop)
    running && e emu kill >/dev/null && echo "Stopped." || echo "Not running."
    ;;
  *)
    sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'
    exit 2
    ;;
esac
