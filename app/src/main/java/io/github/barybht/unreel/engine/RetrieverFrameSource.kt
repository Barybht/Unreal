// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.IOException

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
        ensureInitialized()
        for (target in plan.targets) {
            currentCoroutineContext().ensureActive()
            val bitmap = decodeTarget(target, plan.useIndexLookup, maxWidth)
            if (bitmap != null) {
                emit(Frame(index = target.index, timeUs = target.timeUs, bitmap = bitmap))
            } else {
                logger.warn(TAG, "Skipped unreadable frame index=${target.index}")
            }
        }
    }.flowOn(dispatchers.io)

    override suspend fun decodeSingleFrame(timeUs: Long, maxWidth: Int?): Bitmap? = withContext(dispatchers.io) {
        currentCoroutineContext().ensureActive()
        ensureInitialized()
        decodeAtTime(timeUs, maxWidth)
    }

    private fun decodeTarget(target: FrameTarget, useIndexLookup: Boolean, maxWidth: Int?): Bitmap? = try {
        val sourceIndex = target.sourceFrameIndex
        val raw = if (useIndexLookup && sourceIndex != null && maxWidth == null) {
            decodeAtIndex(sourceIndex) ?: decodeAtTime(target.timeUs, maxWidth = null)
        } else {
            decodeAtTime(target.timeUs, maxWidth)
        }
        raw?.let { ensureSoftwareBitmap(it) }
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

    private fun decodeAtTime(timeUs: Long, maxWidth: Int?): Bitmap? = try {
        val exact = decodeWithOption(timeUs, maxWidth, MediaMetadataRetriever.OPTION_CLOSEST)
        val result = exact ?: decodeWithOption(timeUs, maxWidth, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        result?.let { ensureSoftwareBitmap(it) }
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

    private fun ensureSoftwareBitmap(bitmap: Bitmap): Bitmap {
        if (bitmap.config != Bitmap.Config.HARDWARE) return bitmap
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        bitmap.recycle()
        return copy ?: throw OutOfMemoryExtractionException(OutOfMemoryError("Failed to copy hardware bitmap"))
    }

    override fun close() {
        runCatching { retriever.release() }
        runCatching { openPfd?.close() }
        openPfd = null
    }

    private companion object {
        const val TAG = "RetrieverFrameSource"
    }
}
