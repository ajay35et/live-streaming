package com.zerolag.livestudio.streaming.service

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamDiagnostics
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.data.repository.StudioRepository
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.ui.components.generateRemoteQrBitmap
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteControlServerTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        RemoteControlServer.lanIpResolverOverrideForTest = null
        RemoteControlServer.stop(context)
    }

    @After
    fun tearDown() {
        RemoteControlServer.lanIpResolverOverrideForTest = null
        RemoteControlServer.stop(context)
    }

    private fun readResponseBody(resp: NanoHTTPD.Response): String {
        return resp.data.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun fakeSession(
        server: RemoteControlServer,
        uri: String,
        method: NanoHTTPD.Method = NanoHTTPD.Method.GET,
        remoteIp: String = "192.168.1.50",
        queryParams: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        jsonBody: String? = null
    ): NanoHTTPD.IHTTPSession {
        return object : NanoHTTPD.IHTTPSession {
            private val hdrs = HashMap(headers).apply {
                put("remote-addr", remoteIp)
            }
            private val prms = HashMap(queryParams)

            override fun execute() {}
            override fun getCookies(): NanoHTTPD.CookieHandler = server.CookieHandler(hdrs)
            override fun getHeaders(): MutableMap<String, String> = hdrs
            override fun getInputStream(): InputStream = ByteArrayInputStream((jsonBody ?: "").toByteArray())
            override fun getMethod(): NanoHTTPD.Method = method
            override fun getParms(): MutableMap<String, String> = prms
            override fun getParameters(): MutableMap<String, MutableList<String>> =
                prms.mapValues { mutableListOf(it.value) }.toMutableMap()
            override fun getQueryParameterString(): String =
                prms.entries.joinToString("&") { "${it.key}=${it.value}" }
            override fun getUri(): String = uri
            override fun parseBody(files: MutableMap<String, String>) {
                if (jsonBody != null) {
                    files["postData"] = jsonBody
                }
            }
            override fun getRemoteIpAddress(): String = remoteIp
            override fun getRemoteHostName(): String = remoteIp
        }
    }

    @Test
    fun testLanIpAllowlistAndNormalization() {
        assertTrue(RemoteControlServer.isAllowedLanClientIp("127.0.0.1"))
        assertTrue(RemoteControlServer.isAllowedLanClientIp("::1"))
        assertTrue(RemoteControlServer.isAllowedLanClientIp("10.0.0.42"))
        assertTrue(RemoteControlServer.isAllowedLanClientIp("172.16.0.1"))
        assertTrue(RemoteControlServer.isAllowedLanClientIp("172.31.255.254"))
        assertTrue(RemoteControlServer.isAllowedLanClientIp("192.168.43.15"))
        assertTrue(RemoteControlServer.isAllowedLanClientIp("::ffff:192.168.1.10"))

        assertFalse(RemoteControlServer.isAllowedLanClientIp("8.8.8.8"))
        assertFalse(RemoteControlServer.isAllowedLanClientIp("172.15.255.254"))
        assertFalse(RemoteControlServer.isAllowedLanClientIp("172.32.0.1"))
        assertFalse(RemoteControlServer.isAllowedLanClientIp("100.64.0.1"))
        assertFalse(RemoteControlServer.isAllowedLanClientIp(""))
        assertFalse(RemoteControlServer.isAllowedLanClientIp(null))
    }

    @Test
    fun testKeySecurityRotationAndFiveFailureSixtySecondLockout() {
        var activeKey = RemoteControlServer.generateSecureKey()
        assertEquals(16, activeKey.length)
        var fakeNow = 1_000_000L

        val server = RemoteControlServer(
            context = context,
            port = 8080,
            expectedKeyProvider = { activeKey },
            allowRemoteStopProvider = { false },
            clockMs = { fakeNow }
        )

        // Non-LAN IP rejected with 403
        val publicResp = server.serve(
            fakeSession(server, "/api/state", remoteIp = "8.8.8.8", queryParams = mapOf("key" to activeKey))
        )
        assertEquals(403, publicResp.status.requestStatus)

        // Missing key -> 401
        val missingKeyResp = server.serve(fakeSession(server, "/"))
        assertEquals(401, missingKeyResp.status.requestStatus)

        // Valid key via query param -> 200 HTML
        val htmlResp = server.serve(
            fakeSession(server, "/", queryParams = mapOf("key" to activeKey))
        )
        assertEquals(200, htmlResp.status.requestStatus)
        val html = readResponseBody(htmlResp)
        assertTrue(html.contains("/api/state"))
        assertTrue(html.contains("Connection lost"))
        assertTrue(html.contains("X-Key"))
        assertFalse(html.contains("https://"))

        // Valid key via X-Key header -> 200 JSON
        val stateResp = server.serve(
            fakeSession(server, "/api/state", headers = mapOf("x-key" to activeKey))
        )
        assertEquals(200, stateResp.status.requestStatus)

        // Key rotation invalidates old key immediately
        val oldKey = activeKey
        activeKey = RemoteControlServer.generateSecureKey()
        assertNotEquals(oldKey, activeKey)
        assertEquals(
            401,
            server.serve(fakeSession(server, "/api/state", headers = mapOf("x-key" to oldKey))).status.requestStatus
        )
        assertEquals(
            200,
            server.serve(fakeSession(server, "/api/state", headers = mapOf("x-key" to activeKey))).status.requestStatus
        )

        // 5 failed attempts from attacker IP trigger 60s block
        val attackerIp = "192.168.1.99"
        repeat(5) {
            val r = server.serve(
                fakeSession(server, "/api/state", remoteIp = attackerIp, headers = mapOf("x-key" to "wrong"))
            )
            assertEquals(401, r.status.requestStatus)
        }

        // 6th attempt even with valid key must be blocked with 429 during 60s window
        fakeNow += 30_000L
        val blockedResp = server.serve(
            fakeSession(server, "/api/state", remoteIp = attackerIp, headers = mapOf("x-key" to activeKey))
        )
        assertEquals(429, blockedResp.status.requestStatus)

        // Another LAN IP is not blocked
        val otherIpResp = server.serve(
            fakeSession(server, "/api/state", remoteIp = "192.168.1.77", headers = mapOf("x-key" to activeKey))
        )
        assertEquals(200, otherIpResp.status.requestStatus)

        // After 60s expires, attacker IP with valid key is allowed again
        fakeNow += 31_000L
        val unblockedResp = server.serve(
            fakeSession(server, "/api/state", remoteIp = attackerIp, headers = mapOf("x-key" to activeKey))
        )
        assertEquals(200, unblockedResp.status.requestStatus)
    }

    @Test
    fun testApiEndpointsMutateEngineStateAndRespectAllowRemoteStop() = runBlocking {
        val repo = StudioRepository(context)
        val scene1Id = repo.saveScene(SceneEntity(name = "Main Remote", displayOrder = -2, isDefault = true))
        val scene2Id = repo.saveScene(SceneEntity(name = "BRB Remote", displayOrder = -1, isDefault = false))
        repo.saveSource(
            SourceEntity(
                sceneId = scene2Id,
                sourceType = SourceType.TEXT,
                sourceName = "BRB Text",
                configJson = "{\"text\":\"BRB\"}"
            )
        )

        val engine = RtmpStreamEngine.getInstance(context)
        val stateField = engine.rtmpClient::class.java.getDeclaredField("_streamState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val mutableState = stateField.get(engine.rtmpClient) as MutableStateFlow<StreamState>
        mutableState.value = StreamState.LIVE
        engine.setMicMuted(false)
        engine.setPaused(false)
        engine.setMicVolume(0.9f)
        engine.setInternalVolume(0.8f)
        engine.setActiveSources(emptyList(), restartMediaFromStart = true, activeSceneId = scene1Id)

        val key = "TestKey123456789"
        var allowRemoteStop = false
        var stopCallCount = 0

        val server = RemoteControlServer(
            context = context,
            port = 8080,
            expectedKeyProvider = { key },
            allowRemoteStopProvider = { allowRemoteStop },
            stopStreamInvoker = { stopCallCount++ }
        )

        // GET /api/state
        val initStateJson = JSONObject(
            readResponseBody(server.serve(fakeSession(server, "/api/state", headers = mapOf("x-key" to key))))
        )
        assertTrue(initStateJson.getBoolean("live"))
        assertFalse(initStateJson.getBoolean("paused"))
        assertFalse(initStateJson.getBoolean("micMuted"))
        assertEquals(90, initStateJson.getInt("micVolume"))
        assertEquals(80, initStateJson.getInt("gameVolume"))
        assertEquals(scene1Id, initStateJson.getLong("activeSceneId"))
        assertFalse(initStateJson.getBoolean("allowRemoteStop"))
        assertTrue(initStateJson.getJSONArray("scenes").length() >= 2)

        // POST /api/scene switches active scene cleanly without disconnecting stream
        val sceneResp = server.serve(
            fakeSession(
                server = server,
                uri = "/api/scene",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{\"id\":$scene2Id}"
            )
        )
        assertEquals(200, sceneResp.status.requestStatus)
        assertEquals(scene2Id, engine.activeSceneId.value)
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)

        // POST /api/mic
        val micResp = server.serve(
            fakeSession(
                server = server,
                uri = "/api/mic",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{\"muted\":true}"
            )
        )
        assertEquals(200, micResp.status.requestStatus)
        assertTrue(engine.isMicMuted.value)

        // POST /api/mic-volume
        val micVolResp = server.serve(
            fakeSession(
                server = server,
                uri = "/api/mic-volume",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{\"value\":45}"
            )
        )
        assertEquals(200, micVolResp.status.requestStatus)
        assertEquals(0.45f, engine.micVolume.value, 0.01f)

        // POST /api/game-volume
        val gameVolResp = server.serve(
            fakeSession(
                server = server,
                uri = "/api/game-volume",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{\"value\":30}"
            )
        )
        assertEquals(200, gameVolResp.status.requestStatus)
        assertEquals(0.30f, engine.internalVolume.value, 0.01f)

        // POST /api/pause
        val pauseResp = server.serve(
            fakeSession(
                server = server,
                uri = "/api/pause",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{\"paused\":true}"
            )
        )
        assertEquals(200, pauseResp.status.requestStatus)
        assertTrue(engine.isPaused.value)

        // POST /api/stop denied when allowRemoteStop == false
        val deniedStopResp = server.serve(
            fakeSession(
                server = server,
                uri = "/api/stop",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{}"
            )
        )
        assertEquals(403, deniedStopResp.status.requestStatus)
        assertEquals(0, stopCallCount)

        // POST /api/stop allowed when allowRemoteStop == true
        allowRemoteStop = true
        val allowedStopResp = server.serve(
            fakeSession(
                server = server,
                uri = "/api/stop",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{}"
            )
        )
        assertEquals(200, allowedStopResp.status.requestStatus)
        assertEquals(1, stopCallCount)

        // Malformed JSON returns 500 JSON {error:...} instead of crashing
        val errorResp = server.serve(
            fakeSession(
                server = server,
                uri = "/api/mic",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{broken-json"
            )
        )
        assertEquals(500, errorResp.status.requestStatus)
        assertTrue(JSONObject(readResponseBody(errorResp)).has("error"))

        engine.setPaused(false)
        mutableState.value = StreamState.IDLE
    }

    @Test
    fun testRealSocketFallbackPortAndCleanStopPlusQrAndDualPrefs() = runBlocking {
        // 1. Real NanoHTTPD socket binding fallback: block the first free port in 8080..8090
        //    and verify fallback binds the next free port in range (works even if 8080 is occupied by host).
        var blockerSocket: ServerSocket? = null
        var blockedPort = -1
        for (p in RemoteControlServer.PORT_START..RemoteControlServer.PORT_END) {
            try {
                blockerSocket = ServerSocket(p, 1, InetAddress.getByName("0.0.0.0"))
                blockedPort = p
                break
            } catch (_: Exception) {
                // Already in use on host; try next port in range
            }
        }
        assertTrue("Expected at least one free port in 8080..8090", blockedPort in RemoteControlServer.PORT_START..RemoteControlServer.PORT_END)

        var chosenPort = -1
        var server: RemoteControlServer? = null
        try {
            val testKey = "SocketKey9876543"
            for (p in RemoteControlServer.PORT_START..RemoteControlServer.PORT_END) {
                val candidate = RemoteControlServer(
                    context = context,
                    port = p,
                    expectedKeyProvider = { testKey },
                    allowRemoteStopProvider = { false }
                )
                try {
                    candidate.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                    server = candidate
                    chosenPort = p
                    break
                } catch (_: Exception) {
                    runCatching { candidate.stop() }
                }
            }
            assertTrue(chosenPort in (blockedPort + 1)..RemoteControlServer.PORT_END)
            assertNotNull(server)
            assertTrue(server!!.isAlive)

            // Execute real HTTP GET /api/state over 127.0.0.1 (valid key + wrong key)
            val executor = Executors.newSingleThreadExecutor()
            val future = executor.submit<Triple<Int, String, Int>> {
                val goodConn = (URL("http://127.0.0.1:$chosenPort/api/state?key=$testKey").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2000
                    readTimeout = 2000
                }
                val goodCode = goodConn.responseCode
                val goodBody = goodConn.inputStream.bufferedReader().readText()
                goodConn.disconnect()

                val badConn = (URL("http://127.0.0.1:$chosenPort/api/state?key=wrong").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2000
                    readTimeout = 2000
                }
                val badCode = badConn.responseCode
                badConn.disconnect()

                Triple(goodCode, goodBody, badCode)
            }
            while (!future.isDone) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            val (statusCode, body, badStatusCode) = future.get()
            executor.shutdown()
            assertEquals(200, statusCode)
            assertTrue(JSONObject(body).has("scenes"))
            assertEquals(401, badStatusCode)

            // Stop releases socket cleanly so chosenPort can be rebound immediately
            server.stop()
            assertFalse(server.isAlive)
            ServerSocket(chosenPort, 1, InetAddress.getByName("0.0.0.0")).use { rebound ->
                assertTrue(rebound.isBound)
            }
        } finally {
            runCatching { server?.stop() }
            runCatching { blockerSocket?.close() }
        }

        // 2. Dual preferences (DataStore + SharedPreferences) & no-LAN-IP server guard
        val prefs = StudioPreferences(context)
        RemoteControlServer.setRemoteEnabled(context, true)
        assertTrue(prefs.isRemoteLiveViewEnabledSync())
        assertTrue(prefs.remoteLiveViewEnabled.first())
        assertEquals(16, prefs.getRemoteLiveViewKeySync().length)
        // Default Robolectric environment has no private LAN IP -> server stays stopped with noLanIpError
        if (RemoteControlServer.resolveLanIpv4Address(context) == null) {
            assertFalse(RemoteControlServer.serverState.value.isRunning)
            assertTrue(RemoteControlServer.serverState.value.noLanIpError)
        }

        RemoteControlServer.setAllowRemoteStop(context, true)
        assertTrue(prefs.isRemoteStopAllowedSync())
        assertTrue(prefs.remoteStopAllowed.first())

        RemoteControlServer.setRemoteEnabled(context, false)
        assertFalse(prefs.isRemoteLiveViewEnabledSync())
        assertFalse(RemoteControlServer.serverState.value.isRunning)

        // 3. ZXing QR bitmap generation produces crisp square bitmap
        val qr = generateRemoteQrBitmap("http://192.168.1.25:8080/?key=AbCdEfGh12345678", 240)
        assertNotNull(qr)
        assertEquals(240, qr!!.width)
        assertEquals(240, qr.height)
    }

    @Test
    fun testApiInfoEndpointCachingHealthPrivacyAndHtmlMenu() {
        val engine = RtmpStreamEngine.getInstance(context)
        val rtmp = engine.rtmpClient

        val stateField = rtmp::class.java.getDeclaredField("_streamState").apply { isAccessible = true }
        val bitrateField = rtmp::class.java.getDeclaredField("_bitrateKbps").apply { isAccessible = true }
        val fpsField = rtmp::class.java.getDeclaredField("_fps").apply { isAccessible = true }
        val durationField = rtmp::class.java.getDeclaredField("_durationSeconds").apply { isAccessible = true }
        val dropsField = rtmp::class.java.getDeclaredField("_droppedFrames").apply { isAccessible = true }
        val diagField = rtmp::class.java.getDeclaredField("_diagnostics").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val mutableState = stateField.get(rtmp) as MutableStateFlow<StreamState>
        @Suppress("UNCHECKED_CAST")
        val mutableBitrate = bitrateField.get(rtmp) as MutableStateFlow<Int>
        @Suppress("UNCHECKED_CAST")
        val mutableFps = fpsField.get(rtmp) as MutableStateFlow<Int>
        @Suppress("UNCHECKED_CAST")
        val mutableDuration = durationField.get(rtmp) as MutableStateFlow<Long>
        @Suppress("UNCHECKED_CAST")
        val mutableDrops = dropsField.get(rtmp) as MutableStateFlow<Int>
        @Suppress("UNCHECKED_CAST")
        val mutableDiag = diagField.get(rtmp) as MutableStateFlow<StreamDiagnostics>

        mutableState.value = StreamState.LIVE
        rtmp.setTargetBitrateKbps(4500, 128)
        mutableBitrate.value = 4200
        mutableFps.value = 29
        mutableDuration.value = 3725L
        mutableDrops.value = 12
        mutableDiag.value = StreamDiagnostics(
            capturedFps = 30,
            encodedFps = 29,
            encodedFrames = 3000L,
            frameDropsCount = 12,
            reconnectCount = 1,
            lastDisconnectReason = "Socket timeout",
            totalDowntimeMs = 4200L
        )
        engine.setMicVolume(0.9f)
        engine.setInternalVolume(0.8f)

        val key = "InfoTestKey12345"
        var fakeNow = 5_000_000L
        val server = RemoteControlServer(
            context = context,
            port = 8081,
            expectedKeyProvider = { key },
            allowRemoteStopProvider = { false },
            clockMs = { fakeNow }
        )

        // Auth & LAN IP checks on /api/info
        assertEquals(
            403,
            server.serve(fakeSession(server, "/api/info", remoteIp = "8.8.4.4", headers = mapOf("x-key" to key))).status.requestStatus
        )
        assertEquals(
            401,
            server.serve(fakeSession(server, "/api/info", headers = mapOf("x-key" to "bad"))).status.requestStatus
        )

        val infoResp = server.serve(fakeSession(server, "/api/info", headers = mapOf("x-key" to key)))
        assertEquals(200, infoResp.status.requestStatus)
        assertEquals("no-store", infoResp.getHeader("cache-control"))

        val bodyStr = readResponseBody(infoResp)
        // Strict privacy: never expose keys, RTMP URLs, IPs, SSIDs, or device IDs
        assertFalse(bodyStr.contains(key))
        assertFalse(bodyStr.contains("rtmp://"))
        assertFalse(bodyStr.contains("rtmps://"))
        assertFalse(bodyStr.contains("streamKey"))
        assertFalse(bodyStr.contains("rtmpUrl"))
        assertFalse(bodyStr.contains("deviceId"))
        assertFalse(bodyStr.contains("192.168."))

        val json = JSONObject(bodyStr)
        assertTrue(json.getBoolean("live"))
        assertEquals("LIVE", json.getString("state"))
        assertEquals(3725L, json.getLong("uptimeSec"))

        val fpsObj = json.getJSONObject("fps")
        assertEquals(29, fpsObj.getInt("encoded"))
        assertEquals(30, fpsObj.getInt("target"))
        assertEquals(30, fpsObj.getInt("captured"))

        val framesObj = json.getJSONObject("frames")
        assertEquals(12, framesObj.getInt("dropped"))
        assertEquals(0.4, framesObj.getDouble("droppedPercent"), 0.05)

        val brObj = json.getJSONObject("bitrate")
        assertEquals(4200, brObj.getInt("currentKbps"))
        assertEquals(4500, brObj.getInt("targetKbps"))

        val healthObj = json.getJSONObject("health")
        assertEquals("excellent", healthObj.getString("level"))
        assertTrue(healthObj.getJSONArray("reasons").length() >= 1)

        val netObj = json.getJSONObject("network")
        assertTrue(netObj.has("transport"))
        assertTrue(netObj.has("sendQueueMs"))

        val batObj = json.getJSONObject("battery")
        assertTrue(batObj.has("percent"))
        assertTrue(batObj.has("charging"))
        assertTrue(batObj.has("temperatureC"))

        val thermalObj = json.getJSONObject("thermal")
        assertTrue(thermalObj.has("status"))

        val recObj = json.getJSONObject("reconnects")
        assertEquals(1, recObj.getInt("count"))
        assertEquals("Socket timeout", recObj.getString("lastReason"))
        assertEquals(4L, recObj.getLong("downtimeSec"))

        val memObj = json.getJSONObject("memory")
        assertTrue(memObj.getLong("appMb") >= 0L)
        assertTrue(memObj.has("deviceFreePercent"))

        val audioObj = json.getJSONObject("audio")
        assertTrue(audioObj.getDouble("micLevel") in 0.0..1.0)
        assertTrue(audioObj.getDouble("gameLevel") in 0.0..1.0)

        // 1s cache TTL: mutating bitrate within 500ms still serves cached 4200 kbps
        mutableBitrate.value = 2100
        fakeNow += 500L
        val cachedJson = JSONObject(
            readResponseBody(server.serve(fakeSession(server, "/api/info", headers = mapOf("x-key" to key))))
        )
        assertEquals(4200, cachedJson.getJSONObject("bitrate").getInt("currentKbps"))

        // After advancing past 1000ms TTL, fresh metrics appear
        fakeNow += 600L
        val refreshedJson = JSONObject(
            readResponseBody(server.serve(fakeSession(server, "/api/info", headers = mapOf("x-key" to key))))
        )
        assertEquals(2100, refreshedJson.getJSONObject("bitrate").getInt("currentKbps"))
        assertEquals("fair", refreshedJson.getJSONObject("health").getString("level"))

        // Health evaluation unit rule matrix
        assertEquals(
            "poor",
            RemoteControlServer.evaluateStreamHealth(
                streamState = StreamState.RECONNECTING,
                isReconnecting = true,
                encodedFps = 30,
                targetFps = 30,
                droppedPercent = 0.0,
                currentBitrateKbps = 4500,
                targetBitrateKbps = 4500
            ).level
        )
        val stalledHealth = RemoteControlServer.evaluateStreamHealth(
            streamState = StreamState.STALLED,
            isReconnecting = false,
            encodedFps = 30,
            targetFps = 30,
            droppedPercent = 0.0,
            currentBitrateKbps = 4500,
            targetBitrateKbps = 4500
        )
        assertEquals("poor", stalledHealth.level)
        assertTrue(stalledHealth.reasons.any { it.contains("stalled", ignoreCase = true) })
        assertEquals(
            "poor",
            RemoteControlServer.evaluateStreamHealth(
                streamState = StreamState.LIVE,
                isReconnecting = false,
                encodedFps = 15,
                targetFps = 30,
                droppedPercent = 0.0,
                currentBitrateKbps = 4500,
                targetBitrateKbps = 4500
            ).level
        )
        assertEquals(
            "poor",
            RemoteControlServer.evaluateStreamHealth(
                streamState = StreamState.LIVE,
                isReconnecting = false,
                encodedFps = 30,
                targetFps = 30,
                droppedPercent = 5.5,
                currentBitrateKbps = 4500,
                targetBitrateKbps = 4500
            ).level
        )
        assertEquals(
            "fair",
            RemoteControlServer.evaluateStreamHealth(
                streamState = StreamState.LIVE,
                isReconnecting = false,
                encodedFps = 22,
                targetFps = 30,
                droppedPercent = 0.0,
                currentBitrateKbps = 4500,
                targetBitrateKbps = 4500
            ).level
        )
        assertEquals(
            "good",
            RemoteControlServer.evaluateStreamHealth(
                streamState = StreamState.LIVE,
                isReconnecting = false,
                encodedFps = 30,
                targetFps = 30,
                droppedPercent = 1.2,
                currentBitrateKbps = 4500,
                targetBitrateKbps = 4500
            ).level
        )

        // HTML sticky tab bar & Info tab verification (no 3-line menu/dropdown/backdrop, zero external https:// dependencies)
        val html = buildRemoteControlHtml()
        assertFalse(html.contains("https://"))
        assertFalse(html.contains("☰"))
        assertFalse(html.contains("menuBtn"))
        assertFalse(html.contains("menuPanel"))
        assertFalse(html.contains("menuBackdrop"))
        assertFalse(html.contains("menuRemoteBtn"))
        assertFalse(html.contains("menuInfoBtn"))

        assertTrue(html.contains("tabRemoteBtn"))
        assertTrue(html.contains("tabInfoBtn"))
        assertTrue(html.contains("/api/info"))
        assertTrue(html.contains("zl_remote_tab"))
        assertTrue(html.contains("localStorage"))
        assertTrue(html.contains("pollActiveTab"))
        assertTrue(html.contains("Stream Health"))
        assertTrue(html.contains("Phone Battery"))
        assertTrue(html.contains("Dropped Frames"))

        val tabBarCss = Regex("""\.tab-bar\s*\{[^}]*\}""").find(html)?.value ?: ""
        val tabBtnCss = Regex("""\.tab-btn\s*\{[^}]*\}""").find(html)?.value ?: ""
        val tabBtnActiveCss = Regex("""\.tab-btn\.active\s*\{[^}]*\}""").find(html)?.value ?: ""
        assertTrue("Expected sticky .tab-bar, was: $tabBarCss", tabBarCss.contains("position: sticky"))
        assertTrue("Expected equal width .tab-btn, was: $tabBtnCss", tabBtnCss.contains("flex: 1 1 0"))
        assertTrue("Expected purple active highlight on .tab-btn.active, was: $tabBtnActiveCss", tabBtnActiveCss.contains("var(--purple)"))
        assertTrue(html.contains("tabRemoteBtn.addEventListener('click'"))
        assertTrue(html.contains("tabInfoBtn.addEventListener('click'"))
        assertTrue(html.contains("setActiveTab('info', true)"))

        mutableState.value = StreamState.IDLE
        mutableDiag.value = StreamDiagnostics()
        mutableDrops.value = 0
        mutableBitrate.value = 0
        mutableFps.value = 0
        mutableDuration.value = 0L
    }

    @Test
    fun testPersistentKeyAndSavedPortAcrossToggleLifecycleAndBusyFallback() = runBlocking {
        val prefs = StudioPreferences(context)
        assertEquals("", prefs.getRemoteLiveViewKeySync())
        assertEquals(-1, prefs.getRemotePortSync())

        // 1. First enable generates a key when blank
        RemoteControlServer.setRemoteEnabled(context, true)
        val firstKey = prefs.getRemoteLiveViewKeySync()
        assertEquals(16, firstKey.length)

        // 2. Disable + re-enable preserves the exact same key
        RemoteControlServer.setRemoteEnabled(context, false)
        assertFalse(prefs.isRemoteLiveViewEnabledSync())
        assertEquals(firstKey, prefs.getRemoteLiveViewKeySync())

        RemoteControlServer.setRemoteEnabled(context, true)
        assertEquals(firstKey, prefs.getRemoteLiveViewKeySync())

        // 3. Foreground/background & stream live/idle transitions do not change key
        RemoteControlServer.onAppForegroundChanged(context, false)
        RemoteControlServer.onStreamLiveChanged(context, true)
        RemoteControlServer.onStreamLiveChanged(context, false)
        RemoteControlServer.onAppForegroundChanged(context, true)
        assertEquals(firstKey, prefs.getRemoteLiveViewKeySync())

        // 4. Only rotateKey() replaces the key
        val rotatedKey = RemoteControlServer.rotateKey(context)
        assertEquals(16, rotatedKey.length)
        assertNotEquals(firstKey, rotatedKey)
        assertEquals(rotatedKey, prefs.getRemoteLiveViewKeySync())

        // Re-enabling after rotation keeps the rotated key
        RemoteControlServer.setRemoteEnabled(context, false)
        RemoteControlServer.setRemoteEnabled(context, true)
        assertEquals(rotatedKey, prefs.getRemoteLiveViewKeySync())

        // 5. Saved port preference: pick an available port > PORT_START (if 2+ free ports exist in 8080..8090),
        //    pre-save it, and verify startServerWithSavedPortForTest binds that exact saved port first even though earlier ports are free.
        val freePorts = mutableListOf<Int>()
        for (p in RemoteControlServer.PORT_START..RemoteControlServer.PORT_END) {
            try {
                ServerSocket(p, 1, InetAddress.getByName("0.0.0.0")).use {
                    freePorts.add(p)
                }
            } catch (_: Exception) {
            }
        }
        assertTrue("Need at least 2 free ports in 8080..8090", freePorts.size >= 2)

        val preferredPort = freePorts[1]
        val fallbackPort = freePorts[0]
        prefs.setRemotePort(preferredPort)
        assertEquals(preferredPort, prefs.getRemotePortSync())
        assertEquals(preferredPort, prefs.remotePort.first())

        val bound1 = RemoteControlServer.startServerWithSavedPortForTest(context)
        assertEquals(preferredPort, bound1)
        assertEquals(preferredPort, prefs.getRemotePortSync())
        RemoteControlServer.stop(context)

        // Restarting again without busy port reuses the same preferredPort
        val bound2 = RemoteControlServer.startServerWithSavedPortForTest(context)
        assertEquals(preferredPort, bound2)
        RemoteControlServer.stop(context)

        // 6. If saved preferredPort is occupied/busy, server binds next free port in 8080..8090 and updates remote_port
        var blocker: ServerSocket? = null
        try {
            blocker = ServerSocket(preferredPort, 1, InetAddress.getByName("0.0.0.0"))
            val boundFallback = RemoteControlServer.startServerWithSavedPortForTest(context)
            assertNotNull(boundFallback)
            assertNotEquals(preferredPort, boundFallback)
            assertTrue(boundFallback in RemoteControlServer.PORT_START..RemoteControlServer.PORT_END)
            assertEquals(fallbackPort, boundFallback)
            assertEquals(boundFallback, prefs.getRemotePortSync())
            assertEquals(boundFallback, prefs.remotePort.first())
            assertEquals(rotatedKey, prefs.getRemoteLiveViewKeySync())
        } finally {
            RemoteControlServer.stop(context)
            runCatching { blocker?.close() }
        }
    }

    @Test
    fun testAutoStartContinuousLifecyclePermanentUrlAndOnlyStopsOnDisableOrFinishingOffline() = runBlocking {
        val prefs = StudioPreferences(context)
        RemoteControlServer.lanIpResolverOverrideForTest = { "192.168.43.1" }

        // 1. Fresh install: onAppStarted enables Remote Live View by default, generates key, binds default 8080 (or first free)
        RemoteControlServer.onAppStarted(context)
        val initialStatus = RemoteControlServer.serverState.value
        assertTrue(prefs.isRemoteLiveViewEnabledSync())
        assertTrue(initialStatus.enabled)
        assertTrue(initialStatus.isRunning)
        assertNotNull(initialStatus.port)
        assertTrue(initialStatus.port in RemoteControlServer.PORT_START..RemoteControlServer.PORT_END)
        val permanentUrl = initialStatus.url
        assertNotNull(permanentUrl)
        assertTrue(permanentUrl!!.startsWith("http://192.168.43.1:${initialStatus.port}/?key="))
        val savedKey = prefs.getRemoteLiveViewKeySync()
        val savedPort = prefs.getRemotePortSync()
        assertEquals(16, savedKey.length)
        assertEquals(initialStatus.port, savedPort)

        // 2. Minimizing/backgrounding app MUST NOT stop server or change URL
        RemoteControlServer.onAppForegroundChanged(context, false)
        var status = RemoteControlServer.serverState.value
        assertTrue("Server must stay running when app goes to background", status.isRunning)
        assertEquals(permanentUrl, status.url)

        // 3. Going live and stopping stream MUST NOT stop server or change URL
        RemoteControlServer.onStreamLiveChanged(context, true)
        assertTrue(RemoteControlServer.serverState.value.isRunning)
        assertEquals(permanentUrl, RemoteControlServer.serverState.value.url)

        RemoteControlServer.onStreamLiveChanged(context, false)
        status = RemoteControlServer.serverState.value
        assertTrue("Server must stay running after stream stops", status.isRunning)
        assertEquals(permanentUrl, status.url)

        // 4. Configuration change (onAppDestroyed isFinishing = false) MUST NOT stop server
        RemoteControlServer.onAppDestroyed(context, isFinishing = false)
        assertTrue(RemoteControlServer.serverState.value.isRunning)
        assertEquals(permanentUrl, RemoteControlServer.serverState.value.url)

        // 5. Finishing MainActivity while stream is still LIVE MUST NOT stop server
        RemoteControlServer.onStreamLiveChanged(context, true)
        RemoteControlServer.onAppDestroyed(context, isFinishing = true)
        assertTrue(RemoteControlServer.serverState.value.isRunning)
        assertEquals(permanentUrl, RemoteControlServer.serverState.value.url)

        // 6. Finishing MainActivity when stream is offline DOES stop server cleanly
        RemoteControlServer.onStreamLiveChanged(context, false)
        RemoteControlServer.onAppDestroyed(context, isFinishing = true)
        assertFalse("Server should stop when MainActivity finishes and no stream is active", RemoteControlServer.serverState.value.isRunning)

        // 7. Re-opening app restores exact same permanent URL (same saved port + same saved key)
        RemoteControlServer.onAppStarted(context)
        val reopenedStatus = RemoteControlServer.serverState.value
        assertTrue(reopenedStatus.isRunning)
        assertEquals(savedKey, prefs.getRemoteLiveViewKeySync())
        assertEquals(savedPort, reopenedStatus.port)
        assertEquals(permanentUrl, reopenedStatus.url)

        // 8. Explicit toggle OFF stops server and stays OFF on subsequent onAppStarted()
        RemoteControlServer.setRemoteEnabled(context, false)
        assertFalse(prefs.isRemoteLiveViewEnabledSync())
        assertFalse(RemoteControlServer.serverState.value.isRunning)

        RemoteControlServer.onAppStarted(context)
        assertFalse("Explicitly disabled Remote Live View must remain disabled on app reopen", prefs.isRemoteLiveViewEnabledSync())
        assertFalse(RemoteControlServer.serverState.value.isRunning)

        // Re-enabling keeps exact same saved key & permanent URL until rotateKey()
        RemoteControlServer.setRemoteEnabled(context, true)
        assertEquals(permanentUrl, RemoteControlServer.serverState.value.url)

        // 9. Explicit rotateKey updates key in URL while staying running
        val rotated = RemoteControlServer.rotateKey(context)
        assertNotEquals(savedKey, rotated)
        assertTrue(RemoteControlServer.serverState.value.isRunning)
        assertEquals("http://192.168.43.1:$savedPort/?key=$rotated", RemoteControlServer.serverState.value.url)

        RemoteControlServer.stop(context)
    }

    @Test
    fun testLanInterfaceFallbackChecksWlanApSoftapSwlanAndHttpUrlFormatting() {
        val cellularOnly = listOf(
            RemoteControlServer.NetworkInterfaceSnapshot("rmnet_data0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.123.45.6")),
            RemoteControlServer.NetworkInterfaceSnapshot("tun0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.8.0.2")),
            RemoteControlServer.NetworkInterfaceSnapshot("dummy0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.100.1"))
        )
        assertNull(RemoteControlServer.resolveLanIpv4FromInterfaceSnapshots(cellularOnly))

        val hotspotAp0 = cellularOnly + RemoteControlServer.NetworkInterfaceSnapshot(
            name = "ap0",
            isUp = true,
            isLoopback = false,
            ipv4Addresses = listOf("192.168.43.1")
        )
        assertEquals("192.168.43.1", RemoteControlServer.resolveLanIpv4FromInterfaceSnapshots(hotspotAp0))

        val samsungSoftap = cellularOnly + RemoteControlServer.NetworkInterfaceSnapshot(
            name = "swlan0",
            isUp = true,
            isLoopback = false,
            ipv4Addresses = listOf("172.20.10.1")
        )
        assertEquals("172.20.10.1", RemoteControlServer.resolveLanIpv4FromInterfaceSnapshots(samsungSoftap))

        val softapNamed = cellularOnly + RemoteControlServer.NetworkInterfaceSnapshot(
            name = "softap0",
            isUp = true,
            isLoopback = false,
            ipv4Addresses = listOf("10.42.0.1")
        )
        assertEquals("10.42.0.1", RemoteControlServer.resolveLanIpv4FromInterfaceSnapshots(softapNamed))

        val wlanAfterSecondary = listOf(
            RemoteControlServer.NetworkInterfaceSnapshot("eth0", isUp = true, isLoopback = false, ipv4Addresses = listOf("172.17.0.2")),
            RemoteControlServer.NetworkInterfaceSnapshot("wlan0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.1.55"))
        )
        assertEquals("192.168.1.55", RemoteControlServer.resolveLanIpv4FromInterfaceSnapshots(wlanAfterSecondary))

        // RemoteLiveViewCard URL normalization always forces http://
        assertEquals("http://192.168.1.55:8080/?key=abc", com.zerolag.livestudio.ui.components.ensureHttpRemoteUrl("192.168.1.55:8080/?key=abc"))
        assertEquals("http://192.168.1.55:8080/?key=abc", com.zerolag.livestudio.ui.components.ensureHttpRemoteUrl("https://192.168.1.55:8080/?key=abc"))
        assertEquals("http://192.168.1.55:8080/?key=abc", com.zerolag.livestudio.ui.components.ensureHttpRemoteUrl("HTTP://192.168.1.55:8080/?key=abc"))
        assertNull(com.zerolag.livestudio.ui.components.ensureHttpRemoteUrl("   "))
    }
}
