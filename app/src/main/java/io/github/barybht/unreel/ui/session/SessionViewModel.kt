// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.session

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.barybht.unreel.R
import io.github.barybht.unreel.core.CrashRecorder
import io.github.barybht.unreel.core.DiagnosticsSnapshot
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.ExtractError
import io.github.barybht.unreel.core.TimeFormatting
import io.github.barybht.unreel.core.UiText
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.encoding.QualityMapper
import io.github.barybht.unreel.engine.ExtractMode
import io.github.barybht.unreel.engine.ExtractOptions
import io.github.barybht.unreel.engine.ExtractedFrameItem
import io.github.barybht.unreel.engine.ExtractionFailureException
import io.github.barybht.unreel.engine.ExtractionPipeline
import io.github.barybht.unreel.engine.FramePlanner
import io.github.barybht.unreel.engine.FrameTarget
import io.github.barybht.unreel.engine.MetadataResult
import io.github.barybht.unreel.engine.ScaleOption
import io.github.barybht.unreel.engine.VideoInfo
import io.github.barybht.unreel.engine.VideoMetadataReader
import io.github.barybht.unreel.settings.FilenamePattern
import io.github.barybht.unreel.settings.Prefs
import io.github.barybht.unreel.settings.ThemeMode
import io.github.barybht.unreel.settings.UserSettings
import io.github.barybht.unreel.storage.DeviceEnvironment
import io.github.barybht.unreel.storage.ForegroundWorkController
import io.github.barybht.unreel.storage.FrameSaver
import io.github.barybht.unreel.storage.ThumbCacheStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface SessionEffect {
    data class ShowSnackbar(
        val message: UiText,
        val actionLabel: UiText? = null,
        val secondaryActionLabel: UiText? = null,
        val canOpenPhotos: Boolean = false,
        val canUndoBatch: Boolean = false,
    ) : SessionEffect

    data class ShareFrames(val uriStrings: List<String>, val mimeType: String) : SessionEffect

    data object OpenPhotosApp : SessionEffect
}

/**
 * Coordinates the Unreel session flow without holding an Android Context reference.
 */
