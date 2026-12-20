// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.storage

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.coroutineContext

enum class VideoLibraryAccess {
    FULL,
    PARTIAL,
    DENIED,
}

data class DeviceVideoItem(
    val id: Long,
    val uriString: String,
    val displayName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val width: Int,
    val height: Int,
    val bucketId: String,
    val folderName: String,
)

data class VideoFolder(val bucketId: String, val name: String, val videoCount: Int)

data class VideoLibrarySnapshot(
    val access: VideoLibraryAccess,
    val videos: List<DeviceVideoItem>,
    val folders: List<VideoFolder>,
)

interface VideoLibraryRepository {
    fun currentAccess(): VideoLibraryAccess

    suspend fun loadVideos(): VideoLibrarySnapshot

    suspend fun loadThumbnail(videoId: Long, uriString: String): Bitmap?
}

/**
 * Pure helper aggregating [videos] into sorted [VideoFolder] entries.
 */
internal fun buildVideoFolders(videos: List<DeviceVideoItem>): List<VideoFolder> {
    if (videos.isEmpty()) return emptyList()
    val grouped = LinkedHashMap<String, MutableList<DeviceVideoItem>>()
    videos.forEach { video ->
        grouped.getOrPut(video.bucketId) { mutableListOf() }.add(video)
    }
    return grouped.entries.map { (bucketId, items) ->
        val name = items.firstOrNull { it.folderName.isNotBlank() }?.folderName.orEmpty()
        VideoFolder(
            bucketId = bucketId,
            name = name,
            videoCount = items.size,
        )
    }.sortedWith(
        compareByDescending<VideoFolder> { it.videoCount }
            .thenBy { it.name.lowercase() },
    )
}

/**
 * Resolves a human-readable folder name from `BUCKET_DISPLAY_NAME` or `RELATIVE_PATH`.
 */
internal fun resolveFolderName(bucketDisplayName: String?, relativePath: String?): String {
    val bucket = bucketDisplayName?.trim().orEmpty()
    if (bucket.isNotEmpty()) return bucket
    val pathSegments = relativePath
        ?.trim()
        ?.trim('/')
        ?.split('/')
        ?.filter { it.isNotBlank() }
        .orEmpty()
    return pathSegments.lastOrNull().orEmpty()
}

/**
 * Queries all device videos indexed by [MediaStore.Video] across external volumes and
 * loads bounded, cancellable thumbnails.
 */
