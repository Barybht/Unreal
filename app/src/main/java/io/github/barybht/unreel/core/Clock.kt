// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.core

interface Clock {
    fun elapsedRealtimeMs(): Long

    fun currentTimeMillis(): Long = System.currentTimeMillis()
}

class SystemClock : Clock {
    override fun elapsedRealtimeMs(): Long = System.nanoTime() / NANOS_PER_MILLI

    override fun currentTimeMillis(): Long = System.currentTimeMillis()

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
