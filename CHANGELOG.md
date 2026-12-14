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

### Changed
- Added sequential `MediaExtractor` + `MediaCodec` + offscreen OpenGL ES 2.0 frame extraction (`MediaCodecFrameSource`) with hardware-decoder preference, demux PTS pre-scan matching, cheap frame skipping, sparse-mode routing, and start-only fallback to `MediaMetadataRetriever`.
- Sized extraction workers, bounded channel capacity, and pooled `ARGB_8888` bitmaps dynamically by output frame dimensions and heap budget, with throttled progress updates and `O(1)` partial URI tracking.
- Streamed gallery exports concurrently directly to `MediaStore` on `Dispatchers.IO` (up to 3 concurrent writers, 128 KB buffers, no temporary cache copy) and added zero-copy worker buffers for thumbnail and ZIP writes.
- Added pure-Kotlin lossless 24-bit RGB `FastPngWriter` (`Deflater.BEST_SPEED`, `Sub` filter, adaptive Huffman/default strategy, contiguous 128 KB IDAT packets, and per-worker buffer/compressor reuse) with `Bitmap.compress` fallback for alpha bitmaps.
