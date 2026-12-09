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
# macOS icons sit on an 824 px plate centred in 1024 (Big Sur grid): the margin must be transparent.
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
swiftc -O art/logo/alpha_at.swift -o "$T/alpha_at" 2>/dev/null
iconutil -c iconset desktopApp/icons/mersal.icns -o "$T/x.iconset" 2>/dev/null
for png in "$T/x.iconset/icon_512x512@2x.png" desktopApp/src/main/resources/mersal-icon.png; do
  w=$(sips -g pixelWidth "$png" | awk '/pixelWidth/{print $2}')
  edge=$("$T/alpha_at" "$png" $((w * 40 / 1024)) $((w / 2))); mid=$("$T/alpha_at" "$png" $((w * 150 / 1024)) $((w / 2)))
  [[ $edge -eq 0 && $mid -eq 255 ]] && echo "ok   macOS grid margin in $(basename "$png")" || { echo "FAIL macOS grid margin in $(basename "$png") (edge alpha $edge, plate alpha $mid)"; fail=1; }
done
# One gradient across the whole mark (per-path bounding boxes drop the zero-width right leg in most renderers).
for svg in art/logo/mersal-icon.svg art/logo/mersal-icon-square.svg art/logo/mersal-mark.svg; do
  grep -q 'id="g"[^>]*gradientUnits="userSpaceOnUse"' "$svg" && echo "ok   user-space gradient in $(basename "$svg")" || { echo "FAIL objectBoundingBox gradient in $(basename "$svg")"; fail=1; }
done
exit $fail