class MediaStoreVideoLibraryRepository(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
) : VideoLibraryRepository {
    private val thumbCache = object : LruCache<Long, Bitmap>(MAX_THUMB_CACHE_BYTES) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }
    private val thumbSemaphore = Semaphore(THUMB_LOAD_CONCURRENCY)

    override fun currentAccess(): VideoLibraryAccess = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
            when {
                hasPermission(Manifest.permission.READ_MEDIA_VIDEO) -> VideoLibraryAccess.FULL
                hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> VideoLibraryAccess.PARTIAL
                else -> VideoLibraryAccess.DENIED
            }
        }

        Build.VERSION.SDK_INT == Build.VERSION_CODES.TIRAMISU -> {
            if (hasPermission(Manifest.permission.READ_MEDIA_VIDEO)) {
                VideoLibraryAccess.FULL
            } else {
                VideoLibraryAccess.DENIED
            }
        }

        else -> {
            if (hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                VideoLibraryAccess.FULL
            } else {
                VideoLibraryAccess.DENIED
            }
        }
    }

    override suspend fun loadVideos(): VideoLibrarySnapshot = withContext(dispatchers.io) {
        val access = currentAccess()
        if (access == VideoLibraryAccess.DENIED) {
            return@withContext VideoLibrarySnapshot(
                access = access,
                videos = emptyList(),
                folders = emptyList(),
            )
        }

        val collectionUri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.BUCKET_ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.RELATIVE_PATH,
        )
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            "${MediaStore.MediaColumns.IS_PENDING} = 0 AND ${MediaStore.MediaColumns.IS_TRASHED} = 0"
        } else {
            "${MediaStore.MediaColumns.IS_PENDING} = 0"
        }
        val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC, ${MediaStore.MediaColumns._ID} DESC"

        val items = queryVideos(collectionUri, projection, selection, sortOrder)
        VideoLibrarySnapshot(
            access = access,
            videos = items,
            folders = buildVideoFolders(items),
        )
    }

    override suspend fun loadThumbnail(videoId: Long, uriString: String): Bitmap? = withContext(dispatchers.io) {
        thumbCache.get(videoId)?.let { cached ->
            if (!cached.isRecycled) return@withContext cached
        }
        coroutineContext.ensureActive()

        thumbSemaphore.withPermit {
            thumbCache.get(videoId)?.let { cached ->
                if (!cached.isRecycled) return@withPermit cached
            }
            coroutineContext.ensureActive()

            val uri = uriString.toUri()
            val loaded = loadViaContentResolver(uri) ?: loadViaRetriever(uri)
            if (loaded != null) {
                thumbCache.put(videoId, loaded)
            }
            loaded
        }
    }

    private fun queryVideos(
        collectionUri: Uri,
        projection: Array<String>,
        selection: String,
        sortOrder: String,
    ): List<DeviceVideoItem> {
        val items = mutableListOf<DeviceVideoItem>()
        try {
            context.contentResolver.query(
                collectionUri,
                projection,
                selection,
                null,
                sortOrder,
            )?.use { cursor ->
                val cols = CursorColumns(cursor)
                while (cursor.moveToNext()) {
                    readRow(cursor, cols, collectionUri)?.let(items::add)
                }
            }
        } catch (e: SecurityException) {
            logger.warn(TAG, "Permission denied while querying MediaStore videos", e)
        } catch (e: IllegalArgumentException) {
            logger.warn(TAG, "Invalid MediaStore video query", e)
        }
        return items
    }

    private fun readRow(cursor: Cursor, cols: CursorColumns, collectionUri: Uri): DeviceVideoItem? {
        if (cols.id < 0) return null
        val id = cursor.getLong(cols.id)
        val uriString = ContentUris.withAppendedId(collectionUri, id).toString()
        val displayName = cols.displayName.takeIf { it >= 0 }?.let { cursor.getString(it) }?.trim().orEmpty()
        val durationMs = cols.duration.takeIf { it >= 0 }?.let { cursor.getLong(it) }?.coerceAtLeast(0L) ?: 0L
        val sizeBytes = cols.size.takeIf { it >= 0 }?.let { cursor.getLong(it) }?.coerceAtLeast(0L) ?: 0L
        val rawModified = cols.dateModified.takeIf { it >= 0 }?.let { cursor.getLong(it) }?.coerceAtLeast(0L) ?: 0L
        val rawAdded = cols.dateAdded.takeIf { it >= 0 }?.let { cursor.getLong(it) }?.coerceAtLeast(0L) ?: 0L
        val dateModified = if (rawModified > 0L) rawModified else rawAdded
        val width = cols.width.takeIf { it >= 0 }?.let { cursor.getInt(it) }?.coerceAtLeast(0) ?: 0
        val height = cols.height.takeIf { it >= 0 }?.let { cursor.getInt(it) }?.coerceAtLeast(0) ?: 0
        val rawBucketName = cols.bucketName.takeIf { it >= 0 }?.let { cursor.getString(it) }
        val rawRelativePath = cols.relativePath.takeIf { it >= 0 }?.let { cursor.getString(it) }
        val folderName = resolveFolderName(rawBucketName, rawRelativePath)
        val bucketId = cols.bucketId
            .takeIf { it >= 0 }
            ?.let { cursor.getString(it) }
            ?.takeIf { it.isNotBlank() }
            ?: "folder:$folderName"

        return DeviceVideoItem(
            id = id,
            uriString = uriString,
            displayName = displayName,
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            dateModifiedSec = dateModified,
            width = width,
            height = height,
            bucketId = bucketId,
            folderName = folderName,
        )
    }

    private suspend fun loadViaContentResolver(uri: Uri): Bitmap? {
        val signal = CancellationSignal()
        val jobHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                signal.cancel()
            }
        }
        return try {
            context.contentResolver.loadThumbnail(uri, Size(THUMB_SIZE_PX, THUMB_SIZE_PX), signal)
        } catch (e: OperationCanceledException) {
            throw CancellationException("Thumbnail load cancelled", e)
        } catch (e: IOException) {
            logger.debug(TAG, "ContentResolver.loadThumbnail failed for $uri: ${e.message}")
            null
        } catch (e: SecurityException) {
            logger.debug(TAG, "ContentResolver.loadThumbnail denied for $uri: ${e.message}")
            null
        } catch (e: IllegalArgumentException) {
            logger.debug(TAG, "ContentResolver.loadThumbnail invalid arg for $uri: ${e.message}")
            null
        } finally {
            jobHandle?.dispose()
        }
    }

    private fun loadViaRetriever(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val params = MediaMetadataRetriever.BitmapParams().apply {
                    preferredConfig = Bitmap.Config.ARGB_8888
                }
                retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    THUMB_SIZE_PX,
                    THUMB_SIZE_PX,
                    params,
                )
            } else {
                retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    THUMB_SIZE_PX,
                    THUMB_SIZE_PX,
                )
            }
            if (raw != null && raw.config == Bitmap.Config.HARDWARE) {
                val copy = raw.copy(Bitmap.Config.ARGB_8888, false)
                raw.recycle()
                copy
            } else {
                raw
            }
        } catch (e: IOException) {
            logger.debug(TAG, "Retriever thumbnail failed for $uri: ${e.message}")
            null
        } catch (e: SecurityException) {
            logger.debug(TAG, "Retriever thumbnail denied for $uri: ${e.message}")
            null
        } catch (e: IllegalArgumentException) {
            logger.debug(TAG, "Retriever thumbnail invalid source for $uri: ${e.message}")
            null
        } catch (e: IllegalStateException) {
            logger.debug(TAG, "Retriever thumbnail state error for $uri: ${e.message}")
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private class CursorColumns(cursor: Cursor) {
        val id = cursor.getColumnIndex(MediaStore.Video.Media._ID)
        val displayName = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
        val duration = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
        val size = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
        val dateModified = cursor.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
        val dateAdded = cursor.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
        val width = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
        val height = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
        val bucketId = cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_ID)
        val bucketName = cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
        val relativePath = cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
    }

    private companion object {
        const val TAG = "VideoLibraryRepo"
        const val THUMB_SIZE_PX = 320
        const val THUMB_LOAD_CONCURRENCY = 4
        const val MAX_THUMB_CACHE_BYTES = 16 * 1024 * 1024
    }
}
