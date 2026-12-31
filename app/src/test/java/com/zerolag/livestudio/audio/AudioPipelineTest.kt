package com.zerolag.livestudio.audio

import android.app.Application
import android.media.MediaCodec
import android.media.MediaRecorder
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.models.AudioMixMode
import com.zerolag.livestudio.data.models.DspStrength
import com.zerolag.livestudio.data.models.EchoCancellationMode
import com.zerolag.livestudio.data.models.MicSourcePreference
import com.zerolag.livestudio.streaming.encoder.AudioEncoder
import com.zerolag.livestudio.streaming.encoder.AudioRingBuffer
import com.zerolag.livestudio.streaming.encoder.AudioSoftLimiter
import com.zerolag.livestudio.streaming.rtmp.RtmpClient
import com.zerolag.livestudio.util.AudioGlitchLogger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AudioPipelineTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AudioGlitchLogger.isEnabled = true
        AudioGlitchLogger.clear()
    }

    @After
    fun tearDown() {
        AudioGlitchLogger.clear()
    }

    private class CapturingCodecBridge(
        private val dequeueSequence: ArrayDeque<Int>? = null,
        private val emitEncodedPacketOnDrain: Boolean = false
    ) : AudioEncoder.AudioCodecBridge {
        data class QueuedBlock(val pcmBytes: ByteArray, val presentationTimeUs: Long)

        val queuedBlocks = mutableListOf<QueuedBlock>()
        var drainAttempts = 0
        private var emitted = false
        private val inputBuf = ByteBuffer.allocateDirect(16384)
        private val outputBuf = ByteBuffer.allocateDirect(256).apply {
            put(byteArrayOf(0x21, 0x10, 0x05, 0x20))
            flip()
        }

        override fun dequeueInputBuffer(timeoutUs: Long): Int {
            return if (dequeueSequence != null && dequeueSequence.isNotEmpty()) {
                dequeueSequence.removeFirst()
            } else if (dequeueSequence != null) {
                -1
            } else {
                0
            }
        }

        override fun getInputBuffer(index: Int): ByteBuffer = inputBuf

        override fun queueInputBuffer(
            index: Int,
            offset: Int,
            size: Int,
            presentationTimeUs: Long,
            flags: Int
        ) {
            val copy = ByteArray(size)
            inputBuf.position(offset)
            inputBuf.get(copy, 0, size)
            queuedBlocks.add(QueuedBlock(copy, presentationTimeUs))
        }

        override fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int {
            drainAttempts++
            if (emitEncodedPacketOnDrain && !emitted) {
                emitted = true
                info.set(0, 4, 21_333L, 0)
                return 0
            }
            return MediaCodec.INFO_TRY_AGAIN_LATER
        }

        override fun getOutputBuffer(index: Int): ByteBuffer = outputBuf.duplicate()
        override fun releaseOutputBuffer(index: Int, render: Boolean) {}
    }

    private fun decodeInterleavedShorts(bytes: ByteArray): ShortArray {
        val out = ShortArray(bytes.size / 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(out)
        return out
    }

    @Test
    fun continuous48kSineThroughJitteryRingPushes_preservesPhaseAndLowThdNoiseFloor() {
        val sampleRate = 48000
        val rtmpClient = RtmpClient()
        var nowNs = 1_000_000_000L
        val encoder = AudioEncoder(
            sampleRateHz = sampleRate,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = rtmpClient,
            elapsedRealtimeNanosProvider = { nowNs },
            nanoTimeProvider = { nowNs }
        )
        encoder.setEchoCancellationMode(EchoCancellationMode.OFF)
        encoder.setMicGateEnabled(false)
        encoder.setMicAgcEnabled(false)
        encoder.setMicVolume(1.0f)
        encoder.setInternalVolume(1.0f)
        encoder.setAudioMixMode(AudioMixMode.MIX)
        encoder.setStreamStartTime(nowNs)

        val codec = CapturingCodecBridge()

        // Generate 24 blocks (~512ms) of pure 1000 Hz sine on mic, pushed in jittery chunk sizes (300..1024 frames)
        val totalFrames = 24 * AudioEncoder.AAC_FRAME_SAMPLES
        val freqHz = 1000.0
        val amp = 11000.0
        val micSine = ShortArray(totalFrames) { n ->
            (amp * sin(2.0 * PI * freqHz * n / sampleRate)).roundToInt().toShort()
        }
        val silenceStereo = ShortArray(totalFrames * 2)

        val jitterSizes = intArrayOf(312, 740, 480, 990, 512, 640, 355, 888, 1024)
        var cursor = 0
        var chunkIdx = 0
        val blockDurationNs = (AudioEncoder.AAC_FRAME_SAMPLES * 1_000_000_000L) / sampleRate

        while (cursor < totalFrames) {
            val step = minOf(jitterSizes[chunkIdx % jitterSizes.size], totalFrames - cursor)
            val micSlice = micSine.copyOfRange(cursor, cursor + step)
            val intSlice = silenceStereo.copyOfRange(cursor * 2, (cursor + step) * 2)
            encoder.pushMicFrames(micSlice, step)
            encoder.pushInternalFrames(intSlice, step)
            cursor += step
            chunkIdx++

            // Drain any full 1024-frame blocks produced so far
            while (codec.queuedBlocks.size * AudioEncoder.AAC_FRAME_SAMPLES <= cursor - AudioEncoder.AAC_FRAME_SAMPLES) {
                nowNs += blockDurationNs
                encoder.processMixBlock1024(
                    codec = codec,
                    publish = true,
                    nowElapsedNs = nowNs,
                    micStreamActiveOverride = true,
                    internalStreamActiveOverride = true
                )
            }
        }

        assertEquals(0L, encoder.getMicUnderrunCount())
        assertEquals(0L, encoder.getInternalUnderrunCount())
        assertTrue("Expected >= 20 encoded blocks, got ${codec.queuedBlocks.size}", codec.queuedBlocks.size >= 20)

        // Extract Left channel after first 4 blocks (~85ms) so 90 Hz HPF transient has settled
        val skipBlocks = 4
        val analyzeFrames = (codec.queuedBlocks.size - skipBlocks) * AudioEncoder.AAC_FRAME_SAMPLES
        val leftChannel = DoubleArray(analyzeFrames)
        var outPos = 0
        for (b in skipBlocks until codec.queuedBlocks.size) {
            val shorts = decodeInterleavedShorts(codec.queuedBlocks[b].pcmBytes)
            for (f in 0 until AudioEncoder.AAC_FRAME_SAMPLES) {
                leftChannel[outPos++] = shorts[f * 2].toDouble()
            }
        }

        // Fit 1000 Hz fundamental via coherent projection and measure residual THD+N power (must be < -60 dB)
        var cosSum = 0.0
        var sinSum = 0.0
        for (n in leftChannel.indices) {
            val angle = 2.0 * PI * freqHz * n / sampleRate
            cosSum += leftChannel[n] * cos(angle)
            sinSum += leftChannel[n] * sin(angle)
        }
        val aCoeff = (2.0 * cosSum) / leftChannel.size
        val bCoeff = (2.0 * sinSum) / leftChannel.size

        var fundPower = 0.0
        var residualPower = 0.0
        for (n in leftChannel.indices) {
            val angle = 2.0 * PI * freqHz * n / sampleRate
            val fitted = aCoeff * cos(angle) + bCoeff * sin(angle)
            val err = leftChannel[n] - fitted
            fundPower += fitted * fitted
            residualPower += err * err
        }

        val thdPlusNoiseDb = 10.0 * log10((residualPower + 1e-12) / (fundPower + 1e-12))
        assertTrue(
            "Expected continuous 48kHz pipeline THD+N < -60 dB, got $thdPlusNoiseDb dB",
            thdPlusNoiseDb < -60.0
        )
    }

    @Test
    fun monotonicPtsUnderJitter_andDriftGreaterThan100msInsertsOrDropsWithoutBackwardJump() {
        val sampleRate = 48000
        var nowNs = 10_000_000_000L
        val encoder = AudioEncoder(
            sampleRateHz = sampleRate,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = RtmpClient { nowNs },
            elapsedRealtimeNanosProvider = { nowNs },
            nanoTimeProvider = { nowNs }
        )
        encoder.setStreamStartTime(nowNs)
        val codec = CapturingCodecBridge()
        val blockNs = (AudioEncoder.AAC_FRAME_SAMPLES * 1_000_000_000L) / sampleRate

        // 1. Steady jittery blocks (+/- 8ms jitter < 100ms): strict sample-counted monotonic PTS
        val jitterOffsetsNs = longArrayOf(5_000_000L, -4_000_000L, 6_000_000L, -3_000_000L, 0L)
        for (i in 0 until 5) {
            encoder.pushMicFrames(ShortArray(AudioEncoder.AAC_FRAME_SAMPLES) { 500 }, AudioEncoder.AAC_FRAME_SAMPLES)
            encoder.pushInternalFrames(ShortArray(AudioEncoder.AAC_FRAME_SAMPLES * 2), AudioEncoder.AAC_FRAME_SAMPLES)
            nowNs += blockNs
            encoder.processMixBlock1024(
                codec = codec,
                publish = true,
                nowElapsedNs = nowNs + jitterOffsetsNs[i],
                micStreamActiveOverride = true,
                internalStreamActiveOverride = true
            )
        }

        assertEquals(5, codec.queuedBlocks.size)
        for (i in 1 until codec.queuedBlocks.size) {
            assertTrue(
                "PTS must strictly increase: ${codec.queuedBlocks[i - 1].presentationTimeUs} -> ${codec.queuedBlocks[i].presentationTimeUs}",
                codec.queuedBlocks[i].presentationTimeUs > codec.queuedBlocks[i - 1].presentationTimeUs
            )
        }

        // 2. Sudden +180 ms wall-clock jump (> 100ms threshold) -> inserts catch-up silence blocks cleanly
        val blocksBeforeJump = codec.queuedBlocks.size
        nowNs += 180_000_000L
        encoder.pushMicFrames(ShortArray(AudioEncoder.AAC_FRAME_SAMPLES) { 500 }, AudioEncoder.AAC_FRAME_SAMPLES)
        encoder.pushInternalFrames(ShortArray(AudioEncoder.AAC_FRAME_SAMPLES * 2), AudioEncoder.AAC_FRAME_SAMPLES)
        encoder.processMixBlock1024(
            codec = codec,
            publish = true,
            nowElapsedNs = nowNs,
            micStreamActiveOverride = true,
            internalStreamActiveOverride = true
        )
        assertTrue(
            "Expected catch-up silence blocks inserted on >100ms forward drift",
            codec.queuedBlocks.size > blocksBeforeJump + 1
        )
        for (i in 1 until codec.queuedBlocks.size) {
            assertTrue(codec.queuedBlocks[i].presentationTimeUs > codec.queuedBlocks[i - 1].presentationTimeUs)
        }

        // 3. Stream clock > 100ms ahead of wall clock -> drops block cleanly (returns 0, never jumps PTS backwards)
        val countBeforeAhead = codec.queuedBlocks.size
        val ptsBeforeAhead = codec.queuedBlocks.last().presentationTimeUs
        val droppedResult = encoder.processMixBlock1024(
            codec = codec,
            publish = true,
            nowElapsedNs = nowNs - 160_000_000L,
            micStreamActiveOverride = true,
            internalStreamActiveOverride = true
        )
        assertEquals(0, droppedResult)
        assertEquals(countBeforeAhead, codec.queuedBlocks.size)
        assertEquals(ptsBeforeAhead, codec.queuedBlocks.last().presentationTimeUs)
    }

    @Test
    fun micSourceOrder_identicalRegardlessOfDualMicToggle_andNeverVoiceCommunication() {
        val encoder = AudioEncoder(rtmpClient = RtmpClient())

        MicSourcePreference.entries.forEach { pref ->
            encoder.setMicSourcePreference(pref)
            val whenDualOff = encoder.buildMicSourcePriorityOrder(useDualMicSourceOrder = false)
            val whenDualOn = encoder.buildMicSourcePriorityOrder(useDualMicSourceOrder = true)
            assertEquals("Source order must be identical for $pref regardless of Dual Mic toggle", whenDualOff, whenDualOn)
            assertFalse(whenDualOn.contains(MediaRecorder.AudioSource.VOICE_COMMUNICATION))
            assertEquals(MediaRecorder.AudioSource.MIC, whenDualOn.last())
        }

        assertEquals(
            MediaRecorder.AudioSource.MIC,
            encoder.sanitizeMicAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        )
    }

    @Test
    fun softLimiters_preventInt16ClipWraparoundAt200PercentMicPlusFullScaleGameAudio() {
        val encoder = AudioEncoder(
            sampleRateHz = 48000,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = RtmpClient()
        )
        encoder.setEchoCancellationMode(EchoCancellationMode.OFF)
        encoder.setMicGateEnabled(false)
        encoder.setMicAgcEnabled(false)
        encoder.setMicVolume(2.0f)      // 200% max mic boost
        encoder.setInternalVolume(1.0f) // 100% max game audio
        encoder.setAudioMixMode(AudioMixMode.MIX)
        encoder.setStreamStartTime(1_000_000_000L)

        val codec = CapturingCodecBridge()

        // Drive multiple full-scale positive then negative blocks so HPF settles and peak stays huge
        val micPos = ShortArray(AudioEncoder.AAC_FRAME_SAMPLES) {
            if ((it / 8) % 2 == 0) 32767 else -32767
        }
        val intPos = ShortArray(AudioEncoder.AAC_FRAME_SAMPLES * 2) { idx ->
            val frame = idx / 2
            if ((frame / 8) % 2 == 0) 32767 else -32767
        }

        var nowNs = 1_000_000_000L
        repeat(4) {
            nowNs += 21_333_333L
            encoder.pushMicFrames(micPos, AudioEncoder.AAC_FRAME_SAMPLES)
            encoder.pushInternalFrames(intPos, AudioEncoder.AAC_FRAME_SAMPLES)
            encoder.processMixBlock1024(
                codec = codec,
                publish = true,
                nowElapsedNs = nowNs,
                micStreamActiveOverride = true,
                internalStreamActiveOverride = true
            )
        }

        assertEquals(4, codec.queuedBlocks.size)
        val lastShorts = decodeInterleavedShorts(codec.queuedBlocks.last().pcmBytes)

        // Check zero Int16 wraparound: during positive half-cycles (frame%16 in 2..6), output MUST stay positive and <= 32767
        var checkedPositives = 0
        var checkedNegatives = 0
        for (f in 0 until AudioEncoder.AAC_FRAME_SAMPLES) {
            val l = lastShorts[f * 2].toInt()
            val r = lastShorts[f * 2 + 1].toInt()
            assertTrue("Sample L out of Int16 bounds: $l", l in -32767..32767)
            assertTrue("Sample R out of Int16 bounds: $r", r in -32767..32767)
            val phase = f % 16
            if (phase in 2..6) {
                assertTrue("Positive full-scale mix wrapped negative! L=$l", l > 20000)
                assertTrue("Positive full-scale mix wrapped negative! R=$r", r > 20000)
                checkedPositives++
            } else if (phase in 10..14) {
                assertTrue("Negative full-scale mix wrapped positive! L=$l", l < -20000)
                assertTrue("Negative full-scale mix wrapped positive! R=$r", r < -20000)
                checkedNegatives++
            }
        }
        assertTrue(checkedPositives > 100 && checkedNegatives > 100)
    }

    @Test
    fun codecBackpressure_retriesDequeueAndDrainsOutput_andCountsDropsOnlyAfterTimeout() {
        var nowNs = 5_000_000_000L
        val rtmpClient = RtmpClient { nowNs }
        val encoder = AudioEncoder(
            sampleRateHz = 48000,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = rtmpClient,
            elapsedRealtimeNanosProvider = { nowNs },
            nanoTimeProvider = { nowNs }
        )

        val pcm = ByteArray(AudioEncoder.AAC_FRAME_SAMPLES * 4) { 0x11 }

        // 1) Transient backpressure: 3x -1 then buffer 0 -> drains output and succeeds without dropping
        val retryingCodec = CapturingCodecBridge(
            dequeueSequence = ArrayDeque(listOf(-1, -1, -1, 0)),
            emitEncodedPacketOnDrain = true
        )
        val ok = encoder.queuePcmBlockToCodec(
            codec = retryingCodec,
            pcmBytes = pcm,
            validBytes = pcm.size,
            presentationTimeUs = 21_333L
        )
        assertTrue("Expected transient backpressure retry to succeed", ok)
        assertEquals(1, retryingCodec.queuedBlocks.size)
        assertTrue("Expected output drain attempts during backpressure", retryingCodec.drainAttempts >= 3)
        assertEquals(0L, encoder.getDroppedBlocksCount())

        // 2) Exhausted backpressure: always returns -1 -> safely drops block, increments counter, logs glitch, never crashes
        val stalledCodec = CapturingCodecBridge(dequeueSequence = ArrayDeque(emptyList()))
        val failed = encoder.queuePcmBlockToCodec(
            codec = stalledCodec,
            pcmBytes = pcm,
            validBytes = pcm.size,
            presentationTimeUs = 42_666L
        )
        assertFalse(failed)
        assertEquals(0, stalledCodec.queuedBlocks.size)
        assertEquals(1L, encoder.getDroppedBlocksCount())
        assertEquals(1L, AudioGlitchLogger.getContextSnapshot().droppedBlocks)
    }

    @Test
    fun audioRingBuffer_trimsOverrunsOver120msTo45ms_andZeroPadsUnderrunTail() {
        val ring = AudioRingBuffer(sampleRateHz = 48000, channels = 1)
        // Push 130ms (6240 frames) -> triggers overrun trim down to 45ms (2160 frames)
        val total = 6240
        val input = ShortArray(total) { it.toShort() }
        ring.writeFrames(input, total)
        assertEquals(1L, ring.overrunCount)
        assertEquals(2160, ring.availableFrames())

        // Read 3000 frames when only 2160 exist -> first 2160 valid, remaining 840 tail zero-padded, underrunCount=1
        val out = ShortArray(3000)
        val valid = ring.readFrames(out, 3000, countUnderrun = true)
        assertEquals(2160, valid)
        assertEquals(1L, ring.underrunCount)
        assertEquals((total - 2160).toShort(), out[0])
        assertEquals((total - 1).toShort(), out[2159])
        for (i in 2160 until 3000) {
            assertEquals("Expected zero tail at index $i", 0.toShort(), out[i])
        }
    }

    @Test
    fun internalGameAudio_passesLinearlyWithoutFirstPassCompression_andDefaultsMatchTargetLevels() {
        var nowNs = 2_000_000_000L
        val encoder = AudioEncoder(
            sampleRateHz = 48000,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = RtmpClient { nowNs },
            elapsedRealtimeNanosProvider = { nowNs },
            nanoTimeProvider = { nowNs }
        )
        assertEquals(1.0f, encoder.micVolume.value, 0.001f)
        assertEquals(0.9f, encoder.internalVolume.value, 0.001f)

        encoder.setEchoCancellationMode(EchoCancellationMode.OFF)
        encoder.setMicMuted(true)
        encoder.setInternalVolume(1.0f)
        encoder.setAudioMixMode(AudioMixMode.MIX)
        encoder.setStreamStartTime(nowNs)

        val codec = CapturingCodecBridge()
        // High-dynamic-range game transients above 0.8 FS (e.g. 29,000 > 26,214.4 knee) must pass linearly when mic is muted
        val intTransients = ShortArray(AudioEncoder.AAC_FRAME_SAMPLES * 2) { idx ->
            if (idx % 2 == 0) 29000 else -29000
        }
        encoder.pushMicFrames(ShortArray(AudioEncoder.AAC_FRAME_SAMPLES), AudioEncoder.AAC_FRAME_SAMPLES)
        encoder.pushInternalFrames(intTransients, AudioEncoder.AAC_FRAME_SAMPLES)
        nowNs += (AudioEncoder.AAC_FRAME_SAMPLES * 1_000_000_000L) / 48000
        encoder.processMixBlock1024(
            codec = codec,
            publish = true,
            nowElapsedNs = nowNs,
            micStreamActiveOverride = true,
            internalStreamActiveOverride = true
        )

        assertEquals(1, codec.queuedBlocks.size)
        val outShorts = decodeInterleavedShorts(codec.queuedBlocks[0].pcmBytes)
        // With linear internal audio and mic muted, wait: applyTanhSoftLimiterPcm16(intL + 0) only compresses above 0.8 FS,
        // while signals below 0.8 FS (e.g., 24,000) stay bit-exact linear!
        // Let's also verify a 24,000 signal is strictly bit-exact (zero first-pass distortion)
        val linearGame = ShortArray(AudioEncoder.AAC_FRAME_SAMPLES * 2) { idx ->
            if (idx % 2 == 0) 24000 else -18000
        }
        encoder.pushMicFrames(ShortArray(AudioEncoder.AAC_FRAME_SAMPLES), AudioEncoder.AAC_FRAME_SAMPLES)
        encoder.pushInternalFrames(linearGame, AudioEncoder.AAC_FRAME_SAMPLES)
        nowNs += (AudioEncoder.AAC_FRAME_SAMPLES * 1_000_000_000L) / 48000
        encoder.processMixBlock1024(
            codec = codec,
            publish = true,
            nowElapsedNs = nowNs,
            micStreamActiveOverride = true,
            internalStreamActiveOverride = true
        )
        assertEquals(2, codec.queuedBlocks.size)
        val linearOut = decodeInterleavedShorts(codec.queuedBlocks[1].pcmBytes)
        assertEquals(24000.toShort(), linearOut[0])
        assertEquals((-18000).toShort(), linearOut[1])
        assertTrue(outShorts[0] > 27000)
    }

    @Test
    fun chunkCadence960FramesAt48kHz_syncsCleanlyThroughRingBuffersWithZeroUnderruns() {
        val sampleRate = 48000
        val chunkFrames20ms = (sampleRate * AudioEncoder.CAPTURE_CHUNK_MS) / 1000
        assertEquals(960, chunkFrames20ms)

        var nowNs = 1_000_000_000L
        val encoder = AudioEncoder(
            sampleRateHz = sampleRate,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = RtmpClient { nowNs },
            elapsedRealtimeNanosProvider = { nowNs },
            nanoTimeProvider = { nowNs }
        )
        encoder.setEchoCancellationMode(EchoCancellationMode.OFF)
        encoder.setMicGateEnabled(false)
        encoder.setMicAgcEnabled(false)
        encoder.setStreamStartTime(nowNs)

        val codec = CapturingCodecBridge()
        // Pre-roll 2 x 20ms chunks (1920 frames) before first 1024-frame pull, then alternate 960-frame writes and 1024-frame pulls
        val totalChunks = 25
        val blockNs = (AudioEncoder.AAC_FRAME_SAMPLES * 1_000_000_000L) / sampleRate
        var availableSimFrames = 0
        for (c in 0 until totalChunks) {
            val micChunk = ShortArray(chunkFrames20ms) { i ->
                (8000.0 * sin(2.0 * PI * 440.0 * (c * chunkFrames20ms + i) / sampleRate)).roundToInt().toShort()
            }
            val intChunk = ShortArray(chunkFrames20ms * 2) { i ->
                val frame = i / 2
                (9000.0 * sin(2.0 * PI * 880.0 * (c * chunkFrames20ms + frame) / sampleRate)).roundToInt().toShort()
            }
            encoder.pushMicFrames(micChunk, chunkFrames20ms)
            encoder.pushInternalFrames(intChunk, chunkFrames20ms)
            availableSimFrames += chunkFrames20ms

            if (c >= 1 && availableSimFrames >= AudioEncoder.AAC_FRAME_SAMPLES) {
                nowNs += blockNs
                encoder.processMixBlock1024(
                    codec = codec,
                    publish = true,
                    nowElapsedNs = nowNs,
                    micStreamActiveOverride = true,
                    internalStreamActiveOverride = true
                )
                availableSimFrames -= AudioEncoder.AAC_FRAME_SAMPLES
            }
        }
        assertEquals(0L, encoder.getMicUnderrunCount())
        assertEquals(0L, encoder.getInternalUnderrunCount())
        assertEquals(0L, encoder.getMicOverrunCount())
        assertEquals(0L, encoder.getInternalOverrunCount())
        assertTrue(codec.queuedBlocks.size >= 20)
    }

    @Test
    fun internalPlaybackAudio_bypassesMicNoiseGateAndAgcAndAec_andFinalMixLimitsAtMinus1dBFS() {
        val sampleRate = 48000
        val blockFrames = AudioEncoder.AAC_FRAME_SAMPLES
        val blockNs = (blockFrames * 1_000_000_000L) / sampleRate
        var nowNs = 3_000_000_000L

        val encoder = AudioEncoder(
            sampleRateHz = sampleRate,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = RtmpClient { nowNs },
            elapsedRealtimeNanosProvider = { nowNs },
            nanoTimeProvider = { nowNs }
        )
        encoder.setEchoCancellationMode(EchoCancellationMode.STRONG)
        encoder.setMicGateEnabled(true)
        encoder.setMicGateStrength(DspStrength.HIGH)
        encoder.setMicAgcEnabled(true)
        encoder.setMicAgcStrength(DspStrength.HIGH)
        encoder.setMicVolume(1.0f)
        encoder.setInternalVolume(0.8f)
        encoder.setAudioMixMode(AudioMixMode.MIX)
        encoder.setStreamStartTime(nowNs)

        val codec = CapturingCodecBridge()

        // Drive quiet room-noise mic (amp ~15, well below HIGH gate threshold -46 dBFS) while
        // browser/alert playback audio plays cleanly at 12000 L / -12000 R.
        val quietMic = ShortArray(blockFrames) { if (it % 2 == 0) 15 else -15 }
        val alertPlayback = ShortArray(blockFrames * 2) { idx ->
            if (idx % 2 == 0) 12000 else -12000
        }

        // Run enough blocks (~320 ms) for the noise gate hysteresis to close firmly
        repeat(15) {
            nowNs += blockNs
            encoder.pushMicFrames(quietMic, blockFrames)
            encoder.pushInternalFrames(alertPlayback, blockFrames)
            encoder.processMixBlock1024(
                codec = codec,
                publish = true,
                nowElapsedNs = nowNs,
                micStreamActiveOverride = true,
                internalStreamActiveOverride = true
            )
        }

        assertFalse("Expected mic noise gate to be CLOSED on quiet mic input", encoder.isNoiseGateOpen())
        assertTrue(codec.queuedBlocks.isNotEmpty())

        // With gate closed, alert playback must remain strictly at intVol gain (12000 * 0.8 = 9600),
        // completely untouched by mic noise gate, AGC, or AEC/echo ducking.
        val gatedMixShorts = decodeInterleavedShorts(codec.queuedBlocks.last().pcmBytes)
        val expectedAlert = 9600
        for (f in 0 until blockFrames) {
            val l = gatedMixShorts[f * 2].toInt()
            val r = gatedMixShorts[f * 2 + 1].toInt()
            assertTrue("Expected left alert sample near $expectedAlert when mic gate closed, got $l", abs(l - expectedAlert) <= 30)
            assertTrue("Expected right alert sample near ${-expectedAlert} when mic gate closed, got $r", abs(r - (-expectedAlert)) <= 30)
        }

        // Now verify loud alert spikes at full scale are gently limited to -1 dBFS ceiling (~29204), never clipping
        encoder.setInternalVolume(1.0f)
        val loudAlert = ShortArray(blockFrames * 2) { idx ->
            if (idx % 2 == 0) 32767 else -32767
        }
        nowNs += blockNs
        encoder.pushMicFrames(quietMic, blockFrames)
        encoder.pushInternalFrames(loudAlert, blockFrames)
        encoder.processMixBlock1024(
            codec = codec,
            publish = true,
            nowElapsedNs = nowNs,
            micStreamActiveOverride = true,
            internalStreamActiveOverride = true
        )
        val limitedShorts = decodeInterleavedShorts(codec.queuedBlocks.last().pcmBytes)
        val ceilingInt = AudioSoftLimiter.MASTER_CEILING_MINUS_1DBFS_PCM16.toInt() + 15 // allow tiny mic floor sum
        for (f in 0 until blockFrames) {
            val l = limitedShorts[f * 2].toInt()
            val r = limitedShorts[f * 2 + 1].toInt()
            assertTrue("Expected loud alert L positive and limited <= -1 dBFS ($ceilingInt), got $l", l in 27000..ceilingInt)
            assertTrue("Expected loud alert R negative and limited >= -(-1 dBFS) (${-ceilingInt}), got $r", r in -ceilingInt..-27000)
        }
    }

    @Test
    fun micVolume300Percent_overdriveExceeds200And250AndBypassesSoftLimiter() {
        val blockFrames = AudioEncoder.AAC_FRAME_SAMPLES
        val blockNs = 21_333_333L

        fun runBlockForVolume(volume: Float, amplitude: Int): Pair<Double, Int> {
            val encoder = AudioEncoder(
                sampleRateHz = 48000,
                channelCount = 2,
                bitrateKbps = 128,
                rtmpClient = RtmpClient()
            )
            encoder.setEchoCancellationMode(EchoCancellationMode.OFF)
            encoder.setMicGateEnabled(false)
            encoder.setMicAgcEnabled(false)
            encoder.setMicVolume(volume)
            assertEquals(volume.coerceIn(0f, 3.0f), encoder.micVolume.value, 0.001f)
            encoder.setInternalVolume(0f)
            encoder.setAudioMixMode(AudioMixMode.MIX)
            var nowNs = 1_000_000_000L
            encoder.setStreamStartTime(nowNs)

            val codec = CapturingCodecBridge()
            // 1 kHz-ish square/alternating tone well above the 90 Hz HPF cutoff
            val micTone = ShortArray(blockFrames) { idx ->
                if ((idx / 24) % 2 == 0) amplitude.toShort() else (-amplitude).toShort()
            }
            val silenceInt = ShortArray(blockFrames * 2)

            repeat(4) {
                nowNs += blockNs
                encoder.pushMicFrames(micTone, blockFrames)
                encoder.pushInternalFrames(silenceInt, blockFrames)
                encoder.processMixBlock1024(
                    codec = codec,
                    publish = true,
                    nowElapsedNs = nowNs,
                    micStreamActiveOverride = true,
                    internalStreamActiveOverride = true
                )
            }

            val outShorts = decodeInterleavedShorts(codec.queuedBlocks.last().pcmBytes)
            var sqSum = 0.0
            var peak = 0
            for (s in outShorts) {
                val v = s.toInt()
                sqSum += v.toDouble() * v.toDouble()
                val absV = abs(v)
                if (absV > peak) peak = absV
            }
            val rms = kotlin.math.sqrt(sqSum / outShorts.size)
            return rms to peak
        }

        // Moderate quiet mic signal: 300% (4.0x overdrive) must beat 200% (2.0x) and 250% (2.5x)
        val (rms200, peak200) = runBlockForVolume(2.0f, 6000)
        val (rms250, peak250) = runBlockForVolume(2.5f, 6000)
        val (rms300, peak300) = runBlockForVolume(3.0f, 6000)

        assertTrue("Expected 250% RMS ($rms250) > 200% RMS ($rms200)", rms250 > rms200)
        assertTrue("Expected 300% RMS ($rms300) > 250% RMS ($rms250)", rms300 > rms250)
        assertTrue("Expected 300% peak ($peak300) > 250% peak ($peak250)", peak300 > peak250)
        assertTrue("Expected 300% peak ($peak300) > 200% peak ($peak200)", peak300 > peak200)

        // Loud signal: <=250% stays limited below/at -1 dBFS ceiling (~29204), while 300% bypasses
        // the soft-limiter and hits hard clamp (32767) without wraparound.
        val (_, peakLoud250) = runBlockForVolume(2.5f, 16000)
        val (_, peakLoud300) = runBlockForVolume(3.0f, 16000)
        val softCeiling = AudioSoftLimiter.MASTER_CEILING_MINUS_1DBFS_PCM16.toInt() + 10
        assertTrue("Expected 250% peak ($peakLoud250) limited <= $softCeiling", peakLoud250 <= softCeiling)
        assertTrue("Expected 300% peak ($peakLoud300) to bypass -1 dBFS limiter ($softCeiling)", peakLoud300 > softCeiling)
        assertTrue("Expected full-scale hard clamp (32767..32768), got $peakLoud300", peakLoud300 in 32767..32768)

        // Verify computeEffectiveMicGain stays linear <= 2.5f and applies overdrive > 2.5f
        assertEquals(2.0f, AudioSoftLimiter.computeEffectiveMicGain(2.0f), 0.0001f)
        assertEquals(2.5f, AudioSoftLimiter.computeEffectiveMicGain(2.5f), 0.0001f)
        assertTrue(AudioSoftLimiter.computeEffectiveMicGain(2.75f) > 2.75f)
        assertTrue(AudioSoftLimiter.computeEffectiveMicGain(3.0f) > AudioSoftLimiter.computeEffectiveMicGain(2.75f))
    }
}

