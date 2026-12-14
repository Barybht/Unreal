// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import android.graphics.Bitmap
import java.io.OutputStream

/**
 * Worker-scoped encoding session that may reuse scratch buffers or native compressors across
 * frames. Callers must [close] the session when the worker completes.
 */
interface EncoderSession : AutoCloseable {
    fun encode(bitmap: Bitmap, quality: Int, out: OutputStream): Boolean

    /**
     * Encodes [bitmap] into [out] with an optional [captureTimeMs] epoch timestamp for inline EXIF
     * embedding when supported by the encoder. Defaults to delegating to [encode].
     */
    fun encode(bitmap: Bitmap, quality: Int, out: OutputStream, captureTimeMs: Long?): Boolean =
        encode(bitmap, quality, out)

    override fun close() = Unit
}

/**
 * Encodes an Android [Bitmap] into a specific image format.
 */
interface ImageEncoder {
    val format: ImageFormat
    val usesQuality: Boolean

    /**
     * Encodes [bitmap] into [out] using [quality] (1..100, ignored when [usesQuality] is false).
     * Returns true if compression succeeded.
     */
    fun encode(bitmap: Bitmap, quality: Int, out: OutputStream): Boolean

    /**
     * Opens a worker-scoped [EncoderSession] that can amortize scratch buffer and compressor setup
     * across multiple frames. Defaults to delegating directly to [encode].
     */
    fun newSession(): EncoderSession = object : EncoderSession {
        override fun encode(bitmap: Bitmap, quality: Int, out: OutputStream): Boolean =
            this@ImageEncoder.encode(bitmap, quality, out)
    }
}
