package com.zerolag.livestudio.capture

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.ImageReader
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamDestination
import com.zerolag.livestudio.data.models.StreamProfileEntity
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.service.FloatingControlManager
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.ui.viewmodel.StreamViewModel
import com.zerolag.livestudio.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaReleaseAndOverlayFlowTest {

    @Test
    fun testRapidSceneSwitchingWithVideosAndGifsDoesNotCrash() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(1280, 720)

        val videoManager = VideoPlayerManager(context, compositor)
        val gifManager = GifPlayerManager(context, compositor)

        val scene1Sources = listOf(
            SourceEntity(
                id = 101L,
                sceneId = 1L,
                sourceType = SourceType.VIDEO,
                sourceName = "Video Scene 1",
                posX = 0f,
                posY = 0f,
                width = 0.5f,
                height = 0.5f,
                configJson = "{\"videoUri\":\"/nonexistent/video1.mp4\",\"loop\":true,\"isPlaying\":true}"
            ),
            SourceEntity(
                id = 102L,
                sceneId = 1L,
                sourceType = SourceType.GIF,
                sourceName = "GIF Scene 1",
                posX = 0.5f,
                posY = 0f,
                width = 0.4f,
                height = 0.4f,
                configJson = "{\"gifUri\":\"/nonexistent/gif1.gif\",\"playing\":true}"
            )
        )

        val scene2Sources = listOf(
            SourceEntity(
                id = 201L,
                sceneId = 2L,
                sourceType = SourceType.VIDEO,
                sourceName = "Video Scene 2",
                posX = 0.1f,
                posY = 0.1f,
                width = 0.6f,
                height = 0.6f,
                configJson = "{\"videoUri\":\"/nonexistent/video2.mp4\",\"loop\":true,\"isPlaying\":true}"
            ),
            SourceEntity(
                id = 202L,
                sceneId = 2L,
                sourceType = SourceType.GIF,
                sourceName = "GIF Scene 2",
                posX = 0.4f,
                posY = 0.4f,
                width = 0.4f,
                height = 0.4f,
                configJson = "{\"gifUri\":\"/nonexistent/gif2.gif\",\"playing\":true}"
            )
        )

        val outputBmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(outputBmp)

        repeat(12) { idx ->
            val current = if (idx % 2 == 0) scene1Sources else scene2Sources
            videoManager.syncSources(current, internalVolume = 1.0f, isInternalMuted = false)
            gifManager.syncSources(current)
            compositor.drawSceneComposition(canvas, current)
        }

        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compositor.drawSceneComposition(canvas, scene2Sources)

        videoManager.destroy()
        gifManager.destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        outputBmp.recycle()
    }

    @Test
    fun testGlFrameGrabberInitializesSurfaceAndReleasesCleanly() {
        var surfaceReady = false
        var errorCalled = false
        val latch = java.util.concurrent.CountDownLatch(1)
        val grabber = VideoGlFrameGrabber(
            sourceId = 999L,
            initialWidth = 1280,
            initialHeight = 720,
            targetFps = 30,
            onSurfaceReady = {
                surfaceReady = true
                latch.countDown()
            },
            onFrameBitmapReady = { _, _, _ -> },
            onError = {
                errorCalled = true
                latch.countDown()
            }
        )
        try {
            grabber.start()
            grabber.getGlLooperForTest()?.let { Shadows.shadowOf(it).idle() }
            assertTrue(latch.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(surfaceReady || errorCalled)
        } finally {
            grabber.release()
            grabber.getGlLooperForTest()?.let { Shadows.shadowOf(it).idle() }
        }
        assertTrue(grabber.isReleased)
    }

    @Test
    fun testFloatingControlsDefaultTrueAndSyncPreferenceToggle() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = StudioPreferences(context)

        assertTrue(prefs.isFloatingControlsEnabledSync())

        prefs.setFloatingControlsEnabled(false)
        assertFalse(prefs.isFloatingControlsEnabledSync())

        prefs.setFloatingControlsEnabled(true)
        assertTrue(prefs.isFloatingControlsEnabledSync())

        assertTrue(prefs.isFreezeScreenInStudioSync())
        prefs.setFreezeScreenInStudio(false)
        assertFalse(prefs.isFreezeScreenInStudioSync())
    }

    @Test
    fun testMapScreenRectToBufferMaskAccountsForLetterboxScaleToFit() {
        val mapped = StudioCanvasCompositor.mapScreenRectToBufferMask(
            overlayRect = Rect(0, 0, 240, 108),
            screenWidth = 2400,
            screenHeight = 1080,
            bufferWidth = 1280,
            bufferHeight = 720,
            marginPx = 0
        )
        assertEquals(0, mapped.left)
        assertEquals(72, mapped.top)
        assertEquals(128, mapped.right)
        assertEquals(130, mapped.bottom)

        val mappedWithMargin = StudioCanvasCompositor.mapScreenRectToBufferMask(
            overlayRect = Rect(1200, 540, 1440, 648),
            screenWidth = 2400,
            screenHeight = 1080,
            bufferWidth = 1280,
            bufferHeight = 720,
            marginPx = 10
        )
        assertEquals(630, mappedWithMargin.left)
        assertEquals(350, mappedWithMargin.top)
        assertEquals(778, mappedWithMargin.right)
        assertEquals(428, mappedWithMargin.bottom)
    }

    @Test
    fun testFloatingControlPanelPositionClampsInLandscapeAndPortrait() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = FloatingControlManager.getInstance(context)

        // Landscape screen 2400x1080, bubble snapped on right edge near bottom
        val (lx, ly) = manager.computePanelPositionForScreen(
            bubbleX = 2320,
            bubbleY = 950,
            screenW = 2400,
            screenH = 1080,
            bubbleSize = 80,
            panelWidth = 440,
            panelHeightEstimate = 600
        )
        assertTrue(lx >= 0 && lx + 440 <= 2400)
        assertTrue(ly >= 0 && ly + 600 <= 1080)

        // Portrait screen 1080x2400, bubble snapped on left edge
        val (px, py) = manager.computePanelPositionForScreen(
            bubbleX = 0,
            bubbleY = 300,
            screenW = 1080,
            screenH = 2400,
            bubbleSize = 80,
            panelWidth = 440,
            panelHeightEstimate = 600
        )
        assertTrue(px >= 80 && px + 440 <= 1080)
        assertEquals(300, py)
    }

    @Test
    fun testComputeNativeTargetDimensionsAndOptimalQualitySelection() {
        assertEquals(1920 to 1080, VideoPlayerManager.computeNativeTargetDimensions(1920, 1080))
        assertEquals(1080 to 1920, VideoPlayerManager.computeNativeTargetDimensions(1080, 1920))
        assertEquals(1920 to 1080, VideoPlayerManager.computeNativeTargetDimensions(3840, 2160))
        assertEquals(1080 to 1920, VideoPlayerManager.computeNativeTargetDimensions(1920, 1080, unappliedRotationDegrees = 90))
        val (evenW, evenH) = VideoPlayerManager.computeNativeTargetDimensions(853, 479)
        assertEquals(0, evenW % 2)
        assertEquals(0, evenH % 2)

        // 1080p stream preserves full 1920x1080 quality (does NOT cap down to 720p)
        val q1080 = VideoPlayerManager.selectOptimalDecodeDimensions(
            rawWidth = 1920,
            rawHeight = 1080,
            canvasWidth = 1920,
            canvasHeight = 1080
        )
        assertEquals(1920, q1080.width)
        assertEquals(1080, q1080.height)
        assertFalse(q1080.isLowerThanCanvas)
        assertNull(q1080.fallbackReason)

        // Low-res source on 1080p canvas is NOT upscaled
        val qLow = VideoPlayerManager.selectOptimalDecodeDimensions(
            rawWidth = 640,
            rawHeight = 360,
            canvasWidth = 1920,
            canvasHeight = 1080
        )
        assertEquals(640, qLow.width)
        assertEquals(360, qLow.height)
        assertTrue(qLow.isLowerThanCanvas)
        assertNotNull(qLow.fallbackReason)

        // Low memory device steps down safely with logged reason
        val qLowMem = VideoPlayerManager.selectOptimalDecodeDimensions(
            rawWidth = 1920,
            rawHeight = 1080,
            canvasWidth = 1920,
            canvasHeight = 1080,
            isLowMemoryDevice = true
        )
        assertEquals(1280, qLowMem.width)
        assertEquals(720, qLowMem.height)
        assertNotNull(qLowMem.fallbackReason)

        // Hardware decoder capability cap triggers step-down cleanly
        val qDecoderLimited = VideoPlayerManager.selectOptimalDecodeDimensions(
            rawWidth = 1920,
            rawHeight = 1080,
            canvasWidth = 1920,
            canvasHeight = 1080,
            decoderMaxChecker = { w, _ -> w <= 1280 }
        )
        assertEquals(1280, qDecoderLimited.width)
        assertEquals(720, qDecoderLimited.height)
        assertNotNull(qDecoderLimited.fallbackReason)
    }

    @Test
    fun testVideoLayerReadinessClearsOnMissingFileErrorSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(640, 360)

        val videoSource = SourceEntity(
            id = 55L,
            sceneId = 1L,
            sourceType = SourceType.VIDEO,
            sourceName = "Test Video",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            isVisible = true,
            configJson = "{\"videoUri\":\"/nonexistent/video.mp4\",\"loop\":true,\"isPlaying\":true}"
        )

        val videoManager = VideoPlayerManager(context, compositor)
        assertFalse(videoManager.isSourceReady(55L))

        // Missing/broken file via syncSources transitions to ERROR without crash and clears readiness
        videoManager.syncSources(listOf(videoSource), internalVolume = 1f, isInternalMuted = false)
        val deadline = System.currentTimeMillis() + 2000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (compositor.getVideoLayerStatus(55L) == StudioCanvasCompositor.VideoLayerStatus.ERROR) {
                break
            }
            Thread.sleep(15)
        }
        assertFalse(videoManager.isSourceReady(55L))
        assertEquals(StudioCanvasCompositor.VideoLayerStatus.ERROR, compositor.getVideoLayerStatus(55L))

        videoManager.destroy()
    }

    @Test
    fun testCanvasSizeDoesNotChangeWhileStreamIsLiveAndHoldScreenFrameTracksForeground() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = RtmpStreamEngine.getInstance(context)
        val prefs = StudioPreferences(context)
        runBlocking { prefs.setFreezeScreenInStudio(true) }

        val stateField = engine.rtmpClient::class.java.getDeclaredField("_streamState").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val mutableState = stateField.get(engine.rtmpClient) as kotlinx.coroutines.flow.MutableStateFlow<StreamState>
        mutableState.value = StreamState.IDLE
        engine.setScreenScaleMode(ScreenScaleMode.FIT)

        val profile720 = StreamProfileEntity(
            profileName = "Test",
            destination = StreamDestination.CUSTOM_RTMP,
            rtmpUrl = "rtmp://example.com/live",
            streamKey = "key",
            resolution = "720p",
            streamOrientation = "LANDSCAPE",
            fps = 30,
            videoBitrateKbps = 3000
        )
        engine.updateCanvasSizeFromProfile(profile720)
        assertEquals(1280 to 720, engine.canvasDimensions.value)

        // While LIVE, calling updateCanvasSizeFromProfile with 1080p must NOT alter canvas size
        mutableState.value = StreamState.LIVE
        val profile1080 = profile720.copy(resolution = "1080p")
        engine.updateCanvasSizeFromProfile(profile1080)
        assertEquals(1280 to 720, engine.canvasDimensions.value)

        // App foreground while LIVE with freeze preference ON -> screen frame held
        engine.onAppForegroundChanged(true)
        assertTrue(engine.isScreenFrameHeld)

        // App background (user returns to PUBG) -> screen frame released
        engine.onAppForegroundChanged(false)
        assertFalse(engine.isScreenFrameHeld)

        // Once back to IDLE, update applies
        mutableState.value = StreamState.IDLE
        engine.updateCanvasSizeFromProfile(profile1080)
        assertEquals(1920 to 1080, engine.canvasDimensions.value)
    }

    @Test
    fun testLiveStudioEditsApplyImmediatelyWhileStreamingWithoutDisconnectingRtmp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val engine = RtmpStreamEngine.getInstance(app)

        val stateField = engine.rtmpClient::class.java.getDeclaredField("_streamState").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val mutableState = stateField.get(engine.rtmpClient) as kotlinx.coroutines.flow.MutableStateFlow<StreamState>
        mutableState.value = StreamState.IDLE

        val profile720 = StreamProfileEntity(
            profileName = "LiveEditTest",
            destination = StreamDestination.CUSTOM_RTMP,
            rtmpUrl = "rtmp://example.com/live",
            streamKey = "key",
            resolution = "720p",
            streamOrientation = "LANDSCAPE",
            fps = 30,
            videoBitrateKbps = 3000
        )
        engine.setScreenScaleMode(ScreenScaleMode.FIT)
        engine.updateCanvasSizeFromProfile(profile720)

        // Transition stream to LIVE
        mutableState.value = StreamState.LIVE
        assertTrue(engine.isSessionLive())

        val layerA = SourceEntity(
            id = 10L,
            sceneId = 2L,
            sourceType = SourceType.TEXT,
            sourceName = "Title",
            posX = 0.1f,
            posY = 0.1f,
            width = 0.5f,
            height = 0.12f,
            zIndex = 0,
            configJson = "{\"text\":\"Initial\"}"
        )
        val layerB = SourceEntity(
            id = 11L,
            sceneId = 2L,
            sourceType = SourceType.IMAGE,
            sourceName = "Badge",
            posX = 0.7f,
            posY = 0.1f,
            width = 0.2f,
            height = 0.2f,
            zIndex = 1,
            configJson = "{\"imageUri\":\"\"}"
        )

        // Apply scene sources live without touching RTMP state or canvas dimensions
        engine.setActiveSources(listOf(layerA, layerB), restartMediaFromStart = true, activeSceneId = 2L)
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)
        assertEquals(2L, engine.activeSceneId.value)
        assertEquals(1280 to 720, engine.canvasDimensions.value)
        assertEquals(2, engine.activeSources.value.size)

        // Rapid live source transform/opacity/visibility/z-order edits keep stream LIVE
        val modified = listOf(
            layerB.copy(zIndex = 0, opacity = 0.6f),
            layerA.copy(zIndex = 1, posX = 0.2f, configJson = "{\"text\":\"LIVE UPDATED\"}")
        )
        engine.setActiveSources(modified, restartMediaFromStart = false, activeSceneId = 2L)
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)
        assertEquals(0.2f, engine.activeSources.value.first { it.id == 10L }.posX, 0.001f)
        assertEquals(0.6f, engine.activeSources.value.first { it.id == 11L }.opacity, 0.001f)

        // Verify StreamViewModel blocks encoder resolution change while LIVE with controlled-restart message
        val streamVm = StreamViewModel(app)
        var capturedError: String? = null
        streamVm.saveProfile(
            name = "TryChangeWhileLive",
            rtmpUrl = "rtmp://example.com/live",
            streamKey = "key",
            resolution = "1080p",
            onError = { capturedError = it }
        )
        assertNotNull(capturedError)
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)
        assertEquals(1280 to 720, engine.canvasDimensions.value)

        // Verify StudioViewModel initializes cleanly without disconnecting LIVE stream
        val vmStore = androidx.lifecycle.ViewModelStore()
        val studioVm = androidx.lifecycle.ViewModelProvider(
            vmStore,
            androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        )[StudioViewModel::class.java]
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)
        assertNotNull(studioVm)
        vmStore.clear()

        mutableState.value = StreamState.IDLE
    }

    @Test
    fun testCaptureSafeNotificationDefaultsOffAndBlackHoleDoesNotHideOverlay() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = StudioPreferences(context)

        // Default must be OFF so floating bubble stays visible on screen while compositor fills black region
        assertFalse(prefs.isCaptureSafeNotificationModeSync())

        val manager = FloatingControlManager.getInstance(context)
        manager.dismiss()
        assertFalse(manager.isCaptureSafeNotificationMode)

        // Black-hole detection logs without switching into capture-safe notification mode
        val diag = StudioCanvasCompositor.OverlayCaptureDiagnostics(
            isOverlayActive = true,
            overlayScreenRect = Rect(0, 100, 80, 180),
            mappedBufferMaskRect = Rect(0, 50, 48, 98),
            isBlackHoleDetected = true
        )
        manager.onCaptureBlackHoleDetected(diag)
        assertFalse(manager.isCaptureSafeNotificationMode)
        assertFalse(prefs.isCaptureSafeNotificationModeSync())

        // User explicitly enabling Settings toggle activates capture-safe notification mode
        prefs.setCaptureSafeNotificationMode(true)
        assertTrue(prefs.isCaptureSafeNotificationModeSync())
        manager.setCaptureSafeNotificationModeEnabled(enabled = true, isStreamLive = false)
        assertTrue(manager.isCaptureSafeNotificationMode)

        manager.setCaptureSafeNotificationModeEnabled(enabled = false, isStreamLive = false)
        prefs.setCaptureSafeNotificationMode(false)
        assertFalse(manager.isCaptureSafeNotificationMode)
        assertFalse(prefs.isCaptureSafeNotificationModeSync())
    }

    @Test
    fun testSceneSwitchToVideoWhileLivePrioritizesVisibleLayersAndReleasesSafely() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val engine = RtmpStreamEngine.getInstance(context)
        val stateField = engine.rtmpClient::class.java.getDeclaredField("_streamState").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val mutableState = stateField.get(engine.rtmpClient) as kotlinx.coroutines.flow.MutableStateFlow<StreamState>
        mutableState.value = StreamState.LIVE

        val hiddenVideo = SourceEntity(
            id = 301L,
            sceneId = 10L,
            sourceType = SourceType.VIDEO,
            sourceName = "Hidden Video",
            posX = 0f,
            posY = 0f,
            width = 0.5f,
            height = 0.5f,
            isVisible = false,
            configJson = "{\"videoUri\":\"/nonexistent/hidden.mp4\",\"loop\":true,\"isPlaying\":true}"
        )
        val visibleVideo1 = SourceEntity(
            id = 302L,
            sceneId = 10L,
            sourceType = SourceType.VIDEO,
            sourceName = "Visible Video 1",
            posX = 0f,
            posY = 0f,
            width = 0.5f,
            height = 0.5f,
            isVisible = true,
            configJson = "{\"videoUri\":\"/nonexistent/vis1.mp4\",\"loop\":true,\"isPlaying\":true}"
        )
        val visibleVideo2 = SourceEntity(
            id = 303L,
            sceneId = 10L,
            sourceType = SourceType.VIDEO,
            sourceName = "Visible Video 2",
            posX = 0.5f,
            posY = 0f,
            width = 0.5f,
            height = 0.5f,
            isVisible = true,
            configJson = "{\"videoUri\":\"/nonexistent/vis2.mp4\",\"loop\":true,\"isPlaying\":true}"
        )

        // Switching to a scene with 2 visible + 1 hidden video must prioritize visible layers without crashing
        engine.setActiveSources(
            sources = listOf(hiddenVideo, visibleVideo1, visibleVideo2),
            restartMediaFromStart = true,
            activeSceneId = 10L
        )
        // Wait briefly for VideoSetupWorker background probe to mark missing files as ERROR
        val deadline = System.currentTimeMillis() + 2000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (engine.compositor.getVideoLayerStatus(302L) == StudioCanvasCompositor.VideoLayerStatus.ERROR &&
                engine.compositor.getVideoLayerStatus(303L) == StudioCanvasCompositor.VideoLayerStatus.ERROR
            ) {
                break
            }
            Thread.sleep(15)
        }
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)
        assertEquals(10L, engine.activeSceneId.value)
        assertEquals(StudioCanvasCompositor.VideoLayerStatus.ERROR, engine.compositor.getVideoLayerStatus(302L))
        assertEquals(StudioCanvasCompositor.VideoLayerStatus.ERROR, engine.compositor.getVideoLayerStatus(303L))
        assertNull(engine.compositor.getVideoLayerStatus(301L))

        // Switch away to an empty scene cleanly
        engine.setActiveSources(emptyList(), restartMediaFromStart = true, activeSceneId = 11L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)

        mutableState.value = StreamState.IDLE
    }

    @Test
    fun testFloatingControlParamsDoNotUseFlagSecureAndVideoGlSafe720pAndThrottle() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = FloatingControlManager.getInstance(context)

        val bubbleParams = manager.createBubbleLayoutParams(0, 200, 80)
        val panelParams = manager.createPanelLayoutParams(96, 200, 440)
        assertEquals(0, bubbleParams.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE)
        assertEquals(0, panelParams.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE)
        assertFalse(manager.isFlagSecureEnabled())

        assertEquals(1280 to 720, VideoPlayerManager.capToSafe720pDimensions(1920, 1080))
        assertEquals(720 to 1280, VideoPlayerManager.capToSafe720pDimensions(1080, 1920))
        assertEquals(1280 to 720, VideoPlayerManager.capToSafe720pDimensions(1280, 720))
        assertEquals(640 to 360, VideoPlayerManager.capToSafe720pDimensions(640, 360))

        // Readback FPS throttle & in-progress guard
        val minIntervalNs = 1_000_000_000L / 30L
        assertTrue(VideoGlFrameGrabber.shouldProcessReadback(isReleased = false, isReadbackInProgress = false, nowNs = 100_000_000L, lastReadbackNs = 0L, minIntervalNs = minIntervalNs))
        assertFalse(VideoGlFrameGrabber.shouldProcessReadback(isReleased = false, isReadbackInProgress = true, nowNs = 200_000_000L, lastReadbackNs = 100_000_000L, minIntervalNs = minIntervalNs))
        assertFalse(VideoGlFrameGrabber.shouldProcessReadback(isReleased = false, isReadbackInProgress = false, nowNs = 110_000_000L, lastReadbackNs = 100_000_000L, minIntervalNs = minIntervalNs))
        assertTrue(VideoGlFrameGrabber.shouldProcessReadback(isReleased = false, isReadbackInProgress = false, nowNs = 140_000_000L, lastReadbackNs = 100_000_000L, minIntervalNs = minIntervalNs))
        assertFalse(VideoGlFrameGrabber.shouldProcessReadback(isReleased = true, isReadbackInProgress = false, nowNs = 200_000_000L, lastReadbackNs = 100_000_000L, minIntervalNs = minIntervalNs))
    }

    @Test
    fun testNotificationControlsHandleMutePauseSceneSwitchAndEndLiveWhileStreaming() {
        val serviceController = org.robolectric.Robolectric.buildService(com.zerolag.livestudio.streaming.service.LiveStreamService::class.java)
        val service = serviceController.create().get()
        val engine = RtmpStreamEngine.getInstance(service)

        val stateField = engine.rtmpClient::class.java.getDeclaredField("_streamState").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val mutableState = stateField.get(engine.rtmpClient) as kotlinx.coroutines.flow.MutableStateFlow<StreamState>
        mutableState.value = StreamState.LIVE
        engine.setMicMuted(false)
        engine.setInternalMuted(false)
        engine.setPaused(false)

        val repo = com.zerolag.livestudio.data.repository.StudioRepository(service)
        var scene1Id = 0L
        var scene2Id = 0L
        runBlocking {
            scene1Id = repo.saveScene(
                com.zerolag.livestudio.data.models.SceneEntity(
                    name = "Scene Alpha",
                    displayOrder = -2,
                    isDefault = true
                )
            )
            scene2Id = repo.saveScene(
                com.zerolag.livestudio.data.models.SceneEntity(
                    name = "Scene Beta",
                    displayOrder = -1,
                    isDefault = false
                )
            )
            repo.saveSource(
                SourceEntity(
                    id = 0L,
                    sceneId = scene2Id,
                    sourceType = SourceType.VIDEO,
                    sourceName = "Beta Video",
                    posX = 0f,
                    posY = 0f,
                    width = 1f,
                    height = 1f,
                    isVisible = true,
                    configJson = "{\"videoUri\":\"/nonexistent/beta.mp4\",\"loop\":true,\"muted\":true,\"startPositionMs\":1500,\"isPlaying\":true}"
                )
            )
            val s1Sources = repo.getSourcesForSceneList(scene1Id)
            engine.setActiveSources(s1Sources, restartMediaFromStart = true, activeSceneId = scene1Id)
        }

        val notification = service.buildNotification("🔴 LIVE")
        assertNotNull(notification.actions)
        val titles = notification.actions.map { it.title.toString() }
        assertTrue(titles.any { it.contains("Mute", ignoreCase = true) })
        assertTrue(titles.any { it.contains("Pause", ignoreCase = true) })
        assertTrue(titles.any { it.equals("Stop", ignoreCase = true) })
        assertTrue(titles.any { it.contains("Scene", ignoreCase = true) })

        // Trigger Mute action while LIVE
        service.onStartCommand(android.content.Intent(service, com.zerolag.livestudio.streaming.service.LiveStreamService::class.java).apply {
            action = com.zerolag.livestudio.streaming.service.LiveStreamService.ACTION_TOGGLE_MUTE
        }, 0, 1)
        assertTrue(engine.isMicMuted.value && engine.isInternalMuted.value)

        // Trigger Pause action while LIVE
        service.onStartCommand(android.content.Intent(service, com.zerolag.livestudio.streaming.service.LiveStreamService::class.java).apply {
            action = com.zerolag.livestudio.streaming.service.LiveStreamService.ACTION_TOGGLE_PAUSE
        }, 0, 2)
        assertTrue(engine.isPaused.value)

        // Unpause
        service.onStartCommand(android.content.Intent(service, com.zerolag.livestudio.streaming.service.LiveStreamService::class.java).apply {
            action = com.zerolag.livestudio.streaming.service.LiveStreamService.ACTION_TOGGLE_PAUSE
        }, 0, 3)
        assertFalse(engine.isPaused.value)

        // Trigger Next Scene action while LIVE -> preserves LIVE session and switches active scene
        service.onStartCommand(android.content.Intent(service, com.zerolag.livestudio.streaming.service.LiveStreamService::class.java).apply {
            action = com.zerolag.livestudio.streaming.service.LiveStreamService.ACTION_NEXT_SCENE
        }, 0, 4)
        val deadline = System.currentTimeMillis() + 3000L
        while (engine.activeSceneId.value != scene2Id && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)
        assertEquals(scene2Id, engine.activeSceneId.value)
        assertTrue(engine.activeSources.value.any { it.sourceType == SourceType.VIDEO && it.sceneId == scene2Id })

        mutableState.value = StreamState.IDLE
        serviceController.destroy()
    }
}

