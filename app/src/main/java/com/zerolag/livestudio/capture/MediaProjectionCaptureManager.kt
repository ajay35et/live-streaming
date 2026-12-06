package com.zerolag.livestudio.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.WindowManager

class MediaProjectionCaptureManager(private val context: Context) {

    private val displayManager by lazy {
        context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    }
    private var displayListener: DisplayManager.DisplayListener? = null
    private val captureLock = Any()

    @Volatile private var activeMediaProjection: MediaProjection? = null
    @Volatile private var virtualDisplay: VirtualDisplay? = null
    @Volatile private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var projectionCallback: MediaProjection.Callback? = null

    @Volatile private var currentWidth = 0
    @Volatile private var currentHeight = 0
    @Volatile private var currentDensity = 0
    @Volatile private var currentDisplayRotation = -1
    @Volatile private var captureGeneration = 0L
    private var currentResolutionName = "720p"
    private var isPortraitStream = false
    private var matchDisplayOrientation = false

    @Volatile var lastNormalizedWidth: Int = 0
        private set
    @Volatile var lastNormalizedHeight: Int = 0
        private set
    @Volatile var isCapturedContentVisible: Boolean = true
        private set
    @Volatile var capturedRegionWidth: Int = 0
        private set
    @Volatile var capturedRegionHeight: Int = 0
        private set

    private var capturedBitmap: Bitmap? = null
    private var paddedBuffer: Bitmap? = null
    private var blitCanvas: Canvas? = null
    private var normalizedBitmap: Bitmap? = null
    private val rotateMatrix = Matrix()
    private var lastLoggedRotation: Int = -1
    private var consecutiveFrameErrors = 0

    var callbackCount = 0L
        private set
    var blackFrameCount = 0L
        private set
    var lastFrameTimeMs = 0L
        private set
    var capturedFps = 0
        private set

    private var frameCountWindow = 0
    private var windowStartMs = SystemClock.elapsedRealtime()

    private var frameCallback: ((Bitmap) -> Unit)? = null
    private var errorCallback: ((String, Boolean) -> Unit)? = null
    private var systemStoppedCallback: (() -> Unit)? = null

    companion object {
        private const val TAG = "MediaProjectionCapture"

        fun calculateRequiredRotation(
            bitmapWidth: Int,
            bitmapHeight: Int,
            displayRotation: Int,
            targetIsLandscape: Boolean
        ): Int {
            val bitmapIsLandscape = bitmapWidth >= bitmapHeight

            return if (targetIsLandscape) {
                // Stream target is LANDSCAPE (gaming)
                if (bitmapIsLandscape) {
                    // Already landscape buffer. Only flip 180 if device is upside-down.
                    if (displayRotation == Surface.ROTATION_180) 180 else 0
                } else {
                    // Captured buffer is portrait; normalize sideways gameplay using actual display rotation.
                    when (displayRotation) {
                        Surface.ROTATION_90 -> 270
                        Surface.ROTATION_270 -> 90
                        Surface.ROTATION_180 -> 180
                        Surface.ROTATION_0 -> 0
                        else -> 0
                    }
                }
            } else {
                // Stream target is PORTRAIT
                if (!bitmapIsLandscape) {
                    if (displayRotation == Surface.ROTATION_180) 180 else 0
                } else {
                    when (displayRotation) {
                        Surface.ROTATION_90 -> 90
                        Surface.ROTATION_270 -> 270
                        Surface.ROTATION_180 -> 180
                        Surface.ROTATION_0 -> 0
                        else -> 0
                    }
                }
            }
        }

        fun shouldRefreshCapturePipeline(
            currentWidth: Int,
            currentHeight: Int,
            currentDensity: Int,
            currentDisplayRotation: Int,
            newWidth: Int,
            newHeight: Int,
            newDensity: Int,
            newDisplayRotation: Int
        ): Boolean {
            return currentWidth != newWidth ||
                currentHeight != newHeight ||
                currentDensity != newDensity ||
                currentDisplayRotation != newDisplayRotation
        }
    }

