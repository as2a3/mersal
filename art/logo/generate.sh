#!/usr/bin/env bash
# Regenerates every app-icon file from the SVGs in this folder (macOS only: AppKit, iconutil, sips).
# Android's icon is vector XML (androidApp/src/main/res/drawable/ic_launcher_*.xml), kept in step by hand.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
swiftc -O "$HERE/render.swift" -o "$TMP/render"
r() { "$TMP/render" "$HERE/$1" "$2" "$3" ${4:-}; }

IOS="$ROOT/iosApp/iosApp/Assets.xcassets/AppIcon.appiconset"; mkdir -p "$IOS"
r mersal-icon-square.svg "$IOS/app-icon-1024.png" 1024 opaque
r mersal-mark.svg "$IOS/app-icon-1024-dark.png" 1024
r mersal-mark-mono.svg "$IOS/app-icon-1024-tinted.png" 1024

DESK="$ROOT/desktopApp/icons"; mkdir -p "$DESK" "$ROOT/desktopApp/src/main/resources"
r mersal-icon.svg "$DESK/mersal.png" 512
# The runtime Dock/window icon follows the macOS grid (it matters most in the Dock).
r mersal-icon-macos.svg "$ROOT/desktopApp/src/main/resources/mersal-icon.png" 256

SET="$TMP/mersal.iconset"; mkdir "$SET"
for s in 16 32 128 256 512; do
  r mersal-icon-macos.svg "$SET/icon_${s}x${s}.png" $s
  r mersal-icon-macos.svg "$SET/icon_${s}x${s}@2x.png" $((s * 2))
done
iconutil -c icns "$SET" -o "$DESK/mersal.icns"

for s in 16 32 48 256; do r mersal-icon.svg "$TMP/ico-$s.png" $s; done
python3 "$HERE/pack_ico.py" "$DESK/mersal.ico" "$TMP"/ico-16.png "$TMP"/ico-32.png "$TMP"/ico-48.png "$TMP"/ico-256.png
echo "icons generated"
