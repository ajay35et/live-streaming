package com.zerolag.livestudio.util

import android.content.ComponentCallbacks2
import android.os.Build
import android.os.Debug
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

@Immutable
data class MemorySample(
    val timestampMs: Long,
    val javaUsedMb: Long,
    val javaMaxMb: Long,
    val javaPercent: Int,
    val nativeHeapMb: Long,
    val threadCount: Int,
    val encodedFps: Int,
    val droppedFrames: Int,
    val reconnectCount: Int,
    val videoHolders: Int = 0,
    val gifHolders: Int = 0,
    val browserHolders: Int = 0
)

/**
 * Monitors Java/Native memory, active threads, and stream counters every 60s during long streams.
 * Keeps a strictly bounded 300-entry sample ring buffer and reacts to >=85% heap or OS low-memory
 * trim callbacks (explicitly ignoring TRIM_MEMORY_UI_HIDDEN = 20) by hinting GC, capping active
 * video layers to 720p, and surfacing a high-memory warning flag for the notification/UI.
 */
class MemoryWatchdog(
    private val runtimeProvider: () -> Runtime = { Runtime.getRuntime() },
    private val nativeHeapAllocatedBytesProvider: () -> Long = { Debug.getNativeHeapAllocatedSize() },
    private val threadCountProvider: () -> Int = { Thread.activeCount() },
    private val elapsedRealtimeMsProvider: () -> Long = { SystemClock.elapsedRealtime() },
    private val gcRunner: () -> Unit = { System.gc() },
    private val onMemoryPressureChanged: (Boolean) -> Unit = {}
) {
    companion object {
        private const val TAG = "MemoryWatchdog"
        const val MAX_HISTORY_SAMPLES = 300
        const val HIGH_HEAP_PERCENT_THRESHOLD = 85
        const val RECOVERY_HEAP_PERCENT_THRESHOLD = 70
        const val GC_COOLDOWN_MS = 30_000L
        const val WATCHDOG_LOG_INTERVAL_MS = 60_000L

        private val watchdogExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ZeroLag-MemWatchdog").apply { isDaemon = true }
        }

        @Suppress("DEPRECATION")
        fun isRelevantTrimMemoryLevel(level: Int): Boolean {
            if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return false
            return level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE
        }
    }

    private val historyLock = Any()
    private val samplesHistory = ArrayDeque<MemorySample>(MAX_HISTORY_SAMPLES)

    private val _isMemoryWarningActive = MutableStateFlow(false)
    val isMemoryWarningActive: StateFlow<Boolean> = _isMemoryWarningActive.asStateFlow()

    @Volatile
    private var lastGcElapsedMs: Long = -GC_COOLDOWN_MS

    @Volatile
    private var lastTrimPressureElapsedMs: Long = 0L

    private fun shouldDispatchOffMainThread(): Boolean {
        val isRobolectric = "robolectric".equals(Build.FINGERPRINT, ignoreCase = true)
        return !isRobolectric && Looper.myLooper() == Looper.getMainLooper()
    }

    fun sampleAndEvaluate(
        encodedFps: Int = 0,
        droppedFrames: Int = 0,
        reconnectCount: Int = 0,
        videoHolders: Int = 0,
        gifHolders: Int = 0,
        browserHolders: Int = 0,
        logTag: String = TAG
    ): MemorySample {
        val rt = runtimeProvider()
        val maxBytes = rt.maxMemory().coerceAtLeast(1L)
        val totalBytes = rt.totalMemory()
        val freeBytes = rt.freeMemory()
        val usedBytes = (totalBytes - freeBytes).coerceAtLeast(0L)
        val usedMb = usedBytes / (1024L * 1024L)
        val maxMb = maxBytes / (1024L * 1024L)
        val percent = ((usedBytes * 100L) / maxBytes).toInt().coerceIn(0, 100)
        val nativeMb = (nativeHeapAllocatedBytesProvider().coerceAtLeast(0L)) / (1024L * 1024L)
        val threads = threadCountProvider()
        val nowMs = elapsedRealtimeMsProvider()

        val sample = MemorySample(
            timestampMs = nowMs,
            javaUsedMb = usedMb,
            javaMaxMb = maxMb,
            javaPercent = percent,
            nativeHeapMb = nativeMb,
            threadCount = threads,
            encodedFps = encodedFps,
            droppedFrames = droppedFrames,
            reconnectCount = reconnectCount,
            videoHolders = videoHolders,
            gifHolders = gifHolders,
            browserHolders = browserHolders
        )

        synchronized(historyLock) {
            while (samplesHistory.size >= MAX_HISTORY_SAMPLES) {
                samplesHistory.removeFirst()
            }
            samplesHistory.addLast(sample)
        }

        Log.i(
            logTag,
            "MemoryWatchdog: javaHeap=${usedMb}MB/${maxMb}MB (${percent}%), " +
                "nativeHeap=${nativeMb}MB, threads=$threads, encFps=$encodedFps, " +
                "drops=$droppedFrames, reconnects=$reconnectCount, " +
                "holders(video=$videoHolders, gif=$gifHolders, browser=$browserHolders)"
        )

        if (percent >= HIGH_HEAP_PERCENT_THRESHOLD) {
            triggerMemoryPressure("Java heap usage ${percent}% >= ${HIGH_HEAP_PERCENT_THRESHOLD}%")
        } else if (
            _isMemoryWarningActive.value &&
            percent < RECOVERY_HEAP_PERCENT_THRESHOLD &&
            (nowMs - lastTrimPressureElapsedMs) >= WATCHDOG_LOG_INTERVAL_MS
        ) {
            _isMemoryWarningActive.value = false
            onMemoryPressureChanged(false)
            Log.i(TAG, "Memory pressure cleared (javaHeap=${percent}% < ${RECOVERY_HEAP_PERCENT_THRESHOLD}%).")
        }

        return sample
    }

    fun onTrimMemory(level: Int): Boolean {
        if (!isRelevantTrimMemoryLevel(level)) {
            return false
        }
        lastTrimPressureElapsedMs = elapsedRealtimeMsProvider()
        if (shouldDispatchOffMainThread()) {
            watchdogExecutor.execute {
                triggerMemoryPressure("onTrimMemory level=$level")
            }
        } else {
            triggerMemoryPressure("onTrimMemory level=$level")
        }
        return true
    }

    fun triggerMemoryPressure(reason: String) {
        val nowMs = elapsedRealtimeMsProvider()
        val wasActive = _isMemoryWarningActive.value
        if (!wasActive) {
            _isMemoryWarningActive.value = true
        }
        Log.w(TAG, "High memory pressure triggered ($reason); downscaling video layers to max 720p.")
        CrashReportManager.recordBreadcrumb(TAG, "Memory pressure: $reason")
        StreamDiagnosticLogger.logEvent("LOW_MEMORY", reason)
        onMemoryPressureChanged(true)
        if ((nowMs - lastGcElapsedMs) >= GC_COOLDOWN_MS) {
            lastGcElapsedMs = nowMs
            val runGc = {
                try {
                    gcRunner()
                } catch (_: Throwable) {}
            }
            if (shouldDispatchOffMainThread()) {
                watchdogExecutor.execute(runGc)
            } else {
                runGc()
            }
        }
    }

    fun reset() {
        val wasActive = _isMemoryWarningActive.value
        _isMemoryWarningActive.value = false
        lastTrimPressureElapsedMs = 0L
        if (wasActive) {
            onMemoryPressureChanged(false)
        }
    }

    fun getSamplesSnapshot(): List<MemorySample> {
        synchronized(historyLock) {
            return samplesHistory.toList()
        }
    }
}
