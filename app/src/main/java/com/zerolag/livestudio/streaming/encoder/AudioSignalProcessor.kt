package com.zerolag.livestudio.streaming.encoder

import com.zerolag.livestudio.data.models.DspStrength
import com.zerolag.livestudio.data.models.MicVolumeConstants
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Zero-allocation audio DSP helpers used inside AudioEncoder's real-time mixing loop.
 */
object AudioSoftLimiter {
    const val DEFAULT_KNEE_FRACTION = 0.8f
    private const val MAX_PCM16 = 32767.0f
    /** -1 dBFS ceiling in PCM16 scale: 32767 * 10^(-1/20) ≈ 29203.62 */
    const val MASTER_CEILING_MINUS_1DBFS_PCM16 = 29203.62f

    /**
     * Tanh-style soft limiter with linear pass-through below [kneeFraction] of full scale
     * (default 0.8 FS = 26214.4) and smooth asymptotic compression into (-32767, +32767).
     */
    fun applyTanhSoftLimiterPcm16(samplePcm16: Float, kneeFraction: Float = DEFAULT_KNEE_FRACTION): Float {
        if (samplePcm16 == 0f) return 0f
        val knee = 32768.0f * kneeFraction
        val absVal = abs(samplePcm16)
        if (absVal <= knee) {
            return samplePcm16
        }
        val headroom = MAX_PCM16 - knee
        val excess = (absVal - knee) / headroom
        val limitedAbs = knee + headroom * tanh(excess.toDouble()).toFloat()
        return sign(samplePcm16) * limitedAbs.coerceAtMost(MAX_PCM16)
    }

    /**
     * Gentle master bus soft-limiter with linear pass-through below [kneeFraction] of full scale
     * (default 0.8 FS = 26214.4) and smooth tanh asymptotic ceiling at -1 dBFS ([ceilingPcm16]).
     * Applied only once to the combined stereo mix output so loud alerts never clip or distort.
     */
    fun applyMasterSoftLimiterPcm16(
        samplePcm16: Float,
        kneeFraction: Float = DEFAULT_KNEE_FRACTION,
        ceilingPcm16: Float = MASTER_CEILING_MINUS_1DBFS_PCM16
    ): Float {
        if (samplePcm16 == 0f) return 0f
        val knee = (32768.0f * kneeFraction).coerceAtMost(ceilingPcm16 - 1f)
        val absVal = abs(samplePcm16)
        if (absVal <= knee) {
            return samplePcm16
        }
        val headroom = (ceilingPcm16 - knee).coerceAtLeast(1f)
        val excess = (absVal - knee) / headroom
        val limitedAbs = knee + headroom * tanh(excess.toDouble()).toFloat()
        return sign(samplePcm16) * limitedAbs.coerceAtMost(ceilingPcm16)
    }

    /**
     * Applies mic gain and smooth C1 tanh soft-limiting (knee at 0.8 FS).
     */
    fun applyGainWithSoftLimiter(rawSamplePcm16: Int, micGain: Float): Float {
        if (micGain <= 0f || rawSamplePcm16 == 0) return 0f
        val scaled = rawSamplePcm16 * micGain
        return applyTanhSoftLimiterPcm16(scaled, DEFAULT_KNEE_FRACTION)
    }

    /** Extra gain slope applied above [MicVolumeConstants.MIC_HIGH_BOOST_THRESHOLD] (250%). */
    const val MIC_HIGH_BOOST_OVERDRIVE_SLOPE = 3.0f

    /**
     * Maps user mic volume (0f..3.0f) to effective linear gain:
     * - 0%..250% (0f..2.5f): strictly linear 1:1.
     * - 251%..300% (>2.5f): aggressive overdrive multiplier (e.g. 2.75f -> 3.25x, 3.0f -> 4.0x).
     */
    fun computeEffectiveMicGain(userMicVol: Float): Float {
        val clamped = userMicVol.coerceIn(0f, MicVolumeConstants.MAX_MIC_VOLUME)
        return if (clamped <= MicVolumeConstants.MIC_HIGH_BOOST_THRESHOLD) {
            clamped
        } else {
            MicVolumeConstants.MIC_HIGH_BOOST_THRESHOLD +
                (clamped - MicVolumeConstants.MIC_HIGH_BOOST_THRESHOLD) * MIC_HIGH_BOOST_OVERDRIVE_SLOPE
        }
    }

