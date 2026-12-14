// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import kotlin.math.roundToInt

/**
 * Pure heuristic deciding when sequential `MediaCodec` decoding beats random-access
 * `MediaMetadataRetriever` seeking.
 *
 * Based on real-device measurements (~4 ms/frame sequential vs ~400 ms/frame random seek on AV1,
 * and ~1-2 ms vs ~50-100 ms on HW H.264/HEVC), sequential decoding wins whenever requesting at
 * least 4 frames with an average spacing of <= 90 source frames between requested targets.
 */
object FrameSourceRouting {
    const val MIN_SEQUENTIAL_FRAMES = 4
    const val MAX_SEQUENTIAL_AVG_GAP = 90.0
    private const val DEFAULT_FPS = 30.0
    private const val MICROS_PER_SECOND = 1_000_000.0

    fun shouldUseSequential(plan: FramePlan): Boolean {
        val count = plan.size
        if (count < MIN_SEQUENTIAL_FRAMES) return false

        val first = plan.targets.first()
        val last = plan.targets.last()
        val spanFrames = estimateSpanFrames(plan, first, last, count)
        val avgGap = spanFrames.toDouble() / count.toDouble()
        return avgGap <= MAX_SEQUENTIAL_AVG_GAP
    }

    private fun estimateSpanFrames(plan: FramePlan, first: FrameTarget, last: FrameTarget, count: Int): Int {
        val indexSpan = if (plan.useIndexLookup) {
            val firstIdx = first.sourceFrameIndex
            val lastIdx = last.sourceFrameIndex
            if (firstIdx != null && lastIdx != null && lastIdx >= firstIdx) lastIdx - firstIdx + 1 else null
        } else {
            null
        }
        if (indexSpan != null) return indexSpan.coerceAtLeast(count)

        val fps = plan.sourceFps.takeIf { it > 0.0 } ?: DEFAULT_FPS
        val spanUs = (last.timeUs - first.timeUs).coerceAtLeast(0L)
        val estimated = ((spanUs.toDouble() / MICROS_PER_SECOND) * fps).roundToInt() + 1
        return estimated.coerceAtLeast(count)
    }
}
