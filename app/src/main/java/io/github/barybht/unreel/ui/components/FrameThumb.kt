// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.barybht.unreel.R
import io.github.barybht.unreel.core.TimeFormatting
import io.github.barybht.unreel.ui.theme.MediaOverlayTokens
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme

/**
 * Thumbnail grid tile displaying a frame preview, index/timestamp overlays, and selection state.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FrameThumbTile(
    frameIndex: Int,
    timeUs: Long,
    thumbPath: String,
    isSelected: () -> Boolean,
    inSelectionMode: Boolean,
    reducedMotion: Boolean,
    loadThumbnail: suspend (String) -> Bitmap?,
    modifier: Modifier = Modifier,
) {
    val selectedNow = isSelected()
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = thumbPath) {
        value = loadThumbnail(thumbPath)
    }

    val imageScaleState = animateFloatAsState(
        targetValue = if (selectedNow) SELECTED_IMAGE_SCALE else 1f,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "ThumbRecessScale",
    )

    val formattedNumber = TimeFormatting.formatNumber(frameIndex + 1)
    val formattedTime = TimeFormatting.formatTimestampUs(timeUs)
    val cdFrame = stringResource(R.string.cd_frame_thumbnail, formattedNumber, formattedTime)
    val cdSelectedState = if (selectedNow) {
        stringResource(R.string.cd_frame_selected)
    } else {
        stringResource(R.string.cd_frame_not_selected)
    }

    val containerColor = if (selectedNow) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }
    val border = if (selectedNow) {
        BorderStroke(
            SELECTED_RING_WIDTH,
            MaterialTheme.colorScheme.primary.copy(alpha = SELECTED_RING_ALPHA),
        )
    } else {
        BorderStroke(UNSELECTED_RING_WIDTH, MaterialTheme.colorScheme.outlineVariant)
    }

    Surface(
        shape = OUTER_TILE_SHAPE,
        color = containerColor,
        border = border,
        modifier = modifier
            .aspectRatio(1f)
            .semantics(mergeDescendants = true) {
                contentDescription = cdFrame
                if (inSelectionMode) {
                    selected = selectedNow
                    stateDescription = cdSelectedState
                }
            },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val scale = imageScaleState.value
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(INNER_TILE_SHAPE),
            ) {
                val loaded = bitmap
                if (loaded != null && !loaded.isRecycled) {
                    Image(
                        bitmap = loaded.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    )
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(THUMB_SCRIM_BRUSH)
                        .padding(
                            start = Spacing.xs,
                            end = Spacing.xs,
                            top = Spacing.md,
                            bottom = LABEL_BOTTOM_PADDING,
                        ),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.frame_badge_number, formattedNumber),
                        style = MaterialTheme.typography.labelSmallEmphasized,
                        color = MediaOverlayTokens.ink,
                        maxLines = 1,
                    )
                    Text(
                        text = formattedTime,
                        style = MaterialTheme.typography.labelSmall,
                        color = MediaOverlayTokens.mutedInk,
                        maxLines = 1,
                    )
                }
            }

            if (inSelectionMode) {
                SelectionCheckBadge(
                    selected = selectedNow,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(CHECK_BADGE_INSET),
                )
            }
        }
    }
}

@Composable
private fun SelectionCheckBadge(selected: Boolean, modifier: Modifier = Modifier) {
    Surface(
        shape = CircleShape,
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MediaOverlayTokens.unselectedCheckBg
        },
        border = if (selected) {
            null
        } else {
            BorderStroke(UNSELECTED_BADGE_BORDER_WIDTH, MediaOverlayTokens.unselectedCheckBorder)
        },
        modifier = modifier.size(CHECK_BADGE_SIZE),
    ) {
        if (selected) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(CHECK_ICON_SIZE),
                )
            }
        }
    }
}

private val OUTER_TILE_SHAPE = RoundedCornerShape(16.dp)
private val INNER_TILE_SHAPE = RoundedCornerShape(12.dp)
private val THUMB_SCRIM_BRUSH = Brush.verticalGradient(
    colors = listOf(
        Color.Transparent,
        MediaOverlayTokens.thumbScrimMid,
        MediaOverlayTokens.thumbScrimBottom,
    ),
)
private val SELECTED_RING_WIDTH = 1.5.dp
private val UNSELECTED_RING_WIDTH = 1.dp
private val CHECK_BADGE_SIZE = 24.dp
private val CHECK_ICON_SIZE = 15.dp
private val CHECK_BADGE_INSET = 6.dp
private val LABEL_BOTTOM_PADDING = 6.dp
private val UNSELECTED_BADGE_BORDER_WIDTH = 1.5.dp
private const val SELECTED_IMAGE_SCALE = 0.89f
private const val SELECTED_RING_ALPHA = 0.72f

@UnreelPreviews
@Composable
private fun FrameThumbTilePreview() {
    UnreelTheme(dynamicColor = false) {
        Surface {
            Row(
                modifier = Modifier.padding(Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                FrameThumbTile(
                    frameIndex = 411,
                    timeUs = 13_700_000L,
                    thumbPath = "",
                    isSelected = { false },
                    inSelectionMode = true,
                    reducedMotion = false,
                    loadThumbnail = { null },
                    modifier = Modifier.size(128.dp),
                )
                FrameThumbTile(
                    frameIndex = 412,
                    timeUs = 13_800_000L,
                    thumbPath = "",
                    isSelected = { true },
                    inSelectionMode = true,
                    reducedMotion = false,
                    loadThumbnail = { null },
                    modifier = Modifier.size(128.dp),
                )
            }
        }
    }
}
