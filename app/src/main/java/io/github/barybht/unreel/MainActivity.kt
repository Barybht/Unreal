// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.View
import android.view.animation.PathInterpolator
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.barybht.unreel.core.DiagnosticsBuilder
import io.github.barybht.unreel.core.PerfLogStore
import io.github.barybht.unreel.core.UiText
import io.github.barybht.unreel.storage.VideoLibraryAccess
import io.github.barybht.unreel.ui.error.ErrorScreen
import io.github.barybht.unreel.ui.extracting.ExtractingScreen
import io.github.barybht.unreel.ui.home.HomeScreen
import io.github.barybht.unreel.ui.picker.VideoPickerSheet
import io.github.barybht.unreel.ui.picker.VideoPickerViewModel
import io.github.barybht.unreel.ui.results.ResultsScreen
import io.github.barybht.unreel.ui.session.SessionEffect
import io.github.barybht.unreel.ui.session.SessionEvent
import io.github.barybht.unreel.ui.session.SessionState
import io.github.barybht.unreel.ui.session.SessionViewModel
import io.github.barybht.unreel.ui.settings.SettingsSheet
import io.github.barybht.unreel.ui.setup.SetupScreen
import io.github.barybht.unreel.ui.theme.LocalReducedMotion
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelTheme
import io.github.barybht.unreel.ui.theme.resolveDarkTheme
import io.github.barybht.unreel.ui.viewer.ViewerScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import android.graphics.Color as AndroidColor

/**
 * Single-Activity host enabling edge-to-edge, handling Share/View video intents, video picker,
 * and Predictive Back via NavigationEvent.
 */
class MainActivity : ComponentActivity() {
    private var incomingVideoUri by mutableStateOf<String?>(null)
    private var splashExitAnimator: Animator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Unreel)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false

        if (savedInstanceState == null) {
            incomingVideoUri = extractIncomingVideoUri(intent)
        }

        configureSplashExitAnimation(skipDelay = incomingVideoUri != null || savedInstanceState != null)

        val container = (application as UnreelApplication).container

        setContent {
            val sessionViewModel: SessionViewModel = viewModel(
                factory = container.sessionViewModelFactory(),
            )
            val videoPickerViewModel: VideoPickerViewModel = viewModel(
                factory = container.videoPickerViewModelFactory(),
            )
            val userSettings by sessionViewModel.settings.collectAsStateWithLifecycle()
            val darkTheme = resolveDarkTheme(userSettings.themeMode)
            val appliedDarkTheme = remember { DarkThemeTracker() }

            SideEffect {
                if (appliedDarkTheme.value != darkTheme) {
                    appliedDarkTheme.value = darkTheme
                    val barStyle = if (darkTheme) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    }
                    enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
                    window.isNavigationBarContrastEnforced = false
                }
            }

            UnreelTheme(themeMode = userSettings.themeMode) {
                UnreelAppRoot(
                    viewModel = sessionViewModel,
                    videoPickerViewModel = videoPickerViewModel,
                    incomingVideoUri = incomingVideoUri,
                    onConsumeIncomingVideo = { incomingVideoUri = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val sharedUri = extractIncomingVideoUri(intent)
        if (sharedUri != null) {
            incomingVideoUri = sharedUri
        }
    }

    override fun onDestroy() {
        splashExitAnimator?.cancel()
        splashExitAnimator = null
        super.onDestroy()
        if (!isChangingConfigurations) {
            val container = (application as UnreelApplication).container
            container.thumbCache.clearAllBlocking()
        }
    }

    private fun configureSplashExitAnimation(skipDelay: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        splashScreen.setOnExitAnimationListener { splashView ->
            if (skipDelay || !ValueAnimator.areAnimatorsEnabled()) {
                splashView.remove()
                return@setOnExitAnimationListener
            }
            val remainingMs = computeRemainingSplashMs(
                start = splashView.iconAnimationStart,
                duration = splashView.iconAnimationDuration,
            )
            val exitAnimator = AnimatorSet().apply {
                startDelay = remainingMs
                duration = SPLASH_EXIT_DURATION_MS
                interpolator = PathInterpolator(
                    SPLASH_INTERPOLATOR_X1,
                    SPLASH_INTERPOLATOR_Y1,
                    SPLASH_INTERPOLATOR_X2,
                    SPLASH_INTERPOLATOR_Y2,
                )
                val animators = buildList<Animator> {
                    add(ObjectAnimator.ofFloat(splashView, View.ALPHA, 1f, 0f))
                    splashView.iconView?.let { icon ->
                        add(ObjectAnimator.ofFloat(icon, View.SCALE_X, 1f, SPLASH_EXIT_ICON_SCALE))
                        add(ObjectAnimator.ofFloat(icon, View.SCALE_Y, 1f, SPLASH_EXIT_ICON_SCALE))
                    }
                }
                playTogether(animators)
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            splashExitAnimator = null
                            splashView.remove()
                        }

                        override fun onAnimationCancel(animation: Animator) {
                            splashExitAnimator = null
                            splashView.remove()
                        }
                    },
                )
            }
            splashExitAnimator = exitAnimator
            exitAnimator.start()
        }
    }

    private fun computeRemainingSplashMs(start: Instant?, duration: Duration?): Long {
        if (start == null || duration == null) return 0L
        val elapsedMs = Duration.between(start, Instant.now()).toMillis().coerceAtLeast(0L)
        val totalMs = duration.toMillis().coerceIn(0L, MAX_SPLASH_ANIMATION_WAIT_MS)
        return (totalMs - elapsedMs).coerceIn(0L, MAX_SPLASH_ANIMATION_WAIT_MS)
    }

    private fun extractIncomingVideoUri(intent: Intent?): String? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_SEND -> getStreamUriCompat(intent)?.toString()
            Intent.ACTION_VIEW -> intent.data?.toString()
            else -> null
        }
    }

    @Suppress("DEPRECATION")
    private fun getStreamUriCompat(intent: Intent): Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    } else {
        intent.getParcelableExtra(Intent.EXTRA_STREAM)
    }
}

