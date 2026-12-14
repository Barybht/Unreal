// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.graphics.Bitmap
import kotlinx.coroutines.flow.Flow

/**
 * A decoded video frame emitted by a [FrameSource].
 * Callers must recycle [bitmap] once encoded or copied to avoid memory pressure.
 */
data class Frame(val index: Int, val timeUs: Long, val bitmap: Bitmap)

/**
 * Abstraction over Android video frame decoding engines (Retriever v1, Codec v1.1, etc.).
 */
interface FrameSource : AutoCloseable {
    /**
     * Streams frames matching [plan]. When [maxWidth] is non-null, decoded bitmaps are scaled
     * down to at most [maxWidth] pixels wide while preserving aspect ratio.
     */
    fun frames(plan: FramePlan, maxWidth: Int? = null): Flow<Frame>

    /**
     * Decodes a single sample frame at [timeUs] for live size estimation or preview.
     */
    suspend fun decodeSingleFrame(timeUs: Long, maxWidth: Int? = null): Bitmap?
}

/**
 * Factory opening a [FrameSource] for a given content URI string.
 */
fun interface FrameSourceFactory {
    fun open(uriString: String): FrameSource
}
