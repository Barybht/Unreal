// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.theme

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontWeight

/**
 * Unreel Expressive typography scale: emphasized weights for hero headlines, big frame counts,
 * and timestamps; standard calm styles for body copy.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
val UnreelTypography: Typography = run {
    val base = Typography()
    Typography(
        displayLarge = base.displayLarge,
        displayMedium = base.displayMedium,
        displaySmall = base.displaySmall,
        headlineLarge = base.headlineLarge,
        headlineMedium = base.headlineMedium,
        headlineSmall = base.headlineSmall,
        titleLarge = base.titleLarge,
        titleMedium = base.titleMedium,
        titleSmall = base.titleSmall,
        bodyLarge = base.bodyLarge,
        bodyMedium = base.bodyMedium,
        bodySmall = base.bodySmall,
        labelLarge = base.labelLarge,
        labelMedium = base.labelMedium,
        labelSmall = base.labelSmall,
        displayLargeEmphasized = base.displayLargeEmphasized.copy(fontWeight = FontWeight.ExtraBold),
        displayMediumEmphasized = base.displayMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        displaySmallEmphasized = base.displaySmallEmphasized.copy(fontWeight = FontWeight.Bold),
        headlineLargeEmphasized = base.headlineLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        headlineMediumEmphasized = base.headlineMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        headlineSmallEmphasized = base.headlineSmallEmphasized.copy(fontWeight = FontWeight.SemiBold),
        titleLargeEmphasized = base.titleLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        titleMediumEmphasized = base.titleMediumEmphasized.copy(fontWeight = FontWeight.SemiBold),
        titleSmallEmphasized = base.titleSmallEmphasized.copy(fontWeight = FontWeight.SemiBold),
        bodyLargeEmphasized = base.bodyLargeEmphasized,
        bodyMediumEmphasized = base.bodyMediumEmphasized,
        bodySmallEmphasized = base.bodySmallEmphasized,
        labelLargeEmphasized = base.labelLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        labelMediumEmphasized = base.labelMediumEmphasized.copy(fontWeight = FontWeight.SemiBold),
        labelSmallEmphasized = base.labelSmallEmphasized.copy(fontWeight = FontWeight.SemiBold),
    )
}
