package com.zerolag.livestudio.data.models

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.PrimaryKey

enum class SourceType {
    SCREEN,
    CAMERA,
    IMAGE,
    TEXT,
    INTRO,
    OUTRO,
    BACKGROUND,
    VIDEO,
    GIF,
    BROWSER,
    PNGTUBER
}

enum class CameraShape {
    CIRCULAR,
    RECTANGULAR
}

enum class ScreenScaleMode(
    val id: String,
    val label: String,
    val shortLabel: String,
    val description: String
) {
    FIT(
        id = "FIT",
        label = "Fit Full Gameplay",
        shortLabel = "Fit Full",
        description = "Shows full gameplay; adds bars if needed"
    ),
    FIT_BLUR(
        id = "FIT_BLUR",
        label = "Fit (Blur)",
        shortLabel = "Fit (Blur)",
        description = "Full gameplay centered with blurred background fill"
    ),
    FIT_NO_BLUR(
        id = "FIT_NO_BLUR",
        label = "Fit (No Blur)",
        shortLabel = "Fit (No Blur)",
        description = "Fits gameplay without blur; background layer or black fills edges"
    ),
    CROP(
        id = "CROP",
        label = "Fill Screen (Crop Edges)",
        shortLabel = "Fill (Crop)",
        description = "Fills canvas by cropping side edges"
    ),
    STRETCH(
        id = "STRETCH",
        label = "Stretch to Fill",
        shortLabel = "Stretch",
        description = "Stretches gameplay to fill the 9:16 canvas"
    ),
    MATCH_SOURCE(
        id = "MATCH_SOURCE",
        label = "Match Source",
        shortLabel = "Match Source",
        description = "Matches canvas aspect ratio to your gameplay"
    );

    companion object {
        fun fromString(raw: String?, fallback: ScreenScaleMode = FIT): ScreenScaleMode {
            return when (raw?.trim()?.uppercase()) {
                "FIT" -> FIT
                "FIT_BLUR", "FIT BLUR", "BLUR" -> FIT_BLUR
                "FIT_NO_BLUR", "FIT (NO BLUR)", "FIT NO BLUR", "NO_BLUR" -> FIT_NO_BLUR
                "CROP", "FILL" -> CROP
                "STRETCH" -> STRETCH
                "MATCH_SOURCE", "MATCH SOURCE" -> MATCH_SOURCE
                else -> fallback
            }
        }

        fun optionsForMode(canvasMode: CanvasMode): List<ScreenScaleMode> {
            return when (canvasMode) {
                CanvasMode.LANDSCAPE -> listOf(FIT, CROP, MATCH_SOURCE)
                CanvasMode.VERTICAL -> listOf(FIT_BLUR, FIT_NO_BLUR, CROP, STRETCH)
            }
        }

        fun defaultForMode(canvasMode: CanvasMode): ScreenScaleMode {
            return when (canvasMode) {
                CanvasMode.LANDSCAPE -> FIT
                CanvasMode.VERTICAL -> FIT_BLUR
            }
        }
    }
}

enum class CanvasMode(
    val id: String,
    val displayLabel: String,
    val shortToggleLabel: String,
    val badgeLabel: String,
    val remoteLabel: String
) {
    LANDSCAPE(
        id = "LANDSCAPE",
        displayLabel = "Landscape (16:9)",
        shortToggleLabel = "Landscape",
        badgeLabel = "Landscape 16:9",
        remoteLabel = "Landscape"
    ),
    VERTICAL(
        id = "VERTICAL",
        displayLabel = "Short Live Vertical (9:16)",
        shortToggleLabel = "Short",
        badgeLabel = "Short Vertical 9:16",
        remoteLabel = "Vertical"
    );

    companion object {
        fun fromString(raw: String?): CanvasMode {
            return when (raw?.trim()?.uppercase()) {
                "VERTICAL" -> VERTICAL
                else -> LANDSCAPE
            }
        }
    }
}

