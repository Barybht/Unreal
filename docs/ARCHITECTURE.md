# Architecture

Unreel is a single-module Android app in Kotlin and Jetpack Compose. No DI framework, no Navigation library, no native libraries.

```text
Compose screens (ui/)
  │  SessionState (StateFlow)  ▲  events
SessionViewModel
  │
  ├── engine/     metadata, frame planning, decoding, pipeline, size estimation
  ├── encoding/   PNG, JPEG, and WebP encoders + quality mapping
  ├── storage/    MediaStore gallery saver, ZIP exporter, thumb cache, foreground service
  └── settings/   SharedPreferences wrapper
```

## Packages (`io.github.barybht.unreel`)

- `MainActivity.kt`, `UnreelApplication.kt`, `AppContainer.kt`: activity host and manual dependency wiring.
- `core/`: small shared types (`UiText`, `ExtractError`, `DispatcherProvider`, `Clock`, `Logger`, `TimeFormatting`, `DiagnosticsBuilder`, and debug-only `PerfLogStore`).
- `engine/`: video metadata reading, `FramePlanner`, `SizeEstimator`, `FilenameBuilder`, `SelectionReducer`, `FrameSource`, `AdaptiveFrameSource`, `MediaCodecFrameSource`, `MediaCodecVideoDecoder`, `MediaCodecSelector`, `EglFrameRenderer`, `SequentialFrameMatcher`, `FrameSourceRouting`, `RetrieverFrameSource`, `PipelineSizing`, `BitmapPool`, and `ExtractionPipeline`.
- `encoding/`: `ImageFormat`, `QualityMapper`, `ImageEncoder`/`EncoderSession`, pure-Kotlin `FastPngWriter`, and the PNG/JPEG/WebP encoders.
- `storage/`: `FrameSaver`/`FrameSaveSession`, concurrent streaming `MediaStoreSaver`, `ZipExporter`, `ThumbCache`, `DeviceEnvironment`, and `ExtractionForegroundService`.
- `settings/`: `Prefs` interface and `SharedPrefsStore`.
- `ui/`: theme and spacing tokens, thin wrappers around Material 3 Expressive components (`ui/components/`), the single state machine (`ui/session/`), and the screens (`home`, `setup`, `extracting`, `results`, `viewer`, `settings`, `error`).

## Extraction pipeline

- **Routing and fallback:** `AdaptiveFrameSource` uses `FrameSourceRouting` to pick sequential `MediaCodecFrameSource` for dense plans (>= 4 frames and average spacing <= 90 source frames) and `RetrieverFrameSource` for sparse plans or single-frame lookups. Startup/init/EGL failures before the first frame fall back to `RetrieverFrameSource`; mid-stream, DRM, OOM, and cancellation errors propagate directly.
- **Sequential decode and GL render:** `MediaCodecVideoDecoder` prefers hardware decoders (or `dav1d` among software AV1 decoders), pre-scans sample PTS values for exact `SequentialFrameMatcher` targeting (VFR, trims, first/last frames), skips unwanted frames with `releaseOutputBuffer(index, false)`, and renders kept frames through an offscreen `EglFrameRenderer` that applies rotation and scaling in one GPU pass.
- **Memory-bounded workers and IO:** `PipelineSizing` computes worker count, bounded channel capacity, and `BitmapPool` size from output frame dimensions and heap budget. Workers open an `EncoderSession` (`PngEncoder` reuses `FastPngScratch` and a single `Deflater(BEST_SPEED)` with strip-0 adaptive strategy selection) and stream directly into `MediaStoreSaver` (bounded to 3 concurrent writers on `Dispatchers.IO`, no cache staging) or serialize zero-copy slices into `ZipExporter`.

## Guardrails

`./gradlew verifyCodeRules` and `ArchitectureRulesTest` check these automatically on every build:

1. `core`, `engine`, `encoding`, `storage`, and `settings` do not import Compose.
2. ViewModels do not import `android.content.Context`.
3. No `GlobalScope`; use `DispatcherProvider`.
4. `AndroidManifest.xml` never declares `android.permission.INTERNET`.
5. No hardcoded strings in Compose UI calls; everything lives in `strings.xml`.
6. Only `AndroidLogger.kt` calls `android.util.Log`.
7. Every `.kt` file starts with `// SPDX-License-Identifier: GPL-3.0-or-later`.
