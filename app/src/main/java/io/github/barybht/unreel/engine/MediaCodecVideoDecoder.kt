// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.Surface
import androidx.core.net.toUri
import io.github.barybht.unreel.BuildConfig
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.core.PerfLogStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.util.Locale

/**
 * Thrown when encrypted / DRM-protected video content is encountered inside sequential decoding.
 */
class ProtectedContentExtractionException(message: String) : Exception(message)

/**
 * Metadata discovered from the selected video track in [MediaExtractor].
 */
internal data class VideoTrackDescriptor(
    val trackIndex: Int,
    val format: MediaFormat,
    val mimeType: String,
    val rawWidth: Int,
    val rawHeight: Int,
    val rotationDegrees: Int,
    val durationUs: Long,
    val isHdr: Boolean,
)

/**
 * Summary stats returned by a sequential [MediaCodecVideoDecoder] run.
 */
internal data class DecodeRunStats(
    val decoderName: String,
    val isHardwareAccelerated: Boolean,
    val decodedFrames: Int,
    val renderedFrames: Int,
    val skippedFrames: Int,
    val discardedPreRollFrames: Int,
    val wallMs: Double,
    val decodeFps: Double,
)

/**
 * Exact seek and presentation-timestamp window computed before entering the sequential decode loop.
 */
internal data class DecodeWindow(val seekTargetUs: Long, val trimStartUs: Long, val trimEndUs: Long)

/**
 * Sequential [MediaExtractor] + [MediaCodec] video decoder engine.
 *
 * Selects the video track, prefers a hardware decoder, handles `INFO_OUTPUT_FORMAT_CHANGED` and EOS,
 * trims via `SEEK_TO_PREVIOUS_SYNC`, discards frames outside the trim range, skips unwanted frames
 * via `releaseOutputBuffer(index, false)`, and releases all resources in `finally`.
 */
internal class MediaCodecVideoDecoder(private val context: Context, private val logger: Logger) {
    /**
     * Demux-only scan collecting presentation timestamps of all samples in the currently selected
     * track, sorted in presentation order (handles B-frame DTS/PTS reordering without decoding).
     */
    fun scanTrackPresentationTimestamps(extractor: MediaExtractor): LongArray {
        extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val timestamps = ArrayList<Long>(DEFAULT_PRESCAN_CAPACITY)
        var count = 0
        var hasMore = true
        while (hasMore && count < MAX_PRESCAN_SAMPLES) {
            val pts = extractor.sampleTime
            if (pts < 0L) {
                hasMore = false
            } else {
                timestamps.add(pts)
                count++
                hasMore = extractor.advance()
            }
        }
        val result = LongArray(timestamps.size) { idx -> timestamps[idx] }
        result.sort()
        return result
    }

    /**
     * Runs a decode-only sequential pass over `[trimStartUs, trimEndUs]` with no pixel conversion,
     * releasing every decoded buffer immediately with `render = false` and logging decoder info
     * and raw decode FPS.
     */
    suspend fun decodeOnly(
        uriString: String,
        trimStartUs: Long = 0L,
        trimEndUs: Long = Long.MAX_VALUE,
        shouldKeepFrame: (decodedIndexInRange: Int, ptsUs: Long) -> Boolean = { _, _ -> true },
    ): DecodeRunStats = openAndDecode(
        uriString = uriString,
        trimStartUs = trimStartUs,
        trimEndUs = trimEndUs,
        prepareSurface = { null },
        shouldRender = shouldKeepFrame,
        onRenderFrame = { codec, outputIndex, _, _ ->
            codec.releaseOutputBuffer(outputIndex, false)
            true
        },
    )

