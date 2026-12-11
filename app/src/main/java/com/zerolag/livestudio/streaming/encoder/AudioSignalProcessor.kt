package com.zerolag.livestudio.streaming.encoder

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.tanh

/**
 * Zero-allocation audio DSP helpers used inside AudioEncoder's real-time mixing loop.
 */
object AudioSoftLimiter {
    private const val KNEE_PCM16 = 24576.0f // 0.75 * 32768
    private const val HEADROOM_PCM16 = 8191.0f // 32767 - 24576

    /**
     * Applies mic gain and smooth C1 tanh soft-limiting when [micGain] > 1.0f (above 100%).
     * Keeps normal levels linear up to 0.75 FS and smoothly compresses peaks toward +/- 32767.
     */
    fun applyGainWithSoftLimiter(rawSamplePcm16: Int, micGain: Float): Float {
        if (micGain <= 0f || rawSamplePcm16 == 0) return 0f
        if (micGain <= 1.0f) {
            return rawSamplePcm16 * micGain
        }
        val scaled = rawSamplePcm16 * micGain
        val absScaled = abs(scaled)
        if (absScaled <= KNEE_PCM16) {
            return scaled
        }
        val excess = (absScaled - KNEE_PCM16) / HEADROOM_PCM16
        val limitedAbs = KNEE_PCM16 + HEADROOM_PCM16 * tanh(excess.toDouble()).toFloat()
        return sign(scaled) * limitedAbs
    }
}

/**
 * Lightweight zero-allocation echo ducker for EchoCancellationMode.STRONG.
 * Smoothly attenuates mic gain up to 12 dB when game/internal audio has voice-like energy
 * and the mic level is low-to-moderate, while avoiding ducking when the user speaks loudly
 * over the internal audio.
 */
class EchoDucker {
    companion object {
        const val ATTACK_TAU_MS = 10f
        const val RELEASE_TAU_MS = 250f
        const val DUCK_GAIN_12DB = 0.25118864f // 10^(-12/20)
        const val INTERNAL_VOICE_RMS_THRESHOLD = 0.025f
        const val MIC_LOUDER_RATIO_THRESHOLD = 1.35f
        const val MIC_ABSOLUTE_SPEECH_RMS = 0.25f
    }

    @Volatile
    var currentGain: Float = 1.0f
        private set

    fun reset() {
        currentGain = 1.0f
    }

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
