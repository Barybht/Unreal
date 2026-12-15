// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TimeZone
import java.util.zip.CRC32
import javax.imageio.ImageIO

class ExifTimestampInjectorTest {
    @Test
    fun buildTiffPayload_encodesValidBigEndianExif231TagsAcrossTimeZones() {
        // 2025-12-15T00:00:00.042Z
        val epochMs = 1_765_756_800_042L

        val utcTags = parseTiffTags(ExifTimestampInjector.buildTiffPayload(epochMs, TimeZone.getTimeZone("UTC")))
        assertEquals("2025:12:15 00:00:00", utcTags[0x0132])
        assertEquals("2025:12:15 00:00:00", utcTags[0x9003])
        assertEquals("2025:12:15 00:00:00", utcTags[0x9004])
        assertEquals("+00:00", utcTags[0x9010])
        assertEquals("+00:00", utcTags[0x9011])
        assertEquals("+00:00", utcTags[0x9012])
        assertEquals("042", utcTags[0x9290])
        assertEquals("042", utcTags[0x9291])
        assertEquals("042", utcTags[0x9292])

        val negativeTzTags = parseTiffTags(
            ExifTimestampInjector.buildTiffPayload(epochMs, TimeZone.getTimeZone("GMT-08:00")),
        )
        assertEquals("2025:12:14 16:00:00", negativeTzTags[0x9003])
        assertEquals("-08:00", negativeTzTags[0x9011])
        assertEquals("042", negativeTzTags[0x9291])

        val halfHourTzTags = parseTiffTags(
            ExifTimestampInjector.buildTiffPayload(epochMs + 953L, TimeZone.getTimeZone("GMT+05:30")),
        )
        assertEquals("2025:12:15 05:30:00", halfHourTzTags[0x9003])
        assertEquals("+05:30", halfHourTzTags[0x9011])
        assertEquals("995", halfHourTzTags[0x9291])
    }

