// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.theme

import android.content.Context
import android.content.res.Configuration
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import io.github.barybht.unreel.core.UiText

@Composable
fun UiText.asString(): String = when (this) {
    is UiText.Res -> stringResource(id, *args.toTypedArray())
    is UiText.Plural -> pluralStringResource(id, count, *args.toTypedArray())
}

fun Context.formatShortFileSizeCompat(bytes: Long): String =
    Formatter.formatShortFileSize(this, bytes.coerceAtLeast(0L))

/**
 * Multi-preview covering Light, Dark, Large Font (1.5x), and RTL layout direction.
 */
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Preview(name = "Light", uiMode = Configuration.UI_MODE_NIGHT_NO, showBackground = true)
@Preview(name = "Large Font", uiMode = Configuration.UI_MODE_NIGHT_YES, fontScale = 1.5f, showBackground = true)
@Preview(name = "RTL", uiMode = Configuration.UI_MODE_NIGHT_YES, locale = "ar", showBackground = true)
annotation class UnreelPreviews
