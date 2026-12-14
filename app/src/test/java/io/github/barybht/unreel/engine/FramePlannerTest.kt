// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FramePlannerTest {
    private val sampleVideo = VideoInfo(
        uriString = "content://test/clip.mp4",
        displayName = "clip.mp4",
        width = 1920,
        height = 1080,
        rotationDegrees = 0,
        durationMs = 10_000L,
        fps = 30.0,
        codec = "H.264",
        mimeType = "video/mp4",
        frameCount = 300,
    )

    @Test
    fun allFrames_fullDuration_plansAllSourceIndices() {
        val plan = FramePlanner.plan(sampleVideo, 0L, 10_000L, ExtractMode.AllFrames)
        assertTrue(plan.useIndexLookup)
        assertEquals(300, plan.size)
        assertEquals(0, plan.targets.first().sourceFrameIndex)
        assertEquals(299, plan.targets.last().sourceFrameIndex)
    }

    @Test
    fun allFrames_trimmedRange_respectsBoundsWithoutOverflow() {
        val plan = FramePlanner.plan(sampleVideo, 2_000L, 5_000L, ExtractMode.AllFrames)
        assertTrue(plan.targets.isNotEmpty())
        assertTrue(plan.targets.all { it.timeUs in 2_000_000L..5_000_000L })
        assertTrue(plan.targets.all { (it.sourceFrameIndex ?: -1) in 0 until 300 })
    }

    @Test
    fun everyNthFrame_stepsCorrectly() {
        val plan = FramePlanner.plan(sampleVideo, 0L, 10_000L, ExtractMode.EveryNthFrame(10))
        assertEquals(30, plan.size)
        assertEquals(0, plan.targets[0].sourceFrameIndex)
        assertEquals(10, plan.targets[1].sourceFrameIndex)
        assertEquals(290, plan.targets.last().sourceFrameIndex)
    }

    @Test
    fun everyNSeconds_vfrVideoWithoutFrameCount_usesPresentationTimestamps() {
        val vfrVideo = sampleVideo.copy(frameCount = null, fps = 29.97)
        val plan = FramePlanner.plan(vfrVideo, 1_000L, 5_000L, ExtractMode.EveryNSeconds(1.0f))
        assertFalse(plan.useIndexLookup)
        assertEquals(listOf(1_000_000L, 2_000_000L, 3_000_000L, 4_000_000L, 5_000_000L), plan.targets.map { it.timeUs })
    }

    @Test
    fun fixedCount_evenlySpacedAcrossTrimBounds() {
        val plan = FramePlanner.plan(sampleVideo, 2_000L, 6_000L, ExtractMode.FixedCount(5))
        assertEquals(5, plan.size)
        assertEquals(2_000_000L, plan.targets.first().timeUs)
        assertEquals(4_000_000L, plan.targets[2].timeUs)
        assertEquals(6_000_000L, plan.targets.last().timeUs)
    }

    @Test
    fun fixedCount_singleFrame_returnsMidpoint() {
        val plan = FramePlanner.plan(sampleVideo, 2_000L, 6_000L, ExtractMode.FixedCount(1))
        assertEquals(1, plan.size)
        assertEquals(4_000_000L, plan.targets.single().timeUs)
    }

    @Test
    fun zeroDurationVideo_returnsEmptyPlan() {
        val empty = sampleVideo.copy(durationMs = 0L)
        val plan = FramePlanner.plan(empty, 0L, 0L, ExtractMode.AllFrames)
        assertEquals(0, plan.size)
    }

    @Test
    fun rotatedPortraitVideo_swapsEffectiveDimensions() {
        val portrait = sampleVideo.copy(width = 1920, height = 1080, rotationDegrees = 90)
        assertEquals(1080, portrait.effectiveWidth)
        assertEquals(1920, portrait.effectiveHeight)
    }
}
