package com.zerolag.livestudio.audio

import android.app.Application
import android.media.MediaCodec
import android.media.MediaRecorder
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.models.AudioMixMode
import com.zerolag.livestudio.data.models.EchoCancellationMode
import com.zerolag.livestudio.data.models.MicSourcePreference
import com.zerolag.livestudio.streaming.encoder.AudioEncoder
import com.zerolag.livestudio.streaming.encoder.AudioRingBuffer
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
}