    /**
     * Hard-clamps a PCM16-scale float sample to signed 16-bit integer range without soft-limiting.
     * Used only when user mic boost exceeds 250% so overdrive peaks are not squashed down.
     */
    fun hardClampPcm16(samplePcm16: Float): Int =
        samplePcm16.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
}

/**
 * DC blocker + 2nd-order Butterworth high-pass filter (~90 Hz) to remove rumble and DC offset
 * from mono microphone audio without heap allocations.
 */
class DcBlockAndHighPassFilter(
    sampleRateHz: Int = 48000,
    private val cutoffHz: Double = 90.0
) {
    private var dcPrevX = 0.0f
    private var dcPrevY = 0.0f

    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0

    private var z1 = 0.0
    private var z2 = 0.0

    init {
        configure(sampleRateHz)
    }

    fun configure(sampleRateHz: Int) {
        val fs = sampleRateHz.coerceAtLeast(8000).toDouble()
        val omega = 2.0 * PI * cutoffHz / fs
        val cosW = cos(omega)
        val sinW = sin(omega)
        val alpha = sinW / sqrt(2.0) // Butterworth Q = 1/sqrt(2)
        val a0 = 1.0 + alpha
        b0 = ((1.0 + cosW) * 0.5) / a0
        b1 = (-(1.0 + cosW)) / a0
        b2 = ((1.0 + cosW) * 0.5) / a0
        a1 = (-2.0 * cosW) / a0
        a2 = (1.0 - alpha) / a0
        reset()
    }

    fun reset() {
        dcPrevX = 0.0f
        dcPrevY = 0.0f
        z1 = 0.0
        z2 = 0.0
    }

    fun processSample(x: Float): Float {
        val dcY = x - dcPrevX + 0.995f * dcPrevY
        dcPrevX = x
        dcPrevY = dcY

        val out = b0 * dcY + z1
        z1 = b1 * dcY - a1 * out + z2
        z2 = b2 * dcY - a2 * out
        return out.toFloat()
    }
}

/**
 * Downward noise gate / expander with hysteresis.
 * Never hard-mutes; reduces gain smoothly up to -20 dB when below threshold.
 */
class NoiseGateExpander(
    sampleRateHz: Int = 48000
) {
    companion object {
        const val ATTACK_MS = 5.0f
        const val RELEASE_MS = 220.0f
        const val FLOOR_GAIN_MINUS_12DB = 0.25118864f // 10^(-12/20)
        const val FLOOR_GAIN_MINUS_20DB = 0.1f        // legacy reference
    }

    private var sampleRate = sampleRateHz.coerceAtLeast(8000)
    private var envAttackCoeff = 0f
    private var envReleaseCoeff = 0f
    private var gainAttackCoeff = 0f
    private var gainReleaseCoeff = 0f

    private var envelope = 0f
    private var currentGain = 1.0f

    @Volatile
    var enabled: Boolean = true

    @Volatile
    var strength: DspStrength = DspStrength.MEDIUM

    @Volatile
    var isGateOpen: Boolean = true
        private set

    init {
        configure(sampleRate)
    }

    fun configure(sampleRateHz: Int) {
        sampleRate = sampleRateHz.coerceAtLeast(8000)
        val sr = sampleRate.toDouble()
        envAttackCoeff = (1.0 - exp(-1.0 / (0.005 * sr))).toFloat()
        envReleaseCoeff = (1.0 - exp(-1.0 / (0.080 * sr))).toFloat()
        gainAttackCoeff = (1.0 - exp(-1.0 / ((ATTACK_MS / 1000.0) * sr))).toFloat()
        gainReleaseCoeff = (1.0 - exp(-1.0 / ((RELEASE_MS / 1000.0) * sr))).toFloat()
        reset()
    }

    fun reset() {
        envelope = 0f
        currentGain = 1.0f
        isGateOpen = true
    }

    private fun openThresholdDb(): Float = when (strength) {
        DspStrength.LOW -> -58f
        DspStrength.MEDIUM -> -52f
        DspStrength.HIGH -> -46f
    }

    private fun closeThresholdDb(): Float = openThresholdDb() - 6f

    private fun floorGain(): Float = FLOOR_GAIN_MINUS_12DB

    fun processSample(normalizedSample: Float): Float {
        if (!enabled) {
            isGateOpen = true
            currentGain = 1.0f
            return normalizedSample
        }
        val absVal = abs(normalizedSample)
        val envCoeff = if (absVal > envelope) envAttackCoeff else envReleaseCoeff
        envelope += (absVal - envelope) * envCoeff

        val envDb = 20f * log10((envelope + 1e-7f).toDouble()).toFloat()
        val openThresh = openThresholdDb()
        val closeThresh = closeThresholdDb()

        val open = if (isGateOpen) {
            envDb >= closeThresh
        } else {
            envDb >= openThresh
        }
        isGateOpen = open

        val targetGain = if (open) 1.0f else floorGain()
        val gCoeff = if (targetGain > currentGain) gainAttackCoeff else gainReleaseCoeff
        currentGain += (targetGain - currentGain) * gCoeff
        return normalizedSample * currentGain
    }
}