@Immutable
data class ScreenLookSettings(
    val enabled: Boolean = false,
    val saturationPercent: Int = DEFAULT_SATURATION_PERCENT,
    val brightness: Int = DEFAULT_BRIGHTNESS,
    val sharpness: Int = DEFAULT_SHARPNESS
) {
    fun sanitized(): ScreenLookSettings = copy(
        saturationPercent = saturationPercent.coerceIn(MIN_SATURATION_PERCENT, MAX_SATURATION_PERCENT),
        brightness = brightness.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS),
        sharpness = sharpness.coerceIn(MIN_SHARPNESS, MAX_SHARPNESS)
    )

    fun isDefaultAdjustments(): Boolean =
        saturationPercent == DEFAULT_SATURATION_PERCENT &&
            brightness == DEFAULT_BRIGHTNESS &&
            sharpness == DEFAULT_SHARPNESS

    fun isEffectivelyActive(): Boolean = enabled && !isDefaultAdjustments()

    fun hasColorMatrixEffect(): Boolean =
        enabled && (saturationPercent != DEFAULT_SATURATION_PERCENT || brightness != DEFAULT_BRIGHTNESS)

    fun hasSharpnessEffect(): Boolean =
        enabled && sharpness > MIN_SHARPNESS

    companion object {
        const val MIN_SATURATION_PERCENT = 0
        const val MAX_SATURATION_PERCENT = 200
        const val DEFAULT_SATURATION_PERCENT = 100
        const val MIN_BRIGHTNESS = -50
        const val MAX_BRIGHTNESS = 50
        const val DEFAULT_BRIGHTNESS = 0
        const val MIN_SHARPNESS = 0
        const val MAX_SHARPNESS = 100
        const val DEFAULT_SHARPNESS = 0

        val DEFAULT = ScreenLookSettings()
    }
}

@Immutable
data class ScreenColorAdjustments(
    val brightness: Float = DEFAULT_BRIGHTNESS,
    val contrast: Float = DEFAULT_CONTRAST,
    val saturation: Float = DEFAULT_SATURATION
) {
    fun sanitized(): ScreenColorAdjustments = copy(
        brightness = if (brightness.isNaN() || brightness.isInfinite()) DEFAULT_BRIGHTNESS
        else brightness.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS),
        contrast = if (contrast.isNaN() || contrast.isInfinite()) DEFAULT_CONTRAST
        else contrast.coerceIn(MIN_CONTRAST, MAX_CONTRAST),
        saturation = if (saturation.isNaN() || saturation.isInfinite()) DEFAULT_SATURATION
        else saturation.coerceIn(MIN_SATURATION, MAX_SATURATION)
    )

    fun isNeutral(): Boolean {
        val s = sanitized()
        return kotlin.math.abs(s.brightness - DEFAULT_BRIGHTNESS) < EPSILON &&
            kotlin.math.abs(s.contrast - DEFAULT_CONTRAST) < EPSILON &&
            kotlin.math.abs(s.saturation - DEFAULT_SATURATION) < EPSILON
    }

    fun applyToConfigJson(existingConfigJson: String): String {
        val safe = sanitized()
        val json = try {
            if (existingConfigJson.isBlank()) org.json.JSONObject() else org.json.JSONObject(existingConfigJson)
        } catch (_: Exception) {
            org.json.JSONObject()
        }
        json.put(KEY_BRIGHTNESS, safe.brightness.toDouble())
        json.put(KEY_CONTRAST, safe.contrast.toDouble())
        json.put(KEY_SATURATION, safe.saturation.toDouble())
        return json.toString()
    }

    companion object {
        const val MIN_BRIGHTNESS = -0.5f
        const val MAX_BRIGHTNESS = 0.5f
        const val DEFAULT_BRIGHTNESS = 0.0f

        const val MIN_CONTRAST = 0.5f
        const val MAX_CONTRAST = 1.5f
        const val DEFAULT_CONTRAST = 1.0f

        const val MIN_SATURATION = 0.0f
        const val MAX_SATURATION = 2.0f
        const val DEFAULT_SATURATION = 1.0f

        const val KEY_BRIGHTNESS = "brightness"
        const val KEY_CONTRAST = "contrast"
        const val KEY_SATURATION = "saturation"

        private const val EPSILON = 0.0005f

        val DEFAULT = ScreenColorAdjustments()

        fun fromJson(configJson: String?): ScreenColorAdjustments {
            if (configJson.isNullOrBlank()) return DEFAULT
            return try {
                fromJsonObject(org.json.JSONObject(configJson))
            } catch (_: Exception) {
                DEFAULT
            }
        }

        fun fromJsonObject(json: org.json.JSONObject): ScreenColorAdjustments {
            val brightness = if (json.has(KEY_BRIGHTNESS)) {
                json.optDouble(KEY_BRIGHTNESS, DEFAULT_BRIGHTNESS.toDouble()).toFloat()
            } else DEFAULT_BRIGHTNESS
            val contrast = if (json.has(KEY_CONTRAST)) {
                json.optDouble(KEY_CONTRAST, DEFAULT_CONTRAST.toDouble()).toFloat()
            } else DEFAULT_CONTRAST
            val saturation = if (json.has(KEY_SATURATION)) {
                json.optDouble(KEY_SATURATION, DEFAULT_SATURATION.toDouble()).toFloat()
            } else DEFAULT_SATURATION
            return ScreenColorAdjustments(
                brightness = brightness,
                contrast = contrast,
                saturation = saturation
            ).sanitized()
        }
    }
}

