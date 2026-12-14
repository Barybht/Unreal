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
import java.util.concurrent.atomic.AtomicLong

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
        val thumbDims = MediaCodecSelector.computeOutputDimensions(
            rawWidth = video.width,
            rawHeight = video.height,
            rotationDegrees = video.rotationDegrees,
            maxEdgePx = THUMB_MAX_WIDTH_PX,
        )
        val sizing = PipelineSizing.calculate(thumbDims.outputWidth, thumbDims.outputHeight)
        val lastProgressMs = AtomicLong(0L)
        val perf = ExtractionPerfRecorder(logger, passName = "THUMBNAILS")
        perf.logStart(video, options, plan, THUMB_MAX_WIDTH_PX, sizing.workers, sizing.channelCapacity)
        var outcome = "COMPLETED"

        try {
            frameSourceFactory.open(video.uriString).use { source ->
                coroutineScope {
                    val channel = Channel<Frame>(
                        capacity = sizing.channelCapacity,
                        onUndeliveredElement = { it.recycle() },
                    )
                    val producer = launch(dispatchers.io) {
                        try {
                            var mark = perf.nowNs()
                            source.frames(plan, maxWidth = THUMB_MAX_WIDTH_PX).collect { frame ->
                                val decodedNs = perf.nowNs() - mark
                                val sendStart = perf.nowNs()
                                channel.send(frame)
                                val sendEnd = perf.nowNs()
                                perf.recordProducer(decodedNs, sendEnd - sendStart)
                                mark = sendEnd
                            }
                        } finally {
                            channel.close()
                        }
                    }

                    val workers = List(sizing.workers) {
                        launch(dispatchers.default) {
                            var recvMark = perf.nowNs()
                            for (frame in channel) {
                                val recvWaitNs = perf.nowNs() - recvMark
                                currentCoroutineContext().ensureActive()
                                val thumbFile = withContext(dispatchers.io) {
                                    thumbCache.createThumbFile(batchId, frame.index)
                                }
                                val encoded = encodeThumbFrame(frame, thumbFile, jpegEncoder, perf, recvWaitNs)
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
                                    emitProgressIfDue(
                                        done = done,
                                        total = total,
                                        startMs = startMs,
                                        lastProgressMs = lastProgressMs,
                                        latestPreviewPath = thumbFile.absolutePath,
                                        frameIndex = frame.index,
                                        frameTimeUs = frame.timeUs,
                                        onProgress = onProgress,
                                    )
                                }
                                recvMark = perf.nowNs()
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
            outcome = "CANCELLED"
            thumbCache.clearBatch(batchId)
            throw e
        } catch (e: ProtectedContentExtractionException) {
            outcome = "DRM"
            thumbCache.clearBatch(batchId)
            Result.failure(ExtractionFailureException(ExtractError.ProtectedContent, e))
        } catch (e: OutOfMemoryExtractionException) {
            outcome = "OOM"
            thumbCache.clearBatch(batchId)
            Result.failure(ExtractionFailureException(ExtractError.OutOfMemory, e))
        } catch (e: OutOfMemoryError) {
            outcome = "OOM"
            thumbCache.clearBatch(batchId)
            Result.failure(ExtractionFailureException(ExtractError.OutOfMemory, e))
        } catch (e: Exception) {
            outcome = "FAILED(${e::class.java.simpleName})"
            thumbCache.clearBatch(batchId)
            logger.error(TAG, "Thumbnail extraction failed", e)
            Result.failure(
                ExtractionFailureException(
                    ExtractError.Unexpected(e::class.java.simpleName),
                    e,
                ),
            )
        } finally {
            perf.logFinish(outcome)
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
        val lastProgressMs = AtomicLong(0L)
        val savedUris = mutableListOf<String>()
        val saverMutex = Mutex()
        val encoder = encoderRegistry.encoderFor(options.format)
        val maxWidth = options.targetMaxWidth(video)
        val (outWidth, outHeight) = options.targetOutputDimensions(video)
        val sizing = PipelineSizing.calculate(outWidth, outHeight)
        val plan = FramePlan(
            targets = targets,
            useIndexLookup = useIndexLookup,
            sourceFps = video.fps,
            sourceFrameCount = video.frameCount,
        )
        val sanitizedBase = FilenameBuilder.sanitizeBaseName(video.displayName)
        var activeSession: io.github.barybht.unreel.storage.FrameSaveSession? = null
        val perf = ExtractionPerfRecorder(logger, passName = "EXPORT_${saver::class.java.simpleName}")
        perf.logStart(video, options, plan, maxWidth, sizing.workers, sizing.channelCapacity)
        var outcome = "COMPLETED"
        var finishSessionNs = 0L

        try {
            val session = saver.beginSession(sanitizedBase, options.format)
            activeSession = session
            frameSourceFactory.open(video.uriString).use { source ->
                coroutineScope {
                    val channel = Channel<Frame>(
                        capacity = sizing.channelCapacity,
                        onUndeliveredElement = { it.recycle() },
                    )
                    val producer = launch(dispatchers.io) {
                        try {
                            var mark = perf.nowNs()
                            source.frames(plan, maxWidth = maxWidth).collect { frame ->
                                val decodedNs = perf.nowNs() - mark
                                val sendStart = perf.nowNs()
                                channel.send(frame)
                                val sendEnd = perf.nowNs()
                                perf.recordProducer(decodedNs, sendEnd - sendStart)
                                mark = sendEnd
                            }
                        } finally {
                            channel.close()
                        }
                    }

                    val workers = List(sizing.workers) {
                        launch(dispatchers.default) {
                            var recvMark = perf.nowNs()
                            for (frame in channel) {
                                val recvWaitNs = perf.nowNs() - recvMark
                                currentCoroutineContext().ensureActive()
                                val writeOutcome = encodeAndWriteExportFrame(
                                    frame = frame,
                                    sanitizedBase = sanitizedBase,
                                    options = options,
                                    encoder = encoder,
                                    session = session,
                                    saverMutex = saverMutex,
                                    perf = perf,
                                    recvWaitNs = recvWaitNs,
                                )
                                if (writeOutcome.encoded) {
                                    writeOutcome.savedUri?.let { uri ->
                                        saverMutex.withLock { savedUris.add(uri) }
                                        onPartialUriSaved(uri)
                                    }
                                    val done = completed.incrementAndGet()
                                    emitProgressIfDue(
                                        done = done,
                                        total = total,
                                        startMs = startMs,
                                        lastProgressMs = lastProgressMs,
                                        latestPreviewPath = null,
                                        frameIndex = frame.index,
                                        frameTimeUs = frame.timeUs,
                                        onProgress = onProgress,
                                    )
                                }
                                recvMark = perf.nowNs()
                            }
                        }
                    }

                    producer.join()
                    workers.joinAll()
                }
            }

            val finishStart = perf.nowNs()
            val finalUris = session.finish()
            finishSessionNs = perf.nowNs() - finishStart
            val reportedUris = if (finalUris.isNotEmpty()) finalUris else savedUris
            Result.success(
                SaveBatchResult(
                    savedUris = reportedUris,
                    savedCount = completed.get(),
                    destinationDisplayName = session.destinationDisplayName,
                ),
            )
        } catch (e: CancellationException) {
            outcome = "CANCELLED"
            activeSession?.abort()
            throw e
        } catch (e: ProtectedContentExtractionException) {
            outcome = "DRM"
            activeSession?.abort()
            Result.failure(ExtractionFailureException(ExtractError.ProtectedContent, e))
        } catch (e: OutOfMemoryExtractionException) {
            outcome = "OOM"
            activeSession?.abort()
            Result.failure(ExtractionFailureException(ExtractError.OutOfMemory, e))
        } catch (e: OutOfMemoryError) {
            outcome = "OOM"
            activeSession?.abort()
            Result.failure(ExtractionFailureException(ExtractError.OutOfMemory, e))
        } catch (e: Exception) {
            outcome = "FAILED(${e::class.java.simpleName})"
            activeSession?.abort()
            logger.error(TAG, "Full-resolution export failed", e)
            Result.failure(
                ExtractionFailureException(
                    ExtractError.Unexpected(e::class.java.simpleName),
                    e,
                ),
            )
        } finally {
            perf.logFinish(outcome, finishSessionNs)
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
                            frame.recycle()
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

    private fun emitProgressIfDue(
        done: Int,
        total: Int,
        startMs: Long,
        lastProgressMs: AtomicLong,
        latestPreviewPath: String?,
        frameIndex: Int,
        frameTimeUs: Long,
        onProgress: (ExtractionProgress) -> Unit,
    ) {
        val now = clock.elapsedRealtimeMs()
        val prev = lastProgressMs.get()
        val isBoundary = done == 1 || done >= total
        if (!isBoundary && prev != 0L && now - prev < PROGRESS_THROTTLE_MS) return
        if (!isBoundary && !lastProgressMs.compareAndSet(prev, now)) return
        if (isBoundary) {
            lastProgressMs.set(now)
        }
        val elapsed = (now - startMs).coerceAtLeast(0L)
        val eta = SizeEstimator.estimateEtaMs(elapsed, done, total)
        onProgress(
            ExtractionProgress(
                done = done,
                total = total,
                elapsedMs = elapsed,
                etaMs = eta,
                latestPreviewPath = latestPreviewPath,
                latestFrameIndex = frameIndex,
                latestFrameTimeUs = frameTimeUs,
            ),
        )
    }

    private suspend fun encodeThumbFrame(
        frame: Frame,
        thumbFile: java.io.File,
        jpegEncoder: io.github.barybht.unreel.encoding.ImageEncoder,
        perf: ExtractionPerfRecorder,
        recvWaitNs: Long,
    ): Boolean {
        val encStart = perf.nowNs()
        val encodedBytes = try {
            val out = ByteArrayOutputStream(THUMB_ENCODE_BUFFER_BYTES)
            val ok = jpegEncoder.encode(frame.bitmap, THUMB_JPEG_QUALITY, out)
            if (ok) out.toByteArray() else null
        } finally {
            frame.recycle()
        }
        val encodeNs = perf.nowNs() - encStart
        if (encodedBytes == null) return false

        val writeStart = perf.nowNs()
        withContext(dispatchers.io) {
            thumbFile.writeBytes(encodedBytes)
        }
        val writeNs = perf.nowNs() - writeStart
        perf.recordWorker(
            frameIndex = frame.index,
            recvWaitNs = recvWaitNs,
            encodeNs = encodeNs,
            saverWaitNs = 0L,
            writeNs = writeNs,
            writtenBytes = encodedBytes.size.toLong(),
        )
        return true
    }

    private suspend fun encodeAndWriteExportFrame(
        frame: Frame,
        sanitizedBase: String,
        options: ExtractOptions,
        encoder: io.github.barybht.unreel.encoding.ImageEncoder,
        session: io.github.barybht.unreel.storage.FrameSaveSession,
        saverMutex: Mutex,
        perf: ExtractionPerfRecorder,
        recvWaitNs: Long,
    ): ExportFrameOutcome {
        val filename = FilenameBuilder.buildFrameFilename(
            sanitizedBase = sanitizedBase,
            frameNumberOneBased = frame.index + 1,
            timeUs = frame.timeUs,
            pattern = options.filenamePattern,
            format = options.format,
        )
        val result = dispatchFrameExportWrite(
            filename = filename,
            session = session,
            saverMutex = saverMutex,
            ioDispatcher = dispatchers.io,
            nowNs = perf::nowNs,
            encodeTo = { out -> encoder.encode(frame.bitmap, options.quality, out) },
            onRecycleFrame = { frame.recycle() },
        )
        if (!result.encoded) {
            return ExportFrameOutcome(encoded = false, savedUri = null)
        }
        perf.recordWorker(
            frameIndex = frame.index,
            recvWaitNs = recvWaitNs,
            encodeNs = result.encodeNs,
            saverWaitNs = result.waitNs,
            writeNs = result.writeNs,
            writtenBytes = result.bytesWritten,
        )
        return ExportFrameOutcome(encoded = true, savedUri = result.savedUri)
    }

    private data class ExportFrameOutcome(val encoded: Boolean, val savedUri: String?)

    private companion object {
        const val TAG = "ExtractionPipeline"
        const val THUMB_MAX_WIDTH_PX = 512
        const val THUMB_JPEG_QUALITY = 85
        const val MAX_VIEWER_DIMENSION_PX = 2560
        const val PROGRESS_THROTTLE_MS = 100L
        const val MICROS_PER_MILLI = 1_000L
        const val SAMPLE_BUFFER_BYTES = 64 * 1024
        const val THUMB_ENCODE_BUFFER_BYTES = 32 * 1024
    }
}

private const val DEFAULT_SERIALIZED_ENCODE_BUFFER_BYTES = 128 * 1024

/**
 * Pure-Kotlin export write dispatcher shared by [ExtractionPipeline] and JVM unit tests.
 *
 * - When [session.supportsConcurrentWrites] is true (e.g. MediaStore, ShareCache), streams directly
 *   without acquiring [saverMutex], recycling the frame immediately once [encodeTo] returns (even
 *   before the destination publishes or if the session fails before encoding).
 * - When [session.supportsConcurrentWrites] is false (e.g. ZIP archive), encodes into a buffer on
 *   the caller's CPU dispatcher, recycles immediately, then writes under [saverMutex] on [ioDispatcher].
 */
internal suspend fun dispatchFrameExportWrite(
    filename: String,
    session: io.github.barybht.unreel.storage.FrameSaveSession,
    saverMutex: Mutex,
    ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
    nowNs: () -> Long = { 0L },
    encodeTo: (java.io.OutputStream) -> Boolean,
    onRecycleFrame: () -> Unit,
): io.github.barybht.unreel.storage.StreamWriteResult {
    val recycled = java.util.concurrent.atomic.AtomicBoolean(false)
    val recycleOnce = {
        if (recycled.compareAndSet(false, true)) {
            onRecycleFrame()
        }
    }
    return if (session.supportsConcurrentWrites) {
        val totalStart = nowNs()
        val result = try {
            session.writeFrameStream(filename) { out ->
                try {
                    encodeTo(out)
                } finally {
                    recycleOnce()
                }
            }
        } finally {
            recycleOnce()
        }
        val hasStageTimings = result.encodeNs > 0L || result.writeNs > 0L || result.waitNs > 0L
        if (hasStageTimings || !result.encoded) {
            result
        } else {
            result.copy(writeNs = nowNs() - totalStart)
        }
    } else {
        val encStart = nowNs()
        val encodedBytes = try {
            val out = ByteArrayOutputStream(DEFAULT_SERIALIZED_ENCODE_BUFFER_BYTES)
            val ok = encodeTo(out)
            if (ok) out.toByteArray() else null
        } finally {
            recycleOnce()
        }
        val encNs = nowNs() - encStart
        if (encodedBytes == null) {
            return io.github.barybht.unreel.storage.StreamWriteResult(
                encoded = false,
                savedUri = null,
                bytesWritten = 0L,
                encodeNs = encNs,
            )
        }
        val lockReqNs = nowNs()
        var lockWaitNs = 0L
        var writeNs = 0L
        val savedUri = saverMutex.withLock {
            val acquiredNs = nowNs()
            lockWaitNs = acquiredNs - lockReqNs
            val uri = withContext(ioDispatcher) {
                session.writeFrame(filename, encodedBytes)
            }
            writeNs = nowNs() - acquiredNs
            uri
        }
        io.github.barybht.unreel.storage.StreamWriteResult(
            encoded = true,
            savedUri = savedUri,
            bytesWritten = encodedBytes.size.toLong(),
            encodeNs = encNs,
            waitNs = lockWaitNs,
            writeNs = writeNs,
        )
    }
}

class ExtractionFailureException(val extractError: ExtractError, cause: Throwable? = null) :
    Exception(extractError.toString(), cause)
