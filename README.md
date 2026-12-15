# Unreel

[![Android CI](https://github.com/Barybht/Unreal/actions/workflows/android-ci.yml/badge.svg)](https://github.com/Barybht/Unreal/actions/workflows/android-ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/Barybht/Unreal)](https://github.com/Barybht/Unreal/releases/latest)
[![Android](https://img.shields.io/badge/Android-10%2B%20(API%2029%2B)-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![License: GPL-3.0-or-later](https://img.shields.io/badge/License-GPL--3.0--or--later-blue.svg)](LICENSE)

**Pull every frame out of any video.**

Unreel is a fast, 100% offline, open-source Android app for extracting crisp, full-resolution frames from any video. Built with Kotlin, Jetpack Compose, and Material 3 Expressive — with zero internet permission, zero native libraries, and a ~2.5 MB R8 release APK.

## Features

- **100% Offline & Private** — `android.permission.INTERNET` is intentionally never declared and is enforced automatically in CI. No ads, no analytics, and no tracking.
- **Seamless Video Input** — Pick clips via the Android Photo Picker, or send videos straight from other apps via **Share → Unreel** or **Open with → Unreel**.
- **Flexible Extraction Modes** — Trim start/end range and choose from **All frames**, **Every N frames**, **Interval (every N seconds)**, or **Fixed count**, with resolution scaling and a live frame count and storage estimate.
- **Lossless & Lossy Output** — Export as **PNG** (lossless sRGB), **JPEG**, or **WebP** (lossy or WebP 100 lossless) using Small / Balanced / High / Max presets or a custom quality slider.
- **Fast Hardware-Accelerated Pipeline** — Sequential `MediaExtractor` + `MediaCodec` + offscreen `highp` OpenGL ES 2.0 rendering (with automatic fallback to `MediaMetadataRetriever` for sparse plans), paired with a pure-Kotlin `FastPngWriter`, pooled bitmaps, and decoupled concurrent encoding and MediaStore I/O.
- **Browse First or Save Directly** — Extract thumbnails first to inspect and pick the exact frames you want, or tap **Save all** to write full-resolution frames directly to `Pictures/Unreel` with frame order preserved via in-memory EXIF timestamps.
- **Selection, Viewer & Export** — Results grid with tap and long-press drag selection, **Select all**, **Invert**, and **Every Nth**; full-screen pinch-to-zoom frame viewer with scrubber and ±1 frame stepping; gallery save with **Undo**, uncompressed **ZIP** export to `Downloads`, and direct **Share**.
- **Background Progress** — Foreground service notification keeps long extractions running reliably with live progress.

## Download

Download the latest signed APK from [GitHub Releases](https://github.com/Barybht/Unreal/releases/latest).

Each release includes:
- `unreel-v<version>.apk` — signed, R8-minified release APK (Android 10 / API 29+)
- `unreel-v<version>.apk.sha256` — SHA-256 checksum for verifying the download (`sha256sum -c unreel-v<version>.apk.sha256`)

### Official Signing Certificate

Official release APKs from this repository are signed with:

```text
SHA-256: CC:2C:73:65:F1:AD:D9:A2:EA:97:B2:20:76:58:67:82:0F:29:81:61:FD:DA:DE:A2:E9:66:49:AE:E9:EF:DE:A9
```

## Architecture & Tech Stack

- **Language & UI:** Kotlin, Jetpack Compose, Material 3 Expressive (`io.github.barybht.unreel`)
- **Minimum / Target SDK:** Android 10 (API 29) – Android 17 (API 37)
- **Runtime Dependencies:** AndroidX and Kotlin Coroutines only — no DI framework, no navigation library, and no native/FFmpeg binaries
- **Details:** See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for package layout, pipeline design, and automated architecture guardrails.

## Building from Source

### Prerequisites

- **JDK 21** (Temurin recommended)
- **Android SDK** with `platform-tools`, `platforms;android-37.1`, and `build-tools;37.0.0`

### Commands

```bash
# Run full quality gate (Spotless, detekt, architecture rules, Android Lint, unit tests, Kover)
./gradlew check

# Build debug APK
./gradlew assembleDebug

# Build release APK (R8) and verify the 5 MB size budget
./gradlew :app:assembleRelease :app:reportReleaseApkSize
```

### Signed Release Builds

Provide your signing keystore via environment variables before running `assembleRelease`:

```bash
export SIGNING_KEYSTORE_PATH=/path/to/unreel-release.jks
export SIGNING_KEYSTORE_PASSWORD=...
export SIGNING_KEY_ALIAS=...
export SIGNING_KEY_PASSWORD=...
./gradlew :app:assembleRelease :app:reportReleaseApkSize
```

On GitHub Actions, pushing a `v*` tag runs the full CI pipeline (`debug-and-tests`, `release-build`, `release-lint`), verifies the APK signature with `apksigner`, and automatically publishes a GitHub Release with the signed APK and `.sha256` checksum.

## Contributing

Contributions and bug reports are welcome! Please read [CONTRIBUTING.md](CONTRIBUTING.md) and [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md), and run `./gradlew check` before opening a pull request.

See [CHANGELOG.md](CHANGELOG.md) for release history.

## License

Unreel is licensed under the **GNU General Public License v3.0 or later (GPL-3.0-or-later)**. See [LICENSE](LICENSE) for full details.