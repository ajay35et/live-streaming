package com.zerolag.livestudio.streaming

import android.app.Application
import android.graphics.Bitmap
import android.media.MediaCodecInfo
import android.os.PowerManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamDestination
import com.zerolag.livestudio.data.models.StreamProfileEntity
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.encoder.VideoEncoder
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.engine.ThermalPerfLevel
import com.zerolag.livestudio.streaming.rtmp.RtmpClient
import com.zerolag.livestudio.streaming.service.LiveStreamService
import com.zerolag.livestudio.streaming.service.RemoteControlServer
import com.zerolag.livestudio.streaming.service.buildRemoteControlHtml
import com.zerolag.livestudio.ui.navigation.shouldRequestMediaProjectionUpFront
import com.zerolag.livestudio.ui.screens.GeneralSettingsScreen
import com.zerolag.livestudio.util.CrashReportManager
import com.zerolag.livestudio.util.StreamDiagnosticLogger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StreamStabilityReconnectAndPauseTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        StreamDiagnosticLogger.clear()
        val engine = RtmpStreamEngine.getExistingInstanceOrNull()
        engine?.encoderRecreateOverrideForTest = null
        engine?.encoderRestartCountForTest = 0
        engine?.encoderKeyframeReqCountForTest = 0
        engine?.captureStallTriggerCountForTest = 0
        engine?.rtmpClient?.stopPublishing()
        engine?.rtmpClient?.connectAttemptOverrideForTest = null
        engine?.rtmpClient?.realSessionBlockOverrideForTest = null
        engine?.rtmpClient?.requireSocketWriteGateOnTestOverride = false
        engine?.rtmpClient?.realSocketConnectedOverrideForTest = null
    }

    @After
    fun tearDown() {
        val engine = RtmpStreamEngine.getExistingInstanceOrNull()
        engine?.encoderRecreateOverrideForTest = null
        engine?.rtmpClient?.stopPublishing()
        engine?.rtmpClient?.connectAttemptOverrideForTest = null
        engine?.rtmpClient?.realSessionBlockOverrideForTest = null
        engine?.rtmpClient?.requireSocketWriteGateOnTestOverride = false
        engine?.rtmpClient?.realSocketConnectedOverrideForTest = null
        StreamDiagnosticLogger.clear()
    }

    private fun testProfile(fps: Int = 60, bitrateKbps: Int = 6000) = StreamProfileEntity(
        id = 1L,
        profileName = "Test Profile",
        destination = StreamDestination.CUSTOM_RTMP,
        rtmpUrl = "rtmp://live.example.com/app",
        streamKey = "encrypted",
        videoBitrateKbps = bitrateKbps,
        fps = fps,
        resolution = "1080p",
        streamOrientation = "LANDSCAPE",
        isSelected = true
    )

    @Test
    fun reconnectGate_requiresSocketKeyframeAndBytesSent_failsWithinTimeoutWithoutTraffic_passesWhenConfirmed() = runBlocking {
        var fakeClockMs = 10_000L
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        client.jitterMillisProvider = { 0L }
        client.setTargetBitrateKbps(videoBitrateKbps = 1000, audioBitrateKbps = 128) // 50% * 3s = 187.5KB -> floor 300KB applies
        client.reconnectConfirmTimeoutMsForTest = 220L
        client.reconnectSustainedConfirmMsForTest = 3_000L
        client.requireSocketWriteGateOnTestOverride = true

        val attemptCount = AtomicInteger(0)
        client.connectAttemptOverrideForTest = { _, _, _ ->
            attemptCount.incrementAndGet()
            true
        }
        client.markPublishedForTest()
        client.onConnectionLost("Drop")

        // Attempt #1 connects socket but never writes a keyframe/bytes -> must NOT enter LIVE ("Connected")
        withTimeout(3000L) {
            while (attemptCount.get() < 1) {
                delay(20L)
                fakeClockMs += 50L
            }
            repeat(8) {
                delay(40L)
                fakeClockMs += 100L
            }
        }
        assertNotEquals("Connected", client.reconnectStatus.value.justReconnectedMessage)
        assertEquals(StreamState.RECONNECTING, client.streamState.value)

        // Attempt #2 sends keyframe + only 4KB (far below 300KB floor) -> must STILL fail gate and retry
        withTimeout(5000L) {
            while (attemptCount.get() < 2) {
                delay(25L)
                fakeClockMs += 100L
            }
            delay(25L)
            client.recordVirtualSocketWriteForTest(bytes = 4_096L, isKeyframe = true)
            repeat(25) {
                delay(25L)
                fakeClockMs += 200L
            }
        }
        assertNotEquals("Connected", client.reconnectStatus.value.justReconnectedMessage)
        assertEquals(StreamState.RECONNECTING, client.streamState.value)

        // Attempt #3 writes keyframe + sustained continuous bytes >= 300KB over >= 3 seconds -> enters LIVE ("Connected")
        withTimeout(8000L) {
            while (attemptCount.get() < 3) {
                delay(25L)
                fakeClockMs += 250L
            }
            delay(25L)
            client.recordVirtualSocketWriteForTest(bytes = 80_000L, isKeyframe = true)
            repeat(7) {
                delay(30L)
                fakeClockMs += 500L
                client.recordVirtualSocketWriteForTest(bytes = 50_000L, isKeyframe = false)
            }
            while (client.streamState.value != StreamState.LIVE) {
                delay(20L)
                fakeClockMs += 100L
            }
        }

        assertEquals(StreamState.LIVE, client.streamState.value)
        assertEquals("Connected", client.reconnectStatus.value.justReconnectedMessage)
        assertFalse(client.reconnectStatus.value.isReconnecting)
        client.stopPublishingAndAwait()
    }

    @Test
    fun keyframeWaitWatchdog_requestsEvery1s_forcesReconnectAt6s_andSuppressesDuringReconnectConfirm() {
        var fakeClockMs = 5_000L
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        client.connectAttemptOverrideForTest = { _, _, _ -> true }
        val keyframeRequests = AtomicInteger(0)
        client.onRequestKeyframe = { keyframeRequests.incrementAndGet() }

        client.markPublishedForTest()
        // Trigger congestion drop so waitingForNextKeyframeAfterDrop = true (2500ms > MAX_QUEUE_SPAN_MS)
        client.enqueueOutgoingPacket(RtmpClient.OutgoingPacket(6, 9, 1, ByteArray(100), timestamp = 100, isKeyframe = true, isVideo = true))
        client.enqueueOutgoingPacket(RtmpClient.OutgoingPacket(6, 9, 1, ByteArray(100), timestamp = 2700, isKeyframe = false, isVideo = true))
        assertTrue(client.isWaitingForKeyframeAfterDrop())

        // While awaitingReconnectConfirm == true, Keyframe timeout must be suppressed even past 6s
        val awaitingField = RtmpClient::class.java.getDeclaredField("awaitingReconnectConfirm").apply { isAccessible = true }
        awaitingField.setBoolean(client, true)
        fakeClockMs += 7_000L
        assertEquals(RtmpClient.WatchdogAction.NONE, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 1))
        assertEquals(StreamState.LIVE, client.streamState.value)
        awaitingField.setBoolean(client, false)

        // Now after confirm ends, tick every 1s -> requests keyframe and does NOT trigger at 4s (timeout is 6s)
        assertEquals(RtmpClient.WatchdogAction.NONE, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 1))
        fakeClockMs += 1_000L
        assertEquals(RtmpClient.WatchdogAction.NONE, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 1))
        fakeClockMs += 3_000L
        assertEquals(RtmpClient.WatchdogAction.NONE, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 1))
        assertTrue(keyframeRequests.get() >= 3)

        // At +6s total wait -> forces reconnect with Keyframe timeout
        fakeClockMs += 2_000L
        val action = client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 1)
        assertEquals(RtmpClient.WatchdogAction.RECONNECT_KEYFRAME_TIMEOUT, action)
        assertEquals(StreamState.RECONNECTING, client.streamState.value)
        client.stopPublishing()
    }

    @Test
    fun socketNoSendProgressWatchdog_triggersReconnectAt6sWhenQueueNonEmpty() {
        var fakeClockMs = 1_000L
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        client.connectAttemptOverrideForTest = { _, _, _ -> true }
        client.markPublishedForTest()
        client.recordVirtualSocketWriteForTest(bytes = 2048L, isKeyframe = false)

        // Initial baseline
        assertEquals(RtmpClient.WatchdogAction.NONE, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 4))
        // 5s with no byte progress -> still NONE
        fakeClockMs += 5_000L
        assertEquals(RtmpClient.WatchdogAction.NONE, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 4))
        // 6s total with queue > 0 and no socket bytes sent -> RECONNECT_NO_SEND_PROGRESS
        fakeClockMs += 1_000L
        assertEquals(
            RtmpClient.WatchdogAction.RECONNECT_NO_SEND_PROGRESS,
            client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 4)
        )
        assertEquals(StreamState.RECONNECTING, client.streamState.value)
        assertEquals("No send progress", client.reconnectStatus.value.lastDisconnectReason)
        client.stopPublishing()
    }

    @Test
    fun networkAndSessionTimeouts_doNotTriggerPipelineRestart_whileThreePipelineStallsDo(): Unit = runBlocking {
        var fakeClockMs = 1_000L
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        client.jitterMillisProvider = { 0L }
        client.establishSessionTimeoutMsForTest = 120L

        val attempts = AtomicInteger(0)
        val pipelineRestarts = AtomicInteger(0)
        client.realSessionBlockOverrideForTest = {
            attempts.incrementAndGet()
            delay(5_000L) // times out with "RTMP session setup timed out" -> network/setup error, NOT pipeline stall
            true to null
        }
        client.onPipelineRestartRequired = {
            pipelineRestarts.incrementAndGet()
        }

        client.markPublishedForTest()
        client.onConnectionLost("Connection timed out")

        withTimeout(15_000L) {
            while (attempts.get() < 3) {
                delay(40L)
                fakeClockMs += 500L
            }
        }
        delay(250L)
        assertEquals("Network/setup timeouts must NEVER restart encoders", 0, pipelineRestarts.get())
        assertFalse(StreamDiagnosticLogger.exportLogText().contains("PIPELINE_RESTART"))
        client.stopPublishing()

        // Now simulate 3 consecutive pipeline/confirm stalls -> MUST trigger PIPELINE_RESTART
        StreamDiagnosticLogger.clear()
        val pipeClient = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        pipeClient.jitterMillisProvider = { 0L }
        val pipeAttempts = AtomicInteger(0)
        val pipeRestarts = AtomicInteger(0)
        pipeClient.realSessionBlockOverrideForTest = {
            pipeAttempts.incrementAndGet()
            false to "Reconnect confirm failed (No keyframe or socket send progress)"
        }
        pipeClient.onPipelineRestartRequired = {
            pipeRestarts.incrementAndGet()
        }
        pipeClient.markPublishedForTest()
        pipeClient.onConnectionLost("No send progress")

        withTimeout(15_000L) {
            while (pipeRestarts.get() < 1) {
                delay(40L)
                fakeClockMs += 500L
            }
        }
        assertTrue(pipeAttempts.get() >= 3)
        assertEquals(1, pipeRestarts.get())
        assertTrue(StreamDiagnosticLogger.exportLogText().contains("PIPELINE_RESTART"))
        pipeClient.stopPublishing()
    }

    @Test
    fun offlineReconnect_waitsForNetworkReturnInsteadOfRestartingOrBusySpinning(): Unit = runBlocking {
        var fakeClockMs = 1_000L
        var networkOnline = false
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        client.jitterMillisProvider = { 0L }
        client.isNetworkAvailableProvider = { networkOnline }

        val attempts = AtomicInteger(0)
        val restarts = AtomicInteger(0)
        client.connectAttemptOverrideForTest = { _, _, _ ->
            attempts.incrementAndGet()
            true
        }
        client.onPipelineRestartRequired = { restarts.incrementAndGet() }

        client.markPublishedForTest()
        client.onConnectionLost("Connection timed out")
        delay(250L)

        // While offline, must wait without connecting or restarting encoders
        assertEquals(0, attempts.get())
        assertEquals(0, restarts.get())

        // Network returns -> wakes up immediately and reconnects (confirm writes bypass wait)
        networkOnline = true
        client.onNetworkAvailable(null, isNewNetwork = true)
        withTimeout(3_000L) {
            while (attempts.get() < 1) {
                delay(20L)
            }
        }
        assertTrue(attempts.get() >= 1)
        assertEquals(0, restarts.get())
        client.stopPublishing()
    }

    @Test
    fun videoEncoderStall5sRequestsKeyframe_and8sRestartsEncoderPreservingPts() {
        var fakeNanos = 10_000L * 1_000_000L
        val engine = RtmpStreamEngine.getInstance(context)
        engine.rtmpClient.connectAttemptOverrideForTest = { _, _, _ -> true }
        engine.rtmpClient.markPublishedForTest()

        val encoder = VideoEncoder(
            width = 1280,
            height = 720,
            fps = 30,
            bitrateKbps = 3500,
            rtmpClient = engine.rtmpClient,
            elapsedRealtimeNanosProvider = { fakeNanos },
            nanoTimeProvider = { fakeNanos }
        )
        encoder.setStreamStartTime(fakeNanos, initialLastPtsMs = 4500L)
        encoder.markEncodedFrameForTest(nowMs = 10_000L)
        engine.setVideoEncoderForTest(encoder)

        var recreatedPts = -1L
        engine.encoderRecreateOverrideForTest = { _, savedPtsMs ->
            recreatedPts = savedPtsMs
            true
        }

        // Healthy at +4000ms
        assertEquals("HEALTHY", engine.evaluateEncoderStallTick(nowElapsedMs = 14_000L))
        // 5000ms stall -> requests keyframe
        assertEquals("KEYFRAME_REQUESTED", engine.evaluateEncoderStallTick(nowElapsedMs = 15_000L))
        assertEquals(1, engine.encoderKeyframeReqCountForTest)
        assertEquals(0, engine.encoderRestartCountForTest)

        // +3000ms later (8000ms stall total) -> restarts VideoEncoder preserving PTS
        assertEquals("ENCODER_RESTARTED", engine.evaluateEncoderStallTick(nowElapsedMs = 18_000L))
        assertEquals(1, engine.encoderRestartCountForTest)
        assertEquals(4500L, recreatedPts)
        assertTrue(StreamDiagnosticLogger.exportLogText().contains("ENCODER_RESTART"))
    }

    @Test
    fun captureStall5s_rePushesLastValidScreenFrame() {
        val engine = RtmpStreamEngine.getInstance(context)
        engine.rtmpClient.markPublishedForTest()
        engine.setPaused(false)
        engine.setHoldScreenFrame(false)
        engine.setActiveSources(
            listOf(
                SourceEntity(
                    id = 1L,
                    sceneId = 1L,
                    sourceType = SourceType.SCREEN,
                    sourceName = "Screen",
                    isVisible = true
                )
            )
        )

        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        engine.compositor.updateScreenFrame(bmp)
        val baselineRepush = engine.compositor.getScreenFrameRepushCountForTest()
        engine.setLastScreenCaptureElapsedForTest(10_000L)

        assertFalse(engine.evaluateCaptureStallTick(nowElapsedMs = 14_500L))
        assertTrue(engine.evaluateCaptureStallTick(nowElapsedMs = 15_000L))
        assertEquals(baselineRepush + 1, engine.compositor.getScreenFrameRepushCountForTest())
        assertTrue(StreamDiagnosticLogger.exportLogText().contains("Capture stall 5s"))
        bmp.recycle()
    }

    @Test
    fun liveStreamService_holdsLocksDuringReconnectingAndPaused_andReleasesOnIdle() {
        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()
        val engine = RtmpStreamEngine.getInstance(context)

        engine.rtmpClient.markPublishedForTest()
        engine.rtmpClient.setPausedState(true)
        assertEquals(StreamState.PAUSED, engine.rtmpClient.streamState.value)

        // Explicit acquire/release cycle for PAUSED & RECONNECTING
        service.acquireLocks()
        assertTrue(service.areLocksHeldForTest())

        engine.rtmpClient.onConnectionLost("Test disconnect")
        assertEquals(StreamState.RECONNECTING, engine.rtmpClient.streamState.value)
        assertTrue(service.areLocksHeldForTest())

        engine.rtmpClient.stopPublishing()
        service.releaseLocks()
        assertFalse(service.areLocksHeldForTest())
        controller.destroy()
    }

    @Test
    fun thermalAdaptiveScaling_stepsBitrateAndFps60To30OnSevere_restoresOnCooldown_andExposesInRemoteAndCrashLog() {
        val engine = RtmpStreamEngine.getInstance(context)
        engine.updateCanvasSizeFromProfile(testProfile(fps = 60, bitrateKbps = 6000))

        // Moderate thermal -> Phone is hot, 720p cap, 75% bitrate, 60fps kept
        engine.handleThermalStatusChanged(PowerManager.THERMAL_STATUS_MODERATE)
        assertEquals(ThermalPerfLevel.MODERATE, engine.getThermalPerfLevel())
        assertTrue(engine.thermalWarning.value?.contains("Phone is hot") == true)
        assertEquals(60, engine.getEffectiveTargetFps())
        assertTrue(engine.videoPlayerManager.isEffective720pCapActive())

        // Severe thermal -> drops FPS 60 -> 30 without stopping stream, Phone is hot
        engine.handleThermalStatusChanged(PowerManager.THERMAL_STATUS_SEVERE)
        assertEquals(ThermalPerfLevel.THROTTLED, engine.getThermalPerfLevel())
        assertEquals(30, engine.getEffectiveTargetFps())
        assertTrue(engine.thermalWarning.value?.contains("Phone is hot") == true)

        // Verify /api/info payload & Remote HTML contain thermal warning & updated fps/perfLevel
        val server = RemoteControlServer(context, 8080, { "test" }, { false })
        val infoJson = server.buildInfoPayloadJson()
        assertEquals(30, infoJson.getJSONObject("fps").getInt("target"))
        assertEquals("throttled", infoJson.getString("perfLevel"))
        assertEquals("Phone is hot", infoJson.getJSONObject("thermal").getString("warning"))
        assertTrue(buildRemoteControlHtml().contains("thWarn"))

        // Cool down -> restores 60fps & clears warning
        engine.handleThermalStatusChanged(PowerManager.THERMAL_STATUS_NONE)
        assertEquals(ThermalPerfLevel.NORMAL, engine.getThermalPerfLevel())
        assertEquals(60, engine.getEffectiveTargetFps())
        assertNull(engine.thermalWarning.value)
        assertFalse(engine.videoPlayerManager.isEffective720pCapActive())
    }

    @Test
    fun diagnosticLogger_45MinRetention_redactsUrlAndStreamKey_andAppearsInCrashReportAndSettingsCopy() {
        val t0 = 1_000_000L
        StreamDiagnosticLogger.wallTimeProvider = { t0 }
        StreamDiagnosticLogger.logEvent(
            "CONNECTION_LOST",
            "failed rtmp://a.rtmp.youtube.com/live2/secret-key-999 stream_key=my_secret_123"
        )
        StreamDiagnosticLogger.logSample(
            state = StreamState.LIVE,
            bytesSent = 123_456L,
            bitrateKbps = 4500,
            queueSize = 2,
            queueSpanMs = 120L,
            encodedFps = 60,
            droppedFrames = 0,
            waitingForNextKeyframe = false,
            reconnectAttempt = 0,
            networkType = "WiFi",
            thermalStatus = "normal",
            batteryTempC = 37.2,
            freeMemMb = 512L
        )

        // Advance 46 minutes -> old entries must be pruned cleanly when next sample logs
        StreamDiagnosticLogger.wallTimeProvider = { t0 + (46L * 60_000L) }
        StreamDiagnosticLogger.logEvent("CONNECTED", "after 46m")

        val exported = StreamDiagnosticLogger.exportLogText()
        assertFalse("Must prune >45 min entries", exported.contains("bytes=123456"))
        assertTrue("Must retain recent entries", exported.contains("CONNECTED"))

        // Verify redaction on sensitive text
        StreamDiagnosticLogger.logEvent(
            "ERROR",
            "host=rtmp://ingest.twitch.tv/app/live_123456789?auth=abc stream_key=supersecret"
        )
        val sanitizedExport = StreamDiagnosticLogger.exportLogText()
        assertFalse(sanitizedExport.contains("live_123456789"))
        assertFalse(sanitizedExport.contains("supersecret"))

        // Verify CrashReportManager includes recent stream diagnostic lines & redacts secrets
        val report = CrashReportManager.buildUncaughtReportText(
            context = context,
            thread = Thread.currentThread(),
            throwable = RuntimeException("Crash connecting to rtmp://a.rtmp.youtube.com/live2/my-key"),
            timestampMs = t0 + (46L * 60_000L)
        )
        assertTrue(report.contains("Stream Diagnostic Log"))
        assertTrue(report.contains("CONNECTED"))
        assertFalse(report.contains("my-key"))

        // Reset clock provider
        StreamDiagnosticLogger.wallTimeProvider = { System.currentTimeMillis() }

        // Settings exposes "Copy stream log" button
        composeRule.setContent {
            GeneralSettingsScreen(isLoading = false, onNavigate = {})
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("RTMP").assertIsDisplayed()
        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("battery_opt_guide_card"))
        composeRule.onNodeWithTag("battery_opt_guide_card").assertIsDisplayed()
        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("developer_settings_card"))
        composeRule.onNodeWithTag("developer_settings_card").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("support_report_card"))
        composeRule.onNodeWithTag("support_report_card").assertIsDisplayed()
        composeRule.onNodeWithTag("share_report_button").assertIsDisplayed()
        composeRule.onNodeWithTag("copy_report_button").assertIsDisplayed()
        composeRule.onNodeWithTag("clear_old_reports_button").assertIsDisplayed()
    }

    @Test
    fun upFrontMediaProjectionCheck_requestsEvenWithoutScreenSources_andReusesActiveProjection() {
        assertTrue(shouldRequestMediaProjectionUpFront(hasActiveProjection = false))
        assertFalse(shouldRequestMediaProjectionUpFront(hasActiveProjection = true))
    }

    @Test
    fun pauseAndResume_transitionsStreamStateWithoutClosingSocket_andFlagsPostResumeStall() {
        val engine = RtmpStreamEngine.getInstance(context)
        engine.rtmpClient.markPublishedForTest()
        engine.rtmpClient.realSocketConnectedOverrideForTest = true
        engine.rtmpClient.connectAttemptOverrideForTest = { _, _, _ -> true }
        engine.rtmpClient.recordVirtualSocketWriteForTest(bytes = 5000L, isKeyframe = true)

        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)

        // Pause keeps RTMP session publishing (never closes socket/encoders) & moves state -> PAUSED
        engine.setPaused(true)
        assertTrue(engine.isPaused.value)
        assertEquals(StreamState.PAUSED, engine.rtmpClient.streamState.value)
        assertTrue(engine.rtmpClient.isSessionPublishing())
        assertTrue(engine.isSessionLive())

        // Resume restores LIVE
        val bytesBeforeResume = engine.rtmpClient.getActualSocketBytesSent()
        engine.setPaused(false)
        assertFalse(engine.isPaused.value)
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)

        // If socket bytes increase after resume -> no reconnect triggered
        engine.rtmpClient.recordVirtualSocketWriteForTest(bytes = 1024L, isKeyframe = false)
        assertFalse(engine.verifyPostResumeProgress(bytesBeforeResume))
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)

        // If socket bytes stall completely for 5s after resume -> triggers reconnect cleanly
        val stalledBytes = engine.rtmpClient.getActualSocketBytesSent()
        assertTrue(engine.verifyPostResumeProgress(stalledBytes))
        assertEquals(StreamState.RECONNECTING, engine.rtmpClient.streamState.value)
        assertEquals("No send progress after resume", engine.rtmpClient.reconnectStatus.value.lastDisconnectReason)
    }

    @Test
    fun pauseAndResume_resetsPacerRebaselinesClock_blocksAbrDuringPause_andRestoresTargetBitrateOnResume() {
        var fakeClockMs = 1_000L
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        val bitrateAdjustments = mutableListOf<Int>()
        client.onBitrateAdjusted = { bitrateAdjustments.add(it) }
        client.setTargetBitrateKbps(videoBitrateKbps = 6000, audioBitrateKbps = 128)
        client.setStreamStartTime(fakeClockMs * 1_000_000L)
        client.markPublishedForTest()

        // Drop ABR under congestion before pause
        fakeClockMs += 2_000L
        val droppedBitrate = client.evaluateAbrOnStatsTick(queueSpanMs = 2_500L, qSize = 20, nowMs = fakeClockMs)
        assertTrue("Expected ABR step-down below 6000, got $droppedBitrate", droppedBitrate < 6000)

        // Pause -> ABR must NOT step down further while paused
        client.setPausedState(true)
        assertEquals(StreamState.PAUSED, client.streamState.value)
        fakeClockMs += 5_000L
        val whilePausedBitrate = client.evaluateAbrOnStatsTick(queueSpanMs = 5_000L, qSize = 50, nowMs = fakeClockMs)
        assertEquals(droppedBitrate, whilePausedBitrate)

        // Advance clock 10s while paused, then Resume -> restores targetBitrateKbps and re-baselines pacer clock
        fakeClockMs += 10_000L
        client.setPausedState(false)
        assertEquals(StreamState.LIVE, client.streamState.value)
        assertEquals(6000, bitrateAdjustments.last())
        assertEquals(6128, client.senderPacer.targetTotalBitrateKbps)
        // A packet timestamped shortly after resume must not be forced into artificial ahead sleep
        assertEquals(0L, client.senderPacer.computeAheadSleepMs(packetTimestampMs = 100L, isHeader = false))
    }

    @Test
    fun watchdog_triggersSenderStuckInPacerReason_andReportClassifiesAsSenderPacerStall() {
        var fakeClockMs = 2_000L
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        client.connectAttemptOverrideForTest = { _, _, _ -> true }
        client.markPublishedForTest()
        client.recordVirtualSocketWriteForTest(bytes = 1024L, isKeyframe = false)

        // Baseline tick
        assertEquals(RtmpClient.WatchdogAction.NONE, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 0))

        // Sender thread stuck in pacer even with empty queue -> triggers "sender stuck in pacer" after 6s
        client.setPacerWaitStartForTest(fakeClockMs * 1_000_000L)
        fakeClockMs += 5_000L
        assertEquals(RtmpClient.WatchdogAction.NONE, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 0))
        fakeClockMs += 1_000L
        assertEquals(RtmpClient.WatchdogAction.RECONNECT_NO_SEND_PROGRESS, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 0))
        assertEquals("sender stuck in pacer", client.reconnectStatus.value.lastDisconnectReason)

        val report = com.zerolag.livestudio.util.SessionReportGenerator.buildReport(context)
        val titles = report.probableCauses.map { it.title }
        assertTrue("Expected Send stalled probable cause, got $titles", titles.contains("Send stalled (sender stuck or server not accepting data)"))
        assertFalse("Pacer stall should not be misclassified as Network drop: $titles", titles.contains("Network drop"))
        client.setPacerWaitStartForTest(0L)
        client.stopPublishing()

        // Also verifies writeInProgress triggers "No send progress" even if qSize == 0
        fakeClockMs = 20_000L
        val client2 = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        client2.connectAttemptOverrideForTest = { _, _, _ -> true }
        client2.markPublishedForTest()
        client2.recordVirtualSocketWriteForTest(bytes = 1024L, isKeyframe = false)
        assertEquals(RtmpClient.WatchdogAction.NONE, client2.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 0))
        client2.setWriteInProgressStartForTest(fakeClockMs * 1_000_000L)
        fakeClockMs += 6_000L
        assertEquals(RtmpClient.WatchdogAction.RECONNECT_NO_SEND_PROGRESS, client2.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 0))
        assertEquals("No send progress", client2.reconnectStatus.value.lastDisconnectReason)
        client2.setWriteInProgressStartForTest(0L)
        client2.stopPublishing()
    }

    @Test
    fun deepReset_triggersAfterThreeConsecutiveNoSendProgressReconnectsIn60s() = runBlocking {
        var fakeClockMs = 10_000L
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        client.jitterMillisProvider = { 0L }
        client.connectAttemptOverrideForTest = { _, _, _ -> true }

        val adjustedBitrates = mutableListOf<Int>()
        val keyframeRequests = AtomicInteger(0)
        client.onBitrateAdjusted = { adjustedBitrates.add(it) }
        client.onRequestKeyframe = { keyframeRequests.incrementAndGet() }

        client.setTargetBitrateKbps(videoBitrateKbps = 5000, audioBitrateKbps = 128)
        client.markPublishedForTest()

        // Lower ABR bitrate first so we can verify deep reset restores it to 5000 Kbps
        fakeClockMs += 2_000L
        assertTrue(client.evaluateAbrOnStatsTick(queueSpanMs = 2_500L, qSize = 20, nowMs = fakeClockMs) < 5000)

        // Simulate 3 "No send progress" / "sender stuck in pacer" reconnect triggers within 60s
        val reasons = listOf("No send progress", "No send progress after resume", "sender stuck in pacer")
        for (idx in reasons.indices) {
            fakeClockMs += 5_000L
            client.onConnectionLost(reasons[idx])
            withTimeout(3000L) {
                while (client.streamState.value != StreamState.LIVE) {
                    delay(20L)
                    fakeClockMs += 200L
                }
            }
        }

        assertEquals(1, client.deepResetCountForTest)
        assertTrue("Expected ABR restored to 5000 Kbps on deep reset, got $adjustedBitrates", adjustedBitrates.contains(5000))
        assertTrue("Expected keyframe requested on deep reset", keyframeRequests.get() >= 1)
        val diagLog = StreamDiagnosticLogger.exportLogText()
        assertTrue("Expected DEEP_RESET in diagnostic log, got:\n$diagLog", diagLog.contains("DEEP_RESET"))
        val report = com.zerolag.livestudio.util.SessionReportGenerator.buildReport(context)
        assertTrue("Expected Deep reset in report timeline:\n${report.fullText}", report.fullText.contains("Deep reset"))
        client.stopPublishing()
    }

    @Test
    fun stopPublishingAndAwait_cancelsReconnectAndNeverEmitsConnectedAfterStop() = runBlocking {
        var fakeClockMs = 1_000L
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        client.jitterMillisProvider = { 0L }
        client.autoReconnectEnabledProvider = { true }

        val sessionStarted = AtomicInteger(0)
        client.realSessionBlockOverrideForTest = {
            sessionStarted.incrementAndGet()
            delay(250L) // simulates handshake/publish completing right as user hits Stop
            true to null
        }

        client.markPublishedForTest()
        client.onConnectionLost("Socket EOF")

        // Skip initial 1s backoff immediately so attempt #1 enters establishRtmpSession
        client.manualReconnect()
        withTimeout(2000L) {
            while (sessionStarted.get() < 1) {
                delay(15L)
                fakeClockMs += 50L
            }
        }

        // Stop while reconnect session setup is still in flight -> must cancel/await and never log CONNECTED or set LIVE
        client.stopPublishingAndAwait()
        delay(300L)

        assertEquals(StreamState.IDLE, client.streamState.value)
        assertNull(client.reconnectStatus.value.justReconnectedMessage)
        assertFalse(client.reconnectStatus.value.isReconnecting)
        val logText = StreamDiagnosticLogger.exportLogText()
        assertFalse("CONNECTED must never be logged after stop:\n$logText", logText.contains("| CONNECTED |"))
    }

    @Test
    fun reconnectMinConfirmBytes_usesGreaterOf50PercentBitrateOver3sOr120Kb() {
        val client = RtmpClient()
        // Very low bitrate (500 kbps): 50% = 250 kbps over 3s = 93,750 B < 120 KB -> must return 120 KB floor
        assertEquals(120L * 1024L, client.computeReconnectMinConfirmBytes(500))
        // Low bitrate (1000 kbps): 50% = 500 kbps over 3s = 187,500 B > 120 KB -> must return 187,500 B
        assertEquals(187_500L, client.computeReconnectMinConfirmBytes(1000))
        // High bitrate (6000 kbps): 50% = 3000 kbps over 3s = 1,125,000 B > 120 KB -> must return 1,125,000 B
        assertEquals(1_125_000L, client.computeReconnectMinConfirmBytes(6000))
    }

    @Test
    fun stalledStateAfter6sNoBytes_cbrFallback_andSettingsBitrateModeOption() = runBlocking {
        var fakeClockMs = 5_000L
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        client.connectAttemptOverrideForTest = { _, _, _ -> true }
        client.markPublishedForTest()
        client.recordVirtualSocketWriteForTest(bytes = 2048L, isKeyframe = true)

        assertEquals(RtmpClient.WatchdogAction.NONE, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 0))
        assertEquals(StreamState.LIVE, client.streamState.value)

        // Advance 6s with 0 byte progress (even with empty queue) -> state must switch from LIVE to STALLED
        fakeClockMs += 6_000L
        assertEquals(RtmpClient.WatchdogAction.NONE, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 0))
        assertEquals(StreamState.STALLED, client.streamState.value)

        // When socket bytes resume -> state recovers back to LIVE
        client.recordVirtualSocketWriteForTest(bytes = 4096L, isKeyframe = false)
        fakeClockMs += 1_000L
        assertEquals(RtmpClient.WatchdogAction.NONE, client.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 0))
        assertEquals(StreamState.LIVE, client.streamState.value)
        client.stopPublishing()

        // Verify CBR resolution + VBR fallback helper
        assertEquals(
            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR to false,
            VideoEncoder.resolveBitrateMode(StudioPreferences.VIDEO_BITRATE_MODE_CBR) { true }
        )
        assertEquals(
            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR to true,
            VideoEncoder.resolveBitrateMode(StudioPreferences.VIDEO_BITRATE_MODE_CBR) { false }
        )
        assertEquals(
            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR to false,
            VideoEncoder.resolveBitrateMode(StudioPreferences.VIDEO_BITRATE_MODE_VBR) { true }
        )

        // Verify StudioPreferences default CBR and Settings Bitrate Mode selector UI
        val prefs = StudioPreferences(context)
        prefs.setVideoBitrateMode(StudioPreferences.VIDEO_BITRATE_MODE_CBR)
        assertEquals(StudioPreferences.VIDEO_BITRATE_MODE_CBR, prefs.getVideoBitrateModeSync())

        composeRule.setContent {
            GeneralSettingsScreen(isLoading = false, onNavigate = {})
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("video_bitrate_mode_card"))
        composeRule.onNodeWithTag("bitrate_mode_option_CBR").assertIsDisplayed()
        composeRule.onNodeWithTag("bitrate_mode_option_VBR").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(StudioPreferences.VIDEO_BITRATE_MODE_VBR, prefs.getVideoBitrateModeSync())
        prefs.setVideoBitrateMode(StudioPreferences.VIDEO_BITRATE_MODE_CBR)
    }

    @Test
    fun wifiToMobile_capsBitrateAt4000AndFpsAt30_andMobileToWifiRestoresAfterDelay(): Unit = runBlocking {
        StreamDiagnosticLogger.clear()
        val engine = RtmpStreamEngine.getInstance(context)
        val encoder = VideoEncoder(
            width = 1920,
            height = 1080,
            fps = 60,
            bitrateKbps = 6500,
            rtmpClient = engine.rtmpClient
        )
        engine.setVideoEncoderForTest(encoder)
        engine.updateCanvasSizeFromProfile(testProfile(fps = 60, bitrateKbps = 6500))
        engine.rtmpClient.markPublishedForTest()
        engine.wifiRestoreDelayMsForTest = 60L

        // Start on WiFi -> switch to Mobile -> immediate cap <= 4000 kbps & fps <= 30 + UI notice
        engine.handleTransportTypeChanged("WiFi")
        engine.handleTransportTypeChanged("Mobile")

        assertTrue("Bitrate should drop to <= 4000", encoder.bitrateHistoryForTest.last() <= 4000)
        assertEquals(30, engine.getEffectiveTargetFps())
        assertEquals("Switched to mobile data, bitrate lowered", engine.networkPolicyNotice.value)
        assertTrue(StreamDiagnosticLogger.exportLogText().contains("NETWORK_BITRATE_POLICY"))

        // Switch back to WiFi -> waits delay then restores original 6500 kbps & 60 fps
        engine.handleTransportTypeChanged("WiFi")
        delay(150L)
        assertEquals(6500, encoder.bitrateHistoryForTest.last())
        assertEquals(60, engine.getEffectiveTargetFps())

        engine.rtmpClient.stopPublishing()
    }

    @Test
    fun postReconnectVideoDrop5sWithActiveAudio_triggersVideoRecover_andSplitsSocketBytesAndDropReasons() {
        StreamDiagnosticLogger.clear()
        var fakeClockMs = 10_000L
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        client.connectAttemptOverrideForTest = { _, _, _ -> true }
        client.markReconnectedForTest(fakeClockMs)

        val keyframeRequests = AtomicInteger(0)
        client.onRequestKeyframe = { keyframeRequests.incrementAndGet() }

        // Split video & audio bytes tracking + drop reason counters
        client.recordVirtualSocketWriteForTest(bytes = 4000L, isKeyframe = true, isVideo = true, isAudio = false)
        client.recordVirtualSocketWriteForTest(bytes = 1200L, isKeyframe = false, isVideo = false, isAudio = true)
        assertEquals(4000L, client.getActualSocketVideoBytesSent())
        assertEquals(1200L, client.getActualSocketAudioBytesSent())

        client.recordFrameDrop(RtmpClient.VideoDropReason.QUEUE_SPAN)
        client.recordFrameDrop(RtmpClient.VideoDropReason.QUEUE_CAPACITY)
        client.recordFrameDrop(RtmpClient.VideoDropReason.WAITING_KEYFRAME)
        val breakdown = client.getVideoDropBreakdown()
        assertEquals(1, breakdown.queueSpan)
        assertEquals(1, breakdown.queueCapacity)
        assertEquals(1, breakdown.waitingKeyframe)

        // Simulate continuous video drops for 5s while audio keeps writing -> triggers VIDEO_RECOVER
        assertFalse(client.evaluatePostReconnectVideoRecoverTick(nowMs = fakeClockMs))
        fakeClockMs += 5_000L
        client.recordVirtualSocketWriteForTest(bytes = 800L, isKeyframe = false, isVideo = false, isAudio = true)
        client.recordFrameDrop(RtmpClient.VideoDropReason.WAITING_KEYFRAME)
        assertTrue(client.evaluatePostReconnectVideoRecoverTick(nowMs = fakeClockMs))
        assertTrue(keyframeRequests.get() >= 1)
        assertTrue(StreamDiagnosticLogger.exportLogText().contains("VIDEO_RECOVER"))

        client.stopPublishing()
    }

    @Test
    fun smoothResumeBitrateRamp_ramps50To100PercentAndRequestsOneKeyframe(): Unit = runBlocking {
        val engine = RtmpStreamEngine.getInstance(context)
        val encoder = VideoEncoder(
            width = 1280,
            height = 720,
            fps = 60,
            bitrateKbps = 6000,
            rtmpClient = engine.rtmpClient
        )
        engine.setVideoEncoderForTest(encoder)
        engine.updateCanvasSizeFromProfile(testProfile(fps = 60, bitrateKbps = 6000))
        engine.resumeRampStepDelayMsForTest = 10L
        engine.rtmpClient.markPublishedForTest()

        engine.setPaused(true)
        encoder.bitrateHistoryForTest.clear()
        encoder.keyframeRequestCountForTest.set(0)
        engine.setPaused(false)

        delay(220L)
        val history = encoder.bitrateHistoryForTest.toList()
        assertTrue("Expected ramp starting near 50% (3000kbps), got $history", history.isNotEmpty() && history.first() in 2900..3100)
        assertEquals(6000, history.last())
        assertTrue("Expected progressive steps, got $history", history.size >= 5)
        assertEquals(1, encoder.keyframeRequestCountForTest.get())

        engine.rtmpClient.stopPublishing()
    }

    @Test
    fun reconnectSocketTeardown_setsSoLingerZeroClosesAndEnforces1500msSessionReleaseGap() = runBlocking {
        val client = RtmpClient()
        var lingerEnabled: Boolean? = null
        var lingerTimeout: Int? = null
        var socketClosed = false
        val fakeSocket = object : java.net.Socket() {
            override fun setSoLinger(on: Boolean, linger: Int) {
                lingerEnabled = on
                lingerTimeout = linger
            }

            override fun close() {
                socketClosed = true
            }
        }
        val socketField = RtmpClient::class.java.getDeclaredField("socket").apply { isAccessible = true }
        socketField.set(client, fakeSocket)

        val startMs = System.currentTimeMillis()
        client.ensureReconnectSocketClosedAndCooldown(isReconnect = true)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals(true, lingerEnabled)
        assertEquals(0, lingerTimeout)
        assertTrue("Old socket must be closed cleanly before reconnect", socketClosed)
        assertNull(socketField.get(client))
        assertTrue("Expected >= 1450ms session release cooldown after dead socket close, got ${elapsedMs}ms", elapsedMs >= 1450L)
    }

    @Test
    fun reconnectSafeBitrate_lowersTo50PercentBeforeKeyframe_holds5sAfterConfirm_andRamps15PercentEvery3sWhenHealthy() = runBlocking {
        var fakeClockMs = 10_000L
        val engine = RtmpStreamEngine.getInstance(context)
        val client = RtmpClient(elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L })
        val encoder = VideoEncoder(
            width = 1920,
            height = 1080,
            fps = 60,
            bitrateKbps = 10_500,
            rtmpClient = client,
            elapsedRealtimeNanosProvider = { fakeClockMs * 1_000_000L },
            nanoTimeProvider = { fakeClockMs * 1_000_000L }
        )
        engine.setVideoEncoderForTest(encoder)

        val eventOrder = mutableListOf<String>()
        client.onBitrateAdjusted = { kbps ->
            eventOrder.add("BITRATE:$kbps")
            engine.applyAdjustedVideoBitrate(kbps)
        }
        client.onRequestKeyframe = {
            eventOrder.add("KEYFRAME:${encoder.getCurrentBitrateKbps()}")
            encoder.requestKeyFrame()
        }

        // Verify 50% clamp floor at 2500 kbps for 4000 kbps, and 5250 kbps for 10500 kbps
        assertEquals(2500, client.computeReconnectSafeBitrateKbps(4000))
        assertEquals(5250, client.computeReconnectSafeBitrateKbps(10_500))

        client.setTargetBitrateKbps(videoBitrateKbps = 10_500, audioBitrateKbps = 128)
        client.connectAttemptOverrideForTest = { _, _, _ -> true }
        client.markPublishedForTest()
        client.jitterMillisProvider = { 0L }

        client.onConnectionLost("Socket write error")
        fakeClockMs += 1_100L
        withTimeout(3_000L) {
            while (client.streamState.value != StreamState.LIVE) {
                delay(20L)
            }
        }

        // Bitrate MUST drop to 5250 kbps BEFORE requesting the reconnect keyframe
        val bitrateIdx = eventOrder.indexOf("BITRATE:5250")
        val keyframeIdx = eventOrder.indexOfFirst { it.startsWith("KEYFRAME:") }
        assertTrue("Expected BITRATE:5250 before KEYFRAME in $eventOrder", bitrateIdx in 0 until keyframeIdx)
        assertEquals("KEYFRAME:5250", eventOrder[keyframeIdx])
        assertEquals(5250, client.getCurrentBitrateSettingKbps())
        assertEquals(5250, encoder.getCurrentBitrateKbps())

        // While awaitingReconnectConfirm is true, sendVideoData & sendAudioData must still flow to sendQueue (not reconnectBuffer)
        val awaitingField = RtmpClient::class.java.getDeclaredField("awaitingReconnectConfirm").apply { isAccessible = true }
        awaitingField.setBoolean(client, true)
        client.sendAvcHeader(byteArrayOf(0x67, 0x42, 0x00, 0x1E), byteArrayOf(0x68, 0xCE.toByte()))
        client.sendAacHeader(44100, 2)
        val isSenderRunningField = RtmpClient::class.java.getDeclaredField("isSenderRunning").apply { isAccessible = true }
        isSenderRunningField.setBoolean(client, true)
        client.sendVideoData(byteArrayOf(1, 2, 3), timestampMs = 33L, isKeyframe = true)
        client.sendAudioData(byteArrayOf(4, 5), timestampMs = 33L)
        assertTrue("Packets during awaitingReconnectConfirm must go to sendQueue", client.drainQueueSnapshotForTest().any { !it.isHeader })
        assertTrue("Packets during awaitingReconnectConfirm must not get trapped in reconnectBuffer", client.drainReconnectBufferSnapshotForTest().isEmpty())
        // During awaitingReconnectConfirm, bitrate stays at 5250
        assertEquals(5250, client.evaluateAbrOnStatsTick(queueSpanMs = 0L, qSize = 0, nowMs = fakeClockMs + 6_000L))
        awaitingField.setBoolean(client, false)
        isSenderRunningField.setBoolean(client, false)

        // Hold 5250 kbps for first 5s after lastReconnectConfirmedAtMs
        val confirmedAtField = RtmpClient::class.java.getDeclaredField("lastReconnectConfirmedAtMs").apply { isAccessible = true }
        val confirmMs = confirmedAtField.getLong(client)
        assertTrue(confirmMs > 0L)
        assertEquals(5250, client.evaluateAbrOnStatsTick(queueSpanMs = 0L, qSize = 0, nowMs = confirmMs + 2_000L))
        assertEquals(5250, client.evaluateAbrOnStatsTick(queueSpanMs = 0L, qSize = 0, nowMs = confirmMs + 4_999L))

        // Unhealthy queue (qSize >= 15) blocks ramp-up after 5s
        assertTrue(client.evaluateAbrOnStatsTick(queueSpanMs = 0L, qSize = 15, nowMs = confirmMs + 5_000L) <= 5250)

        // Healthy queue (qSize < 15) after 3s cooldown ramps +15% every 3s up to 10500
        var t = confirmMs + 8_000L
        val step1 = client.evaluateAbrOnStatsTick(queueSpanMs = 0L, qSize = 4, nowMs = t)
        assertEquals(6038, step1) // 5250 * 1.15
        // Within 3s -> holds
        assertEquals(6038, client.evaluateAbrOnStatsTick(queueSpanMs = 0L, qSize = 4, nowMs = t + 2_000L))
        t += 3_000L
        val step2 = client.evaluateAbrOnStatsTick(queueSpanMs = 0L, qSize = 2, nowMs = t)
        assertEquals(6944, step2) // 6038 * 1.15
        repeat(4) {
            t += 3_000L
            client.evaluateAbrOnStatsTick(queueSpanMs = 0L, qSize = 0, nowMs = t)
        }
        assertEquals(10_500, client.getCurrentBitrateSettingKbps())
        assertEquals(10_500, encoder.getCurrentBitrateKbps())
        assertFalse(client.isReconnectBitrateRecoveryActive())

        client.stopPublishing()
    }
}
