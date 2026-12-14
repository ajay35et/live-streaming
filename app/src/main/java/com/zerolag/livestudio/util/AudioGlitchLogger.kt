package com.zerolag.livestudio.util

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.zerolag.livestudio.data.models.AudioEffectAttachStatus
import com.zerolag.livestudio.data.models.EchoCancellationMode
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Lightweight audio diagnostics & glitch logger.
 * - Controlled by Settings > Audio > "Audio glitch log" (default ON).
 * - When OFF, no background checks, sampling, or logging run.
 * - Cross-correlation echo check & periodic checks execute at most once per second on a background thread.
 * - Real-time audio thread pushes 8 kHz decimated samples and counters with zero allocations.
 * - Throttles identical event types to once every 10 seconds and keeps a rolling log <= 200 KB.
 */
object AudioGlitchLogger {

    const val MAX_LOG_BYTES = 200 * 1024
    const val SAME_EVENT_THROTTLE_MS = 10_000L
    const val SAMPLE_RATE_8K = 8_000
    const val RING_CAPACITY_8K = SAMPLE_RATE_8K * 2 // 2 seconds at 8 kHz
    const val ANALYSIS_WINDOW_SAMPLES_8K = SAMPLE_RATE_8K // 1 second window
    const val ECHO_MIN_LAG_SAMPLES_8K = (SAMPLE_RATE_8K * 20) / 1000 // 20 ms = 160 samples
    const val ECHO_MAX_LAG_SAMPLES_8K = (SAMPLE_RATE_8K * 600) / 1000 // 600 ms = 4800 samples
    const val ECHO_INTERNAL_SPEECH_RMS_THRESHOLD = 0.02f
    const val ECHO_CORRELATION_THRESHOLD = 0.45f
    const val CLIPPING_THRESHOLD_PCM16 = 32_500
    const val CLIPPING_COUNT_PER_SEC_THRESHOLD = 15
    const val UNEXPECTED_SILENCE_RMS_THRESHOLD = 0.0005f
    const val UNEXPECTED_SILENCE_DURATION_MS = 5_000L
    const val AUDIO_GAP_THRESHOLD_MS = 120L

    data class AudioContextSnapshot(
        val micSource: String = "MIC",
        val echoMode: EchoCancellationMode = EchoCancellationMode.AUTO,
        val aecStatus: AudioEffectAttachStatus = AudioEffectAttachStatus.NOT_AVAILABLE,
        val nsStatus: AudioEffectAttachStatus = AudioEffectAttachStatus.NOT_AVAILABLE,
        val micVolumePercent: Int = 100,
        val internalVolumePercent: Int = 80,
        val audioRoute: String = "speaker",
        val dualMicState: String = "OFF",
        val micUnderruns: Long = 0L,
        val internalUnderruns: Long = 0L,
        val micOverruns: Long = 0L,
        val internalOverruns: Long = 0L,
        val droppedBlocks: Long = 0L,
        val agcGainDb: Float = 0f,
        val gateOpen: Boolean = true,
        val estimatedBleedDelayMs: Int = 0
    )

    data class AudioEventsSummary(
        val totalEvents: Int,
        val countsByType: Map<String, Int>,
        val recentEvents: List<String>
    )

    internal data class LogEntry(
        val timestampMs: Long,
        val eventType: String,
        val formattedLine: String,
        val utf8Bytes: Int
    )

    internal data class EchoMatch(
        val delayMs: Int,
        val correlation: Float
    )

    @Volatile
    var isEnabled: Boolean = true

    @Volatile
    internal var wallTimeProvider: () -> Long = { System.currentTimeMillis() }

    @Volatile
    private var contextSnapshot = AudioContextSnapshot()

    private val logLock = Any()
    private val entries = ArrayDeque<LogEntry>()
    private val eventCounts = LinkedHashMap<String, Int>()
    private val lastLoggedWallByType = HashMap<String, Long>()
    private var currentLogBytes = 0