/**
 * Automatic Gain Control (AGC) / normalizer for mono microphone signal.
 * Target RMS ~-20 dBFS (configurable by strength), max +12 dB boost,
 * slow gain increase and fast gain reduction, frozen when gate is closed.
 */
class MicAgc(
    sampleRateHz: Int = 48000
) {
    companion object {
        const val MAX_GAIN_LINEAR = 1.5f       // +3.5 dB cap to prevent wired mic distortion
        const val MIN_GAIN_LINEAR = 0.5f       // -6 dB
        const val SILENCE_FREEZE_RMS = 0.008f  // ~-42 dBFS: never amplify room/fan noise during pauses
    }

    private var sampleRate = sampleRateHz.coerceAtLeast(8000)
    private var rmsSqAvg = 0.0f
    private var rmsCoeff = 0f
    private var gainSlowAttackCoeff = 0f
    private var gainFastReleaseCoeff = 0f
    private var currentGain = 1.0f

    @Volatile
    var enabled: Boolean = false

    @Volatile
    var strength: DspStrength = DspStrength.MEDIUM

    @Volatile
    var currentGainDb: Float = 0f
        private set

    init {
        configure(sampleRate)
    }

    fun configure(sampleRateHz: Int) {
        sampleRate = sampleRateHz.coerceAtLeast(8000)
        val sr = sampleRate.toDouble()
        rmsCoeff = (1.0 - exp(-1.0 / (0.050 * sr))).toFloat()
        gainSlowAttackCoeff = (1.0 - exp(-1.0 / (0.400 * sr))).toFloat()
        gainFastReleaseCoeff = (1.0 - exp(-1.0 / (0.040 * sr))).toFloat()
        reset()
    }

    fun reset() {
        rmsSqAvg = 0.0f
        currentGain = 1.0f
        currentGainDb = 0f
    }

    private fun targetRms(): Float = when (strength) {
        DspStrength.LOW -> 0.07943282f    // -22 dBFS
        DspStrength.MEDIUM -> 0.1f        // -20 dBFS
        DspStrength.HIGH -> 0.15848932f   // -16 dBFS
    }

    private fun maxGain(): Float = when (strength) {
        DspStrength.LOW -> 1.25f            // +1.9 dB
        DspStrength.MEDIUM -> 1.35f         // +2.6 dB
        DspStrength.HIGH -> MAX_GAIN_LINEAR // +3.5 dB
    }

    fun processSample(normalizedSample: Float, gateOpen: Boolean): Float {
        if (!enabled) {
            currentGain = 1.0f
            currentGainDb = 0f
            return normalizedSample
        }
        val sq = normalizedSample * normalizedSample
        rmsSqAvg += (sq - rmsSqAvg) * rmsCoeff
        val rms = sqrt(rmsSqAvg.coerceAtLeast(1e-12f))

        if (gateOpen && rms >= SILENCE_FREEZE_RMS) {
            val desiredGain = (targetRms() / rms).coerceIn(MIN_GAIN_LINEAR, maxGain())
            val coeff = if (desiredGain > currentGain) gainSlowAttackCoeff else gainFastReleaseCoeff
            currentGain += (desiredGain - currentGain) * coeff
        }
        currentGain = currentGain.coerceIn(MIN_GAIN_LINEAR, maxGain())
        currentGainDb = (20.0 * ln(currentGain.toDouble()) / ln(10.0)).toFloat()
        return normalizedSample * currentGain
    }
}

/**
 * Complete mono mic DSP chain (strictly isolated to the microphone PCM channel):
 * DC-block + 90 Hz HPF -> Noise Gate (with hysteresis) -> AGC -> User Mic Gain.
 * Internal/browser playback audio never enters this chain; final limiting happens
 * once on the combined stereo mix via [AudioSoftLimiter.applyMasterSoftLimiterPcm16].
 * Zero heap allocations per sample or block.
 */
