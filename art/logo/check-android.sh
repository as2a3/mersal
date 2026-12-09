#!/usr/bin/env bash
# Verifies the built debug APK's launcher icon: adaptive (with a themed-icon monochrome layer), no PNG mipmaps.
set -uo pipefail
cd "$(dirname "$0")/../.."
SDK=$(grep '^sdk.dir' local.properties | cut -d= -f2)
AAPT=$(ls -d "$SDK"/build-tools/*/ | sort -V | tail -1)aapt2
APK=androidApp/build/outputs/apk/debug/androidApp-debug.apk
fail=0
for icon in ic_launcher ic_launcher_round; do
  tree=$("$AAPT" dump xmltree "$APK" --file "res/mipmap-anydpi-v26/$icon.xml" 2>/dev/null || "$AAPT" dump xmltree "$APK" --file "res/mipmap-anydpi/$icon.xml" 2>/dev/null)
  for layer in background foreground monochrome; do
    grep -q "E: $layer" <<<"$tree" && echo "ok   $icon has $layer" || { echo "FAIL $icon lacks $layer"; fail=1; }
  done
done
pngs=$(unzip -l "$APK" | grep -c 'res/mipmap-.*ic_launcher.*\.png')
[[ $pngs -eq 0 ]] && echo "ok   no PNG launcher mipmaps" || { echo "FAIL $pngs PNG launcher mipmaps"; fail=1; }
exit $fail
