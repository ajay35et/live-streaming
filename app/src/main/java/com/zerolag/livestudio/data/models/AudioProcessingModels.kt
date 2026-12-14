package com.zerolag.livestudio.data.models

import android.media.MediaRecorder

enum class EchoCancellationMode(val id: String, val label: String) {
    AUTO("AUTO", "Auto"),
    OFF("OFF", "Off"),
    STRONG("STRONG", "Strong");

    val usesAndroidEffects: Boolean
        get() = this == STRONG

    val usesNoiseSuppressor: Boolean
        get() = this == STRONG

    val usesAcousticEchoCanceler: Boolean
        get() = this == STRONG

    val usesEchoDucking: Boolean
        get() = this == STRONG

    fun resolveForExternalAudioRoute(hasExternalAudioOutput: Boolean): EchoCancellationMode {
        return when (this) {
            AUTO -> if (hasExternalAudioOutput) OFF else STRONG
            OFF -> OFF
            STRONG -> STRONG
        }
    }

    companion object {
        fun fromString(raw: String?): EchoCancellationMode {
            val normalized = raw?.trim()?.uppercase()
            if (normalized == "STANDARD") return AUTO
            return entries.firstOrNull { it.id == normalized || it.name == normalized } ?: AUTO
        }
    }
}

enum class AudioEffectAttachStatus(val label: String) {
    ATTACHED("attached"),
    NOT_AVAILABLE("not available"),
    FAILED("failed")
}

enum class MicSourcePreference(val id: String, val label: String, val audioSource: Int) {
    AUTO("AUTO", "Auto", MediaRecorder.AudioSource.VOICE_RECOGNITION),
    MIC("MIC", "MIC", MediaRecorder.AudioSource.MIC),
    VOICE_RECOGNITION("VOICE_RECOGNITION", "VOICE_RECOGNITION", MediaRecorder.AudioSource.VOICE_RECOGNITION),
    UNPROCESSED("UNPROCESSED", "UNPROCESSED", MediaRecorder.AudioSource.UNPROCESSED);

    fun androidAudioSource(): Int = audioSource

    companion object {
        fun fromString(raw: String?): MicSourcePreference {
            val normalized = raw?.trim()?.uppercase()
            return entries.firstOrNull { it.id == normalized || it.name == normalized } ?: AUTO
        }

        fun fromAudioSource(source: Int): MicSourcePreference {
            return when (source) {
                MediaRecorder.AudioSource.VOICE_RECOGNITION -> VOICE_RECOGNITION
                MediaRecorder.AudioSource.UNPROCESSED -> UNPROCESSED
                MediaRecorder.AudioSource.MIC -> MIC
                else -> AUTO
            }
        }
    }
}

enum class AudioMixMode(val id: String, val label: String) {
    MIX("MIX", "Mix"),
    MIC_ONLY("MIC_ONLY", "Mic only"),
    GAME_ONLY("GAME_ONLY", "Game only");

    val includesMic: Boolean
        get() = this == MIX || this == MIC_ONLY

    val includesGame: Boolean
        get() = this == MIX || this == GAME_ONLY

    companion object {
        fun fromString(raw: String?): AudioMixMode {
            val normalized = raw?.trim()?.uppercase()
            return entries.firstOrNull { it.id == normalized || it.name == normalized } ?: MIX
        }
    }
}

enum class DspStrength(val id: String, val label: String) {
    LOW("LOW", "Low"),
    MEDIUM("MEDIUM", "Medium"),
    HIGH("HIGH", "High");

    companion object {
        fun fromString(raw: String?): DspStrength {
            val normalized = raw?.trim()?.uppercase()
            return entries.firstOrNull { it.id == normalized || it.name == normalized } ?: MEDIUM
        }
    }
}
