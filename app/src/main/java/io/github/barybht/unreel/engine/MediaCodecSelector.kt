// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import kotlin.math.roundToInt

/**
 * Platform-independent description of a candidate [android.media.MediaCodec] decoder.
 */
data class CodecCandidate(
    val name: String,
    val isHardwareAccelerated: Boolean,
    val isSoftwareOnly: Boolean,
    val isEncoder: Boolean,
    val isAlias: Boolean,
    val supportedMimeTypes: List<String>,
)

/**
 * Output dimensions after applying container rotation metadata and optional bounding-box scaling.
 */
data class OutputDimensions(
    val rotatedWidth: Int,
    val rotatedHeight: Int,
    val outputWidth: Int,
    val outputHeight: Int,
    val normalizedRotationDegrees: Int,
)

/**
 * Pure codec ranking and output-dimension calculation helpers shared by sequential decoding.
 */
object MediaCodecSelector {
    private const val FULL_TURN = 360
    private const val QUARTER_TURN = 90
    private const val THREE_QUARTER_TURN = 270
    private const val LOW_LATENCY_SUFFIX = ".low_latency"
    private const val DAV1D_MARKER = "dav1d"

    /**
     * Filters and orders decoder candidates for [mimeType]:
     * 1. Excludes encoders, aliases, and codecs not supporting [mimeType].
     * 2. Prefers hardware-accelerated decoders (standard before `.low_latency`).
     * 3. Among software decoders, prefers `dav1d` for AV1 and preserves platform priority otherwise.
     */
    fun rankDecoders(candidates: List<CodecCandidate>, mimeType: String): List<CodecCandidate> = candidates
        .withIndex()
        .filter { (_, c) ->
            !c.isEncoder &&
                !c.isAlias &&
                c.supportedMimeTypes.any { it.equals(mimeType, ignoreCase = true) }
        }
        .sortedWith(
            compareBy<IndexedValue<CodecCandidate>>(
                { (_, c) -> if (c.isHardwareAccelerated) 0 else 1 },
                { (_, c) -> if (c.name.lowercase().endsWith(LOW_LATENCY_SUFFIX)) 1 else 0 },
                { (_, c) -> if (!c.isHardwareAccelerated && c.name.lowercase().contains(DAV1D_MARKER)) 0 else 1 },
                { (idx, _) -> idx },
            ),
        )
        .map { it.value }

    /**
     * Computes upright rotated dimensions and aspect-preserving downscaled output dimensions
     * matching [ExtractOptions.targetMaxWidth] and [android.media.MediaMetadataRetriever.getScaledFrameAtTime]
     * (never upscales when the native long edge is already <= [maxEdgePx]).
     */
    fun computeOutputDimensions(
        rawWidth: Int,
        rawHeight: Int,
        rotationDegrees: Int,
        maxEdgePx: Int?,
    ): OutputDimensions {
        val safeW = rawWidth.coerceAtLeast(1)
        val safeH = rawHeight.coerceAtLeast(1)
        val normalized = normalizeRotation(rotationDegrees)
        val quarterTurn = normalized == QUARTER_TURN || normalized == THREE_QUARTER_TURN
        val rotW = if (quarterTurn) safeH else safeW
        val rotH = if (quarterTurn) safeW else safeH
        val longEdge = maxOf(rotW, rotH)

        val (outW, outH) = if (maxEdgePx == null || maxEdgePx <= 0 || longEdge <= maxEdgePx) {
            rotW to rotH
        } else {
            val scale = maxEdgePx.toDouble() / longEdge.toDouble()
            (rotW * scale).roundToInt().coerceAtLeast(1) to (rotH * scale).roundToInt().coerceAtLeast(1)
        }

        return OutputDimensions(
            rotatedWidth = rotW,
            rotatedHeight = rotH,
            outputWidth = outW,
            outputHeight = outH,
            normalizedRotationDegrees = normalized,
        )
    }

    fun normalizeRotation(rotationDegrees: Int): Int {
        val mod = ((rotationDegrees % FULL_TURN) + FULL_TURN) % FULL_TURN
        return when (mod) {
            QUARTER_TURN, 180, THREE_QUARTER_TURN -> mod
            else -> 0
        }
    }
}
