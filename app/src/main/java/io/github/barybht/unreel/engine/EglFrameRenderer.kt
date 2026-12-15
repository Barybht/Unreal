// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.engine

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.core.graphics.createBitmap
import io.github.barybht.unreel.BuildConfig
import io.github.barybht.unreel.core.Logger
import io.github.barybht.unreel.core.PerfLogStore
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Locale
import kotlin.math.abs

/**
 * Downscaling filter selected by [EglQuadGeometry.chooseDownscaleFilter] based on the source-to-output
 * scale ratio.
 */
internal enum class DownscaleFilter {
    NONE,
    LANCZOS2,
    AREA_4X4,
}

/**
 * Result of normalizing a [SurfaceTexture] transform matrix: whether Android's bilinear crop
 * shrink was undone and the safe raw-texture UV bounds `[uvMin, uvMax]` that keep both 1:1 and
 * multi-tap 4:2:0 chroma fetches strictly out of codec padding texels.
 */
internal data class SurfaceTransformResolution(
    val unshrunk: Boolean,
    val uvMinX: Float,
    val uvMinY: Float,
    val uvMaxX: Float,
    val uvMaxY: Float,
)

/**
 * Pure quad vertex, texture-coordinate, and SurfaceTexture matrix helpers for rendering rotated
 * video frames top-down into an offscreen OpenGL pbuffer so [GLES20.glReadPixels] matches
 * [Bitmap.copyPixelsFromBuffer] with exact texel alignment and zero CPU flipping or rotation.
 */
internal object EglQuadGeometry {
    const val FLOATS_PER_VERTEX = 4
    const val VERTEX_COUNT = 4
    private const val MATRIX_ELEMENTS = 16
    private const val AXIS_EPS = 1e-5f
    private const val MARGIN_EPS = 1e-6f
    private const val RATIO_TOLERANCE = 0.05f
    private const val MAX_VALID_SCALE = 1.001f
    private const val LANCZOS_DOWNSCALE_THRESHOLD = 1.01f
    private const val AREA_DOWNSCALE_THRESHOLD = 1.8f

    /**
     * Selects the fragment-shader resampling mode for the effective source-to-output scale ratio:
     * - `<= 1.01x` (100% scale): exact 1:1 clamped lookup (`NONE`)
     * - `1.01x..1.8x` (e.g. 75% scale): 4x4 scaled Lanczos-2 (`LANCZOS2`)
     * - `>= 1.8x` (e.g. 50%, 25%, and 512px thumbnails): 4x4 area supersampling (`AREA_4X4`)
     */
    fun chooseDownscaleFilter(
        rotatedWidth: Int,
        rotatedHeight: Int,
        outputWidth: Int,
        outputHeight: Int,
    ): DownscaleFilter {
        val ratio = maxOf(
            rotatedWidth.toFloat() / outputWidth.coerceAtLeast(1).toFloat(),
            rotatedHeight.toFloat() / outputHeight.coerceAtLeast(1).toFloat(),
        )
        return when {
            ratio >= AREA_DOWNSCALE_THRESHOLD -> DownscaleFilter.AREA_4X4
            ratio > LANCZOS_DOWNSCALE_THRESHOLD -> DownscaleFilter.LANCZOS2
            else -> DownscaleFilter.NONE
        }
    }

    /**
     * Returns interleaved `(x, y, u, v)` triangle-strip vertices for screen corners
     * `(-1,-1), (+1,-1), (-1,+1), (+1,+1)`.
     *
     * Because `glReadPixels` reads row 0 from `y = -1` (bottom) while `Bitmap` puts row 0 at the top,
     * `(-1,-1)` maps to the top-left of the upright rotated frame and `(+1,+1)` maps to bottom-right.
     */
    fun quadVerticesForRotation(rotationDegrees: Int): FloatArray =
        when (MediaCodecSelector.normalizeRotation(rotationDegrees)) {
            90 -> floatArrayOf(
                -1f, -1f, 0f, 0f,
                1f, -1f, 0f, 1f,
                -1f, 1f, 1f, 0f,
                1f, 1f, 1f, 1f,
            )

            180 -> floatArrayOf(
                -1f, -1f, 1f, 0f,
                1f, -1f, 0f, 0f,
                -1f, 1f, 1f, 1f,
                1f, 1f, 0f, 1f,
            )

            270 -> floatArrayOf(
                -1f, -1f, 1f, 1f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 0f, 0f,
            )

            else -> floatArrayOf(
                -1f, -1f, 0f, 1f,
                1f, -1f, 1f, 1f,
                -1f, 1f, 0f, 0f,
                1f, 1f, 1f, 0f,
            )
        }

