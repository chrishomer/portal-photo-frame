<p align="center"><img src="artwork/logo.png" width="112" alt=""></p>

<h1 align="center">Photo Frame for Portal</h1>

<p align="center"><b>Meta Portal photo frame not working? This free app brings it back.</b><br>
Your photos appear whenever the Portal is idle, just like before Meta switched the feature off.</p>

<p align="center">
  <a href="https://patm85.github.io/portal-photo-frame/"><b>Install from your browser</b></a> ·
  <a href="https://github.com/patm85/portal-photo-frame/releases/latest">Download</a> ·
  <a href="#questions">Questions</a>
</p>

<p align="center"><img src="docs/img/slideshow.gif" width="720" alt="The photo frame running on a Meta Portal, changing photos with a transition"></p>

## What it does

- **Opens by itself** when the Portal goes idle, and again after a restart, like the original Portal photo frame (ambient mode)
- **Add photos over Wi-Fi** from any phone or computer, on a simple upload page protected by a PIN
- **Google Photos or iCloud shared albums**: link an album and new photos show up on the Portal automatically
- **Transitions**: cross-fade, slide, push, zoom, flip, wipe, circle reveal, or Random, plus a gentle pan and zoom
- **Swipe** left or right to flip through photos, like the original frame
- **Picks up where it stopped**: the next time the frame comes on, it continues from the same photo
- **Right way round**: landscape photos when the Portal is landscape, portrait photos when it's portrait
- **Dark room sleep**: the screen turns off when the lights go out and back on when they come on (light sensor, no camera)
- Clock and date, shuffle, time per photo, all adjustable
- **Private**: no account, no ads, no tracking. Photos stay on your Portal.

<p align="center">
  <img src="docs/img/upload-page.jpg" width="260" alt="Upload page on a phone">
  &nbsp;
  <img src="docs/img/settings.jpg" width="460" alt="Settings on the Portal">
</p>

