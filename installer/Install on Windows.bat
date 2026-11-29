@echo off
rem Photo Frame for Portal - installer for Windows 10 and 11. Double-click to run.
setlocal
cd /d "%~dp0"
set PKG=io.github.patm85.photoframe
set APK=
for %%f in (PhotoFrameForPortal-*.apk) do set APK=%%f
if "%APK%"=="" (
  echo The .apk file is missing. Keep all files from the zip together in one folder.
  goto :fail
)
echo Photo Frame for Portal installer
echo ================================
set ADB=
where adb >nul 2>nul && set ADB=adb
if "%ADB%"=="" if exist platform-tools\adb.exe set ADB=platform-tools\adb.exe
if "%ADB%"=="" (
  echo Downloading Google's ADB tools, about 10 MB, one time only...
  curl.exe -fL -o platform-tools.zip https://dl.google.com/android/repository/platform-tools-latest-windows.zip
  if errorlevel 1 (
    echo Could not download the ADB tools. Check the internet connection.
    goto :fail
  )
  powershell -NoProfile -Command "Expand-Archive -Force platform-tools.zip ."
  if errorlevel 1 goto :fail
  del platform-tools.zip
  set ADB=platform-tools\adb.exe
)
"%ADB%" start-server >nul 2>nul
echo.
echo Connect the Portal with a USB-C cable. On the Portal: Settings ^> Debug ^> turn on "ADB Enabled".
echo If the Portal asks to allow USB debugging, tap Allow.
echo If nothing happens for a minute, Windows may need the Google USB Driver: see READ ME FIRST.txt.
echo Waiting for the Portal...
"%ADB%" wait-for-device
echo Portal found. Installing %APK% ...
"%ADB%" install -r -g "%APK%"
if errorlevel 1 goto :fail
"%ADB%" shell pm grant %PKG% android.permission.CAMERA >nul 2>nul
"%ADB%" shell appops set %PKG% SYSTEM_ALERT_WINDOW allow
if errorlevel 1 goto :fail
"%ADB%" shell appops set %PKG% WRITE_SETTINGS allow
if errorlevel 1 goto :fail
"%ADB%" shell am start -n %PKG%/org.local.portalframe.SettingsActivity >nul 2>nul
echo.
echo Done! Photo Frame is open on the Portal.
echo It shows the address and PIN of its upload page: open that address in a browser on the same Wi-Fi to add photos.
echo You can unplug the Portal now.
echo.
pause
exit /b 0
:fail
echo.
echo Installation failed. See the message above.
pause
exit /b 1
