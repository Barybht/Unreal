// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import android.graphics.Bitmap
import java.io.OutputStream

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
}
