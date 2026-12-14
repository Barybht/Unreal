// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ThumbCacheFilesTest {
    @Test
    fun detachToStaleAndDeleteStaleDirectories_removesThumbAndShareCachesWhilePreservingPerfDir() {
        val cacheDir = Files.createTempDirectory("unreel_cache_test").toFile()
        try {
            val thumbsDir = File(cacheDir, "thumbs").apply { mkdirs() }
            val batchDir = File(thumbsDir, "batch_1").apply { mkdirs() }
            File(batchDir, "frame_0.jpg").writeBytes(ByteArray(128))
            val shareDir = File(cacheDir, "share").apply { mkdirs() }
            File(shareDir, "frame_0.png").writeBytes(ByteArray(256))
            val perfDir = File(cacheDir, "perf").apply { mkdirs() }
            val perfLog = File(perfDir, "unreel_perf.log").apply { writeText("keep me") }

            assertEquals(128L, ThumbCacheFiles.directorySize(thumbsDir))
            assertEquals(256L, ThumbCacheFiles.directorySize(shareDir))

            val staleThumbs = ThumbCacheFiles.detachToStale(cacheDir, thumbsDir, "thumbs_stale_")
            val staleShare = ThumbCacheFiles.detachToStale(cacheDir, shareDir, "share_stale_")

            assertNotNull(staleThumbs)
            assertNotNull(staleShare)
            assertFalse(thumbsDir.exists())
            assertFalse(shareDir.exists())
            assertEquals(0L, ThumbCacheFiles.directorySize(thumbsDir))
            assertEquals(0L, ThumbCacheFiles.directorySize(shareDir))

            // New writes can immediately populate fresh thumbs/ while stale directories await deletion.
            val freshBatch = File(thumbsDir, "batch_2").apply { mkdirs() }
            val freshFile = File(freshBatch, "frame_0.jpg").apply { writeBytes(ByteArray(64)) }

            ThumbCacheFiles.deleteStaleDirectories(cacheDir)

            assertFalse(staleThumbs?.exists() == true)
            assertFalse(staleShare?.exists() == true)
            assertTrue(freshFile.exists())
            assertTrue(perfLog.exists())
            assertEquals(64L, ThumbCacheFiles.directorySize(thumbsDir))
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun deleteActiveAndStale_clearsAllThumbAndShareDirectories() {
        val cacheDir = Files.createTempDirectory("unreel_cache_clear_test").toFile()
        try {
            val thumbsDir = File(cacheDir, "thumbs").apply { mkdirs() }
            File(thumbsDir, "a.jpg").writeBytes(ByteArray(32))
            val shareDir = File(cacheDir, "share").apply { mkdirs() }
            File(shareDir, "b.png").writeBytes(ByteArray(32))
            val leftoverStale = File(cacheDir, "thumbs_stale_old").apply { mkdirs() }
            File(leftoverStale, "c.jpg").writeBytes(ByteArray(32))

            ThumbCacheFiles.deleteActiveAndStale(cacheDir, thumbsDir, shareDir)

            assertFalse(thumbsDir.exists())
            assertFalse(shareDir.exists())
            assertFalse(leftoverStale.exists())
        } finally {
            cacheDir.deleteRecursively()
        }
    }
}
