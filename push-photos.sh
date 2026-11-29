#!/bin/bash
# Copy photos to the Portal. Accepts folders and/or files (jpg, jpeg, png, webp, heic).
#   ./push-photos.sh ~/Pictures/Family
#   ./push-photos.sh a.jpg b.jpg
set -euo pipefail
DEST=/sdcard/Android/data/io.github.patm85.photoframe/files/Photos
[ $# -gt 0 ] || { echo "usage: $0 <folder-or-files>..."; exit 1; }
adb shell mkdir -p "$DEST"
n=0
while IFS= read -r -d '' f; do
  adb push "$f" "$DEST/" >/dev/null && n=$((n + 1)) && echo "  $(basename "$f")"
done < <(find "$@" -type f \( -iname '*.jpg' -o -iname '*.jpeg' -o -iname '*.png' \
                             -o -iname '*.webp' -o -iname '*.heic' -o -iname '*.heif' \) -print0)
echo "Copied $n photo(s). Total on Portal: $(adb shell ls "$DEST" | wc -l | tr -d ' ')"
