// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Fallback palette generated from the warm film-orange seed (#FF6B35) for Android 10–11
// and when dynamic color is unavailable.
val UnreelDarkColorScheme = darkColorScheme(
    primary = Color(0xFFFFB59B),
    onPrimary = Color(0xFF5A1C03),
    primaryContainer = Color(0xFF7D2E0E),
    onPrimaryContainer = Color(0xFFFFDBCF),
    secondary = Color(0xFFE7BDB0),
    onSecondary = Color(0xFF442A21),
    secondaryContainer = Color(0xFF5D4036),
    onSecondaryContainer = Color(0xFFFFDBCF),
    tertiary = Color(0xFFD5C78E),
    onTertiary = Color(0xFF393006),
    tertiaryContainer = Color(0xFF51461A),
    onTertiaryContainer = Color(0xFFF2E3A8),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF1A110E),
    onBackground = Color(0xFFF1DFD9),
    surface = Color(0xFF1A110E),
    onSurface = Color(0xFFF1DFD9),
    surfaceVariant = Color(0xFF53433E),
    onSurfaceVariant = Color(0xFFD8C2BA),
    outline = Color(0xFFA08D86),
    outlineVariant = Color(0xFF53433E),
    scrim = Color(0xFF000000),
    inverseSurface = Color(0xFFF1DFD9),
    inverseOnSurface = Color(0xFF392E2B),
    inversePrimary = Color(0xFFA83910),
    surfaceDim = Color(0xFF1A110E),
    surfaceBright = Color(0xFF423733),
    surfaceContainerLowest = Color(0xFF140C09),
    surfaceContainerLow = Color(0xFF231916),
    surfaceContainer = Color(0xFF2A201D),
    surfaceContainerHigh = Color(0xFF342A26),
    surfaceContainerHighest = Color(0xFF3F3430),
)

val UnreelLightColorScheme = lightColorScheme(
    primary = Color(0xFFA83910),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDBCF),
    onPrimaryContainer = Color(0xFF380D00),
    secondary = Color(0xFF77574D),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDBCF),
    onSecondaryContainer = Color(0xFF2C160E),
    tertiary = Color(0xFF6A5E2F),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF2E3A8),
    onTertiaryContainer = Color(0xFF221B00),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFFF8F6),
    onBackground = Color(0xFF231916),
    surface = Color(0xFFFFF8F6),
    onSurface = Color(0xFF231916),
    surfaceVariant = Color(0xFFF5DED6),
    onSurfaceVariant = Color(0xFF53433E),
    outline = Color(0xFF85736D),
    outlineVariant = Color(0xFFD8C2BA),
    scrim = Color(0xFF000000),
    inverseSurface = Color(0xFF392E2B),
    inverseOnSurface = Color(0xFFFFEDE8),
    inversePrimary = Color(0xFFFFB59B),
    surfaceDim = Color(0xFFE8D6D1),
    surfaceBright = Color(0xFFFFF8F6),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFF1EC),
    surfaceContainer = Color(0xFFFCEAE4),
    surfaceContainerHigh = Color(0xFFF7E4DF),
    surfaceContainerHighest = Color(0xFFF1DFD9),
)

/**
 * Theme-independent tokens strictly for overlays drawn on top of arbitrary video pixels
 * (badges, thumbnail scrims, inspection backdrop) where legibility cannot depend on light/dark theme.
 */
object MediaOverlayTokens {
    val viewerStage = Color(0xFF0E0E11)
    val badgeScrim = Color.Black.copy(alpha = 0.72f)
    val pillScrim = Color.Black.copy(alpha = 0.80f)
    val pillBorder = Color.White.copy(alpha = 0.18f)
    val ink = Color.White
    val mutedInk = Color.White.copy(alpha = 0.82f)
    val thumbScrimMid = Color.Black.copy(alpha = 0.42f)
    val thumbScrimBottom = Color.Black.copy(alpha = 0.82f)
    val unselectedCheckBg = Color.Black.copy(alpha = 0.58f)
    val unselectedCheckBorder = Color.White.copy(alpha = 0.72f)
    val dotHalo = Color.Black.copy(alpha = 0.65f)
}
