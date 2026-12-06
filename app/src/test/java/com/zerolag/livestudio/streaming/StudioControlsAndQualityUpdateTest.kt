package com.zerolag.livestudio.streaming

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.capture.GifPlayerManager
import com.zerolag.livestudio.data.database.AppDatabase
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamDestination
import com.zerolag.livestudio.data.models.StreamProfileEntity
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.data.repository.StudioRepository
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.service.FloatingControlManager
import com.zerolag.livestudio.streaming.service.LiveStreamService
import com.zerolag.livestudio.streaming.service.buildRemoteControlHtml
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.util.MediaStorageUtil
import com.zerolag.livestudio.util.formatBitrate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StudioControlsAndQualityUpdateTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        val engine = RtmpStreamEngine.getInstance(context)
        engine.setPaused(false)
        engine.setBrbActive(false)
        engine.setMicMuted(false)
        engine.setInternalMuted(false)
        engine.refreshPauseScreenMedia("", ScreenScaleMode.CROP)
        FloatingControlManager.getInstance(context).dismiss()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun collectAllViews(root: View): List<View> {
        val out = mutableListOf(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                out.addAll(collectAllViews(root.getChildAt(i)))
            }
        }
        return out
    }

    /** Builds a minimal valid 2-frame animated GIF89a 2x2 byte array for decoder tests. */
    private fun createMinimalAnimatedGifBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        // Header: GIF89a
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        // Logical Screen Descriptor: 2x2, GCT flag=1, 2 colors (bits=0)
        out.write(byteArrayOf(0x02, 0x00, 0x02, 0x00, 0x80.toByte(), 0x00, 0x00))
        // Global Color Table: Color 0 = RED, Color 1 = BLUE
        out.write(byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x00, 0x00, 0xFF.toByte()))
        // Netscape looping extension
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
        // Frame 1 (delay 50ms)
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x04, 0x05, 0x00, 0x00, 0x00))
        out.write(byteArrayOf(0x2C, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00, 0x02, 0x00, 0x00))
        out.write(byteArrayOf(0x02, 0x02, 0x84.toByte(), 0x51, 0x00))
        // Frame 2 (delay 50ms)
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x04, 0x05, 0x00, 0x00, 0x00))
        out.write(byteArrayOf(0x2C, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00, 0x02, 0x00, 0x00))
        out.write(byteArrayOf(0x02, 0x02, 0x8C.toByte(), 0x51, 0x00))
        // Trailer
        out.write(0x3B)
        return out.toByteArray()
    }

    @Test
    fun testFloatingPanelMuteMicOnlySceneListHideIconAndStopRenames() = runBlocking {
        val repo = StudioRepository(context)
        val existingScenes = repo.getAllScenesSync()
        val scene1Id = repo.saveScene(SceneEntity(name = "Gameplay Main", displayOrder = -10, isDefault = true))
        val scene2Id = repo.saveScene(SceneEntity(name = "Just Chatting", displayOrder = -9))

        val engine = RtmpStreamEngine.getInstance(context)
        engine.setMicMuted(false)
        engine.setInternalMuted(false)
        engine.setPaused(false)
        engine.setActiveSources(emptyList(), restartMediaFromStart = false, activeSceneId = scene1Id)

        val fcm = FloatingControlManager.getInstance(context)
        fcm.openPanelForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Allow async scene loading coroutine to finish
        val deadline = System.currentTimeMillis() + 2000L
        var views = collectAllViews(fcm.getPanelViewForTest()!!)
        while (System.currentTimeMillis() < deadline && views.filterIsInstance<Button>().none { it.text.contains("Gameplay Main") }) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
            views = collectAllViews(fcm.getPanelViewForTest()!!)
        }

        val buttons = views.filterIsInstance<Button>()
        val muteBtn = buttons.firstOrNull { it.text == "Mic" || it.text == "Mic off" }
        assertNotNull("Expected Mic button", muteBtn)
        assertEquals("Mic", muteBtn!!.text.toString())

        // Tapping Mic mutes ONLY mic, leaving internal audio unmuted
        muteBtn.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.isMicMuted.value)
        assertFalse(engine.isInternalMuted.value)
        assertEquals("Mic off", muteBtn.text.toString())

        // External sync check: unmuting via engine updates button text
        engine.setMicMuted(false)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(30)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Mic", muteBtn.text.toString())

        // Tapping Pause mutes BOTH mic and internal; Resume restores pre-pause mute states
        engine.setInternalMuted(false)
        engine.setMicMuted(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val pauseBtn = buttons.first { it.text == "Pause" || it.text == "Resume" }
        assertEquals("Pause", pauseBtn.text.toString())
        pauseBtn.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(engine.isPaused.value)
        assertTrue(engine.isMicMuted.value)
        assertTrue(engine.isInternalMuted.value)
        assertEquals("Resume", pauseBtn.text.toString())

        // Resume restores pre-pause: micMuted=true, internalMuted=false
        pauseBtn.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse(engine.isPaused.value)
        assertTrue(engine.isMicMuted.value)
        assertFalse(engine.isInternalMuted.value)

        // Rename verification: "Hide icon" and "Stop"
        assertTrue(buttons.any { it.text == "Hide icon" })
        assertFalse(buttons.any { it.text.contains("Use Notification Controls") })
        val stopBtn = buttons.firstOrNull { it.text == "Stop" }
        assertNotNull("Expected Stop button", stopBtn)
        assertFalse(buttons.any { it.text.contains("Stop Live Stream") })

        // In-panel scrollable vertical Scene selector (no Spinner, Dialog, or PopupWindow)
        // Scene button displays ONLY active scene name with END ellipsis
        val sceneToggleBtn = buttons.first { it.text.toString() == "Gameplay Main" }
        assertEquals(android.text.TextUtils.TruncateAt.END, sceneToggleBtn.ellipsize)
        val scrollViews = views.filterIsInstance<ScrollView>()
        assertEquals(1, scrollViews.size)
        val sceneScrollView = scrollViews.first()
        assertEquals(View.GONE, sceneScrollView.visibility)

        sceneToggleBtn.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, sceneScrollView.visibility)

        val sceneItemBtns = collectAllViews(sceneScrollView).filterIsInstance<Button>()
        assertTrue(sceneItemBtns.any { it.text.toString() == "Gameplay Main" })
        val scene2Btn = sceneItemBtns.first { it.text.toString() == "Just Chatting" }
        scene2Btn.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val switchDeadline = System.currentTimeMillis() + 2000L
        while (engine.activeSceneId.value != scene2Id && System.currentTimeMillis() < switchDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals(scene2Id, engine.activeSceneId.value)
        assertEquals(View.GONE, sceneScrollView.visibility)
        assertEquals("Just Chatting", sceneToggleBtn.text.toString())

        // Stop inline confirmation uses compact "Stop stream?" + "Yes" / "No" and doesn't duplicate
        stopBtn!!.performClick()
        stopBtn.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val postStopViews = collectAllViews(fcm.getPanelViewForTest()!!)
        val confirmPrompts = postStopViews.filterIsInstance<TextView>().filter { it.text.toString() == "Stop stream?" }
        assertEquals(1, confirmPrompts.size)
        assertTrue(postStopViews.filterIsInstance<Button>().any { it.text.toString() == "Yes" })
        val noBtn = postStopViews.filterIsInstance<Button>().first { it.text.toString() == "No" }
        noBtn.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(collectAllViews(fcm.getPanelViewForTest()!!).filterIsInstance<TextView>().none { it.text.toString() == "Stop stream?" })

        // Compact panel width verification (~172dp <= 180dp)
        assertTrue(FloatingControlManager.PANEL_WIDTH_DP <= 180)

        // Cleanup created scenes
        for (s in repo.getAllScenesSync()) {
            if (existingScenes.none { it.id == s.id }) {
                repo.deleteScene(s)
            }
        }
    }

    @Test
    fun testPauseScreenDefaultImageCustomGifAndPauseAllIndependence() = runBlocking {
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(320, 180)
        compositor.pauseScreenScaleMode = ScreenScaleMode.CROP

        // 1. Default Pause Screen renders non-black dark gradient + Be right back (no old STREAM PAUSED text)
        val defaultOut = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(defaultOut), emptyList(), isPaused = true)
        assertNotEquals(Color.BLACK, defaultOut.getPixel(10, 10))
        defaultOut.recycle()

        // 2. Custom static image renders with CROP default and FIT option
        val greenImg = Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        compositor.updatePauseScreenBitmap(greenImg)
        val cropOut = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        compositor.pauseScreenScaleMode = ScreenScaleMode.CROP
        compositor.drawSceneComposition(Canvas(cropOut), emptyList(), isPaused = true)
        assertEquals(Color.GREEN, cropOut.getPixel(5, 90)) // Edge filled due to CROP
        cropOut.recycle()

        val fitOut = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        compositor.pauseScreenScaleMode = ScreenScaleMode.FIT
        compositor.drawSceneComposition(Canvas(fitOut), emptyList(), isPaused = true)
        assertEquals(Color.GREEN, fitOut.getPixel(160, 90)) // Center has image
        assertEquals(Color.parseColor("#090B12"), fitOut.getPixel(5, 90)) // Letterboxed edge under FIT
        fitOut.recycle()
        greenImg.recycle()

        // 3. Animated GIF Pause Screen stays playing even when GifPlayerManager.pauseAll() stops scene GIFs
        val mediaDir = File(context.filesDir, "media").apply { mkdirs() }
        val pauseGifFile = File(mediaDir, "test_pause_screen.gif")
        pauseGifFile.writeBytes(createMinimalAnimatedGifBytes())
        assertTrue(MediaStorageUtil.isGifMedia(pauseGifFile.absolutePath))

        val gifManager = GifPlayerManager(context, compositor)
        try {
            val sceneGifSource = SourceEntity(
                id = 700L,
                sceneId = 1L,
                sourceType = SourceType.GIF,
                sourceName = "Scene GIF",
                configJson = "{\"gifUri\":\"${pauseGifFile.absolutePath}\",\"playing\":true}"
            )
            gifManager.syncSources(listOf(sceneGifSource))
            gifManager.configurePauseScreenMedia(pauseGifFile.absolutePath)

            val deadline = System.currentTimeMillis() + 2000L
            while (!gifManager.isPauseScreenGifPlaying() && System.currentTimeMillis() < deadline) {
                Thread.sleep(25)
            }
            assertTrue(gifManager.isPauseScreenGifPlaying())

            // pauseAll() stops scene GIF layers, but MUST NOT stop pause screen GIF
            gifManager.pauseAll()
            assertFalse(gifManager.isPlaying(700L))
            assertTrue(gifManager.isPauseScreenGifPlaying())

            // Reset to default clears pause screen GIF and bitmap
            gifManager.configurePauseScreenMedia("")
            assertFalse(gifManager.isPauseScreenGifPlaying())
            assertFalse(compositor.hasCustomPauseScreenBitmap())
        } finally {
            gifManager.destroy()
            pauseGifFile.delete()
        }
    }

    @Test
    fun testBitrateFormatting480pDimensions20MbpsAndOrientationNormalizationWithoutMigration() = runBlocking {
        // B) formatBitrate & 20000 kbps
        assertEquals("800 Kbps", formatBitrate(800))
        assertEquals("1.0 Mbps", formatBitrate(1000))
        assertEquals("1.5 Mbps", formatBitrate(1500))
        assertEquals("4.5 Mbps", formatBitrate(4500))
        assertEquals("20.0 Mbps", formatBitrate(20000))

        // C) 480p dimensions
        assertEquals(854 to 480, RtmpStreamEngine.computeStandardDimensions("480p", "LANDSCAPE"))

        // D) Old PORTRAIT/AUTO profiles normalize to LANDSCAPE without Room migration
        val db = AppDatabase.getInstance(context)
        val dao = db.streamProfileDao()
        val insertedId = dao.insertProfile(
            StreamProfileEntity(
                profileName = "Legacy Portrait Profile",
                destination = StreamDestination.CUSTOM_RTMP,
                rtmpUrl = "rtmp://a.rtmp.youtube.com/live2",
                streamKey = "",
                resolution = "480p",
                streamOrientation = "PORTRAIT",
                fps = 30,
                videoBitrateKbps = 20000,
                isSelected = true
            )
        )
        val repo = StudioRepository(context)
        repo.setSelectedProfile(insertedId)
        val selectedFromFlow = repo.selectedProfile.first()
        assertNotNull(selectedFromFlow)
        assertEquals("LANDSCAPE", selectedFromFlow!!.streamOrientation)
        assertEquals(20000, selectedFromFlow.videoBitrateKbps)
        assertEquals("480p", selectedFromFlow.resolution)

        val engine = RtmpStreamEngine.getInstance(context)
        engine.updateCanvasSizeFromProfile(
            StreamProfileEntity(
                id = insertedId,
                profileName = "Old Auto Profile",
                destination = StreamDestination.CUSTOM_RTMP,
                rtmpUrl = "rtmp://a.rtmp.youtube.com/live2",
                streamKey = "",
                resolution = "480p",
                streamOrientation = "AUTO",
                fps = 30,
                videoBitrateKbps = 20000,
                isSelected = true
            )
        )
        assertEquals(854 to 480, engine.canvasDimensions.value)
        assertEquals("LANDSCAPE", engine.currentProfile.value?.streamOrientation)

        // A.5) Renames in LiveStreamService notification and RemoteControlHtml
        assertFalse(buildRemoteControlHtml().contains(">Stop Stream<"))
        assertTrue(buildRemoteControlHtml().contains(">Stop<"))

        val controller = Robolectric.buildService(LiveStreamService::class.java)
        val service = controller.create().get()
        val notification = service.buildNotification("LIVE")
        assertTrue(notification.actions.any { it.title.toString() == "Stop" })
        controller.destroy()

        // Clean up inserted profile
        repo.deleteProfile(selectedFromFlow)
    }
}
