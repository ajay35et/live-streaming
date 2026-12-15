package com.zerolag.livestudio.streaming.service

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.example.DualMicAccessibilityService
import com.example.MainActivity
import com.example.R
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.data.repository.StudioRepository
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.util.AudioGlitchLogger
import com.zerolag.livestudio.util.CrashReportManager
import com.zerolag.livestudio.util.LiveSessionTracker
import com.zerolag.livestudio.util.StreamDiagnosticLogger
import com.zerolag.livestudio.util.formatUptimeSeconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class LiveStreamService : Service() {

    companion object {
        private const val TAG = "LiveStreamService"
        private const val CHANNEL_ID = "ZeroLagLiveStudioChannel"
        private const val NOTIFICATION_ID = 8801
        const val CRASH_ALERT_NOTIFICATION_ID = 8803

        const val ACTION_START_STREAM = "ACTION_START_STREAM"
        const val ACTION_START_SCREEN_CAPTURE = "ACTION_START_SCREEN_CAPTURE"
        const val ACTION_STOP_STREAM = "ACTION_STOP_STREAM"
        const val ACTION_TOGGLE_BRB = "ACTION_TOGGLE_BRB"
        const val ACTION_TOGGLE_MUTE = "ACTION_TOGGLE_MUTE"
        const val ACTION_TOGGLE_PAUSE = "ACTION_TOGGLE_PAUSE"
        const val ACTION_NEXT_SCENE = "ACTION_NEXT_SCENE"
        const val ACTION_CAPTURE_SAFE_NOTIFICATION = "ACTION_CAPTURE_SAFE_NOTIFICATION"
        const val ACTION_REFRESH_KEEP_SCREEN_ON = "ACTION_REFRESH_KEEP_SCREEN_ON"

        const val EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE"
        const val EXTRA_RESULT_DATA = "EXTRA_RESULT_DATA"
        const val DUAL_MIC_WARNING_COOLDOWN_MS = 60_000L
        const val MAX_MIC_RECOVERY_ATTEMPTS = 2
        const val MIC_RECOVERY_GAP_MS = 1_500L
        const val MIC_RECOVERY_WINDOW_MS = 60_000L
        const val POST_START_MIC_WATCHDOG_DURATION_MS = 10_000L
        const val POST_START_MIC_WATCHDOG_INTERVAL_MS = 2_000L
        const val DUAL_MIC_SERVICE_NOT_RUNNING_MESSAGE =
            "Dual Mic is on but the accessibility service is not running. Re-enable it in Settings."

        private val _isForegroundReady = MutableStateFlow(false)
        val isForegroundReady: StateFlow<Boolean> = _isForegroundReady.asStateFlow()

        @Volatile
        internal var activeForegroundServiceTypes: Int = 0
            private set

        @Volatile
        private var pendingScreenCaptureStart: Boolean = false

        fun isForegroundReadyForMicAndProjection(context: Context): Boolean {
            if (!_isForegroundReady.value) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val hasProj = (activeForegroundServiceTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) != 0
                if (!hasProj) return false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    ActivityCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                ) {
                    val hasMic = (activeForegroundServiceTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0
                    if (!hasMic) return false
                }
            }
            return true
        }

        suspend fun ensureForegroundStartedAndAwait(context: Context, timeoutMs: Long = 2_000L): Boolean {
            if (isForegroundReadyForMicAndProjection(context) && !pendingScreenCaptureStart) {
                return true
            }
            if (!pendingScreenCaptureStart && !_isForegroundReady.value) {
                startService(context)
            }
            withTimeoutOrNull(timeoutMs) {
                _isForegroundReady.first { it && !pendingScreenCaptureStart }
            }
            return isForegroundReadyForMicAndProjection(context)
        }

        internal fun buildForegroundTypeFallbackOrder(
            sdkInt: Int = Build.VERSION.SDK_INT,
            hasProjectionConsent: Boolean,
            hasMicPerm: Boolean,
            hasCamPerm: Boolean
        ): List<Int> {
            if (sdkInt < Build.VERSION_CODES.Q) return emptyList()
            val projType = if (hasProjectionConsent) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
            val micType = if (hasMicPerm && sdkInt >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            val camType = if (hasCamPerm && sdkInt >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            } else {
                0
            }
            val fullType = projType or micType or camType
            val withoutCamera = projType or micType
            val withoutMicrophone = projType
            return listOf(fullType, withoutCamera, withoutMicrophone)
                .filter { it != 0 }
                .distinct()
        }

        internal fun clearForegroundReadyState() {
            pendingScreenCaptureStart = false
            _isForegroundReady.value = false
            activeForegroundServiceTypes = 0
        }

        internal data class RecordingConfigSnapshot(
            val clientAudioSessionId: Int,
            val clientAudioSource: Int,
            val isClientSilenced: Boolean
        )

        internal fun audioSourceToName(source: Int): String = when (source) {
            MediaRecorder.AudioSource.DEFAULT -> "DEFAULT"
            MediaRecorder.AudioSource.MIC -> "MIC"
            MediaRecorder.AudioSource.VOICE_UPLINK -> "VOICE_UPLINK"
            MediaRecorder.AudioSource.VOICE_DOWNLINK -> "VOICE_DOWNLINK"
            MediaRecorder.AudioSource.VOICE_CALL -> "VOICE_CALL"
            MediaRecorder.AudioSource.CAMCORDER -> "CAMCORDER"
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
            MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
            MediaRecorder.AudioSource.REMOTE_SUBMIX -> "REMOTE_SUBMIX"
            MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
            MediaRecorder.AudioSource.VOICE_PERFORMANCE -> "VOICE_PERFORMANCE"
            else -> "SOURCE_$source"
        }

        internal fun toRecordingSnapshots(
            configs: List<AudioRecordingConfiguration>?
        ): List<RecordingConfigSnapshot> {
            if (configs.isNullOrEmpty()) return emptyList()
            return configs.mapNotNull { cfg ->
                try {
                    val sessionId = cfg.clientAudioSessionId
                    val source = cfg.clientAudioSource
                    val silenced = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cfg.isClientSilenced
                    } else {
                        false
                    }
                    RecordingConfigSnapshot(
                        clientAudioSessionId = sessionId,
                        clientAudioSource = source,
                        isClientSilenced = silenced
                    )
                } catch (_: Exception) {
                    null
                }
            }
        }

        internal fun isOwnMicSilenced(
            configs: List<RecordingConfigSnapshot>,
            ownMicSessionId: Int,
            internalSessionId: Int
        ): Boolean {
            if (configs.isEmpty()) return false
            if (ownMicSessionId > 0) {
                return configs.any { it.clientAudioSessionId == ownMicSessionId && it.isClientSilenced }
            }
            return configs.any {
                it.isClientSilenced && (internalSessionId <= 0 || it.clientAudioSessionId != internalSessionId)
            }
        }

        internal fun extractOtherAppMicSourceName(
            configs: List<RecordingConfigSnapshot>,
            ownSessionIds: Set<Int>
        ): String? {
            if (configs.isEmpty()) return null
            val sources = configs
                .filter { cfg ->
                    val isOwnSession = cfg.clientAudioSessionId > 0 && cfg.clientAudioSessionId in ownSessionIds
                    !isOwnSession && cfg.clientAudioSource != MediaRecorder.AudioSource.REMOTE_SUBMIX
                }
                .map { audioSourceToName(it.clientAudioSource) }
                .distinct()
            return if (sources.isEmpty()) null else sources.joinToString(", ")
        }

        internal fun isOtherAppMicSilenced(
            configs: List<RecordingConfigSnapshot>,
            ownSessionIds: Set<Int>
        ): Boolean {
            if (configs.isEmpty()) return false
            return configs.any { cfg ->
                val isOwnSession = cfg.clientAudioSessionId > 0 && cfg.clientAudioSessionId in ownSessionIds
                !isOwnSession &&
                    cfg.clientAudioSource != MediaRecorder.AudioSource.REMOTE_SUBMIX &&
                    cfg.isClientSilenced
            }
        }

        internal fun buildDualMicRecoveryOrder(currentSource: Int? = null): List<Int> {
            val selected = currentSource ?: MediaRecorder.AudioSource.MIC
            return if (selected != MediaRecorder.AudioSource.MIC) {
                listOf(selected, MediaRecorder.AudioSource.MIC)
            } else {
                listOf(MediaRecorder.AudioSource.MIC)
            }
        }

        internal fun shouldTriggerDualMicConflict(
            configs: List<RecordingConfigSnapshot>,
            ownSessionIds: Set<Int>,
            internalSessionId: Int
        ): Boolean {
            if (configs.isEmpty()) return false
            for (cfg in configs) {
                if (cfg.isClientSilenced &&
                    (internalSessionId <= 0 || cfg.clientAudioSessionId != internalSessionId)
                ) {
                    return true
                }
                val isOwnSession = cfg.clientAudioSessionId > 0 && cfg.clientAudioSessionId in ownSessionIds
                if (!isOwnSession && cfg.clientAudioSource != MediaRecorder.AudioSource.REMOTE_SUBMIX) {
                    return true
                }
            }
            return false
        }

        fun notifyCaptureSafeNotificationMode(context: Context) {
            try {
                val intent = Intent(context, LiveStreamService::class.java).apply {
                    action = ACTION_CAPTURE_SAFE_NOTIFICATION
                }
                context.startService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Could not update capture-safe notification: ${e.message}")
            }
        }

        fun refreshKeepScreenOnOverlay(context: Context) {
            try {
                val engine = RtmpStreamEngine.getExistingInstanceOrNull() ?: return
                if (!engine.isSessionLive()) return
                val intent = Intent(context, LiveStreamService::class.java).apply {
                    action = ACTION_REFRESH_KEEP_SCREEN_ON
                }
                context.startService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Could not refresh keep-screen-on overlay: ${e.message}")
            }
        }

        fun cancelCrashRecoveryNotification(context: Context) {
            try {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                manager?.cancel(CRASH_ALERT_NOTIFICATION_ID)
            } catch (_: Exception) {}
        }

        fun startService(context: Context) {
            try {
                val intent = Intent(context, LiveStreamService::class.java).apply {
                    action = ACTION_START_STREAM
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start LiveStreamService: ${e.message}")
            }
        }

        fun startScreenCaptureService(context: Context, resultCode: Int, data: Intent) {
            try {
                pendingScreenCaptureStart = true
                val intent = Intent(context, LiveStreamService::class.java).apply {
                    action = ACTION_START_SCREEN_CAPTURE
                    putExtra(EXTRA_RESULT_CODE, resultCode)
                    putExtra(EXTRA_RESULT_DATA, data)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                pendingScreenCaptureStart = false
                Log.e(TAG, "Failed to start LiveStreamService with screen capture: ${e.message}")
            }
        }

        fun stopService(context: Context) {
            try {
                val intent = Intent(context, LiveStreamService::class.java).apply {
                    action = ACTION_STOP_STREAM
                }
                context.startService(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to stop LiveStreamService: ${e.message}")
            }
        }
    }

    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)
    private var maintenanceJob: Job? = null

    private val lockSync = Any()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var keepScreenOnView: View? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        observeStreamState()
        registerAudioOutputRouteMonitor()
        RemoteControlServer.ensureNetworkCallbackRegistered(applicationContext)
    }

    private var hasBeenActive = false
    private var hasShownOverlayMissingNotification = false
    private var hasMarkedLiveSession = false
    private var wasDualMicConnectedWhileLive = false
    private var hasShownDualMicDisconnectedNotice = false
    @Volatile
    private var hasShownDualMicNotRunningNoticeForSession = false
    private val audioRecordingLock = Any()
    private var audioRecordingThread: HandlerThread? = null
    private var audioRecordingCallback: AudioManager.AudioRecordingCallback? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var lastDualMicWarningElapsedMs: Long = Long.MIN_VALUE
    private var micRecoveryJob: Job? = null
    private var postStartMicWatchdogJob: Job? = null
    private val micRecoveryAttemptTimestampsMs = ArrayDeque<Long>()
    private var hasLoggedMicRecoveryRateLimit: Boolean = false
    @Volatile
    internal var micRecoveryWallTimeMsProvider: () -> Long = { SystemClock.elapsedRealtime() }
    @Volatile
    private var hasStartedPostStartWatchdogForSession = false
    @Volatile
    private var lastKnownOurMicSilenced: Boolean = false
    @Volatile
    private var micRecoveryExhausted: Boolean = false
    @Volatile
    private var fallbackToMicUsedThisSession: Boolean = false
    private var lastDiagnosticLogKey: String? = null
    internal var micRecoveryGapMsForTest: Long = MIC_RECOVERY_GAP_MS
    internal var postStartWatchdogDurationMsForTest: Long = POST_START_MIC_WATCHDOG_DURATION_MS
    internal var postStartWatchdogIntervalMsForTest: Long = POST_START_MIC_WATCHDOG_INTERVAL_MS

    internal fun resetMicRecoveryQuotaForTest() {
        synchronized(audioRecordingLock) {
            micRecoveryAttemptTimestampsMs.clear()
            hasLoggedMicRecoveryRateLimit = false
            micRecoveryExhausted = false
            fallbackToMicUsedThisSession = false
        }
    }

    internal fun hasMicRecoveryQuotaRemaining(nowMs: Long = micRecoveryWallTimeMsProvider()): Boolean {
        synchronized(audioRecordingLock) {
            pruneExpiredMicRecoveryAttemptsLocked(nowMs)
            return micRecoveryAttemptTimestampsMs.size < MAX_MIC_RECOVERY_ATTEMPTS
        }
    }

    internal fun tryConsumeMicRecoveryQuota(nowMs: Long = micRecoveryWallTimeMsProvider()): Boolean {
        synchronized(audioRecordingLock) {
            pruneExpiredMicRecoveryAttemptsLocked(nowMs)
            if (micRecoveryAttemptTimestampsMs.size >= MAX_MIC_RECOVERY_ATTEMPTS) {
                return false
            }
            micRecoveryAttemptTimestampsMs.addLast(nowMs)
            hasLoggedMicRecoveryRateLimit = false
            return true
        }
    }

    private fun pruneExpiredMicRecoveryAttemptsLocked(nowMs: Long) {
        val cutoff = nowMs - MIC_RECOVERY_WINDOW_MS
        while (micRecoveryAttemptTimestampsMs.isNotEmpty() && micRecoveryAttemptTimestampsMs.first() <= cutoff) {
            micRecoveryAttemptTimestampsMs.removeFirst()
        }
    }

    internal fun resetDualMicNoticeState() {
        wasDualMicConnectedWhileLive = false
        hasShownDualMicDisconnectedNotice = false
        hasShownDualMicNotRunningNoticeForSession = false
        hasStartedPostStartWatchdogForSession = false
        fallbackToMicUsedThisSession = false
    }

    internal fun evaluateDualMicNotRunningNoticeOnStreamStart(
        isDualMicPrefEnabled: Boolean,
        isServiceConnected: Boolean
    ): String? {
        if (!isDualMicPrefEnabled || isServiceConnected) return null
        if (hasShownDualMicNotRunningNoticeForSession) return null
        hasShownDualMicNotRunningNoticeForSession = true
        return DUAL_MIC_SERVICE_NOT_RUNNING_MESSAGE
    }

    private fun maybeNotifyDualMicServiceNotRunningOnStart() {
        val dualMicPrefOn = try {
            StudioPreferences(applicationContext).isDualMicEnabledSync()
        } catch (_: Exception) {
            false
        }
        val connected = DualMicAccessibilityService.isServiceConnected.value
        val msg = evaluateDualMicNotRunningNoticeOnStreamStart(dualMicPrefOn, connected) ?: return
        CrashReportManager.recordBreadcrumb("DualMic", msg)
        StreamDiagnosticLogger.logEvent("DUAL_MIC_WARN", msg)
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
        }
    }

    internal fun resetDualMicWarningCooldownForTest() {
        synchronized(audioRecordingLock) {
            lastDualMicWarningElapsedMs = Long.MIN_VALUE
        }
    }

    internal fun isAudioRecordingMonitorRegisteredForTest(): Boolean = synchronized(audioRecordingLock) {
        audioRecordingCallback != null
    }

    internal fun isAudioDeviceMonitorRegisteredForTest(): Boolean = synchronized(audioRecordingLock) {
        audioDeviceCallback != null
    }

    internal fun registerAudioOutputRouteMonitor() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val handler = Handler(Looper.getMainLooper())
        synchronized(audioRecordingLock) {
            if (audioDeviceCallback != null) return
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    RtmpStreamEngine.getExistingInstanceOrNull()?.refreshAudioOutputRoute(applicationContext)
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    RtmpStreamEngine.getExistingInstanceOrNull()?.refreshAudioOutputRoute(applicationContext)
                }
            }
            try {
                am.registerAudioDeviceCallback(callback, handler)
                audioDeviceCallback = callback
            } catch (e: Exception) {
                Log.w(TAG, "Failed to register AudioDeviceCallback: ${e.message}")
            }
        }
        RtmpStreamEngine.getExistingInstanceOrNull()?.refreshAudioOutputRoute(applicationContext)
    }

    internal fun unregisterAudioOutputRouteMonitor() {
        val cb: AudioDeviceCallback? = synchronized(audioRecordingLock) {
            audioDeviceCallback.also { audioDeviceCallback = null }
        }
        if (cb != null) {
            try {
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.unregisterAudioDeviceCallback(cb)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister AudioDeviceCallback: ${e.message}")
            }
        }
    }

    internal fun isDualMicAccessibilityActive(): Boolean {
        val prefEnabled = try {
            StudioPreferences(applicationContext).isDualMicEnabledSync()
        } catch (_: Exception) {
            false
        }
        if (!prefEnabled) return false
        return try {
            DualMicAccessibilityService.isServiceConnected.value ||
                DualMicAccessibilityService.isAccessibilityEnabledInSystem(applicationContext)
        } catch (_: Exception) {
            DualMicAccessibilityService.isServiceConnected.value
        }
    }

    internal fun evaluateDualMicConflictAndNotify(
        configs: List<RecordingConfigSnapshot>,
        isStreamLive: Boolean,
        isDualMicActive: Boolean,
        ownSessionIds: Set<Int>,
        internalSessionId: Int,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        if (!isStreamLive || isDualMicActive) return false
        val shouldShow = synchronized(audioRecordingLock) {
            val withinCooldown = lastDualMicWarningElapsedMs != Long.MIN_VALUE &&
                (nowElapsedMs - lastDualMicWarningElapsedMs) < DUAL_MIC_WARNING_COOLDOWN_MS
            if (withinCooldown) {
                false
            } else if (shouldTriggerDualMicConflict(configs, ownSessionIds, internalSessionId)) {
                lastDualMicWarningElapsedMs = nowElapsedMs
                true
            } else {
                false
            }
        }
        if (shouldShow) {
            try {
                FloatingControlManager.getInstance(applicationContext).showDualMicWarningPill()
            } catch (e: Exception) {
                Log.w(TAG, "Unable to trigger Dual Mic warning pill: ${e.message}")
            }
        }
        return shouldShow
    }

    private fun refreshAndCheckOurMicSilenced(): Boolean {
        val engine = RtmpStreamEngine.getExistingInstanceOrNull() ?: return lastKnownOurMicSilenced
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val snapshots = toRecordingSnapshots(am?.activeRecordingConfigurations)
            if (snapshots.isNotEmpty()) {
                val ownIds = engine.getOwnAudioSessionIds()
                val ownMicId = engine.getMicAudioSessionId()
                val intId = engine.getInternalAudioSessionId()
                val silenced = isOwnMicSilenced(snapshots, ownMicId, intId)
                val otherSource = extractOtherAppMicSourceName(snapshots, ownIds)
                val otherSilenced = isOtherAppMicSilenced(snapshots, ownIds)
                engine.updateDualMicRecordingDiagnostics(silenced, otherSource, otherSilenced)
                lastKnownOurMicSilenced = silenced
                return silenced
            }
        } catch (_: Exception) {}
        return lastKnownOurMicSilenced
    }

    internal fun processRecordingSnapshots(
        snapshots: List<RecordingConfigSnapshot>,
        isStreamLive: Boolean,
        isDualMicPrefEnabled: Boolean,
        isDualMicAccessibilityOn: Boolean,
        ownSessionIds: Set<Int>,
        ownMicSessionId: Int,
        internalSessionId: Int,
        recreateMicAction: (audioSource: Int) -> Boolean,
        onDiagnosticsUpdated: (ourMicSilenced: Boolean, otherAppMicSource: String?) -> Unit = { _, _ -> },
        onRecoveryAttemptUpdated: (attempt: Int, usedVoiceRecognition: Boolean) -> Unit = { _, _ -> },
        isStillLiveProvider: () -> Boolean = { RtmpStreamEngine.getExistingInstanceOrNull()?.isSessionLive() == true },
        isStillSilencedProvider: () -> Boolean = { refreshAndCheckOurMicSilenced() },
        recoveryDispatcher: CoroutineDispatcher = Dispatchers.IO,
        currentMicSourceProvider: () -> Int = {
            RtmpStreamEngine.getExistingInstanceOrNull()?.getMicAudioSource() ?: MediaRecorder.AudioSource.MIC
        },
        onOtherAppSilencedUpdated: (Boolean) -> Unit = {},
        onWorkingMicSourceRemembered: (Int) -> Unit = {}
    ): Job? {
        val ourMicSilenced = isOwnMicSilenced(snapshots, ownMicSessionId, internalSessionId)
        val otherAppSource = extractOtherAppMicSourceName(snapshots, ownSessionIds)
        val otherAppSilenced = isOtherAppMicSilenced(snapshots, ownSessionIds)
        onDiagnosticsUpdated(ourMicSilenced, otherAppSource)
        onOtherAppSilencedUpdated(otherAppSilenced)

        val logKey = "$ourMicSilenced|${otherAppSource ?: "None"}|$otherAppSilenced|$isDualMicPrefEnabled|$isDualMicAccessibilityOn"
        if (logKey != lastDiagnosticLogKey) {
            lastDiagnosticLogKey = logKey
            CrashReportManager.recordBreadcrumb(
                "DualMic",
                "RecordingConfig: ourMicSilenced=$ourMicSilenced otherAppMic=${otherAppSource ?: "None"} otherAppSilenced=$otherAppSilenced dualMicPref=$isDualMicPrefEnabled accessibilityOn=$isDualMicAccessibilityOn"
            )
            if (isStreamLive) {
                StreamDiagnosticLogger.logEvent(
                    "DUAL_MIC_RECORDING_CONFIG",
                    "ourMicSilenced=$ourMicSilenced otherAppMic=${otherAppSource ?: "None"} otherAppSilenced=$otherAppSilenced"
                )
            }
        }

        evaluateDualMicConflictAndNotify(
            configs = snapshots,
            isStreamLive = isStreamLive,
            isDualMicActive = isDualMicPrefEnabled && isDualMicAccessibilityOn,
            ownSessionIds = ownSessionIds,
            internalSessionId = internalSessionId
        )

        if (!ourMicSilenced) {
            val explicitOwnEntry = if (ownMicSessionId > 0) {
                snapshots.firstOrNull { it.clientAudioSessionId == ownMicSessionId }
            } else null
            val confirmedUnsilenced = explicitOwnEntry != null && !explicitOwnEntry.isClientSilenced
            if (confirmedUnsilenced && isStreamLive && isDualMicPrefEnabled && isDualMicAccessibilityOn) {
                onWorkingMicSourceRemembered(explicitOwnEntry!!.clientAudioSource)
            }
            if (confirmedUnsilenced || micRecoveryJob?.isActive != true) {
                if (lastKnownOurMicSilenced) {
                    CrashReportManager.recordBreadcrumb("DualMic", "Our mic is no longer silenced")
                    StreamDiagnosticLogger.logEvent("MIC_RECOVERED", "Mic is active again")
                    AudioGlitchLogger.logEvent("MIC_RECOVERED", "Mic is active again")
                }
                lastKnownOurMicSilenced = false
                micRecoveryExhausted = false
                hasLoggedMicRecoveryRateLimit = false
                if (confirmedUnsilenced) {
                    micRecoveryJob?.cancel()
                    micRecoveryJob = null
                }
            }
            return micRecoveryJob
        }

        if (!lastKnownOurMicSilenced && isStreamLive) {
            val details = "otherAppMic=${otherAppSource ?: "None"} otherAppSilenced=$otherAppSilenced"
            StreamDiagnosticLogger.logEvent(
                "MIC_SILENCED",
                details
            )
            AudioGlitchLogger.logEvent("MIC_SILENCED", details)
        }
        lastKnownOurMicSilenced = true
        if (!isStreamLive || !isDualMicPrefEnabled) {
            return micRecoveryJob
        }
        if (micRecoveryJob?.isActive == true || micRecoveryExhausted) {
            return micRecoveryJob
        }
        if (!hasMicRecoveryQuotaRemaining()) {
            if (!hasLoggedMicRecoveryRateLimit) {
                hasLoggedMicRecoveryRateLimit = true
                CrashReportManager.recordBreadcrumb(
                    "DualMic",
                    "Mic recovery rate-limited (max $MAX_MIC_RECOVERY_ATTEMPTS attempts per ${MIC_RECOVERY_WINDOW_MS / 1000L}s)"
                )
                StreamDiagnosticLogger.logEvent(
                    "MIC_RECOVERY_RATE_LIMITED",
                    "max=$MAX_MIC_RECOVERY_ATTEMPTS windowSec=${MIC_RECOVERY_WINDOW_MS / 1000L}"
                )
            }
            return micRecoveryJob
        }

        val currentSource = currentMicSourceProvider()
        val candidateSources = buildList {
            add(currentSource)
            if (currentSource != MediaRecorder.AudioSource.MIC && !fallbackToMicUsedThisSession) {
                add(MediaRecorder.AudioSource.MIC)
            }
        }
        val job = serviceScope.launch(recoveryDispatcher) {
            try {
                var triedVoiceRecognition = false
                var rateLimited = false
                for (attemptIdx in candidateSources.indices) {
                    if (!isActive || !isStillLiveProvider()) return@launch
                    val candidateSource = candidateSources[attemptIdx]
                    if (attemptIdx > 0 && candidateSource == MediaRecorder.AudioSource.MIC) {
                        if (fallbackToMicUsedThisSession) break
                        fallbackToMicUsedThisSession = true
                    }
                    if (!tryConsumeMicRecoveryQuota()) {
                        rateLimited = true
                        if (!hasLoggedMicRecoveryRateLimit) {
                            hasLoggedMicRecoveryRateLimit = true
                            CrashReportManager.recordBreadcrumb(
                                "DualMic",
                                "Mic recovery rate-limited (max $MAX_MIC_RECOVERY_ATTEMPTS attempts per ${MIC_RECOVERY_WINDOW_MS / 1000L}s)"
                            )
                            StreamDiagnosticLogger.logEvent(
                                "MIC_RECOVERY_RATE_LIMITED",
                                "max=$MAX_MIC_RECOVERY_ATTEMPTS windowSec=${MIC_RECOVERY_WINDOW_MS / 1000L}"
                            )
                        }
                        break
                    }
                    val attempt = attemptIdx + 1
                    val sourceName = audioSourceToName(candidateSource)
                    val recreated = try {
                        recreateMicAction(candidateSource)
                    } catch (_: Exception) {
                        false
                    }
                    triedVoiceRecognition = triedVoiceRecognition ||
                        (candidateSource == MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    onRecoveryAttemptUpdated(attempt, triedVoiceRecognition)
                    CrashReportManager.recordBreadcrumb(
                        "DualMic",
                        "Mic silenced recovery attempt $attempt/${candidateSources.size} ($sourceName, recreated=$recreated)"
                    )
                    delay(micRecoveryGapMsForTest)
                    if (!isActive || !isStillLiveProvider()) return@launch
                    if (!isStillSilencedProvider()) {
                        micRecoveryExhausted = false
                        onWorkingMicSourceRemembered(candidateSource)
                        StreamDiagnosticLogger.logEvent(
                            "MIC_RECOVERED",
                            "source=$sourceName attempt=$attempt"
                        )
                        AudioGlitchLogger.logEvent("MIC_RECOVERED", "source=$sourceName attempt=$attempt")
                        CrashReportManager.recordBreadcrumb(
                            "DualMic",
                            "Mic recovered after $sourceName attempt $attempt/${candidateSources.size}"
                        )
                        return@launch
                    }
                }

                if (!rateLimited && isActive && isStillLiveProvider() && isStillSilencedProvider()) {
                    CrashReportManager.recordBreadcrumb(
                        "DualMic",
                        "Mic still silenced after recovery (${candidateSources.joinToString { audioSourceToName(it) }})"
                    )
                    micRecoveryExhausted = true
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Mic recovery failed: ${e.message}")
            }
        }
        micRecoveryJob = job
        return job
    }

    private fun handleRecordingConfigChanged(configs: List<AudioRecordingConfiguration>?) {
        try {
            val engine = RtmpStreamEngine.getExistingInstanceOrNull() ?: return
            val isLive = engine.rtmpClient.streamState.value.let {
                it == StreamState.LIVE || it == StreamState.STALLED
            }
            val isDualMicPrefOn = StudioPreferences(applicationContext).isDualMicEnabledSync()
            val isDualMicEffectiveOn = isDualMicAccessibilityActive()
            val snapshots = toRecordingSnapshots(configs)
            val ownIds = engine.getOwnAudioSessionIds()
            val otherSilenced = isOtherAppMicSilenced(snapshots, ownIds)
            processRecordingSnapshots(
                snapshots = snapshots,
                isStreamLive = isLive,
                isDualMicPrefEnabled = isDualMicPrefOn,
                isDualMicAccessibilityOn = isDualMicEffectiveOn,
                ownSessionIds = ownIds,
                ownMicSessionId = engine.getMicAudioSessionId(),
                internalSessionId = engine.getInternalAudioSessionId(),
                recreateMicAction = { source -> engine.recreateMicAudioRecord(source, dualMicActive = isDualMicEffectiveOn) },
                onDiagnosticsUpdated = { silenced, otherSource ->
                    engine.updateDualMicRecordingDiagnostics(silenced, otherSource, otherSilenced)
                },
                onRecoveryAttemptUpdated = { attempt, usedVoiceRec ->
                    engine.recordMicRecoveryAttempt(attempt, usedVoiceRec)
                },
                currentMicSourceProvider = { engine.getMicAudioSource() },
                onWorkingMicSourceRemembered = { working ->
                    engine.markWorkingMicSourceForSession(working)
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "Error handling audio recording config change: ${e.message}")
        }
    }

    internal fun registerAudioRecordingMonitor() {
        var initialCheckHandler: Handler? = null
        var audioManagerRef: AudioManager? = null
        synchronized(audioRecordingLock) {
            if (audioRecordingCallback != null) return
            try {
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
                val thread = HandlerThread("KU-AudioWatch").apply { start() }
                val bgHandler = Handler(thread.looper)
                val callback = object : AudioManager.AudioRecordingCallback() {
                    override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                        handleRecordingConfigChanged(configs)
                    }
                }
                am.registerAudioRecordingCallback(callback, bgHandler)
                audioRecordingThread = thread
                audioRecordingCallback = callback
                initialCheckHandler = bgHandler
                audioManagerRef = am
            } catch (e: Exception) {
                Log.w(TAG, "Failed to register AudioRecordingCallback: ${e.message}")
                audioRecordingCallback = null
                try {
                    audioRecordingThread?.quitSafely()
                } catch (_: Exception) {}
                audioRecordingThread = null
            }
        }
        initialCheckHandler?.post {
            try {
                val active = audioManagerRef?.activeRecordingConfigurations
                handleRecordingConfigChanged(active)
            } catch (e: Exception) {
                Log.w(TAG, "Initial active recording check failed: ${e.message}")
            }
        }
    }

    internal fun unregisterAudioRecordingMonitor() {
        val cb: AudioManager.AudioRecordingCallback?
        val thread: HandlerThread?
        synchronized(audioRecordingLock) {
            cb = audioRecordingCallback
            audioRecordingCallback = null
            thread = audioRecordingThread
            audioRecordingThread = null
            micRecoveryAttemptTimestampsMs.clear()
            hasLoggedMicRecoveryRateLimit = false
        }
        micRecoveryJob?.cancel()
        micRecoveryJob = null
        postStartMicWatchdogJob?.cancel()
        postStartMicWatchdogJob = null
        hasStartedPostStartWatchdogForSession = false
        lastKnownOurMicSilenced = false
        micRecoveryExhausted = false
        fallbackToMicUsedThisSession = false
        lastDiagnosticLogKey = null
        if (cb != null) {
            try {
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.unregisterAudioRecordingCallback(cb)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister AudioRecordingCallback: ${e.message}")
            }
        }
        if (thread != null) {
            try {
                thread.quitSafely()
            } catch (_: Exception) {}
        }
    }

    internal fun startPostStartMicSilenceWatchdog(
        isDualMicPrefEnabledProvider: () -> Boolean = {
            StudioPreferences(applicationContext).isDualMicEnabledSync()
        },
        isServiceConnectedProvider: () -> Boolean = {
            DualMicAccessibilityService.isServiceConnected.value
        },
        isStillLiveProvider: () -> Boolean = {
            RtmpStreamEngine.getExistingInstanceOrNull()?.isSessionLive() == true
        },
        snapshotsProvider: () -> List<RecordingConfigSnapshot> = {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            toRecordingSnapshots(am?.activeRecordingConfigurations)
        },
        recreateMicAction: (Int) -> Boolean = { source ->
            RtmpStreamEngine.getExistingInstanceOrNull()?.recreateMicAudioRecord(source, dualMicActive = true) ?: false
        },
        ownSessionIdsProvider: () -> Set<Int> = {
            RtmpStreamEngine.getExistingInstanceOrNull()?.getOwnAudioSessionIds() ?: emptySet()
        },
        ownMicSessionIdProvider: () -> Int = {
            RtmpStreamEngine.getExistingInstanceOrNull()?.getMicAudioSessionId() ?: -1
        },
        internalSessionIdProvider: () -> Int = {
            RtmpStreamEngine.getExistingInstanceOrNull()?.getInternalAudioSessionId() ?: -1
        },
        onDiagnosticsUpdated: ((Boolean, String?) -> Unit)? = null,
        onRecoveryAttemptUpdated: (Int, Boolean) -> Unit = { attempt, usedVoiceRec ->
            RtmpStreamEngine.getExistingInstanceOrNull()?.recordMicRecoveryAttempt(attempt, usedVoiceRec)
        },
        watchdogDispatcher: CoroutineDispatcher = Dispatchers.IO,
        currentMicSourceProvider: () -> Int = {
            RtmpStreamEngine.getExistingInstanceOrNull()?.getMicAudioSource() ?: MediaRecorder.AudioSource.MIC
        },
        onWorkingMicSourceRemembered: (Int) -> Unit = { working ->
            RtmpStreamEngine.getExistingInstanceOrNull()?.markWorkingMicSourceForSession(working)
        }
    ): Job? {
        if (hasStartedPostStartWatchdogForSession) return postStartMicWatchdogJob
        if (!isDualMicPrefEnabledProvider() || !isServiceConnectedProvider()) return null
        hasStartedPostStartWatchdogForSession = true
        postStartMicWatchdogJob?.cancel()
        val totalMs = postStartWatchdogDurationMsForTest.coerceAtLeast(0L)
        val intervalMs = postStartWatchdogIntervalMsForTest.coerceAtLeast(1L)
        val checks = (totalMs / intervalMs).toInt().coerceAtLeast(1)
        val job = serviceScope.launch(watchdogDispatcher) {
            try {
                for (tick in 1..checks) {
                    delay(intervalMs)
                    if (!isActive || !isStillLiveProvider()) return@launch
                    if (!isDualMicPrefEnabledProvider() || !isServiceConnectedProvider()) return@launch
                    val snapshots = snapshotsProvider()
                    val ownIds = ownSessionIdsProvider()
                    val ownMicId = ownMicSessionIdProvider()
                    val intId = internalSessionIdProvider()
                    val otherSilenced = isOtherAppMicSilenced(snapshots, ownIds)
                    val diagUpdater: (Boolean, String?) -> Unit = onDiagnosticsUpdated ?: { silenced, other ->
                        RtmpStreamEngine.getExistingInstanceOrNull()
                            ?.updateDualMicRecordingDiagnostics(silenced, other, otherSilenced)
                    }
                    processRecordingSnapshots(
                        snapshots = snapshots,
                        isStreamLive = true,
                        isDualMicPrefEnabled = true,
                        isDualMicAccessibilityOn = true,
                        ownSessionIds = ownIds,
                        ownMicSessionId = ownMicId,
                        internalSessionId = intId,
                        recreateMicAction = recreateMicAction,
                        onDiagnosticsUpdated = diagUpdater,
                        onRecoveryAttemptUpdated = onRecoveryAttemptUpdated,
                        isStillLiveProvider = isStillLiveProvider,
                        isStillSilencedProvider = {
                            val latest = snapshotsProvider()
                            if (latest.isNotEmpty()) {
                                isOwnMicSilenced(latest, ownMicSessionIdProvider(), internalSessionIdProvider())
                            } else {
                                lastKnownOurMicSilenced
                            }
                        },
                        recoveryDispatcher = watchdogDispatcher,
                        currentMicSourceProvider = currentMicSourceProvider,
                        onWorkingMicSourceRemembered = onWorkingMicSourceRemembered
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Post-start mic silence watchdog error: ${e.message}")
            }
        }
        postStartMicWatchdogJob = job
        return job
    }

    internal fun recreateMicForDualMicServiceConnected(engine: RtmpStreamEngine): Int? {
        micRecoveryJob?.cancel()
        micRecoveryJob = null
        micRecoveryExhausted = false
        hasStartedPostStartWatchdogForSession = false
        val isDualMicPrefOn = try {
            StudioPreferences(applicationContext).isDualMicEnabledSync()
        } catch (_: Exception) {
            false
        }
        if (!isDualMicPrefOn) {
            postStartMicWatchdogJob?.cancel()
            postStartMicWatchdogJob = null
            if (engine.isMicCreatedWithDualMicActive()) {
                val standardSource = StudioPreferences(applicationContext)
                    .getMicSourcePreferenceSync()
                    .androidAudioSource()
                engine.recreateMicAudioRecord(standardSource, dualMicActive = false)
            }
            return null
        }
        val preferred = engine.getSessionWorkingMicSource()
            ?: StudioPreferences(applicationContext).getMicSourcePreferenceSync().androidAudioSource()
        val ordered = listOf(preferred, MediaRecorder.AudioSource.MIC).distinct()
        var chosen: Int? = null
        for (src in ordered) {
            if (engine.recreateMicAudioRecord(src, dualMicActive = true)) {
                chosen = src
                break
            }
        }
        val sourceLabel = chosen?.let { audioSourceToName(it) } ?: engine.getMicAudioSourceName()
        CrashReportManager.recordBreadcrumb(
            "DualMic",
            "Service connected -> recreated AudioRecord with source=$sourceLabel"
        )
        StreamDiagnosticLogger.logEvent(
            "MIC_RECOVERED",
            "Dual Mic service connected -> recreated AudioRecord source=$sourceLabel"
        )
        AudioGlitchLogger.logEvent("MIC_RECOVERED", "Dual Mic service connected source=$sourceLabel")
        startPostStartMicSilenceWatchdog()
        return chosen
    }

    internal fun handleDualMicConnectionChangedDuringLive(
        isConnected: Boolean,
        isSessionLive: Boolean,
        isDualMicPrefEnabled: Boolean
    ): String? {
        if (!isSessionLive || !isDualMicPrefEnabled) {
            return null
        }
        return if (isConnected) {
            wasDualMicConnectedWhileLive = true
            hasShownDualMicDisconnectedNotice = false
            null
        } else if (wasDualMicConnectedWhileLive && !hasShownDualMicDisconnectedNotice) {
            hasShownDualMicDisconnectedNotice = true
            "Dual Mic disconnected — stream continues"
        } else {
            null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Process restarted by OS after crash/kill (START_STICKY null intent):
        // Never call startForeground(..., MEDIA_PROJECTION) without active projection consent.
        if (intent == null) {
            Log.w(TAG, "LiveStreamService restarted with null intent after process kill; checking crash recovery state.")
            CrashReportManager.recordBreadcrumb(TAG, "LiveStreamService restarted with null intent after process kill")
            StreamDiagnosticLogger.logEvent("SERVICE_RESTART", "LiveStreamService restarted with null intent after process kill")
            clearForegroundReadyState()
            releaseLocks()
            removeKeepScreenOnOverlay()
            val prefs = StudioPreferences(applicationContext)
            if (prefs.isResumeAfterCrashEnabledSync() && LiveSessionTracker.hasRecoverableSession(applicationContext)) {
                showCrashRecoveryNotification()
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }

        when (intent.action) {
            ACTION_START_SCREEN_CAPTURE -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val hasConsent = (resultCode == Activity.RESULT_OK && data != null) ||
                    (RtmpStreamEngine.getExistingInstanceOrNull()?.mediaProjection != null)
                val fgStarted = startForegroundNotification(
                    text = formatLiveNotificationText(),
                    markReady = false,
                    hasProjectionConsent = hasConsent
                )
                if (!fgStarted) {
                    return START_NOT_STICKY
                }
                if (resultCode == Activity.RESULT_OK && data != null) {
                    try {
                        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                        val mp = mpManager.getMediaProjection(resultCode, data)
                        if (mp != null) {
                            Log.i(TAG, "MediaProjection successfully acquired in LiveStreamService FGS context")
                            RtmpStreamEngine.getInstance(this).mediaProjection = mp
                            updateNotification(formatLiveNotificationText())
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error acquiring MediaProjection: ${e.message}", e)
                    }
                }
                pendingScreenCaptureStart = false
                _isForegroundReady.value = true
                maybeNotifyDualMicServiceNotRunningOnStart()
            }
            ACTION_TOGGLE_BRB -> {
                val engine = RtmpStreamEngine.getInstance(this)
                engine.setBrbActive(!engine.isBrbActive.value)
                startForegroundNotification(formatLiveNotificationText())
            }
            ACTION_TOGGLE_MUTE -> {
                val engine = RtmpStreamEngine.getInstance(this)
                if (!engine.isPaused.value) {
                    val currentlyMuted = engine.isMicMuted.value || engine.isInternalMuted.value
                    val nextMuted = !currentlyMuted
                    engine.setMicMuted(nextMuted)
                    engine.setInternalMuted(nextMuted)
                }
                startForegroundNotification(formatLiveNotificationText())
            }
            ACTION_TOGGLE_PAUSE -> {
                val engine = RtmpStreamEngine.getInstance(this)
                val nextPaused = !engine.isPaused.value
                engine.setPaused(nextPaused)
                val status = if (nextPaused) {
                    "⏸️ Stream Paused (Tap Resume in Notification)"
                } else {
                    formatLiveNotificationText(stateOverride = StreamState.LIVE)
                }
                startForegroundNotification(status)
            }
            ACTION_NEXT_SCENE -> {
                startForegroundNotification("Switching live scene...")
                val engine = RtmpStreamEngine.getInstance(this)
                serviceScope.launch {
                    try {
                        val repo = StudioRepository(this@LiveStreamService)
                        val activeMode = StudioPreferences(this@LiveStreamService).getActiveCanvasModeSync()
                        val scenes = withContext(Dispatchers.IO) { repo.getScenesByModeSync(activeMode) }
                        if (scenes.isNotEmpty()) {
                            val currentSceneId = engine.activeSceneId.value
                                ?: engine.activeSources.value.firstOrNull()?.sceneId
                            val curIdx = scenes.indexOfFirst { it.id == currentSceneId }.coerceAtLeast(0)
                            val nextScene = scenes[(curIdx + 1) % scenes.size]
                            engine.activateSceneAndAwait(
                                sceneId = nextScene.id,
                                restartMediaFromStart = true
                            )
                            updateNotification("🔴 LIVE | Scene: ${nextScene.name}")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error cycling scene from notification: ${e.message}", e)
                    }
                }
            }
            ACTION_CAPTURE_SAFE_NOTIFICATION -> {
                val captureSafe = getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
                    .getBoolean("capture_safe_notification_mode", false)
                val msg = if (captureSafe) {
                    "🔴 LIVE | Quick Controls active here (Capture-safe mode)"
                } else {
                    formatLiveNotificationText()
                }
                startForegroundNotification(msg)
            }
            ACTION_REFRESH_KEEP_SCREEN_ON -> {
                val engine = RtmpStreamEngine.getInstance(this)
                syncKeepScreenOnOverlay(engine.isSessionLive())
            }
            ACTION_STOP_STREAM -> {
                startForegroundNotification("Ending stream...")
                val engine = RtmpStreamEngine.getInstance(this)
                hasBeenActive = false
                hasShownOverlayMissingNotification = false
                hasMarkedLiveSession = false
                resetDualMicNoticeState()
                unregisterAudioRecordingMonitor()
                stopSessionMaintenanceLoop()
                LiveSessionTracker.clear(applicationContext)
                releaseLocks()
                removeKeepScreenOnOverlay()
                FloatingControlManager.getInstance(applicationContext).dismiss()
                RemoteControlServer.onStreamLiveChanged(applicationContext, false)
                serviceScope.launch(Dispatchers.IO) {
                    engine.stopStreaming()
                    clearForegroundReadyState()
                    stopForeground(true)
                    stopSelf()
                }
            }
            ACTION_START_STREAM -> {
                startForegroundNotification("Initializing Broadcast Studio...")
                maybeNotifyDualMicServiceNotRunningOnStart()
            }
            else -> {
                startForegroundNotification("Initializing Broadcast Studio...")
            }
        }
        return START_STICKY
    }

    internal fun acquireLocks() {
        synchronized(lockSync) {
            try {
                if (wakeLock == null) {
                    val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                    wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ZeroLag:Live")?.apply {
                        setReferenceCounted(false)
                    }
                }
                if (wakeLock?.isHeld == false) {
                    wakeLock?.acquire()
                    Log.i(TAG, "Acquired PARTIAL_WAKE_LOCK ZeroLag:Live")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to acquire WakeLock: ${e.message}")
            }

            try {
                if (wifiLock == null) {
                    val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wm?.createWifiLock(mode, "ZeroLag:LiveWifi")?.apply {
                        setReferenceCounted(false)
                    }
                }
                if (wifiLock?.isHeld == false) {
                    wifiLock?.acquire()
                    Log.i(TAG, "Acquired WifiLock ZeroLag:LiveWifi")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to acquire WifiLock: ${e.message}")
            }
        }
    }

    internal fun releaseLocks() {
        synchronized(lockSync) {
            try {
                val wl = wakeLock
                wakeLock = null
                if (wl != null && wl.isHeld) {
                    wl.release()
                    Log.i(TAG, "Released PARTIAL_WAKE_LOCK ZeroLag:Live")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing WakeLock: ${e.message}")
            }

            try {
                val wfl = wifiLock
                wifiLock = null
                if (wfl != null && wfl.isHeld) {
                    wfl.release()
                    Log.i(TAG, "Released WifiLock ZeroLag:LiveWifi")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing WifiLock: ${e.message}")
            }
        }
    }

    internal fun areLocksHeldForTest(): Boolean = synchronized(lockSync) {
        wakeLock?.isHeld == true && wifiLock?.isHeld == true
    }

    internal fun createKeepScreenOnLayoutParams(): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            1,
            1,
            type,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
    }

    internal fun syncKeepScreenOnOverlay(isLiveNow: Boolean) {
        val keepScreenOn = StudioPreferences(applicationContext).isKeepScreenOnWhileLiveSync()
        val hasOverlayPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(applicationContext)
        val shouldAttach = isLiveNow && keepScreenOn && hasOverlayPerm
        if (shouldAttach) {
            if (keepScreenOnView == null) {
                try {
                    val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
                    val v = View(applicationContext).apply { alpha = 0f }
                    wm.addView(v, createKeepScreenOnLayoutParams())
                    keepScreenOnView = v
                    Log.i(TAG, "Added 1x1 keep-screen-on overlay window while LIVE")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not add 1x1 keep-screen-on overlay: ${e.message}")
                }
            }
        } else {
            removeKeepScreenOnOverlay()
        }
    }

    internal fun removeKeepScreenOnOverlay() {
        val view = keepScreenOnView ?: return
        keepScreenOnView = null
        try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.removeViewImmediate(view)
            Log.i(TAG, "Removed 1x1 keep-screen-on overlay window")
        } catch (e: Exception) {
            Log.w(TAG, "Error removing 1x1 keep-screen-on overlay: ${e.message}")
        }
    }

    internal fun isKeepScreenOnOverlayAttachedForTest(): Boolean = keepScreenOnView != null

    private fun startSessionMaintenanceLoop(engine: RtmpStreamEngine) {
        if (maintenanceJob?.isActive == true) return
        maintenanceJob = serviceScope.launch {
            while (isActive && engine.isSessionLive()) {
                delay(LiveSessionTracker.HEARTBEAT_INTERVAL_MS)
                if (!isActive || !engine.isSessionLive()) break
                LiveSessionTracker.updateHeartbeat(applicationContext, engine.activeSceneId.value)
                updateNotification(formatLiveNotificationText())
            }
        }
    }

    private fun stopSessionMaintenanceLoop() {
        maintenanceJob?.cancel()
        maintenanceJob = null
    }

    internal fun formatLiveNotificationText(
        stateOverride: StreamState? = null,
        reconnectAttempt: Int = 0,
        retrySeconds: Int = 0,
        justReconnectedMessage: String? = null
    ): String {
        val engine = try { RtmpStreamEngine.getInstance(this) } catch (_: Exception) { null }
        val state = stateOverride ?: engine?.rtmpClient?.streamState?.value ?: StreamState.LIVE
        val uptimeStr = formatUptimeSeconds(engine?.rtmpClient?.durationSeconds?.value ?: 0L)
        val memSuffix = if (engine?.isMemoryWarningActive?.value == true) " • High memory" else ""
        val interruptedSuffix = if (engine?.isScreenCaptureInterrupted?.value == true) " • Capture paused (BRB)" else ""
        val captureSafe = getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("capture_safe_notification_mode", false)

        return when (state) {
            StreamState.RECONNECTING -> {
                val att = reconnectAttempt.coerceAtLeast(1)
                if (retrySeconds > 0) {
                    "Reconnecting… attempt $att (next in ${retrySeconds}s) • Uptime $uptimeStr"
                } else {
                    "Reconnecting… attempt $att • Uptime $uptimeStr"
                }
            }
            StreamState.STALLED -> "⚠️ Stream Stalled • Uptime $uptimeStr$memSuffix"
            StreamState.PAUSED -> "⏸️ Paused • Uptime $uptimeStr$memSuffix"
            else -> {
                val prefix = if (!justReconnectedMessage.isNullOrEmpty()) "$justReconnectedMessage • " else ""
                val modePart = if (captureSafe) "Quick Controls (Capture-safe)" else "LIVE"
                "${prefix}🔴 $modePart • Uptime $uptimeStr$interruptedSuffix$memSuffix"
            }
        }
    }

    private fun observeStreamState() {
        val engine = RtmpStreamEngine.getInstance(this@LiveStreamService)
        serviceScope.launch {
            combine(
                engine.rtmpClient.streamState,
                engine.rtmpClient.reconnectStatus
            ) { state, reconnect ->
                state to reconnect
            }.collectLatest { (state, reconnect) ->
                when (state) {
                    StreamState.LIVE -> {
                        hasBeenActive = true
                        if (!hasMarkedLiveSession) {
                            hasMarkedLiveSession = true
                            val prof = engine.currentProfile.value
                            LiveSessionTracker.markLive(
                                context = applicationContext,
                                profileId = prof?.id ?: -1L,
                                activeSceneId = engine.activeSceneId.value ?: -1L,
                                rtmpUrl = prof?.rtmpUrl ?: ""
                            )
                        }
                        acquireLocks()
                        syncKeepScreenOnOverlay(isLiveNow = true)
                        startSessionMaintenanceLoop(engine)
                        registerAudioRecordingMonitor()
                        startPostStartMicSilenceWatchdog()
                        maybeNotifyDualMicServiceNotRunningOnStart()
                        RemoteControlServer.onStreamLiveChanged(applicationContext, true)
                        try {
                            val prefs = getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
                            val enabled = prefs.getBoolean("floating_controls_enabled", true)
                            val captureSafeMode = prefs.getBoolean("capture_safe_notification_mode", false)
                            val hasOverlayPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                                Settings.canDrawOverlays(this@LiveStreamService)

                            val notifText = formatLiveNotificationText(
                                stateOverride = StreamState.LIVE,
                                justReconnectedMessage = reconnect.justReconnectedMessage
                            )

                            if (captureSafeMode) {
                                FloatingControlManager.getInstance(applicationContext)
                                    .setCaptureSafeNotificationModeEnabled(true, isStreamLive = true)
                                updateNotification(notifText)
                            } else if (enabled && hasOverlayPerm) {
                                updateNotification(notifText)
                                FloatingControlManager.getInstance(applicationContext).show()
                            } else if (enabled && !hasOverlayPerm) {
                                if (!hasShownOverlayMissingNotification) {
                                    hasShownOverlayMissingNotification = true
                                    Log.w(TAG, "Floating controls off: overlay permission missing")
                                    updateNotification("Floating controls off: overlay permission missing")
                                }
                            } else {
                                updateNotification(notifText)
                            }
                        } catch (e: Exception) {
                            updateNotification(formatLiveNotificationText(StreamState.LIVE))
                            Log.e(TAG, "Error showing floating control bubble from service: ${e.message}", e)
                        }
                    }
                    StreamState.PAUSED -> {
                        hasBeenActive = true
                        acquireLocks()
                        syncKeepScreenOnOverlay(isLiveNow = true)
                        startSessionMaintenanceLoop(engine)
                        registerAudioRecordingMonitor()
                        RemoteControlServer.onStreamLiveChanged(applicationContext, true)
                        updateNotification(
                            formatLiveNotificationText(
                                stateOverride = StreamState.PAUSED
                            )
                        )
                    }
                    StreamState.RECONNECTING -> {
                        hasBeenActive = true
                        acquireLocks()
                        syncKeepScreenOnOverlay(isLiveNow = true)
                        startSessionMaintenanceLoop(engine)
                        RemoteControlServer.onStreamLiveChanged(applicationContext, true)
                        updateNotification(
                            formatLiveNotificationText(
                                stateOverride = StreamState.RECONNECTING,
                                reconnectAttempt = reconnect.attempt,
                                retrySeconds = reconnect.nextRetrySeconds
                            )
                        )
                    }
                    StreamState.STALLED -> {
                        hasBeenActive = true
                        acquireLocks()
                        syncKeepScreenOnOverlay(isLiveNow = true)
                        startSessionMaintenanceLoop(engine)
                        RemoteControlServer.onStreamLiveChanged(applicationContext, true)
                        updateNotification(
                            formatLiveNotificationText(
                                stateOverride = StreamState.STALLED
                            )
                        )
                    }
                    StreamState.CONNECTING, StreamState.PREPARING -> {
                        hasBeenActive = true
                        acquireLocks()
                        syncKeepScreenOnOverlay(isLiveNow = true)
                        updateNotification("Connecting to RTMP destination...")
                    }
                    StreamState.ERROR -> {
                        hasBeenActive = true
                        val errText = engine.rtmpClient.errorMessage.value
                        updateNotification(errText?.takeIf { it.isNotBlank() } ?: "⚠️ Stream Connection Error")
                    }
                    StreamState.ENDING -> {
                        hasBeenActive = true
                        hasShownOverlayMissingNotification = false
                        hasMarkedLiveSession = false
                        resetDualMicNoticeState()
                        unregisterAudioRecordingMonitor()
                        stopSessionMaintenanceLoop()
                        LiveSessionTracker.clear(applicationContext)
                        releaseLocks()
                        removeKeepScreenOnOverlay()
                        updateNotification("Ending broadcast...")
                        FloatingControlManager.getInstance(applicationContext).dismiss()
                        RemoteControlServer.onStreamLiveChanged(applicationContext, false)
                    }
                    StreamState.IDLE -> {
                        // Only stop service when returning to IDLE from an active state!
                        hasShownOverlayMissingNotification = false
                        hasMarkedLiveSession = false
                        resetDualMicNoticeState()
                        unregisterAudioRecordingMonitor()
                        stopSessionMaintenanceLoop()
                        releaseLocks()
                        removeKeepScreenOnOverlay()
                        FloatingControlManager.getInstance(applicationContext).dismiss()
                        RemoteControlServer.onStreamLiveChanged(applicationContext, false)
                        if (hasBeenActive) {
                            LiveSessionTracker.clear(applicationContext)
                            hasBeenActive = false
                            clearForegroundReadyState()
                            stopForeground(true)
                            stopSelf()
                        }
                    }
                }
            }
        }
        serviceScope.launch {
            engine.isScreenCaptureInterrupted.collect { interrupted ->
                if (engine.isSessionLive()) {
                    if (interrupted) {
                        updateNotification(formatLiveNotificationText())
                    } else {
                        updateNotification(formatLiveNotificationText())
                    }
                }
            }
        }
        serviceScope.launch {
            engine.isMemoryWarningActive.collect {
                if (engine.isSessionLive()) {
                    updateNotification(formatLiveNotificationText())
                }
            }
        }
        serviceScope.launch {
            var wasConnected: Boolean? = null
            DualMicAccessibilityService.isServiceConnected.collect { connected ->
                val prevConnected = wasConnected
                wasConnected = connected
                val dualMicPrefOn = StudioPreferences(applicationContext).isDualMicEnabledSync()
                val isLiveNow = engine.isSessionLive()
                if (connected && dualMicPrefOn) {
                    FloatingControlManager.getInstance(applicationContext).dismissDualMicWarningPill()
                    if (isLiveNow) {
                        micRecoveryJob?.cancel()
                        micRecoveryJob = null
                        micRecoveryExhausted = false
                        hasStartedPostStartWatchdogForSession = false
                        if (prevConnected == null && engine.hasStaleMicForDualMic()) {
                            engine.scheduleDebouncedMicRecreate(reason = "service_connected", useDualMicSources = true)
                        }
                        startPostStartMicSilenceWatchdog()
                    }
                } else if (!dualMicPrefOn && isLiveNow && engine.isMicCreatedWithDualMicActive()) {
                    engine.onDualMicPreferenceChanged(false)
                }
                val notice = handleDualMicConnectionChangedDuringLive(
                    isConnected = connected,
                    isSessionLive = isLiveNow,
                    isDualMicPrefEnabled = dualMicPrefOn
                )
                if (notice != null) {
                    Log.w(TAG, notice)
                    updateNotification(notice)
                }
            }
        }
        serviceScope.launch {
            var prevPref: Boolean? = null
            StudioPreferences(applicationContext).dualMicEnabled.collect { prefEnabled ->
                val wasEnabled = prevPref
                prevPref = prefEnabled
                val isLiveNow = engine.isSessionLive()
                if (!prefEnabled) {
                    micRecoveryJob?.cancel()
                    micRecoveryJob = null
                    postStartMicWatchdogJob?.cancel()
                    postStartMicWatchdogJob = null
                    micRecoveryExhausted = false
                    hasStartedPostStartWatchdogForSession = false
                    wasDualMicConnectedWhileLive = false
                    hasShownDualMicDisconnectedNotice = false
                    if (wasEnabled != null && isLiveNow && engine.isMicCreatedWithDualMicActive()) {
                        engine.onDualMicPreferenceChanged(false)
                    }
                } else if (wasEnabled == false && isDualMicAccessibilityActive()) {
                    FloatingControlManager.getInstance(applicationContext).dismissDualMicWarningPill()
                    if (isLiveNow) {
                        startPostStartMicSilenceWatchdog()
                        if (!engine.isMicCreatedWithDualMicActive()) {
                            engine.onDualMicPreferenceChanged(true)
                        }
                    }
                }
            }
        }
    }

    @Volatile
    internal var startForegroundInvokerForTest: ((Int, Notification, Int?) -> Unit)? = null

    @Volatile
    internal var stopSelfInvokerForTest: (() -> Unit)? = null

    @Volatile
    internal var sdkIntOverrideForTest: Int? = null

    private fun invokeStartForeground(id: Int, notification: Notification, foregroundServiceType: Int?) {
        val invoker = startForegroundInvokerForTest
        if (invoker != null) {
            invoker.invoke(id, notification, foregroundServiceType)
            return
        }
        if (foregroundServiceType != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(id, notification, foregroundServiceType)
        } else {
            startForeground(id, notification)
        }
    }

    private fun stopSelfSafely() {
        clearForegroundReadyState()
        try {
            val invoker = stopSelfInvokerForTest
            if (invoker != null) {
                invoker.invoke()
            } else {
                stopSelf()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping LiveStreamService after foreground failure: ${e.message}", e)
        }
    }

    internal fun startForegroundNotification(
        text: String,
        markReady: Boolean = true,
        hasProjectionConsent: Boolean = RtmpStreamEngine.getExistingInstanceOrNull()?.mediaProjection != null
    ): Boolean {
        val notification = buildNotification(text)
        val sdkInt = sdkIntOverrideForTest ?: Build.VERSION.SDK_INT
        var startedTypes = 0
        var started = false

        if (sdkInt >= Build.VERSION_CODES.Q) {
            val hasMicPerm = ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val hasCamPerm = ActivityCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            val candidates = buildForegroundTypeFallbackOrder(
                sdkInt = sdkInt,
                hasProjectionConsent = hasProjectionConsent,
                hasMicPerm = hasMicPerm,
                hasCamPerm = hasCamPerm
            )

            var lastError: Exception? = null
            for (candidateType in candidates) {
                try {
                    invokeStartForeground(NOTIFICATION_ID, notification, candidateType)
                    startedTypes = candidateType
                    started = true
                    break
                } catch (e: Exception) {
                    lastError = e
                    Log.w(TAG, "startForeground failed for type=$candidateType (${e.message}); trying next fallback")
                }
            }

            if (!started && sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    invokeStartForeground(NOTIFICATION_ID, notification, null)
                    startedTypes = 0
                    started = true
                } catch (e: Exception) {
                    lastError = e
                }
            }

            if (!started) {
                Log.e(
                    TAG,
                    "All startForeground fallbacks failed (sdk=$sdkInt, hasProjectionConsent=$hasProjectionConsent): ${lastError?.message}",
                    lastError
                )
                stopSelfSafely()
                return false
            }
        } else {
            try {
                invokeStartForeground(NOTIFICATION_ID, notification, null)
                startedTypes = 0
                started = true
            } catch (e: Exception) {
                Log.e(TAG, "Could not start foreground notification: ${e.message}", e)
                stopSelfSafely()
                return false
            }
        }

        activeForegroundServiceTypes = startedTypes
        if (markReady) {
            _isForegroundReady.value = true
        }
        return true
    }

    private fun updateNotification(text: String) {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to update notification: ${e.message}")
        }
    }

    internal fun showCrashRecoveryNotification() {
        try {
            val resumeIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_RESUME_CRASHED_STREAM, true)
            }
            val pendingIntent = PendingIntent.getActivity(
                this,
                11,
                resumeIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val crashNotification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("KU LIVE")
                .setContentText("Stream stopped unexpectedly. Tap to resume.")
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(CRASH_ALERT_NOTIFICATION_ID, crashNotification)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to show crash recovery notification: ${e.message}")
        }
    }

    internal fun buildNotification(contentText: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, LiveStreamService::class.java).apply { action = ACTION_STOP_STREAM },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val pauseIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, LiveStreamService::class.java).apply { action = ACTION_TOGGLE_PAUSE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val muteIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, LiveStreamService::class.java).apply { action = ACTION_TOGGLE_MUTE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val nextSceneIntent = PendingIntent.getService(
            this,
            4,
            Intent(this, LiveStreamService::class.java).apply { action = ACTION_NEXT_SCENE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val reacquireIntent = PendingIntent.getActivity(
            this,
            5,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_REACQUIRE_SCREEN_CAPTURE, true)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val engine = try { RtmpStreamEngine.getInstance(this) } catch (_: Exception) { null }
        val isMuted = engine?.let { it.isMicMuted.value || it.isInternalMuted.value } == true
        val isPaused = engine?.isPaused?.value == true
        val isScreenInterrupted = engine?.isScreenCaptureInterrupted?.value == true

        val muteLabel = if (isMuted) "🔊 Unmute" else "🔇 Mute"
        val pauseLabel = if (isPaused) "▶️ Resume" else "⏸️ Pause"

        val expandedControlsView = android.widget.RemoteViews(packageName, R.layout.notification_live_controls).apply {
            setTextViewText(R.id.notification_scene_label, contentText)
            setOnClickPendingIntent(R.id.notification_next_scene_btn, nextSceneIntent)
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("KU LIVE")
            .setContentText(contentText)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomBigContentView(expandedControlsView)

        if (isScreenInterrupted) {
            builder.addAction(0, "Resume Screen Capture", reacquireIntent)
        }
        builder.addAction(0, muteLabel, muteIntent)
            .addAction(0, pauseLabel, pauseIntent)
            .addAction(0, "Stop", stopIntent)
            .addAction(0, "🔀 Scene", nextSceneIntent)

        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "KU LIVE Foreground Broadcast",
                NotificationManager.IMPORTANCE_HIGH
            )
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        clearForegroundReadyState()
        unregisterAudioRecordingMonitor()
        unregisterAudioOutputRouteMonitor()
        stopSessionMaintenanceLoop()
        releaseLocks()
        removeKeepScreenOnOverlay()
        try {
            FloatingControlManager.getInstance(applicationContext).dismiss()
        } catch (_: Exception) {}
        try {
            RemoteControlServer.onStreamLiveChanged(applicationContext, false)
        } catch (_: Exception) {}
        serviceJob.cancel()
        super.onDestroy()
    }
}