    // Preallocated 8 kHz circular capture buffers (zero audio-thread allocations)
    private val ringLock = Any()
    private val micRing8k = FloatArray(RING_CAPACITY_8K)
    private val intRing8k = FloatArray(RING_CAPACITY_8K)
    private var ringWriteIdx = 0
    private var ringSamplesFilled = 0
    private var resamplePhaseAccum = 0

    // Preallocated background snapshot buffers (reused on 1 Hz worker thread)
    private val bgMicOrdered = FloatArray(RING_CAPACITY_8K)
    private val bgIntOrdered = FloatArray(RING_CAPACITY_8K)

    // Audio-thread lock-free counters drained by 1 Hz background check
    private val pendingReadErrorCode = AtomicInteger(0)
    private val pendingGapMs = AtomicLong(0L)
    private val pendingGapKind = AtomicInteger(0) // 1 = mic, 2 = internal
    private val pendingClippedSamples = AtomicInteger(0)
    private val pendingInternalRestart = AtomicInteger(0)
    private val pendingDroppedBlocks = AtomicInteger(0)
    private val continuousUnexpectedSilenceMs = AtomicLong(0L)
    private val continuousInternalUnexpectedSilenceMs = AtomicLong(0L)
    @Volatile
    private var lastPeriodicCheckWallMs = 0L

    fun updateContext(
        micSource: String? = null,
        echoMode: EchoCancellationMode? = null,
        aecStatus: AudioEffectAttachStatus? = null,
        nsStatus: AudioEffectAttachStatus? = null,
        micVolumePercent: Int? = null,
        internalVolumePercent: Int? = null,
        audioRoute: String? = null,
        dualMicState: String? = null,
        micUnderruns: Long? = null,
        internalUnderruns: Long? = null,
        micOverruns: Long? = null,
        internalOverruns: Long? = null,
        droppedBlocks: Long? = null,
        agcGainDb: Float? = null,
        gateOpen: Boolean? = null,
        estimatedBleedDelayMs: Int? = null
    ) {
        val cur = contextSnapshot
        contextSnapshot = cur.copy(
            micSource = micSource ?: cur.micSource,
            echoMode = echoMode ?: cur.echoMode,
            aecStatus = aecStatus ?: cur.aecStatus,
            nsStatus = nsStatus ?: cur.nsStatus,
            micVolumePercent = micVolumePercent ?: cur.micVolumePercent,
            internalVolumePercent = internalVolumePercent ?: cur.internalVolumePercent,
            audioRoute = audioRoute ?: cur.audioRoute,
            dualMicState = dualMicState ?: cur.dualMicState,
            micUnderruns = micUnderruns ?: cur.micUnderruns,
            internalUnderruns = internalUnderruns ?: cur.internalUnderruns,
            micOverruns = micOverruns ?: cur.micOverruns,
            internalOverruns = internalOverruns ?: cur.internalOverruns,
            droppedBlocks = droppedBlocks ?: cur.droppedBlocks,
            agcGainDb = agcGainDb ?: cur.agcGainDb,
            gateOpen = gateOpen ?: cur.gateOpen,
            estimatedBleedDelayMs = estimatedBleedDelayMs ?: cur.estimatedBleedDelayMs
        )
    }

    fun getContextSnapshot(): AudioContextSnapshot = contextSnapshot

