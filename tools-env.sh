# Sourced by build.sh, deploy.sh and make-release.sh: finds the JDK and Android SDK.
# Anything already set in the environment (ANDROID_SDK_ROOT, a working javac) wins.
# Otherwise it uses what setup-mac.sh installs with Homebrew.

if command -v brew >/dev/null 2>&1; then
  _brew=$(brew --prefix)
  # Java: macOS ships a /usr/bin/javac stub that fails when no JDK is installed.
  if ! javac -version >/dev/null 2>&1 && [ -d "$_brew/opt/openjdk@17" ]; then
    export JAVA_HOME="$_brew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
    export PATH="$JAVA_HOME/bin:$PATH"
  fi
  : "${ANDROID_SDK_ROOT:=$_brew/share/android-commandlinetools}"
  unset _brew
fi
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-/usr/local/share/android-commandlinetools}"