    @Test
    fun pngInlineAndPostEncodeInjection_produceValidDecodablePngsWithSingleExifChunk() {
        val w = 32
        val h = 24
        val pixels = IntArray(w * h) { idx ->
            val r = (idx * 7) and 0xFF
            val g = (idx * 13) and 0xFF
            val b = (idx * 29) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val utc = TimeZone.getTimeZone("UTC")
        val epochMs = 1_765_756_800_005L

        // 1. Inline eXIf emitted directly by FastPngWriter
        val inlineOut = ByteArrayOutputStream()
        FastPngWriter.writeRgb(
            width = w,
            height = h,
            out = inlineOut,
            exifTiffPayload = ExifTimestampInjector.buildTiffPayload(epochMs, utc),
        ) { dst, startY, rows ->
            System.arraycopy(pixels, startY * w, dst, 0, rows * w)
        }
        val inlineBytes = inlineOut.toByteArray()
        val inlineExif = extractSinglePngExifChunk(inlineBytes)
        val inlineTags = parseTiffTags(inlineExif)
        assertEquals("2025:12:15 00:00:00", inlineTags[0x9003])
        assertEquals("005", inlineTags[0x9291])
        assertEquals("+00:00", inlineTags[0x9011])

        // Re-running inject on an already-tagged PNG must be a no-op (no duplicate eXIf)
        val reinjected = ExifTimestampInjector.inject(
            ImageFormat.PNG,
            inlineBytes,
            epochMs = epochMs + 100L,
            timeZone = utc,
        )
        assertArrayEquals(inlineBytes, reinjected)

        val decodedInline = ImageIO.read(ByteArrayInputStream(inlineBytes))
        assertNotNull(decodedInline)
        assertEquals(w, decodedInline.width)
        assertEquals(h, decodedInline.height)

        // 2. Post-encode injection (alpha PNG fallback path)
        val plainOut = ByteArrayOutputStream()
        FastPngWriter.writeRgb(width = w, height = h, out = plainOut) { dst, startY, rows ->
            System.arraycopy(pixels, startY * w, dst, 0, rows * w)
        }
        val injectedBytes = ExifTimestampInjector.inject(
            format = ImageFormat.PNG,
            bytes = plainOut.toByteArray(),
            epochMs = epochMs + 123L,
            timeZone = utc,
        )
        val postExif = extractSinglePngExifChunk(injectedBytes)
        assertEquals("128", parseTiffTags(postExif)[0x9291])

        val decodedPost = ImageIO.read(ByteArrayInputStream(injectedBytes))
        assertNotNull(decodedPost)
        assertEquals(w, decodedPost.width)
        assertEquals(h, decodedPost.height)
    }

    @Test
    fun jpegInjection_preservesJpegDecodingAndPlacesApp1AfterApp0() {
        val image = BufferedImage(48, 32, BufferedImage.TYPE_INT_RGB).apply {
            for (y in 0 until height) {
                for (x in 0 until width) {
                    setRGB(x, y, ((x * 5) shl 16) or ((y * 7) shl 8) or ((x + y) * 3))
                }
            }
        }
        val jpegOut = ByteArrayOutputStream()
        assertTrue(ImageIO.write(image, "jpg", jpegOut))
        val rawJpeg = jpegOut.toByteArray()

        val utc = TimeZone.getTimeZone("UTC")
        val epochMs = 1_765_756_801_234L
        val injected = ExifTimestampInjector.inject(ImageFormat.JPEG, rawJpeg, epochMs = epochMs, timeZone = utc)

        val decoded = ImageIO.read(ByteArrayInputStream(injected))
        assertNotNull("ImageIO failed to decode EXIF-injected JPEG", decoded)
        assertEquals(48, decoded.width)
        assertEquals(32, decoded.height)

        val tiff = extractJpegApp1Tiff(injected)
        val tags = parseTiffTags(tiff)
        assertEquals("2025:12:15 00:00:01", tags[0x9003])
        assertEquals("234", tags[0x9291])
        assertEquals("+00:00", tags[0x9011])

        // Second injection is a no-op
        val twice = ExifTimestampInjector.inject(ImageFormat.JPEG, injected, epochMs = epochMs + 10L, timeZone = utc)
        assertArrayEquals(injected, twice)
    }

    @Test
    fun webpInjection_upgradesSimpleVp8AndVp8lAndExtendsExistingVp8x() {
        val utc = TimeZone.getTimeZone("UTC")
        val epochMs = 1_765_756_802_789L

        // Simple lossy VP8 with odd payload length (tests RIFF even padding before EXIF chunk)
        val simpleVp8 = buildMinimalSimpleVp8(width = 1920, height = 1080, payloadLength = 15)
        val vp8Injected = ExifTimestampInjector.inject(ImageFormat.WEBP, simpleVp8, epochMs = epochMs, timeZone = utc)
        verifyWebpExtendedExif(
            bytes = vp8Injected,
            expectedWidth = 1920,
            expectedHeight = 1080,
            expectedFlags = 0x08,
            expectedDate = "2025:12:15 00:00:02",
            expectedSubSec = "789",
        )

        // Simple lossless VP8L with alpha bit set
        val simpleVp8l = buildMinimalSimpleVp8l(width = 640, height = 360, hasAlpha = true)
        val vp8lInjected = ExifTimestampInjector.inject(ImageFormat.WEBP, simpleVp8l, epochMs = epochMs, timeZone = utc)
        verifyWebpExtendedExif(
            bytes = vp8lInjected,
            expectedWidth = 640,
            expectedHeight = 360,
            expectedFlags = 0x18, // ALPHA (0x10) | EXIF (0x08)
            expectedDate = "2025:12:15 00:00:02",
            expectedSubSec = "789",
        )

        // Already-extended VP8X (preserving ICC 0x20 flag while adding EXIF 0x08)
        val existingVp8x = buildMinimalVp8x(width = 1280, height = 720, flags = 0x20)
        val vp8xInjected = ExifTimestampInjector.inject(
            ImageFormat.WEBP,
            existingVp8x,
            epochMs = epochMs,
            timeZone = utc,
        )
        verifyWebpExtendedExif(
            bytes = vp8xInjected,
            expectedWidth = 1280,
            expectedHeight = 720,
            expectedFlags = 0x28, // ICC (0x20) | EXIF (0x08)
            expectedDate = "2025:12:15 00:00:02",
            expectedSubSec = "789",
        )
    }

    @Test
    fun sequentialFrameTimestamps_advanceMonotonicallyAcrossSecondBoundaries() {
        val utc = TimeZone.getTimeZone("UTC")
        // Cross a second boundary: .998 -> .999 -> +1s .000 -> +1s .001
        val baseMs = 1_765_756_800_998L
        val keys = (0 until 4).map { seq ->
            val tags = parseTiffTags(ExifTimestampInjector.buildTiffPayload(baseMs + seq, utc))
            "${tags[0x9003]}.${tags[0x9291]}"
        }
        assertEquals(
            listOf(
                "2025:12:15 00:00:00.998",
                "2025:12:15 00:00:00.999",
                "2025:12:15 00:00:01.000",
                "2025:12:15 00:00:01.001",
            ),
            keys,
        )
    }

    private fun extractSinglePngExifChunk(bytes: ByteArray): ByteArray {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buf.position(8) // Skip PNG signature
        val crc = CRC32()
        var exifPayload: ByteArray? = null
        var seenIhdr = false
        var seenIdat = false
        while (buf.hasRemaining()) {
            val len = buf.int
            val typeBytes = ByteArray(4)
            buf.get(typeBytes)
            val type = String(typeBytes, Charsets.US_ASCII)
            val payload = ByteArray(len)
            buf.get(payload)
            val storedCrc = buf.int

            crc.reset()
            crc.update(typeBytes)
            crc.update(payload)
            assertEquals("CRC mismatch on PNG chunk $type", crc.value.toInt(), storedCrc)

            when (type) {
                "IHDR" -> seenIhdr = true

                "eXIf" -> {
                    assertTrue("Expected eXIf after IHDR and before IDAT", seenIhdr && !seenIdat)
                    assertTrue("Duplicate eXIf chunk found", exifPayload == null)
                    exifPayload = payload
                }

                "IDAT" -> seenIdat = true

                "IEND" -> break
            }
        }
        return requireNotNull(exifPayload) { "Missing eXIf chunk in PNG" }
    }

    private fun extractJpegApp1Tiff(bytes: ByteArray): ByteArray {
        assertEquals(0xFF, bytes[0].toInt() and 0xFF)
        assertEquals(0xD8, bytes[1].toInt() and 0xFF)
        var pos = 2
        while (pos + 4 <= bytes.size) {
            assertEquals(0xFF, bytes[pos].toInt() and 0xFF)
            val marker = bytes[pos + 1].toInt() and 0xFF
            val len = ((bytes[pos + 2].toInt() and 0xFF) shl 8) or (bytes[pos + 3].toInt() and 0xFF)
            if (marker == 0xE1) {
                val prefix = String(bytes, pos + 4, 6, Charsets.US_ASCII)
                assertEquals("Exif\u0000\u0000", prefix)
                return bytes.copyOfRange(pos + 10, pos + 2 + len)
            }
            pos += 2 + len
        }
        error("Missing APP1 Exif segment in JPEG")
    }

    private fun verifyWebpExtendedExif(
        bytes: ByteArray,
        expectedWidth: Int,
        expectedHeight: Int,
        expectedFlags: Int,
        expectedDate: String,
        expectedSubSec: String,
    ) {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", readFourCc(bytes, 0))
        assertEquals(bytes.size - 8, buf.getInt(4))
        assertEquals("WEBP", readFourCc(bytes, 8))
        assertEquals("VP8X", readFourCc(bytes, 12))
        assertEquals(10, buf.getInt(16))
        assertEquals(expectedFlags, bytes[20].toInt() and 0xFF)
        val widthMinus1 = (bytes[24].toInt() and 0xFF) or
            ((bytes[25].toInt() and 0xFF) shl 8) or
            ((bytes[26].toInt() and 0xFF) shl 16)
        val heightMinus1 = (bytes[27].toInt() and 0xFF) or
            ((bytes[28].toInt() and 0xFF) shl 8) or
            ((bytes[29].toInt() and 0xFF) shl 16)
        assertEquals(expectedWidth, widthMinus1 + 1)
        assertEquals(expectedHeight, heightMinus1 + 1)

        var pos = 12
        var exifTiff: ByteArray? = null
        while (pos + 8 <= bytes.size) {
            assertEquals("RIFF chunk must start on even offset", 0, pos and 1)
            val fourCc = readFourCc(bytes, pos)
            val chunkSize = buf.getInt(pos + 4)
            if (fourCc == "EXIF") {
                exifTiff = bytes.copyOfRange(pos + 8, pos + 8 + chunkSize)
            }
            pos += 8 + chunkSize + (chunkSize and 1)
        }
        assertEquals("RIFF chunks did not consume exact WebP length", bytes.size, pos)
        val tags = parseTiffTags(requireNotNull(exifTiff) { "Missing EXIF chunk in WebP" })
        assertEquals(expectedDate, tags[0x9003])
        assertEquals(expectedSubSec, tags[0x9291])
        assertEquals("+00:00", tags[0x9011])
    }

    private fun parseTiffTags(tiff: ByteArray): Map<Int, String> {
        val buf = ByteBuffer.wrap(tiff).order(ByteOrder.BIG_ENDIAN)
        assertEquals('M'.code.toByte(), tiff[0])
        assertEquals('M'.code.toByte(), tiff[1])
        assertEquals(42, buf.getShort(2).toInt() and 0xFFFF)
        val ifd0Offset = buf.getInt(4)

        val tags = LinkedHashMap<Int, String>()
        var exifIfdOffset = -1
        readIfd(tiff, buf, ifd0Offset, tags) { tag, value ->
            if (tag == 0x8769) exifIfdOffset = value
        }
        assertTrue("Missing ExifIFD pointer", exifIfdOffset > 0)
        readIfd(tiff, buf, exifIfdOffset, tags) { _, _ -> }
        return tags
    }

    private fun readIfd(
        tiff: ByteArray,
        buf: ByteBuffer,
        offset: Int,
        outTags: MutableMap<Int, String>,
        onLongTag: (tag: Int, value: Int) -> Unit,
    ) {
        val count = buf.getShort(offset).toInt() and 0xFFFF
        var prevTag = -1
        var pos = offset + 2
        repeat(count) {
            val tag = buf.getShort(pos).toInt() and 0xFFFF
            assertTrue("TIFF tags must be in strictly ascending order", tag > prevTag)
            prevTag = tag
            val type = buf.getShort(pos + 2).toInt() and 0xFFFF
            val valueCount = buf.getInt(pos + 4)
            val valueOrOffset = buf.getInt(pos + 8)
            when (type) {
                2 -> { // ASCII
                    val raw = if (valueCount <= 4) {
                        tiff.copyOfRange(pos + 8, pos + 8 + valueCount)
                    } else {
                        tiff.copyOfRange(valueOrOffset, valueOrOffset + valueCount)
                    }
                    outTags[tag] = String(raw, Charsets.US_ASCII).trimEnd('\u0000')
                }

                4 -> onLongTag(tag, valueOrOffset)
            }
            pos += 12
        }
    }

    private fun buildMinimalSimpleVp8(width: Int, height: Int, payloadLength: Int): ByteArray {
        val bytes = ByteArray(12 + 8 + payloadLength)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        writeFourCc(bytes, 0, "RIFF")
        buf.putInt(4, bytes.size - 8)
        writeFourCc(bytes, 8, "WEBP")
        writeFourCc(bytes, 12, "VP8 ")
        buf.putInt(16, payloadLength)
        bytes[23] = 0x9D.toByte()
        bytes[24] = 0x01
        bytes[25] = 0x2A
        buf.putShort(26, width.toShort())
        buf.putShort(28, height.toShort())
        return bytes
    }

    private fun buildMinimalSimpleVp8l(width: Int, height: Int, hasAlpha: Boolean): ByteArray {
        val payloadLength = 12
        val bytes = ByteArray(12 + 8 + payloadLength)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        writeFourCc(bytes, 0, "RIFF")
        buf.putInt(4, bytes.size - 8)
        writeFourCc(bytes, 8, "WEBP")
        writeFourCc(bytes, 12, "VP8L")
        buf.putInt(16, payloadLength)
        bytes[20] = 0x2F
        val bits = ((width - 1) and 0x3FFF) or
            (((height - 1) and 0x3FFF) shl 14) or
            (if (hasAlpha) 1 shl 28 else 0)
        buf.putInt(21, bits)
        return bytes
    }

    private fun buildMinimalVp8x(width: Int, height: Int, flags: Int): ByteArray {
        val bytes = ByteArray(12 + 18 + 12)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        writeFourCc(bytes, 0, "RIFF")
        buf.putInt(4, bytes.size - 8)
        writeFourCc(bytes, 8, "WEBP")
        writeFourCc(bytes, 12, "VP8X")
        buf.putInt(16, 10)
        bytes[20] = flags.toByte()
        val wMinus1 = width - 1
        val hMinus1 = height - 1
        bytes[24] = wMinus1.toByte()
        bytes[25] = (wMinus1 ushr 8).toByte()
        bytes[26] = (wMinus1 ushr 16).toByte()
        bytes[27] = hMinus1.toByte()
        bytes[28] = (hMinus1 ushr 8).toByte()
        bytes[29] = (hMinus1 ushr 16).toByte()
        writeFourCc(bytes, 30, "VP8 ")
        buf.putInt(34, 4)
        return bytes
    }

    private fun readFourCc(bytes: ByteArray, offset: Int): String = String(bytes, offset, 4, Charsets.US_ASCII)

    private fun writeFourCc(bytes: ByteArray, offset: Int, fourCc: String) {
        val ascii = fourCc.toByteArray(Charsets.US_ASCII)
        System.arraycopy(ascii, 0, bytes, offset, 4)
    }
}
