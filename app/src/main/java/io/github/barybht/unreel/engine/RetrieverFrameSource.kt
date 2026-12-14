// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import io.github.barybht.unreel.BuildConfig
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.core.PerfLogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

/**
 * Thrown when decoding a frame exhausts heap memory so the pipeline can map it to [ExtractError.OutOfMemory].
 */
class OutOfMemoryExtractionException(cause: Throwable) : Exception("Out of memory decoding video frame", cause)

/**
 * v1 [FrameSource] backed by Android's [MediaMetadataRetriever].
 * Automatically applies rotation metadata, requests software ARGB_8888 bitmaps on API 30+,
 * and falls back to [ParcelFileDescriptor] if direct content URI datasource opening fails.
 */
class RetrieverFrameSource(
    private val context: Context,
    private val uriString: String,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
) : FrameSource {
    private val retriever = MediaMetadataRetriever()
    private var openPfd: ParcelFileDescriptor? = null
    private var initialized = false

    @Synchronized
    private fun ensureInitialized() {
        if (initialized) return
        val uri = uriString.toUri()
        val openedDirectly = runCatching {
            retriever.setDataSource(context, uri)
            true
        }.getOrDefault(false)

        if (!openedDirectly) {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IOException("Unable to open video descriptor")
            openPfd = pfd
            retriever.setDataSource(pfd.fileDescriptor)
        }
        initialized = true
    }

    override fun frames(plan: FramePlan, maxWidth: Int?): Flow<Frame> = flow {
        val stats = if (BuildConfig.DEBUG) RetrieverPerfStats(logger) else null
        ensureInitialized()
        try {
            for (target in plan.targets) {
                currentCoroutineContext().ensureActive()
                val bitmap = decodeTarget(target, plan.useIndexLookup, maxWidth, stats)
                if (bitmap != null) {
                    emit(Frame(index = target.index, timeUs = target.timeUs, bitmap = bitmap))
                } else {
                    stats?.recordSkip()
                    logger.warn(TAG, "Skipped unreadable frame index=${target.index}")
                }
            }
        } finally {
            stats?.logSummary(maxWidth)
        }
    }.flowOn(dispatchers.io)

    override suspend fun decodeSingleFrame(timeUs: Long, maxWidth: Int?): Bitmap? = withContext(dispatchers.io) {
        currentCoroutineContext().ensureActive()
        ensureInitialized()
        decodeAtTime(timeUs, maxWidth, stats = null)
    }

    private fun decodeTarget(
        target: FrameTarget,
        useIndexLookup: Boolean,
        maxWidth: Int?,
        stats: RetrieverPerfStats?,
    ): Bitmap? = try {
        val sourceIndex = target.sourceFrameIndex
        val startNs = if (stats != null) System.nanoTime() else 0L
        val raw = if (useIndexLookup && sourceIndex != null && maxWidth == null) {
            val indexed = decodeAtIndex(sourceIndex)
            if (indexed != null) {
                stats?.recordDecode(System.nanoTime() - startNs, DecodePath.INDEX)
                indexed
            } else {
                decodeAtTime(target.timeUs, maxWidth = null, stats = stats)
            }
        } else {
            decodeAtTime(target.timeUs, maxWidth, stats = stats)
        }
        raw?.let { ensureSoftwareBitmap(it, stats) }
    } catch (e: OutOfMemoryError) {
        throw OutOfMemoryExtractionException(e)
    } catch (e: OutOfMemoryExtractionException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(TAG, "Retriever failure on frame target=${target.index}", e)
        null
    }

    private fun decodeAtIndex(sourceIndex: Int): Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val params = MediaMetadataRetriever.BitmapParams().apply {
            preferredConfig = Bitmap.Config.ARGB_8888
        }
        retriever.getFrameAtIndex(sourceIndex, params)
    } else {
        retriever.getFrameAtIndex(sourceIndex)
    }

    private fun decodeAtTime(timeUs: Long, maxWidth: Int?, stats: RetrieverPerfStats?): Bitmap? = try {
        val startNs = if (stats != null) System.nanoTime() else 0L
        val exact = decodeWithOption(timeUs, maxWidth, MediaMetadataRetriever.OPTION_CLOSEST)
        val result = if (exact != null) {
            stats?.recordDecode(System.nanoTime() - startNs, DecodePath.CLOSEST)
            exact
        } else {
            val sync = decodeWithOption(timeUs, maxWidth, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            if (sync != null) {
                stats?.recordDecode(System.nanoTime() - startNs, DecodePath.CLOSEST_SYNC)
            }
            sync
        }
        result?.let { ensureSoftwareBitmap(it, stats) }
    } catch (e: OutOfMemoryError) {
        throw OutOfMemoryExtractionException(e)
    } catch (e: OutOfMemoryExtractionException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(TAG, "Retriever failure at timeUs=$timeUs", e)
        null
    }

    private fun decodeWithOption(timeUs: Long, maxWidth: Int?, option: Int): Bitmap? =
        if (maxWidth != null && maxWidth > 0) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val params = MediaMetadataRetriever.BitmapParams().apply {
                    preferredConfig = Bitmap.Config.ARGB_8888
                }
                retriever.getScaledFrameAtTime(timeUs, option, maxWidth, maxWidth, params)
            } else {
                retriever.getScaledFrameAtTime(timeUs, option, maxWidth, maxWidth)
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val params = MediaMetadataRetriever.BitmapParams().apply {
                preferredConfig = Bitmap.Config.ARGB_8888
            }
            retriever.getFrameAtTime(timeUs, option, params)
        } else {
            retriever.getFrameAtTime(timeUs, option)
        }

    private fun ensureSoftwareBitmap(bitmap: Bitmap, stats: RetrieverPerfStats?): Bitmap {
        val software = if (bitmap.config != Bitmap.Config.HARDWARE) {
            bitmap
        } else {
            val startNs = if (stats != null) System.nanoTime() else 0L
            val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            bitmap.recycle()
            stats?.recordHwCopy(System.nanoTime() - startNs)
            copy ?: throw OutOfMemoryExtractionException(OutOfMemoryError("Failed to copy hardware bitmap"))
        }
        runCatching { software.setHasAlpha(false) }
        return software
    }

    override fun close() {
        runCatching { retriever.release() }
        runCatching { openPfd?.close() }
        openPfd = null
    }

    private enum class DecodePath { INDEX, CLOSEST, CLOSEST_SYNC }

    private class RetrieverPerfStats(private val logger: Logger) {
        private var decoded = 0
        private var skipped = 0
        private var indexHits = 0
        private var closestHits = 0
        private var syncFallbacks = 0
        private var hwCopies = 0
        private var decodeTotalNs = 0L
        private var convertTotalNs = 0L

        fun recordDecode(elapsedNs: Long, path: DecodePath) {
            decoded++
            decodeTotalNs += elapsedNs
            when (path) {
                DecodePath.INDEX -> indexHits++
                DecodePath.CLOSEST -> closestHits++
                DecodePath.CLOSEST_SYNC -> syncFallbacks++
            }
            if (decoded == 1 || decoded == 10 || decoded % 50 == 0) {
                PerfLogStore.log(
                    logger,
                    String.format(
                        Locale.US,
                        "DECODE_SAMPLE n=%d path=%s cur=%.1fms avg=%.1fms hwCopies=%d",
                        decoded,
                        path.name,
                        elapsedNs / NANOS_PER_MS,
                        (decodeTotalNs / decoded) / NANOS_PER_MS,
                        hwCopies,
                    ),
                )
            }
        }

        fun recordHwCopy(elapsedNs: Long) {
            hwCopies++
            convertTotalNs += elapsedNs
        }

        fun recordSkip() {
            skipped++
        }

        fun logSummary(maxWidth: Int?) {
            val div = decoded.coerceAtLeast(1)
            val hwDiv = hwCopies.coerceAtLeast(1)
            PerfLogStore.log(
                logger,
                String.format(
                    Locale.US,
                    "RETRIEVER_SUMMARY maxW=%s decoded=%d skipped=%d " +
                        "paths(idx=%d closest=%d sync=%d) | " +
                        "decodeTotalMs=%.0f(avg=%.1fms) hwCopyCount=%d convertTotalMs=%.0f(avg=%.1fms)",
                    maxWidth?.toString() ?: "full",
                    decoded,
                    skipped,
                    indexHits,
                    closestHits,
                    syncFallbacks,
                    decodeTotalNs / NANOS_PER_MS,
                    (decodeTotalNs / div) / NANOS_PER_MS,
                    hwCopies,
                    convertTotalNs / NANOS_PER_MS,
                    if (hwCopies > 0) (convertTotalNs / hwDiv) / NANOS_PER_MS else 0.0,
                ),
            )
        }
    }

    private companion object {
        const val TAG = "RetrieverFrameSource"
        const val NANOS_PER_MS = 1_000_000.0
    }
}
