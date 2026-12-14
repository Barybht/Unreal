// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe bounded object pool with deterministic cleanup on [close].
 * Used for reusing `ARGB_8888` [Bitmap] instances across frames in sequential decoding without
 * leaking buffers across concurrent worker releases and cancellation.
 */
internal class BoundedResourcePool<T : Any>(
    maxSize: Int,
    private val allocator: () -> T,
    private val isUsable: (T) -> Boolean,
    private val recycler: (T) -> Unit,
) : AutoCloseable {
    private val queue = ArrayBlockingQueue<T>(maxSize.coerceAtLeast(1))
    private val closed = AtomicBoolean(false)

    fun acquire(): T {
        if (!closed.get()) {
            var candidate = queue.poll()
            while (candidate != null) {
                if (isUsable(candidate)) return candidate
                candidate = queue.poll()
            }
        }
        return allocator()
    }

    fun release(item: T) {
        if (closed.get() || !isUsable(item)) {
            recycler(item)
            return
        }
        if (!queue.offer(item)) {
            recycler(item)
            return
        }
        // Guard against a race where close() drained the queue right before offer() completed.
        if (closed.get() && queue.remove(item)) {
            recycler(item)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        var item = queue.poll()
        while (item != null) {
            recycler(item)
            item = queue.poll()
        }
    }
}

/**
 * Factory creating a bounded `ARGB_8888` [Bitmap] pool for a fixed output resolution.
 */
internal object BitmapPoolFactory {
    fun create(width: Int, height: Int, maxSize: Int): BoundedResourcePool<Bitmap> = BoundedResourcePool(
        maxSize = maxSize,
        allocator = {
            try {
                createBitmap(width, height)
            } catch (e: OutOfMemoryError) {
                throw OutOfMemoryExtractionException(e)
            }
        },
        isUsable = { !it.isRecycled && it.width == width && it.height == height },
        recycler = { bitmap ->
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        },
    )
}
