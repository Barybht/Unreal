// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import kotlin.math.abs

/**
 * Pure-Kotlin, zero-dependency EXIF 2.31 capture-timestamp writer and in-memory container
 * injector for PNG (`eXIf`), JPEG (`APP1`), and WebP (`VP8X` + `EXIF`).
 *
 * Embedding `DateTimeOriginal`, `SubSecTimeOriginal`, and `OffsetTimeOriginal` directly inside the
 * encoded image bytes ensures Android's `MediaProvider` scanner populates a strictly monotonic
 * millisecond `DATE_TAKEN` on API 29+ without extra disk IO or post-write file rewrites.
 */
object ExifTimestampInjector {
    /** Fixed length in bytes of the generated big-endian TIFF/EXIF payload. */
    const val TIFF_PAYLOAD_BYTES = 224

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
    )
    private val CHUNK_IHDR = byteArrayOf(0x49, 0x48, 0x44, 0x52) // "IHDR"
    private val CHUNK_EXIF_PNG = byteArrayOf(0x65, 0x58, 0x49, 0x66) // "eXIf"
    private val CHUNK_IDAT_PNG = byteArrayOf(0x49, 0x44, 0x41, 0x54) // "IDAT"
    private val JPEG_EXIF_PREFIX = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00) // "Exif\0\0"
    private val FOURCC_RIFF = byteArrayOf(0x52, 0x49, 0x46, 0x46) // "RIFF"
    private val FOURCC_WEBP = byteArrayOf(0x57, 0x45, 0x42, 0x50) // "WEBP"
    private val FOURCC_VP8 = byteArrayOf(0x56, 0x50, 0x38, 0x20) // "VP8 "
    private val FOURCC_VP8L = byteArrayOf(0x56, 0x50, 0x38, 0x4C) // "VP8L"
    private val FOURCC_VP8X = byteArrayOf(0x56, 0x50, 0x38, 0x58) // "VP8X"
    private val FOURCC_EXIF_WEBP = byteArrayOf(0x45, 0x58, 0x49, 0x46) // "EXIF"

    // TIFF / EXIF tag constants
    private const val TIFF_MAGIC = 0x002A
    private const val TIFF_HEADER_BYTES = 8
    private const val IFD0_OFFSET = 8
    private const val IFD0_ENTRY_COUNT = 2
    private const val EXIF_IFD_OFFSET = 38
    private const val EXIF_IFD_ENTRY_COUNT = 8
    private const val DATE_TIME_OFFSET = 140
    private const val DATE_TIME_ORIGINAL_OFFSET = 160
    private const val DATE_TIME_DIGITIZED_OFFSET = 180
    private const val OFFSET_TIME_OFFSET = 200
    private const val OFFSET_TIME_ORIGINAL_OFFSET = 208
    private const val OFFSET_TIME_DIGITIZED_OFFSET = 216

    private const val TYPE_ASCII = 2
    private const val TYPE_LONG = 4
    private const val DATE_TIME_ASCII_COUNT = 20
    private const val OFFSET_TIME_ASCII_COUNT = 7
    private const val SUBSEC_ASCII_COUNT = 4

    private const val TAG_DATE_TIME = 0x0132
    private const val TAG_EXIF_IFD_POINTER = 0x8769
    private const val TAG_DATE_TIME_ORIGINAL = 0x9003
    private const val TAG_DATE_TIME_DIGITIZED = 0x9004
    private const val TAG_OFFSET_TIME = 0x9010
    private const val TAG_OFFSET_TIME_ORIGINAL = 0x9011
    private const val TAG_OFFSET_TIME_DIGITIZED = 0x9012
    private const val TAG_SUBSEC_TIME = 0x9290
    private const val TAG_SUBSEC_TIME_ORIGINAL = 0x9291
    private const val TAG_SUBSEC_TIME_DIGITIZED = 0x9292

    // Container offsets and flags
    private const val PNG_IHDR_END_OFFSET = 33 // 8 sig + 4 len + 4 "IHDR" + 13 payload + 4 crc
    private const val PNG_IHDR_PAYLOAD_LEN = 13
    private const val PNG_CHUNK_OVERHEAD = 12
    private const val JPEG_SOI_MARKER_FIRST = 0xFF
    private const val JPEG_SOI_MARKER_SECOND = 0xD8
    private const val JPEG_APP0_SECOND = 0xE0
    private const val JPEG_APP1_SECOND = 0xE1
    private const val JPEG_SEGMENT_HEADER_BYTES = 4
    private const val WEBP_RIFF_HEADER_BYTES = 12
    private const val WEBP_MIN_HEADER_BYTES = 20
    private const val WEBP_VP8_MIN_BYTES = 30
    private const val WEBP_VP8L_MIN_BYTES = 25
    private const val WEBP_VP8X_MIN_BYTES = 30
    private const val WEBP_VP8X_PAYLOAD_SIZE = 10
    private const val WEBP_VP8X_CHUNK_BYTES = 18
    private const val WEBP_VP8X_FLAG_ALPHA = 0x10
    private const val WEBP_VP8X_FLAG_EXIF = 0x08
    private const val WEBP_MAX_CANVAS_DIM = 16_777_216
    private const val VP8_START_CODE_0 = 0x9D
    private const val VP8_START_CODE_1 = 0x01
    private const val VP8_START_CODE_2 = 0x2A
    private const val VP8L_SIGNATURE = 0x2F
    private const val MILLIS_PER_MINUTE = 60_000
    private const val MINUTES_PER_HOUR = 60
    private const val MAX_OFFSET_HOURS = 23
    private const val MAX_YEAR = 9999
    private const val BYTE_MASK = 0xFF
    private const val DIM_14_BIT_MASK = 0x3FFF

    /**
     * Mutable encoded-image byte buffer view allowing in-place splice/append without extra copies.
     */
    internal interface MutableEncodedBuffer {
        fun rawBuffer(): ByteArray

        fun length(): Int

        fun insertBytesAt(offset: Int, data: ByteArray)

        fun appendBytes(data: ByteArray)

        fun appendZeroByte()
    }

    /**
     * Builds a 224-byte big-endian EXIF 2.31 TIFF payload containing `DateTime`,
     * `DateTimeOriginal`, `DateTimeDigitized`, their timezone offsets, and 3-digit millisecond
     * subsecond tags for [epochMs] in [timeZone].
     */
    fun buildTiffPayload(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): ByteArray {
        val safeMs = epochMs.coerceAtLeast(0L)
        val cal = GregorianCalendar(timeZone, Locale.US).apply { timeInMillis = safeMs }
        val year = cal.get(Calendar.YEAR).coerceIn(1970, MAX_YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val second = cal.get(Calendar.SECOND)
        val millis = cal.get(Calendar.MILLISECOND).coerceIn(0, 999)

        val dateTimeBytes = String.format(
            Locale.US,
            "%04d:%02d:%02d %02d:%02d:%02d",
            year,
            month,
            day,
            hour,
            minute,
            second,
        ).toByteArray(Charsets.US_ASCII)

        val offsetMinutes = timeZone.getOffset(safeMs) / MILLIS_PER_MINUTE
        val sign = if (offsetMinutes < 0) '-' else '+'
        val absMinutes = abs(offsetMinutes)
        val offsetHours = (absMinutes / MINUTES_PER_HOUR).coerceIn(0, MAX_OFFSET_HOURS)
        val offsetMins = absMinutes % MINUTES_PER_HOUR
        val offsetBytes = String.format(
            Locale.US,
            "%c%02d:%02d",
            sign,
            offsetHours,
            offsetMins,
        ).toByteArray(Charsets.US_ASCII)

        val subSecInline = packThreeDigitAsciiInline(millis)

        val tiff = ByteArray(TIFF_PAYLOAD_BYTES)
        // TIFF Header ("MM", 42, IFD0 offset = 8)
        tiff[0] = 'M'.code.toByte()
        tiff[1] = 'M'.code.toByte()
        writeUInt16Be(tiff, 2, TIFF_MAGIC)
        writeInt32Be(tiff, 4, IFD0_OFFSET)

        // IFD0 (strictly ascending tags: 0x0132, 0x8769)
        var pos = TIFF_HEADER_BYTES
        writeUInt16Be(tiff, pos, IFD0_ENTRY_COUNT)
        pos += 2
        pos = writeIfdEntry(tiff, pos, TAG_DATE_TIME, TYPE_ASCII, DATE_TIME_ASCII_COUNT, DATE_TIME_OFFSET)
        pos = writeIfdEntry(tiff, pos, TAG_EXIF_IFD_POINTER, TYPE_LONG, 1, EXIF_IFD_OFFSET)
        writeInt32Be(tiff, pos, 0) // Next IFD = 0

        // ExifIFD (strictly ascending tags)
        pos = EXIF_IFD_OFFSET
        writeUInt16Be(tiff, pos, EXIF_IFD_ENTRY_COUNT)
        pos += 2
        pos = writeIfdEntry(
            tiff,
            pos,
            TAG_DATE_TIME_ORIGINAL,
            TYPE_ASCII,
            DATE_TIME_ASCII_COUNT,
            DATE_TIME_ORIGINAL_OFFSET,
        )
        pos = writeIfdEntry(
            tiff,
            pos,
            TAG_DATE_TIME_DIGITIZED,
            TYPE_ASCII,
            DATE_TIME_ASCII_COUNT,
            DATE_TIME_DIGITIZED_OFFSET,
        )
        pos = writeIfdEntry(tiff, pos, TAG_OFFSET_TIME, TYPE_ASCII, OFFSET_TIME_ASCII_COUNT, OFFSET_TIME_OFFSET)
        pos = writeIfdEntry(
            tiff,
            pos,
            TAG_OFFSET_TIME_ORIGINAL,
            TYPE_ASCII,
            OFFSET_TIME_ASCII_COUNT,
            OFFSET_TIME_ORIGINAL_OFFSET,
        )
        pos = writeIfdEntry(
            tiff,
            pos,
            TAG_OFFSET_TIME_DIGITIZED,
            TYPE_ASCII,
            OFFSET_TIME_ASCII_COUNT,
            OFFSET_TIME_DIGITIZED_OFFSET,
        )
        pos = writeIfdEntry(tiff, pos, TAG_SUBSEC_TIME, TYPE_ASCII, SUBSEC_ASCII_COUNT, subSecInline)
        pos = writeIfdEntry(tiff, pos, TAG_SUBSEC_TIME_ORIGINAL, TYPE_ASCII, SUBSEC_ASCII_COUNT, subSecInline)
        pos = writeIfdEntry(tiff, pos, TAG_SUBSEC_TIME_DIGITIZED, TYPE_ASCII, SUBSEC_ASCII_COUNT, subSecInline)
        writeInt32Be(tiff, pos, 0) // Next IFD = 0

        // NUL-terminated ASCII values (backing array is already zero-initialized)
        System.arraycopy(dateTimeBytes, 0, tiff, DATE_TIME_OFFSET, dateTimeBytes.size)
        System.arraycopy(dateTimeBytes, 0, tiff, DATE_TIME_ORIGINAL_OFFSET, dateTimeBytes.size)
        System.arraycopy(dateTimeBytes, 0, tiff, DATE_TIME_DIGITIZED_OFFSET, dateTimeBytes.size)
        System.arraycopy(offsetBytes, 0, tiff, OFFSET_TIME_OFFSET, offsetBytes.size)
        System.arraycopy(offsetBytes, 0, tiff, OFFSET_TIME_ORIGINAL_OFFSET, offsetBytes.size)
        System.arraycopy(offsetBytes, 0, tiff, OFFSET_TIME_DIGITIZED_OFFSET, offsetBytes.size)
        return tiff
    }

    /**
     * Builds a complete PNG `eXIf` chunk (`length + "eXIf" + raw TIFF + CRC32`).
     */
    fun buildPngExifChunk(tiffPayload: ByteArray): ByteArray {
        val chunk = ByteArray(PNG_CHUNK_OVERHEAD + tiffPayload.size)
        writeInt32Be(chunk, 0, tiffPayload.size)
        System.arraycopy(CHUNK_EXIF_PNG, 0, chunk, 4, 4)
        System.arraycopy(tiffPayload, 0, chunk, 8, tiffPayload.size)
        val crc = CRC32().apply {
            update(chunk, 4, 4 + tiffPayload.size)
        }
        writeInt32Be(chunk, 8 + tiffPayload.size, crc.value.toInt())
        return chunk
    }

    /**
     * Builds a complete JPEG `APP1` Exif segment (`0xFF 0xE1 + length + "Exif\0\0" + raw TIFF`).
     */
    fun buildJpegExifSegment(tiffPayload: ByteArray): ByteArray {
        val segmentPayloadLen = 2 + JPEG_EXIF_PREFIX.size + tiffPayload.size
        val segment = ByteArray(2 + segmentPayloadLen)
        segment[0] = JPEG_SOI_MARKER_FIRST.toByte()
        segment[1] = JPEG_APP1_SECOND.toByte()
        writeUInt16Be(segment, 2, segmentPayloadLen)
        System.arraycopy(JPEG_EXIF_PREFIX, 0, segment, 4, JPEG_EXIF_PREFIX.size)
        System.arraycopy(tiffPayload, 0, segment, 4 + JPEG_EXIF_PREFIX.size, tiffPayload.size)
        return segment
    }

    /**
     * Builds a complete WebP RIFF `EXIF` chunk (`"EXIF" + uint32LE(size) + raw TIFF`).
     */
    fun buildWebpExifChunk(tiffPayload: ByteArray): ByteArray {
        val pad = tiffPayload.size and 1
        val chunk = ByteArray(8 + tiffPayload.size + pad)
        System.arraycopy(FOURCC_EXIF_WEBP, 0, chunk, 0, 4)
        writeInt32Le(chunk, 4, tiffPayload.size)
        System.arraycopy(tiffPayload, 0, chunk, 8, tiffPayload.size)
        return chunk
    }

    /**
     * Injects EXIF capture timestamps into [buffer] in place when [format] matches a valid
     * PNG, JPEG, or WebP container that does not already carry an EXIF block.
     * Returns true if EXIF was injected (or was already present for PNG `FastPngWriter` output).
     */
    internal fun injectInPlace(
        format: ImageFormat,
        buffer: MutableEncodedBuffer,
        epochMs: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Boolean = when (format) {
        ImageFormat.PNG -> injectPngInPlace(buffer, epochMs, timeZone)
        ImageFormat.JPEG -> injectJpegInPlace(buffer, epochMs, timeZone)
        ImageFormat.WEBP -> injectWebpInPlace(buffer, epochMs, timeZone)
    }

    /**
     * Returns a copy of `bytes[0 until length]` with EXIF timestamps injected for [format].
     */
    fun inject(
        format: ImageFormat,
        bytes: ByteArray,
        length: Int = bytes.size,
        epochMs: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): ByteArray {
        val adapter = ByteArrayMutableBuffer(bytes, length)
        injectInPlace(format, adapter, epochMs, timeZone)
        return adapter.toExactByteArray()
    }

    private fun injectPngInPlace(buffer: MutableEncodedBuffer, epochMs: Long, timeZone: TimeZone): Boolean {
        val bytes = buffer.rawBuffer()
        val length = buffer.length()
        if (length < PNG_IHDR_END_OFFSET) return false
        if (!matchesBytes(bytes, 0, PNG_SIGNATURE)) return false
        if (readInt32Be(bytes, 8) != PNG_IHDR_PAYLOAD_LEN || !matchesBytes(bytes, 12, CHUNK_IHDR)) return false

        val insertOffset = findPngExifInsertOffset(bytes, length)
        if (insertOffset < 0) return true

        val chunk = buildPngExifChunk(buildTiffPayload(epochMs, timeZone))
        buffer.insertBytesAt(insertOffset, chunk)
        return true
    }

    /**
     * Scans pre-`IDAT` PNG chunks after `IHDR`. Returns `-1` if an `eXIf` chunk is already present
     * (e.g. written inline after `sRGB` by [FastPngWriter]), or the byte offset immediately before
     * `IDAT` where a new `eXIf` chunk should be inserted.
     */
    private fun findPngExifInsertOffset(bytes: ByteArray, length: Int): Int {
        var pos = PNG_IHDR_END_OFFSET
        while (pos + PNG_CHUNK_OVERHEAD <= length) {
            val chunkLen = readInt32Be(bytes, pos)
            val remaining = length - pos - PNG_CHUNK_OVERHEAD
            if (chunkLen < 0 || chunkLen > remaining) break
            if (matchesBytes(bytes, pos + 4, CHUNK_EXIF_PNG)) return -1
            if (matchesBytes(bytes, pos + 4, CHUNK_IDAT_PNG)) return pos
            pos += PNG_CHUNK_OVERHEAD + chunkLen
        }
        return PNG_IHDR_END_OFFSET
    }

    private fun injectJpegInPlace(buffer: MutableEncodedBuffer, epochMs: Long, timeZone: TimeZone): Boolean {
        val bytes = buffer.rawBuffer()
        val length = buffer.length()
        if (length < 2) return false
        if ((bytes[0].toInt() and BYTE_MASK) != JPEG_SOI_MARKER_FIRST) return false
        if ((bytes[1].toInt() and BYTE_MASK) != JPEG_SOI_MARKER_SECOND) return false

        val insertPos = findJpegInsertOffset(bytes, length)
        if (hasJpegExifAt(bytes, length, insertPos)) return true
        val segment = buildJpegExifSegment(buildTiffPayload(epochMs, timeZone))
        buffer.insertBytesAt(insertPos, segment)
        return true
    }

    private fun findJpegInsertOffset(bytes: ByteArray, length: Int): Int {
        var pos = 2
        while (pos + JPEG_SEGMENT_HEADER_BYTES <= length &&
            (bytes[pos].toInt() and BYTE_MASK) == JPEG_SOI_MARKER_FIRST &&
            (bytes[pos + 1].toInt() and BYTE_MASK) == JPEG_APP0_SECOND
        ) {
            val segLen = readUInt16Be(bytes, pos + 2)
            if (segLen < 2 || pos + 2 + segLen > length) break
            pos += 2 + segLen
        }
        return pos
    }

    private fun hasJpegExifAt(bytes: ByteArray, length: Int, offset: Int): Boolean {
        if (offset + JPEG_SEGMENT_HEADER_BYTES + JPEG_EXIF_PREFIX.size > length) return false
        return (bytes[offset].toInt() and BYTE_MASK) == JPEG_SOI_MARKER_FIRST &&
            (bytes[offset + 1].toInt() and BYTE_MASK) == JPEG_APP1_SECOND &&
            matchesBytes(bytes, offset + JPEG_SEGMENT_HEADER_BYTES, JPEG_EXIF_PREFIX)
    }

    private fun injectWebpInPlace(buffer: MutableEncodedBuffer, epochMs: Long, timeZone: TimeZone): Boolean {
        val bytes = buffer.rawBuffer()
        val length = buffer.length()
        if (length < WEBP_MIN_HEADER_BYTES) return false
        if (!matchesBytes(bytes, 0, FOURCC_RIFF) || !matchesBytes(bytes, 8, FOURCC_WEBP)) return false

        val upgraded = when {
            matchesBytes(bytes, WEBP_RIFF_HEADER_BYTES, FOURCC_VP8X) -> enableExistingVp8xExif(bytes, length)
            matchesBytes(bytes, WEBP_RIFF_HEADER_BYTES, FOURCC_VP8) -> upgradeSimpleVp8ToVp8x(buffer, bytes, length)
            matchesBytes(bytes, WEBP_RIFF_HEADER_BYTES, FOURCC_VP8L) -> upgradeSimpleVp8lToVp8x(buffer, bytes, length)
            else -> false
        }
        if (!upgraded) return false

        // RIFF chunks must start on even byte boundaries.
        if ((buffer.length() and 1) != 0) {
            buffer.appendZeroByte()
        }
        val exifChunk = buildWebpExifChunk(buildTiffPayload(epochMs, timeZone))
        buffer.appendBytes(exifChunk)
        writeInt32Le(buffer.rawBuffer(), 4, buffer.length() - 8)
        return true
    }

    private fun enableExistingVp8xExif(bytes: ByteArray, length: Int): Boolean {
        if (length < WEBP_VP8X_MIN_BYTES) return false
        if (readInt32Le(bytes, 16) != WEBP_VP8X_PAYLOAD_SIZE) return false
        val flags = bytes[20].toInt() and BYTE_MASK
        if ((flags and WEBP_VP8X_FLAG_EXIF) != 0) return false
        bytes[20] = (flags or WEBP_VP8X_FLAG_EXIF).toByte()
        return true
    }

    private fun upgradeSimpleVp8ToVp8x(buffer: MutableEncodedBuffer, bytes: ByteArray, length: Int): Boolean {
        if (length < WEBP_VP8_MIN_BYTES) return false
        if ((bytes[23].toInt() and BYTE_MASK) != VP8_START_CODE_0 ||
            (bytes[24].toInt() and BYTE_MASK) != VP8_START_CODE_1 ||
            (bytes[25].toInt() and BYTE_MASK) != VP8_START_CODE_2
        ) {
            return false
        }
        val width = readUInt16Le(bytes, 26) and DIM_14_BIT_MASK
        val height = readUInt16Le(bytes, 28) and DIM_14_BIT_MASK
        if (width !in 1..WEBP_MAX_CANVAS_DIM || height !in 1..WEBP_MAX_CANVAS_DIM) return false
        buffer.insertBytesAt(WEBP_RIFF_HEADER_BYTES, buildVp8xChunk(width, height, hasAlpha = false))
        return true
    }

    private fun upgradeSimpleVp8lToVp8x(buffer: MutableEncodedBuffer, bytes: ByteArray, length: Int): Boolean {
        if (length < WEBP_VP8L_MIN_BYTES) return false
        if ((bytes[20].toInt() and BYTE_MASK) != VP8L_SIGNATURE) return false
        val bits = readInt32Le(bytes, 21)
        val width = (bits and DIM_14_BIT_MASK) + 1
        val height = ((bits ushr 14) and DIM_14_BIT_MASK) + 1
        val hasAlpha = ((bits ushr 28) and 1) != 0
        if (width !in 1..WEBP_MAX_CANVAS_DIM || height !in 1..WEBP_MAX_CANVAS_DIM) return false
        buffer.insertBytesAt(WEBP_RIFF_HEADER_BYTES, buildVp8xChunk(width, height, hasAlpha = hasAlpha))
        return true
    }

    private fun buildVp8xChunk(width: Int, height: Int, hasAlpha: Boolean): ByteArray {
        val vp8x = ByteArray(WEBP_VP8X_CHUNK_BYTES)
        System.arraycopy(FOURCC_VP8X, 0, vp8x, 0, 4)
        writeInt32Le(vp8x, 4, WEBP_VP8X_PAYLOAD_SIZE)
        var flags = WEBP_VP8X_FLAG_EXIF
        if (hasAlpha) {
            flags = flags or WEBP_VP8X_FLAG_ALPHA
        }
        vp8x[8] = flags.toByte()
        writeUInt24Le(vp8x, 12, width - 1)
        writeUInt24Le(vp8x, 15, height - 1)
        return vp8x
    }

    private fun packThreeDigitAsciiInline(millis: Int): Int {
        val d0 = '0'.code + (millis / 100)
        val d1 = '0'.code + ((millis / 10) % 10)
        val d2 = '0'.code + (millis % 10)
        return (d0 shl 24) or (d1 shl 16) or (d2 shl 8)
    }

    private fun writeIfdEntry(buf: ByteArray, offset: Int, tag: Int, type: Int, count: Int, valueOrOffset: Int): Int {
        writeUInt16Be(buf, offset, tag)
        writeUInt16Be(buf, offset + 2, type)
        writeInt32Be(buf, offset + 4, count)
        writeInt32Be(buf, offset + 8, valueOrOffset)
        return offset + 12
    }

    private fun matchesBytes(buf: ByteArray, offset: Int, expected: ByteArray): Boolean {
        if (offset < 0 || offset + expected.size > buf.size) return false
        for (i in expected.indices) {
            if (buf[offset + i] != expected[i]) return false
        }
        return true
    }

    private fun readUInt16Be(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and BYTE_MASK) shl 8) or (buf[offset + 1].toInt() and BYTE_MASK)

    private fun readInt32Be(buf: ByteArray, offset: Int): Int = ((buf[offset].toInt() and BYTE_MASK) shl 24) or
        ((buf[offset + 1].toInt() and BYTE_MASK) shl 16) or
        ((buf[offset + 2].toInt() and BYTE_MASK) shl 8) or
        (buf[offset + 3].toInt() and BYTE_MASK)

    private fun readUInt16Le(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and BYTE_MASK) or ((buf[offset + 1].toInt() and BYTE_MASK) shl 8)

    private fun readInt32Le(buf: ByteArray, offset: Int): Int = (buf[offset].toInt() and BYTE_MASK) or
        ((buf[offset + 1].toInt() and BYTE_MASK) shl 8) or
        ((buf[offset + 2].toInt() and BYTE_MASK) shl 16) or
        ((buf[offset + 3].toInt() and BYTE_MASK) shl 24)

    private fun writeUInt16Be(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value ushr 8).toByte()
        buf[offset + 1] = value.toByte()
    }

    private fun writeInt32Be(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value ushr 24).toByte()
        buf[offset + 1] = (value ushr 16).toByte()
        buf[offset + 2] = (value ushr 8).toByte()
        buf[offset + 3] = value.toByte()
    }

    private fun writeUInt24Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = value.toByte()
        buf[offset + 1] = (value ushr 8).toByte()
        buf[offset + 2] = (value ushr 16).toByte()
    }

    private fun writeInt32Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = value.toByte()
        buf[offset + 1] = (value ushr 8).toByte()
        buf[offset + 2] = (value ushr 16).toByte()
        buf[offset + 3] = (value ushr 24).toByte()
    }

    private class ByteArrayMutableBuffer(source: ByteArray, initialLength: Int) : MutableEncodedBuffer {
        private var buf = source.copyOf(initialLength)
        private var len = initialLength

        override fun rawBuffer(): ByteArray = buf

        override fun length(): Int = len

        override fun insertBytesAt(offset: Int, data: ByteArray) {
            ensureCapacity(len + data.size)
            System.arraycopy(buf, offset, buf, offset + data.size, len - offset)
            System.arraycopy(data, 0, buf, offset, data.size)
            len += data.size
        }

        override fun appendBytes(data: ByteArray) {
            ensureCapacity(len + data.size)
            System.arraycopy(data, 0, buf, len, data.size)
            len += data.size
        }

        override fun appendZeroByte() {
            ensureCapacity(len + 1)
            buf[len++] = 0
        }

        fun toExactByteArray(): ByteArray = if (len == buf.size) buf else buf.copyOf(len)

        private fun ensureCapacity(required: Int) {
            if (buf.size >= required) return
            val grown = maxOf(required, buf.size + (buf.size ushr 1) + 256)
            buf = buf.copyOf(grown)
        }
    }
}
