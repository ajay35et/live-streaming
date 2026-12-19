package com.zerolag.livestudio.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.KuStyle
import com.zerolag.livestudio.data.models.AudioMixMode
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.DspStrength
import com.zerolag.livestudio.data.models.EchoCancellationMode
import com.zerolag.livestudio.data.models.MicSourcePreference
import com.zerolag.livestudio.data.models.ScreenLookSettings
import com.zerolag.livestudio.data.models.ScreenScaleMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.studioDataStore by preferencesDataStore(name = "studio_settings")

class StudioPreferences(private val context: Context) {
    companion object {
        val KEY_CLEAN_CANVAS_V1 = booleanPreferencesKey("clean_canvas_v1")
        val KEY_FLOATING_CONTROLS = booleanPreferencesKey("floating_controls_enabled")
        val KEY_SHOW_OVERLAY_IN_STREAM = booleanPreferencesKey("show_overlay_in_stream")
        val KEY_SCREEN_SCALE_MODE = stringPreferencesKey("screen_scale_mode")
        val KEY_FREEZE_SCREEN_IN_STUDIO = booleanPreferencesKey("freeze_screen_in_studio")
        val KEY_CAPTURE_SAFE_NOTIFICATION_MODE = booleanPreferencesKey("capture_safe_notification_mode")
        val KEY_REMOTE_LIVE_VIEW_ENABLED = booleanPreferencesKey("remote_live_view_enabled")
        val KEY_REMOTE_LIVE_VIEW_KEY = stringPreferencesKey("remote_live_view_key")
        val KEY_REMOTE_PORT = intPreferencesKey("remote_port")
        val KEY_REMOTE_STOP_ALLOWED = booleanPreferencesKey("remote_stop_allowed")
        val KEY_SAFE_VIDEO_MODE = booleanPreferencesKey("safe_video_mode")
        val KEY_PAUSE_SCREEN_MEDIA_PATH = stringPreferencesKey("pause_screen_media_path")
        val KEY_PAUSE_SCREEN_SCALE_MODE = stringPreferencesKey("pause_screen_scale_mode")
        val KEY_AUTO_RECONNECT_ENABLED = booleanPreferencesKey("auto_reconnect_enabled")
        val KEY_MAX_RECONNECT_MINUTES = intPreferencesKey("max_reconnect_minutes")
        val KEY_KEEP_SCREEN_ON_WHILE_LIVE = booleanPreferencesKey("keep_screen_on_while_live")
        val KEY_RESUME_AFTER_CRASH = booleanPreferencesKey("resume_after_crash")
        val KEY_DEBUG_STRESS_MODE = booleanPreferencesKey("debug_stress_mode")
        val KEY_DUAL_MIC_ENABLED = booleanPreferencesKey("dual_mic_enabled")
        val KEY_ECHO_CANCELLATION_MODE = stringPreferencesKey("echo_cancellation_mode")
        val KEY_AUDIO_GLITCH_LOG_ENABLED = booleanPreferencesKey("audio_glitch_log_enabled")
        val KEY_BETA_UPDATES_ENABLED = booleanPreferencesKey("beta_updates_enabled")
        val KEY_INITIAL_PERMISSIONS_PROMPTED = booleanPreferencesKey("initial_permissions_prompted")
        val KEY_THEME_MODE = stringPreferencesKey("app_theme_mode")
        val KEY_AMOLED_BLACK = booleanPreferencesKey("amoled_black_enabled")
        val KEY_UI_STYLE = stringPreferencesKey("ui_style")
        val KEY_STYLE_AUTO_SWITCH_ENABLED = booleanPreferencesKey("style_auto_switch_enabled")
        val KEY_STYLE_LAST_ROTATION_PERIOD = stringPreferencesKey("style_last_rotation_period")
        val KEY_MIC_VOLUME = floatPreferencesKey("mic_volume")
        val KEY_INTERNAL_VOLUME = floatPreferencesKey("internal_volume")
        val KEY_MIC_MUTED = booleanPreferencesKey("mic_muted")
        val KEY_INTERNAL_MUTED = booleanPreferencesKey("internal_muted")
        val KEY_MIC_SOURCE = stringPreferencesKey("mic_source")
        val KEY_AUDIO_MIX_MODE = stringPreferencesKey("audio_mix_mode")
        val KEY_MIC_AGC_ENABLED = booleanPreferencesKey("mic_agc_enabled")
        val KEY_MIC_AGC_STRENGTH = stringPreferencesKey("mic_agc_strength")
        val KEY_MIC_GATE_ENABLED = booleanPreferencesKey("mic_gate_enabled")
        val KEY_MIC_GATE_STRENGTH = stringPreferencesKey("mic_gate_strength")
        val KEY_VIDEO_BITRATE_MODE = stringPreferencesKey("video_bitrate_mode")
        val KEY_ACTIVE_CANVAS_MODE = stringPreferencesKey("active_canvas_mode")
        val KEY_VERTICAL_SCREEN_SCALE_MODE = stringPreferencesKey("vertical_screen_scale_mode")
        val KEY_LANDSCAPE_SCREEN_LOOK_ENABLED = booleanPreferencesKey("landscape_screen_look_enabled")
        val KEY_LANDSCAPE_SCREEN_LOOK_SATURATION = intPreferencesKey("landscape_screen_look_saturation")
        val KEY_LANDSCAPE_SCREEN_LOOK_BRIGHTNESS = intPreferencesKey("landscape_screen_look_brightness")
        val KEY_LANDSCAPE_SCREEN_LOOK_SHARPNESS = intPreferencesKey("landscape_screen_look_sharpness")
        val KEY_VERTICAL_SCREEN_LOOK_ENABLED = booleanPreferencesKey("vertical_screen_look_enabled")
        val KEY_VERTICAL_SCREEN_LOOK_SATURATION = intPreferencesKey("vertical_screen_look_saturation")
        val KEY_VERTICAL_SCREEN_LOOK_BRIGHTNESS = intPreferencesKey("vertical_screen_look_brightness")
        val KEY_VERTICAL_SCREEN_LOOK_SHARPNESS = intPreferencesKey("vertical_screen_look_sharpness")
        val KEY_PNGTUBER_PROFILES_JSON = stringPreferencesKey("pngtuber_profiles_json")
        const val VIDEO_BITRATE_MODE_CBR = "CBR"
        const val VIDEO_BITRATE_MODE_VBR = "VBR"
        private const val PNGTUBER_PROFILES_PREF_KEY = "pngtuber_profiles_json"
        private const val SCALE_PREFS_NAME = "studio_scale_prefs"
        private const val SCALE_PREF_KEY = "screen_scale_mode"
        private const val VERTICAL_SCALE_PREF_KEY = "vertical_screen_scale_mode"
        private const val LANDSCAPE_LOOK_ENABLED_KEY = "landscape_screen_look_enabled"
        private const val LANDSCAPE_LOOK_SATURATION_KEY = "landscape_screen_look_saturation"
        private const val LANDSCAPE_LOOK_BRIGHTNESS_KEY = "landscape_screen_look_brightness"
        private const val LANDSCAPE_LOOK_SHARPNESS_KEY = "landscape_screen_look_sharpness"
        private const val VERTICAL_LOOK_ENABLED_KEY = "vertical_screen_look_enabled"
        private const val VERTICAL_LOOK_SATURATION_KEY = "vertical_screen_look_saturation"
        private const val VERTICAL_LOOK_BRIGHTNESS_KEY = "vertical_screen_look_brightness"
        private const val VERTICAL_LOOK_SHARPNESS_KEY = "vertical_screen_look_sharpness"
    }