    fun getPhysicalDisplaySize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val bounds = wm.maximumWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            } catch (_: Exception) {}
        }
        val defaultDisplay = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        defaultDisplay?.getRealMetrics(metrics) ?: run {
            val resMetrics = context.resources.displayMetrics
            metrics.widthPixels = resMetrics.widthPixels
            metrics.heightPixels = resMetrics.heightPixels
        }
        return metrics.widthPixels.coerceAtLeast(1) to metrics.heightPixels.coerceAtLeast(1)
    }

    private fun currentRotation(): Int {
        return displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
    }

    private fun computeCaptureDimensions(): Triple<Int, Int, Int> {
        val (physW, physH) = getPhysicalDisplaySize()
        val defaultDisplay = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        defaultDisplay?.getRealMetrics(metrics) ?: run {
            metrics.densityDpi = context.resources.displayMetrics.densityDpi
        }
        val screenWidth = if (capturedRegionWidth > 0 && capturedRegionHeight > 0) capturedRegionWidth else physW
        val screenHeight = if (capturedRegionWidth > 0 && capturedRegionHeight > 0) capturedRegionHeight else physH
        val densityDpi = metrics.densityDpi.coerceAtLeast(DisplayMetrics.DENSITY_MEDIUM)

        val targetMaxDim = when (currentResolutionName) {
            "1080p" -> 1920
            "720p" -> 1280
            "480p" -> 854
            else -> 1280
        }

        val longDim = maxOf(screenWidth, screenHeight)
        val shortDim = minOf(screenWidth, screenHeight)
        val nativeAspect = longDim.toFloat() / shortDim.toFloat().coerceAtLeast(1f)

        val capturePortrait = if (matchDisplayOrientation) {
            screenHeight > screenWidth
        } else {
            isPortraitStream
        }
        val (w, h) = if (!capturePortrait) {
            // Landscape capture buffer
            val targetW = targetMaxDim
            val targetH = (((targetMaxDim / nativeAspect).toInt() / 2) * 2).coerceAtLeast(240)
            targetW to targetH
        } else {
            // Portrait capture buffer
            val targetH = targetMaxDim
            val targetW = (((targetMaxDim / nativeAspect).toInt() / 2) * 2).coerceAtLeast(240)
            targetW to targetH
        }

        return Triple(w, h, densityDpi)
    }

    private fun normalizeBitmap(src: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return src
        val newWidth = if (degrees == 90 || degrees == 270) src.height else src.width
        val newHeight = if (degrees == 90 || degrees == 270) src.width else src.height

        var normBmp = normalizedBitmap
        if (normBmp == null || normBmp.isRecycled || normBmp.width != newWidth || normBmp.height != newHeight) {
            normBmp?.recycle()
            normBmp = Bitmap.createBitmap(newWidth, newHeight, Bitmap.Config.ARGB_8888)
            normalizedBitmap = normBmp
        }

        val canvas = Canvas(normBmp)
        rotateMatrix.reset()
        rotateMatrix.postRotate(degrees.toFloat(), src.width / 2f, src.height / 2f)
        if (degrees == 90 || degrees == 270) {
            rotateMatrix.postTranslate((newWidth - src.width) / 2f, (newHeight - src.height) / 2f)
        }
        canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        canvas.drawBitmap(src, rotateMatrix, null)
        return normBmp
    }

    private fun checkAndResizeForDisplayChange() {
        synchronized(captureLock) {
            val vd = virtualDisplay ?: return
            val activeHandler = handler ?: return
            val (width, height, densityDpi) = computeCaptureDimensions()
            val rotation = currentRotation()
            if (width <= 0 || height <= 0) return

            if (!shouldRefreshCapturePipeline(
                    currentWidth = currentWidth,
                    currentHeight = currentHeight,
                    currentDensity = currentDensity,
                    currentDisplayRotation = currentDisplayRotation,
                    newWidth = width,
                    newHeight = height,
                    newDensity = densityDpi,
                    newDisplayRotation = rotation
                )
            ) {
                return
            }

            Log.i(
                TAG,
                "Display state changed: updating single VirtualDisplay ${currentWidth}x${currentHeight} (rot=$currentDisplayRotation) -> ${width}x${height} (${densityDpi}dpi, rot=$rotation)"
            )

            currentWidth = width
            currentHeight = height
            currentDensity = densityDpi
            currentDisplayRotation = rotation
            val nextGeneration = ++captureGeneration

            try {
                val oldReader = imageReader
                val newReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
                imageReader = newReader
                newReader.setOnImageAvailableListener(createImageListener(width, height, nextGeneration), activeHandler)

                vd.setSurface(newReader.surface)
                vd.resize(width, height, densityDpi)
                try {
                    oldReader?.setOnImageAvailableListener(null, null)
                } catch (_: Exception) {}
                try {
                    oldReader?.close()
                } catch (closeEx: Exception) {
                    Log.w(TAG, "Warning closing previous ImageReader: ${closeEx.message}")
                }
            } catch (e: Exception) {
                val msg = "Failed to reconfigure screen capture on rotation: ${e.message ?: "unknown error"}"
                Log.e(TAG, msg, e)
                errorCallback?.invoke(msg, false)
            }
        }
    }

    fun startScreenCapture(
        mediaProjection: MediaProjection,
        resolutionName: String = "720p",
        isPortraitStream: Boolean = false,
        matchDisplayOrientation: Boolean = false,
        onCaptureError: ((message: String, fatal: Boolean) -> Unit)? = null,
        onProjectionStoppedBySystem: (() -> Unit)? = null,
        onFrameCaptured: (Bitmap) -> Unit
    ) {
        synchronized(captureLock) {
            this.frameCallback = onFrameCaptured
            this.errorCallback = onCaptureError
            this.systemStoppedCallback = onProjectionStoppedBySystem
            this.currentResolutionName = resolutionName
            this.isPortraitStream = isPortraitStream
            this.matchDisplayOrientation = matchDisplayOrientation

            // Re-use active VirtualDisplay for the SAME MediaProjection instance (prevents Android 14+ SecurityException)
            if (activeMediaProjection == mediaProjection && virtualDisplay != null) {
                checkAndResizeForDisplayChange()
                return
            }

            stopScreenCapture()

            val (width, height, densityDpi) = computeCaptureDimensions()
            val rotation = currentRotation()

            activeMediaProjection = mediaProjection
            currentWidth = width
            currentHeight = height
            currentDensity = densityDpi
            currentDisplayRotation = rotation
            val initialGeneration = ++captureGeneration
            consecutiveFrameErrors = 0

            val thread = HandlerThread("ScreenCaptureThread").apply { start() }
            val captureHandler = Handler(thread.looper)
            handlerThread = thread
            handler = captureHandler

            projectionCallback = object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "MediaProjection session onStop triggered by system.")
                    val stopCb = systemStoppedCallback
                    stopScreenCapture()
                    if (stopCb != null) {
                        stopCb.invoke()
                    } else {
                        errorCallback?.invoke("Screen capture permission stopped by system.", false)
                    }
                }

                override fun onCapturedContentResize(width: Int, height: Int) {
                    if (width > 0 && height > 0) {
                        Log.i(TAG, "DIAGNOSTICS: MediaProjection onCapturedContentResize(${width}x${height})")
                        capturedRegionWidth = width
                        capturedRegionHeight = height
                        checkAndResizeForDisplayChange()
                    }
                }

                override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                    isCapturedContentVisible = isVisible
                    Log.i(TAG, "DIAGNOSTICS: MediaProjection onCapturedContentVisibilityChanged(isVisible=$isVisible)")
                }
            }
            try {
                mediaProjection.registerCallback(projectionCallback!!, captureHandler)
            } catch (e: Exception) {
                val msg = "Failed to register MediaProjection callback: ${e.message}"
                Log.e(TAG, msg, e)
                errorCallback?.invoke(msg, false)
            }

            // Register display listener to dynamically handle rotation (ROTATION_0/90/180/270)
            if (displayListener == null) {
                displayListener = object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) {}
                    override fun onDisplayRemoved(displayId: Int) {}
                    override fun onDisplayChanged(displayId: Int) {
                        if (displayId == Display.DEFAULT_DISPLAY) {
                            checkAndResizeForDisplayChange()
                        }
                    }
                }
                try {
                    displayManager.registerDisplayListener(displayListener, captureHandler)
                } catch (e: Exception) {
                    val msg = "Failed to register DisplayListener: ${e.message}"
                    Log.e(TAG, msg, e)
                    errorCallback?.invoke(msg, false)
                }
            }

            try {
                val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
                reader.setOnImageAvailableListener(createImageListener(width, height, initialGeneration), captureHandler)
                imageReader = reader

                virtualDisplay = mediaProjection.createVirtualDisplay(
                    "ZeroLagLiveStudioScreen",
                    width,
                    height,
                    densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR or DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC,
                    reader.surface,
                    null,
                    captureHandler
                )
                if (virtualDisplay == null) {
                    val msg = "VirtualDisplay creation returned null."
                    Log.e(TAG, msg)
                    errorCallback?.invoke(msg, true)
                } else {
                    Log.i(TAG, "MediaProjection VirtualDisplay created (${width}x${height}, rotation=$rotation, gen=$initialGeneration)")
                }
            } catch (e: Exception) {
                val msg = "MediaProjection createVirtualDisplay failed: ${e.message ?: "unknown error"}"
                Log.e(TAG, msg, e)
                errorCallback?.invoke(msg, true)
                stopScreenCapture()
            }
        }
    }

    private fun createImageListener(expectedWidth: Int, expectedHeight: Int, generation: Long) =
        ImageReader.OnImageAvailableListener { reader ->
            // Reject callbacks from stale ImageReaders or superseded rotation generations
            if (reader !== imageReader || generation != captureGeneration) {
                try {
                    reader.acquireLatestImage()?.close()
                } catch (_: Exception) {}
                return@OnImageAvailableListener
            }

            val image = try {
                reader.acquireLatestImage()
            } catch (e: Exception) {
                Log.w(TAG, "acquireLatestImage error: ${e.message}")
                null
            } ?: return@OnImageAvailableListener

            try {
                if (reader !== imageReader || generation != captureGeneration) {
                    return@OnImageAvailableListener
                }

                // Self-heal if display rotated before DisplayListener callback arrived
                val displayRotation = currentRotation()
                if (displayRotation != currentDisplayRotation) {
                    handler?.post { checkAndResizeForDisplayChange() }
                }

                val imgW = image.width.coerceAtLeast(1)
                val imgH = image.height.coerceAtLeast(1)
                if (imgW != expectedWidth || imgH != expectedHeight) {
                    Log.w(TAG, "Skipping mismatched ImageReader buffer ${imgW}x${imgH} (expected ${expectedWidth}x${expectedHeight})")
                    return@OnImageAvailableListener
                }

                callbackCount++
                val now = SystemClock.elapsedRealtime()
                lastFrameTimeMs = now

                frameCountWindow++
                if (now - windowStartMs >= 1000) {
                    capturedFps = frameCountWindow
                    frameCountWindow = 0
                    windowStartMs = now
                }

                val planes = image.planes
                if (planes.isEmpty()) return@OnImageAvailableListener
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride.coerceAtLeast(1)
                val rowStride = planes[0].rowStride
                val rowPadding = (rowStride - pixelStride * imgW).coerceAtLeast(0)
                val paddedWidth = imgW + rowPadding / pixelStride

                var targetBmp = capturedBitmap
                if (targetBmp == null || targetBmp.isRecycled || targetBmp.width != imgW || targetBmp.height != imgH) {
                    targetBmp?.recycle()
                    targetBmp = Bitmap.createBitmap(imgW, imgH, Bitmap.Config.ARGB_8888)
                    capturedBitmap = targetBmp
                }

                buffer.rewind()
                if (rowPadding == 0) {
                    targetBmp.copyPixelsFromBuffer(buffer)
                } else {
                    if (paddedBuffer == null || paddedBuffer!!.isRecycled || paddedBuffer!!.width != paddedWidth || paddedBuffer!!.height != imgH) {
                        paddedBuffer?.recycle()
                        paddedBuffer = Bitmap.createBitmap(paddedWidth, imgH, Bitmap.Config.ARGB_8888)
                        blitCanvas = Canvas()
                    }
                    paddedBuffer!!.copyPixelsFromBuffer(buffer)
                    blitCanvas?.setBitmap(targetBmp)
                    val srcRect = Rect(0, 0, imgW, imgH)
                    val dstRect = Rect(0, 0, imgW, imgH)
                    blitCanvas?.drawBitmap(paddedBuffer!!, srcRect, dstRect, null)
                }

                if (isBitmapBlack(targetBmp, imgW, imgH)) {
                    blackFrameCount++
                }

                // Single authoritative rotation normalization stage
                val targetIsLandscape = if (matchDisplayOrientation) {
                    imgW >= imgH
                } else {
                    !isPortraitStream
                }
                val requiredRotation = calculateRequiredRotation(
                    bitmapWidth = targetBmp.width,
                    bitmapHeight = targetBmp.height,
                    displayRotation = displayRotation,
                    targetIsLandscape = targetIsLandscape
                )

                val outBmp = if (requiredRotation != 0) {
                    normalizeBitmap(targetBmp, requiredRotation)
                } else {
                    targetBmp
                }

                lastNormalizedWidth = outBmp.width
                lastNormalizedHeight = outBmp.height
                consecutiveFrameErrors = 0

                if (callbackCount == 1L || callbackCount % 100L == 0L || lastLoggedRotation != displayRotation) {
                    lastLoggedRotation = displayRotation
                    Log.i(
                        TAG,
                        "DIAGNOSTICS: DisplayRotation=$displayRotation (${displayRotation * 90}°), CapturedBitmap=${targetBmp.width}x${targetBmp.height}, NormalizedBitmap=${outBmp.width}x${outBmp.height}, RequiredRotation=$requiredRotation, TargetIsLandscape=${!isPortraitStream}, Gen=$generation"
                    )
                }

                frameCallback?.invoke(outBmp)
            } catch (e: Exception) {
                consecutiveFrameErrors++
                val msg = "Screen capture frame error: ${e.message ?: "unknown error"}"
                Log.e(TAG, msg, e)
                if (consecutiveFrameErrors == 1 || consecutiveFrameErrors % 30 == 0) {
                    errorCallback?.invoke(msg, false)
                }
            } finally {
                try {
                    image.close()
                } catch (_: Exception) {}
            }
        }

    private fun isBitmapBlack(bmp: Bitmap, w: Int, h: Int): Boolean {
        return try {
            val centerPixel = bmp.getPixel(w / 2, h / 2)
            val cornerPixel = bmp.getPixel((w / 10).coerceAtMost(10), (h / 10).coerceAtMost(10))
            (centerPixel and 0x00FFFFFF) == 0 && (cornerPixel and 0x00FFFFFF) == 0
        } catch (e: Exception) {
            false
        }
    }

    fun isCapturing(): Boolean = virtualDisplay != null

    fun stopScreenCapture() {
        synchronized(captureLock) {
            captureGeneration++
            try {
                projectionCallback?.let { cb ->
                    activeMediaProjection?.unregisterCallback(cb)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unregister MediaProjection.Callback warning: ${e.message}")
            }
            try {
                displayListener?.let { displayManager.unregisterDisplayListener(it) }
            } catch (e: Exception) {
                Log.w(TAG, "Unregister DisplayListener warning: ${e.message}")
            }
            displayListener = null
            try {
                imageReader?.setOnImageAvailableListener(null, null)
            } catch (_: Exception) {}
            try {
                virtualDisplay?.release()
                imageReader?.close()
                handlerThread?.quitSafely()
            } catch (e: Exception) {
                Log.w(TAG, "Stop screen capture error: ${e.message}")
            }
            capturedBitmap?.recycle()
            capturedBitmap = null
            normalizedBitmap?.recycle()
            normalizedBitmap = null
            paddedBuffer?.recycle()
            paddedBuffer = null
            blitCanvas = null
            virtualDisplay = null
            imageReader = null
            handlerThread = null
            handler = null
            activeMediaProjection = null
            projectionCallback = null
            currentWidth = 0
            currentHeight = 0
            currentDensity = 0
            currentDisplayRotation = -1
            lastNormalizedWidth = 0
            lastNormalizedHeight = 0
            capturedRegionWidth = 0
            capturedRegionHeight = 0
            isCapturedContentVisible = true
            consecutiveFrameErrors = 0
        }
    }
}
