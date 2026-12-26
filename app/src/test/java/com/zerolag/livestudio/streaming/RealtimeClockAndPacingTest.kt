package com.zerolag.livestudio.streaming

import com.zerolag.livestudio.streaming.encoder.AudioEncoder
import com.zerolag.livestudio.streaming.encoder.VideoEncoder
import com.zerolag.livestudio.streaming.rtmp.RtmpClient
import com.zerolag.livestudio.util.StreamDiagnosticLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RealtimeClockAndPacingTest {

    @Test
    fun audioEncoder_usesMonotonicTimestampConvertedToSharedClock_andEnforcesMonotonicity() {
        val elapsedNs = AtomicLong(10_000_000_000L) // 10s boottime
        val monoNs = AtomicLong(2_000_000_000L)     // 2s monotonic (8s deep sleep offset)
        val rtmpClient = RtmpClient { elapsedNs.get() }
        val audioEncoder = AudioEncoder(
            sampleRateHz = 44100,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = rtmpClient,
            elapsedRealtimeNanosProvider = { elapsedNs.get() },
            nanoTimeProvider = { monoNs.get() }
        )

        val streamStartNs = elapsedNs.get()
        audioEncoder.setStreamStartTime(streamStartNs)

        // Advance 20ms on both clocks; AudioTimestamp reports capture at t=15ms in MONOTONIC domain
        elapsedNs.addAndGet(20_000_000L)
        monoNs.addAndGet(20_000_000L)
        val captureMonoNs = 2_015_000_000L
        val pts1 = audioEncoder.computeNextAudioPtsMs(
            samplesInRead = 882,
            hasTimestamp = true,
            tsFramePosition = 882,
            tsNanoTime = captureMonoNs,
            bufferEndFrame = 882,
            nowElapsedNs = elapsedNs.get(),
            nowMonoNs = monoNs.get()
        )
        assertEquals(0L, pts1) // start of 882-sample (20ms) buffer captured ending at +15ms -> ~0ms

        // Next read 20ms later (+40ms wall), timestamp slightly jittered backward -> must still strictly increase
        elapsedNs.addAndGet(20_000_000L)
        monoNs.addAndGet(20_000_000L)
        val pts2 = audioEncoder.computeNextAudioPtsMs(
            samplesInRead = 882,
            hasTimestamp = true,
            tsFramePosition = 1764,
            tsNanoTime = 2_010_000_000L, // backward jitter
            bufferEndFrame = 1764,
            nowElapsedNs = elapsedNs.get(),
            nowMonoNs = monoNs.get()
        )
        assertTrue("Audio PTS must strictly increase ($pts2 > $pts1)", pts2 > pts1)
    }

    @Test
    fun audioEncoder_fallbackSampleCounterSnapsAtOneSecondWhenDriftExceeds40ms() {
        val elapsedNs = AtomicLong(5_000_000_000L)
        val monoNs = AtomicLong(5_000_000_000L)
        val rtmpClient = RtmpClient { elapsedNs.get() }
        val audioEncoder = AudioEncoder(
            sampleRateHz = 44100,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = rtmpClient,
            elapsedRealtimeNanosProvider = { elapsedNs.get() },
            nanoTimeProvider = { monoNs.get() }
        )

        audioEncoder.setStreamStartTime(elapsedNs.get())

        // Simulate 50 reads of 882 samples (~20ms each = 1000ms), while wall clock actually advanced 1100ms (100ms drift > 40ms)
        var lastPts = -1L
        for (i in 1..50) {
            elapsedNs.addAndGet(22_000_000L) // 22ms wall per 20ms samples -> +100ms drift at 1.1s
            monoNs.addAndGet(22_000_000L)
            val pts = audioEncoder.computeNextAudioPtsMs(
                samplesInRead = 882,
                hasTimestamp = false,
                tsFramePosition = 0L,
                tsNanoTime = 0L,
                bufferEndFrame = 0L,
                nowElapsedNs = elapsedNs.get(),
                nowMonoNs = monoNs.get()
            )
            assertTrue("Monotonic audio PTS required ($pts > $lastPts)", pts > lastPts)
            lastPts = pts
        }
        // At 1100ms wall-clock (crossed 1000ms interval with 120ms drift > 40ms), PTS snapped to wall-clock ~1100ms
        assertTrue("Expected audio PTS snapped near 1100ms wall-clock, got $lastPts", lastPts >= 1060L)
    }

    @Test
    fun videoAndAudioEncoders_shareSameMonotonicClockAcrossPauseResumeAndSceneSwitch() {
        val elapsedNs = AtomicLong(50_000_000_000L)
        val monoNs = AtomicLong(30_000_000_000L) // 20s offset between boottime and monotonic
        val rtmpClient = RtmpClient { elapsedNs.get() }

        val videoEncoder = VideoEncoder(
            rtmpClient = rtmpClient,
            elapsedRealtimeNanosProvider = { elapsedNs.get() },
            nanoTimeProvider = { monoNs.get() }
        )
        val audioEncoder = AudioEncoder(
            sampleRateHz = 44100,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = rtmpClient,
            elapsedRealtimeNanosProvider = { elapsedNs.get() },
            nanoTimeProvider = { monoNs.get() }
        )

        val sharedStartNs = elapsedNs.get()
        videoEncoder.setStreamStartTime(sharedStartNs)
        audioEncoder.setStreamStartTime(sharedStartNs)

        // Normal streaming t = 33ms
        elapsedNs.addAndGet(33_000_000L)
        monoNs.addAndGet(33_000_000L)
        val v1 = videoEncoder.computeNextVideoPtsMs(monoNs.get() / 1000L, elapsedNs.get(), monoNs.get())
        val a1 = audioEncoder.computeNextAudioPtsMs(1455, true, 1455, monoNs.get(), 1455, elapsedNs.get(), monoNs.get())
        assertEquals(33L, v1)
        assertTrue("Audio & video on shared clock start near 0-33ms (a1=$a1)", a1 in 0L..40L)

        // Simulate Pause -> 5000ms elapses while silence audio & paused frames keep running
        for (step in 1..150) {
            elapsedNs.addAndGet(33_333_333L)
            monoNs.addAndGet(33_333_333L)
            val v = videoEncoder.computeNextVideoPtsMs(monoNs.get() / 1000L, elapsedNs.get(), monoNs.get())
            assertTrue(v > v1)
        }
        val wallAtResumeMs = (elapsedNs.get() - sharedStartNs) / 1_000_000L

        // Audio overrun/stutter at resume: timestamp lagged by 120ms (>40ms drift) -> snaps cleanly to wall
        val staleAudioMonoNs = monoNs.get() - 120_000_000L
        val aResume = audioEncoder.computeNextAudioPtsMs(
            samplesInRead = 882,
            hasTimestamp = true,
            tsFramePosition = 200_000,
            tsNanoTime = staleAudioMonoNs,
            bufferEndFrame = 200_882,
            nowElapsedNs = elapsedNs.get(),
            nowMonoNs = monoNs.get()
        )
        assertEquals(wallAtResumeMs, aResume)

        // Video scene switch causes encoder surface timestamp backward glitch -> prevented & stays monotonic
        val vLastBeforeGlitch = videoEncoder.computeNextVideoPtsMs(monoNs.get() / 1000L, elapsedNs.get(), monoNs.get())
        val vAfterGlitch = videoEncoder.computeNextVideoPtsMs((monoNs.get() - 500_000_000L) / 1000L, elapsedNs.get(), monoNs.get())
        assertTrue("Video PTS must never go backward after scene switch ($vAfterGlitch > $vLastBeforeGlitch)", vAfterGlitch > vLastBeforeGlitch)
    }

    @Test
    fun senderPacer_sleepsOnlyWhenMoreThan300msAhead_andCapsCatchupAt130PercentBitrate() {
        val elapsedNs = AtomicLong(1_000_000_000L)
        val rtmpClient = RtmpClient { elapsedNs.get() }
        val pacer = rtmpClient.senderPacer
        pacer.reset(elapsedNs.get(), totalBitrateKbps = 1000) // 1000 Kbps -> 1.3x = 1,300 Kbps = 162,500 B/s

        // Packet 250ms ahead -> no pacing sleep needed
        assertEquals(0L, pacer.computeAheadSleepMs(packetTimestampMs = 250L, isHeader = false))

        // Packet 450ms ahead -> sleeps ~150ms to stay within 300ms ahead of wall-clock
        assertEquals(150L, pacer.computeAheadSleepMs(packetTimestampMs = 450L, isHeader = false))

        // Token bucket: drain initial burst, then check wait time enforces <= 1.3x target bitrate
        pacer.consumeTokens(packetBytes = 100_000, isHeader = false)
        val waitMs = pacer.computeTokenBucketWaitMs(packetBytes = 16_250, isHeader = false)
        assertTrue("Expected non-zero token bucket wait when burst depleted, got $waitMs", waitMs > 0L)

        // Advance clock by 1 second (refills 162,500 bytes at 1.3x of 1000 Kbps) -> packet should pass with 0 wait
        elapsedNs.addAndGet(1_000_000_000L)
        assertEquals(0L, pacer.computeTokenBucketWaitMs(packetBytes = 16_250, isHeader = false))
    }

    @Test
    fun tokenBucket_allowsOversizedPacketWithDebt_bypassesKeyframesAndAudio_andCapsWaitAt400ms() {
        StreamDiagnosticLogger.clear()
        val elapsedNs = AtomicLong(10_000_000_000L)
        val rtmpClient = RtmpClient { elapsedNs.get() }
        val pacer = rtmpClient.senderPacer
        pacer.reset(elapsedNs.get(), totalBitrateKbps = 1000) // maxRate=162.5KB/s -> maxBurst=256KB (min burst)

        // Refill completely to maxBurstBytes (256 KB)
        elapsedNs.addAndGet(3_000_000_000L)

        // Packet larger than maxBurstBytes (e.g., 400 KB non-key video) must NOT deadlock -> returns 0ms wait once burst is full
        val oversizedBytes = 400 * 1024
        val waitForOversized = pacer.computeTokenBucketWaitMs(
            packetBytes = oversizedBytes,
            isHeader = false,
            isVideo = true,
            isKeyframe = false
        )
        assertEquals("Oversized packet > maxBurstBytes must pass with 0 wait when bucket >= maxBurstBytes", 0L, waitForOversized)

        // Consuming oversized packet goes into debt rather than stalling
        pacer.consumeTokens(packetBytes = oversizedBytes, isHeader = false, isVideo = true, isKeyframe = false)

        // Even while in debt, keyframes and audio packets bypass the token bucket completely (0ms wait)
        assertEquals(0L, pacer.computeTokenBucketWaitMs(packetBytes = oversizedBytes, isHeader = false, isVideo = true, isKeyframe = true))
        assertEquals(0L, pacer.computeTokenBucketWaitMs(packetBytes = 4096, isHeader = false, isVideo = false, isKeyframe = false))
        pacer.consumeTokens(packetBytes = 50_000, isHeader = false, isVideo = true, isKeyframe = true)
        pacer.consumeTokens(packetBytes = 4096, isHeader = false, isVideo = false, isKeyframe = false)

        // Pacer total wait across ahead-of-wall + token bucket is strictly capped at 400ms and logs "pacer wait capped"
        val bigSlowPacket = RtmpClient.OutgoingPacket(
            csid = 6,
            messageTypeId = 9,
            streamId = 1,
            payload = ByteArray(oversizedBytes),
            timestamp = 5000, // far ahead of wall clock
            isKeyframe = false,
            isVideo = true,
            isHeader = false
        )
        var sleptTotalMs = 0L
        val capped = rtmpClient.pacePacketBeforeSend(
            packet = bigSlowPacket,
            isRunning = { true },
            sleepFn = { ms ->
                sleptTotalMs += ms
                elapsedNs.addAndGet(ms * 1_000_000L)
            }
        )
        assertTrue("Total pacer wait must trigger cap for slow/oversized packet", capped)
        assertTrue("Total pacer sleep must be capped at <= 400ms (got $sleptTotalMs)", sleptTotalMs <= RtmpClient.MAX_PACKET_PACER_WAIT_MS)
        assertEquals(RtmpClient.MAX_PACKET_PACER_WAIT_MS, sleptTotalMs)
        val diagLog = StreamDiagnosticLogger.exportLogText()
        assertTrue("Expected PACER_WAIT_CAPPED in log, got:\n$diagLog", diagLog.contains("pacer wait capped"))
    }

    @Test
    fun queueSpanExceeding2s_dropsOldNonKeyVideoFramesAndSkipsOnlyStaleAudioOver2s() {
        val elapsedNs = AtomicLong(1_000_000_000L)
        val rtmpClient = RtmpClient { elapsedNs.get() }
        rtmpClient.setStreamStartTime(elapsedNs.get())

        fun videoPkt(ts: Int, key: Boolean) = RtmpClient.OutgoingPacket(
            csid = 6, messageTypeId = 9, streamId = 1,
            payload = ByteArray(100), timestamp = ts, isKeyframe = key, isVideo = true, isHeader = false
        )
        fun audioPkt(ts: Int) = RtmpClient.OutgoingPacket(
            csid = 4, messageTypeId = 8, streamId = 1,
            payload = ByteArray(40), timestamp = ts, isKeyframe = false, isVideo = false, isHeader = false
        )

        // Enqueue 0..1900ms of audio and video (keyframe at 0, non-key frames after)
        assertTrue(rtmpClient.enqueueOutgoingPacket(videoPkt(0, key = true)))
        assertTrue(rtmpClient.enqueueOutgoingPacket(audioPkt(0)))
        assertTrue(rtmpClient.enqueueOutgoingPacket(videoPkt(500, key = false)))
        assertTrue(rtmpClient.enqueueOutgoingPacket(audioPkt(500)))
        assertTrue(rtmpClient.enqueueOutgoingPacket(videoPkt(1500, key = false)))
        assertTrue(rtmpClient.enqueueOutgoingPacket(audioPkt(1500)))

        // Packet at 2200ms pushes span > 2000ms (2200 - 0 = 2200ms)
        assertTrue(rtmpClient.enqueueOutgoingPacket(audioPkt(2200)))

        val snapshot = rtmpClient.drainQueueSnapshotForTest()
        // Old non-key video frames and >2s stale video keyframe dropped; stale audio (ts=0, age 2200ms > 2000ms) skipped;
        // Normal audio at ts=500 (age 1700ms), ts=1500 (age 700ms), ts=2200 preserved!
        assertFalse(snapshot.any { it.isVideo && !it.isKeyframe })
        assertFalse(snapshot.any { !it.isVideo && it.timestamp == 0 })
        assertTrue(snapshot.any { !it.isVideo && it.timestamp == 500 })
        assertTrue(snapshot.any { !it.isVideo && it.timestamp == 1500 })
        assertTrue(snapshot.any { !it.isVideo && it.timestamp == 2200 })

        // While waiting for keyframe, non-key video frame is dropped, then next keyframe resumes video
        assertFalse(rtmpClient.enqueueOutgoingPacket(videoPkt(2233, key = false)))
        assertTrue(rtmpClient.enqueueOutgoingPacket(videoPkt(2266, key = true)))
        assertTrue(rtmpClient.enqueueOutgoingPacket(videoPkt(2300, key = false)))
    }

    @Test
    fun rollingFiveSecondRatio_staysNearOneInRealtimeAndFlagsWarningAbove115() {
        val elapsedNs = AtomicLong(10_000_000_000L)
        val rtmpClient = RtmpClient { elapsedNs.get() }
        val pacer = rtmpClient.senderPacer
        pacer.reset(elapsedNs.get(), 3500)

        // 3 seconds of 1:1 realtime media
        for (i in 0..30) {
            pacer.recordPacketSent(packetTimestampMs = i * 100L, isHeader = false)
            elapsedNs.addAndGet(100_000_000L)
        }
        assertEquals(1.0f, pacer.currentSpeedRatio, 0.05f)
        assertFalse(pacer.isFasterThanRealtime)
        assertEquals(0, pacer.warningCount)

        // Reset and simulate 1.5x faster-than-realtime emission over 2 seconds (3000ms media in 2000ms wall)
        pacer.reset(elapsedNs.get(), 3500)
        for (i in 0..20) {
            pacer.recordPacketSent(packetTimestampMs = i * 150L, isHeader = false)
            elapsedNs.addAndGet(100_000_000L)
        }
        assertTrue("Expected ratio > 1.15, got ${pacer.currentSpeedRatio}", pacer.currentSpeedRatio > 1.15f)
        assertTrue(pacer.isFasterThanRealtime)
        assertTrue(pacer.warningCount >= 1)
    }

    @Test
    fun configureSocket_setsTcpNoDelayAnd256KbSendBuffer() {
        val rtmpClient = RtmpClient()
        var recordedNoDelay = false
        var recordedSendBuf = 0
        val fakeSocket = object : Socket() {
            override fun setTcpNoDelay(on: Boolean) {
                recordedNoDelay = on
            }
            override fun setSendBufferSize(size: Int) {
                recordedSendBuf = size
            }
            override fun setSoTimeout(timeout: Int) {}
        }

        rtmpClient.configureSocket(fakeSocket)
        assertTrue("TCP_NODELAY must be enabled", recordedNoDelay)
        assertEquals(256 * 1024, recordedSendBuf)
    }

    @Test
    fun reconnectFlush_clearsStaleQueue_refills2xBurstWithoutClamp_andBypassesPacerFor10Seconds() {
        val elapsedNs = AtomicLong(20_000_000_000L) // 20s
        val rtmpClient = RtmpClient { elapsedNs.get() }
        rtmpClient.connectAttemptOverrideForTest = { _, _, _ -> true }
        rtmpClient.setTargetBitrateKbps(videoBitrateKbps = 2000, audioBitrateKbps = 128)
        rtmpClient.markPublishedForTest()

        // Enqueue stale pre-stall packets
        for (i in 0 until 20) {
            rtmpClient.enqueueOutgoingPacket(
                RtmpClient.OutgoingPacket(
                    csid = 6,
                    messageTypeId = 9,
                    streamId = 1,
                    payload = ByteArray(1024),
                    timestamp = i * 33,
                    isKeyframe = (i == 0),
                    isVideo = true,
                    isHeader = false
                )
            )
        }
        assertTrue(rtmpClient.drainQueueSnapshotForTest().isNotEmpty())

        // Trigger reconnect flush & pacer hard reset
        rtmpClient.simulateReconnectFlushForTest()

        // Stale non-header packets must be flushed
        val afterFlush = rtmpClient.drainQueueSnapshotForTest()
        assertTrue("Stale non-header packets must be flushed on reconnect", afterFlush.none { !it.isHeader })

        // Pacer tokens must be >= 2.0x maxBurstBytes and NOT immediately clamped on refill check
        val totalKbps = 2000 + 128
        val maxRateBytesPerSec = (totalKbps * 1000.0 / 8.0) * 1.3
        val defaultMaxBurstBytes = maxOf(maxRateBytesPerSec * 0.5, 256.0 * 1024.0)
        assertEquals(elapsedNs.get(), rtmpClient.senderPacer.getLastRefillTimeNanosForTest())
        assertTrue(
            "Expected >= 2.0x burst tokens (${defaultMaxBurstBytes * 2.0}), got ${rtmpClient.senderPacer.getAvailableTokensBytes()}",
            rtmpClient.senderPacer.getAvailableTokensBytes() >= defaultMaxBurstBytes * 2.0 - 1.0
        )

        // Calling computeTokenBucketWaitMs must preserve the 2.0x burst ceiling
        assertEquals(0L, rtmpClient.senderPacer.computeTokenBucketWaitMs(1024, isHeader = false, isVideo = true, isKeyframe = false))
        assertTrue(
            "Expected 2.0x burst preserved after refill check, got ${rtmpClient.senderPacer.getAvailableTokensBytes()}",
            rtmpClient.senderPacer.getAvailableTokensBytes() >= defaultMaxBurstBytes * 2.0 - 1.0
        )

        // Bypass window must cover the first 10 seconds post-reconnect
        val expectedBypassUntilMs = (elapsedNs.get() / 1_000_000L) + RtmpClient.POST_RECONNECT_PACER_BYPASS_MS
        assertEquals(expectedBypassUntilMs, rtmpClient.getPacerBypassUntilElapsedMsForTest())

        // Even a huge packet far ahead of wall clock bypasses pacer within the 10s window
        val slowPacket = RtmpClient.OutgoingPacket(6, 9, 1, ByteArray(400 * 1024), timestamp = 25_000, isKeyframe = false, isVideo = true)
        var sleptMs = 0L
        assertFalse(rtmpClient.pacePacketBeforeSend(slowPacket, isRunning = { true }, sleepFn = { sleptMs += it }))
        assertEquals(0L, sleptMs)

        // After 10 seconds pass, normal pacing resumes
        elapsedNs.addAndGet(RtmpClient.POST_RECONNECT_PACER_BYPASS_MS * 1_000_000L)
        assertTrue(
            rtmpClient.pacePacketBeforeSend(
                slowPacket,
                isRunning = { true },
                sleepFn = { ms ->
                    sleptMs += ms
                    elapsedNs.addAndGet(ms * 1_000_000L)
                }
            )
        )
        assertTrue(sleptMs > 0L)
        rtmpClient.stopPublishing()
    }

    @Test
    fun pacerWaitCap_moreThan5ConsecutiveResetsAndBypasses3s_andMoreThan10ReportsPostReconnectStall() {
        StreamDiagnosticLogger.clear()
        val elapsedNs = AtomicLong(10_000_000_000L)
        val rtmpClient = RtmpClient { elapsedNs.get() }
        rtmpClient.setTargetBitrateKbps(videoBitrateKbps = 1000, audioBitrateKbps = 128)
        rtmpClient.senderPacer.reset(elapsedNs.get(), totalBitrateKbps = 1128)

        val stallReports = mutableListOf<Triple<String, Int, Int>>()
        rtmpClient.onPostReconnectStall = { reason, attempt, pacerCaps ->
            stallReports.add(Triple(reason, attempt, pacerCaps))
        }

        val slowPacket = RtmpClient.OutgoingPacket(6, 9, 1, ByteArray(400 * 1024), timestamp = 99_999, isKeyframe = false, isVideo = true)
        val advanceSleep: (Long) -> Unit = { ms -> elapsedNs.addAndGet(ms * 1_000_000L) }

        // First 5 consecutive caps must NOT trigger auto-reset bypass or >10 stall snapshot
        repeat(5) {
            assertTrue(rtmpClient.pacePacketBeforeSend(slowPacket, isRunning = { true }, sleepFn = advanceSleep))
            assertEquals(0L, rtmpClient.getPacerBypassUntilElapsedMsForTest())
            assertTrue(stallReports.isEmpty())
        }
        assertEquals(5, rtmpClient.getConsecutivePacerWaitCapsForTest())

        // 6th consecutive cap (>5) triggers auto-reset to 2x burst + 3s bypass window
        assertTrue(rtmpClient.pacePacketBeforeSend(slowPacket, isRunning = { true }, sleepFn = advanceSleep))
        val expectedBypassUntil = (elapsedNs.get() / 1_000_000L) + 3_000L
        assertEquals(expectedBypassUntil, rtmpClient.getPacerBypassUntilElapsedMsForTest())
        assertEquals(0, rtmpClient.getConsecutivePacerWaitCapsForTest())
        assertEquals(6, rtmpClient.getPacerCapStreakForReportForTest())

        // During the 3s bypass, pacing is skipped (0ms wait)
        var sleptDuringBypass = 0L
        assertFalse(rtmpClient.pacePacketBeforeSend(slowPacket, isRunning = { true }, sleepFn = { sleptDuringBypass += it }))
        assertEquals(0L, sleptDuringBypass)

        // Advance past the 3s bypass and keep hitting caps until streak > 10 (caps 7..11)
        elapsedNs.addAndGet(3_000_000_000L)
        repeat(5) {
            assertTrue(rtmpClient.pacePacketBeforeSend(slowPacket, isRunning = { true }, sleepFn = advanceSleep))
        }
        assertEquals(11, rtmpClient.getPacerCapStreakForReportForTest())
        assertEquals(1, stallReports.size)
        assertTrue(stallReports.first().first.contains("Pacer wait capped >10"))
        assertEquals(11, stallReports.first().third)
    }

    @Test
    fun reconnectDoubleKeyframeRequest_firesImmediatelyAndSkipsRetryIfIdrSent_orRetriesAt250msIfNot() {
        val elapsedNs = AtomicLong(5_000_000_000L)
        // Case 1: No IDR written within 250ms -> fires twice
        val clientNoIdr = RtmpClient { elapsedNs.get() }
        clientNoIdr.connectAttemptOverrideForTest = { _, _, _ -> true }
        val reqNoIdr = AtomicInteger(0)
        clientNoIdr.onRequestKeyframe = { reqNoIdr.incrementAndGet() }
        clientNoIdr.markPublishedForTest()
        clientNoIdr.simulateReconnectFlushForTest()
        assertEquals(1, reqNoIdr.get())
        Thread.sleep(360L)
        assertEquals("Expected safety 250ms retry keyframe request when no IDR was sent", 2, reqNoIdr.get())
        clientNoIdr.stopPublishing()

        // Case 2: IDR written before 250ms -> skips second request
        val clientWithIdr = RtmpClient { elapsedNs.get() }
        clientWithIdr.connectAttemptOverrideForTest = { _, _, _ -> true }
        val reqWithIdr = AtomicInteger(0)
        clientWithIdr.onRequestKeyframe = { reqWithIdr.incrementAndGet() }
        clientWithIdr.markPublishedForTest()
        clientWithIdr.simulateReconnectFlushForTest()
        assertEquals(1, reqWithIdr.get())
        clientWithIdr.recordVirtualSocketWriteForTest(bytes = 64_000L, isKeyframe = true)
        Thread.sleep(360L)
        assertEquals("Expected retry keyframe request to be skipped once IDR is written", 1, reqWithIdr.get())
        clientWithIdr.stopPublishing()
    }

    @Test
    fun postReconnectLowVideoBitrate_persistsStallSnapshotAfter8Seconds_andRecoversWhenBitrateRises() {
        var fakeClockMs = 15_000L
        val rtmpClient = RtmpClient { fakeClockMs * 1_000_000L }
        rtmpClient.connectAttemptOverrideForTest = { _, _, _ -> true }
        val stallReasons = mutableListOf<String>()
        rtmpClient.onPostReconnectStall = { reason, _, _ -> stallReasons.add(reason) }

        rtmpClient.markReconnectedForTest(fakeClockMs)
        // Keep socket bytes progressing (audio-only) so no-send-progress watchdog does NOT fire first
        rtmpClient.recordVirtualSocketWriteForTest(bytes = 2_000L, isKeyframe = false)
        assertEquals(RtmpClient.WatchdogAction.NONE, rtmpClient.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 2, videoBitrateKbpsOverride = 6))

        fakeClockMs += 5_000L
        rtmpClient.recordVirtualSocketWriteForTest(bytes = 2_000L, isKeyframe = false)
        assertEquals(RtmpClient.WatchdogAction.NONE, rtmpClient.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 2, videoBitrateKbpsOverride = 4))
        assertTrue("Must not report before 8s low video bitrate", stallReasons.isEmpty())

        fakeClockMs += 3_000L
        rtmpClient.recordVirtualSocketWriteForTest(bytes = 2_000L, isKeyframe = false)
        assertEquals(RtmpClient.WatchdogAction.NONE, rtmpClient.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 2, videoBitrateKbpsOverride = 5))
        assertEquals("Expected post-reconnect video stall snapshot at 8s", 1, stallReasons.size)
        assertTrue(stallReasons.first().contains("Post-reconnect video stall"))

        // Duplicate ticks while still stalled must only fire once
        fakeClockMs += 2_000L
        rtmpClient.recordVirtualSocketWriteForTest(bytes = 2_000L, isKeyframe = false)
        rtmpClient.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 2, videoBitrateKbpsOverride = 5)
        assertEquals(1, stallReasons.size)

        // Recovery clears latch so a future stall can be captured
        fakeClockMs += 1_000L
        rtmpClient.recordVirtualSocketWriteForTest(bytes = 50_000L, isKeyframe = true)
        rtmpClient.evaluateStatsWatchdogsTick(fakeClockMs, qSize = 0, videoBitrateKbpsOverride = 1800)
        assertEquals(0, rtmpClient.getPacerCapStreakForReportForTest())
        rtmpClient.stopPublishing()
    }
}
