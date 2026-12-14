// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.encoding

/**
 * Registry resolving an [ImageFormat] to its concrete [ImageEncoder].
 */
class EncoderRegistry(encoders: List<ImageEncoder> = listOf(PngEncoder(), JpegEncoder(), WebpEncoder())) {
    private val byFormat: Map<ImageFormat, ImageEncoder> = encoders.associateBy { it.format }

    fun encoderFor(format: ImageFormat): ImageEncoder =
        requireNotNull(byFormat[format]) { "No encoder registered for format $format" }
}
