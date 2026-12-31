package com.zerolag.livestudio.streaming.engine

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.BuildConfig
import com.zerolag.livestudio.data.models.AudioEffectAttachStatus
import com.zerolag.livestudio.data.models.AudioMixMode
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.DspStrength
import com.zerolag.livestudio.data.models.EchoCancellationMode
import com.zerolag.livestudio.data.models.MicSourcePreference
import com.zerolag.livestudio.data.models.ScreenLookSettings
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamProfileEntity
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.models.normalizeStreamOrientation
import com.zerolag.livestudio.data.models.withNormalizedOrientation
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.encoder.AudioEncoder
import com.zerolag.livestudio.streaming.encoder.VideoEncoder
import com.zerolag.livestudio.streaming.rtmp.RtmpClient
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.util.AudioGlitchLogger
import com.zerolag.livestudio.util.CrashReportManager
import com.zerolag.livestudio.util.LiveSessionTracker
import com.zerolag.livestudio.util.MemoryWatchdog
import com.zerolag.livestudio.util.StreamDiagnosticLogger
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

class RtmpStreamEngine private constructor(private val context: Context) {

    companion object {
        private const val TAG = "RtmpStreamEngine"
        private const val AV_DRIFT_CHECK_INTERVAL_MS = 30_000L
        private const val AV_DRIFT_THRESHOLD_MS = 40L
        private const val ENCODER_STALL_KEYFRAME_MS = 5_000L
        private const val ENCODER_STALL_RESTART_EXTRA_MS = 3_000L
        private const val CAPTURE_STALL_TIMEOUT_MS = 5_000L
        private const val DIAGNOSTIC_SAMPLE_INTERVAL_MS = 5_000L
        private const val RESUME_PROGRESS_CHECK_DELAY_MS = 5_000L
        private const val MIC_RECREATE_DEBOUNCE_MS = 3_000L
        private const val MOBILE_BITRATE_CAP_KBPS = 4000
        private const val MOBILE_FPS_CAP = 30
        private const val WIFI_RESTORE_DELAY_MS = 30_000L
        private const val RESUME_RAMP_STEP_MS = 500L
        private const val RESUME_RAMP_STEPS = 10
        const val SCENE_STAGING_TIMEOUT_MS = 1500L

        @Volatile
        private var INSTANCE: RtmpStreamEngine? = null

        fun getExistingInstanceOrNull(): RtmpStreamEngine? = INSTANCE

        fun getInstance(context: Context): RtmpStreamEngine {
            return INSTANCE ?: synchronized(this) {
                val instance = RtmpStreamEngine(context.applicationContext)
                INSTANCE = instance
                instance
            }
        }

        internal fun resetInstanceForTest() {
            synchronized(this) {
                INSTANCE?.rtmpClient?.stopPublishing()
                INSTANCE = null
            }
        }

        fun computeStandardDimensions(
            resolution: String,
            streamOrientation: String,
            canvasMode: CanvasMode = CanvasMode.LANDSCAPE
        ): Pair<Int, Int> {
            val isPortrait = canvasMode == CanvasMode.VERTICAL ||
                streamOrientation.equals("PORTRAIT", ignoreCase = true)
            var (w, h) = when (resolution) {
                "1080p" -> 1920 to 1080
                "720p" -> 1280 to 720
                "480p" -> 854 to 480
                else -> 1280 to 720
            }
            if (isPortrait) {
                val temp = w
                w = h
                h = temp
            }
            w = (w / 2) * 2
            h = (h / 2) * 2
            return w to h
        }

        fun computeStreamOutputDimensions(
            resolution: String,
            streamOrientation: String,
            scaleMode: ScreenScaleMode,
            sourceWidth: Int = 0,
            sourceHeight: Int = 0,
            matchSourceSupportedChecker: ((Int, Int) -> Boolean)? = null,
            canvasMode: CanvasMode = CanvasMode.LANDSCAPE
        ): Pair<Int, Int> {
            val (stdW, stdH) = computeStandardDimensions(resolution, streamOrientation, canvasMode)
            val isPortrait = canvasMode == CanvasMode.VERTICAL ||
                streamOrientation.equals("PORTRAIT", ignoreCase = true)

            if (!isPortrait && scaleMode == ScreenScaleMode.MATCH_SOURCE && sourceWidth > 0 && sourceHeight > 0) {
                val longDim = maxOf(sourceWidth, sourceHeight)
                val shortDim = minOf(sourceWidth, sourceHeight).coerceAtLeast(1)
                val sourceAspect = longDim.toFloat() / shortDim.toFloat()

                val targetW = stdW
                val rawH = (targetW / sourceAspect).roundToInt()
                val targetH = (((rawH + 1) / 2) * 2).coerceIn(240, targetW)

                if (matchSourceSupportedChecker == null || matchSourceSupportedChecker(targetW, targetH)) {
                    return targetW to targetH
                }
            }
            return stdW to stdH
        }
    }

    val rtmpClient = RtmpClient().apply {
        onReconnectFailed = { reason, attempt ->
            StreamDiagnosticLogger.persistReconnectFailureSnapshot(
                context = context,
                reason = reason,
                attempt = attempt,
                queueSize = pendingQueueSize,
                abrSetting = getCurrentBitrateSettingKbps(),
                lastKeyframeSize = getLastKeyframeSizeBytes(),
                pacerWaitCount = getPacerWaitCapCount()
            )
        }
        onPostReconnectStall = { reason, attempt, pacerWaitCount ->
            StreamDiagnosticLogger.persistReconnectFailureSnapshot(
                context = context,
                reason = reason,
                attempt = attempt,
                queueSize = pendingQueueSize,
                abrSetting = getCurrentBitrateSettingKbps(),
                lastKeyframeSize = getLastKeyframeSizeBytes(),
                pacerWaitCount = pacerWaitCount
            )
        }
    }
    val compositor = StudioCanvasCompositor(context)

    private var videoEncoder: VideoEncoder? = null
    private var audioEncoder: AudioEncoder? = null

    private var renderJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val sceneActivationMutex = Any()
    private var pendingSceneActivationJob: Job? = null
    @Volatile
    private var latestSceneActivationToken: Long = 0L

    private val networkLock = Any()
    private var streamNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var currentBoundNetwork: Network? = null

    private val _activeSources = MutableStateFlow<List<SourceEntity>>(emptyList())
    val activeSources: StateFlow<List<SourceEntity>> = _activeSources.asStateFlow()

    private val _activeSceneId = MutableStateFlow<Long?>(null)
    val activeSceneId: StateFlow<Long?> = _activeSceneId.asStateFlow()

    private val _isBrbActive = MutableStateFlow(false)
    val isBrbActive: StateFlow<Boolean> = _isBrbActive.asStateFlow()

    private val _currentProfile = MutableStateFlow<StreamProfileEntity?>(null)
    val currentProfile: StateFlow<StreamProfileEntity?> = _currentProfile.asStateFlow()

    private val studioPrefs = StudioPreferences(context)
    private val _activeCanvasMode = MutableStateFlow(studioPrefs.getActiveCanvasModeSync())
    val activeCanvasMode: StateFlow<CanvasMode> = _activeCanvasMode.asStateFlow()

    private val _screenScaleMode = MutableStateFlow(
        studioPrefs.getScreenScaleModeForCanvasSync(_activeCanvasMode.value)
    )
    val screenScaleMode: StateFlow<ScreenScaleMode> = _screenScaleMode.asStateFlow()

    private val _screenLookSettings = MutableStateFlow(
        studioPrefs.getScreenLookSettingsForCanvasSync(_activeCanvasMode.value)
    )
    val screenLookSettings: StateFlow<ScreenLookSettings> = _screenLookSettings.asStateFlow()
    private var screenLookSaveJob: Job? = null

    private val _canvasDimensions = MutableStateFlow(
        computeStandardDimensions("720p", "LANDSCAPE", _activeCanvasMode.value)
    )
    val canvasDimensions: StateFlow<Pair<Int, Int>> = _canvasDimensions.asStateFlow()

    private val _captureWarning = MutableStateFlow<String?>(null)
    val captureWarning: StateFlow<String?> = _captureWarning.asStateFlow()

    private val _isScreenCaptureInterrupted = MutableStateFlow(false)
    val isScreenCaptureInterrupted: StateFlow<Boolean> = _isScreenCaptureInterrupted.asStateFlow()

    private val _thermalWarning = MutableStateFlow<String?>(null)
    val thermalWarning: StateFlow<String?> = _thermalWarning.asStateFlow()

    private val _networkPolicyNotice = MutableStateFlow<String?>(null)
    val networkPolicyNotice: StateFlow<String?> = _networkPolicyNotice.asStateFlow()

    @androidx.compose.runtime.Immutable
    data class DualMicDiagnostics(
        val ourMicSilenced: Boolean = false,
        val otherAppMicSource: String? = null,
        val otherAppMicSilenced: Boolean = false,
        val currentMicSource: String = "MIC",
        val recoveryAttempts: Int = 0,
        val usedVoiceRecognitionFallback: Boolean = false,
        val echoCancellationMode: EchoCancellationMode = EchoCancellationMode.AUTO,
        val aecStatus: AudioEffectAttachStatus = AudioEffectAttachStatus.NOT_AVAILABLE,
        val nsStatus: AudioEffectAttachStatus = AudioEffectAttachStatus.NOT_AVAILABLE
    )

    private val _goLiveRequested = MutableStateFlow(false)
    val goLiveRequested: StateFlow<Boolean> = _goLiveRequested.asStateFlow()

    private val _isExternalAudioOutputConnected = MutableStateFlow(
        AudioGlitchLogger.isExternalAudioOutputConnected(context)
    )
    val isExternalAudioOutputConnected: StateFlow<Boolean> = _isExternalAudioOutputConnected.asStateFlow()

    @Volatile
    private var sessionWorkingMicSource: Int? = null
    private val dualMicRefreshLock = Any()
    private var dualMicRecreateJob: Job? = null
    @Volatile
    private var lastMicRecreateElapsedMs: Long = -10_000L
    @Volatile
    private var lastObservedDualMicConnected: Boolean =
        com.example.DualMicAccessibilityService.isServiceConnected.value

    private val _dualMicDiagnostics = MutableStateFlow(
        DualMicDiagnostics(
            echoCancellationMode = studioPrefs.getEchoCancellationModeSync()
                .resolveForExternalAudioRoute(_isExternalAudioOutputConnected.value)
        )
    )
    val dualMicDiagnostics: StateFlow<DualMicDiagnostics> = _dualMicDiagnostics.asStateFlow()

    val overlayDiagnostics: StudioCanvasCompositor.OverlayCaptureDiagnostics
        get() = compositor.overlayDiagnostics

    @Volatile
    private var isAppForeground: Boolean = false

    @Volatile
    var isScreenFrameHeld: Boolean = false
        private set

    private val screenCaptureManager = com.zerolag.livestudio.capture.MediaProjectionCaptureManager(context)
    private val cameraCaptureManager = com.zerolag.livestudio.capture.CameraCaptureManager(context)
    val videoPlayerManager = com.zerolag.livestudio.capture.VideoPlayerManager(context, compositor)
    val gifPlayerManager = com.zerolag.livestudio.capture.GifPlayerManager(context, compositor)
    val browserLayerManager = com.zerolag.livestudio.capture.BrowserLayerManager(context, compositor)

    val memoryWatchdog = MemoryWatchdog(
        onMemoryPressureChanged = { highPressure ->
            videoPlayerManager.setMemoryPressure720pCap(highPressure)
        }
    )
    val isMemoryWarningActive: StateFlow<Boolean> = memoryWatchdog.isMemoryWarningActive
    val adaptivePerformanceManager = AdaptivePerformanceManager()

