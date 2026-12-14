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
}
