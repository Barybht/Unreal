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
                        frame.bitmap.recycle()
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
                frame.bitmap.recycle()
            }
        }
        return result
    }

    override fun close() = Unit

    private suspend fun decodeAndSendFrames(plan: FramePlan, maxWidth: Int?, emitFrame: suspend (Frame) -> Unit) {
        val targets = plan.targets
        val trimStartUs = targets.first().timeUs.coerceAtLeast(0L)
        val trimEndUs = targets.last().timeUs.coerceAtLeast(trimStartUs)
        var targetCursor = 0
        var renderer: EglFrameRenderer? = null
        var glConvertTotalNs = 0L
        var glConvertCount = 0

        try {
            decoder.openAndDecode(
                uriString = uriString,
                trimStartUs = trimStartUs,
                trimEndUs = trimEndUs,
                prepareSurface = { track ->
                    val dims = MediaCodecSelector.computeOutputDimensions(
                        rawWidth = track.rawWidth,
                        rawHeight = track.rawHeight,
                        rotationDegrees = track.rotationDegrees,
                        maxEdgePx = maxWidth,
                    )
                    val created = EglFrameRenderer(
                        outputWidth = dims.outputWidth,
                        outputHeight = dims.outputHeight,
                        rotationDegrees = dims.normalizedRotationDegrees,
                    )
                    renderer = created
                    created.surface
                },
                shouldRender = { _, ptsUs ->
                    targetCursor < targets.size && ptsUs >= targets[targetCursor].timeUs
                },
                onRenderFrame = { codec, outputIndex, _, ptsUs ->
                    val activeRenderer = renderer ?: throw IOException("GL renderer not initialized")
                    val t0 = if (BuildConfig.DEBUG) System.nanoTime() else 0L
                    codec.releaseOutputBuffer(outputIndex, true)
                    val primaryBitmap = activeRenderer.awaitAndReadBitmap()
                    if (BuildConfig.DEBUG) {
                        glConvertTotalNs += System.nanoTime() - t0
                        glConvertCount++
                    }

                    val matchedTargets = buildList {
                        add(targets[targetCursor])
                        targetCursor++
                        while (targetCursor < targets.size && targets[targetCursor].timeUs <= ptsUs) {
                            add(targets[targetCursor])
                            targetCursor++
                        }
                    }
                    emitMatchedTargets(primaryBitmap, matchedTargets, emitFrame)
                    targetCursor < targets.size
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
        }
    }

    private suspend fun emitMatchedTargets(
        primaryBitmap: Bitmap,
        matchedTargets: List<FrameTarget>,
        emitFrame: suspend (Frame) -> Unit,
    ) {
        val framesToSend = buildFramesToSend(primaryBitmap, matchedTargets)
        var sentCount = 0
        try {
            for (frame in framesToSend) {
                emitFrame(frame)
                sentCount++
            }
        } catch (e: CancellationException) {
            for (i in sentCount until framesToSend.size) {
                if (!framesToSend[i].bitmap.isRecycled) {
                    framesToSend[i].bitmap.recycle()
                }
            }
            throw e
        }
    }

    private fun buildFramesToSend(primaryBitmap: Bitmap, matchedTargets: List<FrameTarget>): List<Frame> {
        // Prepare any duplicate copies before sending primaryBitmap so workers cannot recycle it early.
        val framesToSend = ArrayList<Frame>(matchedTargets.size)
        try {
            framesToSend.add(Frame(matchedTargets[0].index, matchedTargets[0].timeUs, primaryBitmap))
            for (i in 1 until matchedTargets.size) {
                val copy = primaryBitmap.copy(Bitmap.Config.ARGB_8888, false)
                    ?: throw OutOfMemoryExtractionException(OutOfMemoryError("Failed to copy frame bitmap"))
                copy.setHasAlpha(false)
                framesToSend.add(Frame(matchedTargets[i].index, matchedTargets[i].timeUs, copy))
            }
            return framesToSend
        } catch (e: Exception) {
            framesToSend.forEach { it.bitmap.recycle() }
            throw e
        }
    }

    private companion object {
        const val NANOS_PER_MS = 1_000_000.0
        val THREAD_COUNTER = AtomicInteger(0)
    }
}
