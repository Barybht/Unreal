// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PipelineSizingTest {
    private val mb = 1024L * 1024L

    @Test
    fun thumbnails512_scaleUpToMaxWorkersWithinTinyMemoryFootprint() {
        val cfg = PipelineSizing.calculate(
            outputWidth = 288,
            outputHeight = 512,
            cpuCores = 8,
            maxHeapBytes = 256L * mb,
        )
        assertEquals(6, cfg.workers)
        assertEquals(6, cfg.channelCapacity)
        assertTrue(cfg.bitmapPoolSize >= cfg.workers + cfg.channelCapacity)
    }

    @Test
    fun full1080p_adaptsToLowMidAndHighHeapDevices() {
        val lowRam = PipelineSizing.calculate(1080, 1920, cpuCores = 8, maxHeapBytes = 192L * mb)
        val midRam = PipelineSizing.calculate(1080, 1920, cpuCores = 8, maxHeapBytes = 256L * mb)
        val highRam = PipelineSizing.calculate(1080, 1920, cpuCores = 8, maxHeapBytes = 512L * mb)

        assertEquals(2, lowRam.workers)
        assertEquals(2, lowRam.channelCapacity)

        assertEquals(4, midRam.workers)
        assertEquals(2, midRam.channelCapacity)

        assertEquals(6, highRam.workers)
        assertEquals(4, highRam.channelCapacity)
    }

    @Test
    fun full4k_capsWorkersAndChannelForOomSafety() {
        val cfg = PipelineSizing.calculate(
            outputWidth = 3840,
            outputHeight = 2160,
            cpuCores = 8,
            maxHeapBytes = 256L * mb,
        )
        assertEquals(1, cfg.workers)
        assertEquals(1, cfg.channelCapacity)
        assertEquals(3, cfg.bitmapPoolSize)
    }

    @Test
    fun singleCoreDevice_alwaysAllocatesAtLeastOneWorkerAndOneChannelSlot() {
        val cfg = PipelineSizing.calculate(
            outputWidth = 1080,
            outputHeight = 1920,
            cpuCores = 1,
            maxHeapBytes = 128L * mb,
        )
        assertEquals(1, cfg.workers)
        assertTrue(cfg.channelCapacity >= 1)
    }
}
