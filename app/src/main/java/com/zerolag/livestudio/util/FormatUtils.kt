package com.zerolag.livestudio.util

import java.util.Locale

fun formatBitrate(kbps: Int): String {
    val safeKbps = kbps.coerceAtLeast(0)
    return if (safeKbps >= 1000) {
        String.format(Locale.US, "%.1f Mbps", safeKbps / 1000.0)
    } else {
        "$safeKbps Kbps"
    }
}

fun formatDowntimeMs(downtimeMs: Long): String {
    val totalSec = (downtimeMs.coerceAtLeast(0L) / 1000L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return when {
        mins > 0L -> "${mins}m ${secs}s"
        else -> "${secs}s"
    }
}

fun formatUptimeSeconds(durationSeconds: Long): String {
    val safeSec = durationSeconds.coerceAtLeast(0L)
    val hours = safeSec / 3600L
    val minutes = (safeSec % 3600L) / 60L
    val seconds = safeSec % 60L
    return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
}
