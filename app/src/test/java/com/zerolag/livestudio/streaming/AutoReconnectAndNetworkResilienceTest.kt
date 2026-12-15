package com.zerolag.livestudio.streaming

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.net.Network
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.encoder.AudioEncoder
import com.zerolag.livestudio.streaming.encoder.VideoEncoder
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.rtmp.RtmpClient
import com.zerolag.livestudio.streaming.service.FloatingControlManager
import com.zerolag.livestudio.streaming.service.LiveStreamService
import com.zerolag.livestudio.streaming.service.buildRemoteControlHtml
import com.zerolag.livestudio.util.formatDowntimeMs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutoReconnectAndNetworkResilienceTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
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

    @Test
    fun exponentialBackoffWithJitter_follows1s2s4s8s15sMaxSchedule() {
        val client = RtmpClient { 1_000_000_000L }.apply {
            jitterMillisProvider = { 250L }
        }
        assertEquals(1250L, client.computeReconnectDelayMs(1))
        assertEquals(2250L, client.computeReconnectDelayMs(2))
        assertEquals(4250L, client.computeReconnectDelayMs(3))
        assertEquals(8250L, client.computeReconnectDelayMs(4))
        assertEquals(15250L, client.computeReconnectDelayMs(5))
        assertEquals(15250L, client.computeReconnectDelayMs(8))

        // Jitter clamped within 0..500ms
        assertEquals(1000L, client.computeReconnectDelayMs(1, jitterMs = -10L))
        assertEquals(1500L, client.computeReconnectDelayMs(1, jitterMs = 999L))
    }

    @Test
    fun autoReconnect_alwaysStartsReconnectLoopWithoutStoppingOnConnectionLost(): Unit = runBlocking {
        val elapsedNs = AtomicLong(1_000_000_000L)
        val attempts = AtomicInteger(0)
        val client = RtmpClient { elapsedNs.get() }.apply {
            jitterMillisProvider = { 0L }
        }
        client.autoReconnectEnabledProvider = { false }
        client.connectAttemptOverrideForTest = { _, _, _ ->
            attempts.incrementAndGet() >= 1
        }
        client.markPublishedForTest()

        client.onConnectionLost("Socket EOF")

        assertEquals(StreamState.RECONNECTING, client.streamState.value)
        assertTrue(client.reconnectStatus.value.isReconnecting)
        assertEquals("Socket EOF", client.diagnostics.value.lastDisconnectReason)
        withTimeout(3000L) {
            while (client.streamState.value != StreamState.LIVE) {
                delay(25L)
            }
        }
        assertTrue(attempts.get() >= 1)
        client.stopPublishing()
    }

    @Test
    fun autoReconnectOn_retriesRequestsKeyframeClearsStaleBufferRebasesClocksToZeroAndRecovers(): Unit = runBlocking {
        val elapsedNs = AtomicLong(10_000_000_000L)
        val monoNs = AtomicLong(10_000_000_000L)
        val client = RtmpClient { elapsedNs.get() }.apply {
            jitterMillisProvider = { 0L }
        }
        val videoEncoder = VideoEncoder(
            rtmpClient = client,
            elapsedRealtimeNanosProvider = { elapsedNs.get() },
            nanoTimeProvider = { monoNs.get() }
        )
        val audioEncoder = AudioEncoder(
            sampleRateHz = 44100,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = client,
            elapsedRealtimeNanosProvider = { elapsedNs.get() },
            nanoTimeProvider = { monoNs.get() }
        )

        var keyframeRequests = 0
        var clockResetCalls = 0
        val attemptCount = AtomicInteger(0)

        client.autoReconnectEnabledProvider = { true }
        client.maxReconnectMinutesProvider = { 15 }
        client.onRequestKeyframe = { keyframeRequests++ }
        client.onReconnectedClockReset = { newStartNs, bufferedOffsetMs ->
            clockResetCalls++
            val vLast = if (bufferedOffsetMs > 0L) bufferedOffsetMs else -1L
            videoEncoder.setStreamStartTime(newStartNs, initialLastPtsMs = vLast)
            audioEncoder.setStreamStartTime(newStartNs, initialOffsetMs = bufferedOffsetMs)
        }

        val initialStartNs = elapsedNs.get()
        client.setStreamStartTime(initialStartNs)
        videoEncoder.setStreamStartTime(initialStartNs)
        audioEncoder.setStreamStartTime(initialStartNs)
        client.sendAvcHeader(byteArrayOf(0x67, 0x42, 0x00, 0x1E), byteArrayOf(0x68, 0xCE.toByte()))
        client.sendAacHeader(44100, 2)
        client.markPublishedForTest()

        client.connectAttemptOverrideForTest = { _, _, _ ->
            attemptCount.incrementAndGet() >= 1
        }

        client.onConnectionLost("Broken pipe")
        assertEquals(StreamState.RECONNECTING, client.streamState.value)
        assertTrue(client.reconnectStatus.value.isReconnecting)

        // While disconnected/RECONNECTING, feed 5s of stale video/audio packets
        client.sendVideoData(byteArrayOf(1), timestampMs = 1000L, isKeyframe = false)
        client.sendAudioData(byteArrayOf(2), timestampMs = 1000L)
        client.sendVideoData(byteArrayOf(1), timestampMs = 2000L, isKeyframe = true)
        client.sendVideoData(byteArrayOf(1), timestampMs = 3000L, isKeyframe = false)
        client.sendAudioData(byteArrayOf(2), timestampMs = 3500L)
        client.sendVideoData(byteArrayOf(1), timestampMs = 4000L, isKeyframe = true)
        client.sendAudioData(byteArrayOf(2), timestampMs = 4500L)
        client.sendVideoData(byteArrayOf(1), timestampMs = 5200L, isKeyframe = false)

        // Simulate 1.2s outage so backoff (1000ms) completes
        elapsedNs.addAndGet(1_200_000_000L)
        monoNs.addAndGet(1_200_000_000L)

        withTimeout(4000L) {
            while (client.streamState.value != StreamState.LIVE) {
                delay(25L)
            }
        }

        assertEquals("Expected single fresh keyframe request on reconnect", 1, keyframeRequests)
        assertTrue("Expected shared clock reset callback", clockResetCalls >= 1)
        assertFalse(client.reconnectStatus.value.isReconnecting)
        assertEquals("Connected", client.reconnectStatus.value.justReconnectedMessage)
        assertEquals(1, client.diagnostics.value.reconnectCount)
        assertEquals("Broken pipe", client.diagnostics.value.lastDisconnectReason)
        assertTrue(client.diagnostics.value.totalDowntimeMs >= 1200L)

        // Stale reconnectBuffer MUST be cleared (no 500KB-1.7MB video burst onto fresh socket);
        // only fresh AVC + AAC sequence headers are queued, and waitingForNextKeyframeAfterDrop == true.
        assertTrue("Stale reconnectBuffer must be cleared on reconnect", client.drainReconnectBufferSnapshotForTest().isEmpty())
        val queued = client.drainQueueSnapshotForTest()
        assertTrue("AVC sequence header must be sent on reconnect", queued.any { it.isHeader && it.messageTypeId == 9 })
        assertTrue("AAC sequence header must be sent on reconnect", queued.any { it.isHeader && it.messageTypeId == 8 })
        assertTrue("Stale pre-reconnect media must not flood new socket", queued.none { !it.isHeader })
        assertTrue("Client must wait for a fresh IDR keyframe after reconnect", client.isWaitingForKeyframeAfterDrop())

        // Non-keyframe right after reconnect is dropped; fresh IDR keyframe clears wait flag
        client.sendVideoData(byteArrayOf(5), timestampMs = 10L, isKeyframe = false)
        assertTrue(client.isWaitingForKeyframeAfterDrop())
        client.sendVideoData(byteArrayOf(6), timestampMs = 33L, isKeyframe = true)
        assertFalse(client.isWaitingForKeyframeAfterDrop())

        // Next video & audio PTS after clock reset must monotonically exceed 0 without jumping backward
        elapsedNs.addAndGet(33_000_000L)
        monoNs.addAndGet(33_000_000L)
        val nextVideoPts = videoEncoder.computeNextVideoPtsMs(monoNs.get() / 1000L, elapsedNs.get(), monoNs.get())
        val nextAudioPts = audioEncoder.computeNextAudioPtsMs(882, false, 0L, 0L, 0L, elapsedNs.get(), monoNs.get())
        assertTrue("Post-reconnect video PTS ($nextVideoPts) must be >= 0", nextVideoPts >= 0L)
        assertTrue("Post-reconnect audio PTS ($nextAudioPts) must be >= 0", nextAudioPts >= 0L)
        client.stopPublishing()
    }

    @Test
    fun networkChange_onLostStartsReconnect_andOnAvailableSkipsBackoffImmediately(): Unit = runBlocking {
        val elapsedNs = AtomicLong(2_000_000_000L)
        val client = RtmpClient { elapsedNs.get() }.apply {
            jitterMillisProvider = { 0L }
        }
        client.autoReconnectEnabledProvider = { true }
        client.maxReconnectMinutesProvider = { 15 }
        client.markPublishedForTest()

        var succeeded = false
        val fakeNewNetwork: Network? = null
        client.connectAttemptOverrideForTest = { _, _, _ ->
            succeeded = true
            true
        }

        // Trigger outage (would wait 1s backoff normally)
        client.onConnectionLost("Network disconnected")
        assertEquals(StreamState.RECONNECTING, client.streamState.value)

        // Immediately signal network became available -> must wake & skip backoff within <500ms!
        client.onNetworkAvailable(fakeNewNetwork, isNewNetwork = true)

        withTimeout(1500L) {
            while (!succeeded || client.streamState.value != StreamState.LIVE) {
                delay(20L)
            }
        }
        assertTrue(succeeded)
        assertEquals(StreamState.LIVE, client.streamState.value)
        client.stopPublishing()
    }

    @Test
    fun reconnectLoop_retriesUnlimitedPastLegacyTimeoutUntilManualStop(): Unit = runBlocking {
        val elapsedNs = AtomicLong(1_000_000_000L)
        val attempts = AtomicInteger(0)
        val client = RtmpClient { elapsedNs.get() }.apply {
            jitterMillisProvider = { 0L }
        }
        client.autoReconnectEnabledProvider = { true }
        client.maxReconnectMinutesProvider = { 5 }
        client.markPublishedForTest()
        client.connectAttemptOverrideForTest = { _, _, _ ->
            attempts.incrementAndGet()
            false
        }

        client.onConnectionLost("Server closed")
        assertEquals(StreamState.RECONNECTING, client.streamState.value)

        // Advance clock past 60 minutes -> reconnect loop must NOT give up
        elapsedNs.addAndGet(60 * 60_000_000_000L)
        withTimeout(5000L) {
            while (attempts.get() < 2) {
                delay(25L)
            }
        }
        assertEquals(StreamState.RECONNECTING, client.streamState.value)
        assertTrue(client.reconnectStatus.value.isReconnecting)

        // Only manual stop terminates reconnecting
        client.stopPublishing()
        assertEquals(StreamState.IDLE, client.streamState.value)
        assertFalse(client.reconnectStatus.value.isReconnecting)
    }

    @Test
    fun slowNetworkAbr_stepsDown60Then40PercentOnOver2sQueue_andRecovers10PercentPer10s() {
        val elapsedNs = AtomicLong(10_000_000_000L)
        val client = RtmpClient { elapsedNs.get() }
        val adjustedBitrates = mutableListOf<Int>()
        client.onBitrateAdjusted = { adjustedBitrates.add(it) }
        client.setTargetBitrateKbps(videoBitrateKbps = 5000, audioBitrateKbps = 128)

        // Queue span > 2000ms triggers immediate drop to 60% = 3000 Kbps
        val afterFirstDrop = client.evaluateAbrOnStatsTick(queueSpanMs = 2400L, qSize = 20, nowMs = 2000L)
        assertEquals(3000, afterFirstDrop)

        // Cooldown respected before 1500ms
        assertEquals(3000, client.evaluateAbrOnStatsTick(queueSpanMs = 2500L, qSize = 20, nowMs = 2500L))

        // Second congestion step after cooldown lowers to 40% min = 2000 Kbps
        val afterSecondDrop = client.evaluateAbrOnStatsTick(queueSpanMs = 2600L, qSize = 25, nowMs = 4000L)
        assertEquals(2000, afterSecondDrop)

        // Does not drop below 40% min
        val floorCheck = client.evaluateAbrOnStatsTick(queueSpanMs = 3000L, qSize = 40, nowMs = 7000L)
        assertEquals(2000, floorCheck)

        // Clear network for 10 consecutive seconds -> +10% step up (2000 * 1.1 = 2200)
        for (sec in 1..9) {
            assertEquals(2000, client.evaluateAbrOnStatsTick(queueSpanMs = 0L, qSize = 0, nowMs = 8000L + sec * 1000L))
        }
        val after10s = client.evaluateAbrOnStatsTick(queueSpanMs = 0L, qSize = 0, nowMs = 18000L)
        assertEquals(2200, after10s)
        assertEquals(listOf(3000, 2000, 2200), adjustedBitrates)
    }

    @Test
    fun settingsDefaultsAndUiStatusInFloatingPanelRemoteHtmlAndDiagnosticsFormatting(): Unit = runBlocking {
        // 1. Always-on defaults & forced persistence
        val prefs = StudioPreferences(context)
        assertTrue("Auto Reconnect must always be ON", prefs.isAutoReconnectEnabledSync())
        assertEquals("Max reconnect time must always be Unlimited (0)", 0, prefs.getMaxReconnectMinutesSync())

        prefs.setAutoReconnectEnabled(false)
        prefs.setMaxReconnectMinutes(30)
        assertTrue(prefs.isAutoReconnectEnabledSync())
        assertEquals(0, prefs.getMaxReconnectMinutesSync())

        // 2. Downtime formatter
        assertEquals("0s", formatDowntimeMs(0L))
        assertEquals("45s", formatDowntimeMs(45_200L))
        assertEquals("2m 5s", formatDowntimeMs(125_000L))

        // 3. Remote Live View HTML contains Reconnecting UI handler
        val html = buildRemoteControlHtml()
        assertTrue(html.contains("Reconnecting"))
        assertTrue(html.contains("s.reconnecting"))

        // 4. Floating panel shows Reconnecting status when engine client is RECONNECTING
        val engine = RtmpStreamEngine.getInstance(context)
        engine.rtmpClient.autoReconnectEnabledProvider = { true }
        engine.rtmpClient.maxReconnectMinutesProvider = { 15 }
        engine.rtmpClient.connectAttemptOverrideForTest = { _, _, _ -> false }
        engine.rtmpClient.markPublishedForTest()
        engine.rtmpClient.onConnectionLost("Test drop")

        val fcm = FloatingControlManager.getInstance(context)
        fcm.openPanelForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val deadline = System.currentTimeMillis() + 2000L
        var hasReconnectingText = false
        while (System.currentTimeMillis() < deadline && !hasReconnectingText) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val textViews = collectAllViews(fcm.getPanelViewForTest()!!).filterIsInstance<TextView>()
            hasReconnectingText = textViews.any { it.visibility == View.VISIBLE && it.text.toString().contains("Reconnecting") }
            if (!hasReconnectingText) delay(25L)
        }
        assertTrue("Floating panel should show Reconnecting status", hasReconnectingText)

        engine.rtmpClient.stopPublishing()
        engine.rtmpClient.connectAttemptOverrideForTest = null
    }
}
