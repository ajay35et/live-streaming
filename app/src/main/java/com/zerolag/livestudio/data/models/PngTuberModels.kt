package com.zerolag.livestudio.data.models

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

enum class PngTuberMovementStyle(
    val id: String,
    val label: String
) {
    UP_DOWN("UP_DOWN", "Up / Down"),
    LEFT_RIGHT("LEFT_RIGHT", "Left / Right"),
    BOUNCE_SWAY("BOUNCE_SWAY", "Bounce + Sway"),
    NONE("NONE", "None");

    companion object {
        fun fromString(raw: String?): PngTuberMovementStyle {
            return when (raw?.trim()?.uppercase()) {
                "LEFT_RIGHT" -> LEFT_RIGHT
                "BOUNCE_SWAY" -> BOUNCE_SWAY
                "NONE" -> NONE
                else -> UP_DOWN
            }
        }
    }
}

@Immutable
data class PngTuberProfile(
    val id: String,
    val name: String,
    val isBuiltInDefault: Boolean = false,
    val eyesOpenMouthClosedUri: String,
    val eyesOpenMouthOpenUri: String,
    val eyesClosedMouthClosedUri: String = "",
    val eyesClosedMouthOpenUri: String = ""
) {
    fun resolveSlotUri(isTalking: Boolean, isBlinking: Boolean): String {
        val idle = eyesOpenMouthClosedUri.trim()
        val talk = eyesOpenMouthOpenUri.trim().ifEmpty { idle }
        val blinkIdle = eyesClosedMouthClosedUri.trim().ifEmpty { idle }
        val blinkTalk = eyesClosedMouthOpenUri.trim()
            .ifEmpty { talk }
            .ifEmpty { blinkIdle }
            .ifEmpty { idle }
        return when {
            isBlinking && isTalking -> blinkTalk
            isBlinking && !isTalking -> blinkIdle
            !isBlinking && isTalking -> talk
            else -> idle
        }
    }

    fun allNonBlankUris(): List<String> = listOf(
        eyesOpenMouthClosedUri.trim(),
        eyesOpenMouthOpenUri.trim(),
        eyesClosedMouthClosedUri.trim(),
        eyesClosedMouthOpenUri.trim()
    ).filter { it.isNotEmpty() }.distinct()

    fun normalizedWithFallbacks(): PngTuberProfile {
        val slot1 = eyesOpenMouthClosedUri.trim()
        val slot2 = eyesOpenMouthOpenUri.trim()
        val slot3 = eyesClosedMouthClosedUri.trim()
        val slot4 = eyesClosedMouthOpenUri.trim()
        return copy(
            name = name.trim().ifEmpty { DEFAULT_PROFILE_NAME },
            eyesOpenMouthClosedUri = slot1,
            eyesOpenMouthOpenUri = slot2,
            eyesClosedMouthClosedUri = slot3,
            eyesClosedMouthOpenUri = slot4
        )
    }

    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("isBuiltInDefault", isBuiltInDefault)
        put("eyesOpenMouthClosedUri", eyesOpenMouthClosedUri)
        put("eyesOpenMouthOpenUri", eyesOpenMouthOpenUri)
        put("eyesClosedMouthClosedUri", eyesClosedMouthClosedUri)
        put("eyesClosedMouthOpenUri", eyesClosedMouthOpenUri)
    }

    companion object {
        const val DEFAULT_PROFILE_ID = "default_pngtuber_profile"
        const val DEFAULT_PROFILE_NAME = "Default Gamer"

        fun createBuiltInDefault(
            packageName: String,
            customName: String = DEFAULT_PROFILE_NAME
        ): PngTuberProfile {
            return PngTuberProfile(
                id = DEFAULT_PROFILE_ID,
                name = customName.trim().ifEmpty { DEFAULT_PROFILE_NAME },
                isBuiltInDefault = true,
                eyesOpenMouthClosedUri = "android.resource://$packageName/drawable/pngtuber_default_open_closed",
                eyesOpenMouthOpenUri = "android.resource://$packageName/drawable/pngtuber_default_open_open",
                eyesClosedMouthClosedUri = "android.resource://$packageName/drawable/pngtuber_default_closed_closed",
                eyesClosedMouthOpenUri = "android.resource://$packageName/drawable/pngtuber_default_closed_open"
            )
        }

        fun fromJsonObject(obj: JSONObject): PngTuberProfile? {
            val id = obj.optString("id", "").trim()
            if (id.isEmpty()) return null
            val name = obj.optString("name", "").trim().ifEmpty {
                if (id == DEFAULT_PROFILE_ID) DEFAULT_PROFILE_NAME else "Custom PNGTuber"
            }
            return PngTuberProfile(
                id = id,
                name = name,
                isBuiltInDefault = obj.optBoolean("isBuiltInDefault", id == DEFAULT_PROFILE_ID),
                eyesOpenMouthClosedUri = obj.optString("eyesOpenMouthClosedUri", ""),
                eyesOpenMouthOpenUri = obj.optString("eyesOpenMouthOpenUri", ""),
                eyesClosedMouthClosedUri = obj.optString("eyesClosedMouthClosedUri", ""),
                eyesClosedMouthOpenUri = obj.optString("eyesClosedMouthOpenUri", "")
            ).normalizedWithFallbacks()
        }

        fun toJsonArray(profiles: List<PngTuberProfile>): JSONArray = JSONArray().apply {
            profiles.forEach { put(it.toJsonObject()) }
        }

        fun encodeListToJson(profiles: List<PngTuberProfile>): String {
            return toJsonArray(profiles).toString()
        }

        fun decodeListFromJson(rawJson: String?): List<PngTuberProfile> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(rawJson)
                val out = mutableListOf<PngTuberProfile>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    fromJsonObject(obj)?.let { out.add(it) }
                }
                out
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