    /**
     * Opens [uriString], configures a hardware-preferred [MediaCodec] decoder (optionally onto a
     * [Surface] provided by [prepareSurface]), and drives the input/output decode loop sequentially
     * with guaranteed resource cleanup in `finally`.
     */
    suspend fun openAndDecode(
        uriString: String,
        trimStartUs: Long,
        trimEndUs: Long,
        prepareSurface: (VideoTrackDescriptor) -> Surface?,
        shouldRender: (decodedIndexInRange: Int, ptsUs: Long) -> Boolean,
        onRenderFrame: suspend (codec: MediaCodec, outputIndex: Int, decodedIndexInRange: Int, ptsUs: Long) -> Boolean,
        onBeforeDecodeLoop: ((MediaExtractor, VideoTrackDescriptor) -> DecodeWindow)? = null,
        extraStatsSuffix: () -> String = { "" },
    ): DecodeRunStats {
        val extractor = MediaExtractor()
        var openPfd: ParcelFileDescriptor? = null
        var codec: MediaCodec? = null
        var decoderName = "unknown"
        var isHw = false
        val startNs = System.nanoTime()
        var decodedFrames = 0
        var renderedFrames = 0
        var skippedFrames = 0
        var discardedPreRoll = 0

        try {
            openPfd = openExtractor(extractor, uriString.toUri())
            val track = selectVideoTrack(extractor)
            val surface = prepareSurface(track)

            val window = onBeforeDecodeLoop?.invoke(extractor, track)
                ?: DecodeWindow(seekTargetUs = trimStartUs, trimStartUs = trimStartUs, trimEndUs = trimEndUs)
            if (window.seekTargetUs > 0L) {
                extractor.seekTo(window.seekTargetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            } else {
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            val configured = openConfiguredCodec(track, surface)
            codec = configured.codec
            decoderName = configured.name
            isHw = configured.isHardwareAccelerated
            codec.start()

            logOpen(track, decoderName, isHw, surface != null)

            val counters = runDecodeLoop(
                extractor = extractor,
                codec = codec,
                trimStartUs = window.trimStartUs,
                trimEndUs = window.trimEndUs,
                shouldRender = shouldRender,
                onRenderFrame = onRenderFrame,
            )
            decodedFrames = counters.decoded
            renderedFrames = counters.rendered
            skippedFrames = counters.skipped
            discardedPreRoll = counters.preRoll
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            runCatching { openPfd?.close() }
        }

        val wallMs = ((System.nanoTime() - startNs).coerceAtLeast(1L)) / NANOS_PER_MS
        val totalProcessed = decodedFrames + discardedPreRoll
        val decodeFps = if (wallMs > 0.0) totalProcessed * MS_PER_SEC / wallMs else 0.0
        val stats = DecodeRunStats(
            decoderName = decoderName,
            isHardwareAccelerated = isHw,
            decodedFrames = decodedFrames,
            renderedFrames = renderedFrames,
            skippedFrames = skippedFrames,
            discardedPreRollFrames = discardedPreRoll,
            wallMs = wallMs,
            decodeFps = decodeFps,
        )
        logSummary(stats, extraStatsSuffix())
        return stats
    }

    private fun openExtractor(extractor: MediaExtractor, uri: Uri): ParcelFileDescriptor? {
        val openedDirectly = runCatching {
            extractor.setDataSource(context, uri, null)
            true
        }.getOrDefault(false)

        if (openedDirectly) return null

        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Unable to open video descriptor for MediaExtractor")
        try {
            extractor.setDataSource(pfd.fileDescriptor)
            return pfd
        } catch (e: Exception) {
            runCatching { pfd.close() }
            throw e
        }
    }

    private fun selectVideoTrack(extractor: MediaExtractor): VideoTrackDescriptor {
        ensureUnencryptedHeader(extractor)
        val trackIndex = (0 until extractor.trackCount).firstOrNull { idx ->
            extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith(VIDEO_MIME_PREFIX) == true
        } ?: throw IOException("No video track found")

        val format = extractor.getTrackFormat(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)
            ?: throw IOException("Video track missing MIME type")
        extractor.selectTrack(trackIndex)
        ensureUnencryptedSample(extractor)
        return buildTrackDescriptor(trackIndex, format, mime)
    }

    private fun ensureUnencryptedHeader(extractor: MediaExtractor) {
        if (!extractor.psshInfo.isNullOrEmpty()) {
            throw ProtectedContentExtractionException("DRM PSSH metadata present")
        }
    }

    private fun ensureUnencryptedSample(extractor: MediaExtractor) {
        if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
            throw ProtectedContentExtractionException("Encrypted video sample detected")
        }
    }

    private fun buildTrackDescriptor(trackIndex: Int, format: MediaFormat, mime: String): VideoTrackDescriptor {
        val width = format.getIntOrNull(MediaFormat.KEY_WIDTH) ?: 0
        val height = format.getIntOrNull(MediaFormat.KEY_HEIGHT) ?: 0
        if (width <= 0 || height <= 0) {
            throw IOException("Invalid video track dimensions: ${width}x$height")
        }
        val rotation = format.getIntOrNull(MediaFormat.KEY_ROTATION) ?: 0
        val durationUs = format.getLongOrNull(MediaFormat.KEY_DURATION) ?: 0L
        val transfer = format.getIntOrNull(MediaFormat.KEY_COLOR_TRANSFER)
        val isHdr = transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG

        return VideoTrackDescriptor(
            trackIndex = trackIndex,
            format = format,
            mimeType = mime,
            rawWidth = width,
            rawHeight = height,
            rotationDegrees = MediaCodecSelector.normalizeRotation(rotation),
            durationUs = durationUs,
            isHdr = isHdr,
        )
    }

    private fun openConfiguredCodec(track: VideoTrackDescriptor, surface: Surface?): ConfiguredCodec {
        val codecFormat = prepareCodecFormat(track, surface != null)
        val candidates = MediaCodecSelector.rankDecoders(listPlatformCandidates(), track.mimeType)
        var lastError: Exception? = null

        for (candidate in candidates) {
            var attempt: MediaCodec? = null
            try {
                attempt = MediaCodec.createByCodecName(candidate.name)
                attempt.configure(codecFormat, surface, null, 0)
                return ConfiguredCodec(
                    codec = attempt,
                    name = candidate.name,
                    isHardwareAccelerated = candidate.isHardwareAccelerated,
                )
            } catch (e: Exception) {
                runCatching { attempt?.release() }
                lastError = e
                logger.warn(TAG, "Failed configuring decoder ${candidate.name}, trying next", e)
            }
        }

        // Last resort: platform default decoder for the MIME type
        var fallback: MediaCodec? = null
        try {
            fallback = MediaCodec.createDecoderByType(track.mimeType)
            fallback.configure(codecFormat, surface, null, 0)
            val info = fallback.codecInfo
            return ConfiguredCodec(
                codec = fallback,
                name = info.name,
                isHardwareAccelerated = info.isHardwareAccelerated,
            )
        } catch (e: Exception) {
            runCatching { fallback?.release() }
            throw IOException("No usable MediaCodec decoder for ${track.mimeType}", lastError ?: e)
        }
    }

    private fun prepareCodecFormat(track: VideoTrackDescriptor, hasSurface: Boolean): MediaFormat {
        val format = track.format
        // Zero container rotation on the surface format so MediaCodec does not double-rotate
        // in SurfaceTexture.getTransformMatrix(); our GL renderer applies rotation explicitly.
        if (hasSurface && format.containsKey(MediaFormat.KEY_ROTATION)) {
            format.setInteger(MediaFormat.KEY_ROTATION, 0)
        }
        if (hasSurface && track.isHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        return format
    }

    private fun listPlatformCandidates(): List<CodecCandidate> =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.map { info ->
            CodecCandidate(
                name = info.name,
                isHardwareAccelerated = info.isHardwareAccelerated,
                isSoftwareOnly = info.isSoftwareOnly,
                isEncoder = info.isEncoder,
                isAlias = info.isAlias,
                supportedMimeTypes = info.supportedTypes.toList(),
            )
        }

    private suspend fun runDecodeLoop(
        extractor: MediaExtractor,
        codec: MediaCodec,
        trimStartUs: Long,
        trimEndUs: Long,
        shouldRender: (decodedIndexInRange: Int, ptsUs: Long) -> Boolean,
        onRenderFrame: suspend (codec: MediaCodec, outputIndex: Int, decodedIndexInRange: Int, ptsUs: Long) -> Boolean,
    ): LoopCounters {
        val bufferInfo = MediaCodec.BufferInfo()
        val inputStopThresholdUs = if (trimEndUs <= Long.MAX_VALUE - BFRAME_TAIL_MARGIN_US) {
            trimEndUs + BFRAME_TAIL_MARGIN_US
        } else {
            Long.MAX_VALUE
        }
        var inputDone = false
        var outputDone = false
        val counters = LoopCounters()

        while (!outputDone) {
            currentCoroutineContext().ensureActive()

            if (!inputDone) {
                inputDone = drainAvailableInputs(extractor, codec, inputStopThresholdUs)
            }

            val outTimeoutUs = if (inputDone) DEQUEUE_TIMEOUT_US else ACTIVE_OUTPUT_TIMEOUT_US
            val outIndex = codec.dequeueOutputBuffer(bufferInfo, outTimeoutUs)
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit

                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    logOutputFormatChanged(codec.outputFormat)
                }

                outIndex >= 0 -> {
                    val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val keepGoing = handleOutputBuffer(
                        codec = codec,
                        outIndex = outIndex,
                        bufferInfo = bufferInfo,
                        trimStartUs = trimStartUs,
                        trimEndUs = trimEndUs,
                        counters = counters,
                        shouldRender = shouldRender,
                        onRenderFrame = onRenderFrame,
                    )
                    if (isEos || !keepGoing) {
                        outputDone = true
                    }
                }
            }
        }

        return counters
    }

