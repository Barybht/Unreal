// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.settings.FilenamePattern
import java.util.Locale

/**
 * Pure filename and folder sanitizer and builder for exported frames.
 */
object FilenameBuilder {
    private const val FALLBACK_NAME = "video"
    private const val MAX_BASE_LENGTH = 64
    private const val INDEX_PAD_DIGITS = 6
    private const val MICROS_PER_MILLI = 1_000L
    private const val MILLIS_PER_SECOND = 1_000L
    private const val SECONDS_PER_MINUTE = 60L
    private const val MINUTES_PER_HOUR = 60L
    private val INVALID_CHARS_REGEX = Regex("""[^A-Za-z0-9._\- ]+""")
    private val MULTI_UNDERSCORE_REGEX = Regex("""_+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    /**
     * Strips any file extension and sanitizes [rawDisplayName] into a safe output folder / file prefix.
     */
    fun sanitizeBaseName(rawDisplayName: String): String {
        val trimmed = rawDisplayName.trim()
        val lastDot = trimmed.lastIndexOf('.')
        val withoutExt = if (lastDot > 0) trimmed.substring(0, lastDot) else trimmed
        val cleaned = withoutExt
            .replace(INVALID_CHARS_REGEX, "_")
            .replace(WHITESPACE_REGEX, "_")
            .replace(MULTI_UNDERSCORE_REGEX, "_")
            .trim('.', '_', '-', ' ')
            .take(MAX_BASE_LENGTH)
            .trim('.', '_', '-', ' ')
        return cleaned.ifEmpty { FALLBACK_NAME }
    }

    /**
     * Builds an individual frame filename using either `{video}_{000001}.{ext}` or `{video}_00m13s700.{ext}`.
     */
    fun buildFrameFilename(
        sanitizedBase: String,
        frameNumberOneBased: Int,
        timeUs: Long,
        pattern: FilenamePattern,
        format: ImageFormat,
    ): String {
        val safeBase = sanitizeBaseName(sanitizedBase)
        val safeNumber = frameNumberOneBased.coerceAtLeast(1)
        val suffix = when (pattern) {
            FilenamePattern.INDEX ->
                String.format(Locale.US, "%0${INDEX_PAD_DIGITS}d", safeNumber)

            FilenamePattern.TIMESTAMP -> formatTimestampToken(timeUs)
        }
        return "${safeBase}_$suffix.${format.extension}"
    }

    /**
     * Resolves folder name collisions by appending `-2`, `-3`, ... until unused.
     */
    fun resolveUniqueFolderName(baseFolder: String, exists: (String) -> Boolean): String {
        val safeBase = sanitizeBaseName(baseFolder)
        if (!exists(safeBase)) return safeBase
        var suffix = 2
        while (exists("$safeBase-$suffix")) {
            suffix++
        }
        return "$safeBase-$suffix"
    }

    fun buildZipFilename(sanitizedBase: String): String = "${sanitizeBaseName(sanitizedBase)}_frames.zip"

    private fun formatTimestampToken(timeUs: Long): String {
        val safeUs = timeUs.coerceAtLeast(0L)
        val totalMs = safeUs / MICROS_PER_MILLI
        val millis = totalMs % MILLIS_PER_SECOND
        val totalSeconds = totalMs / MILLIS_PER_SECOND
        val seconds = totalSeconds % SECONDS_PER_MINUTE
        val totalMinutes = totalSeconds / SECONDS_PER_MINUTE
        val minutes = totalMinutes % MINUTES_PER_HOUR
        val hours = totalMinutes / MINUTES_PER_HOUR
        return if (hours > 0L) {
            String.format(Locale.US, "%dh%02dm%02ds%03d", hours, minutes, seconds, millis)
        } else {
            String.format(Locale.US, "%02dm%02ds%03d", minutes, seconds, millis)
        }
    }
}
