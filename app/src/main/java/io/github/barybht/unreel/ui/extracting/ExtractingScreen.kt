// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.extracting

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.barybht.unreel.R
import io.github.barybht.unreel.core.TimeFormatting
import io.github.barybht.unreel.engine.ExtractOptions
import io.github.barybht.unreel.engine.VideoInfo
import io.github.barybht.unreel.ui.components.UnreelLoadingIndicator
import io.github.barybht.unreel.ui.components.UnreelWavyProgress
import io.github.barybht.unreel.ui.session.ExtractionKind
import io.github.barybht.unreel.ui.session.SessionState
import io.github.barybht.unreel.ui.theme.MediaOverlayTokens
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme
import kotlin.math.roundToInt

private data class LoadedPreviewFrame(val bitmap: Bitmap, val frameIndex: Int?, val timeUs: Long?)

/**
 * Live extraction and export progress screen with frame preview, progress indicator,
 * elapsed/remaining timing, and cancel action.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ExtractingScreen(
    state: SessionState.Extracting,
    loadThumbnail: suspend (String) -> Bitmap?,
    onCancel: () -> Unit,
    onResolvePartialCancel: (deletePartial: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val previewPath = state.latestPreviewPath
    val latestFrameIndex = state.latestFrameIndex
    val latestFrameTimeUs = state.latestFrameTimeUs
    val loadedPreview by produceState<LoadedPreviewFrame?>(initialValue = null, key1 = previewPath) {
        if (previewPath == null) {
            value = null
        } else {
            val loaded = loadThumbnail(previewPath)
            if (loaded != null && !loaded.isRecycled) {
                value = LoadedPreviewFrame(
                    bitmap = loaded,
                    frameIndex = latestFrameIndex,
                    timeUs = latestFrameTimeUs,
                )
            }
        }
    }

    val titleRes = when (state.kind) {
        ExtractionKind.THUMBNAILS -> R.string.extracting_title

        ExtractionKind.SAVE_GALLERY,
        ExtractionKind.SAVE_ZIP,
        ExtractionKind.SHARE,
        -> R.string.saving_title
    }

    val isPreparing = state.total <= 0 || state.done == 0
    val fraction = if (state.total > 0) (state.done.toFloat() / state.total.toFloat()).coerceIn(0f, 1f) else 0f
    val percent = (fraction * PERCENT_SCALE).roundToInt().coerceIn(0, PERCENT_SCALE)

    val statusPillText = when {
        state.isCancelling -> stringResource(R.string.extracting_cancelling)
        isPreparing -> stringResource(R.string.extracting_status_starting)
        else -> stringResource(R.string.extracting_percent, TimeFormatting.formatNumber(percent))
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(titleRes),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                    )
                },
                actions = {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(end = Spacing.md),
                    ) {
                        Text(
                            text = statusPillText,
                            style = MaterialTheme.typography.labelMediumEmphasized,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs),
                        )
                    }
                },
            )
        },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = Spacing.md, vertical = Spacing.md),
                contentAlignment = Alignment.Center,
            ) {
                FilledTonalButton(
                    onClick = onCancel,
                    enabled = !state.isCancelling,
                    modifier = Modifier
                        .widthIn(min = CANCEL_BUTTON_WIDTH, max = CANCEL_BUTTON_WIDTH)
                        .heightIn(min = Spacing.minTouchTarget),
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center,
        ) {
            ExtractingProgressCard(
                state = state,
                loadedPreview = loadedPreview,
                isPreparing = isPreparing,
                fraction = fraction,
                percent = percent,
                modifier = Modifier
                    .widthIn(max = Spacing.maxReadableContentWidth)
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = Spacing.md),
            )
        }
    }

    if (state.showCancelPartialDialog) {
        AlertDialog(
            onDismissRequest = { onResolvePartialCancel(false) },
            title = { Text(text = stringResource(R.string.cancel_partial_dialog_title)) },
            text = { Text(text = stringResource(R.string.cancel_partial_dialog_body)) },
            confirmButton = {
                TextButton(onClick = { onResolvePartialCancel(true) }) {
                    Text(text = stringResource(R.string.action_delete_partial))
                }
            },
            dismissButton = {
                TextButton(onClick = { onResolvePartialCancel(false) }) {
                    Text(text = stringResource(R.string.action_keep_saved))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExtractingProgressCard(
    state: SessionState.Extracting,
    loadedPreview: LoadedPreviewFrame?,
    isPreparing: Boolean,
    fraction: Float,
    percent: Int,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            val preview = loadedPreview
            if (!isPreparing && preview != null && !preview.bitmap.isRecycled) {
                LivePreviewStage(
                    preview = preview,
                    fallbackFrameNumber = state.done,
                )
            }

            if (isPreparing) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    UnreelLoadingIndicator()
                    Text(
                        text = stringResource(
                            if (state.isCancelling) R.string.extracting_cancelling else R.string.extracting_preparing,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                val formattedDone = TimeFormatting.formatNumber(state.done)
                val formattedTotal = TimeFormatting.formatNumber(state.total)
                val framesTotalLabel = pluralStringResource(R.plurals.frames_count, state.total, formattedTotal)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(Spacing.xxs),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            Text(
                                text = formattedDone,
                                style = MaterialTheme.typography.headlineSmallEmphasized,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.alignByBaseline(),
                            )
                            Text(
                                text = stringResource(R.string.extracting_total_suffix, framesTotalLabel),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.alignByBaseline(),
                            )
                        }
                        Text(
                            text = stringResource(R.string.extracting_percent, TimeFormatting.formatNumber(percent)),
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    UnreelWavyProgress(
                        progress = { fraction },
                        isFlat = state.isCancelling,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        ProgressStatTile(
                            label = stringResource(R.string.extracting_stat_elapsed),
                            value = TimeFormatting.formatDurationMs(state.elapsedMs),
                            modifier = Modifier.weight(1f),
                        )
                        ProgressStatTile(
                            label = stringResource(R.string.extracting_stat_remaining),
                            value = state.etaMs?.let(TimeFormatting::formatDurationMs)
                                ?: stringResource(R.string.extracting_eta_unknown),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LivePreviewStage(preview: LoadedPreviewFrame, fallbackFrameNumber: Int) {
    val frameNum = TimeFormatting.formatNumber((preview.frameIndex?.plus(1)) ?: fallbackFrameNumber)
    val badgeText = if (preview.timeUs != null) {
        stringResource(
            R.string.extracting_frame_badge,
            frameNum,
            TimeFormatting.formatTimestampUs(preview.timeUs),
        )
    } else {
        stringResource(R.string.frame_badge_number, frameNum)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(PREVIEW_ASPECT_RATIO)
            .background(MaterialTheme.colorScheme.surfaceContainerLowest),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = preview.bitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.cd_latest_frame_preview),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
        Surface(
            shape = CircleShape,
            color = MediaOverlayTokens.pillScrim,
            contentColor = MediaOverlayTokens.ink,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(Spacing.sm),
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.xxs),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProgressStatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val PREVIEW_ASPECT_RATIO = 16f / 9f
private const val PERCENT_SCALE = 100
private val CANCEL_BUTTON_WIDTH = 200.dp

@UnreelPreviews
@Composable
private fun ExtractingScreenPreview() {
    UnreelTheme(dynamicColor = false) {
        ExtractingScreen(
            state = SessionState.Extracting(
                video = VideoInfo(
                    uriString = "content://preview/clip.mp4",
                    displayName = "clip.mp4",
                    width = 1920,
                    height = 1080,
                    rotationDegrees = 0,
                    durationMs = 30_000L,
                    fps = 30.0,
                    codec = "H.264",
                    mimeType = "video/mp4",
                ),
                options = ExtractOptions(),
                kind = ExtractionKind.THUMBNAILS,
                done = 15,
                total = 46,
                elapsedMs = 1_000L,
                etaMs = 3_000L,
                latestFrameIndex = 14,
                latestFrameTimeUs = 14_000_000L,
            ),
            loadThumbnail = { null },
            onCancel = {},
            onResolvePartialCancel = {},
        )
    }
}
