// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class EglQuadGeometryTest {
    @Test
    fun quadVertices_0Degrees_flipsVerticalForGlReadPixelsTopDownOrder() {
        val verts = EglQuadGeometry.quadVerticesForRotation(0)
        // (-1,-1) = Bitmap TL -> raw TL (0,1); (+1,+1) = Bitmap BR -> raw BR (1,0)
        assertArrayEquals(
            floatArrayOf(
                -1f, -1f, 0f, 1f,
                1f, -1f, 1f, 1f,
                -1f, 1f, 0f, 0f,
                1f, 1f, 1f, 0f,
            ),
            verts,
            0f,
        )
    }

    @Test
    fun quadVertices_90DegreesClockwise_mapsRawBottomLeftToBitmapTopLeft() {
        val verts = EglQuadGeometry.quadVerticesForRotation(90)
        assertArrayEquals(
            floatArrayOf(
                -1f, -1f, 0f, 0f,
                1f, -1f, 0f, 1f,
                -1f, 1f, 1f, 0f,
                1f, 1f, 1f, 1f,
            ),
            verts,
            0f,
        )
    }

    @Test
    fun quadVertices_180Degrees_mapsRawBottomRightToBitmapTopLeft() {
        val verts = EglQuadGeometry.quadVerticesForRotation(180)
        assertArrayEquals(
            floatArrayOf(
                -1f, -1f, 1f, 0f,
                1f, -1f, 0f, 0f,
                -1f, 1f, 1f, 1f,
                1f, 1f, 0f, 1f,
            ),
            verts,
            0f,
        )
    }

    @Test
    fun quadVertices_270DegreesClockwise_mapsRawTopRightToBitmapTopLeft() {
        val verts = EglQuadGeometry.quadVerticesForRotation(270)
        assertArrayEquals(
            floatArrayOf(
                -1f, -1f, 1f, 1f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 0f, 0f,
            ),
            verts,
            0f,
        )
    }

    @Test
    fun quadVertices_normalizesNegativeAndFullTurnAngles() {
        assertArrayEquals(
            EglQuadGeometry.quadVerticesForRotation(270),
            EglQuadGeometry.quadVerticesForRotation(-90),
            0f,
        )
        assertArrayEquals(
            EglQuadGeometry.quadVerticesForRotation(0),
            EglQuadGeometry.quadVerticesForRotation(360),
            0f,
        )
    }

    @Test
    fun unshrinkSurfaceTransformMatrix_restoresExactOneToOneMappingForPaddedAospBuffer() {
        // 1348x1078 visible frame inside 1360x1088 padded codec buffer with AOSP 1-texel shrink & Y-flip
        val matrix = floatArrayOf(
            1346f / 1360f, 0f, 0f, 0f,
            0f, -1076f / 1088f, 0f, 0f,
            0f, 0f, 1f, 0f,
            1f / 1360f, 1077f / 1088f, 0f, 1f,
        )
        val changed = EglQuadGeometry.unshrinkSurfaceTransformMatrix(matrix, rawWidth = 1348, rawHeight = 1078)
        org.junit.Assert.assertTrue(changed)
        org.junit.Assert.assertEquals(1348f / 1360f, matrix[0], 1e-6f)
        org.junit.Assert.assertEquals(0f, matrix[12], 1e-6f)
        org.junit.Assert.assertEquals(-1078f / 1088f, matrix[5], 1e-6f)
        org.junit.Assert.assertEquals(1078f / 1088f, matrix[13], 1e-6f)
    }

    @Test
    fun unshrinkSurfaceTransformMatrix_supportsHalfTexelInsetAndLeavesUnpaddedOrCroppedUntouched() {
        // 1080x1920 inside 1088x1920 with 0.5-texel shrink on X and no padding on Y
        val halfInset = floatArrayOf(
            1079f / 1088f, 0f, 0f, 0f,
            0f, -1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0.5f / 1088f, 1f, 0f, 1f,
        )
        org.junit.Assert.assertTrue(
            EglQuadGeometry.unshrinkSurfaceTransformMatrix(halfInset, rawWidth = 1080, rawHeight = 1920),
        )
        org.junit.Assert.assertEquals(1080f / 1088f, halfInset[0], 1e-6f)
        org.junit.Assert.assertEquals(0f, halfInset[12], 1e-6f)
        org.junit.Assert.assertEquals(-1f, halfInset[5], 1e-6f)
        org.junit.Assert.assertEquals(1f, halfInset[13], 1e-6f)

        // Non-zero crop origin (cropLeft = 16) must not be altered, and UV bounds stay within the crop
        val cropped = floatArrayOf(
            1346f / 1376f, 0f, 0f, 0f,
            0f, -1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            17f / 1376f, 1f, 0f, 1f,
        )
        val originalCropped = cropped.copyOf()
        val croppedRes = EglQuadGeometry.resolveSurfaceTransform(cropped, rawWidth = 1348, rawHeight = 1078)
        org.junit.Assert.assertFalse(croppedRes.unshrunk)
        assertArrayEquals(originalCropped, cropped, 0f)
        org.junit.Assert.assertEquals(17f / 1376f, croppedRes.uvMinX, 1e-6f)
        org.junit.Assert.assertEquals(1363f / 1376f, croppedRes.uvMaxX, 1e-6f)
        org.junit.Assert.assertEquals(0f, croppedRes.uvMinY, 1e-6f)
        org.junit.Assert.assertEquals(1f, croppedRes.uvMaxY, 1e-6f)
    }

    @Test
    fun resolveSurfaceTransform_clampsPaddedAxesToLastValidChromaCenterWithoutTouchingInterior() {
        // Real 1080x1920 in 1088x1920 padded buffer (1-texel AOSP shrink on X, unpadded Y)
        val matrix = floatArrayOf(
            1078f / 1088f, 0f, 0f, 0f,
            0f, -1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            1f / 1088f, 1f, 0f, 1f,
        )
        val res = EglQuadGeometry.resolveSurfaceTransform(matrix, rawWidth = 1080, rawHeight = 1920)
        org.junit.Assert.assertTrue(res.unshrunk)
        org.junit.Assert.assertEquals(1080f / 1088f, matrix[0], 1e-6f)
        org.junit.Assert.assertEquals(0f, matrix[12], 1e-6f)
        org.junit.Assert.assertEquals(0f, res.uvMinX, 1e-6f)
        // Last valid 4:2:0 chroma sample (539.5 / 544 == 1079 / 1088): interior col 1078 (1078.5/1088) untouched,
        // rightmost col 1079 (1079.5/1088) clamped away from zero-filled padding chroma 540.
        org.junit.Assert.assertEquals(1079f / 1088f, res.uvMaxX, 1e-6f)
        org.junit.Assert.assertTrue(1078.5f / 1088f < res.uvMaxX)
        org.junit.Assert.assertTrue(1079.5f / 1088f > res.uvMaxX)
        org.junit.Assert.assertEquals(0f, res.uvMinY, 1e-6f)
        org.junit.Assert.assertEquals(1f, res.uvMaxY, 1e-6f)

        // Dual-axis padded 1348x1078 in 1360x1088 clamps both right and bottom outer chroma edges
        val dualPadded = floatArrayOf(
            1346f / 1360f, 0f, 0f, 0f,
            0f, -1076f / 1088f, 0f, 0f,
            0f, 0f, 1f, 0f,
            1f / 1360f, 1077f / 1088f, 0f, 1f,
        )
        val dualRes = EglQuadGeometry.resolveSurfaceTransform(dualPadded, rawWidth = 1348, rawHeight = 1078)
        org.junit.Assert.assertTrue(dualRes.unshrunk)
        org.junit.Assert.assertEquals(1347f / 1360f, dualRes.uvMaxX, 1e-6f)
        org.junit.Assert.assertEquals(1077f / 1088f, dualRes.uvMaxY, 1e-6f)

        // Unpadded 2096x1178 leaves full [0, 1] bounds untouched
        val unpadded = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, -1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 1f, 0f, 1f,
        )
        val unpaddedRes = EglQuadGeometry.resolveSurfaceTransform(unpadded, rawWidth = 2096, rawHeight = 1178)
        org.junit.Assert.assertFalse(unpaddedRes.unshrunk)
        org.junit.Assert.assertEquals(0f, unpaddedRes.uvMinX, 0f)
        org.junit.Assert.assertEquals(1f, unpaddedRes.uvMaxX, 0f)
        org.junit.Assert.assertEquals(0f, unpaddedRes.uvMinY, 0f)
        org.junit.Assert.assertEquals(1f, unpaddedRes.uvMaxY, 0f)
    }

    @Test
    fun chooseDownscaleFilter_selectsNoneForFullResLanczosForModerateAndArea4x4ForStrongDownscales() {
        org.junit.Assert.assertEquals(
            DownscaleFilter.NONE,
            EglQuadGeometry.chooseDownscaleFilter(1080, 1920, 1080, 1920),
        )
        org.junit.Assert.assertEquals(
            DownscaleFilter.LANCZOS2,
            EglQuadGeometry.chooseDownscaleFilter(1080, 1920, 810, 1440),
        )
        org.junit.Assert.assertEquals(
            DownscaleFilter.AREA_4X4,
            EglQuadGeometry.chooseDownscaleFilter(1080, 1920, 540, 960),
        )
        org.junit.Assert.assertEquals(
            DownscaleFilter.AREA_4X4,
            EglQuadGeometry.chooseDownscaleFilter(1080, 1920, 270, 480),
        )
        org.junit.Assert.assertEquals(
            DownscaleFilter.AREA_4X4,
            EglQuadGeometry.chooseDownscaleFilter(1080, 1920, 288, 512),
        )
        org.junit.Assert.assertEquals(
            DownscaleFilter.AREA_4X4,
            EglQuadGeometry.chooseDownscaleFilter(1080, 1080, 512, 512),
        )
    }
}
