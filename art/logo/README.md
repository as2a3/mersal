# Mersal logo

The app icon's source: a geometric soaring messenger dove with a carried amber spark (`#F59E0B`), in the Dusk gradient
(`#2DD4BF` → `#38BDF8`) on the deep-navy plate (`#1A2542` → `#0B1020`).

- `mersal-icon.svg`: the full icon (rounded plate), for Windows and Linux.
- `mersal-icon-macos.svg`: the same on the macOS grid (824 px plate, transparent margin), for the `.icns` and the Dock.
- `mersal-icon-square.svg`: full-bleed, for iOS (which masks it).
- `mersal-mark.svg`, `mersal-mark-mono.svg`: the mark alone, for the iOS dark and tinted icons.

After editing an SVG, run `art/logo/generate.sh` (macOS) to regenerate the iOS and desktop icons, then
`art/logo/check.sh` to verify them. Android's adaptive icon is vector XML in
`androidApp/src/main/res/drawable/ic_launcher_*.xml`; update it by hand to match. The fill gradient runs 250,700 → 770,240 in the mark's coordinates
on every platform.
