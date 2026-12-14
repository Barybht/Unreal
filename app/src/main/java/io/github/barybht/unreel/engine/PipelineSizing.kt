// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

/**
 * Computed worker count, bounded channel capacity, and bitmap pool size for an extraction run.
 */
data class PipelineConfig(
    val workers: Int,
    val channelCapacity: Int,
    val bitmapPoolSize: Int,
    val frameBytes: Long,
    val budgetBytes: Long,
)

/**
 * Pure memory- and resolution-aware pipeline sizer so worker count and channel capacity scale
 * with actual output frame size (`width * height * 4`) and device heap budget instead of fixed
 * constants. Keeps low-RAM devices and 4K videos safe from OOM/LMK kills while scaling up
 * concurrency for 1080p, scaled outputs, and 512px thumbnails.
 */
object PipelineSizing {
    private const val BYTES_PER_ARGB_PIXEL = 4L
    private const val MIN_BUDGET_BYTES = 32L * 1024L * 1024L
    private const val MAX_BUDGET_BYTES = 96L * 1024L * 1024L
    private const val HEAP_BUDGET_DIVISOR = 4L
    private const val MAX_CPU_WORKERS = 6
    private const val MIN_BITMAP_SLOTS = 3
    private const val MIN_PIPELINE_SLOTS = 2
    private const val WORKER_SHARE_NUMERATOR = 6
    private const val WORKER_SHARE_ROUNDING = 5
    private const val WORKER_SHARE_DENOMINATOR = 10

    fun calculate(
        outputWidth: Int,
        outputHeight: Int,
        cpuCores: Int = Runtime.getRuntime().availableProcessors(),
        maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
    ): PipelineConfig {
        val safeW = outputWidth.coerceAtLeast(1).toLong()
        val safeH = outputHeight.coerceAtLeast(1).toLong()
        val frameBytes = safeW * safeH * BYTES_PER_ARGB_PIXEL
        val budgetBytes = (maxHeapBytes / HEAP_BUDGET_DIVISOR).coerceIn(MIN_BUDGET_BYTES, MAX_BUDGET_BYTES)

        // Reserve 1 frame for the GL readPixels direct ByteBuffer, leaving the rest for Bitmap slots.
        val bitmapSlots = ((budgetBytes - frameBytes).coerceAtLeast(0L) / frameBytes)
            .toInt()
            .coerceAtLeast(MIN_BITMAP_SLOTS)

        // Reserve 1 Bitmap slot for the frame currently being produced by the decoder.
        val pipelineSlots = (bitmapSlots - 1).coerceAtLeast(MIN_PIPELINE_SLOTS)
        val maxCpuWorkers = (cpuCores - 1).coerceIn(1, MAX_CPU_WORKERS)
        val workerUpperBound = minOf(maxCpuWorkers, pipelineSlots - 1).coerceAtLeast(1)
        val targetWorkers = (pipelineSlots * WORKER_SHARE_NUMERATOR + WORKER_SHARE_ROUNDING) /
            WORKER_SHARE_DENOMINATOR
        val workers = targetWorkers.coerceIn(1, workerUpperBound)
        val maxChannel = maxOf(workers, MIN_PIPELINE_SLOTS)
        val channelCapacity = (pipelineSlots - workers).coerceIn(1, maxChannel)
        val poolSize = (workers + channelCapacity + 1).coerceAtLeast(MIN_BITMAP_SLOTS)

        return PipelineConfig(
            workers = workers,
            channelCapacity = channelCapacity,
            bitmapPoolSize = poolSize,
            frameBytes = frameBytes,
            budgetBytes = budgetBytes,
        )
    }
}