Works on the Meta Portal 10" (Portal from Facebook, Android 10) and the first-generation Portal+
(Android 9). Other Portal+, Portal Go and Portal Mini models should work too; [tell us how it went](https://github.com/patm85/portal-photo-frame/issues).

## Install

### Easiest: from your browser

1. On the Portal: **Settings → Debug → ADB Enabled** on.
2. Connect the Portal to a computer with a USB-C cable.
3. Open **[patm85.github.io/portal-photo-frame](https://patm85.github.io/portal-photo-frame/)** in Chrome or Edge
   and click **Install on my Portal**.

Nothing to download. Works on Windows, Mac, Linux and Chromebooks. If the Portal asks
"Allow USB debugging?", tap Allow.

### Or with the installer

1. Download `PhotoFrameForPortal-<version>.zip` from [Releases](https://github.com/patm85/portal-photo-frame/releases/latest) and unzip it.
2. Turn on ADB on the Portal (as above) and connect it.
3. Run **Install on Mac or Linux.command** or **Install on Windows.bat**. It downloads Google's ADB tool if needed.

### Or with ADB

```bash
adb install -r -g PhotoFrameForPortal-1.3.1.apk
adb shell appops set io.github.patm85.photoframe SYSTEM_ALERT_WINDOW allow
adb shell appops set io.github.patm85.photoframe WRITE_SETTINGS allow
```

The two permissions let the app show over the Portal's idle screen and adjust the idle timeout.

## Use

- **Add photos:** the Portal shows an upload address (like `http://192.168.1.23:8080`) and a PIN.
  Open it in a browser on the same Wi-Fi.
- **Shared album:** paste a shared album link on the upload page. It checks for changes every
  30 minutes (adjustable) and whenever the frame starts.
  - *Google Photos:* open the album → Share → Create link.
  - *iCloud:* open the shared album → People (or the ⋯ menu) → turn on **Public Website** → Share Link.
    Anyone with that link can view the album.
- **Swipe** left for the next photo, right for the previous one.
- **Settings:** while photos are showing, press and hold the screen for a second. A short tap closes
  the frame until the Portal is idle again.
- **Update:** install again the same way. Photos, album link and settings stay. Or update from
  GitHub releases (`./publish-update.sh`): the Portal downloads new versions itself and shows
  **Install update**, which needs one tap. Meta's app checker on the Portal blocks these
  on-device updates unless it's turned off once over USB:
  `adb shell settings put global package_verifier_enable 0` (it then also stops vetting any other
  app installed on the Portal). The check-in status page shows whether it's on.

## Questions

**Why did the Portal photo frame stop working?** Meta has wound down the Portal, and its built-in photo
frame no longer shows photos. The Portal itself still works, so this app replaces the missing part with
photos stored on the Portal.

**Is it safe?** It's one ordinary app with two permissions, and it doesn't modify Meta's software. You can
uninstall it under Settings → Apps. The camera is never used unless you turn on the optional camera motion
detection (off by default, because the Portal's camera light stays on while it's used). The source code is
all here.

**Does it work without Wi-Fi?** Yes. Photos are stored on the Portal; Wi-Fi is only needed to add them.

**How does Google Photos sync work?** Google no longer lets apps read shared albums through its API, so
the app reads the album's share page, the same page a browser shows. If Google changes that page, sync
reports a failure until the app is updated.

**How does iCloud sync work?** iCloud shared albums with Public Website turned on have a public web page.
The app asks the same iCloud service that page uses for the photo list and downloads the large size
(about 2048 px). It's not an official API either, so the same caveat applies.

**How does it know the Portal is idle?** The Portal still starts its own clock screen when idle. The app
notices that moment and opens the slideshow on top, so the Portal's idle timeout decides when photos appear.

## Build from source

Needs the Android SDK command-line tools (build-tools 36, platform 29) and a JDK. No Gradle.
On a Mac with Homebrew, `./setup-mac.sh` installs all of it and does a test build.

To test without a Portal, `./setup-mac.sh --emulator` (or `./emulator.sh create`) sets up an Android 9
emulator shaped like a first-gen Portal+. `./emulator.sh start` boots it, `./emulator.sh idle` makes it
go idle (the slideshow should open), and `./emulator.sh web` forwards the upload page to
`http://localhost:8080`. The other scripts work on it as on a Portal; with a Portal plugged in too,
pick one with `export ANDROID_SERIAL=emulator-5554`. Meta's idle screen, Messenger calls and the camera
still need a real Portal.

```bash
./build.sh            # build/photoframe.apk (signed with a development key if no release key)
./install.sh          # build and install on a connected Portal
./make-release.sh     # release APK, installer zip, and the web installer's copy in docs/
```

The web installer (`docs/`, served by GitHub Pages) is plain HTML and JavaScript: `docs/adb.js` is a small
ADB-over-WebUSB client that installs the APK in `docs/` and sets the two permissions.

## Support

The app is free. If it brings your Portal back to life, you can
[support it on GitHub Sponsors](https://github.com/sponsors/patm85), or simply share
[the install page](https://patm85.github.io/portal-photo-frame/) with other Portal owners.
Bug reports and ideas are welcome under [Issues](https://github.com/patm85/portal-photo-frame/issues).

## Changes

- **1.3.1**: swiping works right away, even while a photo is fading in, and never closes the frame.
- **1.3**: swipe left or right between photos; the slideshow continues where it stopped, even after a restart.
- **1.2**: one-click install from the browser; "share with a friend" link on the upload page and in Settings.
- **1.1**: first public release. Orientation-matched photos, new logo, press and hold for settings, installers.
- **1.0**: idle start, transitions, dark-room sleep, upload page, Google Photos album sync, starts after reboot.

Demo photos in the screenshots are from [Pexels](https://www.pexels.com) (Mikhail Nilov, Kampus Production,
khezez, Polesie Toys, Antonius Ferret, Helena Jankovičová Kováčová, Déjà vu Studio).

## License

MIT. Not affiliated with or endorsed by Meta or Google. "Portal" is a trademark of Meta Platforms, Inc.
