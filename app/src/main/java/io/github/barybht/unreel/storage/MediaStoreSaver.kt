// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.core.net.toUri
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.engine.FilenameBuilder
import kotlinx.coroutines.withContext
import java.io.IOException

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

        override suspend fun writeFrame(filename: String, bytes: ByteArray): String? {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("MediaStore failed to allocate entry")

            try {
                writeBytesToUri(uri, bytes)
                val publish = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, publish, null, null)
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

        override suspend fun finish(): List<String> = writtenUris.toList()

        override suspend fun abort() {
            // Completed frames are kept or deleted explicitly based on user choice in the cancel dialog.
        }
    }

    private companion object {
        const val TAG = "MediaStoreSaver"
        const val ROOT_RELATIVE_PATH = "Pictures/Unreel"
    }
}
