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
- `core/`: small shared types (`UiText`, `ExtractError`, `DispatcherProvider`, `Clock`, `Logger`, `TimeFormatting`, `DiagnosticsBuilder`).
- `engine/`: video metadata reading, `FramePlanner`, `SizeEstimator`, `FilenameBuilder`, `SelectionReducer`, `FrameSource`, `RetrieverFrameSource`, and `ExtractionPipeline`.
- `encoding/`: `ImageFormat`, `QualityMapper`, `ImageEncoder`, and the built-in PNG/JPEG/WebP encoders.
- `storage/`: `MediaStoreSaver`, `ZipExporter`, `ThumbCache`, `DeviceEnvironment`, and `ExtractionForegroundService`.
- `settings/`: `Prefs` interface and `SharedPrefsStore`.
- `ui/`: theme and spacing tokens, thin wrappers around Material 3 Expressive components (`ui/components/`), the single state machine (`ui/session/`), and the screens (`home`, `setup`, `extracting`, `results`, `viewer`, `settings`, `error`).

## Guardrails

`./gradlew verifyCodeRules` and `ArchitectureRulesTest` check these automatically on every build:

1. `core`, `engine`, `encoding`, `storage`, and `settings` do not import Compose.
2. ViewModels do not import `android.content.Context`.
3. No `GlobalScope`; use `DispatcherProvider`.
4. `AndroidManifest.xml` never declares `android.permission.INTERNET`.
5. No hardcoded strings in Compose UI calls; everything lives in `strings.xml`.
6. Only `AndroidLogger.kt` calls `android.util.Log`.
7. Every `.kt` file starts with `// SPDX-License-Identifier: GPL-3.0-or-later`.
