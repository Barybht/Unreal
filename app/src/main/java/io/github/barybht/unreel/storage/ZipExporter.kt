// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.net.toUri
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.engine.FilenameBuilder
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Streams extracted frames straight into a `MediaStore.Downloads` ZIP archive using [ZipEntry.STORED]
 * (no re-compression since PNG/JPEG/WebP are already compressed) with zero temporary archive file copy.
 */
class ZipExporter(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
) : FrameSaver {
    private val resolver: ContentResolver
        get() = context.contentResolver

    override suspend fun beginSession(sanitizedBaseName: String, format: ImageFormat): FrameSaveSession =
        withContext(dispatchers.io) {
            val zipFilename = FilenameBuilder.buildZipFilename(sanitizedBaseName)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, zipFilename)
                put(MediaStore.Downloads.MIME_TYPE, ZIP_MIME_TYPE)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Unreel/")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Failed to create Downloads ZIP entry")
            val rawOut = resolver.openOutputStream(uri)
                ?: run {
                    runCatching { resolver.delete(uri, null, null) }
                    throw IOException("Failed to open Downloads ZIP output stream")
                }

            ZipSession(
                resolver = resolver,
                zipUri = uri,
                zipOut = ZipOutputStream(rawOut.buffered(ZIP_STREAM_BUFFER_BYTES)),
                destinationDisplayName = zipFilename,
                logger = logger,
            )
        }

    override suspend fun deleteBatch(uris: List<String>): Int = withContext(dispatchers.io) {
        var deleted = 0
        for (uriString in uris) {
            deleted += runCatching { resolver.delete(uriString.toUri(), null, null) }.getOrDefault(0)
        }
        deleted
    }

    private class ZipSession(
        private val resolver: ContentResolver,
        private val zipUri: Uri,
        private val zipOut: ZipOutputStream,
        override val destinationDisplayName: String,
        private val logger: Logger,
    ) : FrameSaveSession {
        private var closed = false
        private val crc = CRC32()

        override suspend fun writeFrame(filename: String, bytes: ByteArray): String? =
            writeFrame(filename, bytes, bytes.size)

        override suspend fun writeFrame(filename: String, bytes: ByteArray, length: Int): String? {
            crc.reset()
            crc.update(bytes, 0, length)
            val entry = ZipEntry(filename).apply {
                method = ZipEntry.STORED
                size = length.toLong()
                compressedSize = length.toLong()
                this.crc = this@ZipSession.crc.value
            }
            zipOut.putNextEntry(entry)
            zipOut.write(bytes, 0, length)
            zipOut.closeEntry()
            return null
        }

        override suspend fun finish(): List<String> {
            if (!closed) {
                closed = true
                zipOut.close()
                val publish = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(zipUri, publish, null, null)
            }
            return listOf(zipUri.toString())
        }

        override suspend fun abort() {
            if (!closed) {
                closed = true
                runCatching { zipOut.close() }
                runCatching { resolver.delete(zipUri, null, null) }
                    .onFailure { logger.warn(TAG, "Failed to clean up aborted ZIP entry", it) }
            }
        }
    }

    private companion object {
        const val TAG = "ZipExporter"
        const val ZIP_MIME_TYPE = "application/zip"
        const val ZIP_STREAM_BUFFER_BYTES = 128 * 1024
    }
}