private const val SPLASH_EXIT_DURATION_MS = 220L
private const val MAX_SPLASH_ANIMATION_WAIT_MS = 450L
private const val SPLASH_EXIT_ICON_SCALE = 1.12f
private const val SPLASH_INTERPOLATOR_X1 = 0.2f
private const val SPLASH_INTERPOLATOR_Y1 = 0f
private const val SPLASH_INTERPOLATOR_X2 = 0f
private const val SPLASH_INTERPOLATOR_Y2 = 1f

private data class ActiveSnackbarActions(val canOpenPhotos: Boolean = false, val canUndoBatch: Boolean = false)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun UnreelAppRoot(
    viewModel: SessionViewModel,
    videoPickerViewModel: VideoPickerViewModel,
    incomingVideoUri: String?,
    onConsumeIncomingVideo: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val poster by viewModel.poster.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val settingsOpen by viewModel.settingsOpen.collectAsStateWithLifecycle()
    val videoPickerState by videoPickerViewModel.state.collectAsStateWithLifecycle()
    val cacheSizeBytes by viewModel.cacheSizeBytes.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var snackbarActions by remember { mutableStateOf(ActiveSnackbarActions()) }
    var pendingNotificationAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var notificationPermissionPrompted by rememberSaveable { mutableStateOf(false) }
    var videoPermissionPrompted by rememberSaveable { mutableStateOf(false) }
    var videoPermissionPermanentlyDenied by rememberSaveable { mutableStateOf(false) }

    val documentVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            videoPickerViewModel.close()
            viewModel.onVideoPicked(uri.toString())
        }
    }

    val videoPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        val access = videoPickerViewModel.currentAccess()
        val activity = context as? ComponentActivity
        videoPermissionPermanentlyDenied = access == VideoLibraryAccess.DENIED &&
            activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, primaryVideoPermission())
        videoPickerViewModel.open()
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        // Run deferred extraction/save only after the permission dialog closes and the Activity is resumed.
        val action = pendingNotificationAction
        pendingNotificationAction = null
        action?.invoke()
    }

    val launchVideoPicker = {
        val access = videoPickerViewModel.currentAccess()
        if (access != VideoLibraryAccess.DENIED || videoPermissionPrompted) {
            videoPickerViewModel.open()
        } else {
            videoPermissionPrompted = true
            videoPermissionLauncher.launch(videoLibraryPermissions())
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, videoPickerState.isOpen) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && videoPickerState.isOpen) {
                if (videoPickerViewModel.currentAccess() != VideoLibraryAccess.DENIED) {
                    videoPermissionPermanentlyDenied = false
                }
                videoPickerViewModel.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val runWithNotificationPermission: (() -> Unit) -> Unit = { action ->
        val needsPrompt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !notificationPermissionPrompted &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        if (needsPrompt) {
            notificationPermissionPrompted = true
            pendingNotificationAction = action
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            action()
        }
    }

    LaunchedEffect(incomingVideoUri) {
        if (incomingVideoUri != null) {
            videoPickerViewModel.close()
            viewModel.onVideoPicked(incomingVideoUri)
            onConsumeIncomingVideo()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is SessionEffect.ShowSnackbar -> {
                    snackbarActions = ActiveSnackbarActions(
                        canOpenPhotos = effect.canOpenPhotos,
                        canUndoBatch = effect.canUndoBatch,
                    )
                    snackbarHostState.showSnackbar(
                        message = resolveUiText(context, effect.message),
                        duration = if (effect.canUndoBatch || effect.canOpenPhotos) {
                            SnackbarDuration.Long
                        } else {
                            SnackbarDuration.Short
                        },
                    )
                    snackbarActions = ActiveSnackbarActions()
                }

                is SessionEffect.ShareFrames -> {
                    shareFrameUris(context, effect.uriStrings, effect.mimeType)
                }

                SessionEffect.OpenPhotosApp -> {
                    openGalleryApp(context, snackbarHostState)
                }
            }
        }
    }

    // Keep NavigationBackHandler paired 1:1 with its NavigationEventState.
    val backNavState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
    NavigationBackHandler(
        state = backNavState,
        isBackEnabled = state !is SessionState.Idle || settingsOpen || videoPickerState.isOpen,
        onBackCompleted = {
            when {
                settingsOpen -> viewModel.onCloseSettings()
                videoPickerState.isOpen -> videoPickerViewModel.close()
                else -> viewModel.onNavigateBack()
            }
        },
    )

    val reducedMotion = LocalReducedMotion.current
    val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = state,
            contentKey = { screenKeyFor(it) },
            transitionSpec = {
                if (reducedMotion) {
                    fadeIn(initialAlpha = 1f) togetherWith fadeOut(targetAlpha = 0f)
                } else {
                    fadeIn(animationSpec = effectsSpec) togetherWith fadeOut(animationSpec = effectsSpec)
                }
            },
            label = "UnreelScreenTransition",
        ) { current ->
            when (current) {
                SessionState.Idle -> {
                    HomeScreen(
                        isLoadingVideo = false,
                        onChooseVideo = launchVideoPicker,
                        onOpenSettings = viewModel::onOpenSettings,
                    )
                }

                is SessionState.LoadingVideo -> {
                    HomeScreen(
                        isLoadingVideo = true,
                        onChooseVideo = launchVideoPicker,
                        onOpenSettings = viewModel::onOpenSettings,
                    )
                }

                is SessionState.Configuring -> {
                    SetupScreen(
                        state = current,
                        poster = poster,
                        onNavigateBack = viewModel::onNavigateBack,
                        onOpenSettings = viewModel::onOpenSettings,
                        onTrimChanged = viewModel::onTrimChanged,
                        onModeChanged = viewModel::onModeChanged,
                        onFormatSelected = viewModel::onFormatSelected,
                        onQualityChanged = viewModel::onQualityChanged,
                        onScaleChanged = viewModel::onScaleChanged,
                        onExtract = {
                            runWithNotificationPermission { viewModel.onExtractThumbnails() }
                        },
                        onSaveAllDirectly = {
                            runWithNotificationPermission { viewModel.onSaveAllDirectly() }
                        },
                    )
                }

                is SessionState.Extracting -> {
                    ExtractingScreen(
                        state = current,
                        loadThumbnail = viewModel::loadThumbnail,
                        onCancel = viewModel::onCancelExtraction,
                        onResolvePartialCancel = viewModel::onResolvePartialCancel,
                    )
                }

                is SessionState.Results -> {
                    val viewerIndex = current.viewingFrameIndex
                    if (viewerIndex != null) {
                        ViewerScreen(
                            items = current.batch.items,
                            currentIndex = viewerIndex,
                            selectedIndices = current.selection,
                            loadThumbnail = viewModel::loadThumbnail,
                            loadFullFrame = viewModel::loadFullFrame,
                            onClose = { viewModel.onResultsEvent(SessionEvent.CloseFrameViewer) },
                            onToggleSelection = { idx ->
                                viewModel.onResultsEvent(SessionEvent.ToggleFrameSelection(idx))
                            },
                            onStepFrame = { delta -> viewModel.onResultsEvent(SessionEvent.StepViewerFrame(delta)) },
                            onScrubFrame = { idx -> viewModel.onResultsEvent(SessionEvent.ScrubViewerFrame(idx)) },
                            onSaveThisFrame = { idx ->
                                runWithNotificationPermission { viewModel.onSaveSingleFrame(idx) }
                            },
                            onShareThisFrame = { idx ->
                                runWithNotificationPermission { viewModel.onShareSingleFrame(idx) }
                            },
                        )
                    } else {
                        ResultsScreen(
                            state = current,
                            loadThumbnail = viewModel::loadThumbnail,
                            onNavigateBack = viewModel::onNavigateBack,
                            onOpenSettings = viewModel::onOpenSettings,
                            onEnterSelectionMode = {
                                viewModel.onResultsEvent(SessionEvent.EnterSelectionMode)
                            },
                            onExitSelectionMode = {
                                viewModel.onResultsEvent(SessionEvent.ExitSelectionMode)
                            },
                            onToggleSelection = { idx ->
                                viewModel.onResultsEvent(SessionEvent.ToggleFrameSelection(idx))
                            },
                            onApplyDragSelection = { base, anchor, cur, adding ->
                                viewModel.onResultsEvent(
                                    SessionEvent.ApplyDragSelection(base, anchor, cur, adding),
                                )
                            },
                            onSelectAll = { viewModel.onResultsEvent(SessionEvent.SelectAllFrames) },
                            onClearSelection = { viewModel.onResultsEvent(SessionEvent.ClearFrameSelection) },
                            onInvertSelection = { viewModel.onResultsEvent(SessionEvent.InvertFrameSelection) },
                            onSelectEveryNth = { n -> viewModel.onResultsEvent(SessionEvent.SelectEveryNthFrame(n)) },
                            onOpenViewer = { idx -> viewModel.onResultsEvent(SessionEvent.OpenFrameViewer(idx)) },
                            onSaveToGallery = {
                                runWithNotificationPermission { viewModel.onSaveSelectedToGallery() }
                            },
                            onSaveAsZip = {
                                runWithNotificationPermission { viewModel.onSaveSelectedAsZip() }
                            },
                            onShare = {
                                runWithNotificationPermission { viewModel.onShareSelected() }
                            },
                        )
                    }
                }

                is SessionState.Failed -> {
                    ErrorScreen(
                        state = current,
                        onRetry = viewModel::onNavigateBack,
                        onChooseAnotherVideo = {
                            viewModel.onResetToHome()
                            launchVideoPicker()
                        },
                        onOpenSettings = viewModel::onOpenSettings,
                    )
                }
            }
        }

        val snackbarBottomPadding = if (hasDockedBottomBar(state)) {
            Spacing.snackbarDockedClearance
        } else {
            Spacing.md
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    start = Spacing.md,
                    end = Spacing.md,
                    top = Spacing.md,
                    bottom = snackbarBottomPadding,
                ),
        ) { data ->
            Snackbar(
                action = {
                    if (snackbarActions.canOpenPhotos || snackbarActions.canUndoBatch) {
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                            if (snackbarActions.canOpenPhotos) {
                                TextButton(
                                    onClick = {
                                        data.dismiss()
                                        scope.launch { openGalleryApp(context, snackbarHostState) }
                                    },
                                ) {
                                    Text(
                                        text = stringResource(R.string.action_open_in_photos),
                                        color = MaterialTheme.colorScheme.inversePrimary,
                                    )
                                }
                            }
                            if (snackbarActions.canUndoBatch) {
                                TextButton(
                                    onClick = {
                                        data.dismiss()
                                        viewModel.onUndoLastSavedBatch()
                                    },
                                ) {
                                    Text(
                                        text = stringResource(R.string.action_undo),
                                        color = MaterialTheme.colorScheme.inversePrimary,
                                    )
                                }
                            }
                        }
                    }
                },
            ) {
                Text(text = data.visuals.message)
            }
        }
    }

    val appName = stringResource(R.string.app_name)
    val diagnosticsCopiedMessage = stringResource(R.string.snackbar_diagnostics_copied)
    val sourceRepoUrl = stringResource(R.string.about_source_url)

    VideoPickerSheet(
        state = videoPickerState,
        permanentlyDenied = videoPermissionPermanentlyDenied,
        loadThumbnail = videoPickerViewModel::loadThumbnail,
        onSelectFolder = videoPickerViewModel::selectFolder,
        onSearchQueryChanged = videoPickerViewModel::setSearchQuery,
        onSelectSortOrder = videoPickerViewModel::selectSortOrder,
        onSelectVideo = { uriString ->
            videoPickerViewModel.close()
            viewModel.onVideoPicked(uriString)
        },
        onBrowseFiles = { documentVideoPicker.launch(arrayOf("video/*")) },
        onRequestPermission = {
            videoPermissionPrompted = true
            videoPermissionLauncher.launch(videoLibraryPermissions())
        },
        onOpenAppSettings = { openAppSettings(context) },
        onDismiss = videoPickerViewModel::close,
    )

    SettingsSheet(
        open = settingsOpen,
        settings = settings,
        cacheSizeBytes = cacheSizeBytes,
        onDismiss = viewModel::onCloseSettings,
        onDefaultFormatChanged = viewModel::onSetDefaultFormat,
        onDefaultQualityChanged = viewModel::onSetDefaultQuality,
        onFilenamePatternChanged = viewModel::onSetFilenamePattern,
        onThemeModeChanged = viewModel::onSetThemeMode,
        onClearCache = viewModel::onClearCache,
        onCopyDiagnostics = {
            val snapshot = viewModel.buildDiagnosticsSnapshot(
                appVersionName = BuildConfig.VERSION_NAME,
                appVersionCode = BuildConfig.VERSION_CODE,
                androidRelease = Build.VERSION.RELEASE,
                sdkInt = Build.VERSION.SDK_INT,
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
            )
            val text = DiagnosticsBuilder.build(snapshot)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText(appName, text))
            scope.launch {
                snackbarActions = ActiveSnackbarActions()
                snackbarHostState.showSnackbar(diagnosticsCopiedMessage)
            }
        },
        onOpenSourceCode = {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, sourceRepoUrl.toUri()))
            }
        },
        onSharePerfLog = {
            if (BuildConfig.DEBUG) {
                scope.launch {
                    sharePerfLogTextFile(context)
                }
            }
        },
    )
}

