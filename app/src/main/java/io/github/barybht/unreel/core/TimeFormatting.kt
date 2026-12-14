// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.core

import java.text.NumberFormat
import java.util.Locale

/**
 * Pure, locale-aware formatting helpers for durations, frame timestamps, and numbers.
 * Reuses thread-local [NumberFormat] instances to avoid per-item formatter allocations during scrolling.
 */
object TimeFormatting {
    private const val MICROS_PER_MILLI = 1_000L
    private const val MILLIS_PER_SECOND = 1_000L
    private const val SECONDS_PER_MINUTE = 60L
    private const val MINUTES_PER_HOUR = 60L
    private const val TENTHS_DIVISOR = 100L
    private const val DECIMALS_PER_SECOND = 10L
    private const val TWO_DIGITS = 2

    private class CachedFormat(var locale: Locale, var format: NumberFormat)

    private class CachedDecimalFormat(var locale: Locale, var fractionDigits: Int, var format: NumberFormat)

    private val integerFormatCache = ThreadLocal<CachedFormat>()
    private val decimalFormatCache = ThreadLocal<CachedDecimalFormat>()

    fun formatNumber(value: Int, locale: Locale = Locale.getDefault()): String {
        val cached = integerFormatCache.get()
        val formatter = if (cached != null && cached.locale == locale) {
            cached.format
        } else {
            NumberFormat.getIntegerInstance(locale).also { created ->
                integerFormatCache.set(CachedFormat(locale, created))
            }
        }
        return formatter.format(value)
    }

    fun formatDecimal(value: Double, fractionDigits: Int = 1, locale: Locale = Locale.getDefault()): String {
        val cached = decimalFormatCache.get()
        val formatter = if (cached != null && cached.locale == locale && cached.fractionDigits == fractionDigits) {
            cached.format
        } else {
            NumberFormat.getNumberInstance(locale).apply {
                minimumFractionDigits = 0
                maximumFractionDigits = fractionDigits
            }.also { created ->
                decimalFormatCache.set(CachedDecimalFormat(locale, fractionDigits, created))
            }
        }
        return formatter.format(value)
    }

    /**
     * Formats a microsecond timestamp as `MM:SS.d` (or `H:MM:SS.d` when >= 1 hour).
     */
    fun formatTimestampUs(timeUs: Long, locale: Locale = Locale.getDefault()): String {
        val safeUs = timeUs.coerceAtLeast(0L)
        val totalMs = safeUs / MICROS_PER_MILLI
        val totalSeconds = totalMs / MILLIS_PER_SECOND
        val tenths = (totalMs % MILLIS_PER_SECOND) / TENTHS_DIVISOR
        val seconds = totalSeconds % SECONDS_PER_MINUTE
        val totalMinutes = totalSeconds / SECONDS_PER_MINUTE
        val minutes = totalMinutes % MINUTES_PER_HOUR
        val hours = totalMinutes / MINUTES_PER_HOUR

        return if (hours > 0L) {
            String.format(
                locale,
                "%d:%02d:%02d.%d",
                hours,
                minutes,
                seconds,
                tenths.coerceIn(0L, DECIMALS_PER_SECOND - 1),
            )
        } else {
            String.format(
                locale,
                "%02d:%02d.%d",
                minutes,
                seconds,
                tenths.coerceIn(0L, DECIMALS_PER_SECOND - 1),
            )
        }
    }

    /**
     * Formats a millisecond elapsed/ETA duration as `MM:SS` or `H:MM:SS`.
     */
    fun formatDurationMs(durationMs: Long, locale: Locale = Locale.getDefault()): String {
        val totalSeconds = (durationMs.coerceAtLeast(0L) / MILLIS_PER_SECOND)
        val seconds = totalSeconds % SECONDS_PER_MINUTE
        val totalMinutes = totalSeconds / SECONDS_PER_MINUTE
        val minutes = totalMinutes % MINUTES_PER_HOUR
        val hours = totalMinutes / MINUTES_PER_HOUR
        return if (hours > 0L) {
            String.format(locale, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(locale, "%0${TWO_DIGITS}d:%0${TWO_DIGITS}d", minutes, seconds)
        }
    }
}