    private suspend fun handleOutputBuffer(
        codec: MediaCodec,
        outIndex: Int,
        bufferInfo: MediaCodec.BufferInfo,
        trimStartUs: Long,
        trimEndUs: Long,
        counters: LoopCounters,
        shouldRender: (decodedIndexInRange: Int, ptsUs: Long) -> Boolean,
        onRenderFrame: suspend (codec: MediaCodec, outputIndex: Int, decodedIndexInRange: Int, ptsUs: Long) -> Boolean,
    ): Boolean {
        if (bufferInfo.size <= 0) {
            codec.releaseOutputBuffer(outIndex, false)
            return true
        }
        val ptsUs = bufferInfo.presentationTimeUs
        if (ptsUs < trimStartUs) {
            codec.releaseOutputBuffer(outIndex, false)
            counters.preRoll++
            return true
        }
        if (ptsUs > trimEndUs) {
            codec.releaseOutputBuffer(outIndex, false)
            return false
        }
        val frameIdx = counters.decoded
        counters.decoded++
        if (!shouldRender(frameIdx, ptsUs)) {
            codec.releaseOutputBuffer(outIndex, false)
            counters.skipped++
            return true
        }
        counters.rendered++
        return onRenderFrame(codec, outIndex, frameIdx, ptsUs)
    }

