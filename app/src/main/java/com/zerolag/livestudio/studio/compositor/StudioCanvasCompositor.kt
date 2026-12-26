package com.zerolag.livestudio.studio.compositor

import android.content.Context
import android.graphics.*
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import androidx.compose.runtime.Immutable
import com.zerolag.livestudio.data.models.CameraShape
import com.zerolag.livestudio.data.models.PngTuberLayerConfig
import com.zerolag.livestudio.data.models.PngTuberMovementStyle
import com.zerolag.livestudio.data.models.PngTuberProfile
import com.zerolag.livestudio.data.models.ScreenColorAdjustments
import com.zerolag.livestudio.data.models.ScreenLookSettings
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.repository.PngTuberRepository
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.*

class StudioCanvasCompositor(private val context: Context) {

    enum class VideoLayerStatus {
        INITIALIZING,
        READY,
        ERROR
    }

    enum class GifLayerStatus {
        INITIALIZING,
        READY,
        ERROR
    }

    enum class BrowserLayerStatus {
        INITIALIZING,
        READY,
        BLANK,
        OVERLAY_PERMISSION_REQUIRED,
        ERROR
    }

    @Immutable
    data class OverlayCaptureDiagnostics(
        val isOverlayActive: Boolean = false,
        val overlayScreenRect: Rect? = null,
        val mappedBufferMaskRect: Rect? = null,
        val isBlackHoleDetected: Boolean = false,
        val isLivePixelsUpdating: Boolean = false,
        val sampledFramesBehindOverlay: Long = 0L,
        val distinctContentFramesBehindOverlay: Long = 0L,
        val consecutiveBlackHoleFrames: Int = 0,
        val lastContentSignature: Long = 0L
    )

    companion object {
        private const val TAG = "StudioCanvasCompositor"
        private const val BLACK_HOLE_THRESHOLD_FRAMES = 3
        const val MAX_CONFIG_CACHE_SIZE = 300
        const val MAX_IMAGE_CACHE_SIZE = 32
        private val BG_CANVAS_COLOR = Color.parseColor("#090B12")

        private data class ParsedSourceConfig(
            val scaleMode: ScreenScaleMode = ScreenScaleMode.FIT,
            val isCropMode: Boolean = false,
            val cropOffsetX: Float = 0.5f,
            val cameraShape: CameraShape = CameraShape.RECTANGULAR,
            val text: String = "KU LIVE",
            val textColor: Int = Color.WHITE,
            val bgColor: Int = Color.parseColor("#8B5CF6"),
            val fontSizeSp: Int = 20,
            val imageUri: String = "",
            val videoUri: String = "",
            val gifUri: String = "",
            val mediaFileName: String = "",
            val bannerTitle: String = "KU LIVE",
            val bannerSubtitle: String = "Mobile Broadcast Studio",
            val screenColorAdjustments: ScreenColorAdjustments = ScreenColorAdjustments.DEFAULT
        )

        fun calculateScreenDrawRect(
            bmpWidth: Int,
            bmpHeight: Int,
            targetRect: Rect,
            scaleMode: ScreenScaleMode,
            cropOffsetX: Float = 0.5f
        ): Rect {
            val safeBmpW = bmpWidth.coerceAtLeast(1)
            val safeBmpH = bmpHeight.coerceAtLeast(1)
            val safeRectW = targetRect.width().coerceAtLeast(1)
            val safeRectH = targetRect.height().coerceAtLeast(1)

            if (scaleMode == ScreenScaleMode.STRETCH) {
                return Rect(targetRect.left, targetRect.top, targetRect.left + safeRectW, targetRect.top + safeRectH)
            }

            val bmpAspect = safeBmpW.toFloat() / safeBmpH.toFloat()
            val rectAspect = safeRectW.toFloat() / safeRectH.toFloat()
            val safeOffsetX = if (cropOffsetX.isNaN()) 0.5f else cropOffsetX.coerceIn(0f, 1f)

            return if (scaleMode == ScreenScaleMode.CROP) {
                // Fill the complete target rect edge-to-edge; pan horizontal crop using cropOffsetX (0=left, 0.5=center, 1=right)
                if (bmpAspect >= rectAspect) {
                    val targetH = safeRectH
                    val targetW = (targetH * bmpAspect).roundToInt().coerceAtLeast(1)
                    val overflow = (targetW - safeRectW).coerceAtLeast(0)
                    val drawLeft = targetRect.left - (overflow * safeOffsetX).roundToInt()
                    val drawTop = targetRect.top
                    Rect(drawLeft, drawTop, drawLeft + targetW, drawTop + targetH)
                } else {
                    val targetW = safeRectW
                    val targetH = (targetW / bmpAspect).roundToInt().coerceAtLeast(1)
                    val drawLeft = targetRect.left
                    val drawTop = targetRect.centerY() - targetH / 2
                    Rect(drawLeft, drawTop, drawLeft + targetW, drawTop + targetH)
                }
            } else {
                // FIT, FIT_BLUR, FIT_NO_BLUR, or MATCH_SOURCE: Preserve complete captured gameplay, never crop.
                if (bmpAspect >= rectAspect) {
                    val targetW = safeRectW
                    val targetH = (targetW / bmpAspect).roundToInt().coerceAtLeast(1)
                    val drawLeft = targetRect.left
                    val drawTop = targetRect.centerY() - targetH / 2
                    Rect(drawLeft, drawTop, drawLeft + targetW, drawTop + targetH)
                } else {
                    val targetH = safeRectH
                    val targetW = (targetH * bmpAspect).roundToInt().coerceAtLeast(1)
                    val drawLeft = targetRect.centerX() - targetW / 2
                    val drawTop = targetRect.top
                    Rect(drawLeft, drawTop, drawLeft + targetW, drawTop + targetH)
                }
            }
        }

        fun mapScreenRectToBufferMask(
            overlayRect: Rect,
            screenWidth: Int,
            screenHeight: Int,
            bufferWidth: Int,
            bufferHeight: Int,
            marginPx: Int
        ): Rect {
            val sw = screenWidth.coerceAtLeast(1).toFloat()
            val sh = screenHeight.coerceAtLeast(1).toFloat()
            val bw = bufferWidth.coerceAtLeast(1).toFloat()
            val bh = bufferHeight.coerceAtLeast(1).toFloat()

            val scale = minOf(bw / sw, bh / sh)
            val offsetX = (bw - sw * scale) / 2f
            val offsetY = (bh - sh * scale) / 2f

            val bufLeft = (overlayRect.left * scale + offsetX - marginPx).roundToInt().coerceIn(0, bufferWidth)
            val bufTop = (overlayRect.top * scale + offsetY - marginPx).roundToInt().coerceIn(0, bufferHeight)
            val bufRight = (overlayRect.right * scale + offsetX + marginPx).roundToInt().coerceIn(0, bufferWidth)
            val bufBottom = (overlayRect.bottom * scale + offsetY + marginPx).roundToInt().coerceIn(0, bufferHeight)

            return Rect(bufLeft, bufTop, bufRight, bufBottom)
        }
    }

    private var canvasWidth = 1280
    private var canvasHeight = 720

    @Volatile
    var defaultScreenScaleMode: ScreenScaleMode = ScreenScaleMode.FIT

    @Volatile
    var pauseScreenScaleMode: ScreenScaleMode = ScreenScaleMode.CROP

    private var screenFrameBitmap: Bitmap? = null
    @Volatile
    private var pauseScreenBitmap: Bitmap? = null
    private var defaultPauseScreenBitmap: Bitmap? = null
    @Volatile
    private var latestCameraBitmap: Bitmap? = null
    private val frameLock = Any()
    private var screenFrameCanvas: Canvas? = null
    private var compositionDrawCount = 0L
    private var lastLoggedDrawRect: Rect? = null

    private val imageCache = ConcurrentHashMap<String, Bitmap>()
    private val imageCacheOrder = ArrayDeque<String>(MAX_IMAGE_CACHE_SIZE + 1)
    private val imageCacheOrderLock = Any()
    private val loadingImages = ConcurrentHashMap.newKeySet<String>()
    private val absentBuiltInDrawableUris = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val pngTuberRepository by lazy { PngTuberRepository.getInstance(context) }

    internal data class PngTuberAnimState(
        var smoothedMic: Float = 0f,
        var talkHoldUntilMs: Long = 0L,
        var talkStartMs: Long = 0L,
        var wasTalking: Boolean = false
    )

    internal data class PngTuberEvaluatedState(
        val isTalking: Boolean,
        val isBlinking: Boolean,
        val offsetXFactor: Float,
        val offsetYFactor: Float,
        val rotationDeg: Float
    )

    @Volatile
    private var liveMicLevel: Float = 0f

    @Volatile
    internal var pngTuberTimeMsProvider: () -> Long = { android.os.SystemClock.uptimeMillis() }

