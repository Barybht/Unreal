// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.settings

import io.github.barybht.unreel.encoding.ImageFormat
import kotlinx.coroutines.flow.StateFlow

enum class FilenamePattern {
    INDEX,
    TIMESTAMP,
}

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

data class UserSettings(
    val defaultFormat: ImageFormat = ImageFormat.PNG,
    val qualityByFormat: Map<ImageFormat, Int> = mapOf(
        ImageFormat.PNG to 100,
        ImageFormat.JPEG to 85,
        ImageFormat.WEBP to 80,
    ),
    val filenamePattern: FilenamePattern = FilenamePattern.INDEX,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
) {
    fun qualityFor(format: ImageFormat): Int =
        qualityByFormat[format] ?: io.github.barybht.unreel.encoding.QualityMapper.defaultQualityFor(format)
}

/**
 * Preference storage abstraction so ViewModels and tests remain independent of Android SharedPreferences.
 */
interface Prefs {
    val settings: StateFlow<UserSettings>

    fun setDefaultFormat(format: ImageFormat)

    fun setQualityFor(format: ImageFormat, quality: Int)

    fun setFilenamePattern(pattern: FilenamePattern)

    fun setThemeMode(mode: ThemeMode)
}
