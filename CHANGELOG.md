# Changelog

Notable changes to Unreel are listed here.

## Unreleased

### Added
- First working version of Unreel for Android 10+ (`io.github.barybht.unreel`).
- Video picking via Photo Picker plus Share/Open-with support from other apps.
- Setup screen with trim slider, four extraction modes (All, Every N frames, Every N seconds, Fixed count), PNG/JPEG/WebP output, quality presets and slider, resolution scale, and live size estimate.
- Memory-safe extraction pipeline with thumbnail browsing first and full-res export on save (or direct full-res save).
- Results grid with tap, long-press drag selection, Select all / Invert / Every Nth, gallery save with Undo, ZIP export to Downloads, and sharing.
- Frame viewer with pinch-zoom, scrubber, and ±1 frame stepping.
- Settings sheet (defaults, per-format saved quality, filename pattern, theme, clear cache, licenses, Copy diagnostics).
- Foreground service progress notification for long extractions.
- CI workflow with lint, detekt, Spotless, tests, and release APK size checks.
