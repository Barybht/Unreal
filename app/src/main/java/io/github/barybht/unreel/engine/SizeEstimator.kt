// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import kotlin.math.roundToLong

/**
 * Live storage and frame-count estimate shown on the Setup screen.
 */
data class SizeEstimate(
    val frameCount: Int,
    val estimatedBytes: Long?,
    val lowBytes: Long?,
    val highBytes: Long?,
    val freeStorageBytes: Long?,
    val exceedsStorageWarning: Boolean,
    val exceedsHugeCountWarning: Boolean,
)

/**
 * Pure estimator computing total output size ranges from a real encoded sample frame
 * and ETA from live extraction throughput.
 */
object SizeEstimator {
    const val HUGE_FRAME_COUNT_THRESHOLD = 5_000
    const val STORAGE_WARNING_RATIO = 0.80
    private const val RANGE_LOW_FACTOR = 0.85
    private const val RANGE_HIGH_FACTOR = 1.15

    fun estimate(sampleFrameBytes: Long?, frameCount: Int, freeStorageBytes: Long?): SizeEstimate {
        val safeCount = frameCount.coerceAtLeast(0)
        val exceedsCount = safeCount > HUGE_FRAME_COUNT_THRESHOLD

        if (sampleFrameBytes == null || sampleFrameBytes <= 0L || safeCount == 0) {
            return SizeEstimate(
                frameCount = safeCount,
                estimatedBytes = if (safeCount == 0) 0L else null,
                lowBytes = if (safeCount == 0) 0L else null,
                highBytes = if (safeCount == 0) 0L else null,
                freeStorageBytes = freeStorageBytes,
                exceedsStorageWarning = false,
                exceedsHugeCountWarning = exceedsCount,
            )
        }

        val total = safeMultiply(sampleFrameBytes, safeCount.toLong())
        val low = (total.toDouble() * RANGE_LOW_FACTOR).roundToLong().coerceAtLeast(1L)
        val high = (total.toDouble() * RANGE_HIGH_FACTOR).roundToLong().coerceAtLeast(low)
        val exceedsStorage = freeStorageBytes != null &&
            freeStorageBytes >= 0L &&
            high.toDouble() >= freeStorageBytes.toDouble() * STORAGE_WARNING_RATIO

        return SizeEstimate(
            frameCount = safeCount,
            estimatedBytes = total,
            lowBytes = low,
            highBytes = high,
            freeStorageBytes = freeStorageBytes,
            exceedsStorageWarning = exceedsStorage,
            exceedsHugeCountWarning = exceedsCount,
        )
    }

    /**
     * Estimates remaining milliseconds given [elapsedMs], completed [done] frames, and [total] frames.
     * Returns null before enough work has completed to yield a meaningful estimate.
     */
    fun estimateEtaMs(elapsedMs: Long, done: Int, total: Int): Long? {
        val hasProgressRemaining = total > 0 && done in 1 until total
        if (!hasProgressRemaining || elapsedMs <= 0L) return null
        val remaining = total - done
        val msPerFrame = elapsedMs.toDouble() / done.toDouble()
        return (msPerFrame * remaining.toDouble()).roundToLong().coerceAtLeast(0L)
    }

    private fun safeMultiply(a: Long, b: Long): Long {
        if (a <= 0L || b <= 0L) return 0L
        return if (a > Long.MAX_VALUE / b) Long.MAX_VALUE else a * b
    }
}
