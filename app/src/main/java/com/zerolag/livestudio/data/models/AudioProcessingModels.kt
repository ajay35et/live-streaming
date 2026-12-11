package com.zerolag.livestudio.data.models

enum class EchoCancellationMode(val id: String, val label: String) {
    OFF("OFF", "Off"),
    STANDARD("STANDARD", "Standard"),
    STRONG("STRONG", "Strong");

    val usesAndroidEffects: Boolean
        get() = this == STANDARD || this == STRONG

    val usesEchoDucking: Boolean
        get() = this == STRONG

    companion object {
        fun fromString(raw: String?): EchoCancellationMode {
            val normalized = raw?.trim()?.uppercase()
            return entries.firstOrNull { it.id == normalized || it.name == normalized } ?: OFF
        }
    }
}

enum class AudioEffectAttachStatus(val label: String) {
    ATTACHED("attached"),
    NOT_AVAILABLE("not available"),
    FAILED("failed")
}