    val isCleanCanvasDone: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_CLEAN_CANVAS_V1] ?: false
    }

    val floatingControlsEnabled: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_FLOATING_CONTROLS] ?: true
    }

    val showOverlayInStream: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_SHOW_OVERLAY_IN_STREAM] ?: false
    }

    val freezeScreenInStudio: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_FREEZE_SCREEN_IN_STUDIO] ?: true
    }

    val captureSafeNotificationMode: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_CAPTURE_SAFE_NOTIFICATION_MODE] ?: false
    }

    val remoteLiveViewEnabled: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_REMOTE_LIVE_VIEW_ENABLED] ?: isRemoteLiveViewEnabledSync()
    }

    val remoteLiveViewKey: Flow<String> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_REMOTE_LIVE_VIEW_KEY] ?: getRemoteLiveViewKeySync()
    }

    val remotePort: Flow<Int> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_REMOTE_PORT] ?: getRemotePortSync()
    }

    val remoteStopAllowed: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_REMOTE_STOP_ALLOWED] ?: isRemoteStopAllowedSync()
    }

    val safeVideoMode: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_SAFE_VIDEO_MODE] ?: isSafeVideoModeSync()
    }

    val pauseScreenMediaPath: Flow<String> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_PAUSE_SCREEN_MEDIA_PATH] ?: getPauseScreenMediaPathSync()
    }

    val pauseScreenScaleMode: Flow<ScreenScaleMode> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_PAUSE_SCREEN_SCALE_MODE] ?: getPauseScreenScaleModeSync().id
        val parsed = ScreenScaleMode.fromString(raw)
        if (parsed == ScreenScaleMode.FIT || parsed == ScreenScaleMode.CROP) parsed else ScreenScaleMode.CROP
    }

    val autoReconnectEnabled: Flow<Boolean> = context.studioDataStore.data.map { true }

    val maxReconnectMinutes: Flow<Int> = context.studioDataStore.data.map { 0 }

    val keepScreenOnWhileLive: Flow<Boolean> = context.studioDataStore.data.map { true }

    val resumeAfterCrash: Flow<Boolean> = context.studioDataStore.data.map { true }

    val debugStressMode: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_DEBUG_STRESS_MODE] ?: isDebugStressModeEnabledSync()
    }

    val dualMicEnabled: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_DUAL_MIC_ENABLED] ?: isDualMicEnabledSync()
    }

    val echoCancellationMode: Flow<EchoCancellationMode> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_ECHO_CANCELLATION_MODE]
        if (raw != null) EchoCancellationMode.fromString(raw) else getEchoCancellationModeSync()
    }

    val audioGlitchLogEnabled: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_AUDIO_GLITCH_LOG_ENABLED] ?: isAudioGlitchLogEnabledSync()
    }

    val betaUpdatesEnabled: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_BETA_UPDATES_ENABLED] ?: isBetaUpdatesEnabledSync()
    }

    val themeMode: Flow<String> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_THEME_MODE] ?: getThemeModeSync()
    }

    val amoledBlackEnabled: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_AMOLED_BLACK] ?: isAmoledBlackEnabledSync()
    }

    val uiStyle: Flow<KuStyle> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_UI_STYLE]
        if (raw != null) KuStyle.fromString(raw) else getUiStyleSync()
    }

    val styleAutoSwitchEnabled: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_STYLE_AUTO_SWITCH_ENABLED] ?: isStyleAutoSwitchEnabledSync()
    }

    val styleLastRotationPeriod: Flow<String> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_STYLE_LAST_ROTATION_PERIOD] ?: getStyleLastRotationPeriodSync()
    }

    val micVolume: Flow<Float> = context.studioDataStore.data.map { prefs ->
        (prefs[KEY_MIC_VOLUME] ?: getMicVolumeSync()).coerceIn(0f, 2f)
    }

    val internalVolume: Flow<Float> = context.studioDataStore.data.map { prefs ->
        (prefs[KEY_INTERNAL_VOLUME] ?: getInternalVolumeSync()).coerceIn(0f, 1f)
    }

    val micMuted: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_MIC_MUTED] ?: isMicMutedSync()
    }

    val internalMuted: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_INTERNAL_MUTED] ?: isInternalMutedSync()
    }

    val micSourcePreference: Flow<MicSourcePreference> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_MIC_SOURCE]
        if (raw != null) MicSourcePreference.fromString(raw) else getMicSourcePreferenceSync()
    }

    val audioMixMode: Flow<AudioMixMode> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_AUDIO_MIX_MODE]
        if (raw != null) AudioMixMode.fromString(raw) else getAudioMixModeSync()
    }

    val micAgcEnabled: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_MIC_AGC_ENABLED] ?: isMicAgcEnabledSync()
    }

    val micAgcStrength: Flow<DspStrength> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_MIC_AGC_STRENGTH]
        if (raw != null) DspStrength.fromString(raw) else getMicAgcStrengthSync()
    }

    val micGateEnabled: Flow<Boolean> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_MIC_GATE_ENABLED] ?: isMicGateEnabledSync()
    }

    val micGateStrength: Flow<DspStrength> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_MIC_GATE_STRENGTH]
        if (raw != null) DspStrength.fromString(raw) else getMicGateStrengthSync()
    }

    val videoBitrateMode: Flow<String> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_VIDEO_BITRATE_MODE] ?: getVideoBitrateModeSync()
        if (raw.equals(VIDEO_BITRATE_MODE_VBR, ignoreCase = true)) VIDEO_BITRATE_MODE_VBR else VIDEO_BITRATE_MODE_CBR
    }

    val screenScaleMode: Flow<ScreenScaleMode> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_SCREEN_SCALE_MODE] ?: getScreenScaleModeSync().id
        ScreenScaleMode.fromString(raw)
    }

    val verticalScreenScaleMode: Flow<ScreenScaleMode> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_VERTICAL_SCREEN_SCALE_MODE] ?: getVerticalScreenScaleModeSync().id
        val parsed = ScreenScaleMode.fromString(raw, fallback = ScreenScaleMode.FIT_BLUR)
        if (parsed in ScreenScaleMode.optionsForMode(CanvasMode.VERTICAL)) parsed else ScreenScaleMode.FIT_BLUR
    }

    val activeCanvasMode: Flow<CanvasMode> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[KEY_ACTIVE_CANVAS_MODE] ?: getActiveCanvasModeSync().id
        CanvasMode.fromString(raw)
    }

    val pngTuberProfilesJson: Flow<String?> = context.studioDataStore.data.map { prefs ->
        prefs[KEY_PNGTUBER_PROFILES_JSON] ?: getPngTuberProfilesJsonSync()
    }

    fun getScreenScaleModeSync(): ScreenScaleMode {
        val raw = context.getSharedPreferences(SCALE_PREFS_NAME, Context.MODE_PRIVATE)
            .getString(SCALE_PREF_KEY, ScreenScaleMode.FIT.id)
        val parsed = ScreenScaleMode.fromString(raw)
        return if (parsed in ScreenScaleMode.optionsForMode(CanvasMode.LANDSCAPE)) parsed else ScreenScaleMode.FIT
    }

    fun getVerticalScreenScaleModeSync(): ScreenScaleMode {
        val raw = context.getSharedPreferences(SCALE_PREFS_NAME, Context.MODE_PRIVATE)
            .getString(VERTICAL_SCALE_PREF_KEY, ScreenScaleMode.FIT_BLUR.id)
        val parsed = ScreenScaleMode.fromString(raw, fallback = ScreenScaleMode.FIT_BLUR)
        return if (parsed in ScreenScaleMode.optionsForMode(CanvasMode.VERTICAL)) parsed else ScreenScaleMode.FIT_BLUR
    }

    fun getScreenScaleModeForCanvasSync(canvasMode: CanvasMode): ScreenScaleMode {
        return when (canvasMode) {
            CanvasMode.LANDSCAPE -> getScreenScaleModeSync()
            CanvasMode.VERTICAL -> getVerticalScreenScaleModeSync()
        }
    }

    suspend fun setScreenScaleMode(mode: ScreenScaleMode) {
        val sanitized = if (mode in ScreenScaleMode.optionsForMode(CanvasMode.LANDSCAPE)) mode else ScreenScaleMode.FIT
        context.getSharedPreferences(SCALE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(SCALE_PREF_KEY, sanitized.id).apply()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_SCREEN_SCALE_MODE] = sanitized.id
        }
    }

    suspend fun setVerticalScreenScaleMode(mode: ScreenScaleMode) {
        val sanitized = if (mode in ScreenScaleMode.optionsForMode(CanvasMode.VERTICAL)) mode else ScreenScaleMode.FIT_BLUR
        context.getSharedPreferences(SCALE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(VERTICAL_SCALE_PREF_KEY, sanitized.id).apply()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_VERTICAL_SCREEN_SCALE_MODE] = sanitized.id
        }
    }

    suspend fun setScreenScaleModeForCanvas(canvasMode: CanvasMode, mode: ScreenScaleMode) {
        when (canvasMode) {
            CanvasMode.LANDSCAPE -> setScreenScaleMode(mode)
            CanvasMode.VERTICAL -> setVerticalScreenScaleMode(mode)
        }
    }

    val landscapeScreenLookSettings: Flow<ScreenLookSettings> = context.studioDataStore.data.map { prefs ->
        val fallback = getScreenLookSettingsForCanvasSync(CanvasMode.LANDSCAPE)
        ScreenLookSettings(
            enabled = prefs[KEY_LANDSCAPE_SCREEN_LOOK_ENABLED] ?: fallback.enabled,
            saturationPercent = prefs[KEY_LANDSCAPE_SCREEN_LOOK_SATURATION] ?: fallback.saturationPercent,
            brightness = prefs[KEY_LANDSCAPE_SCREEN_LOOK_BRIGHTNESS] ?: fallback.brightness,
            sharpness = prefs[KEY_LANDSCAPE_SCREEN_LOOK_SHARPNESS] ?: fallback.sharpness
        ).sanitized()
    }

    val verticalScreenLookSettings: Flow<ScreenLookSettings> = context.studioDataStore.data.map { prefs ->
        val fallback = getScreenLookSettingsForCanvasSync(CanvasMode.VERTICAL)
        ScreenLookSettings(
            enabled = prefs[KEY_VERTICAL_SCREEN_LOOK_ENABLED] ?: fallback.enabled,
            saturationPercent = prefs[KEY_VERTICAL_SCREEN_LOOK_SATURATION] ?: fallback.saturationPercent,
            brightness = prefs[KEY_VERTICAL_SCREEN_LOOK_BRIGHTNESS] ?: fallback.brightness,
            sharpness = prefs[KEY_VERTICAL_SCREEN_LOOK_SHARPNESS] ?: fallback.sharpness
        ).sanitized()
    }

    fun getScreenLookSettingsForCanvasSync(canvasMode: CanvasMode): ScreenLookSettings {
        val sp = context.getSharedPreferences(SCALE_PREFS_NAME, Context.MODE_PRIVATE)
        return when (canvasMode) {
            CanvasMode.LANDSCAPE -> ScreenLookSettings(
                enabled = sp.getBoolean(LANDSCAPE_LOOK_ENABLED_KEY, false),
                saturationPercent = sp.getInt(LANDSCAPE_LOOK_SATURATION_KEY, ScreenLookSettings.DEFAULT_SATURATION_PERCENT),
                brightness = sp.getInt(LANDSCAPE_LOOK_BRIGHTNESS_KEY, ScreenLookSettings.DEFAULT_BRIGHTNESS),
                sharpness = sp.getInt(LANDSCAPE_LOOK_SHARPNESS_KEY, ScreenLookSettings.DEFAULT_SHARPNESS)
            ).sanitized()
            CanvasMode.VERTICAL -> ScreenLookSettings(
                enabled = sp.getBoolean(VERTICAL_LOOK_ENABLED_KEY, false),
                saturationPercent = sp.getInt(VERTICAL_LOOK_SATURATION_KEY, ScreenLookSettings.DEFAULT_SATURATION_PERCENT),
                brightness = sp.getInt(VERTICAL_LOOK_BRIGHTNESS_KEY, ScreenLookSettings.DEFAULT_BRIGHTNESS),
                sharpness = sp.getInt(VERTICAL_LOOK_SHARPNESS_KEY, ScreenLookSettings.DEFAULT_SHARPNESS)
            ).sanitized()
        }
    }

    fun saveScreenLookSettingsForCanvasSync(canvasMode: CanvasMode, settings: ScreenLookSettings) {
        val sanitized = settings.sanitized()
        val editor = context.getSharedPreferences(SCALE_PREFS_NAME, Context.MODE_PRIVATE).edit()
        when (canvasMode) {
            CanvasMode.LANDSCAPE -> {
                editor.putBoolean(LANDSCAPE_LOOK_ENABLED_KEY, sanitized.enabled)
                    .putInt(LANDSCAPE_LOOK_SATURATION_KEY, sanitized.saturationPercent)
                    .putInt(LANDSCAPE_LOOK_BRIGHTNESS_KEY, sanitized.brightness)
                    .putInt(LANDSCAPE_LOOK_SHARPNESS_KEY, sanitized.sharpness)
            }
            CanvasMode.VERTICAL -> {
                editor.putBoolean(VERTICAL_LOOK_ENABLED_KEY, sanitized.enabled)
                    .putInt(VERTICAL_LOOK_SATURATION_KEY, sanitized.saturationPercent)
                    .putInt(VERTICAL_LOOK_BRIGHTNESS_KEY, sanitized.brightness)
                    .putInt(VERTICAL_LOOK_SHARPNESS_KEY, sanitized.sharpness)
            }
        }
        editor.apply()
    }

    suspend fun persistScreenLookSettingsToDataStore(canvasMode: CanvasMode, settings: ScreenLookSettings) {
        val sanitized = settings.sanitized()
        context.studioDataStore.edit { prefs ->
            when (canvasMode) {
                CanvasMode.LANDSCAPE -> {
                    prefs[KEY_LANDSCAPE_SCREEN_LOOK_ENABLED] = sanitized.enabled
                    prefs[KEY_LANDSCAPE_SCREEN_LOOK_SATURATION] = sanitized.saturationPercent
                    prefs[KEY_LANDSCAPE_SCREEN_LOOK_BRIGHTNESS] = sanitized.brightness
                    prefs[KEY_LANDSCAPE_SCREEN_LOOK_SHARPNESS] = sanitized.sharpness
                }
                CanvasMode.VERTICAL -> {
                    prefs[KEY_VERTICAL_SCREEN_LOOK_ENABLED] = sanitized.enabled
                    prefs[KEY_VERTICAL_SCREEN_LOOK_SATURATION] = sanitized.saturationPercent
                    prefs[KEY_VERTICAL_SCREEN_LOOK_BRIGHTNESS] = sanitized.brightness
                    prefs[KEY_VERTICAL_SCREEN_LOOK_SHARPNESS] = sanitized.sharpness
                }
            }
        }
    }

    suspend fun setScreenLookSettingsForCanvas(canvasMode: CanvasMode, settings: ScreenLookSettings) {
        val sanitized = settings.sanitized()
        saveScreenLookSettingsForCanvasSync(canvasMode, sanitized)
        persistScreenLookSettingsToDataStore(canvasMode, sanitized)
    }

    fun getActiveCanvasModeSync(): CanvasMode {
        val raw = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("active_canvas_mode", CanvasMode.LANDSCAPE.id)
        return CanvasMode.fromString(raw)
    }

    fun saveActiveCanvasModeSync(mode: CanvasMode) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("active_canvas_mode", mode.id).commit()
    }

    suspend fun setActiveCanvasMode(mode: CanvasMode) {
        saveActiveCanvasModeSync(mode)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_ACTIVE_CANVAS_MODE] = mode.id
        }
    }

    fun getLastActiveSceneIdSync(mode: CanvasMode): Long? {
        val raw = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getLong("last_active_scene_id_${mode.id}", -1L)
        return raw.takeIf { it > 0L }
    }

    fun saveLastActiveSceneIdSync(mode: CanvasMode, sceneId: Long?) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putLong("last_active_scene_id_${mode.id}", sceneId ?: -1L).apply()
    }

    suspend fun setCleanCanvasDone() {
        context.studioDataStore.edit { prefs ->
            prefs[KEY_CLEAN_CANVAS_V1] = true
        }
    }

    fun isFloatingControlsEnabledSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("floating_controls_enabled", true)
    }

    fun isFreezeScreenInStudioSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("freeze_screen_in_studio", true)
    }

    fun isCaptureSafeNotificationModeSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("capture_safe_notification_mode", false)
    }

    fun isRemoteLiveViewEnabledSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("remote_live_view_enabled", false)
    }

    fun getRemoteLiveViewKeySync(): String {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("remote_live_view_key", "") ?: ""
    }

    fun getRemotePortSync(): Int {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getInt("remote_port", -1)
    }

    fun isRemoteStopAllowedSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("remote_stop_allowed", false)
    }

    fun isSafeVideoModeSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("safe_video_mode", false)
    }

    fun getPauseScreenMediaPathSync(): String {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("pause_screen_media_path", "") ?: ""
    }

    fun getPauseScreenScaleModeSync(): ScreenScaleMode {
        val raw = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("pause_screen_scale_mode", ScreenScaleMode.CROP.id)
        val parsed = ScreenScaleMode.fromString(raw)
        return if (parsed == ScreenScaleMode.FIT || parsed == ScreenScaleMode.CROP) parsed else ScreenScaleMode.CROP
    }

    fun isAutoReconnectEnabledSync(): Boolean = true

    fun getMaxReconnectMinutesSync(): Int = 0

    fun isKeepScreenOnWhileLiveSync(): Boolean = true

    fun isResumeAfterCrashEnabledSync(): Boolean = true

    fun isDebugStressModeEnabledSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("debug_stress_mode", false)
    }

    fun isDualMicEnabledSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("dual_mic_enabled", false)
    }

    fun isInitialPermissionsPromptedSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("initial_permissions_prompted", false)
    }

    fun markInitialPermissionsPrompted() {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("initial_permissions_prompted", true).apply()
    }

    fun hasShownBatteryOptGuideSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("battery_opt_guide_shown", false)
    }

    fun markBatteryOptGuideShown() {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("battery_opt_guide_shown", true).apply()
    }

    fun getThemeModeSync(): String {
        val raw = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("app_theme_mode", "SYSTEM") ?: "SYSTEM"
        return when (raw.uppercase()) {
            "LIGHT", "DARK", "SYSTEM" -> raw.uppercase()
            else -> "SYSTEM"
        }
    }

    fun isAmoledBlackEnabledSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("amoled_black_enabled", false)
    }

    fun getUiStyleSync(): KuStyle {
        val raw = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("ui_style", KuStyle.DEFAULT_APP_STYLE.id)
        return KuStyle.fromString(raw)
    }

    fun saveUiStyleSync(style: KuStyle) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("ui_style", style.id).commit()
    }

    fun isStyleAutoSwitchEnabledSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("style_auto_switch_enabled", false)
    }

    fun saveStyleAutoSwitchEnabledSync(enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("style_auto_switch_enabled", enabled).commit()
    }

    fun getStyleLastRotationPeriodSync(): String {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("style_last_rotation_period", "") ?: ""
    }

    fun saveStyleLastRotationPeriodSync(period: String) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("style_last_rotation_period", period).commit()
    }

    fun getEchoCancellationModeSync(): EchoCancellationMode {
        val raw = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("echo_cancellation_mode", EchoCancellationMode.AUTO.id)
        return EchoCancellationMode.fromString(raw)
    }

    fun isAudioGlitchLogEnabledSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("audio_glitch_log_enabled", true)
    }

    fun isBetaUpdatesEnabledSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("beta_updates_enabled", false)
    }

    fun getMicVolumeSync(): Float {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getFloat("mic_volume", 1.0f)
            .coerceIn(0f, 2f)
    }

    fun getInternalVolumeSync(): Float {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getFloat("internal_volume", 0.9f)
            .coerceIn(0f, 1f)
    }

    fun isMicMutedSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("mic_muted", false)
    }

    fun isInternalMutedSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("internal_muted", false)
    }

    fun getMicSourcePreferenceSync(): MicSourcePreference {
        val raw = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("mic_source", MicSourcePreference.AUTO.id)
        return MicSourcePreference.fromString(raw)
    }

    fun getAudioMixModeSync(): AudioMixMode {
        val raw = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("audio_mix_mode", AudioMixMode.MIX.id)
        return AudioMixMode.fromString(raw)
    }

    fun isMicAgcEnabledSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("mic_agc_enabled", false)
    }

    fun getMicAgcStrengthSync(): DspStrength {
        val raw = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("mic_agc_strength", DspStrength.MEDIUM.id)
        return DspStrength.fromString(raw)
    }

    fun isMicGateEnabledSync(): Boolean {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getBoolean("mic_gate_enabled", true)
    }

    fun getMicGateStrengthSync(): DspStrength {
        val raw = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("mic_gate_strength", DspStrength.MEDIUM.id)
        return DspStrength.fromString(raw)
    }

    fun getVideoBitrateModeSync(): String {
        val raw = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString("video_bitrate_mode", VIDEO_BITRATE_MODE_CBR) ?: VIDEO_BITRATE_MODE_CBR
        return if (raw.equals(VIDEO_BITRATE_MODE_VBR, ignoreCase = true)) {
            VIDEO_BITRATE_MODE_VBR
        } else {
            VIDEO_BITRATE_MODE_CBR
        }
    }

    fun saveMicVolumeSync(vol: Float) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putFloat("mic_volume", vol.coerceIn(0f, 2f)).apply()
    }

    fun saveInternalVolumeSync(vol: Float) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putFloat("internal_volume", vol.coerceIn(0f, 1f)).apply()
    }

    fun saveMicMutedSync(muted: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("mic_muted", muted).apply()
    }

    fun saveInternalMutedSync(muted: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("internal_muted", muted).apply()
    }

    fun saveMicSourcePreferenceSync(source: MicSourcePreference) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("mic_source", source.id).commit()
    }

    fun saveAudioMixModeSync(mode: AudioMixMode) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("audio_mix_mode", mode.id).commit()
    }

    fun saveMicAgcEnabledSync(enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("mic_agc_enabled", enabled).commit()
    }

    fun saveMicAgcStrengthSync(strength: DspStrength) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("mic_agc_strength", strength.id).commit()
    }

    fun saveMicGateEnabledSync(enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("mic_gate_enabled", enabled).commit()
    }

    fun saveMicGateStrengthSync(strength: DspStrength) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("mic_gate_strength", strength.id).commit()
    }

    suspend fun setFloatingControlsEnabled(enabled: Boolean) {
        context.studioDataStore.edit { prefs ->
            prefs[KEY_FLOATING_CONTROLS] = enabled
        }
        // Also sync to SharedPreferences for instant background service access
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("floating_controls_enabled", enabled).apply()
    }

    suspend fun setShowOverlayInStream(show: Boolean) {
        context.studioDataStore.edit { prefs ->
            prefs[KEY_SHOW_OVERLAY_IN_STREAM] = show
        }
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("show_overlay_in_stream", show).apply()
    }

    suspend fun setFreezeScreenInStudio(enabled: Boolean) {
        context.studioDataStore.edit { prefs ->
            prefs[KEY_FREEZE_SCREEN_IN_STUDIO] = enabled
        }
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("freeze_screen_in_studio", enabled).apply()
    }

    suspend fun setCaptureSafeNotificationMode(enabled: Boolean) {
        context.studioDataStore.edit { prefs ->
            prefs[KEY_CAPTURE_SAFE_NOTIFICATION_MODE] = enabled
        }
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("capture_safe_notification_mode", enabled).apply()
    }

    suspend fun setRemoteLiveViewEnabled(enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("remote_live_view_enabled", enabled).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_REMOTE_LIVE_VIEW_ENABLED] = enabled
        }
    }

    suspend fun setRemoteLiveViewKey(key: String) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("remote_live_view_key", key).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_REMOTE_LIVE_VIEW_KEY] = key
        }
    }

    suspend fun setRemotePort(port: Int) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putInt("remote_port", port).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_REMOTE_PORT] = port
        }
    }

    suspend fun enableRemoteLiveViewPreservingKey(fallbackKeyIfEmpty: String): String {
        val existingKey = getRemoteLiveViewKeySync().trim()
        val keyToUse = existingKey.ifEmpty { fallbackKeyIfEmpty }
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("remote_live_view_enabled", true)
            .putString("remote_live_view_key", keyToUse)
            .commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_REMOTE_LIVE_VIEW_ENABLED] = true
            prefs[KEY_REMOTE_LIVE_VIEW_KEY] = keyToUse
        }
        return keyToUse
    }

    suspend fun setRemoteStopAllowed(allowed: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("remote_stop_allowed", allowed).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_REMOTE_STOP_ALLOWED] = allowed
        }
    }

    suspend fun setSafeVideoMode(enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("safe_video_mode", enabled).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_SAFE_VIDEO_MODE] = enabled
        }
    }

    suspend fun setPauseScreenMediaPath(path: String) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("pause_screen_media_path", path).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_PAUSE_SCREEN_MEDIA_PATH] = path
        }
    }

    suspend fun setPauseScreenScaleMode(mode: ScreenScaleMode) {
        val safeMode = if (mode == ScreenScaleMode.FIT || mode == ScreenScaleMode.CROP) mode else ScreenScaleMode.CROP
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("pause_screen_scale_mode", safeMode.id).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_PAUSE_SCREEN_SCALE_MODE] = safeMode.id
        }
    }

    suspend fun setAutoReconnectEnabled(@Suppress("UNUSED_PARAMETER") enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("auto_reconnect_enabled", true).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_AUTO_RECONNECT_ENABLED] = true
        }
    }

    suspend fun setMaxReconnectMinutes(@Suppress("UNUSED_PARAMETER") minutes: Int) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putInt("max_reconnect_minutes", 0).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_MAX_RECONNECT_MINUTES] = 0
        }
    }

    suspend fun setKeepScreenOnWhileLive(@Suppress("UNUSED_PARAMETER") enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("keep_screen_on_while_live", true).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_KEEP_SCREEN_ON_WHILE_LIVE] = true
        }
    }

    suspend fun setResumeAfterCrash(@Suppress("UNUSED_PARAMETER") enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("resume_after_crash", true).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_RESUME_AFTER_CRASH] = true
        }
    }

    suspend fun setDebugStressMode(enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("debug_stress_mode", enabled).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_DEBUG_STRESS_MODE] = enabled
        }
    }

    fun saveDualMicEnabledSync(enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("dual_mic_enabled", enabled).commit()
    }

    suspend fun setDualMicEnabled(enabled: Boolean) {
        saveDualMicEnabledSync(enabled)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_DUAL_MIC_ENABLED] = enabled
        }
    }

    fun saveEchoCancellationModeSync(mode: EchoCancellationMode) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("echo_cancellation_mode", mode.id).commit()
    }

    suspend fun setEchoCancellationMode(mode: EchoCancellationMode) {
        saveEchoCancellationModeSync(mode)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_ECHO_CANCELLATION_MODE] = mode.id
        }
    }

    fun saveAudioGlitchLogEnabledSync(enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("audio_glitch_log_enabled", enabled).commit()
    }

    suspend fun setAudioGlitchLogEnabled(enabled: Boolean) {
        saveAudioGlitchLogEnabledSync(enabled)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_AUDIO_GLITCH_LOG_ENABLED] = enabled
        }
    }

    fun saveBetaUpdatesEnabledSync(enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("beta_updates_enabled", enabled).commit()
    }

    suspend fun setBetaUpdatesEnabled(enabled: Boolean) {
        saveBetaUpdatesEnabledSync(enabled)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_BETA_UPDATES_ENABLED] = enabled
        }
    }

    suspend fun setThemeMode(mode: String) {
        val sanitized = when (mode.uppercase()) {
            "LIGHT", "DARK", "SYSTEM" -> mode.uppercase()
            else -> "SYSTEM"
        }
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("app_theme_mode", sanitized).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = sanitized
        }
    }

    suspend fun setAmoledBlackEnabled(enabled: Boolean) {
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("amoled_black_enabled", enabled).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_AMOLED_BLACK] = enabled
        }
    }

    suspend fun setUiStyle(style: KuStyle) {
        saveUiStyleSync(style)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_UI_STYLE] = style.id
        }
    }

    suspend fun setStyleAutoSwitchEnabled(enabled: Boolean) {
        saveStyleAutoSwitchEnabledSync(enabled)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_STYLE_AUTO_SWITCH_ENABLED] = enabled
        }
    }

    suspend fun setStyleLastRotationPeriod(period: String) {
        saveStyleLastRotationPeriodSync(period)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_STYLE_LAST_ROTATION_PERIOD] = period
        }
    }

    suspend fun setMicVolume(vol: Float) {
        val clamped = vol.coerceIn(0f, 2f)
        saveMicVolumeSync(clamped)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_MIC_VOLUME] = clamped
        }
    }

    suspend fun setInternalVolume(vol: Float) {
        val clamped = vol.coerceIn(0f, 1f)
        saveInternalVolumeSync(clamped)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_INTERNAL_VOLUME] = clamped
        }
    }

    suspend fun setMicMuted(muted: Boolean) {
        saveMicMutedSync(muted)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_MIC_MUTED] = muted
        }
    }

    suspend fun setInternalMuted(muted: Boolean) {
        saveInternalMutedSync(muted)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_INTERNAL_MUTED] = muted
        }
    }

    suspend fun setMicSourcePreference(source: MicSourcePreference) {
        saveMicSourcePreferenceSync(source)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_MIC_SOURCE] = source.id
        }
    }

    suspend fun setAudioMixMode(mode: AudioMixMode) {
        saveAudioMixModeSync(mode)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_AUDIO_MIX_MODE] = mode.id
        }
    }

    suspend fun setMicAgcEnabled(enabled: Boolean) {
        saveMicAgcEnabledSync(enabled)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_MIC_AGC_ENABLED] = enabled
        }
    }

    suspend fun setMicAgcStrength(strength: DspStrength) {
        saveMicAgcStrengthSync(strength)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_MIC_AGC_STRENGTH] = strength.id
        }
    }

    suspend fun setMicGateEnabled(enabled: Boolean) {
        saveMicGateEnabledSync(enabled)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_MIC_GATE_ENABLED] = enabled
        }
    }

    suspend fun setMicGateStrength(strength: DspStrength) {
        saveMicGateStrengthSync(strength)
        context.studioDataStore.edit { prefs ->
            prefs[KEY_MIC_GATE_STRENGTH] = strength.id
        }
    }

    suspend fun setVideoBitrateMode(mode: String) {
        val sanitized = if (mode.equals(VIDEO_BITRATE_MODE_VBR, ignoreCase = true)) {
            VIDEO_BITRATE_MODE_VBR
        } else {
            VIDEO_BITRATE_MODE_CBR
        }
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .edit().putString("video_bitrate_mode", sanitized).commit()
        context.studioDataStore.edit { prefs ->
            prefs[KEY_VIDEO_BITRATE_MODE] = sanitized
        }
    }

    fun getPngTuberProfilesJsonSync(): String? {
        return context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE)
            .getString(PNGTUBER_PROFILES_PREF_KEY, null)
    }

    fun savePngTuberProfilesJsonSync(json: String?) {
        val editor = context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit()
        if (json == null) {
            editor.remove(PNGTUBER_PROFILES_PREF_KEY)
        } else {
            editor.putString(PNGTUBER_PROFILES_PREF_KEY, json)
        }
        editor.commit()
    }

    suspend fun setPngTuberProfilesJson(json: String?) {
        savePngTuberProfilesJsonSync(json)
        context.studioDataStore.edit { prefs ->
            if (json == null) {
                prefs.remove(KEY_PNGTUBER_PROFILES_JSON)
            } else {
                prefs[KEY_PNGTUBER_PROFILES_JSON] = json
            }
        }
    }
}
