# Mersal app logo — design

## Intent
Give Mersal its own logo, matching the Dusk theme, and use it as the app icon on every platform
(Android, iOS incl. the share sheet, desktop), replacing the stock KMP template icons and Java's default.

## Goals / non-goals / anti-goals
- Goals: one mark, legible from 1024 px down to 16 px; every platform shows it in the launcher /
  home screen / Dock / taskbar / window; regenerable from one source.
- Non-goals: in-app screens, the app name, store listing art.
- Anti-goals: anything echoing Zagel's carrier-pigeon branding; a mark that's only a generic
  Wi-Fi/AirDrop glyph.

## Approaches (considered in conversation)
- **A. "M that sends" — chosen by the user.** The letter M whose last stroke becomes a send arrow. Own, legible small.
- B. Radar handoff (pulse rings + jumping dot): ties to the in-app radar but reads generic at small sizes.
- C. Messenger bird: best story, but closest to Zagel's pigeon.

## The mark (approved draft)
- 1024 canvas, rounded-square deep-navy plate: radial gradient #1A2542 (top) → #0B1020.
- Strokes 92 px wide, round caps and joins, linear gradient #2DD4BF (bottom-left) → #38BDF8 (top-right):
  left leg + first diagonal + rising diagonal ending in an arrowhead at top-right; a separate
  short right leg below the arrow. Geometry as in `art/logo/mersal-icon.svg`.
- Known trade-off (raised with the user, accepted): the up-right arrow can also read as a "growth" chart.

## Per platform
- **Source:** `art/logo/` holds the SVG (full icon, mark-only, monochrome mark) and a script that
  regenerates every derived file using macOS AppKit (no extra installs).
- **Android (minSdk 31):** adaptive icon: background = navy gradient vector, foreground = mark vector
  inside the 66 dp safe zone, monochrome layer for themed icons. Legacy PNG mipmaps are removed
  (never used at API ≥ 26).
- **iOS:** AppIcon set with the 1024 light icon, a dark variant (mark on transparent), and a tinted
  variant (grayscale mark on transparent). The share extension uses the app icon.
- **Desktop:** `.icns` (macOS), `.ico` (Windows), `.png` (Linux) for `nativeDistributions`; the PNG also
  as the window icon and, on macOS, the Dock icon when run from the IDE / `run`.

## Left to the builder
Exact vector-drawable translation, the generator's structure, ICO packing.
