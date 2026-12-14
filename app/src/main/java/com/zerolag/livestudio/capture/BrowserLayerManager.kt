package com.zerolag.livestudio.capture

import android.app.Presentation
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.runtime.Immutable
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor.BrowserLayerStatus
import com.zerolag.livestudio.util.CrashReportManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlin.random.Random

class BrowserLayerManager(
    private val context: Context,
    private val compositor: StudioCanvasCompositor,
    private val canDrawOverlaysChecker: () -> Boolean = {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context.applicationContext)
    },
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() }
) {
    enum class RenderMode {
        GPU,
        COMPATIBLE
    }

    @Immutable
    data class AlphaInspectionResult(
        val allSampledAlphaOpaque: Boolean,
        val cornersPureBlack: Boolean,
        val shouldUseScreenBlendFallback: Boolean
    )

    @Immutable
    data class BrowserLayerConfig(
        val url: String = "",
        val width: Int = DEFAULT_WIDTH,
        val height: Int = DEFAULT_HEIGHT,
        val renderQuality: Int = DEFAULT_RENDER_QUALITY,
        val renderMode: RenderMode = DEFAULT_RENDER_MODE,
        val autoRefresh: Boolean = DEFAULT_AUTO_REFRESH,
        val scaleMode: String = DEFAULT_SCALE_MODE,
        val muted: Boolean = false
    )

    @Immutable
    data class BrowserLayerStats(
        val sourceId: Long,
        val width: Int,
        val height: Int,
        val targetFps: Int,
        val actualFps: Int,
        val avgDrawMs: Int,
        val renderQuality: Int,
        val renderMode: RenderMode = DEFAULT_RENDER_MODE,
        val isGpuFallback: Boolean = false,
        val fallbackReason: String? = null,
        val useScreenBlend: Boolean = false,
        val isBlankStuck: Boolean = false
    )

    companion object {
        private const val TAG = "BrowserLayerManager"
        const val MAX_BROWSER_LAYERS = 3
        const val DEFAULT_WIDTH = 1920
        const val DEFAULT_HEIGHT = 1080
        const val MIN_DIMENSION = 128
        const val MAX_WIDTH = 3840
        const val MAX_HEIGHT = 2160
        const val DEFAULT_STREAM_FPS = 30
        const val MIN_STREAM_FPS = 1
        const val MAX_STREAM_FPS = 60
        const val DEFAULT_RENDER_QUALITY = 75
        val DEFAULT_RENDER_MODE = RenderMode.GPU
        const val DEFAULT_AUTO_REFRESH = true
        const val DEFAULT_SCALE_MODE = "FIT"
        const val BLANK_CHECK_GRACE_MS = 3000L
        const val BLANK_CONSECUTIVE_THRESHOLD = 20
        const val BLANK_SAMPLE_COUNT = 64
        const val ALPHA_CHECK_MAX_FRAMES = 30
        const val GPU_FIRST_FRAME_TIMEOUT_MS = 3000L
        const val INACTIVE_HOLDER_TTL_MS = 30L * 60L * 1000L
        const val STATS_THROTTLE_MS = 500L
        const val HEARTBEAT_INTERVAL_MS = 1000L
        const val DIAGNOSTIC_BREADCRUMB_THROTTLE_MS = 10_000L
        const val GPU_FALLBACK_STATUS_TEXT = "GPU render fail, compatible mode"

        fun parseRenderMode(raw: String?): RenderMode {
            return if (raw?.trim()?.equals("COMPATIBLE", ignoreCase = true) == true) {
                RenderMode.COMPATIBLE
            } else {
                RenderMode.GPU
            }
        }

        fun sanitizeRenderQuality(raw: Int): Int = when {
            raw <= 60 -> 50
            raw >= 90 -> 100
            else -> 75
        }

        fun computeScaledBitmapSize(width: Int, height: Int, renderQuality: Int): Pair<Int, Int> {
            val safeW = width.coerceIn(MIN_DIMENSION, MAX_WIDTH)
            val safeH = height.coerceIn(MIN_DIMENSION, MAX_HEIGHT)
            val q = sanitizeRenderQuality(renderQuality) / 100f
            return (safeW * q).roundToInt().coerceAtLeast(64) to (safeH * q).roundToInt().coerceAtLeast(64)
        }

        fun isAllowedHttpsUrl(rawUrl: String?): Boolean {
            val trimmed = rawUrl?.trim().orEmpty()
            if (!trimmed.startsWith("https://", ignoreCase = true)) return false
            return try {
                val parsed = Uri.parse(trimmed)
                parsed.scheme?.equals("https", ignoreCase = true) == true &&
                    !parsed.host.isNullOrBlank()
            } catch (_: Throwable) {
                false
            }
        }

        fun redactUrlForLog(rawUrl: String): String {
            return CrashReportManager.redactUrlToHostOnly(rawUrl)
        }

        fun parseConfig(configJson: String): BrowserLayerConfig {
            return try {
                val json = JSONObject(configJson)
                BrowserLayerConfig(
                    url = json.optString("url", "").trim(),
                    width = json.optInt("width", DEFAULT_WIDTH).coerceIn(MIN_DIMENSION, MAX_WIDTH),
                    height = json.optInt("height", DEFAULT_HEIGHT).coerceIn(MIN_DIMENSION, MAX_HEIGHT),
                    renderQuality = sanitizeRenderQuality(json.optInt("renderQuality", DEFAULT_RENDER_QUALITY)),
                    renderMode = parseRenderMode(json.optString("renderMode", DEFAULT_RENDER_MODE.name)),
                    autoRefresh = json.optBoolean("autoRefresh", DEFAULT_AUTO_REFRESH),
                    scaleMode = json.optString("scaleMode", DEFAULT_SCALE_MODE).ifBlank { DEFAULT_SCALE_MODE },
                    muted = json.optBoolean("muted", false)
                )
            } catch (_: Throwable) {
                BrowserLayerConfig()
            }
        }

        fun buildConfigJson(
            url: String,
            width: Int = DEFAULT_WIDTH,
            height: Int = DEFAULT_HEIGHT,
            renderQuality: Int = DEFAULT_RENDER_QUALITY,
            renderMode: RenderMode = DEFAULT_RENDER_MODE,
            autoRefresh: Boolean = DEFAULT_AUTO_REFRESH,
            scaleMode: String = DEFAULT_SCALE_MODE,
            muted: Boolean = false
        ): String {
            return JSONObject().apply {
                put("url", url.trim())
                put("width", width.coerceIn(MIN_DIMENSION, MAX_WIDTH))
                put("height", height.coerceIn(MIN_DIMENSION, MAX_HEIGHT))
                put("renderQuality", sanitizeRenderQuality(renderQuality))
                put("renderMode", renderMode.name)
                put("autoRefresh", autoRefresh)
                put("scaleMode", scaleMode.ifBlank { DEFAULT_SCALE_MODE })
                put("muted", muted)
            }.toString()
        }

        fun computeEffectiveMuted(layerMuted: Boolean, globalInternalMuted: Boolean): Boolean {
            return layerMuted || globalInternalMuted
        }

        fun createDensity160WebViewContext(baseContext: Context): Context {
            val appCtx = baseContext.applicationContext ?: baseContext
            val densityCtx = try {
                val config = Configuration(appCtx.resources.configuration).apply {
                    densityDpi = DisplayMetrics.DENSITY_MEDIUM // 160 dpi -> 1 CSS px = 1 device px
                }
                appCtx.createConfigurationContext(config)
            } catch (_: Throwable) {
                appCtx
            }
            return ContextThemeWrapper(densityCtx, android.R.style.Theme_DeviceDefault)
        }

        fun buildOffscreenOverlayLayoutParams(
            width: Int,
            height: Int,
            sdkInt: Int = Build.VERSION.SDK_INT
        ): WindowManager.LayoutParams {
            val safeW = width.coerceIn(MIN_DIMENSION, MAX_WIDTH)
            val safeH = height.coerceIn(MIN_DIMENSION, MAX_HEIGHT)
            val windowType = if (sdkInt >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            return WindowManager.LayoutParams(
                safeW,
                safeH,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
                alpha = 0f
            }
        }

        fun isBitmapMostlyBlankSampled(
            bitmap: Bitmap,
            sampleCount: Int = BLANK_SAMPLE_COUNT,
            random: Random = Random.Default
        ): Boolean {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return true
            val w = bitmap.width
            val h = bitmap.height
            val samples = sampleCount.coerceAtLeast(1)
            for (i in 0 until samples) {
                val px = random.nextInt(w)
                val py = random.nextInt(h)
                if (Color.alpha(bitmap.getPixel(px, py)) != 0) {
                    return false
                }
            }
            return true
        }

        fun inspectBitmapAlphaForScreenBlend(
            bitmap: Bitmap,
            sampleCount: Int = BLANK_SAMPLE_COUNT,
            random: Random = Random.Default
        ): AlphaInspectionResult {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
                return AlphaInspectionResult(
                    allSampledAlphaOpaque = false,
                    cornersPureBlack = false,
                    shouldUseScreenBlendFallback = false
                )
            }
            val w = bitmap.width
            val h = bitmap.height
            val samples = sampleCount.coerceAtLeast(1)
            var allOpaque = true
            for (i in 0 until samples) {
                val px = random.nextInt(w)
                val py = random.nextInt(h)
                if (Color.alpha(bitmap.getPixel(px, py)) < 255) {
                    allOpaque = false
                    break
                }
            }
            if (!allOpaque) {
                return AlphaInspectionResult(
                    allSampledAlphaOpaque = false,
                    cornersPureBlack = false,
                    shouldUseScreenBlendFallback = false
                )
            }

            val c00 = bitmap.getPixel(0, 0)
            val c10 = bitmap.getPixel(w - 1, 0)
            val c01 = bitmap.getPixel(0, h - 1)
            val c11 = bitmap.getPixel(w - 1, h - 1)
            val cornersBlack = listOf(c00, c10, c01, c11).all { px ->
                Color.alpha(px) == 255 && (px and 0x00FFFFFF) == 0
            }

            return AlphaInspectionResult(
                allSampledAlphaOpaque = true,
                cornersPureBlack = cornersBlack,
                shouldUseScreenBlendFallback = cornersBlack
            )
        }

        fun formatActiveStatusText(stats: BrowserLayerStats): String {
            if (stats.isGpuFallback) {
                return "$GPU_FALLBACK_STATUS_TEXT (${stats.width}x${stats.height} @ ${stats.targetFps}fps, actual ${stats.actualFps}fps)"
            }
            val modeTag = if (stats.renderMode == RenderMode.GPU) "GPU" else "Compat"
            return "Active $modeTag ${stats.width}x${stats.height} @ ${stats.targetFps}fps (actual ${stats.actualFps}fps, draw ${stats.avgDrawMs}ms)"
        }

        internal fun buildMuteJavaScript(muted: Boolean): String {
            val flag = if (muted) "true" else "false"
            return """
                (function() {
                    try {
                        window.__zeroLagMuted = $flag;
                        var els = document.querySelectorAll('audio, video');
                        for (var i = 0; i < els.length; i++) {
                            els[i].muted = $flag;
                        }
                    } catch (e) {}
                })();
            """.trimIndent()
        }
    }

    internal class BrowserHolder(
        val sourceId: Long,
        var url: String,
        var width: Int,
        var height: Int,
        var renderQuality: Int,
        var requestedRenderMode: RenderMode,
        var effectiveRenderMode: RenderMode,
        var autoRefresh: Boolean,
        var isMuted: Boolean,
        var webView: WebView? = null,
        var presentation: Presentation? = null,
        var virtualDisplay: VirtualDisplay? = null,
        var imageReader: ImageReader? = null,
        var gpuHandlerThread: HandlerThread? = null,
        var gpuHandler: Handler? = null,
        var gpuTimeoutRunnable: Runnable? = null,
        var isAttachedToWindow: Boolean = false,
        var isActiveInScene: Boolean = true,
        @Volatile var isStaged: Boolean = false,
        var inactiveSinceMs: Long = 0L,
        var bitmapA: Bitmap? = null,
        var canvasA: Canvas? = null,
        var bitmapB: Bitmap? = null,
        var canvasB: Canvas? = null,
        var paddedBuffer: Bitmap? = null,
        var blitCanvas: Canvas? = null,
        var useBufferA: Boolean = true,
        var stagedFirstBitmap: Bitmap? = null,
        var stagedScreenBlend: Boolean = false,
        @Volatile var isReleased: Boolean = false,
        @Volatile var isPaused: Boolean = false,
        @Volatile var hasError: Boolean = false,
        @Volatile var lastEffectiveMuted: Boolean? = null,
        var captureRunnable: Runnable? = null,
        var pageFinishedAtMs: Long = 0L,
        var firstNonBlankAtMs: Long = 0L,
        var firstFrameAtMs: Long = 0L,
        var setupStartAtMs: Long = 0L,
        @Volatile var gpuFramesReceived: Long = 0L,
        @Volatile var lastAcceptedFrameMs: Long = 0L,
        var gpuAlphaInspectionCount: Int = 0,
        var alphaCheckFinalized: Boolean = false,
        var alphaResultLogged: Boolean = false,
        @Volatile var useScreenBlend: Boolean = false,
        @Volatile var isGpuFallback: Boolean = false,
        var gpuFallbackReason: String? = null,
        var consecutiveBlankCount: Int = 0,
        var hasAttemptedBlankRecovery: Boolean = false,
        var isBlankStuck: Boolean = false,
        var avgDrawMs: Float = 0f,
        var drawSamples: Int = 0,
        var fpsWindowStartMs: Long = 0L,
        var fpsFrameCount: Int = 0,
        var actualFps: Int = 0,
        var lastDiagLogMs: Long = 0L,
        var loadCount: Int = 0,
        var onStagedReadyCallback: ((Long) -> Unit)? = null
    ) {
        val gpuLock = Any()
        val trailingFramePending = AtomicBoolean(false)
        var gpuTrailingRunnable: Runnable? = null
        var heartbeatRunnable: Runnable? = null
        val lastTrailingBreadcrumbMs = AtomicLong(-1L)
        val lastHeartbeatBreadcrumbMs = AtomicLong(-1L)
        @Volatile var lastHeartbeatFiredMs: Long = 0L
        val gpuSrcPaint = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
            isFilterBitmap = false
        }
        val redactedUrl: String get() = redactUrlForLog(url)
    }

    private class BrowserPresentation(
        outerContext: Context,
        display: android.view.Display,
        private val contentView: View
    ) : Presentation(outerContext, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            try {
                window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                window?.setFormat(PixelFormat.TRANSLUCENT)
                window?.addFlags(
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                )
            } catch (_: Throwable) {}
            setContentView(
                contentView,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeHolders = ConcurrentHashMap<Long, BrowserHolder>()
    private val stagedHolders = ConcurrentHashMap<Long, BrowserHolder>()

    private val _layerStats = MutableStateFlow<Map<Long, BrowserLayerStats>>(emptyMap())
    val layerStats: StateFlow<Map<Long, BrowserLayerStats>> = _layerStats.asStateFlow()

    @Volatile
    private var defaultTransparentPoster: Bitmap? = null

    @Volatile
    private var isGloballyPaused: Boolean = false

    @Volatile
    private var lastGlobalInternalMuted: Boolean = false

    @Volatile
    private var lastHasInternalCapture: Boolean = false

    @Volatile
    private var currentStreamTargetFps: Int = DEFAULT_STREAM_FPS

    private var inactiveExpiryRunnable: Runnable? = null

    internal class GpuFrameData(
        val width: Int,
        val height: Int,
        val pixelStride: Int,
        val rowStride: Int,
        val buffer: ByteBuffer,
        private val onClose: () -> Unit = {}
    ) {
        fun close() = onClose()
    }

    @Volatile
    internal var gpuFrameAcquirerForTest: ((ImageReader) -> GpuFrameData?)? = null

    internal fun getActiveHolderCountForTest(): Int = activeHolders.size

    fun getAliveHolderCount(): Int = activeHolders.size + stagedHolders.size

    internal fun getStagedHolderCountForTest(): Int = stagedHolders.size

    internal fun getHolderIdsForTest(): Set<Long> = activeHolders.keys.toSet()

    internal fun getHolderForTest(sourceId: Long): BrowserHolder? = activeHolders[sourceId] ?: stagedHolders[sourceId]

    fun updateStreamFps(fps: Int) {
        val sanitized = fps.coerceIn(MIN_STREAM_FPS, MAX_STREAM_FPS)
        if (currentStreamTargetFps == sanitized) return
        currentStreamTargetFps = sanitized
        runOnMain {
            for (holder in activeHolders.values) {
                if (!holder.isReleased && holder.isActiveInScene) {
                    publishStats(holder)
                    if (holder.effectiveRenderMode == RenderMode.COMPATIBLE) {
                        rescheduleCompatibleCapture(holder)
                    }
                }
            }
        }
    }

    @Synchronized
    fun stageSources(
        sources: List<SourceEntity>,
        isInternalMuted: Boolean = lastGlobalInternalMuted,
        hasInternalCapture: Boolean = lastHasInternalCapture,
        targetFps: Int = currentStreamTargetFps,
        onLayerReadyOrFailed: (Long) -> Unit
    ): Set<Long> {
        lastGlobalInternalMuted = isInternalMuted
        lastHasInternalCapture = hasInternalCapture
        currentStreamTargetFps = targetFps.coerceIn(MIN_STREAM_FPS, MAX_STREAM_FPS)

        cancelStagedSources()

        val browserSources = sources
            .filter { it.sourceType == SourceType.BROWSER }
            .take(MAX_BROWSER_LAYERS)

        val stagedIds = mutableSetOf<Long>()
        for (source in browserSources) {
            val cfg = parseConfig(source.configJson)
            if (!isAllowedHttpsUrl(cfg.url)) {
                onLayerReadyOrFailed(source.id)
                continue
            }
            val existing = activeHolders[source.id]
            if (existing != null && !existing.isReleased &&
                existing.url == cfg.url &&
                existing.width == cfg.width &&
                existing.height == cfg.height &&
                existing.renderQuality == cfg.renderQuality &&
                existing.requestedRenderMode == cfg.renderMode
            ) {
                onLayerReadyOrFailed(source.id)
                continue
            }

            stagedIds.add(source.id)
            val holder = BrowserHolder(
                sourceId = source.id,
                url = cfg.url,
                width = cfg.width,
                height = cfg.height,
                renderQuality = cfg.renderQuality,
                requestedRenderMode = cfg.renderMode,
                effectiveRenderMode = cfg.renderMode,
                autoRefresh = cfg.autoRefresh,
                isMuted = cfg.muted,
                isActiveInScene = false,
                isStaged = true,
                isPaused = false,
                setupStartAtMs = clockMs(),
                onStagedReadyCallback = onLayerReadyOrFailed
            )
            stagedHolders[source.id] = holder
            CrashReportManager.recordBreadcrumb(
                TAG,
                "browser=${source.id} stage renderMode=${cfg.renderMode.name} ${holder.redactedUrl} ${cfg.width}x${cfg.height} q=${cfg.renderQuality}%"
            )
            runOnMain {
                if (holder.isReleased || stagedHolders[source.id] !== holder) {
                    onLayerReadyOrFailed(source.id)
                    return@runOnMain
                }
                setupPipelineForHolder(holder, hasInternalCapture)
            }
        }
        return stagedIds
    }

    @Synchronized
    fun commitStagedSources(
        sources: List<SourceEntity>,
        isPaused: Boolean = isGloballyPaused,
        isInternalMuted: Boolean = lastGlobalInternalMuted,
        hasInternalCapture: Boolean = lastHasInternalCapture,
        targetFps: Int = currentStreamTargetFps,
        restartFromStart: Boolean = true
    ) {
        isGloballyPaused = isPaused
        lastGlobalInternalMuted = isInternalMuted
        lastHasInternalCapture = hasInternalCapture
        currentStreamTargetFps = targetFps.coerceIn(MIN_STREAM_FPS, MAX_STREAM_FPS)

        pruneExpiredInactiveHolders()

        val browserSources = sources
            .filter { it.sourceType == SourceType.BROWSER }
            .take(MAX_BROWSER_LAYERS)
        val activeIds = browserSources.map { it.id }.toSet()

        // 1. Deactivate or unload old scene layers not present in target scene
        for (existingId in activeHolders.keys.toList()) {
            if (existingId !in activeIds) {
                val existing = activeHolders[existingId] ?: continue
                if (existing.autoRefresh) {
                    releaseSource(existingId)
                } else if (existing.isActiveInScene) {
                    deactivateHolderPreservingState(existing)
                }
            }
        }

        // 2. Enforce max 3 alive holders (evict oldest inactive first before promoting staged)
        val stagedOrNewNeeded = browserSources.count { src ->
            isAllowedHttpsUrl(parseConfig(src.configJson).url) &&
                activeHolders[src.id]?.let { !it.isReleased } != true
        }
        val excess = (activeHolders.size + stagedOrNewNeeded) - MAX_BROWSER_LAYERS
        if (excess > 0) {
            val inactiveOldestFirst = activeHolders.values
                .filter { !it.isActiveInScene }
                .sortedBy { it.inactiveSinceMs }
            for (victim in inactiveOldestFirst.take(excess)) {
                releaseSource(victim.sourceId)
            }
        }

        // 3. Promote matching staged holders and release unused staged ones
        val stagedSnapshot = stagedHolders.values.toList()
        for (staged in stagedSnapshot) {
            if (staged.sourceId !in activeIds || staged.isReleased) {
                stagedHolders.remove(staged.sourceId, staged)
                releaseHolder(staged)
            }
        }

        val promotedIds = mutableSetOf<Long>()
        for (source in browserSources) {
            val cfg = parseConfig(source.configJson)
            if (!isAllowedHttpsUrl(cfg.url)) {
                stagedHolders.remove(source.id)?.let { releaseHolder(it) }
                releaseSource(source.id)
                compositor.setBrowserLayerStatus(source.id, BrowserLayerStatus.ERROR)
                continue
            }

            val promoted = stagedHolders.remove(source.id)
            if (promoted != null && !promoted.isReleased) {
                promotedIds.add(source.id)
                val prev = activeHolders.put(source.id, promoted)
                if (prev != null && prev !== promoted) {
                    releaseHolder(prev)
                }
                promoted.isStaged = false
                promoted.onStagedReadyCallback = null
                promoted.isActiveInScene = true
                promoted.inactiveSinceMs = 0L
                promoted.isPaused = isPaused
                promoted.autoRefresh = cfg.autoRefresh
                promoted.isMuted = cfg.muted
                applyEffectiveMute(promoted, hasInternalCapture)

                val stagedBmp = promoted.stagedFirstBitmap
                promoted.stagedFirstBitmap = null
                if (stagedBmp != null && !stagedBmp.isRecycled) {
                    compositor.updateBrowserFrame(
                        source.id,
                        stagedBmp,
                        markReady = true,
                        screenBlend = promoted.stagedScreenBlend
                    )
                } else {
                    val status = when {
                        promoted.hasError -> BrowserLayerStatus.ERROR
                        promoted.isBlankStuck -> BrowserLayerStatus.BLANK
                        promoted.effectiveRenderMode == RenderMode.COMPATIBLE &&
                            !promoted.isAttachedToWindow && !canDrawOverlaysChecker() -> BrowserLayerStatus.OVERLAY_PERMISSION_REQUIRED
                        else -> BrowserLayerStatus.INITIALIZING
                    }
                    compositor.setBrowserLayerStatus(source.id, status)
                }

                runOnMain {
                    if (promoted.isReleased || activeHolders[source.id] !== promoted) return@runOnMain
                    if (isPaused) {
                        cancelHeartbeat(promoted)
                        try { promoted.webView?.onPause() } catch (_: Throwable) {}
                    } else {
                        try {
                            promoted.webView?.resumeTimers()
                            promoted.webView?.onResume()
                        } catch (_: Throwable) {}
                        if (promoted.effectiveRenderMode == RenderMode.COMPATIBLE) {
                            captureCompatibleFrameOnce(promoted)
                            rescheduleCompatibleCapture(promoted)
                        }
                        scheduleHeartbeat(promoted)
                    }
                    publishStats(promoted)
                }
            }
        }

        // Sync any already-active or preserved-inactive sources in target scene (skipping newly promoted staged ones)
        syncSources(
            sources = sources,
            isPaused = isPaused,
            isInternalMuted = isInternalMuted,
            hasInternalCapture = hasInternalCapture,
            targetFps = targetFps,
            forceReloadAutoRefresh = restartFromStart,
            skipIds = promotedIds
        )
    }

    @Synchronized
    fun cancelStagedSources() {
        val remaining = stagedHolders.values.toList()
        stagedHolders.clear()
        for (holder in remaining) {
            holder.onStagedReadyCallback = null
            holder.stagedFirstBitmap = null
            releaseHolder(holder, clearCompositor = false)
        }
    }

    @Synchronized
    fun syncSources(
        sources: List<SourceEntity>,
        isPaused: Boolean = isGloballyPaused,
        isInternalMuted: Boolean = lastGlobalInternalMuted,
        hasInternalCapture: Boolean = lastHasInternalCapture,
        targetFps: Int = currentStreamTargetFps,
        forceReloadAutoRefresh: Boolean = false
    ) {
        syncSources(
            sources = sources,
            isPaused = isPaused,
            isInternalMuted = isInternalMuted,
            hasInternalCapture = hasInternalCapture,
            targetFps = targetFps,
            forceReloadAutoRefresh = forceReloadAutoRefresh,
            skipIds = emptySet()
        )
    }

    @Synchronized
    private fun syncSources(
        sources: List<SourceEntity>,
        isPaused: Boolean,
        isInternalMuted: Boolean,
        hasInternalCapture: Boolean,
        targetFps: Int,
        forceReloadAutoRefresh: Boolean,
        skipIds: Set<Long>
    ) {
        isGloballyPaused = isPaused
        lastGlobalInternalMuted = isInternalMuted
        lastHasInternalCapture = hasInternalCapture
        currentStreamTargetFps = targetFps.coerceIn(MIN_STREAM_FPS, MAX_STREAM_FPS)

        pruneExpiredInactiveHolders()

        val browserSources = sources
            .filter { it.sourceType == SourceType.BROWSER }
            .take(MAX_BROWSER_LAYERS)
        val activeIds = browserSources.map { it.id }.toSet()

        // Handle layers that are no longer in the active scene
        for (existingId in activeHolders.keys.toList()) {
            if (existingId !in activeIds) {
                val existing = activeHolders[existingId] ?: continue
                if (existing.autoRefresh) {
                    releaseSource(existingId)
                } else if (existing.isActiveInScene) {
                    deactivateHolderPreservingState(existing)
                }
            }
        }

        // Enforce total max 3 alive holders (active + preserved inactive): evict oldest inactive first
        val newHoldersNeeded = browserSources.count { src ->
            isAllowedHttpsUrl(parseConfig(src.configJson).url) &&
                activeHolders[src.id]?.let { !it.isReleased } != true
        }
        val excess = (activeHolders.size + newHoldersNeeded) - MAX_BROWSER_LAYERS
        if (excess > 0) {
            val inactiveOldestFirst = activeHolders.values
                .filter { !it.isActiveInScene }
                .sortedBy { it.inactiveSinceMs }
            for (victim in inactiveOldestFirst.take(excess)) {
                releaseSource(victim.sourceId)
            }
        }

        for (source in browserSources) {
            if (source.id in skipIds) continue
            val cfg = parseConfig(source.configJson)
            if (!isAllowedHttpsUrl(cfg.url)) {
                releaseSource(source.id)
                compositor.setBrowserLayerStatus(source.id, BrowserLayerStatus.ERROR)
                Log.w(TAG, "Blocked invalid/non-HTTPS URL for browser layer ${source.id}")
                continue
            }

            val existing = activeHolders[source.id]
            if (existing != null && !existing.isReleased) {
                val wasInactive = !existing.isActiveInScene
                val urlChanged = existing.url != cfg.url
                val sizeChanged = existing.width != cfg.width || existing.height != cfg.height
                val qualityChanged = existing.renderQuality != cfg.renderQuality
                val renderModeChanged = existing.requestedRenderMode != cfg.renderMode
                val autoRefreshChanged = existing.autoRefresh != cfg.autoRefresh
                val muteChanged = existing.isMuted != cfg.muted

                existing.url = cfg.url
                existing.width = cfg.width
                existing.height = cfg.height
                existing.renderQuality = cfg.renderQuality
                existing.requestedRenderMode = cfg.renderMode
                existing.autoRefresh = cfg.autoRefresh
                existing.isMuted = cfg.muted
                existing.isActiveInScene = true
                existing.isStaged = false
                existing.inactiveSinceMs = 0L
                existing.isPaused = isPaused

                val effectiveMuted = computeEffectiveMuted(cfg.muted, isInternalMuted)
                val effectiveMuteChanged = existing.lastEffectiveMuted != effectiveMuted

                val shouldReloadForAutoRefresh = existing.autoRefresh && (wasInactive || forceReloadAutoRefresh)
                if (!wasInactive && !urlChanged && !sizeChanged && !qualityChanged &&
                    !renderModeChanged && !autoRefreshChanged && !muteChanged && !effectiveMuteChanged &&
                    !shouldReloadForAutoRefresh && existing.webView != null
                ) {
                    runOnMain {
                        if (existing.isReleased || activeHolders[source.id] !== existing || !existing.isActiveInScene) return@runOnMain
                        if (existing.isPaused || isGloballyPaused) {
                            cancelHeartbeat(existing)
                        } else if (existing.heartbeatRunnable == null) {
                            scheduleHeartbeat(existing)
                        }
                    }
                    publishStats(existing)
                    continue
                }

                runOnMain {
                    if (existing.isReleased || activeHolders[source.id] !== existing || !existing.isActiveInScene) return@runOnMain
                    if (existing.webView == null || renderModeChanged) {
                        existing.effectiveRenderMode = cfg.renderMode
                        existing.isGpuFallback = false
                        existing.gpuFallbackReason = null
                        teardownRenderResourcesOnly(existing)
                        setupPipelineForHolder(existing, hasInternalCapture)
                        return@runOnMain
                    }
                    if (sizeChanged || qualityChanged) {
                        if (existing.effectiveRenderMode == RenderMode.GPU) {
                            teardownRenderResourcesOnly(existing)
                            setupPipelineForHolder(existing, hasInternalCapture)
                            return@runOnMain
                        } else {
                            updateCompatibleWindowAndBuffers(existing, resizeWindow = sizeChanged)
                        }
                    }
                    if (wasInactive || effectiveMuteChanged) {
                        applyEffectiveMute(existing, hasInternalCapture)
                    }
                    if (wasInactive) {
                        if (!existing.isPaused && !isGloballyPaused) {
                            try {
                                existing.webView?.resumeTimers()
                                existing.webView?.onResume()
                            } catch (_: Throwable) {}
                        }
                        if (existing.effectiveRenderMode == RenderMode.COMPATIBLE && !existing.isAttachedToWindow) {
                            attachToOffscreenOverlayIfPermitted(existing)
                        }
                    }
                    if (urlChanged || shouldReloadForAutoRefresh) {
                        resetDiagnostics(existing)
                        existing.hasError = false
                        existing.loadCount++
                        compositor.setBrowserLayerStatus(source.id, BrowserLayerStatus.INITIALIZING)
                        CrashReportManager.recordBreadcrumb(TAG, "browser=${source.id} loadUrl ${existing.redactedUrl}")
                        existing.webView?.loadUrl(cfg.url)
                    } else if (wasInactive) {
                        val targetStatus = when {
                            existing.hasError -> BrowserLayerStatus.ERROR
                            existing.isBlankStuck -> BrowserLayerStatus.BLANK
                            existing.effectiveRenderMode == RenderMode.COMPATIBLE &&
                                !existing.isAttachedToWindow && !canDrawOverlaysChecker() -> BrowserLayerStatus.OVERLAY_PERMISSION_REQUIRED
                            else -> BrowserLayerStatus.READY
                        }
                        compositor.setBrowserLayerStatus(source.id, targetStatus)
                        if (!existing.isPaused && !isGloballyPaused && existing.effectiveRenderMode == RenderMode.COMPATIBLE) {
                            captureCompatibleFrameOnce(existing)
                        }
                    }
                    publishStats(existing)
                    if (existing.effectiveRenderMode == RenderMode.COMPATIBLE) {
                        rescheduleCompatibleCapture(existing)
                    }
                    if (existing.isPaused || isGloballyPaused) {
                        cancelHeartbeat(existing)
                    } else if (existing.heartbeatRunnable == null) {
                        scheduleHeartbeat(existing)
                    }
                }
            } else {
                val holder = BrowserHolder(
                    sourceId = source.id,
                    url = cfg.url,
                    width = cfg.width,
                    height = cfg.height,
                    renderQuality = cfg.renderQuality,
                    requestedRenderMode = cfg.renderMode,
                    effectiveRenderMode = cfg.renderMode,
                    autoRefresh = cfg.autoRefresh,
                    isMuted = cfg.muted,
                    isActiveInScene = true,
                    isStaged = false,
                    isPaused = isPaused,
                    setupStartAtMs = clockMs()
                )
                activeHolders[source.id] = holder
                compositor.setBrowserLayerStatus(source.id, BrowserLayerStatus.INITIALIZING)
                publishStats(holder)
                CrashReportManager.recordBreadcrumb(
                    TAG,
                    "browser=${source.id} init renderMode=${cfg.renderMode.name} ${holder.redactedUrl} ${cfg.width}x${cfg.height} q=${cfg.renderQuality}% autoRefresh=${cfg.autoRefresh} targetFps=$currentStreamTargetFps"
                )
                runOnMain {
                    if (holder.isReleased || activeHolders[source.id] !== holder) return@runOnMain
                    setupPipelineForHolder(holder, hasInternalCapture)
                }
            }
        }

        scheduleInactiveExpiryCheck()
        updateGlobalTimersState()
    }

    private fun deactivateHolderPreservingState(holder: BrowserHolder) {
        holder.isActiveInScene = false
        holder.isPaused = true
        holder.lastEffectiveMuted = true
        holder.inactiveSinceMs = clockMs()
        holder.trailingFramePending.set(false)
        holder.gpuTrailingRunnable?.let { holder.gpuHandler?.removeCallbacks(it) }
        holder.gpuTrailingRunnable = null
        compositor.clearBrowserFrame(holder.sourceId, clearStatus = true)
        removeStats(holder.sourceId)
        CrashReportManager.recordBreadcrumb(TAG, "browser=${holder.sourceId} pausedInBackground ${holder.redactedUrl}")
        runOnMain {
            if (holder.isReleased || holder.isActiveInScene) return@runOnMain
            cancelHeartbeat(holder)
            holder.captureRunnable?.let { mainHandler.removeCallbacks(it) }
            holder.captureRunnable = null
            holder.gpuTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            holder.gpuTimeoutRunnable = null
            setWebViewMutedDirect(holder.webView, true)
            holder.lastEffectiveMuted = true
            try {
                holder.webView?.onPause()
            } catch (_: Throwable) {}
            updateGlobalTimersState()
        }
    }

    internal fun pruneExpiredInactiveHolders(nowMs: Long = clockMs()) {
        for (holder in activeHolders.values.toList()) {
            if (!holder.isActiveInScene && holder.inactiveSinceMs > 0L &&
                (nowMs - holder.inactiveSinceMs) >= INACTIVE_HOLDER_TTL_MS
            ) {
                Log.i(TAG, "Releasing browser layer ${holder.sourceId} after 30min inactivity (${holder.redactedUrl})")
                releaseSource(holder.sourceId)
            }
        }
    }

    private fun scheduleInactiveExpiryCheck() {
        runOnMain {
            inactiveExpiryRunnable?.let { mainHandler.removeCallbacks(it) }
            val inactiveHolders = activeHolders.values.filter { !it.isReleased && !it.isActiveInScene && it.inactiveSinceMs > 0L }
            if (inactiveHolders.isEmpty()) {
                inactiveExpiryRunnable = null
                return@runOnMain
            }
            val now = clockMs()
            val minRemaining = inactiveHolders.minOf {
                (INACTIVE_HOLDER_TTL_MS - (now - it.inactiveSinceMs)).coerceAtLeast(1000L)
            }
            val runnable = Runnable {
                pruneExpiredInactiveHolders()
                scheduleInactiveExpiryCheck()
            }
            inactiveExpiryRunnable = runnable
            mainHandler.postDelayed(runnable, minRemaining)
        }
    }

    fun reloadLayer(sourceId: Long) {
        val holder = activeHolders[sourceId] ?: return
        if (holder.isReleased || !isAllowedHttpsUrl(holder.url)) return
        CrashReportManager.recordBreadcrumb(TAG, "browser=$sourceId manual reload ${holder.redactedUrl}")
        runOnMain {
            if (holder.isReleased || activeHolders[sourceId] !== holder) return@runOnMain
            resetDiagnostics(holder)
            if (holder.webView == null || holder.hasError) {
                recreateWebView(holder)
            } else {
                holder.hasError = false
                holder.loadCount++
                compositor.setBrowserLayerStatus(sourceId, BrowserLayerStatus.INITIALIZING)
                if (holder.effectiveRenderMode == RenderMode.COMPATIBLE && !holder.isAttachedToWindow) {
                    attachToOffscreenOverlayIfPermitted(holder)
                }
                holder.webView?.reload()
                if (holder.effectiveRenderMode == RenderMode.COMPATIBLE) {
                    rescheduleCompatibleCapture(holder)
                }
            }
        }
    }

    fun updateInternalAudio(isInternalMuted: Boolean, hasInternalCapture: Boolean = lastHasInternalCapture) {
        lastGlobalInternalMuted = isInternalMuted
        lastHasInternalCapture = hasInternalCapture
        runOnMain {
            for (holder in activeHolders.values) {
                if (!holder.isReleased) {
                    if (holder.isActiveInScene) {
                        applyEffectiveMute(holder, hasInternalCapture)
                    } else {
                        setWebViewMutedDirect(holder.webView, true)
                        holder.lastEffectiveMuted = true
                    }
                }
            }
            for (holder in stagedHolders.values) {
                if (!holder.isReleased) {
                    setWebViewMutedDirect(holder.webView, true)
                    holder.lastEffectiveMuted = true
                }
            }
        }
    }

    fun pauseAll() {
        isGloballyPaused = true
        runOnMain {
            for (holder in activeHolders.values) {
                if (holder.isReleased) continue
                holder.isPaused = true
                cancelHeartbeat(holder)
                holder.trailingFramePending.set(false)
                holder.gpuTrailingRunnable?.let { holder.gpuHandler?.removeCallbacks(it) }
                holder.gpuTrailingRunnable = null
                holder.captureRunnable?.let { mainHandler.removeCallbacks(it) }
                try {
                    holder.webView?.onPause()
                } catch (_: Throwable) {}
            }
            updateGlobalTimersState()
        }
    }

    fun resumeAll() {
        isGloballyPaused = false
        runOnMain {
            for (holder in activeHolders.values) {
                if (holder.isReleased || !holder.isActiveInScene) continue
                holder.isPaused = false
                try {
                    holder.webView?.onResume()
                } catch (_: Throwable) {}
                if (holder.effectiveRenderMode == RenderMode.COMPATIBLE) {
                    if (!holder.isAttachedToWindow) {
                        attachToOffscreenOverlayIfPermitted(holder)
                    }
                    rescheduleCompatibleCapture(holder)
                }
                scheduleHeartbeat(holder)
            }
            updateGlobalTimersState()
        }
    }

    fun releaseSource(sourceId: Long) {
        stagedHolders.remove(sourceId)?.let { releaseHolder(it, clearCompositor = false) }
        val holder = activeHolders.remove(sourceId) ?: return
        releaseHolder(holder, clearCompositor = true)
    }

    fun releaseAll() {
        cancelStagedSources()
        for (id in activeHolders.keys.toList()) {
            releaseSource(id)
        }
        compositor.clearAllBrowserFrames()
        _layerStats.value = emptyMap()
        runOnMain {
            inactiveExpiryRunnable?.let { mainHandler.removeCallbacks(it) }
            inactiveExpiryRunnable = null
        }
        updateGlobalTimersState()
    }

    fun destroy() {
        releaseAll()
        val poster = defaultTransparentPoster
        defaultTransparentPoster = null
        try { poster?.recycle() } catch (_: Throwable) {}
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun resetDiagnostics(holder: BrowserHolder) {
        holder.pageFinishedAtMs = 0L
        holder.firstNonBlankAtMs = 0L
        holder.firstFrameAtMs = 0L
        holder.setupStartAtMs = clockMs()
        holder.gpuFramesReceived = 0L
        holder.lastAcceptedFrameMs = 0L
        holder.gpuAlphaInspectionCount = 0
        holder.alphaCheckFinalized = false
        holder.alphaResultLogged = false
        holder.useScreenBlend = false
        holder.consecutiveBlankCount = 0
        holder.hasAttemptedBlankRecovery = false
        holder.isBlankStuck = false
        holder.trailingFramePending.set(false)
        holder.gpuTrailingRunnable?.let { holder.gpuHandler?.removeCallbacks(it) }
        holder.gpuTrailingRunnable = null
        holder.lastTrailingBreadcrumbMs.set(-1L)
        holder.lastHeartbeatBreadcrumbMs.set(-1L)
        holder.lastHeartbeatFiredMs = 0L
    }

    private fun setupPipelineForHolder(holder: BrowserHolder, hasInternalCapture: Boolean) {
        if (holder.isReleased) return
        if (!isAllowedHttpsUrl(holder.url)) {
            if (!holder.isStaged) {
                compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.ERROR)
            }
            holder.onStagedReadyCallback?.invoke(holder.sourceId)
            return
        }
        if (holder.effectiveRenderMode == RenderMode.GPU) {
            setupGpuWebViewForHolder(holder, hasInternalCapture)
        } else {
            setupCompatibleWebViewForHolder(holder, hasInternalCapture)
        }
    }

    private fun setupGpuWebViewForHolder(holder: BrowserHolder, hasInternalCapture: Boolean) {
        if (holder.isReleased) return
        resetDiagnostics(holder)
        val (scaledW, scaledH) = computeScaledBitmapSize(holder.width, holder.height, holder.renderQuality)

        val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        if (dm == null) {
            fallbackGpuToCompatible(holder, "DisplayManager unavailable", hasInternalCapture)
            return
        }

        try {
            ensureDoubleBuffers(holder)
            val thread = HandlerThread("BrowserGpu-${holder.sourceId}").apply { start() }
            val handler = Handler(thread.looper)
            holder.gpuHandlerThread = thread
            holder.gpuHandler = handler

            val reader = ImageReader.newInstance(scaledW, scaledH, PixelFormat.RGBA_8888, 3)
            holder.imageReader = reader
            reader.setOnImageAvailableListener(createGpuImageListener(holder, scaledW, scaledH), handler)

            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            val vd = dm.createVirtualDisplay(
                "BrowserLayer-${holder.sourceId}",
                scaledW,
                scaledH,
                DisplayMetrics.DENSITY_MEDIUM, // 160 dpi -> 1 CSS px = 1 px
                reader.surface,
                flags
            )
            if (vd == null) {
                fallbackGpuToCompatible(holder, "VirtualDisplay creation returned null", hasInternalCapture)
                return
            }
            holder.virtualDisplay = vd

            val presentationCtx = context.applicationContext ?: context
            val displayCtx = presentationCtx.createDisplayContext(vd.display)
            val webView = WebView(createDensity160WebViewContext(displayCtx))

            configureWebView(holder, webView, hardwareAccelerated = true)
            if (holder.renderQuality != 100) {
                try { webView.setInitialScale(holder.renderQuality) } catch (_: Throwable) {}
            }
            holder.webView = webView

            val presentation = BrowserPresentation(presentationCtx, vd.display, webView)
            holder.presentation = presentation
            presentation.show()
            holder.isAttachedToWindow = true

            if (holder.isActiveInScene && !holder.isStaged) {
                applyEffectiveMute(holder, hasInternalCapture)
            } else {
                setWebViewMutedDirect(webView, true)
                holder.lastEffectiveMuted = true
            }
            if (!holder.isPaused && (!isGloballyPaused || holder.isStaged)) {
                try {
                    webView.resumeTimers()
                    webView.onResume()
                } catch (_: Throwable) {}
            } else {
                try {
                    webView.onPause()
                } catch (_: Throwable) {}
            }

            holder.loadCount++
            CrashReportManager.recordBreadcrumb(
                TAG,
                "browser=${holder.sourceId} renderMode=GPU ${scaledW}x${scaledH}@160dpi ${holder.redactedUrl}"
            )
            Log.i(
                TAG,
                "Loading GPU browser layer ${holder.sourceId}: ${holder.redactedUrl} (${scaledW}x${scaledH} q=${holder.renderQuality}% @${currentStreamTargetFps}fps)"
            )
            webView.loadUrl(holder.url)

            // 3s watchdog: fallback cleanly to COMPATIBLE if GPU VirtualDisplay yields zero frames
            holder.gpuTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            val timeoutRunnable = Runnable {
                if (holder.isReleased || holder.effectiveRenderMode != RenderMode.GPU) return@Runnable
                if (holder.gpuFramesReceived == 0L && (holder.isActiveInScene || holder.isStaged)) {
                    fallbackGpuToCompatible(holder, "gpu_no_frame_3s", hasInternalCapture)
                }
            }
            holder.gpuTimeoutRunnable = timeoutRunnable
            mainHandler.postDelayed(timeoutRunnable, GPU_FIRST_FRAME_TIMEOUT_MS)

            if (!holder.isStaged) {
                publishStats(holder)
                if (holder.isActiveInScene && !holder.isPaused && !isGloballyPaused) {
                    scheduleHeartbeat(holder)
                }
            }
            updateGlobalTimersState()
        } catch (t: Throwable) {
            Log.w(TAG, "GPU VirtualDisplay/Presentation failed for browser layer ${holder.sourceId}: ${t.message}")
            fallbackGpuToCompatible(holder, t.message ?: "presentation_exception", hasInternalCapture)
        }
    }

    internal fun fallbackGpuToCompatible(
        holder: BrowserHolder,
        reason: String,
        hasInternalCapture: Boolean = lastHasInternalCapture
    ) {
        if (holder.isReleased) return
        Log.w(TAG, "Browser layer ${holder.sourceId} falling back GPU -> COMPATIBLE (reason=$reason)")
        CrashReportManager.recordBreadcrumb(
            TAG,
            "browser=${holder.sourceId} renderMode=COMPATIBLE fallbackReason=$reason ${holder.redactedUrl}"
        )
        teardownRenderResourcesOnly(holder)
        holder.effectiveRenderMode = RenderMode.COMPATIBLE
        holder.isGpuFallback = true
        holder.gpuFallbackReason = reason
        holder.useScreenBlend = false
        compositor.setBrowserScreenBlend(holder.sourceId, false)
        if (!holder.isStaged) {
            publishStats(holder)
        }
        setupCompatibleWebViewForHolder(holder, hasInternalCapture)
    }

    internal fun createGpuImageListener(
        holder: BrowserHolder,
        expectedWidth: Int,
        expectedHeight: Int
    ) = ImageReader.OnImageAvailableListener { reader ->
        if (holder.isReleased || reader !== holder.imageReader || holder.effectiveRenderMode != RenderMode.GPU) {
            try {
                reader.acquireLatestImage()?.close()
            } catch (_: Throwable) {}
            return@OnImageAvailableListener
        }
        if (holder.isPaused || (isGloballyPaused && !holder.isStaged) || (!holder.isActiveInScene && !holder.isStaged)) {
            try {
                reader.acquireLatestImage()?.close()
            } catch (_: Throwable) {}
            return@OnImageAvailableListener
        }

        val nowMs = clockMs()
        val minIntervalMs = (1000L / currentStreamTargetFps.coerceIn(MIN_STREAM_FPS, MAX_STREAM_FPS)).coerceAtLeast(16L)
        val lastAccepted = holder.lastAcceptedFrameMs
        if (lastAccepted > 0L && (nowMs - lastAccepted) < minIntervalMs) {
            // Rate limit GPU VirtualDisplay output to active stream FPS without losing the trailing frame
            val remainingMs = (minIntervalMs - (nowMs - lastAccepted)).coerceAtLeast(1L)
            scheduleGpuTrailingRecheck(holder, reader, expectedWidth, expectedHeight, remainingMs)
            return@OnImageAvailableListener
        }

        if (holder.trailingFramePending.getAndSet(false)) {
            holder.gpuTrailingRunnable?.let { holder.gpuHandler?.removeCallbacks(it) }
        }

        acquireAndProcessGpuImage(
            holder = holder,
            reader = reader,
            expectedWidth = expectedWidth,
            expectedHeight = expectedHeight,
            isTrailingRescue = false,
            isHeartbeat = false
        )
    }

    private fun scheduleGpuTrailingRecheck(
        holder: BrowserHolder,
        reader: ImageReader,
        expectedWidth: Int,
        expectedHeight: Int,
        delayMs: Long
    ) {
        val handler = holder.gpuHandler ?: return
        if (!holder.trailingFramePending.compareAndSet(false, true)) {
            return
        }
        val runnable = holder.gpuTrailingRunnable ?: Runnable {
            holder.trailingFramePending.set(false)
            if (holder.isReleased || reader !== holder.imageReader || holder.effectiveRenderMode != RenderMode.GPU) {
                return@Runnable
            }
            if (holder.isPaused || (isGloballyPaused && !holder.isStaged)) {
                return@Runnable
            }
            acquireAndProcessGpuImage(
                holder = holder,
                reader = reader,
                expectedWidth = expectedWidth,
                expectedHeight = expectedHeight,
                isTrailingRescue = true,
                isHeartbeat = false
            )
        }.also { holder.gpuTrailingRunnable = it }

        val posted = try {
            handler.postDelayed(runnable, delayMs.coerceAtLeast(1L))
        } catch (_: Throwable) {
            false
        }
        if (!posted) {
            holder.trailingFramePending.set(false)
        }
    }

    internal fun acquireAndProcessGpuImage(
        holder: BrowserHolder,
        reader: ImageReader,
        expectedWidth: Int,
        expectedHeight: Int,
        isTrailingRescue: Boolean = false,
        isHeartbeat: Boolean = false
    ): Boolean {
        val customAcquirer = gpuFrameAcquirerForTest
        val frame: GpuFrameData = if (customAcquirer != null) {
            customAcquirer(reader) ?: return false
        } else {
            val image = try {
                reader.acquireLatestImage()
            } catch (t: Throwable) {
                Log.w(TAG, "Browser ${holder.sourceId} acquireLatestImage error: ${t.message}")
                null
            } ?: return false
            val planes = try {
                image.planes
            } catch (_: Throwable) {
                emptyArray()
            }
            if (planes.isEmpty()) {
                try { image.close() } catch (_: Throwable) {}
                return false
            }
            val plane = planes[0]
            GpuFrameData(
                width = image.width,
                height = image.height,
                pixelStride = plane.pixelStride,
                rowStride = plane.rowStride,
                buffer = plane.buffer,
                onClose = {
                    try { image.close() } catch (_: Throwable) {}
                }
            )
        }

        try {
            if (holder.isReleased || reader !== holder.imageReader || holder.effectiveRenderMode != RenderMode.GPU) {
                return false
            }
            if (holder.isPaused || (isGloballyPaused && !holder.isStaged)) {
                return false
            }

            val imgW = frame.width.coerceAtLeast(1)
            val imgH = frame.height.coerceAtLeast(1)
            if (imgW != expectedWidth || imgH != expectedHeight) return false

            val nowMs = clockMs()
            val copyStartNs = System.nanoTime()
            val targetBmp: Bitmap? = synchronized(holder.gpuLock) {
                if (holder.isReleased) return@synchronized null
                ensureDoubleBuffers(holder)
                val useA = holder.useBufferA
                holder.useBufferA = !useA
                val outBmp = if (useA) holder.bitmapA else holder.bitmapB
                if (outBmp == null || outBmp.isRecycled || outBmp.width != imgW || outBmp.height != imgH) {
                    return@synchronized null
                }

                // Always clear reusable frame buffer to transparent before copying/drawing new frame
                outBmp.eraseColor(Color.TRANSPARENT)

                val buffer = frame.buffer
                val pixelStride = frame.pixelStride.coerceAtLeast(1)
                val rowStride = frame.rowStride
                val rowPadding = (rowStride - pixelStride * imgW).coerceAtLeast(0)
                val paddedWidth = imgW + rowPadding / pixelStride

                buffer.rewind()
                if (rowPadding == 0) {
                    outBmp.copyPixelsFromBuffer(buffer)
                } else {
                    var padBmp = holder.paddedBuffer
                    if (padBmp == null || padBmp.isRecycled || padBmp.width != paddedWidth || padBmp.height != imgH) {
                        padBmp?.recycle()
                        padBmp = Bitmap.createBitmap(paddedWidth, imgH, Bitmap.Config.ARGB_8888)
                        holder.paddedBuffer = padBmp
                        holder.blitCanvas = Canvas()
                    }
                    padBmp.eraseColor(Color.TRANSPARENT)
                    padBmp.copyPixelsFromBuffer(buffer)
                    val blitCanvas = holder.blitCanvas ?: Canvas().also { holder.blitCanvas = it }
                    blitCanvas.setBitmap(outBmp)
                    val srcRect = Rect(0, 0, imgW, imgH)
                    val dstRect = Rect(0, 0, imgW, imgH)
                    blitCanvas.drawBitmap(padBmp, srcRect, dstRect, holder.gpuSrcPaint)
                }
                outBmp
            }

            if (targetBmp == null || targetBmp.isRecycled) return false

            val drawMs = ((System.nanoTime() - copyStartNs) / 1_000_000f).coerceAtLeast(0f)
            holder.lastAcceptedFrameMs = nowMs
            holder.gpuFramesReceived++
            if (holder.firstFrameAtMs == 0L) {
                holder.firstFrameAtMs = nowMs
                holder.gpuTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                holder.gpuTimeoutRunnable = null
                val msg = "browser=${holder.sourceId} renderMode=GPU firstFrame=${nowMs - holder.setupStartAtMs}ms ${holder.redactedUrl}"
                Log.i(TAG, msg)
                CrashReportManager.recordBreadcrumb(TAG, msg)
            }

            if (isTrailingRescue) {
                recordThrottledTrailingBreadcrumb(holder, nowMs)
            } else if (isHeartbeat) {
                recordThrottledHeartbeatBreadcrumb(holder, nowMs, "acquire_image")
            }

            processGpuBitmapFrame(holder, targetBmp, drawMs, nowMs)
            return true
        } catch (t: Throwable) {
            Log.w(TAG, "GPU ImageReader frame copy error for browser ${holder.sourceId}: ${t.message}")
            return false
        } finally {
            try {
                frame.close()
            } catch (_: Throwable) {}
        }
    }

    private fun recordThrottledTrailingBreadcrumb(holder: BrowserHolder, nowMs: Long) {
        val prev = holder.lastTrailingBreadcrumbMs.get()
        if ((prev < 0L || (nowMs - prev) >= DIAGNOSTIC_BREADCRUMB_THROTTLE_MS) &&
            holder.lastTrailingBreadcrumbMs.compareAndSet(prev, nowMs)
        ) {
            CrashReportManager.recordBreadcrumb(
                TAG,
                "browser=${holder.sourceId} trailing-frame rescued mode=${holder.effectiveRenderMode.name} ${holder.redactedUrl}"
            )
        }
    }

    private fun recordThrottledHeartbeatBreadcrumb(holder: BrowserHolder, nowMs: Long, action: String) {
        val prev = holder.lastHeartbeatBreadcrumbMs.get()
        if ((prev < 0L || (nowMs - prev) >= DIAGNOSTIC_BREADCRUMB_THROTTLE_MS) &&
            holder.lastHeartbeatBreadcrumbMs.compareAndSet(prev, nowMs)
        ) {
            CrashReportManager.recordBreadcrumb(
                TAG,
                "browser=${holder.sourceId} heartbeat-refresh mode=${holder.effectiveRenderMode.name} action=$action ${holder.redactedUrl}"
            )
        }
    }

    private fun isHolderEligibleForHeartbeat(holder: BrowserHolder): Boolean {
        return !holder.isReleased &&
            holder.isActiveInScene &&
            !holder.isStaged &&
            !holder.isPaused &&
            !isGloballyPaused &&
            activeHolders[holder.sourceId] === holder
    }

    private fun cancelHeartbeat(holder: BrowserHolder) {
        holder.heartbeatRunnable?.let { mainHandler.removeCallbacks(it) }
        holder.heartbeatRunnable = null
    }

    private fun scheduleHeartbeat(holder: BrowserHolder, delayMs: Long = HEARTBEAT_INTERVAL_MS) {
        cancelHeartbeat(holder)
        if (!isHolderEligibleForHeartbeat(holder)) return
        val runnable = Runnable {
            holder.heartbeatRunnable = null
            runHeartbeatCheck(holder)
        }
        holder.heartbeatRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(1L))
    }

    internal fun runHeartbeatCheck(holder: BrowserHolder) {
        if (!isHolderEligibleForHeartbeat(holder)) return

        val nowMs = clockMs()
        val referenceMs = maxOf(holder.lastAcceptedFrameMs, holder.setupStartAtMs)
        val elapsedSinceFrame = nowMs - referenceMs
        if (elapsedSinceFrame < HEARTBEAT_INTERVAL_MS) {
            scheduleHeartbeat(holder, (HEARTBEAT_INTERVAL_MS - elapsedSinceFrame).coerceAtLeast(50L))
            return
        }

        val elapsedSinceHeartbeat = nowMs - holder.lastHeartbeatFiredMs
        if (holder.lastHeartbeatFiredMs > 0L && elapsedSinceHeartbeat < HEARTBEAT_INTERVAL_MS) {
            scheduleHeartbeat(holder, (HEARTBEAT_INTERVAL_MS - elapsedSinceHeartbeat).coerceAtLeast(50L))
            return
        }

        holder.lastHeartbeatFiredMs = nowMs

        if (holder.effectiveRenderMode == RenderMode.GPU) {
            val reader = holder.imageReader
            val handler = holder.gpuHandler
            val (scaledW, scaledH) = computeScaledBitmapSize(holder.width, holder.height, holder.renderQuality)
            if (reader != null && handler != null) {
                val posted = try {
                    handler.post {
                        if (!isHolderEligibleForHeartbeat(holder) || reader !== holder.imageReader) return@post
                        val acquired = acquireAndProcessGpuImage(
                            holder = holder,
                            reader = reader,
                            expectedWidth = scaledW,
                            expectedHeight = scaledH,
                            isTrailingRescue = false,
                            isHeartbeat = true
                        )
                        if (!acquired) {
                            runOnMain {
                                if (!isHolderEligibleForHeartbeat(holder)) return@runOnMain
                                triggerSafeWebViewRepaint(holder, captureCompatible = false)
                                recordThrottledHeartbeatBreadcrumb(holder, clockMs(), "repaint_webview")
                            }
                        }
                    }
                } catch (_: Throwable) {
                    false
                }
                if (!posted) {
                    triggerSafeWebViewRepaint(holder, captureCompatible = false)
                    recordThrottledHeartbeatBreadcrumb(holder, nowMs, "repaint_webview")
                }
            } else {
                triggerSafeWebViewRepaint(holder, captureCompatible = false)
                recordThrottledHeartbeatBreadcrumb(holder, nowMs, "repaint_webview")
            }
        } else {
            triggerSafeWebViewRepaint(holder, captureCompatible = true)
            recordThrottledHeartbeatBreadcrumb(holder, nowMs, "compatible_repaint")
        }

        scheduleHeartbeat(holder, HEARTBEAT_INTERVAL_MS)
    }

    private fun triggerSafeWebViewRepaint(holder: BrowserHolder, captureCompatible: Boolean) {
        val webView = holder.webView ?: return
        try {
            webView.invalidate()
        } catch (_: Throwable) {}
        try {
            webView.evaluateJavascript(
                "try{if(window.requestAnimationFrame){window.requestAnimationFrame(function(){});}}catch(e){}",
                null
            )
        } catch (_: Throwable) {}
        if (captureCompatible && holder.effectiveRenderMode == RenderMode.COMPATIBLE) {
            captureCompatibleFrameOnce(holder)
        }
    }

    internal fun processGpuBitmapFrame(
        holder: BrowserHolder,
        bitmap: Bitmap,
        drawMs: Float,
        nowMs: Long
    ) {
        if (holder.isReleased) return
        updateDrawAndFpsStats(holder, drawMs, nowMs)

        // Inspect alpha preservation across first 30 frames
        if (!holder.alphaCheckFinalized && holder.gpuAlphaInspectionCount < ALPHA_CHECK_MAX_FRAMES) {
            holder.gpuAlphaInspectionCount++
            val alphaRes = inspectBitmapAlphaForScreenBlend(bitmap)
            if (!alphaRes.allSampledAlphaOpaque) {
                holder.useScreenBlend = false
                holder.alphaCheckFinalized = true
                if (!holder.alphaResultLogged) {
                    holder.alphaResultLogged = true
                    Log.i(TAG, "browser=${holder.sourceId} browser alpha: preserved")
                    CrashReportManager.recordBreadcrumb(TAG, "browser=${holder.sourceId} alpha=preserved")
                }
            } else if (alphaRes.shouldUseScreenBlendFallback) {
                holder.useScreenBlend = true
                if (!holder.alphaResultLogged) {
                    holder.alphaResultLogged = true
                    Log.i(TAG, "browser=${holder.sourceId} browser alpha: screen-blend fallback")
                    CrashReportManager.recordBreadcrumb(TAG, "browser=${holder.sourceId} alpha=screen-blend fallback")
                }
            }
            if (holder.gpuAlphaInspectionCount >= ALPHA_CHECK_MAX_FRAMES) {
                holder.alphaCheckFinalized = true
                if (!holder.alphaResultLogged) {
                    holder.alphaResultLogged = true
                    val resultStr = if (holder.useScreenBlend) "screen-blend fallback" else "preserved"
                    Log.i(TAG, "browser=${holder.sourceId} browser alpha: $resultStr")
                    CrashReportManager.recordBreadcrumb(TAG, "browser=${holder.sourceId} alpha=$resultStr")
                }
            }
        }

        if (!holder.isBlankStuck && !isBitmapMostlyBlankSampled(bitmap) && holder.firstNonBlankAtMs == 0L) {
            holder.firstNonBlankAtMs = nowMs
        }

        if (holder.isStaged) {
            holder.stagedFirstBitmap = bitmap
            holder.stagedScreenBlend = holder.useScreenBlend
            val cb = holder.onStagedReadyCallback
            holder.onStagedReadyCallback = null
            cb?.invoke(holder.sourceId)
            return
        }

        if (!holder.isActiveInScene) return

        compositor.updateBrowserFrame(
            sourceId = holder.sourceId,
            bitmap = bitmap,
            markReady = true,
            screenBlend = holder.useScreenBlend
        )
        maybeLogPeriodicDiagnostics(holder, nowMs)
        publishStats(holder, force = false)
    }

    private fun setupCompatibleWebViewForHolder(holder: BrowserHolder, hasInternalCapture: Boolean) {
        if (holder.isReleased) return
        if (!isAllowedHttpsUrl(holder.url)) {
            if (!holder.isStaged) {
                compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.ERROR)
            }
            holder.onStagedReadyCallback?.invoke(holder.sourceId)
            return
        }

        ensureDoubleBuffers(holder)
        val densityWebCtx = createDensity160WebViewContext(context)
        val webView = try {
            WebView(densityWebCtx)
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to construct WebView for browser layer ${holder.sourceId}: ${t.message}")
            holder.hasError = true
            if (!holder.isStaged) {
                compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.ERROR)
            }
            holder.onStagedReadyCallback?.invoke(holder.sourceId)
            return
        }

        configureWebView(holder, webView, hardwareAccelerated = false)
        holder.webView = webView

        attachToOffscreenOverlayIfPermitted(holder)
        if (holder.isActiveInScene && !holder.isStaged) {
            applyEffectiveMute(holder, hasInternalCapture)
        } else {
            setWebViewMutedDirect(webView, true)
            holder.lastEffectiveMuted = true
        }

        if (!holder.isPaused && (!isGloballyPaused || holder.isStaged)) {
            try {
                webView.resumeTimers()
                webView.onResume()
            } catch (_: Throwable) {}
        } else {
            try {
                webView.onPause()
            } catch (_: Throwable) {}
        }

        holder.loadCount++
        Log.i(
            TAG,
            "Loading COMPATIBLE browser layer ${holder.sourceId}: ${holder.redactedUrl} (${holder.width}x${holder.height} q=${holder.renderQuality}% @${currentStreamTargetFps}fps)"
        )
        webView.loadUrl(holder.url)
        rescheduleCompatibleCapture(holder)
        if (!holder.isStaged && holder.isActiveInScene && !holder.isPaused && !isGloballyPaused) {
            scheduleHeartbeat(holder)
        }
        updateGlobalTimersState()
    }

    private fun getOrCreateDefaultTransparentPoster(): Bitmap {
        val existing = defaultTransparentPoster
        if (existing != null && !existing.isRecycled) return existing
        return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            defaultTransparentPoster = this
        }
    }

    private fun configureWebView(holder: BrowserHolder, webView: WebView, hardwareAccelerated: Boolean) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
        try {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(webView, true)
        } catch (_: Throwable) {}

        webView.setBackgroundColor(Color.TRANSPARENT)
        webView.setLayerType(if (hardwareAccelerated) View.LAYER_TYPE_NONE else View.LAYER_TYPE_SOFTWARE, null)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val targetUrl = request?.url?.toString()
                val allowed = isAllowedHttpsUrl(targetUrl)
                if (!allowed) {
                    Log.w(TAG, "Blocked non-HTTPS navigation in browser layer ${holder.sourceId}: ${redactUrlForLog(targetUrl.orEmpty())}")
                }
                return !allowed
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val allowed = isAllowedHttpsUrl(url)
                if (!allowed) {
                    Log.w(TAG, "Blocked non-HTTPS navigation in browser layer ${holder.sourceId}: ${redactUrlForLog(url.orEmpty())}")
                }
                return !allowed
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (holder.isReleased || (activeHolders[holder.sourceId] !== holder && stagedHolders[holder.sourceId] !== holder)) return
                holder.pageFinishedAtMs = clockMs()
                holder.consecutiveBlankCount = 0
                if (holder.isActiveInScene && !holder.isStaged) {
                    applyEffectiveMute(holder, lastHasInternalCapture)
                } else {
                    setWebViewMutedDirect(view ?: holder.webView, true)
                    holder.lastEffectiveMuted = true
                }
                Log.i(TAG, "Browser layer ${holder.sourceId} (${holder.effectiveRenderMode.name}) onPageFinished at=${holder.pageFinishedAtMs}ms url=${holder.redactedUrl}")
                CrashReportManager.recordBreadcrumb(
                    TAG,
                    "browser=${holder.sourceId} mode=${holder.effectiveRenderMode.name} pageFinished=${holder.pageFinishedAtMs}ms ${holder.redactedUrl}"
                )
                if (!holder.hasError && holder.effectiveRenderMode == RenderMode.COMPATIBLE) {
                    if (holder.isStaged || holder.isActiveInScene) {
                        if (!holder.isStaged) {
                            compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.READY)
                        }
                        captureCompatibleFrameOnce(holder)
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (holder.isReleased || (activeHolders[holder.sourceId] !== holder && stagedHolders[holder.sourceId] !== holder)) return
                if (request?.isForMainFrame != false) {
                    holder.hasError = true
                    if (!holder.isStaged) {
                        compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.ERROR)
                    }
                    holder.onStagedReadyCallback?.let { cb ->
                        holder.onStagedReadyCallback = null
                        cb.invoke(holder.sourceId)
                    }
                    val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) error?.description?.toString() else null
                    Log.w(TAG, "Browser layer ${holder.sourceId} load error (${holder.redactedUrl}): ${desc ?: "unknown"}")
                    CrashReportManager.recordBreadcrumb(TAG, "browser=${holder.sourceId} load error ${holder.redactedUrl}")
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (holder.isReleased || (activeHolders[holder.sourceId] !== holder && stagedHolders[holder.sourceId] !== holder)) return
                if (request?.isForMainFrame == true) {
                    val statusCode = errorResponse?.statusCode ?: 0
                    if (statusCode >= 400) {
                        holder.hasError = true
                        if (!holder.isStaged) {
                            compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.ERROR)
                        }
                        holder.onStagedReadyCallback?.let { cb ->
                            holder.onStagedReadyCallback = null
                            cb.invoke(holder.sourceId)
                        }
                        Log.w(TAG, "Browser layer ${holder.sourceId} HTTP $statusCode (${holder.redactedUrl})")
                    }
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                Log.e(TAG, "Browser layer ${holder.sourceId} renderer crashed (${holder.redactedUrl}); recreating cleanly.")
                CrashReportManager.recordBreadcrumb(TAG, "browser=${holder.sourceId} renderProcessGone ${holder.redactedUrl}")
                holder.hasError = true
                if (!holder.isStaged) {
                    compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.ERROR)
                }

                try {
                    Toast.makeText(context.applicationContext, "Browser layer crashed, reloading...", Toast.LENGTH_SHORT).show()
                } catch (_: Throwable) {}

                teardownRenderResourcesOnly(holder)

                val aliveInActiveOrStaged = activeHolders[holder.sourceId] === holder || stagedHolders[holder.sourceId] === holder
                if (!holder.isReleased && aliveInActiveOrStaged && (holder.isActiveInScene || holder.isStaged)) {
                    mainHandler.postDelayed({
                        val stillAlive = activeHolders[holder.sourceId] === holder || stagedHolders[holder.sourceId] === holder
                        if (!holder.isReleased && stillAlive && (holder.isActiveInScene || holder.isStaged)) {
                            recreateWebView(holder)
                        }
                    }, 350L)
                }
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                try {
                    callback?.onCustomViewHidden()
                } catch (_: Throwable) {}
            }

            override fun onHideCustomView() {
                // No-op: fullscreen is disabled for overlay layers
            }

            override fun getDefaultVideoPoster(): Bitmap {
                return getOrCreateDefaultTransparentPoster()
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                val msg = consoleMessage?.message() ?: return true
                val safeMsg = CrashReportManager.redactUrlsForLog(msg)
                Log.d(TAG, "[Browser ${holder.sourceId} ${holder.redactedUrl}] $safeMsg")
                return true
            }
        }
    }

    private fun recreateWebView(holder: BrowserHolder) {
        val stillTracked = activeHolders[holder.sourceId] === holder || stagedHolders[holder.sourceId] === holder
        if (holder.isReleased || !stillTracked) return
        teardownRenderResourcesOnly(holder)
        resetDiagnostics(holder)
        holder.hasError = false
        holder.effectiveRenderMode = holder.requestedRenderMode
        holder.isGpuFallback = false
        holder.gpuFallbackReason = null
        if (!holder.isStaged) {
            compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.INITIALIZING)
        }
        setupPipelineForHolder(holder, lastHasInternalCapture)
    }

    private fun attachToOffscreenOverlayIfPermitted(holder: BrowserHolder) {
        val webView = holder.webView ?: return
        if (!canDrawOverlaysChecker()) {
            holder.isAttachedToWindow = false
            if (!holder.isStaged) {
                compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.OVERLAY_PERMISSION_REQUIRED)
            }
            holder.onStagedReadyCallback?.let { cb ->
                holder.onStagedReadyCallback = null
                cb.invoke(holder.sourceId)
            }
            Log.w(TAG, "Overlay permission missing for COMPATIBLE browser layer ${holder.sourceId}")
            return
        }

        val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm == null) {
            if (!holder.isStaged) {
                compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.ERROR)
            }
            return
        }

        val params = buildOffscreenOverlayLayoutParams(holder.width, holder.height)
        try {
            if (!holder.isAttachedToWindow) {
                wm.addView(webView, params)
                holder.isAttachedToWindow = true
            } else {
                wm.updateViewLayout(webView, params)
            }
            measureAndLayoutWebView(webView, holder.width, holder.height)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed attaching overlay WebView ${holder.sourceId}: ${t.message}")
            holder.isAttachedToWindow = false
            if (!holder.isStaged) {
                compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.OVERLAY_PERMISSION_REQUIRED)
            }
        }
    }

    private fun measureAndLayoutWebView(webView: WebView, width: Int, height: Int) {
        val wSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        webView.measure(wSpec, hSpec)
        webView.layout(0, 0, width, height)
    }

    private fun updateCompatibleWindowAndBuffers(holder: BrowserHolder, resizeWindow: Boolean) {
        ensureDoubleBuffers(holder)
        val webView = holder.webView ?: return
        if (resizeWindow && holder.isAttachedToWindow) {
            try {
                val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                wm?.updateViewLayout(webView, buildOffscreenOverlayLayoutParams(holder.width, holder.height))
            } catch (_: Throwable) {}
        }
        measureAndLayoutWebView(webView, holder.width, holder.height)
    }

    private fun ensureDoubleBuffers(holder: BrowserHolder) {
        val (bmpW, bmpH) = computeScaledBitmapSize(holder.width, holder.height, holder.renderQuality)
        val a = holder.bitmapA
        val b = holder.bitmapB
        if (a != null && !a.isRecycled && a.width == bmpW && a.height == bmpH &&
            b != null && !b.isRecycled && b.width == bmpW && b.height == bmpH
        ) {
            return
        }

        if (!holder.isStaged) {
            compositor.clearBrowserFrame(holder.sourceId, clearStatus = false)
        }
        holder.bitmapA = null
        holder.canvasA = null
        holder.bitmapB = null
        holder.canvasB = null
        try { a?.recycle() } catch (_: Throwable) {}
        try { b?.recycle() } catch (_: Throwable) {}

        val newA = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val newB = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        holder.bitmapA = newA
        holder.canvasA = Canvas(newA)
        holder.bitmapB = newB
        holder.canvasB = Canvas(newB)
    }

    private fun captureCompatibleFrameOnce(holder: BrowserHolder) {
        if (holder.isReleased || holder.isPaused || (isGloballyPaused && !holder.isStaged) || (!holder.isActiveInScene && !holder.isStaged)) return
        if (holder.effectiveRenderMode != RenderMode.COMPATIBLE) return
        val webView = holder.webView ?: return
        if (!holder.isAttachedToWindow && !canDrawOverlaysChecker()) return

        ensureDoubleBuffers(holder)
        val useA = holder.useBufferA
        holder.useBufferA = !useA
        val targetBmp = if (useA) holder.bitmapA else holder.bitmapB
        val targetCanvas = if (useA) holder.canvasA else holder.canvasB
        if (targetBmp == null || targetBmp.isRecycled || targetCanvas == null) return

        try {
            if (webView.width != holder.width || webView.height != holder.height) {
                measureAndLayoutWebView(webView, holder.width, holder.height)
            }
            val scale = sanitizeRenderQuality(holder.renderQuality) / 100f
            targetBmp.eraseColor(Color.TRANSPARENT)
            val saveCount = targetCanvas.save()
            if (scale != 1f) {
                targetCanvas.scale(scale, scale)
            }
            val drawStartNs = System.nanoTime()
            webView.draw(targetCanvas)
            val drawMs = ((System.nanoTime() - drawStartNs) / 1_000_000f).coerceAtLeast(0f)
            targetCanvas.restoreToCount(saveCount)

            processCapturedBitmap(holder, targetBmp, drawMs, clockMs())
        } catch (t: Throwable) {
            Log.w(TAG, "Error capturing browser layer ${holder.sourceId}: ${t.message}")
        }
    }

    private fun updateDrawAndFpsStats(holder: BrowserHolder, drawMs: Float, nowMs: Long) {
        holder.drawSamples++
        holder.avgDrawMs = if (holder.drawSamples == 1) {
            drawMs
        } else {
            holder.avgDrawMs * 0.85f + drawMs * 0.15f
        }

        if (holder.fpsWindowStartMs == 0L) {
            holder.fpsWindowStartMs = nowMs
            holder.fpsFrameCount = 1
            holder.actualFps = currentStreamTargetFps
        } else {
            holder.fpsFrameCount++
            val elapsedMs = nowMs - holder.fpsWindowStartMs
            if (elapsedMs >= 1000L) {
                holder.actualFps = ((holder.fpsFrameCount * 1000f) / elapsedMs).roundToInt().coerceAtLeast(1)
                holder.fpsWindowStartMs = nowMs
                holder.fpsFrameCount = 0
            }
        }
    }

    private fun maybeLogPeriodicDiagnostics(holder: BrowserHolder, nowMs: Long) {
        if (holder.lastDiagLogMs == 0L || (nowMs - holder.lastDiagLogMs) >= 5000L) {
            holder.lastDiagLogMs = nowMs
            val alphaStr = if (holder.useScreenBlend) "screen-blend" else "preserved"
            val diagMsg = "browser=${holder.sourceId} mode=${holder.effectiveRenderMode.name} alpha=$alphaStr " +
                "firstFrame=${holder.firstFrameAtMs}ms pageFinished=${holder.pageFinishedAtMs}ms " +
                "firstNonBlank=${holder.firstNonBlankAtMs}ms avgDraw=${holder.avgDrawMs.roundToInt()}ms " +
                "actualFps=${holder.actualFps} fallback=${holder.gpuFallbackReason ?: "none"} ${holder.redactedUrl}"
            Log.i(TAG, diagMsg)
            CrashReportManager.recordBreadcrumb(TAG, diagMsg)
        }
    }

    internal fun processCapturedBitmap(
        holder: BrowserHolder,
        bitmap: Bitmap,
        drawMs: Float,
        nowMs: Long
    ) {
        if (holder.isReleased || (!holder.isActiveInScene && !holder.isStaged)) return

        updateDrawAndFpsStats(holder, drawMs, nowMs)

        if (holder.isStaged) {
            holder.stagedFirstBitmap = bitmap
            holder.stagedScreenBlend = false
            val cb = holder.onStagedReadyCallback
            holder.onStagedReadyCallback = null
            cb?.invoke(holder.sourceId)
            return
        }

        holder.lastAcceptedFrameMs = nowMs

        val blankNow = isBitmapMostlyBlankSampled(bitmap)
        if (!blankNow) {
            holder.consecutiveBlankCount = 0
            holder.isBlankStuck = false
            if (holder.firstNonBlankAtMs == 0L) {
                holder.firstNonBlankAtMs = nowMs
                val msg = "browser=${holder.sourceId} firstNonBlank=${nowMs}ms pageFinished=${holder.pageFinishedAtMs}ms avgDraw=${holder.avgDrawMs.roundToInt()}ms fps=${holder.actualFps} ${holder.redactedUrl}"
                Log.i(TAG, msg)
                CrashReportManager.recordBreadcrumb(TAG, msg)
            }
            compositor.updateBrowserFrame(holder.sourceId, bitmap, markReady = true, screenBlend = false)
        } else {
            val past3sAfterLoad = holder.pageFinishedAtMs > 0L && (nowMs - holder.pageFinishedAtMs) >= BLANK_CHECK_GRACE_MS
            if (past3sAfterLoad) {
                holder.consecutiveBlankCount++
                if (holder.consecutiveBlankCount >= BLANK_CONSECUTIVE_THRESHOLD) {
                    if (!holder.hasAttemptedBlankRecovery) {
                        holder.hasAttemptedBlankRecovery = true
                        holder.consecutiveBlankCount = 0
                        val recoveryMsg = "browser=${holder.sourceId} blank-recovery pageFinished=${holder.pageFinishedAtMs}ms avgDraw=${holder.avgDrawMs.roundToInt()}ms fps=${holder.actualFps} ${holder.redactedUrl}"
                        Log.w(TAG, recoveryMsg)
                        CrashReportManager.recordBreadcrumb(TAG, recoveryMsg)
                        attemptBlankRecovery(holder)
                    } else {
                        if (!holder.isBlankStuck) {
                            holder.isBlankStuck = true
                            val stuckMsg = "browser=${holder.sourceId} blank-stuck pageFinished=${holder.pageFinishedAtMs}ms firstNonBlank=${holder.firstNonBlankAtMs}ms avgDraw=${holder.avgDrawMs.roundToInt()}ms fps=${holder.actualFps} ${holder.redactedUrl}"
                            Log.w(TAG, stuckMsg)
                            CrashReportManager.recordBreadcrumb(TAG, stuckMsg)
                        }
                        compositor.setBrowserLayerStatus(holder.sourceId, BrowserLayerStatus.BLANK)
                    }
                }
            }
            compositor.updateBrowserFrame(
                holder.sourceId,
                bitmap,
                markReady = !holder.isBlankStuck && holder.pageFinishedAtMs > 0L,
                screenBlend = false
            )
        }

        maybeLogPeriodicDiagnostics(holder, nowMs)
        publishStats(holder, force = false)
    }

    private fun attemptBlankRecovery(holder: BrowserHolder) {
        val webView = holder.webView ?: return
        runOnMain {
            if (holder.isReleased || activeHolders[holder.sourceId] !== holder || !holder.isActiveInScene) return@runOnMain
            if (holder.effectiveRenderMode != RenderMode.COMPATIBLE) return@runOnMain
            if (holder.isAttachedToWindow) {
                detachFromWindowSafely(webView)
                holder.isAttachedToWindow = false
            }
            attachToOffscreenOverlayIfPermitted(holder)
            try { webView.onPause() } catch (_: Throwable) {}
            try { webView.onResume() } catch (_: Throwable) {}
            try { webView.resumeTimers() } catch (_: Throwable) {}
        }
    }

    private val lastStatsPublishAtMs = ConcurrentHashMap<Long, Long>()

    private fun publishStats(holder: BrowserHolder, force: Boolean = true) {
        val nowMs = clockMs()
        val prev = _layerStats.value[holder.sourceId]
        if (!force && prev != null) {
            val structuralChanged = prev.renderMode != holder.effectiveRenderMode ||
                prev.isGpuFallback != holder.isGpuFallback ||
                prev.isBlankStuck != holder.isBlankStuck ||
                prev.targetFps != currentStreamTargetFps ||
                prev.useScreenBlend != holder.useScreenBlend
            val lastEmit = lastStatsPublishAtMs[holder.sourceId] ?: 0L
            if (!structuralChanged && (nowMs - lastEmit) < STATS_THROTTLE_MS) {
                return
            }
        }
        val stats = BrowserLayerStats(
            sourceId = holder.sourceId,
            width = holder.width,
            height = holder.height,
            targetFps = currentStreamTargetFps,
            actualFps = if (holder.actualFps > 0) holder.actualFps else currentStreamTargetFps,
            avgDrawMs = holder.avgDrawMs.roundToInt(),
            renderQuality = holder.renderQuality,
            renderMode = holder.effectiveRenderMode,
            isGpuFallback = holder.isGpuFallback,
            fallbackReason = holder.gpuFallbackReason,
            useScreenBlend = holder.useScreenBlend,
            isBlankStuck = holder.isBlankStuck
        )
        if (prev == stats) return
        lastStatsPublishAtMs[holder.sourceId] = nowMs
        _layerStats.value = _layerStats.value.toMutableMap().apply {
            put(holder.sourceId, stats)
        }
    }

    private fun removeStats(sourceId: Long) {
        if (_layerStats.value.containsKey(sourceId)) {
            _layerStats.value = _layerStats.value.toMutableMap().apply {
                remove(sourceId)
            }
        }
    }

    private fun rescheduleCompatibleCapture(holder: BrowserHolder) {
        holder.captureRunnable?.let { mainHandler.removeCallbacks(it) }
        if (holder.isReleased || holder.isPaused || (isGloballyPaused && !holder.isStaged) ||
            (!holder.isActiveInScene && !holder.isStaged) || holder.effectiveRenderMode != RenderMode.COMPATIBLE
        ) return

        val intervalMs = (1000L / currentStreamTargetFps.coerceIn(MIN_STREAM_FPS, MAX_STREAM_FPS)).coerceAtLeast(16L)
        val runnable = object : Runnable {
            override fun run() {
                val stillTracked = activeHolders[holder.sourceId] === holder || stagedHolders[holder.sourceId] === holder
                if (holder.isReleased || holder.isPaused || (isGloballyPaused && !holder.isStaged) ||
                    (!holder.isActiveInScene && !holder.isStaged) || holder.effectiveRenderMode != RenderMode.COMPATIBLE || !stillTracked
                ) {
                    return
                }
                captureCompatibleFrameOnce(holder)
                mainHandler.postDelayed(this, intervalMs)
            }
        }
        holder.captureRunnable = runnable
        mainHandler.postDelayed(runnable, intervalMs)
    }

    private fun setWebViewMutedDirect(webView: WebView?, muted: Boolean) {
        if (webView == null) return
        try {
            val method = webView.javaClass.getMethod("setAudioMuted", Boolean::class.javaPrimitiveType)
            method.invoke(webView, muted)
        } catch (_: Throwable) {}
        try {
            webView.evaluateJavascript(buildMuteJavaScript(muted), null)
        } catch (_: Throwable) {}
    }

    private fun applyEffectiveMute(holder: BrowserHolder, hasInternalCapture: Boolean) {
        val webView = holder.webView ?: return
        val effectiveMuted = computeEffectiveMuted(holder.isMuted, lastGlobalInternalMuted)
        holder.lastEffectiveMuted = effectiveMuted

        setWebViewMutedDirect(webView, effectiveMuted)

        Log.i(
            TAG,
            "Browser layer ${holder.sourceId} audio via internal capture: ${if (hasInternalCapture) "ok" else "unknown"} (muted=$effectiveMuted)"
        )
    }

    private fun detachFromWindowSafely(webView: WebView) {
        try {
            val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.removeViewImmediate(webView)
        } catch (_: Throwable) {
            try {
                val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                wm?.removeView(webView)
            } catch (_: Throwable) {}
        }
    }

    /**
     * Strict release order for GPU & COMPATIBLE resources without marking holder as permanently released
     * (used during fallback GPU -> COMPATIBLE or recreate on renderProcessGone).
     */
    private fun teardownRenderResourcesOnly(holder: BrowserHolder) {
        cancelHeartbeat(holder)
        holder.trailingFramePending.set(false)
        holder.gpuTrailingRunnable?.let { holder.gpuHandler?.removeCallbacks(it) }
        holder.gpuTrailingRunnable = null
        holder.captureRunnable?.let { mainHandler.removeCallbacks(it) }
        holder.captureRunnable = null
        holder.gpuTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        holder.gpuTimeoutRunnable = null

        val pres = holder.presentation
        holder.presentation = null
        try { pres?.dismiss() } catch (_: Throwable) {}

        val webView = holder.webView
        holder.webView = null
        if (webView != null) {
            setWebViewMutedDirect(webView, true)
            holder.lastEffectiveMuted = true
            try { webView.stopLoading() } catch (_: Throwable) {}
            try { webView.loadUrl("about:blank") } catch (_: Throwable) {}
            if (holder.isAttachedToWindow && pres == null) {
                detachFromWindowSafely(webView)
            }
            try { webView.removeAllViews() } catch (_: Throwable) {}
            try { webView.destroy() } catch (_: Throwable) {}
        }
        holder.isAttachedToWindow = false

        val vd = holder.virtualDisplay
        holder.virtualDisplay = null
        try { vd?.release() } catch (_: Throwable) {}

        val reader = holder.imageReader
        holder.imageReader = null
        try { reader?.setOnImageAvailableListener(null, null) } catch (_: Throwable) {}
        try { reader?.close() } catch (_: Throwable) {}

        val thread = holder.gpuHandlerThread
        holder.gpuHandlerThread = null
        holder.gpuHandler = null
        try { thread?.quitSafely() } catch (_: Throwable) {}
    }

    private fun releaseHolder(holder: BrowserHolder, clearCompositor: Boolean = true) {
        if (holder.isReleased) return
        // Strict release order: isReleased = true first
        holder.isReleased = true
        holder.onStagedReadyCallback = null
        holder.stagedFirstBitmap = null
        CrashReportManager.recordBreadcrumb(TAG, "browser=${holder.sourceId} release ${holder.redactedUrl}")
        if (clearCompositor) {
            compositor.clearBrowserFrame(holder.sourceId)
            removeStats(holder.sourceId)
        }

        runOnMain {
            teardownRenderResourcesOnly(holder)

            synchronized(holder.gpuLock) {
                val bmpA = holder.bitmapA
                val bmpB = holder.bitmapB
                val pad = holder.paddedBuffer
                holder.bitmapA = null
                holder.canvasA = null
                holder.bitmapB = null
                holder.canvasB = null
                holder.paddedBuffer = null
                holder.blitCanvas = null
                try { bmpA?.recycle() } catch (_: Throwable) {}
                try { bmpB?.recycle() } catch (_: Throwable) {}
                try { pad?.recycle() } catch (_: Throwable) {}
            }

            updateGlobalTimersState()
        }
    }

    private fun updateGlobalTimersState() {
        val activeRunningHolder = activeHolders.values.firstOrNull {
            !it.isReleased && it.isActiveInScene && !it.isPaused && !isGloballyPaused && it.webView != null
        }
        val stagedRunningHolder = stagedHolders.values.firstOrNull { !it.isReleased && it.webView != null }
        val targetRunningHolder = activeRunningHolder ?: stagedRunningHolder
        val anyRunning = activeHolders.values.any { !it.isReleased && it.isActiveInScene && !it.isPaused && !isGloballyPaused } ||
            stagedHolders.values.any { !it.isReleased }
        if (anyRunning) {
            targetRunningHolder?.let { holder ->
                runOnMain {
                    val stillEligible = !holder.isReleased &&
                        ((holder.isActiveInScene && !holder.isPaused && !isGloballyPaused) || holder.isStaged)
                    if (!stillEligible) return@runOnMain
                    try { holder.webView?.resumeTimers() } catch (_: Throwable) {}
                }
            }
        } else {
            val anyRemainingWebView = activeHolders.values.firstOrNull { it.webView != null }?.webView
            if (anyRemainingWebView != null) {
                runOnMain {
                    val stillNoneRunning = activeHolders.values.none { !it.isReleased && it.isActiveInScene && !it.isPaused && !isGloballyPaused } &&
                        stagedHolders.values.none { !it.isReleased }
                    if (!stillNoneRunning) return@runOnMain
                    try { anyRemainingWebView.pauseTimers() } catch (_: Throwable) {}
                }
            }
        }
    }
}
