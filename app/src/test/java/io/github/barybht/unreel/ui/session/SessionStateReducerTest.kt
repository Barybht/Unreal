// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.session

import io.github.barybht.unreel.core.ExtractError
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.engine.ExtractMode
import io.github.barybht.unreel.engine.ExtractOptions
import io.github.barybht.unreel.engine.ExtractedFrameItem
import io.github.barybht.unreel.engine.FrameBatch
import io.github.barybht.unreel.engine.VideoInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStateReducerTest {
    private val video = VideoInfo(
        uriString = "content://test/sample.mp4",
        displayName = "sample.mp4",
        width = 1920,
        height = 1080,
        rotationDegrees = 0,
        durationMs = 10_000L,
        fps = 30.0,
        codec = "H.264",
        mimeType = "video/mp4",
        frameCount = 300,
    )

    @Test
    fun fullLifecycleTransitionsWorkDeterministically() {
        var state: SessionState = SessionState.Idle
        state = state.reduce(SessionEvent.VideoPickStarted(video.uriString))
        assertTrue(state is SessionState.LoadingVideo)

        state = state.reduce(
            SessionEvent.VideoLoaded(
                video = video,
                defaultOptions = ExtractOptions(mode = ExtractMode.EveryNSeconds(1f)),
                freeStorageBytes = 5_000_000_000L,
                isBatterySaverOn = false,
            ),
        )
        assertTrue(state is SessionState.Configuring)

        state = state.reduce(SessionEvent.FormatChanged(ImageFormat.WEBP, 80))
        val configuring = state as SessionState.Configuring
        assertEquals(ImageFormat.WEBP, configuring.options.format)
        assertEquals(80, configuring.options.quality)
        assertTrue(configuring.isEstimatingSample)

        state = state.reduce(SessionEvent.SampleMeasured(100_000L, 5_000_000_000L))
        assertFalse((state as SessionState.Configuring).isEstimatingSample)

        state = state.reduce(SessionEvent.ExtractionStarted(ExtractionKind.THUMBNAILS, total = 11))
        assertTrue(state is SessionState.Extracting)

        val batch = FrameBatch(
            batchId = "b1",
            video = video,
            options = configuring.options,
            items = List(5) { ExtractedFrameItem(it, it, it * 1_000_000L, "/tmp/$it.jpg") },
        )
        state = state.reduce(SessionEvent.ThumbnailsCompleted(batch))
        assertTrue(state is SessionState.Results)

        state = state.reduce(SessionEvent.OpenFrameViewer(2))
        assertEquals(2, (state as SessionState.Results).viewingFrameIndex)

        state = state.reduce(SessionEvent.StepViewerFrame(1))
        assertEquals(3, (state as SessionState.Results).viewingFrameIndex)

        // Back closes viewer first, then selection, then returns to Configuring, then Idle
        state = state.reduce(SessionEvent.NavigateBack)
        assertNull((state as SessionState.Results).viewingFrameIndex)

        state = state.reduce(SessionEvent.ToggleFrameSelection(1))
        assertEquals(setOf(1), (state as SessionState.Results).selection)

        state = state.reduce(SessionEvent.NavigateBack)
        assertTrue((state as SessionState.Results).selection.isEmpty())

        state = state.reduce(SessionEvent.NavigateBack)
        assertTrue(state is SessionState.Configuring)

        state = state.reduce(SessionEvent.NavigateBack)
        assertEquals(SessionState.Idle, state)
    }

    @Test
    fun cancelDuringGallerySavePromptsPartialDialogWhenFilesWritten() {
        val extracting = SessionState.Extracting(
            video = video,
            options = ExtractOptions(),
            kind = ExtractionKind.SAVE_GALLERY,
            done = 3,
            total = 10,
            partialSavedUris = listOf("content://media/1", "content://media/2"),
        )
        val cancelling = extracting.reduce(SessionEvent.CancelRequested) as SessionState.Extracting
        assertTrue(cancelling.isCancelling)
        assertTrue(cancelling.showCancelPartialDialog)
    }

    @Test
    fun failedStatePreservesVideoForRetryOnBack() {
        val configuring = SessionState.Idle.reduce(
            SessionEvent.VideoLoaded(video, ExtractOptions(), 1_000_000_000L, false),
        )
        val failed = configuring.reduce(SessionEvent.ExtractionFailed(ExtractError.OutOfMemory))
        assertTrue(failed is SessionState.Failed)
        val recovered = failed.reduce(SessionEvent.NavigateBack)
        assertTrue(recovered is SessionState.Configuring)
    }

    @Test
    fun enterSelectionModeCanBeExitedByBackEvenWithZeroSelected() {
        val batch = FrameBatch(
            batchId = "b2",
            video = video,
            options = ExtractOptions(),
            items = List(4) { ExtractedFrameItem(it, it, it * 1_000_000L, "/tmp/$it.jpg") },
        )
        var state: SessionState = SessionState.Results(batch = batch)
        state = state.reduce(SessionEvent.EnterSelectionMode)
        val selecting = state as SessionState.Results
        assertTrue(selecting.isSelecting)
        assertTrue(selecting.selection.isEmpty())

        state = state.reduce(SessionEvent.NavigateBack)
        val backToBrowse = state as SessionState.Results
        assertFalse(backToBrowse.isSelecting)
        assertTrue(backToBrowse.selection.isEmpty())

        state = state.reduce(SessionEvent.NavigateBack)
        assertTrue(state is SessionState.Configuring)
    }

    @Test
    fun extractionProgressKeepsPreviewMetadataSyncedWithLatestPreviewPath() {
        val initial = SessionState.Extracting(
            video = video,
            options = ExtractOptions(),
            kind = ExtractionKind.THUMBNAILS,
            total = 10,
        )
        val withPreview = initial.reduce(
            SessionEvent.ExtractionProgressed(
                done = 3,
                total = 10,
                elapsedMs = 500L,
                etaMs = 1_100L,
                latestPreviewPath = "/tmp/frame_2.jpg",
                latestFrameIndex = 2,
                latestFrameTimeUs = 2_000_000L,
            ),
        ) as SessionState.Extracting

        assertEquals("/tmp/frame_2.jpg", withPreview.latestPreviewPath)
        assertEquals(2, withPreview.latestFrameIndex)
        assertEquals(2_000_000L, withPreview.latestFrameTimeUs)

        // Null preview path preserves the previously displayed frame + badge metadata
        val withoutNewPreview = withPreview.reduce(
            SessionEvent.ExtractionProgressed(
                done = 4,
                total = 10,
                elapsedMs = 700L,
                etaMs = 1_000L,
                latestPreviewPath = null,
                latestFrameIndex = 3,
                latestFrameTimeUs = 3_000_000L,
            ),
        ) as SessionState.Extracting

        assertEquals("/tmp/frame_2.jpg", withoutNewPreview.latestPreviewPath)
        assertEquals(2, withoutNewPreview.latestFrameIndex)
        assertEquals(2_000_000L, withoutNewPreview.latestFrameTimeUs)
    }

    @Test
    fun togglingSelectionInsideViewerPersistsAfterClosingViewer() {
        val batch = FrameBatch(
            batchId = "b3",
            video = video,
            options = ExtractOptions(),
            items = List(5) { ExtractedFrameItem(it, it, it * 1_000_000L, "/tmp/$it.jpg") },
        )
        var state: SessionState = SessionState.Results(batch = batch, viewingFrameIndex = 2)
        state = state.reduce(SessionEvent.ToggleFrameSelection(2))
        val selectedInViewer = state as SessionState.Results
        assertEquals(2, selectedInViewer.viewingFrameIndex)
        assertEquals(setOf(2), selectedInViewer.selection)
        assertTrue(selectedInViewer.isSelecting)

        state = state.reduce(SessionEvent.CloseFrameViewer)
        val backOnGrid = state as SessionState.Results
        assertNull(backOnGrid.viewingFrameIndex)
        assertEquals(setOf(2), backOnGrid.selection)
        assertTrue(backOnGrid.isSelecting)
    }

    @Test
    fun clearAllInvertAndUncheckStayInSelectionModeUntilExplicitExit() {
        val batch = FrameBatch(
            batchId = "b4",
            video = video,
            options = ExtractOptions(),
            items = List(3) { ExtractedFrameItem(it, it, it * 1_000_000L, "/tmp/$it.jpg") },
        )
        var state: SessionState = SessionState.Results(batch = batch)
        state = state.reduce(SessionEvent.EnterSelectionMode)
        state = state.reduce(SessionEvent.SelectAllFrames)
        assertEquals(setOf(0, 1, 2), (state as SessionState.Results).selection)
        assertTrue(state.isSelecting)

        // Clear all drops to 0 selected while keeping selection mode open
        state = state.reduce(SessionEvent.ClearFrameSelection)
        val cleared = state as SessionState.Results
        assertTrue(cleared.selection.isEmpty())
        assertTrue(cleared.isSelecting)

        // Invert from 0 -> all, then Invert again -> 0 while staying in selection mode
        state = state.reduce(SessionEvent.InvertFrameSelection)
        assertEquals(setOf(0, 1, 2), (state as SessionState.Results).selection)
        state = state.reduce(SessionEvent.InvertFrameSelection)
        val invertedEmpty = state as SessionState.Results
        assertTrue(invertedEmpty.selection.isEmpty())
        assertTrue(invertedEmpty.isSelecting)

        // Toggling a single frame on then off stays in selection mode
        state = state.reduce(SessionEvent.ToggleFrameSelection(1))
        state = state.reduce(SessionEvent.ToggleFrameSelection(1))
        val uncheckedLast = state as SessionState.Results
        assertTrue(uncheckedLast.selection.isEmpty())
        assertTrue(uncheckedLast.isSelecting)

        // Explicit exit leaves selection mode
        state = state.reduce(SessionEvent.ExitSelectionMode)
        val exited = state as SessionState.Results
        assertTrue(exited.selection.isEmpty())
        assertFalse(exited.isSelecting)
    }
}
