// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SequentialFrameMatcherTest {
    private val video60fps = VideoInfo(
        uriString = "content://test/av1.mp4",
        displayName = "av1.mp4",
        width = 1080,
        height = 1920,
        rotationDegrees = 0,
        durationMs = 58_500L,
        fps = 60.0,
        codec = "AV1",
        mimeType = "video/mp4",
        frameCount = 3_510,
    )

    private val cfr60Pts: LongArray = LongArray(3_510) { idx -> (idx * 1_000_000L) / 60L }

    @Test
    fun allFrames_fullDuration_emitsExactEstimateCountAndFirstAndLastFrames() {
        val plan = FramePlanner.plan(video60fps, 0L, video60fps.durationMs, ExtractMode.AllFrames)
        val emitted = simulateSequentialDecode(plan, cfr60Pts)

        assertEquals(3_510, plan.size)
        assertEquals(plan.size, emitted.size)
        assertEquals(0, emitted.first().first.sourceFrameIndex)
        assertEquals(cfr60Pts.first(), emitted.first().second)
        assertEquals(3_509, emitted.last().first.sourceFrameIndex)
        assertEquals(cfr60Pts.last(), emitted.last().second)
    }

    @Test
    fun everyNthFrame_trimmed_skipsUnwantedAndMatchesExactEstimate() {
        val plan = FramePlanner.plan(video60fps, 10_000L, 20_000L, ExtractMode.EveryNthFrame(5))
        val schedule = SequentialFrameMatcher.buildSchedule(plan, cfr60Pts)
        val emitted = simulateSequentialDecode(plan, cfr60Pts)

        assertEquals(plan.size, emitted.size)
        assertEquals(schedule.frames.first().ptsUs, emitted.first().second)
        assertEquals(schedule.frames.last().ptsUs, emitted.last().second)
        assertTrue((emitted.first().first.sourceFrameIndex ?: 0) > 0)
    }

    @Test
    fun everyNSeconds_capturesLastFrameWhenTargetEqualsDurationUs() {
        val plan = FramePlanner.plan(video60fps, 0L, video60fps.durationMs, ExtractMode.EveryNSeconds(1.0f))
        val emitted = simulateSequentialDecode(plan, cfr60Pts)

        assertEquals(plan.size, emitted.size)
        assertEquals(cfr60Pts.first(), emitted.first().second)
        // Last target at 58_000_000us maps closest to frame 3480
        assertTrue(emitted.last().second >= 57_980_000L)
    }

    @Test
    fun fixedCount_matchesFirstAndLastEvenWhenFirstPtsNonZeroAndDurationExceedsLastPts() {
        val vfrPts = longArrayOf(
            33_333L,
            80_000L,
            110_000L,
            250_000L,
            490_000L,
            960_000L,
        )
        val vfrVideo = video60fps.copy(durationMs = 1_000L, fps = 6.0, frameCount = null)
        val plan = FramePlanner.plan(vfrVideo, 0L, 1_000L, ExtractMode.FixedCount(5))
        val emitted = simulateSequentialDecode(plan, vfrPts)

        assertEquals(5, emitted.size)
        assertEquals(vfrPts.first(), emitted.first().second)
        assertEquals(vfrPts.last(), emitted.last().second)
    }

    @Test
    fun fixedCountExceedingUniqueFrames_emitsExactPlannedCountViaDuplicateTargets() {
        val shortPts = longArrayOf(0L, 33_333L, 66_666L, 100_000L)
        val shortVideo = video60fps.copy(durationMs = 120L, fps = 30.0, frameCount = null)
        val plan = FramePlanner.plan(shortVideo, 0L, 120L, ExtractMode.FixedCount(10))
        val emitted = simulateSequentialDecode(plan, shortPts)

        assertEquals(plan.size, emitted.size)
        assertEquals((0 until plan.size).toList(), emitted.map { it.first.index })
    }

    private fun simulateSequentialDecode(plan: FramePlan, ptsStream: LongArray): List<Pair<FrameTarget, Long>> {
        val schedule = SequentialFrameMatcher.buildSchedule(plan, ptsStream)
        val cursor = SequentialFrameCursor(schedule)
        val emitted = mutableListOf<Pair<FrameTarget, Long>>()
        var running = true
        var i = 0
        while (running && i < ptsStream.size) {
            val pts = ptsStream[i]
            i++
            val inWindow = pts >= schedule.firstPtsUs - SequentialFrameMatcher.PTS_TOLERANCE_US
            if (pts > schedule.lastPtsUs + SequentialFrameMatcher.PTS_TOLERANCE_US) {
                running = false
            } else if (inWindow && cursor.shouldRender(pts)) {
                when (val decision = cursor.consume(pts)) {
                    is FrameMatchDecision.Render -> {
                        decision.targets.forEach { emitted.add(it to pts) }
                        running = decision.hasMore
                    }

                    FrameMatchDecision.Skip -> Unit

                    FrameMatchDecision.Stop -> running = false
                }
            }
        }
        return emitted
    }
}
