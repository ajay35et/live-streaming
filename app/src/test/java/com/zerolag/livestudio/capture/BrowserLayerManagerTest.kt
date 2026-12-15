package com.zerolag.livestudio.capture

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.database.SourceTypeConverters
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor.BrowserLayerStatus
import com.zerolag.livestudio.util.CrashReportManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowserLayerManagerTest {

    private lateinit var context: Context
    private lateinit var compositor: StudioCanvasCompositor

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        compositor = StudioCanvasCompositor(context)
        CrashReportManager.clearBreadcrumbs()
    }

    @After
    fun tearDown() {
        CrashReportManager.clearBreadcrumbs()
    }

    @Test
    fun `SourceType PNGTUBER is appended at the very end and BROWSER converters round trip cleanly`() {
        assertEquals(SourceType.PNGTUBER, SourceType.entries.last())
        assertTrue(SourceType.BROWSER in SourceType.entries)
        val conv = SourceTypeConverters()
        assertEquals("BROWSER", conv.fromSourceType(SourceType.BROWSER))
        assertEquals(SourceType.BROWSER, conv.toSourceType("BROWSER"))
    }

    @Test
    fun `isAllowedHttpsUrl accepts only https with valid host and blocks other schemes`() {
        assertTrue(BrowserLayerManager.isAllowedHttpsUrl("https://streamelements.com/overlay/abc?token=123"))
        assertTrue(BrowserLayerManager.isAllowedHttpsUrl("  HTTPS://streamlabs.com/widgets/alert  "))

        assertFalse(BrowserLayerManager.isAllowedHttpsUrl("http://streamelements.com/overlay/abc"))
        assertFalse(BrowserLayerManager.isAllowedHttpsUrl("file:///sdcard/test.html"))
        assertFalse(BrowserLayerManager.isAllowedHttpsUrl("content://media/external/file/1"))
        assertFalse(BrowserLayerManager.isAllowedHttpsUrl("intent://open#Intent;end"))
        assertFalse(BrowserLayerManager.isAllowedHttpsUrl("javascript:alert(1)"))
        assertFalse(BrowserLayerManager.isAllowedHttpsUrl("https://"))
        assertFalse(BrowserLayerManager.isAllowedHttpsUrl(""))
        assertFalse(BrowserLayerManager.isAllowedHttpsUrl(null))
    }

    @Test
    fun `configJson defaults to 1920x1080 quality 75 renderMode GPU autoRefresh true and round trips custom values`() {
        val defaultCfg = BrowserLayerManager.parseConfig("""{"url":"https://streamelements.com/widget/1"}""")
        assertEquals("https://streamelements.com/widget/1", defaultCfg.url)
        assertEquals(1920, defaultCfg.width)
        assertEquals(1080, defaultCfg.height)
        assertEquals(75, defaultCfg.renderQuality)
        assertEquals(BrowserLayerManager.RenderMode.GPU, defaultCfg.renderMode)
        assertTrue(defaultCfg.autoRefresh)
        assertEquals("FIT", defaultCfg.scaleMode)
        assertFalse(defaultCfg.muted)

        val built = BrowserLayerManager.buildConfigJson(
            url = "https://streamlabs.com/alert?secret=xyz",
            width = 1280,
            height = 720,
            renderQuality = 50,
            renderMode = BrowserLayerManager.RenderMode.COMPATIBLE,
            autoRefresh = false,
            scaleMode = "CROP",
            muted = true
        )
        val parsed = BrowserLayerManager.parseConfig(built)
        assertEquals(1280, parsed.width)
        assertEquals(720, parsed.height)
        assertEquals(50, parsed.renderQuality)
        assertEquals(BrowserLayerManager.RenderMode.COMPATIBLE, parsed.renderMode)
        assertFalse(parsed.autoRefresh)
        assertEquals("CROP", parsed.scaleMode)
        assertTrue(parsed.muted)
    }

    @Test
    fun `offscreen overlay layout params stay inside screen at 0,0 with alpha 0 and non-touchable flags`() {
        val params = BrowserLayerManager.buildOffscreenOverlayLayoutParams(1920, 1080, Build.VERSION_CODES.O)
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, params.type)
        assertEquals(PixelFormat.TRANSLUCENT, params.format)
        assertEquals(1920, params.width)
        assertEquals(1080, params.height)
        assertEquals(Gravity.TOP or Gravity.START, params.gravity)
        assertEquals(0, params.x)
        assertEquals(0, params.y)
        assertEquals(0f, params.alpha, 0.0001f)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN) != 0)
    }

    @Test
    fun `density 160 context wrapper forces DENSITY_MEDIUM so CSS px equals device px`() {
        val wrapped = BrowserLayerManager.createDensity160WebViewContext(context)
        assertEquals(DisplayMetrics.DENSITY_MEDIUM, wrapped.resources.configuration.densityDpi)
    }

    @Test
    fun `render quality scaling computes expected bitmap sizes and sanitizes tiers`() {
        assertEquals(100, BrowserLayerManager.sanitizeRenderQuality(100))
        assertEquals(75, BrowserLayerManager.sanitizeRenderQuality(75))
        assertEquals(50, BrowserLayerManager.sanitizeRenderQuality(50))
        assertEquals(50, BrowserLayerManager.sanitizeRenderQuality(30))
        assertEquals(100, BrowserLayerManager.sanitizeRenderQuality(95))

        assertEquals(1920 to 1080, BrowserLayerManager.computeScaledBitmapSize(1920, 1080, 100))
        assertEquals(1440 to 810, BrowserLayerManager.computeScaledBitmapSize(1920, 1080, 75))
        assertEquals(960 to 540, BrowserLayerManager.computeScaledBitmapSize(1920, 1080, 50))
    }

    @Test
    fun `formatActiveStatusText matches GPU, Compat, fallback status and stream fps`() {
        val statsGpu = BrowserLayerManager.BrowserLayerStats(
            sourceId = 1L,
            width = 1920,
            height = 1080,
            targetFps = 30,
            actualFps = 28,
            avgDrawMs = 12,
            renderQuality = 75,
            renderMode = BrowserLayerManager.RenderMode.GPU
        )
        assertEquals(
            "Active GPU 1920x1080 @ 30fps (actual 28fps, draw 12ms)",
            BrowserLayerManager.formatActiveStatusText(statsGpu)
        )

        val statsCompat = statsGpu.copy(renderMode = BrowserLayerManager.RenderMode.COMPATIBLE)
        assertEquals(
            "Active Compat 1920x1080 @ 30fps (actual 28fps, draw 12ms)",
            BrowserLayerManager.formatActiveStatusText(statsCompat)
        )

        val statsFallback = statsCompat.copy(isGpuFallback = true, fallbackReason = "gpu_no_frame_3s")
        assertTrue(
            BrowserLayerManager.formatActiveStatusText(statsFallback)
                .startsWith(BrowserLayerManager.GPU_FALLBACK_STATUS_TEXT)
        )

        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false }
        )
        val source = SourceEntity(
            id = 55L,
            sceneId = 1L,
            sourceType = SourceType.BROWSER,
            sourceName = "Alert 60fps",
            configJson = BrowserLayerManager.buildConfigJson("https://streamelements.com/overlay/1")
        )
        mgr.syncSources(listOf(source), targetFps = 60)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(60, mgr.layerStats.value[55L]?.targetFps)

        mgr.updateStreamFps(45)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(45, mgr.layerStats.value[55L]?.targetFps)

        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `isBitmapMostlyBlankSampled detects transparent vs painted bitmaps accurately`() {
        val blankBmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        blankBmp.eraseColor(Color.TRANSPARENT)
        assertTrue(BrowserLayerManager.isBitmapMostlyBlankSampled(blankBmp, random = Random(42)))

        val paintedBmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        paintedBmp.eraseColor(Color.argb(200, 255, 64, 0))
        assertFalse(BrowserLayerManager.isBitmapMostlyBlankSampled(paintedBmp, random = Random(42)))
    }

    @Test
    fun `blank capture diagnostics trigger single recovery after 3s plus 20 blank frames then BLANK then READY on content`() {
        var now = 1_000L
        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false },
            clockMs = { now }
        )
        val source = SourceEntity(
            id = 77L,
            sceneId = 1L,
            sourceType = SourceType.BROWSER,
            sourceName = "Alerts",
            configJson = BrowserLayerManager.buildConfigJson("https://streamelements.com/overlay/xyz?secret=token123")
        )
        mgr.syncSources(listOf(source), targetFps = 30)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val holder = mgr.getHolderForTest(77L)
        assertNotNull(holder)
        holder!!.pageFinishedAtMs = 1_500L

        val blankBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.TRANSPARENT) }
        val paintedBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }

        // Within 3s grace period -> should NOT mark BLANK or attempt recovery
        now = 3_000L
        repeat(25) {
            mgr.processCapturedBitmap(holder, blankBmp, drawMs = 4f, nowMs = now)
        }
        assertFalse(holder.hasAttemptedBlankRecovery)
        assertFalse(holder.isBlankStuck)

        // Past 3s grace + 20 blank captures -> triggers 1st recovery attempt
        now = 5_000L
        repeat(BrowserLayerManager.BLANK_CONSECUTIVE_THRESHOLD) {
            mgr.processCapturedBitmap(holder, blankBmp, drawMs = 5f, nowMs = now)
        }
        assertTrue(holder.hasAttemptedBlankRecovery)
        assertFalse(holder.isBlankStuck)

        // 20 more blank captures after recovery -> marks BLANK status without overwriting
        now = 6_000L
        repeat(BrowserLayerManager.BLANK_CONSECUTIVE_THRESHOLD) {
            mgr.processCapturedBitmap(holder, blankBmp, drawMs = 6f, nowMs = now)
        }
        assertTrue(holder.isBlankStuck)
        assertEquals(BrowserLayerStatus.BLANK, compositor.getBrowserLayerStatus(77L))

        // Another blank frame must NOT revert BLANK back to READY
        mgr.processCapturedBitmap(holder, blankBmp, drawMs = 6f, nowMs = now + 33L)
        assertEquals(BrowserLayerStatus.BLANK, compositor.getBrowserLayerStatus(77L))

        // Once actual visible pixels render, status automatically recovers to READY
        now = 6_200L
        mgr.processCapturedBitmap(holder, paintedBmp, drawMs = 7f, nowMs = now)
        assertFalse(holder.isBlankStuck)
        assertTrue(holder.firstNonBlankAtMs > 0L)
        assertEquals(BrowserLayerStatus.READY, compositor.getBrowserLayerStatus(77L))

        val crumbs = CrashReportManager.getBreadcrumbsSnapshot().joinToString("\n")
        assertTrue(crumbs.contains("blank-recovery"))
        assertTrue(crumbs.contains("blank-stuck"))
        assertTrue(crumbs.contains("firstNonBlank="))
        assertFalse(crumbs.contains("token123"))

        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `GPU mode skips overlay permission requirement while COMPATIBLE sets OVERLAY_PERMISSION_REQUIRED cleanly`() {
        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false }
        )
        val compatSource = SourceEntity(
            id = 101L,
            sceneId = 1L,
            sourceType = SourceType.BROWSER,
            sourceName = "Alerts Compat",
            configJson = BrowserLayerManager.buildConfigJson(
                url = "https://streamelements.com/overlay/xyz?key=secret",
                renderMode = BrowserLayerManager.RenderMode.COMPATIBLE
            )
        )
        mgr.syncSources(listOf(compatSource))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val compatStatus = compositor.getBrowserLayerStatus(101L)
        assertTrue(
            "Expected OVERLAY_PERMISSION_REQUIRED or ERROR if WebView unavailable in Robolectric, got $compatStatus",
            compatStatus == BrowserLayerStatus.OVERLAY_PERMISSION_REQUIRED || compatStatus == BrowserLayerStatus.ERROR
        )

        val gpuSource = SourceEntity(
            id = 102L,
            sceneId = 1L,
            sourceType = SourceType.BROWSER,
            sourceName = "Alerts GPU",
            configJson = BrowserLayerManager.buildConfigJson(
                url = "https://streamelements.com/overlay/abc?key=secret",
                renderMode = BrowserLayerManager.RenderMode.GPU
            )
        )
        mgr.syncSources(listOf(gpuSource))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val gpuHolder = mgr.getHolderForTest(102L)
        assertNotNull(gpuHolder)
        if (!gpuHolder!!.isGpuFallback) {
            assertEquals(BrowserLayerManager.RenderMode.GPU, gpuHolder.effectiveRenderMode)
            assertFalse(compositor.getBrowserLayerStatus(102L) == BrowserLayerStatus.OVERLAY_PERMISSION_REQUIRED)
        }

        // Trigger explicit GPU failure fallback -> transitions to COMPATIBLE and records fallback status/breadcrumb
        mgr.fallbackGpuToCompatible(gpuHolder, reason = "gpu_no_frame_3s")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(gpuHolder.isGpuFallback)
        assertEquals(BrowserLayerManager.RenderMode.COMPATIBLE, gpuHolder.effectiveRenderMode)
        assertEquals("gpu_no_frame_3s", gpuHolder.gpuFallbackReason)
        assertTrue(mgr.layerStats.value[102L]?.isGpuFallback == true)
        val crumbs = CrashReportManager.getBreadcrumbsSnapshot().joinToString("\n")
        assertTrue(crumbs.contains("fallbackReason=gpu_no_frame_3s"))

        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, mgr.getActiveHolderCountForTest())
    }

    @Test
    fun `syncSources enforces max 3 browser layers and autoRefresh true unloads on scene switch`() {
        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false }
        )
        val fourSources = (1L..4L).map { id ->
            SourceEntity(
                id = id,
                sceneId = 1L,
                sourceType = SourceType.BROWSER,
                sourceName = "Browser $id",
                configJson = BrowserLayerManager.buildConfigJson(
                    url = "https://example.com/overlay/$id?token=secret$id",
                    autoRefresh = true
                )
            )
        }
        mgr.syncSources(fourSources)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(3, mgr.getActiveHolderCountForTest())
        assertEquals(setOf(1L, 2L, 3L), mgr.getHolderIdsForTest())
        assertFalse(4L in mgr.getHolderIdsForTest())

        // Switch scene to only source 2: sources 1 & 3 have autoRefresh=true -> fully unloaded
        mgr.syncSources(listOf(fourSources[1]))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, mgr.getActiveHolderCountForTest())
        assertEquals(setOf(2L), mgr.getHolderIdsForTest())
        assertNull(compositor.getBrowserLayerStatus(1L))
        assertNull(compositor.getBrowserLayerStatus(3L))

        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, mgr.getActiveHolderCountForTest())
    }

    @Test
    fun `autoRefresh false preserves paused holder on scene switch evicts oldest past 3 and expires after 30 minutes`() {
        var now = 10_000L
        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false },
            clockMs = { now }
        )
        val src1 = SourceEntity(
            id = 1L,
            sceneId = 1L,
            sourceType = SourceType.BROWSER,
            sourceName = "Scene1 Overlay",
            configJson = BrowserLayerManager.buildConfigJson(
                url = "https://streamelements.com/overlay/1",
                autoRefresh = false
            )
        )
        val src2 = SourceEntity(
            id = 2L,
            sceneId = 2L,
            sourceType = SourceType.BROWSER,
            sourceName = "Scene2 Overlay",
            configJson = BrowserLayerManager.buildConfigJson(
                url = "https://streamelements.com/overlay/2",
                autoRefresh = false
            )
        )
        val src3 = SourceEntity(
            id = 3L,
            sceneId = 3L,
            sourceType = SourceType.BROWSER,
            sourceName = "Scene3 Overlay",
            configJson = BrowserLayerManager.buildConfigJson(
                url = "https://streamelements.com/overlay/3",
                autoRefresh = false
            )
        )
        val src4 = SourceEntity(
            id = 4L,
            sceneId = 4L,
            sourceType = SourceType.BROWSER,
            sourceName = "Scene4 Overlay",
            configJson = BrowserLayerManager.buildConfigJson(
                url = "https://streamelements.com/overlay/4",
                autoRefresh = false
            )
        )

        // Activate Scene 1
        mgr.syncSources(listOf(src1))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val initialLoadCount = mgr.getHolderForTest(1L)?.loadCount ?: 0

        // Switch to Scene 2: src1 stays alive but inactive & paused, compositor status cleared
        now = 20_000L
        mgr.syncSources(listOf(src2))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val held1 = mgr.getHolderForTest(1L)
        assertNotNull(held1)
        assertFalse(held1!!.isActiveInScene)
        assertTrue(held1.isPaused)
        assertNull(compositor.getBrowserLayerStatus(1L))
        assertEquals(2, mgr.getActiveHolderCountForTest())

        // Switch back to Scene 1: src1 becomes active without incrementing loadCount
        now = 25_000L
        mgr.syncSources(listOf(src1))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(mgr.getHolderForTest(1L)!!.isActiveInScene)
        assertEquals(initialLoadCount, mgr.getHolderForTest(1L)!!.loadCount)

        // Switch to Scene 3 (inactive: src1 @ 30s, src2 @ 25s), then Scene 4 -> oldest inactive (src2) evicted to cap total at 3
        now = 30_000L
        mgr.syncSources(listOf(src3))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, mgr.getActiveHolderCountForTest())

        now = 40_000L
        mgr.syncSources(listOf(src4))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, mgr.getActiveHolderCountForTest())
        assertNull("Oldest inactive holder (2) should be evicted", mgr.getHolderForTest(2L))
        assertTrue(mgr.getHolderIdsForTest().containsAll(setOf(1L, 3L, 4L)))

        // Advance clock by 30 minutes -> inactive holders 1 & 3 are expired and released
        now = 40_000L + BrowserLayerManager.INACTIVE_HOLDER_TTL_MS + 1L
        mgr.pruneExpiredInactiveHolders(now)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(setOf(4L), mgr.getHolderIdsForTest())

        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, mgr.getActiveHolderCountForTest())
    }

    @Test
    fun `effective mute combines per-layer mute and global internal audio mute`() {
        assertFalse(BrowserLayerManager.computeEffectiveMuted(layerMuted = false, globalInternalMuted = false))
        assertTrue(BrowserLayerManager.computeEffectiveMuted(layerMuted = true, globalInternalMuted = false))
        assertTrue(BrowserLayerManager.computeEffectiveMuted(layerMuted = false, globalInternalMuted = true))
        assertTrue(BrowserLayerManager.computeEffectiveMuted(layerMuted = true, globalInternalMuted = true))

        assertTrue(BrowserLayerManager.buildMuteJavaScript(true).contains("__zeroLagMuted = true"))
        assertTrue(BrowserLayerManager.buildMuteJavaScript(false).contains("__zeroLagMuted = false"))
    }

    @Test
    fun `compositor preserves transparent pixels around browser overlay bitmap`() {
        compositor.setCanvasSize(400, 200)
        val outBmp = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        val outCanvas = Canvas(outBmp)

        val bgSource = SourceEntity(
            id = 10L,
            sceneId = 1L,
            sourceType = SourceType.TEXT,
            sourceName = "BG",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            zIndex = 0,
            configJson = """{"text":"","bgColor":"#00AA00"}"""
        )
        val browserSource = SourceEntity(
            id = 20L,
            sceneId = 1L,
            sourceType = SourceType.BROWSER,
            sourceName = "Browser",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            zIndex = 1,
            configJson = BrowserLayerManager.buildConfigJson("https://streamelements.com/overlay/secret123")
        )

        val browserBmp = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        browserBmp.eraseColor(Color.TRANSPARENT)
        val bc = Canvas(browserBmp)
        val redPaint = android.graphics.Paint().apply { color = Color.RED }
        bc.drawRect(180f, 80f, 220f, 120f, redPaint)

        compositor.updateBrowserFrame(20L, browserBmp)
        compositor.drawSceneComposition(outCanvas, listOf(bgSource, browserSource))

        assertEquals(Color.parseColor("#00AA00"), outBmp.getPixel(20, 20))
        assertEquals(Color.RED, outBmp.getPixel(200, 100))
    }

    @Test
    fun `CrashReportManager and BrowserLayerManager redact overlay secret URLs to host only`() {
        val secretUrl = "https://streamelements.com/overlay/65a1b2c3/SECRET_TOKEN_XYZ?jwt=supersecret"
        val redacted = CrashReportManager.redactUrlToHostOnly(secretUrl)
        assertEquals("https://streamelements.com/<redacted>", redacted)
        assertFalse(redacted.contains("SECRET_TOKEN_XYZ"))
        assertFalse(redacted.contains("supersecret"))

        CrashReportManager.recordBreadcrumb("BrowserTest", "Loading $secretUrl")
        val crumbs = CrashReportManager.getBreadcrumbsSnapshot().joinToString("\n")
        assertTrue(crumbs.contains("https://streamelements.com/<redacted>"))
        assertFalse(crumbs.contains("SECRET_TOKEN_XYZ"))
        assertFalse(crumbs.contains("supersecret"))

        val crashReport = CrashReportManager.buildUncaughtReportText(
            context = context,
            thread = Thread.currentThread(),
            throwable = IllegalStateException("Failed loading $secretUrl")
        )
        assertTrue(crashReport.contains("https://streamelements.com/<redacted>"))
        assertFalse(crashReport.contains("SECRET_TOKEN_XYZ"))
        assertFalse(crashReport.contains("supersecret"))
    }

    @Test
    fun `GPU alpha check preserves transparent frames and enables screen-blend fallback on opaque black corners`() {
        val transparentBmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            setPixel(64, 64, Color.RED)
        }
        val preservedRes = BrowserLayerManager.inspectBitmapAlphaForScreenBlend(transparentBmp)
        assertFalse(preservedRes.allSampledAlphaOpaque)
        assertFalse(preservedRes.shouldUseScreenBlendFallback)

        val blackBgOpaqueBmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            for (x in 50..78) {
                for (y in 50..78) {
                    setPixel(x, y, Color.RED)
                }
            }
        }
        val fallbackRes = BrowserLayerManager.inspectBitmapAlphaForScreenBlend(blackBgOpaqueBmp)
        assertTrue(fallbackRes.allSampledAlphaOpaque)
        assertTrue(fallbackRes.cornersPureBlack)
        assertTrue(fallbackRes.shouldUseScreenBlendFallback)

        // Verify compositor Screen-blend lets underlying green canvas show through opaque black corners
        compositor.setCanvasSize(256, 256)
        val outBmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val outCanvas = Canvas(outBmp)
        val bgSource = SourceEntity(
            id = 1L,
            sceneId = 1L,
            sourceType = SourceType.TEXT,
            sourceName = "BG",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            zIndex = 0,
            configJson = """{"text":"","bgColor":"#00AA00"}"""
        )
        val browserSource = SourceEntity(
            id = 2L,
            sceneId = 1L,
            sourceType = SourceType.BROWSER,
            sourceName = "Browser",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            zIndex = 1,
            configJson = BrowserLayerManager.buildConfigJson("https://streamelements.com/overlay/1")
        )

        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false }
        )
        mgr.syncSources(listOf(browserSource))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val holder = mgr.getHolderForTest(2L)!!
        mgr.processGpuBitmapFrame(holder, blackBgOpaqueBmp, drawMs = 2f, nowMs = 5000L)

        assertTrue(holder.useScreenBlend)
        assertTrue(CrashReportManager.getBreadcrumbsSnapshot().any { it.contains("screen-blend fallback") })

        compositor.drawSceneComposition(outCanvas, listOf(bgSource, browserSource))
        assertEquals(Color.parseColor("#00AA00"), outBmp.getPixel(10, 10))
        // PorterDuff.Mode.SCREEN(red #FF0000, green #00AA00) == #FFAA00 while keeping #000000 corners transparent
        assertEquals(Color.rgb(255, 0xAA, 0), outBmp.getPixel(128, 128))

        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `active browser stays unmuted while deactivate mutes before pause and teardown mutes before destroy`() {
        val events = mutableListOf<String>()
        class RecordingWebView(ctx: Context) : android.webkit.WebView(ctx) {
            @Suppress("unused")
            fun setAudioMuted(muted: Boolean) {
                events.add("setAudioMuted:$muted")
            }

            override fun evaluateJavascript(script: String, resultCallback: android.webkit.ValueCallback<String>?) {
                val mutedFlag = when {
                    script.contains("__zeroLagMuted = true") -> "true"
                    script.contains("__zeroLagMuted = false") -> "false"
                    else -> "other"
                }
                events.add("evalJs:$mutedFlag")
            }

            override fun onPause() {
                events.add("onPause")
                super.onPause()
            }

            override fun stopLoading() {
                events.add("stopLoading")
                super.stopLoading()
            }

            override fun destroy() {
                events.add("destroy")
                super.destroy()
            }
        }

        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false }
        )
        val src1 = SourceEntity(
            id = 501L,
            sceneId = 1L,
            sourceType = SourceType.BROWSER,
            sourceName = "Alerts Scene 1",
            configJson = BrowserLayerManager.buildConfigJson(
                url = "https://streamelements.com/overlay/alerts1",
                autoRefresh = false,
                muted = false
            )
        )
        val src2 = SourceEntity(
            id = 502L,
            sceneId = 2L,
            sourceType = SourceType.BROWSER,
            sourceName = "Alerts Scene 2",
            configJson = BrowserLayerManager.buildConfigJson(
                url = "https://streamelements.com/overlay/alerts2",
                autoRefresh = false,
                muted = false
            )
        )

        // Active scene layer remains unmuted even when internal capture is active
        mgr.syncSources(listOf(src1), isInternalMuted = false, hasInternalCapture = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val holder1 = mgr.getHolderForTest(501L)!!
        assertEquals(false, holder1.lastEffectiveMuted)

        val oldWebView1 = holder1.webView
        val recordingWv1 = RecordingWebView(context)
        holder1.webView = recordingWv1
        oldWebView1?.destroy()
        events.clear()

        // Switching scene away with autoRefresh=false preserves holder but mutes WebView before onPause()
        mgr.syncSources(listOf(src2), isInternalMuted = false, hasInternalCapture = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(holder1.isActiveInScene)
        assertEquals(true, holder1.lastEffectiveMuted)
        val muteAudioIdx = events.indexOf("setAudioMuted:true")
        val muteJsIdx = events.indexOf("evalJs:true")
        val pauseIdx = events.indexOf("onPause")
        assertTrue("Expected setAudioMuted(true) before onPause, events=$events", muteAudioIdx in 0 until pauseIdx)
        assertTrue("Expected mute JS before onPause, events=$events", muteJsIdx in 0 until pauseIdx)

        // Global internal audio updates while holder is inactive must NOT unmute the preserved inactive holder
        events.clear()
        mgr.updateInternalAudio(isInternalMuted = false, hasInternalCapture = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, holder1.lastEffectiveMuted)
        assertFalse("Inactive holder must not be unmuted, events=$events", events.contains("setAudioMuted:false"))

        // Switching back to Scene 1 reactivates holder and restores unmuted state via applyEffectiveMute
        events.clear()
        mgr.syncSources(listOf(src1), isInternalMuted = false, hasInternalCapture = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(holder1.isActiveInScene)
        assertEquals(false, holder1.lastEffectiveMuted)
        assertTrue("Expected setAudioMuted(false) on reactivation, events=$events", events.contains("setAudioMuted:false"))
        assertTrue("Expected unmute JS on reactivation, events=$events", events.contains("evalJs:false"))

        // GPU -> COMPATIBLE fallback must mute dying WebView before stopLoading/destroy
        val recordingGpuWv = RecordingWebView(context)
        holder1.webView = recordingGpuWv
        recordingWv1.destroy()
        events.clear()

        mgr.fallbackGpuToCompatible(holder1, reason = "gpu_no_frame_3s", hasInternalCapture = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val tdMuteIdx = events.indexOf("setAudioMuted:true")
        val tdMuteJsIdx = events.indexOf("evalJs:true")
        val stopIdx = events.indexOf("stopLoading")
        val destroyIdx = events.indexOf("destroy")
        assertTrue("Expected setAudioMuted(true) before stopLoading/destroy, events=$events", tdMuteIdx >= 0 && tdMuteIdx < stopIdx && tdMuteIdx < destroyIdx)
        assertTrue("Expected mute JS before stopLoading/destroy, events=$events", tdMuteJsIdx >= 0 && tdMuteJsIdx < stopIdx && tdMuteJsIdx < destroyIdx)
        // Newly created COMPATIBLE holder should still be active & unmuted
        assertEquals(false, holder1.lastEffectiveMuted)

        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `switching between scenes via commitStagedSources strictly silences old scene and never resumes inactive timers`() {
        val log = mutableListOf<String>()
        class TrackedWebView(ctx: Context, private val label: String) : android.webkit.WebView(ctx) {
            @Suppress("unused")
            fun setAudioMuted(muted: Boolean) {
                log.add("$label:setAudioMuted:$muted")
            }

            override fun evaluateJavascript(script: String, resultCallback: android.webkit.ValueCallback<String>?) {
                val mutedFlag = when {
                    script.contains("__zeroLagMuted = true") -> "true"
                    script.contains("__zeroLagMuted = false") -> "false"
                    else -> "other"
                }
                log.add("$label:evalJs:$mutedFlag")
            }

            override fun onPause() {
                log.add("$label:onPause")
                super.onPause()
            }

            override fun onResume() {
                log.add("$label:onResume")
                super.onResume()
            }

            override fun resumeTimers() {
                log.add("$label:resumeTimers")
                super.resumeTimers()
            }
        }

        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false }
        )
        val sceneASrc = SourceEntity(
            id = 601L,
            sceneId = 10L,
            sourceType = SourceType.BROWSER,
            sourceName = "Scene A Alerts",
            configJson = BrowserLayerManager.buildConfigJson(
                url = "https://streamelements.com/overlay/sceneA",
                autoRefresh = false,
                muted = false
            )
        )
        val sceneBSrc = SourceEntity(
            id = 602L,
            sceneId = 20L,
            sourceType = SourceType.BROWSER,
            sourceName = "Scene B Alerts",
            configJson = BrowserLayerManager.buildConfigJson(
                url = "https://streamelements.com/overlay/sceneB",
                autoRefresh = false,
                muted = false
            )
        )

        // Activate Scene A
        mgr.syncSources(listOf(sceneASrc), isInternalMuted = false, hasInternalCapture = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val holderA = mgr.getHolderForTest(601L)!!
        val oldWvA = holderA.webView
        holderA.webView = TrackedWebView(context, "A")
        oldWvA?.destroy()

        // Stage Scene B (must stay silent while staged)
        mgr.stageSources(listOf(sceneBSrc), isInternalMuted = false, hasInternalCapture = true) {}
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        log.clear()
        // Switch Scene A -> Scene B via commitStagedSources
        mgr.commitStagedSources(listOf(sceneBSrc), isInternalMuted = false, hasInternalCapture = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(holderA.isActiveInScene)
        assertTrue(holderA.isPaused)
        assertEquals(true, holderA.lastEffectiveMuted)
        val aMuteIdx = log.indexOf("A:setAudioMuted:true")
        val aPauseIdx = log.indexOf("A:onPause")
        assertTrue("Scene A must be muted before pause, log=$log", aMuteIdx in 0 until aPauseIdx)
        assertFalse("Inactive Scene A must never receive resumeTimers(), log=$log", log.contains("A:resumeTimers"))

        val holderB = mgr.getHolderForTest(602L)!!
        assertTrue(holderB.isActiveInScene)
        assertEquals(false, holderB.lastEffectiveMuted)
        val oldWvB = holderB.webView
        holderB.webView = TrackedWebView(context, "B")
        oldWvB?.destroy()

        // Switch Scene B -> Scene A
        log.clear()
        mgr.commitStagedSources(listOf(sceneASrc), isInternalMuted = false, hasInternalCapture = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(holderB.isActiveInScene)
        assertEquals(true, holderB.lastEffectiveMuted)
        assertTrue(log.contains("B:setAudioMuted:true"))
        assertTrue(log.contains("B:onPause"))
        assertFalse("Inactive Scene B must never receive resumeTimers(), log=$log", log.contains("B:resumeTimers"))

        assertTrue(holderA.isActiveInScene)
        assertEquals(false, holderA.lastEffectiveMuted)
        val aUnmuteIdx = log.indexOf("A:setAudioMuted:false")
        val aResumeIdx = log.indexOf("A:onResume")
        assertTrue("Scene A must unmute before onResume, log=$log", aUnmuteIdx in 0 until aResumeIdx)

        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
}
