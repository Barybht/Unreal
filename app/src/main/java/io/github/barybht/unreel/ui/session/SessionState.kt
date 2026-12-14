// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.session

import io.github.barybht.unreel.core.ExtractError
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.engine.ExtractMode
import io.github.barybht.unreel.engine.ExtractOptions
import io.github.barybht.unreel.engine.FrameBatch
import io.github.barybht.unreel.engine.FramePlanner
import io.github.barybht.unreel.engine.ScaleOption
import io.github.barybht.unreel.engine.SelectionReducer
import io.github.barybht.unreel.engine.SizeEstimate
import io.github.barybht.unreel.engine.SizeEstimator
import io.github.barybht.unreel.engine.VideoInfo
import io.github.barybht.unreel.settings.FilenamePattern

enum class ExtractionKind {
    THUMBNAILS,
    SAVE_GALLERY,
    SAVE_ZIP,
    SHARE,
}

/**
 * Immutable state machine representing every screen and mode in Unreel.
 */
sealed interface SessionState {
    data object Idle : SessionState

    data class LoadingVideo(val uriString: String) : SessionState

    data class Configuring(
        val video: VideoInfo,
        val options: ExtractOptions,
        val estimate: SizeEstimate,
        val isEstimatingSample: Boolean = true,
        val isBatterySaverOn: Boolean = false,
    ) : SessionState

    data class Extracting(
        val video: VideoInfo,
        val options: ExtractOptions,
        val kind: ExtractionKind,
        val done: Int = 0,
        val total: Int = 0,
        val elapsedMs: Long = 0L,
        val etaMs: Long? = null,
        val latestPreviewPath: String? = null,
        val latestFrameIndex: Int? = null,
        val latestFrameTimeUs: Long? = null,
        val isCancelling: Boolean = false,
        val partialSavedUris: List<String> = emptyList(),
        val showCancelPartialDialog: Boolean = false,
        val returnToBatch: FrameBatch? = null,
    ) : SessionState

    data class Results(
        val batch: FrameBatch,
        val selection: Set<Int> = emptySet(),
        val isSelecting: Boolean = false,
        val viewingFrameIndex: Int? = null,
        val lastSavedBatchUris: List<String> = emptyList(),
    ) : SessionState

    data class Failed(
        val error: ExtractError,
        val previousVideo: VideoInfo? = null,
        val previousOptions: ExtractOptions? = null,
    ) : SessionState
}

/**
 * Pure events that transition [SessionState] via [SessionState.reduce].
 */
sealed interface SessionEvent {
    sealed interface Setup : SessionEvent
    sealed interface Extraction : SessionEvent
    sealed interface Results : SessionEvent
    sealed interface Navigation : SessionEvent

    data class VideoPickStarted(val uriString: String) : Setup

    data class VideoLoaded(
        val video: VideoInfo,
        val defaultOptions: ExtractOptions,
        val freeStorageBytes: Long?,
        val isBatterySaverOn: Boolean,
    ) : Setup

    data class TrimChanged(val startMs: Long, val endMs: Long) : Setup

    data class ModeChanged(val mode: ExtractMode) : Setup

    data class FormatChanged(val format: ImageFormat, val quality: Int) : Setup

    data class QualityChanged(val quality: Int) : Setup

    data class ScaleChanged(val scale: ScaleOption) : Setup

    data class FilenamePatternChanged(val pattern: FilenamePattern) : Setup

    data class SampleMeasured(val sampleBytes: Long?, val freeStorageBytes: Long?) : Setup

    data class ExtractionStarted(val kind: ExtractionKind, val total: Int) : Extraction

    data class ExtractionProgressed(
        val done: Int,
        val total: Int,
        val elapsedMs: Long,
        val etaMs: Long?,
        val latestPreviewPath: String?,
        val latestFrameIndex: Int? = null,
        val latestFrameTimeUs: Long? = null,
    ) : Extraction

    data class PartialUriRecorded(val uriString: String) : Extraction

    data class PartialUrisSnapshotted(val uris: List<String>) : Extraction

    data object CancelRequested : Extraction

    data object CancelCompleted : Extraction

    data class ThumbnailsCompleted(val batch: FrameBatch) : Extraction

    data class SaveCompleted(val savedUris: List<String>) : Extraction

    data object EnterSelectionMode : Results

    data object ExitSelectionMode : Results

    data class ToggleFrameSelection(val index: Int) : Results

