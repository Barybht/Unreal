// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

import android.graphics.Bitmap
import android.os.Build
import java.io.OutputStream

/**
 * WebP encoder supporting WEBP_LOSSY and WEBP_LOSSLESS (at quality 100) on API 30+,
 * and falling back to legacy WEBP on API 29.
 */
class WebpEncoder(private val apiLevel: Int = Build.VERSION.SDK_INT) : ImageEncoder {
    override val format: ImageFormat = ImageFormat.WEBP
    override val usesQuality: Boolean = true

    override fun encode(bitmap: Bitmap, quality: Int, out: OutputStream): Boolean =
        when (val spec = QualityMapper.resolveEncodeSpec(ImageFormat.WEBP, quality, apiLevel)) {
            is EncodeSpec.WebpLossless ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, QualityMapper.MAX_QUALITY, out)
                } else {
                    compressLegacy(bitmap, QualityMapper.MAX_QUALITY, out)
                }

            is EncodeSpec.WebpLossy ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, spec.quality, out)
                } else {
                    compressLegacy(bitmap, spec.quality, out)
                }

            is EncodeSpec.WebpLegacyApi29 -> compressLegacy(bitmap, spec.quality, out)

            EncodeSpec.PngLossless, is EncodeSpec.Jpeg ->
                error("Unexpected encode spec $spec for WebP")
        }

    @Suppress("DEPRECATION")
    private fun compressLegacy(bitmap: Bitmap, quality: Int, out: OutputStream): Boolean =
        bitmap.compress(Bitmap.CompressFormat.WEBP, quality, out)
}
