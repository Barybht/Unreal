// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.toPath
import io.github.barybht.unreel.R
import io.github.barybht.unreel.ui.theme.LocalReducedMotion
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme

/**
 * Primary hero button shaped as [MaterialShapes.Cookie9Sided] that morphs toward
 * [MaterialShapes.Sunny] while pressed.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HeroCookieButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val reducedMotion = LocalReducedMotion.current

    val morph = remember {
        Morph(start = MaterialShapes.Cookie9Sided, end = MaterialShapes.Sunny)
    }

    val morphProgressState = animateFloatAsState(
        targetValue = if (isPressed && !reducedMotion) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "HeroCookieMorph",
    )

    val pressScaleState = animateFloatAsState(
        targetValue = if (isPressed && !reducedMotion) PRESSED_SCALE else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "HeroCookieScale",
    )

    val shape = remember(morph) {
        MorphPolygonShape(morph = morph, progressProvider = { morphProgressState.value })
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        interactionSource = interactionSource,
        modifier = modifier
            .size(Spacing.heroButtonSize)
            .graphicsLayer {
                val scale = pressScaleState.value
                scaleX = scale
                scaleY = scale
            }
            .semantics { role = Role.Button },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.xs, Alignment.CenterVertically),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_video_library),
                contentDescription = null,
                modifier = Modifier.size(Spacing.xl),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.titleMediumEmphasized,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private class MorphPolygonShape(private val morph: Morph, private val progressProvider: () -> Float) : Shape {
    private val matrix = Matrix()
    private val pathA = Path()
    private val pathB = Path()
    private var useA = true

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val target = if (useA) pathA else pathB
        useA = !useA
        target.rewind()
        morph.toPath(progress = progressProvider(), path = target.asAndroidPath())
        matrix.reset()
        matrix.scale(size.width, size.height)
        target.transform(matrix)
        return Outline.Generic(target)
    }
}

private const val PRESSED_SCALE = 0.94f

@UnreelPreviews
@Composable
private fun HeroCookieButtonPreview() {
    UnreelTheme(dynamicColor = false) {
        Box(contentAlignment = Alignment.Center) {
            HeroCookieButton(
                label = stringResource(R.string.home_action_choose_video),
                onClick = {},
            )
        }
    }
}
