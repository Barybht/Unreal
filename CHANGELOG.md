# Changelog

Notable changes to Unreel are listed here.

## [1.0] - 2026-12-15

### Added
- First stable release of Unreel for Android 10+ (`io.github.barybht.unreel`).
- Video picking via an in-app MediaStore gallery (with Browse files fallback) plus Share/Open-with support from other apps.
- Setup screen with trim slider, four extraction modes (All, Every N frames, Every N seconds, Fixed count), PNG/JPEG/WebP output, quality presets and slider, resolution scale, and live size estimate.
- Memory-safe extraction pipeline with thumbnail browsing first and full-res export on save (or direct full-res save).
- Results grid with tap, long-press drag selection, Select all / Invert / Every Nth, gallery save with Undo, ZIP export to Downloads, and sharing.
- Frame viewer with pinch-zoom, scrubber, and ±1 frame stepping.
- Settings sheet (defaults, per-format saved quality, filename pattern, theme, clear cache, licenses, Copy diagnostics).
- Foreground service progress notification for long extractions.
- Android CI workflow with quality gates (Spotless, detekt, Android Lint, architecture rules, Kover coverage), debug & signed R8 release APK builds, `apksigner` signature verification, release APK size checks, and tag-driven GitHub Releases.

### Changed
- Added sequential `MediaExtractor` + `MediaCodec` + offscreen `highp` OpenGL ES 2.0 frame extraction (`MediaCodecFrameSource`) with hardware-decoder preference, demux PTS pre-scan matching, cheap frame skipping, `SurfaceTexture` padded-crop correction, supersampled downscaling, and start-only fallback to `MediaMetadataRetriever`.
- Sized extraction workers, bounded channel capacity, and pooled `ARGB_8888` bitmaps dynamically by output frame dimensions and heap budget, with throttled progress updates and `O(1)` partial URI tracking.
- Decoupled CPU image encoding across all `Dispatchers.Default` workers (using reusable zero-copy buffers and immediate `Bitmap` recycling) from `MediaStoreSaver`'s 3-writer `Dispatchers.IO` semaphore, with cancel-checked `IS_PENDING` publishing, in-memory EXIF timestamps to preserve frame order, synchronous URI tracking, and no temporary cache copy.
- Added pure-Kotlin lossless 24-bit RGB `FastPngWriter` (`Deflater.BEST_SPEED`, `Sub` filter, adaptive Huffman/default strategy, sRGB chunk, contiguous 128 KB IDAT packets, and per-worker buffer/compressor reuse) with `Bitmap.compress` fallback for alpha bitmaps.
