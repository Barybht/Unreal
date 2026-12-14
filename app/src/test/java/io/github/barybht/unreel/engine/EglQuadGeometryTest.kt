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

        // Non-zero crop origin (cropLeft = 16) must not be altered
        val cropped = floatArrayOf(
            1346f / 1376f, 0f, 0f, 0f,
            0f, -1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            17f / 1376f, 1f, 0f, 1f,
        )
        val originalCropped = cropped.copyOf()
        org.junit.Assert.assertFalse(
            EglQuadGeometry.unshrinkSurfaceTransformMatrix(cropped, rawWidth = 1348, rawHeight = 1078),
        )
        assertArrayEquals(originalCropped, cropped, 0f)
    }
}
