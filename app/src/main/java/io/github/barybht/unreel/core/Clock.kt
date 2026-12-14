// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.core

interface Clock {
    fun elapsedRealtimeMs(): Long
}

class SystemClock : Clock {
    override fun elapsedRealtimeMs(): Long = System.nanoTime() / NANOS_PER_MILLI

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
