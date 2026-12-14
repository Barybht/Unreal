// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import android.graphics.Bitmap
import java.io.OutputStream

/**
 * Lossless PNG encoder using Android's built-in [Bitmap.CompressFormat.PNG].
 */
class PngEncoder : ImageEncoder {
    override val format: ImageFormat = ImageFormat.PNG
    override val usesQuality: Boolean = false

    override fun encode(bitmap: Bitmap, quality: Int, out: OutputStream): Boolean =
        bitmap.compress(Bitmap.CompressFormat.PNG, QualityMapper.MAX_QUALITY, out)
}
