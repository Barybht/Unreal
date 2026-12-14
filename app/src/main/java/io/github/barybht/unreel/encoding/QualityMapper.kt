// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

/**
 * Supported image output formats. All three use Android's built-in platform encoders
 * so there is no native code or APK size overhead.
 */
enum class ImageFormat(val extension: String, val mimeType: String, val usesQuality: Boolean) {
    PNG(extension = "png", mimeType = "image/png", usesQuality = false),
    JPEG(extension = "jpg", mimeType = "image/jpeg", usesQuality = true),
    WEBP(extension = "webp", mimeType = "image/webp", usesQuality = true),
}

enum class QualityPreset {
    SMALL,
    BALANCED,
    HIGH,
    MAX,
    CUSTOM,
}

/**
 * Platform-independent representation of how a bitmap should be compressed for a given
 * format, quality, and Android API level.
 */
sealed interface EncodeSpec {
    data object PngLossless : EncodeSpec

    data class Jpeg(val quality: Int) : EncodeSpec

    data class WebpLossy(val quality: Int) : EncodeSpec

    data object WebpLossless : EncodeSpec

    data class WebpLegacyApi29(val quality: Int) : EncodeSpec
}

/**
 * Pure mapping logic between user-facing presets/sliders and encoder parameters.
 */
object QualityMapper {
    const val MIN_QUALITY = 1
    const val MAX_QUALITY = 100
    const val API_WEBP_SPLIT = 30

    private const val JPEG_SMALL = 70
    private const val JPEG_BALANCED = 85
    private const val JPEG_HIGH = 92
    private const val JPEG_MAX = 100

    private const val WEBP_SMALL = 70
    private const val WEBP_BALANCED = 80
    private const val WEBP_HIGH = 90
    private const val WEBP_MAX = 100

    fun clampQuality(quality: Int): Int = quality.coerceIn(MIN_QUALITY, MAX_QUALITY)

    fun defaultQualityFor(format: ImageFormat): Int = qualityFor(format, QualityPreset.BALANCED)

    fun qualityFor(format: ImageFormat, preset: QualityPreset): Int = when (format) {
        ImageFormat.PNG -> MAX_QUALITY

        ImageFormat.JPEG ->
            when (preset) {
                QualityPreset.SMALL -> JPEG_SMALL
                QualityPreset.BALANCED, QualityPreset.CUSTOM -> JPEG_BALANCED
                QualityPreset.HIGH -> JPEG_HIGH
                QualityPreset.MAX -> JPEG_MAX
            }

        ImageFormat.WEBP ->
            when (preset) {
                QualityPreset.SMALL -> WEBP_SMALL
                QualityPreset.BALANCED, QualityPreset.CUSTOM -> WEBP_BALANCED
                QualityPreset.HIGH -> WEBP_HIGH
                QualityPreset.MAX -> WEBP_MAX
            }
    }

    fun presetFor(format: ImageFormat, quality: Int): QualityPreset {
        val clamped = clampQuality(quality)
        return when (format) {
            ImageFormat.PNG -> QualityPreset.MAX

            ImageFormat.JPEG ->
                when (clamped) {
                    JPEG_SMALL -> QualityPreset.SMALL
                    JPEG_BALANCED -> QualityPreset.BALANCED
                    JPEG_HIGH -> QualityPreset.HIGH
                    JPEG_MAX -> QualityPreset.MAX
                    else -> QualityPreset.CUSTOM
                }

            ImageFormat.WEBP ->
                when (clamped) {
                    WEBP_SMALL -> QualityPreset.SMALL
                    WEBP_BALANCED -> QualityPreset.BALANCED
                    WEBP_HIGH -> QualityPreset.HIGH
                    WEBP_MAX -> QualityPreset.MAX
                    else -> QualityPreset.CUSTOM
                }
        }
    }

    fun isLossless(format: ImageFormat, quality: Int): Boolean = when (format) {
        ImageFormat.PNG -> true
        ImageFormat.JPEG -> false
        ImageFormat.WEBP -> clampQuality(quality) == MAX_QUALITY
    }

    fun resolveEncodeSpec(format: ImageFormat, quality: Int, apiLevel: Int): EncodeSpec {
        val clamped = clampQuality(quality)
        return when (format) {
            ImageFormat.PNG -> EncodeSpec.PngLossless

            ImageFormat.JPEG -> EncodeSpec.Jpeg(clamped)

            ImageFormat.WEBP ->
                if (apiLevel >= API_WEBP_SPLIT) {
                    if (clamped == MAX_QUALITY) {
                        EncodeSpec.WebpLossless
                    } else {
                        EncodeSpec.WebpLossy(clamped)
                    }
                } else {
                    EncodeSpec.WebpLegacyApi29(clamped)
                }
        }
    }
}
