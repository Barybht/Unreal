// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.viewer

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.barybht.unreel.R
import io.github.barybht.unreel.core.TimeFormatting
import io.github.barybht.unreel.engine.ExtractedFrameItem
import io.github.barybht.unreel.ui.components.MorphingIconButton
import io.github.barybht.unreel.ui.theme.LocalReducedMotion
import io.github.barybht.unreel.ui.theme.MediaOverlayTokens
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs

private class StageSizeHolder(var value: IntSize = IntSize.Zero)

/**
 * Full-screen frame viewer with on-demand high-resolution decoding, swipe/pinch-zoom gestures,
 * selection toggle, thumbnail filmstrip scrubber, and single-frame Save/Share actions.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ViewerScreen(
    items: List<ExtractedFrameItem>,
    currentIndex: Int,
    selectedIndices: Set<Int>,
    loadThumbnail: suspend (String) -> Bitmap?,
    loadFullFrame: suspend (ExtractedFrameItem) -> Bitmap?,
    onClose: () -> Unit,
    onToggleSelection: (Int) -> Unit,
    onStepFrame: (Int) -> Unit,
    onScrubFrame: (Int) -> Unit,
    onSaveThisFrame: (Int) -> Unit,
    onShareThisFrame: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val safeIndex = currentIndex.coerceIn(0, items.lastIndex)
    val currentItem = items[safeIndex]
    val reducedMotion = LocalReducedMotion.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current

    var chromeVisible by rememberSaveable { mutableStateOf(true) }
    var zoomScale by remember { mutableFloatStateOf(MIN_ZOOM) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    val stageSizeHolder = remember { StageSizeHolder() }

    val pagerState = rememberPagerState(initialPage = safeIndex) { items.size }
    val filmstripState = rememberLazyListState(initialFirstVisibleItemIndex = safeIndex)
    val activeThumbWidthPx = with(density) { FILMSTRIP_ACTIVE_WIDTH.roundToPx() }
    val inactiveThumbWidthPx = with(density) { FILMSTRIP_INACTIVE_WIDTH.roundToPx() }

    val latestSafeIndex by rememberUpdatedState(safeIndex)
    val latestOnScrubFrame by rememberUpdatedState(onScrubFrame)

    LaunchedEffect(safeIndex) {
        zoomScale = MIN_ZOOM
        panOffset = Offset.Zero
        launch {
            if (pagerState.currentPage != safeIndex) {
                val distance = abs(pagerState.currentPage - safeIndex)
                if (distance == 1 && !reducedMotion) {
                    pagerState.animateScrollToPage(safeIndex)
                } else {
                    pagerState.scrollToPage(safeIndex)
                }
            }
        }
        launch {
            val viewportWidth = filmstripState.layoutInfo.viewportSize.width
            val centerOffset = -((viewportWidth - activeThumbWidthPx) / 2).coerceAtLeast(0)
            if (reducedMotion) {
                filmstripState.scrollToItem(safeIndex, scrollOffset = centerOffset)
            } else {
                filmstripState.animateScrollToItem(safeIndex, scrollOffset = centerOffset)
            }
        }
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { page ->
                if (page != latestSafeIndex) {
                    latestOnScrubFrame(page)
                }
            }
    }

    val transformableState = rememberTransformableState { _: Offset, zoomChange: Float, panChange: Offset, _: Float ->
        val nextScale = (zoomScale * zoomChange).coerceIn(MIN_ZOOM, MAX_ZOOM)
        zoomScale = nextScale
        panOffset = if (nextScale > MIN_ZOOM) {
            val stageSize = stageSizeHolder.value
            val maxX = ((stageSize.width * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
            val maxY = ((stageSize.height * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
            Offset(
                x = (panOffset.x + panChange.x).coerceIn(-maxX, maxX),
                y = (panOffset.y + panChange.y).coerceIn(-maxY, maxY),
            )
        } else {
            Offset.Zero
        }
    }

    val formattedCurrent = TimeFormatting.formatNumber(safeIndex + 1)
    val formattedTotal = TimeFormatting.formatNumber(items.size)
    val formattedTimestamp = TimeFormatting.formatTimestampUs(currentItem.timeUs)
    val isCurrentSelected = safeIndex in selectedIndices

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MediaOverlayTokens.viewerStage),
    ) {
        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            userScrollEnabled = zoomScale <= ZOOM_RESET_THRESHOLD,
            key = { page -> items[page].index },
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { stageSizeHolder.value = it }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { chromeVisible = !chromeVisible },
                        onDoubleTap = {
                            if (zoomScale > ZOOM_RESET_THRESHOLD) {
                                zoomScale = MIN_ZOOM
                                panOffset = Offset.Zero
                            } else {
                                zoomScale = DOUBLE_TAP_ZOOM
                                panOffset = Offset.Zero
                            }
                        },
                    )
                }
                .transformable(
                    state = transformableState,
                    canPan = { zoomScale > ZOOM_RESET_THRESHOLD },
                ),
        ) { page ->
            val pageItem = items[page]
            val isActivePage = page == safeIndex
            ViewerFramePage(
                item = pageItem,
                pageNumberOneBased = page + 1,
                isActivePage = isActivePage,
                zoomScale = if (isActivePage) zoomScale else MIN_ZOOM,
                panOffset = if (isActivePage) panOffset else Offset.Zero,
                loadThumbnail = loadThumbnail,
                loadFullFrame = loadFullFrame,
            )
        }

        AnimatedVisibility(
            visible = chromeVisible,
            enter = if (reducedMotion) fadeIn() else fadeIn() + slideInVertically { -it },
            exit = if (reducedMotion) fadeOut() else fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            ViewerTopBar(
                title = stringResource(R.string.viewer_title, formattedCurrent, formattedTotal),
                timestamp = formattedTimestamp,
                isSelected = isCurrentSelected,
                onClose = onClose,
                onToggleSelection = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleSelection(safeIndex)
                },
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedVisibility(
                visible = zoomScale > ZOOM_RESET_THRESHOLD,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                ZoomResetPill(
                    zoomScale = zoomScale,
                    onReset = {
                        zoomScale = MIN_ZOOM
                        panOffset = Offset.Zero
                    },
                    modifier = Modifier
                        .then(if (!chromeVisible) Modifier.navigationBarsPadding() else Modifier)
                        .padding(bottom = Spacing.md),
                )
            }

            AnimatedVisibility(
                visible = chromeVisible,
                enter = if (reducedMotion) fadeIn() else fadeIn() + slideInVertically { it },
                exit = if (reducedMotion) fadeOut() else fadeOut() + slideOutVertically { it },
            ) {
                ViewerBottomBar(
                    items = items,
                    safeIndex = safeIndex,
                    selectedIndices = selectedIndices,
                    filmstripState = filmstripState,
                    activeThumbWidthPx = activeThumbWidthPx,
                    inactiveThumbWidthPx = inactiveThumbWidthPx,
                    reducedMotion = reducedMotion,
                    loadThumbnail = loadThumbnail,
                    onStepFrame = onStepFrame,
                    onSelectFilmstripIndex = { idx ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onScrubFrame(idx)
                    },
                    onSaveThisFrame = { onSaveThisFrame(safeIndex) },
                    onShareThisFrame = { onShareThisFrame(safeIndex) },
                )
            }
        }
    }
}

@Composable
private fun ViewerFramePage(
    item: ExtractedFrameItem,
    pageNumberOneBased: Int,
    isActivePage: Boolean,
    zoomScale: Float,
    panOffset: Offset,
    loadThumbnail: suspend (String) -> Bitmap?,
    loadFullFrame: suspend (ExtractedFrameItem) -> Bitmap?,
) {
    val thumbBitmap by produceState<Bitmap?>(initialValue = null, key1 = item.thumbPath) {
        value = loadThumbnail(item.thumbPath)
    }
    val fullResBitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = item.index,
        key2 = isActivePage,
    ) {
        if (!isActivePage) {
            value = null
            return@produceState
        }
        value = null
        delay(FULL_RES_DEBOUNCE_MS)
        value = loadFullFrame(item)
    }

    val loaded = fullResBitmap ?: thumbBitmap
    val formattedNumber = TimeFormatting.formatNumber(pageNumberOneBased)
    val formattedTime = TimeFormatting.formatTimestampUs(item.timeUs)

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        if (loaded != null && !loaded.isRecycled) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = stringResource(
                    R.string.cd_viewer_frame,
                    formattedNumber,
                    formattedTime,
                ),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoomScale
                        scaleY = zoomScale
                        translationX = panOffset.x
                        translationY = panOffset.y
                    },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ViewerTopBar(
    title: String,
    timestamp: String,
    isSelected: Boolean,
    onClose: () -> Unit,
    onToggleSelection: () -> Unit,
) {
    val selectedStateCd = stringResource(
        if (isSelected) R.string.cd_frame_selected else R.string.cd_frame_not_selected,
    )

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = TOP_BAR_ALPHA),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xxs),
                ) {
                    IconButton(onClick = onClose) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.cd_navigate_back),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = timestamp,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }

                val pillColors = if (isSelected) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Button(
                    onClick = onToggleSelection,
                    colors = pillColors,
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xxs),
                    modifier = Modifier
                        .padding(end = Spacing.xs)
                        .heightIn(min = SELECT_PILL_HEIGHT)
                        .semantics {
                            role = Role.Checkbox
                            selected = isSelected
                            stateDescription = selectedStateCd
                        },
                ) {
                    if (isSelected) {
                        Icon(
                            painter = painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(SELECT_ICON_SIZE),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(SELECT_RING_SIZE)
                                .border(
                                    width = SELECT_RING_STROKE,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SELECT_RING_ALPHA),
                                    shape = CircleShape,
                                ),
                        )
                    }
                    Spacer(modifier = Modifier.width(SELECT_ICON_GAP))
                    Text(
                        text = stringResource(
                            if (isSelected) R.string.viewer_selected else R.string.action_select,
                        ),
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        maxLines = 1,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun ZoomResetPill(zoomScale: Float, onReset: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onReset,
        shape = CircleShape,
        color = MediaOverlayTokens.pillScrim,
        contentColor = MediaOverlayTokens.ink,
        border = BorderStroke(ZOOM_PILL_BORDER_WIDTH, MediaOverlayTokens.pillBorder),
        modifier = modifier.heightIn(min = SELECT_PILL_HEIGHT),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs),
        ) {
            Text(
                text = stringResource(
                    R.string.viewer_zoom_reset_pill,
                    TimeFormatting.formatDecimal(zoomScale.toDouble()),
                ),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ViewerBottomBar(
    items: List<ExtractedFrameItem>,
    safeIndex: Int,
    selectedIndices: Set<Int>,
    filmstripState: LazyListState,
    activeThumbWidthPx: Int,
    inactiveThumbWidthPx: Int,
    reducedMotion: Boolean,
    loadThumbnail: suspend (String) -> Bitmap?,
    onStepFrame: (Int) -> Unit,
    onSelectFilmstripIndex: (Int) -> Unit,
    onSaveThisFrame: () -> Unit,
    onShareThisFrame: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = Spacing.maxReadableContentWidth)
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    ) {
                        MorphingIconButton(
                            iconRes = R.drawable.ic_chevron_left,
                            contentDescription = stringResource(R.string.cd_previous_frame),
                            enabled = safeIndex > 0,
                            onClick = { onStepFrame(-1) },
                        )

                        LazyRow(
                            state = filmstripState,
                            modifier = Modifier
                                .weight(1f)
                                .height(FILMSTRIP_ROW_HEIGHT),
                            contentPadding = PaddingValues(horizontal = Spacing.xs),
                            horizontalArrangement = Arrangement.spacedBy(FILMSTRIP_ITEM_GAP),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            itemsIndexed(
                                items = items,
                                key = { _, item -> item.index },
                                contentType = { _, _ -> FILMSTRIP_CONTENT_TYPE },
                            ) { listIndex, item ->
                                FilmstripThumb(
                                    item = item,
                                    frameNumberOneBased = listIndex + 1,
                                    isActive = listIndex == safeIndex,
                                    isPicked = listIndex in selectedIndices,
                                    activeWidthPx = activeThumbWidthPx,
                                    inactiveWidthPx = inactiveThumbWidthPx,
                                    reducedMotion = reducedMotion,
                                    loadThumbnail = loadThumbnail,
                                    onClick = { onSelectFilmstripIndex(listIndex) },
                                )
                            }
                        }

                        MorphingIconButton(
                            iconRes = R.drawable.ic_chevron_right,
                            contentDescription = stringResource(R.string.cd_next_frame),
                            enabled = safeIndex < items.lastIndex,
                            onClick = { onStepFrame(1) },
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    ) {
                        Button(
                            onClick = onSaveThisFrame,
                            modifier = Modifier
                                .weight(SAVE_BUTTON_WEIGHT)
                                .heightIn(min = Spacing.minTouchTarget),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_save),
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize),
                            )
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(
                                text = stringResource(R.string.action_save_this_frame),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        FilledTonalButton(
                            onClick = onShareThisFrame,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = Spacing.minTouchTarget),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_share),
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize),
                            )
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(
                                text = stringResource(R.string.action_share),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FilmstripThumb(
    item: ExtractedFrameItem,
    frameNumberOneBased: Int,
    isActive: Boolean,
    isPicked: Boolean,
    activeWidthPx: Int,
    inactiveWidthPx: Int,
    reducedMotion: Boolean,
    loadThumbnail: suspend (String) -> Bitmap?,
    onClick: () -> Unit,
) {
    val thumbBitmap by produceState<Bitmap?>(initialValue = null, key1 = item.thumbPath) {
        value = loadThumbnail(item.thumbPath)
    }
    val thumbWidthPxState = animateIntAsState(
        targetValue = if (isActive) activeWidthPx else inactiveWidthPx,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "FilmstripThumbWidthPx",
    )
    val thumbAlphaState = animateFloatAsState(
        targetValue = if (isActive) 1f else FILMSTRIP_INACTIVE_ALPHA,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "FilmstripThumbAlpha",
    )

    val cdText = stringResource(
        R.string.cd_frame_thumbnail,
        TimeFormatting.formatNumber(frameNumberOneBased),
        TimeFormatting.formatTimestampUs(item.timeUs),
    )

    Surface(
        onClick = onClick,
        shape = FILMSTRIP_THUMB_SHAPE,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = if (isActive) {
            BorderStroke(FILMSTRIP_ACTIVE_BORDER, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(FILMSTRIP_INACTIVE_BORDER, MaterialTheme.colorScheme.outlineVariant)
        },
        modifier = Modifier
            .height(FILMSTRIP_THUMB_HEIGHT)
            .layout { measurable, constraints ->
                val targetWidth = thumbWidthPxState.value.coerceAtLeast(1)
                val placeable = measurable.measure(
                    constraints.copy(minWidth = targetWidth, maxWidth = targetWidth),
                )
                layout(placeable.width, placeable.height) {
                    placeable.placeRelative(0, 0)
                }
            }
            .graphicsLayer { alpha = thumbAlphaState.value }
            .semantics {
                contentDescription = cdText
                selected = isActive
            },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val loaded = thumbBitmap
            if (loaded != null && !loaded.isRecycled) {
                Image(
                    bitmap = loaded.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (isPicked) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(FILMSTRIP_DOT_INSET)
                        .size(FILMSTRIP_DOT_SIZE)
                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                        .border(
                            width = FILMSTRIP_DOT_HALO,
                            color = MediaOverlayTokens.dotHalo,
                            shape = CircleShape,
                        ),
                )
            }
        }
    }
}

private const val FULL_RES_DEBOUNCE_MS = 80L
private const val MIN_ZOOM = 1f
private const val DOUBLE_TAP_ZOOM = 2.5f
private const val MAX_ZOOM = 5f
private const val ZOOM_RESET_THRESHOLD = 1.05f
private const val TOP_BAR_ALPHA = 0.90f
private const val SELECT_RING_ALPHA = 0.70f
private const val SAVE_BUTTON_WEIGHT = 1.45f
private const val FILMSTRIP_CONTENT_TYPE = "viewer_filmstrip_thumb"
private const val FILMSTRIP_INACTIVE_ALPHA = 0.68f
private val FILMSTRIP_THUMB_SHAPE = RoundedCornerShape(8.dp)
private val SELECT_PILL_HEIGHT = 36.dp
private val SELECT_ICON_SIZE = 15.dp
private val SELECT_RING_SIZE = 14.dp
private val SELECT_RING_STROKE = 1.5.dp
private val SELECT_ICON_GAP = 6.dp
private val ZOOM_PILL_BORDER_WIDTH = 1.dp
private val FILMSTRIP_ROW_HEIGHT = 52.dp
private val FILMSTRIP_THUMB_HEIGHT = 48.dp
private val FILMSTRIP_ACTIVE_WIDTH = 44.dp
private val FILMSTRIP_INACTIVE_WIDTH = 38.dp
private val FILMSTRIP_ITEM_GAP = 6.dp
private val FILMSTRIP_ACTIVE_BORDER = 2.dp
private val FILMSTRIP_INACTIVE_BORDER = 1.dp
private val FILMSTRIP_DOT_SIZE = 8.dp
private val FILMSTRIP_DOT_INSET = 4.dp
private val FILMSTRIP_DOT_HALO = 1.dp

@UnreelPreviews
@Composable
private fun ViewerScreenPreview() {
    UnreelTheme(dynamicColor = false) {
        ViewerScreen(
            items = listOf(
                ExtractedFrameItem(0, 0, 0L, ""),
                ExtractedFrameItem(1, 1, 1_200_000L, ""),
                ExtractedFrameItem(2, 2, 2_400_000L, ""),
            ),
            currentIndex = 1,
            selectedIndices = setOf(1),
            loadThumbnail = { null },
            loadFullFrame = { null },
            onClose = {},
            onToggleSelection = {},
            onStepFrame = {},
            onScrubFrame = {},
            onSaveThisFrame = {},
            onShareThisFrame = {},
        )
    }
}
