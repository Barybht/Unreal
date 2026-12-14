// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import kotlin.math.max
import kotlin.math.min

/**
 * Pure selection operations backing the Results grid (tap toggle, drag-range, select all, invert, every Nth).
 */
object SelectionReducer {
    fun toggle(selection: Set<Int>, index: Int): Set<Int> =
        if (index in selection) selection - index else selection + index

    fun selectAll(totalCount: Int): Set<Int> = if (totalCount <= 0) emptySet() else (0 until totalCount).toSet()

    fun clear(): Set<Int> = emptySet()

    fun invert(selection: Set<Int>, totalCount: Int): Set<Int> {
        if (totalCount <= 0) return emptySet()
        return buildSet(totalCount) {
            for (i in 0 until totalCount) {
                if (i !in selection) add(i)
            }
        }
    }

    fun selectEveryNth(totalCount: Int, n: Int): Set<Int> {
        if (totalCount <= 0) return emptySet()
        val safeStep = n.coerceAtLeast(1)
        return buildSet {
            var i = 0
            while (i < totalCount) {
                add(i)
                i += safeStep
            }
        }
    }

    /**
     * Applies a drag-range selection between [anchorIndex] and [currentIndex] relative to [baseSelection].
     */
    fun applyRange(
        baseSelection: Set<Int>,
        anchorIndex: Int,
        currentIndex: Int,
        totalCount: Int,
        adding: Boolean,
    ): Set<Int> {
        if (totalCount <= 0) return baseSelection
        val clampedAnchor = anchorIndex.coerceIn(0, totalCount - 1)
        val clampedCurrent = currentIndex.coerceIn(0, totalCount - 1)
        val range = min(clampedAnchor, clampedCurrent)..max(clampedAnchor, clampedCurrent)
        return if (adding) baseSelection + range else baseSelection - range.toSet()
    }
}
