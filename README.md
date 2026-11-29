<p align="center"><img src="artwork/logo.png" width="128" alt=""></p>

# Photo Frame for Portal

Meta's photo frame on the Portal has stopped working. This app brings it back: when the Portal goes
idle, your photos appear, just like before.

- Opens by itself when the Portal goes idle, and again after a restart
- Smooth transitions (cross-fade, slide, push, zoom, flip, wipe, circle reveal, or Random) and a gentle pan and zoom
- Landscape photos in landscape, portrait photos in portrait
- Add photos from any phone or computer on the same Wi-Fi (upload page protected by a PIN)
- Optional: keeps a **Google Photos shared album** in sync, adding and removing photos as the album changes
- Turns the screen off in a dark room and back on when the lights come on (light sensor, no camera)
- Clock and date, shuffle, time per photo, all adjustable
- No account, no ads, no tracking. Photos stay on your Portal.

Tested on Portal 10" (Android 10). Other Portal models should work but are untested; reports welcome.

## Install

You need the Portal, a USB-C data cable and a Mac, Windows or Linux computer.

1. Download `PhotoFrameForPortal-<version>.zip` from [Releases](https://github.com/patm85/portal-photo-frame/releases) and unzip it.
2. On the Portal: **Settings → Debug → ADB Enabled** on. Connect it to the computer.
3. Run **Install on Mac or Linux.command** or **Install on Windows.bat**.

The installer downloads Google's ADB tool if needed, installs the app and gives it the two
permissions it needs: to show over the Portal's idle screen, and to change the idle timeout.
Full steps and troubleshooting are in `READ ME FIRST.txt` inside the zip.

Already comfortable with ADB?

```bash
adb install -r -g PhotoFrameForPortal-1.1.apk
adb shell appops set io.github.patm85.photoframe SYSTEM_ALERT_WINDOW allow
adb shell appops set io.github.patm85.photoframe WRITE_SETTINGS allow
```

## Use

- **Add photos:** the app shows its upload address (like `http://192.168.1.23:8080`) and a PIN.
  Open it in a browser on the same Wi-Fi.
- **Google Photos album:** in Google Photos, open the album → Share → Create link, and paste the link
  on the upload page. It checks for changes every 30 minutes (adjustable) and whenever the frame starts.
- **Settings:** while photos are showing, press and hold the screen for a second. A short tap closes
  the frame until the Portal is idle again.

## How it works

The Portal starts its own clock screen when it goes idle. The app runs a small background service that
notices that moment and opens the slideshow on top of it, so the Portal's own idle timeout still
decides when photos appear.

Google no longer lets apps read shared albums through its API, so album sync reads the album's
public share page, the same page a browser shows. If Google changes that page, sync will report a
failure until the app is updated.

The camera is never used unless you turn on the optional camera motion detection (off by default,
because the Portal's camera light stays on while any app uses the camera).

## Build from source

Needs the Android SDK command-line tools (build-tools 36, platform 29) and a JDK. No Gradle.

```bash
./build.sh            # build/photoframe.apk (signed with a development key if no release key)
./install.sh          # build and install on a connected Portal
./make-release.sh     # release APK and installer zip in dist/ (needs the release key)
```

## Support

The app is free. If it brings your Portal back to life, you can
[support it on GitHub Sponsors](https://github.com/sponsors/patm85). Bug reports and ideas are
welcome under [Issues](https://github.com/patm85/portal-photo-frame/issues).

## Changes

- **1.1**: first public release. Orientation-matched photos, new logo, press and hold for settings, installers.
- **1.0**: idle start, transitions, dark-room sleep, upload page, Google Photos album sync, starts after reboot.

## License

MIT. Not affiliated with or endorsed by Meta or Google. "Portal" is a trademark of Meta Platforms, Inc.
