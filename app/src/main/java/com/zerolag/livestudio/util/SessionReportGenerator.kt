package com.zerolag.livestudio.util

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Combines StreamDiagnosticLogger (events & 45-min 5s health samples), CrashReportManager
 * (last JVM/native/ANR/exit crash report), and breadcrumbs into one human-readable
 * Session Report file: KU_LIVE_Report_YYYYMMDD_HHmm.txt.
 */
object SessionReportGenerator {

    private const val REPORT_FILE_PREFIX = "KU_LIVE_Report_"
    private const val LOW_FREE_MEM_THRESHOLD_MB = 150L
    private const val HOT_BATTERY_TEMP_C = 42.0
    internal const val MAX_REPORT_BYTES = 300 * 1024
    internal const val MAX_TIMELINE_LINES_PER_TYPE = 5

    internal data class ProbableCauseMatch(
        val title: String,
        val timestampMs: Long,
        val evidence: String
    )

    internal data class GeneratedReport(
        val fileName: String,
        val summaryVerdict: String,
        val probableCauses: List<ProbableCauseMatch>,
        val fullText: String
    )

    internal fun formatReportFileName(nowMs: Long = StreamDiagnosticLogger.wallTimeProvider()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date(nowMs))
        return "${REPORT_FILE_PREFIX}${stamp}.txt"
    }

    private fun formatHms(timeMs: Long): String {
        return SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timeMs))
    }

    private fun formatHm(timeMs: Long): String {
        return SimpleDateFormat("HH:mm", Locale.US).format(Date(timeMs))
    }

    private fun formatFullTime(timeMs: Long): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(timeMs))
    }

    internal fun formatDurationShort(totalSeconds: Long): String {
        val safeSec = totalSeconds.coerceAtLeast(0L)
        val hours = safeSec / 3600L
        val minutes = (safeSec % 3600L) / 60L
        val seconds = safeSec % 60L
        return when {
            hours > 0L -> "${hours}h ${minutes}m ${seconds}s"
            minutes > 0L -> "${minutes}m ${seconds}s"
            else -> "${seconds}s"
        }
    }

    private fun parseDetailInt(details: String, key: String): Int? {
        val m = Regex("""\b$key=(-?\d+)""").find(details) ?: return null
        return m.groupValues[1].toIntOrNull()
    }

    private fun parseDetailLong(details: String, key: String): Long? {
        val m = Regex("""\b$key=(-?\d+)""").find(details) ?: return null
        return m.groupValues[1].toLongOrNull()
    }

    private fun parseDetailValue(details: String, key: String): String? {
        val idx = details.indexOf("$key=")
        if (idx < 0) return null
        val start = idx + key.length + 1
        // Stop before known next key=value token or end of string
        val rest = details.substring(start)
        val nextKey = Regex("""\s+[a-zA-Z_]+=""").find(rest)
        return (if (nextKey != null) rest.substring(0, nextKey.range.first) else rest).trim()
    }

    private fun isHotThermalStatus(status: String): Boolean {
        val upper = status.trim().uppercase(Locale.US)
        return upper.contains("MODERATE") ||
            upper.contains("SEVERE") ||
            upper.contains("CRITICAL") ||
            upper.contains("EMERGENCY") ||
            upper.contains("SHUTDOWN")
    }

    internal fun sanitizeAll(raw: String): String {
        if (raw.isEmpty()) return raw
        return StreamDiagnosticLogger.sanitize(CrashReportManager.redactUrlsForLog(raw))
    }

    private fun getAppVersion(context: Context): String {
        return try {
            val pm = context.packageManager
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }
            "${pkgInfo.versionName ?: "unknown"} ($code)"
        } catch (_: Throwable) {
            "unknown"
        }
    }

    private fun nearestSampleAround(
        samples: List<Pair<Long, StreamDiagnosticLogger.EntryKind.Sample>>,
        targetTs: Long,
        maxWindowMs: Long = 15_000L
    ): Pair<Long, StreamDiagnosticLogger.EntryKind.Sample>? {
        var best: Pair<Long, StreamDiagnosticLogger.EntryKind.Sample>? = null
        var bestDiff = Long.MAX_VALUE
        for (pair in samples) {
            val diff = kotlin.math.abs(pair.first - targetTs)
            if (diff <= maxWindowMs && diff < bestDiff) {
                bestDiff = diff
                best = pair
            }
        }
        return best
    }

    internal fun diagnoseProbableCauses(
        entries: List<StreamDiagnosticLogger.Entry>,
        crashLogText: String,
        breadcrumbs: List<String>,
        nowMs: Long
    ): List<ProbableCauseMatch> {
        val matches = mutableListOf<ProbableCauseMatch>()
        val events = entries.mapNotNull { entry ->
            val kind = entry.kind as? StreamDiagnosticLogger.EntryKind.Event ?: return@mapNotNull null
            entry to kind
        }
        val samples = entries.mapNotNull { entry ->
            val kind = entry.kind as? StreamDiagnosticLogger.EntryKind.Sample ?: return@mapNotNull null
            entry.timestampMs to kind
        }
        val sampleEntryPairs = entries.mapNotNull { entry ->
            val kind = entry.kind as? StreamDiagnosticLogger.EntryKind.Sample ?: return@mapNotNull null
            entry to kind
        }

        // 1. Network drop: network switch, WiFi RSSI degradation near loss, OR explicit socket/network error (NOT generic "no send progress")
        val netDropHit = run {
            val explicitNetLoss = events.firstOrNull { (_, ev) ->
                val text = "${ev.event} ${ev.details}".lowercase(Locale.US)
                (ev.event in setOf("CONNECTION_LOST", "CONNECT_FAIL", "WATCHDOG_TRIGGER", "RECONNECT_FAIL")) &&
                    (text.contains("socket write error") ||
                        text.contains("write timeout") ||
                        text.contains("network disconnected") ||
                        text.contains("network switched") ||
                        text.contains("sockettimeoutexception") ||
                        text.contains("unknownhostexception") ||
                        text.contains("failed to connect") ||
                        text.contains("etimedout") ||
                        text.contains("econnreset"))
            }
            if (explicitNetLoss != null) {
                val (entry, _) = explicitNetLoss
                ProbableCauseMatch(
                    title = "Network drop",
                    timestampMs = entry.timestampMs,
                    evidence = "${formatHms(entry.timestampMs)} | ${entry.line}"
                )
            } else {
                val lossEvent = events.firstOrNull { (_, ev) ->
                    ev.event == "CONNECTION_LOST" || ev.event == "CONNECT_FAIL"
                }
                if (lossEvent != null) {
                    val lossTs = lossEvent.first.timestampMs
                    val nearbyNetEvent = events.firstOrNull { (e, ev) ->
                        ev.event == "NETWORK_CHANGE" && kotlin.math.abs(e.timestampMs - lossTs) <= 15_000L
                    }
                    if (nearbyNetEvent != null) {
                        ProbableCauseMatch(
                            title = "Network drop",
                            timestampMs = nearbyNetEvent.first.timestampMs,
                            evidence = "${formatHms(nearbyNetEvent.first.timestampMs)} | ${nearbyNetEvent.first.line} (near ${lossEvent.first.line})"
                        )
                    } else {
                        var netChangedOrWeakWifi: ProbableCauseMatch? = null
                        for (i in 1 until sampleEntryPairs.size) {
                            val prev = sampleEntryPairs[i - 1]
                            val cur = sampleEntryPairs[i]
                            if (kotlin.math.abs(cur.first.timestampMs - lossTs) <= 20_000L) {
                                if (!prev.second.networkType.equals(cur.second.networkType, ignoreCase = true)) {
                                    netChangedOrWeakWifi = ProbableCauseMatch(
                                        title = "Network drop",
                                        timestampMs = cur.first.timestampMs,
                                        evidence = "${formatHms(cur.first.timestampMs)} | network changed ${prev.second.networkType} -> ${cur.second.networkType} near ${lossEvent.first.line}"
                                    )
                                    break
                                }
                                val prevRssi = prev.second.wifiRssiDbm
                                val curRssi = cur.second.wifiRssiDbm
                                if ((curRssi != null && curRssi <= -82) ||
                                    (prevRssi != null && curRssi != null && (prevRssi - curRssi) >= 15)
                                ) {
                                    netChangedOrWeakWifi = ProbableCauseMatch(
                                        title = "Network drop",
                                        timestampMs = cur.first.timestampMs,
                                        evidence = "${formatHms(cur.first.timestampMs)} | WiFi RSSI dropped (${prevRssi ?: "?"} -> ${curRssi} dBm) near ${lossEvent.first.line}"
                                    )
                                    break
                                }
                            }
                        }
                        if (netChangedOrWeakWifi == null) {
                            val weakSampleNearLoss = sampleEntryPairs.firstOrNull { (entry, s) ->
                                val rssi = s.wifiRssiDbm
                                rssi != null && rssi <= -82 && kotlin.math.abs(entry.timestampMs - lossTs) <= 20_000L
                            }
                            if (weakSampleNearLoss != null) {
                                netChangedOrWeakWifi = ProbableCauseMatch(
                                    title = "Network drop",
                                    timestampMs = weakSampleNearLoss.first.timestampMs,
                                    evidence = "${formatHms(weakSampleNearLoss.first.timestampMs)} | weak WiFi RSSI=${weakSampleNearLoss.second.wifiRssiDbm}dBm near ${lossEvent.first.line}"
                                )
                            }
                        }
                        netChangedOrWeakWifi
                    }
                } else {
                    null
                }
            }
        }
        if (netDropHit != null) matches.add(netDropHit)

        // 1b. Send stalled (sender stuck or server not accepting data): ONLY when stall > 6s
        // (explicit 6s+ stall events, DEEP_RESET, or consecutive "sleeping in pacer" samples spanning > 6s; never standalone PACER_WAIT_CAPPED).
        val sendStalledEvent = events.firstOrNull { (_, ev) ->
            val text = "${ev.event} ${ev.details}".lowercase(Locale.US)
            text.contains("no send progress") ||
                text.contains("sender stuck in pacer") ||
                ev.event == "DEEP_RESET"
        }
        val sleepingRunMatch = run {
            var runStartTs: Long? = null
            var runCount = 0
            var found: ProbableCauseMatch? = null
            for ((entry, s) in sampleEntryPairs) {
                if (s.senderState.contains("sleeping in pacer", ignoreCase = true)) {
                    if (runStartTs == null) {
                        runStartTs = entry.timestampMs
                        runCount = 1
                    } else {
                        runCount++
                    }
                    val spanMs = entry.timestampMs - runStartTs
                    if (runCount >= 2 && spanMs > 6_000L) {
                        found = ProbableCauseMatch(
                            title = "Send stalled (sender stuck or server not accepting data)",
                            timestampMs = runStartTs,
                            evidence = "${formatHms(runStartTs)} | sender sleeping in pacer for ${(spanMs + 500L) / 1000L}s"
                        )
                        break
                    }
                } else {
                    runStartTs = null
                    runCount = 0
                }
            }
            found
        }
        if (sendStalledEvent != null) {
            val (entry, _) = sendStalledEvent
            matches.add(
                ProbableCauseMatch(
                    title = "Send stalled (sender stuck or server not accepting data)",
                    timestampMs = entry.timestampMs,
                    evidence = "${formatHms(entry.timestampMs)} | ${entry.line}"
                )
            )
        } else if (sleepingRunMatch != null) {
            matches.add(sleepingRunMatch)
        }

        // 2. Phone hot: thermal status MODERATE or higher, OR battery temp > 42C
        val hotThermalEvent = events.firstOrNull { (_, ev) ->
            ev.event == "THERMAL_CHANGE" && isHotThermalStatus(ev.details)
        }
        val hotSample = sampleEntryPairs.firstOrNull { (_, s) ->
            isHotThermalStatus(s.thermalStatus) || (s.batteryTempC != null && s.batteryTempC > HOT_BATTERY_TEMP_C)
        }
        if (hotSample != null || hotThermalEvent != null) {
            val peakTempSample = sampleEntryPairs
                .filter { (_, s) -> s.batteryTempC != null && s.batteryTempC > HOT_BATTERY_TEMP_C }
                .maxByOrNull { (_, s) -> s.batteryTempC ?: 0.0 }
            val chosenEntry = peakTempSample?.first ?: hotSample?.first ?: hotThermalEvent!!.first
            matches.add(
                ProbableCauseMatch(
                    title = "Phone hot",
                    timestampMs = chosenEntry.timestampMs,
                    evidence = "${formatHms(chosenEntry.timestampMs)} | ${chosenEntry.line}"
                )
            )
        }

        // 3. Low memory: low free memory, low-memory flag, or trim/exit low memory
        val lowMemSample = sampleEntryPairs.firstOrNull { (_, s) ->
            s.lowMemory || (s.freeMemMb in 0L..LOW_FREE_MEM_THRESHOLD_MB)
        }
        val lowMemEvent = events.firstOrNull { (_, ev) -> ev.event == "LOW_MEMORY" }
        val lowMemCrashLine = crashLogText.lineSequence().firstOrNull { line ->
            line.contains("REASON_LOW_MEMORY", ignoreCase = true) ||
                line.contains("lowMem=true", ignoreCase = true)
        }
        val lowMemBreadcrumb = breadcrumbs.lastOrNull {
            it.contains("Memory pressure", ignoreCase = true) || it.contains("onTrimMemory", ignoreCase = true)
        }
        when {
            lowMemSample != null -> matches.add(
                ProbableCauseMatch(
                    title = "Low memory",
                    timestampMs = lowMemSample.first.timestampMs,
                    evidence = "${formatHms(lowMemSample.first.timestampMs)} | ${lowMemSample.first.line}"
                )
            )
            lowMemEvent != null -> matches.add(
                ProbableCauseMatch(
                    title = "Low memory",
                    timestampMs = lowMemEvent.first.timestampMs,
                    evidence = "${formatHms(lowMemEvent.first.timestampMs)} | ${lowMemEvent.first.line}"
                )
            )
            lowMemCrashLine != null -> matches.add(
                ProbableCauseMatch(
                    title = "Low memory",
                    timestampMs = nowMs,
                    evidence = "CrashLog | ${lowMemCrashLine.trim()}"
                )
            )
            lowMemBreadcrumb != null -> matches.add(
                ProbableCauseMatch(
                    title = "Low memory",
                    timestampMs = nowMs,
                    evidence = "Breadcrumb | $lowMemBreadcrumb"
                )
            )
        }

        // 4. Encoder stall: encoded FPS == 0 while stream is LIVE, or VideoEncoder stall watchdog/restart
        val encoderStallSample = sampleEntryPairs.firstOrNull { (_, s) ->
            s.state == StreamState.LIVE && s.encodedFps == 0
        }
        val encoderStallEvent = events.firstOrNull { (_, ev) ->
            (ev.event == "WATCHDOG_TRIGGER" || ev.event == "ENCODER_RESTART") &&
                ev.details.contains("VideoEncoder stall", ignoreCase = true)
        }
        if (encoderStallSample != null || encoderStallEvent != null) {
            val chosen = encoderStallSample?.first ?: encoderStallEvent!!.first
            matches.add(
                ProbableCauseMatch(
                    title = "Encoder stall",
                    timestampMs = chosen.timestampMs,
                    evidence = "${formatHms(chosen.timestampMs)} | ${chosen.line}"
                )
            )
        }

        // 5. Screen capture stopped: MediaProjection stop callback
        val screenStopEvent = events.firstOrNull { (_, ev) ->
            ev.event == "SCREEN_CAPTURE_STOPPED" ||
                ev.details.contains("MediaProjection stopped", ignoreCase = true)
        }
        val screenStopBreadcrumb = breadcrumbs.lastOrNull {
            it.contains("MediaProjection stopped by system", ignoreCase = true) ||
                it.contains("Screen capture stopped by system", ignoreCase = true)
        }
        if (screenStopEvent != null) {
            matches.add(
                ProbableCauseMatch(
                    title = "Screen capture stopped",
                    timestampMs = screenStopEvent.first.timestampMs,
                    evidence = "${formatHms(screenStopEvent.first.timestampMs)} | ${screenStopEvent.first.line}"
                )
            )
        } else if (screenStopBreadcrumb != null) {
            matches.add(
                ProbableCauseMatch(
                    title = "Screen capture stopped",
                    timestampMs = nowMs,
                    evidence = "Breadcrumb | $screenStopBreadcrumb"
                )
            )
        }

        // 6. Server side: server closed the connection ("Server disconnected" or RTMP reject)
        val serverDisconnectEvent = events.firstOrNull { (_, ev) ->
            val d = ev.details
            d.contains("Server disconnected", ignoreCase = true) ||
                d.contains("NetStream.Publish.", ignoreCase = true) ||
                d.contains("Rejected", ignoreCase = true) ||
                d.contains("Unauthorized", ignoreCase = true)
        }
        if (serverDisconnectEvent != null) {
            val (entry, _) = serverDisconnectEvent
            matches.add(
                ProbableCauseMatch(
                    title = "Server side",
                    timestampMs = entry.timestampMs,
                    evidence = "${formatHms(entry.timestampMs)} | ${entry.line}"
                )
            )
        }

        // 7. Battery saver or background kill: service restart, OS process kill, or active Battery Saver (never Dual Mic unbind)
        val restartEvent = events.firstOrNull { (_, ev) -> ev.event == "SERVICE_RESTART" }
        val exitKillLine = crashLogText.lineSequence().firstOrNull { line ->
            line.contains("REASON_SIGNALED", ignoreCase = true) ||
                line.contains("REASON_ANR", ignoreCase = true) ||
                line.contains("REASON_CRASH_NATIVE", ignoreCase = true) ||
                line.contains("UNCAUGHT EXCEPTION", ignoreCase = true) ||
                line.contains("powerSave=true", ignoreCase = true)
        }
        val bgKillBreadcrumb = breadcrumbs.lastOrNull {
            it.contains("restarted with null intent", ignoreCase = true) ||
                it.contains("process kill", ignoreCase = true)
        }
        val powerSaveSample = sampleEntryPairs.firstOrNull { (_, s) -> s.powerSaveMode }
        when {
            restartEvent != null -> matches.add(
                ProbableCauseMatch(
                    title = "Battery saver or background kill",
                    timestampMs = restartEvent.first.timestampMs,
                    evidence = "${formatHms(restartEvent.first.timestampMs)} | ${restartEvent.first.line}"
                )
            )
            exitKillLine != null -> matches.add(
                ProbableCauseMatch(
                    title = "Battery saver or background kill",
                    timestampMs = nowMs,
                    evidence = "CrashLog | ${exitKillLine.trim()}"
                )
            )
            bgKillBreadcrumb != null -> matches.add(
                ProbableCauseMatch(
                    title = "Battery saver or background kill",
                    timestampMs = nowMs,
                    evidence = "Breadcrumb | $bgKillBreadcrumb"
                )
            )
            powerSaveSample != null -> matches.add(
                ProbableCauseMatch(
                    title = "Battery saver or background kill",
                    timestampMs = powerSaveSample.first.timestampMs,
                    evidence = "${formatHms(powerSaveSample.first.timestampMs)} | Battery Saver active (powerSave=true)"
                )
            )
        }

        return matches
    }

    private fun extractCrashSummaryInfo(
        crashLogText: String,
        breadcrumbs: List<String>
    ): CrashVerdictInfo? {
        if (crashLogText.isBlank()) return null
        val isNative = crashLogText.contains("REASON_CRASH_NATIVE", ignoreCase = true)
        val isAnr = crashLogText.contains("REASON_ANR", ignoreCase = true)
        val isLowMem = crashLogText.contains("REASON_LOW_MEMORY", ignoreCase = true)
        val isSignaled = crashLogText.contains("REASON_SIGNALED", ignoreCase = true)
        val isJvm = crashLogText.contains("UNCAUGHT EXCEPTION", ignoreCase = true)

        val videoActive = crashLogText.contains("VideoPlayerManager", ignoreCase = true) ||
            crashLogText.contains("VideoGlFrameGrabber", ignoreCase = true) ||
            breadcrumbs.any {
                it.contains("VideoPlayerManager", ignoreCase = true) ||
                    it.contains("VideoGlFrameGrabber", ignoreCase = true)
            }
        val browserActive = crashLogText.contains("BrowserLayerManager", ignoreCase = true) ||
            breadcrumbs.any { it.contains("BrowserLayerManager", ignoreCase = true) }

        val timeMatch = Regex("""(\d{2}:\d{2}):\d{2}""").find(crashLogText)
        val hhmm = timeMatch?.groupValues?.get(1)

        val label = when {
            isNative -> buildString {
                append("App crashed (native)")
                if (videoActive) append(" while video layer was active")
                else if (browserActive) append(" while browser layer was active")
                if (hhmm != null) append(" at $hhmm")
            }
            isJvm -> {
                val excName = Regex("""\b([A-Za-z0-9_]+(?:Exception|Error))\b""").find(crashLogText)?.groupValues?.get(1)
                    ?: "exception"
                "App crashed ($excName)${if (hhmm != null) " at $hhmm" else ""}"
            }
            isAnr -> "App stopped responding (ANR)${if (hhmm != null) " at $hhmm" else ""}"
            isLowMem -> "App killed by low memory${if (hhmm != null) " at $hhmm" else ""}"
            isSignaled -> "App killed in background${if (hhmm != null) " at $hhmm" else ""}"
            else -> "App recorded a previous crash${if (hhmm != null) " at $hhmm" else ""}"
        }
        return CrashVerdictInfo(verdict = label, hhmm = hhmm)
    }

    private data class CrashVerdictInfo(
        val verdict: String,
        val hhmm: String?
    )

    private data class TimelineRawItem(
        val timestampMs: Long,
        val eventType: String,
        val summaryTitle: String,
        val detailLabel: String
    )

    private fun buildTimelineLines(
        entries: List<StreamDiagnosticLogger.Entry>,
        crashLogText: String
    ): List<String> {
        val rawItems = mutableListOf<TimelineRawItem>()
        var lastSampleNet: String? = null
        var hasEmittedStreamStop = false

        for (entry in entries) {
            when (val kind = entry.kind) {
                is StreamDiagnosticLogger.EntryKind.Sample -> {
                    val curNet = kind.networkType
                    if (lastSampleNet != null && !lastSampleNet.equals(curNet, ignoreCase = true)) {
                        // Only emit inferred sample network transition if no explicit NETWORK_CHANGE event is nearby
                        val hasNearbyExplicit = entries.any { other ->
                            (other.kind as? StreamDiagnosticLogger.EntryKind.Event)?.event == "NETWORK_CHANGE" &&
                                kotlin.math.abs(other.timestampMs - entry.timestampMs) <= 6_000L
                        }
                        if (!hasNearbyExplicit) {
                            rawItems.add(
                                TimelineRawItem(
                                    timestampMs = entry.timestampMs,
                                    eventType = "NETWORK_CHANGE",
                                    summaryTitle = "Network changed",
                                    detailLabel = "Network changed ($lastSampleNet -> $curNet)"
                                )
                            )
                        }
                    }
                    lastSampleNet = curNet
                }
                is StreamDiagnosticLogger.EntryKind.Event -> {
                    val d = kind.details
                    if (kind.event == "STREAM_STOP") {
                        if (hasEmittedStreamStop) continue
                        hasEmittedStreamStop = true
                    }
                    val (summaryTitle, detailLabel) = when (kind.event) {
                        "STREAM_START" -> "Stream started" to "Stream started${if (d.isNotEmpty()) " ($d)" else ""}"
                        "SESSION_PUBLISHED" -> "Stream live (published)" to "Stream live (published)"
                        "CONNECT_FAIL" -> "Connect failed" to "Connect failed (${parseDetailValue(d, "reason") ?: d})"
                        "CONNECTION_LOST" -> "Connection lost" to "Connection lost (${parseDetailValue(d, "reason") ?: d})"
                        "RECONNECT_START" -> {
                            val attempt = parseDetailInt(d, "attempt") ?: 1
                            val reason = parseDetailValue(d, "reason")
                            val label = if (reason.isNullOrBlank()) "Reconnect attempt $attempt" else "Reconnect attempt $attempt ($reason)"
                            "Reconnect attempt" to label
                        }
                        "RECONNECT_FAIL" -> {
                            val attempt = parseDetailInt(d, "attempt") ?: 1
                            val err = parseDetailValue(d, "error") ?: d
                            "Reconnect failed" to "Reconnect attempt $attempt failed ($err)"
                        }
                        "CONNECTED" -> {
                            val attempt = parseDetailInt(d, "attempt")
                            val downtimeMs = parseDetailLong(d, "downtimeMs")
                            val extra = buildList {
                                if (attempt != null) add("attempt $attempt")
                                if (downtimeMs != null) add("downtime ${formatDurationShort((downtimeMs + 500L) / 1000L)}")
                            }.joinToString(", ")
                            "Connected" to if (extra.isNotEmpty()) "Connected ($extra)" else "Connected"
                        }
                        "PAUSE" -> "Stream paused" to "Stream paused"
                        "RESUME" -> "Stream resumed" to "Stream resumed"
                        "SCENE_CHANGE" -> "Scene changed" to "Scene changed${if (d.isNotEmpty()) " ($d)" else ""}"
                        "MIC_SILENCED" -> "Mic silenced" to "Mic silenced${if (d.isNotEmpty()) " ($d)" else ""}"
                        "MIC_RECOVERED" -> "Mic recovered" to "Mic recovered${if (d.isNotEmpty()) " ($d)" else ""}"
                        "MIC_RECREATED" -> "Mic recreated" to "Mic recreated${if (d.isNotEmpty()) " ($d)" else ""}"
                        "ENCODER_RESTART" -> "Encoder restarted" to "Encoder restarted${if (d.isNotEmpty()) " ($d)" else ""}"
                        "PIPELINE_RESTART" -> "Pipeline restarted" to "Pipeline restarted${if (d.isNotEmpty()) " ($d)" else ""}"
                        "THERMAL_CHANGE" -> "Thermal changed" to "Thermal changed${if (d.isNotEmpty()) " ($d)" else ""}"
                        "NETWORK_CHANGE" -> "Network changed" to "Network changed${if (d.isNotEmpty()) " ($d)" else ""}"
                        "NETWORK_BITRATE_POLICY" -> "Network bitrate policy" to "Network bitrate policy${if (d.isNotEmpty()) " ($d)" else ""}"
                        "VIDEO_RECOVER" -> "Video recovered" to "Video recovered${if (d.isNotEmpty()) " ($d)" else ""}"
                        "APP_BACKGROUND" -> "App went to background" to "App went to background"
                        "APP_FOREGROUND" -> "App came to foreground" to "App came to foreground"
                        "SCREEN_CAPTURE_STOPPED" -> "Screen capture stopped by system" to "Screen capture stopped by system"
                        "LOW_MEMORY" -> "Low memory pressure" to "Low memory pressure${if (d.isNotEmpty()) " ($d)" else ""}"
                        "WATCHDOG_TRIGGER" -> "Watchdog triggered" to "Watchdog triggered ($d)"
                        "SERVICE_RESTART" -> "Service restarted after process kill" to "Service restarted after process kill"
                        "DUAL_MIC_WARN" -> "Dual Mic warning" to "Dual Mic warning ($d)"
                        "DUAL_MIC_SERVICE_CONNECTED" -> "Dual Mic service connected" to d.ifBlank { "Dual Mic service connected" }
                        "DUAL_MIC_SERVICE_DISCONNECTED" -> "Dual Mic service disconnected" to d.ifBlank { "Dual Mic service disconnected" }
                        "DUAL_MIC_SERVICE_UNBOUND" -> "Dual Mic service unbound" to d.ifBlank { "Dual Mic service unbound" }
                        "DUAL_MIC_RECORDING_CONFIG" -> "Dual Mic recording state" to "Dual Mic recording state ($d)"
                        "PACER_WAIT_CAPPED" -> "Pacer wait capped" to "Pacer wait capped ($d)"
                        "DEEP_RESET" -> "Deep reset" to "Deep reset ($d)"
                        "STREAM_STOP" -> "Stream stopped" to "Stream stopped${if (d.isNotEmpty()) " ($d)" else ""}"
                        else -> kind.event to "${kind.event}${if (d.isNotEmpty()) " ($d)" else ""}"
                    }
                    rawItems.add(
                        TimelineRawItem(
                            timestampMs = entry.timestampMs,
                            eventType = kind.event,
                            summaryTitle = summaryTitle,
                            detailLabel = detailLabel
                        )
                    )
                }
                null -> {
                    rawItems.add(
                        TimelineRawItem(
                            timestampMs = entry.timestampMs,
                            eventType = "RAW",
                            summaryTitle = entry.line,
                            detailLabel = entry.line
                        )
                    )
                }
            }
        }

        if (crashLogText.isNotBlank()) {
            val lines = crashLogText.lineSequence()
                .map { it.trim() }
                .filter {
                    it.startsWith("UNCAUGHT EXCEPTION") ||
                        it.startsWith("SYSTEM PROCESS EXIT")
                }
                .toList()
            for (crashHeader in lines) {
                val tsMatch = Regex("""(\d{2}:\d{2}:\d{2})""").find(crashHeader)?.groupValues?.get(1) ?: "--:--:--"
                rawItems.add(
                    TimelineRawItem(
                        timestampMs = Long.MAX_VALUE - 1L,
                        eventType = "CRASH",
                        summaryTitle = "Crash recorded",
                        detailLabel = "$tsMatch Crash recorded: $crashHeader"
                    )
                )
            }
        }

        val sorted = rawItems.sortedBy { it.timestampMs }
        // Collapse consecutive same-type events and cap each event type to at most MAX_TIMELINE_LINES_PER_TYPE
        val result = mutableListOf<String>()
        val perTypeCount = mutableMapOf<String, Int>()
        var idx = 0
        while (idx < sorted.size) {
            val first = sorted[idx]
            var endIdx = idx
            if (first.eventType != "RAW" && first.eventType != "CRASH") {
                while (endIdx + 1 < sorted.size && sorted[endIdx + 1].eventType == first.eventType) {
                    endIdx++
                }
            }
            val runSize = endIdx - idx + 1
            val currentTypeCount = perTypeCount[first.eventType] ?: 0
            if (currentTypeCount < MAX_TIMELINE_LINES_PER_TYPE) {
                val line = when {
                    first.eventType == "CRASH" || first.eventType == "RAW" -> first.detailLabel
                    runSize == 1 -> "${formatHms(first.timestampMs)} ${first.detailLabel}"
                    else -> {
                        val last = sorted[endIdx]
                        val firstTime = formatHms(first.timestampMs)
                        val lastTime = formatHms(last.timestampMs)
                        if (firstTime == lastTime) {
                            "$firstTime ${first.summaryTitle} x$runSize ($firstTime)"
                        } else {
                            "$firstTime ${first.summaryTitle} x$runSize ($firstTime to $lastTime)"
                        }
                    }
                }
                if (result.lastOrNull() != line) {
                    result.add(line)
                    perTypeCount[first.eventType] = currentTypeCount + 1
                }
            }
            idx = endIdx + 1
        }
        return result
    }

    internal fun buildReport(
        context: Context,
        nowMs: Long = StreamDiagnosticLogger.wallTimeProvider()
    ): GeneratedReport {
        val entries = StreamDiagnosticLogger.getStructuredEntriesSnapshot(nowMs)
        val crashLogRaw = CrashReportManager.readCrashLog(context)
        val crashFiles = CrashReportManager.getCrashReportFiles(context)
        val breadcrumbs = CrashReportManager.getBreadcrumbsSnapshot()

        val events = entries.mapNotNull { e ->
            val ev = e.kind as? StreamDiagnosticLogger.EntryKind.Event ?: return@mapNotNull null
            e to ev
        }
        val samples = entries.mapNotNull { e ->
            val s = e.kind as? StreamDiagnosticLogger.EntryKind.Sample ?: return@mapNotNull null
            e.timestampMs to s
        }

        val probableCauses = diagnoseProbableCauses(entries, crashLogRaw, breadcrumbs, nowMs)

        // Compute aggregate stream stats
        val engine = RtmpStreamEngine.getExistingInstanceOrNull()
        val stopEvent = events.lastOrNull { it.second.event == "STREAM_STOP" }
        val startEvent = events.firstOrNull { it.second.event == "STREAM_START" || it.second.event == "SESSION_PUBLISHED" }

        val stopDurationSec = stopEvent?.second?.details?.let { parseDetailLong(it, "durationSec") } ?: 0L
        val engineDurationSec = engine?.rtmpClient?.durationSeconds?.value ?: 0L
        val logSpanSec = if (entries.isNotEmpty()) {
            val spanStart = startEvent?.first?.timestampMs ?: entries.first().timestampMs
            ((entries.last().timestampMs - spanStart) / 1000L).coerceAtLeast(0L)
        } else 0L
        val durationSec = maxOf(stopDurationSec, engineDurationSec, logSpanSec)

        val connectedEvents = events.filter { it.second.event == "CONNECTED" }
        val reconnectAttemptEvents = events.filter { it.second.event == "RECONNECT_START" }
        val reconnectCount = stopEvent?.second?.details?.let { parseDetailInt(it, "reconnects") }
            ?: maxOf(
                connectedEvents.size,
                reconnectAttemptEvents.size,
                engine?.rtmpClient?.diagnostics?.value?.reconnectCount ?: 0
            )

        val totalDowntimeMsFromConnected = connectedEvents.sumOf {
            parseDetailLong(it.second.details, "downtimeMs") ?: 0L
        }
        val totalDowntimeMs = stopEvent?.second?.details?.let { parseDetailLong(it, "downtimeMs") }
            ?: maxOf(
                totalDowntimeMsFromConnected,
                engine?.rtmpClient?.diagnostics?.value?.totalDowntimeMs ?: 0L
            )

        val droppedFrames = stopEvent?.second?.details?.let { parseDetailInt(it, "drops") }
            ?: maxOf(
                samples.maxOfOrNull { it.second.droppedFrames } ?: 0,
                engine?.rtmpClient?.droppedFrames?.value ?: 0
            )

        val dropsQueueSpan = stopEvent?.second?.details?.let { parseDetailInt(it, "dropsSpan") }
            ?: samples.lastOrNull()?.second?.dropsQueueSpan
            ?: engine?.rtmpClient?.getVideoDropBreakdown()?.queueSpan
            ?: 0
        val dropsQueueCapacity = stopEvent?.second?.details?.let { parseDetailInt(it, "dropsCap") }
            ?: samples.lastOrNull()?.second?.dropsQueueCapacity
            ?: engine?.rtmpClient?.getVideoDropBreakdown()?.queueCapacity
            ?: 0
        val dropsWaitingKeyframe = stopEvent?.second?.details?.let { parseDetailInt(it, "dropsWaitKf") }
            ?: samples.lastOrNull()?.second?.dropsWaitingKeyframe
            ?: engine?.rtmpClient?.getVideoDropBreakdown()?.waitingKeyframe
            ?: 0

        val avgBitrateKbps = if (samples.isNotEmpty()) {
            samples.map { it.second.bitrateKbps }.average().toInt()
        } else 0
        val avgFps = if (samples.isNotEmpty()) {
            samples.map { it.second.encodedFps }.average().toInt()
        } else 0

        // Find biggest outage/issue for Verdict & Summary
        val largestOutage = connectedEvents
            .mapNotNull { (e, ev) ->
                val dtMs = parseDetailLong(ev.details, "downtimeMs") ?: return@mapNotNull null
                Triple(e.timestampMs, dtMs, true)
            }
            .maxByOrNull { it.second }

        val firstDisconnect = events.firstOrNull { (_, ev) ->
            ev.event == "CONNECTION_LOST" || ev.event == "CONNECT_FAIL"
        }

        // Detect WiFi -> Mobile switch coupled with connect/socket timeout around outage
        val wifiToMobileEventTs: Long? = run {
            val explicit = events.firstOrNull { (_, ev) ->
                val d = ev.details.lowercase(Locale.US)
                (ev.event == "NETWORK_BITRATE_POLICY" || ev.event == "NETWORK_CHANGE") &&
                    (d.contains("wifi->mobile") || d.contains("wifi -> mobile"))
            }?.first?.timestampMs
            if (explicit != null) explicit
            else {
                var sampleSwitchTs: Long? = null
                for (i in 1 until samples.size) {
                    if (samples[i - 1].second.networkType.equals("WiFi", ignoreCase = true) &&
                        samples[i].second.networkType.equals("Mobile", ignoreCase = true)
                    ) {
                        sampleSwitchTs = samples[i].first
                        break
                    }
                }
                sampleSwitchTs
            }
        }
        val firstTimeoutEvent = events.firstOrNull { (_, ev) ->
            val d = "${ev.event} ${ev.details}".lowercase(Locale.US)
            (ev.event == "CONNECTION_LOST" || ev.event == "CONNECT_FAIL" || ev.event == "RECONNECT_FAIL") &&
                (d.contains("timed out") || d.contains("timeout") || d.contains("etimedout") || d.contains("no internet"))
        }
        val hasWifiToMobileOutageWithTimeout = wifiToMobileEventTs != null && firstTimeoutEvent != null

        val crashVerdict = extractCrashSummaryInfo(crashLogRaw, breadcrumbs)

        // Choose one-line Verdict
        val verdict: String = when {
            crashVerdict != null && (stopEvent == null || crashVerdict.verdict.contains("native", ignoreCase = true)) -> {
                crashVerdict.verdict
            }
            hasWifiToMobileOutageWithTimeout -> {
                val timeoutTs = firstTimeoutEvent!!.first.timestampMs
                val switchTs = wifiToMobileEventTs!!
                val connectedAfterTs = connectedEvents.firstOrNull { it.first.timestampMs >= timeoutTs }?.first?.timestampMs
                val outageMs = when {
                    largestOutage != null && largestOutage.second > 0L -> largestOutage.second
                    totalDowntimeMs > 0L -> totalDowntimeMs
                    connectedAfterTs != null -> (connectedAfterTs - timeoutTs).coerceAtLeast(1_000L)
                    switchTs > timeoutTs -> (switchTs - timeoutTs).coerceAtLeast(1_000L)
                    else -> 1_000L
                }
                val sec = ((outageMs + 500L) / 1000L).coerceAtLeast(1L)
                "Network lost for ${sec}s (WiFi no internet), switched to Mobile"
            }
            reconnectCount >= 3 || totalDowntimeMs > 20_000L -> {
                "Unstable stream: $reconnectCount reconnects, ${formatDurationShort((totalDowntimeMs + 500L) / 1000L)} downtime"
            }
            largestOutage != null && largestOutage.second > 0L -> {
                val outageEndTs = largestOutage.first
                val outageStartTs = outageEndTs - largestOutage.second
                val matchingLoss = events.lastOrNull { (e, ev) ->
                    ev.event == "CONNECTION_LOST" && e.timestampMs <= outageEndTs
                }
                val reason = matchingLoss?.second?.details?.let { parseDetailValue(it, "reason") }
                    ?.ifBlank { "no data sent" }
                    ?: "no data sent"
                val netAtOutage = nearestSampleAround(samples, matchingLoss?.first?.timestampMs ?: outageStartTs)
                    ?.second?.networkType
                val sec = ((largestOutage.second + 500L) / 1000L).coerceAtLeast(1L)
                val timeHm = formatHm(matchingLoss?.first?.timestampMs ?: outageStartTs)
                buildString {
                    append("Stream stalled for ${formatDurationShort(sec)} at $timeHm (")
                    append(reason.lowercase(Locale.US))
                    if (!netAtOutage.isNullOrBlank()) {
                        append(", network was $netAtOutage")
                    }
                    append(", reconnect succeeded)")
                }
            }
            firstDisconnect != null -> {
                val (e, ev) = firstDisconnect
                val reason = parseDetailValue(ev.details, "reason") ?: ev.details
                val netAtLoss = nearestSampleAround(samples, e.timestampMs)?.second?.networkType
                val outcome = if (connectedEvents.isNotEmpty()) "reconnect succeeded" else "reconnect failed"
                buildString {
                    append("Stream disconnected at ${formatHm(e.timestampMs)} (")
                    append(reason)
                    if (!netAtLoss.isNullOrBlank()) {
                        append(", network was $netAtLoss")
                    }
                    append(", $outcome)")
                }
            }
            probableCauses.isNotEmpty() -> {
                val primary = probableCauses.first()
                "${primary.title} detected at ${formatHm(primary.timestampMs)}"
            }
            stopEvent != null -> "Stream ended normally"
            entries.isNotEmpty() && engine?.isSessionLive() == true -> "Stream is active (no issues detected)"
            entries.isNotEmpty() -> "Stream ended normally"
            else -> "No stream session or crash recorded"
        }

        val biggestIssueTime = when {
            firstDisconnect != null -> formatHms(firstDisconnect.first.timestampMs)
            probableCauses.isNotEmpty() -> formatHms(probableCauses.first().timestampMs)
            crashVerdict?.hhmm != null -> crashVerdict.hhmm
            else -> "None"
        }

        val primaryProbableReason = if (probableCauses.isNotEmpty()) {
            probableCauses.joinToString("; ") { it.title }
        } else {
            "Unknown (no failure indicators detected)"
        }

        val timelineLines = buildTimelineLines(entries, crashLogRaw)
        var prevLiveBytesSent: Long? = null
        val sampleLines = samples.map { (ts, s) ->
            val battStr = s.batteryTempC?.let { String.format(Locale.US, "%.1fC", it) } ?: "n/a"
            val stalledDuringLive = s.state == StreamState.LIVE && prevLiveBytesSent != null && s.bytesSent <= prevLiveBytesSent!!
            if (s.state == StreamState.LIVE) {
                prevLiveBytesSent = s.bytesSent
            }
            buildString {
                append(formatHms(ts))
                append(" | state=").append(s.state.name)
                append(" | bitrate=").append(s.bitrateKbps).append("kbps")
                append(" | abr=").append(s.abrBitrateKbps).append("kbps")
                append(" | fps=").append(s.encodedFps)
                append(" | dropped=").append(s.droppedFrames)
                append(" | queue=").append(s.queueSize)
                append(" | vbytes/abytes=").append(s.socketVideoBytes).append("/").append(s.socketAudioBytes)
                append(" | sender=").append(s.senderState)
                append(" | freeMem=").append(s.freeMemMb).append("MB")
                append(" | thermal=").append(s.thermalStatus)
                append(" | batt=").append(battStr)
                append(" | net=").append(s.networkType)
                if (s.wifiRssiDbm != null) {
                    append(" | rssi=").append(s.wifiRssiDbm).append("dBm")
                }
                if (s.lowMemory) {
                    append(" | lowMem=true")
                }
                if (s.powerSaveMode) {
                    append(" | powerSave=true")
                }
                if (stalledDuringLive) {
                    append(" <<")
                }
            }
        }

        val latestSample = samples.lastOrNull()?.second
        val latestSenderState = latestSample?.senderState ?: engine?.rtmpClient?.getSenderActivityState() ?: "idle"
        val latestAbrKbps = latestSample?.abrBitrateKbps ?: engine?.rtmpClient?.getCurrentBitrateSettingKbps() ?: 0
        val latestKeyframeKb = latestSample?.lastKeyframeKb ?: ((engine?.rtmpClient?.getLastKeyframeSizeBytes() ?: 0L) / 1024L).toInt()
        val latestEnqueuedBytes = latestSample?.enqueuedBytes ?: engine?.rtmpClient?.getTotalEnqueuedBytes() ?: 0L
        val latestSocketBytes = latestSample?.bytesSent ?: engine?.rtmpClient?.getActualSocketBytesSent() ?: 0L
        val latestPacerTokensKb = latestSample?.pacerTokensKb ?: ((engine?.rtmpClient?.getAvailablePacerTokensBytes() ?: 0.0) / 1024.0).toLong()

        val windowStart = entries.firstOrNull()?.timestampMs
        val windowEnd = entries.lastOrNull()?.timestampMs
        val windowText = if (windowStart != null && windowEnd != null) {
            "${formatHms(windowStart)} to ${formatHms(windowEnd)} (${sampleLines.size} samples, ${timelineLines.size} timeline events)"
        } else {
            "none (0 samples, 0 timeline events)"
        }

        val streamStartEvent = events.firstOrNull { it.second.event == "STREAM_START" }
        val modeRaw = streamStartEvent?.second?.details?.let { parseDetailValue(it, "mode") }
        val resolvedMode = when {
            !modeRaw.isNullOrBlank() -> CanvasMode.fromString(modeRaw)
            engine != null -> engine.activeCanvasMode.value
            else -> CanvasMode.LANDSCAPE
        }
        val dimsFromStart = streamStartEvent?.second?.details?.let { parseDetailValue(it, "dims") }
        val engineDims = engine?.canvasDimensions?.value
        val dimsLabel = when {
            !dimsFromStart.isNullOrBlank() -> dimsFromStart
            engineDims != null && engineDims.first > 0 && engineDims.second > 0 -> "${engineDims.first}x${engineDims.second}"
            else -> null
        }
        val modeSummaryText = buildString {
            append(resolvedMode.remoteLabel)
            if (dimsLabel != null) {
                append(" ").append(dimsLabel)
            }
        }

        val coreSectionsText = sanitizeAll(
            buildString {
                appendLine("=== KU LIVE SESSION REPORT ===")
                appendLine()
                appendLine("A) SUMMARY")
                appendLine("Verdict: $verdict")
                appendLine("Mode: $modeSummaryText")
                appendLine("Generated: ${formatFullTime(nowMs)} | App: ${getAppVersion(context)} | Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                appendLine("Stream duration: ${formatDurationShort(durationSec)}")
                appendLine("Reconnects: $reconnectCount | Total downtime: ${formatDurationShort((totalDowntimeMs + 500L) / 1000L)}")
                appendLine("Dropped frames: $droppedFrames | Avg bitrate: ${avgBitrateKbps}kbps | Avg FPS: $avgFps")
                appendLine("Drops by reason: queue span=$dropsQueueSpan, queue capacity=$dropsQueueCapacity, waiting-for-keyframe=$dropsWaitingKeyframe")
                appendLine("Pipeline: sender=$latestSenderState | abrSetting=${latestAbrKbps}kbps | lastKeyframe=${latestKeyframeKb}KB | enqueued=${latestEnqueuedBytes}B vs socket=${latestSocketBytes}B | pacerTokens=${latestPacerTokensKb}KB")
                appendLine("Biggest issue time: $biggestIssueTime")
                appendLine("Probable reason: $primaryProbableReason")
                appendLine("Log window: $windowText")
                appendLine()

                appendLine("B) PROBABLE CAUSE")
                if (probableCauses.isEmpty()) {
                    appendLine("- Unknown: No network drop, overheating, low memory, encoder stall, screen capture stop, server disconnect, or background kill matched in logs.")
                } else {
                    for (cause in probableCauses) {
                        appendLine("- ${cause.title} (${formatHms(cause.timestampMs)}): Evidence -> ${cause.evidence}")
                    }
                }
                appendLine()

                appendLine("C) TIMELINE")
                if (timelineLines.isEmpty()) {
                    appendLine("(no major events recorded)")
                } else {
                    for (line in timelineLines) {
                        appendLine(line)
                    }
                }
                appendLine()

                appendLine("D) HEALTH SAMPLES (5s interval, last 45m)")
                if (sampleLines.isEmpty()) {
                    appendLine("(no health samples recorded)")
                } else {
                    for (line in sampleLines) {
                        appendLine(line)
                    }
                }
            }.trimEnd()
        )

        val crashSectionBody = sanitizeAll(
            buildString {
                if (crashLogRaw.isBlank() && crashFiles.isEmpty()) {
                    appendLine("(none)")
                } else {
                    if (crashFiles.isNotEmpty()) {
                        appendLine("Crash files (${crashFiles.size}): ${crashFiles.joinToString(", ") { it.name }}")
                    }
                    if (crashLogRaw.isNotBlank()) {
                        appendLine(crashLogRaw)
                    }
                }
            }.trimEnd()
        )

        val breadcrumbsBody = sanitizeAll(
            buildString {
                if (breadcrumbs.isEmpty()) {
                    appendLine("(none)")
                } else {
                    for (crumb in breadcrumbs) {
                        appendLine(crumb)
                    }
                }
            }.trimEnd()
        )

        val audioSummary = AudioGlitchLogger.getReportSummary(maxRecent = 20)
        val audioSnap = AudioGlitchLogger.getContextSnapshot()
        val audioEventsBody = sanitizeAll(
            buildString {
                val gateLabel = if (audioSnap.gateOpen) "OPEN" else "CLOSED"
                appendLine(
                    "Audio pipeline: source=${audioSnap.micSource} | " +
                        "ringUnderruns=mic:${audioSnap.micUnderruns}/internal:${audioSnap.internalUnderruns} | " +
                        "ringOverruns=mic:${audioSnap.micOverruns}/internal:${audioSnap.internalOverruns} | " +
                        "droppedBlocks=${audioSnap.droppedBlocks} | " +
                        "agcGain=${String.format(Locale.US, "%+.1f", audioSnap.agcGainDb)}dB | " +
                        "gate=$gateLabel | bleedDelayMs=${audioSnap.estimatedBleedDelayMs}"
                )
                appendLine("Audio events total: ${audioSummary.totalEvents}")
                if (audioSummary.countsByType.isEmpty()) {
                    appendLine("Counts by event type: (none)")
                } else {
                    val countsStr = audioSummary.countsByType.entries
                        .joinToString(", ") { "${it.key}=${it.value}" }
                    appendLine("Counts by event type: $countsStr")
                }
                appendLine("Recent events (last 20):")
                if (audioSummary.recentEvents.isEmpty()) {
                    appendLine("(none)")
                } else {
                    for (line in audioSummary.recentEvents) {
                        appendLine(line)
                    }
                }
            }.trimEnd()
        )

        val reconnectFailureSnap = StreamDiagnosticLogger.readReconnectFailureSnapshot(context)
        val reconnectFailureBody = sanitizeAll(
            buildString {
                if (reconnectFailureSnap.isBlank()) {
                    appendLine("(none)")
                } else {
                    appendLine(reconnectFailureSnap)
                }
            }.trimEnd()
        )

        val fullReport = assembleBoundedReport(
            coreSectionsText = coreSectionsText,
            crashSectionBody = crashSectionBody,
            breadcrumbsBody = breadcrumbsBody,
            audioEventsBody = audioEventsBody,
            reconnectFailureBody = reconnectFailureBody,
            maxBytes = MAX_REPORT_BYTES
        )

        return GeneratedReport(
            fileName = formatReportFileName(nowMs),
            summaryVerdict = sanitizeAll(verdict),
            probableCauses = probableCauses,
            fullText = fullReport
        )
    }

    private fun assembleBoundedReport(
        coreSectionsText: String,
        crashSectionBody: String,
        breadcrumbsBody: String,
        audioEventsBody: String,
        reconnectFailureBody: String,
        maxBytes: Int
    ): String {
        val eHeader = "\n\nE) LAST CRASH REPORT\n"
        val fHeader = "\n\nF) RECENT BREADCRUMBS\n"
        val gHeader = "\n\nG) AUDIO EVENTS\n"
        val hHeader = "\n\nH) LAST DISCONNECT / RECONNECT FAILURE SNAPSHOT\n"
        val fullUnbounded = buildString {
            append(coreSectionsText)
            append(eHeader)
            append(crashSectionBody)
            append(fHeader)
            append(breadcrumbsBody)
            append(gHeader)
            append(audioEventsBody)
            append(hHeader)
            append(reconnectFailureBody)
        }
        if (fullUnbounded.toByteArray(Charsets.UTF_8).size <= maxBytes) {
            return fullUnbounded
        }

        // Preserve A..D and G and H; trim F tail first, then E tail.
        val truncSuffix = "\n...(truncated to fit 300KB limit)"

        val coreBytes = coreSectionsText.toByteArray(Charsets.UTF_8).size
        val gHeaderBytes = gHeader.toByteArray(Charsets.UTF_8).size
        val hHeaderBytes = hHeader.toByteArray(Charsets.UTF_8).size
        val hBytes = reconnectFailureBody.toByteArray(Charsets.UTF_8).size + hHeaderBytes
        val efHeadersBytes = (eHeader + fHeader).toByteArray(Charsets.UTF_8).size
        val maxAudioBudget = (maxBytes - coreBytes - gHeaderBytes - hBytes - efHeadersBytes - 128).coerceAtLeast(0)
        val finalG = truncateUtf8TailWithMarker(audioEventsBody, maxAudioBudget, truncSuffix)
        val gBytes = finalG.toByteArray(Charsets.UTF_8).size + gHeaderBytes

        val budgetForEF = (maxBytes - coreBytes - efHeadersBytes - gBytes - hBytes).coerceAtLeast(0)

        val crashBytes = crashSectionBody.toByteArray(Charsets.UTF_8).size
        val (finalE, finalF) = if (crashBytes + 64 <= budgetForEF) {
            val budgetForF = (budgetForEF - crashBytes).coerceAtLeast(0)
            crashSectionBody to truncateUtf8TailWithMarker(breadcrumbsBody, budgetForF, truncSuffix)
        } else {
            val trimmedF = "(truncated to fit 300KB limit)"
            val reservedForF = trimmedF.toByteArray(Charsets.UTF_8).size
            val budgetForE = (budgetForEF - reservedForF).coerceAtLeast(0)
            truncateUtf8TailWithMarker(crashSectionBody, budgetForE, truncSuffix) to trimmedF
        }

        return buildString {
            append(coreSectionsText)
            append(eHeader)
            append(finalE)
            append(fHeader)
            append(finalF)
            append(gHeader)
            append(finalG)
            append(hHeader)
            append(reconnectFailureBody)
        }
    }

    private fun truncateUtf8TailWithMarker(text: String, maxBytes: Int, marker: String): String {
        if (maxBytes <= 0) return ""
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
        val markerBytes = marker.toByteArray(Charsets.UTF_8).size
        val contentBudget = (maxBytes - markerBytes).coerceAtLeast(0)
        if (contentBudget == 0) {
            return truncateUtf8Exact(marker.trimStart(), maxBytes)
        }
        return truncateUtf8Exact(text, contentBudget) + marker
    }

    private fun truncateUtf8Exact(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return text
        var end = maxBytes
        // Avoid splitting multi-byte UTF-8 continuation bytes (10xxxxxx)
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) {
            end--
        }
        return String(bytes, 0, end, Charsets.UTF_8)
    }

    fun generateReportText(
        context: Context,
        nowMs: Long = StreamDiagnosticLogger.wallTimeProvider()
    ): String {
        return buildReport(context, nowMs).fullText
    }

    fun writeReportFile(
        context: Context,
        nowMs: Long = StreamDiagnosticLogger.wallTimeProvider()
    ): File {
        val appCtx = context.applicationContext
        val exportDir = File(appCtx.cacheDir, CrashReportManager.CRASH_EXPORTS_DIR_NAME)
        if (!exportDir.exists()) exportDir.mkdirs()

        // Keep cache tidy by removing older generated KU_LIVE_Report_*.txt files
        exportDir.listFiles()?.forEach { child ->
            if (child.isFile && child.name.startsWith(REPORT_FILE_PREFIX) && child.name.endsWith(".txt")) {
                runCatching { child.delete() }
            }
        }

        val generated = buildReport(appCtx, nowMs)
        val reportFile = File(exportDir, generated.fileName)
        reportFile.writeText(generated.fullText, Charsets.UTF_8)
        return reportFile
    }

    fun buildShareReportIntent(
        context: Context,
        nowMs: Long = StreamDiagnosticLogger.wallTimeProvider()
    ): Intent {
        val appCtx = context.applicationContext
        val reportFile = writeReportFile(appCtx, nowMs)
        val uri = CrashReportManager.getFileUri(appCtx, reportFile)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "KU LIVE Session Report: ${reportFile.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri(reportFile.name, uri)
        }
        return Intent.createChooser(sendIntent, "Share Session Report").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun hasAnyReportData(context: Context): Boolean {
        return CrashReportManager.getCrashReportFiles(context).isNotEmpty() ||
            CrashReportManager.readCrashLog(context).isNotBlank() ||
            CrashReportManager.getBreadcrumbsSnapshot().isNotEmpty() ||
            StreamDiagnosticLogger.getEntriesSnapshot().isNotEmpty() ||
            AudioGlitchLogger.hasEntries()
    }

    fun clearAllReports(context: Context) {
        CrashReportManager.clearCrashLog(context)
        CrashReportManager.clearBreadcrumbs()
        StreamDiagnosticLogger.clear()
        AudioGlitchLogger.clear()
    }
}
