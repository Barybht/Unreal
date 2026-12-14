// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import kotlin.math.abs

/**
 * One container presentation timestamp mapped to one or more [FrameTarget]s in a [FramePlan].
 */
data class ScheduledFrame(val samplePosition: Int, val ptsUs: Long, val targets: List<FrameTarget>)

/**
 * Presentation-order decode schedule produced from a [FramePlan] and container sample timestamps.
 */
data class SequentialFrameSchedule(
    val frames: List<ScheduledFrame>,
    val firstPtsUs: Long,
    val lastPtsUs: Long,
    val totalTargets: Int,
) {
    val isEmpty: Boolean
        get() = frames.isEmpty()
}

/**
 * Decision produced by [SequentialFrameCursor] for each decoded output buffer PTS.
 */
sealed interface FrameMatchDecision {
    data object Skip : FrameMatchDecision

    data class Render(val targets: List<FrameTarget>, val hasMore: Boolean) : FrameMatchDecision

    data object Stop : FrameMatchDecision
}

/**
 * Pure frame-selection scheduler mapping every [FrameTarget] (All, Every N, Interval, Fixed,
 * trimmed ranges, VFR, first/last frames) onto exact container presentation timestamps.
 */
object SequentialFrameMatcher {
    const val PTS_TOLERANCE_US = 500L

    /**
     * Maps [plan] onto [sortedSamplePtsUs] (presentation-order timestamps of all video samples).
     *
     * - When `plan.useIndexLookup` is true and `sourceFrameIndex` is set, maps by exact
     *   presentation-order sample index (matching `MediaMetadataRetriever.getFrameAtIndex`).
     * - Otherwise binary-searches [sortedSamplePtsUs] for the closest PTS to `target.timeUs`
     *   (matching `MediaMetadataRetriever.OPTION_CLOSEST`, including first/last frame clamping).
     */
    fun buildSchedule(plan: FramePlan, sortedSamplePtsUs: LongArray): SequentialFrameSchedule {
        if (plan.targets.isEmpty() || sortedSamplePtsUs.isEmpty()) {
            return SequentialFrameSchedule(
                frames = emptyList(),
                firstPtsUs = 0L,
                lastPtsUs = 0L,
                totalTargets = 0,
            )
        }

        val grouped = LinkedHashMap<Int, MutableList<FrameTarget>>(plan.size)
        val lastIdx = sortedSamplePtsUs.lastIndex

        for (target in plan.targets) {
            val sourceIdx = target.sourceFrameIndex
            val pos = if (plan.useIndexLookup && sourceIdx != null) {
                sourceIdx.coerceIn(0, lastIdx)
            } else {
                findClosestIndex(sortedSamplePtsUs, target.timeUs)
            }
            grouped.getOrPut(pos) { ArrayList(1) }.add(target)
        }

        val ordered = grouped.entries
            .sortedBy { it.key }
            .map { (pos, targets) ->
                ScheduledFrame(
                    samplePosition = pos,
                    ptsUs = sortedSamplePtsUs[pos],
                    targets = targets,
                )
            }

        return SequentialFrameSchedule(
            frames = ordered,
            firstPtsUs = ordered.first().ptsUs,
            lastPtsUs = ordered.last().ptsUs,
            totalTargets = plan.size,
        )
    }

    /**
     * Binary search finding the index in ascending [sortedPts] closest to [targetUs].
     * On an exact distance tie, prefers the earlier sample.
     */
    fun findClosestIndex(sortedPts: LongArray, targetUs: Long): Int {
        if (sortedPts.size <= 1 || targetUs <= sortedPts[0]) return 0
        val last = sortedPts.lastIndex
        if (targetUs >= sortedPts[last]) return last

        var low = 0
        var high = last
        while (low <= high) {
            val mid = (low + high) ushr 1
            val midVal = sortedPts[mid]
            when {
                midVal < targetUs -> low = mid + 1
                midVal > targetUs -> high = mid - 1
                else -> return mid
            }
        }

        // Now high < low, with sortedPts[high] < targetUs < sortedPts[low]
        val distLow = abs(sortedPts[low] - targetUs)
        val distHigh = abs(targetUs - sortedPts[high])
        return if (distHigh <= distLow) high else low
    }
}

/**
 * Stateful monotonic cursor matching `MediaCodec` output presentation timestamps against a
 * [SequentialFrameSchedule], ensuring cheap skip for unwanted frames and exact target counts.
 */
class SequentialFrameCursor(
    private val schedule: SequentialFrameSchedule,
    private val toleranceUs: Long = SequentialFrameMatcher.PTS_TOLERANCE_US,
) {
    private var cursor = 0

    val remainingScheduledCount: Int
        get() = (schedule.frames.size - cursor).coerceAtLeast(0)

    fun isFinished(): Boolean = cursor >= schedule.frames.size

    /**
     * Checks without advancing whether a decoded frame at [ptsUs] is needed for one or more targets.
     */
    fun shouldRender(ptsUs: Long): Boolean {
        if (cursor >= schedule.frames.size) return false
        return ptsUs + toleranceUs >= schedule.frames[cursor].ptsUs
    }

    /**
     * Advances the cursor for a decoded frame at [ptsUs] and returns the targets to emit.
     */
    fun consume(ptsUs: Long): FrameMatchDecision {
        if (cursor >= schedule.frames.size) return FrameMatchDecision.Stop
        val next = schedule.frames[cursor]
        if (ptsUs + toleranceUs < next.ptsUs) {
            return FrameMatchDecision.Skip
        }

        val matched = ArrayList<FrameTarget>(next.targets.size)
        while (cursor < schedule.frames.size && ptsUs + toleranceUs >= schedule.frames[cursor].ptsUs) {
            matched.addAll(schedule.frames[cursor].targets)
            cursor++
        }
        return FrameMatchDecision.Render(
            targets = matched,
            hasMore = cursor < schedule.frames.size,
        )
    }
}
