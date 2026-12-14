// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.session

import android.graphics.Bitmap
import app.cash.turbine.test
import io.github.barybht.unreel.core.Clock
import io.github.barybht.unreel.core.CrashFormatter
import io.github.barybht.unreel.core.CrashRecorder
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.ExtractError
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.encoding.EncoderRegistry
import io.github.barybht.unreel.encoding.ImageEncoder
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.encoding.QualityMapper
import io.github.barybht.unreel.engine.ExtractionPipeline
import io.github.barybht.unreel.engine.Frame
import io.github.barybht.unreel.engine.FramePlan
import io.github.barybht.unreel.engine.FrameSource
import io.github.barybht.unreel.engine.FrameSourceFactory
import io.github.barybht.unreel.engine.MetadataResult
import io.github.barybht.unreel.engine.VideoInfo
import io.github.barybht.unreel.engine.VideoMetadataReader
import io.github.barybht.unreel.settings.FilenamePattern
import io.github.barybht.unreel.settings.Prefs
import io.github.barybht.unreel.settings.ThemeMode
import io.github.barybht.unreel.settings.UserSettings
import io.github.barybht.unreel.storage.DeviceEnvironment
import io.github.barybht.unreel.storage.ForegroundWorkController
import io.github.barybht.unreel.storage.FrameSaveSession
import io.github.barybht.unreel.storage.FrameSaver
import io.github.barybht.unreel.storage.ThumbCacheStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class SessionViewModelTest {
    private val sampleVideo = VideoInfo(
        uriString = "content://fake/video.mp4",
        displayName = "video.mp4",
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
    fun pickingVideoLoadsConfiguringStateAndRemembersPerFormatQuality() = runTest {
        val prefs = FakePrefs()
        val vm = createViewModel(
            metadataResult = MetadataResult.Success(sampleVideo, poster = null),
            prefs = prefs,
        )

        vm.onVideoPicked(sampleVideo.uriString)
        advanceUntilIdle()

        val initial = vm.state.value as SessionState.Configuring
        assertEquals(ImageFormat.PNG, initial.options.format)

        vm.onFormatSelected(ImageFormat.JPEG)
        vm.onQualityChanged(73)
        advanceUntilIdle()

        vm.onFormatSelected(ImageFormat.WEBP)
        vm.onQualityChanged(94)
        advanceUntilIdle()

        // Switching back to JPEG restores the remembered JPEG quality (73)
        vm.onFormatSelected(ImageFormat.JPEG)
        advanceUntilIdle()
        val afterSwitch = vm.state.value as SessionState.Configuring
        assertEquals(73, afterSwitch.options.quality)
        assertEquals(94, prefs.settings.value.qualityFor(ImageFormat.WEBP))
    }

    @Test
    fun pickingProtectedVideoTransitionsToFailedState() = runTest {
        val vm = createViewModel(
            metadataResult = MetadataResult.Failure(ExtractError.ProtectedContent),
        )
        vm.onVideoPicked("content://fake/drm.mp4")
        advanceUntilIdle()

        val failed = vm.state.value as SessionState.Failed
        assertEquals(ExtractError.ProtectedContent, failed.error)
    }

    @Test
    fun clearCacheEmitsSnackbarEffectAndUpdatesSize() = runTest {
        val cache = FakeThumbCacheStore(initialBytes = 12_345L)
        val vm = createViewModel(
            metadataResult = MetadataResult.Success(sampleVideo, poster = null),
            thumbCache = cache,
        )

        vm.effects.test {
            vm.onClearCache()
            advanceUntilIdle()
            val effect = awaitItem()
            assertTrue(effect is SessionEffect.ShowSnackbar)
            assertEquals(0L, vm.cacheSizeBytes.value)
        }
    }

    @Test
    fun diagnosticsSnapshotFallsBackToPersistedVideoProfileAndCrashAfterRestart() = runTest {
        val crashRecorder = FakeCrashRecorder().apply {
            recordVideoProfile(codec = "HEVC", resolution = "3840x2160")
            recordUncaughtCrash(IllegalStateException("Decoder failure"))
        }
        val freshVm = createViewModel(
            metadataResult = MetadataResult.Success(sampleVideo, poster = null),
            crashRecorder = crashRecorder,
        )

        val snapshot = freshVm.buildDiagnosticsSnapshot(
            appVersionName = "0.1.0",
            appVersionCode = 1,
            androidRelease = "17",
            sdkInt = 37,
            manufacturer = "Xiaomi",
            model = "23049PCD8G",
        )

        assertEquals("HEVC", snapshot.videoCodec)
        assertEquals("3840x2160", snapshot.videoResolution)
        assertTrue(snapshot.lastCrash?.contains("IllegalStateException: Decoder failure") == true)
    }

    @Test
    fun decodeViewerFrame_usesNativeResolutionFor1080pAndCaps4kToSafeTextureLimit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
            override val io: CoroutineDispatcher = dispatcher
        }
        val recordedMaxWidths = mutableListOf<Int?>()
        val recordedIndexPlans = mutableListOf<Boolean>()
        val recordingSource = object : FrameSource {
            override fun frames(plan: FramePlan, maxWidth: Int?): Flow<Frame> {
                recordedIndexPlans.add(plan.useIndexLookup)
                recordedMaxWidths.add(maxWidth)
                return emptyFlow()
            }

            override suspend fun decodeSingleFrame(timeUs: Long, maxWidth: Int?): Bitmap? {
                recordedMaxWidths.add(maxWidth)
                return null
            }

            override fun close() = Unit
        }
        val pipeline = ExtractionPipeline(
            frameSourceFactory = FrameSourceFactory { recordingSource },
            encoderRegistry = EncoderRegistry(
                listOf(
                    FakeEncoder(ImageFormat.PNG),
                    FakeEncoder(ImageFormat.JPEG),
                    FakeEncoder(ImageFormat.WEBP),
                ),
            ),
            thumbCache = FakeThumbCacheStore(),
            dispatchers = dispatchers,
            clock = FakeClock(),
            logger = NoOpLogger(),
        )

        val item = io.github.barybht.unreel.engine.ExtractedFrameItem(
            index = 5,
            sourceFrameIndex = 15,
            timeUs = 500_000L,
            thumbPath = "/tmp/thumb_5.jpg",
        )
        pipeline.decodeViewerFrame(sampleVideo, item)
        assertTrue(recordedIndexPlans.contains(true))
        assertEquals(null, recordedMaxWidths.first())

        val video4k = sampleVideo.copy(width = 3840, height = 2160)
        recordedMaxWidths.clear()
        pipeline.decodeViewerFrame(video4k, item)
        assertEquals(listOf(2560), recordedMaxWidths)
    }

    @Test
    fun cancellingExtractionRestartsSampleEstimationOnReturnToSetup() = runTest {
        var sampleDecodeCalls = 0
        val suspendingSource = object : FrameSource {
            override fun frames(plan: FramePlan, maxWidth: Int?): Flow<Frame> = kotlinx.coroutines.flow.flow {
                kotlinx.coroutines.awaitCancellation()
            }

            override suspend fun decodeSingleFrame(timeUs: Long, maxWidth: Int?): Bitmap? {
                sampleDecodeCalls += 1
                return null
            }

            override fun close() = Unit
        }
        val vm = createViewModel(
            metadataResult = MetadataResult.Success(sampleVideo, poster = null),
            frameSource = suspendingSource,
        )

        vm.onVideoPicked(sampleVideo.uriString)
        advanceUntilIdle()
        assertEquals(1, sampleDecodeCalls)
        assertEquals(false, (vm.state.value as SessionState.Configuring).isEstimatingSample)

        vm.onExtractThumbnails()
        testScheduler.runCurrent()
        assertTrue(vm.state.value is SessionState.Extracting)

        vm.onCancelExtraction()
        advanceUntilIdle()

        val backAtSetup = vm.state.value as SessionState.Configuring
        assertEquals(false, backAtSetup.isEstimatingSample)
        assertEquals(2, sampleDecodeCalls)
    }

    @Test
    fun leavingResults_evictsRetiredThumbnailBatchAndUpdatesCacheSize() = runTest {
        val cache = FakeThumbCacheStore(initialBytes = 50_000L)
        val vm = createViewModel(
            metadataResult = MetadataResult.Success(sampleVideo, poster = null),
            thumbCache = cache,
        )

        vm.onVideoPicked(sampleVideo.uriString)
        advanceUntilIdle()
        vm.onExtractThumbnails()
        advanceUntilIdle()

        val results = vm.state.value as SessionState.Results
        val batchId = results.batch.batchId
        assertTrue(cache.clearedBatchIds.isEmpty())

        vm.onNavigateBack()
        advanceUntilIdle()

        assertTrue(vm.state.value is SessionState.Configuring)
        assertEquals(listOf(batchId), cache.clearedBatchIds)
        assertEquals(0L, vm.cacheSizeBytes.value)
    }

    private fun TestScope.createViewModel(
        metadataResult: MetadataResult,
        prefs: Prefs = FakePrefs(),
        thumbCache: ThumbCacheStore = FakeThumbCacheStore(),
        crashRecorder: CrashRecorder = FakeCrashRecorder(),
        frameSource: FrameSource = FakeFrameSource(),
    ): SessionViewModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
            override val io: CoroutineDispatcher = dispatcher
        }
        val pipeline = ExtractionPipeline(
            frameSourceFactory = FrameSourceFactory { frameSource },
            encoderRegistry = EncoderRegistry(
                listOf(
                    FakeEncoder(ImageFormat.PNG),
                    FakeEncoder(ImageFormat.JPEG),
                    FakeEncoder(ImageFormat.WEBP),
                ),
            ),
            thumbCache = thumbCache,
            dispatchers = dispatchers,
            clock = FakeClock(),
            logger = NoOpLogger(),
        )
        return SessionViewModel(
            metadataReader = FakeMetadataReader(metadataResult),
            pipeline = pipeline,
            mediaStoreSaver = FakeFrameSaver(),
            zipExporter = FakeFrameSaver(),
            thumbCache = thumbCache,
            prefs = prefs,
            deviceEnvironment = FakeDeviceEnvironment(),
            foregroundWorkController = FakeForegroundWorkController(),
            crashRecorder = crashRecorder,
            dispatchers = dispatchers,
        )
    }

    private class FakeMetadataReader(private val result: MetadataResult) : VideoMetadataReader {
        override suspend fun read(uriString: String): MetadataResult = result
    }

    private class FakeFrameSource : FrameSource {
        override fun frames(plan: FramePlan, maxWidth: Int?): Flow<Frame> = emptyFlow()

        override suspend fun decodeSingleFrame(timeUs: Long, maxWidth: Int?): Bitmap? = null

        override fun close() = Unit
    }

    private class FakeEncoder(override val format: ImageFormat) : ImageEncoder {
        override val usesQuality: Boolean = format.usesQuality

        override fun encode(bitmap: Bitmap, quality: Int, out: OutputStream): Boolean = true
    }

    private class FakeFrameSaver : FrameSaver {
        val deletedBatches = mutableListOf<List<String>>()

        override suspend fun beginSession(sanitizedBaseName: String, format: ImageFormat): FrameSaveSession =
            object : FrameSaveSession {
                override val destinationDisplayName: String = sanitizedBaseName

                override suspend fun writeFrame(filename: String, bytes: ByteArray): String = "content://fake/$filename"

                override suspend fun finish(): List<String> = emptyList()

                override suspend fun abort() = Unit
            }

        override suspend fun deleteBatch(uris: List<String>): Int {
            deletedBatches.add(uris)
            return uris.size
        }
    }

    private class FakeThumbCacheStore(initialBytes: Long = 0L) : ThumbCacheStore {
        private var sizeBytes = initialBytes
        val clearedBatchIds = mutableListOf<String>()

        override fun createThumbFile(batchId: String, frameIndex: Int): File =
            File.createTempFile("unreel_test_$frameIndex", ".jpg")

        override suspend fun loadThumbnail(path: String, reqWidthPx: Int): Bitmap? = null

        override fun clearBatch(batchId: String) {
            clearedBatchIds.add(batchId)
            sizeBytes = 0L
        }

        override suspend fun clearAll() {
            sizeBytes = 0L
        }

        override suspend fun cacheSizeBytes(): Long = sizeBytes

        override fun createShareSaver(): FrameSaver = FakeFrameSaver()
    }

    private class FakePrefs : Prefs {
        private val state = MutableStateFlow(UserSettings())
        override val settings: StateFlow<UserSettings> = state.asStateFlow()

        override fun setDefaultFormat(format: ImageFormat) {
            state.value = state.value.copy(defaultFormat = format)
        }

        override fun setQualityFor(format: ImageFormat, quality: Int) {
            val clamped = QualityMapper.clampQuality(quality)
            state.value = state.value.copy(qualityByFormat = state.value.qualityByFormat + (format to clamped))
        }

        override fun setFilenamePattern(pattern: FilenamePattern) {
            state.value = state.value.copy(filenamePattern = pattern)
        }

        override fun setThemeMode(mode: ThemeMode) {
            state.value = state.value.copy(themeMode = mode)
        }
    }

    private class FakeDeviceEnvironment : DeviceEnvironment {
        override fun availableStorageBytes(): Long = 10_000_000_000L

        override fun isBatterySaverEnabled(): Boolean = false
    }

    private class FakeForegroundWorkController : ForegroundWorkController {
        private val cancels = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        override val cancelRequests: SharedFlow<Unit> = cancels.asSharedFlow()

        override fun startExtractionNotification() = Unit

        override fun updateProgress(done: Int, total: Int) = Unit

        override fun stopExtractionNotification() = Unit
    }

    private class FakeCrashRecorder : CrashRecorder {
        private var crashSummary: String? = null
        private var codec: String? = null
        private var resolution: String? = null

        override fun recordUncaughtCrash(throwable: Throwable) {
            crashSummary = CrashFormatter.format(throwable)
        }

        override fun recordVideoProfile(codec: String, resolution: String) {
            this.codec = codec
            this.resolution = resolution
        }

        override fun lastCrashSummary(): String? = crashSummary

        override fun lastVideoCodec(): String? = codec

        override fun lastVideoResolution(): String? = resolution
    }

    private class FakeClock : Clock {
        override fun elapsedRealtimeMs(): Long = 1_000L
    }

    private class NoOpLogger : Logger {
        override fun debug(tag: String, message: String) = Unit

        override fun warn(tag: String, message: String, throwable: Throwable?) = Unit

        override fun error(tag: String, message: String, throwable: Throwable?) = Unit
    }
}