private class DarkThemeTracker(var value: Boolean? = null)

private fun hasDockedBottomBar(state: SessionState): Boolean = when (state) {
    is SessionState.Configuring,
    is SessionState.Extracting,
    -> true

    is SessionState.Results -> state.viewingFrameIndex != null || state.batch.items.isNotEmpty()

    SessionState.Idle,
    is SessionState.LoadingVideo,
    is SessionState.Failed,
    -> false
}

private enum class ScreenSlot {
    HOME,
    SETUP,
    EXTRACTING,
    RESULTS,
    VIEWER,
    FAILED,
}

private fun screenKeyFor(state: SessionState): ScreenSlot = when (state) {
    SessionState.Idle, is SessionState.LoadingVideo -> ScreenSlot.HOME

    is SessionState.Configuring -> ScreenSlot.SETUP

    is SessionState.Extracting -> ScreenSlot.EXTRACTING

    is SessionState.Results ->
        if (state.viewingFrameIndex != null) ScreenSlot.VIEWER else ScreenSlot.RESULTS

    is SessionState.Failed -> ScreenSlot.FAILED
}

private fun resolveUiText(context: Context, text: UiText): String = when (text) {
    is UiText.Res -> context.getString(text.id, *text.args.toTypedArray())
    is UiText.Plural -> context.resources.getQuantityString(text.id, text.count, *text.args.toTypedArray())
}

