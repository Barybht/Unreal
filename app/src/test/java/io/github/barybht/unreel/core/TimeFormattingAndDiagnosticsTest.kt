// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TimeFormattingAndDiagnosticsTest {
    @Test
    fun formatTimestampUs_formatsMinutesAndHours() {
        assertEquals("00:13.7", TimeFormatting.formatTimestampUs(13_700_000L, Locale.US))
        assertEquals("1:02:03.4", TimeFormatting.formatTimestampUs(3_723_450_000L, Locale.US))
    }

    @Test
    fun formatDurationMs_formatsMinutesAndHours() {
        assertEquals("00:48", TimeFormatting.formatDurationMs(48_000L, Locale.US))
        assertEquals("1:01:05", TimeFormatting.formatDurationMs(3_665_000L, Locale.US))
    }

    @Test
    fun diagnosticsBuilder_includesMetadataAndCrashWithoutPrivateFileNames() {
        val report = DiagnosticsBuilder.build(
            DiagnosticsSnapshot(
                appVersionName = "0.1.0",
                appVersionCode = 1,
                androidRelease = "16",
                sdkInt = 36,
                deviceManufacturer = "Google",
                deviceModel = "Pixel",
                videoCodec = "HEVC",
                videoResolution = "1920x1080",
                lastError = ExtractError.ProtectedContent,
                lastCrash = "java.lang.IllegalStateException: Boom\n  at Test.run(Test.kt:10)",
            ),
        )
        assertTrue(report.contains("App: 0.1.0 (1)"))
        assertTrue(report.contains("Video codec: HEVC"))
        assertTrue(report.contains("Last error: ProtectedContent"))
        assertTrue(report.contains("Last crash:\njava.lang.IllegalStateException: Boom"))
        assertFalse(report.contains("content://"))
    }

    @Test
    fun crashFormatter_scrubsUrisAndStoragePathsAndUnwrapsRootCause() {
        val root = IllegalStateException(
            "Failed reading content://media/picker/0/secret_vacation.mp4 at /storage/emulated/0/DCIM/private.mp4",
        )
        val wrapped = RuntimeException("outer wrapper", root)

        val formatted = CrashFormatter.format(wrapped)

        assertTrue(formatted.startsWith("java.lang.IllegalStateException: "))
        assertTrue(formatted.contains("<uri>"))
        assertTrue(formatted.contains("<path>"))
        assertFalse(formatted.contains("secret_vacation"))
        assertFalse(formatted.contains("private.mp4"))
        assertFalse(formatted.contains("content://"))
        assertFalse(formatted.contains("/storage/"))
    }
}
