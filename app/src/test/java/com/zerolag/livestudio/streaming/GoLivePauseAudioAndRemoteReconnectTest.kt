package com.zerolag.livestudio.streaming

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.capture.GifPlayerManager
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.service.RemoteControlServer
import com.zerolag.livestudio.streaming.service.buildRemoteControlHtml
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GoLivePauseAudioAndRemoteReconnectTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        resetEngineSingleton()
    }

    @After
    fun tearDown() {
        RtmpStreamEngine.getExistingInstanceOrNull()?.let { engine ->
            engine.setGoLiveRequested(false)
            engine.setPaused(false)
            engine.setMicMuted(false)
            engine.setInternalMuted(false)
            engine.setMicVolume(0.9f)
            engine.setInternalVolume(0.8f)
            engine.rtmpClient.stopPublishing()
        }
        resetEngineSingleton()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun resetEngineSingleton() {
        val field = RtmpStreamEngine::class.java.getDeclaredField("INSTANCE")
        field.isAccessible = true
        field.set(null, null)
    }

    private fun fakeSession(
        server: RemoteControlServer,
        uri: String,
        method: NanoHTTPD.Method = NanoHTTPD.Method.GET,
        remoteIp: String = "192.168.1.50",
        headers: Map<String, String> = emptyMap(),
        jsonBody: String? = null
    ): NanoHTTPD.IHTTPSession {
        return object : NanoHTTPD.IHTTPSession {
            private val hdrs = HashMap(headers).apply { put("remote-addr", remoteIp) }
            private val prms = HashMap<String, String>()
            override fun execute() {}
            override fun getCookies(): NanoHTTPD.CookieHandler = server.CookieHandler(hdrs)
            override fun getHeaders(): MutableMap<String, String> = hdrs
            override fun getInputStream(): InputStream = ByteArrayInputStream((jsonBody ?: "").toByteArray())
            override fun getMethod(): NanoHTTPD.Method = method
            override fun getParms(): MutableMap<String, String> = prms
            override fun getParameters(): MutableMap<String, MutableList<String>> = mutableMapOf()
            override fun getQueryParameterString(): String = ""
            override fun getUri(): String = uri
            override fun parseBody(files: MutableMap<String, String>) {
                if (jsonBody != null) files["postData"] = jsonBody
            }
            override fun getRemoteIpAddress(): String = remoteIp
            override fun getRemoteHostName(): String = remoteIp
        }
    }

    private fun createMinimalAnimatedGifBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0x02, 0x00, 0x02, 0x00, 0x80.toByte(), 0x00, 0x00))
        out.write(byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x00, 0x00, 0xFF.toByte()))
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x04, 0x05, 0x00, 0x00, 0x00))
        out.write(byteArrayOf(0x2C, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00, 0x02, 0x00, 0x00))
        out.write(byteArrayOf(0x02, 0x02, 0x84.toByte(), 0x51, 0x00))
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x04, 0x05, 0x00, 0x00, 0x00))
        out.write(byteArrayOf(0x2C, 0x00, 0x00, 0x00, 0x00, 0x02, 0x00, 0x02, 0x00, 0x00))
        out.write(byteArrayOf(0x02, 0x02, 0x8C.toByte(), 0x51, 0x00))
        out.write(0x3B)
        return out.toByteArray()
    }

    @Test
    fun goLiveRequestedFlag_protectsActiveStartingSessionAndGifDesiredPlaying() {
        val engine = RtmpStreamEngine.getInstance(context)
        assertEquals(StreamState.IDLE, engine.rtmpClient.streamState.value)
        assertFalse(engine.isActiveOrStartingSession())

        engine.setGoLiveRequested(true)
        assertTrue(engine.isActiveOrStartingSession())

        engine.setGoLiveRequested(false)
        assertFalse(engine.isActiveOrStartingSession())

        val gifFile = File(context.cacheDir, "go_live_test.gif")
        gifFile.writeBytes(createMinimalAnimatedGifBytes())
        val compositor = StudioCanvasCompositor(context)
        val gifManager = GifPlayerManager(context, compositor)
        try {
            val playingSource = SourceEntity(
                id = 101L,
                sceneId = 1L,
                sourceType = SourceType.GIF,
                sourceName = "AutoPlay GIF",
                configJson = "{\"gifUri\":\"${gifFile.absolutePath}\",\"playing\":true}"
            )
            val userPausedSource = SourceEntity(
                id = 102L,
                sceneId = 1L,
                sourceType = SourceType.GIF,
                sourceName = "Paused GIF",
                configJson = "{\"gifUri\":\"${gifFile.absolutePath}\",\"playing\":false}"
            )
            gifManager.syncSources(listOf(playingSource, userPausedSource))
            assertTrue(gifManager.isPlaying(101L))
            assertFalse(gifManager.isPlaying(102L))

            gifManager.pauseAll()
            assertFalse(gifManager.isPlaying(101L))
            assertFalse(gifManager.isPlaying(102L))

            gifManager.resumeAll()
            assertTrue(gifManager.isPlaying(101L))
            assertFalse(gifManager.isPlaying(102L))
        } finally {
            gifManager.destroy()
            gifFile.delete()
        }
    }

    @Test
    fun audioMixerSettings_persistAcrossRestartAndSurviveStreamPause() = runBlocking {
        val prefs = StudioPreferences(context)
        val engine = RtmpStreamEngine.getInstance(context)

        engine.setMicVolume(0.35f)
        engine.setInternalVolume(0.62f)
        engine.setMicMuted(true)
        engine.setInternalMuted(false)

        assertEquals(0.35f, prefs.getMicVolumeSync(), 0.001f)
        assertEquals(0.62f, prefs.getInternalVolumeSync(), 0.001f)
        assertTrue(prefs.isMicMutedSync())
        assertFalse(prefs.isInternalMutedSync())

        // Stream pause must mute active audio WITHOUT overwriting persisted mute preferences
        engine.setPaused(true)
        assertTrue(engine.isMicMuted.value)
        assertTrue(engine.isInternalMuted.value)
        assertTrue(prefs.isMicMutedSync())
        assertFalse(prefs.isInternalMutedSync())

        engine.setPaused(false)
        assertTrue(engine.isMicMuted.value)
        assertFalse(engine.isInternalMuted.value)

        // Simulate app restart by resetting RtmpStreamEngine singleton and reading persisted state
        resetEngineSingleton()
        val restartedEngine = RtmpStreamEngine.getInstance(context)
        assertEquals(0.35f, restartedEngine.micVolume.value, 0.001f)
        assertEquals(0.62f, restartedEngine.internalVolume.value, 0.001f)
        assertTrue(restartedEngine.isMicMuted.value)
        assertFalse(restartedEngine.isInternalMuted.value)
        assertEquals(0.35f, prefs.micVolume.first(), 0.001f)
        assertEquals(0.62f, prefs.internalVolume.first(), 0.001f)
    }

    @Test
    fun pauseScreenHeartbeat_rendersFrameDeltaAtBottomWhilePreservingMainCanvasArea() {
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(320, 180)
        compositor.pauseScreenScaleMode = ScreenScaleModeFallback.CROP

        val frame1 = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val frame2 = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)

        compositor.drawSceneComposition(Canvas(frame1), emptyList(), isPaused = true)
        compositor.drawSceneComposition(Canvas(frame2), emptyList(), isPaused = true)

        assertNotEquals(Color.BLACK, frame1.getPixel(10, 10))

        var bottomDiffCount = 0
        for (x in 0 until 320 step 2) {
            for (y in 176 until 180) {
                if (frame1.getPixel(x, y) != frame2.getPixel(x, y)) {
                    bottomDiffCount++
                }
            }
        }
        assertTrue(
            "Expected consecutive pause frames to differ along bottom heartbeat bar to keep H.264 encoder active",
            bottomDiffCount > 0
        )

        frame1.recycle()
        frame2.recycle()
    }

    @Test
    fun remoteControlReconnect_requiresAuth_returns409WhenOffline_andTriggersReconnectWhenLive() {
        val engine = RtmpStreamEngine.getInstance(context)
        engine.rtmpClient.connectAttemptOverrideForTest = { _, _, _ -> false }

        val key = "ReconnectKey1234"
        val server = RemoteControlServer(
            context = context,
            port = 8080,
            expectedKeyProvider = { key },
            allowRemoteStopProvider = { false }
        )

        val html = buildRemoteControlHtml()
        assertTrue(html.contains("id=\"reconnectBtn\""))
        assertTrue(html.contains("/api/reconnect"))
        assertFalse(html.contains("https://"))

        val unauthResp = server.serve(
            fakeSession(server, "/api/reconnect", method = NanoHTTPD.Method.POST, jsonBody = "{}")
        )
        assertEquals(401, unauthResp.status.requestStatus)

        val offlineResp = server.serve(
            fakeSession(
                server,
                "/api/reconnect",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{}"
            )
        )
        assertEquals(409, offlineResp.status.requestStatus)

        engine.rtmpClient.markPublishedForTest()
        val liveResp = server.serve(
            fakeSession(
                server,
                "/api/reconnect",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{}"
            )
        )
        assertEquals(200, liveResp.status.requestStatus)
        val body = liveResp.data.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val json = JSONObject(body)
        assertTrue(json.getBoolean("ok"))
        assertTrue(json.getBoolean("reconnecting"))
        assertEquals(StreamState.RECONNECTING, engine.rtmpClient.streamState.value)
    }

    private object ScreenScaleModeFallback {
        val CROP = com.zerolag.livestudio.data.models.ScreenScaleMode.CROP
    }
}
