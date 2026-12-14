// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.results

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.barybht.unreel.R
import io.github.barybht.unreel.core.TimeFormatting
import io.github.barybht.unreel.engine.ExtractOptions
import io.github.barybht.unreel.engine.ExtractedFrameItem
import io.github.barybht.unreel.engine.FrameBatch
import io.github.barybht.unreel.engine.SelectionReducer
import io.github.barybht.unreel.engine.VideoInfo
import io.github.barybht.unreel.ui.components.BlockSheetNestedScrollConnection
import io.github.barybht.unreel.ui.components.FrameThumbTile
import io.github.barybht.unreel.ui.components.SheetDragHandlePill
import io.github.barybht.unreel.ui.session.SessionState
import io.github.barybht.unreel.ui.theme.LocalReducedMotion
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme
import kotlin.math.ceil

/**
 * Extracted frame grid supporting tap/long-press drag selection, bulk selection tools
 * (Select all, Invert, Every Nth), and gallery/ZIP/share export actions.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ResultsScreen(
    state: SessionState.Results,
    loadThumbnail: suspend (String) -> Bitmap?,
    onNavigateBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onEnterSelectionMode: () -> Unit,
    onExitSelectionMode: () -> Unit,
    onToggleSelection: (Int) -> Unit,
    onApplyDragSelection: (Set<Int>, Int, Int, Boolean) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onInvertSelection: () -> Unit,
    onSelectEveryNth: (Int) -> Unit,
    onOpenViewer: (Int) -> Unit,
    onSaveToGallery: () -> Unit,
    onSaveAsZip: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val gridState = rememberLazyGridState()
    val haptics = LocalHapticFeedback.current
    val layoutDirection = LocalLayoutDirection.current
    val reducedMotion = LocalReducedMotion.current

    var showEveryNthSheet by rememberSaveable { mutableStateOf(false) }
    var everyNthStep by rememberSaveable { mutableIntStateOf(DEFAULT_EVERY_NTH) }

    val totalCount = state.batch.items.size
    val maxEveryNth = MAX_EVERY_NTH.coerceAtMost(totalCount.coerceAtLeast(MIN_EVERY_NTH))
    val clampedStep = everyNthStep.coerceIn(MIN_EVERY_NTH, maxEveryNth)
    val displayedSelection = remember(showEveryNthSheet, state.selection, totalCount, clampedStep) {
        if (showEveryNthSheet) {
            SelectionReducer.selectEveryNth(totalCount, clampedStep)
        } else {
            state.selection
        }
    }
    val inSelectionMode = showEveryNthSheet || state.isSelecting || state.selection.isNotEmpty()

    val latestSelection by rememberUpdatedState(state.selection)
    val latestApplyDrag by rememberUpdatedState(onApplyDragSelection)
    val latestInSelectionMode by rememberUpdatedState(inSelectionMode)
    val latestOnToggleSelection by rememberUpdatedState(onToggleSelection)
    val latestOnOpenViewer by rememberUpdatedState(onOpenViewer)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AnimatedContent(
                targetState = inSelectionMode,
                label = "ResultsTopBarMorph",
            ) { selecting ->
                if (selecting) {
                    SelectionTopBar(
                        selectedCount = displayedSelection.size,
                        totalCount = totalCount,
                        onExitSelectionMode = {
                            showEveryNthSheet = false
                            onExitSelectionMode()
                        },
                        onClearSelection = onClearSelection,
                        onSelectAll = onSelectAll,
                        onInvertSelection = onInvertSelection,
                        onOpenEveryNth = { showEveryNthSheet = true },
                    )
                } else {
                    BrowseTopBar(
                        totalCount = totalCount,
                        onNavigateBack = onNavigateBack,
                        onEnterSelectionMode = onEnterSelectionMode,
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        },
        bottomBar = {
            if (state.batch.items.isNotEmpty()) {
                ResultsBottomBar(
                    inSelectionMode = inSelectionMode,
                    selectedCount = displayedSelection.size,
                    onSaveToGallery = onSaveToGallery,
                    onSaveAsZip = onSaveAsZip,
                    onShare = onShare,
                )
            }
        },
    ) { innerPadding ->
        if (state.batch.items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .padding(Spacing.lg),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    Text(
                        text = stringResource(R.string.results_empty_title),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.results_empty_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            val gridContentPadding = PaddingValues(
                start = innerPadding.calculateStartPadding(layoutDirection) + Spacing.sm,
                top = innerPadding.calculateTopPadding() + Spacing.sm,
                end = innerPadding.calculateEndPadding(layoutDirection) + Spacing.sm,
                bottom = innerPadding.calculateBottomPadding() + Spacing.sm,
            )

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = Spacing.thumbGridMinCellWidth),
                state = gridState,
                contentPadding = gridContentPadding,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                modifier = Modifier
                    .fillMaxSize()
                    .consumeWindowInsets(innerPadding)
                    .pointerInput(gridState) {
                        var dragBaseSelection: Set<Int> = emptySet()
                        var anchorIndex: Int? = null
                        var lastHitIndex: Int? = null
                        var adding = true

                        detectDragGesturesAfterLongPress(
                            onDragStart = { startOffset ->
                                val hit = gridState.itemIndexAt(startOffset)
                                if (hit != null) {
                                    dragBaseSelection = latestSelection
                                    anchorIndex = hit
                                    lastHitIndex = hit
                                    adding = hit !in dragBaseSelection
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    latestApplyDrag(dragBaseSelection, hit, hit, adding)
                                }
                            },
                            onDrag = { change, _ ->
                                val anchor = anchorIndex ?: return@detectDragGesturesAfterLongPress
                                val hit = gridState.itemIndexAt(change.position)
                                if (hit != null && hit != lastHitIndex) {
                                    lastHitIndex = hit
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    latestApplyDrag(dragBaseSelection, anchor, hit, adding)
                                }
                            },
                            onDragEnd = {
                                anchorIndex = null
                                lastHitIndex = null
                            },
                            onDragCancel = {
                                anchorIndex = null
                                lastHitIndex = null
                            },
                        )
                    },
            ) {
                itemsIndexed(
                    items = state.batch.items,
                    key = { _, item -> item.index },
                    contentType = { _, _ -> FRAME_THUMB_CONTENT_TYPE },
                ) { listIndex, item ->
                    FrameThumbTile(
                        frameIndex = item.index,
                        timeUs = item.timeUs,
                        thumbPath = item.thumbPath,
                        isSelected = { listIndex in displayedSelection },
                        inSelectionMode = inSelectionMode,
                        reducedMotion = reducedMotion,
                        loadThumbnail = loadThumbnail,
                        modifier = Modifier.pointerInput(listIndex) {
                            detectTapGestures(
                                onTap = {
                                    if (latestInSelectionMode) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        latestOnToggleSelection(listIndex)
                                    } else {
                                        latestOnOpenViewer(listIndex)
                                    }
                                },
                            )
                        },
                    )
                }
            }
        }
    }

    if (showEveryNthSheet && totalCount > 0) {
        EveryNthBottomSheet(
            totalCount = totalCount,
            step = clampedStep,
            maxStep = maxEveryNth,
            onStepChanged = { everyNthStep = it },
            onDismiss = { showEveryNthSheet = false },
            onApply = { chosenStep ->
                showEveryNthSheet = false
                onSelectEveryNth(chosenStep)
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BrowseTopBar(
    totalCount: Int,
    onNavigateBack: () -> Unit,
    onEnterSelectionMode: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    TopAppBar(
        title = {
            Column {
                Text(
                    text = stringResource(R.string.results_title),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        R.string.results_extracted_subtitle,
                        TimeFormatting.formatNumber(totalCount),
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        },
        navigationIcon = {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_back),
                    contentDescription = stringResource(R.string.cd_navigate_back),
                )
            }
        },
        actions = {
            if (totalCount > 0) {
                FilledTonalButton(
                    onClick = onEnterSelectionMode,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xxs),
                    modifier = Modifier.heightIn(min = COMPACT_PILL_HEIGHT),
                ) {
                    Text(
                        text = stringResource(R.string.action_select),
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        maxLines = 1,
                    )
                }
                Spacer(modifier = Modifier.width(Spacing.xxs))
            }
            FilledTonalIconButton(
                onClick = onOpenSettings,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier.padding(end = Spacing.xs),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_settings),
                    contentDescription = stringResource(R.string.cd_open_settings),
                    modifier = Modifier.size(SETTINGS_ICON_SIZE),
                )
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SelectionTopBar(
    selectedCount: Int,
    totalCount: Int,
    onExitSelectionMode: () -> Unit,
    onClearSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,
    onOpenEveryNth: () -> Unit,
) {
    val formattedSelected = TimeFormatting.formatNumber(selectedCount)
    val formattedTotal = TimeFormatting.formatNumber(totalCount)
    val allSelected = totalCount > 0 && selectedCount == totalCount

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
                title = {
                    Text(
                        text = pluralStringResource(
                            R.plurals.results_selected_count,
                            selectedCount,
                            formattedSelected,
                        ),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        maxLines = 1,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onExitSelectionMode) {
                        Icon(
                            painter = painterResource(R.drawable.ic_close),
                            contentDescription = stringResource(R.string.cd_clear_selection),
                        )
                    }
                },
                actions = {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.padding(end = Spacing.md),
                    ) {
                        Text(
                            text = stringResource(R.string.results_of_total, formattedTotal),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs),
                        )
                    }
                },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = Spacing.md, end = Spacing.md, bottom = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                SelectionActionPill(
                    label = stringResource(
                        if (allSelected) R.string.action_clear_all else R.string.action_select_all,
                    ),
                    onClick = { if (allSelected) onClearSelection() else onSelectAll() },
                )
                SelectionActionPill(
                    label = stringResource(R.string.action_invert_selection),
                    onClick = onInvertSelection,
                )
                SelectionActionPill(
                    label = stringResource(R.string.action_select_every_nth),
                    onClick = onOpenEveryNth,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SelectionActionPill(label: String, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xxs),
        modifier = Modifier.heightIn(min = COMPACT_PILL_HEIGHT),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMediumEmphasized,
            maxLines = 1,
        )
    }
}

@Composable
private fun ResultsBottomBar(
    inSelectionMode: Boolean,
    selectedCount: Int,
    onSaveToGallery: () -> Unit,
    onSaveAsZip: () -> Unit,
    onShare: () -> Unit,
) {
    val actionsEnabled = !inSelectionMode || selectedCount > 0
    val saveLabel = when {
        !inSelectionMode -> stringResource(R.string.action_save_all_directly)
        selectedCount > 0 -> stringResource(R.string.action_save_count, TimeFormatting.formatNumber(selectedCount))
        else -> stringResource(R.string.action_save_short)
    }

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
                    .navigationBarsPadding(),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = Spacing.maxReadableContentWidth)
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    Button(
                        onClick = onSaveToGallery,
                        enabled = actionsEnabled,
                        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                        modifier = Modifier
                            .weight(SAVE_BUTTON_WEIGHT)
                            .heightIn(min = Spacing.minTouchTarget),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_save),
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                        Spacer(modifier = Modifier.width(Spacing.xxs))
                        Text(
                            text = saveLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    FilledTonalButton(
                        onClick = onSaveAsZip,
                        enabled = actionsEnabled,
                        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = Spacing.minTouchTarget),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_zip),
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                        Spacer(modifier = Modifier.width(Spacing.xxs))
                        Text(
                            text = stringResource(R.string.action_zip_short),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    FilledTonalButton(
                        onClick = onShare,
                        enabled = actionsEnabled,
                        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = Spacing.minTouchTarget),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_share),
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                        Spacer(modifier = Modifier.width(Spacing.xxs))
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EveryNthBottomSheet(
    totalCount: Int,
    step: Int,
    maxStep: Int,
    onStepChanged: (Int) -> Unit,
    onDismiss: () -> Unit,
    onApply: (Int) -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val matchCount = ((totalCount - 1) / step) + 1
    val formattedMatchCount = TimeFormatting.formatNumber(matchCount)
    val formattedTotal = TimeFormatting.formatNumber(totalCount)
    val framesTotalLabel = pluralStringResource(R.plurals.frames_count, totalCount, formattedTotal)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = SHEET_SCRIM_ALPHA),
    ) {
        SheetDragHandlePill()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .nestedScroll(BlockSheetNestedScrollConnection)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.sheet_every_nth_title),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            R.string.sheet_every_nth_summary,
                            formattedMatchCount,
                            framesTotalLabel,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalIconButton(
                        onClick = { onStepChanged((step - 1).coerceAtLeast(MIN_EVERY_NTH)) },
                        enabled = step > MIN_EVERY_NTH,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_remove),
                            contentDescription = stringResource(R.string.cd_decrease_value),
                        )
                    }
                    Text(
                        text = TimeFormatting.formatNumber(step),
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(min = STEP_VALUE_MIN_WIDTH),
                    )
                    FilledIconButton(
                        onClick = { onStepChanged((step + 1).coerceAtMost(maxStep)) },
                        enabled = step < maxStep,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_add),
                            contentDescription = stringResource(R.string.cd_increase_value),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                EVERY_NTH_PRESETS.forEachIndexed { index, preset ->
                    val shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        EVERY_NTH_PRESETS.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = step == preset,
                        onCheckedChange = { checked ->
                            if (checked) onStepChanged(preset)
                        },
                        enabled = preset <= maxStep,
                        shapes = shapes,
                        contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = Spacing.xs),
                        modifier = Modifier
                            .weight(1f)
                            .semantics { role = Role.RadioButton },
                    ) {
                        Text(
                            text = stringResource(
                                R.string.sheet_every_nth_preset,
                                TimeFormatting.formatNumber(preset),
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            EveryNthDotStrip(totalCount = totalCount, step = step)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Spacing.xxs, bottom = Spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                FilledTonalButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = Spacing.minTouchTarget),
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
                Button(
                    onClick = { onApply(step) },
                    modifier = Modifier
                        .weight(APPLY_BUTTON_WEIGHT)
                        .heightIn(min = Spacing.minTouchTarget),
                ) {
                    Text(
                        text = stringResource(R.string.action_select_count, formattedMatchCount),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun EveryNthDotStrip(totalCount: Int, step: Int, modifier: Modifier = Modifier) {
    val activeColor = MaterialTheme.colorScheme.primary
    val inactiveColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val shownDots = totalCount.coerceAtMost(MAX_PATTERN_DOTS)
    val rows = if (shownDots <= MAX_SINGLE_ROW_DOTS) 1 else 2
    val cols = if (rows == 1) shownDots.coerceAtLeast(1) else (shownDots + 1) / 2

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.sm)
                .layout { measurable, constraints ->
                    val widthPx = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
                    val gapPx = DOT_GAP.toPx()
                    val diameterPx = computeDotDiameterPx(
                        availableWidthPx = widthPx.toFloat(),
                        cols = cols,
                        gapPx = gapPx,
                        minPx = MIN_DOT_DIAMETER.toPx(),
                        maxPx = MAX_DOT_DIAMETER.toPx(),
                    )
                    val heightPx = ceil(diameterPx * rows + gapPx * (rows - 1))
                        .toInt()
                        .coerceIn(constraints.minHeight, constraints.maxHeight)
                    val placeable = measurable.measure(
                        constraints.copy(
                            minWidth = widthPx,
                            maxWidth = widthPx,
                            minHeight = heightPx,
                            maxHeight = heightPx,
                        ),
                    )
                    layout(placeable.width, placeable.height) {
                        placeable.place(0, 0)
                    }
                }
                .drawBehind {
                    val gapPx = DOT_GAP.toPx()
                    val diameterPx = computeDotDiameterPx(
                        availableWidthPx = size.width,
                        cols = cols,
                        gapPx = gapPx,
                        minPx = MIN_DOT_DIAMETER.toPx(),
                        maxPx = MAX_DOT_DIAMETER.toPx(),
                    )
                    val radiusPx = diameterPx / 2f
                    val stepPx = diameterPx + gapPx
                    val rowWidthPx = cols * diameterPx + (cols - 1) * gapPx
                    val startX = ((size.width - rowWidthPx) / 2f).coerceAtLeast(0f) + radiusPx

                    for (i in 0 until shownDots) {
                        val col = i % cols
                        val row = i / cols
                        val cx = startX + col * stepPx
                        val cy = radiusPx + row * stepPx
                        drawCircle(
                            color = if (i % step == 0) activeColor else inactiveColor,
                            radius = radiusPx,
                            center = Offset(cx, cy),
                        )
                    }
                },
        )
    }
}

private fun computeDotDiameterPx(availableWidthPx: Float, cols: Int, gapPx: Float, minPx: Float, maxPx: Float): Float {
    val rawDiameterPx = (availableWidthPx - gapPx * (cols - 1)) / cols
    return rawDiameterPx.coerceIn(minPx, maxPx)
}

private fun LazyGridState.itemIndexAt(position: Offset): Int? {
    val px = position.x.toInt()
    val py = position.y.toInt()
    return layoutInfo.visibleItemsInfo.firstOrNull { info ->
        px >= info.offset.x &&
            px <= info.offset.x + info.size.width &&
            py >= info.offset.y &&
            py <= info.offset.y + info.size.height
    }?.index
}

private const val FRAME_THUMB_CONTENT_TYPE = "frame_thumb"
private const val DEFAULT_EVERY_NTH = 2
private const val MIN_EVERY_NTH = 2
private const val MAX_EVERY_NTH = 50
private const val MAX_PATTERN_DOTS = 48
private const val MAX_SINGLE_ROW_DOTS = 24
private const val SAVE_BUTTON_WEIGHT = 1.45f
private const val APPLY_BUTTON_WEIGHT = 1.35f
private const val SHEET_SCRIM_ALPHA = 0.24f
private val EVERY_NTH_PRESETS = listOf(2, 3, 5, 10)
private val COMPACT_PILL_HEIGHT = 36.dp
private val SETTINGS_ICON_SIZE = 20.dp
private val STEP_VALUE_MIN_WIDTH = 36.dp
private val DOT_GAP = 5.dp
private val MIN_DOT_DIAMETER = 4.dp
private val MAX_DOT_DIAMETER = 10.dp

@UnreelPreviews
@Composable
private fun ResultsScreenPreview() {
    UnreelTheme(dynamicColor = false) {
        ResultsScreen(
            state = SessionState.Results(
                batch = FrameBatch(
                    batchId = "preview",
                    video = VideoInfo(
                        uriString = "content://preview/clip.mp4",
                        displayName = "clip.mp4",
                        width = 1920,
                        height = 1080,
                        rotationDegrees = 0,
                        durationMs = 10_000L,
                        fps = 30.0,
                        codec = "H.264",
                        mimeType = "video/mp4",
                    ),
                    options = ExtractOptions(),
                    items = List(9) { idx ->
                        ExtractedFrameItem(
                            index = idx,
                            sourceFrameIndex = idx,
                            timeUs = idx * 1_000_000L,
                            thumbPath = "",
                        )
                    },
                ),
                selection = setOf(0, 2, 4),
            ),
            loadThumbnail = { null },
            onNavigateBack = {},
            onOpenSettings = {},
            onEnterSelectionMode = {},
            onExitSelectionMode = {},
            onToggleSelection = {},
            onApplyDragSelection = { _, _, _, _ -> },
            onSelectAll = {},
            onClearSelection = {},
            onInvertSelection = {},
            onSelectEveryNth = {},
            onOpenViewer = {},
            onSaveToGallery = {},
            onSaveAsZip = {},
            onShare = {},
        )
    }
}
