<div align="center">
  <img src="docs/icon.svg" alt="Unreel" width="96" height="96">
  <h1>Unreel</h1>
  <p>Extract full-resolution frames from any video on Android, completely offline.</p>

  <p>
    <a href="https://github.com/Barybht/Unreal/releases/latest"><img src="https://img.shields.io/github/v/release/Barybht/Unreal?style=flat-square&label=release&color=DF4610" alt="Latest release"></a>
    <a href="https://github.com/Barybht/Unreal/actions/workflows/android-ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/Barybht/Unreal/android-ci.yml?branch=main&style=flat-square&label=build" alt="Android CI"></a>
    <img src="https://img.shields.io/badge/android-10%2B-2E9E5B?style=flat-square" alt="Android 10+">
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-555555?style=flat-square" alt="GPL-3.0-or-later"></a>
  </p>

  <p>
    <a href="#download">Download</a> &middot;
    <a href="#features">Features</a> &middot;
    <a href="#building">Building</a> &middot;
    <a href="docs/ARCHITECTURE.md">Architecture</a>
  </p>
</div>

---

Unreel uses Android's built-in `MediaCodec` and OpenGL ES 2.0 instead of bundling FFmpeg, never declares the `INTERNET` permission, and weighs about 2.5 MB.

## Download

Grab the latest signed APK from [Releases](https://github.com/Barybht/Unreal/releases/latest) (Android 10 / API 29 or newer).

Each release includes a `.sha256` file to verify the APK:

```bash
sha256sum -c unreel-v1.0.apk.sha256
```

<details>
<summary>Signing certificate fingerprint</summary>

```text
SHA-256: CC:2C:73:65:F1:AD:D9:A2:EA:97:B2:20:76:58:67:82:0F:29:81:61:FD:DA:DE:A2:E9:66:49:AE:E9:EF:DE:A9
```

</details>

## Features

- Pick videos from an in-app gallery across all device folders (or browse files directly), or send them straight from another app via Share or Open with.
- Trim start and end times before extracting, with a live estimate of frame count and output size.
- Four extraction modes: every frame, every Nth frame, fixed time interval, or an evenly spaced fixed count.
- Export as lossless PNG, JPEG, or WebP (lossy or lossless at quality 100), with quality presets, a custom slider, and resolution scaling.
- Browse thumbnails first and pick the frames you want, or save all full-resolution frames directly to `Pictures/Unreel` in frame order.
- Drag-select, select all, invert, or pick every Nth frame in the results grid.
- Full-screen frame viewer with pinch-to-zoom, scrubbing, and single-frame stepping.
- Export selected frames to the gallery (with Undo), as an uncompressed ZIP in `Downloads`, or through the Android share sheet.
- Runs long extractions in a foreground service with a progress notification.
- Fully offline: no internet permission, ads, analytics, or closed-source libraries.

## How it works

Unreel is a single-module Kotlin and Jetpack Compose app with no DI framework, no navigation library, and no native binaries.

For dense extractions it decodes sequentially through `MediaExtractor`, `MediaCodec`, and an offscreen OpenGL ES 2.0 renderer, skipping unwanted frames without reading them back and falling back to `MediaMetadataRetriever` for sparse plans. Encoding runs concurrently across worker threads (including a pure-Kotlin PNG writer) while MediaStore writes stay bounded to keep memory usage predictable.

For the package map and build guardrails, see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Building

Requires JDK 21 and the Android SDK (`platform-tools`, `platforms;android-37.1`, `build-tools;37.0.0`).

```bash
# Formatting, detekt, architecture rules, lint, and unit tests
./gradlew check

# Debug APK
./gradlew assembleDebug

# Release APK (R8) + 5 MB size check
./gradlew :app:assembleRelease :app:reportReleaseApkSize
```

<details>
<summary>Signed release builds</summary>

Export your keystore variables before running `assembleRelease`:

```bash
export SIGNING_KEYSTORE_PATH=/path/to/unreel-release.jks
export SIGNING_KEYSTORE_PASSWORD=...
export SIGNING_KEY_ALIAS=...
export SIGNING_KEY_PASSWORD=...
./gradlew :app:assembleRelease :app:reportReleaseApkSize
```

</details>

## Contributing

Bug reports and pull requests are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md) for local checks and conventions, and [CHANGELOG.md](CHANGELOG.md) for release notes.

## License

[GNU General Public License v3.0 or later](LICENSE).