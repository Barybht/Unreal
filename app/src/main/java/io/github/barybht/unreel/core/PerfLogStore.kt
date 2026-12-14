// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.core

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import io.github.barybht.unreel.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Debug-only in-memory + cache-backed store for `UnreelPerf` timing lines so users can
 * export and share timing summaries directly from the device without `adb`.
 * Strictly no-op when [BuildConfig.DEBUG] is false.
 */
object PerfLogStore {
    const val PERF_TAG = "UnreelPerf"
    private const val MAX_LINES = 500
    private const val BYTES_PER_MB = 1024L * 1024L
    private const val PERF_DIR = "perf"
    private const val PERF_FILE = "unreel_perf.log"
    private const val SHARE_DIR = "share"
    private const val EXPORT_FILE = "unreel_perf_summary.txt"
    private val TRACKED_VIDEO_MIMES = listOf(
        "video/av01",
        "video/hevc",
        "video/avc",
        "video/x-vnd.on2.vp9",
    )
    private val SUMMARY_MARKERS = listOf(
        " START ",
        " SUMMARY ",
        " MEDIACODEC_OPEN ",
        " CODEC_OUT_FORMAT ",
        " MEDIACODEC_SUMMARY ",
        " MEDIACODEC_FALLBACK ",
        " EGL_FRAME0 ",
        " RETRIEVER_SUMMARY ",
        " MEDIASTORE_SUMMARY ",
    )

    private val lock = Any()
    private val lines = ArrayDeque<String>(MAX_LINES)

    @Volatile
    private var backingFile: File? = null

    fun init(appContext: Context) {
        if (!BuildConfig.DEBUG) return
        val dir = File(appContext.cacheDir, PERF_DIR).apply { mkdirs() }
        val file = File(dir, PERF_FILE)
        backingFile = file
        if (file.exists()) {
            val loaded = runCatching { file.readLines().takeLast(MAX_LINES) }.getOrDefault(emptyList())
            synchronized(lock) {
                lines.clear()
                loaded.forEach { lines.addLast(it) }
            }
        }
    }

    fun log(logger: Logger, message: String) {
        if (!BuildConfig.DEBUG) return
        logger.debug(PERF_TAG, message)
        record(message)
    }

    fun record(message: String) {
        if (!BuildConfig.DEBUG) return
        val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val entry = "$timestamp $message"
        synchronized(lock) {
            if (lines.size >= MAX_LINES) {
                lines.removeFirst()
            }
            lines.addLast(entry)
        }
        backingFile?.let { file ->
            runCatching { file.appendText("$entry\n") }
        }
    }

    fun writeShareFile(context: Context): File {
        val shareDir = File(context.cacheDir, SHARE_DIR).apply { mkdirs() }
        val exportFile = File(shareDir, EXPORT_FILE)
        exportFile.writeText(buildExportText(context))
        return exportFile
    }

    fun buildExportText(context: Context): String {
        val snapshot = synchronized(lock) { lines.toList() }
        val summaryLines = snapshot.filter { line -> isSummaryLine(line) }
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memClassMb = activityManager?.memoryClass ?: -1
        val lowRam = activityManager?.isLowRamDevice ?: false
        val maxHeapMb = Runtime.getRuntime().maxMemory() / BYTES_PER_MB
        val cores = Runtime.getRuntime().availableProcessors()

        return buildString {
            appendLine("=== Unreel Performance Log (Debug) ===")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("CPU cores: $cores | Heap max: ${maxHeapMb}MB | memoryClass: ${memClassMb}MB | lowRam: $lowRam")
            appendLine()
            appendLine("=== Video Decoders (MediaCodecList) ===")
            appendVideoDecoders()
            appendLine()
            appendLine("=== Summary Lines ===")
            if (summaryLines.isEmpty()) {
                appendLine("(No extraction runs recorded yet)")
            } else {
                summaryLines.forEach { appendLine(it) }
            }
            appendLine()
            appendLine("=== Full UnreelPerf Log (last ${snapshot.size} lines) ===")
            if (snapshot.isEmpty()) {
                appendLine("(empty)")
            } else {
                snapshot.forEach { appendLine(it) }
            }
        }
    }

    private fun isSummaryLine(line: String): Boolean = SUMMARY_MARKERS.any { marker -> line.contains(marker) }

    private fun StringBuilder.appendVideoDecoders() {
        val decoders = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && !it.isAlias }
        }.getOrDefault(emptyList())

        TRACKED_VIDEO_MIMES.forEach { mime ->
            val matching = decoders.filter { info ->
                info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
            if (matching.isEmpty()) {
                appendLine("- $mime: (none)")
            } else {
                matching.forEach { info ->
                    val kind = when {
                        info.isHardwareAccelerated -> "HW"
                        info.isSoftwareOnly -> "SW"
                        else -> "UNKNOWN"
                    }
                    appendLine("- $mime: ${info.name} [$kind]")
                }
            }
        }
    }
}
