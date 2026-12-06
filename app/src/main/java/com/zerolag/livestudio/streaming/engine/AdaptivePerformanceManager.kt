package com.zerolag.livestudio.streaming.engine

import android.os.PowerManager

enum class ThermalPerfLevel(val label: String) {
    NORMAL("normal"),
    MODERATE("moderate"),
    THROTTLED("throttled")
}

data class ThermalDecision(
    val level: ThermalPerfLevel,
    val thermalStatusName: String,
    val bitrateCapKbps: Int,
    val targetFps: Int,
    val capVideoLayers720p: Boolean,
    val warningMessage: String?,
    val remoteWarning: String?
)

/**
 * Evaluates device thermal status and computes adaptive bitrate, FPS, and 720p layer-cap
 * adjustments without interrupting an active live broadcast.
 */
class AdaptivePerformanceManager {

    @Volatile
    var currentPerfLevel: ThermalPerfLevel = ThermalPerfLevel.NORMAL
        private set

    @Volatile
    var currentThermalStatusName: String = "normal"
        private set

    @Volatile
    var currentBitrateCapKbps: Int = -1
        private set

    @Volatile
    var currentEffectiveTargetFps: Int = 30
        private set

    @Volatile
    var currentRemoteWarning: String? = null
        private set

    fun reset(baseFps: Int = 30) {
        currentPerfLevel = ThermalPerfLevel.NORMAL
        currentThermalStatusName = "normal"
        currentBitrateCapKbps = -1
        currentEffectiveTargetFps = baseFps.coerceAtLeast(15)
        currentRemoteWarning = null
    }

    fun evaluate(
        thermalStatus: Int,
        baseBitrateKbps: Int,
        baseFps: Int
    ): ThermalDecision {
        val safeBitrate = baseBitrateKbps.coerceAtLeast(500)
        val safeFps = baseFps.coerceAtLeast(15)
        val statusName = mapStatusToName(thermalStatus)

        val decision = when {
            thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> {
                val capKbps = (safeBitrate * 0.55f).toInt().coerceAtLeast(500)
                val effectiveFps = if (safeFps > 30) 30 else safeFps
                ThermalDecision(
                    level = ThermalPerfLevel.THROTTLED,
                    thermalStatusName = statusName,
                    bitrateCapKbps = capKbps,
                    targetFps = effectiveFps,
                    capVideoLayers720p = true,
                    warningMessage = "Phone is hot — bitrate ${capKbps}Kbps, ${effectiveFps}fps, 720p",
                    remoteWarning = "Phone is hot"
                )
            }
            thermalStatus == PowerManager.THERMAL_STATUS_MODERATE -> {
                val capKbps = (safeBitrate * 0.75f).toInt().coerceAtLeast(800)
                ThermalDecision(
                    level = ThermalPerfLevel.MODERATE,
                    thermalStatusName = statusName,
                    bitrateCapKbps = capKbps,
                    targetFps = safeFps,
                    capVideoLayers720p = true,
                    warningMessage = "Phone is hot — bitrate ${capKbps}Kbps, 720p",
                    remoteWarning = "Phone is hot"
                )
            }
            else -> {
                ThermalDecision(
                    level = ThermalPerfLevel.NORMAL,
                    thermalStatusName = statusName,
                    bitrateCapKbps = -1,
                    targetFps = safeFps,
                    capVideoLayers720p = false,
                    warningMessage = null,
                    remoteWarning = null
                )
            }
        }

        currentPerfLevel = decision.level
        currentThermalStatusName = decision.thermalStatusName
        currentBitrateCapKbps = decision.bitrateCapKbps
        currentEffectiveTargetFps = decision.targetFps
        currentRemoteWarning = decision.remoteWarning
        return decision
    }

    companion object {
        fun mapStatusToName(status: Int): String = when {
            status >= PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
            status >= PowerManager.THERMAL_STATUS_SEVERE -> "severe"
            status == PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
            status == PowerManager.THERMAL_STATUS_LIGHT -> "light"
            status == PowerManager.THERMAL_STATUS_NONE -> "normal"
            else -> "unknown"
        }
    }
}
