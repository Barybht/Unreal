// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import io.github.barybht.unreel.ui.theme.Spacing

/**
 * Decorative bottom-sheet drag pill without Material 3's clickable/tooltip wrapper,
 * preventing the "Drag handle" tooltip and rectangular focus highlight when sheets open.
 */
@Composable
fun SheetDragHandlePill(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = Spacing.sm, bottom = Spacing.xs),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = DRAG_HANDLE_WIDTH, height = DRAG_HANDLE_HEIGHT)
                .background(
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DRAG_HANDLE_ALPHA),
                    shape = CircleShape,
                ),
        )
    }
}

/**
 * Prevents inner scrollable sheet content from forwarding leftover drag deltas into
 * ModalBottomSheet's nested-scroll connection, which otherwise oscillates the sheet position
 * while dragging downward. Swiping the non-scrolling header/handle still dismisses normally.
 */
object BlockSheetNestedScrollConnection : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = available

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = available
}

private val DRAG_HANDLE_WIDTH = 32.dp
private val DRAG_HANDLE_HEIGHT = 4.dp
private const val DRAG_HANDLE_ALPHA = 0.4f
