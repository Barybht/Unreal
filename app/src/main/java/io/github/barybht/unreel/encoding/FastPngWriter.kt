// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Pure-Kotlin lossless 24-bit RGB PNG writer using [Deflater.BEST_SPEED] and fixed `Sub` row
 * filtering over bounded pixel strips.
 *
 * Avoids Android's slow default Skia/libpng level-6 RGBA compression (~420 ms/frame at 1080p)
 * with zero NDK binaries, zero extra dependencies, and bounded ~450 KB scratch memory per worker.
 */
internal object FastPngWriter {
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
    private val TYPE_IHDR = byteArrayOf(0x49, 0x48, 0x44, 0x52) // "IHDR"
    private val TYPE_IDAT = byteArrayOf(0x49, 0x44, 0x41, 0x54) // "IDAT"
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

    private const val BIT_DEPTH_8: Byte = 8
    private const val COLOR_TYPE_RGB: Byte = 2
    private const val COMPRESSION_DEFLATE: Byte = 0
    private const val FILTER_ADAPTIVE: Byte = 0
    private const val INTERLACE_NONE: Byte = 0
    private const val FILTER_SUB: Byte = 1

    private const val IHDR_LENGTH = 13
    private const val RGB_BYTES_PER_PIXEL = 3
    private const val MAX_STRIP_PIXELS = 65_536
    private const val IDAT_CHUNK_SIZE = 64 * 1024
    private const val BYTE_MASK = 0xFF

    /**
     * Writes a standard 24-bit RGB PNG for a [width] x [height] opaque image to [out].
     *
     * [readArgbStrip] must populate `dst[0 until width * rows]` with packed `0xAARRGGBB` pixels
     * starting at scanline [startY] (row stride = [width]). Alpha bits are ignored.
     */
    fun writeRgb(
        width: Int,
        height: Int,
        out: OutputStream,
        compressionLevel: Int = Deflater.BEST_SPEED,
        readArgbStrip: (dst: IntArray, startY: Int, rows: Int) -> Unit,
    ) {
        require(width > 0 && height > 0) { "PNG dimensions must be positive: ${width}x$height" }

        val crc = CRC32()
        val intBuf = ByteArray(4)

        out.write(PNG_SIGNATURE)
        writeIhdr(out, width, height, crc, intBuf)

        val maxStripRows = (MAX_STRIP_PIXELS / width).coerceIn(1, height)
        val rowStride = 1 + width * RGB_BYTES_PER_PIXEL
        val argbStrip = IntArray(width * maxStripRows)
        val filteredStrip = ByteArray(maxStripRows * rowStride)
        val idatBuffer = ByteArray(IDAT_CHUNK_SIZE)
        var idatPos = 0

        val deflater = Deflater(compressionLevel)
        try {
            var y = 0
            while (y < height) {
                val rows = minOf(maxStripRows, height - y)
                readArgbStrip(argbStrip, y, rows)
                val filteredBytes = filterSubRgb(argbStrip, width, rows, filteredStrip)
                deflater.setInput(filteredStrip, 0, filteredBytes)
                idatPos = drainDeflater(
                    deflater = deflater,
                    isDone = { deflater.needsInput() },
                    idatBuffer = idatBuffer,
                    idatPosStart = idatPos,
                    out = out,
                    crc = crc,
                    intBuf = intBuf,
                )
                y += rows
            }

            deflater.finish()
            idatPos = drainDeflater(
                deflater = deflater,
                isDone = { deflater.finished() },
                idatBuffer = idatBuffer,
                idatPosStart = idatPos,
                out = out,
                crc = crc,
                intBuf = intBuf,
            )
            if (idatPos > 0) {
                writeChunk(out, TYPE_IDAT, idatBuffer, idatPos, crc, intBuf)
            }
        } finally {
            deflater.end()
        }

        out.write(IEND_CHUNK)
    }

    private fun writeIhdr(out: OutputStream, width: Int, height: Int, crc: CRC32, intBuf: ByteArray) {
        val ihdr = ByteArray(IHDR_LENGTH)
        writeIntBe(ihdr, 0, width)
        writeIntBe(ihdr, 4, height)
        ihdr[8] = BIT_DEPTH_8
        ihdr[9] = COLOR_TYPE_RGB
        ihdr[10] = COMPRESSION_DEFLATE
        ihdr[11] = FILTER_ADAPTIVE
        ihdr[12] = INTERLACE_NONE
        writeChunk(out, TYPE_IHDR, ihdr, IHDR_LENGTH, crc, intBuf)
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
        deflater: Deflater,
        isDone: () -> Boolean,
        idatBuffer: ByteArray,
        idatPosStart: Int,
        out: OutputStream,
        crc: CRC32,
        intBuf: ByteArray,
    ): Int {
        var idatPos = idatPosStart
        var keepDraining = true
        while (keepDraining && !isDone()) {
            val remaining = idatBuffer.size - idatPos
            val produced = deflater.deflate(idatBuffer, idatPos, remaining)
            if (produced > 0) {
                idatPos += produced
                if (idatPos == idatBuffer.size) {
                    writeChunk(out, TYPE_IDAT, idatBuffer, idatPos, crc, intBuf)
                    idatPos = 0
                }
            } else {
                keepDraining = false
            }
        }
        return idatPos
    }

    private fun writeChunk(
        out: OutputStream,
        type: ByteArray,
        data: ByteArray,
        length: Int,
        crc: CRC32,
        intBuf: ByteArray,
    ) {
        writeIntBe(intBuf, 0, length)
        out.write(intBuf, 0, 4)
        out.write(type, 0, 4)
        if (length > 0) {
            out.write(data, 0, length)
        }
        crc.reset()
        crc.update(type, 0, 4)
        if (length > 0) {
            crc.update(data, 0, length)
        }
        writeIntBe(intBuf, 0, crc.value.toInt())
        out.write(intBuf, 0, 4)
    }

    private fun writeIntBe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value ushr 24).toByte()
        buf[offset + 1] = (value ushr 16).toByte()
        buf[offset + 2] = (value ushr 8).toByte()
        buf[offset + 3] = value.toByte()
    }
}
