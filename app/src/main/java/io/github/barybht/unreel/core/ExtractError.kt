// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.core

import io.github.barybht.unreel.R

/**
 * Expected domain failures represented as values rather than uncaught exceptions.
 */
sealed interface ExtractError {
    data object UnsupportedVideo : ExtractError

    data object ProtectedContent : ExtractError

    data class NotEnoughSpace(val neededBytes: Long, val freeBytes: Long) : ExtractError

    data object OutOfMemory : ExtractError

    data class Unexpected(val diagnosticCode: String) : ExtractError
}

/**
 * Single centralized mapping from domain [ExtractError] to localized [UiText].
 */
fun ExtractError.toUiText(formatBytes: (Long) -> String): UiText = when (this) {
    ExtractError.UnsupportedVideo -> UiText.Res(R.string.error_unsupported_video)

    ExtractError.ProtectedContent -> UiText.Res(R.string.error_protected_content)

    is ExtractError.NotEnoughSpace ->
        UiText.Res(
            R.string.error_not_enough_space,
            listOf(formatBytes(neededBytes), formatBytes(freeBytes)),
        )

    ExtractError.OutOfMemory -> UiText.Res(R.string.error_out_of_memory)

    is ExtractError.Unexpected -> UiText.Res(R.string.error_unexpected)
}

/**
 * Short stable error label safe to include in user-copied diagnostic reports (never includes URIs or paths).
 */
fun ExtractError.diagnosticLabel(): String = when (this) {
    ExtractError.UnsupportedVideo -> "UnsupportedVideo"
    ExtractError.ProtectedContent -> "ProtectedContent"
    is ExtractError.NotEnoughSpace -> "NotEnoughSpace(needed=$neededBytes, free=$freeBytes)"
    ExtractError.OutOfMemory -> "OutOfMemory"
    is ExtractError.Unexpected -> "Unexpected($diagnosticCode)"
}
