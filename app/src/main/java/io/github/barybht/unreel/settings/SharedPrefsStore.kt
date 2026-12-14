// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.encoding.QualityMapper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SharedPrefsStore(context: Context) : Prefs {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val mutableSettings = MutableStateFlow(readSettings())
    override val settings: StateFlow<UserSettings> = mutableSettings.asStateFlow()

    override fun setDefaultFormat(format: ImageFormat) {
        prefs.edit { putString(KEY_DEFAULT_FORMAT, format.name) }
        mutableSettings.value = mutableSettings.value.copy(defaultFormat = format)
    }

    override fun setQualityFor(format: ImageFormat, quality: Int) {
        val clamped = QualityMapper.clampQuality(quality)
        prefs.edit { putInt(qualityKey(format), clamped) }
        val updatedMap = mutableSettings.value.qualityByFormat + (format to clamped)
        mutableSettings.value = mutableSettings.value.copy(qualityByFormat = updatedMap)
    }

    override fun setFilenamePattern(pattern: FilenamePattern) {
        prefs.edit { putString(KEY_FILENAME_PATTERN, pattern.name) }
        mutableSettings.value = mutableSettings.value.copy(filenamePattern = pattern)
    }

    override fun setThemeMode(mode: ThemeMode) {
        prefs.edit { putString(KEY_THEME_MODE, mode.name) }
        mutableSettings.value = mutableSettings.value.copy(themeMode = mode)
    }

    private fun readSettings(): UserSettings {
        val formatName = prefs.getString(KEY_DEFAULT_FORMAT, ImageFormat.PNG.name)
        val defaultFormat = ImageFormat.entries.firstOrNull { it.name == formatName } ?: ImageFormat.PNG

        val patternName = prefs.getString(KEY_FILENAME_PATTERN, FilenamePattern.INDEX.name)
        val filenamePattern = FilenamePattern.entries.firstOrNull { it.name == patternName } ?: FilenamePattern.INDEX

        val themeName = prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name)
        val themeMode = ThemeMode.entries.firstOrNull { it.name == themeName } ?: ThemeMode.SYSTEM

        val qualities = ImageFormat.entries.associateWith { format ->
            val fallback = QualityMapper.defaultQualityFor(format)
            QualityMapper.clampQuality(prefs.getInt(qualityKey(format), fallback))
        }

        return UserSettings(
            defaultFormat = defaultFormat,
            qualityByFormat = qualities,
            filenamePattern = filenamePattern,
            themeMode = themeMode,
        )
    }

    private fun qualityKey(format: ImageFormat): String = "quality_${format.name.lowercase()}"

    private companion object {
        const val PREFS_NAME = "unreel_prefs"
        const val KEY_DEFAULT_FORMAT = "default_format"
        const val KEY_FILENAME_PATTERN = "filename_pattern"
        const val KEY_THEME_MODE = "theme_mode"
    }
}
