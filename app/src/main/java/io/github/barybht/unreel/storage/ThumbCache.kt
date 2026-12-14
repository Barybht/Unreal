// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.core.content.FileProvider
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.encoding.ImageFormat
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Abstraction over thumbnail and share-cache storage so ViewModels and pipelines can be tested with fakes.
 */
interface ThumbCacheStore {
    fun createThumbFile(batchId: String, frameIndex: Int): File

    suspend fun loadThumbnail(path: String, reqWidthPx: Int = 512): Bitmap?

    fun clearBatch(batchId: String)

    suspend fun clearAll()

    suspend fun cacheSizeBytes(): Long

    fun createShareSaver(): FrameSaver
}

/**
 * Manages cached browsing thumbnails (~512px JPEG) and transient share files using Android's
 * [BitmapFactory] and [LruCache].
 */
class ThumbCache(private val context: Context, private val dispatchers: DispatcherProvider) : ThumbCacheStore {
    private val thumbsRoot: File = File(context.cacheDir, THUMBS_DIR)

    private val shareRoot: File = File(context.cacheDir, SHARE_DIR)

    private val createdBatchDirs = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private val memoryCache = object : LruCache<String, Bitmap>(CACHE_SIZE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / BYTES_PER_KB).coerceAtLeast(1)
    }

    override fun createThumbFile(batchId: String, frameIndex: Int): File {
        val safeBatch = batchId.replace(SAFE_ID_REGEX, "_")
        val dir = File(thumbsRoot, safeBatch)
        if (createdBatchDirs.add(safeBatch) || !dir.exists()) {
            dir.mkdirs()
        }
        return File(dir, "frame_$frameIndex.jpg")
    }

    /**
     * Loads a thumbnail from memory cache or decodes it from disk using `inSampleSize`.
     */
    override suspend fun loadThumbnail(path: String, reqWidthPx: Int): Bitmap? {
        memoryCache.get(path)?.let { if (!it.isRecycled) return it }
        return withContext(dispatchers.io) {
            val file = File(path)
            if (!file.exists()) return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, reqWidthPx)
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeFile(path, decodeOptions)
            if (bitmap != null) {
                memoryCache.put(path, bitmap)
            }
            bitmap
        }
    }

    override fun clearBatch(batchId: String) {
        val safeBatch = batchId.replace(SAFE_ID_REGEX, "_")
        createdBatchDirs.remove(safeBatch)
        File(thumbsRoot, safeBatch).deleteRecursively()
        memoryCache.evictAll()
    }

    override suspend fun clearAll() {
        withContext(dispatchers.io) {
            createdBatchDirs.clear()
            memoryCache.evictAll()
            ThumbCacheFiles.deleteActiveAndStale(context.cacheDir, thumbsRoot, shareRoot)
        }
    }

    /**
     * Detaches any stale `thumbs/` and `share/` directories left behind by a previous process kill
     * in `< 1 ms` via atomic rename, then removes all detached directories in the background.
     */
    fun cleanupStaleOnStartup() {
        createdBatchDirs.clear()
        memoryCache.evictAll()
        ThumbCacheFiles.detachToStale(context.cacheDir, thumbsRoot, STALE_THUMBS_PREFIX)
        ThumbCacheFiles.detachToStale(context.cacheDir, shareRoot, STALE_SHARE_PREFIX)
        startStaleSweepThread(waitTimeoutMs = 0L)
    }

    /**
     * Synchronously detaches active caches and waits up to [timeoutMs] for disk deletion so files
     * are removed before the OS terminates a closing or swiped-away process without risking ANR.
     */
    fun clearAllBlocking(timeoutMs: Long = TEARDOWN_DELETE_TIMEOUT_MS) {
        createdBatchDirs.clear()
        memoryCache.evictAll()
        ThumbCacheFiles.detachToStale(context.cacheDir, thumbsRoot, STALE_THUMBS_PREFIX)
        ThumbCacheFiles.detachToStale(context.cacheDir, shareRoot, STALE_SHARE_PREFIX)
        startStaleSweepThread(waitTimeoutMs = timeoutMs)
    }

    override suspend fun cacheSizeBytes(): Long = withContext(dispatchers.io) {
        ThumbCacheFiles.directorySize(thumbsRoot) + ThumbCacheFiles.directorySize(shareRoot)
    }

    /**
     * Creates a [FrameSaver] that writes files into `cacheDir/share/` and returns [FileProvider] URIs
     * ready for Android `ACTION_SEND` / `ACTION_SEND_MULTIPLE`.
     */
    override fun createShareSaver(): FrameSaver = ShareCacheSaver(context, shareRoot, dispatchers)

    private fun startStaleSweepThread(waitTimeoutMs: Long) {
        val worker = Thread(
            {
                ThumbCacheFiles.deleteStaleDirectories(context.cacheDir)
            },
            "UnreelCacheCleanup",
        )
        worker.isDaemon = false
        worker.start()
        if (waitTimeoutMs > 0L) {
            runCatching { worker.join(waitTimeoutMs) }
        }
    }

    private fun calculateInSampleSize(rawWidth: Int, rawHeight: Int, reqSize: Int): Int {
        var inSampleSize = 1
        if (rawWidth > reqSize || rawHeight > reqSize) {
            val halfW = rawWidth / 2
            val halfH = rawHeight / 2
            while ((halfW / inSampleSize) >= reqSize && (halfH / inSampleSize) >= reqSize) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private class ShareCacheSaver(
        private val context: Context,
        private val shareRoot: File,
        private val dispatchers: DispatcherProvider,
    ) : FrameSaver {
        override suspend fun beginSession(sanitizedBaseName: String, format: ImageFormat): FrameSaveSession =
            withContext(dispatchers.io) {
                shareRoot.deleteRecursively()
                shareRoot.mkdirs()
                val authority = "${context.packageName}.fileprovider"
                object : FrameSaveSession {
                    override val supportsConcurrentWrites: Boolean = true
                    private val nextOrderIndex = java.util.concurrent.atomic.AtomicInteger(0)
                    private val uris = java.util.Collections.synchronizedList(mutableListOf<Pair<Int, String>>())
                    override val destinationDisplayName: String = sanitizedBaseName

                    override suspend fun writeFrame(filename: String, bytes: ByteArray): String =
                        writeEncodedFrame(filename, bytes, bytes.size).savedUri.orEmpty()

                    override suspend fun writeFrame(filename: String, bytes: ByteArray, length: Int): String =
                        writeEncodedFrame(filename, bytes, length).savedUri.orEmpty()

                    override suspend fun writeEncodedFrame(
                        filename: String,
                        bytes: ByteArray,
                        length: Int,
                        onUriPublished: (String) -> Unit,
                    ): StreamWriteResult = writeEncodedFrame(
                        filename = filename,
                        bytes = bytes,
                        length = length,
                        metadata = FrameWriteMetadata(),
                        onUriPublished = onUriPublished,
                    )

                    override suspend fun writeEncodedFrame(
                        filename: String,
                        bytes: ByteArray,
                        length: Int,
                        metadata: FrameWriteMetadata,
                        onUriPublished: (String) -> Unit,
                    ): StreamWriteResult = withContext(dispatchers.io) {
                        val file = File(shareRoot, filename)
                        try {
                            file.outputStream().use { out ->
                                out.write(bytes, 0, length)
                            }
                        } catch (e: Exception) {
                            file.delete()
                            throw e
                        }
                        val order = metadata.orderIndex ?: nextOrderIndex.getAndIncrement()
                        val uriStr = registerFile(file, order)
                        onUriPublished(uriStr)
                        StreamWriteResult(
                            encoded = true,
                            savedUri = uriStr,
                            bytesWritten = length.toLong(),
                        )
                    }

                    override suspend fun writeFrameStream(
                        filename: String,
                        encodeTo: (java.io.OutputStream) -> Boolean,
                    ): StreamWriteResult = withContext(dispatchers.io) {
                        val file = File(shareRoot, filename)
                        val encoded = try {
                            file.outputStream().buffered(SHARE_STREAM_BUFFER_BYTES).use { out ->
                                encodeTo(out)
                            }
                        } catch (e: Exception) {
                            file.delete()
                            throw e
                        }
                        if (!encoded) {
                            file.delete()
                            return@withContext StreamWriteResult(
                                encoded = false,
                                savedUri = null,
                                bytesWritten = 0L,
                            )
                        }
                        val uriStr = registerFile(file, nextOrderIndex.getAndIncrement())
                        StreamWriteResult(
                            encoded = true,
                            savedUri = uriStr,
                            bytesWritten = file.length(),
                        )
                    }

                    private fun registerFile(file: File, orderIndex: Int): String {
                        val uri: Uri = FileProvider.getUriForFile(context, authority, file)
                        val uriStr = uri.toString()
                        uris.add(orderIndex to uriStr)
                        return uriStr
                    }

                    override suspend fun finish(): List<String> = synchronized(uris) {
                        uris.sortedBy { it.first }.map { it.second }
                    }

                    override suspend fun abort() {
                        shareRoot.deleteRecursively()
                    }
                }
            }

        override suspend fun deleteBatch(uris: List<String>): Int = withContext(dispatchers.io) {
            shareRoot.deleteRecursively()
            uris.size
        }
    }

    private companion object {
        const val THUMBS_DIR = "thumbs"
        const val SHARE_DIR = "share"
        const val STALE_THUMBS_PREFIX = "thumbs_stale_"
        const val STALE_SHARE_PREFIX = "share_stale_"
        const val TEARDOWN_DELETE_TIMEOUT_MS = 300L
        const val CACHE_SIZE_KB = 32 * 1024
        const val BYTES_PER_KB = 1024
        const val SHARE_STREAM_BUFFER_BYTES = 128 * 1024
        val SAFE_ID_REGEX = Regex("""[^A-Za-z0-9_-]""")
    }
}

/**
 * Pure filesystem helpers for atomic cache detachment and stale-directory sweeping.
 */
internal object ThumbCacheFiles {
    private val staleCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private const val STALE_THUMBS_PREFIX = "thumbs_stale_"
    private const val STALE_SHARE_PREFIX = "share_stale_"

    fun detachToStale(cacheDir: File, activeDir: File, stalePrefix: String): File? {
        if (!activeDir.exists()) return null
        val staleDir = File(cacheDir, "$stalePrefix${System.nanoTime()}_${staleCounter.incrementAndGet()}")
        if (activeDir.renameTo(staleDir)) {
            return staleDir
        }
        activeDir.deleteRecursively()
        return null
    }

    fun deleteStaleDirectories(cacheDir: File) {
        val children = cacheDir.listFiles() ?: return
        for (child in children) {
            val name = child.name
            if (name.startsWith(STALE_THUMBS_PREFIX) || name.startsWith(STALE_SHARE_PREFIX)) {
                runCatching { child.deleteRecursively() }
            }
        }
    }

    fun deleteActiveAndStale(cacheDir: File, thumbsRoot: File, shareRoot: File) {
        runCatching { thumbsRoot.deleteRecursively() }
        runCatching { shareRoot.deleteRecursively() }
        deleteStaleDirectories(cacheDir)
    }

    fun directorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
