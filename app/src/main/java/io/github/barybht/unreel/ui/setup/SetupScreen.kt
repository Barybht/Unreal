// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.setup

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberRangeSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.barybht.unreel.R
import io.github.barybht.unreel.core.TimeFormatting
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.engine.ExtractMode
import io.github.barybht.unreel.engine.ExtractOptions
import io.github.barybht.unreel.engine.ScaleOption
import io.github.barybht.unreel.engine.SizeEstimate
import io.github.barybht.unreel.engine.VideoInfo
import io.github.barybht.unreel.ui.components.FormatAndQualitySelector
import io.github.barybht.unreel.ui.components.ModePicker
import io.github.barybht.unreel.ui.session.SessionState
import io.github.barybht.unreel.ui.theme.MediaOverlayTokens
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme
import io.github.barybht.unreel.ui.theme.formatShortFileSizeCompat
import kotlin.math.roundToLong

/**
 * Video configuration screen: poster preview with metadata, trim and mode options,
 * format/quality/scale controls, and a docked size estimate and action bar.
 */
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
)
@Composable
fun SetupScreen(
    state: SessionState.Configuring,
    poster: Bitmap?,
    onNavigateBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onTrimChanged: (Long, Long) -> Unit,
    onModeChanged: (ExtractMode) -> Unit,
    onFormatSelected: (ImageFormat) -> Unit,
    onQualityChanged: (Int) -> Unit,
    onScaleChanged: (ScaleOption) -> Unit,
    onExtract: () -> Unit,
    onSaveAllDirectly: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.setup_title),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                    )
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
        },
        bottomBar = {
            SetupBottomBar(
                estimate = state.estimate,
                isEstimating = state.isEstimatingSample,
                onSaveAllDirectly = onSaveAllDirectly,
                onExtract = onExtract,
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = Spacing.maxReadableContentWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                VideoHeroCard(video = state.video, poster = poster)

                if (state.video.isHdr) {
                    NoticeBanner(message = stringResource(R.string.setup_hdr_notice))
                }
                if (state.isBatterySaverOn) {
                    NoticeBanner(message = stringResource(R.string.setup_battery_saver_notice))
                }

                SetupSectionCard {
                    TrimSection(
                        durationMs = state.video.durationMs,
                        trimStartMs = state.options.trimStartMs,
                        trimEndMs = state.options.trimEndMs,
                        onTrimChanged = onTrimChanged,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        SectionHeading(text = stringResource(R.string.setup_section_mode))
                        ModePicker(
                            mode = state.options.mode,
                            onModeChanged = onModeChanged,
                        )
                    }
                }

                SetupSectionCard {
                    FormatAndQualitySelector(
                        format = state.options.format,
                        quality = state.options.quality,
                        onFormatSelected = onFormatSelected,
                        onQualityChanged = onQualityChanged,
                        sectionTitle = stringResource(R.string.setup_section_format),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val (outW, outH) = state.options.targetOutputDimensions(state.video)
                    ResolutionScaleSection(
                        selectedScale = state.options.scale,
                        outputWidth = outW,
                        outputHeight = outH,
                        onScaleChanged = onScaleChanged,
                    )
                }

                Spacer(modifier = Modifier.height(Spacing.xs))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VideoHeroCard(video: VideoInfo, poster: Bitmap?) {
    val codec = video.codec.ifBlank { stringResource(R.string.video_unknown_codec) }
    val durationShort = TimeFormatting.formatDurationMs(video.durationMs)
    val durationPrecise = TimeFormatting.formatTimestampUs(video.durationUs)
    val resolution = stringResource(
        R.string.video_resolution,
        TimeFormatting.formatNumber(video.effectiveWidth),
        TimeFormatting.formatNumber(video.effectiveHeight),
    )
    val fpsText = stringResource(R.string.video_fps, TimeFormatting.formatDecimal(video.fps))
    val totalFramesFormatted = TimeFormatting.formatNumber(video.estimatedTotalFrames)

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(HERO_ASPECT_RATIO)
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                contentAlignment = Alignment.Center,
            ) {
                if (poster != null && !poster.isRecycled) {
                    Image(
                        bitmap = poster.asImageBitmap(),
                        contentDescription = stringResource(R.string.cd_video_poster),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_movie_extract),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(Spacing.xl),
                    )
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(Spacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    if (video.isHdr) {
                        MediaOverlayBadge(
                            text = stringResource(R.string.video_badge_hdr),
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                    MediaOverlayBadge(
                        text = codec,
                        containerColor = MediaOverlayTokens.badgeScrim,
                        contentColor = MediaOverlayTokens.ink,
                    )
                }

                MediaOverlayBadge(
                    text = durationShort,
                    containerColor = MediaOverlayTokens.pillScrim,
                    contentColor = MediaOverlayTokens.ink,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(Spacing.sm),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = video.displayName.ifBlank { stringResource(R.string.video_default_name) },
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.frames_count,
                                video.estimatedTotalFrames,
                                totalFramesFormatted,
                            ),
                            style = MaterialTheme.typography.labelMediumEmphasized,
                            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    MetadataStatTile(
                        label = stringResource(R.string.setup_stat_resolution),
                        value = resolution,
                        modifier = Modifier.weight(1f),
                    )
                    MetadataStatTile(
                        label = stringResource(R.string.setup_stat_fps),
                        value = fpsText,
                        modifier = Modifier.weight(1f),
                    )
                    MetadataStatTile(
                        label = stringResource(R.string.setup_stat_duration),
                        value = durationPrecise,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MetadataStatTile(label: String, value: String, modifier: Modifier = Modifier) {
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
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MediaOverlayBadge(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.xxs),
        )
    }
}

@Composable
private fun SetupSectionCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TrimSection(durationMs: Long, trimStartMs: Long, trimEndMs: Long, onTrimChanged: (Long, Long) -> Unit) {
    val maxMs = durationMs.coerceAtLeast(1L).toFloat()
    val startVal = trimStartMs.coerceIn(0L, durationMs).toFloat()
    val endVal = trimEndMs.coerceIn(trimStartMs, durationMs).toFloat()
    val rangeSliderState = rememberRangeSliderState(
        startValue = startVal,
        endValue = endVal,
        trackRange = 0f..maxMs,
    )
    LaunchedEffect(startVal, endVal) {
        if (rangeSliderState.startValue != startVal) {
            rangeSliderState.startValue = startVal
        }
        if (rangeSliderState.endValue != endVal) {
            rangeSliderState.endValue = endVal
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionHeading(text = stringResource(R.string.setup_section_trim))
            Text(
                text = stringResource(
                    R.string.setup_trim_range_value,
                    TimeFormatting.formatTimestampUs(trimStartMs * MICROS_PER_MILLI),
                    TimeFormatting.formatTimestampUs(trimEndMs * MICROS_PER_MILLI),
                ),
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        RangeSlider(
            state = rangeSliderState,
            onValueChange = { range ->
                rangeSliderState.startValue = range.start
                rangeSliderState.endValue = range.endInclusive
                onTrimChanged(range.start.roundToLong(), range.endInclusive.roundToLong())
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ResolutionScaleSection(
    selectedScale: ScaleOption,
    outputWidth: Int,
    outputHeight: Int,
    onScaleChanged: (ScaleOption) -> Unit,
) {
    val options = ScaleOption.entries
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionHeading(text = stringResource(R.string.setup_section_scale))
            Text(
                text = stringResource(
                    R.string.video_resolution,
                    TimeFormatting.formatNumber(outputWidth),
                    TimeFormatting.formatNumber(outputHeight),
                ),
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            options.forEachIndexed { index, option ->
                val shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }
                ToggleButton(
                    checked = selectedScale == option,
                    onCheckedChange = { checked ->
                        if (checked) onScaleChanged(option)
                    },
                    shapes = shapes,
                    contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = Spacing.xs),
                    modifier = Modifier
                        .weight(1f)
                        .semantics { role = Role.RadioButton },
                ) {
                    Text(
                        text = stringResource(
                            R.string.scale_percent,
                            TimeFormatting.formatNumber(option.percent),
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SetupBottomBar(
    estimate: SizeEstimate,
    isEstimating: Boolean,
    onSaveAllDirectly: () -> Unit,
    onExtract: () -> Unit,
) {
    val context = LocalContext.current
    val isWarning = estimate.exceedsStorageWarning
    val containerColor = if (isWarning) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val contentColor = if (isWarning) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val mutedColor = if (isWarning) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    val formattedCount = TimeFormatting.formatNumber(estimate.frameCount)
    val framesLabel = pluralStringResource(R.plurals.frames_count, estimate.frameCount, formattedCount)
    val headline = when {
        isEstimating -> stringResource(R.string.estimate_calculating, framesLabel)

        estimate.lowBytes == null || estimate.highBytes == null ->
            stringResource(R.string.estimate_frames_only, framesLabel)

        else -> {
            val lowStr = context.formatShortFileSizeCompat(estimate.lowBytes)
            val highStr = context.formatShortFileSizeCompat(estimate.highBytes)
            val rangeStr = if (lowStr == highStr) {
                lowStr
            } else {
                stringResource(R.string.estimate_size_range, lowStr, highStr)
            }
            stringResource(R.string.estimate_summary, framesLabel, rangeStr)
        }
    }

    Surface(
        color = containerColor,
        contentColor = contentColor,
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
                Column(
                    modifier = Modifier
                        .widthIn(max = Spacing.maxReadableContentWidth)
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.setup_estimate_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = mutedColor,
                        )
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (estimate.exceedsStorageWarning && estimate.freeStorageBytes != null) {
                        Text(
                            text = stringResource(
                                R.string.estimate_storage_warning,
                                context.formatShortFileSizeCompat(estimate.freeStorageBytes),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = contentColor,
                        )
                    } else if (estimate.exceedsHugeCountWarning) {
                        Text(
                            text = stringResource(R.string.estimate_huge_count_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = mutedColor,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    ) {
                        FilledTonalButton(
                            onClick = onSaveAllDirectly,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = Spacing.minTouchTarget),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_save),
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize),
                            )
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(
                                text = stringResource(R.string.action_save_all_directly),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Button(
                            onClick = onExtract,
                            modifier = Modifier
                                .weight(EXTRACT_BUTTON_WEIGHT)
                                .heightIn(min = Spacing.minTouchTarget),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_movie_extract),
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize),
                            )
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(
                                text = stringResource(R.string.action_extract),
                                style = MaterialTheme.typography.labelLargeEmphasized,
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

@Composable
private fun NoticeBanner(message: String) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_warning),
                contentDescription = null,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private const val HERO_ASPECT_RATIO = 16f / 9f
private const val EXTRACT_BUTTON_WEIGHT = 1.35f
private const val MICROS_PER_MILLI = 1_000L
private val SETTINGS_ICON_SIZE = 20.dp

@UnreelPreviews
@Composable
private fun SetupScreenPreview() {
    UnreelTheme(dynamicColor = false) {
        SetupScreen(
            state = SessionState.Configuring(
                video = VideoInfo(
                    uriString = "content://preview/clip.mp4",
                    displayName = "sunset_timelapse_4k.mp4",
                    width = 3840,
                    height = 2160,
                    rotationDegrees = 0,
                    durationMs = 61_400L,
                    fps = 30.0,
                    codec = "HEVC",
                    mimeType = "video/mp4",
                    frameCount = 1842,
                    isHdr = true,
                ),
                options = ExtractOptions(
                    trimStartMs = 0L,
                    trimEndMs = 61_400L,
                    mode = ExtractMode.AllFrames,
                    format = ImageFormat.WEBP,
                    quality = 80,
                    scale = ScaleOption.THREE_QUARTERS,
                ),
                estimate = SizeEstimate(
                    frameCount = 1842,
                    estimatedBytes = 900_000_000L,
                    lowBytes = 765_000_000L,
                    highBytes = 1_035_000_000L,
                    freeStorageBytes = 12_000_000_000L,
                    exceedsStorageWarning = false,
                    exceedsHugeCountWarning = false,
                ),
                isEstimatingSample = false,
            ),
            poster = null,
            onNavigateBack = {},
            onOpenSettings = {},
            onTrimChanged = { _, _ -> },
            onModeChanged = {},
            onFormatSelected = {},
            onQualityChanged = {},
            onScaleChanged = {},
            onExtract = {},
            onSaveAllDirectly = {},
        )
    }
}
