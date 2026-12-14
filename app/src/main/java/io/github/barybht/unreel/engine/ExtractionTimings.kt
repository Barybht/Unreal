// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import io.github.barybht.unreel.BuildConfig
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.core.PerfLogStore
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Debug-only stage timer for profiling decode, convert, encode, lock wait, and disk/MediaStore write.
 * Completely no-op when [BuildConfig.DEBUG] is false.
 */
internal class ExtractionPerfRecorder(
    private val logger: Logger,
    private val passName: String,
    val enabled: Boolean = BuildConfig.DEBUG,
) {
    private val startNs = if (enabled) System.nanoTime() else 0L
    private val producerFrames = AtomicInteger(0)
    private val producerDecodeNs = AtomicLong(0L)
    private val channelSendWaitNs = AtomicLong(0L)
    private val workerFrames = AtomicInteger(0)
    private val channelRecvWaitNs = AtomicLong(0L)
    private val encodeTotalNs = AtomicLong(0L)
    private val saverWaitTotalNs = AtomicLong(0L)
    private val writeTotalNs = AtomicLong(0L)
    private val bytesTotal = AtomicLong(0L)

    fun nowNs(): Long = if (enabled) System.nanoTime() else 0L

    fun logStart(
        video: VideoInfo,
        options: ExtractOptions,
        plan: FramePlan,
        maxWidth: Int?,
        workers: Int,
        channelCapacity: Int,
    ) {
        if (!enabled) return
        val cores = Runtime.getRuntime().availableProcessors()
        val msg = String.format(
            Locale.US,
            "START pass=%s codec=%s raw=%dx%d rot=%d eff=%dx%d fps=%.2f durMs=%d frameCount=%s hdr=%b " +
                "mode=%s trim=%d..%dms fmt=%s q=%d scale=%d%% maxW=%s targets=%d idxLookup=%b " +
                "workers=%d chan=%d cores=%d",
            passName,
            video.codec,
            video.width,
            video.height,
            video.rotationDegrees,
            video.effectiveWidth,
            video.effectiveHeight,
            video.fps,
            video.durationMs,
            video.frameCount?.toString() ?: "null",
            video.isHdr,
            options.mode::class.java.simpleName,
            options.trimStartMs,
            options.trimEndMs,
            options.format.name,
            options.quality,
            options.scale.percent,
            maxWidth?.toString() ?: "full",
            plan.size,
            plan.useIndexLookup,
            workers,
            channelCapacity,
            cores,
        )
        PerfLogStore.log(logger, msg)
    }

    fun recordProducer(decodeAndEmitNs: Long, sendWaitNs: Long) {
        if (!enabled) return
        producerFrames.incrementAndGet()
        producerDecodeNs.addAndGet(decodeAndEmitNs)
        channelSendWaitNs.addAndGet(sendWaitNs)
    }

    fun recordWorker(
        frameIndex: Int,
        recvWaitNs: Long,
        encodeNs: Long,
        saverWaitNs: Long,
        writeNs: Long,
        writtenBytes: Long,
    ) {
        if (!enabled) return
        channelRecvWaitNs.addAndGet(recvWaitNs)
        val encTotal = encodeTotalNs.addAndGet(encodeNs)
        val waitTotal = saverWaitTotalNs.addAndGet(saverWaitNs)
        val wrTotal = writeTotalNs.addAndGet(writeNs)
        val bTotal = bytesTotal.addAndGet(writtenBytes)
        val count = workerFrames.incrementAndGet()

        if (shouldLogSample(count)) {
            val wallMs = (System.nanoTime() - startNs) / NANOS_PER_MS
            val pCount = producerFrames.get().coerceAtLeast(1)
            val msg = String.format(
                Locale.US,
                "FRAME pass=%s done=%d idx=%d wallMs=%.0f | " +
                    "cur(enc=%.1fms wait=%.1fms wr=%.1fms kb=%.0f) | " +
                    "avg(dec=%.1fms enc=%.1fms wait=%.1fms wr=%.1fms kb=%.0f)",
                passName,
                count,
                frameIndex,
                wallMs,
                encodeNs / NANOS_PER_MS,
                saverWaitNs / NANOS_PER_MS,
                writeNs / NANOS_PER_MS,
                writtenBytes / BYTES_PER_KB,
                (producerDecodeNs.get() / pCount) / NANOS_PER_MS,
                (encTotal / count) / NANOS_PER_MS,
                (waitTotal / count) / NANOS_PER_MS,
                (wrTotal / count) / NANOS_PER_MS,
                (bTotal.toDouble() / count) / BYTES_PER_KB,
            )
            PerfLogStore.log(logger, msg)
        }
    }

    fun logFinish(outcome: String, finishSessionNs: Long = 0L) {
        if (!enabled) return
        val wallNs = (System.nanoTime() - startNs).coerceAtLeast(1L)
        val wallMs = wallNs / NANOS_PER_MS
        val pCount = producerFrames.get()
        val wCount = workerFrames.get()
        val effFps = if (wallMs > 0.0) wCount * MS_PER_SEC / wallMs else 0.0
        val pDiv = pCount.coerceAtLeast(1)
        val wDiv = wCount.coerceAtLeast(1)

        val msg = String.format(
            Locale.US,
            "SUMMARY pass=%s outcome=%s frames=%d/%d wallMs=%.0f effFps=%.2f | " +
                "decodeTotalMs=%.0f(avg=%.1fms) sendWaitMs=%.0f recvWaitMs=%.0f | " +
                "encodeTotalMs=%.0f(avg=%.1fms) saverWaitTotalMs=%.0f(avg=%.1fms) " +
                "writeTotalMs=%.0f(avg=%.1fms) finishMs=%.0f | outMB=%.1f(avgKB=%.0f)",
            passName,
            outcome,
            wCount,
            pCount,
            wallMs,
            effFps,
            producerDecodeNs.get() / NANOS_PER_MS,
            (producerDecodeNs.get() / pDiv) / NANOS_PER_MS,
            channelSendWaitNs.get() / NANOS_PER_MS,
            channelRecvWaitNs.get() / NANOS_PER_MS,
            encodeTotalNs.get() / NANOS_PER_MS,
            (encodeTotalNs.get() / wDiv) / NANOS_PER_MS,
            saverWaitTotalNs.get() / NANOS_PER_MS,
            (saverWaitTotalNs.get() / wDiv) / NANOS_PER_MS,
            writeTotalNs.get() / NANOS_PER_MS,
            (writeTotalNs.get() / wDiv) / NANOS_PER_MS,
            finishSessionNs / NANOS_PER_MS,
            bytesTotal.get() / BYTES_PER_MB,
            (bytesTotal.get().toDouble() / wDiv) / BYTES_PER_KB,
        )
        PerfLogStore.log(logger, msg)
    }

    private fun shouldLogSample(count: Int): Boolean =
        count == 1 || count == SECOND_SAMPLE_FRAME || count % SAMPLE_INTERVAL_FRAMES == 0

    companion object {
        private const val NANOS_PER_MS = 1_000_000.0
        private const val MS_PER_SEC = 1_000.0
        private const val BYTES_PER_KB = 1024.0
        private const val BYTES_PER_MB = 1024.0 * 1024.0
        private const val SECOND_SAMPLE_FRAME = 10
        private const val SAMPLE_INTERVAL_FRAMES = 50
    }
}

/**
 * Debug-only [java.io.OutputStream] wrapper tracking bytes written and time spent in underlying writes.
 */
internal class TimedOutputStream(private val delegate: java.io.OutputStream) : java.io.OutputStream() {
    var writeNs: Long = 0L
        private set
    var bytesWritten: Long = 0L
        private set

    override fun write(b: Int) {
        val t0 = System.nanoTime()
        delegate.write(b)
        writeNs += System.nanoTime() - t0
        bytesWritten += 1L
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        val t0 = System.nanoTime()
        delegate.write(b, off, len)
        writeNs += System.nanoTime() - t0
        bytesWritten += len.toLong()
    }

    override fun flush() {
        val t0 = System.nanoTime()
        delegate.flush()
        writeNs += System.nanoTime() - t0
    }

    override fun close() {
        val t0 = System.nanoTime()
        delegate.close()
        writeNs += System.nanoTime() - t0
    }
}