class SessionViewModel(
    private val metadataReader: VideoMetadataReader,
    private val pipeline: ExtractionPipeline,
    private val mediaStoreSaver: FrameSaver,
    private val zipExporter: FrameSaver,
    private val thumbCache: ThumbCacheStore,
    private val prefs: Prefs,
    private val deviceEnvironment: DeviceEnvironment,
    private val foregroundWorkController: ForegroundWorkController,
    private val crashRecorder: CrashRecorder,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private val mutableState = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = mutableState.asStateFlow()

    private val mutablePoster = MutableStateFlow<Bitmap?>(null)
    val poster: StateFlow<Bitmap?> = mutablePoster.asStateFlow()

    val settings: StateFlow<UserSettings> = prefs.settings

    private val mutableSettingsOpen = MutableStateFlow(false)
    val settingsOpen: StateFlow<Boolean> = mutableSettingsOpen.asStateFlow()

    private val mutableCacheSizeBytes = MutableStateFlow(0L)
    val cacheSizeBytes: StateFlow<Long> = mutableCacheSizeBytes.asStateFlow()

    private val mutableEffects = MutableSharedFlow<SessionEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<SessionEffect> = mutableEffects.asSharedFlow()

    private val viewerCacheLock = Any()
    private val viewerFrameCache = LinkedHashMap<String, Bitmap>(MAX_VIEWER_CACHE_ENTRIES + 1, 0.75f, true)
    private val partialUrisLock = Any()
    private val activePartialSavedUris = mutableListOf<String>()

    private var activeJob: Job? = null
    private var estimateJob: Job? = null
    private var lastVideoInfo: VideoInfo? = null
    private var lastError: ExtractError? = null

    init {
        viewModelScope.launch(dispatchers.main) {
            foregroundWorkController.cancelRequests.collect {
                onCancelExtraction()
            }
        }
    }

    fun onVideoPicked(uriString: String) {
        activeJob?.cancel()
        estimateJob?.cancel()
        clearViewerCache()
        dispatch(SessionEvent.VideoPickStarted(uriString))
        activeJob = viewModelScope.launch(dispatchers.main) {
            try {
                when (val result = metadataReader.read(uriString)) {
                    is MetadataResult.Failure -> {
                        lastError = result.error
                        dispatch(SessionEvent.ExtractionFailed(result.error))
                    }

                    is MetadataResult.Success -> {
                        lastVideoInfo = result.video
                        lastError = null
                        crashRecorder.recordVideoProfile(
                            codec = result.video.codec,
                            resolution = "${result.video.effectiveWidth}x${result.video.effectiveHeight}",
                        )
                        replacePoster(result.poster)
                        val userSettings = prefs.settings.value
                        val defaultFormat = userSettings.defaultFormat
                        val options = ExtractOptions(
                            trimStartMs = 0L,
                            trimEndMs = result.video.durationMs,
                            mode = ExtractMode.EveryNSeconds(),
                            format = defaultFormat,
                            quality = userSettings.qualityFor(defaultFormat),
                            scale = ScaleOption.FULL,
                            filenamePattern = userSettings.filenamePattern,
                        )
                        val freeBytes = deviceEnvironment.availableStorageBytes().takeIf { it >= 0L }
                        dispatch(
                            SessionEvent.VideoLoaded(
                                video = result.video,
                                defaultOptions = options,
                                freeStorageBytes = freeBytes,
                                isBatterySaverOn = deviceEnvironment.isBatterySaverEnabled(),
                            ),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                crashRecorder.recordUncaughtCrash(e)
                onError(extractErrorFrom(e))
            }
        }
    }

    fun onTrimChanged(startMs: Long, endMs: Long) {
        dispatch(SessionEvent.TrimChanged(startMs, endMs))
    }

    fun onModeChanged(mode: ExtractMode) {
        dispatch(SessionEvent.ModeChanged(mode))
    }

    fun onFormatSelected(format: ImageFormat) {
        val rememberedQuality = prefs.settings.value.qualityFor(format)
        dispatch(SessionEvent.FormatChanged(format, rememberedQuality))
        scheduleSampleEstimate(immediate = false)
    }

    fun onQualityChanged(quality: Int) {
        val current = mutableState.value as? SessionState.Configuring ?: return
        val clamped = QualityMapper.clampQuality(quality)
        prefs.setQualityFor(current.options.format, clamped)
        dispatch(SessionEvent.QualityChanged(clamped))
        scheduleSampleEstimate(immediate = false)
    }

    fun onScaleChanged(scale: ScaleOption) {
        dispatch(SessionEvent.ScaleChanged(scale))
        scheduleSampleEstimate(immediate = false)
    }

    fun onExtractThumbnails() {
        val current = mutableState.value as? SessionState.Configuring ?: return
        val plan = FramePlanner.plan(
            current.video,
            current.options.trimStartMs,
            current.options.trimEndMs,
            current.options.mode,
        )
        if (plan.size == 0) {
            onError(ExtractError.UnsupportedVideo)
            return
        }

        activeJob?.cancel()
        estimateJob?.cancel()
        dispatch(SessionEvent.ExtractionStarted(ExtractionKind.THUMBNAILS, plan.size))
        foregroundWorkController.startExtractionNotification()

        activeJob = viewModelScope.launch(dispatchers.main) {
            try {
                val result = pipeline.extractThumbnails(
                    video = current.video,
                    options = current.options,
                    plan = plan,
                ) { progress ->
                    dispatch(
                        SessionEvent.ExtractionProgressed(
                            done = progress.done,
                            total = progress.total,
                            elapsedMs = progress.elapsedMs,
                            etaMs = progress.etaMs,
                            latestPreviewPath = progress.latestPreviewPath,
                            latestFrameIndex = progress.latestFrameIndex,
                            latestFrameTimeUs = progress.latestFrameTimeUs,
                        ),
                    )
                    foregroundWorkController.updateProgress(progress.done, progress.total)
                }
                result.onSuccess { batch ->
                    dispatch(SessionEvent.ThumbnailsCompleted(batch))
                }.onFailure { throwable ->
                    crashRecorder.recordUncaughtCrash(throwable)
                    onError(extractErrorFrom(throwable))
                }
            } catch (_: CancellationException) {
                dispatch(SessionEvent.CancelCompleted)
            } catch (e: Exception) {
                crashRecorder.recordUncaughtCrash(e)
                onError(extractErrorFrom(e))
            } finally {
                foregroundWorkController.stopExtractionNotification()
                refreshCacheSize()
            }
        }
    }

    fun onSaveAllDirectly() {
        val current = mutableState.value as? SessionState.Configuring ?: return
        val plan = FramePlanner.plan(
            current.video,
            current.options.trimStartMs,
            current.options.trimEndMs,
            current.options.mode,
        )
        if (plan.size == 0) return
        if (!checkStorageFits(current.estimate.highBytes)) return

        runFullResExport(
            video = current.video,
            options = current.options,
            targets = plan.targets,
            useIndexLookup = plan.useIndexLookup,
            kind = ExtractionKind.SAVE_GALLERY,
            saver = mediaStoreSaver,
        )
    }

    fun onSaveSelectedToGallery() {
        val current = mutableState.value as? SessionState.Results ?: return
        val targets = selectedOrAllTargets(current)
        if (targets.isEmpty()) return

        runFullResExport(
            video = current.batch.video,
            options = current.batch.options,
            targets = targets,
            useIndexLookup = targets.all { it.sourceFrameIndex != null },
            kind = ExtractionKind.SAVE_GALLERY,
            saver = mediaStoreSaver,
        )
    }

    fun onSaveSelectedAsZip() {
        val current = mutableState.value as? SessionState.Results ?: return
        val targets = selectedOrAllTargets(current)
        if (targets.isEmpty()) return

        runFullResExport(
            video = current.batch.video,
            options = current.batch.options,
            targets = targets,
            useIndexLookup = targets.all { it.sourceFrameIndex != null },
            kind = ExtractionKind.SAVE_ZIP,
            saver = zipExporter,
        )
    }

    fun onShareSelected() {
        val current = mutableState.value as? SessionState.Results ?: return
        val targets = selectedOrAllTargets(current)
        if (targets.isEmpty()) return
        if (targets.size > MAX_SHARE_FRAMES) {
            mutableEffects.tryEmit(
                SessionEffect.ShowSnackbar(UiText.Res(R.string.error_share_limit)),
            )
            return
        }

        runFullResExport(
            video = current.batch.video,
            options = current.batch.options,
            targets = targets,
            useIndexLookup = targets.all { it.sourceFrameIndex != null },
            kind = ExtractionKind.SHARE,
            saver = thumbCache.createShareSaver(),
        )
    }

    fun onSaveSingleFrame(frameIndex: Int) {
        val current = mutableState.value as? SessionState.Results ?: return
        val item = current.batch.items.getOrNull(frameIndex) ?: return
        val target = FrameTarget(item.index, item.sourceFrameIndex, item.timeUs)
        runFullResExport(
            video = current.batch.video,
            options = current.batch.options,
            targets = listOf(target),
            useIndexLookup = item.sourceFrameIndex != null,
            kind = ExtractionKind.SAVE_GALLERY,
            saver = mediaStoreSaver,
        )
    }

    fun onShareSingleFrame(frameIndex: Int) {
        val current = mutableState.value as? SessionState.Results ?: return
        val item = current.batch.items.getOrNull(frameIndex) ?: return
        val target = FrameTarget(item.index, item.sourceFrameIndex, item.timeUs)
        runFullResExport(
            video = current.batch.video,
            options = current.batch.options,
            targets = listOf(target),
            useIndexLookup = item.sourceFrameIndex != null,
            kind = ExtractionKind.SHARE,
            saver = thumbCache.createShareSaver(),
        )
    }

    fun onCancelExtraction() {
        val current = mutableState.value as? SessionState.Extracting ?: return
        activeJob?.cancel()
        val partials = synchronized(partialUrisLock) {
            (current.partialSavedUris + activePartialSavedUris).distinct()
        }
        if (partials.isNotEmpty() && current.kind == ExtractionKind.SAVE_GALLERY) {
            dispatch(SessionEvent.PartialUrisSnapshotted(partials))
        }
        dispatch(SessionEvent.CancelRequested)
        foregroundWorkController.stopExtractionNotification()
        if (current.kind != ExtractionKind.SAVE_GALLERY || partials.isEmpty()) {
            synchronized(partialUrisLock) { activePartialSavedUris.clear() }
            dispatch(SessionEvent.CancelCompleted)
        }
    }

    fun onResolvePartialCancel(deletePartial: Boolean) {
        val current = mutableState.value as? SessionState.Extracting ?: return
        val uris = synchronized(partialUrisLock) {
            val combined = (current.partialSavedUris + activePartialSavedUris).distinct()
            activePartialSavedUris.clear()
            combined
        }
        if (deletePartial && uris.isNotEmpty()) {
            viewModelScope.launch(dispatchers.main) {
                mediaStoreSaver.deleteBatch(uris)
                mutableEffects.tryEmit(
                    SessionEffect.ShowSnackbar(UiText.Res(R.string.snackbar_batch_deleted)),
                )
                dispatch(SessionEvent.CancelCompleted)
            }
        } else {
            dispatch(SessionEvent.CancelCompleted)
        }
    }

    fun onUndoLastSavedBatch() {
        val current = mutableState.value as? SessionState.Results ?: return
        val uris = current.lastSavedBatchUris
        if (uris.isEmpty()) return
        viewModelScope.launch(dispatchers.main) {
            mediaStoreSaver.deleteBatch(uris)
            dispatch(SessionEvent.UndoBatchCleared)
            mutableEffects.tryEmit(
                SessionEffect.ShowSnackbar(UiText.Res(R.string.snackbar_batch_deleted)),
            )
        }
    }

    fun onResultsEvent(event: SessionEvent.Results) {
        if (event is SessionEvent.CloseFrameViewer) {
            clearViewerCache()
        }
        dispatch(event)
    }

    fun onNavigateBack() {
        val current = mutableState.value
        if (current is SessionState.Extracting) {
            onCancelExtraction()
            return
        }
        if (current is SessionState.Results && current.viewingFrameIndex != null) {
            clearViewerCache()
        }
        dispatch(SessionEvent.NavigateBack)
    }

    fun onResetToHome() {
        activeJob?.cancel()
        estimateJob?.cancel()
        clearViewerCache()
        dispatch(SessionEvent.ResetToHome)
    }

    fun onOpenSettings() {
        mutableSettingsOpen.value = true
        refreshCacheSize()
    }

    fun onCloseSettings() {
        mutableSettingsOpen.value = false
    }

    fun onSetDefaultFormat(format: ImageFormat) = prefs.setDefaultFormat(format)

    fun onSetDefaultQuality(format: ImageFormat, quality: Int) = prefs.setQualityFor(format, quality)

    fun onSetFilenamePattern(pattern: FilenamePattern) {
        prefs.setFilenamePattern(pattern)
        dispatch(SessionEvent.FilenamePatternChanged(pattern))
    }

    fun onSetThemeMode(mode: ThemeMode) = prefs.setThemeMode(mode)

    fun onClearCache() {
        viewModelScope.launch(dispatchers.main) {
            clearViewerCache()
            thumbCache.clearAll()
            refreshCacheSize()
            mutableEffects.tryEmit(
                SessionEffect.ShowSnackbar(UiText.Res(R.string.snackbar_cache_cleared)),
            )
        }
    }

    suspend fun loadThumbnail(path: String): Bitmap? = thumbCache.loadThumbnail(path)

    suspend fun loadFullFrame(item: ExtractedFrameItem): Bitmap? {
        val current = mutableState.value as? SessionState.Results ?: return null
        val cacheKey = "${current.batch.batchId}_${item.index}"
        synchronized(viewerCacheLock) {
            viewerFrameCache[cacheKey]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val decoded = pipeline.decodeViewerFrame(current.batch.video, item) ?: return null
        synchronized(viewerCacheLock) {
            viewerFrameCache[cacheKey] = decoded
            while (viewerFrameCache.size > MAX_VIEWER_CACHE_ENTRIES) {
                val eldestKey = viewerFrameCache.entries.firstOrNull()?.key ?: break
                viewerFrameCache.remove(eldestKey)
            }
        }
        return decoded
    }

    fun buildDiagnosticsSnapshot(
        appVersionName: String,
        appVersionCode: Int,
        androidRelease: String,
        sdkInt: Int,
        manufacturer: String,
        model: String,
    ): DiagnosticsSnapshot {
        val video = lastVideoInfo
        val codec = video?.codec ?: crashRecorder.lastVideoCodec()
        val resolution = video?.let { "${it.effectiveWidth}x${it.effectiveHeight}" }
            ?: crashRecorder.lastVideoResolution()
        return DiagnosticsSnapshot(
            appVersionName = appVersionName,
            appVersionCode = appVersionCode,
            androidRelease = androidRelease,
            sdkInt = sdkInt,
            deviceManufacturer = manufacturer,
            deviceModel = model,
            videoCodec = codec,
            videoResolution = resolution,
            lastError = lastError,
            lastCrash = crashRecorder.lastCrashSummary(),
        )
    }

    private fun runFullResExport(
        video: VideoInfo,
        options: ExtractOptions,
        targets: List<FrameTarget>,
        useIndexLookup: Boolean,
        kind: ExtractionKind,
        saver: FrameSaver,
    ) {
        activeJob?.cancel()
        estimateJob?.cancel()
        synchronized(partialUrisLock) { activePartialSavedUris.clear() }
        val existingThumbs = (mutableState.value as? SessionState.Results)
            ?.batch
            ?.items
            ?.associate { it.index to it.thumbPath }
            .orEmpty()
        dispatch(SessionEvent.ExtractionStarted(kind, targets.size))
        foregroundWorkController.startExtractionNotification()

        activeJob = viewModelScope.launch(dispatchers.main) {
            try {
                val result = pipeline.exportFullResolution(
                    video = video,
                    options = options,
                    targets = targets,
                    useIndexLookup = useIndexLookup,
                    saver = saver,
                    onPartialUriSaved = { uri ->
                        synchronized(partialUrisLock) { activePartialSavedUris.add(uri) }
                    },
                ) { progress ->
                    val previewPath = progress.latestPreviewPath
                        ?: progress.latestFrameIndex?.let { existingThumbs[it] }
                    dispatch(
                        SessionEvent.ExtractionProgressed(
                            done = progress.done,
                            total = progress.total,
                            elapsedMs = progress.elapsedMs,
                            etaMs = progress.etaMs,
                            latestPreviewPath = previewPath,
                            latestFrameIndex = progress.latestFrameIndex,
                            latestFrameTimeUs = progress.latestFrameTimeUs,
                        ),
                    )
                    foregroundWorkController.updateProgress(progress.done, progress.total)
                }

                result.onSuccess { saveResult ->
                    synchronized(partialUrisLock) { activePartialSavedUris.clear() }
                    dispatch(SessionEvent.SaveCompleted(saveResult.savedUris))
                    emitExportCompleteEffect(
                        kind,
                        saveResult.savedCount,
                        saveResult.destinationDisplayName,
                        saveResult.savedUris,
                        options.format,
                    )
                }.onFailure { throwable ->
                    synchronized(partialUrisLock) { activePartialSavedUris.clear() }
                    crashRecorder.recordUncaughtCrash(throwable)
                    onError(extractErrorFrom(throwable))
                }
            } catch (_: CancellationException) {
                val current = mutableState.value
                if (current is SessionState.Extracting && !current.showCancelPartialDialog) {
                    synchronized(partialUrisLock) { activePartialSavedUris.clear() }
                    dispatch(SessionEvent.CancelCompleted)
                }
            } catch (e: Exception) {
                synchronized(partialUrisLock) { activePartialSavedUris.clear() }
                crashRecorder.recordUncaughtCrash(e)
                onError(extractErrorFrom(e))
            } finally {
                foregroundWorkController.stopExtractionNotification()
            }
        }
    }

    private fun emitExportCompleteEffect(
        kind: ExtractionKind,
        savedCount: Int,
        destinationName: String,
        savedUris: List<String>,
        format: ImageFormat,
    ) {
        when (kind) {
            ExtractionKind.SAVE_GALLERY -> {
                val formatted = TimeFormatting.formatNumber(savedCount)
                mutableEffects.tryEmit(
                    SessionEffect.ShowSnackbar(
                        message = UiText.Plural(R.plurals.snackbar_saved_to_gallery, savedCount, listOf(formatted)),
                        actionLabel = UiText.Res(R.string.action_open_in_photos),
                        secondaryActionLabel = UiText.Res(R.string.action_undo),
                        canOpenPhotos = true,
                        canUndoBatch = savedUris.isNotEmpty(),
                    ),
                )
            }

            ExtractionKind.SAVE_ZIP -> {
                mutableEffects.tryEmit(
                    SessionEffect.ShowSnackbar(
                        message = UiText.Res(R.string.snackbar_saved_zip, listOf(destinationName)),
                    ),
                )
            }

            ExtractionKind.SHARE -> {
                if (savedUris.isNotEmpty()) {
                    mutableEffects.tryEmit(
                        SessionEffect.ShareFrames(uriStrings = savedUris, mimeType = format.mimeType),
                    )
                }
            }

            ExtractionKind.THUMBNAILS -> Unit
        }
    }

    private fun scheduleSampleEstimate(immediate: Boolean) {
        estimateJob?.cancel()
        estimateJob = viewModelScope.launch(dispatchers.main) {
            if (!immediate) {
                delay(ESTIMATE_DEBOUNCE_MS)
            }
            val current = mutableState.value as? SessionState.Configuring ?: return@launch
            val sampleBytes = pipeline.measureSampleFrameBytes(current.video, current.options)
            val freeBytes = deviceEnvironment.availableStorageBytes().takeIf { it >= 0L }
            dispatch(SessionEvent.SampleMeasured(sampleBytes, freeBytes))
        }
    }

    private fun checkStorageFits(neededBytes: Long?): Boolean {
        val freeBytes = deviceEnvironment.availableStorageBytes()
        if (neededBytes != null && freeBytes >= 0L && neededBytes > freeBytes) {
            onError(ExtractError.NotEnoughSpace(neededBytes = neededBytes, freeBytes = freeBytes))
            return false
        }
        return true
    }

    private fun selectedOrAllTargets(state: SessionState.Results): List<FrameTarget> {
        val chosenIndices = when {
            state.selection.isNotEmpty() -> state.selection.sorted()
            state.isSelecting -> emptyList()
            else -> state.batch.items.indices.toList()
        }
        return chosenIndices.mapNotNull { idx ->
            state.batch.items.getOrNull(idx)?.let { item ->
                FrameTarget(item.index, item.sourceFrameIndex, item.timeUs)
            }
        }
    }

    private fun refreshCacheSize() {
        viewModelScope.launch(dispatchers.main) {
            mutableCacheSizeBytes.value = thumbCache.cacheSizeBytes()
        }
    }

    private fun onError(error: ExtractError) {
        lastError = error
        dispatch(SessionEvent.ExtractionFailed(error))
    }

    private fun extractErrorFrom(throwable: Throwable): ExtractError =
        (throwable as? ExtractionFailureException)?.extractError
            ?: ExtractError.Unexpected(throwable::class.java.simpleName)

    private fun dispatch(event: SessionEvent) {
        var enteredConfiguring = false
        var retiredBatchId: String? = null
        mutableState.update { current ->
            val next = current.reduce(event)
            val prevBatch = current.activeBatchId()
            val nextBatch = next.activeBatchId()
            if (prevBatch != null && prevBatch != nextBatch) {
                retiredBatchId = prevBatch
            }
            enteredConfiguring = current !is SessionState.Configuring &&
                next is SessionState.Configuring &&
                next.isEstimatingSample
            next
        }
        retiredBatchId?.let { batchId ->
            viewModelScope.launch(dispatchers.io) {
                thumbCache.clearBatch(batchId)
                mutableCacheSizeBytes.value = thumbCache.cacheSizeBytes()
            }
        }
        if (enteredConfiguring) {
            clearViewerCache()
            scheduleSampleEstimate(immediate = true)
        }
    }

    private fun SessionState.activeBatchId(): String? = when (this) {
        is SessionState.Results -> batch.batchId
        is SessionState.Extracting -> returnToBatch?.batchId
        else -> null
    }

    private fun replacePoster(next: Bitmap?) {
        val old = mutablePoster.value
        mutablePoster.value = next
        if (old != null && old !== next && !old.isRecycled) {
            old.recycle()
        }
    }

    private fun clearViewerCache() {
        synchronized(viewerCacheLock) {
            viewerFrameCache.clear()
        }
    }

    override fun onCleared() {
        activeJob?.cancel()
        estimateJob?.cancel()
        mutableState.value.activeBatchId()?.let { batchId ->
            thumbCache.clearBatch(batchId)
        }
        clearViewerCache()
        replacePoster(null)
    }

    class Factory(private val creator: () -> SessionViewModel) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = creator() as T
    }

    private companion object {
        const val ESTIMATE_DEBOUNCE_MS = 300L
        const val MAX_SHARE_FRAMES = 50
        const val MAX_VIEWER_CACHE_ENTRIES = 3
    }
}
