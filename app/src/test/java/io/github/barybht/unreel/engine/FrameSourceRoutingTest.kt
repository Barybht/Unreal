// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSourceRoutingTest {
    private val video60fps = VideoInfo(
        uriString = "content://test/clip.mp4",
        displayName = "clip.mp4",
        width = 1080,
        height = 1920,
        rotationDegrees = 0,
        durationMs = 60_000L,
        fps = 60.0,
        codec = "AV1",
        mimeType = "video/mp4",
        frameCount = 3_600,
    )

    @Test
    fun denseModes_useSequentialMediaCodec() {
        assertTrue(
            FrameSourceRouting.shouldUseSequential(
                FramePlanner.plan(video60fps, 0L, 60_000L, ExtractMode.AllFrames),
            ),
        )
        assertTrue(
            FrameSourceRouting.shouldUseSequential(
                FramePlanner.plan(video60fps, 0L, 60_000L, ExtractMode.EveryNthFrame(10)),
            ),
        )
        assertTrue(
            FrameSourceRouting.shouldUseSequential(
                FramePlanner.plan(video60fps, 0L, 60_000L, ExtractMode.EveryNSeconds(1.0f)),
            ),
        )
        assertTrue(
            FrameSourceRouting.shouldUseSequential(
                FramePlanner.plan(video60fps, 0L, 10_000L, ExtractMode.FixedCount(24)),
            ),
        )
    }

    @Test
    fun sparseModesAndSmallCounts_useRetriever() {
        assertFalse(
            FrameSourceRouting.shouldUseSequential(
                FramePlanner.plan(video60fps, 0L, 60_000L, ExtractMode.FixedCount(1)),
            ),
        )
        assertFalse(
            FrameSourceRouting.shouldUseSequential(
                FramePlanner.plan(video60fps, 0L, 60_000L, ExtractMode.FixedCount(3)),
            ),
        )
        // 10 frames across 10 minutes at 60fps = 3600-frame average gap -> Retriever
        val longVideo = video60fps.copy(durationMs = 600_000L, frameCount = 36_000)
        assertFalse(
            FrameSourceRouting.shouldUseSequential(
                FramePlanner.plan(longVideo, 0L, 600_000L, ExtractMode.FixedCount(10)),
            ),
        )
        // Every 5 seconds at 60fps = 300-frame gap -> Retriever
        assertFalse(
            FrameSourceRouting.shouldUseSequential(
                FramePlanner.plan(video60fps, 0L, 60_000L, ExtractMode.EveryNSeconds(5.0f)),
            ),
        )
    }
}