@Immutable
data class PngTuberLayerConfig(
    val profileId: String = PngTuberProfile.DEFAULT_PROFILE_ID,
    val profileName: String = PngTuberProfile.DEFAULT_PROFILE_NAME,
    val movementStyle: PngTuberMovementStyle = PngTuberMovementStyle.UP_DOWN,
    val movementIntensity: Float = DEFAULT_MOVEMENT_INTENSITY,
    val voiceThreshold: Float = DEFAULT_VOICE_THRESHOLD,
    val blinkIntervalSec: Float = DEFAULT_BLINK_INTERVAL_SEC,
    val mirrorHorizontal: Boolean = false
) {
    fun sanitized(): PngTuberLayerConfig = copy(
        profileId = profileId.trim().ifEmpty { PngTuberProfile.DEFAULT_PROFILE_ID },
        profileName = profileName.trim().ifEmpty { PngTuberProfile.DEFAULT_PROFILE_NAME },
        movementIntensity = movementIntensity.coerceIn(MIN_MOVEMENT_INTENSITY, MAX_MOVEMENT_INTENSITY),
        voiceThreshold = voiceThreshold.coerceIn(MIN_VOICE_THRESHOLD, MAX_VOICE_THRESHOLD),
        blinkIntervalSec = blinkIntervalSec.coerceIn(MIN_BLINK_INTERVAL_SEC, MAX_BLINK_INTERVAL_SEC)
    )

    fun toJsonString(): String {
        val safe = sanitized()
        return JSONObject().apply {
            put("profileId", safe.profileId)
            put("profileName", safe.profileName)
            put("movementStyle", safe.movementStyle.id)
            put("movementIntensity", safe.movementIntensity.toDouble())
            put("voiceThreshold", safe.voiceThreshold.toDouble())
            put("blinkIntervalSec", safe.blinkIntervalSec.toDouble())
            put("mirrorHorizontal", safe.mirrorHorizontal)
        }.toString()
    }

    companion object {
        const val MIN_MOVEMENT_INTENSITY = 0.2f
        const val MAX_MOVEMENT_INTENSITY = 2.0f
        const val DEFAULT_MOVEMENT_INTENSITY = 1.0f

        const val MIN_VOICE_THRESHOLD = 0.01f
        const val MAX_VOICE_THRESHOLD = 0.35f
        const val DEFAULT_VOICE_THRESHOLD = 0.06f

        const val MIN_BLINK_INTERVAL_SEC = 1.5f
        const val MAX_BLINK_INTERVAL_SEC = 8.0f
        const val DEFAULT_BLINK_INTERVAL_SEC = 3.5f

        fun fromJson(configJson: String?): PngTuberLayerConfig {
            if (configJson.isNullOrBlank()) return PngTuberLayerConfig()
            return try {
                val obj = JSONObject(configJson)
                PngTuberLayerConfig(
                    profileId = obj.optString("profileId", PngTuberProfile.DEFAULT_PROFILE_ID),
                    profileName = obj.optString("profileName", PngTuberProfile.DEFAULT_PROFILE_NAME),
                    movementStyle = PngTuberMovementStyle.fromString(obj.optString("movementStyle", PngTuberMovementStyle.UP_DOWN.id)),
                    movementIntensity = obj.optDouble("movementIntensity", DEFAULT_MOVEMENT_INTENSITY.toDouble()).toFloat(),
                    voiceThreshold = obj.optDouble("voiceThreshold", DEFAULT_VOICE_THRESHOLD.toDouble()).toFloat(),
                    blinkIntervalSec = obj.optDouble("blinkIntervalSec", DEFAULT_BLINK_INTERVAL_SEC.toDouble()).toFloat(),
                    mirrorHorizontal = obj.optBoolean("mirrorHorizontal", false)
                ).sanitized()
            } catch (_: Exception) {
                PngTuberLayerConfig()
            }
        }
    }
}
