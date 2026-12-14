// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityMapperTest {
    @Test
    fun presetsMatchPlanDefaultsForJpegAndWebp() {
        assertEquals(70, QualityMapper.qualityFor(ImageFormat.JPEG, QualityPreset.SMALL))
        assertEquals(85, QualityMapper.qualityFor(ImageFormat.JPEG, QualityPreset.BALANCED))
        assertEquals(92, QualityMapper.qualityFor(ImageFormat.JPEG, QualityPreset.HIGH))
        assertEquals(100, QualityMapper.qualityFor(ImageFormat.JPEG, QualityPreset.MAX))

        assertEquals(70, QualityMapper.qualityFor(ImageFormat.WEBP, QualityPreset.SMALL))
        assertEquals(80, QualityMapper.qualityFor(ImageFormat.WEBP, QualityPreset.BALANCED))
        assertEquals(90, QualityMapper.qualityFor(ImageFormat.WEBP, QualityPreset.HIGH))
        assertEquals(100, QualityMapper.qualityFor(ImageFormat.WEBP, QualityPreset.MAX))
    }

    @Test
    fun presetFor_detectsCustomSliderValues() {
        assertEquals(QualityPreset.BALANCED, QualityMapper.presetFor(ImageFormat.JPEG, 85))
        assertEquals(QualityPreset.CUSTOM, QualityMapper.presetFor(ImageFormat.JPEG, 77))
        assertEquals(QualityPreset.BALANCED, QualityMapper.presetFor(ImageFormat.WEBP, 80))
        assertEquals(QualityPreset.CUSTOM, QualityMapper.presetFor(ImageFormat.WEBP, 83))
        assertEquals(QualityPreset.MAX, QualityMapper.presetFor(ImageFormat.PNG, 50))
    }

    @Test
    fun resolveEncodeSpec_handlesApi29AndApi30WebpPaths() {
        assertEquals(EncodeSpec.PngLossless, QualityMapper.resolveEncodeSpec(ImageFormat.PNG, 10, 35))
        assertEquals(EncodeSpec.Jpeg(100), QualityMapper.resolveEncodeSpec(ImageFormat.JPEG, 150, 35))
        assertEquals(EncodeSpec.Jpeg(1), QualityMapper.resolveEncodeSpec(ImageFormat.JPEG, 0, 35))

        assertEquals(EncodeSpec.WebpLossy(80), QualityMapper.resolveEncodeSpec(ImageFormat.WEBP, 80, 30))
        assertEquals(EncodeSpec.WebpLossless, QualityMapper.resolveEncodeSpec(ImageFormat.WEBP, 100, 30))
        assertEquals(EncodeSpec.WebpLegacyApi29(100), QualityMapper.resolveEncodeSpec(ImageFormat.WEBP, 100, 29))
    }

    @Test
    fun isLossless_trueForPngAndWebp100Only() {
        assertTrue(QualityMapper.isLossless(ImageFormat.PNG, 1))
        assertTrue(QualityMapper.isLossless(ImageFormat.WEBP, 100))
        assertFalse(QualityMapper.isLossless(ImageFormat.WEBP, 99))
        assertFalse(QualityMapper.isLossless(ImageFormat.JPEG, 100))
    }
}
