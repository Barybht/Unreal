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
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

/**
 * Saves extracted frames directly into `Pictures/Unreel/<video-name>/` via Android's [MediaStore]
 * using `IS_PENDING` without requiring any runtime storage permission (API 29+).
 */
class MediaStoreSaver(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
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
                logger = logger,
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
        private val logger: Logger,
    ) : FrameSaveSession {
        private val writtenUris = mutableListOf<String>()
        private var perfCount = 0
        private var insertTotalNs = 0L
        private var streamTotalNs = 0L
        private var publishTotalNs = 0L
        private var bytesTotal = 0L

        override suspend fun writeFrame(filename: String, bytes: ByteArray): String? {
            val debug = BuildConfig.DEBUG
            val t0 = if (debug) System.nanoTime() else 0L
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("MediaStore failed to allocate entry")
            val t1 = if (debug) System.nanoTime() else 0L

            try {
                writeBytesToUri(uri, bytes)
                val t2 = if (debug) System.nanoTime() else 0L
                val publish = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, publish, null, null)
                if (debug) {
                    val t3 = System.nanoTime()
                    perfCount++
                    insertTotalNs += (t1 - t0)
                    streamTotalNs += (t2 - t1)
                    publishTotalNs += (t3 - t2)
                    bytesTotal += bytes.size
                }
                val uriStr = uri.toString()
                writtenUris.add(uriStr)
                return uriStr
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                logger.warn(TAG, "Cleaned up pending MediaStore entry after write failure", e)
                throw e
            }
        }

        private fun writeBytesToUri(uri: Uri, bytes: ByteArray) {
            val stream = resolver.openOutputStream(uri)
                ?: throw IOException("Failed to open MediaStore output stream")
            stream.buffered().use { out -> out.write(bytes) }
        }

        override suspend fun finish(): List<String> {
            logPerfSummary("FINISH")
            return writtenUris.toList()
        }

        override suspend fun abort() {
            logPerfSummary("ABORT")
            // Completed frames are kept or deleted explicitly based on user choice in the cancel dialog.
        }

        private fun logPerfSummary(outcome: String) {
            if (!BuildConfig.DEBUG || perfCount == 0) return
            val div = perfCount.coerceAtLeast(1)
            val totalNs = insertTotalNs + streamTotalNs + publishTotalNs
            PerfLogStore.log(
                logger,
                String.format(
                    Locale.US,
                    "MEDIASTORE_SUMMARY outcome=%s frames=%d totalMs=%.0f(avg=%.1fms) | " +
                        "insertMs=%.0f(avg=%.1fms) streamMs=%.0f(avg=%.1fms) publishMs=%.0f(avg=%.1fms) | outMB=%.1f",
                    outcome,
                    perfCount,
                    totalNs / NANOS_PER_MS,
                    (totalNs / div) / NANOS_PER_MS,
                    insertTotalNs / NANOS_PER_MS,
                    (insertTotalNs / div) / NANOS_PER_MS,
                    streamTotalNs / NANOS_PER_MS,
                    (streamTotalNs / div) / NANOS_PER_MS,
                    publishTotalNs / NANOS_PER_MS,
                    (publishTotalNs / div) / NANOS_PER_MS,
                    bytesTotal / BYTES_PER_MB,
                ),
            )
        }
    }

    private companion object {
        const val TAG = "MediaStoreSaver"
        const val ROOT_RELATIVE_PATH = "Pictures/Unreel"
        const val NANOS_PER_MS = 1_000_000.0
        const val BYTES_PER_MB = 1024.0 * 1024.0
    }
}
