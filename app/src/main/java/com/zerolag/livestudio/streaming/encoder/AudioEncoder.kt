package com.zerolag.livestudio.streaming.encoder

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.zerolag.livestudio.data.models.AudioEffectAttachStatus
import com.zerolag.livestudio.data.models.AudioMixMode
import com.zerolag.livestudio.data.models.DspStrength
import com.zerolag.livestudio.data.models.EchoCancellationMode
import com.zerolag.livestudio.data.models.MicSourcePreference
import com.zerolag.livestudio.streaming.rtmp.RtmpClient
import com.zerolag.livestudio.util.AudioGlitchLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sqrt

class AudioEncoder(
    private val sampleRateHz: Int = 48000,
    private val channelCount: Int = 2,
    private val bitrateKbps: Int = 128,
    private val rtmpClient: RtmpClient,
    private var mediaProjection: MediaProjection? = null,
    private val elapsedRealtimeNanosProvider: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val nanoTimeProvider: () -> Long = { System.nanoTime() },
    private val micHandleFactory: ((audioSource: Int, sampleRateHz: Int, channelConfig: Int, bufferSizeInBytes: Int) -> MicCaptureHandle?)? = null,
    private val aecConnector: ((audioSessionId: Int) -> AudioEffectAttachOutcome)? = null,
    private val nsConnector: ((audioSessionId: Int) -> AudioEffectAttachOutcome)? = null
) {
    companion object {
        private const val TAG = "AudioEncoder"
        private const val MIME_TYPE = MediaFormat.MIMETYPE_AUDIO_AAC
        const val AAC_FRAME_SAMPLES = 1024
        const val CAPTURE_CHUNK_MS = 20
        private const val DRIFT_CORRECTION_THRESHOLD_MS = 100L
        private const val DRIFT_CHECK_INTERVAL_MS = 1000L
        private const val CODEC_INPUT_RETRY_WINDOW_MS = 50L
        private const val INTERNAL_RECREATE_COOLDOWN_MS = 1500L
        private const val INTERNAL_SILENCE_RMS_THRESHOLD = 0.0005f
        private const val INTERNAL_SILENCE_WARN_MS = 5000L
    }

    interface MicCaptureHandle {
        val state: Int
        val audioSessionId: Int
        val audioSource: Int
        fun startRecording()
        fun read(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int
        fun readBlocking(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int =
            read(audioData, offsetInBytes, sizeInBytes)
        fun getTimestamp(outTimestamp: AudioTimestamp, timebase: Int): Int
        fun stop()
        fun release()
    }

    private class AndroidMicCaptureHandle(
        private val record: AudioRecord,
        override val audioSource: Int
    ) : MicCaptureHandle {
        override val state: Int get() = record.state
        override val audioSessionId: Int get() = record.audioSessionId
        override fun startRecording() = record.startRecording()
        override fun read(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int =
            record.read(audioData, offsetInBytes, sizeInBytes)
        override fun readBlocking(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                record.read(audioData, offsetInBytes, sizeInBytes, AudioRecord.READ_BLOCKING)
            } else {
                record.read(audioData, offsetInBytes, sizeInBytes)
            }
        }
        override fun getTimestamp(outTimestamp: AudioTimestamp, timebase: Int): Int =
            record.getTimestamp(outTimestamp, timebase)
        override fun stop() = record.stop()
        override fun release() = record.release()
    }

    interface AudioEffectHandle {
        fun setEnabled(enabled: Boolean): Int
        fun release()
    }

    data class AudioEffectAttachOutcome(
        val handle: AudioEffectHandle?,
        val status: AudioEffectAttachStatus
    )

    internal interface AudioCodecBridge {
        fun dequeueInputBuffer(timeoutUs: Long): Int
        fun getInputBuffer(index: Int): ByteBuffer?
        fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int)
        fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int
        fun getOutputBuffer(index: Int): ByteBuffer?
        fun releaseOutputBuffer(index: Int, render: Boolean)
    }

    private class MediaCodecAudioBridge(private val codec: MediaCodec) : AudioCodecBridge {
        override fun dequeueInputBuffer(timeoutUs: Long): Int = codec.dequeueInputBuffer(timeoutUs)
        override fun getInputBuffer(index: Int): ByteBuffer? = codec.getInputBuffer(index)
        override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
            codec.queueInputBuffer(index, offset, size, presentationTimeUs, flags)
        }
        override fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int =
            codec.dequeueOutputBuffer(info, timeoutUs)
        override fun getOutputBuffer(index: Int): ByteBuffer? = codec.getOutputBuffer(index)
        override fun releaseOutputBuffer(index: Int, render: Boolean) =
            codec.releaseOutputBuffer(index, render)
    }

    private var micHandle: MicCaptureHandle? = null
    private var attachedAecHandle: AudioEffectHandle? = null
    private var attachedNsHandle: AudioEffectHandle? = null
    private var internalAudioRecord: AudioRecord? = null
    private var mediaCodec: MediaCodec? = null
    private var mediaCodecBridge: AudioCodecBridge? = null

    @Volatile
    private var isRecording = false
    private var micThread: Thread? = null
    private var internalThread: Thread? = null
    private var encodeThread: Thread? = null

    private val micAudioLock = Any()
    private val micRecreateLock = Any()
    private val internalAudioLock = Any()
    private val echoDucker = EchoDucker()
    private val micDspChain = MicDspChain(sampleRateHz)

    private val internalChannelCount: Int = channelCount.coerceIn(1, 2)
    private val framesPer20Ms: Int = ((sampleRateHz.coerceAtLeast(8000) * CAPTURE_CHUNK_MS) / 1000).coerceAtLeast(160)
    private val micRing = AudioRingBuffer(sampleRateHz = sampleRateHz, channels = 1)
    private val internalRing = AudioRingBuffer(sampleRateHz = sampleRateHz, channels = internalChannelCount)

    // Preallocated encode-thread scratch buffers (zero allocations per 1024-frame mix block)
    private val scratchMicMono = ShortArray(AAC_FRAME_SAMPLES)
    private val scratchIntInterleaved = ShortArray(AAC_FRAME_SAMPLES * internalChannelCount)
    private val scratchMicDspFloat = FloatArray(AAC_FRAME_SAMPLES)
    private val scratchMixedShort = ShortArray(AAC_FRAME_SAMPLES * internalChannelCount)
    private val scratchMixedBytes = ByteArray(AAC_FRAME_SAMPLES * internalChannelCount * 2)
    private val scratchSilenceBytes = ByteArray(AAC_FRAME_SAMPLES * internalChannelCount * 2)
    private val scratchBufferInfo = MediaCodec.BufferInfo()

    @Volatile
    private var echoCancellationMode: EchoCancellationMode = EchoCancellationMode.AUTO
    @Volatile
    private var externalAudioOutputConnected: Boolean = false
    @Volatile
    private var micSourcePreference: MicSourcePreference = MicSourcePreference.AUTO

    private val _aecStatus = MutableStateFlow(AudioEffectAttachStatus.NOT_AVAILABLE)
    val aecStatus: StateFlow<AudioEffectAttachStatus> = _aecStatus.asStateFlow()

    private val _nsStatus = MutableStateFlow(AudioEffectAttachStatus.NOT_AVAILABLE)
    val nsStatus: StateFlow<AudioEffectAttachStatus> = _nsStatus.asStateFlow()

    @Volatile
    private var currentMicAudioSource: Int = MediaRecorder.AudioSource.MIC
    @Volatile
    private var createdWithDualMicActive: Boolean = false
    private var micChannelConfig: Int = AudioFormat.CHANNEL_IN_MONO
    private var micMinBufferSize: Int = 2048

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    @Volatile
    var onFastMicLevelSample: ((Float) -> Unit)? = null

    private val _internalLevel = MutableStateFlow(0f)
    val internalLevel: StateFlow<Float> = _internalLevel.asStateFlow()

    private val _finalMixLevel = MutableStateFlow(0f)
    val finalMixLevel: StateFlow<Float> = _finalMixLevel.asStateFlow()

    private val _internalUnexpectedSilence = MutableStateFlow(false)
    val internalUnexpectedSilence: StateFlow<Boolean> = _internalUnexpectedSilence.asStateFlow()

    private val _micVolume = MutableStateFlow(1.0f)
    val micVolume: StateFlow<Float> = _micVolume.asStateFlow()

    private val _isMicMuted = MutableStateFlow(false)
    val isMicMuted: StateFlow<Boolean> = _isMicMuted.asStateFlow()

    private val _internalVolume = MutableStateFlow(0.9f)
    val internalVolume: StateFlow<Float> = _internalVolume.asStateFlow()

    private val _isInternalMuted = MutableStateFlow(false)
    val isInternalMuted: StateFlow<Boolean> = _isInternalMuted.asStateFlow()

    private val _audioMixMode = MutableStateFlow(AudioMixMode.MIX)
    val audioMixMode: StateFlow<AudioMixMode> = _audioMixMode.asStateFlow()

    fun setMicVolume(vol: Float) { _micVolume.value = vol.coerceIn(0f, com.zerolag.livestudio.data.models.MicVolumeConstants.MAX_MIC_VOLUME) }
    fun setMicMuted(muted: Boolean) { _isMicMuted.value = muted }
    fun setInternalVolume(vol: Float) { _internalVolume.value = vol.coerceIn(0f, 1f) }
    fun setInternalMuted(muted: Boolean) { _isInternalMuted.value = muted }
    fun setAudioMixMode(mode: AudioMixMode) { _audioMixMode.value = mode }
    fun getAudioMixMode(): AudioMixMode = _audioMixMode.value

    fun setMicAgcEnabled(enabled: Boolean) { micDspChain.agc.enabled = enabled }
    fun setMicAgcStrength(strength: DspStrength) { micDspChain.agc.strength = strength }
    fun setMicGateEnabled(enabled: Boolean) { micDspChain.noiseGate.enabled = enabled }
    fun setMicGateStrength(strength: DspStrength) { micDspChain.noiseGate.strength = strength }

    fun setMicSourcePreference(pref: MicSourcePreference) {
        micSourcePreference = pref
    }

    fun getMicSourcePreference(): MicSourcePreference = micSourcePreference

    fun setExternalAudioOutputConnected(connected: Boolean) {
        externalAudioOutputConnected = connected
        val effective = getEffectiveEchoCancellationMode()
        if (!effective.usesEchoDucking) {
            echoDucker.reset()
        }
        AudioGlitchLogger.updateContext(echoMode = effective)
    }

    fun isExternalAudioOutputConnected(): Boolean = externalAudioOutputConnected

    fun getEffectiveEchoCancellationMode(): EchoCancellationMode =
        echoCancellationMode.resolveForExternalAudioRoute(externalAudioOutputConnected)

    fun setEchoCancellationMode(mode: EchoCancellationMode) {
        echoCancellationMode = mode
        val effective = getEffectiveEchoCancellationMode()
        if (!effective.usesEchoDucking) {
            echoDucker.reset()
        }
        AudioGlitchLogger.updateContext(echoMode = effective)
    }

    fun getEchoCancellationMode(): EchoCancellationMode = echoCancellationMode
    fun setMediaProjection(mp: MediaProjection?) { this.mediaProjection = mp }

    fun isInternalAudioCaptureActive(): Boolean = synchronized(internalAudioLock) {
        internalAudioRecord?.state == AudioRecord.STATE_INITIALIZED
    }

    fun getMicUnderrunCount(): Long = micRing.underrunCount
    fun getInternalUnderrunCount(): Long = internalRing.underrunCount
    fun getMicOverrunCount(): Long = micRing.overrunCount
    fun getInternalOverrunCount(): Long = internalRing.overrunCount
    fun getDroppedBlocksCount(): Long = droppedBlocksCount
    fun getAgcGainDb(): Float = micDspChain.agc.currentGainDb
    fun isNoiseGateOpen(): Boolean = micDspChain.noiseGate.isGateOpen
    fun getEstimatedBleedDelayMs(): Int = echoDucker.estimatedDelayMs
    fun getEncodedAudioFrames(): Long = encodedAudioFrames

    fun getOwnAudioSessionIds(): Set<Int> {
        val ids = mutableSetOf<Int>()
        synchronized(micAudioLock) {
            try {
                micHandle?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
                    ?.audioSessionId?.takeIf { it > 0 }?.let { ids.add(it) }
            } catch (_: Exception) {}
        }
        synchronized(internalAudioLock) {
            try {
                internalAudioRecord?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
                    ?.audioSessionId?.takeIf { it > 0 }?.let { ids.add(it) }
            } catch (_: Exception) {}
        }
        return ids
    }

    fun getMicAudioSessionId(): Int {
        return synchronized(micAudioLock) {
            try {
                micHandle?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
                    ?.audioSessionId ?: -1
            } catch (_: Exception) {
                -1
            }
        }
    }

    fun getMicAudioSource(): Int = currentMicAudioSource
    fun isMicCreatedWithDualMicActive(): Boolean = createdWithDualMicActive

    fun getInternalAudioSessionId(): Int {
        return synchronized(internalAudioLock) {
            try {
                internalAudioRecord?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
                    ?.audioSessionId ?: -1
            } catch (_: Exception) {
                -1
            }
        }
    }

    internal fun sanitizeMicAudioSource(audioSource: Int): Int {
        return when (audioSource) {
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            MediaRecorder.AudioSource.UNPROCESSED -> MediaRecorder.AudioSource.UNPROCESSED
            MediaRecorder.AudioSource.MIC -> MediaRecorder.AudioSource.MIC
            else -> MediaRecorder.AudioSource.MIC
        }
    }

    /**
     * Returns `[selectedSource, MIC].distinct()`, completely independent of [useDualMicSourceOrder].
     * Never uses VOICE_COMMUNICATION.
     */
    internal fun buildMicSourcePriorityOrder(
        useDualMicSourceOrder: Boolean,
        preferredMicSource: Int? = null
    ): List<Int> {
        @Suppress("UNUSED_VARIABLE")
        val unusedDualFlag = useDualMicSourceOrder
        val selected = preferredMicSource?.let { sanitizeMicAudioSource(it) }
            ?: if (micSourcePreference == MicSourcePreference.AUTO) {
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            } else {
                micSourcePreference.androidAudioSource()
            }
        return listOf(selected, MediaRecorder.AudioSource.MIC).distinct()
    }

    private fun releaseAttachedMicEffectsLocked() {
        attachedAecHandle?.let { handle ->
            try { handle.release() } catch (_: Throwable) {}
        }
        attachedAecHandle = null
        attachedNsHandle?.let { handle ->
            try { handle.release() } catch (_: Throwable) {}
        }
        attachedNsHandle = null
        val effectiveMode = getEffectiveEchoCancellationMode()
        if (!effectiveMode.usesAcousticEchoCanceler) {
            _aecStatus.value = AudioEffectAttachStatus.NOT_AVAILABLE
        }
        if (!effectiveMode.usesNoiseSuppressor) {
            _nsStatus.value = AudioEffectAttachStatus.NOT_AVAILABLE
        }
    }

    private fun attachDefaultAec(audioSessionId: Int): AudioEffectAttachOutcome {
        return try {
            if (!AcousticEchoCanceler.isAvailable()) {
                AudioEffectAttachOutcome(null, AudioEffectAttachStatus.NOT_AVAILABLE)
            } else {
                val aec = AcousticEchoCanceler.create(audioSessionId)
                if (aec == null) {
                    AudioEffectAttachOutcome(null, AudioEffectAttachStatus.FAILED)
                } else {
                    val rc = aec.setEnabled(true)
                    if (rc == AudioEffect.SUCCESS || aec.enabled) {
                        AudioEffectAttachOutcome(
                            handle = object : AudioEffectHandle {
                                override fun setEnabled(enabled: Boolean): Int = aec.setEnabled(enabled)
                                override fun release() = aec.release()
                            },
                            status = AudioEffectAttachStatus.ATTACHED
                        )
                    } else {
                        try { aec.release() } catch (_: Throwable) {}
                        AudioEffectAttachOutcome(null, AudioEffectAttachStatus.FAILED)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "AcousticEchoCanceler attach failed: ${t.message}")
            AudioEffectAttachOutcome(null, AudioEffectAttachStatus.FAILED)
        }
    }

    private fun attachDefaultNs(audioSessionId: Int): AudioEffectAttachOutcome {
        return try {
            if (!NoiseSuppressor.isAvailable()) {
                AudioEffectAttachOutcome(null, AudioEffectAttachStatus.NOT_AVAILABLE)
            } else {
                val ns = NoiseSuppressor.create(audioSessionId)
                if (ns == null) {
                    AudioEffectAttachOutcome(null, AudioEffectAttachStatus.FAILED)
                } else {
                    val rc = ns.setEnabled(true)
                    if (rc == AudioEffect.SUCCESS || ns.enabled) {
                        AudioEffectAttachOutcome(
                            handle = object : AudioEffectHandle {
                                override fun setEnabled(enabled: Boolean): Int = ns.setEnabled(enabled)
                                override fun release() = ns.release()
                            },
                            status = AudioEffectAttachStatus.ATTACHED
                        )
                    } else {
                        try { ns.release() } catch (_: Throwable) {}
                        AudioEffectAttachOutcome(null, AudioEffectAttachStatus.FAILED)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "NoiseSuppressor attach failed: ${t.message}")
            AudioEffectAttachOutcome(null, AudioEffectAttachStatus.FAILED)
        }
    }

    private fun attachAudioEffectsForMic(audioSessionId: Int) {
        releaseAttachedMicEffectsLocked()
        val mode = getEffectiveEchoCancellationMode()
        if (!mode.usesNoiseSuppressor && !mode.usesAcousticEchoCanceler) {
            _aecStatus.value = AudioEffectAttachStatus.NOT_AVAILABLE
            _nsStatus.value = AudioEffectAttachStatus.NOT_AVAILABLE
            AudioGlitchLogger.updateContext(
                echoMode = mode,
                aecStatus = AudioEffectAttachStatus.NOT_AVAILABLE,
                nsStatus = AudioEffectAttachStatus.NOT_AVAILABLE
            )
            return
        }

        val aecOutcome = if (mode.usesAcousticEchoCanceler) {
            try {
                aecConnector?.invoke(audioSessionId) ?: attachDefaultAec(audioSessionId)
            } catch (t: Throwable) {
                Log.w(TAG, "Custom AEC connector failed: ${t.message}")
                AudioEffectAttachOutcome(null, AudioEffectAttachStatus.FAILED)
            }
        } else {
            AudioEffectAttachOutcome(null, AudioEffectAttachStatus.NOT_AVAILABLE)
        }
        attachedAecHandle = aecOutcome.handle
        _aecStatus.value = aecOutcome.status

        val nsOutcome = if (mode.usesNoiseSuppressor) {
            try {
                nsConnector?.invoke(audioSessionId) ?: attachDefaultNs(audioSessionId)
            } catch (t: Throwable) {
                Log.w(TAG, "Custom NS connector failed: ${t.message}")
                AudioEffectAttachOutcome(null, AudioEffectAttachStatus.FAILED)
            }
        } else {
            AudioEffectAttachOutcome(null, AudioEffectAttachStatus.NOT_AVAILABLE)
        }
        attachedNsHandle = nsOutcome.handle
        _nsStatus.value = nsOutcome.status

        AudioGlitchLogger.updateContext(
            echoMode = mode,
            aecStatus = aecOutcome.status,
            nsStatus = nsOutcome.status
        )
        Log.i(
            TAG,
            "Echo cancellation effects for session=$audioSessionId (mode=${mode.label}): " +
                "AEC=${aecOutcome.status.label}, NS=${nsOutcome.status.label}"
        )
    }

    @SuppressLint("MissingPermission")
    private fun createAndStartMicHandle(audioSource: Int, dualMicActive: Boolean = false): MicCaptureHandle? {
        val safeSource = sanitizeMicAudioSource(audioSource)
        return try {
            val bufferBytes = maxOf(micMinBufferSize * 2, framesPer20Ms * 2 * 4)
            val handle = micHandleFactory?.invoke(safeSource, sampleRateHz, micChannelConfig, bufferBytes)
                ?: AndroidMicCaptureHandle(
                    AudioRecord(
                        safeSource,
                        sampleRateHz,
                        micChannelConfig,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferBytes
                    ),
                    safeSource
                )
            if (handle.state == AudioRecord.STATE_INITIALIZED) {
                attachAudioEffectsForMic(handle.audioSessionId)
                handle.startRecording()
                currentMicAudioSource = safeSource
                createdWithDualMicActive = dualMicActive
                totalMicFramesRead = 0L
                lastMicReadElapsedMs = 0L
                Log.i(TAG, "Mic AudioRecord started (source=$safeSource, mono=$micChannelConfig, dualMicActive=$dualMicActive, sessionId=${handle.audioSessionId})")
                handle
            } else {
                try { handle.release() } catch (_: Exception) {}
                Log.w(TAG, "Mic AudioRecord state not initialized (source=$safeSource). Silence fallback active.")
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Mic AudioRecord initialization skipped (source=$safeSource): ${e.message}")
            null
        }
    }

    fun recreateMicWithPriorityOrder(
        sources: List<Int>,
        dualMicActive: Boolean = false
    ): Int? {
        if (!isRecording) return null
        val orderedSources = sources.map { sanitizeMicAudioSource(it) }.distinct()
            .ifEmpty { listOf(MediaRecorder.AudioSource.MIC) }
        return synchronized(micRecreateLock) {
            if (!isRecording) return@synchronized null
            val prev = synchronized(micAudioLock) {
                releaseAttachedMicEffectsLocked()
                micHandle.also { micHandle = null }
            }
            if (prev != null) {
                try { prev.stop() } catch (_: Exception) {}
                try { prev.release() } catch (_: Exception) {}
            }
            for (src in orderedSources) {
                if (!isRecording) return@synchronized null
                val newHandle = createAndStartMicHandle(src, dualMicActive = dualMicActive)
                if (newHandle != null) {
                    val installed = synchronized(micAudioLock) {
                        if (!isRecording) {
                            releaseAttachedMicEffectsLocked()
                            false
                        } else {
                            micHandle = newHandle
                            true
                        }
                    }
                    if (!installed) {
                        try { newHandle.stop() } catch (_: Exception) {}
                        try { newHandle.release() } catch (_: Exception) {}
                        return@synchronized null
                    }
                    return@synchronized src
                }
                Log.w(TAG, "Mic recreate fallback: AudioSource=$src unavailable, trying next.")
            }
            null
        }
    }

    fun recreateMicAudioRecord(
        audioSource: Int = MediaRecorder.AudioSource.MIC,
        dualMicActive: Boolean = false
    ): Boolean {
        return recreateMicWithPriorityOrder(listOf(audioSource), dualMicActive = dualMicActive) != null
    }

    @SuppressLint("MissingPermission")
    fun refreshInternalAudioCapture(newMediaProjection: MediaProjection?) {
        this.mediaProjection = newMediaProjection
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        synchronized(internalAudioLock) {
            val prev = internalAudioRecord
            internalAudioRecord = null
            if (prev != null) {
                try { prev.stop() } catch (_: Exception) {}
                try { prev.release() } catch (_: Exception) {}
            }
            lastIntReadElapsedMs = 0L
            if (!isRecording || newMediaProjection == null) return
            if (prev != null) {
                AudioGlitchLogger.reportInternalCaptureRestart()
            }
            val channelConfig = if (internalChannelCount == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
            val minBufferSize = Math.max(2048, AudioRecord.getMinBufferSize(sampleRateHz, channelConfig, AudioFormat.ENCODING_PCM_16BIT))
            val intBufferBytes = maxOf(minBufferSize * 2, framesPer20Ms * internalChannelCount * 2 * 4)
            try {
                val captureConfig = AudioPlaybackCaptureConfiguration.Builder(newMediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .build()

                val internalRec = AudioRecord.Builder()
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRateHz)
                            .setChannelMask(channelConfig)
                            .build()
                    )
                    .setAudioPlaybackCaptureConfig(captureConfig)
                    .setBufferSizeInBytes(intBufferBytes)
                    .build()

                if (internalRec.state == AudioRecord.STATE_INITIALIZED) {
                    internalAudioRecord = internalRec
                    internalRec.startRecording()
                    Log.i(TAG, "Internal AudioRecord refreshed on new MediaProjection.")
                } else {
                    internalRec.release()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Internal AudioRecord refresh failed: ${e.message}")
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start(
        useDualMicSourceOrder: Boolean = false,
        preferredMicSource: Int? = null
    ): Boolean {
        Log.i(TAG, "Starting AudioEncoder: $sampleRateHz Hz, $channelCount ch (mic=MONO -> stereo, internal=${internalChannelCount}ch), ${bitrateKbps}Kbps (dualMic=$useDualMicSourceOrder)")
        micChannelConfig = AudioFormat.CHANNEL_IN_MONO
        val rawMicMinBuf = AudioRecord.getMinBufferSize(sampleRateHz, micChannelConfig, AudioFormat.ENCODING_PCM_16BIT)
        val minMicBuf = Math.max(2048, rawMicMinBuf)
        micMinBufferSize = minMicBuf

        val intChannelConfig = if (internalChannelCount == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
        val rawIntMinBuf = AudioRecord.getMinBufferSize(sampleRateHz, intChannelConfig, AudioFormat.ENCODING_PCM_16BIT)
        val minIntBuf = Math.max(2048, rawIntMinBuf)

        micRing.clear()
        micRing.resetCounters()
        internalRing.clear()
        internalRing.resetCounters()
        micDspChain.configure(sampleRateHz)
        echoDucker.reset()
        encodedAudioFrames = 0L
        lastEncodedPtsUs = -1L
        droppedBlocksCount = 0L
        unexpectedInternalSilenceMs = 0L
        _internalUnexpectedSilence.value = false

        try {
            val maxInputBytes = maxOf(minIntBuf * 2, AAC_FRAME_SAMPLES * internalChannelCount * 2 * 2)
            val format = MediaFormat.createAudioFormat(MIME_TYPE, sampleRateHz, channelCount).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateKbps * 1000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInputBytes)
            }

            val codec = MediaCodec.createEncoderByType(MIME_TYPE).apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            mediaCodec = codec
            mediaCodecBridge = MediaCodecAudioBridge(codec)

            rtmpClient.sendAacHeader(sampleRateHz, channelCount)
        } catch (e: Exception) {
            Log.e(TAG, "MediaCodec audio encoder setup exception: ${e.message}")
            return false
        }

        val sourceOrder = buildMicSourcePriorityOrder(useDualMicSourceOrder, preferredMicSource)
        synchronized(micRecreateLock) {
            for (src in sourceOrder) {
                val handle = createAndStartMicHandle(src, dualMicActive = useDualMicSourceOrder)
                if (handle != null) {
                    synchronized(micAudioLock) { micHandle = handle }
                    break
                }
                Log.w(TAG, "AudioSource=$src initialization failed; trying next fallback.")
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mediaProjection != null) {
            try {
                val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection!!)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .build()

                val intBufferBytes = maxOf(minIntBuf * 2, framesPer20Ms * internalChannelCount * 2 * 4)
                val internalRec = AudioRecord.Builder()
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRateHz)
                            .setChannelMask(intChannelConfig)
                            .build()
                    )
                    .setAudioPlaybackCaptureConfig(captureConfig)
                    .setBufferSizeInBytes(intBufferBytes)
                    .build()

                if (internalRec.state == AudioRecord.STATE_INITIALIZED) {
                    internalAudioRecord = internalRec
                    internalRec.startRecording()
                    Log.i(TAG, "Internal AudioRecord initialized successfully (${internalChannelCount}ch).")
                } else {
                    internalRec.release()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Internal AudioRecord creation exception: ${e.message}")
            }
        }

        isRecording = true
        startAudioThreads(minMicBuf, minIntBuf)
        return true
    }

    @Volatile private var isPublishActive = false
    @Volatile private var streamStartTimeNanos = 0L
    @Volatile private var forceSnapToWallOnNextRead = false
    private var totalSamplesRecorded = 0L
    private var totalMicFramesRead = 0L
    private var totalIntFramesRead = 0L
    private var lastAudioPtsMs = -1L
    private var lastDriftCheckWallMs = 0L
    private var lastMicReadElapsedMs = 0L
    private var lastIntReadElapsedMs = 0L

    @Volatile private var encodedAudioFrames = 0L
    @Volatile private var lastEncodedPtsUs = -1L
    @Volatile private var droppedBlocksCount = 0L
    @Volatile private var lastInternalRecreateAttemptMs = 0L
    private var unexpectedInternalSilenceMs = 0L

    fun snapToWallClockOnNextRead() {
        forceSnapToWallOnNextRead = true
    }

    fun getLastAudioPtsMs(): Long = lastAudioPtsMs
    fun getSampleRateHz(): Int = sampleRateHz
    fun getChannelCount(): Int = channelCount
    fun getBitrateKbps(): Int = bitrateKbps

    fun setStreamStartTime(startTimeNanos: Long, initialOffsetMs: Long = 0L) {
        val safeOffsetMs = initialOffsetMs.coerceAtLeast(0L)
        val initialFrames = (safeOffsetMs * sampleRateHz) / 1000L
        this.streamStartTimeNanos = startTimeNanos
        this.totalSamplesRecorded = initialFrames
        this.encodedAudioFrames = initialFrames
        this.lastEncodedPtsUs = if (safeOffsetMs > 0L) safeOffsetMs * 1000L else -1L
        this.lastAudioPtsMs = if (safeOffsetMs > 0L) safeOffsetMs else -1L
        this.lastDriftCheckWallMs = safeOffsetMs
        this.forceSnapToWallOnNextRead = false
        this.unexpectedInternalSilenceMs = 0L
        this._internalUnexpectedSilence.value = false
        this.isPublishActive = true
        Log.i(TAG, "AudioEncoder shared stream start clock set (startNs=$startTimeNanos, initialOffsetMs=$safeOffsetMs).")
    }

    fun stopPublishing() {
        this.isPublishActive = false
        this.unexpectedInternalSilenceMs = 0L
        this._internalUnexpectedSilence.value = false
    }

    /**
     * Computes monotonic audio PTS (ms) from sample counting relative to [streamStartTimeNanos],
     * correcting drift only when > 100 ms (never per-chunk AudioTimestamp snapping or backward jumps).
     * Signature kept compatible with existing clock/pacing unit tests.
     */
    internal fun computeNextAudioPtsMs(
        samplesInRead: Int,
        hasTimestamp: Boolean,
        tsFramePosition: Long,
        tsNanoTime: Long,
        bufferEndFrame: Long,
        nowElapsedNs: Long = elapsedRealtimeNanosProvider(),
        nowMonoNs: Long = nanoTimeProvider()
    ): Long {
        @Suppress("UNUSED_VARIABLE")
        val ignoreTs = hasTimestamp || tsFramePosition != 0L || tsNanoTime != 0L || bufferEndFrame != 0L || nowMonoNs != 0L

        val startNs = if (streamStartTimeNanos > 0L) {
            streamStartTimeNanos
        } else {
            nowElapsedNs.also { streamStartTimeNanos = it }
        }

        val wallElapsedMs = ((nowElapsedNs - startNs) / 1_000_000L).coerceAtLeast(0L)
        var candidatePtsMs = (totalSamplesRecorded * 1000L) / sampleRateHz.coerceAtLeast(1)
        totalSamplesRecorded += samplesInRead

        var snappedToWall = false
        if (forceSnapToWallOnNextRead) {
            forceSnapToWallOnNextRead = false
            val driftMs = abs(candidatePtsMs - wallElapsedMs)
            if (driftMs > DRIFT_CORRECTION_THRESHOLD_MS) {
                Log.w(TAG, "Periodic A/V sync check: audio drift ${driftMs}ms > ${DRIFT_CORRECTION_THRESHOLD_MS}ms; adjusting sample clock to ${wallElapsedMs}ms.")
                candidatePtsMs = wallElapsedMs
                snappedToWall = true
            }
        } else if (wallElapsedMs - lastDriftCheckWallMs >= DRIFT_CHECK_INTERVAL_MS) {
            lastDriftCheckWallMs = wallElapsedMs
            val driftMs = abs(candidatePtsMs - wallElapsedMs)
            if (driftMs > DRIFT_CORRECTION_THRESHOLD_MS) {
                Log.w(TAG, "Audio sample-counter drift ${driftMs}ms > ${DRIFT_CORRECTION_THRESHOLD_MS}ms (counterPts=${candidatePtsMs}ms, wall=${wallElapsedMs}ms); adjusting.")
                candidatePtsMs = wallElapsedMs
                snappedToWall = true
            }
        }

        if (lastAudioPtsMs >= 0L && candidatePtsMs <= lastAudioPtsMs) {
            candidatePtsMs = lastAudioPtsMs + 1L
        }
        if (snappedToWall) {
            totalSamplesRecorded = ((candidatePtsMs * sampleRateHz) / 1000L) + samplesInRead
        }
        lastAudioPtsMs = candidatePtsMs
        return candidatePtsMs
    }

    internal fun pushMicFrames(monoSamples: ShortArray, frameCount: Int) {
        micRing.writeFrames(monoSamples, frameCount)
    }

    internal fun pushInternalFrames(interleavedSamples: ShortArray, frameCount: Int) {
        internalRing.writeFrames(interleavedSamples, frameCount)
    }

    private fun startAudioThreads(@Suppress("UNUSED_PARAMETER") minMicBuf: Int, @Suppress("UNUSED_PARAMETER") minIntBuf: Int) {
        totalMicFramesRead = 0L
        totalIntFramesRead = 0L

        // Exact 20ms read chunk size (960 frames at 48000 Hz) for clean HAL cadence & ring sync
        val micChunkBytes = framesPer20Ms * 2
        val intBytesPerFrame = internalChannelCount * 2
        val intChunkBytes = framesPer20Ms * intBytesPerFrame

        micThread = Thread {
            val micReadBytes = ByteArray(micChunkBytes)
            val micReadShorts = ShortArray(micChunkBytes / 2)
            while (isRecording) {
                try {
                    val rec = synchronized(micAudioLock) { micHandle }
                    if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                        Thread.sleep(15)
                        continue
                    }
                    val bytesRead = try {
                        rec.readBlocking(micReadBytes, 0, micReadBytes.size)
                    } catch (_: Exception) {
                        -1
                    }
                    if (bytesRead > 0) {
                        val frames = bytesRead / 2
                        for (i in 0 until frames) {
                            val b0 = micReadBytes[i * 2].toInt() and 0xFF
                            val b1 = micReadBytes[i * 2 + 1].toInt()
                            micReadShorts[i] = ((b1 shl 8) or b0).toShort()
                        }
                        micRing.writeFrames(micReadShorts, frames)
                        totalMicFramesRead += frames
                        val nowMs = elapsedRealtimeNanosProvider() / 1_000_000L
                        val expectedMs = (frames * 1000L) / sampleRateHz.coerceAtLeast(1)
                        if (lastMicReadElapsedMs > 0L) {
                            val deltaMs = nowMs - lastMicReadElapsedMs
                            if (deltaMs - expectedMs > AudioGlitchLogger.AUDIO_GAP_THRESHOLD_MS) {
                                AudioGlitchLogger.reportTimestampGapFromEncoder(deltaMs - expectedMs, isMic = true)
                            }
                        }
                        lastMicReadElapsedMs = nowMs
                    } else {
                        if (bytesRead < 0) {
                            AudioGlitchLogger.reportReadErrorFromEncoder(bytesRead)
                        }
                        Thread.sleep(10)
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (e: Exception) {
                    Log.w(TAG, "AudioMicCaptureThread exception: ${e.message}")
                    try { Thread.sleep(10) } catch (_: InterruptedException) { break }
                }
            }
        }.apply {
            name = "AudioMicCaptureThread"
            priority = Thread.MAX_PRIORITY
            start()
        }

        internalThread = Thread {
            val intReadBytes = ByteArray(intChunkBytes)
            val intReadShorts = ShortArray(intChunkBytes / 2)
            while (isRecording) {
                try {
                    val mp = mediaProjection
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || mp == null) {
                        Thread.sleep(50)
                        continue
                    }
                    val rec = synchronized(internalAudioLock) { internalAudioRecord }
                    if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                        attemptInternalAutoRecreateIfNeeded(mp)
                        Thread.sleep(30)
                        continue
                    }
                    val bytesRead = try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            rec.read(intReadBytes, 0, intReadBytes.size, AudioRecord.READ_BLOCKING)
                        } else {
                            rec.read(intReadBytes, 0, intReadBytes.size)
                        }
                    } catch (_: Exception) {
                        AudioRecord.ERROR_INVALID_OPERATION
                    }
                    if (bytesRead > 0) {
                        val samples = bytesRead / 2
                        val frames = samples / internalChannelCount
                        for (i in 0 until samples) {
                            val b0 = intReadBytes[i * 2].toInt() and 0xFF
                            val b1 = intReadBytes[i * 2 + 1].toInt()
                            intReadShorts[i] = ((b1 shl 8) or b0).toShort()
                        }
                        internalRing.writeFrames(intReadShorts, frames)
                        totalIntFramesRead += frames
                        val nowMs = elapsedRealtimeNanosProvider() / 1_000_000L
                        val expectedMs = (frames * 1000L) / sampleRateHz.coerceAtLeast(1)
                        if (lastIntReadElapsedMs > 0L) {
                            val deltaMs = nowMs - lastIntReadElapsedMs
                            if (deltaMs - expectedMs > AudioGlitchLogger.AUDIO_GAP_THRESHOLD_MS) {
                                AudioGlitchLogger.reportTimestampGapFromEncoder(deltaMs - expectedMs, isMic = false)
                            }
                        }
                        lastIntReadElapsedMs = nowMs
                    } else {
                        if (bytesRead < 0) {
                            AudioGlitchLogger.reportReadErrorFromEncoder(bytesRead)
                            attemptInternalAutoRecreateIfNeeded(mp)
                        }
                        Thread.sleep(10)
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (e: Exception) {
                    Log.w(TAG, "AudioInternalCaptureThread exception: ${e.message}")
                    try { Thread.sleep(15) } catch (_: InterruptedException) { break }
                }
            }
        }.apply {
            name = "AudioInternalCaptureThread"
            priority = Thread.MAX_PRIORITY
            start()
        }

        encodeThread = Thread {
            val blockDurationNs = (AAC_FRAME_SAMPLES * 1_000_000_000L) / sampleRateHz.coerceAtLeast(8000)
            // Pre-roll up to 45 ms so 2 x 20ms (960-frame) capture chunks land before first 1024-frame pull
            val prerollDeadlineNs = elapsedRealtimeNanosProvider() + 45_000_000L
            while (isRecording && elapsedRealtimeNanosProvider() < prerollDeadlineNs) {
                val micReady = synchronized(micAudioLock) { micHandle?.state != AudioRecord.STATE_INITIALIZED } ||
                    micRing.availableFrames() >= AAC_FRAME_SAMPLES
                val intReady = synchronized(internalAudioLock) { internalAudioRecord?.state != AudioRecord.STATE_INITIALIZED } ||
                    internalRing.availableFrames() >= AAC_FRAME_SAMPLES
                if (micReady && intReady) break
                try { Thread.sleep(4) } catch (_: InterruptedException) { break }
            }

            var nextTickNs = elapsedRealtimeNanosProvider()
            while (isRecording) {
                try {
                    nextTickNs += blockDurationNs
                    val nowBefore = elapsedRealtimeNanosProvider()
                    if (nowBefore > nextTickNs + 120_000_000L) {
                        // Thread woke up far behind; re-anchor local sleep schedule (publish drift >100ms handled inside processMixBlock1024)
                        nextTickNs = nowBefore + blockDurationNs
                    }
                    // Wait until active rings have >= 1024 frames OR target cadence deadline + 8ms HAL jitter grace
                    while (isRecording) {
                        val micActive = synchronized(micAudioLock) { micHandle?.state == AudioRecord.STATE_INITIALIZED } &&
                            !_isMicMuted.value && _audioMixMode.value != AudioMixMode.GAME_ONLY
                        val intActive = synchronized(internalAudioLock) { internalAudioRecord?.state == AudioRecord.STATE_INITIALIZED } &&
                            !_isInternalMuted.value && _audioMixMode.value != AudioMixMode.MIC_ONLY
                        val micReady = !micActive || micRing.availableFrames() >= AAC_FRAME_SAMPLES
                        val intReady = !intActive || internalRing.availableFrames() >= AAC_FRAME_SAMPLES
                        val now = elapsedRealtimeNanosProvider()
                        if ((micReady && intReady && now >= nextTickNs - 2_000_000L) ||
                            now >= nextTickNs + 8_000_000L
                        ) {
                            break
                        }
                        val remainMs = ((nextTickNs - now) / 1_000_000L).coerceIn(1L, 5L)
                        Thread.sleep(remainMs)
                    }
                    if (!isRecording) break
                    processMixBlock1024(
                        codec = mediaCodecBridge,
                        publish = isPublishActive,
                        nowElapsedNs = elapsedRealtimeNanosProvider()
                    )
                } catch (_: InterruptedException) {
                    break
                } catch (e: Exception) {
                    Log.w(TAG, "AudioEncoderThread exception: ${e.message}")
                }
            }
        }.apply {
            name = "AudioEncoderThread"
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun attemptInternalAutoRecreateIfNeeded(mp: MediaProjection) {
        val nowMs = elapsedRealtimeNanosProvider() / 1_000_000L
        if (nowMs - lastInternalRecreateAttemptMs < INTERNAL_RECREATE_COOLDOWN_MS) return
        lastInternalRecreateAttemptMs = nowMs
        Log.w(TAG, "Internal AudioRecord invalid or read error; recreating internal playback capture.")
        refreshInternalAudioCapture(mp)
    }

    /**
     * Pulls one fixed [AAC_FRAME_SAMPLES] (1024-frame) block from both rings, keeps internal/browser
     * playback audio (game + StreamElements/Streamlabs WebView alerts) completely bypassed from mic
     * AEC/NS/HPF/Gate/AGC/EchoDucker, applies mono mic DSP + echo ducking strictly to the mic
     * channel, scales internal playback solely by [userIntVol], sums both into the final stereo
     * PCM buffer, and runs a single gentle -1 dBFS master soft-limiter on the combined output.
     *
     * Exposed as `internal` for deterministic JVM/Robolectric testing.
     */
    internal fun processMixBlock1024(
        codec: AudioCodecBridge? = mediaCodecBridge,
        publish: Boolean = isPublishActive,
        nowElapsedNs: Long = elapsedRealtimeNanosProvider(),
        micStreamActiveOverride: Boolean? = null,
        internalStreamActiveOverride: Boolean? = null
    ): Int {
        val mixMode = _audioMixMode.value
        val hasMic = micStreamActiveOverride ?: synchronized(micAudioLock) {
            micHandle?.state == AudioRecord.STATE_INITIALIZED
        }
        val hasInt = internalStreamActiveOverride ?: synchronized(internalAudioLock) {
            internalAudioRecord?.state == AudioRecord.STATE_INITIALIZED
        }

        val micEnabled = hasMic && !_isMicMuted.value && mixMode != AudioMixMode.GAME_ONLY
        val intEnabled = hasInt && !_isInternalMuted.value && mixMode != AudioMixMode.MIC_ONLY

        micRing.readFrames(scratchMicMono, AAC_FRAME_SAMPLES, countUnderrun = micEnabled)
        internalRing.readFrames(scratchIntInterleaved, AAC_FRAME_SAMPLES, countUnderrun = intEnabled)

        val userMicVol = if (micEnabled) _micVolume.value else 0f
        val userIntVol = if (intEnabled) _internalVolume.value else 0f

        // Compute raw RMS of mono mic & internal audio
        var rawMicSq = 0.0
        for (i in 0 until AAC_FRAME_SAMPLES) {
            val s = scratchMicMono[i].toDouble()
            rawMicSq += s * s
        }
        val rawMicRmsNorm = (sqrt(rawMicSq / AAC_FRAME_SAMPLES) / 32768.0).toFloat()

        var rawIntSq = 0.0
        val totalIntSamples = AAC_FRAME_SAMPLES * internalChannelCount
        for (i in 0 until totalIntSamples) {
            val s = scratchIntInterleaved[i].toDouble()
            rawIntSq += s * s
        }
        val rawIntRmsNorm = if (totalIntSamples > 0) {
            (sqrt(rawIntSq / totalIntSamples) / 32768.0).toFloat()
        } else 0f

        // Strong mode: 16 kHz cross-correlation echo ducker using internal capture as reference
        val strongDuckActive = getEffectiveEchoCancellationMode().usesEchoDucking &&
            intEnabled && micEnabled && userMicVol > 0f && hasInt
        val duckGain = echoDucker.updateWithAudioFrames(
            micMonoPcm16 = scratchMicMono,
            internalStereoPcm16 = scratchIntInterleaved,
            frameCount = AAC_FRAME_SAMPLES,
            internalChannels = internalChannelCount,
            sampleRateHz = sampleRateHz,
            enabled = strongDuckActive
        )

        val highBoostOverdrive = micEnabled && userMicVol > com.zerolag.livestudio.data.models.MicVolumeConstants.MIC_HIGH_BOOST_THRESHOLD
        val effectiveMicGain = if (micEnabled) {
            AudioSoftLimiter.computeEffectiveMicGain(userMicVol) * duckGain
        } else {
            0f
        }

        // Mono mic DSP chain strictly on mic PCM channel (HPF -> Gate -> AGC -> UserGain)
        if (effectiveMicGain > 0f) {
            micDspChain.processMonoBlock(
                rawMonoPcm16 = scratchMicMono,
                frameCount = AAC_FRAME_SAMPLES,
                userMicGain = effectiveMicGain,
                outMonoFloatPcm16 = scratchMicDspFloat
            )
        } else {
            scratchMicDspFloat.fill(0f)
        }

        // Separate pre-mix path: internal/browser alert audio is scaled only by userIntVol,
        // summed with processed mic audio, and limited once at the master bus (-1 dBFS ceiling)
        // for 0%..250% mic gain. Above 250%, bypass soft-limiting and hard-clamp at PCM16 bounds
        // so high-boost overdrive pushes true loudness on stream.
        var micProcessedSq = 0.0
        var intProcessedSq = 0.0
        var mixedSq = 0.0

        for (frame in 0 until AAC_FRAME_SAMPLES) {
            val micFloat = scratchMicDspFloat[frame]
            micProcessedSq += micFloat.toDouble() * micFloat.toDouble()

            if (internalChannelCount == 2) {
                val baseIdx = frame * 2
                val intL = scratchIntInterleaved[baseIdx] * userIntVol
                val intR = scratchIntInterleaved[baseIdx + 1] * userIntVol
                intProcessedSq += intL.toDouble() * intL.toDouble() + intR.toDouble() * intR.toDouble()

                val rawMixedL = intL + micFloat
                val rawMixedR = intR + micFloat
                val mixedL = if (highBoostOverdrive) {
                    AudioSoftLimiter.hardClampPcm16(rawMixedL)
                } else {
                    AudioSoftLimiter.applyMasterSoftLimiterPcm16(rawMixedL)
                        .toInt().coerceIn(-32768, 32767)
                }
                val mixedR = if (highBoostOverdrive) {
                    AudioSoftLimiter.hardClampPcm16(rawMixedR)
                } else {
                    AudioSoftLimiter.applyMasterSoftLimiterPcm16(rawMixedR)
                        .toInt().coerceIn(-32768, 32767)
                }
                mixedSq += mixedL.toDouble() * mixedL.toDouble() + mixedR.toDouble() * mixedR.toDouble()

                scratchMixedShort[baseIdx] = mixedL.toShort()
                scratchMixedShort[baseIdx + 1] = mixedR.toShort()
            } else {
                val intMono = scratchIntInterleaved[frame] * userIntVol
                intProcessedSq += intMono.toDouble() * intMono.toDouble()
                val rawMixed = intMono + micFloat
                val mixed = if (highBoostOverdrive) {
                    AudioSoftLimiter.hardClampPcm16(rawMixed)
                } else {
                    AudioSoftLimiter.applyMasterSoftLimiterPcm16(rawMixed)
                        .toInt().coerceIn(-32768, 32767)
                }
                mixedSq += mixed.toDouble() * mixed.toDouble()
                scratchMixedShort[frame] = mixed.toShort()
            }
        }

        val totalMixedSamples = AAC_FRAME_SAMPLES * internalChannelCount
        for (i in 0 until totalMixedSamples) {
            val s = scratchMixedShort[i].toInt()
            scratchMixedBytes[i * 2] = (s and 0xFF).toByte()
            scratchMixedBytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }

        val micRms = (sqrt(micProcessedSq / AAC_FRAME_SAMPLES) / 32768.0).toFloat().coerceIn(0f, 1f)
        _micLevel.value = micRms
        onFastMicLevelSample?.invoke(micRms)
        _internalLevel.value = if (totalMixedSamples > 0) {
            (sqrt(intProcessedSq / totalMixedSamples) / 32768.0).toFloat().coerceIn(0f, 1f)
        } else 0f
        _finalMixLevel.value = if (totalMixedSamples > 0) {
            (sqrt(mixedSq / totalMixedSamples) / 32768.0).toFloat().coerceIn(0f, 1f)
        } else 0f

        val blockDurationMs = (AAC_FRAME_SAMPLES * 1000L) / sampleRateHz.coerceAtLeast(8000)
        if (publish && intEnabled && rawIntRmsNorm < INTERNAL_SILENCE_RMS_THRESHOLD) {
            unexpectedInternalSilenceMs += blockDurationMs
            if (unexpectedInternalSilenceMs >= INTERNAL_SILENCE_WARN_MS) {
                _internalUnexpectedSilence.value = true
            }
        } else {
            unexpectedInternalSilenceMs = 0L
            _internalUnexpectedSilence.value = false
        }

        AudioGlitchLogger.recordAudioChunkFromEncoderShort(
            micMonoPcm16 = scratchMicMono,
            intStereoPcm16 = scratchIntInterleaved,
            mixedStereoPcm16 = scratchMixedShort,
            frameCount = AAC_FRAME_SAMPLES,
            internalChannels = internalChannelCount,
            sampleRateHz = sampleRateHz,
            isLiveUnpaused = publish,
            isMicMuted = !micEnabled,
            isInternalMuted = !intEnabled,
            hasInternalCapture = hasInt,
            rawMicRmsNormalized = rawMicRmsNorm,
            rawIntRmsNormalized = rawIntRmsNorm
        )
        AudioGlitchLogger.updateContext(
            micUnderruns = micRing.underrunCount,
            internalUnderruns = internalRing.underrunCount,
            micOverruns = micRing.overrunCount,
            internalOverruns = internalRing.overrunCount,
            droppedBlocks = droppedBlocksCount,
            agcGainDb = micDspChain.agc.currentGainDb,
            gateOpen = micDspChain.noiseGate.isGateOpen,
            estimatedBleedDelayMs = echoDucker.estimatedDelayMs
        )

        if (publish && codec != null) {
            val validBytes = totalMixedSamples * 2

            // Strict sample-counted PTS; only correct drift > 100 ms via silence insert/drop (never jump PTS backwards)
            val startNs = if (streamStartTimeNanos > 0L) {
                streamStartTimeNanos
            } else {
                nowElapsedNs.also { streamStartTimeNanos = it }
            }
            val wallElapsedUs = ((nowElapsedNs - startNs) / 1000L).coerceAtLeast(0L)
            val expectedFramesAtWall = (wallElapsedUs * sampleRateHz) / 1_000_000L
            val driftFrames = expectedFramesAtWall - encodedAudioFrames
            val driftMs = (driftFrames * 1000L) / sampleRateHz.coerceAtLeast(1)

            if (driftMs > DRIFT_CORRECTION_THRESHOLD_MS) {
                val maxCatchupBlocks = 8
                var insertedBlocks = 0
                while (expectedFramesAtWall - encodedAudioFrames >= AAC_FRAME_SAMPLES && insertedBlocks < maxCatchupBlocks) {
                    val silPtsUs = computeNextStrictSamplePtsUs()
                    queuePcmBlockToCodec(codec, scratchSilenceBytes, validBytes, silPtsUs)
                    encodedAudioFrames += AAC_FRAME_SAMPLES
                    insertedBlocks++
                }
            } else if (driftMs < -DRIFT_CORRECTION_THRESHOLD_MS) {
                // Clock is > 100 ms ahead of wall clock: drop this block so wall catches up cleanly without backward PTS
                return 0
            }

            val ptsUs = computeNextStrictSamplePtsUs()
            queuePcmBlockToCodec(codec, scratchMixedBytes, validBytes, ptsUs)
            encodedAudioFrames += AAC_FRAME_SAMPLES
            return validBytes
        }

        return totalMixedSamples * 2
    }

    private fun computeNextStrictSamplePtsUs(): Long {
        val rawPtsUs = (encodedAudioFrames * 1_000_000L) / sampleRateHz.coerceAtLeast(1)
        val safePtsUs = if (lastEncodedPtsUs >= 0L && rawPtsUs <= lastEncodedPtsUs) {
            lastEncodedPtsUs + 1L
        } else {
            rawPtsUs
        }
        lastEncodedPtsUs = safePtsUs
        lastAudioPtsMs = safePtsUs / 1000L
        return safePtsUs
    }

    internal fun queuePcmBlockToCodec(
        codec: AudioCodecBridge,
        pcmBytes: ByteArray,
        validBytes: Int,
        presentationTimeUs: Long
    ): Boolean {
        val deadlineNs = elapsedRealtimeNanosProvider() + CODEC_INPUT_RETRY_WINDOW_MS * 1_000_000L
        var attempts = 0
        var inputIndex = -1

        while (true) {
            inputIndex = try {
                codec.dequeueInputBuffer(5_000)
            } catch (e: Exception) {
                Log.w(TAG, "dequeueInputBuffer failed: ${e.message}")
                -1
            }
            if (inputIndex >= 0) break

            // Always drain encoded output buffers when input queue is temporarily full
            drainCodecOutput(codec, scratchBufferInfo)
            attempts++
            if (elapsedRealtimeNanosProvider() >= deadlineNs || attempts >= 12) {
                break
            }
            try {
                Thread.sleep(4)
            } catch (_: InterruptedException) {
                break
            }
        }

        if (inputIndex >= 0) {
            val inputBuffer = codec.getInputBuffer(inputIndex)
            if (inputBuffer != null) {
                inputBuffer.clear()
                inputBuffer.put(pcmBytes, 0, validBytes)
                codec.queueInputBuffer(inputIndex, 0, validBytes, presentationTimeUs, 0)
                drainCodecOutput(codec, scratchBufferInfo)
                return true
            }
        }

        droppedBlocksCount++
        AudioGlitchLogger.reportDroppedAudioBlock()
        AudioGlitchLogger.updateContext(droppedBlocks = droppedBlocksCount)
        Log.w(TAG, "Dropped 1024-frame AAC audio block after input buffer timeout (totalDropped=$droppedBlocksCount).")
        return false
    }

    private fun drainCodecOutput(codec: AudioCodecBridge, bufferInfo: MediaCodec.BufferInfo) {
        var outputIndex = try {
            codec.dequeueOutputBuffer(bufferInfo, 0)
        } catch (_: Exception) {
            -1
        }
        while (outputIndex >= 0) {
            val outputBuffer = codec.getOutputBuffer(outputIndex)
            if (outputBuffer != null && bufferInfo.size > 0) {
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    outputBuffer.position(bufferInfo.offset)
                    outputBuffer.limit(bufferInfo.offset + bufferInfo.size)

                    val aacData = ByteArray(bufferInfo.size)
                    outputBuffer.get(aacData)

                    val presentationTimeMs = bufferInfo.presentationTimeUs / 1000L
                    rtmpClient.sendAudioData(aacData, presentationTimeMs)
                }
            }
            codec.releaseOutputBuffer(outputIndex, false)
            outputIndex = try {
                codec.dequeueOutputBuffer(bufferInfo, 0)
            } catch (_: Exception) {
                -1
            }
        }
    }

    fun stop() {
        isRecording = false
        isPublishActive = false
        try { micThread?.interrupt() } catch (_: Exception) {}
        try { internalThread?.interrupt() } catch (_: Exception) {}
        try { encodeThread?.interrupt() } catch (_: Exception) {}

        listOf(micThread, internalThread, encodeThread).forEach { thread ->
            try {
                thread?.join(1000)
            } catch (e: Exception) {
                Log.w(TAG, "AudioEncoder join error: ${e.message}")
            }
        }
        micThread = null
        internalThread = null
        encodeThread = null

        synchronized(micAudioLock) {
            releaseAttachedMicEffectsLocked()
            try {
                micHandle?.stop()
                micHandle?.release()
            } catch (e: Exception) {
                Log.w(TAG, "Mic AudioRecord stop error: ${e.message}")
            }
            micHandle = null
        }
        echoDucker.reset()
        micDspChain.reset()
        synchronized(internalAudioLock) {
            try {
                internalAudioRecord?.stop()
                internalAudioRecord?.release()
            } catch (e: Exception) {
                Log.w(TAG, "Internal AudioRecord stop error: ${e.message}")
            }
            internalAudioRecord = null
        }
        mediaCodecBridge = null
        try {
            mediaCodec?.stop()
            mediaCodec?.release()
        } catch (e: Exception) {
            Log.w(TAG, "MediaCodec stop error: ${e.message}")
        }
        mediaCodec = null
        _micLevel.value = 0f
        onFastMicLevelSample?.invoke(0f)
        onFastMicLevelSample = null
        _internalLevel.value = 0f
        _finalMixLevel.value = 0f
        _internalUnexpectedSilence.value = false
    }
}
