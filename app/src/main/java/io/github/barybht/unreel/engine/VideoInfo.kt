// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import kotlin.math.roundToInt

/**
 * Platform-independent metadata describing a selected video clip.
 */
data class VideoInfo(
    val uriString: String,
    val displayName: String,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val durationMs: Long,
    val fps: Double,
    val codec: String,
    val mimeType: String,
    val frameCount: Int? = null,
    val isHdr: Boolean = false,
) {
    /** Display width after applying the video's rotation metadata. */
    val effectiveWidth: Int
        get() = if (isQuarterTurn) height else width

    /** Display height after applying the video's rotation metadata. */
    val effectiveHeight: Int
        get() = if (isQuarterTurn) width else height

    val durationUs: Long
        get() = durationMs.coerceAtLeast(0L) * MICROS_PER_MILLI

    /** Best available estimate of the total number of frames in the full video. */
    val estimatedTotalFrames: Int
        get() {
            val exact = frameCount?.takeIf { it > 0 }
            if (exact != null) return exact
            if (durationMs <= 0L || fps <= 0.0) return 0
            return ((durationMs / MILLIS_PER_SECOND) * fps).roundToInt().coerceAtLeast(1)
        }

    private val isQuarterTurn: Boolean
        get() {
            val normalized = ((rotationDegrees % FULL_TURN) + FULL_TURN) % FULL_TURN
            return normalized == QUARTER_TURN || normalized == THREE_QUARTER_TURN
        }

    private companion object {
        const val MICROS_PER_MILLI = 1_000L
        const val MILLIS_PER_SECOND = 1_000.0
        const val FULL_TURN = 360
        const val QUARTER_TURN = 90
        const val THREE_QUARTER_TURN = 270
    }
}
