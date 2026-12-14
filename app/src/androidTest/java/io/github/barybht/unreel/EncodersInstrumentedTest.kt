// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.barybht.unreel.encoding.EncoderRegistry
import io.github.barybht.unreel.encoding.ImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class EncodersInstrumentedTest {
    @Test
    fun allEncodersProduceValidDecodableImages() {
        val registry = EncoderRegistry()
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(255, 107, 53))
            setHasAlpha(false)
        }
        try {
            val cases = listOf(
                ImageFormat.PNG to 100,
                ImageFormat.JPEG to 70,
                ImageFormat.JPEG to 85,
                ImageFormat.JPEG to 100,
                ImageFormat.WEBP to 70,
                ImageFormat.WEBP to 80,
                ImageFormat.WEBP to 100,
            )
            cases.forEach { (format, quality) ->
                val out = ByteArrayOutputStream()
                val encoded = registry.encoderFor(format).encode(bitmap, quality, out)
                assertTrue("Encoding failed for $format q=$quality", encoded)
                val bytes = out.toByteArray()
                assertTrue("Empty output for $format q=$quality", bytes.isNotEmpty())
                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                assertNotNull("Decoded bitmap was null for $format q=$quality", decoded)
                assertEquals(64, decoded.width)
                assertEquals(48, decoded.height)
                if (format == ImageFormat.PNG) {
                    assertEquals(Color.rgb(255, 107, 53), decoded.getPixel(10, 10))
                }
                decoded.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun pngEncoderPreservesAlphaViaBitmapCompressFallback() {
        val pngEncoder = EncoderRegistry().encoderFor(ImageFormat.PNG)
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(true)
            eraseColor(Color.argb(128, 40, 120, 200))
        }
        try {
            val out = ByteArrayOutputStream()
            assertTrue(pngEncoder.encode(bitmap, 100, out))
            val bytes = out.toByteArray()
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            assertNotNull(decoded)
            assertEquals(128, Color.alpha(decoded.getPixel(4, 4)))
            decoded.recycle()
        } finally {
            bitmap.recycle()
        }
    }
}
