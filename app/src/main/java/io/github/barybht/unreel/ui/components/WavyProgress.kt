// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.barybht.unreel.ui.theme.LocalReducedMotion
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme

/**
 * Thin Unreel wrapper isolating Material 3 Expressive's morphing [LoadingIndicator]
 * shown while preparing a video decoder before the total frame count is known.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UnreelLoadingIndicator(modifier: Modifier = Modifier) {
    LoadingIndicator(
        modifier = modifier,
        color = MaterialTheme.colorScheme.primary,
    )
}

/**
 * Thin Unreel wrapper isolating Material 3 Expressive's determinate [LinearWavyProgressIndicator].
 * Flattens wave amplitude smoothly when paused/cancelled or when reduced motion is enabled.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UnreelWavyProgress(progress: () -> Float, modifier: Modifier = Modifier, isFlat: Boolean = false) {
    val reducedMotion = LocalReducedMotion.current
    val flatten = isFlat || reducedMotion
    LinearWavyProgressIndicator(
        progress = { progress().coerceIn(0f, 1f) },
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        amplitude = { currentProgress ->
            if (flatten) {
                0f
            } else {
                WavyProgressIndicatorDefaults.indicatorAmplitude(currentProgress)
            }
        },
    )
}

@UnreelPreviews
@Composable
private fun WavyProgressPreview() {
    UnreelTheme(dynamicColor = false) {
        Surface {
            Column(
                modifier = Modifier.padding(Spacing.md),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                UnreelLoadingIndicator()
                UnreelWavyProgress(progress = { 0.42f }, isFlat = false)
                UnreelWavyProgress(progress = { 0.42f }, isFlat = true)
            }
        }
    }
}