    private fun drainAvailableInputs(
        extractor: MediaExtractor,
        codec: MediaCodec,
        inputStopThresholdUs: Long,
    ): Boolean {
        var fedCount = 0
        var reachedEnd = false
        var keepFeeding = true
        while (keepFeeding && !reachedEnd && fedCount < MAX_INPUT_BURST_PER_CYCLE) {
            val inIndex = codec.dequeueInputBuffer(0L)
            if (inIndex < 0) {
                keepFeeding = false
            } else {
                reachedEnd = queueNextSample(extractor, codec, inIndex, inputStopThresholdUs)
                fedCount++
            }
        }
        return reachedEnd
    }

    private fun queueNextSample(
        extractor: MediaExtractor,
        codec: MediaCodec,
        inIndex: Int,
        inputStopThresholdUs: Long,
    ): Boolean {
        val inputBuffer = codec.getInputBuffer(inIndex) ?: return false
        val sampleSize = extractor.readSampleData(inputBuffer, 0)
        val sampleTimeUs = extractor.sampleTime
        if (sampleSize < 0 || sampleTimeUs > inputStopThresholdUs) {
            codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return true
        }
        val flags = extractor.sampleFlags
        codec.queueInputBuffer(inIndex, 0, sampleSize, sampleTimeUs, flags)
        extractor.advance()
        return false
    }

    private fun logOpen(track: VideoTrackDescriptor, decoderName: String, isHw: Boolean, hasSurface: Boolean) {
        val msg = String.format(
            Locale.US,
            "MEDIACODEC_OPEN mime=%s decoder=%s hw=%b raw=%dx%d rot=%d hdr=%b surface=%b",
            track.mimeType,
            decoderName,
            isHw,
            track.rawWidth,
            track.rawHeight,
            track.rotationDegrees,
            track.isHdr,
            hasSurface,
        )
        if (BuildConfig.DEBUG) {
            PerfLogStore.log(logger, msg)
        } else {
            logger.debug(TAG, msg)
        }
    }

