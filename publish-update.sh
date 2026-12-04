#!/bin/bash
# Publish an app update for Portals running this fork.
#
#   1. Raise android:versionCode (and versionName) in AndroidManifest.xml, commit and push.
#   2. ./publish-update.sh ["release notes"]
#
# Builds the APK, checks it is signed with the same key as the installed app (signing-cert.sha256),
# and creates a GitHub release with the APK and version.json. Each Portal checks once a day (or on
# "Check for updates" in settings), downloads it, and shows "Update ready · tap to install".
#
# The signing key is debug.keystore (or signing/release.keystore if present), never committed.
# Back it up: without it, Portals can't be updated without uninstalling.
set -euo pipefail
cd "$(dirname "$0")"
REPO=chrishomer/portal-photo-frame   # must match Updater.REPO
NOTES=${1:-}

fail() { echo "error: $*" >&2; exit 1; }
command -v gh >/dev/null || fail "the GitHub CLI (gh) is needed: brew install gh"
[ -z "$(git status --porcelain)" ] || fail "commit your changes first, so the release matches the code on GitHub"
git fetch -q origin
[ -n "$(git branch -r --contains HEAD 2>/dev/null)" ] || fail "push this commit to GitHub first (git push)"

./build.sh
. ./tools-env.sh
BT=$ANDROID_SDK_ROOT/build-tools/36.0.0
APK=build/photoframe.apk
BADGING=$("$BT/aapt2" dump badging "$APK")
CODE=$(sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" <<<"$BADGING" | head -1)
NAME=$(sed -n "s/.*versionName='\([^']*\)'.*/\1/p" <<<"$BADGING" | head -1)
TAG=v$NAME

CERT=$("$BT/apksigner" verify --print-certs "$APK" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
[ "$CERT" = "$(tr -d '[:space:]' < signing-cert.sha256)" ] ||
  fail "the APK is signed with a different key than the installed app (got $CERT). Portals would refuse it."

PUBLISHED=$(curl -fsSL "https://github.com/$REPO/releases/latest/download/version.json" 2>/dev/null |
  python3 -I -c 'import json,sys; print(json.load(sys.stdin)["versionCode"])' 2>/dev/null || echo 0)
[ "$CODE" -gt "$PUBLISHED" ] ||
  fail "versionCode $CODE is not newer than the published $PUBLISHED: raise it in AndroidManifest.xml"
! gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1 || fail "release $TAG already exists: raise versionName"

mkdir -p dist
FILE=PhotoFrameForPortal-$NAME.apk
cp "$APK" "dist/$FILE"
SHA=$(shasum -a 256 "dist/$FILE" | cut -d' ' -f1)
printf '{"versionCode":%s,"versionName":"%s","tag":"%s","apk":"%s","sha256":"%s"}\n' \
  "$CODE" "$NAME" "$TAG" "$FILE" "$SHA" > dist/version.json

echo "Publishing $TAG (versionCode $CODE, was $PUBLISHED) to $REPO"
gh release create "$TAG" "dist/$FILE" dist/version.json --repo "$REPO" \
  --target "$(git rev-parse HEAD)" --title "Photo Frame $NAME" --notes "${NOTES:-Update to $NAME.}"
echo "Done. Portals will pick it up within a day, or right away with Check for updates in settings."
