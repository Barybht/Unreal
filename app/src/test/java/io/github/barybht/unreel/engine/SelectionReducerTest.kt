// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionReducerTest {
    @Test
    fun toggle_addsAndRemovesIndex() {
        assertEquals(setOf(2), SelectionReducer.toggle(emptySet(), 2))
        assertEquals(emptySet<Int>(), SelectionReducer.toggle(setOf(2), 2))
    }

    @Test
    fun selectAll_invert_andEveryNth() {
        assertEquals(setOf(0, 1, 2, 3, 4), SelectionReducer.selectAll(5))
        assertEquals(setOf(1, 3, 4), SelectionReducer.invert(setOf(0, 2), 5))
        assertEquals(setOf(0, 2, 4), SelectionReducer.selectEveryNth(5, 2))
    }

    @Test
    fun applyRange_handlesForwardBackwardAndDeselectDrags() {
        val forward = SelectionReducer.applyRange(
            baseSelection = setOf(0),
            anchorIndex = 2,
            currentIndex = 4,
            totalCount = 6,
            adding = true,
        )
        assertEquals(setOf(0, 2, 3, 4), forward)

        val backward = SelectionReducer.applyRange(
            baseSelection = emptySet(),
            anchorIndex = 4,
            currentIndex = 1,
            totalCount = 6,
            adding = true,
        )
        assertEquals(setOf(1, 2, 3, 4), backward)

        val deselect = SelectionReducer.applyRange(
            baseSelection = setOf(0, 1, 2, 3, 4),
            anchorIndex = 3,
            currentIndex = 1,
            totalCount = 6,
            adding = false,
        )
        assertEquals(setOf(0, 4), deselect)
    }
}
