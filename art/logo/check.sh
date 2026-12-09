#!/usr/bin/env bash
# Verifies every file generate.sh produces exists with the right pixel size/format.
set -uo pipefail
cd "$(dirname "$0")/../.."
fail=0
size() { # path expected-px
  local w h
  w=$(sips -g pixelWidth "$1" 2>/dev/null | awk '/pixelWidth/{print $2}')
  h=$(sips -g pixelHeight "$1" 2>/dev/null | awk '/pixelHeight/{print $2}')
  if [[ "$w" == "$2" && "$h" == "$2" ]]; then echo "ok   $1 ${w}x${h}"; else echo "FAIL $1 (got ${w:-none}x${h:-none}, want $2)"; fail=1; fi
}
IOS=iosApp/iosApp/Assets.xcassets/AppIcon.appiconset
size $IOS/app-icon-1024.png 1024
size $IOS/app-icon-1024-dark.png 1024
size $IOS/app-icon-1024-tinted.png 1024
size desktopApp/icons/mersal.png 512
size desktopApp/src/main/resources/mersal-icon.png 256
file desktopApp/icons/mersal.icns 2>/dev/null | grep -q "Mac OS X icon" && echo "ok   mersal.icns" || { echo "FAIL mersal.icns"; fail=1; }
file desktopApp/icons/mersal.ico 2>/dev/null | grep -q "MS Windows icon resource - 4 icons" && echo "ok   mersal.ico" || { echo "FAIL mersal.ico ($(file -b desktopApp/icons/mersal.ico 2>&1))"; fail=1; }
# The iOS light icon must be opaque (App Store rejects alpha); dark/tinted are transparent.
[[ $(sips -g hasAlpha $IOS/app-icon-1024.png | awk '/hasAlpha/{print $2}') == no ]] && echo "ok   light icon opaque" || { echo "FAIL light icon has alpha"; fail=1; }
grep -q app-icon-1024-dark.png $IOS/Contents.json && grep -q app-icon-1024-tinted.png $IOS/Contents.json && echo "ok   Contents.json" || { echo "FAIL Contents.json"; fail=1; }
exit $fail