fun SourceEntity.getScreenColorAdjustments(): ScreenColorAdjustments =
    if (sourceType == SourceType.SCREEN) ScreenColorAdjustments.fromJson(configJson)
    else ScreenColorAdjustments.DEFAULT

fun SourceEntity.withScreenColorAdjustments(adjustments: ScreenColorAdjustments): SourceEntity =
    copy(configJson = adjustments.applyToConfigJson(configJson))

enum class StreamDestination(val displayName: String, val defaultRtmpServer: String) {
    YOUTUBE("YouTube Live", "rtmp://a.rtmp.youtube.com/live2"),
    TWITCH("Twitch", "rtmp://live.twitch.tv/app"),
    FACEBOOK("Facebook Live", "rtmps://live-api-s.facebook.com:443/rtmp"),
    CUSTOM_RTMP("Custom RTMP / RTMPS", "")
}

enum class StreamState {
    IDLE,
    PREPARING,
    CONNECTING,
    LIVE,
    STALLED,
    RECONNECTING,
    PAUSED, // BRB scene active
    ENDING,
    ERROR
}

@Immutable
data class ReconnectStatus(
    val isReconnecting: Boolean = false,
    val attempt: Int = 0,
    val nextRetrySeconds: Int = 0,
    val lastDisconnectReason: String? = null,
    val justReconnectedMessage: String? = null
)

@Immutable
data class StreamDiagnostics(
    val tcpConnected: Boolean = false,
    val handshakeCompleted: Boolean = false,
    val connectAccepted: Boolean = false,
    val createStreamAccepted: Boolean = false,
    val assignedStreamId: Int = 0,
    val publishAccepted: Boolean = false,
    val videoEncoderInitialized: Boolean = false,
    val audioEncoderInitialized: Boolean = false,
    val isMediaProjectionGranted: Boolean = false,
    val isVirtualDisplayCreated: Boolean = false,
    val imageReaderCallbackCount: Long = 0,
    val capturedFps: Int = 0,
    val lastCapturedFrameTimeMs: Long = 0,
    val blackFrameCount: Long = 0,
    val avcHeaderSent: Boolean = false,
    val aacHeaderSent: Boolean = false,
    val firstKeyframeSent: Boolean = false,
    val capturedFrames: Long = 0,
    val compositedFrames: Long = 0,
    val compositedFps: Int = 0,
    val encodedFrames: Long = 0,
    val encodedFps: Int = 0,
    val keyFrames: Long = 0,
    val videoPacketsSent: Long = 0,
    val audioPacketsSent: Long = 0,
    val videoBytesSent: Long = 0,
    val audioBytesSent: Long = 0,
    val lastVideoTimestampMs: Long = 0,
    val lastAudioTimestampMs: Long = 0,
    val frameDropsCount: Int = 0,
    val avgFrameProcTimeMs: Float = 0f,
    val sendSpeedRatio: Float = 1.0f,
    val isSendingFasterThanRealtime: Boolean = false,
    val realtimeWarningCount: Int = 0,
    val reconnectCount: Int = 0,
    val lastDisconnectReason: String? = null,
    val totalDowntimeMs: Long = 0L,
    val lastServerError: String? = null
)

