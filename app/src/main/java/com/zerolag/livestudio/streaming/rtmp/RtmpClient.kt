package com.zerolag.livestudio.streaming.rtmp

import android.net.Network
import android.os.SystemClock
import android.util.Log
import com.zerolag.livestudio.data.models.ReconnectStatus
import com.zerolag.livestudio.data.models.StreamDiagnostics
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.util.StreamDiagnosticLogger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.ceil
import kotlin.math.roundToInt

class RtmpClient(
    private val elapsedRealtimeNanosProvider: () -> Long = { SystemClock.elapsedRealtimeNanos() }
) {

    companion object {
        private const val TAG = "RtmpClient"
        private const val CONNECT_TIMEOUT_MS = 10000
        private const val READ_TIMEOUT_MS = 10000
        internal const val WRITE_TIMEOUT_MS = 8000L
        internal const val ESTABLISH_SESSION_TIMEOUT_MS = 15_000L
        internal const val RECONNECT_CONFIRM_TIMEOUT_MS = 8_000L
        internal const val RECONNECT_SUSTAINED_CONFIRM_MS = 3_000L
        internal const val RECONNECT_MIN_CONFIRM_BYTES_FLOOR = 120L * 1024L
        internal const val RECONNECT_SOCKET_RELEASE_GAP_MS = 1_500L
        internal const val RECONNECT_SAFE_BITRATE_FLOOR_KBPS = 2500
        internal const val RECONNECT_BITRATE_HOLD_AFTER_CONFIRM_MS = 5_000L
        internal const val RECONNECT_BITRATE_RAMP_INTERVAL_MS = 3_000L
        internal const val RECONNECT_BITRATE_RAMP_STEP_RATIO = 0.15f
        internal const val KEYFRAME_WAIT_TIMEOUT_MS = 6_000L
        internal const val KEYFRAME_RETRY_INTERVAL_MS = 1_000L
        internal const val NO_SEND_PROGRESS_TIMEOUT_MS = 6_000L
        internal const val PIPELINE_RESTART_FAILURE_THRESHOLD = 3
        private const val OUT_CHUNK_SIZE = 4096
        internal const val SOCKET_SNDBUF_BYTES = 256 * 1024
        internal const val SEND_QUEUE_CAPACITY = 300
        internal const val MAX_AHEAD_OF_WALL_MS = 300L
        internal const val MAX_QUEUE_SPAN_MS = 2000L
        internal const val RECONNECT_BUFFER_MAX_SPAN_MS = 3000L
        internal const val STALE_AUDIO_MAX_AGE_MS = 2000L
        internal const val CATCHUP_BITRATE_MULTIPLIER = 1.3
        internal const val REALTIME_RATIO_WINDOW_MS = 5000L
        internal const val REALTIME_RATIO_WARN_THRESHOLD = 1.15f
        internal const val RECONNECT_BACKOFF_MAX_MS = 15000L
        internal const val ABR_RECOVERY_INTERVAL_SECS = 10
        internal const val ABR_STEP_DOWN_COOLDOWN_MS = 1500L
        internal const val MIN_PACER_BURST_BYTES = 256.0 * 1024.0
        internal const val RECONNECT_PACER_BURST_MULTIPLIER = 2.0
        internal const val POST_RECONNECT_PACER_BYPASS_MS = 10_000L
        internal const val CONSECUTIVE_PACER_CAP_RESET_THRESHOLD = 5
        internal const val PACER_CAP_BYPASS_DURATION_MS = 3_000L
        internal const val CONSECUTIVE_PACER_CAP_LOG_THRESHOLD = 10
        internal const val POST_RECONNECT_LOW_BITRATE_THRESHOLD_KBPS = 100
        internal const val POST_RECONNECT_LOW_BITRATE_TIMEOUT_MS = 8_000L
        internal const val MAX_PACKET_PACER_WAIT_MS = 400L
        internal const val DEEP_RESET_WINDOW_MS = 60_000L
        internal const val DEEP_RESET_THRESHOLD = 3
        internal const val VIDEO_RECOVER_DROP_THRESHOLD_MS = 5_000L
        internal const val VIDEO_RECOVER_KEYFRAME_INTERVAL_MS = 500L
        internal const val VIDEO_RECOVER_COOLDOWN_MS = 5_000L
        internal const val VIDEO_RECOVER_MAX_DURATION_MS = 6_000L
    }

    private var socket: Socket? = null
    private var inputStream: InputStream? = null
    private var outputStream: OutputStream? = null

    private val _streamState = MutableStateFlow(StreamState.IDLE)
    val streamState: StateFlow<StreamState> = _streamState.asStateFlow()

    private val _bitrateKbps = MutableStateFlow(0)
    val bitrateKbps: StateFlow<Int> = _bitrateKbps.asStateFlow()

    private val _fps = MutableStateFlow(0)
    val fps: StateFlow<Int> = _fps.asStateFlow()

    private val _droppedFrames = MutableStateFlow(0)
    val droppedFrames: StateFlow<Int> = _droppedFrames.asStateFlow()

    private val _durationSeconds = MutableStateFlow(0L)
    val durationSeconds: StateFlow<Long> = _durationSeconds.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun setErrorMessage(msg: String?) {
        _errorMessage.value = msg
        if (msg != null && _streamState.value != StreamState.LIVE) {
            _streamState.value = StreamState.ERROR
        }
    }

    fun setCaptureError(msg: String?, fatal: Boolean = false) {
        updateDiagnostics(immediate = true) { it.copy(lastServerError = msg) }
        if (msg != null && fatal) {
            _errorMessage.value = msg
            if (_streamState.value != StreamState.LIVE) {
                _streamState.value = StreamState.ERROR
            }
        }
    }

    private val _diagnostics = MutableStateFlow(StreamDiagnostics())
    val diagnostics: StateFlow<StreamDiagnostics> = _diagnostics.asStateFlow()

    private val diagnosticsLock = Any()
    private var latestDiagnostics = StreamDiagnostics()
    private var lastDiagnosticsEmitMs = 0L

    internal fun updateDiagnostics(
        immediate: Boolean = false,
        transform: (StreamDiagnostics) -> StreamDiagnostics
    ) {
        val nowMs = elapsedRealtimeNanosProvider() / 1_000_000L
        val toEmit: StreamDiagnostics?
        synchronized(diagnosticsLock) {
            val updated = transform(latestDiagnostics)
            latestDiagnostics = updated
            if (immediate || (nowMs - lastDiagnosticsEmitMs) >= 500L) {
                lastDiagnosticsEmitMs = nowMs
                toEmit = updated
            } else {
                toEmit = null
            }
        }
        if (toEmit != null) {
            _diagnostics.value = toEmit
        }
    }

    internal fun flushDiagnosticsForTest() {
        val snapshot = synchronized(diagnosticsLock) { latestDiagnostics }
        _diagnostics.value = snapshot
    }

    private val _reconnectStatus = MutableStateFlow(ReconnectStatus())
    val reconnectStatus: StateFlow<ReconnectStatus> = _reconnectStatus.asStateFlow()

    var onBitrateAdjusted: ((Int) -> Unit)? = null
    var onRequestKeyframe: (() -> Unit)? = null
    var onReconnectedClockReset: ((newStreamStartTimeNanos: Long, bufferedOffsetMs: Long) -> Unit)? = null
    var onPipelineRestartRequired: (() -> Unit)? = null
    var onReconnectFailed: ((reason: String, attempt: Int) -> Unit)? = null
    var onPostReconnectStall: ((reason: String, attempt: Int, pacerWaitCount: Int) -> Unit)? = null
    var isPausedProvider: () -> Boolean = { false }

    var isNetworkAvailableProvider: () -> Boolean = { true }
    var autoReconnectEnabledProvider: () -> Boolean = { true }
    var maxReconnectMinutesProvider: () -> Int = { 0 }
    internal var jitterMillisProvider: () -> Long = { ThreadLocalRandom.current().nextLong(0L, 501L) }
    internal var connectAttemptOverrideForTest: (suspend (rtmpUrl: String, streamKey: String, network: Network?) -> Boolean)? = null
    internal var realSessionBlockOverrideForTest: (suspend () -> Pair<Boolean, String?>)? = null
    internal var requireSocketWriteGateOnTestOverride: Boolean = false
    internal var establishSessionTimeoutMsForTest: Long = ESTABLISH_SESSION_TIMEOUT_MS
    internal var reconnectConfirmTimeoutMsForTest: Long = RECONNECT_CONFIRM_TIMEOUT_MS
    internal var reconnectSustainedConfirmMsForTest: Long = RECONNECT_SUSTAINED_CONFIRM_MS
    internal var reconnectMinConfirmBytesOverrideForTest: Long? = null
    internal var reconnectSocketReleaseGapMsForTest: Long = RECONNECT_SOCKET_RELEASE_GAP_MS
    internal var videoRecoverIntervalMsForTest: Long = VIDEO_RECOVER_KEYFRAME_INTERVAL_MS

    enum class VideoDropReason {
        QUEUE_SPAN,
        QUEUE_CAPACITY,
        WAITING_KEYFRAME
    }

    data class VideoDropBreakdown(
        val queueSpan: Int = 0,
        val queueCapacity: Int = 0,
        val waitingKeyframe: Int = 0
    )

    internal enum class WatchdogAction {
        NONE,
        RECONNECT_KEYFRAME_TIMEOUT,
        RECONNECT_NO_SEND_PROGRESS
    }

    fun setVideoEncoderStatus(status: Boolean) {
        updateDiagnostics(immediate = true) { it.copy(videoEncoderInitialized = status) }
    }

    fun setAudioEncoderStatus(status: Boolean) {
        updateDiagnostics(immediate = true) { it.copy(audioEncoderInitialized = status) }
    }

    private var isConnected = false
    private var isPublishing = false
    private var startTimeMs = 0L
    @Volatile private var totalBroadcastStartNanos = 0L
    @Volatile private var totalBytesSent = 0L
    @Volatile private var totalEnqueuedBytes = 0L
    @Volatile private var actualSocketBytesSent = 0L
    @Volatile private var actualSocketVideoBytesSent = 0L
    @Volatile private var actualSocketAudioBytesSent = 0L
    @Volatile private var lastKeyframeSizeBytes = 0L
    @Volatile private var sessionKeyframeWrittenToSocket = false
    private var lastBitrateCalcTime = 0L
    private var lastBytesSent = 0L
    private var frameCount = 0
    private var droppedFrameCount = 0
    @Volatile private var droppedQueueSpanCount = 0
    @Volatile private var droppedQueueCapacityCount = 0
    @Volatile private var droppedWaitingKeyframeCount = 0
    private var flvMuxer = FlvMuxer()

    private var savedSps: ByteArray? = null
    private var savedPps: ByteArray? = null
    private var savedSampleRateHz: Int = 44100
    private var savedChannelCount: Int = 2

    private var lastMetaWidth: Int = 0
    private var lastMetaHeight: Int = 0
    private var lastMetaFps: Int = 0
    private var lastMetaVideoBitrateKbps: Int = 0
    private var lastMetaSampleRateHz: Int = 44100

    private var hasSentAvcHeader = false
    private var hasSentAacHeader = false
    private var hasSentFirstKeyframe = false

    private var currentRtmpUrl = ""
    private var currentStreamKey = ""

    private val clientScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var statsJob: Job? = null
    private var reconnectJob: Job? = null
    private var connectedMessageClearJob: Job? = null

    private var inChunkSize = 128
    private var readerThread: Thread? = null
    @Volatile private var isReaderRunning = false

    private val queueLock = java.lang.Object()
    private val sendQueue = ArrayDeque<OutgoingPacket>(SEND_QUEUE_CAPACITY)
    private val reconnectBuffer = ArrayDeque<OutgoingPacket>(SEND_QUEUE_CAPACITY)
    private var senderThread: Thread? = null
    @Volatile private var isSenderRunning = false
    @Volatile private var waitingForNextKeyframeAfterDrop = false
    @Volatile private var waitingForKeyframeSinceMs = 0L
    @Volatile private var lastKeyframeRetryReqMs = 0L

    private val reconnectLock = Any()
    @Volatile private var isManualStop = false
    @Volatile private var hasEverPublished = false
    @Volatile private var isReconnectingLoopActive = false
    @Volatile private var awaitingReconnectConfirm = false
    @Volatile private var skipNextBackoff = false
    @Volatile private var preferredNetwork: Network? = null
    @Volatile private var writeInProgressStartNs = 0L
    @Volatile private var pacerWaitStartNs = 0L
    @Volatile private var pacerBypassUntilElapsedMs = 0L
    @Volatile private var consecutivePacerWaitCaps = 0
    @Volatile private var pacerCapStreakForReport = 0
    @Volatile private var totalPacerWaitCapCount = 0
    @Volatile private var lastStatsVideoBytesSent = 0L
    @Volatile private var lastStatsVideoSampleMs = 0L
    @Volatile private var lastVideoBitrateKbps = 0
    @Volatile private var postReconnectLowBitrateSinceMs = 0L
    @Volatile private var postReconnectStallSnapshotSaved = false
    private val reconnectKeyframeEpoch = java.util.concurrent.atomic.AtomicInteger(0)
    private val reconnectWakeChannel = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var activeReconnectThreadId: Long = -1L
    private var outageStartElapsedMs = 0L
    private var accumulatedDowntimeMs = 0L
    private var totalReconnectCount = 0
    @Volatile private var currentReconnectAttempt = 0
    @Volatile private var consecutiveReconnectFailures = 0
    @Volatile private var consecutivePipelineFailures = 0
    private var watchedSocketBytes = -1L
    private var watchedSocketProgressAtMs = 0L
    @Volatile private var lastLiveVideoWriteElapsedMs = 0L
    @Volatile private var lastLiveAudioWriteElapsedMs = 0L
    @Volatile private var lastEnqueuedAudioWallMs = 0L
    @Volatile private var lastKeyframeSocketWriteElapsedMs = 0L
    @Volatile private var lastReconnectConfirmedAtMs = 0L
    @Volatile private var lastSocketClosedElapsedMs = 0L
    @Volatile private var isReconnectBitrateRecoveryActive = false
    @Volatile private var lastReconnectRampStepAtMs = 0L
    @Volatile private var continuousVideoDropSinceMs = 0L
    @Volatile private var lastVideoRecoverTriggerMs = 0L
    @Volatile private var videoRecoverActive = false
    @Volatile private var videoRecoverKeyframeDelivered = false
    private var videoRecoverJob: Job? = null
    private val recentNoSendProgressReconnectMs = ArrayDeque<Long>()
    @Volatile internal var deepResetCountForTest: Int = 0
        private set

    internal var realSocketConnectedOverrideForTest: Boolean? = null

    fun getTotalBytesSent(): Long = totalBytesSent
    fun getTotalEnqueuedBytes(): Long = totalEnqueuedBytes
    fun getActualSocketBytesSent(): Long = actualSocketBytesSent
    fun getActualSocketVideoBytesSent(): Long = actualSocketVideoBytesSent
    fun getActualSocketAudioBytesSent(): Long = actualSocketAudioBytesSent
    fun getVideoDropBreakdown(): VideoDropBreakdown = VideoDropBreakdown(
        queueSpan = droppedQueueSpanCount,
        queueCapacity = droppedQueueCapacityCount,
        waitingKeyframe = droppedWaitingKeyframeCount
    )
    internal fun getConsecutivePipelineFailuresForTest(): Int = consecutivePipelineFailures
    internal fun isVideoRecoverActiveForTest(): Boolean = videoRecoverActive
    internal fun getContinuousVideoDropSinceMsForTest(): Long = continuousVideoDropSinceMs
    fun getLastKeyframeSizeBytes(): Long = lastKeyframeSizeBytes
    fun getAvailablePacerTokensBytes(): Double = senderPacer.getAvailableTokensBytes()
    fun getPacerWaitCapCount(): Int = totalPacerWaitCapCount
    internal fun getPacerBypassUntilElapsedMsForTest(): Long = pacerBypassUntilElapsedMs
    internal fun getConsecutivePacerWaitCapsForTest(): Int = consecutivePacerWaitCaps
    internal fun getPacerCapStreakForReportForTest(): Int = pacerCapStreakForReport
    fun getCurrentBitrateSettingKbps(): Int = currentBitrateSettingKbps
    fun isReconnectBitrateRecoveryActive(): Boolean = isReconnectBitrateRecoveryActive
    internal fun computeReconnectSafeBitrateKbps(targetKbps: Int = targetBitrateKbps): Int {
        val safeTarget = targetKbps.coerceAtLeast(300)
        val fiftyPct = (safeTarget * 0.5f).roundToInt()
        return minOf(safeTarget, maxOf(fiftyPct, RECONNECT_SAFE_BITRATE_FLOOR_KBPS))
    }
    fun getSenderActivityState(): String = when {
        pacerWaitStartNs > 0L -> "sleeping in pacer"
        writeInProgressStartNs > 0L -> "writing"
        isSenderRunning && isPublishing -> "waiting for packets"
        else -> "idle"
    }
    internal fun computeReconnectMinConfirmBytes(targetVideoBitrateKbps: Int = targetBitrateKbps): Long {
        val reconnectBitrateKbps = targetVideoBitrateKbps.toLong().coerceAtLeast(0L) / 2L
        val reconnect3SecBytes = (reconnectBitrateKbps * 1000L * 3L) / 8L
        return maxOf(reconnect3SecBytes, RECONNECT_MIN_CONFIRM_BYTES_FLOOR)
    }
    fun isWaitingForKeyframeAfterDrop(): Boolean = waitingForNextKeyframeAfterDrop
    fun getCurrentReconnectAttempt(): Int = if (isReconnectingLoopActive) currentReconnectAttempt else 0
    fun isRealSocketConnected(): Boolean =
        realSocketConnectedOverrideForTest ?: (socket?.let { !it.isClosed && it.isConnected } == true)
    fun isSessionPublishing(): Boolean = isPublishing

    fun forceResendAvcHeader() {
        hasSentAvcHeader = false
        val sps = savedSps
        val pps = savedPps
        if (sps != null && pps != null && isPublishing && !isReconnectingLoopActive) {
            sendAvcHeader(sps, pps)
        }
    }

    fun forceResendAacHeader() {
        hasSentAacHeader = false
        if (savedSampleRateHz > 0 && isPublishing && !isReconnectingLoopActive) {
            sendAacHeader(savedSampleRateHz, savedChannelCount.coerceAtLeast(1))
        }
    }

    internal fun setPacerWaitStartForTest(waitStartNs: Long) {
        pacerWaitStartNs = waitStartNs
    }

    internal fun setWriteInProgressStartForTest(writeStartNs: Long) {
        writeInProgressStartNs = writeStartNs
    }

    fun setPausedState(paused: Boolean, notifyBitrateRestore: Boolean = true) {
        val current = _streamState.value
        val nowNs = elapsedRealtimeNanosProvider()
        val nowMs = nowNs / 1_000_000L
        val latestPts = maxOf(lastEnqueuedVideoPtsMs, lastEnqueuedAudioPtsMs, 0L)
        val rebaselinedStartNs = if (streamStartTimeNanos > 0L) {
            nowNs - (latestPts * 1_000_000L)
        } else {
            nowNs
        }
        if (paused) {
            if (current == StreamState.LIVE) {
                _streamState.value = StreamState.PAUSED
            }
            streamStartTimeNanos = rebaselinedStartNs
            senderPacer.reset(rebaselinedStartNs, currentBitrateSettingKbps + targetAudioBitrateKbps)
            watchedSocketBytes = actualSocketBytesSent
            watchedSocketProgressAtMs = nowMs
        } else {
            if (current == StreamState.PAUSED) {
                _streamState.value = StreamState.LIVE
            }
            streamStartTimeNanos = rebaselinedStartNs
            currentBitrateSettingKbps = targetBitrateKbps
            isReconnectBitrateRecoveryActive = false
            lastReconnectRampStepAtMs = 0L
            zeroQueueConsecutiveSecs = 0
            lastAbrStepDownElapsedMs = 0L
            senderPacer.reset(rebaselinedStartNs, targetBitrateKbps + targetAudioBitrateKbps)
            watchedSocketBytes = actualSocketBytesSent
            watchedSocketProgressAtMs = nowMs
            if (notifyBitrateRestore) {
                onBitrateAdjusted?.invoke(targetBitrateKbps)
            }
        }
    }

    internal fun recordVirtualSocketWriteForTest(
        bytes: Long,
        isKeyframe: Boolean = false,
        isVideo: Boolean = true,
        isAudio: Boolean = false
    ) {
        val nowMs = elapsedRealtimeNanosProvider() / 1_000_000L
        if (bytes > 0L) {
            actualSocketBytesSent += bytes
            totalBytesSent += bytes
            if (isVideo && !isAudio) {
                actualSocketVideoBytesSent += bytes
                lastLiveVideoWriteElapsedMs = nowMs
            } else if (isAudio) {
                actualSocketAudioBytesSent += bytes
                lastLiveAudioWriteElapsedMs = nowMs
            }
        }
        if (isKeyframe) {
            sessionKeyframeWrittenToSocket = true
            lastKeyframeSocketWriteElapsedMs = nowMs
            continuousVideoDropSinceMs = 0L
            if (videoRecoverActive) {
                videoRecoverKeyframeDelivered = true
                videoRecoverActive = false
                videoRecoverJob?.cancel()
                videoRecoverJob = null
            }
        }
    }

    private var targetBitrateKbps = 3500
    private var targetAudioBitrateKbps = 128
    private var currentBitrateSettingKbps = 3500
    private var zeroQueueConsecutiveSecs = 0
    private var lastAbrStepDownElapsedMs = 0L

    @Volatile private var streamStartTimeNanos = 0L
    @Volatile private var lastEnqueuedVideoPtsMs = -1L
    @Volatile private var lastEnqueuedAudioPtsMs = -1L

    internal val senderPacer = RealtimeSenderPacer(elapsedRealtimeNanosProvider)

    private var connectLatch: java.util.concurrent.CountDownLatch? = null
    private var createStreamLatch: java.util.concurrent.CountDownLatch? = null
    private var publishLatch: java.util.concurrent.CountDownLatch? = null

    @Volatile private var connectAccepted = false
    @Volatile private var createStreamAccepted = false
    @Volatile private var publishAccepted = false
    @Volatile private var serverErrorMsg: String? = null

    internal data class OutgoingPacket(
        val csid: Int,
        val messageTypeId: Int,
        val streamId: Int,
        val payload: ByteArray,
        val timestamp: Int,
        val isKeyframe: Boolean = false,
        val isVideo: Boolean = false,
        val isHeader: Boolean = false
    )

    internal class RealtimeSenderPacer(
        private val elapsedRealtimeNanosProvider: () -> Long
    ) {
        private data class SentSample(val wallMs: Long, val maxMediaPtsMs: Long)

        @Volatile var streamStartTimeNanos: Long = 0L
            private set
        @Volatile var targetTotalBitrateKbps: Int = 3628
            private set

        private var availableTokensBytes: Double = 0.0
        private var burstCeilingBytes: Double = 0.0
        private var lastRefillTimeNanos: Long = 0L

        private val rollingWindow = ArrayDeque<SentSample>()
        private var maxMediaPtsSentMs: Long = -1L
        private var lastWarningLogWallMs: Long = -10_000L

        @Volatile var currentSpeedRatio: Float = 1.0f
            private set
        @Volatile var isFasterThanRealtime: Boolean = false
            private set
        @Volatile var warningCount: Int = 0
            private set

        @Synchronized
        fun reset(
            startTimeNanos: Long,
            totalBitrateKbps: Int,
            initialTokensBytes: Double = -1.0,
            refillNowNanos: Long = -1L
        ) {
            streamStartTimeNanos = startTimeNanos
            targetTotalBitrateKbps = totalBitrateKbps.coerceAtLeast(128)
            val maxRateBps = (targetTotalBitrateKbps * 1000.0 / 8.0) * CATCHUP_BITRATE_MULTIPLIER
            val defaultMaxBurstBytes = maxOf(maxRateBps * 0.5, MIN_PACER_BURST_BYTES)
            availableTokensBytes = if (initialTokensBytes >= 0.0) initialTokensBytes else maxOf(maxRateBps * 0.25, 64_000.0)
            burstCeilingBytes = if (initialTokensBytes > defaultMaxBurstBytes) initialTokensBytes else 0.0
            lastRefillTimeNanos = when {
                refillNowNanos > 0L -> refillNowNanos
                startTimeNanos > 0L -> startTimeNanos
                else -> elapsedRealtimeNanosProvider()
            }
            rollingWindow.clear()
            maxMediaPtsSentMs = -1L
            lastWarningLogWallMs = -10_000L
            currentSpeedRatio = 1.0f
            isFasterThanRealtime = false
            warningCount = 0
        }

        @Synchronized
        fun updateStartTime(startTimeNanos: Long) {
            streamStartTimeNanos = startTimeNanos
            if (lastRefillTimeNanos == 0L || startTimeNanos > 0L) {
                lastRefillTimeNanos = startTimeNanos
            }
        }

        @Synchronized
        fun updateTargetBitrate(totalBitrateKbps: Int) {
            targetTotalBitrateKbps = totalBitrateKbps.coerceAtLeast(128)
        }

        @Synchronized
        fun getAvailableTokensBytes(): Double = availableTokensBytes

        @Synchronized
        fun getLastRefillTimeNanosForTest(): Long = lastRefillTimeNanos

        @Synchronized
        fun currentStreamStartTimeNanos(): Long = streamStartTimeNanos

        @Synchronized
        fun computeAheadSleepMs(packetTimestampMs: Long, isHeader: Boolean): Long {
            if (isHeader || streamStartTimeNanos <= 0L) return 0L
            val wallElapsedMs = ((elapsedRealtimeNanosProvider() - streamStartTimeNanos) / 1_000_000L).coerceAtLeast(0L)
            val aheadMs = packetTimestampMs - wallElapsedMs
            return if (aheadMs > MAX_AHEAD_OF_WALL_MS) {
                (aheadMs - MAX_AHEAD_OF_WALL_MS).coerceAtMost(500L)
            } else {
                0L
            }
        }

        @Synchronized
        fun computeTokenBucketWaitMs(
            packetBytes: Int,
            isHeader: Boolean,
            isVideo: Boolean = true,
            isKeyframe: Boolean = false
        ): Long {
            // Bypass token bucket completely for headers, audio packets, and video keyframes
            if (isHeader || !isVideo || isKeyframe || packetBytes <= 0) return 0L
            val nowNs = elapsedRealtimeNanosProvider()
            refillLocked(nowNs)
            val maxRateBytesPerSec = (targetTotalBitrateKbps * 1000.0 / 8.0) * CATCHUP_BITRATE_MULTIPLIER
            val maxBurstBytes = maxOf(maxRateBytesPerSec * 0.5, MIN_PACER_BURST_BYTES, burstCeilingBytes)
            val requiredTokens = minOf(packetBytes.toDouble(), maxBurstBytes)
            if (availableTokensBytes >= requiredTokens) return 0L
            val deficit = requiredTokens - availableTokensBytes
            return ceil((deficit / maxRateBytesPerSec) * 1000.0).toLong().coerceIn(1L, 250L)
        }

        @Synchronized
        fun consumeTokens(
            packetBytes: Int,
            isHeader: Boolean,
            isVideo: Boolean = true,
            isKeyframe: Boolean = false
        ) {
            // Bypass token bucket completely for headers, audio packets, and video keyframes
            if (isHeader || !isVideo || isKeyframe || packetBytes <= 0) return
            val nowNs = elapsedRealtimeNanosProvider()
            refillLocked(nowNs)
            val maxRateBytesPerSec = (targetTotalBitrateKbps * 1000.0 / 8.0) * CATCHUP_BITRATE_MULTIPLIER
            availableTokensBytes = (availableTokensBytes - packetBytes).coerceAtLeast(-maxRateBytesPerSec)
            val defaultMaxBurstBytes = maxOf(maxRateBytesPerSec * 0.5, MIN_PACER_BURST_BYTES)
            if (burstCeilingBytes > 0.0 && availableTokensBytes <= defaultMaxBurstBytes) {
                burstCeilingBytes = 0.0
            }
        }

        private fun refillLocked(nowNs: Long) {
            val maxRateBytesPerSec = (targetTotalBitrateKbps * 1000.0 / 8.0) * CATCHUP_BITRATE_MULTIPLIER
            val defaultMaxBurstBytes = maxOf(maxRateBytesPerSec * 0.5, MIN_PACER_BURST_BYTES)
            val maxBurstBytes = maxOf(defaultMaxBurstBytes, burstCeilingBytes)
            if (lastRefillTimeNanos == 0L) {
                lastRefillTimeNanos = nowNs
                availableTokensBytes = defaultMaxBurstBytes * 0.5
                return
            }
            val elapsedSec = ((nowNs - lastRefillTimeNanos).coerceAtLeast(0L)) / 1_000_000_000.0
            availableTokensBytes = minOf(maxBurstBytes, availableTokensBytes + elapsedSec * maxRateBytesPerSec)
            lastRefillTimeNanos = nowNs
        }

        @Synchronized
        fun recordPacketSent(packetTimestampMs: Long, isHeader: Boolean): Float {
            if (isHeader || packetTimestampMs < 0L) return currentSpeedRatio
            val nowWallMs = elapsedRealtimeNanosProvider() / 1_000_000L
            if (packetTimestampMs > maxMediaPtsSentMs) {
                maxMediaPtsSentMs = packetTimestampMs
            }
            rollingWindow.addLast(SentSample(nowWallMs, maxMediaPtsSentMs))
            while (rollingWindow.size > SEND_QUEUE_CAPACITY) {
                rollingWindow.removeFirst()
            }
            while (rollingWindow.size > 1 && (nowWallMs - rollingWindow.first().wallMs) > REALTIME_RATIO_WINDOW_MS) {
                rollingWindow.removeFirst()
            }
            if (rollingWindow.size >= 2) {
                val oldest = rollingWindow.first()
                val newest = rollingWindow.last()
                val windowWallMs = newest.wallMs - oldest.wallMs
                val windowMediaMs = newest.maxMediaPtsMs - oldest.maxMediaPtsMs
                if (windowWallMs >= 1000L) {
                    val ratio = (windowMediaMs.toFloat() / windowWallMs.toFloat()).coerceAtLeast(0f)
                    currentSpeedRatio = ratio
                    val faster = ratio > REALTIME_RATIO_WARN_THRESHOLD
                    isFasterThanRealtime = faster
                    if (faster && (nowWallMs - lastWarningLogWallMs) >= 1000L) {
                        lastWarningLogWallMs = nowWallMs
                        warningCount++
                        Log.w(
                            TAG,
                            "Realtime pacing warning: 5s sentMediaMs/wallElapsedMs=${String.format(java.util.Locale.US, "%.2f", ratio)} (${windowMediaMs}ms / ${windowWallMs}ms) > $REALTIME_RATIO_WARN_THRESHOLD"
                        )
                    }
                }
            }
            return currentSpeedRatio
        }
    }

    fun setStreamStartTime(startTimeNanos: Long) {
        streamStartTimeNanos = startTimeNanos
        senderPacer.updateStartTime(startTimeNanos)
    }

    fun setTargetBitrateKbps(videoBitrateKbps: Int, audioBitrateKbps: Int = 128) {
        targetBitrateKbps = videoBitrateKbps.coerceAtLeast(100)
        targetAudioBitrateKbps = audioBitrateKbps.coerceAtLeast(32)
        if (isReconnectBitrateRecoveryActive || awaitingReconnectConfirm) {
            currentBitrateSettingKbps = minOf(targetBitrateKbps, computeReconnectSafeBitrateKbps(targetBitrateKbps))
            senderPacer.updateTargetBitrate(currentBitrateSettingKbps + targetAudioBitrateKbps)
        } else {
            currentBitrateSettingKbps = targetBitrateKbps
            senderPacer.updateTargetBitrate(targetBitrateKbps + targetAudioBitrateKbps)
        }
    }

    internal fun configureSocket(sock: Socket) {
        sock.tcpNoDelay = true
        sock.sendBufferSize = SOCKET_SNDBUF_BYTES
        sock.soTimeout = READ_TIMEOUT_MS
    }

    internal val pendingQueueSize: Int
        get() = synchronized(queueLock) { sendQueue.size }

    fun getTargetBitrateKbps(): Int = targetBitrateKbps

    fun getSendQueueSpanMs(): Long {
        return synchronized(queueLock) {
            if (sendQueue.isEmpty()) return@synchronized 0L
            var minTs = Long.MAX_VALUE
            var maxTs = Long.MIN_VALUE
            for (pkt in sendQueue) {
                if (!pkt.isHeader) {
                    val ts = pkt.timestamp.toLong()
                    if (ts < minTs) minTs = ts
                    if (ts > maxTs) maxTs = ts
                }
            }
            if (minTs != Long.MAX_VALUE && maxTs >= minTs) maxTs - minTs else 0L
        }
    }

    private class ChunkStreamState(
        var lastTimestamp: Int = -1,
        var lastTimestampDelta: Int = 0,
        var lastMessageLength: Int = -1,
        var lastMessageTypeId: Int = -1,
        var lastMessageStreamId: Int = -1,
        var hasSentChunk: Boolean = false
    )

    private val outChunkStates = mutableMapOf<Int, ChunkStreamState>()

    fun setPreferredNetwork(network: Network?) {
        preferredNetwork = network
    }

    internal fun computeReconnectDelayMs(attempt: Int, jitterMs: Long = jitterMillisProvider()): Long {
        val baseMs = when {
            attempt <= 1 -> 1000L
            attempt == 2 -> 2000L
            attempt == 3 -> 4000L
            attempt == 4 -> 8000L
            else -> RECONNECT_BACKOFF_MAX_MS
        }
        return baseMs + jitterMs.coerceIn(0L, 500L)
    }

    internal fun onNetworkAvailable(network: Network?, isNewNetwork: Boolean) {
        preferredNetwork = network
        if (isManualStop || !hasEverPublished) return
        if (isReconnectingLoopActive) {
            Log.i(TAG, "New network available during RECONNECTING -> skipping backoff and reconnecting immediately.")
            skipNextBackoff = true
            reconnectWakeChannel.trySend(Unit)
        } else if (isNewNetwork && (_streamState.value == StreamState.LIVE || _streamState.value == StreamState.PREPARING)) {
            Log.i(TAG, "Active network switched while live -> triggering immediate reconnect on new network.")
            skipNextBackoff = true
            onConnectionLost("Network switched")
            reconnectWakeChannel.trySend(Unit)
        }
    }

    internal fun markPublishedForTest(rtmpUrl: String = "rtmp://test.local/live2", streamKey: String = "test_key") {
        currentRtmpUrl = rtmpUrl
        currentStreamKey = streamKey
        isManualStop = false
        hasEverPublished = true
        isConnected = true
        isPublishing = true
        _streamState.value = StreamState.LIVE
    }

    internal fun markReconnectedForTest(nowMs: Long = elapsedRealtimeNanosProvider() / 1_000_000L) {
        markPublishedForTest()
        lastReconnectConfirmedAtMs = nowMs
        continuousVideoDropSinceMs = 0L
        videoRecoverActive = false
        videoRecoverKeyframeDelivered = false
    }

    suspend fun connectAndPublish(rtmpUrl: String, streamKey: String): Boolean = withContext(Dispatchers.IO) {
        isManualStop = false
        hasEverPublished = false
        isReconnectingLoopActive = false
        skipNextBackoff = false
        reconnectJob?.cancel()
        reconnectJob = null
        connectedMessageClearJob?.cancel()
        connectedMessageClearJob = null
        totalReconnectCount = 0
        currentReconnectAttempt = 0
        consecutiveReconnectFailures = 0
        consecutivePipelineFailures = 0
        accumulatedDowntimeMs = 0L
        outageStartElapsedMs = 0L
        lastAbrStepDownElapsedMs = 0L
        actualSocketBytesSent = 0L
        actualSocketVideoBytesSent = 0L
        actualSocketAudioBytesSent = 0L
        totalBytesSent = 0L
        totalEnqueuedBytes = 0L
        lastKeyframeSizeBytes = 0L
        lastBytesSent = 0L
        droppedFrameCount = 0
        droppedQueueSpanCount = 0
        droppedQueueCapacityCount = 0
        droppedWaitingKeyframeCount = 0
        watchedSocketBytes = -1L
        watchedSocketProgressAtMs = 0L
        lastLiveVideoWriteElapsedMs = 0L
        lastLiveAudioWriteElapsedMs = 0L
        lastEnqueuedAudioWallMs = 0L
        lastKeyframeSocketWriteElapsedMs = 0L
        lastReconnectConfirmedAtMs = 0L
        lastSocketClosedElapsedMs = 0L
        isReconnectBitrateRecoveryActive = false
        lastReconnectRampStepAtMs = 0L
        currentBitrateSettingKbps = targetBitrateKbps
        continuousVideoDropSinceMs = 0L
        lastVideoRecoverTriggerMs = 0L
        videoRecoverActive = false
        videoRecoverKeyframeDelivered = false
        videoRecoverJob?.cancel()
        videoRecoverJob = null
        sessionKeyframeWrittenToSocket = false
        waitingForNextKeyframeAfterDrop = false
        waitingForKeyframeSinceMs = 0L
        lastKeyframeRetryReqMs = 0L
        awaitingReconnectConfirm = false
        pacerWaitStartNs = 0L
        recentNoSendProgressReconnectMs.clear()
        deepResetCountForTest = 0
        synchronized(queueLock) {
            sendQueue.clear()
            reconnectBuffer.clear()
        }
        _reconnectStatus.value = ReconnectStatus()

        updateDiagnostics(immediate = true) { current ->
            current.copy(
                tcpConnected = false,
                handshakeCompleted = false,
                connectAccepted = false,
                createStreamAccepted = false,
                publishAccepted = false,
                avcHeaderSent = false,
                aacHeaderSent = false,
                firstKeyframeSent = false,
                videoPacketsSent = 0,
                audioPacketsSent = 0,
                videoBytesSent = 0,
                audioBytesSent = 0,
                lastVideoTimestampMs = 0,
                lastAudioTimestampMs = 0,
                sendSpeedRatio = 1.0f,
                isSendingFasterThanRealtime = false,
                realtimeWarningCount = 0,
                reconnectCount = 0,
                lastDisconnectReason = null,
                totalDowntimeMs = 0L,
                lastServerError = null
            )
        }
        currentRtmpUrl = rtmpUrl.trim()
        currentStreamKey = streamKey.trim()
        StreamDiagnosticLogger.setSessionSecrets(currentRtmpUrl, currentStreamKey)
        _errorMessage.value = null
        _streamState.value = StreamState.CONNECTING

        val maskedKey = maskKey(currentStreamKey)
        Log.i(TAG, "Initiating RTMP connect to host=${parseHostName(currentRtmpUrl)} with key=$maskedKey")

        val result = establishRtmpSession(
            rtmpUrl = currentRtmpUrl,
            streamKey = currentStreamKey,
            network = preferredNetwork,
            isReconnect = false
        )
        if (!result.first) {
            val friendlyErr = StreamDiagnosticLogger.sanitize(result.second ?: "Failed to establish RTMP broadcast connection.")
            _errorMessage.value = friendlyErr
            _diagnostics.update { it.copy(lastServerError = friendlyErr) }
            _streamState.value = StreamState.ERROR
            StreamDiagnosticLogger.logEvent("CONNECT_FAIL", "reason=$friendlyErr")
            disconnectInternal()
            false
        } else {
            hasEverPublished = true
            startTimeMs = System.currentTimeMillis()
            totalBroadcastStartNanos = elapsedRealtimeNanosProvider()
            lastBitrateCalcTime = System.currentTimeMillis()
            StreamDiagnosticLogger.logEvent("SESSION_PUBLISHED", "initial=true")
            true
        }
    }

    internal suspend fun establishRtmpSession(
        rtmpUrl: String,
        streamKey: String,
        network: Network?,
        isReconnect: Boolean
    ): Pair<Boolean, String?> {
        hasSentAvcHeader = false
        hasSentAacHeader = false
        hasSentFirstKeyframe = false
        sessionKeyframeWrittenToSocket = false
        lastEnqueuedVideoPtsMs = -1L
        lastEnqueuedAudioPtsMs = -1L
        connectAccepted = false
        createStreamAccepted = false
        publishAccepted = false
        serverErrorMsg = null
        inChunkSize = 128
        outChunkStates.clear()

        if (isReconnect) {
            applyReconnectSafeBitrateLocked()
        } else {
            isReconnectBitrateRecoveryActive = false
            lastReconnectRampStepAtMs = 0L
            currentBitrateSettingKbps = targetBitrateKbps
            senderPacer.reset(streamStartTimeNanos, targetBitrateKbps + targetAudioBitrateKbps)
        }

        if (isManualStop) return false to "Stopped"

        val override = connectAttemptOverrideForTest
        if (override != null) {
            val ok = try {
                override(rtmpUrl, streamKey, network)
            } catch (e: Exception) {
                false
            }
            if (!ok) {
                return false to (serverErrorMsg ?: "Test connection failed")
            }
            synchronized(reconnectLock) {
                if (isManualStop) {
                    disconnectSocketAndLoopsOnly()
                    return false to "Stopped"
                }
                isConnected = true
                isPublishing = true
                if (isReconnect) {
                    completeReconnectPublishSetup(sendHeadersOnSocket = false)
                } else {
                    _streamState.value = StreamState.PREPARING
                }
            }
            return true to null
        }

        if (isReconnect && realSessionBlockOverrideForTest == null) {
            ensureReconnectSocketClosedAndCooldown(isReconnect = true)
            if (isManualStop) return false to "Stopped"
        }

        val timeoutMs = establishSessionTimeoutMsForTest.coerceAtLeast(50L)
        val timedResult = withTimeoutOrNull(timeoutMs) {
            realSessionBlockOverrideForTest?.let {
                val res = it()
                if (isManualStop) {
                    disconnectSocketAndLoopsOnly()
                    return@withTimeoutOrNull false to "Stopped"
                }
                return@withTimeoutOrNull res
            }
            withContext(Dispatchers.IO) {
                try {
                    if (isManualStop) return@withContext false to "Stopped"
                    val (isSsl, host, port, appName, tcUrl) = parseRtmpEndpoint(rtmpUrl)
                    Log.i(TAG, "Connecting -> Host: $host, Port: $port, SSL: $isSsl, App: $appName, Net=${network != null}")

                    val resolvedAddress = resolveHostAddress(host, network)
                    if (isManualStop) return@withContext false to "Stopped"
                    Log.i(TAG, "DNS Resolved IPv4: ${resolvedAddress.hostAddress} for host: $host")

                    val rawSocket = createNetworkBoundSocket(network)
                    configureSocket(rawSocket)
                    rawSocket.connect(InetSocketAddress(resolvedAddress, port), CONNECT_TIMEOUT_MS)
                    if (isManualStop) {
                        runCatching { rawSocket.close() }
                        return@withContext false to "Stopped"
                    }

                    socket = if (isSsl) {
                        val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                        val sslSocket = sslFactory.createSocket(rawSocket, host, port, true) as SSLSocket
                        val sslParams = sslSocket.sslParameters
                        sslParams.endpointIdentificationAlgorithm = "HTTPS"
                        sslSocket.sslParameters = sslParams
                        sslSocket.soTimeout = READ_TIMEOUT_MS
                        sslSocket.startHandshake()
                        Log.i(TAG, "RTMPS TLS handshake & hostname verification completed successfully.")
                        sslSocket
                    } else {
                        rawSocket
                    }
                    if (isManualStop) {
                        disconnectSocketAndLoopsOnly()
                        return@withContext false to "Stopped"
                    }

                    inputStream = socket!!.getInputStream()
                    outputStream = socket!!.getOutputStream()
                    _diagnostics.update { it.copy(tcpConnected = true) }

                    Log.i(TAG, "Step 1: Performing RTMP Handshake...")
                    if (!performHandshake()) {
                        throw IllegalStateException("RTMP Handshake failed with server $host")
                    }
                    if (isManualStop) {
                        disconnectSocketAndLoopsOnly()
                        return@withContext false to "Stopped"
                    }
                    _diagnostics.update { it.copy(handshakeCompleted = true) }
                    Log.i(TAG, "Step 1: Handshake SUCCESS.")

                    startRtmpReaderThread()
                    startRtmpSenderThread(clearQueue = !isReconnect)

                    Log.i(TAG, "Step 2: Sending AMF0 connect command (app='$appName')...")
                    connectLatch = java.util.concurrent.CountDownLatch(1)
                    sendConnectCommand(appName, tcUrl)
                    val cOk = connectLatch?.await(10, TimeUnit.SECONDS) ?: false
                    if (isManualStop) {
                        disconnectSocketAndLoopsOnly()
                        return@withContext false to "Stopped"
                    }
                    if (!cOk || !connectAccepted) {
                        throw IllegalStateException(serverErrorMsg ?: "Connection timed out or rejected by server on connect command.")
                    }

                    Log.i(TAG, "Step 3: Sending releaseStream & FCPublish & createStream...")
                    sendReleaseStream(streamKey)
                    sendFcPublish(streamKey)
                    createStreamLatch = java.util.concurrent.CountDownLatch(1)
                    sendCreateStream()
                    val csOk = createStreamLatch?.await(10, TimeUnit.SECONDS) ?: false
                    if (isManualStop) {
                        disconnectSocketAndLoopsOnly()
                        return@withContext false to "Stopped"
                    }
                    if (!csOk || !createStreamAccepted) {
                        throw IllegalStateException(serverErrorMsg ?: "Connection timed out or rejected by server on createStream command.")
                    }

                    Log.i(TAG, "Step 4: Sending publish command for stream...")
                    publishLatch = java.util.concurrent.CountDownLatch(1)
                    sendPublish(streamKey)

                    Log.i(TAG, "Step 5: Waiting for RTMP server NetStream.Publish.Start confirmation...")
                    val pOk = publishLatch?.await(10, TimeUnit.SECONDS) ?: false
                    if (isManualStop) {
                        disconnectSocketAndLoopsOnly()
                        return@withContext false to "Stopped"
                    }
                    if (!pOk || !publishAccepted) {
                        throw IllegalStateException(serverErrorMsg ?: "YouTube / RTMP server rejected publish request or stream key is invalid.")
                    }

                    synchronized(reconnectLock) {
                        if (isManualStop) {
                            disconnectSocketAndLoopsOnly()
                            return@withContext false to "Stopped"
                        }
                        isConnected = true
                        isPublishing = true

                        if (isReconnect) {
                            completeReconnectPublishSetup(sendHeadersOnSocket = true)
                        } else {
                            _streamState.value = if (isPausedProvider()) StreamState.PAUSED else StreamState.PREPARING
                            val sps = savedSps
                            val pps = savedPps
                            if (sps != null && pps != null) {
                                sendAvcHeader(sps, pps)
                            }
                            if (savedSampleRateHz > 0) {
                                sendAacHeader(savedSampleRateHz, savedChannelCount)
                            }
                            startStatsLoop()
                        }
                    }
                    Log.i(TAG, "RTMP Connection & Publishing verified by server (isReconnect=$isReconnect).")
                    true to null
                } catch (ce: CancellationException) {
                    disconnectSocketAndLoopsOnly()
                    throw ce
                } catch (e: Exception) {
                    if (isManualStop) {
                        disconnectSocketAndLoopsOnly()
                        return@withContext false to "Stopped"
                    }
                    val friendlyErr = when {
                        e is java.net.UnknownHostException -> "DNS resolution failed for ${parseHostName(rtmpUrl)}. Check internet connection."
                        e is SocketTimeoutException -> "Connection timed out. Check port 1935 / 443 firewall."
                        e is java.net.ConnectException -> "Connection refused by RTMP server."
                        e.message?.contains("rejected") == true -> "YouTube / Server rejected stream key. Please check your stream key."
                        else -> StreamDiagnosticLogger.sanitize(e.localizedMessage ?: "Failed to establish RTMP broadcast connection.")
                    }
                    Log.e(TAG, "RTMP Connection Error: $friendlyErr", e)
                    false to friendlyErr
                }
            }
        }
        if (timedResult == null) {
            Log.e(TAG, "establishRtmpSession timed out after ${timeoutMs}ms -> tearing down socket/threads")
            disconnectSocketAndLoopsOnly()
            return false to "RTMP session setup timed out after ${timeoutMs / 1000L}s"
        }
        if (isManualStop && timedResult.first) {
            disconnectSocketAndLoopsOnly()
            return false to "Stopped"
        }
        return timedResult
    }

    private fun createNetworkBoundSocket(network: Network?): Socket {
        if (network == null) return Socket()
        return try {
            network.socketFactory.createSocket() ?: Socket().also {
                runCatching { network.bindSocket(it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "network.socketFactory.createSocket failed (${e.message}), falling back to Socket.bindSocket")
            Socket().also { sock ->
                try {
                    network.bindSocket(sock)
                } catch (bindEx: Exception) {
                    Log.w(TAG, "network.bindSocket failed: ${bindEx.message}")
                }
            }
        }
    }

    internal fun hardResetPacerTokens(
        nowNanos: Long = elapsedRealtimeNanosProvider(),
        resetStreamStartTime: Boolean = false,
        bypassDurationMs: Long = 0L
    ) {
        val reconnectTotalBitrate = currentBitrateSettingKbps + targetAudioBitrateKbps
        val maxRateBytesPerSec = (reconnectTotalBitrate * 1000.0 / 8.0) * CATCHUP_BITRATE_MULTIPLIER
        val maxBurstBytes = maxOf(maxRateBytesPerSec * 0.5, MIN_PACER_BURST_BYTES)
        val effectiveStartNs = when {
            resetStreamStartTime -> nowNanos
            streamStartTimeNanos > 0L -> streamStartTimeNanos
            else -> senderPacer.currentStreamStartTimeNanos()
        }
        if (resetStreamStartTime) {
            streamStartTimeNanos = nowNanos
        }
        senderPacer.reset(
            startTimeNanos = effectiveStartNs,
            totalBitrateKbps = reconnectTotalBitrate,
            initialTokensBytes = maxBurstBytes * RECONNECT_PACER_BURST_MULTIPLIER,
            refillNowNanos = nowNanos
        )
        pacerWaitStartNs = 0L
        consecutivePacerWaitCaps = 0
        if (bypassDurationMs > 0L) {
            val targetBypassMs = (nowNanos / 1_000_000L) + bypassDurationMs
            if (targetBypassMs > pacerBypassUntilElapsedMs) {
                pacerBypassUntilElapsedMs = targetBypassMs
            }
        }
    }

    private fun reportPostReconnectStallOnce(reason: String) {
        if (postReconnectStallSnapshotSaved) return
        postReconnectStallSnapshotSaved = true
        val safeReason = StreamDiagnosticLogger.sanitize(reason)
        StreamDiagnosticLogger.logEvent(
            "POST_RECONNECT_STALL",
            "$safeReason attempt=$totalReconnectCount queue=$pendingQueueSize pacerCaps=$pacerCapStreakForReport"
        )
        Log.w(TAG, safeReason)
        onPostReconnectStall?.invoke(safeReason, totalReconnectCount, pacerCapStreakForReport)
    }

    private fun completeReconnectPublishSetup(sendHeadersOnSocket: Boolean) {
        // Flush any stale pre-stall packets from both queues BEFORE sending/enqueueing fresh headers
        // so a 90+ packet backlog can never stall the freshly reconnected socket.
        synchronized(queueLock) {
            sendQueue.clear()
            reconnectBuffer.clear()
            lastEnqueuedVideoPtsMs = -1L
            lastEnqueuedAudioPtsMs = -1L
            setWaitingForNextKeyframeLocked(true)
            hasSentFirstKeyframe = false
            sessionKeyframeWrittenToSocket = false
            queueLock.notifyAll()
        }

        if (sendHeadersOnSocket) {
            if (lastMetaWidth > 0 && lastMetaHeight > 0 && lastMetaFps > 0) {
                sendOnMetaData(lastMetaWidth, lastMetaHeight, lastMetaFps, lastMetaVideoBitrateKbps, lastMetaSampleRateHz)
            }
            val sps = savedSps
            val pps = savedPps
            if (sps != null && pps != null) {
                sendAvcHeader(sps, pps)
            }
            if (savedSampleRateHz > 0) {
                sendAacHeader(savedSampleRateHz, savedChannelCount)
            }
        } else {
            // Test/virtual path: still mark header sequence flags and enqueue header markers
            savedSps?.let { s ->
                savedPps?.let { p ->
                    val avcHdr = OutgoingPacket(
                        csid = 6, messageTypeId = 9, streamId = assignedStreamId,
                        payload = flvMuxer.createAvcSequenceHeader(s, p), timestamp = 0, isHeader = true
                    )
                    synchronized(queueLock) { sendQueue.addLast(avcHdr) }
                    hasSentAvcHeader = true
                    _diagnostics.update { it.copy(avcHeaderSent = true) }
                }
            }
            if (savedSampleRateHz > 0) {
                val aacHdr = OutgoingPacket(
                    csid = 4, messageTypeId = 8, streamId = assignedStreamId,
                    payload = flvMuxer.createAacAudioHeader(savedSampleRateHz, savedChannelCount), timestamp = 0, isHeader = true
                )
                synchronized(queueLock) { sendQueue.addLast(aacHdr) }
                hasSentAacHeader = true
                _diagnostics.update { it.copy(aacHeaderSent = true) }
            }
        }

        val nowNanos = elapsedRealtimeNanosProvider()
        hardResetPacerTokens(
            nowNanos = nowNanos,
            resetStreamStartTime = true,
            bypassDurationMs = POST_RECONNECT_PACER_BYPASS_MS
        )
        pacerCapStreakForReport = 0
        postReconnectLowBitrateSinceMs = 0L
        postReconnectStallSnapshotSaved = false
        onReconnectedClockReset?.invoke(nowNanos, 0L)

        // Force fresh IDR keyframe twice: immediately, and 250ms later if no IDR has been sent yet.
        val kfEpoch = reconnectKeyframeEpoch.incrementAndGet()
        onRequestKeyframe?.invoke()
        clientScope.launch {
            delay(250L)
            if (!isManualStop &&
                !sessionKeyframeWrittenToSocket &&
                reconnectKeyframeEpoch.get() == kfEpoch
            ) {
                onRequestKeyframe?.invoke()
            }
        }

        if (connectAttemptOverrideForTest == null) {
            startStatsLoop()
        }
    }

    internal fun applyReconnectSafeBitrateLocked() {
        val safeBitrate = computeReconnectSafeBitrateKbps(targetBitrateKbps)
        currentBitrateSettingKbps = safeBitrate
        isReconnectBitrateRecoveryActive = true
        lastReconnectRampStepAtMs = 0L
        zeroQueueConsecutiveSecs = 0
        senderPacer.updateTargetBitrate(safeBitrate + targetAudioBitrateKbps)
        Log.i(TAG, "Reconnect attempt: stepping bitrate down to ${safeBitrate}Kbps (target=${targetBitrateKbps}Kbps) before keyframe")
        onBitrateAdjusted?.invoke(safeBitrate)
    }

    internal suspend fun ensureReconnectSocketClosedAndCooldown(
        isReconnect: Boolean,
        minGapMs: Long = reconnectSocketReleaseGapMsForTest
    ) {
        if (!isReconnect) return
        val lingering = socket
        if (lingering != null) {
            closeSocketCleanly(lingering)
            socket = null
        }
        inputStream = null
        outputStream = null
        val requiredGapMs = minGapMs.coerceAtLeast(0L)
        if (requiredGapMs > 0L && lastSocketClosedElapsedMs > 0L) {
            val nowMs = elapsedRealtimeNanosProvider() / 1_000_000L
            val elapsedMs = (nowMs - lastSocketClosedElapsedMs).coerceAtLeast(0L)
            val remainingMs = requiredGapMs - elapsedMs
            if (remainingMs > 0L) {
                Log.i(TAG, "Waiting ${remainingMs}ms cooldown after dead socket close before opening reconnect socket")
                delay(remainingMs)
            }
        }
    }

    private fun closeSocketCleanly(targetSocket: Socket?) {
        if (targetSocket == null) return
        runCatching { targetSocket.setSoLinger(true, 0) }
        runCatching { targetSocket.close() }
        lastSocketClosedElapsedMs = elapsedRealtimeNanosProvider() / 1_000_000L
    }

    internal fun onConnectionLost(reason: String) {
        if (isManualStop || !hasEverPublished) return
        val safeReason = StreamDiagnosticLogger.sanitize(reason)

        synchronized(reconnectLock) {
            beginReconnectLocked(reason = safeReason, immediate = false, serverError = safeReason)
        }
    }

    fun manualReconnect(): Boolean {
        val state = _streamState.value
        val canReconnect = !isManualStop &&
            currentRtmpUrl.isNotEmpty() &&
            currentStreamKey.isNotEmpty() &&
            (state == StreamState.LIVE ||
                state == StreamState.STALLED ||
                state == StreamState.PREPARING ||
                state == StreamState.CONNECTING ||
                state == StreamState.PAUSED ||
                state == StreamState.RECONNECTING ||
                (state == StreamState.ERROR && hasEverPublished))
        if (!canReconnect) {
            Log.w(TAG, "Manual reconnect ignored: stream is not active (state=$state, hasEverPublished=$hasEverPublished)")
            return false
        }
        synchronized(reconnectLock) {
            if (isManualStop) return false
            skipNextBackoff = true
            if (isReconnectingLoopActive) {
                Log.i(TAG, "Manual reconnect triggered during RECONNECTING -> waking reconnect loop immediately.")
                reconnectWakeChannel.trySend(Unit)
                return true
            }
            Log.i(TAG, "Manual reconnect requested by user/remote -> re-establishing RTMP session immediately.")
            beginReconnectLocked(reason = "Manual reconnect", immediate = true, serverError = null)
            return true
        }
    }

    private fun isNoSendProgressReason(reason: String): Boolean {
        val lower = reason.lowercase(java.util.Locale.US)
        return lower.contains("no send progress") || lower.contains("sender stuck in pacer")
    }

    internal fun isNetworkOrConnectFailureMessage(error: String?): Boolean {
        val lower = error?.lowercase(java.util.Locale.US).orEmpty()
        if (lower.isEmpty()) return false
        return lower.contains("connection timed out") ||
            lower.contains("rtmp session setup timed out") ||
            lower.contains("dns resolution failed") ||
            lower.contains("connection refused") ||
            lower.contains("network disconnected") ||
            lower.contains("network unavailable") ||
            lower.contains("network is unreachable") ||
            lower.contains("no internet") ||
            lower.contains("sockettimeoutexception") ||
            lower.contains("unknownhost") ||
            lower.contains("broken pipe") ||
            lower.contains("connection reset") ||
            lower.contains("handshake failed")
    }

    internal fun isPipelineStallFailureMessage(error: String?): Boolean {
        val lower = error?.lowercase(java.util.Locale.US).orEmpty()
        if (lower.isEmpty() || isNetworkOrConnectFailureMessage(lower)) return false
        return lower.contains("no send progress") ||
            lower.contains("keyframe timeout") ||
            lower.contains("sender stuck in pacer") ||
            lower.contains("write timeout") ||
            lower.contains("no keyframe or socket send progress") ||
            lower.contains("reconnect confirm failed")
    }

    private fun performDeepResetLocked() {
        val nowNs = elapsedRealtimeNanosProvider()
        val latestPts = maxOf(lastEnqueuedVideoPtsMs, lastEnqueuedAudioPtsMs, 0L)
        val resetStartNs = if (streamStartTimeNanos > 0L) nowNs - (latestPts * 1_000_000L) else nowNs
        streamStartTimeNanos = resetStartNs
        senderPacer.reset(resetStartNs, targetBitrateKbps + targetAudioBitrateKbps)

        currentBitrateSettingKbps = targetBitrateKbps
        isReconnectBitrateRecoveryActive = false
        lastReconnectRampStepAtMs = 0L
        zeroQueueConsecutiveSecs = 0
        lastAbrStepDownElapsedMs = 0L
        onBitrateAdjusted?.invoke(targetBitrateKbps)
        onRequestKeyframe?.invoke()

        hasSentAvcHeader = false
        hasSentAacHeader = false
        _diagnostics.update { it.copy(avcHeaderSent = false, aacHeaderSent = false) }
        forceResendAvcHeader()
        forceResendAacHeader()

        deepResetCountForTest++
        Log.w(TAG, "Deep reset triggered: $DEEP_RESET_THRESHOLD consecutive no-send-progress reconnects within ${DEEP_RESET_WINDOW_MS / 1000L}s (ABR reset to ${targetBitrateKbps}Kbps)")
        StreamDiagnosticLogger.logEvent(
            "DEEP_RESET",
            "3 consecutive no-send-progress reconnects in 60s -> reset pacer, ABR=${targetBitrateKbps}Kbps, keyframe & AVC/AAC headers"
        )
    }

    private fun beginReconnectLocked(reason: String, immediate: Boolean, serverError: String?) {
        if (isManualStop || isReconnectingLoopActive) return
        val nowMs = elapsedRealtimeNanosProvider() / 1_000_000L
        if (isNoSendProgressReason(reason)) {
            while (recentNoSendProgressReconnectMs.isNotEmpty() &&
                (nowMs - recentNoSendProgressReconnectMs.first()) > DEEP_RESET_WINDOW_MS
            ) {
                recentNoSendProgressReconnectMs.removeFirst()
            }
            recentNoSendProgressReconnectMs.addLast(nowMs)
            if (recentNoSendProgressReconnectMs.size >= DEEP_RESET_THRESHOLD) {
                recentNoSendProgressReconnectMs.clear()
                performDeepResetLocked()
            }
        } else {
            recentNoSendProgressReconnectMs.clear()
        }

        isReconnectingLoopActive = true
        awaitingReconnectConfirm = false
        lastReconnectConfirmedAtMs = 0L
        lastReconnectRampStepAtMs = 0L
        isConnected = false
        isPublishing = false
        if (immediate) {
            skipNextBackoff = true
        }
        while (reconnectWakeChannel.tryReceive().isSuccess) {}
        outageStartElapsedMs = nowMs
        moveSendQueueToReconnectBuffer()
        disconnectSocketAndLoopsOnly()

        StreamDiagnosticLogger.logEvent("CONNECTION_LOST", "reason=$reason bytes=$totalBytesSent")

        _errorMessage.value = null
        _streamState.value = StreamState.RECONNECTING
        _reconnectStatus.value = ReconnectStatus(
            isReconnecting = true,
            attempt = 1,
            nextRetrySeconds = if (skipNextBackoff) 0 else 1,
            lastDisconnectReason = reason,
            justReconnectedMessage = null
        )
        updateDiagnostics(immediate = true) {
            it.copy(
                lastDisconnectReason = reason,
                lastServerError = serverError
            )
        }
        startReconnectLoop(reason)
    }

    private fun startReconnectLoop(initialReason: String) {
        reconnectJob?.cancel()
        reconnectJob = clientScope.launch {
            activeReconnectThreadId = Thread.currentThread().id
            try {
                var attempt = 0
                while (isActive && !isManualStop && isReconnectingLoopActive) {
                    attempt++
                    currentReconnectAttempt = attempt
                    val nowElapsedMs = elapsedRealtimeNanosProvider() / 1_000_000L
                    val currentOutageMs = (nowElapsedMs - outageStartElapsedMs).coerceAtLeast(0L)
                    updateDiagnostics(immediate = true) { it.copy(totalDowntimeMs = accumulatedDowntimeMs + currentOutageMs) }

                    val shouldSkipDelay = skipNextBackoff
                    skipNextBackoff = false
                    if (!shouldSkipDelay) {
                        var remainingMs = computeReconnectDelayMs(attempt)
                        while (remainingMs > 0L && isActive && !isManualStop && isReconnectingLoopActive && !skipNextBackoff) {
                            val nowCheckMs = elapsedRealtimeNanosProvider() / 1_000_000L
                            val outageSoFarMs = (nowCheckMs - outageStartElapsedMs).coerceAtLeast(0L)
                            updateDiagnostics(immediate = true) { it.copy(totalDowntimeMs = accumulatedDowntimeMs + outageSoFarMs) }
                            val nextSec = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                            _reconnectStatus.value = ReconnectStatus(
                                isReconnecting = true,
                                attempt = attempt,
                                nextRetrySeconds = nextSec,
                                lastDisconnectReason = initialReason,
                                justReconnectedMessage = null
                            )
                            val chunkMs = minOf(1000L, remainingMs)
                            val woken = withTimeoutOrNull(chunkMs) {
                                reconnectWakeChannel.receive()
                            }
                            if (woken != null) {
                                // Network became available -> skip remaining backoff immediately
                                break
                            }
                            remainingMs -= chunkMs
                        }
                        skipNextBackoff = false
                    }

                    if (!isActive || isManualStop || !isReconnectingLoopActive) return@launch

                    while (isActive && !isManualStop && isReconnectingLoopActive && !isNetworkAvailableProvider()) {
                        val offlineNowMs = elapsedRealtimeNanosProvider() / 1_000_000L
                        val offlineOutageMs = (offlineNowMs - outageStartElapsedMs).coerceAtLeast(0L)
                        updateDiagnostics(immediate = true) { it.copy(totalDowntimeMs = accumulatedDowntimeMs + offlineOutageMs) }
                        _reconnectStatus.value = ReconnectStatus(
                            isReconnecting = true,
                            attempt = attempt,
                            nextRetrySeconds = 0,
                            lastDisconnectReason = "Waiting for network",
                            justReconnectedMessage = null
                        )
                        withTimeoutOrNull(1000L) {
                            reconnectWakeChannel.receive()
                        }
                    }

                    if (!isActive || isManualStop || !isReconnectingLoopActive) return@launch

                    _reconnectStatus.value = ReconnectStatus(
                        isReconnecting = true,
                        attempt = attempt,
                        nextRetrySeconds = 0,
                        lastDisconnectReason = initialReason,
                        justReconnectedMessage = null
                    )
                    StreamDiagnosticLogger.logEvent("RECONNECT_START", "attempt=$attempt reason=$initialReason")

                    val bytesBeforeSession = actualSocketBytesSent
                    val (sessionOk, sessionErr) = establishRtmpSession(
                        rtmpUrl = currentRtmpUrl,
                        streamKey = currentStreamKey,
                        network = preferredNetwork,
                        isReconnect = true
                    )

                    if (!isActive || isManualStop) {
                        disconnectSocketAndLoopsOnly()
                        return@launch
                    }

                    var confirmedOk = sessionOk
                    var finalErr = sessionErr

                    val shouldWaitSocketGate = sessionOk &&
                        (connectAttemptOverrideForTest == null || requireSocketWriteGateOnTestOverride)

                    if (shouldWaitSocketGate) {
                        awaitingReconnectConfirm = true
                        isReconnectingLoopActive = false // allow incoming sendVideoData/sendAudioData to enqueue onto new socket
                        val confirmStartMs = elapsedRealtimeNanosProvider() / 1_000_000L
                        var lastReqMs = confirmStartMs
                        val gateTimeoutMs = reconnectConfirmTimeoutMsForTest.coerceAtLeast(100L)
                        val sustainedMs = reconnectSustainedConfirmMsForTest.coerceAtLeast(0L)
                        val minConfirmBytes = reconnectMinConfirmBytesOverrideForTest ?: computeReconnectMinConfirmBytes()
                        val stallToleranceMs = if (sustainedMs > 0L) minOf(1_500L, sustainedMs).coerceAtLeast(300L) else Long.MAX_VALUE
                        var keyframeSeenAtMs = -1L
                        var lastProgressBytes = bytesBeforeSession
                        var lastProgressAtMs = confirmStartMs
                        var gateFailReason: String? = null
                        var gatePassed = false

                        while (isActive && !isManualStop && awaitingReconnectConfirm) {
                            val nowGateMs = elapsedRealtimeNanosProvider() / 1_000_000L
                            val curBytes = actualSocketBytesSent
                            if (curBytes > lastProgressBytes) {
                                lastProgressBytes = curBytes
                                lastProgressAtMs = nowGateMs
                            }

                            if (keyframeSeenAtMs < 0L) {
                                if (sessionKeyframeWrittenToSocket && curBytes > bytesBeforeSession) {
                                    keyframeSeenAtMs = nowGateMs
                                    lastProgressBytes = curBytes
                                    lastProgressAtMs = nowGateMs
                                }
                            }

                            if (keyframeSeenAtMs >= 0L) {
                                val sustainedElapsedMs = nowGateMs - keyframeSeenAtMs
                                val bytesSentInSession = curBytes - bytesBeforeSession
                                if (sustainedMs > 0L && (nowGateMs - lastProgressAtMs) > stallToleranceMs) {
                                    gateFailReason = "Reconnect confirm failed: socket bytes stalled after keyframe (${bytesSentInSession / 1024L}KB)"
                                    break
                                }
                                if (sustainedElapsedMs >= sustainedMs && bytesSentInSession >= minConfirmBytes) {
                                    gatePassed = true
                                    break
                                }
                                val totalDeadlineMs = maxOf(gateTimeoutMs, (keyframeSeenAtMs - confirmStartMs) + sustainedMs + 1_000L)
                                if ((nowGateMs - confirmStartMs) >= totalDeadlineMs) {
                                    gateFailReason = "Reconnect confirm failed: sent ${bytesSentInSession / 1024L}KB < required ${minConfirmBytes / 1024L}KB over ${sustainedMs}ms"
                                    break
                                }
                            } else if ((nowGateMs - confirmStartMs) >= gateTimeoutMs) {
                                gateFailReason = "No keyframe or socket send progress within ${gateTimeoutMs / 1000L}s after reconnect"
                                break
                            }

                            if (nowGateMs - lastReqMs >= KEYFRAME_RETRY_INTERVAL_MS) {
                                lastReqMs = nowGateMs
                                onRequestKeyframe?.invoke()
                            }
                            delay(50L)
                        }
                        awaitingReconnectConfirm = false
                        if (!gatePassed || isManualStop) {
                            confirmedOk = false
                            isReconnectingLoopActive = true
                            finalErr = gateFailReason ?: "Reconnect confirm interrupted"
                        }
                    }

                    if (!isActive || isManualStop) {
                        disconnectSocketAndLoopsOnly()
                        return@launch
                    }

                    if (confirmedOk) {
                        var completedLive = false
                        synchronized(reconnectLock) {
                            if (!isManualStop && isActive) {
                                val reconnectedNowNs = elapsedRealtimeNanosProvider()
                                val reconnectedNowMs = reconnectedNowNs / 1_000_000L
                                val downtimeThisOutage = (reconnectedNowMs - outageStartElapsedMs).coerceAtLeast(0L)
                                accumulatedDowntimeMs += downtimeThisOutage
                                totalReconnectCount++
                                consecutiveReconnectFailures = 0
                                consecutivePipelineFailures = 0
                                currentReconnectAttempt = 0
                                watchedSocketBytes = actualSocketBytesSent
                                watchedSocketProgressAtMs = reconnectedNowMs
                                lastStatsVideoBytesSent = actualSocketVideoBytesSent
                                lastStatsVideoSampleMs = reconnectedNowMs
                                lastVideoBitrateKbps = 0
                                lastReconnectConfirmedAtMs = reconnectedNowMs
                                postReconnectLowBitrateSinceMs = 0L
                                postReconnectStallSnapshotSaved = false
                                pacerCapStreakForReport = 0
                                hardResetPacerTokens(
                                    nowNanos = reconnectedNowNs,
                                    resetStreamStartTime = false,
                                    bypassDurationMs = POST_RECONNECT_PACER_BYPASS_MS
                                )
                                continuousVideoDropSinceMs = 0L
                                videoRecoverActive = false
                                videoRecoverKeyframeDelivered = false
                                isReconnectingLoopActive = false
                                updateDiagnostics(immediate = true) {
                                    it.copy(
                                        reconnectCount = totalReconnectCount,
                                        totalDowntimeMs = accumulatedDowntimeMs,
                                        lastServerError = null
                                    )
                                }
                                _errorMessage.value = null
                                _streamState.value = if (isPausedProvider()) StreamState.PAUSED else StreamState.LIVE
                                _reconnectStatus.value = ReconnectStatus(
                                    isReconnecting = false,
                                    attempt = totalReconnectCount,
                                    nextRetrySeconds = 0,
                                    lastDisconnectReason = initialReason,
                                    justReconnectedMessage = "Connected"
                                )
                                StreamDiagnosticLogger.logEvent(
                                    "CONNECTED",
                                    "attempt=$attempt downtimeMs=$downtimeThisOutage bytes=$totalBytesSent"
                                )
                                connectedMessageClearJob?.cancel()
                                connectedMessageClearJob = clientScope.launch {
                                    delay(3500L)
                                    _reconnectStatus.update { status ->
                                        if (!status.isReconnecting && !isManualStop) status.copy(justReconnectedMessage = null) else status
                                    }
                                }
                                Log.i(TAG, "Stream reconnected & verified cleanly on attempt #$attempt (downtime=${downtimeThisOutage}ms)")
                                completedLive = true
                            }
                        }
                        if (!completedLive) {
                            disconnectSocketAndLoopsOnly()
                        }
                        return@launch
                    } else {
                        consecutiveReconnectFailures++
                        val safeErr = StreamDiagnosticLogger.sanitize(finalErr ?: "Reconnect attempt failed")
                        val isNetworkError = isNetworkOrConnectFailureMessage(safeErr)
                        val isPipelineFailure = !isNetworkError && (
                            isPipelineStallFailureMessage(safeErr) ||
                                isPipelineStallFailureMessage(initialReason)
                            )
                        if (isPipelineFailure) {
                            consecutivePipelineFailures++
                        } else if (isNetworkError) {
                            consecutivePipelineFailures = 0
                        }
                        updateDiagnostics(immediate = true) { it.copy(lastServerError = safeErr) }
                        StreamDiagnosticLogger.logEvent(
                            "RECONNECT_FAIL",
                            "attempt=$attempt consecutiveFailures=$consecutiveReconnectFailures pipelineFailures=$consecutivePipelineFailures error=$safeErr"
                        )
                        onReconnectFailed?.invoke(safeErr, attempt)
                        disconnectSocketAndLoopsOnly()
                        if (!isManualStop && isPipelineFailure &&
                            consecutivePipelineFailures > 0 &&
                            consecutivePipelineFailures % PIPELINE_RESTART_FAILURE_THRESHOLD == 0
                        ) {
                            StreamDiagnosticLogger.logEvent(
                                "PIPELINE_RESTART",
                                "consecutiveFailures=$consecutivePipelineFailures reason=$safeErr"
                            )
                            try {
                                onPipelineRestartRequired?.invoke()
                            } catch (e: Exception) {
                                Log.w(TAG, "Pipeline restart callback error: ${e.message}")
                            }
                        }
                    }
                }
            } finally {
                if (activeReconnectThreadId == Thread.currentThread().id) {
                    activeReconnectThreadId = -1L
                }
            }
        }
    }

    private fun startRtmpSenderThread(clearQueue: Boolean = true) {
        stopRtmpSenderThread(clearQueue = clearQueue)
        if (clearQueue) {
            waitingForNextKeyframeAfterDrop = false
        }
        isSenderRunning = true
        senderThread = Thread {
            while (isSenderRunning && socket?.isClosed == false) {
                try {
                    val packet: OutgoingPacket? = synchronized(queueLock) {
                        if (sendQueue.isEmpty() && isSenderRunning) {
                            queueLock.wait(100)
                        }
                        if (sendQueue.isNotEmpty()) sendQueue.removeFirst() else null
                    }
                    if (packet == null) continue

                    pacePacketBeforeSend(packet)
                    if (!isSenderRunning) break

                    sendRtmpChunkInternal(packet.csid, packet.messageTypeId, packet.streamId, packet.payload, packet.timestamp)
                    if (packet.isVideo && packet.isKeyframe) {
                        sessionKeyframeWrittenToSocket = true
                        synchronized(queueLock) {
                            setWaitingForNextKeyframeLocked(false)
                        }
                        val kfNowMs = elapsedRealtimeNanosProvider() / 1_000_000L
                        lastKeyframeSocketWriteElapsedMs = kfNowMs
                        continuousVideoDropSinceMs = 0L
                        if (videoRecoverActive) {
                            videoRecoverKeyframeDelivered = true
                            videoRecoverActive = false
                            videoRecoverJob?.cancel()
                            videoRecoverJob = null
                        }
                    }
                    if (!packet.isHeader) {
                        senderPacer.recordPacketSent(packet.timestamp.toLong(), packet.isHeader)
                        updateDiagnostics(immediate = false) {
                            it.copy(
                                sendSpeedRatio = senderPacer.currentSpeedRatio,
                                isSendingFasterThanRealtime = senderPacer.isFasterThanRealtime,
                                realtimeWarningCount = senderPacer.warningCount
                            )
                        }
                    }
                } catch (e: InterruptedException) {
                    if (!isSenderRunning) break
                } catch (e: IOException) {
                    if (isSenderRunning) {
                        Log.w(TAG, "RtmpSenderThread socket write error: ${e.message}")
                        onConnectionLost("Socket write error: ${e.message ?: "disconnected"}")
                    }
                    break
                } catch (e: Exception) {
                    if (isSenderRunning) {
                        Log.w(TAG, "RtmpSenderThread exception: ${e.message}")
                        onConnectionLost("Socket error: ${e.message ?: "disconnected"}")
                    }
                    break
                }
            }
        }.apply {
            name = "RtmpSenderThread"
            start()
        }
    }

    internal fun pacePacketBeforeSend(
        packet: OutgoingPacket,
        isRunning: () -> Boolean = { isSenderRunning },
        sleepFn: (Long) -> Unit = { Thread.sleep(it) }
    ): Boolean {
        val waitStartNs = elapsedRealtimeNanosProvider()
        val waitStartMs = waitStartNs / 1_000_000L
        if (packet.isHeader || awaitingReconnectConfirm || waitStartMs < pacerBypassUntilElapsedMs) {
            pacerWaitStartNs = 0L
            consecutivePacerWaitCaps = 0
            return false
        }
        pacerWaitStartNs = waitStartNs
        var capped = false
        try {
            // 1) Media timestamp vs wall-clock pacing (>300ms ahead -> sleep briefly)
            while (isRunning()) {
                val elapsedWaitMs = ((elapsedRealtimeNanosProvider() - waitStartNs) / 1_000_000L).coerceAtLeast(0L)
                val remainingBudgetMs = MAX_PACKET_PACER_WAIT_MS - elapsedWaitMs
                if (remainingBudgetMs <= 0L) {
                    capped = true
                    break
                }
                val aheadSleepMs = senderPacer.computeAheadSleepMs(packet.timestamp.toLong(), packet.isHeader)
                if (aheadSleepMs <= 0L) break
                sleepFn(minOf(aheadSleepMs, remainingBudgetMs))
            }

            // 2) Token bucket (catch-up capped at 1.3x target bitrate; keyframes & audio bypassed)
            val packetBytes = packet.payload.size
            while (!capped && isRunning()) {
                val elapsedWaitMs = ((elapsedRealtimeNanosProvider() - waitStartNs) / 1_000_000L).coerceAtLeast(0L)
                val remainingBudgetMs = MAX_PACKET_PACER_WAIT_MS - elapsedWaitMs
                if (remainingBudgetMs <= 0L) {
                    capped = true
                    break
                }
                val bucketWaitMs = senderPacer.computeTokenBucketWaitMs(
                    packetBytes = packetBytes,
                    isHeader = packet.isHeader,
                    isVideo = packet.isVideo,
                    isKeyframe = packet.isKeyframe
                )
                if (bucketWaitMs <= 0L) break
                sleepFn(minOf(bucketWaitMs, remainingBudgetMs))
            }

            if (capped) {
                val capsInRow = ++consecutivePacerWaitCaps
                val totalStreak = ++pacerCapStreakForReport
                totalPacerWaitCapCount++
                Log.w(
                    TAG,
                    "pacer wait capped (${MAX_PACKET_PACER_WAIT_MS}ms) x$capsInRow (streak=$totalStreak) for packet ts=${packet.timestamp} bytes=${packet.payload.size} video=${packet.isVideo} key=${packet.isKeyframe}"
                )
                StreamDiagnosticLogger.logEvent(
                    "PACER_WAIT_CAPPED",
                    "pacer wait capped at ${MAX_PACKET_PACER_WAIT_MS}ms x$capsInRow ts=${packet.timestamp} bytes=${packet.payload.size}"
                )
                if (totalStreak > CONSECUTIVE_PACER_CAP_LOG_THRESHOLD) {
                    reportPostReconnectStallOnce(
                        "Pacer wait capped >$CONSECUTIVE_PACER_CAP_LOG_THRESHOLD times consecutively (streak=$totalStreak, queue=$pendingQueueSize)"
                    )
                }
                if (capsInRow > CONSECUTIVE_PACER_CAP_RESET_THRESHOLD) {
                    val resetNowNs = elapsedRealtimeNanosProvider()
                    hardResetPacerTokens(
                        nowNanos = resetNowNs,
                        resetStreamStartTime = false,
                        bypassDurationMs = PACER_CAP_BYPASS_DURATION_MS
                    )
                    Log.w(
                        TAG,
                        "Pacer auto-reset after >$CONSECUTIVE_PACER_CAP_RESET_THRESHOLD consecutive caps -> refilled 2x burst & bypassing pacing for ${PACER_CAP_BYPASS_DURATION_MS}ms"
                    )
                    StreamDiagnosticLogger.logEvent(
                        "PACER_AUTO_BYPASS",
                        "consecutiveCaps=$capsInRow streak=$totalStreak bypassMs=$PACER_CAP_BYPASS_DURATION_MS"
                    )
                }
            } else {
                consecutivePacerWaitCaps = 0
                if (isRunning()) {
                    senderPacer.consumeTokens(
                        packetBytes = packetBytes,
                        isHeader = packet.isHeader,
                        isVideo = packet.isVideo,
                        isKeyframe = packet.isKeyframe
                    )
                }
            }
        } finally {
            pacerWaitStartNs = 0L
        }
        return capped
    }

    private fun stopRtmpSenderThread(clearQueue: Boolean = true) {
        isSenderRunning = false
        pacerWaitStartNs = 0L
        synchronized(queueLock) {
            if (clearQueue) {
                sendQueue.clear()
            }
            queueLock.notifyAll()
        }
        try {
            senderThread?.interrupt()
        } catch (e: Exception) {}
        senderThread = null
    }

    private fun resolveHostAddress(host: String, network: Network? = null): InetAddress {
        return try {
            val addresses = if (network != null) {
                try {
                    network.getAllByName(host)
                } catch (_: Exception) {
                    InetAddress.getAllByName(host)
                }
            } else {
                InetAddress.getAllByName(host)
            }
            val ipv4 = addresses.firstOrNull { it is Inet4Address }
            ipv4 ?: addresses.first()
        } catch (e: Exception) {
            InetAddress.getByName(host)
        }
    }

    private fun parseRtmpEndpoint(url: String): EndpointInfo {
        var clean = url.trim()
        if (!clean.contains("://")) {
            clean = "rtmp://$clean"
        }
        val uri = URI(clean)
        val host = uri.host ?: throw IllegalArgumentException("Invalid host in RTMP URL: $url")
        val isSsl = uri.scheme == "rtmps" || host.contains("rtmps")
        val defaultPort = if (isSsl) 443 else 1935
        val port = if (uri.port != -1) uri.port else defaultPort

        val path = uri.path?.removePrefix("/")?.removeSuffix("/") ?: "live2"
        val appName = if (path.isEmpty()) "live2" else path
        val tcUrl = "${if (isSsl) "rtmps" else "rtmp"}://$host:$port/$appName"

        return EndpointInfo(isSsl, host, port, appName, tcUrl)
    }

    private data class EndpointInfo(
        val isSsl: Boolean,
        val host: String,
        val port: Int,
        val appName: String,
        val tcUrl: String
    )

    private fun parseHostName(url: String): String {
        return try {
            val uri = URI(if (!url.contains("://")) "rtmp://$url" else url)
            uri.host ?: url
        } catch (e: Exception) {
            url
        }
    }

    private fun maskKey(key: String): String {
        if (key.length <= 8) return "****"
        return "${key.take(3)}****${key.takeLast(4)}"
    }

    private fun performHandshake(): Boolean {
        val out = outputStream ?: return false
        val input = inputStream ?: return false

        val c0c1 = ByteArray(1537)
        c0c1[0] = 0x03 // RTMP Version 3
        val ts = (System.currentTimeMillis() / 1000).toInt()
        c0c1[1] = (ts shr 24).toByte()
        c0c1[2] = (ts shr 16).toByte()
        c0c1[3] = (ts shr 8).toByte()
        c0c1[4] = ts.toByte()

        out.write(c0c1)
        out.flush()

        val s0s1 = ByteArray(1537)
        var totalRead = 0
        while (totalRead < 1537) {
            val count = input.read(s0s1, totalRead, 1537 - totalRead)
            if (count < 0) return false
            totalRead += count
        }

        val c2 = ByteArray(1536)
        System.arraycopy(s0s1, 1, c2, 0, 1536)
        out.write(c2)
        out.flush()

        val s2 = ByteArray(1536)
        totalRead = 0
        while (totalRead < 1536) {
            val count = input.read(s2, totalRead, 1536 - totalRead)
            if (count < 0) return false
            totalRead += count
        }

        return true
    }

    fun sendOnMetaData(width: Int, height: Int, fps: Int, videoBitrateKbps: Int, sampleRateHz: Int) {
        lastMetaWidth = width
        lastMetaHeight = height
        lastMetaFps = fps
        lastMetaVideoBitrateKbps = videoBitrateKbps
        lastMetaSampleRateHz = sampleRateHz
        targetBitrateKbps = videoBitrateKbps
        zeroQueueConsecutiveSecs = 0
        if (isReconnectBitrateRecoveryActive || awaitingReconnectConfirm) {
            currentBitrateSettingKbps = minOf(videoBitrateKbps, computeReconnectSafeBitrateKbps(videoBitrateKbps))
            senderPacer.updateTargetBitrate(currentBitrateSettingKbps + targetAudioBitrateKbps)
        } else {
            currentBitrateSettingKbps = videoBitrateKbps
            senderPacer.updateTargetBitrate(videoBitrateKbps + targetAudioBitrateKbps)
        }

        if (!isPublishing) return
        try {
            val bos = java.io.ByteArrayOutputStream()
            bos.write(0x02)
            writeAmfString(bos, "@setDataFrame")
            bos.write(0x02)
            writeAmfString(bos, "onMetaData")

            bos.write(0x08)
            val propsCount = 8
            bos.write((propsCount shr 24) and 0xFF)
            bos.write((propsCount shr 16) and 0xFF)
            bos.write((propsCount shr 8) and 0xFF)
            bos.write(propsCount and 0xFF)

            writeAmfDoubleProp(bos, "width", width.toDouble())
            writeAmfDoubleProp(bos, "height", height.toDouble())
            writeAmfDoubleProp(bos, "framerate", fps.toDouble())
            writeAmfDoubleProp(bos, "videodatarate", videoBitrateKbps.toDouble())
            writeAmfDoubleProp(bos, "videocodecid", 7.0)
            writeAmfDoubleProp(bos, "audiodatarate", 128.0)
            writeAmfDoubleProp(bos, "audiocodecid", 10.0)
            writeAmfDoubleProp(bos, "audiosamplerate", sampleRateHz.toDouble())
            writeAmfDoubleProp(bos, "stereo", 1.0)

            bos.write(0x00)
            bos.write(0x00)
            bos.write(0x09)

            val payload = bos.toByteArray()
            sendRtmpChunk(csid = 4, messageTypeId = 18, streamId = assignedStreamId, payload = payload, timestamp = 0, isHeader = true)
            Log.i(TAG, "Sent @setDataFrame / onMetaData (${width}x${height} @ ${fps}fps, ${videoBitrateKbps}Kbps)")
        } catch (e: Exception) {
            Log.w(TAG, "Error sending onMetaData: ${e.message}")
        }
    }

    private fun sendConnectCommand(appName: String, tcUrl: String) {
        val out = outputStream ?: return
        val chunkSizePacket = byteArrayOf(
            0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x04, 0x01, 0x00, 0x00, 0x00, 0x00,
            ((OUT_CHUNK_SIZE shr 24) and 0xFF).toByte(),
            ((OUT_CHUNK_SIZE shr 16) and 0xFF).toByte(),
            ((OUT_CHUNK_SIZE shr 8) and 0xFF).toByte(),
            (OUT_CHUNK_SIZE and 0xFF).toByte()
        )
        out.write(chunkSizePacket)
        out.flush()

        val connectPayload = buildAmfConnectPayload(appName, tcUrl)
        sendRtmpChunk(csid = 3, messageTypeId = 20, streamId = 0, payload = connectPayload)
    }

    private fun buildAmfConnectPayload(appName: String, tcUrl: String): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        bos.write(0x02)
        writeAmfString(bos, "connect")
        bos.write(0x00)
        bos.write(ByteBuffer.allocate(8).putDouble(1.0).array())

        bos.write(0x03)
        writeAmfObjectProperty(bos, "app", appName)
        writeAmfObjectProperty(bos, "type", "nonprivate")
        writeAmfObjectProperty(bos, "flashVer", "FMLE/3.0 (compatible; ZeroLagStudio/1.0)")
        writeAmfObjectProperty(bos, "tcUrl", tcUrl)
        bos.write(0x00)
        bos.write(0x00)
        bos.write(0x09)

        return bos.toByteArray()
    }

    private fun sendReleaseStream(streamKey: String) {
        val bos = java.io.ByteArrayOutputStream()
        bos.write(0x02)
        writeAmfString(bos, "releaseStream")
        bos.write(0x00)
        bos.write(ByteBuffer.allocate(8).putDouble(2.0).array())
        bos.write(0x05)
        bos.write(0x02)
        writeAmfString(bos, streamKey)
        sendRtmpChunk(csid = 3, messageTypeId = 20, streamId = 0, payload = bos.toByteArray())
    }

    private fun sendFcPublish(streamKey: String) {
        val bos = java.io.ByteArrayOutputStream()
        bos.write(0x02)
        writeAmfString(bos, "FCPublish")
        bos.write(0x00)
        bos.write(ByteBuffer.allocate(8).putDouble(3.0).array())
        bos.write(0x05)
        bos.write(0x02)
        writeAmfString(bos, streamKey)
        sendRtmpChunk(csid = 3, messageTypeId = 20, streamId = 0, payload = bos.toByteArray())
    }

    private var assignedStreamId = 1

    fun setMediaProjectionGranted(granted: Boolean) {
        updateDiagnostics(immediate = true) { it.copy(isMediaProjectionGranted = granted) }
    }

    fun recordCapturedFrame(
        isVirtualDisplayCreated: Boolean,
        callbackCount: Long,
        lastCapturedTimeMs: Long,
        capturedFps: Int,
        blackCount: Long
    ) {
        updateDiagnostics(immediate = false) {
            it.copy(
                isVirtualDisplayCreated = isVirtualDisplayCreated,
                imageReaderCallbackCount = callbackCount,
                lastCapturedFrameTimeMs = lastCapturedTimeMs,
                capturedFps = capturedFps,
                blackFrameCount = blackCount,
                capturedFrames = it.capturedFrames + 1
            )
        }
    }

    fun recordCompositedFrame() {
        updateDiagnostics(immediate = false) { it.copy(compositedFrames = it.compositedFrames + 1) }
    }

    fun updateCompositedFps(fps: Int) {
        updateDiagnostics(immediate = false) { it.copy(compositedFps = fps) }
    }

    fun recordFrameDrop(reason: VideoDropReason? = null) {
        droppedFrameCount++
        when (reason) {
            VideoDropReason.QUEUE_SPAN -> droppedQueueSpanCount++
            VideoDropReason.QUEUE_CAPACITY -> droppedQueueCapacityCount++
            VideoDropReason.WAITING_KEYFRAME -> droppedWaitingKeyframeCount++
            null -> {}
        }
        if (lastReconnectConfirmedAtMs > 0L &&
            _streamState.value == StreamState.LIVE &&
            !isReconnectingLoopActive &&
            !awaitingReconnectConfirm
        ) {
            val nowMs = elapsedRealtimeNanosProvider() / 1_000_000L
            if (continuousVideoDropSinceMs <= 0L) {
                continuousVideoDropSinceMs = nowMs
            }
        }
        updateDiagnostics(immediate = false) { it.copy(frameDropsCount = it.frameDropsCount + 1) }
    }

    private var totalProcTimeMs = 0f
    private var procTimeFrameCount = 0

    fun updateFrameProcTime(procTimeMs: Float) {
        totalProcTimeMs += procTimeMs
        procTimeFrameCount++
        if (procTimeFrameCount >= 30) {
            val avg = totalProcTimeMs / procTimeFrameCount
            val roundedAvg = (Math.round(avg * 10f) / 10f)
            updateDiagnostics(immediate = false) { it.copy(avgFrameProcTimeMs = roundedAvg) }
            totalProcTimeMs = 0f
            procTimeFrameCount = 0
        }
    }

    fun recordEncodedFrame(isKeyframe: Boolean, encodedFps: Int = 0) {
        updateDiagnostics(immediate = false) {
            it.copy(
                encodedFrames = it.encodedFrames + 1,
                encodedFps = if (encodedFps > 0) encodedFps else it.encodedFps,
                keyFrames = if (isKeyframe) it.keyFrames + 1 else it.keyFrames
            )
        }
    }

    private fun sendCreateStream() {
        val bos = java.io.ByteArrayOutputStream()
        bos.write(0x02)
        writeAmfString(bos, "createStream")
        bos.write(0x00)
        bos.write(ByteBuffer.allocate(8).putDouble(4.0).array())
        bos.write(0x05)
        sendRtmpChunk(csid = 3, messageTypeId = 20, streamId = 0, payload = bos.toByteArray())
    }

    private fun sendPublish(streamKey: String) {
        val bos = java.io.ByteArrayOutputStream()
        bos.write(0x02)
        writeAmfString(bos, "publish")
        bos.write(0x00)
        bos.write(ByteBuffer.allocate(8).putDouble(5.0).array())
        bos.write(0x05)
        bos.write(0x02)
        writeAmfString(bos, streamKey)
        bos.write(0x02)
        writeAmfString(bos, "live")
        sendRtmpChunk(csid = 3, messageTypeId = 20, streamId = assignedStreamId, payload = bos.toByteArray())
    }

    private fun sendUserControlPong(pingTimestamp: ByteArray) {
        try {
            val payload = ByteArray(6)
            payload[0] = 0x00
            payload[1] = 0x07
            if (pingTimestamp.size >= 4) {
                System.arraycopy(pingTimestamp, 0, payload, 2, 4)
            }
            sendRtmpChunk(csid = 2, messageTypeId = 4, streamId = 0, payload = payload, isHeader = true)
            Log.d(TAG, "Sent RTMP User Control Pong response to server.")
        } catch (e: Exception) {
            Log.w(TAG, "Error sending RTMP User Control Pong: ${e.message}")
        }
    }

    private class RtmpHeaderInfo(
        var timestamp: Int = 0,
        var messageLength: Int = 0,
        var messageTypeId: Int = 0,
        var messageStreamId: Int = 0
    )

    private fun startRtmpReaderThread() {
        stopRtmpReaderThread()
        isReaderRunning = true
        readerThread = Thread {
            val headers = mutableMapOf<Int, RtmpHeaderInfo>()
            val buffers = mutableMapOf<Int, java.io.ByteArrayOutputStream>()

            val input = inputStream ?: return@Thread

            try {
                while (isReaderRunning && socket?.isClosed == false) {
                    val b0 = try {
                        input.read()
                    } catch (_: SocketTimeoutException) {
                        if (isReaderRunning && publishAccepted && socket?.isClosed == false) continue
                        throw SocketTimeoutException("RTMP read timed out during handshake")
                    }
                    if (b0 == -1) {
                        if (isReaderRunning && publishAccepted) {
                            onConnectionLost("Server disconnected")
                        }
                        break
                    }

                    val fmt = (b0 shr 6) and 0x03
                    val csidBits = b0 and 0x3F
                    val csid = when (csidBits) {
                        0 -> 64 + input.read()
                        1 -> 64 + input.read() + (input.read() shl 8)
                        else -> csidBits
                    }

                    var prevHeader = headers[csid]
                    if (prevHeader == null) {
                        prevHeader = RtmpHeaderInfo()
                        headers[csid] = prevHeader
                    }

                    val header = readMessageHeader(input, fmt, prevHeader)
                    headers[csid] = header

                    var bos = buffers[csid]
                    if (bos == null) {
                        bos = java.io.ByteArrayOutputStream()
                        buffers[csid] = bos
                    }

                    val bytesRemaining = header.messageLength - bos.size()
                    val bytesToRead = Math.min(bytesRemaining, inChunkSize)

                    val chunkBuffer = ByteArray(bytesToRead)
                    var readCount = 0
                    while (readCount < bytesToRead) {
                        val count = input.read(chunkBuffer, readCount, bytesToRead - readCount)
                        if (count < 0) throw java.io.EOFException("Unexpected EOF reading RTMP chunk")
                        readCount += count
                    }

                    bos.write(chunkBuffer, 0, bytesToRead)

                    if (bos.size() == header.messageLength) {
                        val fullPayload = bos.toByteArray()
                        bos.reset()
                        handleRtmpMessage(header.messageTypeId, header.messageStreamId, fullPayload)
                    }
                }
            } catch (e: Exception) {
                if (isReaderRunning) {
                    Log.w(TAG, "RtmpReaderThread exception: ${e.message}")
                    if (publishAccepted && !isManualStop) {
                        onConnectionLost("Socket error: ${e.message ?: "disconnected"}")
                    }
                }
            }
        }.apply {
            name = "RtmpReaderThread"
            start()
        }
    }

    private fun readMessageHeader(input: InputStream, fmt: Int, prev: RtmpHeaderInfo): RtmpHeaderInfo {
        val h = RtmpHeaderInfo(prev.timestamp, prev.messageLength, prev.messageTypeId, prev.messageStreamId)
        when (fmt) {
            0 -> {
                h.timestamp = readInt3(input)
                h.messageLength = readInt3(input)
                h.messageTypeId = input.read()
                h.messageStreamId = readInt4LittleEndian(input)
            }
            1 -> {
                h.timestamp = readInt3(input)
                h.messageLength = readInt3(input)
                h.messageTypeId = input.read()
            }
            2 -> {
                h.timestamp = readInt3(input)
            }
            3 -> {
                // Reuse previous header
            }
        }
        if (h.timestamp == 0xFFFFFF) {
            h.timestamp = readInt4(input)
        }
        return h
    }

    private fun readInt3(input: InputStream): Int {
        val b1 = input.read()
        val b2 = input.read()
        val b3 = input.read()
        return (b1 shl 16) or (b2 shl 8) or b3
    }

    private fun readInt4(input: InputStream): Int {
        val b1 = input.read()
        val b2 = input.read()
        val b3 = input.read()
        val b4 = input.read()
        return (b1 shl 24) or (b2 shl 16) or (b3 shl 8) or b4
    }

    private fun readInt4LittleEndian(input: InputStream): Int {
        val b1 = input.read()
        val b2 = input.read()
        val b3 = input.read()
        val b4 = input.read()
        return b1 or (b2 shl 8) or (b3 shl 16) or (b4 shl 24)
    }

    private fun handleRtmpMessage(messageTypeId: Int, streamId: Int, payload: ByteArray) {
        when (messageTypeId) {
            1 -> {
                if (payload.size >= 4) {
                    val size = ((payload[0].toInt() and 0xFF) shl 24) or
                            ((payload[1].toInt() and 0xFF) shl 16) or
                            ((payload[2].toInt() and 0xFF) shl 8) or
                            (payload[3].toInt() and 0xFF)
                    if (size > 0) {
                        inChunkSize = size
                        Log.i(TAG, "RTMP Server updated inChunkSize to $inChunkSize")
                    }
                }
            }
            4 -> {
                if (payload.size >= 6) {
                    val eventType = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                    if (eventType == 6) {
                        val pingTs = payload.copyOfRange(2, 6)
                        sendUserControlPong(pingTs)
                    }
                }
            }
            20, 17 -> {
                parseAmfCommand(payload)
            }
        }
    }

    private fun parseAmfCommand(payload: ByteArray) {
        try {
            if (payload.isEmpty()) return
            var pos = 0
            // AMF3 packets sometimes prepend a 0x00 format byte
            if (payload[0] == 0.toByte() && payload.size > 2 && payload[1] == 0x02.toByte()) {
                pos = 1
            }

            fun readAmfString(): String? {
                if (pos >= payload.size) return null
                val type = payload[pos++].toInt() and 0xFF
                if (type == 0x02) {
                    if (pos + 2 > payload.size) return null
                    val len = ((payload[pos].toInt() and 0xFF) shl 8) or (payload[pos + 1].toInt() and 0xFF)
                    pos += 2
                    if (pos + len > payload.size) return null
                    val str = String(payload, pos, len, Charsets.UTF_8)
                    pos += len
                    return str
                }
                return null
            }

            fun readAmfNumber(): Double? {
                if (pos >= payload.size) return null
                val type = payload[pos++].toInt() and 0xFF
                if (type == 0x00) {
                    if (pos + 8 > payload.size) return null
                    val num = ByteBuffer.wrap(payload, pos, 8).double
                    pos += 8
                    return num
                }
                return null
            }

            fun skipAmfValue() {
                if (pos >= payload.size) return
                val type = payload[pos++].toInt() and 0xFF
                when (type) {
                    0x00 -> pos += 8
                    0x01 -> pos += 1
                    0x02 -> {
                        if (pos + 2 <= payload.size) {
                            val len = ((payload[pos].toInt() and 0xFF) shl 8) or (payload[pos + 1].toInt() and 0xFF)
                            pos += 2 + len
                        }
                    }
                    0x03 -> {
                        while (pos + 2 < payload.size) {
                            val klen = ((payload[pos].toInt() and 0xFF) shl 8) or (payload[pos + 1].toInt() and 0xFF)
                            pos += 2
                            if (klen == 0 && pos < payload.size && payload[pos].toInt() and 0xFF == 0x09) {
                                pos++
                                break
                            }
                            pos += klen
                            skipAmfValue()
                        }
                    }
                    0x05, 0x06 -> {}
                    0x08 -> {
                        pos += 4
                        while (pos + 2 < payload.size) {
                            val klen = ((payload[pos].toInt() and 0xFF) shl 8) or (payload[pos + 1].toInt() and 0xFF)
                            pos += 2
                            if (klen == 0 && pos < payload.size && payload[pos].toInt() and 0xFF == 0x09) {
                                pos++
                                break
                            }
                            pos += klen
                            skipAmfValue()
                        }
                    }
                    else -> {}
                }
            }

            val commandName = readAmfString() ?: ""
            val transId = readAmfNumber() ?: 0.0
            Log.d(TAG, "AMF Command received: '$commandName', transId: $transId")

            when (commandName) {
                "_result" -> {
                    when (transId.toInt()) {
                        1 -> {
                            connectAccepted = true
                            _diagnostics.update { it.copy(connectAccepted = true) }
                            connectLatch?.countDown()
                            Log.i(TAG, "RTMP connect accepted (transId=1)")
                        }
                        4 -> {
                            skipAmfValue() // command object / null
                            val streamIdNum = readAmfNumber()
                            val newStreamId = streamIdNum?.toInt() ?: 1
                            assignedStreamId = if (newStreamId > 0) newStreamId else 1
                            createStreamAccepted = true
                            _diagnostics.update { it.copy(createStreamAccepted = true, assignedStreamId = assignedStreamId) }
                            createStreamLatch?.countDown()
                            Log.i(TAG, "RTMP createStream accepted (transId=4), assignedStreamId=$assignedStreamId")
                        }
                        2, 3 -> {
                            Log.d(TAG, "Ignoring _result for releaseStream/FCPublish (transId=${transId.toInt()})")
                        }
                        else -> {
                            Log.d(TAG, "Received _result for unhandled transId: $transId")
                        }
                    }
                }
                "onStatus" -> {
                    val fullPayloadStr = String(payload, Charsets.ISO_8859_1)
                    if (fullPayloadStr.contains("NetStream.Publish.Start")) {
                        publishAccepted = true
                        _diagnostics.update { it.copy(publishAccepted = true) }
                        publishLatch?.countDown()
                    } else if (fullPayloadStr.contains("NetStream.Publish.UnpublishSuccess") ||
                        fullPayloadStr.contains("NetConnection.Connect.Closed") ||
                        fullPayloadStr.contains("NetStream.Failed")
                    ) {
                        if (publishAccepted && !isManualStop) {
                            onConnectionLost("Server disconnected")
                        }
                    } else if (fullPayloadStr.contains("NetStream.Publish.BadName") ||
                        fullPayloadStr.contains("NetStream.Publish.Denied") ||
                        fullPayloadStr.contains("NetStream.Publish.Rejected") ||
                        fullPayloadStr.contains("NetStream.Publish.Failed") ||
                        fullPayloadStr.contains("NetConnection.Connect.Rejected")
                    ) {
                        publishAccepted = false
                        serverErrorMsg = "Server rejected publish request: invalid stream key or permission denied"
                        publishLatch?.countDown()
                    }
                }
                "_error" -> {
                    serverErrorMsg = "Server returned _error response"
                    if (transId.toInt() == 1) {
                        connectAccepted = false
                        connectLatch?.countDown()
                    } else if (transId.toInt() == 4) {
                        createStreamAccepted = false
                        createStreamLatch?.countDown()
                    } else {
                        publishAccepted = false
                        publishLatch?.countDown()
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "AMF Command parse exception: ${e.message}")
        }
    }

    private fun stopRtmpReaderThread() {
        isReaderRunning = false
        try {
            readerThread?.interrupt()
        } catch (e: Exception) {}
        readerThread = null
    }

    fun sendAvcHeader(sps: ByteArray, pps: ByteArray) {
        savedSps = sps
        savedPps = pps
        if (isManualStop || !isPublishing) return
        try {
            val header = flvMuxer.createAvcSequenceHeader(sps, pps)
            sendRtmpChunk(csid = 6, messageTypeId = 9, streamId = assignedStreamId, payload = header, timestamp = 0, isHeader = true)
            hasSentAvcHeader = true
            _diagnostics.update { it.copy(avcHeaderSent = true) }
            Log.i(TAG, "AVC Sequence Header (SPS/PPS ${sps.size}+${pps.size} bytes) successfully sent to RTMP server!")
        } catch (e: Exception) {
            Log.e(TAG, "Error sending AVC Sequence Header: ${e.message}")
        }
    }

    fun sendAacHeader(sampleRateHz: Int, channelCount: Int) {
        savedSampleRateHz = sampleRateHz
        savedChannelCount = channelCount
        if (isManualStop || !isPublishing) return
        try {
            val header = flvMuxer.createAacAudioHeader(sampleRateHz, channelCount)
            sendRtmpChunk(csid = 4, messageTypeId = 8, streamId = assignedStreamId, payload = header, timestamp = 0, isHeader = true)
            hasSentAacHeader = true
            _diagnostics.update { it.copy(aacHeaderSent = true) }
            Log.i(TAG, "AAC Audio Sequence Header ($sampleRateHz Hz, $channelCount ch) successfully sent to RTMP server!")
        } catch (e: Exception) {
            Log.e(TAG, "Error sending AAC Sequence Header: ${e.message}")
        }
    }

    fun sendVideoData(videoPacket: ByteArray, timestampMs: Long, isKeyframe: Boolean) {
        if (isManualStop) return
        if (!awaitingReconnectConfirm && (isReconnectingLoopActive || _streamState.value == StreamState.RECONNECTING)) {
            val flvPacket = flvMuxer.createAvcNaluPacket(videoPacket, isKeyframe)
            if (isKeyframe) {
                lastKeyframeSizeBytes = flvPacket.size.toLong()
            }
            bufferPacketDuringReconnect(
                OutgoingPacket(
                    csid = 6,
                    messageTypeId = 9,
                    streamId = assignedStreamId,
                    payload = flvPacket,
                    timestamp = timestampMs.toInt(),
                    isKeyframe = isKeyframe,
                    isVideo = true,
                    isHeader = false
                )
            )
            return
        }
        if (!isPublishing) return
        try {
            if (lastEnqueuedVideoPtsMs >= 0L && timestampMs < lastEnqueuedVideoPtsMs) {
                Log.w(TAG, "Video PTS backward step detected before RTMP send: $timestampMs < $lastEnqueuedVideoPtsMs")
            }
            lastEnqueuedVideoPtsMs = maxOf(lastEnqueuedVideoPtsMs, timestampMs)

            if (!hasSentAvcHeader) {
                val sps = savedSps
                val pps = savedPps
                if (sps != null && pps != null) {
                    sendAvcHeader(sps, pps)
                }
            }

            if (isKeyframe && !hasSentFirstKeyframe) {
                hasSentFirstKeyframe = true
                updateDiagnostics(immediate = true) { it.copy(firstKeyframeSent = true) }
                Log.i(TAG, "First Video Keyframe sent to RTMP server!")
            }

            val flvPacket = flvMuxer.createAvcNaluPacket(videoPacket, isKeyframe)
            if (isKeyframe) {
                lastKeyframeSizeBytes = flvPacket.size.toLong()
            }
            sendRtmpChunk(
                csid = 6,
                messageTypeId = 9,
                streamId = assignedStreamId,
                payload = flvPacket,
                timestamp = timestampMs.toInt(),
                isKeyframe = isKeyframe,
                isVideo = true
            )
            frameCount++

            updateDiagnostics(immediate = false) {
                it.copy(
                    videoPacketsSent = it.videoPacketsSent + 1,
                    videoBytesSent = it.videoBytesSent + flvPacket.size,
                    lastVideoTimestampMs = timestampMs
                )
            }

            if (_streamState.value != StreamState.LIVE &&
                _streamState.value != StreamState.PAUSED &&
                _streamState.value != StreamState.STALLED &&
                !isManualStop &&
                !isReconnectingLoopActive &&
                !awaitingReconnectConfirm &&
                hasSentFirstKeyframe &&
                hasSentAvcHeader
            ) {
                _streamState.value = if (isPausedProvider()) StreamState.PAUSED else StreamState.LIVE
                Log.i(TAG, "🔴 BROADCASTING LIVE CONFIRMED: Keyframe and media packets active!")
            }
        } catch (e: Exception) {
            droppedFrameCount++
            Log.w(TAG, "Dropped video frame write error: ${e.message}")
        }
    }

    fun sendAudioData(audioData: ByteArray, timestampMs: Long) {
        if (isManualStop) return
        if (!awaitingReconnectConfirm && (isReconnectingLoopActive || _streamState.value == StreamState.RECONNECTING)) {
            val flvPacket = flvMuxer.createAacAudioPacket(audioData)
            bufferPacketDuringReconnect(
                OutgoingPacket(
                    csid = 4,
                    messageTypeId = 8,
                    streamId = assignedStreamId,
                    payload = flvPacket,
                    timestamp = timestampMs.toInt(),
                    isKeyframe = false,
                    isVideo = false,
                    isHeader = false
                )
            )
            return
        }
        if (!isPublishing) return
        try {
            if (lastEnqueuedAudioPtsMs >= 0L && timestampMs < lastEnqueuedAudioPtsMs) {
                Log.w(TAG, "Audio PTS backward step detected before RTMP send: $timestampMs < $lastEnqueuedAudioPtsMs")
            }
            lastEnqueuedAudioPtsMs = maxOf(lastEnqueuedAudioPtsMs, timestampMs)

            if (!hasSentAacHeader && savedSampleRateHz > 0) {
                sendAacHeader(savedSampleRateHz, savedChannelCount)
            }

            val flvPacket = flvMuxer.createAacAudioPacket(audioData)
            lastEnqueuedAudioWallMs = elapsedRealtimeNanosProvider() / 1_000_000L
            sendRtmpChunk(
                csid = 4,
                messageTypeId = 8,
                streamId = assignedStreamId,
                payload = flvPacket,
                timestamp = timestampMs.toInt(),
                isHeader = false
            )

            updateDiagnostics(immediate = false) {
                it.copy(
                    audioPacketsSent = it.audioPacketsSent + 1,
                    audioBytesSent = it.audioBytesSent + flvPacket.size,
                    lastAudioTimestampMs = timestampMs
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Audio frame write error: ${e.message}")
        }
    }

    private fun moveSendQueueToReconnectBuffer() {
        synchronized(queueLock) {
            for (pkt in sendQueue) {
                if (!pkt.isHeader) {
                    reconnectBuffer.addLast(pkt)
                }
            }
            sendQueue.clear()
            trimReconnectBufferLocked()
        }
    }

    internal fun bufferPacketDuringReconnect(packet: OutgoingPacket) {
        if (packet.isHeader) return
        synchronized(queueLock) {
            reconnectBuffer.addLast(packet)
            trimReconnectBufferLocked()
        }
    }

    private fun trimReconnectBufferLocked() {
        if (reconnectBuffer.isEmpty()) return
        val maxTs = reconnectBuffer.maxOf { it.timestamp.toLong() }
        // 1. Keep at most last 3 seconds of media time
        while (reconnectBuffer.isNotEmpty() && (maxTs - reconnectBuffer.first().timestamp.toLong()) > RECONNECT_BUFFER_MAX_SPAN_MS) {
            val removed = reconnectBuffer.removeFirst()
            if (removed.isVideo) recordFrameDrop(VideoDropReason.QUEUE_SPAN)
        }
        // 2. Keep bounded capacity
        while (reconnectBuffer.size > SEND_QUEUE_CAPACITY) {
            val removed = reconnectBuffer.removeFirst()
            if (removed.isVideo) recordFrameDrop(VideoDropReason.QUEUE_CAPACITY)
        }
        // 3. Retained video MUST start from a keyframe; drop orphaned non-key video frames
        val firstKeyframePos = reconnectBuffer.indexOfFirst { it.isVideo && it.isKeyframe }
        val iter = reconnectBuffer.iterator()
        var idx = 0
        while (iter.hasNext()) {
            val pkt = iter.next()
            if (pkt.isVideo && (firstKeyframePos < 0 || idx < firstKeyframePos)) {
                iter.remove()
                recordFrameDrop(VideoDropReason.WAITING_KEYFRAME)
            }
            idx++
        }
    }

    internal fun drainReconnectBufferSnapshotForTest(): List<OutgoingPacket> {
        return synchronized(queueLock) { reconnectBuffer.toList() }
    }

    internal fun simulateReconnectFlushForTest() {
        completeReconnectPublishSetup(sendHeadersOnSocket = false)
    }

    private fun triggerCongestionAbrLocked(nowMs: Long = elapsedRealtimeNanosProvider() / 1_000_000L) {
        if (_streamState.value == StreamState.PAUSED || isPausedProvider()) return
        zeroQueueConsecutiveSecs = 0
        if (nowMs - lastAbrStepDownElapsedMs < ABR_STEP_DOWN_COOLDOWN_MS) return
        val sixtyPct = (targetBitrateKbps * 0.6f).roundToInt().coerceAtLeast(300)
        val fortyMin = (targetBitrateKbps * 0.4f).roundToInt().coerceAtLeast(300)
        val nextBitrate = when {
            currentBitrateSettingKbps > sixtyPct -> sixtyPct
            currentBitrateSettingKbps > fortyMin -> fortyMin
            else -> currentBitrateSettingKbps
        }
        if (nextBitrate < currentBitrateSettingKbps) {
            currentBitrateSettingKbps = nextBitrate
            lastAbrStepDownElapsedMs = nowMs
            senderPacer.updateTargetBitrate(currentBitrateSettingKbps + targetAudioBitrateKbps)
            Log.w(TAG, "Queue congestion (>2s media). Adaptive bitrate lowered immediately to $currentBitrateSettingKbps Kbps (target=$targetBitrateKbps Kbps)")
            onBitrateAdjusted?.invoke(currentBitrateSettingKbps)
        }
    }

    internal fun evaluateAbrOnStatsTick(
        queueSpanMs: Long,
        qSize: Int,
        nowMs: Long = elapsedRealtimeNanosProvider() / 1_000_000L
    ): Int {
        if (_streamState.value == StreamState.PAUSED || isPausedProvider()) {
            zeroQueueConsecutiveSecs = 0
            return currentBitrateSettingKbps
        }
        if (awaitingReconnectConfirm || (isReconnectBitrateRecoveryActive && lastReconnectConfirmedAtMs <= 0L)) {
            zeroQueueConsecutiveSecs = 0
            return currentBitrateSettingKbps
        }
        if (isReconnectBitrateRecoveryActive && lastReconnectConfirmedAtMs > 0L) {
            val sinceConfirmMs = (nowMs - lastReconnectConfirmedAtMs).coerceAtLeast(0L)
            if (sinceConfirmMs < RECONNECT_BITRATE_HOLD_AFTER_CONFIRM_MS) {
                zeroQueueConsecutiveSecs = 0
                if (queueSpanMs > MAX_QUEUE_SPAN_MS || qSize > 15) {
                    triggerCongestionAbrLocked(nowMs)
                }
                return currentBitrateSettingKbps
            }
            if (queueSpanMs > MAX_QUEUE_SPAN_MS || qSize >= 15) {
                lastReconnectRampStepAtMs = nowMs
                zeroQueueConsecutiveSecs = 0
                if (queueSpanMs > MAX_QUEUE_SPAN_MS || qSize > 15) {
                    triggerCongestionAbrLocked(nowMs)
                }
                return currentBitrateSettingKbps
            }
            if (currentBitrateSettingKbps < targetBitrateKbps) {
                val readyForStep = lastReconnectRampStepAtMs <= 0L ||
                    (nowMs - lastReconnectRampStepAtMs) >= RECONNECT_BITRATE_RAMP_INTERVAL_MS
                if (readyForStep) {
                    lastReconnectRampStepAtMs = nowMs
                    val stepped = (currentBitrateSettingKbps * (1f + RECONNECT_BITRATE_RAMP_STEP_RATIO)).roundToInt()
                        .coerceAtLeast(currentBitrateSettingKbps + 1)
                        .coerceAtMost(targetBitrateKbps)
                    currentBitrateSettingKbps = stepped
                    senderPacer.updateTargetBitrate(currentBitrateSettingKbps + targetAudioBitrateKbps)
                    Log.i(TAG, "Post-reconnect ABR ramp +15% to ${currentBitrateSettingKbps}Kbps (target=${targetBitrateKbps}Kbps, qSize=$qSize)")
                    onBitrateAdjusted?.invoke(currentBitrateSettingKbps)
                }
            }
            if (currentBitrateSettingKbps >= targetBitrateKbps) {
                isReconnectBitrateRecoveryActive = false
            }
            return currentBitrateSettingKbps
        }
        if (queueSpanMs > MAX_QUEUE_SPAN_MS || qSize > 15) {
            triggerCongestionAbrLocked(nowMs)
        } else if (qSize == 0) {
            zeroQueueConsecutiveSecs++
            if (zeroQueueConsecutiveSecs >= ABR_RECOVERY_INTERVAL_SECS && currentBitrateSettingKbps < targetBitrateKbps) {
                zeroQueueConsecutiveSecs = 0
                currentBitrateSettingKbps = (currentBitrateSettingKbps * 1.1f).roundToInt().coerceAtMost(targetBitrateKbps)
                senderPacer.updateTargetBitrate(currentBitrateSettingKbps + targetAudioBitrateKbps)
                Log.i(TAG, "Network clear for ${ABR_RECOVERY_INTERVAL_SECS}s. Dynamic ABR restoring bitrate +10% to $currentBitrateSettingKbps Kbps")
                onBitrateAdjusted?.invoke(currentBitrateSettingKbps)
            }
        } else {
            zeroQueueConsecutiveSecs = 0
        }
        return currentBitrateSettingKbps
    }

    private fun setWaitingForNextKeyframeLocked(waiting: Boolean, nowMs: Long = elapsedRealtimeNanosProvider() / 1_000_000L) {
        if (waiting && !waitingForNextKeyframeAfterDrop) {
            waitingForKeyframeSinceMs = nowMs
            lastKeyframeRetryReqMs = 0L
        } else if (!waiting) {
            waitingForKeyframeSinceMs = 0L
            lastKeyframeRetryReqMs = 0L
        }
        waitingForNextKeyframeAfterDrop = waiting
    }

    internal fun enqueueOutgoingPacket(packet: OutgoingPacket): Boolean {
        synchronized(queueLock) {
            if (packet.isHeader) {
                if (sendQueue.size >= SEND_QUEUE_CAPACITY) {
                    val idx = sendQueue.indexOfFirst { !it.isHeader && it.isVideo && !it.isKeyframe }
                    if (idx >= 0) {
                        sendQueue.removeAt(idx)
                        setWaitingForNextKeyframeLocked(true)
                        recordFrameDrop(VideoDropReason.QUEUE_CAPACITY)
                    }
                }
                sendQueue.addLast(packet)
                queueLock.notifyAll()
                return true
            }

            if (packet.isVideo && waitingForNextKeyframeAfterDrop) {
                if (packet.isKeyframe) {
                    setWaitingForNextKeyframeLocked(false)
                    continuousVideoDropSinceMs = 0L
                    Log.i(TAG, "Keyframe received after congestion drop. Resuming video packet transmission.")
                } else {
                    recordFrameDrop(VideoDropReason.WAITING_KEYFRAME)
                    return false
                }
            }

            // Compute media timestamp span across queued packets + incoming packet
            var minMediaTs = packet.timestamp.toLong()
            var maxMediaTs = packet.timestamp.toLong()
            for (queued in sendQueue) {
                if (!queued.isHeader) {
                    val ts = queued.timestamp.toLong()
                    if (ts < minMediaTs) minMediaTs = ts
                    if (ts > maxMediaTs) maxMediaTs = ts
                }
            }

            val spanMs = maxMediaTs - minMediaTs
            if (spanMs > MAX_QUEUE_SPAN_MS || sendQueue.size >= SEND_QUEUE_CAPACITY) {
                triggerCongestionAbrLocked()
                val dropReason = if (spanMs > MAX_QUEUE_SPAN_MS) {
                    VideoDropReason.QUEUE_SPAN
                } else {
                    VideoDropReason.QUEUE_CAPACITY
                }
                var droppedVideo = 0
                var droppedStaleAudio = 0
                val iter = sendQueue.iterator()
                while (iter.hasNext()) {
                    val queued = iter.next()
                    if (queued.isHeader) continue
                    val ageMs = maxMediaTs - queued.timestamp.toLong()
                    if (queued.isVideo && (!queued.isKeyframe || ageMs > MAX_QUEUE_SPAN_MS)) {
                        iter.remove()
                        droppedVideo++
                        recordFrameDrop(dropReason)
                    } else if (!queued.isVideo && ageMs > STALE_AUDIO_MAX_AGE_MS) {
                        iter.remove()
                        droppedStaleAudio++
                    }
                }
                if (droppedVideo > 0) {
                    setWaitingForNextKeyframeLocked(true)
                    Log.w(TAG, "Send queue span ${spanMs}ms > ${MAX_QUEUE_SPAN_MS}ms. Dropped $droppedVideo non-key video frames (waiting for keyframe). Stale audio skipped=$droppedStaleAudio.")
                } else if (droppedStaleAudio > 0) {
                    Log.w(TAG, "Send queue span ${spanMs}ms > ${MAX_QUEUE_SPAN_MS}ms. Skipped $droppedStaleAudio stale audio packets (>2s).")
                }

                if (packet.isVideo && !packet.isKeyframe && waitingForNextKeyframeAfterDrop) {
                    recordFrameDrop(VideoDropReason.WAITING_KEYFRAME)
                    return false
                }
                if (!packet.isVideo && (maxMediaTs - packet.timestamp.toLong()) > STALE_AUDIO_MAX_AGE_MS) {
                    return false
                }
            }

            if (sendQueue.size >= SEND_QUEUE_CAPACITY) {
                if (packet.isVideo && !packet.isKeyframe) {
                    setWaitingForNextKeyframeLocked(true)
                    recordFrameDrop(VideoDropReason.QUEUE_CAPACITY)
                    return false
                }
                val nonKeyIdx = sendQueue.indexOfFirst { !it.isHeader && it.isVideo && !it.isKeyframe }
                if (nonKeyIdx >= 0) {
                    sendQueue.removeAt(nonKeyIdx)
                    setWaitingForNextKeyframeLocked(true)
                    recordFrameDrop(VideoDropReason.QUEUE_CAPACITY)
                } else if (packet.isVideo) {
                    setWaitingForNextKeyframeLocked(true)
                    recordFrameDrop(VideoDropReason.QUEUE_CAPACITY)
                    return false
                }
            }

            if (packet.isVideo) {
                continuousVideoDropSinceMs = 0L
            } else {
                lastEnqueuedAudioWallMs = elapsedRealtimeNanosProvider() / 1_000_000L
            }
            sendQueue.addLast(packet)
            queueLock.notifyAll()
            return true
        }
    }

    internal fun drainQueueSnapshotForTest(): List<OutgoingPacket> {
        return synchronized(queueLock) { sendQueue.toList() }
    }

    private fun sendRtmpChunk(
        csid: Int,
        messageTypeId: Int,
        streamId: Int,
        payload: ByteArray,
        timestamp: Int = 0,
        isKeyframe: Boolean = false,
        isVideo: Boolean = false,
        isHeader: Boolean = false
    ) {
        totalEnqueuedBytes += payload.size.toLong()
        if (!isSenderRunning) {
            if (!isHeader && isVideo && waitingForNextKeyframeAfterDrop) {
                if (isKeyframe) {
                    synchronized(queueLock) {
                        setWaitingForNextKeyframeLocked(false)
                    }
                    Log.i(TAG, "Keyframe received after congestion drop. Resuming direct video packet transmission.")
                } else {
                    recordFrameDrop(VideoDropReason.WAITING_KEYFRAME)
                    return
                }
            }
            sendRtmpChunkInternal(csid, messageTypeId, streamId, payload, timestamp)
            if (isVideo) {
                continuousVideoDropSinceMs = 0L
                if (isKeyframe) {
                    sessionKeyframeWrittenToSocket = true
                    val kfNowMs = elapsedRealtimeNanosProvider() / 1_000_000L
                    lastKeyframeSocketWriteElapsedMs = kfNowMs
                    if (videoRecoverActive) {
                        videoRecoverKeyframeDelivered = true
                        videoRecoverActive = false
                        videoRecoverJob?.cancel()
                        videoRecoverJob = null
                    }
                }
            }
            if (!isHeader) {
                senderPacer.recordPacketSent(timestamp.toLong(), isHeader)
                updateDiagnostics(immediate = false) {
                    it.copy(
                        sendSpeedRatio = senderPacer.currentSpeedRatio,
                        isSendingFasterThanRealtime = senderPacer.isFasterThanRealtime,
                        realtimeWarningCount = senderPacer.warningCount
                    )
                }
            }
            return
        }

        val packet = OutgoingPacket(csid, messageTypeId, streamId, payload, timestamp, isKeyframe, isVideo, isHeader)
        enqueueOutgoingPacket(packet)
    }

    private fun sendRtmpChunkInternal(
        csid: Int,
        messageTypeId: Int,
        streamId: Int,
        payload: ByteArray,
        timestamp: Int = 0
    ) {
        synchronized(this) {
            val out = outputStream ?: return
            writeInProgressStartNs = elapsedRealtimeNanosProvider()
            try {
            val len = payload.size

            val state = outChunkStates.getOrPut(csid) { ChunkStreamState() }

            val fmt: Int
            val delta: Int

            if (!state.hasSentChunk || streamId != state.lastMessageStreamId || timestamp < state.lastTimestamp) {
                fmt = 0
                delta = timestamp
            } else {
                delta = timestamp - state.lastTimestamp
                if (len != state.lastMessageLength || messageTypeId != state.lastMessageTypeId) {
                    fmt = 1
                } else if (delta != state.lastTimestampDelta) {
                    fmt = 2
                } else {
                    fmt = 3
                }
            }

            state.lastTimestamp = timestamp
            state.lastTimestampDelta = delta
            state.lastMessageLength = len
            state.lastMessageTypeId = messageTypeId
            state.lastMessageStreamId = streamId
            state.hasSentChunk = true

            val isExtendedTs = delta >= 0xFFFFFF || timestamp >= 0xFFFFFF
            val headerTsField = if (isExtendedTs) 0xFFFFFF else delta

            val b0 = ((fmt shl 6) or (csid and 0x3F)).toByte()

            var writtenBytes = 0L
            when (fmt) {
                0 -> {
                    val header = ByteArray(12)
                    header[0] = b0
                    header[1] = (headerTsField shr 16).toByte()
                    header[2] = (headerTsField shr 8).toByte()
                    header[3] = headerTsField.toByte()

                    header[4] = (len shr 16).toByte()
                    header[5] = (len shr 8).toByte()
                    header[6] = len.toByte()

                    header[7] = messageTypeId.toByte()

                    header[8] = streamId.toByte()
                    header[9] = (streamId shr 8).toByte()
                    header[10] = (streamId shr 16).toByte()
                    header[11] = (streamId shr 24).toByte()

                    out.write(header)
                    writtenBytes += 12L
                }
                1 -> {
                    val header = ByteArray(8)
                    header[0] = b0
                    header[1] = (headerTsField shr 16).toByte()
                    header[2] = (headerTsField shr 8).toByte()
                    header[3] = headerTsField.toByte()

                    header[4] = (len shr 16).toByte()
                    header[5] = (len shr 8).toByte()
                    header[6] = len.toByte()

                    header[7] = messageTypeId.toByte()

                    out.write(header)
                    writtenBytes += 8L
                }
                2 -> {
                    val header = ByteArray(4)
                    header[0] = b0
                    header[1] = (headerTsField shr 16).toByte()
                    header[2] = (headerTsField shr 8).toByte()
                    header[3] = headerTsField.toByte()

                    out.write(header)
                    writtenBytes += 4L
                }
                3 -> {
                    out.write(b0.toInt())
                    writtenBytes += 1L
                }
            }

            if (isExtendedTs) {
                val extTsBytes = ByteArray(4)
                extTsBytes[0] = (delta shr 24).toByte()
                extTsBytes[1] = (delta shr 16).toByte()
                extTsBytes[2] = (delta shr 8).toByte()
                extTsBytes[3] = delta.toByte()
                out.write(extTsBytes)
                writtenBytes += 4L
            }

            var pos = 0
            while (pos < len) {
                val count = Math.min(OUT_CHUNK_SIZE, len - pos)
                out.write(payload, pos, count)
                writtenBytes += count.toLong()
                pos += count
                if (pos < len) {
                    val contByte = (3 shl 6) or (csid and 0x3F)
                    out.write(contByte)
                    writtenBytes += 1L
                    if (isExtendedTs) {
                        val extTsBytes = ByteArray(4)
                        extTsBytes[0] = (delta shr 24).toByte()
                        extTsBytes[1] = (delta shr 16).toByte()
                        extTsBytes[2] = (delta shr 8).toByte()
                        extTsBytes[3] = delta.toByte()
                        out.write(extTsBytes)
                        writtenBytes += 4L
                    }
                }
            }
            out.flush()
            actualSocketBytesSent += writtenBytes
            totalBytesSent += writtenBytes
            val nowWriteMs = elapsedRealtimeNanosProvider() / 1_000_000L
            if (messageTypeId == 9) {
                actualSocketVideoBytesSent += writtenBytes
                lastLiveVideoWriteElapsedMs = nowWriteMs
            } else if (messageTypeId == 8) {
                actualSocketAudioBytesSent += writtenBytes
                lastLiveAudioWriteElapsedMs = nowWriteMs
            }
            } finally {
                writeInProgressStartNs = 0L
            }
        }
    }

    private fun writeAmfString(bos: java.io.ByteArrayOutputStream, str: String) {
        val bytes = str.toByteArray(Charsets.UTF_8)
        bos.write((bytes.size shr 8) and 0xFF)
        bos.write(bytes.size and 0xFF)
        bos.write(bytes)
    }

    private fun writeAmfObjectProperty(bos: java.io.ByteArrayOutputStream, key: String, value: String) {
        writeAmfString(bos, key)
        bos.write(0x02)
        writeAmfString(bos, value)
    }

    private fun writeAmfDoubleProp(bos: java.io.ByteArrayOutputStream, key: String, value: Double) {
        writeAmfString(bos, key)
        bos.write(0x00)
        bos.write(ByteBuffer.allocate(8).putDouble(value).array())
    }

    internal fun evaluateStatsWatchdogsTick(
        nowMs: Long = elapsedRealtimeNanosProvider() / 1_000_000L,
        qSize: Int = pendingQueueSize,
        videoBitrateKbpsOverride: Int? = null
    ): WatchdogAction {
        if (!isPublishing || isReconnectingLoopActive) return WatchdogAction.NONE

        // 1) Keyframe wait timeout: request keyframe every 1s while waiting; force reconnect at 6s.
        //    Suppressed while awaitingReconnectConfirm == true (reconnect confirm loop manages retries & timeout).
        if (waitingForNextKeyframeAfterDrop) {
            if (awaitingReconnectConfirm) {
                waitingForKeyframeSinceMs = nowMs
            } else {
                if (waitingForKeyframeSinceMs <= 0L) {
                    waitingForKeyframeSinceMs = nowMs
                }
                if (nowMs - lastKeyframeRetryReqMs >= KEYFRAME_RETRY_INTERVAL_MS) {
                    lastKeyframeRetryReqMs = nowMs
                    onRequestKeyframe?.invoke()
                }
                if (nowMs - waitingForKeyframeSinceMs >= KEYFRAME_WAIT_TIMEOUT_MS) {
                    Log.w(TAG, "Waiting for keyframe timed out after ${nowMs - waitingForKeyframeSinceMs}ms -> triggering reconnect")
                    StreamDiagnosticLogger.logEvent(
                        "WATCHDOG_TRIGGER",
                        "Keyframe timeout waitedMs=${nowMs - waitingForKeyframeSinceMs}"
                    )
                    setWaitingForNextKeyframeLocked(false, nowMs)
                    closeSocketCleanly(socket)
                    onConnectionLost("Keyframe timeout")
                    return WatchdogAction.RECONNECT_KEYFRAME_TIMEOUT
                }
            }
        }

        // 2) Socket send-progress watchdog: never keep LIVE state when socket bytes haven't increased for 6s
        val curSocketBytes = actualSocketBytesSent
        val isActivelySendingOrStuck = qSize > 0 || writeInProgressStartNs > 0L || pacerWaitStartNs > 0L
        if (watchedSocketBytes < 0L || watchedSocketProgressAtMs <= 0L) {
            watchedSocketBytes = curSocketBytes
            watchedSocketProgressAtMs = nowMs
        } else if (curSocketBytes > watchedSocketBytes) {
            watchedSocketBytes = curSocketBytes
            watchedSocketProgressAtMs = nowMs
            if (_streamState.value == StreamState.STALLED && !isManualStop && !isReconnectingLoopActive && !awaitingReconnectConfirm) {
                _streamState.value = if (isPausedProvider()) StreamState.PAUSED else StreamState.LIVE
            }
        } else if (!awaitingReconnectConfirm && (nowMs - watchedSocketProgressAtMs) >= NO_SEND_PROGRESS_TIMEOUT_MS) {
            val stalledMs = nowMs - watchedSocketProgressAtMs
            if (_streamState.value == StreamState.LIVE || _streamState.value == StreamState.PAUSED) {
                _streamState.value = StreamState.STALLED
            }
            if (isActivelySendingOrStuck) {
                val stuckInPacer = pacerWaitStartNs > 0L
                val reason = if (stuckInPacer) "sender stuck in pacer" else "No send progress"
                Log.w(TAG, "Watchdog ($reason) for ${stalledMs}ms (queue=$qSize, writeInProgress=${writeInProgressStartNs > 0L}, pacerWait=${pacerWaitStartNs > 0L}) -> closing socket & reconnecting")
                StreamDiagnosticLogger.logEvent(
                    "WATCHDOG_TRIGGER",
                    "$reason stalledMs=$stalledMs queue=$qSize bytes=$curSocketBytes"
                )
                watchedSocketProgressAtMs = nowMs
                closeSocketCleanly(socket)
                onConnectionLost(reason)
                return WatchdogAction.RECONNECT_NO_SEND_PROGRESS
            }
        }

        // 3) Post-reconnect low video bitrate stall detection -> persist snapshot into Section H
        if (lastReconnectConfirmedAtMs > 0L &&
            _streamState.value == StreamState.LIVE &&
            !isPausedProvider() &&
            !awaitingReconnectConfirm
        ) {
            val effectiveVideoKbps = videoBitrateKbpsOverride ?: lastVideoBitrateKbps
            if (effectiveVideoKbps < POST_RECONNECT_LOW_BITRATE_THRESHOLD_KBPS) {
                if (postReconnectLowBitrateSinceMs <= 0L) {
                    postReconnectLowBitrateSinceMs = nowMs
                } else if ((nowMs - postReconnectLowBitrateSinceMs) >= POST_RECONNECT_LOW_BITRATE_TIMEOUT_MS) {
                    reportPostReconnectStallOnce(
                        "Post-reconnect video stall: video bitrate ${effectiveVideoKbps}kbps (<${POST_RECONNECT_LOW_BITRATE_THRESHOLD_KBPS}kbps) for ${(nowMs - postReconnectLowBitrateSinceMs) / 1000L}s (queue=$qSize, pacerCaps=$pacerCapStreakForReport)"
                    )
                }
            } else {
                postReconnectLowBitrateSinceMs = 0L
                postReconnectStallSnapshotSaved = false
                pacerCapStreakForReport = 0
            }
        }

        // 4) Post-reconnect video drop recovery
        if (evaluatePostReconnectVideoRecoverTick(nowMs = nowMs)) {
            return WatchdogAction.NONE
        }

        return WatchdogAction.NONE
    }

    internal fun evaluatePostReconnectVideoRecoverTick(
        nowMs: Long = elapsedRealtimeNanosProvider() / 1_000_000L,
        audioFlowingOverride: Boolean? = null
    ): Boolean {
        if (lastReconnectConfirmedAtMs <= 0L ||
            _streamState.value != StreamState.LIVE ||
            isPausedProvider() ||
            isReconnectingLoopActive ||
            awaitingReconnectConfirm
        ) {
            return false
        }
        val dropSinceMs = continuousVideoDropSinceMs
        if (dropSinceMs <= 0L) return false
        val dropElapsedMs = nowMs - dropSinceMs
        if (dropElapsedMs < VIDEO_RECOVER_DROP_THRESHOLD_MS) return false
        if (videoRecoverActive || (lastVideoRecoverTriggerMs > 0L && (nowMs - lastVideoRecoverTriggerMs) < VIDEO_RECOVER_COOLDOWN_MS)) {
            return false
        }
        val latestAudioMs = maxOf(lastLiveAudioWriteElapsedMs, lastEnqueuedAudioWallMs)
        val audioFlowing = audioFlowingOverride ?: (latestAudioMs >= dropSinceMs || (latestAudioMs > 0L && (nowMs - latestAudioMs) <= 3_000L))
        if (!audioFlowing) return false

        var clearedNonHeaderCount = 0
        synchronized(queueLock) {
            val iter = sendQueue.iterator()
            while (iter.hasNext()) {
                val pkt = iter.next()
                if (!pkt.isHeader) {
                    iter.remove()
                    clearedNonHeaderCount++
                }
            }
            setWaitingForNextKeyframeLocked(false, nowMs)
            queueLock.notifyAll()
        }
        continuousVideoDropSinceMs = 0L
        lastVideoRecoverTriggerMs = nowMs
        videoRecoverActive = true
        videoRecoverKeyframeDelivered = false
        onRequestKeyframe?.invoke()

        StreamDiagnosticLogger.logEvent(
            "VIDEO_RECOVER",
            "droppedForMs=$dropElapsedMs clearedQueue=$clearedNonHeaderCount totalDrops=$droppedFrameCount"
        )
        Log.w(TAG, "Post-reconnect video recover triggered (droppedFor=${dropElapsedMs}ms, clearedQueue=$clearedNonHeaderCount)")

        videoRecoverJob?.cancel()
        val startTriggerMs = nowMs
        val intervalMs = videoRecoverIntervalMsForTest.coerceAtLeast(25L)
        videoRecoverJob = clientScope.launch {
            while (isActive && videoRecoverActive && !videoRecoverKeyframeDelivered && !isManualStop) {
                delay(intervalMs)
                val loopNowMs = elapsedRealtimeNanosProvider() / 1_000_000L
                if (videoRecoverKeyframeDelivered || isManualStop || (loopNowMs - startTriggerMs) >= VIDEO_RECOVER_MAX_DURATION_MS) {
                    break
                }
                onRequestKeyframe?.invoke()
            }
            videoRecoverActive = false
        }
        return true
    }

    private fun startStatsLoop() {
        statsJob?.cancel()
        val initMs = elapsedRealtimeNanosProvider() / 1_000_000L
        watchedSocketBytes = actualSocketBytesSent
        watchedSocketProgressAtMs = initMs
        lastStatsVideoBytesSent = actualSocketVideoBytesSent
        lastStatsVideoSampleMs = initMs
        lastVideoBitrateKbps = 0
        statsJob = clientScope.launch {
            while (isActive && isPublishing) {
                delay(1000)

                val writeStart = writeInProgressStartNs
                if (writeStart > 0L) {
                    val writeElapsedMs = (elapsedRealtimeNanosProvider() - writeStart) / 1_000_000L
                    if (writeElapsedMs >= WRITE_TIMEOUT_MS) {
                        Log.w(TAG, "RTMP socket write timeout (${writeElapsedMs}ms >= ${WRITE_TIMEOUT_MS}ms); closing socket to trigger reconnect.")
                        StreamDiagnosticLogger.logEvent("WATCHDOG_TRIGGER", "Write timeout elapsedMs=$writeElapsedMs")
                        closeSocketCleanly(socket)
                        onConnectionLost("Write timeout")
                        break
                    }
                }

                val nowElapsedMs = elapsedRealtimeNanosProvider() / 1_000_000L
                val videoDeltaMs = nowElapsedMs - lastStatsVideoSampleMs
                if (videoDeltaMs > 0L) {
                    val videoBytesDelta = (actualSocketVideoBytesSent - lastStatsVideoBytesSent).coerceAtLeast(0L)
                    lastVideoBitrateKbps = ((videoBytesDelta * 8.0) / videoDeltaMs.toDouble()).toInt().coerceAtLeast(0)
                    lastStatsVideoBytesSent = actualSocketVideoBytesSent
                    lastStatsVideoSampleMs = nowElapsedMs
                }

                val now = System.currentTimeMillis()
                val deltaSec = (now - lastBitrateCalcTime) / 1000f
                if (deltaSec > 0) {
                    val bytesDelta = totalBytesSent - lastBytesSent
                    val kbps = ((bytesDelta * 8) / 1000 / deltaSec).toInt()
                    _bitrateKbps.value = Math.max(0, kbps)
                    _fps.value = (frameCount / deltaSec).toInt()

                    lastBytesSent = totalBytesSent
                    lastBitrateCalcTime = now
                    frameCount = 0
                }
                _durationSeconds.value = if (totalBroadcastStartNanos > 0L) {
                    ((elapsedRealtimeNanosProvider() - totalBroadcastStartNanos) / 1_000_000_000L).coerceAtLeast(0L)
                } else {
                    ((now - startTimeMs) / 1000L).coerceAtLeast(0L)
                }
                _droppedFrames.value = droppedFrameCount

                var qSpanMs = 0L
                var qSize = 0
                synchronized(queueLock) {
                    qSize = sendQueue.size
                    if (qSize > 0) {
                        var minTs = Long.MAX_VALUE
                        var maxTs = Long.MIN_VALUE
                        for (pkt in sendQueue) {
                            if (!pkt.isHeader) {
                                val ts = pkt.timestamp.toLong()
                                if (ts < minTs) minTs = ts
                                if (ts > maxTs) maxTs = ts
                            }
                        }
                        if (minTs != Long.MAX_VALUE && maxTs >= minTs) {
                            qSpanMs = maxTs - minTs
                        }
                    }
                }
                evaluateAbrOnStatsTick(qSpanMs, qSize)
                val wdAction = evaluateStatsWatchdogsTick(
                    nowMs = nowElapsedMs,
                    qSize = qSize,
                    videoBitrateKbpsOverride = lastVideoBitrateKbps
                )
                if (wdAction != WatchdogAction.NONE) {
                    break
                }
            }
        }
    }

    private fun prepareStopPublishLocked(): Job? {
        Log.i(TAG, "Stopping RTMP publish")
        isManualStop = true
        hasEverPublished = false
        isReconnectingLoopActive = false
        awaitingReconnectConfirm = false
        isReconnectBitrateRecoveryActive = false
        lastReconnectRampStepAtMs = 0L
        currentReconnectAttempt = 0
        consecutiveReconnectFailures = 0
        consecutivePipelineFailures = 0
        recentNoSendProgressReconnectMs.clear()
        pacerWaitStartNs = 0L
        pacerBypassUntilElapsedMs = 0L
        consecutivePacerWaitCaps = 0
        pacerCapStreakForReport = 0
        totalPacerWaitCapCount = 0
        postReconnectLowBitrateSinceMs = 0L
        postReconnectStallSnapshotSaved = false
        continuousVideoDropSinceMs = 0L
        videoRecoverActive = false
        videoRecoverJob?.cancel()
        videoRecoverJob = null
        val job = reconnectJob
        reconnectJob = null
        reconnectWakeChannel.trySend(Unit)
        job?.cancel()
        connectedMessageClearJob?.cancel()
        connectedMessageClearJob = null
        connectLatch?.countDown()
        createStreamLatch?.countDown()
        publishLatch?.countDown()
        _reconnectStatus.value = ReconnectStatus()
        _streamState.value = StreamState.ENDING
        isPublishing = false
        disconnectInternal()
        return job
    }

    private fun finishStopPublishCleanup() {
        synchronized(queueLock) {
            sendQueue.clear()
            reconnectBuffer.clear()
            setWaitingForNextKeyframeLocked(false)
        }
        totalBroadcastStartNanos = 0L
        _durationSeconds.value = 0L
        StreamDiagnosticLogger.clearSessionSecrets()
        _streamState.value = StreamState.IDLE
    }

    fun stopPublishing() {
        val job = synchronized(reconnectLock) { prepareStopPublishLocked() }
        if (job != null && job.isActive && Thread.currentThread().id != activeReconnectThreadId) {
            val doneLatch = java.util.concurrent.CountDownLatch(1)
            job.invokeOnCompletion { doneLatch.countDown() }
            try {
                doneLatch.await(1500L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        finishStopPublishCleanup()
    }

    suspend fun stopPublishingAndAwait() {
        val job = synchronized(reconnectLock) { prepareStopPublishLocked() }
        if (job != null && currentCoroutineContext()[Job] !== job) {
            withTimeoutOrNull(2000L) {
                job.join()
            }
        }
        finishStopPublishCleanup()
    }

    private fun disconnectSocketAndLoopsOnly() {
        isConnected = false
        isPublishing = false
        writeInProgressStartNs = 0L
        pacerWaitStartNs = 0L
        videoRecoverActive = false
        videoRecoverJob?.cancel()
        videoRecoverJob = null
        outChunkStates.clear()
        stopRtmpSenderThread(clearQueue = true)
        stopRtmpReaderThread()
        statsJob?.cancel()
        statsJob = null
        try {
            runCatching { inputStream?.close() }
            runCatching { outputStream?.close() }
            closeSocketCleanly(socket)
        } catch (e: Exception) {
            Log.w(TAG, "Error closing RTMP socket: ${e.message}")
        }
        socket = null
        inputStream = null
        outputStream = null
    }

    private fun disconnectInternal() {
        disconnectSocketAndLoopsOnly()
    }
}