    private fun logSummary(stats: DecodeRunStats, suffix: String) {
        val msg = String.format(
            Locale.US,
            "MEDIACODEC_SUMMARY decoder=%s hw=%b decoded=%d rendered=%d skipped=%d preRoll=%d " +
                "wallMs=%.0f decodeFps=%.2f%s",
            stats.decoderName,
            stats.isHardwareAccelerated,
            stats.decodedFrames,
            stats.renderedFrames,
            stats.skippedFrames,
            stats.discardedPreRollFrames,
            stats.wallMs,
            stats.decodeFps,
            suffix,
        )
        if (BuildConfig.DEBUG) {
            PerfLogStore.log(logger, msg)
        } else {
            logger.debug(TAG, msg)
        }
    }

    private fun logOutputFormatChanged(format: MediaFormat) {
        if (!BuildConfig.DEBUG) {
            logger.debug(TAG, "Output format changed: $format")
            return
        }
        val msg = String.format(
            Locale.US,
            "CODEC_OUT_FORMAT size=%sx%s stride=%s slice=%s crop=(%s,%s,%s,%s) " +
                "colorFmt=%s std=%s range=%s transfer=%s",
            format.getIntOrNull(MediaFormat.KEY_WIDTH)?.toString() ?: "?",
            format.getIntOrNull(MediaFormat.KEY_HEIGHT)?.toString() ?: "?",
            format.getIntOrNull(MediaFormat.KEY_STRIDE)?.toString() ?: "?",
            format.getIntOrNull(MediaFormat.KEY_SLICE_HEIGHT)?.toString() ?: "?",
            format.getIntOrNull(KEY_CROP_LEFT)?.toString() ?: "?",
            format.getIntOrNull(KEY_CROP_TOP)?.toString() ?: "?",
            format.getIntOrNull(KEY_CROP_RIGHT)?.toString() ?: "?",
            format.getIntOrNull(KEY_CROP_BOTTOM)?.toString() ?: "?",
            format.getIntOrNull(MediaFormat.KEY_COLOR_FORMAT)?.toString() ?: "?",
            format.getIntOrNull(MediaFormat.KEY_COLOR_STANDARD)?.toString() ?: "?",
            format.getIntOrNull(MediaFormat.KEY_COLOR_RANGE)?.toString() ?: "?",
            format.getIntOrNull(MediaFormat.KEY_COLOR_TRANSFER)?.toString() ?: "?",
        )
        PerfLogStore.log(logger, msg)
    }

    private fun MediaFormat.getIntOrNull(key: String): Int? =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null

    private fun MediaFormat.getLongOrNull(key: String): Long? =
        if (containsKey(key)) runCatching { getLong(key) }.getOrNull() else null

    private data class ConfiguredCodec(val codec: MediaCodec, val name: String, val isHardwareAccelerated: Boolean)

    private data class LoopCounters(
        var decoded: Int = 0,
        var rendered: Int = 0,
        var skipped: Int = 0,
        var preRoll: Int = 0,
    )

    private companion object {
        const val TAG = "MediaCodecVideoDecoder"
        const val VIDEO_MIME_PREFIX = "video/"
        const val KEY_CROP_LEFT = "crop-left"
        const val KEY_CROP_TOP = "crop-top"
        const val KEY_CROP_RIGHT = "crop-right"
        const val KEY_CROP_BOTTOM = "crop-bottom"
        const val DEQUEUE_TIMEOUT_US = 10_000L
        const val ACTIVE_OUTPUT_TIMEOUT_US = 2_000L
        const val MAX_INPUT_BURST_PER_CYCLE = 16
        const val BFRAME_TAIL_MARGIN_US = 1_500_000L
        const val DEFAULT_PRESCAN_CAPACITY = 4_096
        const val MAX_PRESCAN_SAMPLES = 500_000
        const val NANOS_PER_MS = 1_000_000.0
        const val MS_PER_SEC = 1_000.0
    }
}
