// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.graphics.Bitmap
import io.github.barybht.unreel.core.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AdaptiveFrameSourceTest {
    private val samplePlan = FramePlan(
        targets = listOf(
            FrameTarget(0, 0, 0L),
            FrameTarget(1, 1, 33_333L),
            FrameTarget(2, 2, 66_666L),
        ),
        useIndexLookup = true,
    )

    @Test
    fun startupFailure_fallsBackToRetriever() = runTest {
        var fallbackReason: String? = null
        val emitted = adaptiveFrameFlow(
            plan = samplePlan,
            shouldUseSequential = { true },
            primaryFlow = { flow { throw IOException("Codec configure failed") } },
            fallbackFlow = { flowOf("r0", "r1", "r2") },
            onFallback = { reason, _ -> fallbackReason = reason },
        ).toList()

        assertEquals(listOf("r0", "r1", "r2"), emitted)
        assertEquals("IOException", fallbackReason)
    }

    @Test
    fun zeroFramesEmitted_fallsBackToRetriever() = runTest {
        var fallbackReason: String? = null
        val emitted = adaptiveFrameFlow(
            plan = samplePlan,
            shouldUseSequential = { true },
            primaryFlow = { emptyFlow() },
            fallbackFlow = { flowOf("r0", "r1", "r2") },
            onFallback = { reason, _ -> fallbackReason = reason },
        ).toList()

        assertEquals(listOf("r0", "r1", "r2"), emitted)
        assertEquals("ZeroFramesEmitted", fallbackReason)
    }

    @Test
    fun midStreamFailure_doesNotFallBack() = runTest {
        var fallbackCalled = false
        var caught: Throwable? = null
        val emitted = mutableListOf<String>()
        try {
            adaptiveFrameFlow(
                plan = samplePlan,
                shouldUseSequential = { true },
                primaryFlow = {
                    flow {
                        emit("p0")
                        throw IOException("Corrupt packet mid-stream")
                    }
                },
                fallbackFlow = {
                    fallbackCalled = true
                    flowOf("r0", "r1", "r2")
                },
            ).collect { emitted.add(it) }
        } catch (e: IOException) {
            caught = e
        }

        assertEquals(listOf("p0"), emitted)
        assertTrue(caught is IOException)
        assertEquals(false, fallbackCalled)
    }

    @Test
    fun protectedContentAndOomAndCancel_neverFallBack() = runTest {
        var fallbackCalled = false
        val fatalErrors = listOf<Throwable>(
            ProtectedContentExtractionException("DRM"),
            OutOfMemoryExtractionException(OutOfMemoryError("OOM")),
            CancellationException("Cancelled"),
        )
        for (error in fatalErrors) {
            var rethrown: Throwable? = null
            try {
                adaptiveFrameFlow(
                    plan = samplePlan,
                    shouldUseSequential = { true },
                    primaryFlow = { flow<String> { throw error } },
                    fallbackFlow = {
                        fallbackCalled = true
                        flowOf("r0")
                    },
                ).toList()
            } catch (e: Throwable) {
                rethrown = e
            }
            assertEquals(error::class.java, rethrown?.javaClass)
            assertEquals(false, fallbackCalled)
        }
    }

    @Test
    fun decodeSingleFrame_andSparseRoute_skipSequentialEntirely() = runTest {
        var seqOpened = 0
        var retrieverSingleCalls = 0
        var retrieverClosed = 0
        val source = AdaptiveFrameSource(
            sequentialFactory = {
                seqOpened++
                NoOpFrameSource()
            },
            retrieverFactory = {
                object : FrameSource {
                    override fun frames(plan: FramePlan, maxWidth: Int?): Flow<Frame> = emptyFlow()

                    override suspend fun decodeSingleFrame(timeUs: Long, maxWidth: Int?): Bitmap? {
                        retrieverSingleCalls++
                        return null
                    }

                    override fun close() {
                        retrieverClosed++
                    }
                }
            },
            logger = SilentLogger,
            shouldUseSequential = { false },
        )

        source.use {
            it.decodeSingleFrame(1_000_000L, null)
            it.frames(samplePlan, null).toList()
        }

        assertEquals(0, seqOpened)
        assertEquals(1, retrieverSingleCalls)
        assertEquals(1, retrieverClosed)
    }

    private class NoOpFrameSource : FrameSource {
        override fun frames(plan: FramePlan, maxWidth: Int?): Flow<Frame> = emptyFlow()

        override suspend fun decodeSingleFrame(timeUs: Long, maxWidth: Int?): Bitmap? = null

        override fun close() = Unit
    }

    private object SilentLogger : Logger {
        override fun debug(tag: String, message: String) = Unit

        override fun warn(tag: String, message: String, throwable: Throwable?) = Unit

        override fun error(tag: String, message: String, throwable: Throwable?) = Unit
    }
}
