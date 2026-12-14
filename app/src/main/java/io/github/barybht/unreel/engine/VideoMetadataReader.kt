// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.graphics.Bitmap
import io.github.barybht.unreel.core.ExtractError

sealed interface MetadataResult {
    data class Success(val video: VideoInfo, val poster: Bitmap?) : MetadataResult

    data class Failure(val error: ExtractError) : MetadataResult
}

/**
 * Reads video container and track metadata plus a poster thumbnail for a content URI.
 */
interface VideoMetadataReader {
    suspend fun read(uriString: String): MetadataResult
}
