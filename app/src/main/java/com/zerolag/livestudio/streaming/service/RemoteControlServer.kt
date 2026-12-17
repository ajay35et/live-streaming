package com.zerolag.livestudio.streaming.service

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.compose.runtime.Immutable
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.data.repository.StudioRepository
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Local-network HTTP control server ("Remote Live View") powered by NanoHTTPD.
 *
 * IMPORTANT SECURITY & NETWORK NOTES:
 * - Ye server sirf same local network (WiFi / Hotspot) par kaam karta hai aur plain HTTP
 *   (unencrypted) use karta hai. Isi wajah se har request par SecureRandom access key check,
 *   constant-time compare, private LAN IP allowlist, aur 5 galat attempts ke baad 60s block zaroori hai.
 * - Kuch WiFi routers (guest network / client isolation / AP isolation) ek hi WiFi par connected
 *   devices ko aapas me baat nahi karne dete. Aisi halat me phone ka Mobile Hotspot on karke
 *   doosre device ko us hotspot se connect karein.
 */
class RemoteControlServer internal constructor(
    private val context: Context,
    private val port: Int,
    private val expectedKeyProvider: () -> String,
    private val allowRemoteStopProvider: () -> Boolean,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val stopStreamInvoker: (Context) -> Unit = { ctx -> LiveStreamService.stopService(ctx) }
) : NanoHTTPD("0.0.0.0", port) {

    @Immutable
    data class AuthAttemptState(
        val failedCount: Int = 0,
        val blockedUntilMs: Long = 0L
    )

    @Immutable
    data class RemoteServerStatus(
        val enabled: Boolean = false,
        val isRunning: Boolean = false,
        val port: Int? = null,
        val lanIp: String? = null,
        val key: String = "",
        val url: String? = null,
        val allowRemoteStop: Boolean = false,
        val noLanIpError: Boolean = false
    )

    internal data class NetworkInterfaceSnapshot(
        val name: String,
        val isUp: Boolean,
        val isLoopback: Boolean,
        val ipv4Addresses: List<String>
    )

    private object TooManyRequestsStatus : Response.IStatus {
        override fun getDescription(): String = "429 Too Many Requests"
        override fun getRequestStatus(): Int = 429
    }

    private val authAttempts = ConcurrentHashMap<String, AuthAttemptState>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val infoCacheLock = Any()
    private var cachedInfoJson: String? = null
    private var cachedInfoAtMs: Long = Long.MIN_VALUE

    override fun serve(session: IHTTPSession): Response {
        return try {
            val rawRemoteIp = session.remoteIpAddress
                ?: session.headers["remote-addr"]
                ?: session.headers["http-client-ip"]
            val clientIp = normalizeIp(rawRemoteIp)

            // 1. Strict private LAN / loopback IP allowlist
            if (!isAllowedLanClientIp(clientIp)) {
                Log.w(TAG, "Rejected non-LAN client IP: $rawRemoteIp")
                return jsonResponse(
                    Response.Status.FORBIDDEN,
                    JSONObject().put("error", "Forbidden: private LAN access only")
                )
            }

            // 2. Check active 60s rate-limit lockout for this IP
            val now = clockMs()
            val attempt = authAttempts[clientIp]
            if (attempt != null && now < attempt.blockedUntilMs) {
                val remainingSec = (((attempt.blockedUntilMs - now) + 999L) / 1000L).coerceAtLeast(1L)
                return jsonResponse(
                    TooManyRequestsStatus,
                    JSONObject().put("error", "Too many failed key attempts. Blocked for ${remainingSec}s.")
                )
            }

            // 3. Constant-time access key check on EVERY request (query ?key= or header X-Key)
            val providedKey = session.headers["x-key"]?.takeIf { it.isNotEmpty() }
                ?: session.parameters["key"]?.firstOrNull().orEmpty()
            val expectedKey = expectedKeyProvider()

            if (expectedKey.isEmpty() || !constantTimeEquals(providedKey, expectedKey)) {
                recordFailedAttempt(clientIp, now)
                return jsonResponse(
                    Response.Status.UNAUTHORIZED,
                    JSONObject().put("error", "Unauthorized: invalid or missing key")
                )
            }

            // Valid key clears prior failed attempts for this IP
            authAttempts.remove(clientIp)

            val uri = session.uri ?: "/"
            when {
                session.method == Method.GET && uri == "/" -> {
                    val uiStyle = StudioPreferences(context).getUiStyleSync().id
                    newFixedLengthResponse(
                        Response.Status.OK,
                        "text/html; charset=utf-8",
                        buildRemoteControlHtml(uiStyle)
                    ).apply {
                        addHeader("Cache-Control", "no-store")
                    }
                }
                session.method == Method.GET && uri == "/api/state" -> handleGetState()
                session.method == Method.GET && uri == "/api/info" -> handleGetInfo()
                session.method == Method.POST && uri == "/api/scene" -> handlePostScene(session)
                session.method == Method.POST && uri == "/api/mic" -> handlePostMic(session)
                session.method == Method.POST && uri == "/api/mic-volume" -> handlePostMicVolume(session)
                session.method == Method.POST && uri == "/api/game-volume" -> handlePostGameVolume(session)
                session.method == Method.POST && uri == "/api/pause" -> handlePostPause(session)
                session.method == Method.POST && uri == "/api/reconnect" -> handlePostReconnect(session)
                session.method == Method.POST && uri == "/api/stop" -> handlePostStop(session)
                else -> jsonResponse(
                    Response.Status.NOT_FOUND,
                    JSONObject().put("error", "Endpoint not found: $uri")
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unhandled server error on ${session.uri}: ${e.message}", e)
            jsonResponse(
                Response.Status.INTERNAL_ERROR,
                JSONObject().put("error", e.message ?: "Internal server error")
            )
        }
    }

    private fun recordFailedAttempt(clientIp: String, now: Long) {
        authAttempts.compute(clientIp) { _, prev ->
            val current = if (prev == null || (prev.blockedUntilMs in 1..now)) AuthAttemptState() else prev
            val nextCount = current.failedCount + 1
            if (nextCount >= MAX_FAILED_ATTEMPTS) {
                Log.w(TAG, "Blocking IP $clientIp for 60s after $MAX_FAILED_ATTEMPTS invalid keys")
                AuthAttemptState(failedCount = 0, blockedUntilMs = now + LOCKOUT_DURATION_MS)
            } else {
                AuthAttemptState(failedCount = nextCount, blockedUntilMs = 0L)
            }
        }
    }

    private fun readJsonBody(session: IHTTPSession): JSONObject {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val raw = files["postData"]?.trim().orEmpty()
        return if (raw.isEmpty()) JSONObject() else JSONObject(raw)
    }

    private fun handleGetState(): Response {
        val engine = RtmpStreamEngine.getInstance(context)
        val repo = StudioRepository(context)
        val activeMode = StudioPreferences(context).getActiveCanvasModeSync()
        val scenes = runBlocking(Dispatchers.IO) { repo.getScenesByModeSync(activeMode) }

        val scenesArray = JSONArray()
        for (scene in scenes) {
            scenesArray.put(
                JSONObject()
                    .put("id", scene.id)
                    .put("name", scene.name)
            )
        }

        val activeSceneId = engine.activeSceneId.value ?: engine.activeSources.value.firstOrNull()?.sceneId
        val streamState = engine.rtmpClient.streamState.value
        val reconnectStatus = engine.rtmpClient.reconnectStatus.value
        val isReconnecting = streamState == StreamState.RECONNECTING || reconnectStatus.isReconnecting
        val payload = JSONObject()
            .put("live", streamState == StreamState.LIVE)
            .put("stalled", streamState == StreamState.STALLED)
            .put("state", streamState.name)
            .put("canvasMode", activeMode.remoteLabel)
            .put("reconnecting", isReconnecting)
            .put("reconnectAttempt", reconnectStatus.attempt)
            .put("reconnectNextInSec", reconnectStatus.nextRetrySeconds)
            .put("justReconnectedMessage", reconnectStatus.justReconnectedMessage ?: JSONObject.NULL)
            .put("paused", engine.isPaused.value)
            .put("micMuted", engine.isMicMuted.value)
            .put("micVolume", (engine.micVolume.value * 100f).roundToInt().coerceIn(0, 200))
            .put("gameVolume", (engine.internalVolume.value * 100f).roundToInt().coerceIn(0, 100))
            .put("scenes", scenesArray)
            .put("activeSceneId", activeSceneId ?: JSONObject.NULL)
            .put("allowRemoteStop", allowRemoteStopProvider())
            .put("uiStyle", StudioPreferences(context).getUiStyleSync().id)

        return jsonResponse(Response.Status.OK, payload)
    }

    private fun handleGetInfo(): Response {
        val nowMs = clockMs()
        synchronized(infoCacheLock) {
            val cached = cachedInfoJson
            if (cached != null && nowMs >= cachedInfoAtMs && (nowMs - cachedInfoAtMs) < INFO_CACHE_TTL_MS) {
                return newFixedLengthResponse(
                    Response.Status.OK,
                    "application/json; charset=utf-8",
                    cached
                ).apply {
                    addHeader("Cache-Control", "no-store")
                }
            }
            val payloadStr = buildInfoPayloadJson().toString()
            cachedInfoJson = payloadStr
            cachedInfoAtMs = nowMs
            return newFixedLengthResponse(
                Response.Status.OK,
                "application/json; charset=utf-8",
                payloadStr
            ).apply {
                addHeader("Cache-Control", "no-store")
            }
        }
    }

    internal fun buildInfoPayloadJson(): JSONObject {
        val engine = RtmpStreamEngine.getInstance(context)
        val rtmp = engine.rtmpClient
        val streamState = rtmp.streamState.value
        val reconnectStatus = rtmp.reconnectStatus.value
        val diag = rtmp.diagnostics.value
        val profile = engine.currentProfile.value
        val isReconnecting = streamState == StreamState.RECONNECTING || reconnectStatus.isReconnecting
        val isLive = streamState == StreamState.LIVE

        val targetFps = engine.getEffectiveTargetFps().coerceAtLeast(1)
        val encodedFps = if (diag.encodedFps > 0) diag.encodedFps else rtmp.fps.value
        val capturedFps = diag.capturedFps
        val dropped = maxOf(rtmp.droppedFrames.value, diag.frameDropsCount).coerceAtLeast(0)
        val denomFrames = when {
            diag.encodedFrames > 0L -> diag.encodedFrames + dropped
            diag.compositedFrames > 0L -> diag.compositedFrames + dropped
            else -> dropped.toLong()
        }
        val droppedPercent = if (denomFrames > 0L && dropped > 0) {
            (((dropped.toDouble() / denomFrames.toDouble()) * 10000.0).roundToInt() / 100.0)
        } else {
            0.0
        }

        val targetBitrateKbps = (profile?.videoBitrateKbps ?: rtmp.getTargetBitrateKbps()).coerceAtLeast(1)
        val currentBitrateKbps = rtmp.bitrateKbps.value.coerceAtLeast(0)

        val health = evaluateStreamHealth(
            streamState = streamState,
            isReconnecting = isReconnecting,
            encodedFps = encodedFps,
            targetFps = targetFps,
            droppedPercent = droppedPercent,
            currentBitrateKbps = currentBitrateKbps,
            targetBitrateKbps = targetBitrateKbps
        )

        val networkJson = readNetworkStatsJson(rtmp.getSendQueueSpanMs())
        val batteryJson = readBatteryStatsJson()
        val thermalWarning = engine.adaptivePerformanceManager.currentRemoteWarning
        val thermalJson = JSONObject()
            .put("status", readThermalStatusString())
            .put("warning", thermalWarning ?: JSONObject.NULL)
        val memoryJson = readMemoryStatsJson()

        val lastReasonRaw = diag.lastDisconnectReason ?: reconnectStatus.lastDisconnectReason
        val lastReasonSafe = sanitizeDisconnectReason(lastReasonRaw)
        val reconnectsJson = JSONObject()
            .put("count", diag.reconnectCount.coerceAtLeast(0))
            .put("lastReason", lastReasonSafe ?: JSONObject.NULL)
            .put("downtimeSec", (diag.totalDowntimeMs / 1000L).coerceAtLeast(0L))

        val micLevel = ((engine.micLevel.value.coerceIn(0f, 1f) * 1000f).roundToInt() / 1000.0)
        val gameLevel = ((engine.internalAudioLevel.value.coerceIn(0f, 1f) * 1000f).roundToInt() / 1000.0)
        val finalMixLevel = ((engine.finalMixLevel.value.coerceIn(0f, 1f) * 1000f).roundToInt() / 1000.0)

        val activeMode = StudioPreferences(context).getActiveCanvasModeSync()

        return JSONObject()
            .put("live", isLive)
            .put("state", streamState.name)
            .put("canvasMode", activeMode.remoteLabel)
            .put("uptimeSec", rtmp.durationSeconds.value.coerceAtLeast(0L))
            .put(
                "fps",
                JSONObject()
                    .put("encoded", encodedFps.coerceAtLeast(0))
                    .put("target", targetFps)
                    .put("captured", capturedFps.coerceAtLeast(0))
            )
            .put(
                "frames",
                JSONObject()
                    .put("dropped", dropped)
                    .put("droppedPercent", droppedPercent)
            )
            .put(
                "bitrate",
                JSONObject()
                    .put("currentKbps", currentBitrateKbps)
                    .put("targetKbps", targetBitrateKbps)
            )
            .put(
                "health",
                JSONObject()
                    .put("level", health.level)
                    .put("reasons", JSONArray(health.reasons))
            )
            .put("network", networkJson)
            .put("battery", batteryJson)
            .put("thermal", thermalJson)
            .put("perfLevel", engine.getThermalPerfLevel().label)
            .put("reconnects", reconnectsJson)
            .put("memory", memoryJson)
            .put(
                "audio",
                JSONObject()
                    .put("micLevel", micLevel)
                    .put("gameLevel", gameLevel)
                    .put("finalMixLevel", finalMixLevel)
            )
    }

    private fun readNetworkStatsJson(sendQueueMs: Long): JSONObject {
        var transport = "none"
        var upKbps: Any = JSONObject.NULL
        var downKbps: Any = JSONObject.NULL
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (caps != null) {
                transport = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                    else -> "none"
                }
                val up = caps.linkUpstreamBandwidthKbps
                val down = caps.linkDownstreamBandwidthKbps
                if (up > 0) upKbps = up
                if (down > 0) downKbps = down
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error reading network capabilities: ${e.message}")
        }
        return JSONObject()
            .put("transport", transport)
            .put("upKbps", upKbps)
            .put("downKbps", downKbps)
            .put("rttMs", JSONObject.NULL)
            .put("sendQueueMs", sendQueueMs.coerceAtLeast(0L))
    }

    private fun readBatteryStatsJson(): JSONObject {
        var percent: Any = JSONObject.NULL
        var charging = false
        var tempC: Any = JSONObject.NULL
        try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (intent != null) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                if (level >= 0 && scale > 0) {
                    percent = ((level * 100f) / scale).roundToInt().coerceIn(0, 100)
                }
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                if (tempTenths != Int.MIN_VALUE && tempTenths > -500 && tempTenths < 2000) {
                    tempC = ((tempTenths / 10.0) * 10.0).roundToInt() / 10.0
                }
            }
            if (percent === JSONObject.NULL) {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                if (cap in 0..100) {
                    percent = cap
                }
                if (intent == null && bm != null) {
                    charging = bm.isCharging
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error reading battery info: ${e.message}")
        }
        return JSONObject()
            .put("percent", percent)
            .put("charging", charging)
            .put("temperatureC", tempC)
    }

    private fun readThermalStatusString(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "unknown"
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            mapThermalStatus(pm?.currentThermalStatus ?: -1)
        } catch (_: Exception) {
            "unknown"
        }
    }

    private fun readMemoryStatsJson(): JSONObject {
        val rt = Runtime.getRuntime()
        val usedBytes = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        val appMb = usedBytes / (1024L * 1024L)
        var freePct: Any = JSONObject.NULL
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val info = ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                if (info.totalMem > 0L) {
                    freePct = ((info.availMem.toDouble() / info.totalMem.toDouble()) * 100.0)
                        .roundToInt()
                        .coerceIn(0, 100)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error reading memory info: ${e.message}")
        }
        return JSONObject()
            .put("appMb", appMb)
            .put("deviceFreePercent", freePct)
    }

    private fun handlePostScene(session: IHTTPSession): Response {
        val body = readJsonBody(session)
        if (!body.has("id")) {
            return jsonResponse(Response.Status.BAD_REQUEST, JSONObject().put("error", "Missing scene id"))
        }
        val sceneId = body.getLong("id")
        val repo = StudioRepository(context)
        val activeMode = StudioPreferences(context).getActiveCanvasModeSync()
        val sceneExists = runBlocking(Dispatchers.IO) {
            repo.getScenesByModeSync(activeMode).any { it.id == sceneId }
        }
        if (!sceneExists) {
            return jsonResponse(Response.Status.NOT_FOUND, JSONObject().put("error", "Scene not found: $sceneId"))
        }
        val sources = runBlocking(Dispatchers.IO) { repo.getSourcesForSceneList(sceneId) }
        val engine = RtmpStreamEngine.getInstance(context)
        runBlocking {
            engine.activateSceneAndAwait(
                sceneId = sceneId,
                preloadedSources = sources,
                restartMediaFromStart = true
            )
        }
        return jsonResponse(
            Response.Status.OK,
            JSONObject().put("ok", true).put("activeSceneId", sceneId)
        )
    }

    private fun handlePostMic(session: IHTTPSession): Response {
        val body = readJsonBody(session)
        if (!body.has("muted")) {
            return jsonResponse(Response.Status.BAD_REQUEST, JSONObject().put("error", "Missing muted flag"))
        }
        val muted = body.getBoolean("muted")
        val engine = RtmpStreamEngine.getInstance(context)
        runOnMainThread {
            engine.setMicMuted(muted)
        }
        return jsonResponse(
            Response.Status.OK,
            JSONObject().put("ok", true).put("micMuted", muted)
        )
    }

    private fun handlePostMicVolume(session: IHTTPSession): Response {
        val body = readJsonBody(session)
        if (!body.has("value")) {
            return jsonResponse(Response.Status.BAD_REQUEST, JSONObject().put("error", "Missing volume value"))
        }
        val value = body.getInt("value").coerceIn(0, 200)
        val engine = RtmpStreamEngine.getInstance(context)
        runOnMainThread {
            engine.setMicVolume(value / 100f)
        }
        return jsonResponse(
            Response.Status.OK,
            JSONObject().put("ok", true).put("micVolume", value)
        )
    }

    private fun handlePostGameVolume(session: IHTTPSession): Response {
        val body = readJsonBody(session)
        if (!body.has("value")) {
            return jsonResponse(Response.Status.BAD_REQUEST, JSONObject().put("error", "Missing volume value"))
        }
        val value = body.getInt("value").coerceIn(0, 100)
        val engine = RtmpStreamEngine.getInstance(context)
        runOnMainThread {
            engine.setInternalVolume(value / 100f)
        }
        return jsonResponse(
            Response.Status.OK,
            JSONObject().put("ok", true).put("gameVolume", value)
        )
    }

    private fun handlePostPause(session: IHTTPSession): Response {
        val body = readJsonBody(session)
        if (!body.has("paused")) {
            return jsonResponse(Response.Status.BAD_REQUEST, JSONObject().put("error", "Missing paused flag"))
        }
        val paused = body.getBoolean("paused")
        val engine = RtmpStreamEngine.getInstance(context)
        runOnMainThread {
            engine.setPaused(paused)
        }
        return jsonResponse(
            Response.Status.OK,
            JSONObject().put("ok", true).put("paused", paused)
        )
    }

    private fun handlePostReconnect(session: IHTTPSession): Response {
        readJsonBody(session)
        val engine = RtmpStreamEngine.getInstance(context)
        var triggered = false
        runOnMainThread {
            triggered = engine.reconnectStream()
        }
        return if (triggered) {
            jsonResponse(
                Response.Status.OK,
                JSONObject().put("ok", true).put("reconnecting", true)
            )
        } else {
            jsonResponse(
                Response.Status.CONFLICT,
                JSONObject().put("error", "Stream is offline")
            )
        }
    }

    private fun handlePostStop(session: IHTTPSession): Response {
        // Consume body safely if any
        readJsonBody(session)
        if (!allowRemoteStopProvider()) {
            return jsonResponse(
                Response.Status.FORBIDDEN,
                JSONObject().put("error", "Remote stop is disabled in Studio Settings")
            )
        }
        runOnMainThread {
            stopStreamInvoker(context)
        }
        return jsonResponse(Response.Status.OK, JSONObject().put("ok", true))
    }

    private fun runOnMainThread(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
            return
        }
        val latch = CountDownLatch(1)
        var capturedError: Throwable? = null
        mainHandler.post {
            try {
                action()
            } catch (t: Throwable) {
                capturedError = t
            } finally {
                latch.countDown()
            }
        }
        val completed = latch.await(3, TimeUnit.SECONDS)
        capturedError?.let { throw it }
        if (!completed) {
            throw IllegalStateException("Timed out executing control action on main thread")
        }
    }

    private fun jsonResponse(status: Response.IStatus, json: JSONObject): Response {
        return newFixedLengthResponse(status, "application/json; charset=utf-8", json.toString()).apply {
            addHeader("Cache-Control", "no-store")
        }
    }

    data class HealthEvaluation(
        val level: String,
        val reasons: List<String>
    )

    companion object {
        private const val TAG = "RemoteControlServer"
        const val PORT_START = 8080
        const val PORT_END = 8090
        const val MAX_FAILED_ATTEMPTS = 5
        const val LOCKOUT_DURATION_MS = 60_000L
        const val INFO_CACHE_TTL_MS = 1_000L
        private const val KEY_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        private val secureRandom = SecureRandom()

        internal fun evaluateStreamHealth(
            streamState: StreamState,
            isReconnecting: Boolean,
            encodedFps: Int,
            targetFps: Int,
            droppedPercent: Double,
            currentBitrateKbps: Int,
            targetBitrateKbps: Int
        ): HealthEvaluation {
            val reasons = mutableListOf<String>()
            var isPoor = false
            var isFair = false
            var isGood = false

            if (streamState == StreamState.RECONNECTING || isReconnecting) {
                isPoor = true
                reasons.add("Reconnecting to RTMP server")
            }
            if (streamState == StreamState.STALLED) {
                isPoor = true
                reasons.add("Stream stalled (no bytes sent)")
            }
            if (streamState == StreamState.ERROR) {
                isPoor = true
                reasons.add("Stream error")
            }

            if (droppedPercent > 5.0) {
                isPoor = true
                reasons.add("High frame drops (${String.format(java.util.Locale.US, "%.1f", droppedPercent)}%)")
            } else if (droppedPercent >= 2.0) {
                isFair = true
                reasons.add("Moderate frame drops (${String.format(java.util.Locale.US, "%.1f", droppedPercent)}%)")
            } else if (droppedPercent >= 0.5) {
                isGood = true
                reasons.add("Minor frame drops (${String.format(java.util.Locale.US, "%.1f", droppedPercent)}%)")
            }

            val activeMediaFlow = streamState == StreamState.LIVE || streamState == StreamState.PAUSED
            if (activeMediaFlow) {
                if (targetFps > 0) {
                    val ratio = encodedFps.toDouble() / targetFps.toDouble()
                    if (ratio < 0.60) {
                        isPoor = true
                        reasons.add("Low FPS ($encodedFps/$targetFps)")
                    } else if (ratio < 0.85) {
                        isFair = true
                        reasons.add("FPS below target ($encodedFps/$targetFps)")
                    }
                }
                if (targetBitrateKbps > 0) {
                    val bitrateRatio = currentBitrateKbps.toDouble() / targetBitrateKbps.toDouble()
                    if (bitrateRatio < 0.70) {
                        isFair = true
                        reasons.add("Bitrate low ($currentBitrateKbps/$targetBitrateKbps kbps)")
                    }
                }
            }

            val level = when {
                isPoor -> "poor"
                isFair -> "fair"
                isGood -> "good"
                else -> "excellent"
            }

            if (reasons.isEmpty()) {
                reasons.add(if (activeMediaFlow) "All stream metrics healthy" else "Stream offline")
            }

            return HealthEvaluation(level = level, reasons = reasons)
        }

        internal fun mapThermalStatus(status: Int): String {
            return when (status) {
                PowerManager.THERMAL_STATUS_NONE,
                PowerManager.THERMAL_STATUS_LIGHT -> "normal"
                PowerManager.THERMAL_STATUS_MODERATE -> "warm"
                PowerManager.THERMAL_STATUS_SEVERE -> "hot"
                PowerManager.THERMAL_STATUS_CRITICAL,
                PowerManager.THERMAL_STATUS_EMERGENCY,
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "critical"
                else -> "unknown"
            }
        }

        internal fun sanitizeDisconnectReason(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            if (trimmed.contains("rtmp://", ignoreCase = true) ||
                trimmed.contains("rtmps://", ignoreCase = true)
            ) {
                return "Server disconnected"
            }
            return trimmed
        }

        private val lifecycleLock = Any()

        @Volatile
        private var activeServer: RemoteControlServer? = null

        @Volatile
        private var activePort: Int? = null

        @Volatile
        private var cachedAppForeground: Boolean = false

        @Volatile
        private var cachedStreamLive: Boolean = false

        @Volatile
        private var networkCallback: ConnectivityManager.NetworkCallback? = null

        private val serverExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ZeroLag-RemoteSrv").apply { isDaemon = true }
        }

        @Volatile
        private var lastNetworkSyncAtMs: Long = 0L

        private val _serverState = MutableStateFlow(RemoteServerStatus())
        val serverState: StateFlow<RemoteServerStatus> = _serverState.asStateFlow()

        private fun shouldRunOffMainThread(): Boolean {
            val isRobolectric = "robolectric".equals(Build.FINGERPRINT, ignoreCase = true)
            return !isRobolectric && Looper.myLooper() == Looper.getMainLooper()
        }

        private fun updateServerStateIfChanged(newStatus: RemoteServerStatus) {
            if (_serverState.value != newStatus) {
                _serverState.value = newStatus
            }
        }

        fun generateSecureKey(length: Int = 16): String {
            val sb = StringBuilder(length)
            for (i in 0 until length) {
                sb.append(KEY_ALPHABET[secureRandom.nextInt(KEY_ALPHABET.length)])
            }
            return sb.toString()
        }

        internal fun constantTimeEquals(a: String, b: String): Boolean {
            return MessageDigest.isEqual(
                a.toByteArray(Charsets.UTF_8),
                b.toByteArray(Charsets.UTF_8)
            )
        }

        internal fun normalizeIp(rawIp: String?): String {
            if (rawIp.isNullOrBlank()) return ""
            var ip = rawIp.trim()
            if (ip.startsWith("[") && ip.endsWith("]")) {
                ip = ip.substring(1, ip.length - 1)
            }
            val zoneIdx = ip.indexOf('%')
            if (zoneIdx >= 0) {
                ip = ip.substring(0, zoneIdx)
            }
            if (ip.startsWith("::ffff:", ignoreCase = true)) {
                ip = ip.substring(7)
            }
            if (ip == "::1" || ip == "0:0:0:0:0:0:0:1") {
                return "127.0.0.1"
            }
            return ip
        }

        internal fun isAllowedLanClientIp(rawIp: String?): Boolean {
            val ip = normalizeIp(rawIp)
            if (ip == "127.0.0.1") return true
            return isPrivateLanIpv4(ip)
        }

        internal fun isPrivateLanIpv4(ip: String?): Boolean {
            if (ip.isNullOrBlank()) return false
            val parts = ip.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            val b0 = octets[0]
            val b1 = octets[1]
            return when {
                b0 == 10 -> true // 10.0.0.0/8
                b0 == 172 && b1 in 16..31 -> true // 172.16.0.0/12
                b0 == 192 && b1 == 168 -> true // 192.168.0.0/16
                else -> false
            }
        }

        @Volatile
        internal var lanIpResolverOverrideForTest: ((Context) -> String?)? = null

        private fun readNetworkInterfaceSnapshots(): List<NetworkInterfaceSnapshot> {
            return try {
                Collections.list(NetworkInterface.getNetworkInterfaces()).map { iface ->
                    val ipv4s = Collections.list(iface.inetAddresses).mapNotNull { addr ->
                        if (addr is Inet4Address && !addr.isLoopbackAddress) addr.hostAddress else null
                    }
                    NetworkInterfaceSnapshot(
                        name = iface.name.orEmpty(),
                        isUp = iface.isUp,
                        isLoopback = iface.isLoopback,
                        ipv4Addresses = ipv4s
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "NetworkInterface hotspot IP lookup error: ${e.message}")
                emptyList()
            }
        }

        internal fun resolveLanIpv4FromInterfaceSnapshots(
            interfaces: List<NetworkInterfaceSnapshot>,
            includeSecondaryLanInterfaces: Boolean = true
        ): String? {
            var secondaryFallback: String? = null
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase(java.util.Locale.US)
                val isCellularOrVirtual = name.startsWith("rmnet") ||
                    name.startsWith("ccmni") ||
                    name.startsWith("tun") ||
                    name.startsWith("ppp") ||
                    name.startsWith("dummy") ||
                    name.startsWith("clat") ||
                    name.startsWith("v4-")
                if (isCellularOrVirtual) continue

                val isWifiOrHotspot = name.startsWith("wlan") ||
                    name.startsWith("ap") ||
                    name.startsWith("swlan") ||
                    name.startsWith("softap")
                val isSecondaryLan = includeSecondaryLanInterfaces &&
                    (name.startsWith("eth") || name.startsWith("rndis"))
                if (!isWifiOrHotspot && !isSecondaryLan) continue

                for (host in iface.ipv4Addresses) {
                    if (isPrivateLanIpv4(host)) {
                        if (isWifiOrHotspot) return host
                        if (secondaryFallback == null) secondaryFallback = host
                    }
                }
            }
            return secondaryFallback
        }

        fun resolveLanIpv4Address(context: Context): String? {
            lanIpResolverOverrideForTest?.let { return it.invoke(context) }

            var activeIsCellularOrVpn = false
            var nonCellularFallback: String? = null

            // 1. ConnectivityManager + LinkProperties (WiFi / Ethernet private IPv4)
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm != null) {
                    val activeNetwork = cm.activeNetwork
                    val activeCaps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
                    if (activeCaps != null) {
                        val activeWifiOrEth = activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        activeIsCellularOrVpn = activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                            (activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !activeWifiOrEth)
                    }

                    val candidateNetworks = mutableListOf<Network>()
                    activeNetwork?.let { candidateNetworks.add(it) }
                    @Suppress("DEPRECATION")
                    cm.allNetworks.forEach { n ->
                        if (n !in candidateNetworks) candidateNetworks.add(n)
                    }

                    for (network in candidateNetworks) {
                        val caps = cm.getNetworkCapabilities(network) ?: continue
                        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                        val isPreferredTransport = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !isPreferredTransport) {
                            continue
                        }
                        val lp = cm.getLinkProperties(network) ?: continue
                        for (linkAddr in lp.linkAddresses) {
                            val addr = linkAddr.address
                            if (addr is Inet4Address && !addr.isLoopbackAddress) {
                                val host = addr.hostAddress
                                if (isPrivateLanIpv4(host)) {
                                    if (isPreferredTransport) return host
                                    if (nonCellularFallback == null) nonCellularFallback = host
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "ConnectivityManager LAN IP lookup error: ${e.message}")
            }

            // 2. Immediate fallback to active wlan / ap / softap / swlan private IPv4 interfaces
            //    whenever activeNetwork is cellular or VPN (or when Hotspot is active without a CM Network)
            val interfaceSnapshots = readNetworkInterfaceSnapshots()
            val wifiOrHotspotIp = resolveLanIpv4FromInterfaceSnapshots(
                interfaces = interfaceSnapshots,
                includeSecondaryLanInterfaces = false
            )
            if (wifiOrHotspotIp != null) return wifiOrHotspotIp

            if (!activeIsCellularOrVpn && nonCellularFallback != null) {
                return nonCellularFallback
            }

            // 3. Secondary LAN interface fallback (eth / rndis) or remaining non-cellular CM fallback
            val secondaryIp = resolveLanIpv4FromInterfaceSnapshots(
                interfaces = interfaceSnapshots,
                includeSecondaryLanInterfaces = true
            )
            if (secondaryIp != null) return secondaryIp

            return nonCellularFallback
        }

        fun onAppStarted(context: Context) {
            val appCtx = context.applicationContext
            val task = Runnable {
                ensureNetworkCallbackRegistered(appCtx)
                val prefs = StudioPreferences(appCtx)
                val sp = appCtx.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
                if (!sp.contains("remote_live_view_enabled")) {
                    val existingKey = prefs.getRemoteLiveViewKeySync().trim()
                    val keyToUse = existingKey.ifEmpty { generateSecureKey() }
                    runBlocking {
                        prefs.enableRemoteLiveViewPreservingKey(keyToUse)
                    }
                }
                syncLifecycleInternal(appCtx, isAppForeground = true)
            }
            if (shouldRunOffMainThread()) serverExecutor.execute(task) else task.run()
        }

        fun onAppDestroyed(context: Context, isFinishing: Boolean) {
            val appCtx = context.applicationContext
            val task = Runnable {
                synchronized(lifecycleLock) {
                    cachedAppForeground = false
                    val engineLive = try {
                        RtmpStreamEngine.getExistingInstanceOrNull()?.isSessionLive() == true
                    } catch (_: Exception) {
                        false
                    }
                    if (isFinishing && !cachedStreamLive && !engineLive) {
                        stopInternalLocked()
                        val prefs = StudioPreferences(appCtx)
                        val enabled = prefs.isRemoteLiveViewEnabledSync()
                        val key = prefs.getRemoteLiveViewKeySync()
                        val lanIp = resolveLanIpv4Address(appCtx)
                        val allowStop = prefs.isRemoteStopAllowedSync()
                        updateServerStateIfChanged(
                            RemoteServerStatus(
                                enabled = enabled,
                                isRunning = false,
                                port = null,
                                lanIp = lanIp,
                                key = key,
                                url = null,
                                allowRemoteStop = allowStop,
                                noLanIpError = enabled && lanIp == null
                            )
                        )
                    } else {
                        syncLifecycleInternal(appCtx, isAppForeground = false)
                    }
                }
            }
            if (shouldRunOffMainThread()) serverExecutor.execute(task) else task.run()
        }

        fun onAppForegroundChanged(context: Context, isForeground: Boolean) {
            val appCtx = context.applicationContext
            val task = Runnable {
                if (isForeground) {
                    ensureNetworkCallbackRegistered(appCtx)
                }
                syncLifecycleInternal(appCtx, isAppForeground = isForeground)
            }
            if (shouldRunOffMainThread()) serverExecutor.execute(task) else task.run()
        }

        fun onStreamLiveChanged(context: Context, isLive: Boolean) {
            val appCtx = context.applicationContext
            val task = Runnable {
                if (isLive) {
                    ensureNetworkCallbackRegistered(appCtx)
                }
                syncLifecycleInternal(appCtx, isStreamLive = isLive)
            }
            if (shouldRunOffMainThread()) serverExecutor.execute(task) else task.run()
        }

        fun refreshState(context: Context) {
            val appCtx = context.applicationContext
            val task = Runnable { syncLifecycleInternal(appCtx) }
            if (shouldRunOffMainThread()) serverExecutor.execute(task) else task.run()
        }

        fun setRemoteEnabled(context: Context, enabled: Boolean) {
            val appCtx = context.applicationContext
            val task = Runnable {
                val prefs = StudioPreferences(appCtx)
                runBlocking {
                    if (enabled) {
                        val existingKey = prefs.getRemoteLiveViewKeySync().trim()
                        val keyToUse = existingKey.ifEmpty { generateSecureKey() }
                        prefs.enableRemoteLiveViewPreservingKey(keyToUse)
                    } else {
                        prefs.setRemoteLiveViewEnabled(false)
                    }
                }
                if (enabled) {
                    ensureNetworkCallbackRegistered(appCtx)
                    syncLifecycleInternal(appCtx, isAppForeground = true)
                } else {
                    syncLifecycleInternal(appCtx)
                }
            }
            if (shouldRunOffMainThread()) serverExecutor.execute(task) else task.run()
        }

        fun rotateKey(context: Context): String {
            val appCtx = context.applicationContext
            val prefs = StudioPreferences(appCtx)
            val newKey = generateSecureKey()
            runBlocking {
                prefs.setRemoteLiveViewKey(newKey)
            }
            syncLifecycleInternal(appCtx)
            return newKey
        }

        fun rotateKeyAsync(context: Context, onRotated: ((String) -> Unit)? = null) {
            val appCtx = context.applicationContext
            serverExecutor.execute {
                val rotated = rotateKey(appCtx)
                if (onRotated != null) {
                    Handler(Looper.getMainLooper()).post { onRotated(rotated) }
                }
            }
        }

        fun setAllowRemoteStop(context: Context, allowed: Boolean) {
            val appCtx = context.applicationContext
            val task = Runnable {
                val prefs = StudioPreferences(appCtx)
                runBlocking {
                    prefs.setRemoteStopAllowed(allowed)
                }
                syncLifecycleInternal(appCtx)
            }
            if (shouldRunOffMainThread()) serverExecutor.execute(task) else task.run()
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            val task = Runnable {
                synchronized(lifecycleLock) {
                    stopInternalLocked()
                    val prefs = StudioPreferences(appCtx)
                    val enabled = prefs.isRemoteLiveViewEnabledSync()
                    val key = prefs.getRemoteLiveViewKeySync()
                    val lanIp = resolveLanIpv4Address(appCtx)
                    val allowStop = prefs.isRemoteStopAllowedSync()
                    updateServerStateIfChanged(
                        RemoteServerStatus(
                            enabled = enabled,
                            isRunning = false,
                            port = null,
                            lanIp = lanIp,
                            key = key,
                            url = null,
                            allowRemoteStop = allowStop,
                            noLanIpError = enabled && lanIp == null
                        )
                    )
                }
            }
            if (shouldRunOffMainThread()) serverExecutor.execute(task) else task.run()
        }

        fun syncLifecycle(
            context: Context,
            isAppForeground: Boolean? = null,
            isStreamLive: Boolean? = null
        ) {
            val appCtx = context.applicationContext
            val task = Runnable { syncLifecycleInternal(appCtx, isAppForeground, isStreamLive) }
            if (shouldRunOffMainThread()) serverExecutor.execute(task) else task.run()
        }

        private fun syncLifecycleInternal(
            appCtx: Context,
            isAppForeground: Boolean? = null,
            isStreamLive: Boolean? = null
        ) {
            synchronized(lifecycleLock) {
                if (isAppForeground != null) cachedAppForeground = isAppForeground
                if (isStreamLive != null) cachedStreamLive = isStreamLive

                val prefs = StudioPreferences(appCtx)
                val enabled = prefs.isRemoteLiveViewEnabledSync()
                var key = prefs.getRemoteLiveViewKeySync()
                val allowStop = prefs.isRemoteStopAllowedSync()
                val lanIp = resolveLanIpv4Address(appCtx)

                if (enabled && key.isEmpty()) {
                    key = generateSecureKey()
                    runBlocking { prefs.setRemoteLiveViewKey(key) }
                }

                // Keep server continuously running across foreground/background states
                // and before/during/after live streams as long as enabled and a LAN IP is present.
                val shouldRun = enabled && lanIp != null

                if (shouldRun) {
                    val boundPort = startInternalLocked(appCtx, prefs)
                    val running = boundPort != null && activeServer?.isAlive == true
                    val url = if (running) "http://$lanIp:$boundPort/?key=$key" else null
                    updateServerStateIfChanged(
                        RemoteServerStatus(
                            enabled = true,
                            isRunning = running,
                            port = boundPort,
                            lanIp = lanIp,
                            key = key,
                            url = url,
                            allowRemoteStop = allowStop,
                            noLanIpError = false
                        )
                    )
                } else {
                    stopInternalLocked()
                    updateServerStateIfChanged(
                        RemoteServerStatus(
                            enabled = enabled,
                            isRunning = false,
                            port = null,
                            lanIp = lanIp,
                            key = key,
                            url = null,
                            allowRemoteStop = allowStop,
                            noLanIpError = enabled && lanIp == null
                        )
                    )
                }
            }
        }

        internal fun startServerWithSavedPortForTest(context: Context): Int? {
            val appCtx = context.applicationContext
            return synchronized(lifecycleLock) {
                startInternalLocked(appCtx, StudioPreferences(appCtx))
            }
        }

        private fun startInternalLocked(appCtx: Context, prefs: StudioPreferences): Int? {
            val existing = activeServer
            if (existing != null && existing.isAlive && activePort != null) {
                return activePort
            }
            stopInternalLocked()

            val savedPort = prefs.getRemotePortSync()
            val candidatePorts = buildList {
                if (savedPort in PORT_START..PORT_END) {
                    add(savedPort)
                }
                for (p in PORT_START..PORT_END) {
                    if (p != savedPort) add(p)
                }
            }

            for (portCandidate in candidatePorts) {
                val server = RemoteControlServer(
                    context = appCtx,
                    port = portCandidate,
                    expectedKeyProvider = { prefs.getRemoteLiveViewKeySync() },
                    allowRemoteStopProvider = { prefs.isRemoteStopAllowedSync() }
                )
                try {
                    server.start(SOCKET_READ_TIMEOUT, false)
                    activeServer = server
                    activePort = portCandidate
                    if (portCandidate != savedPort) {
                        runBlocking { prefs.setRemotePort(portCandidate) }
                    }
                    Log.i(TAG, "RemoteControlServer started on 0.0.0.0:$portCandidate (savedPort=$savedPort)")
                    return portCandidate
                } catch (e: IOException) {
                    Log.w(TAG, "Port $portCandidate busy (${e.message}), trying next...")
                    runCatching { server.stop() }
                } catch (e: Exception) {
                    Log.e(TAG, "Error starting RemoteControlServer on port $portCandidate: ${e.message}", e)
                    runCatching { server.stop() }
                }
            }
            Log.e(TAG, "Failed to bind RemoteControlServer on ports $PORT_START..$PORT_END")
            return null
        }

        private fun stopInternalLocked() {
            val server = activeServer
            if (server != null) {
                try {
                    server.stop()
                    Log.i(TAG, "RemoteControlServer stopped (port=$activePort)")
                } catch (e: Exception) {
                    Log.w(TAG, "Error stopping RemoteControlServer: ${e.message}")
                }
            }
            activeServer = null
            activePort = null
        }

        fun ensureNetworkCallbackRegistered(context: Context) {
            val appCtx = context.applicationContext
            synchronized(lifecycleLock) {
                if (networkCallback != null) return
                try {
                    val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
                    val cb = object : ConnectivityManager.NetworkCallback() {
                        private fun scheduleNetworkSync() {
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastNetworkSyncAtMs < 500L) return
                            lastNetworkSyncAtMs = now
                            serverExecutor.execute { syncLifecycleInternal(appCtx) }
                        }

                        override fun onAvailable(network: Network) {
                            scheduleNetworkSync()
                        }

                        override fun onLost(network: Network) {
                            serverExecutor.execute { syncLifecycleInternal(appCtx) }
                        }

                        override fun onLinkPropertiesChanged(
                            network: Network,
                            linkProperties: android.net.LinkProperties
                        ) {
                            scheduleNetworkSync()
                        }
                    }
                    val request = NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .build()
                    cm.registerNetworkCallback(request, cb)
                    networkCallback = cb
                } catch (e: Exception) {
                    Log.w(TAG, "Could not register NetworkCallback: ${e.message}")
                }
            }
        }
    }
}