    data class ApplyDragSelection(
        val baseSelection: Set<Int>,
        val anchorIndex: Int,
        val currentIndex: Int,
        val adding: Boolean,
    ) : Results

    data object SelectAllFrames : Results

    data object ClearFrameSelection : Results

    data object InvertFrameSelection : Results

    data class SelectEveryNthFrame(val n: Int) : Results

    data class OpenFrameViewer(val index: Int) : Results

    data object CloseFrameViewer : Results

    data class StepViewerFrame(val delta: Int) : Results

    data class ScrubViewerFrame(val index: Int) : Results

    data object UndoBatchCleared : Results

    data class ExtractionFailed(val error: ExtractError) : Navigation

    data object NavigateBack : Navigation

    data object ResetToHome : Navigation
}

/**
 * Pure deterministic reducer: `(SessionState, SessionEvent) -> SessionState`.
 */
fun SessionState.reduce(event: SessionEvent): SessionState = when (event) {
    is SessionEvent.Setup -> reduceSetupEvent(event)
    is SessionEvent.Extraction -> reduceExtractionEvent(event)
    is SessionEvent.Results -> reduceResultsEvent(event)
    is SessionEvent.Navigation -> reduceNavigationEvent(event)
}

private fun SessionState.reduceSetupEvent(event: SessionEvent.Setup): SessionState = when (event) {
    is SessionEvent.VideoPickStarted -> SessionState.LoadingVideo(event.uriString)

    is SessionEvent.VideoLoaded -> buildInitialConfiguring(event)

    is SessionEvent.TrimChanged ->
        updateConfiguringOptions(markReEstimate = false) { video, opts ->
            val start = event.startMs.coerceIn(0L, video.durationMs)
            val end = event.endMs.coerceIn(start, video.durationMs)
            opts.copy(trimStartMs = start, trimEndMs = end)
        }

    is SessionEvent.ModeChanged ->
        updateConfiguringOptions(markReEstimate = false) { _, opts -> opts.copy(mode = event.mode) }

    is SessionEvent.FormatChanged ->
        updateConfiguringOptions(markReEstimate = true) { _, opts ->
            opts.copy(format = event.format, quality = event.quality)
        }

    is SessionEvent.QualityChanged ->
        updateConfiguringOptions(markReEstimate = true) { _, opts -> opts.copy(quality = event.quality) }

    is SessionEvent.ScaleChanged ->
        updateConfiguringOptions(markReEstimate = true) { _, opts -> opts.copy(scale = event.scale) }

    is SessionEvent.FilenamePatternChanged -> reduceFilenamePattern(event.pattern)

    is SessionEvent.SampleMeasured -> reduceSampleMeasured(event)
}

private fun buildInitialConfiguring(event: SessionEvent.VideoLoaded): SessionState.Configuring {
    val clampedOptions = event.defaultOptions.copy(
        trimStartMs = 0L,
        trimEndMs = event.video.durationMs,
    )
    val plan = FramePlanner.plan(
        video = event.video,
        trimStartMs = clampedOptions.trimStartMs,
        trimEndMs = clampedOptions.trimEndMs,
        mode = clampedOptions.mode,
    )
    val estimate = SizeEstimator.estimate(
        sampleFrameBytes = null,
        frameCount = plan.size,
        freeStorageBytes = event.freeStorageBytes,
    )
    return SessionState.Configuring(
        video = event.video,
        options = clampedOptions,
        estimate = estimate,
        isEstimatingSample = true,
        isBatterySaverOn = event.isBatterySaverOn,
    )
}

private fun SessionState.reduceFilenamePattern(pattern: FilenamePattern): SessionState = when (this) {
    is SessionState.Configuring -> copy(options = options.copy(filenamePattern = pattern))
    is SessionState.Results -> copy(batch = batch.copy(options = batch.options.copy(filenamePattern = pattern)))
    else -> this
}

private fun SessionState.reduceSampleMeasured(event: SessionEvent.SampleMeasured): SessionState {
    if (this !is SessionState.Configuring) return this
    val plan = FramePlanner.plan(video, options.trimStartMs, options.trimEndMs, options.mode)
    return copy(
        estimate = SizeEstimator.estimate(
            sampleFrameBytes = event.sampleBytes,
            frameCount = plan.size,
            freeStorageBytes = event.freeStorageBytes,
        ),
        isEstimatingSample = false,
    )
}

