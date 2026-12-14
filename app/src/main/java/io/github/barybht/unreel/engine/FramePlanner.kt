// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * A single planned frame target identified by sequential output [index], optional source
 * [sourceFrameIndex] (for API 28+ index-based lookup), and presentation timestamp [timeUs].
 */
data class FrameTarget(val index: Int, val sourceFrameIndex: Int?, val timeUs: Long)

/**
 * Ordered extraction plan produced by [FramePlanner].
 */
data class FramePlan(
    val targets: List<FrameTarget>,
    val useIndexLookup: Boolean,
    val sourceFps: Double = 0.0,
    val sourceFrameCount: Int? = null,
) {
    val size: Int
        get() = targets.size
}

/**
 * Pure frame planner converting video metadata, trim bounds, and [ExtractMode] into a [FramePlan].
 * Free of Android imports so every edge case (trim bounds, VFR, rounding, off-by-one) is unit-tested on JVM.
 */
object FramePlanner {
    private const val MICROS_PER_MILLI = 1_000L
    private const val MICROS_PER_SECOND = 1_000_000.0
    private const val DEFAULT_FALLBACK_FPS = 30.0
    private const val MIN_SECONDS_INTERVAL = 0.05f

    fun plan(video: VideoInfo, trimStartMs: Long, trimEndMs: Long, mode: ExtractMode): FramePlan {
        val durationUs = video.durationUs
        if (durationUs <= 0L) {
            return FramePlan(
                targets = emptyList(),
                useIndexLookup = false,
                sourceFps = video.fps,
                sourceFrameCount = video.frameCount,
            )
        }

        val startUs = (trimStartMs.coerceAtLeast(0L) * MICROS_PER_MILLI).coerceIn(0L, durationUs)
        val rawEndUs = if (trimEndMs <= 0L) durationUs else trimEndMs * MICROS_PER_MILLI
        val endUs = rawEndUs.coerceIn(startUs, durationUs)

        val basePlan = when (mode) {
            ExtractMode.AllFrames -> planByFrameStep(video, startUs, endUs, step = 1)

            is ExtractMode.EveryNthFrame ->
                planByFrameStep(video, startUs, endUs, step = mode.n.coerceAtLeast(1))

            is ExtractMode.EveryNSeconds ->
                planByTimeInterval(startUs, endUs, mode.seconds.coerceAtLeast(MIN_SECONDS_INTERVAL))

            is ExtractMode.FixedCount ->
                planFixedCount(startUs, endUs, mode.count.coerceAtLeast(1))
        }
        return basePlan.copy(
            sourceFps = video.fps,
            sourceFrameCount = video.frameCount,
        )
    }

    private fun planByFrameStep(video: VideoInfo, startUs: Long, endUs: Long, step: Int): FramePlan {
        val exactFrameCount = video.frameCount?.takeIf { it > 0 }
        val effectiveFps = video.fps.takeIf { it > 0.0 } ?: DEFAULT_FALLBACK_FPS
        val durationUs = video.durationUs

        if (exactFrameCount != null) {
            val lastValidIndex = exactFrameCount - 1
            val startFraction = startUs.toDouble() / durationUs.toDouble()
            val endFraction = endUs.toDouble() / durationUs.toDouble()
            val startFrame = floor(startFraction * lastValidIndex).toInt().coerceIn(0, lastValidIndex)
            val endFrame = (endFraction * lastValidIndex).roundToInt().coerceIn(startFrame, lastValidIndex)

            val targets = buildList {
                var sourceIndex = startFrame
                var outputIndex = 0
                while (sourceIndex <= endFrame) {
                    val ratio = if (lastValidIndex == 0) 0.0 else sourceIndex.toDouble() / lastValidIndex.toDouble()
                    val timeUs = (ratio * durationUs).roundToLong().coerceIn(startUs, endUs)
                    add(FrameTarget(index = outputIndex, sourceFrameIndex = sourceIndex, timeUs = timeUs))
                    outputIndex++
                    sourceIndex += step
                }
            }
            return FramePlan(targets = targets, useIndexLookup = true)
        }

        // VFR or missing frame count fallback: step by presentation timestamp instead of index / fps
        val frameStepUs = ((MICROS_PER_SECOND / effectiveFps) * step).roundToLong().coerceAtLeast(1L)
        return planByMicrosecondStep(startUs, endUs, frameStepUs)
    }

    private fun planByTimeInterval(startUs: Long, endUs: Long, seconds: Float): FramePlan {
        val stepUs = (seconds.toDouble() * MICROS_PER_SECOND).roundToLong().coerceAtLeast(1L)
        return planByMicrosecondStep(startUs, endUs, stepUs)
    }

    private fun planByMicrosecondStep(startUs: Long, endUs: Long, stepUs: Long): FramePlan {
        val targets = buildList {
            var currentUs = startUs
            var outputIndex = 0
            while (currentUs <= endUs) {
                add(FrameTarget(index = outputIndex, sourceFrameIndex = null, timeUs = currentUs))
                outputIndex++
                if (endUs - currentUs < stepUs) break
                currentUs += stepUs
            }
        }
        return FramePlan(targets = targets, useIndexLookup = false)
    }

    private fun planFixedCount(startUs: Long, endUs: Long, count: Int): FramePlan {
        if (count == 1 || startUs == endUs) {
            val midUs = startUs + (endUs - startUs) / 2L
            return FramePlan(
                targets = listOf(FrameTarget(index = 0, sourceFrameIndex = null, timeUs = midUs)),
                useIndexLookup = false,
            )
        }

        val spanUs = (endUs - startUs).toDouble()
        val denominator = (count - 1).toDouble()
        val seenTimes = HashSet<Long>(count)
        val targets = buildList(count) {
            var outputIndex = 0
            for (i in 0 until count) {
                val timeUs = (startUs + (spanUs * (i.toDouble() / denominator)).roundToLong())
                    .coerceIn(startUs, endUs)
                if (seenTimes.add(timeUs)) {
                    add(FrameTarget(index = outputIndex, sourceFrameIndex = null, timeUs = timeUs))
                    outputIndex++
                }
            }
        }
        return FramePlan(targets = targets, useIndexLookup = false)
    }
}