    /**
     * Compensates for Android `GLConsumer::computeTransformMatrix`'s 1-texel (or 0.5-texel)
     * bilinear crop inset when the decoded buffer is padded beyond `[rawWidth] x [rawHeight]`,
     * and returns the safe raw-texture UV bounds that prevent half-resolution 4:2:0 chroma
     * (`GL_LINEAR`) from bleeding into zero-filled codec padding on the outer right/bottom edge.
     */
    fun resolveSurfaceTransform(stMatrix: FloatArray, rawWidth: Int, rawHeight: Int): SurfaceTransformResolution {
        if (stMatrix.size < MATRIX_ELEMENTS || rawWidth <= 2 || rawHeight <= 2) {
            return SurfaceTransformResolution(false, 0f, 0f, 1f, 1f)
        }
        if (abs(stMatrix[1]) > AXIS_EPS || abs(stMatrix[4]) > AXIS_EPS) {
            return SurfaceTransformResolution(false, 0f, 0f, 1f, 1f)
        }

        val xAxis = resolveAxis(stMatrix[0], stMatrix[12], rawWidth)
        val yAxis = resolveAxis(stMatrix[5], stMatrix[13], rawHeight)
        if (xAxis.unshrunk) {
            stMatrix[0] = xAxis.scale
            stMatrix[12] = xAxis.offset
        }
        if (yAxis.unshrunk) {
            stMatrix[5] = yAxis.scale
            stMatrix[13] = yAxis.offset
        }
        return SurfaceTransformResolution(
            unshrunk = xAxis.unshrunk || yAxis.unshrunk,
            uvMinX = xAxis.uvMin,
            uvMinY = yAxis.uvMin,
            uvMaxX = xAxis.uvMax,
            uvMaxY = yAxis.uvMax,
        )
    }

    /**
     * Mutates [stMatrix] in place to undo Android's padded-buffer crop shrink; returns `true` if modified.
     */
    fun unshrinkSurfaceTransformMatrix(stMatrix: FloatArray, rawWidth: Int, rawHeight: Int): Boolean =
        resolveSurfaceTransform(stMatrix, rawWidth, rawHeight).unshrunk

    private data class ResolvedAxis(
        val scale: Float,
        val offset: Float,
        val unshrunk: Boolean,
        val uvMin: Float,
        val uvMax: Float,
    )

    private fun resolveAxis(scale: Float, offset: Float, dim: Int): ResolvedAxis {
        val unshrunk = unshrinkAxis(scale, offset, dim)
        if (unshrunk != null) {
            val (newScale, newOffset) = unshrunk
            val span = abs(newScale)
            val uvMax = if (span < 1f - MARGIN_EPS) {
                (span * (dim - 1f) / dim.toFloat()).coerceIn(0f, 1f)
            } else {
                1f
            }
            return ResolvedAxis(
                scale = newScale,
                offset = newOffset,
                unshrunk = true,
                uvMin = 0f,
                uvMax = uvMax,
            )
        }

        val low = if (scale >= 0f) offset else offset + scale
        val high = if (scale >= 0f) offset + scale else offset
        val isFullSpan = low <= MARGIN_EPS && high >= 1f - MARGIN_EPS
        val uvMin = if (isFullSpan) 0f else low.coerceIn(0f, 1f)
        val uvMax = if (isFullSpan) 1f else high.coerceIn(uvMin, 1f)
        return ResolvedAxis(
            scale = scale,
            offset = offset,
            unshrunk = false,
            uvMin = uvMin,
            uvMax = uvMax,
        )
    }

    private fun unshrinkAxis(scale: Float, offset: Float, dim: Int): Pair<Float, Float>? = if (scale > 0f) {
        unshrinkPositiveAxis(scale, offset, dim)
    } else if (scale < 0f) {
        unshrinkFlippedAxis(scale, offset, dim)
    } else {
        null
    }

    private fun unshrinkPositiveAxis(scale: Float, offset: Float, dim: Int): Pair<Float, Float>? {
        if (offset <= MARGIN_EPS) return null
        if (!matchesShrinkRatio(scale / offset, dim)) return null
        val expanded = scale + 2f * offset
        if (expanded > MAX_VALID_SCALE) return null
        return expanded.coerceAtMost(1f) to 0f
    }

