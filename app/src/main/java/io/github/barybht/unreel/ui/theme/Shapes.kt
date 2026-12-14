// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

// Material 3 1.5.0 baseline shape scale so nested tiles (large = 16dp) sit concentrically
// inside primary cards (extraLarge = 28dp).
val UnreelShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)
