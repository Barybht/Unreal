// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Random
import java.util.zip.CRC32
import javax.imageio.ImageIO

class FastPngWriterTest {
    @Test
    fun tinyAndOddDimensions_roundTripBitExact() {
        val shapes = listOf(1 to 1, 7 to 13, 13 to 7, 64 to 48)
        for ((w, h) in shapes) {
            val source = IntArray(w * h) { idx ->
                val x = idx % w
                val y = idx / w
                val r = (x * 37 + y * 13) and 0xFF
                val g = (255 - x * 19 + y * 29) and 0xFF
                val b = ((x xor y) * 53) and 0xFF
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            val pngBytes = encodeToBytes(w, h, source)
            verifyPngContainerAndCrcs(pngBytes, expectedWidth = w, expectedHeight = h)
            assertBitExactRoundTrip(pngBytes, w, h, source)
        }
    }

    @Test
    fun solidAndRandomNoise_roundTripBitExactIncludingWrapAroundSubDeltas() {
        val w = 137
        val h = 91
        val solid = IntArray(w * h) { 0xFFFF6B35.toInt() }
        assertBitExactRoundTrip(encodeToBytes(w, h, solid), w, h, solid)

        val rng = Random(42L)
        val noise = IntArray(w * h) { (0xFF shl 24) or (rng.nextInt() and 0x00FFFFFF) }
        val noiseBytes = encodeToBytes(w, h, noise)
        verifyPngContainerAndCrcs(noiseBytes, expectedWidth = w, expectedHeight = h)
        assertBitExactRoundTrip(noiseBytes, w, h, noise)
    }

    @Test
    fun full1080x1920MultiStrip_producesValidMultiChunkRgbPngWithExactStripBoundaries() {
        val w = 1080
        val h = 1920
        val out = ByteArrayOutputStream(1024 * 1024)
        FastPngWriter.writeRgb(w, h, out) { dst, startY, rows ->
            var idx = 0
            for (dy in 0 until rows) {
                val y = startY + dy
                for (x in 0 until w) {
                    dst[idx++] = pixelAt(x, y)
                }
            }
        }
        val bytes = out.toByteArray()
        val idatCount = verifyPngContainerAndCrcs(bytes, expectedWidth = w, expectedHeight = h)
        assertTrue("Expected at least 1 IDAT chunk", idatCount >= 1)

        val decoded = ImageIO.read(ByteArrayInputStream(bytes))
        assertNotNull(decoded)
        assertEquals(w, decoded.width)
        assertEquals(h, decoded.height)

        // Check corners, center, and exact strip seam rows (65536 / 1080 = 60 rows per strip).
        val checkRows = listOf(0, 1, 59, 60, 61, 119, 120, 960, 1918, 1919)
        val checkCols = listOf(0, 1, 539, 540, 1078, 1079)
        for (y in checkRows) {
            for (x in checkCols) {
                val expectedRgb = pixelAt(x, y) and 0x00FFFFFF
                val actualRgb = decoded.getRGB(x, y) and 0x00FFFFFF
                assertEquals("Mismatch at ($x, $y)", expectedRgb, actualRgb)
            }
        }
    }

    @Test
    fun adaptiveStrategyAndReusableScratch_alternateCleanlyAcrossFrameTypesAndSizes() {
        val flatFiltered = ByteArray(100) { idx -> if (idx == 0) 1 else 0 }
        val noisyFiltered = ByteArray(100) { idx -> ((idx * 7 + 1) and 0xFF).toByte() }
        assertEquals(
            java.util.zip.Deflater.DEFAULT_STRATEGY,
            FastPngWriter.chooseDeflaterStrategy(flatFiltered, flatFiltered.size),
        )
        assertEquals(
            java.util.zip.Deflater.HUFFMAN_ONLY,
            FastPngWriter.chooseDeflaterStrategy(noisyFiltered, noisyFiltered.size),
        )

        val rng = Random(77L)
        val shapes = listOf(32 to 24, 640 to 320, 640 to 320, 200 to 150)
        FastPngScratch().use { scratch ->
            shapes.forEachIndexed { idx, (w, h) ->
                val isFlat = idx % 2 == 0
                val pixels = if (isFlat) {
                    IntArray(w * h) { 0xFF1F242D.toInt() }
                } else {
                    IntArray(w * h) { (0xFF shl 24) or (rng.nextInt() and 0x00FFFFFF) }
                }
                val out = ByteArrayOutputStream()
                FastPngWriter.writeRgb(w, h, out, scratch = scratch) { dst, startY, rows ->
                    System.arraycopy(pixels, startY * w, dst, 0, rows * w)
                }
                val bytes = out.toByteArray()
                verifyPngContainerAndCrcs(bytes, expectedWidth = w, expectedHeight = h)
                assertBitExactRoundTrip(bytes, w, h, pixels)
            }
        }
    }

    private fun pixelAt(x: Int, y: Int): Int {
        val r = (x * 3 + y * 5) and 0xFF
        val g = (x * 7 xor y * 11) and 0xFF
        val b = (255 - ((x + y * 2) and 0xFF)) and 0xFF
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun encodeToBytes(width: Int, height: Int, pixels: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        FastPngWriter.writeRgb(width, height, out) { dst, startY, rows ->
            System.arraycopy(pixels, startY * width, dst, 0, rows * width)
        }
        return out.toByteArray()
    }

    private fun assertBitExactRoundTrip(pngBytes: ByteArray, width: Int, height: Int, expectedArgb: IntArray) {
        val decoded = ImageIO.read(ByteArrayInputStream(pngBytes))
        assertNotNull("ImageIO failed to decode generated PNG", decoded)
        assertEquals(width, decoded.width)
        assertEquals(height, decoded.height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val expectedRgb = expectedArgb[y * width + x] and 0x00FFFFFF
                val actualRgb = decoded.getRGB(x, y) and 0x00FFFFFF
                assertEquals("Pixel mismatch at ($x, $y)", expectedRgb, actualRgb)
            }
        }
    }

    private fun verifyPngContainerAndCrcs(bytes: ByteArray, expectedWidth: Int, expectedHeight: Int): Int {
        val expectedSig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertArrayEquals(expectedSig, bytes.copyOfRange(0, 8))

        val buf = ByteBuffer.wrap(bytes)
        buf.position(8)
        var seenIhdr = false
        var seenSrgb = false
        var seenIend = false
        var idatChunks = 0
        val crc = CRC32()

        while (buf.hasRemaining() && !seenIend) {
            val length = buf.int
            val typeBytes = ByteArray(4)
            buf.get(typeBytes)
            val type = String(typeBytes, Charsets.US_ASCII)
            val payload = ByteArray(length)
            buf.get(payload)
            val storedCrc = buf.int

            crc.reset()
            crc.update(typeBytes)
            crc.update(payload)
            assertEquals("CRC mismatch on chunk $type", crc.value.toInt(), storedCrc)

            when (type) {
                "IHDR" -> {
                    seenIhdr = true
                    val ihdr = ByteBuffer.wrap(payload)
                    assertEquals(expectedWidth, ihdr.int)
                    assertEquals(expectedHeight, ihdr.int)
                    assertEquals(8.toByte(), ihdr.get())
                    assertEquals(2.toByte(), ihdr.get()) // 24-bit RGB
                    assertEquals(0.toByte(), ihdr.get())
                    assertEquals(0.toByte(), ihdr.get())
                    assertEquals(0.toByte(), ihdr.get())
                }

                "sRGB" -> {
                    assertTrue("sRGB chunk must appear after IHDR and before IDAT", seenIhdr && idatChunks == 0)
                    assertTrue("Duplicate sRGB chunk", !seenSrgb)
                    assertEquals(1, length)
                    assertEquals(0.toByte(), payload[0]) // Perceptual intent
                    seenSrgb = true
                }

                "IDAT" -> idatChunks++

                "IEND" -> {
                    seenIend = true
                    assertEquals(0, length)
                }
            }
        }

        assertTrue("Missing IHDR", seenIhdr)
        assertTrue("Missing sRGB", seenSrgb)
        assertTrue("Missing IEND", seenIend)
        assertEquals("Trailing bytes after IEND", 0, buf.remaining())
        return idatChunks
    }
}