    fun resolveAudioRoute(context: Context): String {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return "speaker"
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            var hasWired = false
            for (dev in outputs) {
                when (dev.type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_BLE_SPEAKER,
                    AudioDeviceInfo.TYPE_HEARING_AID -> return "Bluetooth"

                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_LINE_ANALOG,
                    AudioDeviceInfo.TYPE_LINE_DIGITAL -> hasWired = true

                    else -> {}
                }
            }
            if (hasWired) "wired" else "speaker"
        } catch (_: Exception) {
            "speaker"
        }
    }

    fun isExternalAudioOutputDeviceType(deviceType: Int): Boolean {
        return when (deviceType) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
            else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
    }

    fun isExternalAudioOutputConnected(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.any { isExternalAudioOutputDeviceType(it.type) }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Called on AudioEncoderThread with zero allocations.
     * Decimates mic & internal PCM to 8 kHz for background echo correlation and updates
     * clipping / unexpected silence counters.
     */
    fun recordAudioChunkFromEncoder(
        micBuffer: ByteArray,
        micValidBytes: Int,
        intBuffer: ByteArray,
        intValidBytes: Int,
        mixedBuffer: ByteArray,
        mixedValidBytes: Int,
        sampleRateHz: Int,
        channelCount: Int,
        isLiveUnpaused: Boolean,
        isMicMuted: Boolean,
        isInternalMuted: Boolean,
        rawMicRmsNormalized: Float
    ) {
        if (!isEnabled) return

        val bytesPerFrame = (2 * channelCount).coerceAtLeast(2)
        val frameCount = (mixedValidBytes / bytesPerFrame).coerceAtLeast(0)
        val chunkDurationMs = if (sampleRateHz > 0) (frameCount * 1000L) / sampleRateHz else 20L

        // Track clipping in mixed output or raw mic input
        var clippedInChunk = 0
        for (i in 0 until mixedValidBytes - 1 step 2) {
            var mixedSample = (mixedBuffer[i].toInt() and 0xFF) or (mixedBuffer[i + 1].toInt() shl 8)
            if (mixedSample > 32767) mixedSample -= 65536
            if (abs(mixedSample) >= CLIPPING_THRESHOLD_PCM16) {
                clippedInChunk++
            }
        }
        if (clippedInChunk > 0) {
            pendingClippedSamples.addAndGet(clippedInChunk)
        }

        // Track unexpected mic silence while unmuted and streaming live
        if (isLiveUnpaused && !isMicMuted && rawMicRmsNormalized < UNEXPECTED_SILENCE_RMS_THRESHOLD) {
            continuousUnexpectedSilenceMs.addAndGet(chunkDurationMs.coerceAtLeast(1L))
        } else {
            continuousUnexpectedSilenceMs.set(0L)
        }

        // Downsample mic & internal audio to 8 kHz ring buffers (only when unmuted)
        if (sampleRateHz <= 0 || frameCount <= 0) return
        synchronized(ringLock) {
            var phase = resamplePhaseAccum
            var wIdx = ringWriteIdx
            var filled = ringSamplesFilled
            for (frame in 0 until frameCount) {
                phase += SAMPLE_RATE_8K
                if (phase >= sampleRateHz) {
                    phase -= sampleRateHz
                    val byteOffset = frame * bytesPerFrame

                    val micVal = if (!isMicMuted && byteOffset + 1 < micValidBytes) {
                        readMonoFrameNormalized(micBuffer, byteOffset, micValidBytes, channelCount)
                    } else 0f

                    val intVal = if (!isInternalMuted && byteOffset + 1 < intValidBytes) {
                        readMonoFrameNormalized(intBuffer, byteOffset, intValidBytes, channelCount)
                    } else 0f

                    micRing8k[wIdx] = micVal
                    intRing8k[wIdx] = intVal
                    wIdx = (wIdx + 1) % RING_CAPACITY_8K
                    if (filled < RING_CAPACITY_8K) filled++
                }
            }
            resamplePhaseAccum = phase
            ringWriteIdx = wIdx
            ringSamplesFilled = filled
        }
    }

    /**
     * Zero-allocation short-buffer overload called from the 1024-frame mixer/encoder thread.
     */
    fun recordAudioChunkFromEncoderShort(
        micMonoPcm16: ShortArray,
        intStereoPcm16: ShortArray,
        mixedStereoPcm16: ShortArray,
        frameCount: Int,
        internalChannels: Int,
        sampleRateHz: Int,
        isLiveUnpaused: Boolean,
        isMicMuted: Boolean,
        isInternalMuted: Boolean,
        hasInternalCapture: Boolean,
        rawMicRmsNormalized: Float,
        rawIntRmsNormalized: Float
    ) {
        if (!isEnabled || frameCount <= 0) return

        val chunkDurationMs = if (sampleRateHz > 0) (frameCount * 1000L) / sampleRateHz else 21L
        val mixedSampleLimit = minOf(frameCount * 2, mixedStereoPcm16.size)
        var clippedInChunk = 0
        for (i in 0 until mixedSampleLimit) {
            if (abs(mixedStereoPcm16[i].toInt()) >= CLIPPING_THRESHOLD_PCM16) {
                clippedInChunk++
            }
        }
        if (clippedInChunk > 0) {
            pendingClippedSamples.addAndGet(clippedInChunk)
        }

        if (isLiveUnpaused && !isMicMuted && rawMicRmsNormalized < UNEXPECTED_SILENCE_RMS_THRESHOLD) {
            continuousUnexpectedSilenceMs.addAndGet(chunkDurationMs.coerceAtLeast(1L))
        } else {
            continuousUnexpectedSilenceMs.set(0L)
        }

        if (isLiveUnpaused && !isInternalMuted && hasInternalCapture && rawIntRmsNormalized < UNEXPECTED_SILENCE_RMS_THRESHOLD) {
            continuousInternalUnexpectedSilenceMs.addAndGet(chunkDurationMs.coerceAtLeast(1L))
        } else {
            continuousInternalUnexpectedSilenceMs.set(0L)
        }

        if (sampleRateHz <= 0) return
        val inv32k = 1.0f / 32768.0f
        synchronized(ringLock) {
            var phase = resamplePhaseAccum
            var wIdx = ringWriteIdx
            var filled = ringSamplesFilled
            for (frame in 0 until frameCount) {
                phase += SAMPLE_RATE_8K
                if (phase >= sampleRateHz) {
                    phase -= sampleRateHz
                    val micVal = if (!isMicMuted && frame < micMonoPcm16.size) {
                        micMonoPcm16[frame] * inv32k
                    } else 0f
                    val intIdx = frame * internalChannels
                    val intVal = if (!isInternalMuted && hasInternalCapture && intIdx < intStereoPcm16.size) {
                        if (internalChannels >= 2 && intIdx + 1 < intStereoPcm16.size) {
                            ((intStereoPcm16[intIdx] + intStereoPcm16[intIdx + 1]) * 0.5f) * inv32k
                        } else {
                            intStereoPcm16[intIdx] * inv32k
                        }
                    } else 0f

                    micRing8k[wIdx] = micVal
                    intRing8k[wIdx] = intVal
                    wIdx = (wIdx + 1) % RING_CAPACITY_8K
                    if (filled < RING_CAPACITY_8K) filled++
                }
            }
            resamplePhaseAccum = phase
            ringWriteIdx = wIdx
            ringSamplesFilled = filled
        }
    }

    private fun readMonoFrameNormalized(
        buf: ByteArray,
        offset: Int,
        validBytes: Int,
        channelCount: Int
    ): Float {
        var s0 = (buf[offset].toInt() and 0xFF) or (buf[offset + 1].toInt() shl 8)
        if (s0 > 32767) s0 -= 65536
        if (channelCount >= 2 && offset + 3 < validBytes) {
            var s1 = (buf[offset + 2].toInt() and 0xFF) or (buf[offset + 3].toInt() shl 8)
            if (s1 > 32767) s1 -= 65536
            return ((s0 + s1) * 0.5f) / 32768f
        }
        return s0 / 32768f
    }

    /**
     * Zero-allocation read-error and gap recorder called from AudioEncoderThread.
     */
    fun reportReadErrorFromEncoder(errorCode: Int) {
        if (!isEnabled) return
        pendingReadErrorCode.compareAndSet(0, errorCode)
    }

    fun reportTimestampGapFromEncoder(gapMs: Long, isMic: Boolean) {
        if (!isEnabled || gapMs < AUDIO_GAP_THRESHOLD_MS) return
        val prev = pendingGapMs.get()
        if (gapMs > prev) {
            pendingGapMs.compareAndSet(prev, gapMs)
            pendingGapKind.set(if (isMic) 1 else 2)
        }
    }

    fun reportInternalCaptureRestart() {
        if (!isEnabled) return
        pendingInternalRestart.incrementAndGet()
    }

    fun reportDroppedAudioBlock() {
        if (!isEnabled) return
        pendingDroppedBlocks.incrementAndGet()
    }

    fun resetSessionTransientCounters() {
        pendingReadErrorCode.set(0)
        pendingGapMs.set(0L)
        pendingGapKind.set(0)
        pendingClippedSamples.set(0)
        pendingInternalRestart.set(0)
        pendingDroppedBlocks.set(0)
        continuousUnexpectedSilenceMs.set(0L)
        continuousInternalUnexpectedSilenceMs.set(0L)
        synchronized(ringLock) {
            micRing8k.fill(0f)
            intRing8k.fill(0f)
            ringWriteIdx = 0
            ringSamplesFilled = 0
            resamplePhaseAccum = 0
        }
    }

    /**
     * Runs at most once per second on a background thread. No-op when [isEnabled] is false.
     */
    fun runPeriodicBackgroundCheck(
        isLiveUnpaused: Boolean,
        isMicMuted: Boolean,
        isInternalMuted: Boolean,
        hasInternalCapture: Boolean,
        nowMs: Long = wallTimeProvider()
    ) {
        if (!isEnabled) return
        val elapsed = nowMs - lastPeriodicCheckWallMs
        if (elapsed in 0L until 950L) return
        lastPeriodicCheckWallMs = nowMs

        val errCode = pendingReadErrorCode.getAndSet(0)
        if (errCode != 0) {
            logEvent("AUDIO_READ_ERROR", "code=$errCode", nowMs)
        }

        val gapMs = pendingGapMs.getAndSet(0L)
        val gapKind = pendingGapKind.getAndSet(0)
        if (gapMs >= AUDIO_GAP_THRESHOLD_MS) {
            val streamLabel = if (gapKind == 2) "internal" else "mic"
            logEvent("AUDIO_GAP", "stream=$streamLabel gapMs=$gapMs", nowMs)
        }

        if (pendingInternalRestart.getAndSet(0) > 0) {
            logEvent("INTERNAL_AUDIO_RESTART", "capture=restarted", nowMs)
        }

        val clipped = pendingClippedSamples.getAndSet(0)
        if (clipped >= CLIPPING_COUNT_PER_SEC_THRESHOLD) {
            logEvent("AUDIO_CLIPPING", "clippedSamples=$clipped", nowMs)
        }

        val dropped = pendingDroppedBlocks.getAndSet(0)
        if (dropped > 0) {
            logEvent("AUDIO_BLOCK_DROPPED", "count=$dropped", nowMs)
        }

        val silenceMs = continuousUnexpectedSilenceMs.get()
        if (isLiveUnpaused && !isMicMuted && silenceMs >= UNEXPECTED_SILENCE_DURATION_MS) {
            logEvent("MIC_UNEXPECTED_SILENCE", "silenceMs=$silenceMs", nowMs)
        }

        val intSilenceMs = continuousInternalUnexpectedSilenceMs.get()
        if (isLiveUnpaused && !isInternalMuted && hasInternalCapture && intSilenceMs >= UNEXPECTED_SILENCE_DURATION_MS) {
            logEvent("INTERNAL_UNEXPECTED_SILENCE", "silenceMs=$intSilenceMs", nowMs)
        }

        if (isLiveUnpaused && !isMicMuted && !isInternalMuted && hasInternalCapture) {
            var count = 0
            synchronized(ringLock) {
                count = ringSamplesFilled
                if (count >= RING_CAPACITY_8K) {
                    val start = ringWriteIdx
                    val firstLen = RING_CAPACITY_8K - start
                    System.arraycopy(micRing8k, start, bgMicOrdered, 0, firstLen)
                    System.arraycopy(micRing8k, 0, bgMicOrdered, firstLen, start)
                    System.arraycopy(intRing8k, start, bgIntOrdered, 0, firstLen)
                    System.arraycopy(intRing8k, 0, bgIntOrdered, firstLen, start)
                }
            }
            if (count >= RING_CAPACITY_8K) {
                val echoMatch = detectEchoCrossCorrelation(bgMicOrdered, bgIntOrdered, RING_CAPACITY_8K)
                if (echoMatch != null) {
                    logEvent(
                        "ECHO_SUSPECTED",
                        "delayMs=${echoMatch.delayMs} corr=${String.format(Locale.US, "%.2f", echoMatch.correlation)}",
                        nowMs
                    )
                }
            }
        }
    }

    /**
     * Computes normalized cross-correlation between recent [ANALYSIS_WINDOW_SAMPLES_8K] mic samples
     * and delayed internal audio samples over lags 20..600 ms (160..4800 samples at 8 kHz).
     */
    internal fun detectEchoCrossCorrelation(
        micSamples8k: FloatArray,
        intSamples8k: FloatArray,
        totalLength: Int
    ): EchoMatch? {
        val window = ANALYSIS_WINDOW_SAMPLES_8K
        if (totalLength < window + ECHO_MAX_LAG_SAMPLES_8K) return null
        val micStart = totalLength - window

        // Check internal audio energy over the window + lag tail
        var intSum = 0.0
        var intSumSq = 0.0
        for (i in 0 until window) {
            val v = intSamples8k[micStart + i].toDouble()
            intSum += v
            intSumSq += v * v
        }
        val intRms = sqrt(intSumSq / window).toFloat()
        if (intRms < ECHO_INTERNAL_SPEECH_RMS_THRESHOLD) return null

        // Check mic energy
        var micSum = 0.0
        for (i in 0 until window) {
            micSum += micSamples8k[micStart + i].toDouble()
        }
        val micMean = micSum / window
        var micVarSum = 0.0
        for (i in 0 until window) {
            val dm = micSamples8k[micStart + i].toDouble() - micMean
            micVarSum += dm * dm
        }
        if (micVarSum <= 1e-6) return null
        val micRms = sqrt(micVarSum / window).toFloat()
        if (micRms < 0.003f) return null

        // Coarse scan step=4 (0.5 ms resolution) with stride=4 across window -> very fast (< 1 ms)
        var bestCoarseLag = -1
        var bestCoarseAbsCorr = 0.0
        var lag = ECHO_MIN_LAG_SAMPLES_8K
        while (lag <= ECHO_MAX_LAG_SAMPLES_8K) {
            val corr = computeNormalizedCorrelation(
                micSamples8k = micSamples8k,
                intSamples8k = intSamples8k,
                micStart = micStart,
                lagSamples = lag,
                window = window,
                stride = 4
            )
            val absCorr = abs(corr)
            if (absCorr > bestCoarseAbsCorr) {
                bestCoarseAbsCorr = absCorr
                bestCoarseLag = lag
            }
            lag += 4
        }

        if (bestCoarseLag < 0 || bestCoarseAbsCorr < ECHO_CORRELATION_THRESHOLD * 0.75) {
            return null
        }

        // Fine scan (+/- 4 samples at full stride=1) around best coarse peak
        var bestFineLag = bestCoarseLag
        var bestFineAbsCorr = 0.0
        val fineStart = max(ECHO_MIN_LAG_SAMPLES_8K, bestCoarseLag - 4)
        val fineEnd = minOf(ECHO_MAX_LAG_SAMPLES_8K, bestCoarseLag + 4)
        for (fineLag in fineStart..fineEnd) {
            val corr = computeNormalizedCorrelation(
                micSamples8k = micSamples8k,
                intSamples8k = intSamples8k,
                micStart = micStart,
                lagSamples = fineLag,
                window = window,
                stride = 1
            )
            val absCorr = abs(corr)
            if (absCorr > bestFineAbsCorr) {
                bestFineAbsCorr = absCorr
                bestFineLag = fineLag
            }
        }

        if (bestFineAbsCorr >= ECHO_CORRELATION_THRESHOLD) {
            val delayMs = (bestFineLag * 1000) / SAMPLE_RATE_8K
            return EchoMatch(delayMs = delayMs, correlation = bestFineAbsCorr.toFloat().coerceIn(0f, 1f))
        }
        return null
    }

    private fun computeNormalizedCorrelation(
        micSamples8k: FloatArray,
        intSamples8k: FloatArray,
        micStart: Int,
        lagSamples: Int,
        window: Int,
        stride: Int
    ): Double {
        val intStart = micStart - lagSamples
        if (intStart < 0) return 0.0
        var n = 0
        var sumM = 0.0
        var sumI = 0.0
        var i = 0
        while (i < window) {
            sumM += micSamples8k[micStart + i]
            sumI += intSamples8k[intStart + i]
            n++
            i += stride
        }
        if (n <= 0) return 0.0
        val meanM = sumM / n
        val meanI = sumI / n

        var num = 0.0
        var denM = 0.0
        var denI = 0.0
        i = 0
        while (i < window) {
            val dm = micSamples8k[micStart + i] - meanM
            val di = intSamples8k[intStart + i] - meanI
            num += dm * di
            denM += dm * dm
            denI += di * di
            i += stride
        }
        val denom = sqrt(denM * denI)
        if (denom <= 1e-9) return 0.0
        return (num / denom).coerceIn(-1.0, 1.0)
    }

    /**
     * Logs an audio glitch/diagnostic event if [isEnabled] is true and identical [eventType]
     * has not been logged in the last [SAME_EVENT_THROTTLE_MS] (10s).
     */
    fun logEvent(
        eventType: String,
        details: String = "",
        nowMs: Long = wallTimeProvider()
    ): Boolean {
        if (!isEnabled) return false
        val safeType = eventType.trim().ifEmpty { "AUDIO_EVENT" }
        val snap = contextSnapshot
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(nowMs))
        val detailSegment = if (details.isNotBlank()) " | ${details.trim()}" else ""
        val rawLine = "$ts | $safeType$detailSegment | micSource=${snap.micSource} | echo=${snap.echoMode.label} | " +
            "aec=${snap.aecStatus.label} | ns=${snap.nsStatus.label} | " +
            "micVol=${snap.micVolumePercent}% | intVol=${snap.internalVolumePercent}% | " +
            "route=${snap.audioRoute} | dualMic=${snap.dualMicState}"
        val sanitizedLine = StreamDiagnosticLogger.sanitize(rawLine)
        val lineBytes = sanitizedLine.toByteArray(Charsets.UTF_8).size + 1

        synchronized(logLock) {
            val prevWall = lastLoggedWallByType[safeType]
            if (prevWall != null && nowMs >= prevWall && (nowMs - prevWall) < SAME_EVENT_THROTTLE_MS) {
                return false
            }
            lastLoggedWallByType[safeType] = nowMs
            eventCounts[safeType] = (eventCounts[safeType] ?: 0) + 1

            entries.addLast(
                LogEntry(
                    timestampMs = nowMs,
                    eventType = safeType,
                    formattedLine = sanitizedLine,
                    utf8Bytes = lineBytes
                )
            )
            currentLogBytes += lineBytes
            while (entries.isNotEmpty() && currentLogBytes > MAX_LOG_BYTES) {
                val removed = entries.removeFirst()
                currentLogBytes = (currentLogBytes - removed.utf8Bytes).coerceAtLeast(0)
            }
        }
        return true
    }

    fun getReportSummary(maxRecent: Int = 20): AudioEventsSummary {
        synchronized(logLock) {
            val recent = if (entries.size <= maxRecent) {
                entries.map { it.formattedLine }
            } else {
                entries.drop(entries.size - maxRecent).map { it.formattedLine }
            }
            return AudioEventsSummary(
                totalEvents = eventCounts.values.sum(),
                countsByType = LinkedHashMap(eventCounts),
                recentEvents = recent
            )
        }
    }

    fun hasEntries(): Boolean = synchronized(logLock) { entries.isNotEmpty() || eventCounts.isNotEmpty() }

    fun getCurrentLogBytes(): Int = synchronized(logLock) { currentLogBytes }

    fun clear() {
        synchronized(logLock) {
            entries.clear()
            eventCounts.clear()
            lastLoggedWallByType.clear()
            currentLogBytes = 0
        }
        resetSessionTransientCounters()
        lastPeriodicCheckWallMs = 0L
    }
}
