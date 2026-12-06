package com.zerolag.livestudio.capture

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
import android.util.Log
import android.view.Surface
import com.zerolag.livestudio.util.CrashReportManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware-agnostic SurfaceTexture + EGL14/GLES20 offscreen frame grabber for ExoPlayer video layers.
 *
 * Replaces ImageReader so vendor-specific YUV/opaque decoder buffer formats (e.g. 0x7fa30c06)
 * are converted by the GPU inside SurfaceTexture -> OES texture -> RGBA FBO -> glReadPixels ->
 * double-buffered ARGB_8888 Bitmaps without ever calling Image.planes or crashing in native JNI.
 */
class VideoGlFrameGrabber(
    private val sourceId: Long,
    initialWidth: Int,
    initialHeight: Int,
    targetFps: Int = DEFAULT_TARGET_FPS,
    private val onSurfaceReady: (Surface) -> Unit,
    private val onFrameBitmapReady: (Bitmap, Int, Int) -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "VideoGlFrameGrabber"
        const val DEFAULT_TARGET_FPS = 30

        internal const val VERTEX_SHADER_SOURCE = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uSTMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition.x, -aPosition.y, 0.0, 1.0);
                vTexCoord = (uSTMatrix * aTexCoord).xy;
            }
        """

        internal const val FRAGMENT_SHADER_SOURCE = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """

        private val QUAD_VERTICES = floatArrayOf(
            // x,    y,    u,   v
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f
        )

        private const val FLOAT_SIZE_BYTES = 4
        private const val TRIANGLE_VERTICES_DATA_STRIDE_BYTES = 4 * FLOAT_SIZE_BYTES

        fun shouldProcessReadback(
            isReleased: Boolean,
            isReadbackInProgress: Boolean,
            nowNs: Long,
            lastReadbackNs: Long,
            minIntervalNs: Long
        ): Boolean {
            if (isReleased || isReadbackInProgress) return false
            if (lastReadbackNs > 0L && (nowNs - lastReadbackNs) < minIntervalNs) return false
            return true
        }
    }

    @Volatile
    var isReleased: Boolean = false
        private set

    @Volatile
    private var targetWidth: Int = ((initialWidth + 1) / 2 * 2).coerceAtLeast(2)

    @Volatile
    private var targetHeight: Int = ((initialHeight + 1) / 2 * 2).coerceAtLeast(2)

    private val minFrameIntervalNs: Long = 1_000_000_000L / targetFps.coerceIn(1, 60)

    private val started = AtomicBoolean(false)
    private val releaseDispatched = AtomicBoolean(false)

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    // EGL / GL state (accessed ONLY on glThread)
    private var eglDisplay: EGLDisplay? = null
    private var eglContext: EGLContext? = null
    private var eglSurface: EGLSurface? = null
    private var programId: Int = 0
    private var aPositionHandle: Int = -1
    private var aTexCoordHandle: Int = -1
    private var uSTMatrixHandle: Int = -1
    private var sTextureHandle: Int = -1
    private var oesTextureId: Int = 0
    private var fboId: Int = 0
    private var fboTextureId: Int = 0
    private var fboWidth: Int = 0
    private var fboHeight: Int = 0

    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null

    private val stMatrix = FloatArray(16)
    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTICES.size * FLOAT_SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_VERTICES)
            position(0)
        }

    // Reusable offscreen readback & double-buffered bitmaps (GL thread only)
    private var readbackBuffer: ByteBuffer? = null
    private var bitmapA: Bitmap? = null
    private var bitmapB: Bitmap? = null
    private var activeBitmap: Bitmap? = null
    private var isReadbackInProgress: Boolean = false
    private var lastReadbackNs: Long = 0L
    private var hasReportedFirstFrame: Boolean = false

    internal fun getGlLooperForTest(): android.os.Looper? = glThread?.looper

    fun markReleased() {
        isReleased = true
    }

    fun start() {
        if (isReleased || !started.compareAndSet(false, true)) return
        val thread = HandlerThread("VideoGLThread-$sourceId").apply { start() }
        val handler = Handler(thread.looper)
        glThread = thread
        glHandler = handler

        handler.post {
            if (isReleased) {
                releaseInternalOnGlThread()
                return@post
            }
            initGlAndSurfaceOnGlThread()
        }
    }

    fun resize(newWidth: Int, newHeight: Int) {
        val evenW = ((newWidth + 1) / 2 * 2).coerceAtLeast(2)
        val evenH = ((newHeight + 1) / 2 * 2).coerceAtLeast(2)
        if (isReleased) return
        if (evenW == targetWidth && evenH == targetHeight) return

        targetWidth = evenW
        targetHeight = evenH

        val handler = glHandler ?: return
        handler.post {
            if (isReleased) return@post
            try {
                val d = eglDisplay
                val c = eglContext
                if (d == null || d === EGL14.EGL_NO_DISPLAY || c == null || c === EGL14.EGL_NO_CONTEXT) return@post
                makeCurrent()
                surfaceTexture?.setDefaultBufferSize(evenW, evenH)
                createOrResizeFboAndBuffers(evenW, evenH)
                Log.i(TAG, "source=$sourceId GL grabber resized ${evenW}x${evenH}")
            } catch (t: Throwable) {
                Log.e(TAG, "source=$sourceId GL resize error: ${t.message}", t)
                handleGlFailure("GL resize failed: ${t.message}")
            }
        }
    }

    fun release() {
        isReleased = true
        if (!releaseDispatched.compareAndSet(false, true)) return

        val handler = glHandler
        if (handler != null && glThread?.isAlive == true) {
            try {
                surfaceTexture?.setOnFrameAvailableListener(null)
            } catch (_: Throwable) {}
            handler.post {
                releaseInternalOnGlThread()
            }
        } else {
            releaseInternalOnGlThread()
        }
    }

    private fun initGlAndSurfaceOnGlThread() {
        try {
            val w = targetWidth
            val h = targetHeight

            initEglContext()
            makeCurrent()
            createGlProgram()
            createOesSurfaceTexture(w, h)
            createOrResizeFboAndBuffers(w, h)

            CrashReportManager.recordBreadcrumb(TAG, "source=$sourceId GL grabber init ${w}x${h}")

            if (isReleased) {
                releaseInternalOnGlThread()
                return
            }

            val readySurface = surface ?: throw IllegalStateException("Surface creation failed")
            onSurfaceReady(readySurface)
        } catch (t: Throwable) {
            Log.e(TAG, "source=$sourceId GL init failed: ${t.message}", t)
            handleGlFailure("GL init failed: ${t.message}")
        }
    }

    private fun initEglContext() {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == null || display === EGL14.EGL_NO_DISPLAY) {
            throw IllegalStateException("eglGetDisplay failed")
        }
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
            throw IllegalStateException("eglInitialize failed (err=0x${Integer.toHexString(EGL14.eglGetError())})")
        }
        eglDisplay = display

        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribList, 0, configs, 0, configs.size, numConfigs, 0) ||
            numConfigs[0] <= 0 || configs[0] == null
        ) {
            throw IllegalStateException("eglChooseConfig failed")
        }

        val pbufferAttribs = intArrayOf(
            EGL14.EGL_WIDTH, 1,
            EGL14.EGL_HEIGHT, 1,
            EGL14.EGL_NONE
        )
        val pbuffer = EGL14.eglCreatePbufferSurface(display, configs[0], pbufferAttribs, 0)
        if (pbuffer == null || pbuffer === EGL14.EGL_NO_SURFACE) {
            throw IllegalStateException("eglCreatePbufferSurface failed")
        }
        eglSurface = pbuffer

        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
            EGL14.EGL_NONE
        )
        val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
        if (context == null || context === EGL14.EGL_NO_CONTEXT) {
            throw IllegalStateException("eglCreateContext failed")
        }
        eglContext = context
    }

    private fun makeCurrent() {
        val d = eglDisplay
        val s = eglSurface
        val c = eglContext
        if (d == null || s == null || c == null || !EGL14.eglMakeCurrent(d, s, s, c)) {
            throw IllegalStateException("eglMakeCurrent failed (err=0x${Integer.toHexString(EGL14.eglGetError())})")
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) {
            throw IllegalStateException("glCreateShader failed for type=$type")
        }
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val infoLog = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("Shader compile error ($type): $infoLog")
        }
        return shader
    }

    private fun createGlProgram() {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER_SOURCE)
        val fs = try {
            compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER_SOURCE)
        } catch (t: Throwable) {
            GLES20.glDeleteShader(vs)
            throw t
        }
        val program = GLES20.glCreateProgram()
        if (program == 0) {
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            throw IllegalStateException("glCreateProgram failed")
        }
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (linkStatus[0] != GLES20.GL_TRUE) {
            val infoLog = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw IllegalStateException("Program link failed: $infoLog")
        }
        programId = program
        aPositionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        aTexCoordHandle = GLES20.glGetAttribLocation(program, "aTexCoord")
        uSTMatrixHandle = GLES20.glGetUniformLocation(program, "uSTMatrix")
        sTextureHandle = GLES20.glGetUniformLocation(program, "sTexture")
    }

    private fun createOesSurfaceTexture(width: Int, height: Int) {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        val texId = textures[0]
        if (texId == 0) {
            throw IllegalStateException("glGenTextures failed for OES texture")
        }
        oesTextureId = texId
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

        val st = SurfaceTexture(texId).apply {
            setDefaultBufferSize(width, height)
            setOnFrameAvailableListener({
                onFrameAvailableOnGlThread()
            }, glHandler)
        }
        surfaceTexture = st
        surface = Surface(st)
    }

    private fun createOrResizeFboAndBuffers(width: Int, height: Int) {
        if (fboId != 0 && fboWidth == width && fboHeight == height) return

        deleteFboResources()

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        val colorTex = texIds[0]
        if (colorTex == 0) throw IllegalStateException("glGenTextures failed for FBO")
        fboTextureId = colorTex

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, colorTex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_RGBA,
            width,
            height,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            null
        )
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)

        val fbos = IntArray(1)
        GLES20.glGenFramebuffers(1, fbos, 0)
        val fbo = fbos[0]
        if (fbo == 0) throw IllegalStateException("glGenFramebuffers failed")
        fboId = fbo

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            colorTex,
            0
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            throw IllegalStateException("FBO incomplete status=0x${Integer.toHexString(status)}")
        }

        fboWidth = width
        fboHeight = height

        val requiredBytes = width * height * 4
        if (readbackBuffer == null || readbackBuffer!!.capacity() < requiredBytes) {
            readbackBuffer = ByteBuffer.allocateDirect(requiredBytes).order(ByteOrder.nativeOrder())
        }
        // Reset bitmaps cleanly so double buffers match new dimensions on next readback
        bitmapA = null
        bitmapB = null
        activeBitmap = null
    }

    private fun onFrameAvailableOnGlThread() {
        if (isReleased) return
        val st = surfaceTexture ?: return
        try {
            makeCurrent()
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)

            val nowNs = System.nanoTime()
            if (!shouldProcessReadback(
                    isReleased = isReleased,
                    isReadbackInProgress = isReadbackInProgress,
                    nowNs = nowNs,
                    lastReadbackNs = lastReadbackNs,
                    minIntervalNs = minFrameIntervalNs
                )
            ) {
                return
            }

            isReadbackInProgress = true
            try {
                val width = fboWidth
                val height = fboHeight
                if (width <= 0 || height <= 0 || fboId == 0 || programId == 0 || isReleased) return

                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
                GLES20.glViewport(0, 0, width, height)
                GLES20.glDisable(GLES20.GL_CULL_FACE)
                GLES20.glDisable(GLES20.GL_DEPTH_TEST)

                GLES20.glUseProgram(programId)

                vertexBuffer.position(0)
                GLES20.glVertexAttribPointer(
                    aPositionHandle,
                    2,
                    GLES20.GL_FLOAT,
                    false,
                    TRIANGLE_VERTICES_DATA_STRIDE_BYTES,
                    vertexBuffer
                )
                GLES20.glEnableVertexAttribArray(aPositionHandle)

                vertexBuffer.position(2)
                GLES20.glVertexAttribPointer(
                    aTexCoordHandle,
                    2,
                    GLES20.GL_FLOAT,
                    false,
                    TRIANGLE_VERTICES_DATA_STRIDE_BYTES,
                    vertexBuffer
                )
                GLES20.glEnableVertexAttribArray(aTexCoordHandle)

                GLES20.glUniformMatrix4fv(uSTMatrixHandle, 1, false, stMatrix, 0)

                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
                GLES20.glUniform1i(sTextureHandle, 0)

                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                GLES20.glDisableVertexAttribArray(aPositionHandle)
                GLES20.glDisableVertexAttribArray(aTexCoordHandle)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

                val buf = readbackBuffer ?: return
                buf.clear()
                GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

                if (isReleased) return

                val targetBmp = acquireNextBitmap(width, height)
                if (isReleased || targetBmp.isRecycled) return

                buf.rewind()
                targetBmp.copyPixelsFromBuffer(buf)
                activeBitmap = targetBmp
                lastReadbackNs = nowNs

                if (!hasReportedFirstFrame) {
                    hasReportedFirstFrame = true
                    CrashReportManager.recordBreadcrumb(TAG, "source=$sourceId first frame ${width}x${height}")
                }
                if (!isReleased) {
                    onFrameBitmapReady(targetBmp, width, height)
                }
            } finally {
                isReadbackInProgress = false
            }
        } catch (t: Throwable) {
            Log.e(TAG, "source=$sourceId GL frame error: ${t.message}", t)
            handleGlFailure("GL frame draw/readback error: ${t.message}")
        }
    }

    private fun acquireNextBitmap(width: Int, height: Int): Bitmap {
        val candidate = if (activeBitmap === bitmapA) bitmapB else bitmapA
        if (candidate != null && !candidate.isRecycled && candidate.width == width && candidate.height == height) {
            return candidate
        }
        val created = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        if (activeBitmap === bitmapA) {
            bitmapB = created
        } else {
            bitmapA = created
        }
        return created
    }

    private fun handleGlFailure(reason: String) {
        if (isReleased) return
        onError(reason)
    }

    private fun deleteFboResources() {
        try {
            if (fboId != 0) {
                GLES20.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
                fboId = 0
            }
        } catch (_: Throwable) {}
        try {
            if (fboTextureId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(fboTextureId), 0)
                fboTextureId = 0
            }
        } catch (_: Throwable) {}
        fboWidth = 0
        fboHeight = 0
    }

    private fun releaseInternalOnGlThread() {
        try {
            val d = eglDisplay
            val c = eglContext
            val s = eglSurface
            if (d != null && d !== EGL14.EGL_NO_DISPLAY &&
                c != null && c !== EGL14.EGL_NO_CONTEXT &&
                s != null && s !== EGL14.EGL_NO_SURFACE
            ) {
                try {
                    EGL14.eglMakeCurrent(d, s, s, c)
                } catch (_: Throwable) {}
            }

            try {
                surfaceTexture?.setOnFrameAvailableListener(null)
            } catch (_: Throwable) {}
            try {
                surface?.release()
            } catch (_: Throwable) {}
            surface = null
            try {
                surfaceTexture?.release()
            } catch (_: Throwable) {}
            surfaceTexture = null

            deleteFboResources()

            try {
                if (oesTextureId != 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
                    oesTextureId = 0
                }
            } catch (_: Throwable) {}
            try {
                if (programId != 0) {
                    GLES20.glDeleteProgram(programId)
                    programId = 0
                }
            } catch (_: Throwable) {}

            if (d != null && d !== EGL14.EGL_NO_DISPLAY) {
                try {
                    EGL14.eglMakeCurrent(
                        d,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT
                    )
                } catch (_: Throwable) {}
                if (s != null && s !== EGL14.EGL_NO_SURFACE) {
                    try {
                        EGL14.eglDestroySurface(d, s)
                    } catch (_: Throwable) {}
                    eglSurface = null
                }
                if (c != null && c !== EGL14.EGL_NO_CONTEXT) {
                    try {
                        EGL14.eglDestroyContext(d, c)
                    } catch (_: Throwable) {}
                    eglContext = null
                }
                try {
                    EGL14.eglTerminate(d)
                } catch (_: Throwable) {}
                eglDisplay = null
            }
        } catch (t: Throwable) {
            Log.w(TAG, "source=$sourceId GL cleanup warning: ${t.message}")
        } finally {
            activeBitmap = null
            bitmapA = null
            bitmapB = null
            readbackBuffer = null
            try {
                glThread?.quitSafely()
            } catch (_: Throwable) {}
            glThread = null
            glHandler = null
        }
    }
}
