// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import io.github.barybht.unreel.storage.FrameSaveSession
import io.github.barybht.unreel.storage.StreamWriteResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

class ExtractionPipelineIoTest {
    @Test
    fun concurrentSession_streamsInParallelWithoutMutexAndRecyclesBeforePublish() = runBlocking {
        val inFlight = AtomicInteger(0)
        val peakInFlight = AtomicInteger(0)
        val firstEntered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val recyclesBeforePublish = AtomicInteger(0)
        val totalRecycles = AtomicInteger(0)
        val writeSemaphore = Semaphore(permits = 3)
        val mutex = Mutex()

        val concurrentSession = object : FrameSaveSession {
            override val destinationDisplayName: String = "Pictures/Unreel/test"
            override val supportsConcurrentWrites: Boolean = true

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String =
                error("Concurrent session should use writeFrameStream")

            override suspend fun writeFrameStream(
                filename: String,
                encodeTo: (OutputStream) -> Boolean,
            ): StreamWriteResult = writeSemaphore.withPermit {
                val active = inFlight.incrementAndGet()
                peakInFlight.accumulateAndGet(active, ::maxOf)
                if (active == 1) firstEntered.complete(Unit)
                if (active >= 2) secondEntered.complete(Unit)
                try {
                    val out = ByteArrayOutputStream()
                    val ok = encodeTo(out)
                    // Simulate MediaStore IS_PENDING=0 publish latency after encoding completes.
                    secondEntered.await()
                    delay(10)
                    if (totalRecycles.get() > 0) {
                        recyclesBeforePublish.incrementAndGet()
                    }
                    StreamWriteResult(
                        encoded = ok,
                        savedUri = "content://media/$filename",
                        bytesWritten = out.size().toLong(),
                        encodeNs = 1_000L,
                        waitNs = 500L,
                        writeNs = 2_000L,
                    )
                } finally {
                    inFlight.decrementAndGet()
                }
            }

            override suspend fun finish(): List<String> = emptyList()

            override suspend fun abort() = Unit
        }

        val results = List(6) { idx ->
            async(Dispatchers.Default) {
                val frameRecycled = AtomicInteger(0)
                val res = dispatchFrameExportWrite(
                    filename = "frame_$idx.png",
                    session = concurrentSession,
                    saverMutex = mutex,
                    ioDispatcher = Dispatchers.IO,
                    encodeTo = { out ->
                        out.write(byteArrayOf(1, 2, 3, idx.toByte()))
                        true
                    },
                    onRecycleFrame = {
                        frameRecycled.incrementAndGet()
                        totalRecycles.incrementAndGet()
                    },
                )
                assertEquals(1, frameRecycled.get())
                res
            }
        }.awaitAll()

        assertEquals(6, results.size)
        assertTrue("Expected concurrent writes (>1), got ${peakInFlight.get()}", peakInFlight.get() >= 2)
        assertTrue("Expected semaphore cap <= 3, got ${peakInFlight.get()}", peakInFlight.get() <= 3)
        assertEquals(6, totalRecycles.get())
        assertTrue("Frame should be recycled before MediaStore publish finishes", recyclesBeforePublish.get() > 0)
        assertEquals(4L, results[0].bytesWritten)
    }

    @Test
    fun concurrentSession_failureBeforeEncodeStillRecyclesExactlyOnce() = runTest {
        val recycleCount = AtomicInteger(0)
        val failingSession = object : FrameSaveSession {
            override val destinationDisplayName: String = "Pictures/Unreel/test"
            override val supportsConcurrentWrites: Boolean = true

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String? = null

            override suspend fun writeFrameStream(
                filename: String,
                encodeTo: (OutputStream) -> Boolean,
            ): StreamWriteResult = throw IOException("MediaStore insert failed")

            override suspend fun finish(): List<String> = emptyList()

            override suspend fun abort() = Unit
        }

        var caught: Throwable? = null
        try {
            dispatchFrameExportWrite(
                filename = "frame_1.png",
                session = failingSession,
                saverMutex = Mutex(),
                ioDispatcher = Dispatchers.IO,
                encodeTo = { true },
                onRecycleFrame = { recycleCount.incrementAndGet() },
            )
        } catch (e: IOException) {
            caught = e
        }

        assertTrue(caught is IOException)
        assertEquals(1, recycleCount.get())
    }

