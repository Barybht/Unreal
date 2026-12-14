// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.core.net.toUri
import io.github.barybht.unreel.BuildConfig
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.core.PerfLogStore
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.engine.FilenameBuilder
import io.github.barybht.unreel.engine.TimedOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Saves extracted frames directly into `Pictures/Unreel/<video-name>/` via Android's [MediaStore]
 * using `IS_PENDING` without requiring any runtime storage permission (API 29+).
 *
 * Supports concurrent writes on [DispatcherProvider.io] bounded to at most [maxConcurrentWriters]
 * in-flight MediaStore entries so CPU encoding across all workers overlaps cleanly with
 * `MediaProvider` IPC without temporary cache staging or exhausting FUSE writer threads.
 */
class MediaStoreSaver(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
    private val maxConcurrentWriters: Int = MAX_CONCURRENT_WRITERS,
) : FrameSaver {
    private val resolver: ContentResolver
        get() = context.contentResolver

    override suspend fun beginSession(sanitizedBaseName: String, format: ImageFormat): FrameSaveSession =
        withContext(dispatchers.io) {
            val folderName = FilenameBuilder.resolveUniqueFolderName(sanitizedBaseName) { candidate ->
                folderHasEntries(candidate)
            }
            val relativePath = "$ROOT_RELATIVE_PATH/$folderName/"
            MediaStoreSession(
                resolver = resolver,
                relativePath = relativePath,
                destinationDisplayName = "$ROOT_RELATIVE_PATH/$folderName",
                format = format,
                dispatchers = dispatchers,
                logger = logger,
                maxConcurrentWriters = maxConcurrentWriters.coerceAtLeast(1),
            )
        }

    override suspend fun deleteBatch(uris: List<String>): Int = withContext(dispatchers.io) {
        var deleted = 0
        for (uriString in uris) {
            val count = runCatching { resolver.delete(uriString.toUri(), null, null) }.getOrDefault(0)
            deleted += count
        }
        deleted
    }

    private fun folderHasEntries(folderName: String): Boolean {
        val targetPath = "$ROOT_RELATIVE_PATH/$folderName/"
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} = ?"
        val args = arrayOf(targetPath)
        return runCatching {
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                null,
            )?.use { cursor -> cursor.moveToFirst() } ?: false
        }.getOrDefault(false)
    }

    private class MediaStoreSession(
        private val resolver: ContentResolver,
        private val relativePath: String,
        override val destinationDisplayName: String,
        private val format: ImageFormat,
        private val dispatchers: DispatcherProvider,
        private val logger: Logger,
        maxConcurrentWriters: Int,
    ) : FrameSaveSession {
        override val supportsConcurrentWrites: Boolean = true

        private val writeSemaphore = Semaphore(permits = maxConcurrentWriters)
        private val writtenUris = Collections.synchronizedList(mutableListOf<String>())
        private val perfCount = AtomicInteger(0)
        private val insertTotalNs = AtomicLong(0L)
        private val streamTotalNs = AtomicLong(0L)
        private val publishTotalNs = AtomicLong(0L)
        private val bytesTotal = AtomicLong(0L)

        override suspend fun writeFrame(filename: String, bytes: ByteArray): String? =
            writeEncodedFrame(filename, bytes, bytes.size).savedUri

        override suspend fun writeFrame(filename: String, bytes: ByteArray, length: Int): String? =
            writeEncodedFrame(filename, bytes, length).savedUri

        override suspend fun writeEncodedFrame(
            filename: String,
            bytes: ByteArray,
            length: Int,
            onUriPublished: (String) -> Unit,
        ): StreamWriteResult = withContext(dispatchers.io) {
            val debug = BuildConfig.DEBUG
            val waitStartNs = if (debug) System.nanoTime() else 0L
            writeSemaphore.withPermit {
                currentCoroutineContext().ensureActive()
                val t0 = if (debug) System.nanoTime() else 0L
                val waitNs = if (debug) t0 - waitStartNs else 0L
                val uri = insertPendingEntry(filename)
                val t1 = if (debug) System.nanoTime() else 0L
                val insertNs = if (debug) t1 - t0 else 0L

                try {
                    writeSliceToUri(uri, bytes, length)
                    val t2 = if (debug) System.nanoTime() else 0L
                    val streamNs = if (debug) t2 - t1 else 0L
                    currentCoroutineContext().ensureActive()
                    publishEntry(uri)
                    val publishNs = if (debug) System.nanoTime() - t2 else 0L
                    val uriStr = uri.toString()
                    writtenUris.add(uriStr)
                    onUriPublished(uriStr)
                    if (debug) {
                        recordPerf(insertNs, streamNs, publishNs, length.toLong())
                    }
                    StreamWriteResult(
                        encoded = true,
                        savedUri = uriStr,
                        bytesWritten = length.toLong(),
                        encodeNs = 0L,
                        waitNs = waitNs,
                        writeNs = insertNs + streamNs + publishNs,
                    )
                } catch (e: CancellationException) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                } catch (e: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    logger.warn(TAG, "Cleaned up pending MediaStore entry after write failure", e)
                    throw e
                }
            }
        }

        override suspend fun writeFrameStream(
            filename: String,
            encodeTo: (OutputStream) -> Boolean,
        ): StreamWriteResult = withContext(dispatchers.io) {
            val debug = BuildConfig.DEBUG
            val waitStartNs = if (debug) System.nanoTime() else 0L
            writeSemaphore.withPermit {
                currentCoroutineContext().ensureActive()
                val t0 = if (debug) System.nanoTime() else 0L
                val waitNs = if (debug) t0 - waitStartNs else 0L
                val uri = insertPendingEntry(filename)
                val t1 = if (debug) System.nanoTime() else 0L
                val insertNs = if (debug) t1 - t0 else 0L

                try {
                    val streamStats = streamEncodedBytes(uri, encodeTo, debug)
                    if (!streamStats.encoded) {
                        runCatching { resolver.delete(uri, null, null) }
                        return@withPermit StreamWriteResult(
                            encoded = false,
                            savedUri = null,
                            bytesWritten = 0L,
                            encodeNs = streamStats.encodeNs,
                            waitNs = waitNs,
                            writeNs = insertNs + streamStats.streamWriteNs,
                        )
                    }
                    currentCoroutineContext().ensureActive()
                    val tPub0 = if (debug) System.nanoTime() else 0L
                    publishEntry(uri)
                    val publishNs = if (debug) System.nanoTime() - tPub0 else 0L
                    val uriStr = uri.toString()
                    writtenUris.add(uriStr)
                    if (debug) {
                        recordPerf(insertNs, streamStats.streamWriteNs, publishNs, streamStats.bytesWritten)
                    }
                    StreamWriteResult(
                        encoded = true,
                        savedUri = uriStr,
                        bytesWritten = streamStats.bytesWritten,
                        encodeNs = streamStats.encodeNs,
                        waitNs = waitNs,
                        writeNs = insertNs + streamStats.streamWriteNs + publishNs,
                    )
                } catch (e: CancellationException) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                } catch (e: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    logger.warn(TAG, "Cleaned up pending MediaStore entry after write failure", e)
                    throw e
                }
            }
        }

        private fun insertPendingEntry(filename: String): Uri {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            return resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("MediaStore failed to allocate entry")
        }

        private fun writeSliceToUri(uri: Uri, bytes: ByteArray, length: Int) {
            val rawStream = resolver.openOutputStream(uri)
                ?: throw IOException("Failed to open MediaStore output stream")
            rawStream.use { out ->
                var offset = 0
                while (offset < length) {
                    val chunk = minOf(STREAM_BUFFER_BYTES, length - offset)
                    out.write(bytes, offset, chunk)
                    offset += chunk
                }
            }
        }

        private fun streamEncodedBytes(uri: Uri, encodeTo: (OutputStream) -> Boolean, debug: Boolean): StreamStats {
            val rawStream = resolver.openOutputStream(uri)
                ?: throw IOException("Failed to open MediaStore output stream")
            val timed = if (debug) TimedOutputStream(rawStream) else null
            val targetStream = timed ?: rawStream
            val totalStartNs = if (debug) System.nanoTime() else 0L
            val encoded = BufferedOutputStream(targetStream, STREAM_BUFFER_BYTES).use { buffered ->
                encodeTo(buffered)
            }
            if (!debug || timed == null) {
                return StreamStats(encoded = encoded, bytesWritten = 0L, encodeNs = 0L, streamWriteNs = 0L)
            }
            val totalNs = System.nanoTime() - totalStartNs
            val writeNs = timed.writeNs
            val encodeNs = (totalNs - writeNs).coerceAtLeast(0L)
            return StreamStats(
                encoded = encoded,
                bytesWritten = timed.bytesWritten,
                encodeNs = encodeNs,
                streamWriteNs = writeNs,
            )
        }

        private fun publishEntry(uri: Uri) {
            val publish = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(uri, publish, null, null)
        }

        private fun recordPerf(insertNs: Long, streamNs: Long, publishNs: Long, bytes: Long) {
            perfCount.incrementAndGet()
            insertTotalNs.addAndGet(insertNs)
            streamTotalNs.addAndGet(streamNs)
            publishTotalNs.addAndGet(publishNs)
            bytesTotal.addAndGet(bytes)
        }

        override suspend fun finish(): List<String> {
            logPerfSummary("FINISH")
            return synchronized(writtenUris) { writtenUris.toList() }
        }

        override suspend fun abort() {
            logPerfSummary("ABORT")
            // Completed frames are kept or deleted explicitly based on user choice in the cancel dialog.
        }

        private fun logPerfSummary(outcome: String) {
            val count = perfCount.get()
            if (!BuildConfig.DEBUG || count == 0) return
            val div = count.coerceAtLeast(1)
            val insertNs = insertTotalNs.get()
            val streamNs = streamTotalNs.get()
            val publishNs = publishTotalNs.get()
            val totalNs = insertNs + streamNs + publishNs
            PerfLogStore.log(
                logger,
                String.format(
                    Locale.US,
                    "MEDIASTORE_SUMMARY outcome=%s frames=%d totalMs=%.0f(avg=%.1fms) | " +
                        "insertMs=%.0f(avg=%.1fms) streamMs=%.0f(avg=%.1fms) publishMs=%.0f(avg=%.1fms) | outMB=%.1f",
                    outcome,
                    count,
                    totalNs / NANOS_PER_MS,
                    (totalNs / div) / NANOS_PER_MS,
                    insertNs / NANOS_PER_MS,
                    (insertNs / div) / NANOS_PER_MS,
                    streamNs / NANOS_PER_MS,
                    (streamNs / div) / NANOS_PER_MS,
                    publishNs / NANOS_PER_MS,
                    (publishNs / div) / NANOS_PER_MS,
                    bytesTotal.get() / BYTES_PER_MB,
                ),
            )
        }

        private data class StreamStats(
            val encoded: Boolean,
            val bytesWritten: Long,
            val encodeNs: Long,
            val streamWriteNs: Long,
        )
    }

    private companion object {
        const val TAG = "MediaStoreSaver"
        const val ROOT_RELATIVE_PATH = "Pictures/Unreel"
        const val MAX_CONCURRENT_WRITERS = 3
        const val STREAM_BUFFER_BYTES = 128 * 1024
        const val NANOS_PER_MS = 1_000_000.0
        const val BYTES_PER_MB = 1024.0 * 1024.0
    }
}
