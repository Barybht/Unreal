// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.picker

import android.graphics.Bitmap
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.storage.DeviceVideoItem
import io.github.barybht.unreel.storage.VideoFolder
import io.github.barybht.unreel.storage.VideoLibraryAccess
import io.github.barybht.unreel.storage.VideoLibraryRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VideoPickerViewModelTest {
    private val cameraVideo = DeviceVideoItem(
        id = 1L,
        uriString = "content://media/external/video/media/1",
        displayName = "camera.mp4",
        durationMs = 5_000L,
        sizeBytes = 1_000L,
        dateModifiedSec = 200L,
        width = 1920,
        height = 1080,
        bucketId = "camera",
        folderName = "Camera",
    )

    private val downloadVideo = DeviceVideoItem(
        id = 2L,
        uriString = "content://media/external/video/media/2",
        displayName = "downloaded.mp4",
        durationMs = 8_000L,
        sizeBytes = 2_000L,
        dateModifiedSec = 100L,
        width = 1280,
        height = 720,
        bucketId = "download",
        folderName = "Download",
    )

    @Test
    fun openLoadsAllVideosAndFiltersByFolder() = runTest {
        val repo = FakeVideoLibraryRepository(
            VideoLibrarySnapshotBuilder.build(
                access = VideoLibraryAccess.FULL,
                videos = listOf(cameraVideo, downloadVideo),
            ),
        )
        val vm = createViewModel(repo)

        vm.open()
        advanceUntilIdle()

        assertTrue(vm.state.value.isOpen)
        assertFalse(vm.state.value.isLoading)
        assertEquals(listOf(cameraVideo, downloadVideo), vm.state.value.visibleVideos)

        vm.selectFolder("download")
        assertEquals(listOf(downloadVideo), vm.state.value.visibleVideos)

        vm.selectFolder(null)
        assertEquals(listOf(cameraVideo, downloadVideo), vm.state.value.visibleVideos)
    }

    @Test
    fun refreshResetsStaleSelectedFolderAndUpdatesAccess() = runTest {
        val repo = FakeVideoLibraryRepository(
            VideoLibrarySnapshotBuilder.build(
                access = VideoLibraryAccess.PARTIAL,
                videos = listOf(cameraVideo, downloadVideo),
            ),
        )
        val vm = createViewModel(repo)

        vm.open()
        advanceUntilIdle()
        vm.selectFolder("download")

        repo.snapshot = VideoLibrarySnapshotBuilder.build(
            access = VideoLibraryAccess.FULL,
            videos = listOf(cameraVideo),
        )
        vm.refresh()
        advanceUntilIdle()

        assertEquals(VideoLibraryAccess.FULL, vm.state.value.access)
        assertNull(vm.state.value.selectedBucketId)
        assertEquals(listOf(cameraVideo), vm.state.value.visibleVideos)
    }

    @Test
    fun searchFiltersByDisplayNameAndFolderAndResetsOnClose() = runTest {
        val repo = FakeVideoLibraryRepository(
            VideoLibrarySnapshotBuilder.build(
                access = VideoLibraryAccess.FULL,
                videos = listOf(cameraVideo, downloadVideo),
            ),
        )
        val vm = createViewModel(repo)

        vm.open()
        advanceUntilIdle()

        vm.setSearchQuery("  DOWNLOAD ")
        assertEquals(listOf(downloadVideo), vm.state.value.visibleVideos)

        vm.setSearchQuery("cam")
        assertEquals(listOf(cameraVideo), vm.state.value.visibleVideos)

        vm.close()
        assertFalse(vm.state.value.isOpen)
        assertEquals("", vm.state.value.searchQuery)
    }

    @Test
    fun selectSortOrderSortsVisibleVideosByNewestLongestLargestAndName() = runTest {
        val alphaClip = DeviceVideoItem(
            id = 3L,
            uriString = "content://media/external/video/media/3",
            displayName = "alpha.mp4",
            durationMs = 2_000L,
            sizeBytes = 9_000L,
            dateModifiedSec = 50L,
            width = 1920,
            height = 1080,
            bucketId = "camera",
            folderName = "Camera",
        )
        val repo = FakeVideoLibraryRepository(
            VideoLibrarySnapshotBuilder.build(
                access = VideoLibraryAccess.FULL,
                videos = listOf(downloadVideo, cameraVideo, alphaClip),
            ),
        )
        val vm = createViewModel(repo)

        vm.open()
        advanceUntilIdle()

        assertEquals(listOf(cameraVideo, downloadVideo, alphaClip), vm.state.value.visibleVideos)

        vm.selectSortOrder(VideoSortOrder.LONGEST)
        assertEquals(listOf(downloadVideo, cameraVideo, alphaClip), vm.state.value.visibleVideos)

        vm.selectSortOrder(VideoSortOrder.LARGEST)
        assertEquals(listOf(alphaClip, downloadVideo, cameraVideo), vm.state.value.visibleVideos)

        vm.selectSortOrder(VideoSortOrder.NAME)
        assertEquals(listOf(alphaClip, cameraVideo, downloadVideo), vm.state.value.visibleVideos)
    }

    private fun TestScope.createViewModel(repository: VideoLibraryRepository): VideoPickerViewModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
            override val io: CoroutineDispatcher = dispatcher
        }
        return VideoPickerViewModel(repository = repository, dispatchers = dispatchers)
    }

    private class FakeVideoLibraryRepository(var snapshot: io.github.barybht.unreel.storage.VideoLibrarySnapshot) :
        VideoLibraryRepository {
        override fun currentAccess(): VideoLibraryAccess = snapshot.access

        override suspend fun loadVideos(): io.github.barybht.unreel.storage.VideoLibrarySnapshot = snapshot

        override suspend fun loadThumbnail(videoId: Long, uriString: String): Bitmap? = null
    }

    private object VideoLibrarySnapshotBuilder {
        fun build(
            access: VideoLibraryAccess,
            videos: List<DeviceVideoItem>,
        ): io.github.barybht.unreel.storage.VideoLibrarySnapshot {
            val folders = videos
                .groupBy { it.bucketId }
                .map { (bucketId, items) ->
                    VideoFolder(bucketId, items.first().folderName, items.size)
                }
            return io.github.barybht.unreel.storage.VideoLibrarySnapshot(
                access = access,
                videos = videos,
                folders = folders,
            )
        }
    }
}
