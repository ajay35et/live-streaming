package com.zerolag.livestudio.streaming.encoder

import android.annotation.SuppressLint
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.zerolag.livestudio.data.models.AudioEffectAttachStatus
import com.zerolag.livestudio.data.models.EchoCancellationMode
import com.zerolag.livestudio.streaming.rtmp.RtmpClient
import com.zerolag.livestudio.util.AudioGlitchLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.sqrt

class AudioEncoder(
    private val sampleRateHz: Int = 44100,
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
        private const val DRIFT_SNAP_THRESHOLD_MS = 40L
        private const val DRIFT_CHECK_INTERVAL_MS = 1000L
        private const val TIMESTAMP_SANITY_WINDOW_MS = 500L
    }

    interface MicCaptureHandle {
        val state: Int
        val audioSessionId: Int
        val audioSource: Int
        fun startRecording()
        fun read(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int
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

    private var micHandle: MicCaptureHandle? = null
    private var attachedAecHandle: AudioEffectHandle? = null
    private var attachedNsHandle: AudioEffectHandle? = null
    private var internalAudioRecord: AudioRecord? = null
    private var mediaCodec: MediaCodec? = null
    @Volatile
    private var isRecording = false
    private var micThread: Thread? = null
    private var internalThread: Thread? = null
    private var encodeThread: Thread? = null

    private val micAudioLock = Any()
    private val micRecreateLock = Any()
    private val internalAudioLock = Any()
    private val echoDucker = EchoDucker()

    @Volatile
    private var echoCancellationMode: EchoCancellationMode = EchoCancellationMode.OFF

    private val _aecStatus = MutableStateFlow(AudioEffectAttachStatus.NOT_AVAILABLE)
    val aecStatus: StateFlow<AudioEffectAttachStatus> = _aecStatus.asStateFlow()

    private val _nsStatus = MutableStateFlow(AudioEffectAttachStatus.NOT_AVAILABLE)
    val nsStatus: StateFlow<AudioEffectAttachStatus> = _nsStatus.asStateFlow()

    @Volatile
    private var currentMicAudioSource: Int = MediaRecorder.AudioSource.MIC
    @Volatile
    private var createdWithDualMicActive: Boolean = false
    private var micChannelConfig: Int = AudioFormat.CHANNEL_IN_STEREO
    private var micMinBufferSize: Int = 2048

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    private val _internalLevel = MutableStateFlow(0f)
    val internalLevel: StateFlow<Float> = _internalLevel.asStateFlow()

    private val _micVolume = MutableStateFlow(1.0f)
    val micVolume: StateFlow<Float> = _micVolume.asStateFlow()

    private val _isMicMuted = MutableStateFlow(false)
    val isMicMuted: StateFlow<Boolean> = _isMicMuted.asStateFlow()

    private val _internalVolume = MutableStateFlow(0.8f)
    val internalVolume: StateFlow<Float> = _internalVolume.asStateFlow()

    private val _isInternalMuted = MutableStateFlow(false)
    val isInternalMuted: StateFlow<Boolean> = _isInternalMuted.asStateFlow()

    fun setMicVolume(vol: Float) { _micVolume.value = vol.coerceIn(0f, 3f) }
    fun setMicMuted(muted: Boolean) { _isMicMuted.value = muted }
    fun setInternalVolume(vol: Float) { _internalVolume.value = vol.coerceIn(0f, 1f) }
    fun setInternalMuted(muted: Boolean) { _isInternalMuted.value = muted }
    fun setEchoCancellationMode(mode: EchoCancellationMode) {
        echoCancellationMode = mode
        if (!mode.usesEchoDucking) {
            echoDucker.reset()
        }
        AudioGlitchLogger.updateContext(echoMode = mode)
    }
    fun getEchoCancellationMode(): EchoCancellationMode = echoCancellationMode
    fun setMediaProjection(mp: MediaProjection?) { this.mediaProjection = mp }
    fun isInternalAudioCaptureActive(): Boolean = synchronized(internalAudioLock) {
        internalAudioRecord?.state == AudioRecord.STATE_INITIALIZED
    }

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

    internal fun buildMicSourcePriorityOrder(
        useDualMicSourceOrder: Boolean,
        preferredMicSource: Int? = null
    ): List<Int> {
        val baseOrder = if (useDualMicSourceOrder) {
            listOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.UNPROCESSED,
                MediaRecorder.AudioSource.MIC
            )
        } else {
            listOf(
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            )
        }
        val preferredSafe = preferredMicSource?.let { raw ->
            when (raw) {
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.UNPROCESSED,
                MediaRecorder.AudioSource.MIC -> raw
                else -> null
            }
        }
        return if (preferredSafe != null) {
            (listOf(preferredSafe) + baseOrder).distinct()
        } else {
            baseOrder
        }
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
        if (!echoCancellationMode.usesAndroidEffects) {
            _aecStatus.value = AudioEffectAttachStatus.NOT_AVAILABLE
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
        val mode = echoCancellationMode
        if (!mode.usesAndroidEffects) {
            _aecStatus.value = AudioEffectAttachStatus.NOT_AVAILABLE
            _nsStatus.value = AudioEffectAttachStatus.NOT_AVAILABLE
            AudioGlitchLogger.updateContext(
                echoMode = mode,
                aecStatus = AudioEffectAttachStatus.NOT_AVAILABLE,
                nsStatus = AudioEffectAttachStatus.NOT_AVAILABLE
            )
            return
        }

        val aecOutcome = try {
            aecConnector?.invoke(audioSessionId) ?: attachDefaultAec(audioSessionId)
        } catch (t: Throwable) {
            Log.w(TAG, "Custom AEC connector failed: ${t.message}")
            AudioEffectAttachOutcome(null, AudioEffectAttachStatus.FAILED)
        }
        attachedAecHandle = aecOutcome.handle
        _aecStatus.value = aecOutcome.status

        val nsOutcome = try {
            nsConnector?.invoke(audioSessionId) ?: attachDefaultNs(audioSessionId)
        } catch (t: Throwable) {
            Log.w(TAG, "Custom NS connector failed: ${t.message}")
            AudioEffectAttachOutcome(null, AudioEffectAttachStatus.FAILED)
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
            val bufferBytes = micMinBufferSize * 2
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
                Log.i(TAG, "Mic AudioRecord started (source=$safeSource, dualMicActive=$dualMicActive, sessionId=${handle.audioSessionId})")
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
            val channelConfig = if (channelCount == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
            val minBufferSize = Math.max(2048, AudioRecord.getMinBufferSize(sampleRateHz, channelConfig, AudioFormat.ENCODING_PCM_16BIT))
            try {
                val captureConfig = AudioPlaybackCaptureConfiguration.Builder(newMediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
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
                    .setBufferSizeInBytes(minBufferSize * 2)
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
        Log.i(TAG, "Starting AudioEncoder: $sampleRateHz Hz, $channelCount channels, ${bitrateKbps}Kbps (dualMic=$useDualMicSourceOrder)")
        val channelConfig = if (channelCount == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
        val minBufferSize = Math.max(2048, AudioRecord.getMinBufferSize(sampleRateHz, channelConfig, AudioFormat.ENCODING_PCM_16BIT))
        micChannelConfig = channelConfig
        micMinBufferSize = minBufferSize

        try {
            val format = MediaFormat.createAudioFormat(MIME_TYPE, sampleRateHz, channelCount).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateKbps * 1000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, minBufferSize * 2)
            }

            mediaCodec = MediaCodec.createEncoderByType(MIME_TYPE).apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }

            rtmpClient.sendAacHeader(sampleRateHz, channelCount)
        } catch (e: Exception) {
            Log.e(TAG, "MediaCodec audio encoder setup exception: ${e.message}")
            return false
        }

        // Initialize Microphone AudioRecord; Dual Mic active uses VOICE_RECOGNITION -> UNPROCESSED -> MIC (never VOICE_COMMUNICATION)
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

        // Initialize Internal Audio Capture (API 29+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mediaProjection != null) {
            try {
                val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection!!)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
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
                    .setBufferSizeInBytes(minBufferSize * 2)
                    .build()

                if (internalRec.state == AudioRecord.STATE_INITIALIZED) {
                    internalAudioRecord = internalRec
                    internalRec.startRecording()
                    Log.i(TAG, "Internal AudioRecord initialized successfully.")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Internal AudioRecord creation exception: ${e.message}")
            }
        }

        isRecording = true
        startAudioProcessingLoop(minBufferSize)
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

    fun snapToWallClockOnNextRead() {
        forceSnapToWallOnNextRead = true
    }

    fun getLastAudioPtsMs(): Long = lastAudioPtsMs
    fun getSampleRateHz(): Int = sampleRateHz
    fun getChannelCount(): Int = channelCount
    fun getBitrateKbps(): Int = bitrateKbps

    fun setStreamStartTime(startTimeNanos: Long, initialOffsetMs: Long = 0L) {
        val safeOffsetMs = initialOffsetMs.coerceAtLeast(0L)
        this.streamStartTimeNanos = startTimeNanos
        this.totalSamplesRecorded = (safeOffsetMs * sampleRateHz) / 1000L
        this.lastAudioPtsMs = if (safeOffsetMs > 0L) safeOffsetMs else -1L
        this.lastDriftCheckWallMs = safeOffsetMs
        this.forceSnapToWallOnNextRead = false
        this.isPublishActive = true
        Log.i(TAG, "AudioEncoder shared stream start clock set (startNs=$startTimeNanos, initialOffsetMs=$safeOffsetMs).")
    }

    fun stopPublishing() {
        this.isPublishActive = false
    }

    /**
     * Computes monotonic audio PTS (ms) relative to [streamStartTimeNanos] on the shared
     * elapsedRealtimeNanos monotonic clock. Uses [AudioTimestamp] (TIMEBASE_MONOTONIC) when
     * available and plausible, otherwise falls back to sample counting with 1-second wall-clock
     * drift verification and >40ms snapping.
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
        val startNs = if (streamStartTimeNanos > 0L) {
            streamStartTimeNanos
        } else {
            nowElapsedNs.also { streamStartTimeNanos = it }
        }

        val wallElapsedMs = ((nowElapsedNs - startNs) / 1_000_000L).coerceAtLeast(0L)
        val sampleCounterPtsMs = (totalSamplesRecorded * 1000L) / sampleRateHz
        totalSamplesRecorded += samplesInRead

        var candidatePtsMs = sampleCounterPtsMs
        var usedTimestamp = false

        if (hasTimestamp && tsNanoTime > 0L) {
            val bufferStartFrame = (bufferEndFrame - samplesInRead).coerceAtLeast(0L)
            val frameOffset = bufferStartFrame - tsFramePosition
            val adjustedMonoNs = if (bufferEndFrame > 0L && abs(frameOffset) <= sampleRateHz) {
                tsNanoTime + (frameOffset * 1_000_000_000L) / sampleRateHz
            } else {
                tsNanoTime
            }
            val bootMinusMonoNs = nowElapsedNs - nowMonoNs
            val captureElapsedNs = adjustedMonoNs + bootMinusMonoNs
            val tsPtsMs = (captureElapsedNs - startNs) / 1_000_000L

            if (abs(tsPtsMs - wallElapsedMs) <= TIMESTAMP_SANITY_WINDOW_MS && tsPtsMs >= -DRIFT_SNAP_THRESHOLD_MS) {
                candidatePtsMs = tsPtsMs.coerceAtLeast(0L)
                usedTimestamp = true
            }
        }

        var snappedToWall = false
        if (forceSnapToWallOnNextRead) {
            forceSnapToWallOnNextRead = false
            val driftMs = abs(candidatePtsMs - wallElapsedMs)
            if (driftMs > DRIFT_SNAP_THRESHOLD_MS) {
                Log.w(TAG, "30s periodic A/V sync check: audio drift ${driftMs}ms > ${DRIFT_SNAP_THRESHOLD_MS}ms; snapping to wall-clock (${wallElapsedMs}ms).")
                candidatePtsMs = wallElapsedMs
                snappedToWall = true
            }
        } else if (usedTimestamp) {
            val driftMs = abs(candidatePtsMs - wallElapsedMs)
            if (driftMs > DRIFT_SNAP_THRESHOLD_MS) {
                Log.w(TAG, "Audio timestamp drift ${driftMs}ms > ${DRIFT_SNAP_THRESHOLD_MS}ms (tsPts=${candidatePtsMs}ms, wall=${wallElapsedMs}ms); snapping to wall-clock.")
                candidatePtsMs = wallElapsedMs
                snappedToWall = true
            }
        } else {
            if (wallElapsedMs - lastDriftCheckWallMs >= DRIFT_CHECK_INTERVAL_MS) {
                lastDriftCheckWallMs = wallElapsedMs
                val driftMs = abs(candidatePtsMs - wallElapsedMs)
                if (driftMs > DRIFT_SNAP_THRESHOLD_MS) {
                    Log.w(TAG, "Audio sample-counter drift ${driftMs}ms > ${DRIFT_SNAP_THRESHOLD_MS}ms (counterPts=${candidatePtsMs}ms, wall=${wallElapsedMs}ms); snapping to wall-clock.")
                    candidatePtsMs = wallElapsedMs
                    snappedToWall = true
                }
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

    private fun startAudioProcessingLoop(bufferSize: Int) {
        val micBuffer = ByteArray(bufferSize)
        val intBuffer = ByteArray(bufferSize)
        val mixedBuffer = ByteArray(bufferSize)
        val bufferInfo = MediaCodec.BufferInfo()
        val audioTimestamp = AudioTimestamp()
        val bytesPerFrame = 2 * channelCount
        val silenceChunkBytes = (((sampleRateHz * 20) / 1000) * bytesPerFrame).coerceIn(bytesPerFrame, bufferSize)

        totalMicFramesRead = 0L
        totalIntFramesRead = 0L

        micThread = Thread {
            while (isRecording) {
                try {
                    readMixAndEncodeIteration(
                        micBuffer = micBuffer,
                        intBuffer = intBuffer,
                        mixedBuffer = mixedBuffer,
                        bufferInfo = bufferInfo,
                        audioTimestamp = audioTimestamp,
                        bufferSize = bufferSize,
                        bytesPerFrame = bytesPerFrame,
                        silenceChunkBytes = silenceChunkBytes
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "AudioEncoder recording loop exception: ${e.message}")
                }
            }
        }.apply {
            name = "AudioEncoderThread"
            start()
        }
    }

    internal fun readMixAndEncodeIteration(
        micBuffer: ByteArray,
        intBuffer: ByteArray,
        mixedBuffer: ByteArray,
        bufferInfo: MediaCodec.BufferInfo,
        audioTimestamp: AudioTimestamp,
        bufferSize: Int,
        bytesPerFrame: Int,
        silenceChunkBytes: Int
    ): Int {
        val micRec = synchronized(micAudioLock) { micHandle }
        val intRec = synchronized(internalAudioLock) { internalAudioRecord }
        val hasMic = micRec != null && micRec.state == AudioRecord.STATE_INITIALIZED
        val hasInt = intRec != null && intRec.state == AudioRecord.STATE_INITIALIZED

        var micRead = 0
        var intRead = 0
        var hasTs = false
        var tsFramePos = 0L
        var tsNano = 0L
        var activeBufferEndFrames = 0L

        if (hasMic) {
            val rawMicRead = try {
                micRec!!.read(micBuffer, 0, bufferSize)
            } catch (_: Exception) {
                -1
            }
            if (rawMicRead > 0) {
                micRead = rawMicRead
                totalMicFramesRead += micRead / bytesPerFrame
                activeBufferEndFrames = totalMicFramesRead
                val nowElapsedMs = elapsedRealtimeNanosProvider() / 1_000_000L
                val expectedMs = ((micRead / bytesPerFrame) * 1000L) / sampleRateHz.coerceAtLeast(1)
                if (lastMicReadElapsedMs > 0L) {
                    val deltaMs = nowElapsedMs - lastMicReadElapsedMs
                    if (deltaMs - expectedMs > AudioGlitchLogger.AUDIO_GAP_THRESHOLD_MS) {
                        AudioGlitchLogger.reportTimestampGapFromEncoder(deltaMs - expectedMs, isMic = true)
                    }
                }
                lastMicReadElapsedMs = nowElapsedMs
                hasTs = try {
                    micRec!!.getTimestamp(audioTimestamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
                } catch (_: Exception) {
                    false
                }
                if (hasTs) {
                    tsFramePos = audioTimestamp.framePosition
                    tsNano = audioTimestamp.nanoTime
                }
            } else {
                if (rawMicRead < 0) {
                    AudioGlitchLogger.reportReadErrorFromEncoder(rawMicRead)
                }
                micRead = 0
            }
        }

        if (hasInt) {
            val intTargetBytes = if (hasMic && micRead > 0) {
                micRead.coerceIn(silenceChunkBytes, bufferSize)
            } else {
                silenceChunkBytes
            }
            val rawIntRead = try {
                intRec!!.read(intBuffer, 0, intTargetBytes, AudioRecord.READ_NON_BLOCKING)
            } catch (_: Exception) {
                -1
            }
            if (rawIntRead < 0) {
                AudioGlitchLogger.reportReadErrorFromEncoder(rawIntRead)
            }
            intRead = rawIntRead.coerceAtLeast(0)
            if (intRead > 0) {
                totalIntFramesRead += intRead / bytesPerFrame
                val nowElapsedMs = elapsedRealtimeNanosProvider() / 1_000_000L
                val expectedMs = ((intRead / bytesPerFrame) * 1000L) / sampleRateHz.coerceAtLeast(1)
                if (lastIntReadElapsedMs > 0L) {
                    val deltaMs = nowElapsedMs - lastIntReadElapsedMs
                    if (deltaMs - expectedMs > AudioGlitchLogger.AUDIO_GAP_THRESHOLD_MS) {
                        AudioGlitchLogger.reportTimestampGapFromEncoder(deltaMs - expectedMs, isMic = false)
                    }
                }
                lastIntReadElapsedMs = nowElapsedMs
                if (!hasTs) {
                    activeBufferEndFrames = totalIntFramesRead
                    hasTs = try {
                        intRec!!.getTimestamp(audioTimestamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
                    } catch (_: Exception) {
                        false
                    }
                    if (hasTs) {
                        tsFramePos = audioTimestamp.framePosition
                        tsNano = audioTimestamp.nanoTime
                    }
                }
            }
        }

        val rawMicBytes = micRead
        val rawIntBytes = intRead

        if (!hasMic || micRead <= 0) {
            if (hasInt && intRead > 0) {
                java.util.Arrays.fill(micBuffer, 0, intRead, 0.toByte())
                micRead = intRead
            } else {
                java.util.Arrays.fill(micBuffer, 0, silenceChunkBytes, 0.toByte())
                Thread.sleep(20)
                micRead = silenceChunkBytes
            }
        }

        val validBytes = Math.max(micRead, intRead)
        if (validBytes > 0) {
            var micSum = 0.0
            var rawMicSqSum = 0.0
            var intSum = 0.0
            val samplesCount = validBytes / 2
            val chunkDurationMs = if (sampleRateHz > 0) {
                ((validBytes / bytesPerFrame.coerceAtLeast(2)) * 1000f) / sampleRateHz
            } else {
                20f
            }

            val currentMicVol = if (_isMicMuted.value) 0f else _micVolume.value
            val currentIntVol = if (_isInternalMuted.value) 0f else _internalVolume.value

            var rawMicRmsNorm = 0f
            var rawIntRmsNorm = 0f
            val strongDuckingActive = echoCancellationMode.usesEchoDucking &&
                hasInt && rawIntBytes > 0 && !_isMicMuted.value && currentMicVol > 0f
            if (strongDuckingActive) {
                var preMicSq = 0.0
                var preIntSq = 0.0
                for (i in 0 until validBytes step 2) {
                    if (i + 1 < validBytes) {
                        if (i + 1 < rawMicBytes) {
                            var sM = (micBuffer[i].toInt() and 0xFF) or (micBuffer[i + 1].toInt() shl 8)
                            if (sM > 32767) sM -= 65536
                            preMicSq += sM.toDouble() * sM
                        }
                        if (i + 1 < rawIntBytes) {
                            var sI = (intBuffer[i].toInt() and 0xFF) or (intBuffer[i + 1].toInt() shl 8)
                            if (sI > 32767) sI -= 65536
                            preIntSq += sI.toDouble() * sI
                        }
                    }
                }
                if (samplesCount > 0) {
                    rawMicRmsNorm = (sqrt(preMicSq / samplesCount) / 32768.0).toFloat()
                    rawIntRmsNorm = (sqrt(preIntSq / samplesCount) / 32768.0).toFloat()
                }
            }

            val duckGain = echoDucker.updateForChunk(
                micRmsNormalized = rawMicRmsNorm,
                internalRmsNormalized = rawIntRmsNorm,
                chunkDurationMs = chunkDurationMs,
                enabled = strongDuckingActive
            )
            val effectiveMicVol = currentMicVol * duckGain

            for (i in 0 until validBytes step 2) {
                if (i + 1 < validBytes) {
                    var sMic = 0
                    if (i + 1 < rawMicBytes) {
                        sMic = (micBuffer[i].toInt() and 0xFF) or (micBuffer[i + 1].toInt() shl 8)
                        if (sMic > 32767) sMic -= 65536
                    }
                    rawMicSqSum += sMic.toDouble() * sMic

                    var sInt = 0
                    if (i + 1 < rawIntBytes) {
                        sInt = (intBuffer[i].toInt() and 0xFF) or (intBuffer[i + 1].toInt() shl 8)
                        if (sInt > 32767) sInt -= 65536
                    }

                    val processedMic = AudioSoftLimiter.applyGainWithSoftLimiter(sMic, effectiveMicVol)
                    val processedInt = sInt * currentIntVol

                    micSum += processedMic * processedMic
                    intSum += processedInt * processedInt

                    val mixedSample = (processedMic + processedInt).toInt().coerceIn(-32768, 32767)
                    mixedBuffer[i] = (mixedSample and 0xFF).toByte()
                    mixedBuffer[i + 1] = ((mixedSample shr 8) and 0xFF).toByte()
                }
            }

            val computedRawMicRms = if (samplesCount > 0) (sqrt(rawMicSqSum / samplesCount) / 32768.0).toFloat() else 0f
            _micLevel.value = if (samplesCount > 0) (sqrt(micSum / samplesCount) / 32768.0).toFloat().coerceIn(0f, 1f) else 0f
            _internalLevel.value = if (samplesCount > 0) (sqrt(intSum / samplesCount) / 32768.0).toFloat().coerceIn(0f, 1f) else 0f

            AudioGlitchLogger.recordAudioChunkFromEncoder(
                micBuffer = micBuffer,
                micValidBytes = rawMicBytes,
                intBuffer = intBuffer,
                intValidBytes = rawIntBytes,
                mixedBuffer = mixedBuffer,
                mixedValidBytes = validBytes,
                sampleRateHz = sampleRateHz,
                channelCount = channelCount,
                isLiveUnpaused = isPublishActive,
                isMicMuted = _isMicMuted.value,
                isInternalMuted = _isInternalMuted.value,
                rawMicRmsNormalized = computedRawMicRms
            )

            if (isPublishActive) {
                val samplesInRead = validBytes / bytesPerFrame
                val ptsMs = computeNextAudioPtsMs(
                    samplesInRead = samplesInRead,
                    hasTimestamp = hasTs,
                    tsFramePosition = tsFramePos,
                    tsNanoTime = tsNano,
                    bufferEndFrame = activeBufferEndFrames
                )

                val codec = mediaCodec
                if (codec != null) {
                    val inputIndex = codec.dequeueInputBuffer(10000)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                        if (inputBuffer != null) {
                            inputBuffer.clear()
                            inputBuffer.put(mixedBuffer, 0, validBytes)
                            val presentationTimeUs = ptsMs * 1000L
                            codec.queueInputBuffer(inputIndex, 0, validBytes, presentationTimeUs, 0)
                        }
                    }

                    var outputIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
                    while (outputIndex >= 0) {
                        val outputBuffer = codec.getOutputBuffer(outputIndex)
                        if (outputBuffer != null && bufferInfo.size > 0) {
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                outputBuffer.position(bufferInfo.offset)
                                outputBuffer.limit(bufferInfo.offset + bufferInfo.size)

                                val aacData = ByteArray(bufferInfo.size)
                                outputBuffer.get(aacData)

                                val presentationTimeMs = bufferInfo.presentationTimeUs / 1000
                                rtmpClient.sendAudioData(aacData, presentationTimeMs)
                            }
                        }
                        codec.releaseOutputBuffer(outputIndex, false)
                        outputIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
                    }
                }
            }
        }
        return validBytes
    }

    fun stop() {
        isRecording = false
        try {
            micThread?.join(1000)
        } catch (e: Exception) {
            Log.w(TAG, "AudioEncoder join error: ${e.message}")
        }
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
        synchronized(internalAudioLock) {
            try {
                internalAudioRecord?.stop()
                internalAudioRecord?.release()
            } catch (e: Exception) {
                Log.w(TAG, "Internal AudioRecord stop error: ${e.message}")
            }
            internalAudioRecord = null
        }
        try {
            mediaCodec?.stop()
            mediaCodec?.release()
        } catch (e: Exception) {
            Log.w(TAG, "MediaCodec stop error: ${e.message}")
        }
        mediaCodec = null
    }
}
