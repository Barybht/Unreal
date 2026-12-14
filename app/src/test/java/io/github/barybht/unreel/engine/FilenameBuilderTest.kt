// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.settings.FilenamePattern
import org.junit.Assert.assertEquals
import org.junit.Test

class FilenameBuilderTest {
    @Test
    fun sanitizeBaseName_stripsExtensionAndUnsafeChars() {
        assertEquals("my_holiday_clip", FilenameBuilder.sanitizeBaseName("my/holiday:clip?.mp4"))
        assertEquals("video", FilenameBuilder.sanitizeBaseName("...///"))
        assertEquals("clip_2026", FilenameBuilder.sanitizeBaseName("  clip   2026.mkv "))
    }

    @Test
    fun buildFrameFilename_indexPattern_padsSixDigits() {
        val name = FilenameBuilder.buildFrameFilename(
            sanitizedBase = "sunset.mp4",
            frameNumberOneBased = 123,
            timeUs = 13_700_000L,
            pattern = FilenamePattern.INDEX,
            format = ImageFormat.PNG,
        )
        assertEquals("sunset_000123.png", name)
    }

    @Test
    fun buildFrameFilename_timestampPattern_formatsSubHourAndHour() {
        val shortClip = FilenameBuilder.buildFrameFilename(
            sanitizedBase = "sunset",
            frameNumberOneBased = 1,
            timeUs = 13_700_000L,
            pattern = FilenamePattern.TIMESTAMP,
            format = ImageFormat.JPEG,
        )
        assertEquals("sunset_00m13s700.jpg", shortClip)

        val longClip = FilenameBuilder.buildFrameFilename(
            sanitizedBase = "sunset",
            frameNumberOneBased = 1,
            timeUs = 3_723_450_000L,
            pattern = FilenamePattern.TIMESTAMP,
            format = ImageFormat.WEBP,
        )
        assertEquals("sunset_1h02m03s450.webp", longClip)
    }

    @Test
    fun resolveUniqueFolderName_appendsIncrementingSuffixesOnCollision() {
        val existing = setOf("sunset", "sunset-2")
        val resolved = FilenameBuilder.resolveUniqueFolderName("sunset.mp4") { it in existing }
        assertEquals("sunset-3", resolved)
    }
}
