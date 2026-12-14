// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.storage

import io.github.barybht.unreel.encoding.ImageFormat

/**
 * Active output session created by a [FrameSaver].
 */
interface FrameSaveSession {
    val destinationDisplayName: String

    /** Writes an already-encoded image file and returns its content URI string if individual files are created. */
    suspend fun writeFrame(filename: String, bytes: ByteArray): String?

    /** Finalizes the output (e.g. clears IS_PENDING on ZIP) and returns the saved content URI(s). */
    suspend fun finish(): List<String>

    /** Cleans up any unfinished pending entry on error or cancellation. */
    suspend fun abort()
}

/**
 * Abstraction for saving encoded frame files to gallery, ZIP archives, or share cache.
 */
interface FrameSaver {
    suspend fun beginSession(sanitizedBaseName: String, format: ImageFormat): FrameSaveSession

    /** Deletes a previously saved batch of content URIs (for Undo / partial cancel cleanup). */
    suspend fun deleteBatch(uris: List<String>): Int
}