    private fun unshrinkFlippedAxis(scale: Float, offset: Float, dim: Int): Pair<Float, Float>? {
        val topMargin = offset + scale
        if (topMargin <= MARGIN_EPS) return null
        if (!matchesShrinkRatio((-scale) / topMargin, dim)) return null
        val expanded = (-scale) + 2f * topMargin
        if (expanded > MAX_VALID_SCALE) return null
        val clamped = expanded.coerceAtMost(1f)
        return (-clamped) to clamped
    }

    private fun matchesShrinkRatio(ratio: Float, dim: Int): Boolean {
        val oneTexelExpected = (dim - 2).toFloat()
        val halfTexelExpected = 2f * (dim - 1).toFloat()
        return abs(ratio - oneTexelExpected) < RATIO_TOLERANCE ||
            abs(ratio - halfTexelExpected) < RATIO_TOLERANCE
    }
}

/**
 * Offscreen EGL14 + OpenGL ES 2.0 renderer converting decoded `MediaCodec` surface frames
 * (`GL_TEXTURE_EXTERNAL_OES`) directly into rotated, scaled, upright `ARGB_8888` [Bitmap]s
 * in a single GPU draw pass + `glReadPixels`.
 *
 * Uses `highp` texture coordinates (avoiding FP16 quantization on Adreno GPUs), compensates for
 * `SurfaceTexture`'s 1-texel crop shrink while clamping UV fetches to safe 4:2:0 chroma bounds
 * (eliminating 1-pixel zero-padding green border bleed), and applies scaled 4x4 Lanczos-2 or
 * 4x4 area supersampling when downscaling.
 *
 * Must be created, used, and [close]d on the same single thread to preserve EGL context affinity.
 */
