// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.storage

import io.github.barybht.unreel.encoding.ImageFormat
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * Result of streaming an encoded frame directly to a [FrameSaveSession].
 * Timing fields are populated in debug builds for per-stage profiling and zero otherwise.
 */
data class StreamWriteResult(
    val encoded: Boolean,
    val savedUri: String?,
    val bytesWritten: Long,
    val encodeNs: Long = 0L,
    val waitNs: Long = 0L,
    val writeNs: Long = 0L,
)

/**
 * Opaque handle to a pre-allocated output slot created in frame order before encoding completes
 * (for example, a pending MediaStore entry allocated in ascending frame order so `_ID` and
 * `DATE_ADDED` reflect frame order even when bytes are written concurrently).
 */
interface FrameSlotReservation

/**
 * Optional per-frame ordering, capture timestamp, and pre-allocated slot metadata for export writes.
 */
data class FrameWriteMetadata(
    val orderIndex: Int? = null,
    val captureTimeMs: Long? = null,
    val reservation: FrameSlotReservation? = null,
)

/**
 * Active output session created by a [FrameSaver].
 */
interface FrameSaveSession {
    val destinationDisplayName: String

    /**
     * True when [writeFrame] and [writeFrameStream] may be called concurrently from multiple workers
     * without an external mutex (for example, individual MediaStore entries or share-cache files).
     * Single-stream destinations such as ZIP archives return false.
     */
    val supportsConcurrentWrites: Boolean
        get() = false

    /**
     * True when the session supports pre-allocating output slots in strict frame order via
     * [reserveFrameSlot] ahead of parallel CPU encoding and concurrent byte writes.
     */
    val supportsOrderedPreallocation: Boolean
        get() = false

    /**
     * Pre-allocates an output slot in frame order (for example, inserting a pending MediaStore
     * row). Callers should only invoke this when [supportsOrderedPreallocation] is true.
     */
    suspend fun reserveFrameSlot(filename: String, captureTimeMs: Long? = null): FrameSlotReservation? = null

    /**
     * Cleans up a previously reserved slot when encoding fails or export is cancelled before write.
     */
    suspend fun releaseFrameSlot(reservation: FrameSlotReservation) = Unit

    /** Writes an already-encoded image file and returns its content URI string if individual files are created. */
    suspend fun writeFrame(filename: String, bytes: ByteArray): String?

    /**
     * Writes `bytes[0 until length]` without requiring callers with a reusable buffer to allocate
     * an exact-size copy. Defaults to slicing and delegating to [writeFrame].
     */
    suspend fun writeFrame(filename: String, bytes: ByteArray, length: Int): String? =
        writeFrame(filename, if (length == bytes.size) bytes else bytes.copyOf(length))

    /**
     * Writes pre-encoded `bytes[0 until length]` directly to the destination, invoking
     * [onUriPublished] synchronously as soon as a gallery/file URI becomes visible (before any
     * trailing suspension point that could drop it on cancellation).
     */
    suspend fun writeEncodedFrame(
        filename: String,
        bytes: ByteArray,
        length: Int,
        onUriPublished: (String) -> Unit = {},
    ): StreamWriteResult {
        val uri = writeFrame(filename, bytes, length)
        if (uri != null) {
            onUriPublished(uri)
        }
        return StreamWriteResult(
            encoded = true,
            savedUri = uri,
            bytesWritten = length.toLong(),
        )
    }

    /**
     * Writes pre-encoded `bytes[0 until length]` with optional [metadata] (order index, capture
     * timestamp, and pre-allocated slot reservation). Defaults to delegating to [writeEncodedFrame].
     */
    suspend fun writeEncodedFrame(
        filename: String,
        bytes: ByteArray,
        length: Int,
        metadata: FrameWriteMetadata,
        onUriPublished: (String) -> Unit = {},
    ): StreamWriteResult = writeEncodedFrame(filename, bytes, length, onUriPublished)

    /**
     * Streams encoded bytes directly into the destination without materializing an intermediate
     * [ByteArray]. Implementations default to buffering and delegating to [writeFrame].
     */
    suspend fun writeFrameStream(filename: String, encodeTo: (OutputStream) -> Boolean): StreamWriteResult {
        val buffer = ByteArrayOutputStream(DEFAULT_STREAM_BUFFER_BYTES)
        val ok = encodeTo(buffer)
        if (!ok) {
            return StreamWriteResult(encoded = false, savedUri = null, bytesWritten = 0L)
        }
        val bytes = buffer.toByteArray()
        val uri = writeFrame(filename, bytes)
        return StreamWriteResult(
            encoded = true,
            savedUri = uri,
            bytesWritten = bytes.size.toLong(),
        )
    }

    /** Finalizes the output (e.g. clears IS_PENDING on ZIP) and returns the saved content URI(s). */
    suspend fun finish(): List<String>

    /** Cleans up any unfinished pending entry on error or cancellation. */
    suspend fun abort()

    companion object {
        private const val DEFAULT_STREAM_BUFFER_BYTES = 128 * 1024
    }
}

/**
 * Abstraction for saving encoded frame files to gallery, ZIP archives, or share cache.
 */
interface FrameSaver {
    suspend fun beginSession(sanitizedBaseName: String, format: ImageFormat): FrameSaveSession

    /** Deletes a previously saved batch of content URIs (for Undo / partial cancel cleanup). */
    suspend fun deleteBatch(uris: List<String>): Int
}
