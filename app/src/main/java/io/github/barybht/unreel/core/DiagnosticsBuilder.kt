// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.core

/**
 * Privacy-safe diagnostics payload for Settings -> About -> Copy diagnostics.
 * Deliberately excludes user file names, paths, and URIs.
 */
data class DiagnosticsSnapshot(
    val appVersionName: String,
    val appVersionCode: Int,
    val androidRelease: String,
    val sdkInt: Int,
    val deviceManufacturer: String,
    val deviceModel: String,
    val videoCodec: String? = null,
    val videoResolution: String? = null,
    val lastError: ExtractError? = null,
    val lastCrash: String? = null,
)

object DiagnosticsBuilder {
    fun build(snapshot: DiagnosticsSnapshot): String = buildString {
        appendLine("Unreel Diagnostics")
        appendLine("App: ${snapshot.appVersionName} (${snapshot.appVersionCode})")
        appendLine("Android: ${snapshot.androidRelease} (API ${snapshot.sdkInt})")
        appendLine("Device: ${snapshot.deviceManufacturer} ${snapshot.deviceModel}")
        if (snapshot.videoCodec != null) {
            appendLine("Video codec: ${snapshot.videoCodec}")
        }
        if (snapshot.videoResolution != null) {
            appendLine("Video resolution: ${snapshot.videoResolution}")
        }
        if (snapshot.lastError != null) {
            appendLine("Last error: ${snapshot.lastError.diagnosticLabel()}")
        }
        if (!snapshot.lastCrash.isNullOrBlank()) {
            appendLine("Last crash:")
            appendLine(snapshot.lastCrash)
        }
    }.trimEnd()
}
