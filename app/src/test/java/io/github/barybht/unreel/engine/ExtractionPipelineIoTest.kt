// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import io.github.barybht.unreel.storage.FrameSaveSession
import io.github.barybht.unreel.storage.StreamWriteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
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
import java.io.IOException
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class ExtractionPipelineIoTest {
    @Test
    fun concurrentSession_encodesAcrossAllWorkersWhileBoundingIoWritersAndRecyclesBeforeIo() = runBlocking {
        val encodingInFlight = AtomicInteger(0)
        val peakEncoders = AtomicInteger(0)
        val fourEncodersActive = CompletableDeferred<Unit>()

        val writingInFlight = AtomicInteger(0)
        val peakWriters = AtomicInteger(0)
        val twoWritersActive = CompletableDeferred<Unit>()

        val recyclesBeforeIo = AtomicInteger(0)
        val totalRecycles = AtomicInteger(0)
        val frameRecycledByName = Collections.synchronizedMap(mutableMapOf<String, AtomicInteger>())
        val publishedUris = Collections.synchronizedList(mutableListOf<String>())
        val writtenPayloads = Collections.synchronizedMap(mutableMapOf<String, ByteArray>())
        val writeSemaphore = Semaphore(permits = 3)
        val mutex = Mutex()

        val concurrentSession = object : FrameSaveSession {
            override val destinationDisplayName: String = "Pictures/Unreel/test"
            override val supportsConcurrentWrites: Boolean = true

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String =
                error("Concurrent session should use writeEncodedFrame")

            override suspend fun writeFrameStream(
                filename: String,
                encodeTo: (OutputStream) -> Boolean,
            ): StreamWriteResult = error("Concurrent session should encode before acquiring IO permits")

            override suspend fun writeEncodedFrame(
                filename: String,
                bytes: ByteArray,
                length: Int,
                onUriPublished: (String) -> Unit,
            ): StreamWriteResult {
                if (frameRecycledByName[filename]?.get() == 1) {
                    recyclesBeforeIo.incrementAndGet()
                }
                return writeSemaphore.withPermit {
                    val active = writingInFlight.incrementAndGet()
                    peakWriters.accumulateAndGet(active, ::maxOf)
                    if (active >= 2) twoWritersActive.complete(Unit)
                    try {
                        writtenPayloads[filename] = bytes.copyOf(length)
                        twoWritersActive.await()
                        delay(10)
                        val uri = "content://media/$filename"
                        onUriPublished(uri)
                        StreamWriteResult(
                            encoded = true,
                            savedUri = uri,
                            bytesWritten = length.toLong(),
                            encodeNs = 0L,
                            waitNs = 500L,
                            writeNs = 2_000L,
                        )
                    } finally {
                        writingInFlight.decrementAndGet()
                    }
                }
            }

            override suspend fun finish(): List<String> = emptyList()

            override suspend fun abort() = Unit
        }

        val workerPool = Executors.newFixedThreadPool(6).asCoroutineDispatcher()
        try {
            val results = List(6) { idx ->
                val filename = "frame_$idx.png"
                val frameRecycled = AtomicInteger(0)
                frameRecycledByName[filename] = frameRecycled
                async(workerPool) {
                    val workerBuffer = ReusableByteArrayOutputStream(initialCapacity = 16, maxRetainedCapacity = 64)
                    val res = dispatchFrameExportWrite(
                        filename = filename,
                        session = concurrentSession,
                        saverMutex = mutex,
                        ioDispatcher = Dispatchers.IO,
                        reusableBuffer = workerBuffer,
                        encodeTo = { out ->
                            val enc = encodingInFlight.incrementAndGet()
                            peakEncoders.accumulateAndGet(enc, ::maxOf)
                            if (enc >= 4) fourEncodersActive.complete(Unit)
                            try {
                                runBlocking { fourEncodersActive.await() }
                                out.write(byteArrayOf(1, 2, 3, idx.toByte()))
                                true
                            } finally {
                                encodingInFlight.decrementAndGet()
                            }
                        },
                        onRecycleFrame = {
                            frameRecycled.incrementAndGet()
                            totalRecycles.incrementAndGet()
                        },
                        onUriPublished = { uri ->
                            assertEquals(1, frameRecycled.get())
                            publishedUris.add(uri)
                        },
                    )
                    assertEquals(1, frameRecycled.get())
                    res
                }
            }.awaitAll()

            assertEquals(6, results.size)
            assertTrue("Expected >3 concurrent encoders, got ${peakEncoders.get()}", peakEncoders.get() >= 4)
            assertTrue("Expected concurrent IO writers (>=2), got ${peakWriters.get()}", peakWriters.get() >= 2)
            assertTrue("Expected IO semaphore cap <= 3, got ${peakWriters.get()}", peakWriters.get() <= 3)
            assertEquals(6, totalRecycles.get())
            assertEquals("Every frame should recycle before IO entry", 6, recyclesBeforeIo.get())
            assertEquals(6, publishedUris.size)
            assertEquals(4L, results[0].bytesWritten)
            assertArrayEquals(byteArrayOf(1, 2, 3, 5), writtenPayloads["frame_5.png"])
        } finally {
            workerPool.close()
        }
    }

    @Test
    fun concurrentSession_failuresAndMidPublishCancelPreserveRecycleAndUriAccounting() = runTest {
        val encodeFailRecycles = AtomicInteger(0)
        val writeCalled = AtomicInteger(0)
        val publishedOnFailure = mutableListOf<String>()
        val ioFailingSession = object : FrameSaveSession {
            override val destinationDisplayName: String = "Pictures/Unreel/test"
            override val supportsConcurrentWrites: Boolean = true

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String? = null

            override suspend fun writeEncodedFrame(
                filename: String,
                bytes: ByteArray,
                length: Int,
                onUriPublished: (String) -> Unit,
            ): StreamWriteResult {
                writeCalled.incrementAndGet()
                throw IOException("MediaStore insert failed")
            }

            override suspend fun finish(): List<String> = emptyList()

            override suspend fun abort() = Unit
        }

        var encodeCaught: Throwable? = null
        try {
            dispatchFrameExportWrite(
                filename = "frame_0.png",
                session = ioFailingSession,
                saverMutex = Mutex(),
                ioDispatcher = Dispatchers.IO,
                encodeTo = { throw IOException("Encoder failed") },
                onRecycleFrame = { encodeFailRecycles.incrementAndGet() },
                onUriPublished = { publishedOnFailure.add(it) },
            )
        } catch (e: IOException) {
            encodeCaught = e
        }
        assertTrue(encodeCaught is IOException)
        assertEquals(1, encodeFailRecycles.get())
        assertEquals(0, writeCalled.get())
        assertTrue(publishedOnFailure.isEmpty())

        val writeFailRecycles = AtomicInteger(0)
        var writeCaught: Throwable? = null
        try {
            dispatchFrameExportWrite(
                filename = "frame_1.png",
                session = ioFailingSession,
                saverMutex = Mutex(),
                ioDispatcher = Dispatchers.IO,
                encodeTo = { out ->
                    out.write(byteArrayOf(4, 5))
                    true
                },
                onRecycleFrame = { writeFailRecycles.incrementAndGet() },
                onUriPublished = { publishedOnFailure.add(it) },
            )
        } catch (e: IOException) {
            writeCaught = e
        }
        assertTrue(writeCaught is IOException)
        assertEquals(1, writeFailRecycles.get())
        assertEquals(1, writeCalled.get())
        assertTrue(publishedOnFailure.isEmpty())

        // If cancellation lands right after MediaStore IS_PENDING=0 completes, onUriPublished
        // must still have recorded the visible URI before CancellationException unwinds.
        val cancelPublished = mutableListOf<String>()
        val cancelRecycles = AtomicInteger(0)
        val cancelAfterPublishSession = object : FrameSaveSession {
            override val destinationDisplayName: String = "Pictures/Unreel/test"
            override val supportsConcurrentWrites: Boolean = true

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String? = null

            override suspend fun writeEncodedFrame(
                filename: String,
                bytes: ByteArray,
                length: Int,
                onUriPublished: (String) -> Unit,
            ): StreamWriteResult {
                onUriPublished("content://media/$filename")
                throw CancellationException("Cancelled right after publish")
            }

            override suspend fun finish(): List<String> = emptyList()

            override suspend fun abort() = Unit
        }

        var cancelCaught: Throwable? = null
        try {
            dispatchFrameExportWrite(
                filename = "frame_2.png",
                session = cancelAfterPublishSession,
                saverMutex = Mutex(),
                ioDispatcher = Dispatchers.IO,
                encodeTo = { out ->
                    out.write(byteArrayOf(6, 7))
                    true
                },
                onRecycleFrame = { cancelRecycles.incrementAndGet() },
                onUriPublished = { cancelPublished.add(it) },
            )
        } catch (e: CancellationException) {
            cancelCaught = e
        }
        assertTrue(cancelCaught is CancellationException)
        assertEquals(1, cancelRecycles.get())
        assertEquals(listOf("content://media/frame_2.png"), cancelPublished)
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
    fun defaultSessionHelpers_delegateWriteEncodedFrameAndWriteFrameStream() = runTest {
        var capturedBytes: ByteArray? = null
        val published = mutableListOf<String>()
        val session = object : FrameSaveSession {
            override val destinationDisplayName: String = "fake"

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String {
                capturedBytes = bytes
                return "content://fake/$filename"
            }

            override suspend fun finish(): List<String> = emptyList()

            override suspend fun abort() = Unit
        }

        val encodedRes = session.writeEncodedFrame("slice.png", byteArrayOf(1, 2, 3, 4, 5), 3) { uri ->
            published.add(uri)
        }
        assertTrue(encodedRes.encoded)
        assertEquals("content://fake/slice.png", encodedRes.savedUri)
        assertEquals(3L, encodedRes.bytesWritten)
        assertArrayEquals(byteArrayOf(1, 2, 3), capturedBytes)
        assertEquals(listOf("content://fake/slice.png"), published)

        capturedBytes = null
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

    @Test
    fun orderedPreallocation_preservesSlotOrderAndTimestampsDespiteReversedParallelEncode() = runBlocking {
        val reservedOrder = Collections.synchronizedList(mutableListOf<Pair<String, Long?>>())
        val writtenOrder = Collections.synchronizedList(mutableListOf<Pair<Int, String>>())
        val writingInFlight = AtomicInteger(0)
        val peakWriters = AtomicInteger(0)
        val twoWritersActive = CompletableDeferred<Unit>()
        val writeSemaphore = Semaphore(permits = 3)
        val mutex = Mutex()

        data class FakeSlot(val id: Int, val filename: String, val captureTimeMs: Long?) :
            io.github.barybht.unreel.storage.FrameSlotReservation

        val nextId = AtomicInteger(1)
        val session = object : FrameSaveSession {
            override val destinationDisplayName: String = "Pictures/Unreel/ordered"
            override val supportsConcurrentWrites: Boolean = true
            override val supportsOrderedPreallocation: Boolean = true

            override suspend fun reserveFrameSlot(
                filename: String,
                captureTimeMs: Long?,
            ): io.github.barybht.unreel.storage.FrameSlotReservation {
                delay(2)
                reservedOrder.add(filename to captureTimeMs)
                return FakeSlot(nextId.getAndIncrement(), filename, captureTimeMs)
            }

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String? = null

            override suspend fun writeEncodedFrame(
                filename: String,
                bytes: ByteArray,
                length: Int,
                metadata: io.github.barybht.unreel.storage.FrameWriteMetadata,
                onUriPublished: (String) -> Unit,
            ): StreamWriteResult = writeSemaphore.withPermit {
                val active = writingInFlight.incrementAndGet()
                peakWriters.accumulateAndGet(active, ::maxOf)
                if (active >= 2) twoWritersActive.complete(Unit)
                try {
                    val slot = metadata.reservation as FakeSlot
                    assertEquals(filename, slot.filename)
                    assertEquals(metadata.captureTimeMs, slot.captureTimeMs)
                    twoWritersActive.await()
                    delay(8)
                    val uri = "content://media/${slot.id}_$filename"
                    writtenOrder.add((metadata.orderIndex ?: slot.id) to uri)
                    onUriPublished(uri)
                    StreamWriteResult(encoded = true, savedUri = uri, bytesWritten = length.toLong())
                } finally {
                    writingInFlight.decrementAndGet()
                }
            }

            override suspend fun finish(): List<String> = synchronized(writtenOrder) {
                writtenOrder.sortedBy { it.first }.map { it.second }
            }

            override suspend fun abort() = Unit
        }

        val frameCount = 6
        val baseMs = computeBatchBaseTimeMs(nowEpochMs = 1_765_756_800_500L, frameCount = frameCount)
        assertEquals(1_765_756_800_494L, baseMs)

        val reqChannel = kotlinx.coroutines.channels.Channel<SlotReservationRequest>(capacity = frameCount + 2)
        val allocatorJob = async(Dispatchers.IO) { runOrderedSlotAllocator(reqChannel, session) }
        val deferreds = List(frameCount) { seq ->
            val filename = "clip_${String.format(java.util.Locale.US, "%06d", seq + 1)}.png"
            val captureTimeMs = baseMs + seq
            val deferred = CompletableDeferred<io.github.barybht.unreel.storage.FrameSlotReservation?>()
            reqChannel.send(SlotReservationRequest(filename, captureTimeMs, deferred))
            Triple(seq, filename, captureTimeMs to deferred)
        }
        reqChannel.close()

        val workerPool = Executors.newFixedThreadPool(frameCount).asCoroutineDispatcher()
        try {
            // Deliberately slow down earlier frames so frame 5 finishes encoding before frame 0.
            deferreds.map { (seq, filename, pair) ->
                val (captureTimeMs, deferred) = pair
                async(workerPool) {
                    val encodeDelayMs = (frameCount - 1 - seq) * 15L
                    dispatchFrameExportWrite(
                        filename = filename,
                        session = session,
                        saverMutex = mutex,
                        ioDispatcher = Dispatchers.IO,
                        exportMeta = ExportFrameMetadata(
                            orderIndex = seq,
                            captureTimeMs = captureTimeMs,
                            reservationDeferred = deferred,
                        ),
                        encodeTo = { out ->
                            if (encodeDelayMs > 0L) Thread.sleep(encodeDelayMs)
                            out.write(byteArrayOf(seq.toByte(), 1, 2))
                            true
                        },
                        onRecycleFrame = {},
                    )
                }
            }.awaitAll()
            allocatorJob.await()
        } finally {
            workerPool.close()
        }

        assertEquals(
            (0 until frameCount).map { seq ->
                "clip_${String.format(java.util.Locale.US, "%06d", seq + 1)}.png" to (baseMs + seq)
            },
            reservedOrder,
        )
        assertEquals(
            (0 until frameCount).map { seq ->
                "content://media/${seq + 1}_clip_${String.format(java.util.Locale.US, "%06d", seq + 1)}.png"
            },
            session.finish(),
        )
        assertTrue("Expected concurrent IO writers (>=2), got ${peakWriters.get()}", peakWriters.get() >= 2)
        assertTrue("Expected IO semaphore cap <= 3, got ${peakWriters.get()}", peakWriters.get() <= 3)
    }

    @Test
    fun orderedPreallocation_releasesReservedSlotsOnEncodeFailureOrCancellation() = runTest {
        val released = Collections.synchronizedList(mutableListOf<String>())
        data class NamedSlot(val name: String) : io.github.barybht.unreel.storage.FrameSlotReservation

        val session = object : FrameSaveSession {
            override val destinationDisplayName: String = "Pictures/Unreel/cleanup"
            override val supportsConcurrentWrites: Boolean = true
            override val supportsOrderedPreallocation: Boolean = true

            override suspend fun reserveFrameSlot(
                filename: String,
                captureTimeMs: Long?,
            ): io.github.barybht.unreel.storage.FrameSlotReservation = NamedSlot(filename)

            override suspend fun releaseFrameSlot(reservation: io.github.barybht.unreel.storage.FrameSlotReservation) {
                released.add((reservation as NamedSlot).name)
            }

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String? = null

            override suspend fun finish(): List<String> = emptyList()

            override suspend fun abort() = Unit
        }

        // 1. Already-completed slot released when encoder returns false
        val failedDeferred = CompletableDeferred<io.github.barybht.unreel.storage.FrameSlotReservation?>()
        failedDeferred.complete(NamedSlot("enc_false.png"))
        val falseRes = dispatchFrameExportWrite(
            filename = "enc_false.png",
            session = session,
            saverMutex = Mutex(),
            ioDispatcher = Dispatchers.IO,
            exportMeta = ExportFrameMetadata(orderIndex = 0, reservationDeferred = failedDeferred),
            encodeTo = { false },
            onRecycleFrame = {},
        )
        assertFalse(falseRes.encoded)

        // 2. Already-completed slot released when encoder throws IOException
        val throwingDeferred = CompletableDeferred<io.github.barybht.unreel.storage.FrameSlotReservation?>()
        throwingDeferred.complete(NamedSlot("enc_throw.png"))
        var caught: Throwable? = null
        try {
            dispatchFrameExportWrite(
                filename = "enc_throw.png",
                session = session,
                saverMutex = Mutex(),
                ioDispatcher = Dispatchers.IO,
                exportMeta = ExportFrameMetadata(orderIndex = 1, reservationDeferred = throwingDeferred),
                encodeTo = { throw IOException("boom") },
                onRecycleFrame = {},
            )
        } catch (e: IOException) {
            caught = e
        }
        assertTrue(caught is IOException)

        // 3. Allocator releases slot immediately when receiver cancelled its deferred beforehand
        val preCancelled = CompletableDeferred<io.github.barybht.unreel.storage.FrameSlotReservation?>()
        preCancelled.cancel()
        val reqChan = kotlinx.coroutines.channels.Channel<SlotReservationRequest>(capacity = 2)
        reqChan.send(SlotReservationRequest("pre_cancelled.png", 1_000L, preCancelled))
        reqChan.close()
        runOrderedSlotAllocator(reqChan, session)

        assertEquals(listOf("enc_false.png", "enc_throw.png", "pre_cancelled.png"), released)
    }

    @Test
    fun dispatchFrameExportWrite_injectsExifTimestampInPlaceIntoReusableBuffer() = runTest {
        val captured = mutableListOf<ByteArray>()
        val session = object : FrameSaveSession {
            override val destinationDisplayName: String = "Pictures/Unreel/exif"
            override val supportsConcurrentWrites: Boolean = true

            override suspend fun writeFrame(filename: String, bytes: ByteArray): String? = null

            override suspend fun writeEncodedFrame(
                filename: String,
                bytes: ByteArray,
                length: Int,
                metadata: io.github.barybht.unreel.storage.FrameWriteMetadata,
                onUriPublished: (String) -> Unit,
            ): StreamWriteResult {
                captured.add(bytes.copyOf(length))
                return StreamWriteResult(
                    encoded = true,
                    savedUri = "content://media/$filename",
                    bytesWritten = length.toLong(),
                )
            }

            override suspend fun finish(): List<String> = emptyList()

            override suspend fun abort() = Unit
        }

        val pixels = IntArray(4 * 4) { 0xFF336699.toInt() }
        val buffer = ReusableByteArrayOutputStream(initialCapacity = 64, maxRetainedCapacity = 4096)
        val result = dispatchFrameExportWrite(
            filename = "frame_000001.png",
            session = session,
            saverMutex = Mutex(),
            ioDispatcher = Dispatchers.IO,
            reusableBuffer = buffer,
            exportMeta = ExportFrameMetadata(
                orderIndex = 0,
                captureTimeMs = 1_765_756_800_123L,
                formatForExif = io.github.barybht.unreel.encoding.ImageFormat.PNG,
            ),
            encodeTo = { out ->
                io.github.barybht.unreel.encoding.FastPngWriter.writeRgb(4, 4, out) { dst, startY, rows ->
                    System.arraycopy(pixels, startY * 4, dst, 0, rows * 4)
                }
                true
            },
            onRecycleFrame = {},
        )

        assertTrue(result.encoded)
        assertEquals(1, captured.size)
        val written = captured[0]
        // sRGB (13 bytes) sits immediately after 8-byte sig + 25-byte IHDR (type at offset 37),
        // followed by eXIf injected before IDAT (type at offset 50).
        assertEquals("sRGB", String(written, 37, 4, Charsets.US_ASCII))
        assertEquals("eXIf", String(written, 50, 4, Charsets.US_ASCII))
    }
}
