// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.settings.FilenamePattern
import kotlin.math.roundToInt

/**
 * Strategy for choosing which frames to extract from a trimmed video range.
 */
sealed interface ExtractMode {
    data object AllFrames : ExtractMode

    data class EveryNthFrame(val n: Int = DEFAULT_EVERY_N_FRAMES) : ExtractMode

    data class EveryNSeconds(val seconds: Float = DEFAULT_EVERY_N_SECONDS) : ExtractMode

    data class FixedCount(val count: Int = DEFAULT_FIXED_COUNT) : ExtractMode

    companion object {
        const val DEFAULT_EVERY_N_FRAMES = 5
        const val DEFAULT_EVERY_N_SECONDS = 1.0f
        const val DEFAULT_FIXED_COUNT = 24
    }
}

/**
 * Output resolution scaling factor applied during full-resolution extraction.
 */
enum class ScaleOption(val percent: Int, val factor: Float) {
    FULL(percent = 100, factor = 1.0f),
    THREE_QUARTERS(percent = 75, factor = 0.75f),
    HALF(percent = 50, factor = 0.5f),
    QUARTER(percent = 25, factor = 0.25f),
}

/**
 * Complete user configuration for an extraction run.
 */
data class ExtractOptions(
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val mode: ExtractMode = ExtractMode.EveryNSeconds(),
    val format: ImageFormat = ImageFormat.PNG,
    val quality: Int = 100,
    val scale: ScaleOption = ScaleOption.FULL,
    val filenamePattern: FilenamePattern = FilenamePattern.INDEX,
) {
    /**
     * Maximum bounding-box edge passed to scaled frame decoders so both portrait and landscape
     * videos scale accurately to [scale] without over-shrinking the portrait short edge.
     */
    fun targetMaxWidth(video: VideoInfo): Int? = when (scale) {
        ScaleOption.FULL -> null

        ScaleOption.THREE_QUARTERS, ScaleOption.HALF, ScaleOption.QUARTER ->
            (maxOf(video.effectiveWidth, video.effectiveHeight) * scale.factor)
                .roundToInt()
                .coerceAtLeast(1)
    }

    /**
     * Effective output pixel dimensions (width × height) for the selected [scale].
     */
    fun targetOutputDimensions(video: VideoInfo): Pair<Int, Int> {
        val width = (video.effectiveWidth * scale.factor).roundToInt().coerceAtLeast(1)
        val height = (video.effectiveHeight * scale.factor).roundToInt().coerceAtLeast(1)
        return width to height
    }
}