private fun SessionState.reduceExtractionEvent(event: SessionEvent.Extraction): SessionState = when (event) {
    is SessionEvent.ExtractionStarted -> startExtraction(event)

    is SessionEvent.ExtractionProgressed -> reduceExtractionProgressed(event)

    is SessionEvent.PartialUriRecorded ->
        if (this is SessionState.Extracting) copy(partialSavedUris = partialSavedUris + event.uriString) else this

    is SessionEvent.PartialUrisSnapshotted ->
        if (this is SessionState.Extracting) copy(partialSavedUris = event.uris) else this

    SessionEvent.CancelRequested ->
        if (this is SessionState.Extracting) {
            val askPartial = kind == ExtractionKind.SAVE_GALLERY && partialSavedUris.isNotEmpty()
            copy(isCancelling = true, showCancelPartialDialog = askPartial)
        } else {
            this
        }

    SessionEvent.CancelCompleted ->
        if (this is SessionState.Extracting) returnAfterExportOrCancel(this, savedUris = emptyList()) else this

    is SessionEvent.ThumbnailsCompleted -> SessionState.Results(batch = event.batch)

    is SessionEvent.SaveCompleted -> when (this) {
        is SessionState.Extracting -> returnAfterExportOrCancel(this, savedUris = event.savedUris)
        is SessionState.Results -> copy(lastSavedBatchUris = event.savedUris)
        else -> this
    }
}

private fun SessionState.reduceExtractionProgressed(event: SessionEvent.ExtractionProgressed): SessionState {
    if (this !is SessionState.Extracting) return this
    val hasNewPreview = event.latestPreviewPath != null
    return copy(
        done = event.done,
        total = event.total,
        elapsedMs = event.elapsedMs,
        etaMs = event.etaMs,
        latestPreviewPath = event.latestPreviewPath ?: latestPreviewPath,
        latestFrameIndex = if (hasNewPreview) event.latestFrameIndex else latestFrameIndex,
        latestFrameTimeUs = if (hasNewPreview) event.latestFrameTimeUs else latestFrameTimeUs,
    )
}

private fun SessionState.startExtraction(event: SessionEvent.ExtractionStarted): SessionState = when (this) {
    is SessionState.Configuring ->
        SessionState.Extracting(video = video, options = options, kind = event.kind, total = event.total)

    is SessionState.Results ->
        SessionState.Extracting(
            video = batch.video,
            options = batch.options,
            kind = event.kind,
            total = event.total,
            returnToBatch = batch,
        )

    else -> this
}

private fun SessionState.reduceResultsEvent(event: SessionEvent.Results): SessionState {
    if (this !is SessionState.Results) return this
    return when (event) {
        SessionEvent.EnterSelectionMode ->
            if (batch.items.isNotEmpty()) copy(isSelecting = true) else this

        SessionEvent.ExitSelectionMode ->
            copy(selection = SelectionReducer.clear(), isSelecting = false)

        is SessionEvent.ToggleFrameSelection -> reduceToggleSelection(event.index)

        is SessionEvent.ApplyDragSelection -> reduceDragSelection(event)

        SessionEvent.SelectAllFrames -> copy(
            selection = SelectionReducer.selectAll(batch.items.size),
            isSelecting = batch.items.isNotEmpty(),
        )

        SessionEvent.ClearFrameSelection ->
            copy(selection = SelectionReducer.clear())

        SessionEvent.InvertFrameSelection -> copy(
            selection = SelectionReducer.invert(selection, batch.items.size),
            isSelecting = batch.items.isNotEmpty(),
        )

        is SessionEvent.SelectEveryNthFrame -> copy(
            selection = SelectionReducer.selectEveryNth(batch.items.size, event.n),
            isSelecting = batch.items.isNotEmpty(),
        )

        is SessionEvent.OpenFrameViewer -> viewFrameAt(event.index)

        SessionEvent.CloseFrameViewer -> copy(viewingFrameIndex = null)

        is SessionEvent.StepViewerFrame -> stepViewerBy(event.delta)

        is SessionEvent.ScrubViewerFrame -> viewFrameAt(event.index)

        SessionEvent.UndoBatchCleared -> copy(lastSavedBatchUris = emptyList())
    }
}

private fun SessionState.Results.reduceToggleSelection(index: Int): SessionState.Results {
    val next = SelectionReducer.toggle(selection, index)
    val staySelecting = if (viewingFrameIndex != null) next.isNotEmpty() else true
    return copy(selection = next, isSelecting = staySelecting)
}

