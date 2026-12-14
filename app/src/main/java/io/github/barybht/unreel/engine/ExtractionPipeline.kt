// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.graphics.Bitmap
import io.github.barybht.unreel.core.Clock
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.ExtractError
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.encoding.EncoderRegistry
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.storage.FrameSaver
import io.github.barybht.unreel.storage.ThumbCacheStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Metadata for a single browsable extracted frame backed by a cached thumbnail on disk.
 */
data class ExtractedFrameItem(val index: Int, val sourceFrameIndex: Int?, val timeUs: Long, val thumbPath: String)

/**
 * Completed thumbnail extraction batch ready for browsing and selection on the Results screen.
 */
data class FrameBatch(
    val batchId: String,
    val video: VideoInfo,
    val options: ExtractOptions,
    val items: List<ExtractedFrameItem>,
)

/**
 * Live progress snapshot emitted during thumbnail extraction or full-resolution saving.
 */
data class ExtractionProgress(
    val done: Int,
    val total: Int,
    val elapsedMs: Long,
    val etaMs: Long?,
    val latestPreviewPath: String?,
    val latestFrameIndex: Int? = null,
    val latestFrameTimeUs: Long? = null,
)

/**
 * Result of saving full-resolution frames to gallery or ZIP.
 */
data class SaveBatchResult(val savedUris: List<String>, val savedCount: Int, val destinationDisplayName: String)

/**
 * Bounded-channel extraction pipeline:
 * decode -> bounded Channel(6) -> 2 encoder workers -> writer, recycling every Bitmap immediately.
 */
