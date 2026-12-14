// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.core

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/**
 * UI-layer-agnostic text abstraction so ViewModels and engine layers never depend on Android Context
 * or raw localized strings.
 */
sealed interface UiText {
    data class Res(@param:StringRes val id: Int, val args: List<Any> = emptyList()) : UiText

    data class Plural(@param:PluralsRes val id: Int, val count: Int, val args: List<Any> = emptyList()) : UiText
}
