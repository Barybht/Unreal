// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Reusable per-worker scratch state for [FastPngWriter], avoiding per-frame array allocations
 * and native zlib init/free churn across multi-thousand-frame exports.
 */
internal class FastPngScratch(compressionLevel: Int = Deflater.BEST_SPEED) : AutoCloseable {
    val deflater = Deflater(compressionLevel)
    val crc = CRC32()
    val headerPacket = ByteArray(FastPngWriter.HEADER_PACKET_BYTES).apply {
        System.arraycopy(FastPngWriter.PNG_SIGNATURE, 0, this, 0, FastPngWriter.PNG_SIGNATURE.size)
        val ihdrStart = FastPngWriter.PNG_SIGNATURE.size
        FastPngWriter.writeIntBe(this, ihdrStart, FastPngWriter.IHDR_LENGTH)
        System.arraycopy(FastPngWriter.TYPE_IHDR, 0, this, ihdrStart + 4, 4)
        this[ihdrStart + 16] = FastPngWriter.BIT_DEPTH_8
        this[ihdrStart + 17] = FastPngWriter.COLOR_TYPE_RGB
        this[ihdrStart + 18] = FastPngWriter.COMPRESSION_DEFLATE
        this[ihdrStart + 19] = FastPngWriter.FILTER_ADAPTIVE
        this[ihdrStart + 20] = FastPngWriter.INTERLACE_NONE
        System.arraycopy(
            FastPngWriter.SRGB_CHUNK,
            0,
            this,
            FastPngWriter.SIGNATURE_AND_IHDR_BYTES,
            FastPngWriter.SRGB_CHUNK.size,
        )
    }
    val idatPacket = ByteArray(FastPngWriter.IDAT_PACKET_CAPACITY).apply {
        System.arraycopy(FastPngWriter.TYPE_IDAT, 0, this, 4, 4)
    }

    private var currentLevel = compressionLevel
    private var currentStrategy = Deflater.DEFAULT_STRATEGY

    var argbStrip = IntArray(0)
        private set
    var filteredStrip = ByteArray(0)
        private set

    fun ensureStripBuffers(pixelCount: Int, filteredByteCount: Int) {
        if (argbStrip.size < pixelCount) {
            argbStrip = IntArray(pixelCount)
        }
        if (filteredStrip.size < filteredByteCount) {
            filteredStrip = ByteArray(filteredByteCount)
        }
    }

    fun prepareDeflater(level: Int, strategy: Int) {
        deflater.reset()
        if (level != currentLevel) {
            deflater.setLevel(level)
            currentLevel = level
        }
        if (strategy != currentStrategy) {
            deflater.setStrategy(strategy)
            currentStrategy = strategy
        }
    }

    override fun close() {
        deflater.end()
    }
}

/**
 * Pure-Kotlin lossless 24-bit RGB PNG writer using [Deflater.BEST_SPEED] and fixed `Sub` row
 * filtering over bounded pixel strips.
 *
 * Inspects strip 0's residual zero density to pick [Deflater.HUFFMAN_ONLY] for natural/noisy
 * video frames (faster and smaller than level-1 LZ77) and [Deflater.DEFAULT_STRATEGY] for flat
 * UI or screen-recording frames where long zero runs compress tightly.
 */