class ExtractionPipeline(
    private val frameSourceFactory: FrameSourceFactory,
    private val encoderRegistry: EncoderRegistry,
    private val thumbCache: ThumbCacheStore,
    private val dispatchers: DispatcherProvider,
    private val clock: Clock,
    private val logger: Logger,
) {
    /**
     * Decodes and encodes a single sample frame to estimate per-frame output bytes.
     */
    suspend fun measureSampleFrameBytes(video: VideoInfo, options: ExtractOptions): Long? =
        withContext(dispatchers.io) {
            val sampleTimeUs = (options.trimStartMs.coerceAtLeast(0L) * MICROS_PER_MILLI)
                .coerceIn(0L, video.durationUs)
            val maxWidth = options.targetMaxWidth(video)
            val encoder = encoderRegistry.encoderFor(options.format)
            try {
                frameSourceFactory.open(video.uriString).use { source ->
                    val bitmap = source.decodeSingleFrame(sampleTimeUs, maxWidth) ?: return@withContext null
                    try {
                        val buffer = ByteArrayOutputStream(SAMPLE_BUFFER_BYTES)
                        val ok = encoder.encode(bitmap, options.quality, buffer)
                        if (ok) buffer.size().toLong() else null
                    } finally {
                        bitmap.recycle()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                logger.warn(TAG, "OOM while measuring sample frame", e)
                null
            } catch (e: Exception) {
                logger.warn(TAG, "Failed while measuring sample frame", e)
                null
            }
        }

    /**
     * Extracts browsing thumbnails (~512px JPEG q85) into [ThumbCache].
     */
    suspend fun extractThumbnails(
        video: VideoInfo,
        options: ExtractOptions,
        plan: FramePlan,
        onProgress: (ExtractionProgress) -> Unit,
    ): Result<FrameBatch> = withContext(dispatchers.io) {
        val batchId = "${clock.elapsedRealtimeMs()}_${video.displayName.hashCode()}"
        val startMs = clock.elapsedRealtimeMs()
        val total = plan.size
        val completed = AtomicInteger(0)
        val itemsMutex = Mutex()
        val collected = ArrayList<ExtractedFrameItem>(total)
        val jpegEncoder = encoderRegistry.encoderFor(ImageFormat.JPEG)
        val targetByIndex = plan.targets.associateBy { it.index }

        try {
            frameSourceFactory.open(video.uriString).use { source ->
                coroutineScope {
                    val channel = Channel<Frame>(
                        capacity = CHANNEL_CAPACITY,
                        onUndeliveredElement = { it.bitmap.recycle() },
                    )
                    val producer = launch(dispatchers.io) {
                        try {
                            source.frames(plan, maxWidth = THUMB_MAX_WIDTH_PX).collect { frame ->
                                channel.send(frame)
                            }
                        } finally {
                            channel.close()
                        }
                    }

                    val workers = List(ENCODER_WORKERS) {
                        launch(dispatchers.default) {
                            for (frame in channel) {
                                currentCoroutineContext().ensureActive()
                                val thumbFile = thumbCache.createThumbFile(batchId, frame.index)
                                val encoded = try {
                                    thumbFile.outputStream().buffered().use { out ->
                                        jpegEncoder.encode(frame.bitmap, THUMB_JPEG_QUALITY, out)
                                    }
                                } finally {
                                    frame.bitmap.recycle()
                                }
                                if (encoded) {
                                    val sourceIdx = targetByIndex[frame.index]?.sourceFrameIndex
                                    val item = ExtractedFrameItem(
                                        index = frame.index,
                                        sourceFrameIndex = sourceIdx,
                                        timeUs = frame.timeUs,
                                        thumbPath = thumbFile.absolutePath,
                                    )
                                    itemsMutex.withLock { collected.add(item) }
                                    val done = completed.incrementAndGet()
                                    val elapsed = (clock.elapsedRealtimeMs() - startMs).coerceAtLeast(0L)
                                    val eta = SizeEstimator.estimateEtaMs(elapsed, done, total)
                                    onProgress(
                                        ExtractionProgress(
                                            done = done,
                                            total = total,
                                            elapsedMs = elapsed,
                                            etaMs = eta,
                                            latestPreviewPath = thumbFile.absolutePath,
                                            latestFrameIndex = frame.index,
                                            latestFrameTimeUs = frame.timeUs,
                                        ),
                                    )
                                }
                            }
                        }
                    }

                    producer.join()
                    workers.joinAll()
                }
            }

            collected.sortBy { it.index }
            Result.success(
                FrameBatch(
                    batchId = batchId,
                    video = video,
                    options = options,
                    items = collected,
                ),
            )
        } catch (e: CancellationException) {
            thumbCache.clearBatch(batchId)
            throw e
        } catch (e: OutOfMemoryExtractionException) {
            thumbCache.clearBatch(batchId)
            Result.failure(ExtractionFailureException(ExtractError.OutOfMemory, e))
        } catch (e: OutOfMemoryError) {
            thumbCache.clearBatch(batchId)
            Result.failure(ExtractionFailureException(ExtractError.OutOfMemory, e))
        } catch (e: Exception) {
            thumbCache.clearBatch(batchId)
            logger.error(TAG, "Thumbnail extraction failed", e)
            Result.failure(
                ExtractionFailureException(
                    ExtractError.Unexpected(e::class.java.simpleName),
                    e,
                ),
            )
        }
    }

    /**
     * Re-extracts only [targets] at the chosen full/scaled resolution and streams encoded bytes
     * directly to [saver] (MediaStore gallery, ZIP archive, or share cache) with bounded memory.
     */
    suspend fun exportFullResolution(
        video: VideoInfo,
        options: ExtractOptions,
        targets: List<FrameTarget>,
        useIndexLookup: Boolean,
        saver: FrameSaver,
        onPartialUriSaved: (String) -> Unit = {},
        onProgress: (ExtractionProgress) -> Unit,
    ): Result<SaveBatchResult> = withContext(dispatchers.io) {
        val startMs = clock.elapsedRealtimeMs()
        val total = targets.size
        val completed = AtomicInteger(0)
        val savedUris = mutableListOf<String>()
        val saverMutex = Mutex()
        val encoder = encoderRegistry.encoderFor(options.format)
        val maxWidth = options.targetMaxWidth(video)
        val plan = FramePlan(targets = targets, useIndexLookup = useIndexLookup)
        val sanitizedBase = FilenameBuilder.sanitizeBaseName(video.displayName)
        var activeSession: io.github.barybht.unreel.storage.FrameSaveSession? = null

        try {
            val session = saver.beginSession(sanitizedBase, options.format)
            activeSession = session
            frameSourceFactory.open(video.uriString).use { source ->
                coroutineScope {
                    val channel = Channel<Frame>(
                        capacity = CHANNEL_CAPACITY,
                        onUndeliveredElement = { it.bitmap.recycle() },
                    )
                    val producer = launch(dispatchers.io) {
                        try {
                            source.frames(plan, maxWidth = maxWidth).collect { frame ->
                                channel.send(frame)
                            }
                        } finally {
                            channel.close()
                        }
                    }

                    val workers = List(ENCODER_WORKERS) {
                        launch(dispatchers.default) {
                            for (frame in channel) {
                                currentCoroutineContext().ensureActive()
                                val encodedBytes = try {
                                    encodeToBytes(frame.bitmap, options.quality, encoder)
                                } finally {
                                    frame.bitmap.recycle()
                                }
                                if (encodedBytes != null) {
                                    val filename = FilenameBuilder.buildFrameFilename(
                                        sanitizedBase = sanitizedBase,
                                        frameNumberOneBased = frame.index + 1,
                                        timeUs = frame.timeUs,
                                        pattern = options.filenamePattern,
                                        format = options.format,
                                    )
                                    val savedUri = saverMutex.withLock {
                                        session.writeFrame(filename, encodedBytes)
                                    }
                                    if (savedUri != null) {
                                        saverMutex.withLock { savedUris.add(savedUri) }
                                        onPartialUriSaved(savedUri)
                                    }
                                    val done = completed.incrementAndGet()
                                    val elapsed = (clock.elapsedRealtimeMs() - startMs).coerceAtLeast(0L)
                                    val eta = SizeEstimator.estimateEtaMs(elapsed, done, total)
                                    onProgress(
                                        ExtractionProgress(
                                            done = done,
                                            total = total,
                                            elapsedMs = elapsed,
                                            etaMs = eta,
                                            latestPreviewPath = null,
                                            latestFrameIndex = frame.index,
                                            latestFrameTimeUs = frame.timeUs,
                                        ),
                                    )
                                }
                            }
                        }
                    }

                    producer.join()
                    workers.joinAll()
                }
            }

            val finalUris = session.finish()
            val reportedUris = if (finalUris.isNotEmpty()) finalUris else savedUris
            Result.success(
                SaveBatchResult(
                    savedUris = reportedUris,
                    savedCount = completed.get(),
                    destinationDisplayName = session.destinationDisplayName,
                ),
            )
        } catch (e: CancellationException) {
            activeSession?.abort()
            throw e
        } catch (e: OutOfMemoryExtractionException) {
            activeSession?.abort()
            Result.failure(ExtractionFailureException(ExtractError.OutOfMemory, e))
        } catch (e: OutOfMemoryError) {
            activeSession?.abort()
            Result.failure(ExtractionFailureException(ExtractError.OutOfMemory, e))
        } catch (e: Exception) {
            activeSession?.abort()
            logger.error(TAG, "Full-resolution export failed", e)
            Result.failure(
                ExtractionFailureException(
                    ExtractError.Unexpected(e::class.java.simpleName),
                    e,
                ),
            )
        }
    }

    /**
     * Decodes a high-resolution software frame on demand for the full-screen Viewer.
     * Uses exact native resolution when within [maxDimensionPx] and caps larger videos (4K/8K)
     * to keep GPU texture memory safe.
     */
    suspend fun decodeViewerFrame(
        video: VideoInfo,
        item: ExtractedFrameItem,
        maxDimensionPx: Int = MAX_VIEWER_DIMENSION_PX,
    ): Bitmap? = withContext(dispatchers.io) {
        val nativeLongEdge = maxOf(video.effectiveWidth, video.effectiveHeight)
        val targetMaxWidth = if (nativeLongEdge > maxDimensionPx) maxDimensionPx else null
        try {
            frameSourceFactory.open(video.uriString).use { source ->
                if (item.sourceFrameIndex != null && targetMaxWidth == null) {
                    val target = FrameTarget(
                        index = item.index,
                        sourceFrameIndex = item.sourceFrameIndex,
                        timeUs = item.timeUs,
                    )
                    val plan = FramePlan(targets = listOf(target), useIndexLookup = true)
                    var decoded: Bitmap? = null
                    source.frames(plan, maxWidth = null).collect { frame ->
                        if (decoded == null) {
                            decoded = frame.bitmap
                        } else {
                            frame.bitmap.recycle()
                        }
                    }
                    decoded ?: source.decodeSingleFrame(item.timeUs, maxWidth = null)
                } else {
                    source.decodeSingleFrame(item.timeUs, targetMaxWidth)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            logger.warn(TAG, "OOM while decoding viewer frame index=${item.index}", e)
            null
        } catch (e: Exception) {
            logger.warn(TAG, "Failed to decode viewer frame index=${item.index}", e)
            null
        }
    }

    private fun encodeToBytes(
        bitmap: Bitmap,
        quality: Int,
        encoder: io.github.barybht.unreel.encoding.ImageEncoder,
    ): ByteArray? {
        val out = ByteArrayOutputStream(DEFAULT_ENCODE_BUFFER_BYTES)
        val ok = encoder.encode(bitmap, quality, out)
        return if (ok) out.toByteArray() else null
    }

    private companion object {
        const val TAG = "ExtractionPipeline"
        const val CHANNEL_CAPACITY = 6
        const val ENCODER_WORKERS = 2
        const val THUMB_MAX_WIDTH_PX = 512
        const val THUMB_JPEG_QUALITY = 85
        const val MAX_VIEWER_DIMENSION_PX = 2560
        const val MICROS_PER_MILLI = 1_000L
        const val SAMPLE_BUFFER_BYTES = 64 * 1024
        const val DEFAULT_ENCODE_BUFFER_BYTES = 128 * 1024
    }
}

class ExtractionFailureException(val extractError: ExtractError, cause: Throwable? = null) :
    Exception(extractError.toString(), cause)
