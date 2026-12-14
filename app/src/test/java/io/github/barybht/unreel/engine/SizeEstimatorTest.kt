// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SizeEstimatorTest {
    @Test
    fun estimate_computesRangeAndFlagsStorageWarningAt80Percent() {
        val est = SizeEstimator.estimate(
            sampleFrameBytes = 1_000_000L,
            frameCount = 100,
            freeStorageBytes = 120_000_000L,
        )
        assertEquals(100_000_000L, est.estimatedBytes)
        assertEquals(85_000_000L, est.lowBytes)
        assertEquals(115_000_000L, est.highBytes)
        assertTrue(est.exceedsStorageWarning)
        assertFalse(est.exceedsHugeCountWarning)
    }

    @Test
    fun estimate_flagsHugeFrameCountAbove5000() {
        val est = SizeEstimator.estimate(
            sampleFrameBytes = 50_000L,
            frameCount = 5_001,
            freeStorageBytes = 10_000_000_000L,
        )
        assertTrue(est.exceedsHugeCountWarning)
        assertFalse(est.exceedsStorageWarning)
    }

    @Test
    fun estimate_nullSampleBytes_returnsPendingBytes() {
        val est = SizeEstimator.estimate(sampleFrameBytes = null, frameCount = 42, freeStorageBytes = 5_000_000_000L)
        assertEquals(42, est.frameCount)
        assertNull(est.estimatedBytes)
        assertFalse(est.exceedsStorageWarning)
    }

    @Test
    fun estimateEtaMs_computesLinearRemainingTime() {
        assertEquals(30_000L, SizeEstimator.estimateEtaMs(elapsedMs = 10_000L, done = 25, total = 100))
        assertNull(SizeEstimator.estimateEtaMs(elapsedMs = 10_000L, done = 0, total = 100))
        assertNull(SizeEstimator.estimateEtaMs(elapsedMs = 10_000L, done = 100, total = 100))
    }

    @Test
    fun scaleOption_threeQuartersComputesAccuratePortraitAndLandscapeDimensions() {
        val portrait = VideoInfo(
            uriString = "content://test/portrait.mp4",
            displayName = "5656.mp4",
            width = 640,
            height = 1138,
            rotationDegrees = 0,
            durationMs = 12_800L,
            fps = 30.0,
            codec = "H.264",
            mimeType = "video/mp4",
        )
        val opts75 = ExtractOptions(scale = ScaleOption.THREE_QUARTERS)
        assertEquals(480 to 854, opts75.targetOutputDimensions(portrait))
        assertEquals(854, opts75.targetMaxWidth(portrait))

        val landscape4k = portrait.copy(width = 3840, height = 2160)
        assertEquals(2880 to 1620, opts75.targetOutputDimensions(landscape4k))
        assertEquals(2880, opts75.targetMaxWidth(landscape4k))
        assertNull(ExtractOptions(scale = ScaleOption.FULL).targetMaxWidth(landscape4k))
    }
}
