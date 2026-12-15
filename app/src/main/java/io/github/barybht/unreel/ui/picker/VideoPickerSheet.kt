// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.picker

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.barybht.unreel.R
import io.github.barybht.unreel.core.TimeFormatting
import io.github.barybht.unreel.storage.DeviceVideoItem
import io.github.barybht.unreel.storage.VideoFolder
import io.github.barybht.unreel.storage.VideoLibraryAccess
import io.github.barybht.unreel.ui.components.BlockSheetNestedScrollConnection
import io.github.barybht.unreel.ui.components.SheetDragHandlePill
import io.github.barybht.unreel.ui.components.UnreelLoadingIndicator
import io.github.barybht.unreel.ui.theme.MediaOverlayTokens
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme

/**
 * In-app MediaStore video gallery sheet showing all indexed video folders with a
 * direct system file-picker fallback.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoPickerSheet(
    state: VideoPickerState,
    permanentlyDenied: Boolean,
    loadThumbnail: suspend (Long, String) -> Bitmap?,
    onSelectFolder: (String?) -> Unit,
    onSelectVideo: (String) -> Unit,
    onBrowseFiles: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.isOpen) return

    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = modifier.statusBarsPadding(),
    ) {
        VideoPickerSheetContent(
            state = state,
            permanentlyDenied = permanentlyDenied,
            loadThumbnail = loadThumbnail,
            onSelectFolder = onSelectFolder,
            onSelectVideo = onSelectVideo,
            onBrowseFiles = onBrowseFiles,
            onRequestPermission = onRequestPermission,
            onOpenAppSettings = onOpenAppSettings,
            onClose = onDismiss,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun VideoPickerSheetContent(
    state: VideoPickerState,
    permanentlyDenied: Boolean,
    loadThumbnail: suspend (Long, String) -> Bitmap?,
    onSelectFolder: (String?) -> Unit,
    onSelectVideo: (String) -> Unit,
    onBrowseFiles: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visibleVideos = state.visibleVideos
    val hasGridBody = state.isLoading ||
        (state.access != VideoLibraryAccess.DENIED && state.videos.isNotEmpty())
    val containerModifier = if (hasGridBody) {
        modifier
            .fillMaxWidth()
            .fillMaxHeight(SHEET_GRID_HEIGHT_FRACTION)
    } else {
        modifier.fillMaxWidth()
    }

    Column(modifier = containerModifier) {
        SheetDragHandlePill()
        VideoPickerHeader(
            videoCount = visibleVideos.size,
            showCount = !state.isLoading && state.access != VideoLibraryAccess.DENIED && state.videos.isNotEmpty(),
            onBrowseFiles = onBrowseFiles,
            onClose = onClose,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (state.access == VideoLibraryAccess.PARTIAL && !state.isLoading) {
            PartialAccessBanner(
                onManageAccess = onRequestPermission,
                modifier = Modifier.padding(
                    start = Spacing.md,
                    end = Spacing.md,
                    top = Spacing.sm,
                ),
            )
        }

        if (state.access != VideoLibraryAccess.DENIED && state.folders.size > 1 && !state.isLoading) {
            FolderFilterBar(
                totalCount = state.videos.size,
                folders = state.folders,
                selectedBucketId = state.selectedBucketId,
                onSelectFolder = onSelectFolder,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (hasGridBody) Modifier.weight(1f) else Modifier)
                .navigationBarsPadding(),
        ) {
            when {
                state.isLoading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        UnreelLoadingIndicator()
                    }
                }

                state.access == VideoLibraryAccess.DENIED -> {
                    VideoPickerInfoCard(
                        iconRes = R.drawable.ic_video_library,
                        title = stringResource(R.string.video_picker_permission_title),
                        body = stringResource(R.string.video_picker_permission_body),
                        primaryLabel = if (permanentlyDenied) {
                            stringResource(R.string.video_picker_open_settings)
                        } else {
                            stringResource(R.string.video_picker_allow_access)
                        },
                        onPrimaryClick = if (permanentlyDenied) onOpenAppSettings else onRequestPermission,
                        secondaryLabel = stringResource(R.string.video_picker_browse_files),
                        onSecondaryClick = onBrowseFiles,
                    )
                }

                visibleVideos.isEmpty() -> {
                    VideoPickerInfoCard(
                        iconRes = R.drawable.ic_movie_extract,
                        title = stringResource(R.string.video_picker_empty_title),
                        body = stringResource(R.string.video_picker_empty_body),
                        primaryLabel = stringResource(R.string.video_picker_browse_files),
                        onPrimaryClick = onBrowseFiles,
                    )
                }

                else -> {
                    VideoPickerGrid(
                        videos = visibleVideos,
                        selectedBucketId = state.selectedBucketId,
                        loadThumbnail = loadThumbnail,
                        onSelectVideo = onSelectVideo,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VideoPickerHeader(videoCount: Int, showCount: Boolean, onBrowseFiles: () -> Unit, onClose: () -> Unit) {
    val iconButtonColors = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Spacing.md, end = Spacing.md, bottom = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.video_picker_title),
                style = MaterialTheme.typography.titleLargeEmphasized,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showCount) {
                Text(
                    text = pluralStringResource(
                        R.plurals.video_picker_count,
                        videoCount,
                        TimeFormatting.formatNumber(videoCount),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        FilledTonalButton(
            onClick = onBrowseFiles,
            contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_folder_open),
                contentDescription = null,
                modifier = Modifier.size(BROWSE_ICON_SIZE),
            )
            Spacer(modifier = Modifier.size(Spacing.xs))
            Text(
                text = stringResource(R.string.video_picker_browse_files),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        FilledTonalIconButton(
            onClick = onClose,
            colors = iconButtonColors,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_close),
                contentDescription = stringResource(R.string.cd_close),
                modifier = Modifier.size(HEADER_ICON_SIZE),
            )
        }
    }
}

@Composable
private fun PartialAccessBanner(onManageAccess: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Spacing.md, end = Spacing.xs, top = Spacing.xs, bottom = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Text(
                text = stringResource(R.string.video_picker_partial_notice),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onManageAccess) {
                Text(text = stringResource(R.string.video_picker_manage_access))
            }
        }
    }
}

@Composable
private fun FolderFilterBar(
    totalCount: Int,
    folders: List<VideoFolder>,
    selectedBucketId: String?,
    onSelectFolder: (String?) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Spacing.md, vertical = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        FilterChip(
            selected = selectedBucketId == null,
            onClick = { onSelectFolder(null) },
            label = {
                Text(
                    text = stringResource(
                        R.string.video_picker_folder_all,
                        TimeFormatting.formatNumber(totalCount),
                    ),
                    maxLines = 1,
                )
            },
        )
        folders.forEach { folder ->
            val folderLabel = folder.name.ifBlank { stringResource(R.string.video_picker_unknown_folder) }
            FilterChip(
                selected = selectedBucketId == folder.bucketId,
                onClick = { onSelectFolder(folder.bucketId) },
                label = {
                    Text(
                        text = stringResource(
                            R.string.video_picker_folder_item,
                            folderLabel,
                            TimeFormatting.formatNumber(folder.videoCount),
                        ),
                        maxLines = 1,
                    )
                },
            )
        }
    }
}

@Composable
private fun VideoPickerGrid(
    videos: List<DeviceVideoItem>,
    selectedBucketId: String?,
    loadThumbnail: suspend (Long, String) -> Bitmap?,
    onSelectVideo: (String) -> Unit,
) {
    val gridState = rememberLazyGridState()
    LaunchedEffect(selectedBucketId) {
        gridState.scrollToItem(0)
    }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(minSize = Spacing.thumbGridMinCellWidth),
        contentPadding = PaddingValues(Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(BlockSheetNestedScrollConnection),
    ) {
        items(
            items = videos,
            key = { it.id },
        ) { item ->
            VideoPickerTile(
                item = item,
                loadThumbnail = loadThumbnail,
                onClick = { onSelectVideo(item.uriString) },
            )
        }
    }
}

@Composable
private fun VideoPickerTile(
    item: DeviceVideoItem,
    loadThumbnail: suspend (Long, String) -> Bitmap?,
    onClick: () -> Unit,
) {
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = item.id) {
        value = loadThumbnail(item.id, item.uriString)
    }
    val displayName = item.displayName.ifBlank { stringResource(R.string.video_default_name) }
    val folderName = item.folderName.ifBlank { stringResource(R.string.video_picker_unknown_folder) }
    val durationText = item.durationMs
        .takeIf { it > 0L }
        ?.let { TimeFormatting.formatDurationMs(it) }
    val cdTile = if (durationText != null) {
        stringResource(R.string.cd_video_picker_tile_with_duration, displayName, folderName, durationText)
    } else {
        stringResource(R.string.cd_video_picker_tile, displayName, folderName)
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(TILE_BORDER_WIDTH, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .aspectRatio(1f)
            .semantics(mergeDescendants = true) {
                contentDescription = cdTile
            }
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val loaded = bitmap
            if (loaded != null && !loaded.isRecycled) {
                Image(
                    bitmap = loaded.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_movie_extract),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(PLACEHOLDER_ICON_SIZE),
                )
            }

            if (durationText != null) {
                Surface(
                    color = MediaOverlayTokens.badgeScrim,
                    shape = RoundedCornerShape(DURATION_PILL_RADIUS),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(Spacing.xs),
                ) {
                    Text(
                        text = durationText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MediaOverlayTokens.ink,
                        modifier = Modifier.padding(horizontal = Spacing.xs, vertical = DURATION_PILL_VPAD),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                MediaOverlayTokens.thumbScrimMid,
                                MediaOverlayTokens.thumbScrimBottom,
                            ),
                        ),
                    )
                    .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
            ) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MediaOverlayTokens.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VideoPickerInfoCard(
    iconRes: Int,
    title: String,
    body: String,
    primaryLabel: String,
    onPrimaryClick: () -> Unit,
    secondaryLabel: String? = null,
    onSecondaryClick: (() -> Unit)? = null,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md, vertical = Spacing.lg),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
            shape = MaterialTheme.shapes.extraLarge,
            modifier = Modifier
                .widthIn(max = Spacing.maxReadableContentWidth)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(Spacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(INFO_BADGE_SIZE),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = null,
                            modifier = Modifier.size(INFO_ICON_SIZE),
                        )
                    }
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(Spacing.xxs))
                Button(
                    onClick = onPrimaryClick,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = primaryLabel)
                }
                if (secondaryLabel != null && onSecondaryClick != null) {
                    FilledTonalButton(
                        onClick = onSecondaryClick,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = secondaryLabel)
                    }
                }
            }
        }
    }
}

@UnreelPreviews
@Composable
private fun VideoPickerSheetPreview() {
    UnreelTheme {
        Surface {
            VideoPickerSheetContent(
                state = VideoPickerState(
                    isOpen = true,
                    isLoading = false,
                    access = VideoLibraryAccess.FULL,
                    videos = listOf(
                        DeviceVideoItem(
                            id = 1L,
                            uriString = "content://media/external/video/media/1",
                            displayName = "sunset_timelapse.mp4",
                            durationMs = 42_000L,
                            sizeBytes = 12_000_000L,
                            dateModifiedSec = 1_700_000_000L,
                            width = 1920,
                            height = 1080,
                            bucketId = "cam",
                            folderName = "Camera",
                        ),
                        DeviceVideoItem(
                            id = 2L,
                            uriString = "content://media/external/video/media/2",
                            displayName = "clip_from_downloads.mp4",
                            durationMs = 15_000L,
                            sizeBytes = 5_000_000L,
                            dateModifiedSec = 1_699_000_000L,
                            width = 1280,
                            height = 720,
                            bucketId = "dl",
                            folderName = "Download",
                        ),
                    ),
                    folders = listOf(
                        VideoFolder(bucketId = "cam", name = "Camera", videoCount = 1),
                        VideoFolder(bucketId = "dl", name = "Download", videoCount = 1),
                    ),
                ),
                permanentlyDenied = false,
                loadThumbnail = { _, _ -> null },
                onSelectFolder = {},
                onSelectVideo = {},
                onBrowseFiles = {},
                onRequestPermission = {},
                onOpenAppSettings = {},
                onClose = {},
            )
        }
    }
}

private const val SHEET_GRID_HEIGHT_FRACTION = 0.86f
private val DURATION_PILL_VPAD = 2.dp
private val DURATION_PILL_RADIUS = 6.dp
private val TILE_BORDER_WIDTH = 1.dp
private val BROWSE_ICON_SIZE = 18.dp
private val HEADER_ICON_SIZE = 20.dp
private val PLACEHOLDER_ICON_SIZE = 28.dp
private val INFO_BADGE_SIZE = 56.dp
private val INFO_ICON_SIZE = 28.dp
