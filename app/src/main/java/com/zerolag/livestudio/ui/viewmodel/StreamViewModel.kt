package com.zerolag.livestudio.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zerolag.livestudio.data.models.*
import com.zerolag.livestudio.data.repository.SecurityKeyStoreRepository
import com.zerolag.livestudio.data.repository.StudioRepository
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.service.LiveStreamService
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class StreamViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = StudioRepository(application)
    private val engine = RtmpStreamEngine.getInstance(application)

    val allProfiles: StateFlow<List<StreamProfileEntity>> = repository.allProfiles
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val selectedProfile: StateFlow<StreamProfileEntity?> = repository.selectedProfile
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val streamState: StateFlow<StreamState> = engine.rtmpClient.streamState
    val bitrateKbps: StateFlow<Int> = engine.rtmpClient.bitrateKbps
    val fps: StateFlow<Int> = engine.rtmpClient.fps
    val droppedFrames: StateFlow<Int> = engine.rtmpClient.droppedFrames
    val durationSeconds: StateFlow<Long> = engine.rtmpClient.durationSeconds
    val errorMessage: StateFlow<String?> = engine.rtmpClient.errorMessage
    val diagnostics: StateFlow<StreamDiagnostics> = engine.rtmpClient.diagnostics
    val reconnectStatus: StateFlow<ReconnectStatus> = engine.rtmpClient.reconnectStatus
    val isScreenCaptureInterrupted: StateFlow<Boolean> = engine.isScreenCaptureInterrupted
    val isMemoryWarningActive: StateFlow<Boolean> = engine.isMemoryWarningActive
    val thermalWarning: StateFlow<String?> = engine.thermalWarning

    // Real Audio Mixer Levels and Controls
    val micLevel: StateFlow<Float> = engine.micLevel
    val internalAudioLevel: StateFlow<Float> = engine.internalAudioLevel
    val finalMixLevel: StateFlow<Float> = engine.finalMixLevel
    val internalUnexpectedSilenceWarning: StateFlow<Boolean> = engine.internalUnexpectedSilenceWarning
    val isMicMuted: StateFlow<Boolean> = engine.isMicMuted
    val micVolume: StateFlow<Float> = engine.micVolume
    val isInternalMuted: StateFlow<Boolean> = engine.isInternalMuted
    val internalVolume: StateFlow<Float> = engine.internalVolume
    val audioMixMode: StateFlow<AudioMixMode> = engine.audioMixMode
    val micAgcEnabled: StateFlow<Boolean> = engine.micAgcEnabled
    val micAgcStrength: StateFlow<DspStrength> = engine.micAgcStrength
    val micGateEnabled: StateFlow<Boolean> = engine.micGateEnabled
    val micGateStrength: StateFlow<DspStrength> = engine.micGateStrength

    fun setMicVolume(vol: Float) = engine.setMicVolume(vol)
    fun setMicMuted(muted: Boolean) = engine.setMicMuted(muted)
    fun setInternalVolume(vol: Float) = engine.setInternalVolume(vol)
    fun setInternalMuted(muted: Boolean) = engine.setInternalMuted(muted)
    fun setAudioMixMode(mode: AudioMixMode) = engine.setAudioMixMode(mode)
    fun setMicAgcEnabled(enabled: Boolean) = engine.setMicAgcEnabled(enabled)
    fun setMicAgcStrength(strength: DspStrength) = engine.setMicAgcStrength(strength)
    fun setMicGateEnabled(enabled: Boolean) = engine.setMicGateEnabled(enabled)
    fun setMicGateStrength(strength: DspStrength) = engine.setMicGateStrength(strength)

    private val _decryptedKey = MutableStateFlow("")
    val decryptedKey: StateFlow<String> = _decryptedKey.asStateFlow()

    private val _isHomeLoading = MutableStateFlow(true)
    val isHomeLoading: StateFlow<Boolean> = _isHomeLoading.asStateFlow()

    init {
        viewModelScope.launch {
            repository.allProfiles.first()
            _isHomeLoading.value = false
        }
        viewModelScope.launch {
            selectedProfile.collectLatest { profile ->
                if (profile != null) {
                    try {
                        val fullProfile = repository.getSelectedProfileDecrypted()
                        if (fullProfile != null && fullProfile.streamKey.isNotEmpty()) {
                            _decryptedKey.value = fullProfile.streamKey
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("StreamViewModel", "Failed to load decrypted key: ${e.message}")
                        _decryptedKey.value = ""
                    }
                }
            }
        }
    }

    fun selectProfile(profileId: Long) {
        viewModelScope.launch {
            repository.setSelectedProfile(profileId)
        }
    }

    fun saveProfile(
        name: String,
        destination: StreamDestination = StreamDestination.CUSTOM_RTMP,
        rtmpUrl: String,
        streamKey: String,
        resolution: String = "1080p",
        streamOrientation: String = "LANDSCAPE",
        fps: Int = 30,
        videoBitrateKbps: Int = 4500,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        if (engine.isSessionLive()) {
            onError("Restart stream to change resolution or encoder profile.")
            return
        }
        _decryptedKey.value = streamKey
        viewModelScope.launch {
            try {
                val existing = selectedProfile.value ?: repository.getSelectedProfileDecrypted()
                val existingId = existing?.id ?: 0L

                val profile = StreamProfileEntity(
                    id = existingId,
                    profileName = name.ifEmpty { "Custom RTMP Live" },
                    destination = StreamDestination.CUSTOM_RTMP,
                    rtmpUrl = rtmpUrl.trim(),
                    streamKey = streamKey.trim(),
                    resolution = resolution,
                    streamOrientation = normalizeStreamOrientation(streamOrientation),
                    fps = fps,
                    videoBitrateKbps = videoBitrateKbps,
                    isSelected = true
                )
                repository.saveStreamProfile(profile)
                engine.updateCanvasSizeFromProfile(profile)
                onSuccess()
            } catch (e: Exception) {
                android.util.Log.e("StreamViewModel", "Error saving stream profile: ${e.message}", e)
                onError(e.localizedMessage ?: "Failed to save configuration to encrypted database.")
            }
        }
    }

    fun startStream() {
        val currentState = streamState.value
        if (currentState == StreamState.LIVE ||
            currentState == StreamState.STALLED ||
            currentState == StreamState.CONNECTING ||
            currentState == StreamState.PREPARING ||
            currentState == StreamState.RECONNECTING
        ) {
            android.util.Log.w("StreamViewModel", "Stream is already active or connecting ($currentState). Ignoring duplicate startStream call.")
            return
        }

        engine.setGoLiveRequested(true)
        viewModelScope.launch {
            val profile = try {
                repository.getSelectedProfileDecrypted() ?: selectedProfile.value
            } catch (e: Exception) {
                null
            }
            if (profile != null && profile.rtmpUrl.isNotEmpty()) {
                val key = try {
                    if (_decryptedKey.value.isNotEmpty()) {
                        _decryptedKey.value
                    } else if (profile.streamKey.isNotEmpty()) {
                        SecurityKeyStoreRepository.decrypt(profile.streamKey)
                    } else {
                        ""
                    }
                } catch (e: Exception) {
                    android.util.Log.e("StreamViewModel", "Failed to decrypt stream key: ${e.message}")
                    _decryptedKey.value = ""
                    try {
                        repository.saveStreamProfile(profile.copy(streamKey = ""))
                    } catch (_: Exception) {}
                    engine.setGoLiveRequested(false)
                    engine.rtmpClient.setErrorMessage("Invalid or corrupted stream key. Please re-enter your stream key.")
                    return@launch
                }

                if (key.isEmpty()) {
                    engine.setGoLiveRequested(false)
                    engine.rtmpClient.setErrorMessage("Stream key is missing. Please enter your stream key.")
                    return@launch
                }

                startStreamInternal(profile.copy(streamKey = key))
            } else {
                engine.setGoLiveRequested(false)
                engine.rtmpClient.setErrorMessage("RTMP URL is missing. Please configure your RTMP settings.")
            }
        }
    }

    private suspend fun startStreamInternal(profile: StreamProfileEntity) {
        LiveStreamService.ensureForegroundStartedAndAwait(getApplication())
        engine.startStreaming(profile.withNormalizedOrientation())
    }

    fun prepareCrashRecoverySession(
        profileId: Long,
        activeSceneId: Long,
        onPrepared: (hasVisibleScreen: Boolean) -> Unit,
        onError: (String) -> Unit
    ) {
        viewModelScope.launch {
            try {
                if (profileId > 0L) {
                    repository.setSelectedProfile(profileId)
                }
                val profile = repository.getSelectedProfileDecrypted() ?: selectedProfile.value
                if (profile == null || profile.rtmpUrl.isEmpty()) {
                    onError("Saved stream profile not found.")
                    return@launch
                }
                if (profile.streamKey.isNotEmpty()) {
                    _decryptedKey.value = profile.streamKey
                }
                val activeMode = com.zerolag.livestudio.data.preferences.StudioPreferences(getApplication())
                    .getActiveCanvasModeSync()
                val modeScenes = repository.getScenesByModeSync(activeMode)
                val targetSceneId = modeScenes.firstOrNull { it.id == activeSceneId }?.id
                    ?: modeScenes.firstOrNull()?.id
                    ?: repository.getAllScenesSync().firstOrNull { it.id == activeSceneId }?.id
                var hasVisibleScreen = false
                if (targetSceneId != null) {
                    val sceneSources = repository.getSourcesForSceneList(targetSceneId)
                    hasVisibleScreen = sceneSources.any { it.sourceType == SourceType.SCREEN && it.isVisible }
                    engine.activateSceneAndAwait(
                        sceneId = targetSceneId,
                        preloadedSources = sceneSources,
                        restartMediaFromStart = true
                    )
                }
                engine.updateCanvasSizeFromProfile(profile)
                onPrepared(hasVisibleScreen)
            } catch (e: Exception) {
                onError(e.message ?: "Failed to recover stream.")
            }
        }
    }

    fun stopStream() {
        viewModelScope.launch {
            engine.stopStreaming()
            LiveStreamService.stopService(getApplication())
        }
    }
}
