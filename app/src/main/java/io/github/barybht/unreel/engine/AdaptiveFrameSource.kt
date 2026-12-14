// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.graphics.Bitmap
import io.github.barybht.unreel.BuildConfig
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.core.PerfLogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * Pure start-only fallback flow combinator used by [AdaptiveFrameSource].
 *
 * - Routes directly to [fallbackFlow] when [shouldUseSequential] returns false.
 * - On failure before any item is emitted (init/configure/EGL/first-frame error) or when
 *   [primaryFlow] completes without emitting anything for a non-empty plan, falls back to [fallbackFlow].
 * - Never falls back mid-stream after at least one item has been emitted, and never swallows
 *   cancellation, out-of-memory, or protected-content (DRM) errors.
 */
internal fun <T> adaptiveFrameFlow(
    plan: FramePlan,
    shouldUseSequential: (FramePlan) -> Boolean,
    primaryFlow: () -> Flow<T>,
    fallbackFlow: () -> Flow<T>,
    onFallback: (reason: String, cause: Throwable?) -> Unit = { _, _ -> },
): Flow<T> = flow {
    if (plan.targets.isEmpty()) return@flow
    if (!shouldUseSequential(plan)) {
        emitAll(fallbackFlow())
        return@flow
    }

    var emittedAny = false
    var fallbackReason: String? = null
    var fallbackCause: Throwable? = null

    try {
        primaryFlow().collect { item ->
            emittedAny = true
            emit(item)
        }
    } catch (e: Exception) {
        if (emittedAny || isNonFallbackException(e)) {
            throw e
        }
        fallbackReason = e::class.java.simpleName
        fallbackCause = e
    }

    if (!emittedAny) {
        onFallback(fallbackReason ?: "ZeroFramesEmitted", fallbackCause)
        emitAll(fallbackFlow())
    }
}

private fun isNonFallbackException(e: Exception): Boolean = e is CancellationException ||
    e is OutOfMemoryExtractionException ||
    e is ProtectedContentExtractionException

/**
 * Composite [FrameSource] that prefers sequential [MediaCodecFrameSource] and falls back to
 * [RetrieverFrameSource] on startup failure only (no mid-stream fallback).
 *
 * Single-frame lookups ([decodeSingleFrame]) always go directly to the retriever.
 */
class AdaptiveFrameSource(
    private val sequentialFactory: () -> FrameSource,
    private val retrieverFactory: () -> FrameSource,
    private val logger: Logger,
    private val shouldUseSequential: (FramePlan) -> Boolean = FrameSourceRouting::shouldUseSequential,
) : FrameSource {
    private val retrieverLock = Any()
    private var retrieverSource: FrameSource? = null

    override fun frames(plan: FramePlan, maxWidth: Int?): Flow<Frame> = adaptiveFrameFlow(
        plan = plan,
        shouldUseSequential = shouldUseSequential,
        primaryFlow = {
            flow {
                sequentialFactory().use { seq ->
                    emitAll(seq.frames(plan, maxWidth))
                }
            }
        },
        fallbackFlow = { getOrCreateRetriever().frames(plan, maxWidth) },
        onFallback = { reason, cause ->
            logger.warn(TAG, "MediaCodec startup fallback to Retriever ($reason)", cause)
            if (BuildConfig.DEBUG) {
                PerfLogStore.log(logger, "MEDIACODEC_FALLBACK reason=$reason targets=${plan.size}")
            }
        },
    )

    override suspend fun decodeSingleFrame(timeUs: Long, maxWidth: Int?): Bitmap? =
        getOrCreateRetriever().decodeSingleFrame(timeUs, maxWidth)

    override fun close() {
        val toClose = synchronized(retrieverLock) {
            val existing = retrieverSource
            retrieverSource = null
            existing
        }
        runCatching { toClose?.close() }
    }

    private fun getOrCreateRetriever(): FrameSource = synchronized(retrieverLock) {
        retrieverSource ?: retrieverFactory().also { retrieverSource = it }
    }

    private companion object {
        const val TAG = "AdaptiveFrameSource"
    }
}