class MicDspChain(sampleRateHz: Int = 48000) {
    val hpFilter = DcBlockAndHighPassFilter(sampleRateHz)
    val noiseGate = NoiseGateExpander(sampleRateHz)
    val agc = MicAgc(sampleRateHz)

    fun configure(sampleRateHz: Int) {
        hpFilter.configure(sampleRateHz)
        noiseGate.configure(sampleRateHz)
        agc.configure(sampleRateHz)
    }

    fun reset() {
        hpFilter.reset()
        noiseGate.reset()
        agc.reset()
    }

    /**
     * Processes [frameCount] mono PCM16 microphone samples into [outMonoFloatPcm16],
     * scaled by [userMicGain] (0f..3.0f, with overdrive scaling above 2.5f) without pre-mix
     * limiting. Below or at 250%, the master bus limiter (-1 dBFS ceiling) handles peak control
     * once after summing; above 250%, overdrive peaks bypass soft-limiting and hard-clamp only
     * to signed 16-bit range (-32768..32767).
     * Note: [outMonoFloatPcm16] holds PCM16-scale floats (unclipped headroom for final mix).
     */
    fun processMonoBlock(
        rawMonoPcm16: ShortArray,
        frameCount: Int,
        userMicGain: Float,
        outMonoFloatPcm16: FloatArray
    ) {
        val n = minOf(frameCount, rawMonoPcm16.size, outMonoFloatPcm16.size)
        val invScale = 1.0f / 32768.0f
        for (i in 0 until n) {
            val xNorm = rawMonoPcm16[i] * invScale
            val filtered = hpFilter.processSample(xNorm)
            val gated = noiseGate.processSample(filtered)
            val leveled = agc.processSample(gated, noiseGate.isGateOpen)
            outMonoFloatPcm16[i] = leveled * 32768.0f * userMicGain
        }
    }
}

/**
 * Adaptive echo ducker for EchoCancellationMode.STRONG.
 * Uses internal-capture audio as reference on a down-mixed 16 kHz ring buffer,
 * estimates speaker->mic acoustic bleed delay across 0..250 ms via cross-correlation
 * every ~200 ms, measures similarity, and smoothly ducks mic gain up to 12 dB
 * (attack 10 ms, release 250 ms) only when bleed is detected and user isn't speaking louder.
 * Zero heap allocations during runtime updates.
 */
class EchoDucker {
    companion object {
        const val ATTACK_TAU_MS = 10f
        const val RELEASE_TAU_MS = 250f
        const val DUCK_GAIN_12DB = 0.25118864f // 10^(-12/20)
        const val INTERNAL_VOICE_RMS_THRESHOLD = 0.025f
        const val MIC_LOUDER_RATIO_THRESHOLD = 1.35f
        const val MIC_ABSOLUTE_SPEECH_RMS = 0.25f

        const val CORR_SAMPLE_RATE_16K = 16_000
        const val MAX_DELAY_MS = 250
        const val MAX_LAG_SAMPLES_16K = (CORR_SAMPLE_RATE_16K * MAX_DELAY_MS) / 1000 // 4000
        const val WINDOW_SAMPLES_16K = (CORR_SAMPLE_RATE_16K * 200) / 1000 // 3200 (200 ms)
        const val RING_LEN_16K = WINDOW_SAMPLES_16K + MAX_LAG_SAMPLES_16K + 256
        const val CORRELATION_SIMILARITY_THRESHOLD = 0.35f
    }

    @Volatile
    var currentGain: Float = 1.0f
        private set

    @Volatile
    var estimatedDelayMs: Int = 0
        private set

    @Volatile
    var lastSimilarity: Float = 0f
        private set

    private val micRing16k = FloatArray(RING_LEN_16K)
    private val refRing16k = FloatArray(RING_LEN_16K)
    private var writeIdx = 0
    private var filled16k = 0
    private var phaseAccum = 0
    private var samplesSinceCorr = 0
    private var lastDelayedRefRms = 0f

    fun reset() {
        currentGain = 1.0f
        estimatedDelayMs = 0
        lastSimilarity = 0f
        micRing16k.fill(0f)
        refRing16k.fill(0f)
        writeIdx = 0
        filled16k = 0
        phaseAccum = 0
        samplesSinceCorr = 0
        lastDelayedRefRms = 0f
    }

