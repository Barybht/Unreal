// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.content.Context
import android.graphics.Bitmap
import io.github.barybht.unreel.BuildConfig
import io.github.barybht.unreel.core.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sequential [FrameSource] powered by [MediaCodecVideoDecoder] + [EglFrameRenderer].
 *
 * Runs the codec + EGL context on a dedicated single-thread dispatcher so EGL context affinity
 * is strictly preserved across coroutine suspension points, uses rendezvous backpressure so
 * only the downstream pipeline's bounded channel holds frames, and releases all codec/EGL/extractor
 * resources in `finally` on completion, error, or cancellation.
 */
class MediaCodecFrameSource(private val context: Context, private val uriString: String, private val logger: Logger) :
    FrameSource {
    private val decoder = MediaCodecVideoDecoder(context, logger)

    override fun frames(plan: FramePlan, maxWidth: Int?): Flow<Frame> = channelFlow {
        if (plan.targets.isEmpty()) return@channelFlow
        val threadId = THREAD_COUNTER.incrementAndGet()
        val glExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "UnreelMediaCodec-$threadId")
        }
        val glDispatcher = glExecutor.asCoroutineDispatcher()
        try {
            withContext(glDispatcher) {
                decodeAndSendFrames(plan, maxWidth) { frame ->
                    try {
                        send(frame)
                    } catch (e: CancellationException) {
                        frame.recycle()
                        throw e
                    }
                }
            }
        } finally {
            glDispatcher.close()
        }
    }.buffer(Channel.RENDEZVOUS)

    override suspend fun decodeSingleFrame(timeUs: Long, maxWidth: Int?): Bitmap? {
        val singlePlan = FramePlan(
            targets = listOf(FrameTarget(index = 0, sourceFrameIndex = null, timeUs = timeUs)),
            useIndexLookup = false,
        )
        var result: Bitmap? = null
        frames(singlePlan, maxWidth).collect { frame ->
            if (result == null) {
                result = frame.bitmap
            } else {
                frame.recycle()
            }
        }
        return result
    }

    override fun close() = Unit

    private suspend fun decodeAndSendFrames(plan: FramePlan, maxWidth: Int?, emitFrame: suspend (Frame) -> Unit) {
        val targets = plan.targets
        val defaultStartUs = targets.first().timeUs.coerceAtLeast(0L)
        val defaultEndUs = targets.last().timeUs.coerceAtLeast(defaultStartUs)
        val matchState = MatchLoopState(targets)
        var renderer: EglFrameRenderer? = null
        var bitmapPool: BoundedResourcePool<Bitmap>? = null
        var glConvertTotalNs = 0L
        var glConvertCount = 0

        try {
            decoder.openAndDecode(
                uriString = uriString,
                trimStartUs = defaultStartUs,
                trimEndUs = defaultEndUs,
                prepareSurface = { track ->
                    val dims = MediaCodecSelector.computeOutputDimensions(
                        rawWidth = track.rawWidth,
                        rawHeight = track.rawHeight,
                        rotationDegrees = track.rotationDegrees,
                        maxEdgePx = maxWidth,
                    )
                    val sizing = PipelineSizing.calculate(dims.outputWidth, dims.outputHeight)
                    bitmapPool = BitmapPoolFactory.create(
                        width = dims.outputWidth,
                        height = dims.outputHeight,
                        maxSize = sizing.bitmapPoolSize,
                    )
                    val created = EglFrameRenderer(
                        outputWidth = dims.outputWidth,
                        outputHeight = dims.outputHeight,
                        rotationDegrees = dims.normalizedRotationDegrees,
                        rawWidth = track.rawWidth,
                        rawHeight = track.rawHeight,
                        logger = logger,
                    )
                    renderer = created
                    created.surface
                },
                onBeforeDecodeLoop = { extractor, _ ->
                    val samplePts = decoder.scanTrackPresentationTimestamps(extractor)
                    val schedule = SequentialFrameMatcher.buildSchedule(plan, samplePts)
                    if (!schedule.isEmpty) {
                        matchState.cursor = SequentialFrameCursor(schedule)
                        DecodeWindow(
                            seekTargetUs = schedule.firstPtsUs,
                            trimStartUs = (schedule.firstPtsUs - SequentialFrameMatcher.PTS_TOLERANCE_US)
                                .coerceAtLeast(0L),
                            trimEndUs = schedule.lastPtsUs + SequentialFrameMatcher.PTS_TOLERANCE_US,
                        )
                    } else {
                        DecodeWindow(
                            seekTargetUs = defaultStartUs,
                            trimStartUs = defaultStartUs,
                            trimEndUs = defaultEndUs + FALLBACK_END_MARGIN_US,
                        )
                    }
                },
                shouldRender = { _, ptsUs -> matchState.shouldRender(ptsUs) },
                onRenderFrame = { codec, outputIndex, _, ptsUs ->
                    val activeRenderer = renderer ?: throw IOException("GL renderer not initialized")
                    val activePool = bitmapPool
                    val t0 = if (BuildConfig.DEBUG) System.nanoTime() else 0L
                    codec.releaseOutputBuffer(outputIndex, true)
                    val primaryBitmap = if (activePool != null) {
                        activeRenderer.awaitAndReadBitmap { _, _ -> activePool.acquire() }
                    } else {
                        activeRenderer.awaitAndReadBitmap()
                    }
                    if (BuildConfig.DEBUG) {
                        glConvertTotalNs += System.nanoTime() - t0
                        glConvertCount++
                    }
                    dispatchRenderedFrame(matchState, primaryBitmap, activePool, ptsUs, emitFrame)
                },
                extraStatsSuffix = {
                    if (glConvertCount == 0) {
                        ""
                    } else {
                        String.format(
                            Locale.US,
                            " | glConvertTotalMs=%.0f(avg=%.1fms)",
                            glConvertTotalNs / NANOS_PER_MS,
                            (glConvertTotalNs / glConvertCount) / NANOS_PER_MS,
                        )
                    }
                },
            )
        } finally {
            runCatching { renderer?.close() }
            runCatching { bitmapPool?.close() }
        }
    }

    private suspend fun dispatchRenderedFrame(
        state: MatchLoopState,
        primaryBitmap: Bitmap,
        bitmapPool: BoundedResourcePool<Bitmap>?,
        ptsUs: Long,
        emitFrame: suspend (Frame) -> Unit,
    ): Boolean {
        val decision = state.consume(ptsUs)
        return when (decision) {
            is FrameMatchDecision.Render -> {
                emitMatchedTargets(primaryBitmap, bitmapPool, decision.targets, emitFrame)
                decision.hasMore
            }

            FrameMatchDecision.Skip -> {
                releaseBitmap(primaryBitmap, bitmapPool)
                !state.isFinished()
            }

            FrameMatchDecision.Stop -> {
                releaseBitmap(primaryBitmap, bitmapPool)
                false
            }
        }
    }

    private suspend fun emitMatchedTargets(
        primaryBitmap: Bitmap,
        bitmapPool: BoundedResourcePool<Bitmap>?,
        matchedTargets: List<FrameTarget>,
        emitFrame: suspend (Frame) -> Unit,
    ) {
        val framesToSend = buildFramesToSend(primaryBitmap, bitmapPool, matchedTargets)
        var sentCount = 0
        try {
            for (frame in framesToSend) {
                emitFrame(frame)
                sentCount++
            }
        } catch (e: CancellationException) {
            for (i in sentCount until framesToSend.size) {
                framesToSend[i].recycle()
            }
            throw e
        }
    }

    private fun buildFramesToSend(
        primaryBitmap: Bitmap,
        bitmapPool: BoundedResourcePool<Bitmap>?,
        matchedTargets: List<FrameTarget>,
    ): List<Frame> {
        // Prepare any duplicate copies before sending primaryBitmap so workers cannot recycle it early.
        val framesToSend = ArrayList<Frame>(matchedTargets.size)
        val primaryRecycle: (() -> Unit)? = bitmapPool?.let { pool -> { pool.release(primaryBitmap) } }
        try {
            framesToSend.add(
                Frame(
                    index = matchedTargets[0].index,
                    timeUs = matchedTargets[0].timeUs,
                    bitmap = primaryBitmap,
                    onRecycle = primaryRecycle,
                ),
            )
            for (i in 1 until matchedTargets.size) {
                val copy = primaryBitmap.copy(Bitmap.Config.ARGB_8888, false)
                    ?: throw OutOfMemoryExtractionException(OutOfMemoryError("Failed to copy frame bitmap"))
                copy.setHasAlpha(false)
                framesToSend.add(Frame(matchedTargets[i].index, matchedTargets[i].timeUs, copy))
            }
            return framesToSend
        } catch (e: Exception) {
            framesToSend.forEach { it.recycle() }
            throw e
        }
    }

    private fun releaseBitmap(bitmap: Bitmap, bitmapPool: BoundedResourcePool<Bitmap>?) {
        if (bitmapPool != null) {
            bitmapPool.release(bitmap)
        } else if (!bitmap.isRecycled) {
            bitmap.recycle()
        }
    }

    private class MatchLoopState(private val fallbackTargets: List<FrameTarget>) {
        var cursor: SequentialFrameCursor? = null
        private var fallbackIdx = 0

        fun shouldRender(ptsUs: Long): Boolean {
            val active = cursor
            if (active != null) return active.shouldRender(ptsUs)
            return fallbackIdx < fallbackTargets.size && ptsUs >= fallbackTargets[fallbackIdx].timeUs
        }

        fun isFinished(): Boolean {
            val active = cursor
            return active?.isFinished() ?: (fallbackIdx >= fallbackTargets.size)
        }

        fun consume(ptsUs: Long): FrameMatchDecision {
            val active = cursor
            if (active != null) return active.consume(ptsUs)
            if (fallbackIdx >= fallbackTargets.size) return FrameMatchDecision.Stop
            val matched = buildList {
                add(fallbackTargets[fallbackIdx])
                fallbackIdx++
                while (fallbackIdx < fallbackTargets.size && fallbackTargets[fallbackIdx].timeUs <= ptsUs) {
                    add(fallbackTargets[fallbackIdx])
                    fallbackIdx++
                }
            }
            return FrameMatchDecision.Render(targets = matched, hasMore = fallbackIdx < fallbackTargets.size)
        }
    }

    private companion object {
        const val NANOS_PER_MS = 1_000_000.0
        const val FALLBACK_END_MARGIN_US = 100_000L
        val THREAD_COUNTER = AtomicInteger(0)
    }
}
