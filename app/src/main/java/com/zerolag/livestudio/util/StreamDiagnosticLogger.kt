package com.zerolag.livestudio.util

import android.content.Context
import com.zerolag.livestudio.data.models.StreamState
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 45-minute in-memory ring-buffer diagnostic logger for live stream health,
 * RTMP throughput, reconnects, watchdogs, thermal state, and pause/resume events.
 * Strictly redacts stream keys and RTMP/HTTP URLs before storing or exporting.
 */
object StreamDiagnosticLogger {

    const val RETENTION_WINDOW_MS = 45L * 60L * 1000L
    const val MAX_ENTRIES = 1500
    const val SAMPLE_INTERVAL_MS = 5_000L

    internal sealed class EntryKind {
        data class Event(
            val event: String,
            val details: String
        ) : EntryKind()

        data class Sample(
            val state: StreamState,
            val bytesSent: Long,
            val bitrateKbps: Int,
            val queueSize: Int,
            val queueSpanMs: Long,
            val encodedFps: Int,
            val droppedFrames: Int,
            val waitingForNextKeyframe: Boolean,
            val reconnectAttempt: Int,
            val networkType: String,
            val thermalStatus: String,
            val batteryTempC: Double?,
            val freeMemMb: Long,
            val lowMemory: Boolean = false,
            val senderState: String = "idle",
            val abrBitrateKbps: Int = bitrateKbps,
            val lastKeyframeKb: Int = 0,
            val enqueuedBytes: Long = bytesSent,
            val pacerTokensKb: Long = 0L,
            val powerSaveMode: Boolean = false,
            val wifiRssiDbm: Int? = null,
            val socketVideoBytes: Long = 0L,
            val socketAudioBytes: Long = 0L,
            val dropsQueueSpan: Int = 0,
            val dropsQueueCapacity: Int = 0,
            val dropsWaitingKeyframe: Int = 0
        ) : EntryKind()
    }

    internal data class Entry(
        val timestampMs: Long,
        val line: String,
        val kind: EntryKind? = null
    )

    private val lock = Any()
    private val entries = ArrayDeque<Entry>(MAX_ENTRIES)

    @Volatile
    internal var wallTimeProvider: () -> Long = { System.currentTimeMillis() }

    @Volatile
    private var sensitiveRtmpUrl: String = ""

    @Volatile
    private var sensitiveStreamKey: String = ""

    private val RTMP_OR_HTTP_REGEX = Regex(
        """(?i)\b((?:rtmps?|https?)://)([^\s"'()<>]+)"""
    )
    private val STREAM_KEY_PARAM_REGEX = Regex(
        """(?i)(stream[_-]?key|rtmp[_-]?url|(?<![a-z])key|token|password|passwd|secret|auth|bearer|jwt)\s*[:=]\s*([^\s,;"')\]}]+)"""
    )
    private val BEARER_HEADER_REGEX = Regex(
        """(?i)\bBearer\s+[A-Za-z0-9\-._~+/]+=*"""
    )

    fun setSessionSecrets(rtmpUrl: String?, streamKey: String?) {
        sensitiveRtmpUrl = rtmpUrl?.trim().orEmpty()
        sensitiveStreamKey = streamKey?.trim().orEmpty()
    }

    fun clearSessionSecrets() {
        sensitiveRtmpUrl = ""
        sensitiveStreamKey = ""
    }

