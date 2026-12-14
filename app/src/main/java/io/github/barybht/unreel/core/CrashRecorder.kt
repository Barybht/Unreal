// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.core

import android.content.Context
import androidx.core.content.edit

/**
 * Persists privacy-safe crash summaries and last processed video codec/resolution across process deaths
 * so Settings -> About -> Copy diagnostics remains useful after a force close.
 */
interface CrashRecorder {
    fun recordUncaughtCrash(throwable: Throwable)

    fun recordVideoProfile(codec: String, resolution: String)

    fun lastCrashSummary(): String?

    fun lastVideoCodec(): String?

    fun lastVideoResolution(): String?
}

/**
 * Pure formatter that converts a [Throwable] into a compact, privacy-scrubbed diagnostic trace.
 */
object CrashFormatter {
    private const val MAX_FRAMES = 8
    private const val MAX_MESSAGE_CHARS = 180
    private val URI_REGEX = Regex("""(content|file)://\S+""")
    private val PATH_REGEX = Regex("""/(storage|sdcard|data|mnt|emulated)/\S+""")

    fun format(throwable: Throwable): String {
        val root = rootCauseOf(throwable)
        val type = root::class.java.name
        val rawMsg = root.message.orEmpty()
            .replace(URI_REGEX, "<uri>")
            .replace(PATH_REGEX, "<path>")
            .replace('\n', ' ')
            .trim()
            .take(MAX_MESSAGE_CHARS)

        val frames = root.stackTrace
            .take(MAX_FRAMES)
            .joinToString("\n") { frame ->
                "  at ${frame.className}.${frame.methodName}(${frame.fileName}:${frame.lineNumber})"
            }

        return buildString {
            append(type)
            if (rawMsg.isNotEmpty()) {
                append(": ")
                append(rawMsg)
            }
            if (frames.isNotEmpty()) {
                append('\n')
                append(frames)
            }
        }
    }

    private fun rootCauseOf(throwable: Throwable): Throwable {
        var current = throwable
        var depth = 0
        while (current.cause != null && current.cause !== current && depth < MAX_CAUSE_DEPTH) {
            current = current.cause ?: break
            depth++
        }
        return current
    }

    private const val MAX_CAUSE_DEPTH = 10
}

class SharedPrefsCrashRecorder(context: Context) : CrashRecorder {
    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun recordUncaughtCrash(throwable: Throwable) {
        val summary = runCatching { CrashFormatter.format(throwable) }.getOrNull() ?: return
        // commit() is intentional here because the process is terminating immediately after.
        prefs.edit(commit = true) {
            putString(KEY_LAST_CRASH, summary)
        }
    }

    override fun recordVideoProfile(codec: String, resolution: String) {
        prefs.edit {
            putString(KEY_LAST_CODEC, codec)
            putString(KEY_LAST_RESOLUTION, resolution)
        }
    }

    override fun lastCrashSummary(): String? = prefs.getString(KEY_LAST_CRASH, null)

    override fun lastVideoCodec(): String? = prefs.getString(KEY_LAST_CODEC, null)

    override fun lastVideoResolution(): String? = prefs.getString(KEY_LAST_RESOLUTION, null)

    private companion object {
        const val PREFS_NAME = "unreel_diagnostics"
        const val KEY_LAST_CRASH = "last_crash"
        const val KEY_LAST_CODEC = "last_codec"
        const val KEY_LAST_RESOLUTION = "last_resolution"
    }
}
