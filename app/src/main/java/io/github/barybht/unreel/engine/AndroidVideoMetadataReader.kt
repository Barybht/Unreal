// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.net.toUri
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.ExtractError
import io.github.barybht.unreel.core.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Android platform [VideoMetadataReader] combining [MediaMetadataRetriever] and [MediaExtractor]
 * to extract resolution, rotation, duration, exact frame rate, codec, frame count, and HDR status.
 */
class AndroidVideoMetadataReader(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
) : VideoMetadataReader {
    override suspend fun read(uriString: String): MetadataResult = withContext(dispatchers.io) {
        val uri = uriString.toUri()
        val displayName = queryDisplayName(uri)
        val trackMeta = inspectVideoTrack(uri)
        if (trackMeta is TrackInspectResult.Failure) {
            return@withContext MetadataResult.Failure(trackMeta.error)
        }
        val track = (trackMeta as TrackInspectResult.Success).info

        val retriever = MediaMetadataRetriever()
        var pfd: ParcelFileDescriptor? = null
        try {
            val openedDirectly = runCatching {
                retriever.setDataSource(context, uri)
                true
            }.getOrDefault(false)
            if (!openedDirectly) {
                val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
                    ?: return@withContext MetadataResult.Failure(ExtractError.UnsupportedVideo)
                pfd = descriptor
                retriever.setDataSource(descriptor.fileDescriptor)
            }
            val width = retriever.extractInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: track.width
            val height = retriever.extractInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: track.height
            val rotation = retriever.extractInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0
            val durationMs = retriever.extractLong(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: track.durationMs
            val frameCount = retriever.extractInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
            val mimeType =
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                    ?: track.mimeType
            val isHdr = detectHdr(retriever, track.colorTransfer)

            if (width <= 0 || height <= 0 || durationMs <= 0L) {
                return@withContext MetadataResult.Failure(ExtractError.UnsupportedVideo)
            }

            val fps = resolveFps(track.fps, frameCount, durationMs)
            val poster = extractPoster(retriever)

            val info = VideoInfo(
                uriString = uriString,
                displayName = displayName,
                width = width,
                height = height,
                rotationDegrees = rotation,
                durationMs = durationMs,
                fps = fps,
                codec = friendlyCodecName(track.mimeType),
                mimeType = mimeType,
                frameCount = frameCount?.takeIf { it > 0 },
                isHdr = isHdr,
            )
            MetadataResult.Success(video = info, poster = poster)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            logger.warn(TAG, "Protected or inaccessible video", e)
            MetadataResult.Failure(ExtractError.ProtectedContent)
        } catch (e: IOException) {
            logger.warn(TAG, "IO failure reading video metadata", e)
            MetadataResult.Failure(ExtractError.UnsupportedVideo)
        } catch (e: Exception) {
            logger.warn(TAG, "Failed to read video metadata", e)
            MetadataResult.Failure(ExtractError.UnsupportedVideo)
        } finally {
            runCatching { retriever.release() }
            runCatching { pfd?.close() }
        }
    }

    private fun inspectVideoTrack(uri: Uri): TrackInspectResult {
        val extractor = MediaExtractor()
        var pfd: ParcelFileDescriptor? = null
        return try {
            val openedDirectly = runCatching {
                extractor.setDataSource(context, uri, null)
                true
            }.getOrDefault(false)
            if (!openedDirectly) {
                val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
                    ?: return TrackInspectResult.Failure(ExtractError.UnsupportedVideo)
                pfd = descriptor
                extractor.setDataSource(descriptor.fileDescriptor)
            }
            if (!extractor.psshInfo.isNullOrEmpty()) {
                return TrackInspectResult.Failure(ExtractError.ProtectedContent)
            }
            findFirstVideoTrack(extractor)
        } catch (e: SecurityException) {
            logger.warn(TAG, "Security error inspecting video track", e)
            TrackInspectResult.Failure(ExtractError.ProtectedContent)
        } catch (e: IOException) {
            logger.warn(TAG, "IO error inspecting video track", e)
            TrackInspectResult.Failure(ExtractError.UnsupportedVideo)
        } catch (e: Exception) {
            logger.warn(TAG, "Invalid media source", e)
            TrackInspectResult.Failure(ExtractError.UnsupportedVideo)
        } finally {
            runCatching { extractor.release() }
            runCatching { pfd?.close() }
        }
    }

    private fun findFirstVideoTrack(extractor: MediaExtractor): TrackInspectResult {
        val videoTrackIndex = (0 until extractor.trackCount).firstOrNull { idx ->
            extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith(VIDEO_MIME_PREFIX) == true
        } ?: return TrackInspectResult.Failure(ExtractError.UnsupportedVideo)

        val format = extractor.getTrackFormat(videoTrackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
        extractor.selectTrack(videoTrackIndex)
        if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
            return TrackInspectResult.Failure(ExtractError.ProtectedContent)
        }
        val width = format.getIntOrNull(MediaFormat.KEY_WIDTH) ?: 0
        val height = format.getIntOrNull(MediaFormat.KEY_HEIGHT) ?: 0
        val durationUs = format.getLongOrNull(MediaFormat.KEY_DURATION) ?: 0L
        val fps = format.getFrameRateOrNull()
        val colorTransfer = format.getIntOrNull(MediaFormat.KEY_COLOR_TRANSFER)
        return TrackInspectResult.Success(
            TrackInfo(
                mimeType = mime,
                width = width,
                height = height,
                durationMs = durationUs / MICROS_PER_MILLI,
                fps = fps,
                colorTransfer = colorTransfer,
            ),
        )
    }

    private fun queryDisplayName(uri: Uri): String {
        val fromCursor = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) cursor.getString(nameIndex) else null
            }
        }.getOrNull()
        return fromCursor?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: DEFAULT_DISPLAY_NAME
    }

    private fun extractPoster(retriever: MediaMetadataRetriever): Bitmap? = runCatching {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val params = MediaMetadataRetriever.BitmapParams().apply {
                preferredConfig = Bitmap.Config.ARGB_8888
            }
            retriever.getScaledFrameAtTime(
                0L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                POSTER_MAX_DIM_PX,
                POSTER_MAX_DIM_PX,
                params,
            )
        } else {
            retriever.getScaledFrameAtTime(
                0L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                POSTER_MAX_DIM_PX,
                POSTER_MAX_DIM_PX,
            )
        }
        if (raw != null && raw.config == Bitmap.Config.HARDWARE) {
            val copy = raw.copy(Bitmap.Config.ARGB_8888, false)
            raw.recycle()
            copy
        } else {
            raw
        }
    }.getOrNull()

    private fun detectHdr(retriever: MediaMetadataRetriever, trackTransfer: Int?): Boolean {
        val transferFromRetriever = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            retriever.extractInt(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)
        } else {
            null
        }
        val transfer = transferFromRetriever ?: trackTransfer
        return transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG
    }

    private fun resolveFps(trackFps: Double?, frameCount: Int?, durationMs: Long): Double {
        if (trackFps != null && trackFps > 0.0) return trackFps
        if (frameCount != null && frameCount > 0 && durationMs > 0L) {
            return frameCount.toDouble() / (durationMs.toDouble() / MILLIS_PER_SECOND)
        }
        return FALLBACK_FPS
    }

    private fun friendlyCodecName(mime: String): String = when (mime.lowercase()) {
        "video/avc" -> "H.264"
        "video/hevc" -> "HEVC"
        "video/av01" -> "AV1"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/x-vnd.on2.vp8" -> "VP8"
        "video/mp4v-es" -> "MPEG-4"
        else -> mime.removePrefix(VIDEO_MIME_PREFIX).uppercase().ifBlank { "VIDEO" }
    }

    private fun MediaMetadataRetriever.extractInt(key: Int): Int? = extractMetadata(key)?.toIntOrNull()

    private fun MediaMetadataRetriever.extractLong(key: Int): Long? = extractMetadata(key)?.toLongOrNull()

    private fun MediaFormat.getIntOrNull(key: String): Int? =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null

    private fun MediaFormat.getLongOrNull(key: String): Long? =
        if (containsKey(key)) runCatching { getLong(key) }.getOrNull() else null

    private fun MediaFormat.getFrameRateOrNull(): Double? {
        if (!containsKey(MediaFormat.KEY_FRAME_RATE)) return null
        val asFloat = runCatching { getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }.getOrNull()
        if (asFloat != null && asFloat > 0.0) return asFloat
        return runCatching { getInteger(MediaFormat.KEY_FRAME_RATE).toDouble() }.getOrNull()
    }

    private data class TrackInfo(
        val mimeType: String,
        val width: Int,
        val height: Int,
        val durationMs: Long,
        val fps: Double?,
        val colorTransfer: Int?,
    )

    private sealed interface TrackInspectResult {
        data class Success(val info: TrackInfo) : TrackInspectResult

        data class Failure(val error: ExtractError) : TrackInspectResult
    }

    private companion object {
        const val TAG = "VideoMetadataReader"
        const val VIDEO_MIME_PREFIX = "video/"
        const val DEFAULT_DISPLAY_NAME = "video"
        const val POSTER_MAX_DIM_PX = 960
        const val MICROS_PER_MILLI = 1_000L
        const val MILLIS_PER_SECOND = 1_000.0
        const val FALLBACK_FPS = 30.0
    }
}
