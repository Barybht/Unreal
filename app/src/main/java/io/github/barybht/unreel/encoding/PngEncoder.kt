// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import android.graphics.Bitmap
import java.io.OutputStream

/**
 * Lossless PNG encoder using [FastPngWriter] (24-bit RGB, `Deflater.BEST_SPEED`) for opaque
 * `ARGB_8888` video frames, falling back to Android's [Bitmap.CompressFormat.PNG] for bitmaps
 * that carry alpha or use other pixel configs.
 */
class PngEncoder : ImageEncoder {
    override val format: ImageFormat = ImageFormat.PNG
    override val usesQuality: Boolean = false

    override fun encode(bitmap: Bitmap, quality: Int, out: OutputStream): Boolean =
        encodeWithScratch(bitmap, out, scratch = null, captureTimeMs = null)

    override fun newSession(): EncoderSession = object : EncoderSession {
        private var scratch: FastPngScratch? = null

        override fun encode(bitmap: Bitmap, quality: Int, out: OutputStream): Boolean =
            encode(bitmap, quality, out, captureTimeMs = null)

        override fun encode(bitmap: Bitmap, quality: Int, out: OutputStream, captureTimeMs: Long?): Boolean {
            if (!isOpaqueArgb(bitmap)) {
                return bitmap.compress(Bitmap.CompressFormat.PNG, QualityMapper.MAX_QUALITY, out)
            }
            val activeScratch = scratch ?: FastPngScratch().also { scratch = it }
            return encodeWithScratch(bitmap, out, activeScratch, captureTimeMs)
        }

        override fun close() {
            scratch?.close()
            scratch = null
        }
    }

    private fun encodeWithScratch(
        bitmap: Bitmap,
        out: OutputStream,
        scratch: FastPngScratch?,
        captureTimeMs: Long?,
    ): Boolean {
        if (!isOpaqueArgb(bitmap)) {
            return bitmap.compress(Bitmap.CompressFormat.PNG, QualityMapper.MAX_QUALITY, out)
        }
        val width = bitmap.width
        val height = bitmap.height
        val exifPayload = captureTimeMs?.let { ExifTimestampInjector.buildTiffPayload(it) }
        FastPngWriter.writeRgb(
            width = width,
            height = height,
            out = out,
            scratch = scratch,
            exifTiffPayload = exifPayload,
        ) { dst, startY, rows ->
            bitmap.getPixels(dst, 0, width, 0, startY, width, rows)
        }
        return true
    }

    private fun isOpaqueArgb(bitmap: Bitmap): Boolean {
        if (bitmap.config != Bitmap.Config.ARGB_8888 || bitmap.hasAlpha()) return false
        return bitmap.width > 0 && bitmap.height > 0
    }
}