private suspend fun openGalleryApp(context: Context, snackbarHostState: SnackbarHostState) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
    }
    val opened = runCatching { context.startActivity(intent) }.isSuccess
    if (!opened) {
        snackbarHostState.showSnackbar(context.getString(R.string.error_no_gallery_app))
    }
}

private fun shareFrameUris(context: Context, uriStrings: List<String>, mimeType: String) {
    val uris = ArrayList<Uri>(uriStrings.map { it.toUri() })
    if (uris.isEmpty()) return
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uris.first())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mimeType
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    val chooser = Intent.createChooser(intent, context.getString(R.string.share_frames_chooser_title))
    runCatching { context.startActivity(chooser) }
}

private suspend fun sharePerfLogTextFile(context: Context) {
    val file = withContext(Dispatchers.IO) {
        PerfLogStore.writeShareFile(context)
    }
    val authority = "${context.packageName}.fileprovider"
    val uri = FileProvider.getUriForFile(context, authority, file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.name)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, context.getString(R.string.share_perf_log_chooser_title))
    runCatching { context.startActivity(chooser) }
}

private fun videoLibraryPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )

    Build.VERSION.SDK_INT == Build.VERSION_CODES.TIRAMISU -> arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO,
    )

    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun primaryVideoPermission(): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    Manifest.permission.READ_MEDIA_VIDEO
} else {
    Manifest.permission.READ_EXTERNAL_STORAGE
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
    }
    runCatching { context.startActivity(intent) }
}