    @Test
    fun serializedSession_neverOverlapsWritesAcrossWorkers() = runBlocking {
        val inFlight = AtomicInteger(0)
        val peakInFlight = AtomicInteger(0)
        val written = AtomicInteger(0)
        val mutex = Mutex()

        val zipLikeSession = object : FrameSaveSession {
            override val destinationDisplayName: String = "frames.zip"
            override val supportsConcurrentWrites: Boolean = false

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String? {
                val active = inFlight.incrementAndGet()
                peakInFlight.accumulateAndGet(active, ::maxOf)
                try {
                    delay(10)
                    written.incrementAndGet()
                    return null
                } finally {
                    inFlight.decrementAndGet()
                }
            }

            override suspend fun finish(): List<String> = listOf("content://downloads/frames.zip")

            override suspend fun abort() = Unit
        }

        val results = List(4) { idx ->
            async(Dispatchers.Default) {
                val recycles = AtomicInteger(0)
                val res = dispatchFrameExportWrite(
                    filename = "frame_$idx.png",
                    session = zipLikeSession,
                    saverMutex = mutex,
                    ioDispatcher = Dispatchers.IO,
                    encodeTo = { out ->
                        out.write(byteArrayOf(idx.toByte(), 9, 8))
                        true
                    },
                    onRecycleFrame = { recycles.incrementAndGet() },
                )
                assertEquals(1, recycles.get())
                res
            }
        }.awaitAll()

        assertEquals(4, written.get())
        assertEquals(1, peakInFlight.get())
        assertTrue(results.all { it.encoded && it.bytesWritten == 3L })
    }

    @Test
    fun defaultWriteFrameStream_buffersAndDelegatesOrSkipsWhenEncodeReturnsFalse() = runTest {
        var capturedBytes: ByteArray? = null
        val session = object : FrameSaveSession {
            override val destinationDisplayName: String = "fake"

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String {
                capturedBytes = bytes
                return "content://fake/$filename"
            }

            override suspend fun finish(): List<String> = emptyList()

            override suspend fun abort() = Unit
        }

        val failed = session.writeFrameStream("skip.png") { false }
        assertFalse(failed.encoded)
        assertNull(failed.savedUri)
        assertNull(capturedBytes)

        val ok = session.writeFrameStream("ok.png") { out ->
            out.write(byteArrayOf(7, 8, 9))
            true
        }
        assertTrue(ok.encoded)
        assertEquals("content://fake/ok.png", ok.savedUri)
        assertEquals(3L, ok.bytesWritten)
        assertArrayEquals(byteArrayOf(7, 8, 9), capturedBytes)
    }

    @Test
    fun reusableBuffer_avoidsCopyInSerializedDispatchAndTrimsOversizedCapacity() = runTest {
        val capturedPayloads = mutableListOf<ByteArray>()
        val sliceCalls = AtomicInteger(0)
        val session = object : FrameSaveSession {
            override val destinationDisplayName: String = "frames.zip"
            override val supportsConcurrentWrites: Boolean = false

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String? =
                error("Expected length-aware writeFrame overload")

            override suspend fun writeFrame(filename: String, bytes: ByteArray, length: Int): String? {
                sliceCalls.incrementAndGet()
                capturedPayloads.add(bytes.copyOf(length))
                return null
            }

            override suspend fun finish(): List<String> = emptyList()

            override suspend fun abort() = Unit
        }

        val reusable = ReusableByteArrayOutputStream(initialCapacity = 16, maxRetainedCapacity = 64)
        val mutex = Mutex()

        val first = dispatchFrameExportWrite(
            filename = "f1.png",
            session = session,
            saverMutex = mutex,
            ioDispatcher = Dispatchers.IO,
            reusableBuffer = reusable,
            encodeTo = { out ->
                out.write(ByteArray(128) { it.toByte() })
                true
            },
            onRecycleFrame = {},
        )
        assertEquals(128L, first.bytesWritten)
        assertTrue(reusable.rawBuffer().size >= 128)

        val second = dispatchFrameExportWrite(
            filename = "f2.png",
            session = session,
            saverMutex = mutex,
            ioDispatcher = Dispatchers.IO,
            reusableBuffer = reusable,
            encodeTo = { out ->
                out.write(byteArrayOf(10, 20, 30))
                true
            },
            onRecycleFrame = {},
        )
        assertEquals(3L, second.bytesWritten)
        assertEquals(16, reusable.rawBuffer().size)
        assertEquals(2, sliceCalls.get())
        assertArrayEquals(byteArrayOf(10, 20, 30), capturedPayloads[1])
    }
}
