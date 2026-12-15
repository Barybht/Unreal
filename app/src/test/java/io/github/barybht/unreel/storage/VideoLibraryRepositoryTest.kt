// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.storage

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoLibraryRepositoryTest {
    @Test
    fun resolveFolderNamePrefersBucketDisplayNameThenRelativePath() {
        assertEquals("Camera", resolveFolderName("Camera", "DCIM/Camera/"))
        assertEquals("Telegram Video", resolveFolderName(null, "Movies/Telegram Video/"))
        assertEquals("Download", resolveFolderName("  ", "Download/"))
        assertEquals("", resolveFolderName(null, "/"))
        assertEquals("", resolveFolderName(null, null))
    }

    @Test
    fun buildVideoFoldersAggregatesCountsAndSortsByCountThenName() {
        val videos = listOf(
            video(1L, "dl", "Download"),
            video(2L, "cam", "Camera"),
            video(3L, "cam", "Camera"),
            video(4L, "wa", "WhatsApp Video"),
            video(5L, "wa", "WhatsApp Video"),
            video(6L, "cam", "Camera"),
            video(7L, "alpha", "Alpha"),
        )

        val folders = buildVideoFolders(videos)

        assertEquals(
            listOf(
                VideoFolder("cam", "Camera", 3),
                VideoFolder("wa", "WhatsApp Video", 2),
                VideoFolder("alpha", "Alpha", 1),
                VideoFolder("dl", "Download", 1),
            ),
            folders,
        )
    }

    private fun video(id: Long, bucketId: String, folderName: String) = DeviceVideoItem(
        id = id,
        uriString = "content://media/external/video/media/$id",
        displayName = "video_$id.mp4",
        durationMs = 1_000L,
        sizeBytes = 512L,
        dateModifiedSec = id,
        width = 1280,
        height = 720,
        bucketId = bucketId,
        folderName = folderName,
    )
}