    private var memoryWatchdogJob: Job? = null
    private var avDriftCheckJob: Job? = null
    private var debugStressJob: Job? = null
    private var progressWatchdogJob: Job? = null
    private var diagnosticLogJob: Job? = null
    private var audioGlitchMonitorJob: Job? = null
    private var resumeVerifyJob: Job? = null
    private var resumeBitrateRampJob: Job? = null
    private var wifiRestoreJob: Job? = null
    private var networkPolicyNoticeClearJob: Job? = null
    private var thermalListener: Any? = null
    private val telemetryExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ZeroLag-Telemetry").apply { isDaemon = true }
    }
    private val encoderLifecycleLock = Any()
    @Volatile
    private var currentThermalBitrateCapKbps: Int = -1
    @Volatile
    private var isMobileNetworkCapActive: Boolean = false
    @Volatile
    private var lastPolicyTransportType: String? = null
    @Volatile
    private var renderTargetFps: Int = 30
    @Volatile
    private var currentStreamStartTimeNanos: Long = 0L
    @Volatile
    private var lastScreenCaptureCallbackElapsedMs: Long = 0L
    @Volatile
    private var encoderStallKeyframeRequestedSinceMs: Long = 0L
    @Volatile
    private var encoderRestartAttemptedForStall: Boolean = false
    @Volatile
    private var lastObservedEncoderFrameMs: Long = 0L

    internal var resumeVerifyDelayMsForTest: Long = RESUME_PROGRESS_CHECK_DELAY_MS
    internal var resumeRampStepDelayMsForTest: Long = RESUME_RAMP_STEP_MS
    internal var wifiRestoreDelayMsForTest: Long = WIFI_RESTORE_DELAY_MS
    internal var micRecreateDebounceMsForTest: Long = MIC_RECREATE_DEBOUNCE_MS
    internal var elapsedMillisProviderForTest: () -> Long = { SystemClock.elapsedRealtime() }
    internal var networkAvailableOverrideForTest: Boolean? = null
    internal var encoderRecreateOverrideForTest: ((reason: String, savedPtsMs: Long) -> Boolean)? = null
    internal var encoderRestartCountForTest: Int = 0
    internal var encoderKeyframeReqCountForTest: Int = 0
    internal var captureStallTriggerCountForTest: Int = 0

    fun getEffectiveTargetFps(): Int = renderTargetFps
    fun getThermalPerfLevel(): ThermalPerfLevel = adaptivePerformanceManager.currentPerfLevel

    // Audio Mixer Settings State (restored from StudioPreferences)
    private val _micVolume = MutableStateFlow(studioPrefs.getMicVolumeSync())
    val micVolume: StateFlow<Float> = _micVolume.asStateFlow()

    private val _isMicMuted = MutableStateFlow(studioPrefs.isMicMutedSync())
    val isMicMuted: StateFlow<Boolean> = _isMicMuted.asStateFlow()

    private val _internalVolume = MutableStateFlow(studioPrefs.getInternalVolumeSync())
    val internalVolume: StateFlow<Float> = _internalVolume.asStateFlow()

    private val _isInternalMuted = MutableStateFlow(studioPrefs.isInternalMutedSync())
    val isInternalMuted: StateFlow<Boolean> = _isInternalMuted.asStateFlow()

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    private val _internalAudioLevel = MutableStateFlow(0f)
    val internalAudioLevel: StateFlow<Float> = _internalAudioLevel.asStateFlow()

    private val _finalMixLevel = MutableStateFlow(0f)
    val finalMixLevel: StateFlow<Float> = _finalMixLevel.asStateFlow()

    private val _internalUnexpectedSilenceWarning = MutableStateFlow(false)
    val internalUnexpectedSilenceWarning: StateFlow<Boolean> = _internalUnexpectedSilenceWarning.asStateFlow()

    private val _audioMixMode = MutableStateFlow(studioPrefs.getAudioMixModeSync())
    val audioMixMode: StateFlow<AudioMixMode> = _audioMixMode.asStateFlow()

    private val _micSourcePreference = MutableStateFlow(studioPrefs.getMicSourcePreferenceSync())
    val micSourcePreference: StateFlow<MicSourcePreference> = _micSourcePreference.asStateFlow()

    private val _micAgcEnabled = MutableStateFlow(studioPrefs.isMicAgcEnabledSync())
    val micAgcEnabled: StateFlow<Boolean> = _micAgcEnabled.asStateFlow()

    private val _micAgcStrength = MutableStateFlow(studioPrefs.getMicAgcStrengthSync())
    val micAgcStrength: StateFlow<DspStrength> = _micAgcStrength.asStateFlow()

    private val _micGateEnabled = MutableStateFlow(studioPrefs.isMicGateEnabledSync())
    val micGateEnabled: StateFlow<Boolean> = _micGateEnabled.asStateFlow()

    private val _micGateStrength = MutableStateFlow(studioPrefs.getMicGateStrengthSync())
    val micGateStrength: StateFlow<DspStrength> = _micGateStrength.asStateFlow()

    private var micLevelJob: Job? = null
    private var micPreviewMonitorJob: Job? = null
    private var internalAudioLevelJob: Job? = null
    private var finalMixLevelJob: Job? = null
    private var internalSilenceJob: Job? = null
    private var audioEffectStatusJob: Job? = null

    fun onTrimMemory(level: Int) {
        memoryWatchdog.onTrimMemory(level)
    }

    init {
        compositor.defaultScreenScaleMode = _screenScaleMode.value
        compositor.setScreenLookSettings(_screenLookSettings.value)
        compositor.pauseScreenScaleMode = studioPrefs.getPauseScreenScaleModeSync()
        gifPlayerManager.configurePauseScreenMedia(studioPrefs.getPauseScreenMediaPathSync())
        videoPlayerManager.updateInternalAudio(_internalVolume.value, _isInternalMuted.value)
        browserLayerManager.updateInternalAudio(
            isInternalMuted = _isInternalMuted.value,
            hasInternalCapture = false
        )
        compositor.onCaptureBlackHoleDetected = { diag ->
            com.zerolag.livestudio.streaming.service.FloatingControlManager
                .getInstance(context)
                .onCaptureBlackHoleDetected(diag)
        }
        AudioGlitchLogger.isEnabled = studioPrefs.isAudioGlitchLogEnabledSync()
        syncAudioGlitchLoggerContext()
        rtmpClient.isNetworkAvailableProvider = { isNetworkCurrentlyAvailable() }
        rtmpClient.autoReconnectEnabledProvider = { true }
        rtmpClient.maxReconnectMinutesProvider = { 0 }
        rtmpClient.isPausedProvider = { _isPaused.value }
        rtmpClient.onRequestKeyframe = { videoEncoder?.requestKeyFrame() }
        rtmpClient.onBitrateAdjusted = { newBitrateKbps -> applyAdjustedVideoBitrate(newBitrateKbps) }
        rtmpClient.onPipelineRestartRequired = { restartEncodersAfterReconnectFailures() }
        rtmpClient.onReconnectedClockReset = { newStartTimeNanos, bufferedOffsetMs ->
            val vLast = if (bufferedOffsetMs > 0L) bufferedOffsetMs else -1L
            videoEncoder?.setStreamStartTime(newStartTimeNanos, initialLastPtsMs = vLast)
            audioEncoder?.setStreamStartTime(startTimeNanos = newStartTimeNanos, initialOffsetMs = bufferedOffsetMs)
        }
        scope.launch {
            com.example.DualMicAccessibilityService.isServiceConnected.collect { connected ->
                onDualMicAccessibilityChanged(connected)
            }
        }
        scope.launch {
            rtmpClient.streamState.collect { state ->
                refreshHoldScreenFrameState()
                if (state == StreamState.LIVE || state == StreamState.PAUSED || state == StreamState.ERROR) {
                    _goLiveRequested.value = false
                }
                if ((state == StreamState.PREPARING || state == StreamState.LIVE) && !_isPaused.value) {
                    videoPlayerManager.resumeAll()
                    gifPlayerManager.resumeAll()
                    browserLayerManager.resumeAll()
                }
            }
        }
    }

    fun refreshPauseScreenMedia(
        mediaPath: String? = studioPrefs.getPauseScreenMediaPathSync(),
        scaleMode: ScreenScaleMode = studioPrefs.getPauseScreenScaleModeSync()
    ) {
        compositor.pauseScreenScaleMode = scaleMode
        gifPlayerManager.configurePauseScreenMedia(mediaPath)
    }

    private fun applyMicMutedState(muted: Boolean) {
        _isMicMuted.value = muted
        audioEncoder?.setMicMuted(muted)
    }

    private fun applyInternalMutedState(muted: Boolean) {
        _isInternalMuted.value = muted
        audioEncoder?.setInternalMuted(muted)
        videoPlayerManager.updateInternalAudio(_internalVolume.value, muted)
        browserLayerManager.updateInternalAudio(
            isInternalMuted = muted,
            hasInternalCapture = audioEncoder?.isInternalAudioCaptureActive() == true
        )
    }

    private fun buildDualMicStateLabel(): String {
        val enabled = studioPrefs.isDualMicEnabledSync()
        if (!enabled) return "OFF"
        val connected = com.example.DualMicAccessibilityService.isServiceConnected.value
        return if (connected) "ON(connected)" else "ON(disconnected)"
    }

    fun resolveEffectiveEchoCancellationMode(
        configuredMode: EchoCancellationMode = studioPrefs.getEchoCancellationModeSync(),
        hasExternalOutput: Boolean = _isExternalAudioOutputConnected.value
    ): EchoCancellationMode = configuredMode.resolveForExternalAudioRoute(hasExternalOutput)

    private fun syncAudioGlitchLoggerContext() {
        val ae = audioEncoder
        val diag = _dualMicDiagnostics.value
        val effectiveEchoMode = resolveEffectiveEchoCancellationMode()
        AudioGlitchLogger.updateContext(
            micSource = getMicAudioSourceName(),
            echoMode = effectiveEchoMode,
            aecStatus = ae?.aecStatus?.value ?: diag.aecStatus,
            nsStatus = ae?.nsStatus?.value ?: diag.nsStatus,
            micVolumePercent = (_micVolume.value * 100f).roundToInt().coerceIn(0, 300),
            internalVolumePercent = (_internalVolume.value * 100f).roundToInt().coerceIn(0, 100),
            audioRoute = AudioGlitchLogger.resolveAudioRoute(context),
            dualMicState = buildDualMicStateLabel()
        )
    }

    fun refreshAudioOutputRoute(ctx: Context = context): Boolean {
        val hasExternal = AudioGlitchLogger.isExternalAudioOutputConnected(ctx)
        onAudioOutputRouteChanged(hasExternal)
        return hasExternal
    }

    internal fun onAudioOutputRouteChanged(hasExternalOutput: Boolean) {
        val prevExternal = _isExternalAudioOutputConnected.value
        _isExternalAudioOutputConnected.value = hasExternalOutput
        val configuredMode = studioPrefs.getEchoCancellationModeSync()
        val prevEffective = configuredMode.resolveForExternalAudioRoute(prevExternal)
        val nextEffective = configuredMode.resolveForExternalAudioRoute(hasExternalOutput)
        val ae = audioEncoder
        ae?.setExternalAudioOutputConnected(hasExternalOutput)
        _dualMicDiagnostics.value = _dualMicDiagnostics.value.copy(
            echoCancellationMode = nextEffective,
            aecStatus = if (!nextEffective.usesAcousticEchoCanceler) AudioEffectAttachStatus.NOT_AVAILABLE else _dualMicDiagnostics.value.aecStatus,
            nsStatus = if (!nextEffective.usesNoiseSuppressor) AudioEffectAttachStatus.NOT_AVAILABLE else _dualMicDiagnostics.value.nsStatus
        )
        syncAudioGlitchLoggerContext()
        if (isSessionLive() && ae != null && configuredMode == EchoCancellationMode.AUTO && prevEffective != nextEffective) {
            val useDual = studioPrefs.isDualMicEnabledSync() &&
                com.example.DualMicAccessibilityService.isServiceConnected.value
            Log.i(
                TAG,
                "Audio output route changed (external=$hasExternalOutput) under AUTO echo mode -> $nextEffective; scheduling mic recreate."
            )
            scheduleDebouncedMicRecreate(
                reason = "audio_route_${if (hasExternalOutput) "external" else "speaker"}",
                useDualMicSources = useDual
            )
        }
    }

    fun setEchoCancellationMode(mode: EchoCancellationMode) {
        studioPrefs.saveEchoCancellationModeSync(mode)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setEchoCancellationMode(mode)
        }
        val effective = resolveEffectiveEchoCancellationMode(mode)
        val ae = audioEncoder
        ae?.setExternalAudioOutputConnected(_isExternalAudioOutputConnected.value)
        ae?.setEchoCancellationMode(mode)
        _dualMicDiagnostics.value = _dualMicDiagnostics.value.copy(
            echoCancellationMode = effective,
            aecStatus = if (!effective.usesAcousticEchoCanceler) AudioEffectAttachStatus.NOT_AVAILABLE else _dualMicDiagnostics.value.aecStatus,
            nsStatus = if (!effective.usesNoiseSuppressor) AudioEffectAttachStatus.NOT_AVAILABLE else _dualMicDiagnostics.value.nsStatus
        )
        syncAudioGlitchLoggerContext()
        if (isSessionLive() && ae != null) {
            val useDual = studioPrefs.isDualMicEnabledSync() &&
                com.example.DualMicAccessibilityService.isServiceConnected.value
            scheduleDebouncedMicRecreate(
                reason = "echo_cancellation_${mode.id}",
                useDualMicSources = useDual
            )
        }
    }

    fun setAudioGlitchLogEnabled(enabled: Boolean) {
        AudioGlitchLogger.isEnabled = enabled
        studioPrefs.saveAudioGlitchLogEnabledSync(enabled)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setAudioGlitchLogEnabled(enabled)
        }
        if (enabled && isSessionLive()) {
            startAudioGlitchMonitorJob()
        } else if (!enabled) {
            audioGlitchMonitorJob?.cancel()
            audioGlitchMonitorJob = null
        }
    }

    fun setMicVolume(vol: Float) {
        val clamped = vol.coerceIn(0f, 3f)
        _micVolume.value = clamped
        audioEncoder?.setMicVolume(clamped)
        AudioGlitchLogger.updateContext(micVolumePercent = (clamped * 100f).roundToInt().coerceIn(0, 300))
        studioPrefs.saveMicVolumeSync(clamped)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setMicVolume(clamped)
        }
    }

    fun setMicSourcePreference(pref: MicSourcePreference) {
        _micSourcePreference.value = pref
        audioEncoder?.setMicSourcePreference(pref)
        studioPrefs.saveMicSourcePreferenceSync(pref)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setMicSourcePreference(pref)
        }
        if (isSessionLive() && audioEncoder != null) {
            sessionWorkingMicSource = pref.androidAudioSource()
            val useDual = studioPrefs.isDualMicEnabledSync() &&
                com.example.DualMicAccessibilityService.isServiceConnected.value
            scheduleDebouncedMicRecreate(
                reason = "mic_source_${pref.id}",
                useDualMicSources = useDual
            )
        }
    }

    fun setAudioMixMode(mode: AudioMixMode) {
        _audioMixMode.value = mode
        audioEncoder?.setAudioMixMode(mode)
        studioPrefs.saveAudioMixModeSync(mode)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setAudioMixMode(mode)
        }
    }

    fun setMicAgcEnabled(enabled: Boolean) {
        _micAgcEnabled.value = enabled
        audioEncoder?.setMicAgcEnabled(enabled)
        studioPrefs.saveMicAgcEnabledSync(enabled)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setMicAgcEnabled(enabled)
        }
    }

    fun setMicAgcStrength(strength: DspStrength) {
        _micAgcStrength.value = strength
        audioEncoder?.setMicAgcStrength(strength)
        studioPrefs.saveMicAgcStrengthSync(strength)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setMicAgcStrength(strength)
        }
    }

    fun setMicGateEnabled(enabled: Boolean) {
        _micGateEnabled.value = enabled
        audioEncoder?.setMicGateEnabled(enabled)
        studioPrefs.saveMicGateEnabledSync(enabled)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setMicGateEnabled(enabled)
        }
    }

    fun setMicGateStrength(strength: DspStrength) {
        _micGateStrength.value = strength
        audioEncoder?.setMicGateStrength(strength)
        studioPrefs.saveMicGateStrengthSync(strength)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setMicGateStrength(strength)
        }
    }

    fun setMicMuted(muted: Boolean) {
        applyMicMutedState(muted)
        if (_isPaused.value) {
            prePauseMicMuted = muted
        }
        studioPrefs.saveMicMutedSync(muted)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setMicMuted(muted)
        }
    }

    fun setInternalVolume(vol: Float) {
        val clamped = vol.coerceIn(0f, 1f)
        _internalVolume.value = clamped
        audioEncoder?.setInternalVolume(clamped)
        AudioGlitchLogger.updateContext(internalVolumePercent = (clamped * 100f).roundToInt().coerceIn(0, 100))
        videoPlayerManager.updateInternalAudio(clamped, _isInternalMuted.value)
        studioPrefs.saveInternalVolumeSync(clamped)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setInternalVolume(clamped)
        }
    }

    fun setInternalMuted(muted: Boolean) {
        applyInternalMutedState(muted)
        if (_isPaused.value) {
            prePauseInternalMuted = muted
        }
        studioPrefs.saveInternalMutedSync(muted)
        scope.launch(Dispatchers.IO) {
            studioPrefs.setInternalMuted(muted)
        }
    }

    private class EngineLifecycleOwner : androidx.lifecycle.LifecycleOwner {
        private val registry = androidx.lifecycle.LifecycleRegistry(this)
        override val lifecycle: androidx.lifecycle.Lifecycle get() = registry

        fun start() {
            if (registry.currentState != androidx.lifecycle.Lifecycle.State.RESUMED) {
                registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED
            }
        }

        fun stop() {
            if (registry.currentState != androidx.lifecycle.Lifecycle.State.DESTROYED) {
                registry.currentState = androidx.lifecycle.Lifecycle.State.DESTROYED
            }
        }
    }

    private var engineLifecycleOwner: EngineLifecycleOwner? = null
    private var activeCameraIsFront: Boolean? = null

    private fun isVideoSizeSupported(width: Int, height: Int): Boolean {
        return try {
            val codecInfos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            val avcEncoders = codecInfos.filter {
                it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
            }
            if (avcEncoders.isEmpty()) return true
            avcEncoders.any { info ->
                try {
                    info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                        .videoCapabilities
                        ?.isSizeSupported(width, height) == true
                } catch (_: Exception) {
                    false
                }
            }
        } catch (_: Exception) {
            true
        }
    }

    private fun resolveActiveScaleMode(): ScreenScaleMode {
        val mode = _activeCanvasMode.value
        val validOptions = ScreenScaleMode.optionsForMode(mode)
        val screenSource = _activeSources.value.find { it.sourceType == SourceType.SCREEN }
        if (screenSource != null) {
            val raw = try {
                val json = JSONObject(screenSource.configJson)
                if (json.has("scaleMode")) json.optString("scaleMode") else null
            } catch (_: Exception) {
                null
            }
            if (!raw.isNullOrEmpty()) {
                val parsed = ScreenScaleMode.fromString(raw, fallback = ScreenScaleMode.defaultForMode(mode))
                if (parsed in validOptions) return parsed
            }
        }
        val current = _screenScaleMode.value
        return if (current in validOptions) current else ScreenScaleMode.defaultForMode(mode)
    }

    private fun getEffectiveSourceSize(): Pair<Int, Int> {
        val normW = screenCaptureManager.lastNormalizedWidth
        val normH = screenCaptureManager.lastNormalizedHeight
        return if (normW > 0 && normH > 0) {
            normW to normH
        } else {
            screenCaptureManager.getPhysicalDisplaySize()
        }
    }

    fun setCanvasMode(mode: CanvasMode): Boolean {
        if (isSessionLive()) {
            Log.w(TAG, "Ignoring setCanvasMode(${mode.id}): stream is active")
            return false
        }
        _activeCanvasMode.value = mode
        studioPrefs.saveActiveCanvasModeSync(mode)
        val modeScale = studioPrefs.getScreenScaleModeForCanvasSync(mode)
        _screenScaleMode.value = modeScale
        compositor.defaultScreenScaleMode = modeScale
        val modeScreenLook = studioPrefs.getScreenLookSettingsForCanvasSync(mode)
        _screenLookSettings.value = modeScreenLook
        compositor.setScreenLookSettings(modeScreenLook)
        mediaProjection?.let { mp ->
            val resolutionName = _currentProfile.value?.resolution ?: "720p"
            startScreenCaptureInternal(
                mp = mp,
                resolutionName = resolutionName,
                isPortrait = false,
                matchDisplayOrientation = (mode == CanvasMode.VERTICAL)
            )
        }
        updateCanvasSizeFromProfile(_currentProfile.value)
        return true
    }

    fun resetCanvasAndCachesForMode(targetMode: CanvasMode) {
        if (isSessionLive()) return
        _activeCanvasMode.value = targetMode
        studioPrefs.saveActiveCanvasModeSync(targetMode)
        compositor.flushCaches()
        browserLayerManager.releaseAll()
        videoPlayerManager.releaseAll()
        gifPlayerManager.releaseAll()
        videoEncoder?.stop()
        videoEncoder = null

        val profile = _currentProfile.value
        val resolution = profile?.resolution ?: "720p"
        val orientation = normalizeStreamOrientation(profile?.streamOrientation)
        val activeScale = resolveActiveScaleMode()
        val (srcW, srcH) = getEffectiveSourceSize()
        val (w, h) = computeStreamOutputDimensions(
            resolution = resolution,
            streamOrientation = orientation,
            scaleMode = activeScale,
            sourceWidth = srcW,
            sourceHeight = srcH,
            matchSourceSupportedChecker = ::isVideoSizeSupported,
            canvasMode = targetMode
        )
        compositor.setCanvasSize(w, h)
        videoPlayerManager.updateStreamCanvasDimensions(w, h)
        _canvasDimensions.value = w to h
        Log.i(TAG, "Automatic Hard Reset on Mode Switch to ${targetMode.id}: Canvas reset to ${w}x${h}")
    }

    fun setScreenScaleMode(mode: ScreenScaleMode) {
        val activeMode = _activeCanvasMode.value
        val sanitized = if (mode in ScreenScaleMode.optionsForMode(activeMode)) {
            mode
        } else {
            ScreenScaleMode.defaultForMode(activeMode)
        }
        _screenScaleMode.value = sanitized
        compositor.defaultScreenScaleMode = sanitized
        updateCanvasSizeFromProfile(_currentProfile.value)
    }

    fun setScreenLookSettings(settings: ScreenLookSettings) {
        val sanitized = settings.sanitized()
        val activeMode = _activeCanvasMode.value
        _screenLookSettings.value = sanitized
        compositor.setScreenLookSettings(sanitized)
        screenLookSaveJob?.cancel()
        studioPrefs.saveScreenLookSettingsForCanvasSync(activeMode, sanitized)
        screenLookSaveJob = scope.launch(Dispatchers.IO) {
            studioPrefs.persistScreenLookSettingsToDataStore(activeMode, sanitized)
        }
    }

    fun resetScreenLookSettings() {
        setScreenLookSettings(
            _screenLookSettings.value.copy(
                saturationPercent = ScreenLookSettings.DEFAULT_SATURATION_PERCENT,
                brightness = ScreenLookSettings.DEFAULT_BRIGHTNESS,
                sharpness = ScreenLookSettings.DEFAULT_SHARPNESS
            )
        )
    }

    fun updateCanvasSizeFromProfile(profile: StreamProfileEntity?) {
        val normalized = profile?.withNormalizedOrientation()
        if (normalized != null) {
            _currentProfile.value = normalized
        }
        val state = rtmpClient.streamState.value
        if (state == StreamState.LIVE || state == StreamState.STALLED || state == StreamState.CONNECTING || state == StreamState.PREPARING || state == StreamState.RECONNECTING) {
            return
        }
        val prof = normalized ?: _currentProfile.value
        browserLayerManager.updateStreamFps(prof?.fps ?: com.zerolag.livestudio.capture.BrowserLayerManager.DEFAULT_STREAM_FPS)
        val resolution = prof?.resolution ?: "720p"
        val orientation = normalizeStreamOrientation(prof?.streamOrientation)
        val mode = _activeCanvasMode.value
        val activeScale = resolveActiveScaleMode()
        val (srcW, srcH) = getEffectiveSourceSize()
        val (w, h) = computeStreamOutputDimensions(
            resolution = resolution,
            streamOrientation = orientation,
            scaleMode = activeScale,
            sourceWidth = srcW,
            sourceHeight = srcH,
            matchSourceSupportedChecker = ::isVideoSizeSupported,
            canvasMode = mode
        )
        if (compositor.getCanvasWidth() == w && compositor.getCanvasHeight() == h && _canvasDimensions.value == (w to h)) {
            return
        }
        Log.i(
            TAG,
            "DIAGNOSTICS: updateCanvasSizeFromProfile -> Mode=${mode.id}, Profile=${prof?.profileName ?: "Default"}, Orientation=$orientation, ScaleMode=${activeScale.id}, Source=${srcW}x${srcH}, CanvasSize=${w}x${h}"
        )
        compositor.setCanvasSize(w, h)
        videoPlayerManager.updateStreamCanvasDimensions(w, h)
        _canvasDimensions.value = w to h
    }

    private fun startScreenCaptureInternal(
        mp: MediaProjection,
        resolutionName: String,
        isPortrait: Boolean,
        matchDisplayOrientation: Boolean = (_activeCanvasMode.value == CanvasMode.VERTICAL)
    ) {
        _isScreenCaptureInterrupted.value = false
        compositor.isScreenCaptureInterrupted = false
        lastScreenCaptureCallbackElapsedMs = SystemClock.elapsedRealtime()
        screenCaptureManager.startScreenCapture(
            mediaProjection = mp,
            resolutionName = resolutionName,
            isPortraitStream = isPortrait,
            matchDisplayOrientation = matchDisplayOrientation,
            onCaptureError = { msg, fatal ->
                _captureWarning.value = msg
                rtmpClient.setCaptureError(msg, fatal)
            },
            onProjectionStoppedBySystem = {
                handleProjectionStoppedBySystem()
            }
        ) { bitmap ->
            if (_isScreenCaptureInterrupted.value) {
                _isScreenCaptureInterrupted.value = false
                compositor.isScreenCaptureInterrupted = false
            }
            if (!bitmap.isRecycled) {
                lastScreenCaptureCallbackElapsedMs = SystemClock.elapsedRealtime()
                if (_captureWarning.value != null) {
                    _captureWarning.value = null
                }
            }
            rtmpClient.recordCapturedFrame(
                isVirtualDisplayCreated = screenCaptureManager.isCapturing(),
                callbackCount = screenCaptureManager.callbackCount,
                lastCapturedTimeMs = screenCaptureManager.lastFrameTimeMs,
                capturedFps = screenCaptureManager.capturedFps,
                blackCount = screenCaptureManager.blackFrameCount
            )
            compositor.updateScreenFrame(bitmap)
        }
    }

    internal fun handleProjectionStoppedBySystem() {
        Log.w(TAG, "MediaProjection stopped by system/screen-lock; keeping RTMP + mic + non-screen layers alive and showing Pause/BRB inside SCREEN layer.")
        CrashReportManager.recordBreadcrumb(TAG, "MediaProjection stopped by system (BRB inside SCREEN layer)")
        StreamDiagnosticLogger.logEvent("SCREEN_CAPTURE_STOPPED", "MediaProjection stopped by system")
        screenCaptureManager.stopScreenCapture()
        compositor.clearScreenFrame()
        compositor.isScreenCaptureInterrupted = true
        _isScreenCaptureInterrupted.value = true
        _captureWarning.value = "Screen capture stopped by system. Resume from notification or Studio."
        mediaProjectionFieldClearOnly()
        audioEncoder?.refreshInternalAudioCapture(null)
    }

    private fun mediaProjectionFieldClearOnly() {
        mediaProjectionRaw = null
        rtmpClient.setMediaProjectionGranted(false)
    }

    private var mediaProjectionRaw: MediaProjection? = null

    var mediaProjection: MediaProjection?
        get() = mediaProjectionRaw
        set(value) {
            mediaProjectionRaw = value
            if (value != null) {
                _isScreenCaptureInterrupted.value = false
                compositor.isScreenCaptureInterrupted = false
                _captureWarning.value = null
                rtmpClient.setMediaProjectionGranted(true)
                audioEncoder?.refreshInternalAudioCapture(value)
                browserLayerManager.updateInternalAudio(
                    isInternalMuted = _isInternalMuted.value,
                    hasInternalCapture = audioEncoder?.isInternalAudioCaptureActive() == true
                )
                val profile = _currentProfile.value
                val resolutionName = profile?.resolution ?: "720p"
                val isPortrait = false
                startScreenCaptureInternal(value, resolutionName, isPortrait)
            } else {
                audioEncoder?.setMediaProjection(null)
                rtmpClient.setMediaProjectionGranted(false)
                screenCaptureManager.stopScreenCapture()
                compositor.clearScreenFrame()
            }
        }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    fun startCameraCapture(isFront: Boolean = true) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            mainHandler.post { startCameraCapture(isFront) }
            return
        }
        if (engineLifecycleOwner != null && activeCameraIsFront == isFront) {
            return
        }
        activeCameraIsFront = isFront
        if (engineLifecycleOwner == null) {
            engineLifecycleOwner = EngineLifecycleOwner().apply { start() }
        } else {
            engineLifecycleOwner?.start()
        }
        cameraCaptureManager.startCamera(engineLifecycleOwner!!, isFront) { bitmap ->
            rtmpClient.recordCapturedFrame(
                isVirtualDisplayCreated = screenCaptureManager.isCapturing(),
                callbackCount = screenCaptureManager.callbackCount,
                lastCapturedTimeMs = screenCaptureManager.lastFrameTimeMs,
                capturedFps = screenCaptureManager.capturedFps,
                blackCount = screenCaptureManager.blackFrameCount
            )
            compositor.updateCameraFrame(bitmap)
        }
    }

    fun stopCameraCapture() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            mainHandler.post { stopCameraCapture() }
            return
        }
        if (engineLifecycleOwner == null && activeCameraIsFront == null) return
        activeCameraIsFront = null
        try {
            cameraCaptureManager.stopCamera()
        } catch (_: Exception) {}
        engineLifecycleOwner?.stop()
        engineLifecycleOwner = null
    }

    fun setGoLiveRequested(requested: Boolean) {
        _goLiveRequested.value = requested
    }

    fun isActiveOrStartingSession(): Boolean {
        return _goLiveRequested.value || _isPaused.value || isSessionLive()
    }

    fun isSessionLive(): Boolean {
        return rtmpClient.streamState.value in setOf(
            StreamState.LIVE,
            StreamState.STALLED,
            StreamState.CONNECTING,
            StreamState.PREPARING,
            StreamState.RECONNECTING,
            StreamState.PAUSED
        )
    }

    fun reconnectStream(): Boolean {
        if (!isSessionLive() && rtmpClient.streamState.value != StreamState.ERROR) {
            return false
        }
        videoEncoder?.requestKeyFrame()
        return rtmpClient.manualReconnect()
    }

    fun activateScene(
        sceneId: Long,
        preloadedSources: List<SourceEntity>? = null,
        restartMediaFromStart: Boolean = true,
        timeoutMs: Long = SCENE_STAGING_TIMEOUT_MS
    ): Job {
        lateinit var job: Job
        val token: Long
        synchronized(sceneActivationMutex) {
            token = ++latestSceneActivationToken
            val prev = pendingSceneActivationJob
            if (prev != null && prev.isActive) {
                prev.cancel()
            }
            job = scope.launch(start = CoroutineStart.LAZY) {
                activateSceneWithToken(
                    sceneId = sceneId,
                    token = token,
                    preloadedSources = preloadedSources,
                    restartMediaFromStart = restartMediaFromStart,
                    timeoutMs = timeoutMs
                )
            }
            pendingSceneActivationJob = job
        }
        job.start()
        return job
    }

    suspend fun activateSceneAndAwait(
        sceneId: Long,
        preloadedSources: List<SourceEntity>? = null,
        restartMediaFromStart: Boolean = true,
        timeoutMs: Long = SCENE_STAGING_TIMEOUT_MS
    ) {
        val currentJob = currentCoroutineContext()[Job]
        val token: Long
        val prev: Job?
        synchronized(sceneActivationMutex) {
            token = ++latestSceneActivationToken
            prev = pendingSceneActivationJob
            pendingSceneActivationJob = currentJob
        }
        if (prev != null && prev !== currentJob && prev.isActive) {
            prev.cancel()
        }
        activateSceneWithToken(
            sceneId = sceneId,
            token = token,
            preloadedSources = preloadedSources,
            restartMediaFromStart = restartMediaFromStart,
            timeoutMs = timeoutMs
        )
    }

    private suspend fun activateSceneWithToken(
        sceneId: Long,
        token: Long,
        preloadedSources: List<SourceEntity>?,
        restartMediaFromStart: Boolean,
        timeoutMs: Long
    ) {
        val myJob = currentCoroutineContext()[Job]
        try {
            val sources = preloadedSources ?: withContext(Dispatchers.IO) {
                com.zerolag.livestudio.data.database.AppDatabase.getInstance(context)
                    .sourceDao()
                    .getSourcesForSceneList(sceneId)
            }
            if (latestSceneActivationToken != token) {
                cancelAllStagedHolders()
                return
            }

            // Fast path when updating layers within the same already-active scene without restarting media
            if (!restartMediaFromStart && _activeSceneId.value == sceneId) {
                setActiveSources(
                    sources = sources,
                    restartMediaFromStart = false,
                    activeSceneId = sceneId
                )
                return
            }

            val effectiveRestartMediaFromStart = restartMediaFromStart || (_activeSceneId.value != sceneId)
            val (canvasW, canvasH) = _canvasDimensions.value
            videoPlayerManager.updateStreamCanvasDimensions(canvasW, canvasH)
            gifPlayerManager.updateStreamCanvasDimensions(canvasW, canvasH)

            // Preload visible IMAGE bitmaps in background before committing
            withContext(Dispatchers.IO) {
                for (src in sources) {
                    if (!isActive || latestSceneActivationToken != token) break
                    if (src.sourceType == SourceType.IMAGE && src.isVisible) {
                        val uri = try { JSONObject(src.configJson).optString("imageUri", "") } catch (_: Exception) { "" }
                        if (uri.isNotEmpty()) {
                            compositor.preloadImage(uri)
                        }
                    }
                }
            }
            if (latestSceneActivationToken != token) {
                cancelAllStagedHolders()
                return
            }

            val targetFps = _currentProfile.value?.fps ?: com.zerolag.livestudio.capture.BrowserLayerManager.DEFAULT_STREAM_FPS
            val hasInternalCapture = audioEncoder?.isInternalAudioCaptureActive() == true

            val completedIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
            val expectedIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
            val allStagedReady = CompletableDeferred<Unit>()

            val onLayerReadyOrFailed: (Long) -> Unit = { id ->
                completedIds.add(id)
                if (expectedIds.isNotEmpty() && completedIds.containsAll(expectedIds)) {
                    allStagedReady.complete(Unit)
                }
            }

            val videoStaged = videoPlayerManager.stageSources(
                sources = sources,
                canvasWidth = canvasW,
                canvasHeight = canvasH,
                onLayerReadyOrFailed = onLayerReadyOrFailed
            )
            val gifStaged = gifPlayerManager.stageSources(
                sources = sources,
                canvasWidth = canvasW,
                canvasHeight = canvasH,
                onLayerReadyOrFailed = onLayerReadyOrFailed
            )
            val browserStaged = browserLayerManager.stageSources(
                sources = sources,
                isInternalMuted = _isInternalMuted.value,
                hasInternalCapture = hasInternalCapture,
                targetFps = targetFps,
                onLayerReadyOrFailed = onLayerReadyOrFailed
            )

            val allIds = videoStaged + gifStaged + browserStaged
            if (allIds.isEmpty()) {
                allStagedReady.complete(Unit)
            } else {
                expectedIds.addAll(allIds)
                if (completedIds.containsAll(expectedIds)) {
                    allStagedReady.complete(Unit)
                }
            }

            if (latestSceneActivationToken != token) {
                cancelAllStagedHolders()
                return
            }

            withTimeoutOrNull(timeoutMs.coerceAtLeast(100L)) {
                allStagedReady.await()
            }

            if (latestSceneActivationToken != token) {
                cancelAllStagedHolders()
                return
            }

            // Atomic commit: flip active scene + sources, promote staged holders, release unshared old holders
            val prevSceneId = _activeSceneId.value
            _activeSceneId.value = sceneId
            _activeSources.value = sources

            videoPlayerManager.commitStagedSources(
                sources = sources,
                internalVolume = _internalVolume.value,
                isInternalMuted = _isInternalMuted.value,
                restartFromStart = effectiveRestartMediaFromStart
            )
            gifPlayerManager.commitStagedSources(
                sources = sources,
                globallyPaused = _isPaused.value,
                restartFromStart = effectiveRestartMediaFromStart
            )
            browserLayerManager.commitStagedSources(
                sources = sources,
                isPaused = _isPaused.value,
                isInternalMuted = _isInternalMuted.value,
                hasInternalCapture = hasInternalCapture,
                targetFps = targetFps,
                restartFromStart = effectiveRestartMediaFromStart
            )
            if (_isPaused.value) {
                gifPlayerManager.pauseAll()
            }
            updateCanvasSizeFromProfile(_currentProfile.value)

            if (isSessionLive()) {
                LiveSessionTracker.updateActiveScene(context, sceneId)
                if (prevSceneId != sceneId) {
                    StreamDiagnosticLogger.logEvent("SCENE_CHANGE", "sceneId=$sceneId")
                }
                val diag = rtmpClient.diagnostics.value
                Log.i(
                    TAG,
                    "Smooth scene switch (sceneId=$sceneId, staged=${allIds.size}, ready=${completedIds.size}); PTS continuity active (videoPts=${diag.lastVideoTimestampMs}ms, audioPts=${diag.lastAudioTimestampMs}ms)"
                )
            }
        } catch (ce: CancellationException) {
            cancelAllStagedHolders()
            throw ce
        } finally {
            synchronized(sceneActivationMutex) {
                if (pendingSceneActivationJob === myJob) {
                    pendingSceneActivationJob = null
                }
            }
        }
    }

    private fun cancelAllStagedHolders() {
        videoPlayerManager.cancelStagedSources()
        gifPlayerManager.cancelStagedSources()
        browserLayerManager.cancelStagedSources()
    }

    fun setActiveSources(
        sources: List<SourceEntity>,
        restartMediaFromStart: Boolean = false,
        activeSceneId: Long? = null
    ) {
        val resolvedSceneId = activeSceneId ?: sources.firstOrNull()?.sceneId
        val prevSceneId = _activeSceneId.value
        if (resolvedSceneId != null) {
            _activeSceneId.value = resolvedSceneId
        }
        val (canvasW, canvasH) = _canvasDimensions.value
        videoPlayerManager.updateStreamCanvasDimensions(canvasW, canvasH)
        gifPlayerManager.updateStreamCanvasDimensions(canvasW, canvasH)
        _activeSources.value = sources
        videoPlayerManager.syncSources(sources, _internalVolume.value, _isInternalMuted.value, restartFromStart = restartMediaFromStart)
        gifPlayerManager.syncSources(sources, restartFromStart = restartMediaFromStart)
        browserLayerManager.syncSources(
            sources = sources,
            isPaused = _isPaused.value,
            isInternalMuted = _isInternalMuted.value,
            hasInternalCapture = audioEncoder?.isInternalAudioCaptureActive() == true,
            targetFps = _currentProfile.value?.fps ?: com.zerolag.livestudio.capture.BrowserLayerManager.DEFAULT_STREAM_FPS,
            forceReloadAutoRefresh = restartMediaFromStart
        )
        if (_isPaused.value) {
            gifPlayerManager.pauseAll()
        }
        updateCanvasSizeFromProfile(_currentProfile.value)
        if (isSessionLive()) {
            if (resolvedSceneId != null) {
                LiveSessionTracker.updateActiveScene(context, resolvedSceneId)
                if (prevSceneId != resolvedSceneId) {
                    StreamDiagnosticLogger.logEvent("SCENE_CHANGE", "sceneId=$resolvedSceneId")
                }
            }
            val diag = rtmpClient.diagnostics.value
            Log.i(
                TAG,
                "Scene switch (sceneId=$resolvedSceneId); PTS continuity active (videoPts=${diag.lastVideoTimestampMs}ms, audioPts=${diag.lastAudioTimestampMs}ms)"
            )
        }
    }

    fun setBrbActive(active: Boolean) {
        _isBrbActive.value = active
    }

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private var prePauseMicMuted = _isMicMuted.value
    private var prePauseInternalMuted = _isInternalMuted.value

    fun setPaused(paused: Boolean) {
        val wasPaused = _isPaused.value
        _isPaused.value = paused
        rtmpClient.setPausedState(paused, notifyBitrateRestore = paused)
        val diag = rtmpClient.diagnostics.value
        Log.i(
            TAG,
            "Stream pause state -> $paused; audio/video silence & PTS continuity preserved (videoPts=${diag.lastVideoTimestampMs}ms, audioPts=${diag.lastAudioTimestampMs}ms)"
        )
        if (paused) {
            resumeVerifyJob?.cancel()
            resumeVerifyJob = null
            resumeBitrateRampJob?.cancel()
            resumeBitrateRampJob = null
            if (!wasPaused) {
                prePauseMicMuted = _isMicMuted.value
                prePauseInternalMuted = _isInternalMuted.value
            }
            applyMicMutedState(true)
            applyInternalMutedState(true)
            videoPlayerManager.pauseAll()
            gifPlayerManager.pauseAll()
            browserLayerManager.pauseAll()
            videoEncoder?.requestKeyFrame()
            StreamDiagnosticLogger.logEvent(
                "PAUSE",
                "state=${rtmpClient.streamState.value} bytes=${rtmpClient.getTotalBytesSent()} queue=${rtmpClient.pendingQueueSize}"
            )
        } else {
            if (wasPaused) {
                applyMicMutedState(prePauseMicMuted)
                applyInternalMutedState(prePauseInternalMuted)
            }
            videoPlayerManager.resumeAll()
            gifPlayerManager.resumeAll()
            browserLayerManager.resumeAll()
            videoEncoder?.requestKeyFrame()
            startResumeBitrateRamp()
            val bytesAtResume = rtmpClient.getActualSocketBytesSent()
            StreamDiagnosticLogger.logEvent(
                "RESUME",
                "state=${rtmpClient.streamState.value} bytes=${rtmpClient.getTotalBytesSent()} queue=${rtmpClient.pendingQueueSize}"
            )
            resumeVerifyJob?.cancel()
            if (rtmpClient.isSessionPublishing()) {
                resumeVerifyJob = scope.launch(Dispatchers.Default) {
                    delay(resumeVerifyDelayMsForTest.coerceAtLeast(50L))
                    if (isActive) {
                        verifyPostResumeProgress(bytesAtResume)
                    }
                }
            }
        }
    }

    internal fun startResumeBitrateRamp(): Job? {
        resumeBitrateRampJob?.cancel()
        val ve = videoEncoder ?: return null
        val targetBitrate = getEffectiveTargetVideoBitrateKbps()
        val audioBitrate = _currentProfile.value?.audioBitrateKbps ?: 128
        val startBitrate = (targetBitrate * 0.5f).roundToInt().coerceAtLeast(300)
        ve.setVideoBitrate(startBitrate)
        rtmpClient.senderPacer.updateTargetBitrate(startBitrate + audioBitrate)

        val stepDelayMs = resumeRampStepDelayMsForTest.coerceAtLeast(5L)
        resumeBitrateRampJob = scope.launch(Dispatchers.Default) {
            for (step in 1..RESUME_RAMP_STEPS) {
                delay(stepDelayMs)
                if (!isActive || _isPaused.value) break
                val effectiveTarget = getEffectiveTargetVideoBitrateKbps()
                val fraction = 0.5f + (0.5f * step.toFloat() / RESUME_RAMP_STEPS.toFloat())
                val nextBitrate = (effectiveTarget * fraction).roundToInt().coerceIn(300, effectiveTarget)
                videoEncoder?.setVideoBitrate(nextBitrate)
                rtmpClient.senderPacer.updateTargetBitrate(nextBitrate + audioBitrate)
            }
        }
        return resumeBitrateRampJob
    }

    internal fun verifyPostResumeProgress(bytesAtResume: Long): Boolean {
        if (_isPaused.value) return false
        if (rtmpClient.streamState.value != StreamState.LIVE) return false
        if (!rtmpClient.isSessionPublishing() || !rtmpClient.isRealSocketConnected()) return false
        if (rtmpClient.getActualSocketBytesSent() <= bytesAtResume) {
            StreamDiagnosticLogger.logEvent(
                "WATCHDOG_TRIGGER",
                "No send progress after resume (bytes=$bytesAtResume)"
            )
            rtmpClient.onConnectionLost("No send progress after resume")
            return true
        }
        return false
    }

    fun setHoldScreenFrame(hold: Boolean) {
        isScreenFrameHeld = hold
        compositor.setHoldScreenFrame(hold)
    }

    fun onAppForegroundChanged(isForeground: Boolean) {
        val prev = isAppForeground
        isAppForeground = isForeground
        if (prev != isForeground && (isSessionLive() || _goLiveRequested.value)) {
            StreamDiagnosticLogger.logEvent(
                if (isForeground) "APP_FOREGROUND" else "APP_BACKGROUND"
            )
        }
        refreshHoldScreenFrameState()
    }

    fun refreshHoldScreenFrameState() {
        val shouldHold = isAppForeground &&
            rtmpClient.streamState.value == StreamState.LIVE &&
            studioPrefs.isFreezeScreenInStudioSync()
        setHoldScreenFrame(shouldHold)
    }

    fun setOverlayRect(rect: android.graphics.Rect?, screenWidth: Int = 0, screenHeight: Int = 0) {
        compositor.setOverlayRect(rect, screenWidth, screenHeight)
    }

    fun getOwnAudioSessionIds(): Set<Int> = audioEncoder?.getOwnAudioSessionIds() ?: emptySet()

    fun getMicAudioSessionId(): Int = audioEncoder?.getMicAudioSessionId() ?: -1

    fun getInternalAudioSessionId(): Int = audioEncoder?.getInternalAudioSessionId() ?: -1

    fun getMicAudioSource(): Int = audioEncoder?.getMicAudioSource() ?: android.media.MediaRecorder.AudioSource.MIC

    fun getMicAudioSourceName(): String {
        val source = getMicAudioSource()
        return com.zerolag.livestudio.streaming.service.LiveStreamService.audioSourceToName(source)
    }

    fun hasStaleMicForDualMic(): Boolean = audioEncoder?.isMicCreatedWithDualMicActive() == false
    fun isMicCreatedWithDualMicActive(): Boolean = audioEncoder?.isMicCreatedWithDualMicActive() == true

    fun markWorkingMicSourceForSession(source: Int) {
        val safeSource = when (source) {
            android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION,
            android.media.MediaRecorder.AudioSource.UNPROCESSED,
            android.media.MediaRecorder.AudioSource.MIC -> source
            else -> android.media.MediaRecorder.AudioSource.MIC
        }
        sessionWorkingMicSource = safeSource
    }

    fun getSessionWorkingMicSource(): Int? = sessionWorkingMicSource

    fun recreateMicAudioRecord(
        audioSource: Int = android.media.MediaRecorder.AudioSource.MIC,
        dualMicActive: Boolean = studioPrefs.isDualMicEnabledSync() &&
            com.example.DualMicAccessibilityService.isServiceConnected.value
    ): Boolean {
        val ae = audioEncoder ?: return false
        val prevSource = getMicAudioSourceName()
        val recreated = ae.recreateMicAudioRecord(audioSource, dualMicActive = dualMicActive)
        if (recreated) {
            val newSource = getMicAudioSourceName()
            _dualMicDiagnostics.value = _dualMicDiagnostics.value.copy(
                currentMicSource = newSource,
                echoCancellationMode = ae.getEchoCancellationMode(),
                aecStatus = ae.aecStatus.value,
                nsStatus = ae.nsStatus.value
            )
            syncAudioGlitchLoggerContext()
            val eventType = if (newSource != prevSource) "MIC_SOURCE_CHANGED" else "MIC_RECREATED"
            AudioGlitchLogger.logEvent(eventType, "prev=$prevSource new=$newSource")
        }
        return recreated
    }

    fun onDualMicAccessibilityChanged(connected: Boolean) {
        val prev = lastObservedDualMicConnected
        lastObservedDualMicConnected = connected
        if (prev == connected) return
        if (!isSessionLive() || audioEncoder == null) return
        if (!studioPrefs.isDualMicEnabledSync()) return
        val reason = if (connected) "service_connected" else "service_disconnected"
        scheduleDebouncedMicRecreate(reason = reason, useDualMicSources = connected)
    }

    fun onDualMicPreferenceChanged(enabled: Boolean) {
        if (!isSessionLive() || audioEncoder == null) return
        val serviceConnected = com.example.DualMicAccessibilityService.isServiceConnected.value
        val useDual = enabled && serviceConnected
        val reason = if (enabled) "toggle_on" else "toggle_off"
        scheduleDebouncedMicRecreate(reason = reason, useDualMicSources = useDual)
    }

    internal fun scheduleDebouncedMicRecreate(reason: String, useDualMicSources: Boolean): Job? {
        if (!isSessionLive() || audioEncoder == null) return null
        return synchronized(dualMicRefreshLock) {
            dualMicRecreateJob?.cancel()
            val nowMs = elapsedMillisProviderForTest()
            val minGapMs = micRecreateDebounceMsForTest.coerceAtLeast(0L)
            val elapsedSinceLast = if (lastMicRecreateElapsedMs >= 0L) nowMs - lastMicRecreateElapsedMs else Long.MAX_VALUE
            val waitMs = if (elapsedSinceLast in 0L until minGapMs) (minGapMs - elapsedSinceLast) else 0L
            val job = scope.launch(Dispatchers.IO) {
                if (waitMs > 0L) {
                    delay(waitMs)
                }
                if (!isActive || !isSessionLive()) return@launch
                lastMicRecreateElapsedMs = elapsedMillisProviderForTest()
                performMicOnlyRecreateNow(reason = reason, useDualMicSources = useDualMicSources)
            }
            dualMicRecreateJob = job
            job
        }
    }

    internal fun performMicOnlyRecreateNow(reason: String, useDualMicSources: Boolean): Int? {
        val ae = audioEncoder ?: return null
        if (!isSessionLive()) return null
        val prevSource = getMicAudioSourceName()
        val sources = ae.buildMicSourcePriorityOrder(
            useDualMicSourceOrder = useDualMicSources,
            preferredMicSource = sessionWorkingMicSource ?: _micSourcePreference.value.androidAudioSource()
        )
        val chosen = ae.recreateMicWithPriorityOrder(sources, dualMicActive = useDualMicSources)
        if (chosen != null) {
            if (useDualMicSources) {
                markWorkingMicSourceForSession(chosen)
            }
            val sourceName = com.zerolag.livestudio.streaming.service.LiveStreamService.audioSourceToName(chosen)
            _dualMicDiagnostics.value = _dualMicDiagnostics.value.copy(
                currentMicSource = sourceName,
                echoCancellationMode = ae.getEffectiveEchoCancellationMode(),
                aecStatus = ae.aecStatus.value,
                nsStatus = ae.nsStatus.value
            )
            syncAudioGlitchLoggerContext()
            StreamDiagnosticLogger.logEvent(
                "MIC_RECREATED",
                "reason=$reason source=$sourceName"
            )
            val glitchType = if (sourceName != prevSource) "MIC_SOURCE_CHANGED" else "MIC_RECREATED"
            AudioGlitchLogger.logEvent(glitchType, "reason=$reason prev=$prevSource source=$sourceName")
            Log.i(TAG, "Dual Mic hot-refreshed mic AudioRecord (reason=$reason, source=$sourceName)")
        }
        return chosen
    }

    fun updateDualMicRecordingDiagnostics(
        ourMicSilenced: Boolean,
        otherAppMicSource: String?,
        otherAppMicSilenced: Boolean = false
    ) {
        val cur = _dualMicDiagnostics.value
        val micSourceName = getMicAudioSourceName()
        if (cur.ourMicSilenced != ourMicSilenced ||
            cur.otherAppMicSource != otherAppMicSource ||
            cur.otherAppMicSilenced != otherAppMicSilenced ||
            cur.currentMicSource != micSourceName
        ) {
            _dualMicDiagnostics.value = cur.copy(
                ourMicSilenced = ourMicSilenced,
                otherAppMicSource = otherAppMicSource,
                otherAppMicSilenced = otherAppMicSilenced,
                currentMicSource = micSourceName
            )
        }
    }

    fun recordMicRecoveryAttempt(attempt: Int, usedVoiceRecognition: Boolean) {
        val cur = _dualMicDiagnostics.value
        _dualMicDiagnostics.value = cur.copy(
            recoveryAttempts = attempt,
            usedVoiceRecognitionFallback = cur.usedVoiceRecognitionFallback || usedVoiceRecognition,
            currentMicSource = getMicAudioSourceName()
        )
    }

    fun refreshIdleAudioRecordingDiagnostics(ctx: Context = context) {
        if (isSessionLive()) return
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
            val snapshots = com.zerolag.livestudio.streaming.service.LiveStreamService
                .toRecordingSnapshots(am.activeRecordingConfigurations)
            val ownIds = getOwnAudioSessionIds()
            val otherSource = com.zerolag.livestudio.streaming.service.LiveStreamService
                .extractOtherAppMicSourceName(snapshots, ownIds)
            val otherSilenced = com.zerolag.livestudio.streaming.service.LiveStreamService
                .isOtherAppMicSilenced(snapshots, ownIds)
            val cur = _dualMicDiagnostics.value
            if (cur.ourMicSilenced || cur.otherAppMicSource != otherSource || cur.otherAppMicSilenced != otherSilenced) {
                _dualMicDiagnostics.value = cur.copy(
                    ourMicSilenced = false,
                    otherAppMicSource = otherSource,
                    otherAppMicSilenced = otherSilenced
                )
            }
        } catch (_: Exception) {}
    }

    private var isRendering = false

    internal fun isNetworkCurrentlyAvailable(): Boolean {
        networkAvailableOverrideForTest?.let { return it }
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return synchronized(networkLock) { currentBoundNetwork != null }
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            synchronized(networkLock) { currentBoundNetwork != null }
        }
    }

    internal fun getEffectiveTargetVideoBitrateKbps(): Int {
        val baseBitrate = (_currentProfile.value?.videoBitrateKbps ?: videoEncoder?.getBaseBitrateKbps() ?: 3500)
            .coerceAtLeast(500)
        var effective = baseBitrate
        if (isMobileNetworkCapActive) {
            effective = minOf(effective, MOBILE_BITRATE_CAP_KBPS)
        }
        val thermalCap = currentThermalBitrateCapKbps
        if (thermalCap > 0) {
            effective = minOf(effective, thermalCap)
        }
        return effective.coerceAtLeast(300)
    }

    internal fun applyAdjustedVideoBitrate(newBitrateKbps: Int) {
        var effectiveBitrate = newBitrateKbps
        if (isMobileNetworkCapActive) {
            effectiveBitrate = minOf(effectiveBitrate, MOBILE_BITRATE_CAP_KBPS)
        }
        val cap = currentThermalBitrateCapKbps
        if (cap > 0) {
            effectiveBitrate = minOf(effectiveBitrate, cap)
        }
        videoEncoder?.setVideoBitrate(effectiveBitrate)
    }

    private fun applyEffectiveVideoBitrateAndFps(targetBitrateKbps: Int, targetFps: Int) {
        val audioBitrate = _currentProfile.value?.audioBitrateKbps ?: 128
        renderTargetFps = targetFps.coerceAtLeast(15)
        rtmpClient.setTargetBitrateKbps(targetBitrateKbps, audioBitrate)
        val appliedBitrate = minOf(targetBitrateKbps, rtmpClient.getCurrentBitrateSettingKbps())
        videoEncoder?.setVideoBitrate(appliedBitrate)
        browserLayerManager.updateStreamFps(renderTargetFps)
        if (rtmpClient.isSessionPublishing()) {
            val (w, h) = _canvasDimensions.value
            val sampleRate = _currentProfile.value?.audioSampleRateHz ?: 48000
            rtmpClient.sendOnMetaData(w, h, renderTargetFps, targetBitrateKbps, sampleRate)
        }
    }

    private fun showNetworkPolicyNotice(message: String) {
        _networkPolicyNotice.value = message
        networkPolicyNoticeClearJob?.cancel()
        networkPolicyNoticeClearJob = scope.launch(Dispatchers.Default) {
            delay(6_000L)
            if (isActive && _networkPolicyNotice.value == message) {
                _networkPolicyNotice.value = null
            }
        }
    }

    internal fun handleTransportTypeChanged(newTransport: String) {
        if (newTransport == "None" || newTransport == "Unknown") return
        val prev = lastPolicyTransportType
        lastPolicyTransportType = newTransport
        if (!isSessionLive()) return
        if (prev == newTransport) return

        if (newTransport == "Mobile") {
            wifiRestoreJob?.cancel()
            wifiRestoreJob = null
            val profileBitrate = (_currentProfile.value?.videoBitrateKbps ?: videoEncoder?.getBaseBitrateKbps() ?: 3500)
                .coerceAtLeast(500)
            val profileFps = (_currentProfile.value?.fps ?: videoEncoder?.getFps() ?: 30).coerceAtLeast(15)
            isMobileNetworkCapActive = true
            val cappedBitrate = getEffectiveTargetVideoBitrateKbps()
            val cappedFps = minOf(profileFps, MOBILE_FPS_CAP)
            val finalFps = minOf(
                cappedFps,
                if (currentThermalBitrateCapKbps > 0) renderTargetFps else profileFps
            )
            applyEffectiveVideoBitrateAndFps(cappedBitrate, finalFps)
            StreamDiagnosticLogger.logEvent(
                "NETWORK_BITRATE_POLICY",
                "from=${prev ?: "Unknown"} to=Mobile profileBitrate=${profileBitrate}Kbps appliedBitrate=${cappedBitrate}Kbps fps=$finalFps"
            )
            showNetworkPolicyNotice("Switched to mobile data, bitrate lowered")
        } else if (newTransport == "WiFi" && (isMobileNetworkCapActive || prev == "Mobile")) {
            wifiRestoreJob?.cancel()
            val fromLabel = prev ?: "Mobile"
            val delayMs = wifiRestoreDelayMsForTest.coerceAtLeast(10L)
            wifiRestoreJob = scope.launch(Dispatchers.Default) {
                delay(delayMs)
                if (!isActive || !isSessionLive() || lastPolicyTransportType != "WiFi") return@launch
                isMobileNetworkCapActive = false
                val restoredBitrate = getEffectiveTargetVideoBitrateKbps()
                val profileFps = (_currentProfile.value?.fps ?: videoEncoder?.getFps() ?: 30).coerceAtLeast(15)
                val restoredFps = if (currentThermalBitrateCapKbps > 0) renderTargetFps else profileFps
                applyEffectiveVideoBitrateAndFps(restoredBitrate, restoredFps)
                StreamDiagnosticLogger.logEvent(
                    "NETWORK_BITRATE_POLICY",
                    "from=$fromLabel to=WiFi restoredBitrate=${restoredBitrate}Kbps fps=$restoredFps"
                )
                _networkPolicyNotice.value = null
            }
        }
    }

    private fun registerStreamNetworkCallback() {
        synchronized(networkLock) {
            if (streamNetworkCallback != null) return
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
                currentBoundNetwork = runCatching { cm.activeNetwork }.getOrNull()
                rtmpClient.setPreferredNetwork(currentBoundNetwork)
                lastPolicyTransportType = readDiagnosticNetworkType()
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        handleNetworkAvailableInternal(network)
                    }

                    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                        val transport = when {
                            networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
                            networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile"
                            networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                            else -> "Other"
                        }
                        handleTransportTypeChanged(transport)
                    }

                    override fun onLost(network: Network) {
                        handleNetworkLostInternal(network)
                    }
                }
                cm.registerDefaultNetworkCallback(callback)
                streamNetworkCallback = callback
                Log.i(TAG, "Stream NetworkCallback registered (initialActive=${currentBoundNetwork != null}, net=$lastPolicyTransportType)")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to register stream NetworkCallback: ${e.message}")
            }
        }
    }

    private fun unregisterStreamNetworkCallback() {
        wifiRestoreJob?.cancel()
        wifiRestoreJob = null
        networkPolicyNoticeClearJob?.cancel()
        networkPolicyNoticeClearJob = null
        isMobileNetworkCapActive = false
        lastPolicyTransportType = null
        _networkPolicyNotice.value = null
        synchronized(networkLock) {
            val cb = streamNetworkCallback
            streamNetworkCallback = null
            currentBoundNetwork = null
            rtmpClient.setPreferredNetwork(null)
            if (cb != null) {
                try {
                    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    cm?.unregisterNetworkCallback(cb)
                    Log.i(TAG, "Stream NetworkCallback unregistered")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to unregister stream NetworkCallback: ${e.message}")
                }
            }
        }
    }

    private fun handleNetworkLostInternal(network: Network?) {
        try {
            synchronized(networkLock) {
                if (network != null && currentBoundNetwork != null && currentBoundNetwork != network) {
                    return
                }
                currentBoundNetwork = null
                rtmpClient.setPreferredNetwork(null)
            }
            if (isSessionLive()) {
                StreamDiagnosticLogger.logEvent(
                    "NETWORK_CHANGE",
                    "status=lost net=${readDiagnosticNetworkType()}"
                )
                rtmpClient.onConnectionLost("Network disconnected")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error handling network lost: ${e.message}")
        }
    }

    private fun handleNetworkAvailableInternal(network: Network, forceNewNetwork: Boolean? = null) {
        try {
            val isNewNetwork = synchronized(networkLock) {
                val prev = currentBoundNetwork
                val switched = forceNewNetwork ?: (prev != null && prev != network)
                currentBoundNetwork = network
                switched
            }
            val transport = readDiagnosticNetworkType()
            if (isSessionLive()) {
                StreamDiagnosticLogger.logEvent(
                    "NETWORK_CHANGE",
                    "status=available switched=$isNewNetwork net=$transport"
                )
                handleTransportTypeChanged(transport)
                rtmpClient.onNetworkAvailable(network, isNewNetwork = isNewNetwork)
            } else {
                rtmpClient.setPreferredNetwork(network)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error handling network available: ${e.message}")
        }
    }

    internal fun handleNetworkLostForTest(network: Network? = null) = handleNetworkLostInternal(network)
    internal fun handleNetworkAvailableForTest(network: Network, isNewNetwork: Boolean = true) =
        handleNetworkAvailableInternal(network, forceNewNetwork = isNewNetwork)
    internal fun isNetworkCallbackRegisteredForTest(): Boolean =
        synchronized(networkLock) { streamNetworkCallback != null }

    suspend fun startStreaming(profile: StreamProfileEntity): Boolean {
        if (rtmpClient.streamState.value == StreamState.LIVE ||
            rtmpClient.streamState.value == StreamState.STALLED ||
            rtmpClient.streamState.value == StreamState.CONNECTING ||
            rtmpClient.streamState.value == StreamState.PREPARING ||
            rtmpClient.streamState.value == StreamState.RECONNECTING
        ) {
            Log.w(TAG, "Engine is already streaming or connecting (${rtmpClient.streamState.value}). Ignoring duplicate startStreaming call.")
            return true
        }

        _goLiveRequested.value = true
        isMobileNetworkCapActive = false
        registerStreamNetworkCallback()

        if (_activeSceneId.value == null || _activeSources.value.isEmpty()) {
            withContext(Dispatchers.IO) {
                try {
                    val db = com.zerolag.livestudio.data.database.AppDatabase.getInstance(context)
                    val activeCanvas = _activeCanvasMode.value
                    val scenes = db.sceneDao().getScenesByModeSync(activeCanvas.id)
                    val targetId = _activeSceneId.value?.takeIf { id -> scenes.any { it.id == id } }
                        ?: studioPrefs.getLastActiveSceneIdSync(activeCanvas)?.takeIf { id -> scenes.any { it.id == id } }
                        ?: scenes.firstOrNull { it.isDefault }?.id
                        ?: scenes.firstOrNull()?.id
                    if (targetId != null) {
                        _activeSceneId.value = targetId
                        if (_activeSources.value.isEmpty()) {
                            _activeSources.value = db.sourceDao().getSourcesForSceneList(targetId)
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to preload active scene on startStreaming: ${e.message}")
                }
            }
        }

        val normalizedProfile = profile.withNormalizedOrientation()
        val activeCanvasMode = _activeCanvasMode.value
        Log.i(TAG, "Starting stream for profile: ${normalizedProfile.profileName} mode=${activeCanvasMode.id}")
        StreamDiagnosticLogger.logEvent(
            "STREAM_START",
            "mode=${activeCanvasMode.id} profile=${normalizedProfile.profileName} res=${normalizedProfile.resolution} fps=${normalizedProfile.fps} host=${StreamDiagnosticLogger.extractHost(normalizedProfile.rtmpUrl)}"
        )
        _currentProfile.value = normalizedProfile
        _captureWarning.value = null

        val orientation = normalizeStreamOrientation(normalizedProfile.streamOrientation)
        val isPortrait = false
        val activeScaleMode = resolveActiveScaleMode()

        mediaProjection?.let { mp ->
            startScreenCaptureInternal(mp, normalizedProfile.resolution, isPortrait)
        }

        val (srcW, srcH) = getEffectiveSourceSize()
        var (width, height) = computeStreamOutputDimensions(
            resolution = normalizedProfile.resolution,
            streamOrientation = orientation,
            scaleMode = activeScaleMode,
            sourceWidth = srcW,
            sourceHeight = srcH,
            matchSourceSupportedChecker = ::isVideoSizeSupported,
            canvasMode = activeCanvasMode
        )

        // Pre-Start Orientation Sanity Guard
        if (activeCanvasMode == CanvasMode.LANDSCAPE && width <= height) {
            Log.w(TAG, "CANVAS_MODE_AUTO_CORRECTED: Landscape mode expected width > height, got ${width}x${height}. Swapping dimensions.")
            StreamDiagnosticLogger.logEvent("CANVAS_MODE_AUTO_CORRECTED", "mode=LANDSCAPE mismatch ${width}x${height} swapped")
            val temp = width
            width = height
            height = temp
        } else if (activeCanvasMode == CanvasMode.VERTICAL && height <= width) {
            Log.w(TAG, "CANVAS_MODE_AUTO_CORRECTED: Vertical mode expected height > width, got ${width}x${height}. Swapping dimensions.")
            StreamDiagnosticLogger.logEvent("CANVAS_MODE_AUTO_CORRECTED", "mode=VERTICAL mismatch ${width}x${height} swapped")
            val temp = width
            width = height
            height = temp
        }

        val profileFps = normalizedProfile.fps.coerceAtLeast(15)
        renderTargetFps = profileFps
        adaptivePerformanceManager.reset(profileFps)
        lastScreenCaptureCallbackElapsedMs = SystemClock.elapsedRealtime()
        encoderStallKeyframeRequestedSinceMs = 0L
        encoderRestartAttemptedForStall = false
        lastObservedEncoderFrameMs = 0L

        val videoBitrateMode = studioPrefs.getVideoBitrateModeSync()
        videoEncoder = VideoEncoder(
            width = width,
            height = height,
            fps = profileFps,
            bitrateKbps = normalizedProfile.videoBitrateKbps,
            rtmpClient = rtmpClient,
            bitrateModePref = videoBitrateMode
        )

        var vInit = videoEncoder!!.start()
        if (!vInit && activeScaleMode == ScreenScaleMode.MATCH_SOURCE && activeCanvasMode == CanvasMode.LANDSCAPE) {
            val (fallbackW, fallbackH) = computeStandardDimensions(
                normalizedProfile.resolution,
                orientation,
                activeCanvasMode
            )
            if (fallbackW != width || fallbackH != height) {
                Log.w(TAG, "Match Source resolution ${width}x${height} failed on VideoEncoder; falling back to ${fallbackW}x${fallbackH}")
                _captureWarning.value = "Match Source (${width}x${height}) unsupported on this encoder; using ${fallbackW}x${fallbackH}."
                width = fallbackW
                height = fallbackH
                videoEncoder?.stop()
                videoEncoder = VideoEncoder(
                    width = width,
                    height = height,
                    fps = profileFps,
                    bitrateKbps = normalizedProfile.videoBitrateKbps,
                    rtmpClient = rtmpClient,
                    bitrateModePref = videoBitrateMode
                )
                vInit = videoEncoder!!.start()
            }
        }

        if (!vInit) {
            Log.e(TAG, "Video encoder failed to initialize!")
            cleanupFailedStart()
            return false
        }

        Log.i(
            TAG,
            "DIAGNOSTICS: startStreaming -> SelectedOrientation=${profile.streamOrientation}, ScaleMode=${activeScaleMode.id}, IsPortrait=$isPortrait, CanvasSize=${width}x${height}, EncoderSize=${width}x${height}, Fps=${profileFps}, Bitrate=${profile.videoBitrateKbps}"
        )
        compositor.setCanvasSize(width, height)
        videoPlayerManager.updateStreamCanvasDimensions(width, height)
        _canvasDimensions.value = width to height
        rtmpClient.setVideoEncoderStatus(true)

        rtmpClient.onBitrateAdjusted = { newBitrateKbps ->
            applyAdjustedVideoBitrate(newBitrateKbps)
        }

        if (!com.zerolag.livestudio.streaming.service.LiveStreamService.isForegroundReadyForMicAndProjection(context)) {
            com.zerolag.livestudio.streaming.service.LiveStreamService.ensureForegroundStartedAndAwait(context, timeoutMs = 1_500L)
        }

        stopMicPreviewMonitor()
        val hasExternalAudioOutput = AudioGlitchLogger.isExternalAudioOutputConnected(context)
        _isExternalAudioOutputConnected.value = hasExternalAudioOutput
        val echoMode = studioPrefs.getEchoCancellationModeSync()
        val micSourcePref = studioPrefs.getMicSourcePreferenceSync()
        val createdAudio = AudioEncoder(
            sampleRateHz = profile.audioSampleRateHz,
            channelCount = 2,
            bitrateKbps = profile.audioBitrateKbps,
            rtmpClient = rtmpClient,
            mediaProjection = mediaProjection
        ).apply {
            setMicSourcePreference(micSourcePref)
            setExternalAudioOutputConnected(hasExternalAudioOutput)
            setEchoCancellationMode(echoMode)
            setAudioMixMode(_audioMixMode.value)
            setMicAgcEnabled(_micAgcEnabled.value)
            setMicAgcStrength(_micAgcStrength.value)
            setMicGateEnabled(_micGateEnabled.value)
            setMicGateStrength(_micGateStrength.value)
            setMicVolume(_micVolume.value)
            setMicMuted(_isMicMuted.value)
            setInternalVolume(_internalVolume.value)
            setInternalMuted(_isInternalMuted.value)
        }
        audioEncoder = createdAudio
        attachAudioLevelCollectors(createdAudio)
        AudioGlitchLogger.isEnabled = studioPrefs.isAudioGlitchLogEnabledSync()
        AudioGlitchLogger.resetSessionTransientCounters()

        val dualMicActive = studioPrefs.isDualMicEnabledSync() &&
            com.example.DualMicAccessibilityService.isServiceConnected.value
        val aInit = createdAudio.start(
            useDualMicSourceOrder = dualMicActive,
            preferredMicSource = sessionWorkingMicSource ?: micSourcePref.androidAudioSource()
        )
        if (!aInit) {
            Log.e(TAG, "Audio encoder failed to initialize!")
            cleanupFailedStart()
            return false
        }
        _dualMicDiagnostics.value = _dualMicDiagnostics.value.copy(
            currentMicSource = getMicAudioSourceName(),
            echoCancellationMode = createdAudio.getEffectiveEchoCancellationMode(),
            aecStatus = createdAudio.aecStatus.value,
            nsStatus = createdAudio.nsStatus.value
        )
        syncAudioGlitchLoggerContext()
        rtmpClient.setAudioEncoderStatus(true)
        browserLayerManager.updateInternalAudio(
            isInternalMuted = _isInternalMuted.value,
            hasInternalCapture = audioEncoder?.isInternalAudioCaptureActive() == true
        )

        val isConnected = rtmpClient.connectAndPublish(profile.rtmpUrl, profile.streamKey)
        if (!isConnected) {
            Log.e(TAG, "Failed to connect RTMP stream")
            cleanupFailedStart()
            return false
        }

        rtmpClient.setTargetBitrateKbps(profile.videoBitrateKbps, profile.audioBitrateKbps)
        rtmpClient.sendOnMetaData(width, height, profile.fps, profile.videoBitrateKbps, profile.audioSampleRateHz)

        val sharedStreamStartTimeNanos = SystemClock.elapsedRealtimeNanos()
        currentStreamStartTimeNanos = sharedStreamStartTimeNanos
        rtmpClient.setStreamStartTime(sharedStreamStartTimeNanos)
        videoEncoder?.setStreamStartTime(sharedStreamStartTimeNanos)
        audioEncoder?.setStreamStartTime(sharedStreamStartTimeNanos)

        if (!_isPaused.value) {
            videoPlayerManager.resumeAll()
            gifPlayerManager.resumeAll()
            browserLayerManager.resumeAll()
            val targetSceneId = _activeSceneId.value ?: _activeSources.value.firstOrNull()?.sceneId
            if (targetSceneId != null) {
                activateSceneAndAwait(
                    sceneId = targetSceneId,
                    preloadedSources = _activeSources.value.takeIf { it.isNotEmpty() },
                    restartMediaFromStart = true
                )
            }
            val visibleCamera = _activeSources.value.find { it.sourceType == SourceType.CAMERA && it.isVisible }
            if (visibleCamera != null &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.CAMERA
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                val isFront = try {
                    JSONObject(visibleCamera.configJson).optBoolean("isFront", true)
                } catch (_: Exception) {
                    true
                }
                startCameraCapture(isFront)
            }
        }

        registerThermalListener()
        startLongStreamMonitors()
        startCompositionRenderLoop(width, height, profile.fps, sharedStreamStartTimeNanos)
        return true
    }

    internal fun evaluatePeriodicAvDriftMs(
        audioPtsMs: Long,
        videoPtsMs: Long,
        wallElapsedMs: Long
    ): Boolean {
        if (audioPtsMs <= 0L || videoPtsMs <= 0L) return false
        val avDrift = abs(audioPtsMs - videoPtsMs)
        val wallDrift = abs(audioPtsMs - wallElapsedMs)
        if (avDrift > AV_DRIFT_THRESHOLD_MS || wallDrift > AV_DRIFT_THRESHOLD_MS) {
            Log.w(
                TAG,
                "Periodic 30s A/V drift check: avDrift=${avDrift}ms, wallDrift=${wallDrift}ms > ${AV_DRIFT_THRESHOLD_MS}ms; scheduling audio wall-clock snap."
            )
            audioEncoder?.snapToWallClockOnNextRead()
            return true
        }
        return false
    }

    internal fun handleThermalStatusChanged(status: Int) {
        val baseBitrate = (_currentProfile.value?.videoBitrateKbps ?: 3500).coerceAtLeast(500)
        val baseFps = (_currentProfile.value?.fps ?: 30).coerceAtLeast(15)
        val prevLevel = adaptivePerformanceManager.currentPerfLevel
        val prevFps = renderTargetFps

        val decision = adaptivePerformanceManager.evaluate(
            thermalStatus = status,
            baseBitrateKbps = baseBitrate,
            baseFps = baseFps
        )
        currentThermalBitrateCapKbps = decision.bitrateCapKbps
        renderTargetFps = decision.targetFps

        val effectiveBitrate = if (decision.bitrateCapKbps > 0) decision.bitrateCapKbps else baseBitrate
        val clampedBitrate = if (isMobileNetworkCapActive) minOf(effectiveBitrate, MOBILE_BITRATE_CAP_KBPS) else effectiveBitrate
        val finalBitrate = if (rtmpClient.isReconnectBitrateRecoveryActive()) {
            minOf(clampedBitrate, rtmpClient.getCurrentBitrateSettingKbps())
        } else {
            clampedBitrate
        }
        val clampedFps = if (isMobileNetworkCapActive) minOf(decision.targetFps, MOBILE_FPS_CAP) else decision.targetFps
        renderTargetFps = clampedFps
        videoEncoder?.setVideoBitrate(finalBitrate)
        videoPlayerManager.setThermal720pCap(decision.capVideoLayers720p)
        browserLayerManager.updateStreamFps(clampedFps)

        if (decision.targetFps != prevFps && rtmpClient.isSessionPublishing()) {
            val (w, h) = _canvasDimensions.value
            val sampleRate = _currentProfile.value?.audioSampleRateHz ?: 48000
            rtmpClient.sendOnMetaData(w, h, decision.targetFps, effectiveBitrate, sampleRate)
        }

        _thermalWarning.value = decision.warningMessage
        if (prevLevel != decision.level) {
            StreamDiagnosticLogger.logEvent(
                "THERMAL_CHANGE",
                "status=${decision.thermalStatusName} level=${decision.level.label} targetFps=${decision.targetFps} bitrateCap=${decision.bitrateCapKbps}"
            )
            CrashReportManager.recordBreadcrumb(
                TAG,
                "Thermal ${decision.thermalStatusName} level=${decision.level.label} fps=${decision.targetFps} cap=${decision.bitrateCapKbps}"
            )
        }
    }

    private fun registerThermalListener() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (thermalListener != null) return
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                handleThermalStatusChanged(status)
            }
            pm.addThermalStatusListener(telemetryExecutor, listener)
            thermalListener = listener
            telemetryExecutor.execute {
                try {
                    val currentStatus = pm.currentThermalStatus
                    if (currentStatus >= PowerManager.THERMAL_STATUS_MODERATE) {
                        handleThermalStatusChanged(currentStatus)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to read initial thermal status: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register PowerManager thermal listener: ${e.message}")
        }
    }

    private fun unregisterThermalListener() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val listener = thermalListener as? PowerManager.OnThermalStatusChangedListener ?: return
        thermalListener = null
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.removeThermalStatusListener(listener)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unregister thermal listener: ${e.message}")
        }
    }

    private fun attachAudioLevelCollectors(encoder: AudioEncoder) {
        encoder.onFastMicLevelSample = { level ->
            compositor.updateLiveMicLevel(level)
        }
        micLevelJob?.cancel()
        micLevelJob = scope.launch(Dispatchers.Default) {
            var lastEmitMs = 0L
            encoder.micLevel.collect { level ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastEmitMs >= 500L || (level == 0f && _micLevel.value != 0f)) {
                    lastEmitMs = now
                    _micLevel.value = level
                }
            }
        }
        internalAudioLevelJob?.cancel()
        internalAudioLevelJob = scope.launch(Dispatchers.Default) {
            var lastEmitMs = 0L
            encoder.internalLevel.collect { level ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastEmitMs >= 500L || (level == 0f && _internalAudioLevel.value != 0f)) {
                    lastEmitMs = now
                    _internalAudioLevel.value = level
                }
            }
        }
        finalMixLevelJob?.cancel()
        finalMixLevelJob = scope.launch(Dispatchers.Default) {
            var lastEmitMs = 0L
            encoder.finalMixLevel.collect { level ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastEmitMs >= 500L || (level == 0f && _finalMixLevel.value != 0f)) {
                    lastEmitMs = now
                    _finalMixLevel.value = level
                }
            }
        }
        internalSilenceJob?.cancel()
        internalSilenceJob = scope.launch(Dispatchers.Default) {
            encoder.internalUnexpectedSilence.collect { silent ->
                _internalUnexpectedSilenceWarning.value = silent
            }
        }
        audioEffectStatusJob?.cancel()
        audioEffectStatusJob = scope.launch(Dispatchers.Default) {
            kotlinx.coroutines.flow.combine(encoder.aecStatus, encoder.nsStatus) { aec, ns -> aec to ns }
                .collect { (aec, ns) ->
                    val effectiveEcho = encoder.getEffectiveEchoCancellationMode()
                    _dualMicDiagnostics.value = _dualMicDiagnostics.value.copy(
                        echoCancellationMode = effectiveEcho,
                        aecStatus = aec,
                        nsStatus = ns
                    )
                    AudioGlitchLogger.updateContext(
                        echoMode = effectiveEcho,
                        aecStatus = aec,
                        nsStatus = ns
                    )
                }
        }
    }

    internal fun setVideoEncoderForTest(encoder: VideoEncoder?) {
        videoEncoder = encoder
        lastObservedEncoderFrameMs = encoder?.getLastEncodedFrameElapsedMs() ?: 0L
        encoderStallKeyframeRequestedSinceMs = 0L
        encoderRestartAttemptedForStall = false
    }

    internal fun setLastScreenCaptureElapsedForTest(elapsedMs: Long) {
        lastScreenCaptureCallbackElapsedMs = elapsedMs
    }

    internal fun evaluateEncoderStallTick(nowElapsedMs: Long): String {
        val ve = videoEncoder ?: return "NO_ENCODER"
        val state = rtmpClient.streamState.value
        if (state != StreamState.LIVE && state != StreamState.PAUSED) {
            return "NOT_ACTIVE"
        }
        if (rtmpClient.isWaitingForKeyframeAfterDrop()) {
            return "WAITING_KEYFRAME"
        }
        val lastFrameMs = ve.getLastEncodedFrameElapsedMs()
        if (lastFrameMs <= 0L) return "NO_TIMESTAMP"

        if (lastFrameMs > lastObservedEncoderFrameMs) {
            lastObservedEncoderFrameMs = lastFrameMs
            encoderStallKeyframeRequestedSinceMs = 0L
            encoderRestartAttemptedForStall = false
        }

        val stallMs = nowElapsedMs - lastFrameMs
        if (stallMs < ENCODER_STALL_KEYFRAME_MS) {
            encoderStallKeyframeRequestedSinceMs = 0L
            encoderRestartAttemptedForStall = false
            return "HEALTHY"
        }

        val requestedAt = encoderStallKeyframeRequestedSinceMs
        if (requestedAt == 0L) {
            encoderStallKeyframeRequestedSinceMs = nowElapsedMs
            encoderKeyframeReqCountForTest++
            ve.requestKeyFrame()
            StreamDiagnosticLogger.logEvent(
                "WATCHDOG_TRIGGER",
                "VideoEncoder stall ${stallMs}ms -> requested keyframe"
            )
            return "KEYFRAME_REQUESTED"
        }

        if ((nowElapsedMs - requestedAt) >= ENCODER_STALL_RESTART_EXTRA_MS && !encoderRestartAttemptedForStall) {
            encoderRestartAttemptedForStall = true
            recreateVideoEncoderPreservingPts("VideoEncoder stall ${stallMs}ms")
            return "ENCODER_RESTARTED"
        }

        return "WAITING_AFTER_KEYFRAME"
    }

    internal fun evaluateCaptureStallTick(nowElapsedMs: Long): Boolean {
        if (rtmpClient.streamState.value != StreamState.LIVE || _isPaused.value || isScreenFrameHeld || _isScreenCaptureInterrupted.value) {
            return false
        }
        val hasVisibleScreen = _activeSources.value.any { it.sourceType == SourceType.SCREEN && it.isVisible }
        if (!hasVisibleScreen) return false
        val lastCallbackMs = lastScreenCaptureCallbackElapsedMs
        if (lastCallbackMs <= 0L || (nowElapsedMs - lastCallbackMs) < CAPTURE_STALL_TIMEOUT_MS) {
            return false
        }
        lastScreenCaptureCallbackElapsedMs = nowElapsedMs
        compositor.repushLastScreenFrameIfAvailable(nowElapsedMs)
        captureStallTriggerCountForTest++
        StreamDiagnosticLogger.logEvent("WATCHDOG_TRIGGER", "Capture stall 5s -> holding last screen frame")
        return true
    }

    internal fun recreateVideoEncoderPreservingPts(reason: String): Boolean {
        synchronized(encoderLifecycleLock) {
            val savedPtsMs = maxOf(
                videoEncoder?.getLastVideoPtsMs() ?: -1L,
                rtmpClient.diagnostics.value.lastVideoTimestampMs
            )
            val width = videoEncoder?.getWidth() ?: _canvasDimensions.value.first.coerceAtLeast(320)
            val height = videoEncoder?.getHeight() ?: _canvasDimensions.value.second.coerceAtLeast(240)
            val fps = renderTargetFps.coerceAtLeast(15)
            val rawBitrate = (currentThermalBitrateCapKbps.takeIf { it > 0 }
                ?: videoEncoder?.getCurrentBitrateKbps()
                ?: _currentProfile.value?.videoBitrateKbps
                ?: 3500).coerceAtLeast(500)
            val bitrate = if (rtmpClient.isReconnectBitrateRecoveryActive()) {
                minOf(rawBitrate, rtmpClient.getCurrentBitrateSettingKbps()).coerceAtLeast(500)
            } else {
                rawBitrate
            }

            encoderRestartCountForTest++
            StreamDiagnosticLogger.logEvent(
                "ENCODER_RESTART",
                "reason=$reason size=${width}x${height} fps=$fps bitrate=${bitrate}Kbps savedPtsMs=$savedPtsMs"
            )

            val testHook = encoderRecreateOverrideForTest
            if (testHook != null) {
                val ok = testHook(reason, savedPtsMs)
                if (ok) {
                    rtmpClient.forceResendAvcHeader()
                }
                encoderStallKeyframeRequestedSinceMs = 0L
                encoderRestartAttemptedForStall = false
                lastObservedEncoderFrameMs = SystemClock.elapsedRealtime()
                return ok
            }

            try {
                videoEncoder?.stop()
            } catch (_: Exception) {}

            val newEncoder = VideoEncoder(
                width = width,
                height = height,
                fps = fps,
                bitrateKbps = bitrate,
                rtmpClient = rtmpClient,
                bitrateModePref = studioPrefs.getVideoBitrateModeSync()
            )
            val started = newEncoder.start()
            if (!started) {
                Log.e(TAG, "Failed to restart VideoEncoder after: $reason")
                return false
            }
            val startNs = if (currentStreamStartTimeNanos > 0L) {
                currentStreamStartTimeNanos
            } else {
                SystemClock.elapsedRealtimeNanos().also { currentStreamStartTimeNanos = it }
            }
            newEncoder.setStreamStartTime(startNs, initialLastPtsMs = savedPtsMs)
            videoEncoder = newEncoder
            lastObservedEncoderFrameMs = newEncoder.getLastEncodedFrameElapsedMs()
            encoderStallKeyframeRequestedSinceMs = 0L
            encoderRestartAttemptedForStall = false
            rtmpClient.forceResendAvcHeader()
            return true
        }
    }

    internal fun restartEncodersAfterReconnectFailures(): Boolean {
        synchronized(encoderLifecycleLock) {
            StreamDiagnosticLogger.logEvent(
                "PIPELINE_RESTART",
                "3 consecutive reconnect failures -> recreating VideoEncoder and AudioEncoder"
            )
            val videoOk = recreateVideoEncoderPreservingPts("3 consecutive reconnect failures")

            val savedAudioPtsMs = maxOf(
                audioEncoder?.getLastAudioPtsMs() ?: 0L,
                rtmpClient.diagnostics.value.lastAudioTimestampMs,
                0L
            )
            val sampleRate = audioEncoder?.getSampleRateHz() ?: _currentProfile.value?.audioSampleRateHz ?: 48000
            val channels = audioEncoder?.getChannelCount() ?: 2
            val audioBitrate = audioEncoder?.getBitrateKbps() ?: _currentProfile.value?.audioBitrateKbps ?: 128

            try {
                audioEncoder?.stopPublishing()
                audioEncoder?.stop()
            } catch (_: Exception) {}

            val hasExternalAudioOutput = AudioGlitchLogger.isExternalAudioOutputConnected(context)
            _isExternalAudioOutputConnected.value = hasExternalAudioOutput
            val echoMode = studioPrefs.getEchoCancellationModeSync()
            val micSourcePref = studioPrefs.getMicSourcePreferenceSync()
            val newAudio = AudioEncoder(
                sampleRateHz = sampleRate,
                channelCount = channels,
                bitrateKbps = audioBitrate,
                rtmpClient = rtmpClient,
                mediaProjection = mediaProjection
            ).apply {
                setMicSourcePreference(micSourcePref)
                setExternalAudioOutputConnected(hasExternalAudioOutput)
                setEchoCancellationMode(echoMode)
                setAudioMixMode(_audioMixMode.value)
                setMicAgcEnabled(_micAgcEnabled.value)
                setMicAgcStrength(_micAgcStrength.value)
                setMicGateEnabled(_micGateEnabled.value)
                setMicGateStrength(_micGateStrength.value)
                setMicVolume(_micVolume.value)
                setMicMuted(_isMicMuted.value)
                setInternalVolume(_internalVolume.value)
                setInternalMuted(_isInternalMuted.value)
            }
            val dualMicActive = studioPrefs.isDualMicEnabledSync() &&
                com.example.DualMicAccessibilityService.isServiceConnected.value
            val aStarted = newAudio.start(
                useDualMicSourceOrder = dualMicActive,
                preferredMicSource = sessionWorkingMicSource ?: micSourcePref.androidAudioSource()
            )
            audioEncoder = newAudio
            attachAudioLevelCollectors(newAudio)
            if (aStarted) {
                _dualMicDiagnostics.value = _dualMicDiagnostics.value.copy(
                    currentMicSource = getMicAudioSourceName(),
                    echoCancellationMode = newAudio.getEffectiveEchoCancellationMode(),
                    aecStatus = newAudio.aecStatus.value,
                    nsStatus = newAudio.nsStatus.value
                )
                syncAudioGlitchLoggerContext()
                val startNs = if (currentStreamStartTimeNanos > 0L) {
                    currentStreamStartTimeNanos
                } else {
                    SystemClock.elapsedRealtimeNanos().also { currentStreamStartTimeNanos = it }
                }
                newAudio.setStreamStartTime(startTimeNanos = startNs, initialOffsetMs = savedAudioPtsMs + 20L)
                rtmpClient.forceResendAacHeader()
            }
            return videoOk && aStarted
        }
    }

    private fun readDiagnosticNetworkType(): String {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            when {
                caps == null -> "None"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "Other"
            }
        } catch (_: Exception) {
            "Unknown"
        }
    }

    private fun readBatteryTempC(): Double? {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
            if (tenths != Int.MIN_VALUE && tenths > -500 && tenths < 2000) tenths / 10.0 else null
        } catch (_: Exception) {
            null
        }
    }

    private fun readMemoryStatus(): Pair<Long, Boolean> {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return -1L to false
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            (info.availMem / (1024L * 1024L)) to info.lowMemory
        } catch (_: Exception) {
            -1L to false
        }
    }

    private fun readPowerSaveMode(): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isPowerSaveMode == true
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun readWifiRssiDbm(): Int? {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rssi = caps.signalStrength
                if (rssi in -127..0) return rssi
            }
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            val rssi = wm?.connectionInfo?.rssi ?: Int.MIN_VALUE
            if (rssi in -127..0) rssi else null
        } catch (_: Exception) {
            null
        }
    }

    private fun startLongStreamMonitors() {
        memoryWatchdogJob?.cancel()
        memoryWatchdogJob = scope.launch(Dispatchers.Default) {
            while (isActive && isSessionLive()) {
                delay(MemoryWatchdog.WATCHDOG_LOG_INTERVAL_MS)
                if (!isActive || !isSessionLive()) break
                val diag = rtmpClient.diagnostics.value
                memoryWatchdog.sampleAndEvaluate(
                    encodedFps = diag.encodedFps,
                    droppedFrames = rtmpClient.droppedFrames.value,
                    reconnectCount = diag.reconnectCount,
                    videoHolders = videoPlayerManager.getAliveHolderCount(),
                    gifHolders = gifPlayerManager.getAliveHolderCount(),
                    browserHolders = browserLayerManager.getAliveHolderCount()
                )
            }
        }

        avDriftCheckJob?.cancel()
        avDriftCheckJob = scope.launch(Dispatchers.Default) {
            while (isActive && isSessionLive()) {
                delay(AV_DRIFT_CHECK_INTERVAL_MS)
                if (!isActive || !isSessionLive()) break
                val diag = rtmpClient.diagnostics.value
                val startNs = currentStreamStartTimeNanos
                val wallMs = if (startNs > 0L) ((SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000L).coerceAtLeast(0L) else 0L
                evaluatePeriodicAvDriftMs(
                    audioPtsMs = diag.lastAudioTimestampMs,
                    videoPtsMs = diag.lastVideoTimestampMs,
                    wallElapsedMs = wallMs
                )
            }
        }

        progressWatchdogJob?.cancel()
        progressWatchdogJob = scope.launch(Dispatchers.Default) {
            while (isActive && isSessionLive()) {
                delay(1_000L)
                if (!isActive || !isSessionLive()) break
                val nowMs = SystemClock.elapsedRealtime()
                evaluateEncoderStallTick(nowMs)
                evaluateCaptureStallTick(nowMs)
            }
        }

        diagnosticLogJob?.cancel()
        diagnosticLogJob = scope.launch(Dispatchers.Default) {
            delay(1_500L)
            while (isActive && isSessionLive()) {
                val diag = rtmpClient.diagnostics.value
                val dropBreakdown = rtmpClient.getVideoDropBreakdown()
                val (freeMemMb, isLowMem) = readMemoryStatus()
                val netType = readDiagnosticNetworkType()
                StreamDiagnosticLogger.logSample(
                    state = rtmpClient.streamState.value,
                    bytesSent = rtmpClient.getActualSocketBytesSent(),
                    bitrateKbps = rtmpClient.bitrateKbps.value,
                    queueSize = rtmpClient.pendingQueueSize,
                    queueSpanMs = rtmpClient.getSendQueueSpanMs(),
                    encodedFps = diag.encodedFps,
                    droppedFrames = rtmpClient.droppedFrames.value,
                    waitingForNextKeyframe = rtmpClient.isWaitingForKeyframeAfterDrop(),
                    reconnectAttempt = rtmpClient.getCurrentReconnectAttempt(),
                    networkType = netType,
                    thermalStatus = adaptivePerformanceManager.currentThermalStatusName,
                    batteryTempC = readBatteryTempC(),
                    freeMemMb = freeMemMb,
                    lowMemory = isLowMem,
                    senderState = rtmpClient.getSenderActivityState(),
                    abrBitrateKbps = rtmpClient.getCurrentBitrateSettingKbps(),
                    lastKeyframeKb = (rtmpClient.getLastKeyframeSizeBytes() / 1024L).toInt(),
                    enqueuedBytes = rtmpClient.getTotalEnqueuedBytes(),
                    pacerTokensKb = (rtmpClient.getAvailablePacerTokensBytes() / 1024.0).toLong(),
                    powerSaveMode = readPowerSaveMode(),
                    wifiRssiDbm = if (netType == "WiFi") readWifiRssiDbm() else null,
                    socketVideoBytes = rtmpClient.getActualSocketVideoBytesSent(),
                    socketAudioBytes = rtmpClient.getActualSocketAudioBytesSent(),
                    dropsQueueSpan = dropBreakdown.queueSpan,
                    dropsQueueCapacity = dropBreakdown.queueCapacity,
                    dropsWaitingKeyframe = dropBreakdown.waitingKeyframe
                )
                delay(DIAGNOSTIC_SAMPLE_INTERVAL_MS)
            }
        }

        debugStressJob?.cancel()
        if (BuildConfig.DEBUG) {
            debugStressJob = scope.launch(Dispatchers.Default) {
                while (isActive && isSessionLive()) {
                    if (!studioPrefs.isDebugStressModeEnabledSync()) {
                        delay(1_000L)
                        continue
                    }
                    val waitMs = Random.nextLong(5_000L, 20_001L)
                    delay(waitMs)
                    if (!isActive || !isSessionLive() || !studioPrefs.isDebugStressModeEnabledSync()) continue
                    val diag = rtmpClient.diagnostics.value
                    memoryWatchdog.sampleAndEvaluate(
                        encodedFps = diag.encodedFps,
                        droppedFrames = rtmpClient.droppedFrames.value,
                        reconnectCount = diag.reconnectCount,
                        videoHolders = videoPlayerManager.getAliveHolderCount(),
                        gifHolders = gifPlayerManager.getAliveHolderCount(),
                        browserHolders = browserLayerManager.getAliveHolderCount(),
                        logTag = "StressModeWatchdog"
                    )
                    if (rtmpClient.streamState.value == StreamState.LIVE) {
                        Log.w(TAG, "Debug Stress Mode: injecting synthetic disconnect after ${waitMs}ms")
                        rtmpClient.onConnectionLost("Debug Stress Mode simulated disconnect")
                    }
                }
            }
        }
        if (AudioGlitchLogger.isEnabled) {
            startAudioGlitchMonitorJob()
        }
    }

    private fun startAudioGlitchMonitorJob() {
        audioGlitchMonitorJob?.cancel()
        if (!AudioGlitchLogger.isEnabled) return
        audioGlitchMonitorJob = scope.launch(Dispatchers.Default) {
            while (isActive && isSessionLive() && AudioGlitchLogger.isEnabled) {
                delay(1_000L)
                if (!isActive || !isSessionLive() || !AudioGlitchLogger.isEnabled) break
                syncAudioGlitchLoggerContext()
                AudioGlitchLogger.runPeriodicBackgroundCheck(
                    isLiveUnpaused = !_isPaused.value,
                    isMicMuted = _isMicMuted.value,
                    isInternalMuted = _isInternalMuted.value,
                    hasInternalCapture = audioEncoder?.isInternalAudioCaptureActive() == true
                )
            }
        }
    }

    private fun stopLongStreamMonitors() {
        memoryWatchdogJob?.cancel()
        memoryWatchdogJob = null
        avDriftCheckJob?.cancel()
        avDriftCheckJob = null
        progressWatchdogJob?.cancel()
        progressWatchdogJob = null
        diagnosticLogJob?.cancel()
        diagnosticLogJob = null
        audioGlitchMonitorJob?.cancel()
        audioGlitchMonitorJob = null
        resumeVerifyJob?.cancel()
        resumeVerifyJob = null
        resumeBitrateRampJob?.cancel()
        resumeBitrateRampJob = null
        wifiRestoreJob?.cancel()
        wifiRestoreJob = null
        networkPolicyNoticeClearJob?.cancel()
        networkPolicyNoticeClearJob = null
        synchronized(dualMicRefreshLock) {
            dualMicRecreateJob?.cancel()
            dualMicRecreateJob = null
        }
        debugStressJob?.cancel()
        debugStressJob = null
        unregisterThermalListener()
        currentThermalBitrateCapKbps = -1
        isMobileNetworkCapActive = false
        lastPolicyTransportType = null
        _networkPolicyNotice.value = null
        val baseFps = (_currentProfile.value?.fps ?: 30).coerceAtLeast(15)
        renderTargetFps = baseFps
        adaptivePerformanceManager.reset(baseFps)
        _thermalWarning.value = null
        videoPlayerManager.setMemoryPressure720pCap(false)
        videoPlayerManager.setThermal720pCap(false)
        memoryWatchdog.reset()
    }

    private fun cleanupFailedStart() {
        Log.w(TAG, "Cleaning up resources due to failed stream start...")
        _goLiveRequested.value = false
        unregisterStreamNetworkCallback()
        stopLongStreamMonitors()
        isRendering = false
        renderJob?.cancel()
        renderJob = null
        micLevelJob?.cancel()
        micLevelJob = null
        internalAudioLevelJob?.cancel()
        internalAudioLevelJob = null
        finalMixLevelJob?.cancel()
        finalMixLevelJob = null
        internalSilenceJob?.cancel()
        internalSilenceJob = null
        audioEffectStatusJob?.cancel()
        audioEffectStatusJob = null
        _finalMixLevel.value = 0f
        _internalUnexpectedSilenceWarning.value = false
        screenCaptureManager.stopScreenCapture()
        compositor.clearScreenFrame()
        compositor.isScreenCaptureInterrupted = false
        _isScreenCaptureInterrupted.value = false
        audioEncoder?.stopPublishing()
        videoEncoder?.stop()
        videoEncoder = null
        audioEncoder?.stop()
        audioEncoder = null
        compositor.updateLiveMicLevel(0f)
        sessionWorkingMicSource = null
        _dualMicDiagnostics.value = DualMicDiagnostics(
            echoCancellationMode = resolveEffectiveEchoCancellationMode()
        )
        rtmpClient.onBitrateAdjusted = null
        rtmpClient.setVideoEncoderStatus(false)
        rtmpClient.setAudioEncoderStatus(false)
        rtmpClient.stopPublishing()
    }

    private fun startCompositionRenderLoop(width: Int, height: Int, fps: Int, sharedStreamStartTimeNanos: Long) {
        renderJob?.cancel()
        isRendering = true
        renderTargetFps = fps.coerceAtLeast(15)

        renderJob = scope.launch {
            var nextFrameNanos = android.os.SystemClock.elapsedRealtimeNanos()

            var compositedCount = 0
            var windowStartNanos = android.os.SystemClock.elapsedRealtimeNanos()
            var lastPauseKeyframeRequestMs = 0L

            while (isActive && isRendering) {
                val nowNanos = android.os.SystemClock.elapsedRealtimeNanos()
                val effectiveFps = if (_isPaused.value || _isBrbActive.value) {
                    renderTargetFps.coerceAtLeast(10)
                } else {
                    renderTargetFps.coerceAtLeast(1)
                }
                val frameIntervalNanos = 1_000_000_000L / effectiveFps

                val surface = videoEncoder?.inputSurface
                if (surface != null && surface.isValid) {
                    val canvas = try {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                            surface.lockHardwareCanvas()
                        } else {
                            surface.lockCanvas(null)
                        }
                    } catch (e: Exception) {
                        try { surface.lockCanvas(null) } catch (e2: Exception) { null }
                    }

                    if (canvas != null) {
                        val startNanos = System.nanoTime()
                        var postSuccess = false
                        try {
                            compositor.drawSceneComposition(
                                canvas = canvas,
                                sources = _activeSources.value,
                                isBrbActive = _isBrbActive.value,
                                isPaused = _isPaused.value
                            )
                            surface.unlockCanvasAndPost(canvas)
                            postSuccess = true
                            rtmpClient.recordCompositedFrame()
                        } catch (e: Exception) {
                            Log.w(TAG, "Surface render frame exception: ${e.message}")
                            try {
                                surface.unlockCanvasAndPost(canvas)
                            } catch (_: Exception) {}
                        }

                        if (postSuccess) {
                            if (_isPaused.value || _isBrbActive.value) {
                                val nowElapsedMs = SystemClock.elapsedRealtime()
                                if (nowElapsedMs - lastPauseKeyframeRequestMs >= 1000L) {
                                    lastPauseKeyframeRequestMs = nowElapsedMs
                                    videoEncoder?.requestKeyFrame()
                                }
                            }
                            compositedCount++
                            if (nowNanos - windowStartNanos >= 1_000_000_000L) {
                                rtmpClient.updateCompositedFps(compositedCount)
                                compositedCount = 0
                                windowStartNanos = nowNanos
                            }
                        }

                        val procTimeMs = (System.nanoTime() - startNanos) / 1_000_000f
                        rtmpClient.updateFrameProcTime(procTimeMs)
                    }
                }

                nextFrameNanos += frameIntervalNanos
                val sleepNanos = nextFrameNanos - android.os.SystemClock.elapsedRealtimeNanos()
                val sleepMs = sleepNanos / 1_000_000L

                if (sleepMs > 0) {
                    delay(sleepMs)
                } else {
                    nextFrameNanos = android.os.SystemClock.elapsedRealtimeNanos()
                    if (sleepNanos < -frameIntervalNanos) {
                        rtmpClient.recordFrameDrop()
                    }
                }
            }
        }
    }

    suspend fun stopStreaming() = withContext(Dispatchers.IO) {
        Log.i(TAG, "Stopping streaming engine off main thread")
        if (isSessionLive() || rtmpClient.durationSeconds.value > 0L || rtmpClient.diagnostics.value.reconnectCount > 0) {
            val diag = rtmpClient.diagnostics.value
            val db = rtmpClient.getVideoDropBreakdown()
            StreamDiagnosticLogger.logEvent(
                "STREAM_STOP",
                "durationSec=${rtmpClient.durationSeconds.value} reconnects=${diag.reconnectCount} downtimeMs=${diag.totalDowntimeMs} drops=${rtmpClient.droppedFrames.value} dropsSpan=${db.queueSpan} dropsCap=${db.queueCapacity} dropsWaitKf=${db.waitingKeyframe}"
            )
        }
        _goLiveRequested.value = false
        unregisterStreamNetworkCallback()
        stopLongStreamMonitors()
        isRendering = false
        renderJob?.cancel()
        renderJob = null
        micLevelJob?.cancel()
        micLevelJob = null
        internalAudioLevelJob?.cancel()
        internalAudioLevelJob = null
        finalMixLevelJob?.cancel()
        finalMixLevelJob = null
        internalSilenceJob?.cancel()
        internalSilenceJob = null
        audioEffectStatusJob?.cancel()
        audioEffectStatusJob = null
        _finalMixLevel.value = 0f
        _internalUnexpectedSilenceWarning.value = false

        audioEncoder?.stopPublishing()

        screenCaptureManager.stopScreenCapture()
        compositor.clearScreenFrame()
        compositor.clearOverlayMasking()
        compositor.isScreenCaptureInterrupted = false
        _isScreenCaptureInterrupted.value = false
        mediaProjection?.stop()
        mediaProjection = null

        videoEncoder?.stop()
        videoEncoder = null

        audioEncoder?.stop()
        audioEncoder = null
        compositor.updateLiveMicLevel(0f)
        sessionWorkingMicSource = null
        _dualMicDiagnostics.value = DualMicDiagnostics(
            echoCancellationMode = resolveEffectiveEchoCancellationMode()
        )

        // Clean Teardown on Stream Stop: flush compositor caches and reset canvas dimensions
        compositor.flushCaches()
        browserLayerManager.releaseAll()
        val mode = _activeCanvasMode.value
        val (defW, defH) = computeStandardDimensions("720p", "LANDSCAPE", mode)
        compositor.setCanvasSize(defW, defH)
        _canvasDimensions.value = defW to defH

        rtmpClient.onBitrateAdjusted = null
        rtmpClient.stopPublishingAndAwait()
        synchronized(sceneActivationMutex) {
            pendingSceneActivationJob?.cancel()
            pendingSceneActivationJob = null
            latestSceneActivationToken++
        }
        cancelAllStagedHolders()
        browserLayerManager.releaseAll()
        if (_isPaused.value) {
            applyMicMutedState(prePauseMicMuted)
            applyInternalMutedState(prePauseInternalMuted)
        }
        _isPaused.value = false
        _captureWarning.value = null
    }

    fun startMicPreviewMonitor() {
        if (isSessionLive() || audioEncoder != null) return
        if (micPreviewMonitorJob?.isActive == true) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        micPreviewMonitorJob = scope.launch(Dispatchers.IO) {
            var recorder: AudioRecord? = null
            try {
                val sampleRates = intArrayOf(16000, 48000, 44100)
                for (sr in sampleRates) {
                    val minBuf = AudioRecord.getMinBufferSize(
                        sr,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    )
                    if (minBuf <= 0) continue
                    val candidate = try {
                        AudioRecord(
                            MediaRecorder.AudioSource.MIC,
                            sr,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            (minBuf * 2).coerceAtLeast(2048)
                        )
                    } catch (_: Exception) {
                        null
                    }
                    if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                        recorder = candidate
                        break
                    } else {
                        runCatching { candidate?.release() }
                    }
                }
                val activeRecorder = recorder ?: return@launch
                activeRecorder.startRecording()
                val buf = ShortArray(512)
                var lastUiPushMs = 0L
                while (isActive && !isSessionLive() && audioEncoder == null) {
                    val read = activeRecorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        var sumSq = 0.0
                        for (i in 0 until read) {
                            val s = buf[i].toDouble()
                            sumSq += s * s
                        }
                        val rms = (kotlin.math.sqrt(sumSq / read) / 32768.0).toFloat().coerceIn(0f, 1f)
                        val effective = if (_isMicMuted.value) 0f else (rms * _micVolume.value).coerceIn(0f, 1f)
                        compositor.updateLiveMicLevel(effective)
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUiPushMs >= 120L) {
                            lastUiPushMs = now
                            _micLevel.value = effective
                        }
                    } else if (read < 0) {
                        delay(50)
                    }
                }
            } catch (_: SecurityException) {
                // Permission revoked mid-preview
            } catch (_: Exception) {
                // Non-fatal on headless/emulator environments without capture hardware
            } finally {
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                if (!isSessionLive() && audioEncoder == null) {
                    compositor.updateLiveMicLevel(0f)
                    _micLevel.value = 0f
                }
            }
        }
    }

    fun stopMicPreviewMonitor() {
        micPreviewMonitorJob?.cancel()
        micPreviewMonitorJob = null
        if (!isSessionLive() && audioEncoder == null) {
            compositor.updateLiveMicLevel(0f)
            _micLevel.value = 0f
        }
    }
}
