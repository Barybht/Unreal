// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.graphics.Bitmap
import io.github.barybht.unreel.core.Clock
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.ExtractError
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.encoding.EncoderRegistry
import io.github.barybht.unreel.encoding.ExifTimestampInjector
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.storage.FrameSaveSession
import io.github.barybht.unreel.storage.FrameSaver
import io.github.barybht.unreel.storage.FrameSlotReservation
import io.github.barybht.unreel.storage.FrameWriteMetadata
import io.github.barybht.unreel.storage.StreamWriteResult
import io.github.barybht.unreel.storage.ThumbCacheStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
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
 * Memory-bounded extraction pipeline:
 * sequential/adaptive decode -> frame-size-bounded [Channel] -> worker-scoped encoder sessions
 * -> concurrent MediaStore streaming or serialized ZIP output, recycling every [Bitmap] immediately.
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

                    val workerContext = ThumbWorkerContext(
                        batchId = batchId,
                        total = total,
                        startMs = startMs,
                        jpegEncoder = jpegEncoder,
                        targetByIndex = targetByIndex,
                        itemsMutex = itemsMutex,
                        collected = collected,
                        completed = completed,
                        lastProgressMs = lastProgressMs,
                        perf = perf,
                        onProgress = onProgress,
                    )
                    val workers = List(sizing.workers) {
                        launch(dispatchers.default) {
                            runThumbnailWorker(channel, workerContext)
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
        val batchBaseTimeMs = computeBatchBaseTimeMs(clock.currentTimeMillis(), total)
        val completed = AtomicInteger(0)
        val lastProgressMs = AtomicLong(0L)
        val savedUris = java.util.Collections.synchronizedList(mutableListOf<Pair<Int, String>>())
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
        var activeSession: FrameSaveSession? = null
        val perf = ExtractionPerfRecorder(logger, passName = "EXPORT_${saver::class.java.simpleName}")
        perf.logStart(video, options, plan, maxWidth, sizing.workers, sizing.channelCapacity)
        var outcome = "COMPLETED"
        var finishSessionNs = 0L

        try {
            val session = saver.beginSession(sanitizedBase, options.format)
            activeSession = session
            val workerContext = ExportWorkerContext(
                sanitizedBase = sanitizedBase,
                options = options,
                total = total,
                startMs = startMs,
                encoder = encoder,
                session = session,
                saverMutex = saverMutex,
                savedUris = savedUris,
                completed = completed,
                lastProgressMs = lastProgressMs,
                perf = perf,
                onPartialUriSaved = onPartialUriSaved,
                onProgress = onProgress,
            )
            frameSourceFactory.open(video.uriString).use { source ->
                runExportPipelineScope(
                    source = source,
                    plan = plan,
                    maxWidth = maxWidth,
                    sizing = sizing,
                    batchBaseTimeMs = batchBaseTimeMs,
                    workerContext = workerContext,
                )
            }

            val finishStart = perf.nowNs()
            val finalUris = session.finish()
            finishSessionNs = perf.nowNs() - finishStart
            val reportedUris = if (finalUris.isNotEmpty()) {
                finalUris
            } else {
                synchronized(savedUris) { savedUris.sortedBy { it.first }.map { it.second } }
            }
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

    private suspend fun runExportPipelineScope(
        source: FrameSource,
        plan: FramePlan,
        maxWidth: Int?,
        sizing: PipelineConfig,
        batchBaseTimeMs: Long,
        workerContext: ExportWorkerContext,
    ) = coroutineScope {
        val workChannel = Channel<ExportWorkItem>(
            capacity = sizing.channelCapacity,
            onUndeliveredElement = { item ->
                item.frame.recycle()
                item.reservationDeferred?.cancel()
            },
        )
        val reservationChannel = if (workerContext.session.supportsOrderedPreallocation) {
            Channel<SlotReservationRequest>(
                capacity = sizing.channelCapacity + sizing.workers + RESERVATION_CHANNEL_HEADROOM,
                onUndeliveredElement = { req -> req.deferred.cancel() },
            )
        } else {
            null
        }
        val allocator = reservationChannel?.let { reqChan ->
            launch(dispatchers.io) {
                runOrderedSlotAllocator(reqChan, workerContext.session)
            }
        }
        val producer = launch(dispatchers.io) {
            produceExportWorkItems(
                source = source,
                plan = plan,
                maxWidth = maxWidth,
                batchBaseTimeMs = batchBaseTimeMs,
                workerContext = workerContext,
                reservationChannel = reservationChannel,
                workChannel = workChannel,
            )
        }
        val workers = List(sizing.workers) {
            launch(dispatchers.default) {
                runExportWorker(workChannel, workerContext)
            }
        }
        producer.join()
        allocator?.join()
        workers.joinAll()
    }

    private suspend fun produceExportWorkItems(
        source: FrameSource,
        plan: FramePlan,
        maxWidth: Int?,
        batchBaseTimeMs: Long,
        workerContext: ExportWorkerContext,
        reservationChannel: Channel<SlotReservationRequest>?,
        workChannel: Channel<ExportWorkItem>,
    ) {
        var emittedSeq = 0
        try {
            var mark = workerContext.perf.nowNs()
            source.frames(plan, maxWidth = maxWidth).collect { frame ->
                val decodedNs = workerContext.perf.nowNs() - mark
                val seq = emittedSeq++
                val filename = FilenameBuilder.buildFrameFilename(
                    sanitizedBase = workerContext.sanitizedBase,
                    frameNumberOneBased = frame.index + 1,
                    timeUs = frame.timeUs,
                    pattern = workerContext.options.filenamePattern,
                    format = workerContext.options.format,
                )
                val captureTimeMs = batchBaseTimeMs + seq.toLong()
                val deferred = if (reservationChannel != null) {
                    CompletableDeferred<FrameSlotReservation?>().also { slotDeferred ->
                        try {
                            reservationChannel.send(SlotReservationRequest(filename, captureTimeMs, slotDeferred))
                        } catch (e: CancellationException) {
                            frame.recycle()
                            slotDeferred.cancel(e)
                            throw e
                        }
                    }
                } else {
                    null
                }
                val sendStart = workerContext.perf.nowNs()
                try {
                    workChannel.send(
                        ExportWorkItem(
                            frame = frame,
                            orderIndex = seq,
                            filename = filename,
                            captureTimeMs = captureTimeMs,
                            reservationDeferred = deferred,
                        ),
                    )
                } catch (e: CancellationException) {
                    deferred?.cancel(e)
                    throw e
                }
                val sendEnd = workerContext.perf.nowNs()
                workerContext.perf.recordProducer(decodedNs, sendEnd - sendStart)
                mark = sendEnd
            }
        } finally {
            reservationChannel?.close()
            workChannel.close()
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

    private suspend fun runThumbnailWorker(channel: Channel<Frame>, ctx: ThumbWorkerContext) {
        val thumbBuffer = ReusableByteArrayOutputStream(
            initialCapacity = THUMB_ENCODE_BUFFER_BYTES,
            maxRetainedCapacity = MAX_RETAINED_THUMB_BUFFER_BYTES,
        )
        ctx.jpegEncoder.newSession().use { encoderSession ->
            var recvMark = ctx.perf.nowNs()
            for (frame in channel) {
                val recvWaitNs = ctx.perf.nowNs() - recvMark
                currentCoroutineContext().ensureActive()
                val thumbFile = withContext(dispatchers.io) {
                    thumbCache.createThumbFile(ctx.batchId, frame.index)
                }
                val encoded = encodeThumbFrame(frame, thumbFile, encoderSession, thumbBuffer, ctx.perf, recvWaitNs)
                if (encoded) {
                    val sourceIdx = ctx.targetByIndex[frame.index]?.sourceFrameIndex
                    val item = ExtractedFrameItem(
                        index = frame.index,
                        sourceFrameIndex = sourceIdx,
                        timeUs = frame.timeUs,
                        thumbPath = thumbFile.absolutePath,
                    )
                    ctx.itemsMutex.withLock { ctx.collected.add(item) }
                    val done = ctx.completed.incrementAndGet()
                    emitProgressIfDue(
                        done = done,
                        total = ctx.total,
                        startMs = ctx.startMs,
                        lastProgressMs = ctx.lastProgressMs,
                        latestPreviewPath = thumbFile.absolutePath,
                        frameIndex = frame.index,
                        frameTimeUs = frame.timeUs,
                        onProgress = ctx.onProgress,
                    )
                }
                recvMark = ctx.perf.nowNs()
            }
        }
    }

    private suspend fun runExportWorker(channel: Channel<ExportWorkItem>, ctx: ExportWorkerContext) {
        val workerBuffer = ReusableByteArrayOutputStream(
            initialCapacity = DEFAULT_SERIALIZED_ENCODE_BUFFER_BYTES,
            maxRetainedCapacity = MAX_RETAINED_EXPORT_BUFFER_BYTES,
        )
        ctx.encoder.newSession().use { encoderSession ->
            var recvMark = ctx.perf.nowNs()
            for (item in channel) {
                val recvWaitNs = ctx.perf.nowNs() - recvMark
                currentCoroutineContext().ensureActive()
                val encoded = encodeAndWriteExportFrame(
                    item = item,
                    ctx = ctx,
                    encoderSession = encoderSession,
                    workerBuffer = workerBuffer,
                    recvWaitNs = recvWaitNs,
                )
                if (encoded) {
                    val done = ctx.completed.incrementAndGet()
                    emitProgressIfDue(
                        done = done,
                        total = ctx.total,
                        startMs = ctx.startMs,
                        lastProgressMs = ctx.lastProgressMs,
                        latestPreviewPath = null,
                        frameIndex = item.frame.index,
                        frameTimeUs = item.frame.timeUs,
                        onProgress = ctx.onProgress,
                    )
                }
                recvMark = ctx.perf.nowNs()
            }
        }
    }

    private suspend fun encodeThumbFrame(
        frame: Frame,
        thumbFile: java.io.File,
        encoderSession: io.github.barybht.unreel.encoding.EncoderSession,
        thumbBuffer: ReusableByteArrayOutputStream,
        perf: ExtractionPerfRecorder,
        recvWaitNs: Long,
    ): Boolean {
        thumbBuffer.resetForNextFrame()
        val encStart = perf.nowNs()
        val ok = try {
            encoderSession.encode(frame.bitmap, THUMB_JPEG_QUALITY, thumbBuffer)
        } finally {
            frame.recycle()
        }
        val encodeNs = perf.nowNs() - encStart
        if (!ok) return false

        val bytes = thumbBuffer.rawBuffer()
        val length = thumbBuffer.length()
        val writeStart = perf.nowNs()
        withContext(dispatchers.io) {
            java.io.FileOutputStream(thumbFile).use { out ->
                out.write(bytes, 0, length)
            }
        }
        val writeNs = perf.nowNs() - writeStart
        perf.recordWorker(
            frameIndex = frame.index,
            recvWaitNs = recvWaitNs,
            encodeNs = encodeNs,
            saverWaitNs = 0L,
            writeNs = writeNs,
            writtenBytes = length.toLong(),
        )
        return true
    }

    private suspend fun encodeAndWriteExportFrame(
        item: ExportWorkItem,
        ctx: ExportWorkerContext,
        encoderSession: io.github.barybht.unreel.encoding.EncoderSession,
        workerBuffer: ReusableByteArrayOutputStream,
        recvWaitNs: Long,
    ): Boolean {
        val frame = item.frame
        val result = dispatchFrameExportWrite(
            filename = item.filename,
            session = ctx.session,
            saverMutex = ctx.saverMutex,
            ioDispatcher = dispatchers.io,
            reusableBuffer = workerBuffer,
            nowNs = ctx.perf::nowNs,
            exportMeta = ExportFrameMetadata(
                orderIndex = item.orderIndex,
                captureTimeMs = item.captureTimeMs,
                formatForExif = ctx.options.format,
                reservationDeferred = item.reservationDeferred,
            ),
            encodeTo = { out -> encoderSession.encode(frame.bitmap, ctx.options.quality, out, item.captureTimeMs) },
            onRecycleFrame = { frame.recycle() },
            onUriPublished = { uri ->
                ctx.savedUris.add(item.orderIndex to uri)
                ctx.onPartialUriSaved(uri)
            },
        )
        if (!result.encoded) return false
        ctx.perf.recordWorker(
            frameIndex = frame.index,
            recvWaitNs = recvWaitNs,
            encodeNs = result.encodeNs,
            saverWaitNs = result.waitNs,
            writeNs = result.writeNs,
            writtenBytes = result.bytesWritten,
        )
        return true
    }

    private data class ExportWorkItem(
        val frame: Frame,
        val orderIndex: Int,
        val filename: String,
        val captureTimeMs: Long,
        val reservationDeferred: CompletableDeferred<FrameSlotReservation?>?,
    )

    private data class ThumbWorkerContext(
        val batchId: String,
        val total: Int,
        val startMs: Long,
        val jpegEncoder: io.github.barybht.unreel.encoding.ImageEncoder,
        val targetByIndex: Map<Int, FrameTarget>,
        val itemsMutex: Mutex,
        val collected: MutableList<ExtractedFrameItem>,
        val completed: AtomicInteger,
        val lastProgressMs: AtomicLong,
        val perf: ExtractionPerfRecorder,
        val onProgress: (ExtractionProgress) -> Unit,
    )

    private data class ExportWorkerContext(
        val sanitizedBase: String,
        val options: ExtractOptions,
        val total: Int,
        val startMs: Long,
        val encoder: io.github.barybht.unreel.encoding.ImageEncoder,
        val session: FrameSaveSession,
        val saverMutex: Mutex,
        val savedUris: MutableList<Pair<Int, String>>,
        val completed: AtomicInteger,
        val lastProgressMs: AtomicLong,
        val perf: ExtractionPerfRecorder,
        val onPartialUriSaved: (String) -> Unit,
        val onProgress: (ExtractionProgress) -> Unit,
    )

    private companion object {
        const val TAG = "ExtractionPipeline"
        const val THUMB_MAX_WIDTH_PX = 512
        const val THUMB_JPEG_QUALITY = 85
        const val MAX_VIEWER_DIMENSION_PX = 2560
        const val PROGRESS_THROTTLE_MS = 100L
        const val MICROS_PER_MILLI = 1_000L
        const val SAMPLE_BUFFER_BYTES = 64 * 1024
        const val THUMB_ENCODE_BUFFER_BYTES = 32 * 1024
        const val MAX_RETAINED_THUMB_BUFFER_BYTES = 256 * 1024
        const val MAX_RETAINED_EXPORT_BUFFER_BYTES = 4 * 1024 * 1024
        const val RESERVATION_CHANNEL_HEADROOM = 2
    }
}

private const val DEFAULT_SERIALIZED_ENCODE_BUFFER_BYTES = 128 * 1024
private const val BUFFER_GROWTH_SLACK_BYTES = 256

/**
 * Computes the base epoch millisecond timestamp for an export batch of [frameCount] frames so
 * every frame receives a strictly increasing `captureTimeMs = base + seq` that stays `<= nowEpochMs`.
 */
internal fun computeBatchBaseTimeMs(nowEpochMs: Long, frameCount: Int): Long =
    (nowEpochMs - frameCount.coerceAtLeast(1).toLong()).coerceAtLeast(0L)

/**
 * Request queued in strict frame order to pre-allocate an output slot ahead of parallel encoding.
 */
internal data class SlotReservationRequest(
    val filename: String,
    val captureTimeMs: Long?,
    val deferred: CompletableDeferred<FrameSlotReservation?>,
)

/**
 * Optional ordering, EXIF timestamp, and slot-reservation metadata for [dispatchFrameExportWrite].
 */
internal data class ExportFrameMetadata(
    val orderIndex: Int? = null,
    val captureTimeMs: Long? = null,
    val formatForExif: ImageFormat? = null,
    val reservationDeferred: CompletableDeferred<FrameSlotReservation?>? = null,
)

/**
 * Consumes [requests] strictly in frame order and pre-allocates slots on [session] without
 * blocking the decoder or concurrent workers. Any slot whose receiver already cancelled is released
 * immediately under [NonCancellable].
 */
internal suspend fun runOrderedSlotAllocator(requests: Channel<SlotReservationRequest>, session: FrameSaveSession) {
    for (req in requests) {
        try {
            val slot = session.reserveFrameSlot(req.filename, req.captureTimeMs)
            if (!req.deferred.complete(slot) && slot != null) {
                withContext(NonCancellable) {
                    session.releaseFrameSlot(slot)
                }
            }
        } catch (e: CancellationException) {
            req.deferred.cancel(e)
            throw e
        } catch (e: Exception) {
            req.deferred.completeExceptionally(e)
            throw e
        }
    }
}

/**
 * Cancels an uncompleted reservation request or immediately releases an already-allocated slot.
 */
internal suspend fun cancelOrReleaseReservation(
    deferred: CompletableDeferred<FrameSlotReservation?>?,
    session: FrameSaveSession,
) {
    if (deferred == null) return
    deferred.cancel()
    if (deferred.isCompleted && !deferred.isCancelled) {
        withContext(NonCancellable) {
            val slot = runCatching { deferred.await() }.getOrNull()
            if (slot != null) {
                session.releaseFrameSlot(slot)
            }
        }
    }
}

/**
 * Worker-private [ByteArrayOutputStream] exposing its backing array and valid byte length directly
 * so callers avoid `.toByteArray()` copies while supporting in-place EXIF injection and capping
 * retained capacity between frames.
 */
internal class ReusableByteArrayOutputStream(private val initialCapacity: Int, private val maxRetainedCapacity: Int) :
    ByteArrayOutputStream(initialCapacity),
    ExifTimestampInjector.MutableEncodedBuffer {
    override fun rawBuffer(): ByteArray = buf

    override fun length(): Int = count

    override fun insertBytesAt(offset: Int, data: ByteArray) {
        val add = data.size
        if (add == 0) return
        ensureCapacityFor(count + add)
        System.arraycopy(buf, offset, buf, offset + add, count - offset)
        System.arraycopy(data, 0, buf, offset, add)
        count += add
    }

    override fun appendBytes(data: ByteArray) {
        write(data, 0, data.size)
    }

    override fun appendZeroByte() {
        write(0)
    }

    fun resetForNextFrame() {
        count = 0
        if (buf.size > maxRetainedCapacity) {
            buf = ByteArray(initialCapacity)
        }
    }

    private fun ensureCapacityFor(required: Int) {
        if (buf.size >= required) return
        val grown = maxOf(required, buf.size + (buf.size ushr 1) + BUFFER_GROWTH_SLACK_BYTES)
        buf = buf.copyOf(grown)
    }
}

/**
 * Pure-Kotlin export write dispatcher shared by [ExtractionPipeline] and JVM unit tests.
 *
 * Always encodes on the caller's CPU dispatcher into [reusableBuffer] (immediately recycling the
 * decoded frame before touching IO locks or writer permits, and injecting in-memory EXIF timestamps
 * when requested), then:
 * - When [session.supportsConcurrentWrites] is true (MediaStore, ShareCache), writes concurrently
 *   without [saverMutex] so all CPU workers overlap with bounded IO writers.
 * - When [session.supportsConcurrentWrites] is false (ZIP archive), writes under [saverMutex] on
 *   [ioDispatcher].
 */
internal suspend fun dispatchFrameExportWrite(
    filename: String,
    session: FrameSaveSession,
    saverMutex: Mutex,
    ioDispatcher: CoroutineDispatcher,
    reusableBuffer: ReusableByteArrayOutputStream? = null,
    nowNs: () -> Long = { 0L },
    exportMeta: ExportFrameMetadata = ExportFrameMetadata(),
    encodeTo: (java.io.OutputStream) -> Boolean,
    onRecycleFrame: () -> Unit,
    onUriPublished: (String) -> Unit = {},
): StreamWriteResult {
    val recycled = java.util.concurrent.atomic.AtomicBoolean(false)
    val recycleOnce = {
        if (recycled.compareAndSet(false, true)) {
            onRecycleFrame()
        }
    }
    val buffer = reusableBuffer?.also { it.resetForNextFrame() }
        ?: ReusableByteArrayOutputStream(
            initialCapacity = DEFAULT_SERIALIZED_ENCODE_BUFFER_BYTES,
            maxRetainedCapacity = DEFAULT_SERIALIZED_ENCODE_BUFFER_BYTES,
        )
    val encStart = nowNs()
    val ok = try {
        encodeTo(buffer)
    } catch (e: Exception) {
        cancelOrReleaseReservation(exportMeta.reservationDeferred, session)
        throw e
    } finally {
        recycleOnce()
    }
    if (ok && exportMeta.captureTimeMs != null && exportMeta.formatForExif != null) {
        ExifTimestampInjector.injectInPlace(exportMeta.formatForExif, buffer, exportMeta.captureTimeMs)
    }
    val encNs = nowNs() - encStart
    if (!ok) {
        cancelOrReleaseReservation(exportMeta.reservationDeferred, session)
        return StreamWriteResult(
            encoded = false,
            savedUri = null,
            bytesWritten = 0L,
            encodeNs = encNs,
        )
    }
    val resWaitStart = nowNs()
    val reservation = try {
        exportMeta.reservationDeferred?.await()
    } catch (e: CancellationException) {
        cancelOrReleaseReservation(exportMeta.reservationDeferred, session)
        throw e
    }
    val resWaitNs = nowNs() - resWaitStart
    val writeMeta = FrameWriteMetadata(
        orderIndex = exportMeta.orderIndex,
        captureTimeMs = exportMeta.captureTimeMs,
        reservation = reservation,
    )
    return writeEncodedSliceToSession(
        filename = filename,
        buffer = buffer,
        session = session,
        saverMutex = saverMutex,
        ioDispatcher = ioDispatcher,
        nowNs = nowNs,
        encNs = encNs,
        resWaitNs = resWaitNs,
        writeMeta = writeMeta,
        onUriPublished = onUriPublished,
    )
}

private suspend fun writeEncodedSliceToSession(
    filename: String,
    buffer: ReusableByteArrayOutputStream,
    session: FrameSaveSession,
    saverMutex: Mutex,
    ioDispatcher: CoroutineDispatcher,
    nowNs: () -> Long,
    encNs: Long,
    resWaitNs: Long,
    writeMeta: FrameWriteMetadata,
    onUriPublished: (String) -> Unit,
): StreamWriteResult {
    val rawBytes = buffer.rawBuffer()
    val byteLen = buffer.length()
    return if (session.supportsConcurrentWrites) {
        val writeStart = nowNs()
        val ioResult = session.writeEncodedFrame(filename, rawBytes, byteLen, writeMeta, onUriPublished)
        val hasIoTimings = ioResult.writeNs > 0L || ioResult.waitNs > 0L
        ioResult.copy(
            encodeNs = encNs,
            waitNs = ioResult.waitNs + resWaitNs,
            writeNs = if (hasIoTimings) ioResult.writeNs else nowNs() - writeStart,
        )
    } else {
        val lockReqNs = nowNs()
        var lockWaitNs = 0L
        var writeNs = 0L
        val ioResult = try {
            saverMutex.withLock {
                val acquiredNs = nowNs()
                lockWaitNs = acquiredNs - lockReqNs
                val res = withContext(ioDispatcher) {
                    session.writeEncodedFrame(filename, rawBytes, byteLen, writeMeta, onUriPublished)
                }
                writeNs = nowNs() - acquiredNs
                res
            }
        } catch (e: CancellationException) {
            writeMeta.reservation?.let { slot ->
                withContext(NonCancellable) { session.releaseFrameSlot(slot) }
            }
            throw e
        }
        ioResult.copy(
            encodeNs = encNs,
            waitNs = lockWaitNs + resWaitNs,
            writeNs = writeNs,
        )
    }
}

class ExtractionFailureException(val extractError: ExtractError, cause: Throwable? = null) :
    Exception(extractError.toString(), cause)