    /**
     * Feeds 16 kHz-decimated samples from real-time mono mic & stereo internal capture,
     * updates cross-correlation delay & similarity every ~200 ms, and smooths duck gain.
     */
    fun updateWithAudioFrames(
        micMonoPcm16: ShortArray,
        internalStereoPcm16: ShortArray,
        frameCount: Int,
        internalChannels: Int,
        sampleRateHz: Int,
        enabled: Boolean
    ): Float {
        if (!enabled || frameCount <= 0 || sampleRateHz <= 0) {
            if (!enabled) reset()
            return currentGain
        }

        val sr = sampleRateHz.coerceAtLeast(8000)
        var micSq = 0.0
        var intSq = 0.0
        var p = phaseAccum
        var w = writeIdx
        var filled = filled16k
        var new16k = 0
        val inv32k = 1.0f / 32768.0f

        for (i in 0 until frameCount) {
            val m = micMonoPcm16[i] * inv32k
            val intBase = i * internalChannels
            val ref = if (internalChannels >= 2 && intBase + 1 < internalStereoPcm16.size) {
                ((internalStereoPcm16[intBase] + internalStereoPcm16[intBase + 1]) * 0.5f) * inv32k
            } else if (intBase < internalStereoPcm16.size) {
                internalStereoPcm16[intBase] * inv32k
            } else {
                0f
            }
            micSq += m * m
            intSq += ref * ref

            p += CORR_SAMPLE_RATE_16K
            if (p >= sr) {
                p -= sr
                micRing16k[w] = m
                refRing16k[w] = ref
                w = (w + 1) % RING_LEN_16K
                if (filled < RING_LEN_16K) filled++
                new16k++
            }
        }
        phaseAccum = p
        writeIdx = w
        filled16k = filled
        samplesSinceCorr += new16k

        val micRms = sqrt(micSq / frameCount).toFloat()
        val intRms = sqrt(intSq / frameCount).toFloat()

        if (filled >= WINDOW_SAMPLES_16K + MAX_LAG_SAMPLES_16K && samplesSinceCorr >= WINDOW_SAMPLES_16K) {
            samplesSinceCorr = 0
            recomputeDelayAndSimilarity()
        }

        val chunkDurationMs = (frameCount * 1000f) / sr
        val refActive = maxOf(intRms, lastDelayedRefRms) >= INTERNAL_VOICE_RMS_THRESHOLD
        val bleedDetected = lastSimilarity >= CORRELATION_SIMILARITY_THRESHOLD
        val userClearlyLouder = micRms > maxOf(intRms, lastDelayedRefRms) * MIC_LOUDER_RATIO_THRESHOLD ||
            micRms >= MIC_ABSOLUTE_SPEECH_RMS

        val targetGain = if (refActive && bleedDetected && !userClearlyLouder) {
            DUCK_GAIN_12DB
        } else {
            1.0f
        }

        val dtMs = chunkDurationMs.coerceIn(1f, 200f)
        val tauMs = if (targetGain < currentGain) ATTACK_TAU_MS else RELEASE_TAU_MS
        val alpha = (1f - exp((-dtMs / tauMs).toDouble()).toFloat()).coerceIn(0f, 1f)
        currentGain += (targetGain - currentGain) * alpha
        currentGain = currentGain.coerceIn(DUCK_GAIN_12DB, 1.0f)
        return currentGain
    }

