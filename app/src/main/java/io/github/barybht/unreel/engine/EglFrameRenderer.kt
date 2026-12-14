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
     * bilinear crop inset when the decoded buffer is padded beyond `[rawWidth] x [rawHeight]`.
     *
     * Without this, a 100%-scale export of padded frames (e.g. `1348x1078` in `1360x1088` or
     * `1080x1920` in `1088x1920`) stretches `dim - 2` texels across `dim` pixels and blurs
     * interior pixels with a half-texel shift. Outer pixel centers remain 0.5 texels inside the
     * visible crop, so zero padding bleed occurs.
     */
    fun unshrinkSurfaceTransformMatrix(stMatrix: FloatArray, rawWidth: Int, rawHeight: Int): Boolean {
        if (stMatrix.size < MATRIX_ELEMENTS || rawWidth <= 2 || rawHeight <= 2) return false
        if (abs(stMatrix[1]) > AXIS_EPS || abs(stMatrix[4]) > AXIS_EPS) return false

        var modified = false
        unshrinkAxis(stMatrix[0], stMatrix[12], rawWidth)?.let { (newScale, newOffset) ->
            stMatrix[0] = newScale
            stMatrix[12] = newOffset
            modified = true
        }
        unshrinkAxis(stMatrix[5], stMatrix[13], rawHeight)?.let { (newScale, newOffset) ->
            stMatrix[5] = newScale
            stMatrix[13] = newOffset
            modified = true
        }
        return modified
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
 * `SurfaceTexture`'s 1-texel crop shrink at 1:1 scale, and enables 4-tap supersampling when
 * downscaling strongly (<= 55% of source resolution).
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
    private val useSupersampling = maxOf(
        rotatedWidth.toFloat() / outputWidth.coerceAtLeast(1).toFloat(),
        rotatedHeight.toFloat() / outputHeight.coerceAtLeast(1).toFloat(),
    ) >= SUPERSAMPLE_DOWNSCALE_THRESHOLD

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var programId: Int = 0
    private var textureId: Int = 0
    private var positionHandle: Int = -1
    private var texCoordHandle: Int = -1
    private var stMatrixHandle: Int = -1
    private var halfPixelStepHandle: Int = -1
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
        val unshrunk = EglQuadGeometry.unshrinkSurfaceTransformMatrix(stMatrix, rawWidth, rawHeight)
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
                    "EGL_FRAME0 raw=%dx%d out=%dx%d rot=%d supersample=%b unshrunk=%b ds=%s " +
                        "stRaw=(%.5f,%.5f,%.5f,%.5f) stUsed=(%.5f,%.5f,%.5f,%.5f)",
                    rawWidth,
                    rawHeight,
                    outputWidth,
                    outputHeight,
                    normalizedRotation,
                    useSupersampling,
                    unshrunk,
                    dataSpaceHex,
                    rawSx,
                    rawOx,
                    rawSy,
                    rawOy,
                    stMatrix[0],
                    stMatrix[12],
                    stMatrix[5],
                    stMatrix[13],
                ),
            )
        }
        drawFrame(checkErrors)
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

    private fun drawFrame(checkErrors: Boolean) {
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniformMatrix4fv(stMatrixHandle, 1, false, stMatrix, 0)
        if (useSupersampling && halfPixelStepHandle >= 0) {
            val uDivisor = if (quarterTurn) outputHeight else outputWidth
            val vDivisor = if (quarterTurn) outputWidth else outputHeight
            val stepU = SUBPIXEL_TAP_OFFSET * abs(stMatrix[0]) / uDivisor.coerceAtLeast(1)
            val stepV = SUBPIXEL_TAP_OFFSET * abs(stMatrix[5]) / vDivisor.coerceAtLeast(1)
            GLES20.glUniform2f(halfPixelStepHandle, stepU, stepV)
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
        val fragmentSource = if (useSupersampling) FRAGMENT_SHADER_SUPERSAMPLE else FRAGMENT_SHADER
        programId = createProgram(VERTEX_SHADER, fragmentSource)
        positionHandle = GLES20.glGetAttribLocation(programId, "aPosition")
        texCoordHandle = GLES20.glGetAttribLocation(programId, "aTextureCoord")
        stMatrixHandle = GLES20.glGetUniformLocation(programId, "uSTMatrix")
        if (useSupersampling) {
            halfPixelStepHandle = GLES20.glGetUniformLocation(programId, "uHalfPixelStep")
        }
        requireGl(positionHandle >= 0 && texCoordHandle >= 0 && stMatrixHandle >= 0, "Shader attribute lookup failed")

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
        const val SUPERSAMPLE_DOWNSCALE_THRESHOLD = 1.8f
        const val SUBPIXEL_TAP_OFFSET = 0.25f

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
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTextureCoord);
            }
        """

        const val FRAGMENT_SHADER_SUPERSAMPLE = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vTextureCoord;
            uniform vec2 uHalfPixelStep;
            uniform samplerExternalOES sTexture;
            void main() {
                vec2 d = uHalfPixelStep;
                vec4 c0 = texture2D(sTexture, vTextureCoord + vec2(-d.x, -d.y));
                vec4 c1 = texture2D(sTexture, vTextureCoord + vec2( d.x, -d.y));
                vec4 c2 = texture2D(sTexture, vTextureCoord + vec2(-d.x,  d.y));
                vec4 c3 = texture2D(sTexture, vTextureCoord + vec2( d.x,  d.y));
                gl_FragColor = (c0 + c1 + c2 + c3) * 0.25;
            }
        """
    }
}