private fun SessionState.Results.reduceDragSelection(event: SessionEvent.ApplyDragSelection): SessionState.Results {
    val next = SelectionReducer.applyRange(
        baseSelection = event.baseSelection,
        anchorIndex = event.anchorIndex,
        currentIndex = event.currentIndex,
        totalCount = batch.items.size,
        adding = event.adding,
    )
    return copy(selection = next, isSelecting = true)
}

private fun SessionState.Results.viewFrameAt(index: Int): SessionState.Results = if (batch.items.isNotEmpty()) {
    copy(viewingFrameIndex = index.coerceIn(0, batch.items.lastIndex))
} else {
    this
}

private fun SessionState.Results.stepViewerBy(delta: Int): SessionState.Results =
    if (viewingFrameIndex != null && batch.items.isNotEmpty()) {
        copy(viewingFrameIndex = (viewingFrameIndex + delta).coerceIn(0, batch.items.lastIndex))
    } else {
        this
    }

private fun SessionState.reduceNavigationEvent(event: SessionEvent.Navigation): SessionState = when (event) {
    is SessionEvent.ExtractionFailed -> buildFailedState(event.error)
    SessionEvent.NavigateBack -> reduceNavigateBack(this)
    SessionEvent.ResetToHome -> SessionState.Idle
}

private fun SessionState.buildFailedState(error: ExtractError): SessionState.Failed {
    val prevVideo = when (this) {
        is SessionState.Configuring -> video
        is SessionState.Extracting -> video
        is SessionState.Results -> batch.video
        is SessionState.Failed -> previousVideo
        SessionState.Idle, is SessionState.LoadingVideo -> null
    }
    val prevOptions = when (this) {
        is SessionState.Configuring -> options
        is SessionState.Extracting -> options
        is SessionState.Results -> batch.options
        is SessionState.Failed -> previousOptions
        SessionState.Idle, is SessionState.LoadingVideo -> null
    }
    return SessionState.Failed(error = error, previousVideo = prevVideo, previousOptions = prevOptions)
}

private fun SessionState.updateConfiguringOptions(
    markReEstimate: Boolean,
    transform: (VideoInfo, ExtractOptions) -> ExtractOptions,
): SessionState {
    if (this !is SessionState.Configuring) return this
    val nextOptions = transform(video, options)
    val plan = FramePlanner.plan(video, nextOptions.trimStartMs, nextOptions.trimEndMs, nextOptions.mode)
    val sampleBytes = if (markReEstimate) {
        null
    } else {
        val currentEst = estimate.estimatedBytes
        val currentCount = estimate.frameCount
        if (currentEst != null && currentCount > 0) currentEst / currentCount else null
    }
    return copy(
        options = nextOptions,
        estimate = SizeEstimator.estimate(
            sampleFrameBytes = sampleBytes,
            frameCount = plan.size,
            freeStorageBytes = estimate.freeStorageBytes,
        ),
        isEstimatingSample = markReEstimate || isEstimatingSample,
    )
}

private fun returnAfterExportOrCancel(state: SessionState.Extracting, savedUris: List<String>): SessionState {
    val batch = state.returnToBatch
    return if (batch != null) {
        SessionState.Results(batch = batch, lastSavedBatchUris = savedUris)
    } else {
        configuringFor(state.video, state.options)
    }
}

private fun reduceNavigateBack(state: SessionState): SessionState = when (state) {
    SessionState.Idle, is SessionState.LoadingVideo, is SessionState.Configuring -> SessionState.Idle

    is SessionState.Extracting -> state.copy(isCancelling = true)

    is SessionState.Results -> when {
        state.viewingFrameIndex != null -> state.copy(viewingFrameIndex = null)
        state.selection.isNotEmpty() || state.isSelecting -> state.copy(selection = emptySet(), isSelecting = false)
        else -> configuringFor(state.batch.video, state.batch.options)
    }

    is SessionState.Failed -> {
        val prevVideo = state.previousVideo
        val prevOptions = state.previousOptions
        if (prevVideo != null && prevOptions != null) {
            configuringFor(prevVideo, prevOptions)
        } else {
            SessionState.Idle
        }
    }
}

private fun configuringFor(video: VideoInfo, options: ExtractOptions): SessionState.Configuring {
    val plan = FramePlanner.plan(video, options.trimStartMs, options.trimEndMs, options.mode)
    return SessionState.Configuring(
        video = video,
        options = options,
        estimate = SizeEstimator.estimate(null, plan.size, null),
        isEstimatingSample = true,
    )
}