    private fun recomputeDelayAndSimilarity() {
        val newestStart = (writeIdx - WINDOW_SAMPLES_16K + RING_LEN_16K) % RING_LEN_16K

        // Compute mic energy across 200 ms window
        var micSum = 0.0
        for (i in 0 until WINDOW_SAMPLES_16K step 4) {
            val idx = (newestStart + i) % RING_LEN_16K
            micSum += micRing16k[idx]
        }
        val coarseCount = (WINDOW_SAMPLES_16K + 3) / 4
        val micMean = micSum / coarseCount
        var micVar = 0.0
        for (i in 0 until WINDOW_SAMPLES_16K step 4) {
            val idx = (newestStart + i) % RING_LEN_16K
            val dm = micRing16k[idx] - micMean
            micVar += dm * dm
        }
        if (micVar <= 1e-7) {
            lastSimilarity = 0f
            return
        }

        var bestCoarseLag = 0
        var bestCoarseAbsCorr = 0.0
        var lag = 0
        while (lag <= MAX_LAG_SAMPLES_16K) {
            val corr = normalizedCorrAtLag(newestStart, lag, stride = 8)
            val absCorr = abs(corr)
            if (absCorr > bestCoarseAbsCorr) {
                bestCoarseAbsCorr = absCorr
                bestCoarseLag = lag
            }
            lag += 8
        }

        var bestFineLag = bestCoarseLag
        var bestFineAbsCorr = 0.0
        var bestRefRms = 0f
        val startLag = maxOf(0, bestCoarseLag - 8)
        val endLag = minOf(MAX_LAG_SAMPLES_16K, bestCoarseLag + 8)
        for (fineLag in startLag..endLag step 2) {
            val corr = normalizedCorrAtLag(newestStart, fineLag, stride = 2)
            val absCorr = abs(corr)
            if (absCorr > bestFineAbsCorr) {
                bestFineAbsCorr = absCorr
                bestFineLag = fineLag
                bestRefRms = refRmsAtLag(newestStart, fineLag, stride = 4)
            }
        }

        estimatedDelayMs = (bestFineLag * 1000) / CORR_SAMPLE_RATE_16K
        lastSimilarity = bestFineAbsCorr.toFloat().coerceIn(0f, 1f)
        lastDelayedRefRms = bestRefRms
    }

    private fun refRmsAtLag(micWindowStart: Int, lagSamples: Int, stride: Int): Float {
        var sq = 0.0
        var n = 0
        var i = 0
        while (i < WINDOW_SAMPLES_16K) {
            val refIdx = (micWindowStart - lagSamples + i + RING_LEN_16K) % RING_LEN_16K
            val v = refRing16k[refIdx].toDouble()
            sq += v * v
            n++
            i += stride
        }
        return if (n > 0) sqrt(sq / n).toFloat() else 0f
    }

    private fun normalizedCorrAtLag(micWindowStart: Int, lagSamples: Int, stride: Int): Double {
        var sumM = 0.0
        var sumR = 0.0
        var n = 0
        var i = 0
        while (i < WINDOW_SAMPLES_16K) {
            val mIdx = (micWindowStart + i) % RING_LEN_16K
            val rIdx = (micWindowStart - lagSamples + i + RING_LEN_16K) % RING_LEN_16K
            sumM += micRing16k[mIdx]
            sumR += refRing16k[rIdx]
            n++
            i += stride
        }
        if (n <= 0) return 0.0
        val meanM = sumM / n
        val meanR = sumR / n
        var num = 0.0
        var denM = 0.0
        var denR = 0.0
        i = 0
        while (i < WINDOW_SAMPLES_16K) {
            val mIdx = (micWindowStart + i) % RING_LEN_16K
            val rIdx = (micWindowStart - lagSamples + i + RING_LEN_16K) % RING_LEN_16K
            val dm = micRing16k[mIdx] - meanM
            val dr = refRing16k[rIdx] - meanR
            num += dm * dr
            denM += dm * dm
            denR += dr * dr
            i += stride
        }
        val denom = sqrt(denM * denR)
        if (denom <= 1e-8) return 0.0
        return (num / denom).coerceIn(-1.0, 1.0)
    }

    /**
     * Backward-compatible chunk-RMS helper used by unit tests and fallback paths.
     */
    fun updateForChunk(
        micRmsNormalized: Float,
        internalRmsNormalized: Float,
        chunkDurationMs: Float,
        enabled: Boolean
    ): Float {
        if (!enabled) {
            currentGain = 1.0f
            return 1.0f
        }
        val internalVoiceActive = internalRmsNormalized >= INTERNAL_VOICE_RMS_THRESHOLD
        val userClearlyLouder = micRmsNormalized > internalRmsNormalized * MIC_LOUDER_RATIO_THRESHOLD ||
            micRmsNormalized >= MIC_ABSOLUTE_SPEECH_RMS
        val targetGain = if (internalVoiceActive && !userClearlyLouder) {
            DUCK_GAIN_12DB
        } else {
            1.0f
        }

        val dtMs = chunkDurationMs.coerceIn(1f, 200f)
        val tauMs = if (targetGain < currentGain) ATTACK_TAU_MS else RELEASE_TAU_MS
        val alpha = (1f - exp((-dtMs / tauMs).toDouble()).toFloat()).coerceIn(0f, 1f)
        currentGain += (targetGain - currentGain) * alpha
        currentGain = currentGain.coerceIn(DUCK_GAIN_12DB, 1.0f)
        return currentGain
    }
}
