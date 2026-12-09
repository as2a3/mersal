# Mersal logo

The app icon's source: the letter M whose last stroke becomes a send arrow, in the Dusk gradient
(#2DD4BF → #38BDF8) on the deep-navy plate. Design notes: `docs/superpowers/specs/2026-12-10-app-logo-design.md`.

- `mersal-icon.svg`: the full icon (rounded plate), for Windows and Linux.
- `mersal-icon-macos.svg`: the same on the macOS grid (824 px plate, transparent margin), for the `.icns` and the Dock.
- `mersal-icon-square.svg`: full-bleed, for iOS (which masks it).
- `mersal-mark.svg`, `mersal-mark-mono.svg`: the mark alone, for the iOS dark and tinted icons.

After editing an SVG, run `art/logo/generate.sh` (macOS) to regenerate the iOS and desktop icons, then
`art/logo/check.sh` to verify them. Android's adaptive icon is vector XML in
`androidApp/src/main/res/drawable/ic_launcher_*.xml`; update it by hand to match. The stroke gradient runs 339,698 → 737,290 in the mark's path coordinates
(the stroke-inclusive bounding box's 15%/85% points), on every platform.
