// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaCodecSelectorTest {
    @Test
    fun rankDecoders_prefersHardwareThenStandardOverLowLatencyThenDav1dSw() {
        val candidates = listOf(
            CodecCandidate(
                name = "c2.android.avc.decoder",
                isHardwareAccelerated = false,
                isSoftwareOnly = true,
                isEncoder = false,
                isAlias = false,
                supportedMimeTypes = listOf("video/avc"),
            ),
            CodecCandidate(
                name = "c2.qti.avc.decoder.low_latency",
                isHardwareAccelerated = true,
                isSoftwareOnly = false,
                isEncoder = false,
                isAlias = false,
                supportedMimeTypes = listOf("video/avc"),
            ),
            CodecCandidate(
                name = "c2.qti.avc.decoder",
                isHardwareAccelerated = true,
                isSoftwareOnly = false,
                isEncoder = false,
                isAlias = false,
                supportedMimeTypes = listOf("video/avc"),
            ),
            CodecCandidate(
                name = "OMX.qcom.video.decoder.avc",
                isHardwareAccelerated = true,
                isSoftwareOnly = false,
                isEncoder = false,
                isAlias = true,
                supportedMimeTypes = listOf("video/avc"),
            ),
            CodecCandidate(
                name = "c2.qti.avc.encoder",
                isHardwareAccelerated = true,
                isSoftwareOnly = false,
                isEncoder = true,
                isAlias = false,
                supportedMimeTypes = listOf("video/avc"),
            ),
        )

        val ranked = MediaCodecSelector.rankDecoders(candidates, "video/avc")
        assertEquals(
            listOf("c2.qti.avc.decoder", "c2.qti.avc.decoder.low_latency", "c2.android.avc.decoder"),
            ranked.map { it.name },
        )
    }

    @Test
    fun rankDecoders_prefersDav1dAmongSoftwareAv1Decoders() {
        val candidates = listOf(
            CodecCandidate(
                name = "c2.android.av1.decoder",
                isHardwareAccelerated = false,
                isSoftwareOnly = true,
                isEncoder = false,
                isAlias = false,
                supportedMimeTypes = listOf("video/av01"),
            ),
            CodecCandidate(
                name = "c2.android.av1-dav1d.decoder",
                isHardwareAccelerated = false,
                isSoftwareOnly = true,
                isEncoder = false,
                isAlias = false,
                supportedMimeTypes = listOf("video/av01"),
            ),
        )

        val ranked = MediaCodecSelector.rankDecoders(candidates, "video/av01")
        assertEquals(
            listOf("c2.android.av1-dav1d.decoder", "c2.android.av1.decoder"),
            ranked.map { it.name },
        )
    }

    @Test
    fun computeOutputDimensions_handlesRotationAndPortraitScalingWithoutUpscaling() {
        val portraitFull = MediaCodecSelector.computeOutputDimensions(
            rawWidth = 1920,
            rawHeight = 1080,
            rotationDegrees = 90,
            maxEdgePx = null,
        )
        assertEquals(1080, portraitFull.outputWidth)
        assertEquals(1920, portraitFull.outputHeight)
        assertEquals(90, portraitFull.normalizedRotationDegrees)

        val portraitHalf = MediaCodecSelector.computeOutputDimensions(
            rawWidth = 1920,
            rawHeight = 1080,
            rotationDegrees = 270,
            maxEdgePx = 960,
        )
        assertEquals(540, portraitHalf.outputWidth)
        assertEquals(960, portraitHalf.outputHeight)

        val thumb512 = MediaCodecSelector.computeOutputDimensions(
            rawWidth = 1080,
            rawHeight = 1920,
            rotationDegrees = 0,
            maxEdgePx = 512,
        )
        assertEquals(288, thumb512.outputWidth)
        assertEquals(512, thumb512.outputHeight)

        val noUpscale = MediaCodecSelector.computeOutputDimensions(
            rawWidth = 320,
            rawHeight = 240,
            rotationDegrees = 180,
            maxEdgePx = 512,
        )
        assertEquals(320, noUpscale.outputWidth)
        assertEquals(240, noUpscale.outputHeight)
    }
}
