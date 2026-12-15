// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel

import android.content.Context
import io.github.barybht.unreel.core.AndroidLogger
import io.github.barybht.unreel.core.Clock
import io.github.barybht.unreel.core.CrashRecorder
import io.github.barybht.unreel.core.DefaultDispatcherProvider
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.core.SharedPrefsCrashRecorder
import io.github.barybht.unreel.core.SystemClock
import io.github.barybht.unreel.encoding.EncoderRegistry
import io.github.barybht.unreel.engine.AdaptiveFrameSource
import io.github.barybht.unreel.engine.AndroidVideoMetadataReader
import io.github.barybht.unreel.engine.ExtractionPipeline
import io.github.barybht.unreel.engine.FrameSourceFactory
import io.github.barybht.unreel.engine.MediaCodecFrameSource
import io.github.barybht.unreel.engine.RetrieverFrameSource
import io.github.barybht.unreel.engine.VideoMetadataReader
import io.github.barybht.unreel.settings.Prefs
import io.github.barybht.unreel.settings.SharedPrefsStore
import io.github.barybht.unreel.storage.AndroidDeviceEnvironment
import io.github.barybht.unreel.storage.AndroidForegroundWorkController
import io.github.barybht.unreel.storage.DeviceEnvironment
import io.github.barybht.unreel.storage.ForegroundWorkController
import io.github.barybht.unreel.storage.FrameSaver
import io.github.barybht.unreel.storage.MediaStoreSaver
import io.github.barybht.unreel.storage.MediaStoreVideoLibraryRepository
import io.github.barybht.unreel.storage.ThumbCache
import io.github.barybht.unreel.storage.VideoLibraryRepository
import io.github.barybht.unreel.storage.ZipExporter
import io.github.barybht.unreel.ui.picker.VideoPickerViewModel
import io.github.barybht.unreel.ui.session.SessionViewModel

/**
 * Hand-written manual dependency wiring for the entire application (no DI framework).
 */
class AppContainer(appContext: Context) {
    private val context: Context = appContext.applicationContext

    val dispatchers: DispatcherProvider = DefaultDispatcherProvider()
    val clock: Clock = SystemClock()
    val logger: Logger = AndroidLogger()
    val crashRecorder: CrashRecorder = SharedPrefsCrashRecorder(context)
    val prefs: Prefs = SharedPrefsStore(context)
    val encoderRegistry: EncoderRegistry = EncoderRegistry()
    val thumbCache: ThumbCache = ThumbCache(context, dispatchers)
    val deviceEnvironment: DeviceEnvironment = AndroidDeviceEnvironment(context)
    val foregroundWorkController: ForegroundWorkController = AndroidForegroundWorkController(context)

    val metadataReader: VideoMetadataReader =
        AndroidVideoMetadataReader(context, dispatchers, logger)

    val frameSourceFactory: FrameSourceFactory = FrameSourceFactory { uriString ->
        AdaptiveFrameSource(
            sequentialFactory = { MediaCodecFrameSource(context, uriString, logger) },
            retrieverFactory = { RetrieverFrameSource(context, uriString, dispatchers, logger) },
            logger = logger,
        )
    }

    val extractionPipeline: ExtractionPipeline = ExtractionPipeline(
        frameSourceFactory = frameSourceFactory,
        encoderRegistry = encoderRegistry,
        thumbCache = thumbCache,
        dispatchers = dispatchers,
        clock = clock,
        logger = logger,
    )

    val mediaStoreSaver: FrameSaver = MediaStoreSaver(context, dispatchers, logger)
    val zipExporter: FrameSaver = ZipExporter(context, dispatchers, logger)
    val videoLibraryRepository: VideoLibraryRepository =
        MediaStoreVideoLibraryRepository(context, dispatchers, logger)

    fun sessionViewModelFactory(): SessionViewModel.Factory = SessionViewModel.Factory {
        SessionViewModel(
            metadataReader = metadataReader,
            pipeline = extractionPipeline,
            mediaStoreSaver = mediaStoreSaver,
            zipExporter = zipExporter,
            thumbCache = thumbCache,
            prefs = prefs,
            deviceEnvironment = deviceEnvironment,
            foregroundWorkController = foregroundWorkController,
            crashRecorder = crashRecorder,
            dispatchers = dispatchers,
        )
    }

    fun videoPickerViewModelFactory(): VideoPickerViewModel.Factory = VideoPickerViewModel.Factory {
        VideoPickerViewModel(
            repository = videoLibraryRepository,
            dispatchers = dispatchers,
        )
    }
}