internal class EglFrameRenderer(
    val outputWidth: Int,
    val outputHeight: Int,
    rotationDegrees: Int,
    private val rawWidth: Int = outputWidth,
    private val rawHeight: Int = outputHeight,
    private val logger: Logger? = null,
) : AutoCloseable {
    private val normalizedRotation = MediaCodecSelector.normalizeRotation(rotationDegrees)
    private val quarterTurn = normalizedRotation == 90 || normalizedRotation == 270
    private val rotatedWidth = if (quarterTurn) rawHeight else rawWidth
    private val rotatedHeight = if (quarterTurn) rawWidth else rawHeight
    private val downscaleFilter = EglQuadGeometry.chooseDownscaleFilter(
        rotatedWidth = rotatedWidth,
        rotatedHeight = rotatedHeight,
        outputWidth = outputWidth,
        outputHeight = outputHeight,
    )

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var programId: Int = 0
    private var textureId: Int = 0
    private var positionHandle: Int = -1
    private var texCoordHandle: Int = -1
    private var stMatrixHandle: Int = -1
    private var uvMinHandle: Int = -1
    private var uvMaxHandle: Int = -1
    private var subpixelStepHandle: Int = -1
    private var srcOriginHandle: Int = -1
    private var texelSizeHandle: Int = -1
    private var invScaleHandle: Int = -1
    private var renderedFrames: Int = 0

    private val vertexBuffer: FloatBuffer
    private val stMatrix = FloatArray(MATRIX_SIZE)
    private val pixelBuffer: ByteBuffer

    private val frameSyncLock = Object()

    @Volatile
    private var frameAvailable = false

    private val frameThread = HandlerThread("UnreelSurfaceFrame")
    private var surfaceTexture: SurfaceTexture? = null
    private var outputSurface: Surface? = null

    val surface: Surface
        get() = outputSurface ?: throw IOException("EglFrameRenderer surface unavailable")

    init {
        val vertices = EglQuadGeometry.quadVerticesForRotation(normalizedRotation)
        vertexBuffer = ByteBuffer.allocateDirect(vertices.size * BYTES_PER_FLOAT)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(vertices)
                position(0)
            }
        pixelBuffer = ByteBuffer.allocateDirect(outputWidth * outputHeight * BYTES_PER_PIXEL)
            .order(ByteOrder.nativeOrder())

        try {
            initEgl()
            initGl()
            initSurface()
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    /**
     * Waits for the frame rendered by `MediaCodec.releaseOutputBuffer(index, true)`, draws it
     * rotated & scaled into the offscreen pbuffer, and reads pixels into a software `ARGB_8888` [Bitmap].
     */
    fun awaitAndReadBitmap(
        bitmapSupplier: (width: Int, height: Int) -> Bitmap = { w, h -> createBitmap(w, h) },
    ): Bitmap {
        val st = surfaceTexture ?: throw IOException("SurfaceTexture already released")
        val checkErrors = BuildConfig.DEBUG || renderedFrames == 0
        awaitNewImage()
        st.updateTexImage()
        st.getTransformMatrix(stMatrix)
        val rawSx = stMatrix[0]
        val rawOx = stMatrix[12]
        val rawSy = stMatrix[5]
        val rawOy = stMatrix[13]
        val resolution = EglQuadGeometry.resolveSurfaceTransform(stMatrix, rawWidth, rawHeight)
        if (BuildConfig.DEBUG && renderedFrames == 0 && logger != null) {
            val dataSpaceHex = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                "0x${Integer.toHexString(st.dataSpace)}"
            } else {
                "na"
            }
            PerfLogStore.log(
                logger,
                String.format(
                    Locale.US,
                    "EGL_FRAME0 raw=%dx%d out=%dx%d rot=%d filter=%s unshrunk=%b ds=%s " +
                        "stRaw=(%.5f,%.5f,%.5f,%.5f) stUsed=(%.5f,%.5f,%.5f,%.5f) " +
                        "uvClamp=(%.5f..%.5f,%.5f..%.5f)",
                    rawWidth,
                    rawHeight,
                    outputWidth,
                    outputHeight,
                    normalizedRotation,
                    downscaleFilter.name,
                    resolution.unshrunk,
                    dataSpaceHex,
                    rawSx,
                    rawOx,
                    rawSy,
                    rawOy,
                    stMatrix[0],
                    stMatrix[12],
                    stMatrix[5],
                    stMatrix[13],
                    resolution.uvMinX,
                    resolution.uvMaxX,
                    resolution.uvMinY,
                    resolution.uvMaxY,
                ),
            )
        }
        drawFrame(resolution, checkErrors)
        pixelBuffer.rewind()
        GLES20.glReadPixels(
            0,
            0,
            outputWidth,
            outputHeight,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            pixelBuffer,
        )
        if (checkErrors) {
            checkGlError("glReadPixels")
        }
        renderedFrames++
        pixelBuffer.rewind()

        val bitmap = try {
            bitmapSupplier(outputWidth, outputHeight)
        } catch (e: OutOfMemoryError) {
            throw OutOfMemoryExtractionException(e)
        }
        bitmap.setHasAlpha(false)
        bitmap.copyPixelsFromBuffer(pixelBuffer)
        return bitmap
    }

    private fun awaitNewImage() {
        val deadlineNs = System.nanoTime() + FRAME_WAIT_TIMEOUT_NS
        synchronized(frameSyncLock) {
            while (!frameAvailable) {
                val remainingMs = (deadlineNs - System.nanoTime()) / NANOS_PER_MS
                if (remainingMs <= 0L) {
                    throw IOException("Timed out waiting for MediaCodec surface frame")
                }
                frameSyncLock.wait(remainingMs.coerceAtLeast(1L))
            }
            frameAvailable = false
        }
    }

    private fun drawFrame(resolution: SurfaceTransformResolution, checkErrors: Boolean) {
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniformMatrix4fv(stMatrixHandle, 1, false, stMatrix, 0)
        GLES20.glUniform2f(uvMinHandle, resolution.uvMinX, resolution.uvMinY)
        GLES20.glUniform2f(uvMaxHandle, resolution.uvMaxX, resolution.uvMaxY)
        when (downscaleFilter) {
            DownscaleFilter.NONE -> Unit

            DownscaleFilter.AREA_4X4 -> {
                val outRawX = if (quarterTurn) outputHeight else outputWidth
                val outRawY = if (quarterTurn) outputWidth else outputHeight
                val stepU = AREA_4X4_SUBPIXEL_STEP * abs(stMatrix[0]) / outRawX.coerceAtLeast(1)
                val stepV = AREA_4X4_SUBPIXEL_STEP * abs(stMatrix[5]) / outRawY.coerceAtLeast(1)
                GLES20.glUniform2f(subpixelStepHandle, stepU, stepV)
            }

            DownscaleFilter.LANCZOS2 -> {
                val outRawX = if (quarterTurn) outputHeight else outputWidth
                val outRawY = if (quarterTurn) outputWidth else outputHeight
                val originX = if (stMatrix[0] >= 0f) stMatrix[12] else stMatrix[12] + stMatrix[0]
                val originY = if (stMatrix[5] >= 0f) stMatrix[13] else stMatrix[13] + stMatrix[5]
                val texelX = (abs(stMatrix[0]) / rawWidth.coerceAtLeast(1)).coerceAtLeast(MIN_TEXEL_STEP)
                val texelY = (abs(stMatrix[5]) / rawHeight.coerceAtLeast(1)).coerceAtLeast(MIN_TEXEL_STEP)
                val invScaleX = (outRawX.toFloat() / rawWidth.coerceAtLeast(1)).coerceIn(MIN_INV_SCALE, 1f)
                val invScaleY = (outRawY.toFloat() / rawHeight.coerceAtLeast(1)).coerceIn(MIN_INV_SCALE, 1f)
                GLES20.glUniform2f(srcOriginHandle, originX, originY)
                GLES20.glUniform2f(texelSizeHandle, texelX, texelY)
                GLES20.glUniform2f(invScaleHandle, invScaleX, invScaleY)
            }
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, EglQuadGeometry.VERTEX_COUNT)
        if (checkErrors) {
            checkGlError("glDrawArrays")
        }
    }

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        requireEgl(eglDisplay != EGL14.EGL_NO_DISPLAY, "eglGetDisplay failed")

        val version = IntArray(2)
        requireEgl(EGL14.eglInitialize(eglDisplay, version, 0, version, 1), "eglInitialize failed")

        val config = chooseEglConfig(eglDisplay)
        val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
        requireEgl(eglContext != EGL14.EGL_NO_CONTEXT, "eglCreateContext failed")

        val surfaceAttribs = intArrayOf(
            EGL14.EGL_WIDTH,
            outputWidth,
            EGL14.EGL_HEIGHT,
            outputHeight,
            EGL14.EGL_NONE,
        )
        eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, config, surfaceAttribs, 0)
        requireEgl(eglSurface != EGL14.EGL_NO_SURFACE, "eglCreatePbufferSurface failed")

        val madeCurrent = EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        requireEgl(madeCurrent, "eglMakeCurrent failed")
    }

    private fun chooseEglConfig(display: EGLDisplay): EGLConfig {
        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE,
            8,
            EGL14.EGL_GREEN_SIZE,
            8,
            EGL14.EGL_BLUE_SIZE,
            8,
            EGL14.EGL_ALPHA_SIZE,
            8,
            EGL14.EGL_RENDERABLE_TYPE,
            EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE,
            EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        val ok = EGL14.eglChooseConfig(display, attribList, 0, configs, 0, 1, numConfigs, 0)
        val chosen = if (ok && numConfigs[0] > 0) configs[0] else null
        return chosen ?: throw IOException("Unable to find RGBA8888 ES2 pbuffer EGLConfig")
    }

    private fun initGl() {
        val fragmentSource = when (downscaleFilter) {
            DownscaleFilter.NONE -> FRAGMENT_SHADER
            DownscaleFilter.LANCZOS2 -> FRAGMENT_SHADER_LANCZOS2
            DownscaleFilter.AREA_4X4 -> FRAGMENT_SHADER_AREA_4X4
        }
        programId = createProgram(VERTEX_SHADER, fragmentSource)
        positionHandle = GLES20.glGetAttribLocation(programId, "aPosition")
        texCoordHandle = GLES20.glGetAttribLocation(programId, "aTextureCoord")
        stMatrixHandle = GLES20.glGetUniformLocation(programId, "uSTMatrix")
        uvMinHandle = GLES20.glGetUniformLocation(programId, "uUvMin")
        uvMaxHandle = GLES20.glGetUniformLocation(programId, "uUvMax")
        requireGl(
            positionHandle >= 0 &&
                texCoordHandle >= 0 &&
                stMatrixHandle >= 0 &&
                uvMinHandle >= 0 &&
                uvMaxHandle >= 0,
            "Shader attribute lookup failed",
        )
        when (downscaleFilter) {
            DownscaleFilter.NONE -> Unit

            DownscaleFilter.AREA_4X4 -> {
                subpixelStepHandle = GLES20.glGetUniformLocation(programId, "uSubpixelStep")
                requireGl(subpixelStepHandle >= 0, "Area filter uniform lookup failed")
            }

            DownscaleFilter.LANCZOS2 -> {
                srcOriginHandle = GLES20.glGetUniformLocation(programId, "uSrcOrigin")
                texelSizeHandle = GLES20.glGetUniformLocation(programId, "uTexelSize")
                invScaleHandle = GLES20.glGetUniformLocation(programId, "uInvScale")
                requireGl(
                    srcOriginHandle >= 0 && texelSizeHandle >= 0 && invScaleHandle >= 0,
                    "Lanczos filter uniform lookup failed",
                )
            }
        }

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        textureId = textures[0]
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S,
            GLES20.GL_CLAMP_TO_EDGE,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T,
            GLES20.GL_CLAMP_TO_EDGE,
        )

        // Private single-program EGL context: bind static pipeline state once instead of per frame.
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_DITHER)
        GLES20.glViewport(0, 0, outputWidth, outputHeight)
        GLES20.glUseProgram(programId)
        vertexBuffer.position(0)
        GLES20.glVertexAttribPointer(
            positionHandle,
            2,
            GLES20.GL_FLOAT,
            false,
            VERTEX_STRIDE_BYTES,
            vertexBuffer,
        )
        GLES20.glEnableVertexAttribArray(positionHandle)
        vertexBuffer.position(2)
        GLES20.glVertexAttribPointer(
            texCoordHandle,
            2,
            GLES20.GL_FLOAT,
            false,
            VERTEX_STRIDE_BYTES,
            vertexBuffer,
        )
        GLES20.glEnableVertexAttribArray(texCoordHandle)
        checkGlError("initGl")
    }

    private fun initSurface() {
        frameThread.start()
        val handler = Handler(frameThread.looper)
        val st = SurfaceTexture(textureId)
        st.setOnFrameAvailableListener(
            {
                synchronized(frameSyncLock) {
                    frameAvailable = true
                    frameSyncLock.notifyAll()
                }
            },
            handler,
        )
        surfaceTexture = st
        outputSurface = Surface(st)
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vertexShader)
        GLES20.glDeleteShader(fragmentShader)
        if (linkStatus[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw IOException("GL program link failed: $log")
        }
        return program
    }

    private fun loadShader(shaderType: Int, source: String): Int {
        val shader = GLES20.glCreateShader(shaderType)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IOException("GL shader compile failed: $log")
        }
        return shader
    }

    private fun requireEgl(condition: Boolean, message: String) {
        if (!condition) {
            throw IOException("$message (eglError=0x${Integer.toHexString(EGL14.eglGetError())})")
        }
    }

    private fun requireGl(condition: Boolean, message: String) {
        if (!condition) {
            throw IOException(message)
        }
    }

    private fun checkGlError(op: String) {
        val error = GLES20.glGetError()
        if (error != GLES20.GL_NO_ERROR) {
            throw IOException("$op failed (glError=0x${Integer.toHexString(error)})")
        }
    }

    override fun close() {
        runCatching { outputSurface?.release() }
        outputSurface = null
        runCatching { surfaceTexture?.release() }
        surfaceTexture = null
        if (frameThread.isAlive) {
            runCatching { frameThread.quitSafely() }
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
                if (textureId != 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
                    textureId = 0
                }
                if (programId != 0) {
                    GLES20.glDeleteProgram(programId)
                    programId = 0
                }
            }
            runCatching {
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT,
                )
            }
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
                eglSurface = EGL14.EGL_NO_SURFACE
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            runCatching { EGL14.eglTerminate(eglDisplay) }
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }

    private companion object {
        const val MATRIX_SIZE = 16
        const val BYTES_PER_FLOAT = 4
        const val BYTES_PER_PIXEL = 4
        const val VERTEX_STRIDE_BYTES = EglQuadGeometry.FLOATS_PER_VERTEX * BYTES_PER_FLOAT
        const val FRAME_WAIT_TIMEOUT_NS = 2_500_000_000L
        const val NANOS_PER_MS = 1_000_000L
        const val AREA_4X4_SUBPIXEL_STEP = 0.125f
        const val MIN_TEXEL_STEP = 1e-6f
        const val MIN_INV_SCALE = 0.5f

        const val VERTEX_SHADER = """
            precision highp float;
            uniform highp mat4 uSTMatrix;
            attribute highp vec4 aPosition;
            attribute highp vec4 aTextureCoord;
            varying highp vec2 vTextureCoord;
            void main() {
                gl_Position = aPosition;
                vTextureCoord = (uSTMatrix * aTextureCoord).xy;
            }
        """

        const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vTextureCoord;
            uniform vec2 uUvMin;
            uniform vec2 uUvMax;
            uniform samplerExternalOES sTexture;
            void main() {
                vec2 uv = clamp(vTextureCoord, uUvMin, uUvMax);
                gl_FragColor = vec4(texture2D(sTexture, uv).rgb, 1.0);
            }
        """

        const val FRAGMENT_SHADER_LANCZOS2 = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vTextureCoord;
            uniform vec2 uUvMin;
            uniform vec2 uUvMax;
            uniform vec2 uSrcOrigin;
            uniform vec2 uTexelSize;
            uniform vec2 uInvScale;
            uniform samplerExternalOES sTexture;

            float lanczos2(float x) {
                float ax = abs(x);
                if (ax < 0.0001) {
                    return 1.0;
                }
                if (ax >= 2.0) {
                    return 0.0;
                }
                float px = 3.14159265 * ax;
                float hpx = 0.5 * px;
                return (sin(px) / px) * (sin(hpx) / hpx);
            }

            vec4 lanczosWeights(float f, float invScale) {
                vec4 w = vec4(
                    lanczos2((-1.0 - f) * invScale),
                    lanczos2((-f) * invScale),
                    lanczos2((1.0 - f) * invScale),
                    lanczos2((2.0 - f) * invScale)
                );
                return w / (w.x + w.y + w.z + w.w);
            }

            vec3 sampleRow(float v, vec4 us, vec4 wx) {
                vec3 c0 = texture2D(sTexture, vec2(us.x, v)).rgb;
                vec3 c1 = texture2D(sTexture, vec2(us.y, v)).rgb;
                vec3 c2 = texture2D(sTexture, vec2(us.z, v)).rgb;
                vec3 c3 = texture2D(sTexture, vec2(us.w, v)).rgb;
                return c0 * wx.x + c1 * wx.y + c2 * wx.z + c3 * wx.w;
            }

            void main() {
                vec2 pos = (vTextureCoord - uSrcOrigin) / uTexelSize - 0.5;
                vec2 base = floor(pos);
                vec2 f = pos - base;
                vec4 wx = lanczosWeights(f.x, uInvScale.x);
                vec4 wy = lanczosWeights(f.y, uInvScale.y);
                vec4 us = clamp(
                    uSrcOrigin.x + (base.x + vec4(-0.5, 0.5, 1.5, 2.5)) * uTexelSize.x,
                    uUvMin.x,
                    uUvMax.x
                );
                vec4 vs = clamp(
                    uSrcOrigin.y + (base.y + vec4(-0.5, 0.5, 1.5, 2.5)) * uTexelSize.y,
                    uUvMin.y,
                    uUvMax.y
                );
                vec3 rgb = sampleRow(vs.x, us, wx) * wy.x
                    + sampleRow(vs.y, us, wx) * wy.y
                    + sampleRow(vs.z, us, wx) * wy.z
                    + sampleRow(vs.w, us, wx) * wy.w;
                gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);
            }
        """

        const val FRAGMENT_SHADER_AREA_4X4 = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vTextureCoord;
            uniform vec2 uUvMin;
            uniform vec2 uUvMax;
            uniform vec2 uSubpixelStep;
            uniform samplerExternalOES sTexture;

            vec3 sampleRow4(float v, vec4 us) {
                return texture2D(sTexture, vec2(us.x, v)).rgb
                    + texture2D(sTexture, vec2(us.y, v)).rgb
                    + texture2D(sTexture, vec2(us.z, v)).rgb
                    + texture2D(sTexture, vec2(us.w, v)).rgb;
            }

            void main() {
                vec4 offsets = vec4(-3.0, -1.0, 1.0, 3.0);
                vec4 us = clamp(vTextureCoord.x + offsets * uSubpixelStep.x, uUvMin.x, uUvMax.x);
                vec4 vs = clamp(vTextureCoord.y + offsets * uSubpixelStep.y, uUvMin.y, uUvMax.y);
                vec3 sum = sampleRow4(vs.x, us)
                    + sampleRow4(vs.y, us)
                    + sampleRow4(vs.z, us)
                    + sampleRow4(vs.w, us);
                gl_FragColor = vec4(sum * 0.0625, 1.0);
            }
        """
    }
}
