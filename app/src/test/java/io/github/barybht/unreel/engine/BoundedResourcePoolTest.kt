// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedResourcePoolTest {
    private class FakeBuffer(val id: Int, var recycled: Boolean = false)

    @Test
    fun acquireAndRelease_reusesBuffersUpToCapacityAndRecyclesOverflow() {
        var nextId = 0
        val pool = BoundedResourcePool(
            maxSize = 2,
            allocator = { FakeBuffer(nextId++) },
            isUsable = { !it.recycled },
            recycler = { it.recycled = true },
        )

        val b0 = pool.acquire()
        val b1 = pool.acquire()
        val b2 = pool.acquire()
        assertEquals(3, nextId)

        pool.release(b0)
        pool.release(b1)
        pool.release(b2) // overflow -> recycled immediately
        assertTrue(b2.recycled)
        assertEquals(false, b0.recycled)
        assertEquals(false, b1.recycled)

        val reused = pool.acquire()
        assertSame(b0, reused)
        assertEquals(3, nextId)

        pool.release(reused)
        pool.close()
        assertTrue(b0.recycled)
        assertTrue(b1.recycled)
    }

    @Test
    fun releaseAfterClose_immediatelyRecyclesInFlightBuffer() {
        var nextId = 0
        val pool = BoundedResourcePool(
            maxSize = 2,
            allocator = { FakeBuffer(nextId++) },
            isUsable = { !it.recycled },
            recycler = { it.recycled = true },
        )

        val inFlight = pool.acquire()
        pool.close()
        assertEquals(false, inFlight.recycled)

        pool.release(inFlight)
        assertTrue(inFlight.recycled)
    }
}