    fun extractHost(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return "unknown"
        val afterScheme = if (trimmed.contains("://")) {
            trimmed.substringAfter("://")
        } else {
            trimmed
        }
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val hostNoUserInfo = authority.substringAfterLast('@')
        return hostNoUserInfo.ifBlank { "unknown" }
    }

    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return raw
        var out = raw
        val key = sensitiveStreamKey
        if (key.isNotEmpty()) {
            out = out.replace(key, "<redacted-key>")
        }
        val url = sensitiveRtmpUrl
        if (url.isNotEmpty()) {
            val host = extractHost(url)
            val scheme = if (url.contains("://")) url.substringBefore("://") + "://" else ""
            val hostOnly = if (scheme.isNotEmpty() && host != "unknown") "$scheme$host/<redacted>" else "<redacted-url>"
            out = out.replace(url, hostOnly)
        }
        out = RTMP_OR_HTTP_REGEX.replace(out) { m ->
            val scheme = m.groupValues[1]
            val rest = m.groupValues[2]
            val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
            val host = authority.substringAfterLast('@')
            if (host.isNotEmpty()) "$scheme$host/<redacted>" else "$scheme<redacted>"
        }
        out = BEARER_HEADER_REGEX.replace(out, "Bearer <redacted>")
        out = STREAM_KEY_PARAM_REGEX.replace(out) { m ->
            "${m.groupValues[1]}=<redacted>"
        }
        return out
    }

    private fun formatTime(timestampMs: Long): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(timestampMs))
    }

    private fun appendEntry(line: String, nowMs: Long = wallTimeProvider(), kind: EntryKind? = null) {
        val safeLine = sanitize(line)
        synchronized(lock) {
            pruneLocked(nowMs)
            while (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(Entry(timestampMs = nowMs, line = safeLine, kind = kind))
        }
    }

    private fun pruneLocked(nowMs: Long) {
        val cutoff = nowMs - RETENTION_WINDOW_MS
        while (entries.isNotEmpty() && entries.first().timestampMs < cutoff) {
            entries.removeFirst()
        }
    }

    fun logSample(
        state: StreamState,
        bytesSent: Long,
        bitrateKbps: Int,
        queueSize: Int,
        queueSpanMs: Long,
        encodedFps: Int,
        droppedFrames: Int,
        waitingForNextKeyframe: Boolean,
        reconnectAttempt: Int,
        networkType: String,
        thermalStatus: String,
        batteryTempC: Double?,
        freeMemMb: Long,
        nowMs: Long = wallTimeProvider(),
        lowMemory: Boolean = false,
        senderState: String = "idle",
        abrBitrateKbps: Int = bitrateKbps,
        lastKeyframeKb: Int = 0,
        enqueuedBytes: Long = bytesSent,
        pacerTokensKb: Long = 0L,
        powerSaveMode: Boolean = false,
        wifiRssiDbm: Int? = null,
        socketVideoBytes: Long = 0L,
        socketAudioBytes: Long = 0L,
        dropsQueueSpan: Int = 0,
        dropsQueueCapacity: Int = 0,
        dropsWaitingKeyframe: Int = 0
    ) {
        val battStr = if (batteryTempC != null) {
            String.format(Locale.US, "%.1fC", batteryTempC)
        } else {
            "n/a"
        }
        val safeNet = sanitize(networkType)
        val safeThermal = sanitize(thermalStatus)
        val safeSenderState = sanitize(senderState)
        val line = buildString {
            append(formatTime(nowMs))
            append(" [SAMPLE]")
            append(" state=").append(state.name)
            append(" bytes=").append(bytesSent)
            append(" vbytes/abytes=").append(socketVideoBytes).append("/").append(socketAudioBytes)
            append(" enq=").append(enqueuedBytes)
            append(" bitrate=").append(bitrateKbps).append("kbps")
            append(" abr=").append(abrBitrateKbps).append("kbps")
            append(" sender=").append(safeSenderState)
            append(" lastKf=").append(lastKeyframeKb).append("KB")
            append(" pacerTok=").append(pacerTokensKb).append("KB")
            append(" queue=").append(queueSize).append("(").append(queueSpanMs).append("ms)")
            append(" fps=").append(encodedFps)
            append(" drops=").append(droppedFrames)
            append(" waitKey=").append(waitingForNextKeyframe)
            append(" recAttempt=").append(reconnectAttempt)
            append(" net=").append(safeNet)
            if (wifiRssiDbm != null) {
                append(" rssi=").append(wifiRssiDbm).append("dBm")
            }
            append(" thermal=").append(safeThermal)
            append(" batt=").append(battStr)
            append(" freeMem=").append(freeMemMb).append("MB")
            if (lowMemory) {
                append(" lowMem=true")
            }
            if (powerSaveMode) {
                append(" powerSave=true")
            }
        }
        appendEntry(
            line = line,
            nowMs = nowMs,
            kind = EntryKind.Sample(
                state = state,
                bytesSent = bytesSent,
                bitrateKbps = bitrateKbps,
                queueSize = queueSize,
                queueSpanMs = queueSpanMs,
                encodedFps = encodedFps,
                droppedFrames = droppedFrames,
                waitingForNextKeyframe = waitingForNextKeyframe,
                reconnectAttempt = reconnectAttempt,
                networkType = safeNet,
                thermalStatus = safeThermal,
                batteryTempC = batteryTempC,
                freeMemMb = freeMemMb,
                lowMemory = lowMemory,
                senderState = safeSenderState,
                abrBitrateKbps = abrBitrateKbps,
                lastKeyframeKb = lastKeyframeKb,
                enqueuedBytes = enqueuedBytes,
                pacerTokensKb = pacerTokensKb,
                powerSaveMode = powerSaveMode,
                wifiRssiDbm = wifiRssiDbm,
                socketVideoBytes = socketVideoBytes,
                socketAudioBytes = socketAudioBytes,
                dropsQueueSpan = dropsQueueSpan,
                dropsQueueCapacity = dropsQueueCapacity,
                dropsWaitingKeyframe = dropsWaitingKeyframe
            )
        )
    }

    fun logEvent(
        event: String,
        details: String = "",
        nowMs: Long = wallTimeProvider()
    ) {
        val cleanDetails = sanitize(details.trim())
        val line = if (cleanDetails.isEmpty()) {
            "${formatTime(nowMs)} [EVENT:$event]"
        } else {
            "${formatTime(nowMs)} [EVENT:$event] $cleanDetails"
        }
        appendEntry(
            line = line,
            nowMs = nowMs,
            kind = EntryKind.Event(event = event, details = cleanDetails)
        )
    }

    internal fun getStructuredEntriesSnapshot(nowMs: Long = wallTimeProvider()): List<Entry> {
        synchronized(lock) {
            pruneLocked(nowMs)
            return entries.toList()
        }
    }

    fun getEntriesSnapshot(nowMs: Long = wallTimeProvider()): List<String> {
        synchronized(lock) {
            pruneLocked(nowMs)
            return entries.map { it.line }
        }
    }

    fun getRecentLinesText(maxLines: Int = 50, nowMs: Long = wallTimeProvider()): String {
        val snapshot = getEntriesSnapshot(nowMs)
        if (snapshot.isEmpty()) return ""
        val tail = if (snapshot.size > maxLines) snapshot.takeLast(maxLines) else snapshot
        return tail.joinToString("\n")
    }

    fun exportLogText(nowMs: Long = wallTimeProvider()): String {
        val snapshot = getEntriesSnapshot(nowMs)
        if (snapshot.isEmpty()) {
            return "No stream diagnostic logs recorded yet."
        }
        return buildString {
            appendLine("=== KU LIVE Stream Diagnostic Log (Last 45 min, ${snapshot.size} entries) ===")
            for (line in snapshot) {
                appendLine(line)
            }
        }.trimEnd()
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    fun persistReconnectFailureSnapshot(
        context: Context,
        reason: String,
        attempt: Int,
        queueSize: Int,
        abrSetting: Int,
        lastKeyframeSize: Long,
        pacerWaitCount: Int
    ) {
        try {
            val appCtx = context.applicationContext
            val file = File(appCtx.filesDir, "last_reconnect_failure.txt")
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(wallTimeProvider()))
            val recentLines = getRecentLinesText(25)
            val content = buildString {
                appendLine("Timestamp: $timestamp")
                appendLine("Failure Reason: ${sanitize(reason)}")
                appendLine("Attempt: $attempt | Queue Size: $queueSize | ABR: ${abrSetting}kbps | Last Keyframe: ${lastKeyframeSize / 1024L}KB | Pacer Wait Count: $pacerWaitCount")
                appendLine("--- Last 25 Diagnostic Lines ---")
                appendLine(sanitize(recentLines))
            }
            val tempFile = File(appCtx.filesDir, "last_reconnect_failure.tmp")
            tempFile.writeText(content, Charsets.UTF_8)
            if (file.exists()) {
                file.delete()
            }
            tempFile.renameTo(file)
        } catch (_: Throwable) {}
    }

    fun readReconnectFailureSnapshot(context: Context): String {
        return try {
            val appCtx = context.applicationContext
            val file = File(appCtx.filesDir, "last_reconnect_failure.txt")
            if (file.exists() && file.length() > 0L) {
                file.readText(charset("UTF-8")).trim()
            } else {
                ""
            }
        } catch (_: Throwable) {
            ""
        }
    }

    fun clearReconnectFailureSnapshot(context: Context) {
        try {
            val appCtx = context.applicationContext
            val file = File(appCtx.filesDir, "last_reconnect_failure.txt")
            if (file.exists()) file.delete()
        } catch (_: Throwable) {}
    }
}
