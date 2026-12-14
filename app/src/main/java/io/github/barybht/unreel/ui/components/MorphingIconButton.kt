// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonShapes
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import io.github.barybht.unreel.R
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme

/**
 * Tonal icon button that morphs from circular to rounded-square on press,
 * used for Frame Viewer ±1 frame stepping controls.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MorphingIconButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    FilledTonalIconButton(
        onClick = onClick,
        shapes = IconButtonShapes(
            shape = CircleShape,
            pressedShape = RoundedCornerShape(Spacing.sm),
        ),
        enabled = enabled,
        modifier = modifier.size(Spacing.minTouchTarget),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
        )
    }
}

@UnreelPreviews
@Composable
private fun MorphingIconButtonPreview() {
    UnreelTheme(dynamicColor = false) {
        Surface {
            MorphingIconButton(
                iconRes = R.drawable.ic_chevron_right,
                contentDescription = stringResource(R.string.cd_next_frame),
                onClick = {},
            )
        }
    }
}
