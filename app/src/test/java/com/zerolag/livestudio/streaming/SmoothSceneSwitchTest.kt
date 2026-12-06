package com.zerolag.livestudio.streaming

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.capture.BrowserLayerManager
import com.zerolag.livestudio.capture.VideoPlayerManager
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.util.MemoryWatchdog
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmoothSceneSwitchTest {

    @Test
    fun `compositor renders INITIALIZING video, gif, and browser layers cleanly transparent without Loading text`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(400, 240)

        val outBmp = Bitmap.createBitmap(400, 240, Bitmap.Config.ARGB_8888)
        val outCanvas = Canvas(outBmp)

        val bgSource = SourceEntity(
            id = 1L,
            sceneId = 1L,
            sourceType = SourceType.TEXT,
            sourceName = "Solid BG",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            zIndex = 0,
            configJson = """{"text":"","bgColor":"#117733"}"""
        )
        val videoInitSource = SourceEntity(
            id = 2L,
            sceneId = 1L,
            sourceType = SourceType.VIDEO,
            sourceName = "Video Init",
            posX = 0.1f,
            posY = 0.1f,
            width = 0.8f,
            height = 0.8f,
            zIndex = 1,
            configJson = """{"videoUri":""}"""
        )
        val gifInitSource = SourceEntity(
            id = 3L,
            sceneId = 1L,
            sourceType = SourceType.GIF,
            sourceName = "GIF Init",
            posX = 0.2f,
            posY = 0.2f,
            width = 0.6f,
            height = 0.6f,
            zIndex = 2,
            configJson = """{"gifUri":""}"""
        )
        val browserInitSource = SourceEntity(
            id = 4L,
            sceneId = 1L,
            sourceType = SourceType.BROWSER,
            sourceName = "Browser Init",
            posX = 0.2f,
            posY = 0.2f,
            width = 0.6f,
            height = 0.6f,
            zIndex = 3,
            configJson = BrowserLayerManager.buildConfigJson("https://streamelements.com/overlay/1")
        )

        compositor.setVideoLayerStatus(2L, StudioCanvasCompositor.VideoLayerStatus.INITIALIZING)
        compositor.setBrowserLayerStatus(4L, StudioCanvasCompositor.BrowserLayerStatus.INITIALIZING)

        compositor.drawSceneComposition(
            outCanvas,
            listOf(bgSource, videoInitSource, gifInitSource, browserInitSource)
        )

        // Entire canvas center should remain exact background green (no loading pills drawn on top)
        val expectedBg = Color.parseColor("#117733")
        assertEquals(expectedBg, outBmp.getPixel(200, 120))
        assertEquals(expectedBg, outBmp.getPixel(120, 80))
        assertEquals(expectedBg, outBmp.getPixel(280, 160))
    }

    @Test
    fun `preloadImage downscales large 2560x1440 images to max 1280x720 to reduce RAM`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val compositor = StudioCanvasCompositor(context)
        val imgFile = File(context.cacheDir, "large_test_overlay.png")
        val largeBmp = Bitmap.createBitmap(2560, 1440, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }
        FileOutputStream(imgFile).use { fos ->
            largeBmp.compress(Bitmap.CompressFormat.PNG, 90, fos)
        }
        largeBmp.recycle()

        compositor.preloadImage(imgFile.absolutePath)
        val cachedField = compositor::class.java.getDeclaredField("imageCache").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val cache = cachedField.get(compositor) as java.util.concurrent.ConcurrentHashMap<String, Bitmap>
        val deadline = System.currentTimeMillis() + 2000L
        var decoded = cache[imgFile.absolutePath]
        while (decoded == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            decoded = cache[imgFile.absolutePath]
        }
        assertTrue("Expected image to be preloaded into cache", decoded != null)
        assertTrue("Expected width <= 1280, got ${decoded!!.width}", decoded.width <= 1280)
        assertTrue("Expected height <= 720, got ${decoded.height}", decoded.height <= 720)
        compositor.evictImage(imgFile.absolutePath)
        imgFile.delete()
    }

    @Test
    fun `VideoPlayerManager computeLayerCappedSize caps video decode target to layer pixel size`() {
        assertEquals(640 to 360, VideoPlayerManager.computeLayerCappedSize(1920, 1080, 640, 360))
        assertEquals(1920 to 1080, VideoPlayerManager.computeLayerCappedSize(3840, 2160, 1920, 1080))
        // Never upscales a smaller source
        assertEquals(854 to 480, VideoPlayerManager.computeLayerCappedSize(854, 480, 1920, 1080))
    }

    @Test
    fun `rapid and repeated scene switches cancel stale staging, bound timeout to 1500ms, and release old holders`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = RtmpStreamEngine.getInstance(context)
        val stateField = engine.rtmpClient::class.java.getDeclaredField("_streamState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val mutableState = stateField.get(engine.rtmpClient) as MutableStateFlow<StreamState>
        mutableState.value = StreamState.LIVE

        val scene1Sources = listOf(
            SourceEntity(
                id = 9101L,
                sceneId = 91L,
                sourceType = SourceType.BROWSER,
                sourceName = "Scene1 Overlay",
                configJson = BrowserLayerManager.buildConfigJson(
                    url = "https://streamelements.com/overlay/scene1",
                    autoRefresh = true
                )
            ),
            SourceEntity(
                id = 9102L,
                sceneId = 91L,
                sourceType = SourceType.TEXT,
                sourceName = "Scene1 Title",
                configJson = """{"text":"Scene 1"}"""
            )
        )
        val scene2Sources = listOf(
            SourceEntity(
                id = 9201L,
                sceneId = 92L,
                sourceType = SourceType.BROWSER,
                sourceName = "Scene2 Overlay",
                configJson = BrowserLayerManager.buildConfigJson(
                    url = "https://streamelements.com/overlay/scene2",
                    autoRefresh = true
                )
            )
        )
        val scene3Sources = listOf(
            SourceEntity(
                id = 9301L,
                sceneId = 93L,
                sourceType = SourceType.TEXT,
                sourceName = "Scene3 Clean",
                configJson = """{"text":"Scene 3"}"""
            )
        )

        // Rapid switching: launch A then B then C immediately -> only C commits and nothing leaks
        val job1 = engine.activateScene(91L, preloadedSources = scene1Sources, restartMediaFromStart = true, timeoutMs = 400L)
        val job2 = engine.activateScene(92L, preloadedSources = scene2Sources, restartMediaFromStart = true, timeoutMs = 400L)
        val job3 = engine.activateScene(93L, preloadedSources = scene3Sources, restartMediaFromStart = true, timeoutMs = 400L)

        assertTrue(job1.isCancelled)
        assertTrue(job2.isCancelled)
        job3.join()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(93L, engine.activeSceneId.value)
        assertEquals(0, engine.browserLayerManager.getStagedHolderCountForTest())
        assertEquals(0, engine.gifPlayerManager.getStagedHolderCountForTest())
        assertEquals(0, engine.videoPlayerManager.getStagedHolderCountForTest())

        // Warm up Robolectric's one-time WebView class/shadow initialization before timing scene switches
        try { android.webkit.WebView(context).destroy() } catch (_: Throwable) {}

        // Repeated alternating switches between Scene 1 and Scene 2 keep active holders bounded and release old ones
        repeat(4) { iter ->
            val targetId = if (iter % 2 == 0) 91L else 92L
            val targetSources = if (iter % 2 == 0) scene1Sources else scene2Sources
            val startMs = System.currentTimeMillis()
            engine.activateSceneAndAwait(
                sceneId = targetId,
                preloadedSources = targetSources,
                restartMediaFromStart = true,
                timeoutMs = 250L
            )
            val elapsedMs = System.currentTimeMillis() - startMs
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Scene switch exceeded staging budget: ${elapsedMs}ms", elapsedMs < 1500L)
            assertEquals(targetId, engine.activeSceneId.value)
            assertTrue(engine.browserLayerManager.getAliveHolderCount() <= BrowserLayerManager.MAX_BROWSER_LAYERS)
        }

        // Clean switch back to Scene 3 (no browser/video/gif) releases all autoRefresh=true browser holders
        engine.activateSceneAndAwait(93L, preloadedSources = scene3Sources, restartMediaFromStart = true, timeoutMs = 250L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, engine.browserLayerManager.getAliveHolderCount())
        assertEquals(0, engine.gifPlayerManager.getAliveHolderCount())
        assertEquals(0, engine.videoPlayerManager.getAliveHolderCount())
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)

        // MemoryWatchdog stores video/gif/browser holder counts in MemorySample
        val watchdog = MemoryWatchdog()
        val sample = watchdog.sampleAndEvaluate(
            encodedFps = 30,
            droppedFrames = 0,
            reconnectCount = 0,
            videoHolders = 1,
            gifHolders = 2,
            browserHolders = 1
        )
        assertEquals(1, sample.videoHolders)
        assertEquals(2, sample.gifHolders)
        assertEquals(1, sample.browserHolders)
        assertFalse(job3.isCancelled)

        mutableState.value = StreamState.IDLE
        delay(20)
    }

    @Test
    fun `commitStagedSources auto-plays promoted video from start regardless of restartFromStart and syncSources honors pendingRestartFromStart`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val compositor = StudioCanvasCompositor(context)
        val manager = VideoPlayerManager(context, compositor)

        var currentPlaybackState = Player.STATE_READY
        val seekCalls = mutableListOf<Long>()
        var playCalls = 0
        var playWhenReadyValue = false
        var isPlayingValue = false

        val fakeExoPlayer = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getPlaybackState" -> currentPlaybackState
                "seekTo" -> {
                    seekCalls.add((args?.firstOrNull() as? Long) ?: 0L)
                    null
                }
                "play" -> {
                    playCalls++
                    isPlayingValue = true
                    null
                }
                "pause" -> {
                    isPlayingValue = false
                    null
                }
                "setPlayWhenReady" -> {
                    playWhenReadyValue = (args?.firstOrNull() as? Boolean) ?: false
                    null
                }
                "getPlayWhenReady" -> playWhenReadyValue
                "isPlaying" -> isPlayingValue
                "getCurrentPosition" -> 0L
                "getTrackSelectionParameters" -> androidx.media3.common.TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as ExoPlayer

        @Suppress("UNCHECKED_CAST")
        val stagedField = manager::class.java.getDeclaredField("stagedHolders").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val stagedMap = stagedField.get(manager) as ConcurrentHashMap<Long, VideoPlayerManager.VideoHolder>

        @Suppress("UNCHECKED_CAST")
        val activeField = manager::class.java.getDeclaredField("activeHolders").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val activeMap = activeField.get(manager) as ConcurrentHashMap<Long, VideoPlayerManager.VideoHolder>

        val videoSource = SourceEntity(
            id = 7001L,
            sceneId = 2L,
            sourceType = SourceType.VIDEO,
            sourceName = "Scene 2 Clip",
            isVisible = true,
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            configJson = """{"videoUri":"/tmp/scene2_clip.mp4","loop":true,"muted":false,"volume":1.0,"isPlaying":true,"startPositionMs":1500}"""
        )

        // Case 1: Staged player already READY and paused -> commitStagedSources(restartFromStart = false) MUST seek to start & play
        val readyHolder = VideoPlayerManager.VideoHolder(
            sourceId = 7001L,
            videoUri = "/tmp/scene2_clip.mp4",
            player = fakeExoPlayer,
            layerMaxWidth = 1280,
            layerMaxHeight = 720,
            isLooping = true,
            isMuted = false,
            volume = 1.0f,
            isPlaying = true,
            isVisible = true,
            startPositionMs = 1500L,
            isStaged = true,
            isPlayerReady = true,
            lastAppliedEffectiveVol = 1.0f
        )
        stagedMap[7001L] = readyHolder

        manager.commitStagedSources(
            sources = listOf(videoSource),
            internalVolume = 1.0f,
            isInternalMuted = false,
            restartFromStart = false
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(readyHolder.isStaged)
        assertFalse(readyHolder.pendingRestartFromStart)
        assertEquals(listOf(1500L), seekCalls)
        assertEquals(1, playCalls)
        assertTrue(isPlayingValue)

        // Case 2: Staged player still BUFFERING -> commitStagedSources sets pendingRestartFromStart=true & playWhenReady=true,
        // and subsequent syncSources(restartFromStart = false) does NOT skip while pendingRestartFromStart is true.
        activeMap.clear()
        seekCalls.clear()
        playCalls = 0
        playWhenReadyValue = false
        isPlayingValue = false
        currentPlaybackState = Player.STATE_BUFFERING

        val bufferingHolder = VideoPlayerManager.VideoHolder(
            sourceId = 7001L,
            videoUri = "/tmp/scene2_clip.mp4",
            player = fakeExoPlayer,
            layerMaxWidth = 1280,
            layerMaxHeight = 720,
            isLooping = true,
            isMuted = false,
            volume = 1.0f,
            isPlaying = true,
            isVisible = true,
            startPositionMs = 1500L,
            isStaged = true,
            isPlayerReady = false,
            lastAppliedEffectiveVol = 1.0f
        )
        stagedMap[7001L] = bufferingHolder

        manager.commitStagedSources(
            sources = listOf(videoSource),
            internalVolume = 1.0f,
            isInternalMuted = false,
            restartFromStart = false
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(bufferingHolder.pendingRestartFromStart)
        assertTrue(playWhenReadyValue)
        assertTrue(seekCalls.isEmpty())

        // Player transitions to READY; syncSources with restartFromStart = false must still honor pendingRestartFromStart
        currentPlaybackState = Player.STATE_READY
        manager.syncSources(
            sources = listOf(videoSource),
            internalVolume = 1.0f,
            isInternalMuted = false,
            restartFromStart = false
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(bufferingHolder.pendingRestartFromStart)
        assertEquals(listOf(1500L), seekCalls)
        assertEquals(1, playCalls)
        assertTrue(isPlayingValue)

        activeMap.clear()
        manager.destroy()
    }

    @Test
    fun `switching Scene 1 image to Scene 2 video to Scene 1 to Scene 2 activates, releases, and restarts video even with restartMediaFromStart false`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = RtmpStreamEngine.getInstance(context)
        val stateField = engine.rtmpClient::class.java.getDeclaredField("_streamState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val mutableState = stateField.get(engine.rtmpClient) as MutableStateFlow<StreamState>
        mutableState.value = StreamState.LIVE

        val tmpVideo = File(context.cacheDir, "scene2_switch_test.mp4").apply {
            writeBytes(ByteArray(64))
        }
        try {
            val scene1Id = 801L
            val scene2Id = 802L

            val scene1ImageSources = listOf(
                SourceEntity(
                    id = 8101L,
                    sceneId = scene1Id,
                    sourceType = SourceType.IMAGE,
                    sourceName = "Scene 1 Banner",
                    configJson = """{"imageUri":""}"""
                )
            )
            val scene2VideoSources = listOf(
                SourceEntity(
                    id = 8201L,
                    sceneId = scene2Id,
                    sourceType = SourceType.VIDEO,
                    sourceName = "Scene 2 Video",
                    isVisible = true,
                    configJson = """{"videoUri":"${tmpVideo.absolutePath}","loop":true,"isPlaying":true}"""
                )
            )

            // Start on Scene 1 (image only)
            engine.activateSceneAndAwait(scene1Id, preloadedSources = scene1ImageSources, restartMediaFromStart = false, timeoutMs = 200L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(scene1Id, engine.activeSceneId.value)
            assertEquals(0, engine.videoPlayerManager.getAliveHolderCount())

            // Switch to Scene 2 (video) with restartMediaFromStart = false -> must force-treat as genuine scene switch & activate video
            engine.activateSceneAndAwait(scene2Id, preloadedSources = scene2VideoSources, restartMediaFromStart = false, timeoutMs = 200L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(scene2Id, engine.activeSceneId.value)
            assertEquals(1, engine.videoPlayerManager.getActiveHolderCountForTest())
            assertEquals(0, engine.videoPlayerManager.getStagedHolderCountForTest())

            // Switch back to Scene 1 -> old video holder must stop & release
            engine.activateSceneAndAwait(scene1Id, preloadedSources = scene1ImageSources, restartMediaFromStart = false, timeoutMs = 200L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(scene1Id, engine.activeSceneId.value)
            assertEquals(0, engine.videoPlayerManager.getAliveHolderCount())

            // Switch again to Scene 2 -> video holder created and active again
            engine.activateSceneAndAwait(scene2Id, preloadedSources = scene2VideoSources, restartMediaFromStart = false, timeoutMs = 200L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(scene2Id, engine.activeSceneId.value)
            assertEquals(1, engine.videoPlayerManager.getActiveHolderCountForTest())

            // Clean up
            engine.activateSceneAndAwait(scene1Id, preloadedSources = scene1ImageSources, restartMediaFromStart = true, timeoutMs = 200L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, engine.videoPlayerManager.getAliveHolderCount())
        } finally {
            mutableState.value = StreamState.IDLE
            tmpVideo.delete()
            delay(20)
        }
    }
}
