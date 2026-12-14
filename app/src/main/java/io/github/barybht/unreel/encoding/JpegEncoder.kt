// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import android.graphics.Bitmap
import java.io.OutputStream

/**
 * Lossy JPEG encoder using Android's built-in [Bitmap.CompressFormat.JPEG].
 */
class JpegEncoder : ImageEncoder {
    override val format: ImageFormat = ImageFormat.JPEG
    override val usesQuality: Boolean = true

    override fun encode(bitmap: Bitmap, quality: Int, out: OutputStream): Boolean {
        val clamped = QualityMapper.clampQuality(quality)
        return bitmap.compress(Bitmap.CompressFormat.JPEG, clamped, out)
    }
}