internal object FastPngWriter {
    val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
    )
    val TYPE_IHDR = byteArrayOf(0x49, 0x48, 0x44, 0x52) // "IHDR"
    val TYPE_IDAT = byteArrayOf(0x49, 0x44, 0x41, 0x54) // "IDAT"

    /** Standard 13-byte PNG `sRGB` chunk (Perceptual rendering intent = 0, CRC = 0xAECE1CE9). */
    val SRGB_CHUNK = byteArrayOf(
        0x00,
        0x00,
        0x00,
        0x01,
        0x73,
        0x52,
        0x47,
        0x42,
        0x00,
        0xAE.toByte(),
        0xCE.toByte(),
        0x1C,
        0xE9.toByte(),
    )
    private val IEND_CHUNK = byteArrayOf(
        0x00,
        0x00,
        0x00,
        0x00,
        0x49,
        0x45,
        0x4E,
        0x44,
        0xAE.toByte(),
        0x42,
        0x60,
        0x82.toByte(),
    )

    const val BIT_DEPTH_8: Byte = 8
    const val COLOR_TYPE_RGB: Byte = 2
    const val COMPRESSION_DEFLATE: Byte = 0
    const val FILTER_ADAPTIVE: Byte = 0
    const val INTERLACE_NONE: Byte = 0
    private const val FILTER_SUB: Byte = 1

    const val IHDR_LENGTH = 13
    private const val CHUNK_HEADER_BYTES = 8
    private const val CHUNK_CRC_BYTES = 4
    private const val CHUNK_OVERHEAD_BYTES = CHUNK_HEADER_BYTES + CHUNK_CRC_BYTES
    const val SIGNATURE_AND_IHDR_BYTES = 8 + CHUNK_OVERHEAD_BYTES + IHDR_LENGTH
    const val HEADER_PACKET_BYTES = SIGNATURE_AND_IHDR_BYTES + 13
    private const val RGB_BYTES_PER_PIXEL = 3
    private const val MAX_STRIP_PIXELS = 65_536
    private const val IDAT_PAYLOAD_SIZE = 128 * 1024
    const val IDAT_PACKET_CAPACITY = CHUNK_HEADER_BYTES + IDAT_PAYLOAD_SIZE + CHUNK_CRC_BYTES
    private const val BYTE_MASK = 0xFF
    private const val FLAT_ZERO_PERCENT_THRESHOLD = 35
    private const val PERCENT_SCALE = 100L
    private const val MAX_CONSECUTIVE_EMPTY_DEFLATES = 2

    /**
     * Writes a standard 24-bit RGB PNG for a [width] x [height] opaque image to [out].
     *
     * [readArgbStrip] must populate `dst[0 until width * rows]` with packed `0xAARRGGBB` pixels
     * starting at scanline [startY] (row stride = [width]). Alpha bits are ignored.
     * Pass a worker-scoped [scratch] instance to reuse buffers and the native [Deflater].
     */
    fun writeRgb(
        width: Int,
        height: Int,
        out: OutputStream,
        compressionLevel: Int = Deflater.BEST_SPEED,
        scratch: FastPngScratch? = null,
        strategyOverride: Int? = null,
        exifTiffPayload: ByteArray? = null,
        readArgbStrip: (dst: IntArray, startY: Int, rows: Int) -> Unit,
    ) {
        require(width > 0 && height > 0) { "PNG dimensions must be positive: ${width}x$height" }
        if (scratch != null) {
            writeRgbWithScratch(
                width,
                height,
                out,
                compressionLevel,
                scratch,
                strategyOverride,
                exifTiffPayload,
                readArgbStrip,
            )
        } else {
            FastPngScratch(compressionLevel).use { owned ->
                writeRgbWithScratch(
                    width,
                    height,
                    out,
                    compressionLevel,
                    owned,
                    strategyOverride,
                    exifTiffPayload,
                    readArgbStrip,
                )
            }
        }
    }

    internal fun chooseDeflaterStrategy(filteredStrip: ByteArray, length: Int): Int {
        if (length <= 0) return Deflater.DEFAULT_STRATEGY
        var zeroBytes = 0L
        for (i in 0 until length) {
            if (filteredStrip[i].toInt() == 0) {
                zeroBytes++
            }
        }
        return if (zeroBytes * PERCENT_SCALE >= length.toLong() * FLAT_ZERO_PERCENT_THRESHOLD) {
            Deflater.DEFAULT_STRATEGY
        } else {
            Deflater.HUFFMAN_ONLY
        }
    }

    private fun writeRgbWithScratch(
        width: Int,
        height: Int,
        out: OutputStream,
        compressionLevel: Int,
        scratch: FastPngScratch,
        strategyOverride: Int?,
        exifTiffPayload: ByteArray?,
        readArgbStrip: (dst: IntArray, startY: Int, rows: Int) -> Unit,
    ) {
        writeSignatureAndIhdr(out, width, height, scratch)
        if (exifTiffPayload != null && exifTiffPayload.isNotEmpty()) {
            out.write(ExifTimestampInjector.buildPngExifChunk(exifTiffPayload))
        }

        val maxStripRows = (MAX_STRIP_PIXELS / width).coerceIn(1, height)
        val rowStride = 1 + width * RGB_BYTES_PER_PIXEL
        scratch.ensureStripBuffers(width * maxStripRows, maxStripRows * rowStride)
        val argbStrip = scratch.argbStrip
        val filteredStrip = scratch.filteredStrip
        var idatPos = 0

        var y = 0
        while (y < height) {
            val rows = minOf(maxStripRows, height - y)
            readArgbStrip(argbStrip, y, rows)
            val filteredBytes = filterSubRgb(argbStrip, width, rows, filteredStrip)
            if (y == 0) {
                val strategy = strategyOverride ?: chooseDeflaterStrategy(filteredStrip, filteredBytes)
                scratch.prepareDeflater(compressionLevel, strategy)
            }
            scratch.deflater.setInput(filteredStrip, 0, filteredBytes)
            idatPos = drainDeflater(
                scratch = scratch,
                isDone = { scratch.deflater.needsInput() },
                idatPosStart = idatPos,
                out = out,
            )
            y += rows
        }

        scratch.deflater.finish()
        idatPos = drainDeflater(
            scratch = scratch,
            isDone = { scratch.deflater.finished() },
            idatPosStart = idatPos,
            out = out,
        )
        if (idatPos > 0) {
            flushIdatPacket(out, scratch, idatPos)
        }

        out.write(IEND_CHUNK)
    }

    private fun writeSignatureAndIhdr(out: OutputStream, width: Int, height: Int, scratch: FastPngScratch) {
        val packet = scratch.headerPacket
        val ihdrStart = PNG_SIGNATURE.size
        writeIntBe(packet, ihdrStart + CHUNK_HEADER_BYTES, width)
        writeIntBe(packet, ihdrStart + CHUNK_HEADER_BYTES + 4, height)
        scratch.crc.reset()
        scratch.crc.update(packet, ihdrStart + 4, 4 + IHDR_LENGTH)
        writeIntBe(packet, ihdrStart + CHUNK_HEADER_BYTES + IHDR_LENGTH, scratch.crc.value.toInt())
        out.write(packet, 0, HEADER_PACKET_BYTES)
    }

    private fun filterSubRgb(argb: IntArray, width: Int, rows: Int, out: ByteArray): Int {
        var srcIdx = 0
        var dstIdx = 0
        for (row in 0 until rows) {
            out[dstIdx++] = FILTER_SUB
            var prevR = 0
            var prevG = 0
            var prevB = 0
            for (x in 0 until width) {
                val pixel = argb[srcIdx++]
                val r = (pixel ushr 16) and BYTE_MASK
                val g = (pixel ushr 8) and BYTE_MASK
                val b = pixel and BYTE_MASK
                out[dstIdx++] = (r - prevR).toByte()
                out[dstIdx++] = (g - prevG).toByte()
                out[dstIdx++] = (b - prevB).toByte()
                prevR = r
                prevG = g
                prevB = b
            }
        }
        return dstIdx
    }

    private fun drainDeflater(
        scratch: FastPngScratch,
        isDone: () -> Boolean,
        idatPosStart: Int,
        out: OutputStream,
    ): Int {
        val deflater = scratch.deflater
        val packet = scratch.idatPacket
        var idatPos = idatPosStart
        var consecutiveEmpty = 0
        while (!isDone() && consecutiveEmpty < MAX_CONSECUTIVE_EMPTY_DEFLATES) {
            val remaining = IDAT_PAYLOAD_SIZE - idatPos
            val produced = deflater.deflate(packet, CHUNK_HEADER_BYTES + idatPos, remaining)
            if (produced > 0) {
                consecutiveEmpty = 0
                idatPos += produced
                if (idatPos == IDAT_PAYLOAD_SIZE) {
                    flushIdatPacket(out, scratch, idatPos)
                    idatPos = 0
                }
            } else {
                // Deflater.setStrategy() can return 0 bytes once while applying deflateParams().
                consecutiveEmpty++
            }
        }
        return idatPos
    }

    private fun flushIdatPacket(out: OutputStream, scratch: FastPngScratch, payloadLength: Int) {
        val packet = scratch.idatPacket
        writeIntBe(packet, 0, payloadLength)
        scratch.crc.reset()
        scratch.crc.update(packet, 4, 4 + payloadLength)
        writeIntBe(packet, CHUNK_HEADER_BYTES + payloadLength, scratch.crc.value.toInt())
        out.write(packet, 0, CHUNK_OVERHEAD_BYTES + payloadLength)
    }

    internal fun writeIntBe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value ushr 24).toByte()
        buf[offset + 1] = (value ushr 16).toByte()
        buf[offset + 2] = (value ushr 8).toByte()
        buf[offset + 3] = value.toByte()
    }
}
