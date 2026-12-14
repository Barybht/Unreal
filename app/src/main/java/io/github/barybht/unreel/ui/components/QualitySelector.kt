// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.github.barybht.unreel.R
import io.github.barybht.unreel.core.TimeFormatting
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.encoding.QualityMapper
import io.github.barybht.unreel.encoding.QualityPreset
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme
import kotlin.math.roundToInt

/**
 * Format selector (PNG / JPEG / WebP) with quality presets and fine-tuning slider.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FormatAndQualitySelector(
    format: ImageFormat,
    quality: Int,
    onFormatSelected: (ImageFormat) -> Unit,
    onQualityChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
    sectionTitle: String? = null,
) {
    val clampedQuality = QualityMapper.clampQuality(quality)
    val activePreset = QualityMapper.presetFor(format, clampedQuality)
    val formattedQuality = TimeFormatting.formatNumber(clampedQuality)
    val statusBadgeText = if (!format.usesQuality || QualityMapper.isLossless(format, clampedQuality)) {
        stringResource(R.string.quality_lossless)
    } else if (activePreset == QualityPreset.CUSTOM) {
        stringResource(R.string.quality_badge_custom, formattedQuality)
    } else {
        stringResource(R.string.quality_badge_value, formattedQuality)
    }

    val formats = ImageFormat.entries
    val presetChoices = listOf(
        QualityPreset.SMALL,
        QualityPreset.BALANCED,
        QualityPreset.HIGH,
        QualityPreset.MAX,
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        if (sectionTitle != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = sectionTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FormatStatusPill(text = statusBadgeText)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            formats.forEachIndexed { index, candidate ->
                val shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    formats.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }
                ToggleButton(
                    checked = candidate == format,
                    onCheckedChange = { checked ->
                        if (checked) onFormatSelected(candidate)
                    },
                    shapes = shapes,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { role = Role.RadioButton },
                ) {
                    Text(
                        text = stringResource(formatLabelRes(candidate)),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (format.usesQuality) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                presetChoices.forEachIndexed { index, preset ->
                    val shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        presetChoices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = activePreset == preset,
                        onCheckedChange = { checked ->
                            if (checked) {
                                onQualityChanged(QualityMapper.qualityFor(format, preset))
                            }
                        },
                        shapes = shapes,
                        contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = Spacing.xs),
                        modifier = Modifier
                            .weight(1f)
                            .semantics { role = Role.RadioButton },
                    ) {
                        Text(
                            text = stringResource(presetLabelRes(preset)),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            val sliderValueText = if (QualityMapper.isLossless(format, clampedQuality)) {
                stringResource(R.string.quality_value_lossless, formattedQuality)
            } else {
                formattedQuality
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.quality_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = sliderValueText,
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            val sliderState = rememberSliderState(
                value = clampedQuality.toFloat(),
                trackRange = QualityMapper.MIN_QUALITY.toFloat()..QualityMapper.MAX_QUALITY.toFloat(),
            )
            LaunchedEffect(clampedQuality) {
                if (sliderState.value.roundToInt() != clampedQuality) {
                    sliderState.value = clampedQuality.toFloat()
                }
            }
            Slider(
                state = sliderState,
                onValueChange = { raw ->
                    sliderState.value = raw
                    onQualityChanged(raw.roundToInt())
                },
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (sectionTitle == null) {
            FormatStatusPill(text = statusBadgeText)
        }
    }
}

@Composable
private fun FormatStatusPill(text: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs),
        )
    }
}

fun formatLabelRes(format: ImageFormat): Int = when (format) {
    ImageFormat.PNG -> R.string.format_png
    ImageFormat.JPEG -> R.string.format_jpeg
    ImageFormat.WEBP -> R.string.format_webp
}

private fun presetLabelRes(preset: QualityPreset): Int = when (preset) {
    QualityPreset.SMALL -> R.string.quality_preset_small
    QualityPreset.BALANCED -> R.string.quality_preset_balanced
    QualityPreset.HIGH -> R.string.quality_preset_high
    QualityPreset.MAX -> R.string.quality_preset_max
    QualityPreset.CUSTOM -> R.string.quality_preset_custom
}

@UnreelPreviews
@Composable
private fun QualitySelectorWebpPreview() {
    UnreelTheme(dynamicColor = false) {
        Surface {
            FormatAndQualitySelector(
                format = ImageFormat.WEBP,
                quality = 100,
                onFormatSelected = {},
                onQualityChanged = {},
                sectionTitle = stringResource(R.string.setup_section_format),
                modifier = Modifier.padding(Spacing.md),
            )
        }
    }
}

@UnreelPreviews
@Composable
private fun QualitySelectorPngPreview() {
    UnreelTheme(dynamicColor = false) {
        Surface {
            FormatAndQualitySelector(
                format = ImageFormat.PNG,
                quality = 100,
                onFormatSelected = {},
                onQualityChanged = {},
                sectionTitle = stringResource(R.string.setup_section_format),
                modifier = Modifier.padding(Spacing.md),
            )
        }
    }
}
