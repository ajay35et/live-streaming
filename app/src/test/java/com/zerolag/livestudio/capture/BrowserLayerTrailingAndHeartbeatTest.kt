package com.zerolag.livestudio.capture

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor.BrowserLayerStatus
import com.zerolag.livestudio.util.CrashReportManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowserLayerTrailingAndHeartbeatTest {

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

    private fun browserSource(
        id: Long = 10L,
        renderMode: BrowserLayerManager.RenderMode = BrowserLayerManager.RenderMode.GPU
    ): SourceEntity {
        return SourceEntity(
            id = id,
            sceneId = 1L,
            sourceType = SourceType.BROWSER,
            sourceName = "Alerts",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            zIndex = 1,
            configJson = BrowserLayerManager.buildConfigJson(
                url = "https://streamelements.com/overlay/test?token=secret999",
                width = 128,
                height = 128,
                renderQuality = 100,
                renderMode = renderMode
            )
        )
    }

    private fun backgroundSource(id: Long = 1L): SourceEntity {
        return SourceEntity(
            id = id,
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
    }

    private fun createRgbaFrameData(
        width: Int,
        height: Int,
        rowPaddingBytes: Int,
        argbColor: Int
    ): BrowserLayerManager.GpuFrameData {
        val tmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(argbColor)
        }
        val tightRowBytes = width * 4
        val tightBuf = ByteBuffer.allocateDirect(tightRowBytes * height)
        tmp.copyPixelsToBuffer(tightBuf)
        tmp.recycle()
        tightBuf.rewind()

        val rowStride = tightRowBytes + rowPaddingBytes
        val buf = ByteBuffer.allocateDirect(rowStride * height)
        val row = ByteArray(tightRowBytes)
        for (y in 0 until height) {
            tightBuf.get(row)
            buf.put(row)
            for (p in 0 until rowPaddingBytes) {
                buf.put(0)
            }
        }
        buf.rewind()
        return BrowserLayerManager.GpuFrameData(
            width = width,
            height = height,
            pixelStride = 4,
            rowStride = rowStride,
            buffer = buf
        )
    }

    @Test
    fun `gpu padded double buffers clear stale alert pixels before drawing transparent frame`() {
        var now = 1_000L
        val frameQueue = ArrayDeque<BrowserLayerManager.GpuFrameData>()
        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false },
            clockMs = { now }
        ).apply {
            gpuFrameAcquirerForTest = { frameQueue.removeFirstOrNull() }
        }
        val src = browserSource(id = 12L)
        mgr.syncSources(listOf(src), targetFps = 30)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val holder = mgr.getHolderForTest(12L)!!
        holder.effectiveRenderMode = BrowserLayerManager.RenderMode.GPU
        holder.lastAcceptedFrameMs = 0L
        val reader = ImageReader.newInstance(128, 128, PixelFormat.RGBA_8888, 3)
        holder.imageReader = reader
        val listener = mgr.createGpuImageListener(holder, 128, 128)

        // Frame 1 (RED with rowPadding = 16 bytes) -> writes to bitmapA
        now = 1_000L
        frameQueue.addLast(createRgbaFrameData(128, 128, rowPaddingBytes = 16, argbColor = Color.RED))
        listener.onImageAvailable(reader)
        val bmp1 = holder.bitmapA!!
        assertEquals(
            "Expected RED (0x${Integer.toHexString(Color.RED)}) got 0x${Integer.toHexString(bmp1.getPixel(32, 32))}",
            Color.RED,
            bmp1.getPixel(32, 32)
        )

        // Frame 2 (BLUE with rowPadding = 16 bytes) -> writes to bitmapB
        now = 1_100L
        frameQueue.addLast(createRgbaFrameData(128, 128, rowPaddingBytes = 16, argbColor = Color.BLUE))
        listener.onImageAvailable(reader)
        val bmp2 = holder.bitmapB!!
        assertNotSame(bmp1, bmp2)
        assertEquals(Color.BLUE, bmp2.getPixel(32, 32))

        // Frame 3 (TRANSPARENT with rowPadding = 16 bytes) -> reuses bitmapA, must erase stale RED pixels!
        now = 1_200L
        frameQueue.addLast(createRgbaFrameData(128, 128, rowPaddingBytes = 16, argbColor = Color.TRANSPARENT))
        listener.onImageAvailable(reader)
        val reusedBmpA = holder.bitmapA!!
        assertEquals(bmp1, reusedBmpA)
        assertEquals(0, Color.alpha(reusedBmpA.getPixel(32, 32)))
        assertEquals(Color.TRANSPARENT, reusedBmpA.getPixel(32, 32))

        // Render via compositor on green background -> must show pure green with no red/blue residue
        compositor.setCanvasSize(128, 128)
        val sceneBmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(sceneBmp), listOf(backgroundSource(), src))
        assertEquals(Color.parseColor("#00AA00"), sceneBmp.getPixel(64, 64))

        reader.close()
        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `gpu rate limit schedules single trailing recheck rescues transparent frame and throttles breadcrumb`() {
        var now = 1_000L
        val frameQueue = ArrayDeque<BrowserLayerManager.GpuFrameData>()
        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false },
            clockMs = { now }
        ).apply {
            gpuFrameAcquirerForTest = { frameQueue.removeFirstOrNull() }
        }
        val src = browserSource(id = 21L)
        mgr.syncSources(listOf(src), targetFps = 30)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val holder = mgr.getHolderForTest(21L)!!
        holder.effectiveRenderMode = BrowserLayerManager.RenderMode.GPU
        holder.gpuHandler = Handler(Looper.getMainLooper())
        holder.lastAcceptedFrameMs = 0L
        holder.gpuFramesReceived = 0L
        holder.gpuTrailingRunnable = null
        holder.trailingFramePending.set(false)

        val reader = ImageReader.newInstance(128, 128, PixelFormat.RGBA_8888, 3)
        holder.imageReader = reader
        val listener = mgr.createGpuImageListener(holder, 128, 128)

        // Frame 1: visible alert (RED) at t = 1000ms -> accepted immediately
        frameQueue.addLast(createRgbaFrameData(128, 128, rowPaddingBytes = 0, argbColor = Color.RED))
        listener.onImageAvailable(reader)
        assertEquals(1L, holder.gpuFramesReceived)
        assertEquals(1_000L, holder.lastAcceptedFrameMs)
        val visibleBitmap = holder.bitmapA!!
        assertEquals(Color.RED, visibleBitmap.getPixel(64, 64))

        // Frame 2 (final transparent frame after alert ends) arrives at t = 1010ms (< 33ms) -> rate-limited!
        now = 1_010L
        frameQueue.addLast(createRgbaFrameData(128, 128, rowPaddingBytes = 0, argbColor = Color.TRANSPARENT))
        listener.onImageAvailable(reader)

        assertTrue("Expected trailingFramePending to be set", holder.trailingFramePending.get())
        assertEquals(1L, holder.gpuFramesReceived)
        val scheduledRunnable = holder.gpuTrailingRunnable
        assertNotNull(scheduledRunnable)
        // Frame must NOT have been consumed/dropped while rate-limited
        assertEquals(1, frameQueue.size)

        // Another frame arrives within rate-limit window at t = 1020ms -> must NOT schedule duplicate recheck
        now = 1_020L
        listener.onImageAvailable(reader)
        assertTrue(holder.trailingFramePending.get())
        assertEquals(scheduledRunnable, holder.gpuTrailingRunnable)

        // Advance clock past remaining interval (33ms) and idle main looper -> trailing frame rescued!
        now = 1_035L
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)

        assertFalse("trailingFramePending should clear after recheck", holder.trailingFramePending.get())
        assertEquals(2L, holder.gpuFramesReceived)
        assertEquals(1_035L, holder.lastAcceptedFrameMs)
        val latestBitmap = holder.bitmapB!!
        assertNotSame("Transparent frame must not reuse old visible bitmap", visibleBitmap, latestBitmap)
        assertEquals(0, Color.alpha(latestBitmap.getPixel(64, 64)))

        // Compositor now renders green background without stuck red alert
        compositor.setCanvasSize(128, 128)
        val outBmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outBmp), listOf(backgroundSource(), src))
        assertEquals(Color.parseColor("#00AA00"), outBmp.getPixel(64, 64))

        // Verify trailing-frame breadcrumb was recorded and is throttled for 10 seconds
        val rescueCrumbs1 = CrashReportManager.getBreadcrumbsSnapshot().filter { it.contains("trailing-frame rescued") }
        assertEquals(1, rescueCrumbs1.size)

        // Trigger a second trailing rescue at t = 5_000ms (< 10s since 1_035ms) -> breadcrumb throttled
        now = 5_000L
        frameQueue.addLast(createRgbaFrameData(128, 128, rowPaddingBytes = 0, argbColor = Color.GREEN))
        listener.onImageAvailable(reader)
        now = 5_010L
        frameQueue.addLast(createRgbaFrameData(128, 128, rowPaddingBytes = 0, argbColor = Color.TRANSPARENT))
        listener.onImageAvailable(reader)
        now = 5_035L
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)

        val rescueCrumbs2 = CrashReportManager.getBreadcrumbsSnapshot().filter { it.contains("trailing-frame rescued") }
        assertEquals(1, rescueCrumbs2.size)

        // Trigger a third trailing rescue at t = 12_000ms (> 10s since 1_035ms) -> second breadcrumb allowed
        now = 12_000L
        frameQueue.addLast(createRgbaFrameData(128, 128, rowPaddingBytes = 0, argbColor = Color.YELLOW))
        listener.onImageAvailable(reader)
        now = 12_010L
        frameQueue.addLast(createRgbaFrameData(128, 128, rowPaddingBytes = 0, argbColor = Color.TRANSPARENT))
        listener.onImageAvailable(reader)
        now = 12_035L
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)

        val rescueCrumbs3 = CrashReportManager.getBreadcrumbsSnapshot().filter { it.contains("trailing-frame rescued") }
        assertEquals(2, rescueCrumbs3.size)

        reader.close()
        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `heartbeat refreshes active stalled layer at most once per second throttles breadcrumbs and stops when inactive or paused`() {
        var now = 1_000L
        val frameQueue = ArrayDeque<BrowserLayerManager.GpuFrameData>()
        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false },
            clockMs = { now }
        ).apply {
            gpuFrameAcquirerForTest = { frameQueue.removeFirstOrNull() }
        }
        val src = browserSource(id = 31L)
        mgr.syncSources(listOf(src), targetFps = 30)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val holder = mgr.getHolderForTest(31L)!!
        holder.effectiveRenderMode = BrowserLayerManager.RenderMode.GPU
        holder.gpuHandler = Handler(Looper.getMainLooper())
        val reader = ImageReader.newInstance(128, 128, PixelFormat.RGBA_8888, 3)
        holder.imageReader = reader
        holder.lastAcceptedFrameMs = 1_000L
        holder.gpuFramesReceived = 0L

        // Within 1000ms (t = 1500ms) -> heartbeat check must NOT fire
        now = 1_500L
        mgr.runHeartbeatCheck(holder)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0L, holder.lastHeartbeatFiredMs)
        assertTrue(CrashReportManager.getBreadcrumbsSnapshot().none { it.contains("heartbeat-refresh") })

        // At t = 2000ms (1000ms with no accepted frame) with a pending image -> heartbeat acquires it
        now = 2_000L
        frameQueue.addLast(createRgbaFrameData(128, 128, rowPaddingBytes = 0, argbColor = Color.TRANSPARENT))

        mgr.runHeartbeatCheck(holder)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(2_000L, holder.lastHeartbeatFiredMs)
        assertEquals(1L, holder.gpuFramesReceived)
        assertEquals(1, CrashReportManager.getBreadcrumbsSnapshot().count { it.contains("heartbeat-refresh") })

        // Calling again within < 1000ms (t = 2500ms) must NOT spam heartbeat
        now = 2_500L
        mgr.runHeartbeatCheck(holder)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2_000L, holder.lastHeartbeatFiredMs)

        // At t = 3500ms (>= 1000ms since last frame and heartbeat) with no image queued -> triggers WebView repaint; breadcrumb throttled (< 10s)
        now = 3_500L
        mgr.runHeartbeatCheck(holder)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3_500L, holder.lastHeartbeatFiredMs)
        assertEquals(1, CrashReportManager.getBreadcrumbsSnapshot().count { it.contains("heartbeat-refresh") })

        // At t = 12_500ms (> 10s since first breadcrumb at 2000ms) -> 2nd heartbeat breadcrumb logged
        now = 12_500L
        mgr.runHeartbeatCheck(holder)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(12_500L, holder.lastHeartbeatFiredMs)
        assertEquals(2, CrashReportManager.getBreadcrumbsSnapshot().count { it.contains("heartbeat-refresh") })

        // Paused layer -> heartbeat stops & does not fire
        mgr.pauseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        now = 25_000L
        mgr.runHeartbeatCheck(holder)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(12_500L, holder.lastHeartbeatFiredMs)

        // Resume -> active again; mark inactive -> stops
        mgr.resumeAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        holder.isActiveInScene = false
        now = 30_000L
        mgr.runHeartbeatCheck(holder)
        assertEquals(12_500L, holder.lastHeartbeatFiredMs)

        reader.close()
        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `compatible path always publishes blank transparent frame to compositor even after isBlankStuck`() {
        var now = 1_000L
        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false },
            clockMs = { now }
        )
        val src = browserSource(id = 44L, renderMode = BrowserLayerManager.RenderMode.COMPATIBLE)
        mgr.syncSources(listOf(src), targetFps = 30)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val holder = mgr.getHolderForTest(44L)!!
        holder.pageFinishedAtMs = 1_200L

        val redBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val blankBmp1 = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.TRANSPARENT) }
        val blankBmp2 = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.TRANSPARENT) }

        // Alert shows red frame
        now = 2_000L
        mgr.processCapturedBitmap(holder, redBmp, drawMs = 2f, nowMs = now)
        assertEquals(BrowserLayerStatus.READY, compositor.getBrowserLayerStatus(44L))

        compositor.setCanvasSize(128, 128)
        val sceneBmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(sceneBmp), listOf(backgroundSource(), src))
        assertEquals(Color.RED, sceneBmp.getPixel(64, 64))

        // Drive past 3s grace + blank recovery + 20 blank frames so isBlankStuck becomes true
        now = 5_000L
        repeat(BrowserLayerManager.BLANK_CONSECUTIVE_THRESHOLD) {
            mgr.processCapturedBitmap(holder, blankBmp1, drawMs = 2f, nowMs = now)
        }
        assertTrue(holder.hasAttemptedBlankRecovery)
        now = 6_000L
        repeat(BrowserLayerManager.BLANK_CONSECUTIVE_THRESHOLD) {
            mgr.processCapturedBitmap(holder, blankBmp2, drawMs = 2f, nowMs = now)
        }
        assertTrue(holder.isBlankStuck)
        assertEquals(BrowserLayerStatus.BLANK, compositor.getBrowserLayerStatus(44L))

        // Even while isBlankStuck is true, if a painted frame appeared and then turned transparent again,
        // the transparent frame MUST still reach compositor and clear the stuck red frame while preserving BLANK status!
        compositor.updateBrowserFrame(44L, redBmp, markReady = false)
        compositor.drawSceneComposition(Canvas(sceneBmp), listOf(backgroundSource(), src))
        assertEquals(Color.RED, sceneBmp.getPixel(64, 64))

        mgr.processCapturedBitmap(holder, blankBmp2, drawMs = 2f, nowMs = now + 33L)
        assertEquals(BrowserLayerStatus.BLANK, compositor.getBrowserLayerStatus(44L))
        compositor.drawSceneComposition(Canvas(sceneBmp), listOf(backgroundSource(), src))
        assertEquals(Color.parseColor("#00AA00"), sceneBmp.getPixel(64, 64))

        mgr.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
}