@Immutable
data class StreamMetrics(
    val isLive: Boolean = false,
    val state: StreamState = StreamState.IDLE,
    val bitrateKbps: Int = 0,
    val fps: Int = 0,
    val droppedFrames: Int = 0,
    val durationSeconds: Long = 0,
    val micAudioLevel: Float = 0f,
    val internalAudioLevel: Float = 0f,
    val rtmpUrl: String = "",
    val errorMessage: String? = null
)

@Immutable
@Entity(tableName = "scenes")
data class SceneEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val displayOrder: Int = 0,
    val isDefault: Boolean = false,
    val canvasMode: String = CanvasMode.LANDSCAPE.id,
    val createdAt: Long = System.currentTimeMillis()
)

@Immutable
@Entity(tableName = "sources")
data class SourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sceneId: Long,
    val sourceType: SourceType,
    val sourceName: String,
    val posX: Float = 0.1f, // Normalized 0.0 - 1.0 relative position
    val posY: Float = 0.1f,
    val width: Float = 0.4f, // Normalized 0.0 - 1.0 width
    val height: Float = 0.3f, // Normalized 0.0 - 1.0 height
    val rotation: Float = 0f,
    val opacity: Float = 1.0f,
    val isVisible: Boolean = true,
    val isLocked: Boolean = false,
    val zIndex: Int = 0,
    val configJson: String = "{}",
    val sizePercent: Int = 100
)

@Immutable
@Entity(tableName = "stream_profiles")
data class StreamProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileName: String,
    val destination: StreamDestination,
    val rtmpUrl: String,
    val streamKey: String, // Encrypted at repository layer
    val resolution: String = "1080p", // 480p, 720p, or 1080p
    val streamOrientation: String = "LANDSCAPE", // LANDSCAPE only
    val fps: Int = 30,
    val videoBitrateKbps: Int = 3500,
    val audioBitrateKbps: Int = 128,
    val audioSampleRateHz: Int = 48000,
    val isSelected: Boolean = false
)

fun normalizeStreamOrientation(orientation: String?): String = "LANDSCAPE"

fun StreamProfileEntity.withNormalizedOrientation(): StreamProfileEntity =
    if (streamOrientation == "LANDSCAPE") this else copy(streamOrientation = "LANDSCAPE")

@Immutable
@Entity(tableName = "intro_settings")
data class IntroSettingsEntity(
    @PrimaryKey val id: Int = 1,
    val introEnabled: Boolean = true,
    val introMediaUri: String = "",
    val pauseEnabled: Boolean = true,
    val pauseMediaUri: String = "",
    val outroEnabled: Boolean = true,
    val outroMediaUri: String = "",
    val autoPlayIntro: Boolean = true,
    val introDurationSec: Int = 5,
    val loopPauseVideo: Boolean = true
)

@Immutable
@Entity(tableName = "stream_history")
data class StreamHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val destination: String,
    val rtmpUrl: String,
    val durationSeconds: Long,
    val bytesSent: Long,
    val avgBitrateKbps: Int,
    val avgFps: Int,
    val timestamp: Long = System.currentTimeMillis()
)
