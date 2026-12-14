// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.github.barybht.unreel.R
import io.github.barybht.unreel.core.TimeFormatting
import io.github.barybht.unreel.engine.ExtractMode
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme

private enum class ModeSlot {
    ALL,
    EVERY_N_FRAMES,
    EVERY_N_SECONDS,
    FIXED_COUNT,
}

/**
 * Connected Material 3 Expressive button group for selecting [ExtractMode] plus accessible
 * parameter controls for modes that take a numeric argument.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModePicker(mode: ExtractMode, onModeChanged: (ExtractMode) -> Unit, modifier: Modifier = Modifier) {
    val activeSlot = when (mode) {
        ExtractMode.AllFrames -> ModeSlot.ALL
        is ExtractMode.EveryNthFrame -> ModeSlot.EVERY_N_FRAMES
        is ExtractMode.EveryNSeconds -> ModeSlot.EVERY_N_SECONDS
        is ExtractMode.FixedCount -> ModeSlot.FIXED_COUNT
    }
    val slots = ModeSlot.entries

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            slots.forEachIndexed { index, slot ->
                val shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    slots.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }
                val labelRes = when (slot) {
                    ModeSlot.ALL -> R.string.mode_all_frames
                    ModeSlot.EVERY_N_FRAMES -> R.string.mode_every_n_frames
                    ModeSlot.EVERY_N_SECONDS -> R.string.mode_every_n_seconds
                    ModeSlot.FIXED_COUNT -> R.string.mode_fixed_count
                }
                ToggleButton(
                    checked = activeSlot == slot,
                    onCheckedChange = { checked ->
                        if (checked) {
                            onModeChanged(defaultModeFor(slot, mode))
                        }
                    },
                    shapes = shapes,
                    contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = Spacing.xs),
                    modifier = Modifier
                        .weight(1f)
                        .semantics { role = Role.RadioButton },
                ) {
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        when (mode) {
            ExtractMode.AllFrames -> Unit

            is ExtractMode.EveryNthFrame -> {
                NumericStepperRow(
                    label = stringResource(
                        R.string.mode_param_every_n_frames,
                        TimeFormatting.formatNumber(mode.n),
                    ),
                    canDecrement = mode.n > MIN_FRAME_STEP,
                    canIncrement = mode.n < MAX_FRAME_STEP,
                    onDecrement = {
                        onModeChanged(ExtractMode.EveryNthFrame((mode.n - 1).coerceAtLeast(MIN_FRAME_STEP)))
                    },
                    onIncrement = {
                        onModeChanged(ExtractMode.EveryNthFrame((mode.n + 1).coerceAtMost(MAX_FRAME_STEP)))
                    },
                )
            }

            is ExtractMode.EveryNSeconds -> {
                NumericStepperRow(
                    label = stringResource(
                        R.string.mode_param_every_n_seconds,
                        TimeFormatting.formatDecimal(mode.seconds.toDouble()),
                    ),
                    canDecrement = mode.seconds > MIN_SECONDS,
                    canIncrement = mode.seconds < MAX_SECONDS,
                    onDecrement = {
                        val next = (mode.seconds - SECONDS_STEP).coerceAtLeast(MIN_SECONDS)
                        onModeChanged(ExtractMode.EveryNSeconds(roundTenths(next)))
                    },
                    onIncrement = {
                        val next = (mode.seconds + SECONDS_STEP).coerceAtMost(MAX_SECONDS)
                        onModeChanged(ExtractMode.EveryNSeconds(roundTenths(next)))
                    },
                )
            }

            is ExtractMode.FixedCount -> {
                NumericStepperRow(
                    label = stringResource(
                        R.string.mode_param_fixed_count,
                        TimeFormatting.formatNumber(mode.count),
                    ),
                    canDecrement = mode.count > MIN_FIXED_COUNT,
                    canIncrement = mode.count < MAX_FIXED_COUNT,
                    onDecrement = {
                        val step = fixedStep(mode.count, decreasing = true)
                        onModeChanged(ExtractMode.FixedCount((mode.count - step).coerceAtLeast(MIN_FIXED_COUNT)))
                    },
                    onIncrement = {
                        val step = fixedStep(mode.count, decreasing = false)
                        onModeChanged(ExtractMode.FixedCount((mode.count + step).coerceAtMost(MAX_FIXED_COUNT)))
                    },
                )
            }
        }
    }
}

@Composable
private fun NumericStepperRow(
    label: String,
    canDecrement: Boolean,
    canIncrement: Boolean,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        FilledTonalIconButton(
            onClick = onDecrement,
            enabled = canDecrement,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_remove),
                contentDescription = stringResource(R.string.cd_decrease_value),
            )
        }
        FilledTonalIconButton(
            onClick = onIncrement,
            enabled = canIncrement,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_add),
                contentDescription = stringResource(R.string.cd_increase_value),
            )
        }
    }
}

private fun defaultModeFor(slot: ModeSlot, current: ExtractMode): ExtractMode = when (slot) {
    ModeSlot.ALL -> ExtractMode.AllFrames

    ModeSlot.EVERY_N_FRAMES ->
        (current as? ExtractMode.EveryNthFrame) ?: ExtractMode.EveryNthFrame()

    ModeSlot.EVERY_N_SECONDS ->
        (current as? ExtractMode.EveryNSeconds) ?: ExtractMode.EveryNSeconds()

    ModeSlot.FIXED_COUNT ->
        (current as? ExtractMode.FixedCount) ?: ExtractMode.FixedCount()
}

private fun roundTenths(value: Float): Float = (kotlin.math.round(value * TENTHS) / TENTHS)

private fun fixedStep(current: Int, decreasing: Boolean): Int {
    val threshold = if (decreasing) STEP_UP_THRESHOLD + 1 else STEP_UP_THRESHOLD
    return when {
        current >= BIG_STEP_THRESHOLD -> BIG_FIXED_STEP
        current >= threshold -> MEDIUM_FIXED_STEP
        else -> 1
    }
}

private const val MIN_FRAME_STEP = 2
private const val MAX_FRAME_STEP = 120
private const val MIN_SECONDS = 0.5f
private const val MAX_SECONDS = 60.0f
private const val SECONDS_STEP = 0.5f
private const val TENTHS = 10f
private const val MIN_FIXED_COUNT = 1
private const val MAX_FIXED_COUNT = 500
private const val STEP_UP_THRESHOLD = 20
private const val BIG_STEP_THRESHOLD = 100
private const val MEDIUM_FIXED_STEP = 5
private const val BIG_FIXED_STEP = 25

@UnreelPreviews
@Composable
private fun ModePickerPreview() {
    UnreelTheme(dynamicColor = false) {
        Surface {
            ModePicker(
                mode = ExtractMode.EveryNSeconds(1.5f),
                onModeChanged = {},
                modifier = Modifier.padding(Spacing.md),
            )
        }
    }
}