    private val pngTuberAnimStates = ConcurrentHashMap<Long, PngTuberAnimState>()
    private val pngTuberLayerConfigLock = Any()
    private val pngTuberLayerConfigCache = object : LinkedHashMap<String, PngTuberLayerConfig>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PngTuberLayerConfig>?): Boolean {
            return size > 128
        }
    }

    private val configCacheLock = Any()
    private val parsedConfigCache = object : LinkedHashMap<String, ParsedSourceConfig>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ParsedSourceConfig>?): Boolean {
            return size > MAX_CONFIG_CACHE_SIZE
        }
    }

    private fun parseColorSafe(raw: String?, fallback: Int): Int {
        if (raw.isNullOrBlank()) return fallback
        return try {
            Color.parseColor(raw)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun getParsedConfig(configJson: String, fallbackScaleMode: ScreenScaleMode): ParsedSourceConfig {
        val cacheKey = "${fallbackScaleMode.id}|$configJson"
        synchronized(configCacheLock) {
            parsedConfigCache[cacheKey]?.let { return it }
        }
        val parsed = try {
            val json = JSONObject(configJson)
            val rawScale = if (json.has("scaleMode")) json.optString("scaleMode", fallbackScaleMode.id) else fallbackScaleMode.id
            val scaleMode = ScreenScaleMode.fromString(rawScale, fallback = fallbackScaleMode)
            val rawScaleUpper = rawScale.trim().uppercase()
            val isCropMode = rawScaleUpper == "CROP" || rawScaleUpper == "FILL"
            val cropOffsetX = if (json.has("cropOffsetX")) {
                val parsedOffset = json.optDouble("cropOffsetX", 0.5).toFloat()
                if (parsedOffset.isNaN()) 0.5f else parsedOffset.coerceIn(0f, 1f)
            } else 0.5f
            val cameraShape = if (json.optString("shape") == "CIRCULAR") CameraShape.CIRCULAR else CameraShape.RECTANGULAR
            ParsedSourceConfig(
                scaleMode = scaleMode,
                isCropMode = isCropMode,
                cropOffsetX = cropOffsetX,
                cameraShape = cameraShape,
                text = json.optString("text", "KU LIVE"),
                textColor = parseColorSafe(json.optString("color", "#FFFFFF"), Color.WHITE),
                bgColor = parseColorSafe(json.optString("bgColor", "#8B5CF6"), Color.parseColor("#8B5CF6")),
                fontSizeSp = json.optInt("fontSize", 20).coerceIn(8, 120),
                imageUri = json.optString("imageUri", ""),
                videoUri = json.optString("videoUri", ""),
                gifUri = json.optString("gifUri").takeIf { it.isNotEmpty() } ?: json.optString("imageUri", ""),
                mediaFileName = json.optString("mediaFileName", ""),
                bannerTitle = json.optString("title", "KU LIVE"),
                bannerSubtitle = json.optString("subtitle", "Mobile Broadcast Studio"),
                screenColorAdjustments = ScreenColorAdjustments.fromJsonObject(json)
            )
        } catch (_: Exception) {
            ParsedSourceConfig(scaleMode = fallbackScaleMode)
        }
        synchronized(configCacheLock) {
            parsedConfigCache[cacheKey] = parsed
        }
        return parsed
    }

    internal fun getConfigCacheSizeForTest(): Int = synchronized(configCacheLock) { parsedConfigCache.size }

    private fun storeDecodedImageInCache(pathOrUri: String, bitmap: Bitmap) {
        imageFailedUris.remove(pathOrUri)
        absentBuiltInDrawableUris.remove(pathOrUri)
        var evicted: Bitmap? = null
        synchronized(imageCacheOrderLock) {
            imageCache[pathOrUri] = bitmap
            imageCacheOrder.remove(pathOrUri)
            imageCacheOrder.addLast(pathOrUri)
            while (imageCacheOrder.size > MAX_IMAGE_CACHE_SIZE) {
                val oldestKey = imageCacheOrder.removeFirst()
                if (oldestKey != pathOrUri) {
                    evicted = imageCache.remove(oldestKey)
                }
            }
        }
        evicted?.let { bmp ->
            synchronized(frameLock) {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
        _previewFrameVersion.value = _previewFrameVersion.value + 1L
    }

    fun preloadImage(pathOrUri: String) {
        if (pathOrUri.isEmpty() || imageCache.containsKey(pathOrUri)) return
        if (absentBuiltInDrawableUris.contains(pathOrUri)) return
        if (!loadingImages.add(pathOrUri)) return
        scope.launch {
            try {
                val parsedUri = android.net.Uri.parse(pathOrUri)
                if (parsedUri.scheme == "android.resource") {
                    val pkg = parsedUri.authority?.takeIf { it.isNotBlank() } ?: context.packageName
                    val segments = parsedUri.pathSegments
                    val resType = if (segments.size >= 2) segments[0] else "drawable"
                    val resName = segments.lastOrNull().orEmpty()
                    val resId = if (resName.isNotEmpty()) {
                        context.resources.getIdentifier(resName, resType, pkg)
                    } else 0
                    if (resId != 0) {
                        val bmp = BitmapFactory.decodeResource(context.resources, resId)
                        if (bmp != null) {
                            storeDecodedImageInCache(pathOrUri, bmp)
                            return@launch
                        }
                    }
                    // Built-in default resource not bundled as bitmap: vector gamer avatar handles rendering
                    absentBuiltInDrawableUris.add(pathOrUri)
                    return@launch
                }

                val file = java.io.File(pathOrUri)
                val bytes = if (file.exists() && file.canRead() && file.length() > 0L) {
                    file.readBytes()
                } else {
                    if (parsedUri.scheme.isNullOrEmpty() || parsedUri.scheme == "file") {
                        null
                    } else {
                        context.contentResolver.openInputStream(parsedUri)?.use { it.readBytes() }
                    }
                }
                if (bytes == null || bytes.isEmpty()) {
                    imageFailedUris.add(pathOrUri)
                    return@launch
                }

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)

                val isPortraitContent = bounds.outHeight > bounds.outWidth || canvasHeight > canvasWidth
                val maxW = if (isPortraitContent) {
                    maxOf(720, canvasWidth).coerceAtMost(1080)
                } else {
                    maxOf(1280, canvasWidth).coerceAtMost(1920)
                }
                val maxH = if (isPortraitContent) {
                    maxOf(1280, canvasHeight).coerceAtMost(1920)
                } else {
                    maxOf(720, canvasHeight).coerceAtMost(1080)
                }
                var sampleSize = 1
                while ((bounds.outWidth / sampleSize) > maxW || (bounds.outHeight / sampleSize) > maxH) {
                    sampleSize *= 2
                }

                val decodeOptions = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val rawBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions)
                val bitmap = if (rawBitmap != null && (rawBitmap.width > maxW || rawBitmap.height > maxH)) {
                    val scale = minOf(maxW.toFloat() / rawBitmap.width.toFloat(), maxH.toFloat() / rawBitmap.height.toFloat())
                    val dstW = (rawBitmap.width * scale).roundToInt().coerceAtLeast(1)
                    val dstH = (rawBitmap.height * scale).roundToInt().coerceAtLeast(1)
                    val scaled = Bitmap.createScaledBitmap(rawBitmap, dstW, dstH, true)
                    if (scaled !== rawBitmap) {
                        rawBitmap.recycle()
                    }
                    scaled
                } else {
                    rawBitmap
                }
                if (bitmap != null) {
                    storeDecodedImageInCache(pathOrUri, bitmap)
                } else {
                    imageFailedUris.add(pathOrUri)
                }
            } catch (e: Exception) {
                imageFailedUris.add(pathOrUri)
                Log.w(TAG, "Error async loading image: ${e.message}")
            } finally {
                loadingImages.remove(pathOrUri)
            }
        }
    }

    fun setCanvasSize(width: Int, height: Int) {
        this.canvasWidth = width
        this.canvasHeight = height
        refreshDisplayMetricsCache()
    }

    fun getCanvasWidth(): Int = canvasWidth
    fun getCanvasHeight(): Int = canvasHeight

    private var overlayRect: Rect? = null
    private var overlayScreenWidth: Int = 0
    private var overlayScreenHeight: Int = 0

    @Volatile
    var overlayDiagnostics: OverlayCaptureDiagnostics = OverlayCaptureDiagnostics()
        private set

    var onCaptureBlackHoleDetected: ((OverlayCaptureDiagnostics) -> Unit)? = null

    @Volatile
    private var holdScreenFrame: Boolean = false

    @Volatile
    var isScreenCaptureInterrupted: Boolean = false

    private val floatingPrefs = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
    @Volatile
    var showOverlayInStream: Boolean = floatingPrefs.getBoolean("show_overlay_in_stream", false)

    private val floatingPrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == "show_overlay_in_stream" || key == null) {
            showOverlayInStream = prefs.getBoolean("show_overlay_in_stream", false)
        }
    }

    @Volatile
    private var cachedDensity: Float = context.resources.displayMetrics.density
    @Volatile
    private var cachedScaledDensity: Float = context.resources.displayMetrics.scaledDensity
    @Volatile
    private var cachedDisplayWidth: Int = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
    @Volatile
    private var cachedDisplayHeight: Int = context.resources.displayMetrics.heightPixels.coerceAtLeast(1)

    init {
        floatingPrefs.registerOnSharedPreferenceChangeListener(floatingPrefsListener)
        refreshDisplayMetricsCache()
    }

    private fun refreshDisplayMetricsCache() {
        try {
            val dm = context.resources.displayMetrics
            cachedDensity = dm.density
            cachedScaledDensity = dm.scaledDensity
            val realDm = DisplayMetrics()
            val display = (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
            @Suppress("DEPRECATION")
            display?.getRealMetrics(realDm) ?: run {
                realDm.widthPixels = dm.widthPixels
                realDm.heightPixels = dm.heightPixels
            }
            cachedDisplayWidth = realDm.widthPixels.coerceAtLeast(1)
            cachedDisplayHeight = realDm.heightPixels.coerceAtLeast(1)
        } catch (_: Exception) {
            val dm = context.resources.displayMetrics
            cachedDensity = dm.density
            cachedScaledDensity = dm.scaledDensity
            cachedDisplayWidth = dm.widthPixels.coerceAtLeast(1)
            cachedDisplayHeight = dm.heightPixels.coerceAtLeast(1)
        }
    }

    // Reusable objects & high-quality paints (zero per-frame Paint/Rect/Path/Array allocation)
    private val reusableLayerRect = Rect()
    private val reusableDrawRect = Rect()
    private val reusablePauseTargetRect = Rect()
    private val reusableBlurTargetRect = Rect()
    private val reusableBlurSrcDrawRect = Rect()
    private val reusableRectF = RectF()
    private val reusablePillRectF = RectF()
    private val reusableClipPath = Path()
    private val reusableOuterPts = IntArray(8)
    private var blurWorkBitmap: Bitmap? = null
    private var blurWorkCanvas: Canvas? = null
    private var blurPixels: IntArray = IntArray(0)
    private var blurTemp: IntArray = IntArray(0)
    private val blurDrawPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val blurScrimPaint = Paint().apply {
        color = Color.argb(118, 9, 11, 18)
        style = Paint.Style.FILL
    }

    private val mediaDrawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        isFilterBitmap = true
        isAntiAlias = true
        isDither = true
    }
    private val pauseDrawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        isFilterBitmap = true
        isAntiAlias = true
        isDither = true
    }
    private val layerAlphaPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val screenLookPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val screenLayerColorPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val screenLookColorMatrix = ColorMatrix()
    private val perLayerColorMatrix = ColorMatrix()
    private val perLayerScratchMatrix = ColorMatrix()
    private var cachedLayerFilterKey: String = ""
    private var cachedLayerColorFilter: ColorMatrixColorFilter? = null
    @Volatile
    private var screenLookSettings: ScreenLookSettings = ScreenLookSettings.DEFAULT
    private var sharpWorkBitmap: Bitmap? = null
    private var sharpOrigPixels: IntArray = IntArray(0)
    private var sharpTempPixels: IntArray = IntArray(0)
    private var sharpBlurPixels: IntArray = IntArray(0)
    private var screenFrameGeneration: Long = 0L
    private var lastSharpenedGeneration: Long = -1L
    private var lastSharpenedAmount: Int = -1
    private val textBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textOverlayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val screenPlaceholderBgPaint = Paint().apply { color = Color.parseColor("#141824") }
    private val screenPlaceholderBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val screenPlaceholderTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F59E0B")
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val screenPlaceholderSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9CA3AF")
        textAlign = Paint.Align.CENTER
    }
    private val cameraPlaceholderBgPaint = Paint().apply { color = Color.parseColor("#1D2331") }
    private val camCircBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8B5CF6")
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val camRectBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3B82F6")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val imageFallbackPaint = Paint().apply { color = Color.parseColor("#3B82F6") }
    private val bannerBgPaint = Paint()
    private var cachedBannerBounds: Rect? = null
    private val bannerTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8B5CF6")
        textSize = 48f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val bannerSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9CA3AF")
        textSize = 28f
        textAlign = Paint.Align.CENTER
    }
    private val videoInitPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#88111827")
        style = Paint.Style.FILL
    }
    private val videoInitTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5E7EB")
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val gifPlaceholderBgPaint = Paint().apply { color = Color.parseColor("#172554") }
    private val gifPlaceholderTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#60A5FA")
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val browserScreenBlendPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        isFilterBitmap = true
        isAntiAlias = true
        isDither = true
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    }
    private val browserPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC111827")
        style = Paint.Style.FILL
    }
    private val browserTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5E7EB")
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val pauseBarRectF = RectF()
    private val pausePulseBarTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 30, 41, 59)
        style = Paint.Style.FILL
    }
    private val pausePulseBarFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8B5CF6")
        style = Paint.Style.FILL
    }
    private val pauseIndicatorPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 11, 15, 26)
        style = Paint.Style.FILL
    }
    private val pauseIndicatorDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pauseIndicatorTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private var lastPauseHeartbeatMs: Long = 0L
    private val pngTuberInsetRect = Rect()
    private val pngTuberOvalRectF = RectF()
    private val pngTuberRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8B5CF6")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val pngTuberHeadsetBandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E1B4B")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val pngTuberAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22D3EE")
        style = Paint.Style.FILL
    }
    private val pngTuberShirtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#312E81")
        style = Paint.Style.FILL
    }
    private val pngTuberFacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FDE68A")
        style = Paint.Style.FILL
    }
    private val pngTuberHairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4C1D95")
        style = Paint.Style.FILL
    }
    private val pngTuberEyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        style = Paint.Style.FILL_AND_STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val pngTuberMouthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#BE123C")
        style = Paint.Style.FILL_AND_STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val pngTuberGlossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    fun updateLiveMicLevel(level: Float) {
        liveMicLevel = if (level.isNaN()) 0f else level.coerceIn(0f, 1f)
    }

    fun getLiveMicLevel(): Float = liveMicLevel

    fun notifyPreviewFrameTick() {
        _previewFrameVersion.value = _previewFrameVersion.value + 1L
    }

    fun preloadPngTuberProfile(profile: PngTuberProfile) {
        profile.allNonBlankUris().forEach { uri ->
            preloadImage(uri)
        }
    }

    private fun getParsedPngTuberConfig(configJson: String): PngTuberLayerConfig {
        synchronized(pngTuberLayerConfigLock) {
            pngTuberLayerConfigCache[configJson]?.let { return it }
        }
        val parsed = PngTuberLayerConfig.fromJson(configJson)
        synchronized(pngTuberLayerConfigLock) {
            pngTuberLayerConfigCache[configJson] = parsed
        }
        return parsed
    }

    internal fun evaluatePngTuberStateForFrame(
        sourceId: Long,
        config: PngTuberLayerConfig,
        nowMs: Long = pngTuberTimeMsProvider(),
        rawMicLevel: Float = liveMicLevel
    ): PngTuberEvaluatedState {
        val anim = pngTuberAnimStates.getOrPut(sourceId) { PngTuberAnimState() }
        val safeMic = if (rawMicLevel.isNaN()) 0f else rawMicLevel.coerceIn(0f, 1f)
        if (safeMic >= config.voiceThreshold) {
            anim.smoothedMic = maxOf(safeMic, anim.smoothedMic * 0.55f + safeMic * 0.45f)
            anim.talkHoldUntilMs = nowMs + 140L
        } else {
            anim.smoothedMic *= 0.72f
        }
        val isTalking = safeMic >= config.voiceThreshold ||
            anim.smoothedMic >= config.voiceThreshold ||
            nowMs < anim.talkHoldUntilMs
        if (isTalking && !anim.wasTalking) {
            anim.talkStartMs = nowMs
        }
        anim.wasTalking = isTalking

        val cycleMs = (config.blinkIntervalSec * 1000f).roundToInt().toLong().coerceAtLeast(1500L)
        val rawPhase = (nowMs + (sourceId * 713L)) % cycleMs
        val phaseMs = if (rawPhase < 0L) rawPhase + cycleMs else rawPhase
        val isBlinking = phaseMs < 150L

        var offsetXFactor = 0f
        var offsetYFactor = 0f
        var rotationDeg = 0f
        if (isTalking && config.movementStyle != PngTuberMovementStyle.NONE) {
            val t = ((nowMs - anim.talkStartMs).coerceAtLeast(0L)) / 1000.0
            val intensity = config.movementIntensity
            when (config.movementStyle) {
                PngTuberMovementStyle.UP_DOWN -> {
                    val bounce = abs(sin(t * PI * 4.5)).toFloat()
                    offsetYFactor = -0.075f * intensity * bounce
                }
                PngTuberMovementStyle.LEFT_RIGHT -> {
                    val sway = sin(t * PI * 3.5).toFloat()
                    offsetXFactor = 0.065f * intensity * sway
                }
                PngTuberMovementStyle.BOUNCE_SWAY -> {
                    val bounce = abs(sin(t * PI * 4.5)).toFloat()
                    val sway = sin(t * PI * 3.5).toFloat()
                    offsetYFactor = -0.065f * intensity * bounce
                    offsetXFactor = 0.045f * intensity * sway
                    rotationDeg = 5.5f * intensity * sway
                }
                PngTuberMovementStyle.NONE -> Unit
            }
        }
        return PngTuberEvaluatedState(
            isTalking = isTalking,
            isBlinking = isBlinking,
            offsetXFactor = offsetXFactor,
            offsetYFactor = offsetYFactor,
            rotationDeg = rotationDeg
        )
    }

    fun setHoldScreenFrame(hold: Boolean) {
        holdScreenFrame = hold
    }

    fun setOverlayRect(rect: Rect?, screenWidth: Int = 0, screenHeight: Int = 0) {
        synchronized(frameLock) {
            val prevRect = this.overlayRect
            this.overlayRect = rect?.let { Rect(it) }
            this.overlayScreenWidth = screenWidth
            this.overlayScreenHeight = screenHeight
            if (rect != null && screenWidth <= 0) {
                refreshDisplayMetricsCache()
            }
            if (rect == null) {
                overlayDiagnostics = OverlayCaptureDiagnostics()
            } else if (prevRect == null || prevRect != rect) {
                overlayDiagnostics = OverlayCaptureDiagnostics(
                    isOverlayActive = true,
                    overlayScreenRect = Rect(rect)
                )
            }
        }
    }

    fun clearOverlayMasking() {
        setOverlayRect(null, 0, 0)
    }

    @Volatile
    private var lastScreenFrameUpdateElapsedMs: Long = 0L

    @Volatile
    private var screenFrameRepushCount: Long = 0L

    fun getLastScreenFrameElapsedMs(): Long = lastScreenFrameUpdateElapsedMs

    fun getScreenFrameRepushCountForTest(): Long = screenFrameRepushCount

    fun hasValidScreenFrame(): Boolean = synchronized(frameLock) {
        screenFrameBitmap?.let { !it.isRecycled } == true
    }

    fun repushLastScreenFrameIfAvailable(nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()): Boolean {
        val repushed = synchronized(frameLock) {
            val bmp = screenFrameBitmap
            if (bmp == null || bmp.isRecycled) {
                false
            } else {
                lastScreenFrameUpdateElapsedMs = nowElapsedMs
                screenFrameRepushCount++
                true
            }
        }
        if (repushed) {
            _previewFrameVersion.value = _previewFrameVersion.value + 1L
        }
        return repushed
    }

    fun updateScreenFrame(bitmap: Bitmap) {
        var blackHoleTriggeredDiagnostics: OverlayCaptureDiagnostics? = null
        synchronized(frameLock) {
            if (bitmap.isRecycled) return
            if (holdScreenFrame && screenFrameBitmap?.let { !it.isRecycled } == true) {
                return
            }

            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return

            val current = screenFrameBitmap
            val target = if (current != null && !current.isRecycled && current.width == w && current.height == h) {
                current
            } else {
                current?.recycle()
                val newBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                screenFrameBitmap = newBmp
                screenFrameCanvas = Canvas(newBmp)
                newBmp
            }

            val canvas = screenFrameCanvas ?: Canvas(target).also { screenFrameCanvas = it }
            canvas.drawBitmap(bitmap, 0f, 0f, null)
            screenFrameGeneration++
            lastScreenFrameUpdateElapsedMs = android.os.SystemClock.elapsedRealtime()

            // Inspect pixels behind the floating overlay region directly on the live incoming frame.
            // Never paste frozen previousCleanScreenBitmap pixels; instead report real-time diagnostics
            // and detect OS-level FLAG_SECURE black holes so capture-safe controls can take over.
            val rect = overlayRect
            val showOverlay = showOverlayInStream

            if (rect != null && !showOverlay) {
                val dispW = if (overlayScreenWidth > 0) overlayScreenWidth else cachedDisplayWidth
                val dispH = if (overlayScreenHeight > 0) overlayScreenHeight else cachedDisplayHeight

                val margin = (6f * cachedDensity).roundToInt()
                val maskRect = mapScreenRectToBufferMask(
                    overlayRect = rect,
                    screenWidth = dispW,
                    screenHeight = dispH,
                    bufferWidth = w,
                    bufferHeight = h,
                    marginPx = margin
                )

                if (maskRect.right > maskRect.left && maskRect.bottom > maskRect.top) {
                    val prevDiag = overlayDiagnostics
                    var sig = 17L
                    var allInsideBlack = true

                    val scale = minOf(w.toFloat() / dispW.coerceAtLeast(1), h.toFloat() / dispH.coerceAtLeast(1))
                    val offsetX = (w - dispW * scale) / 2f
                    val offsetY = (h - dispH * scale) / 2f
                    val innerLeft = (rect.left * scale + offsetX).roundToInt().coerceIn(0, w - 1)
                    val innerRight = (rect.right * scale + offsetX - 1f).roundToInt().coerceIn(innerLeft, w - 1)
                    val innerTop = (rect.top * scale + offsetY).roundToInt().coerceIn(0, h - 1)
                    val innerBottom = (rect.bottom * scale + offsetY - 1f).roundToInt().coerceIn(innerTop, h - 1)
                    val minX = if (innerRight - innerLeft > 4) innerLeft + 1 else innerLeft
                    val maxX = if (innerRight - innerLeft > 4) innerRight - 1 else innerRight
                    val minY = if (innerBottom - innerTop > 4) innerTop + 1 else innerTop
                    val maxY = if (innerBottom - innerTop > 4) innerBottom - 1 else innerBottom

                    for (iy in 0..2) {
                        val sy = minY + ((maxY - minY) * iy) / 2
                        for (ix in 0..2) {
                            val sx = minX + ((maxX - minX) * ix) / 2
                            val rgb = bitmap.getPixel(sx, sy) and 0x00FFFFFF
                            if (rgb != 0) allInsideBlack = false
                            sig = sig * 31L + rgb.toLong()
                        }
                    }

                    // Check surrounding pixels outside the overlay region to distinguish genuine screen-off black from a FLAG_SECURE hole
                    var hasContentOutside = false
                    val leftX = 2.coerceAtMost(w - 1)
                    val rightX = (w - 3).coerceAtLeast(0)
                    val topY = 2.coerceAtMost(h - 1)
                    val bottomY = (h - 3).coerceAtLeast(0)
                    reusableOuterPts[0] = leftX; reusableOuterPts[1] = topY
                    reusableOuterPts[2] = rightX; reusableOuterPts[3] = topY
                    reusableOuterPts[4] = leftX; reusableOuterPts[5] = bottomY
                    reusableOuterPts[6] = rightX; reusableOuterPts[7] = bottomY
                    var idx = 0
                    while (idx < 8) {
                        val ox = reusableOuterPts[idx]
                        val oy = reusableOuterPts[idx + 1]
                        if (!maskRect.contains(ox, oy) && (bitmap.getPixel(ox, oy) and 0x00FFFFFF) != 0) {
                            hasContentOutside = true
                            break
                        }
                        idx += 2
                    }

                    val nextBlackStreak = if (allInsideBlack && hasContentOutside) {
                        prevDiag.consecutiveBlackHoleFrames + 1
                    } else {
                        0
                    }
                    val sigChanged = !allInsideBlack && prevDiag.lastContentSignature != 0L && prevDiag.lastContentSignature != sig
                    val firstNonBlack = !allInsideBlack && prevDiag.lastContentSignature == 0L
                    val distinctCount = prevDiag.distinctContentFramesBehindOverlay + if (sigChanged || firstNonBlack) 1L else 0L
                    val blackHoleNow = nextBlackStreak >= BLACK_HOLE_THRESHOLD_FRAMES
                    val sampledCount = prevDiag.sampledFramesBehindOverlay + 1L

                    val updatedDiag = OverlayCaptureDiagnostics(
                        isOverlayActive = true,
                        overlayScreenRect = Rect(rect),
                        mappedBufferMaskRect = Rect(maskRect),
                        isBlackHoleDetected = blackHoleNow,
                        isLivePixelsUpdating = !allInsideBlack && distinctCount >= 2L,
                        sampledFramesBehindOverlay = sampledCount,
                        distinctContentFramesBehindOverlay = distinctCount,
                        consecutiveBlackHoleFrames = nextBlackStreak,
                        lastContentSignature = if (allInsideBlack) prevDiag.lastContentSignature else sig
                    )
                    overlayDiagnostics = updatedDiag

                    if (sampledCount == 1L || sampledCount % 120L == 0L || nextBlackStreak == BLACK_HOLE_THRESHOLD_FRAMES) {
                        Log.i(
                            TAG,
                            "DIAGNOSTICS: OverlayRegion=${maskRect.left},${maskRect.top}-${maskRect.right},${maskRect.bottom} " +
                                "BlackHole=$blackHoleNow LiveUpdating=${updatedDiag.isLivePixelsUpdating} DistinctFrames=$distinctCount"
                        )
                    }
                    if (nextBlackStreak == BLACK_HOLE_THRESHOLD_FRAMES) {
                        blackHoleTriggeredDiagnostics = updatedDiag
                    }
                }
            } else if (overlayDiagnostics.isOverlayActive) {
                overlayDiagnostics = OverlayCaptureDiagnostics()
            }
        }
        blackHoleTriggeredDiagnostics?.let { diag ->
            onCaptureBlackHoleDetected?.invoke(diag)
        }
    }

    fun setScreenLookSettings(settings: ScreenLookSettings) {
        val sanitized = settings.sanitized()
        val changed = synchronized(frameLock) {
            if (screenLookSettings == sanitized) {
                false
            } else {
                screenLookSettings = sanitized
                rebuildScreenLookFilterLocked(sanitized)
                if (!sanitized.hasSharpnessEffect()) {
                    lastSharpenedGeneration = -1L
                    lastSharpenedAmount = -1
                }
                true
            }
        }
        if (changed) {
            _previewFrameVersion.value = _previewFrameVersion.value + 1L
        }
    }

    fun getScreenLookSettings(): ScreenLookSettings = screenLookSettings

    private fun rebuildScreenLookFilterLocked(settings: ScreenLookSettings) {
        if (!settings.hasColorMatrixEffect()) {
            screenLookPaint.colorFilter = null
            blurDrawPaint.colorFilter = null
            return
        }
        screenLookColorMatrix.reset()
        if (settings.saturationPercent != ScreenLookSettings.DEFAULT_SATURATION_PERCENT) {
            screenLookColorMatrix.setSaturation(settings.saturationPercent / 100f)
        }
        if (settings.brightness != ScreenLookSettings.DEFAULT_BRIGHTNESS) {
            val offset = settings.brightness * 2.55f
            val arr = screenLookColorMatrix.array
            arr[4] += offset
            arr[9] += offset
            arr[14] += offset
        }
        val filter = ColorMatrixColorFilter(screenLookColorMatrix)
        screenLookPaint.colorFilter = filter
        blurDrawPaint.colorFilter = filter
        cachedLayerFilterKey = ""
        cachedLayerColorFilter = null
    }

    /**
     * Builds (and caches) a GPU-executed ColorMatrixColorFilter applying:
     *   1) Optional global Screen Look matrix (when enabled)
     *   2) Per-layer Brightness: color.rgb += uBrightness
     *   3) Per-layer Contrast:   color.rgb = (color.rgb - 0.5) * uContrast + 0.5
     *   4) Per-layer Saturation: mix(dot(color.rgb, vec3(0.2126, 0.7152, 0.0722)), color.rgb, uSaturation)
     * Final RGB channels are clamped to [0.0, 1.0] natively by the color filter stage.
     */
    private fun getOrBuildScreenLayerColorFilterLocked(
        layerAdjustments: ScreenColorAdjustments,
        look: ScreenLookSettings
    ): ColorMatrixColorFilter {
        val adj = layerAdjustments.sanitized()
        val cacheKey = "${look.enabled}|${look.saturationPercent}|${look.brightness}|${adj.brightness}|${adj.contrast}|${adj.saturation}"
        cachedLayerColorFilter?.let { existing ->
            if (cachedLayerFilterKey == cacheKey) return existing
        }

        perLayerColorMatrix.reset()

        if (look.hasColorMatrixEffect()) {
            if (look.saturationPercent != ScreenLookSettings.DEFAULT_SATURATION_PERCENT) {
                perLayerColorMatrix.setSaturation(look.saturationPercent / 100f)
            }
            if (look.brightness != ScreenLookSettings.DEFAULT_BRIGHTNESS) {
                val offset = look.brightness * 2.55f
                val arr = perLayerColorMatrix.array
                arr[4] += offset
                arr[9] += offset
                arr[14] += offset
            }
        }

        // Brightness: color.rgb += uBrightness (-0.5..+0.5 mapped to -127.5..+127.5)
        if (abs(adj.brightness) > 0.0005f) {
            val bOffset = adj.brightness * 255f
            val arr = perLayerColorMatrix.array
            arr[4] += bOffset
            arr[9] += bOffset
            arr[14] += bOffset
        }

        // Contrast: color.rgb = (color.rgb - 0.5) * uContrast + 0.5
        if (abs(adj.contrast - 1.0f) > 0.0005f) {
            val c = adj.contrast
            val t = (0.5f * (1f - c)) * 255f
            perLayerScratchMatrix.set(
                floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            perLayerColorMatrix.postConcat(perLayerScratchMatrix)
        }

        // Saturation: Rec.709 luminance (0.2126, 0.7152, 0.0722)
        if (abs(adj.saturation - 1.0f) > 0.0005f) {
            val s = adj.saturation
            val invSat = 1f - s
            val r = 0.2126f * invSat
            val g = 0.7152f * invSat
            val b = 0.0722f * invSat
            perLayerScratchMatrix.set(
                floatArrayOf(
                    r + s, g,     b,     0f, 0f,
                    r,     g + s, b,     0f, 0f,
                    r,     g,     b + s, 0f, 0f,
                    0f,    0f,    0f,    1f, 0f
                )
            )
            perLayerColorMatrix.postConcat(perLayerScratchMatrix)
        }

        val filter = ColorMatrixColorFilter(perLayerColorMatrix)
        cachedLayerFilterKey = cacheKey
        cachedLayerColorFilter = filter
        return filter
    }

    private fun getOrUpdateSharpenedScreenBitmapLocked(srcBmp: Bitmap, sharpness: Int): Bitmap {
        val w = srcBmp.width.coerceAtLeast(1)
        val h = srcBmp.height.coerceAtLeast(1)
        val cached = sharpWorkBitmap
        if (cached != null && !cached.isRecycled &&
            cached.width == w && cached.height == h &&
            lastSharpenedGeneration == screenFrameGeneration &&
            lastSharpenedAmount == sharpness
        ) {
            return cached
        }

        val workBmp = if (cached != null && !cached.isRecycled && cached.width == w && cached.height == h) {
            cached
        } else {
            cached?.recycle()
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { sharpWorkBitmap = it }
        }

        val neededLen = w * h
        if (sharpOrigPixels.size != neededLen) {
            sharpOrigPixels = IntArray(neededLen)
            sharpTempPixels = IntArray(neededLen)
            sharpBlurPixels = IntArray(neededLen)
        }

        srcBmp.getPixels(sharpOrigPixels, 0, w, 0, 0, w, h)

        val orig = sharpOrigPixels
        val temp = sharpTempPixels
        val out = sharpBlurPixels

        // Horizontal 3-tap blur pass: orig -> temp
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val lx = if (x > 0) x - 1 else 0
                val rx = if (x + 1 < w) x + 1 else w - 1
                val cL = orig[rowOff + lx]
                val cC = orig[rowOff + x]
                val cR = orig[rowOff + rx]
                val r = (((cL ushr 16) and 0xFF) + ((cC ushr 16) and 0xFF) + ((cR ushr 16) and 0xFF)) / 3
                val g = (((cL ushr 8) and 0xFF) + ((cC ushr 8) and 0xFF) + ((cR ushr 8) and 0xFF)) / 3
                val b = ((cL and 0xFF) + (cC and 0xFF) + (cR and 0xFF)) / 3
                temp[rowOff + x] = (r shl 16) or (g shl 8) or b
            }
        }

        // Vertical 3-tap blur + unsharp combine pass: temp + orig -> out
        val gain256 = (sharpness * 512) / 100
        for (y in 0 until h) {
            val ty = (if (y > 0) y - 1 else 0) * w
            val cy = y * w
            val by = (if (y + 1 < h) y + 1 else h - 1) * w
            for (x in 0 until w) {
                val cT = temp[ty + x]
                val cM = temp[cy + x]
                val cB = temp[by + x]
                val blurR = (((cT ushr 16) and 0xFF) + ((cM ushr 16) and 0xFF) + ((cB ushr 16) and 0xFF)) / 3
                val blurG = (((cT ushr 8) and 0xFF) + ((cM ushr 8) and 0xFF) + ((cB ushr 8) and 0xFF)) / 3
                val blurB = ((cT and 0xFF) + (cM and 0xFF) + (cB and 0xFF)) / 3

                val idx = cy + x
                val px = orig[idx]
                val oA = px and 0xFF000000.toInt()
                val oR = (px ushr 16) and 0xFF
                val oG = (px ushr 8) and 0xFF
                val oB = px and 0xFF

                val outR = (oR + (((oR - blurR) * gain256) shr 8)).coerceIn(0, 255)
                val outG = (oG + (((oG - blurG) * gain256) shr 8)).coerceIn(0, 255)
                val outB = (oB + (((oB - blurB) * gain256) shr 8)).coerceIn(0, 255)
                out[idx] = oA or (outR shl 16) or (outG shl 8) or outB
            }
        }

        workBmp.setPixels(out, 0, w, 0, 0, w, h)
        lastSharpenedGeneration = screenFrameGeneration
        lastSharpenedAmount = sharpness
        return workBmp
    }

    fun clearScreenFrame() {
        synchronized(frameLock) {
            screenFrameBitmap?.recycle()
            screenFrameBitmap = null
            screenFrameCanvas = null
            blurWorkBitmap?.recycle()
            blurWorkBitmap = null
            blurWorkCanvas = null
            sharpWorkBitmap?.recycle()
            sharpWorkBitmap = null
            lastSharpenedGeneration = -1L
            lastSharpenedAmount = -1
            lastScreenFrameUpdateElapsedMs = 0L
            overlayDiagnostics = OverlayCaptureDiagnostics()
        }
    }

    fun evictImage(pathOrUri: String) {
        imageFailedUris.remove(pathOrUri)
        val removed = synchronized(imageCacheOrderLock) {
            imageCacheOrder.remove(pathOrUri)
            imageCache.remove(pathOrUri)
        }
        removed?.let { bmp ->
            synchronized(frameLock) {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    private val imageFailedUris = ConcurrentHashMap.newKeySet<String>()
    private val videoFrameBitmaps = ConcurrentHashMap<Long, Bitmap>()
    private val videoLayerStates = ConcurrentHashMap<Long, VideoLayerStatus>()
    private val gifFrameBitmaps = ConcurrentHashMap<Long, Bitmap>()
    private val gifLayerStates = ConcurrentHashMap<Long, GifLayerStatus>()
    private val browserFrameBitmaps = ConcurrentHashMap<Long, Bitmap>()
    private val browserLayerStates = ConcurrentHashMap<Long, BrowserLayerStatus>()
    private val browserScreenBlendLayers = ConcurrentHashMap<Long, Boolean>()
    private val _browserLayerStatesFlow = kotlinx.coroutines.flow.MutableStateFlow<Map<Long, BrowserLayerStatus>>(emptyMap())
    val browserLayerStatesFlow: kotlinx.coroutines.flow.StateFlow<Map<Long, BrowserLayerStatus>> = _browserLayerStatesFlow
    private val _previewFrameVersion = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val previewFrameVersion: kotlinx.coroutines.flow.StateFlow<Long> = _previewFrameVersion

    private fun publishBrowserStates() {
        _browserLayerStatesFlow.value = browserLayerStates.toMap()
    }

    fun setBrowserLayerStatus(sourceId: Long, status: BrowserLayerStatus) {
        if (browserLayerStates.put(sourceId, status) != status) {
            publishBrowserStates()
            _previewFrameVersion.value = _previewFrameVersion.value + 1L
        }
    }

    fun getBrowserLayerStatus(sourceId: Long): BrowserLayerStatus? = browserLayerStates[sourceId]

    fun setBrowserScreenBlend(sourceId: Long, enabled: Boolean) {
        if (enabled) {
            browserScreenBlendLayers[sourceId] = true
        } else {
            browserScreenBlendLayers.remove(sourceId)
        }
    }

    fun isBrowserScreenBlend(sourceId: Long): Boolean = browserScreenBlendLayers[sourceId] == true

    fun updateBrowserFrame(
        sourceId: Long,
        bitmap: Bitmap,
        markReady: Boolean = true,
        screenBlend: Boolean? = null
    ) {
        synchronized(frameLock) {
            if (bitmap.isRecycled) return
            browserFrameBitmaps[sourceId] = bitmap
            if (screenBlend != null) {
                setBrowserScreenBlend(sourceId, screenBlend)
            }
            if (markReady && browserLayerStates.put(sourceId, BrowserLayerStatus.READY) != BrowserLayerStatus.READY) {
                publishBrowserStates()
            }
        }
        _previewFrameVersion.value = _previewFrameVersion.value + 1L
    }

    fun clearBrowserFrame(sourceId: Long, clearStatus: Boolean = true) {
        synchronized(frameLock) {
            browserFrameBitmaps.remove(sourceId)
            browserScreenBlendLayers.remove(sourceId)
            if (clearStatus && browserLayerStates.remove(sourceId) != null) {
                publishBrowserStates()
            }
        }
        _previewFrameVersion.value = _previewFrameVersion.value + 1L
    }

    fun clearAllBrowserFrames() {
        synchronized(frameLock) {
            browserFrameBitmaps.clear()
            browserScreenBlendLayers.clear()
            if (browserLayerStates.isNotEmpty()) {
                browserLayerStates.clear()
                publishBrowserStates()
            }
        }
        _previewFrameVersion.value = _previewFrameVersion.value + 1L
    }

    fun setVideoLayerStatus(sourceId: Long, status: VideoLayerStatus) {
        videoLayerStates[sourceId] = status
    }

    fun getVideoLayerStatus(sourceId: Long): VideoLayerStatus? = videoLayerStates[sourceId]

    fun updateVideoFrame(sourceId: Long, bitmap: Bitmap) {
        synchronized(frameLock) {
            if (bitmap.isRecycled) return
            videoFrameBitmaps[sourceId] = bitmap
            videoLayerStates[sourceId] = VideoLayerStatus.READY
        }
    }

    fun clearVideoFrame(sourceId: Long, clearStatus: Boolean = true) {
        synchronized(frameLock) {
            videoFrameBitmaps.remove(sourceId)
            if (clearStatus) {
                videoLayerStates.remove(sourceId)
            }
        }
    }

    fun clearAllVideoFrames() {
        synchronized(frameLock) {
            videoFrameBitmaps.clear()
            videoLayerStates.clear()
        }
    }

    fun setGifLayerStatus(sourceId: Long, status: GifLayerStatus) {
        gifLayerStates[sourceId] = status
    }

    fun getGifLayerStatus(sourceId: Long): GifLayerStatus? = gifLayerStates[sourceId]

    fun updateGifFrame(sourceId: Long, bitmap: Bitmap) {
        synchronized(frameLock) {
            if (bitmap.isRecycled) return
            gifFrameBitmaps[sourceId] = bitmap
            gifLayerStates[sourceId] = GifLayerStatus.READY
        }
    }

    fun clearGifFrame(sourceId: Long, clearStatus: Boolean = true) {
        synchronized(frameLock) {
            gifFrameBitmaps.remove(sourceId)
            if (clearStatus) {
                gifLayerStates.remove(sourceId)
            }
        }
    }

    fun clearAllGifFrames() {
        synchronized(frameLock) {
            gifFrameBitmaps.clear()
            gifLayerStates.clear()
        }
    }

    fun updateCameraFrame(bitmap: Bitmap) {
        this.latestCameraBitmap = bitmap
    }

    fun updatePauseScreenBitmap(bitmap: Bitmap?) {
        synchronized(frameLock) {
            if (bitmap == null || bitmap.isRecycled) {
                pauseScreenBitmap = null
            } else {
                pauseScreenBitmap = bitmap
            }
        }
    }

    fun clearPauseScreenBitmap() {
        synchronized(frameLock) {
            pauseScreenBitmap = null
        }
    }

    internal fun hasCustomPauseScreenBitmap(): Boolean =
        pauseScreenBitmap?.let { !it.isRecycled } == true

    private fun getOrCreateDefaultPauseBitmap(): Bitmap {
        val w = canvasWidth.coerceAtLeast(1)
        val h = canvasHeight.coerceAtLeast(1)
        val cached = defaultPauseScreenBitmap
        if (cached != null && !cached.isRecycled && cached.width == w && cached.height == h) {
            return cached
        }
        cached?.recycle()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val bmpCanvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                intArrayOf(
                    Color.parseColor("#0B1020"),
                    Color.parseColor("#181533"),
                    Color.parseColor("#090B12")
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        bmpCanvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2E8F0")
            textSize = (h * 0.042f).coerceIn(20f, 44f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.04f
        }
        val textY = h / 2f - ((labelPaint.descent() + labelPaint.ascent()) / 2f)
        bmpCanvas.drawText("Be right back", w / 2f, textY, labelPaint)
        defaultPauseScreenBitmap = bmp
        return bmp
    }

    private fun calculateScreenDrawRectInto(
        bmpWidth: Int,
        bmpHeight: Int,
        targetRect: Rect,
        scaleMode: ScreenScaleMode,
        outRect: Rect,
        cropOffsetX: Float = 0.5f
    ) {
        val safeBmpW = bmpWidth.coerceAtLeast(1)
        val safeBmpH = bmpHeight.coerceAtLeast(1)
        val safeRectW = targetRect.width().coerceAtLeast(1)
        val safeRectH = targetRect.height().coerceAtLeast(1)

        if (scaleMode == ScreenScaleMode.STRETCH) {
            outRect.set(targetRect.left, targetRect.top, targetRect.left + safeRectW, targetRect.top + safeRectH)
            return
        }

        val bmpAspect = safeBmpW.toFloat() / safeBmpH.toFloat()
        val rectAspect = safeRectW.toFloat() / safeRectH.toFloat()
        val safeOffsetX = if (cropOffsetX.isNaN()) 0.5f else cropOffsetX.coerceIn(0f, 1f)

        if (scaleMode == ScreenScaleMode.CROP) {
            if (bmpAspect >= rectAspect) {
                val targetH = safeRectH
                val targetW = (targetH * bmpAspect).roundToInt().coerceAtLeast(1)
                val overflow = (targetW - safeRectW).coerceAtLeast(0)
                val drawLeft = targetRect.left - (overflow * safeOffsetX).roundToInt()
                val drawTop = targetRect.top
                outRect.set(drawLeft, drawTop, drawLeft + targetW, drawTop + targetH)
            } else {
                val targetW = safeRectW
                val targetH = (targetW / bmpAspect).roundToInt().coerceAtLeast(1)
                val drawLeft = targetRect.left
                val drawTop = targetRect.centerY() - targetH / 2
                outRect.set(drawLeft, drawTop, drawLeft + targetW, drawTop + targetH)
            }
        } else {
            if (bmpAspect >= rectAspect) {
                val targetW = safeRectW
                val targetH = (targetW / bmpAspect).roundToInt().coerceAtLeast(1)
                val drawLeft = targetRect.left
                val drawTop = targetRect.centerY() - targetH / 2
                outRect.set(drawLeft, drawTop, drawLeft + targetW, drawTop + targetH)
            } else {
                val targetH = safeRectH
                val targetW = (targetH * bmpAspect).roundToInt().coerceAtLeast(1)
                val drawLeft = targetRect.centerX() - targetW / 2
                val drawTop = targetRect.top
                outRect.set(drawLeft, drawTop, drawLeft + targetW, drawTop + targetH)
            }
        }
    }

    private fun drawBlurredScreenBackground(
        canvas: Canvas,
        srcBmp: Bitmap,
        targetRect: Rect,
        layerAlpha: Int,
        colorFilterOverride: ColorMatrixColorFilter? = null
    ) {
        val rw = targetRect.width().coerceAtLeast(1)
        val rh = targetRect.height().coerceAtLeast(1)
        val maxSide = 64
        val (bw, bh) = if (rw >= rh) {
            maxSide to ((maxSide.toFloat() * rh / rw).roundToInt().coerceIn(24, maxSide))
        } else {
            ((maxSide.toFloat() * rw / rh).roundToInt().coerceIn(24, maxSide)) to maxSide
        }

        var workBmp = blurWorkBitmap
        if (workBmp == null || workBmp.isRecycled || workBmp.width != bw || workBmp.height != bh) {
            workBmp?.recycle()
            workBmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            blurWorkBitmap = workBmp
            blurWorkCanvas = Canvas(workBmp)
        }
        val workCanvas = blurWorkCanvas ?: Canvas(workBmp).also { blurWorkCanvas = it }
        val neededLen = bw * bh
        if (blurPixels.size != neededLen) {
            blurPixels = IntArray(neededLen)
            blurTemp = IntArray(neededLen)
        }

        reusableBlurTargetRect.set(0, 0, bw, bh)
        calculateScreenDrawRectInto(
            bmpWidth = srcBmp.width,
            bmpHeight = srcBmp.height,
            targetRect = reusableBlurTargetRect,
            scaleMode = ScreenScaleMode.CROP,
            outRect = reusableBlurSrcDrawRect
        )
        workBmp.eraseColor(BG_CANVAS_COLOR)
        val previousBlurFilter = blurDrawPaint.colorFilter
        if (colorFilterOverride != null) {
            blurDrawPaint.colorFilter = colorFilterOverride
        }
        try {
            workCanvas.drawBitmap(srcBmp, null, reusableBlurSrcDrawRect, blurDrawPaint)

            workBmp.getPixels(blurPixels, 0, bw, 0, 0, bw, bh)
            applyFastSeparableBoxBlur(blurPixels, blurTemp, bw, bh, radius = 4, passes = 2)
            workBmp.setPixels(blurPixels, 0, bw, 0, 0, bw, bh)

            blurDrawPaint.alpha = layerAlpha
            canvas.drawBitmap(workBmp, null, targetRect, blurDrawPaint)
            blurScrimPaint.alpha = ((118 * layerAlpha) / 255).coerceIn(0, 255)
            canvas.drawRect(targetRect, blurScrimPaint)
        } finally {
            if (colorFilterOverride != null) {
                blurDrawPaint.colorFilter = previousBlurFilter
            }
        }
    }

    private fun applyFastSeparableBoxBlur(
        pixels: IntArray,
        temp: IntArray,
        width: Int,
        height: Int,
        radius: Int,
        passes: Int
    ) {
        val window = radius * 2 + 1
        repeat(passes) {
            // Horizontal pass -> temp
            for (y in 0 until height) {
                val rowOff = y * width
                var sumR = 0
                var sumG = 0
                var sumB = 0
                for (dx in -radius..radius) {
                    val x = dx.coerceIn(0, width - 1)
                    val c = pixels[rowOff + x]
                    sumR += (c ushr 16) and 0xFF
                    sumG += (c ushr 8) and 0xFF
                    sumB += c and 0xFF
                }
                for (x in 0 until width) {
                    val r = (sumR / window).coerceIn(0, 255)
                    val g = (sumG / window).coerceIn(0, 255)
                    val b = (sumB / window).coerceIn(0, 255)
                    temp[rowOff + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

                    val outX = (x - radius).coerceIn(0, width - 1)
                    val inX = (x + radius + 1).coerceIn(0, width - 1)
                    val cOut = pixels[rowOff + outX]
                    val cIn = pixels[rowOff + inX]
                    sumR += ((cIn ushr 16) and 0xFF) - ((cOut ushr 16) and 0xFF)
                    sumG += ((cIn ushr 8) and 0xFF) - ((cOut ushr 8) and 0xFF)
                    sumB += (cIn and 0xFF) - (cOut and 0xFF)
                }
            }
            // Vertical pass -> pixels
            for (x in 0 until width) {
                var sumR = 0
                var sumG = 0
                var sumB = 0
                for (dy in -radius..radius) {
                    val y = dy.coerceIn(0, height - 1)
                    val c = temp[y * width + x]
                    sumR += (c ushr 16) and 0xFF
                    sumG += (c ushr 8) and 0xFF
                    sumB += c and 0xFF
                }
                for (y in 0 until height) {
                    val r = (sumR / window).coerceIn(0, 255)
                    val g = (sumG / window).coerceIn(0, 255)
                    val b = (sumB / window).coerceIn(0, 255)
                    pixels[y * width + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

                    val outY = (y - radius).coerceIn(0, height - 1)
                    val inY = (y + radius + 1).coerceIn(0, height - 1)
                    val cOut = temp[outY * width + x]
                    val cIn = temp[inY * width + x]
                    sumR += ((cIn ushr 16) and 0xFF) - ((cOut ushr 16) and 0xFF)
                    sumG += ((cIn ushr 8) and 0xFF) - ((cOut ushr 8) and 0xFF)
                    sumB += (cIn and 0xFF) - (cOut and 0xFF)
                }
            }
        }
    }

    private fun calculateAspectDrawRectInto(
        bmpWidth: Int,
        bmpHeight: Int,
        targetRect: Rect,
        isCropMode: Boolean,
        outRect: Rect
    ) {
        val bmpAspect = bmpWidth.toFloat() / bmpHeight.coerceAtLeast(1).toFloat()
        if (isCropMode) {
            var w = targetRect.width()
            var h = (w / bmpAspect).toInt()
            if (h < targetRect.height()) {
                h = targetRect.height()
                w = (h * bmpAspect).toInt()
            }
            val drawLeft = targetRect.centerX() - w / 2
            val drawTop = targetRect.centerY() - h / 2
            outRect.set(drawLeft, drawTop, drawLeft + w, drawTop + h)
        } else {
            var w = targetRect.width()
            var h = (w / bmpAspect).toInt()
            if (h > targetRect.height()) {
                h = targetRect.height()
                w = (h * bmpAspect).toInt()
            }
            val drawLeft = targetRect.centerX() - w / 2
            val drawTop = targetRect.centerY() - h / 2
            outRect.set(drawLeft, drawTop, drawLeft + w, drawTop + h)
        }
    }

    fun drawSceneComposition(canvas: Canvas, sources: List<SourceEntity>, isBrbActive: Boolean = false, isPaused: Boolean = false) {
        try {
            canvas.drawColor(BG_CANVAS_COLOR)

            if (isBrbActive || isPaused) {
                drawPauseScreen(canvas)
                return
            }

            canvas.save()
            canvas.clipRect(0, 0, canvasWidth, canvasHeight)
            try {
                synchronized(frameLock) {
                    val sortedSources = sources.filter { it.isVisible }.sortedBy { it.zIndex }

                for (source in sortedSources) {
                    try {
                        val left = (source.posX * canvasWidth).toInt()
                        val top = (source.posY * canvasHeight).toInt()
                        val width = (source.width * canvasWidth).toInt()
                        val height = (source.height * canvasHeight).toInt()
                        val rect = reusableLayerRect
                        rect.set(left, top, left + width, top + height)

                        canvas.save()
                        if (source.rotation != 0f) {
                            canvas.rotate(source.rotation, rect.exactCenterX(), rect.exactCenterY())
                        }

                        val layerAlpha = (source.opacity * 255).toInt().coerceIn(0, 255)
                        layerAlphaPaint.alpha = layerAlpha
                        mediaDrawPaint.alpha = layerAlpha
                        val parsedCfg = getParsedConfig(source.configJson, defaultScreenScaleMode)

                        when (source.sourceType) {
                            SourceType.SCREEN -> {
                                val scaleMode = parsedCfg.scaleMode
                                if (isScreenCaptureInterrupted) {
                                    // System/screen-lock stopped MediaProjection: show Pause/BRB bitmap in SCREEN layer only
                                    val brbBmp = pauseScreenBitmap?.takeIf { !it.isRecycled } ?: getOrCreateDefaultPauseBitmap()
                                    val mode = if (pauseScreenScaleMode == ScreenScaleMode.FIT) {
                                        ScreenScaleMode.FIT
                                    } else {
                                        ScreenScaleMode.CROP
                                    }
                                    calculateScreenDrawRectInto(
                                        bmpWidth = brbBmp.width,
                                        bmpHeight = brbBmp.height,
                                        targetRect = rect,
                                        scaleMode = mode,
                                        outRect = reusableDrawRect
                                    )
                                    pauseDrawPaint.alpha = layerAlpha
                                    canvas.save()
                                    canvas.clipRect(rect)
                                    canvas.drawBitmap(brbBmp, null, reusableDrawRect, pauseDrawPaint)
                                    canvas.restore()
                                } else {
                                    val bmp = screenFrameBitmap?.takeIf { !it.isRecycled }
                                    if (bmp != null) {
                                        calculateScreenDrawRectInto(
                                            bmpWidth = bmp.width,
                                            bmpHeight = bmp.height,
                                            targetRect = rect,
                                            scaleMode = scaleMode,
                                            outRect = reusableDrawRect,
                                            cropOffsetX = parsedCfg.cropOffsetX
                                        )

                                        compositionDrawCount++
                                        val prevLogged = lastLoggedDrawRect
                                        if (compositionDrawCount == 1L || compositionDrawCount % 100L == 0L || prevLogged == null || prevLogged != reusableDrawRect) {
                                            lastLoggedDrawRect = Rect(reusableDrawRect)
                                            Log.i(
                                                TAG,
                                                "DIAGNOSTICS: ScreenBmp=${bmp.width}x${bmp.height}, Canvas=${canvasWidth}x${canvasHeight}, Rect=${rect.width()}x${rect.height()}, DrawRect=$reusableDrawRect, ScaleMode=${scaleMode.id}"
                                            )
                                        }

                                        val look = screenLookSettings
                                        val layerColorAdj = parsedCfg.screenColorAdjustments
                                        val hasLayerColorAdj = !layerColorAdj.isNeutral()
                                        val drawBmp = if (look.hasSharpnessEffect()) {
                                            getOrUpdateSharpenedScreenBitmapLocked(bmp, look.sharpness)
                                        } else {
                                            bmp
                                        }
                                        val layerFilterOverride: ColorMatrixColorFilter? = if (hasLayerColorAdj) {
                                            getOrBuildScreenLayerColorFilterLocked(layerColorAdj, look)
                                        } else {
                                            null
                                        }
                                        val screenPaint = when {
                                            layerFilterOverride != null -> {
                                                screenLayerColorPaint.colorFilter = layerFilterOverride
                                                screenLayerColorPaint.alpha = layerAlpha
                                                screenLayerColorPaint
                                            }
                                            look.hasColorMatrixEffect() -> {
                                                screenLookPaint.alpha = layerAlpha
                                                screenLookPaint
                                            }
                                            else -> layerAlphaPaint
                                        }

                                        canvas.save()
                                        canvas.clipRect(rect)
                                        if (scaleMode == ScreenScaleMode.FIT_BLUR) {
                                            drawBlurredScreenBackground(
                                                canvas = canvas,
                                                srcBmp = bmp,
                                                targetRect = rect,
                                                layerAlpha = layerAlpha,
                                                colorFilterOverride = layerFilterOverride
                                            )
                                        }
                                        canvas.drawBitmap(drawBmp, null, reusableDrawRect, screenPaint)
                                        canvas.restore()
                                    } else {
                                        if (scaleMode == ScreenScaleMode.FIT_NO_BLUR) {
                                            calculateScreenDrawRectInto(
                                                bmpWidth = 16,
                                                bmpHeight = 9,
                                                targetRect = rect,
                                                scaleMode = ScreenScaleMode.FIT_NO_BLUR,
                                                outRect = reusableDrawRect
                                            )
                                            canvas.drawRect(reusableDrawRect, screenPlaceholderBgPaint)
                                            canvas.drawRect(reusableDrawRect, screenPlaceholderBorderPaint)

                                            screenPlaceholderTextPaint.textSize = (14f * cachedScaledDensity).coerceAtLeast(20f)
                                            canvas.drawText(
                                                "📱 SCREEN SHARE (${scaleMode.shortLabel.uppercase()})",
                                                reusableDrawRect.exactCenterX(),
                                                reusableDrawRect.exactCenterY() - 10f,
                                                screenPlaceholderTextPaint
                                            )
                                            screenPlaceholderSubPaint.textSize = (11f * cachedScaledDensity).coerceAtLeast(16f)
                                            canvas.drawText(
                                                "Full gameplay preserved • Transparent edges",
                                                reusableDrawRect.exactCenterX(),
                                                reusableDrawRect.exactCenterY() + 26f,
                                                screenPlaceholderSubPaint
                                            )
                                        } else {
                                            canvas.drawRect(rect, screenPlaceholderBgPaint)
                                            canvas.drawRect(rect, screenPlaceholderBorderPaint)

                                            screenPlaceholderTextPaint.textSize = (14f * cachedScaledDensity).coerceAtLeast(20f)
                                            canvas.drawText(
                                                "📱 SCREEN SHARE (${scaleMode.shortLabel.uppercase()})",
                                                rect.exactCenterX(),
                                                rect.exactCenterY() - 10f,
                                                screenPlaceholderTextPaint
                                            )
                                            screenPlaceholderSubPaint.textSize = (11f * cachedScaledDensity).coerceAtLeast(16f)
                                            val hint = when (scaleMode) {
                                                ScreenScaleMode.FIT -> "Full gameplay preserved • No edge crop"
                                                ScreenScaleMode.FIT_BLUR -> "Full gameplay centered • Blurred background fill"
                                                ScreenScaleMode.FIT_NO_BLUR -> "Full gameplay preserved • Transparent edges"
                                                ScreenScaleMode.CROP -> "Fills canvas • Edges may crop"
                                                ScreenScaleMode.STRETCH -> "Stretched to fill canvas (${canvasWidth}x${canvasHeight})"
                                                ScreenScaleMode.MATCH_SOURCE -> "Matches gameplay aspect (${canvasWidth}x${canvasHeight})"
                                            }
                                            canvas.drawText(hint, rect.exactCenterX(), rect.exactCenterY() + 26f, screenPlaceholderSubPaint)
                                        }
                                    }
                                }
                            }

                            SourceType.CAMERA -> {
                                val camBmp = latestCameraBitmap?.takeIf { !it.isRecycled }
                                if (camBmp != null) {
                                    drawCameraSource(canvas, camBmp, rect, parsedCfg, layerAlphaPaint)
                                } else {
                                    canvas.drawRect(rect, cameraPlaceholderBgPaint)
                                }
                            }

                            SourceType.TEXT -> {
                                drawTextOverlay(canvas, rect, parsedCfg, source.sizePercent)
                            }

                            SourceType.IMAGE -> {
                                drawImageOverlay(canvas, rect, parsedCfg, layerAlphaPaint)
                            }

                            SourceType.VIDEO -> {
                                drawVideoSource(canvas, rect, source.id, parsedCfg, mediaDrawPaint)
                            }

                            SourceType.GIF -> {
                                drawGifSource(canvas, rect, source.id, parsedCfg, mediaDrawPaint)
                            }

                            SourceType.INTRO, SourceType.OUTRO, SourceType.BACKGROUND -> {
                                drawBannerOverlay(canvas, rect, parsedCfg)
                            }

                            SourceType.BROWSER -> {
                                drawBrowserOverlay(canvas, rect, source.id, parsedCfg, mediaDrawPaint)
                            }

                            SourceType.PNGTUBER -> {
                                drawPngTuberOverlay(canvas, rect, source.id, source.configJson, mediaDrawPaint)
                            }
                        }

                        canvas.restore()
                    } catch (e: Exception) {
                        Log.w(TAG, "Error drawing layer ${source.sourceName}: ${e.message}")
                    }
                }
            }
            } finally {
                canvas.restore()
            }
        } catch (e: Exception) {
            Log.e(TAG, "drawSceneComposition top exception: ${e.message}")
        }
    }

    private fun drawCameraSource(
        canvas: Canvas,
        cameraBmp: Bitmap,
        rect: Rect,
        parsedCfg: ParsedSourceConfig,
        paint: Paint
    ) {
        if (parsedCfg.cameraShape == CameraShape.CIRCULAR) {
            val radius = Math.min(rect.width(), rect.height()) / 2f
            reusableClipPath.rewind()
            reusableClipPath.addCircle(rect.exactCenterX(), rect.exactCenterY(), radius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(reusableClipPath)
            canvas.drawBitmap(cameraBmp, null, rect, paint)
            canvas.restore()
            canvas.drawCircle(rect.exactCenterX(), rect.exactCenterY(), radius - 3f, camCircBorderPaint)
        } else {
            canvas.drawBitmap(cameraBmp, null, rect, paint)
            canvas.drawRect(rect, camRectBorderPaint)
        }
    }

    private fun drawTextOverlay(canvas: Canvas, rect: Rect, parsedCfg: ParsedSourceConfig, sizePercent: Int = 100) {
        try {
            textOverlayPaint.color = parsedCfg.textColor
            textOverlayPaint.textSize = if (sizePercent == 100) {
                (parsedCfg.fontSizeSp * cachedScaledDensity).coerceAtLeast(24f)
            } else {
                val scale = sizePercent.coerceIn(10, 300) / 100f
                (parsedCfg.fontSizeSp * cachedScaledDensity * scale).coerceAtLeast(8f)
            }

            textBgPaint.color = parsedCfg.bgColor

            val rx = 16f
            reusableRectF.set(rect)
            canvas.drawRoundRect(reusableRectF, rx, rx, textBgPaint)

            val textWidth = textOverlayPaint.measureText(parsedCfg.text)
            val textX = rect.exactCenterX() - (textWidth / 2f)
            val textY = rect.exactCenterY() - ((textOverlayPaint.descent() + textOverlayPaint.ascent()) / 2f)

            canvas.drawText(parsedCfg.text, textX, textY, textOverlayPaint)
        } catch (e: Exception) {
            Log.w(TAG, "Draw text overlay failed: ${e.message}")
        }
    }

    private fun drawMediaMissingBadge(canvas: Canvas, rect: Rect) {
        canvas.drawRect(rect, screenPlaceholderBgPaint)
        canvas.drawRect(rect, screenPlaceholderBorderPaint)
        val label = "Media missing, file dobara chuno"
        val pillW = (rect.width() * 0.88f).coerceAtMost(420f).coerceAtLeast(minOf(180f, rect.width().toFloat()))
        val pillH = 42f.coerceAtMost(rect.height().toFloat())
        val cx = rect.exactCenterX()
        val cy = rect.exactCenterY()
        reusablePillRectF.set(cx - pillW / 2f, cy - pillH / 2f, cx + pillW / 2f, cy + pillH / 2f)
        canvas.drawRoundRect(reusablePillRectF, 12f, 12f, browserPillPaint)
        browserTextPaint.textSize = (11f * cachedScaledDensity).coerceIn(13f, 18f)
        val textY = cy - ((browserTextPaint.descent() + browserTextPaint.ascent()) / 2f)
        canvas.drawText(label, cx, textY, browserTextPaint)
    }

    private fun drawImageOverlay(canvas: Canvas, rect: Rect, parsedCfg: ParsedSourceConfig, paint: Paint) {
        try {
            val uriStr = parsedCfg.imageUri
            if (imageFailedUris.contains(uriStr) || (uriStr.isEmpty() && parsedCfg.mediaFileName.isNotEmpty())) {
                drawMediaMissingBadge(canvas, rect)
                return
            }
            if (uriStr.isEmpty()) return
            val cachedBmp = imageCache[uriStr]
            if (cachedBmp != null && !cachedBmp.isRecycled) {
                calculateAspectDrawRectInto(
                    bmpWidth = cachedBmp.width,
                    bmpHeight = cachedBmp.height,
                    targetRect = rect,
                    isCropMode = parsedCfg.isCropMode,
                    outRect = reusableDrawRect
                )
                canvas.save()
                canvas.clipRect(rect)
                canvas.drawBitmap(cachedBmp, null, reusableDrawRect, paint)
                canvas.restore()
            } else {
                preloadImage(uriStr)
            }
        } catch (_: Exception) {
            drawMediaMissingBadge(canvas, rect)
        }
    }

    private fun drawBannerOverlay(canvas: Canvas, rect: Rect, parsedCfg: ParsedSourceConfig) {
        val prevBounds = cachedBannerBounds
        if (prevBounds == null || prevBounds != rect) {
            cachedBannerBounds = Rect(rect)
            bannerBgPaint.shader = LinearGradient(
                rect.left.toFloat(), rect.top.toFloat(),
                rect.right.toFloat(), rect.bottom.toFloat(),
                Color.parseColor("#141824"), BG_CANVAS_COLOR,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(rect, bannerBgPaint)
        canvas.drawText(parsedCfg.bannerTitle, rect.exactCenterX(), rect.exactCenterY() - 20f, bannerTitlePaint)
        canvas.drawText(parsedCfg.bannerSubtitle, rect.exactCenterX(), rect.exactCenterY() + 40f, bannerSubPaint)
    }

    private fun drawVideoSource(
        canvas: Canvas,
        rect: Rect,
        sourceId: Long,
        parsedCfg: ParsedSourceConfig,
        paint: Paint
    ) {
        val videoBmp = videoFrameBitmaps[sourceId]
        if (videoBmp != null && !videoBmp.isRecycled) {
            calculateAspectDrawRectInto(
                bmpWidth = videoBmp.width,
                bmpHeight = videoBmp.height,
                targetRect = rect,
                isCropMode = parsedCfg.isCropMode,
                outRect = reusableDrawRect
            )

            canvas.save()
            canvas.clipRect(rect)
            canvas.drawBitmap(videoBmp, null, reusableDrawRect, paint)
            canvas.restore()
        } else if (
            videoLayerStates[sourceId] != VideoLayerStatus.INITIALIZING &&
            (videoLayerStates[sourceId] == VideoLayerStatus.ERROR ||
                (parsedCfg.videoUri.isEmpty() && parsedCfg.mediaFileName.isNotEmpty()))
        ) {
            drawMediaMissingBadge(canvas, rect)
        }
    }

    private fun drawGifSource(
        canvas: Canvas,
        rect: Rect,
        sourceId: Long,
        parsedCfg: ParsedSourceConfig,
        paint: Paint
    ) {
        val gifBmp = gifFrameBitmaps[sourceId]
        if (gifBmp != null && !gifBmp.isRecycled) {
            calculateAspectDrawRectInto(
                bmpWidth = gifBmp.width,
                bmpHeight = gifBmp.height,
                targetRect = rect,
                isCropMode = parsedCfg.isCropMode,
                outRect = reusableDrawRect
            )

            canvas.save()
            canvas.clipRect(rect)
            canvas.drawBitmap(gifBmp, null, reusableDrawRect, paint)
            canvas.restore()
        } else if (
            gifLayerStates[sourceId] != GifLayerStatus.INITIALIZING &&
            (gifLayerStates[sourceId] == GifLayerStatus.ERROR ||
                (parsedCfg.gifUri.isEmpty() && parsedCfg.mediaFileName.isNotEmpty()))
        ) {
            drawMediaMissingBadge(canvas, rect)
        }
    }

    private fun drawBrowserOverlay(
        canvas: Canvas,
        rect: Rect,
        sourceId: Long,
        parsedCfg: ParsedSourceConfig,
        paint: Paint
    ) {
        val browserBmp = browserFrameBitmaps[sourceId]
        if (browserBmp != null && !browserBmp.isRecycled) {
            calculateAspectDrawRectInto(
                bmpWidth = browserBmp.width,
                bmpHeight = browserBmp.height,
                targetRect = rect,
                isCropMode = parsedCfg.isCropMode,
                outRect = reusableDrawRect
            )
            val activePaint = if (browserScreenBlendLayers[sourceId] == true) {
                browserScreenBlendPaint.alpha = paint.alpha
                browserScreenBlendPaint
            } else {
                paint
            }
            canvas.save()
            canvas.clipRect(rect)
            canvas.drawBitmap(browserBmp, null, reusableDrawRect, activePaint)
            canvas.restore()
            return
        }

        val status = browserLayerStates[sourceId]
        val label = when (status) {
            BrowserLayerStatus.OVERLAY_PERMISSION_REQUIRED -> "Overlay permission required"
            BrowserLayerStatus.ERROR -> "Browser overlay error"
            else -> null
        }
        if (label != null) {
            val pillW = (rect.width() * 0.65f).coerceIn(140f, 340f).coerceAtMost(rect.width().toFloat())
            val pillH = 38f.coerceAtMost(rect.height().toFloat())
            val cx = rect.exactCenterX()
            val cy = rect.exactCenterY()
            reusablePillRectF.set(cx - pillW / 2f, cy - pillH / 2f, cx + pillW / 2f, cy + pillH / 2f)
            canvas.drawRoundRect(reusablePillRectF, 12f, 12f, browserPillPaint)
            browserTextPaint.textSize = (11f * cachedScaledDensity).coerceIn(14f, 20f)
            val textY = cy - ((browserTextPaint.descent() + browserTextPaint.ascent()) / 2f)
            canvas.drawText(label, cx, textY, browserTextPaint)
        }
    }

    private fun drawPngTuberOverlay(
        canvas: Canvas,
        rect: Rect,
        sourceId: Long,
        configJson: String,
        paint: Paint
    ) {
        if (rect.width() <= 0 || rect.height() <= 0) return
        val cfg = getParsedPngTuberConfig(configJson)
        val profile = pngTuberRepository.getProfileByIdFast(cfg.profileId)
        val state = evaluatePngTuberStateForFrame(
            sourceId = sourceId,
            config = cfg,
            nowMs = pngTuberTimeMsProvider(),
            rawMicLevel = liveMicLevel
        )

        val padX = (rect.width() * 0.06f).roundToInt()
        val padTop = (rect.height() * 0.09f).roundToInt()
        val padBottom = (rect.height() * 0.03f).roundToInt()
        pngTuberInsetRect.set(
            rect.left + padX,
            rect.top + padTop,
            (rect.right - padX).coerceAtLeast(rect.left + padX + 1),
            (rect.bottom - padBottom).coerceAtLeast(rect.top + padTop + 1)
        )

        val dx = state.offsetXFactor * rect.width()
        val dy = state.offsetYFactor * rect.height()
        val slotUri = profile.resolveSlotUri(isTalking = state.isTalking, isBlinking = state.isBlinking)

        canvas.save()
        canvas.translate(dx, dy)
        if (state.rotationDeg != 0f) {
            canvas.rotate(state.rotationDeg, pngTuberInsetRect.exactCenterX(), pngTuberInsetRect.bottom.toFloat())
        }
        if (cfg.mirrorHorizontal) {
            canvas.scale(-1f, 1f, pngTuberInsetRect.exactCenterX(), pngTuberInsetRect.exactCenterY())
        }

        val cachedBmp = if (slotUri.isNotEmpty()) imageCache[slotUri]?.takeIf { !it.isRecycled } else null
        if (cachedBmp != null) {
            calculateAspectDrawRectInto(
                bmpWidth = cachedBmp.width,
                bmpHeight = cachedBmp.height,
                targetRect = pngTuberInsetRect,
                isCropMode = false,
                outRect = reusableDrawRect
            )
            canvas.drawBitmap(cachedBmp, null, reusableDrawRect, paint)
        } else {
            if (slotUri.isNotEmpty() && !absentBuiltInDrawableUris.contains(slotUri)) {
                preloadImage(slotUri)
            }
            drawVectorPngTuberAvatar(
                canvas = canvas,
                bounds = pngTuberInsetRect,
                isTalking = state.isTalking,
                isBlinking = state.isBlinking,
                alpha = paint.alpha
            )
        }
        canvas.restore()
    }

    private fun drawVectorPngTuberAvatar(
        canvas: Canvas,
        bounds: Rect,
        isTalking: Boolean,
        isBlinking: Boolean,
        alpha: Int
    ) {
        val size = minOf(bounds.width(), bounds.height()).toFloat().coerceAtLeast(16f)
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val headR = size * 0.28f
        val headCy = cy - size * 0.04f

        pngTuberShirtPaint.alpha = alpha
        pngTuberFacePaint.alpha = alpha
        pngTuberHairPaint.alpha = alpha
        pngTuberHeadsetBandPaint.alpha = alpha
        pngTuberAccentPaint.alpha = alpha
        pngTuberEyePaint.alpha = alpha
        pngTuberMouthPaint.alpha = alpha
        pngTuberGlossPaint.alpha = alpha
        pngTuberRingPaint.alpha = if (isTalking) alpha else (alpha * 0.35f).roundToInt()

        // Glow ring when talking
        if (isTalking) {
            pngTuberRingPaint.strokeWidth = (size * 0.03f).coerceAtLeast(2f)
            canvas.drawCircle(cx, headCy, headR * 1.48f, pngTuberRingPaint)
        }

        // Shoulders / hoodie
        pngTuberOvalRectF.set(
            cx - headR * 1.28f,
            headCy + headR * 0.62f,
            cx + headR * 1.28f,
            headCy + headR * 1.85f
        )
        canvas.drawRoundRect(pngTuberOvalRectF, headR * 0.6f, headR * 0.6f, pngTuberShirtPaint)

        // Headset arch
        pngTuberHeadsetBandPaint.strokeWidth = (headR * 0.22f).coerceAtLeast(3f)
        pngTuberOvalRectF.set(
            cx - headR * 1.12f,
            headCy - headR * 1.15f,
            cx + headR * 1.12f,
            headCy + headR * 1.05f
        )
        canvas.drawArc(pngTuberOvalRectF, 185f, 170f, false, pngTuberHeadsetBandPaint)

        // Headset ear cups
        val cupW = headR * 0.34f
        val cupH = headR * 0.72f
        pngTuberOvalRectF.set(cx - headR * 1.26f, headCy - cupH * 0.45f, cx - headR * 1.26f + cupW, headCy + cupH * 0.55f)
        canvas.drawRoundRect(pngTuberOvalRectF, cupW * 0.5f, cupW * 0.5f, pngTuberAccentPaint)
        pngTuberOvalRectF.set(cx + headR * 1.26f - cupW, headCy - cupH * 0.45f, cx + headR * 1.26f, headCy + cupH * 0.55f)
        canvas.drawRoundRect(pngTuberOvalRectF, cupW * 0.5f, cupW * 0.5f, pngTuberAccentPaint)

        // Head
        canvas.drawCircle(cx, headCy, headR, pngTuberFacePaint)

        // Stylised gamer hair crest
        pngTuberOvalRectF.set(cx - headR * 1.02f, headCy - headR * 1.04f, cx + headR * 1.02f, headCy - headR * 0.08f)
        canvas.drawArc(pngTuberOvalRectF, 180f, 180f, true, pngTuberHairPaint)

        // Eyes
        val eyeOffsetX = headR * 0.36f
        val eyeY = headCy - headR * 0.04f
        val eyeR = (headR * 0.14f).coerceAtLeast(2f)
        if (isBlinking) {
            pngTuberEyePaint.strokeWidth = (headR * 0.11f).coerceAtLeast(2f)
            canvas.drawLine(cx - eyeOffsetX - eyeR, eyeY, cx - eyeOffsetX + eyeR, eyeY, pngTuberEyePaint)
            canvas.drawLine(cx + eyeOffsetX - eyeR, eyeY, cx + eyeOffsetX + eyeR, eyeY, pngTuberEyePaint)
        } else {
            canvas.drawCircle(cx - eyeOffsetX, eyeY, eyeR, pngTuberEyePaint)
            canvas.drawCircle(cx + eyeOffsetX, eyeY, eyeR, pngTuberEyePaint)
            val glR = eyeR * 0.38f
            canvas.drawCircle(cx - eyeOffsetX - glR * 0.4f, eyeY - glR * 0.4f, glR, pngTuberGlossPaint)
            canvas.drawCircle(cx + eyeOffsetX - glR * 0.4f, eyeY - glR * 0.4f, glR, pngTuberGlossPaint)
        }

        // Mouth
        val mouthY = headCy + headR * 0.42f
        if (isTalking) {
            val mw = headR * 0.30f
            val mh = headR * 0.24f
            pngTuberOvalRectF.set(cx - mw, mouthY - mh * 0.5f, cx + mw, mouthY + mh)
            canvas.drawOval(pngTuberOvalRectF, pngTuberMouthPaint)
        } else {
            pngTuberMouthPaint.strokeWidth = (headR * 0.10f).coerceAtLeast(2f)
            val mw = headR * 0.24f
            canvas.drawLine(cx - mw, mouthY, cx + mw, mouthY, pngTuberMouthPaint)
        }
    }

    private fun drawPauseScreen(canvas: Canvas) {
        synchronized(frameLock) {
            val activeBmp = pauseScreenBitmap?.takeIf { !it.isRecycled } ?: getOrCreateDefaultPauseBitmap()
            val targetRect = reusablePauseTargetRect
            targetRect.set(0, 0, canvasWidth, canvasHeight)
            val mode = if (pauseScreenScaleMode == ScreenScaleMode.FIT) {
                ScreenScaleMode.FIT
            } else {
                ScreenScaleMode.CROP
            }
            calculateScreenDrawRectInto(
                bmpWidth = activeBmp.width,
                bmpHeight = activeBmp.height,
                targetRect = targetRect,
                scaleMode = mode,
                outRect = reusableDrawRect
            )
            pauseDrawPaint.alpha = 255
            canvas.save()
            canvas.clipRect(targetRect)
            canvas.drawBitmap(activeBmp, null, reusableDrawRect, pauseDrawPaint)

            // Subtle bottom-edge live heartbeat so HW CBR video encoder keeps emitting active frames during pause
            val w = canvasWidth.toFloat().coerceAtLeast(1f)
            val h = canvasHeight.toFloat().coerceAtLeast(1f)
            val rawNow = android.os.SystemClock.uptimeMillis()
            val effectiveNow = if (rawNow <= lastPauseHeartbeatMs) lastPauseHeartbeatMs + 33L else rawNow
            lastPauseHeartbeatMs = effectiveNow

            val barH = (h * 0.008f).coerceIn(3f, 6f)
            val barTop = h - barH
            canvas.drawRect(0f, barTop, w, h, pausePulseBarTrackPaint)

            val cyclePhase = (effectiveNow % 2400L) / 2400f
            val runnerW = (w * 0.28f).coerceAtLeast(24f)
            val runnerLeft = -runnerW + (w + runnerW) * cyclePhase
            pauseBarRectF.set(runnerLeft, barTop, runnerLeft + runnerW, h)
            canvas.drawRoundRect(pauseBarRectF, barH / 2f, barH / 2f, pausePulseBarFillPaint)

            val pulseWave = kotlin.math.sin((effectiveNow % 1200L) / 1200.0 * Math.PI * 2.0) * 0.5 + 0.5
            val dotAlpha = (120 + (pulseWave * 135).roundToInt()).coerceIn(110, 255)
            pauseIndicatorDotPaint.color = Color.argb(dotAlpha, 245, 158, 11)

            val pillFontSize = (h * 0.028f).coerceIn(9f, 20f)
            pauseIndicatorTextPaint.textSize = pillFontSize
            val label = "PAUSED • LIVE"
            val textW = pauseIndicatorTextPaint.measureText(label)
            val dotR = (pillFontSize * 0.32f).coerceIn(2.5f, 6f)
            val padH = (pillFontSize * 0.75f).coerceIn(6f, 16f)
            val padV = (pillFontSize * 0.35f).coerceIn(3f, 8f)
            val gap = (dotR * 1.6f).coerceIn(4f, 10f)
            val pillW = padH * 2f + dotR * 2f + gap + textW
            val pillH = pillFontSize + padV * 2f
            val pillBottom = (barTop - padV).coerceAtLeast(pillH + 2f)
            val pillTop = pillBottom - pillH
            val pillLeft = (w - pillW) / 2f
            reusablePillRectF.set(pillLeft, pillTop, pillLeft + pillW, pillBottom)
            canvas.drawRoundRect(reusablePillRectF, pillH / 2f, pillH / 2f, pauseIndicatorPillPaint)

            val centerY = (pillTop + pillBottom) / 2f
            canvas.drawCircle(pillLeft + padH + dotR, centerY, dotR, pauseIndicatorDotPaint)
            val textBaseline = centerY - (pauseIndicatorTextPaint.descent() + pauseIndicatorTextPaint.ascent()) / 2f
            canvas.drawText(label, pillLeft + padH + dotR * 2f + gap, textBaseline, pauseIndicatorTextPaint)

            canvas.restore()
        }
    }

    fun flushCaches() {
        synchronized(imageCacheOrderLock) {
            imageCache.values.forEach { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            imageCache.clear()
            imageCacheOrder.clear()
        }
        loadingImages.clear()
        absentBuiltInDrawableUris.clear()
        synchronized(configCacheLock) {
            parsedConfigCache.clear()
        }
        synchronized(frameLock) {
            screenFrameBitmap?.recycle()
            screenFrameBitmap = null
            screenFrameCanvas = null
            pauseScreenBitmap?.recycle()
            pauseScreenBitmap = null
            latestCameraBitmap?.recycle()
            latestCameraBitmap = null
        }
        Log.i(TAG, "StudioCanvasCompositor caches and frame buffers flushed.")
    }
}
