package com.zerolag.livestudio.util

import android.app.Activity
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Captures uncaught JVM exceptions, in-memory video/studio breadcrumbs, raw binary protobuf
 * tombstones (filesDir/crash_reports/tombstone_<ts>.pb), per-exit metadata reports
 * (crash_<ts>.txt), and bounded logcat snapshots (crash_<ts>_logcat.txt) so crashes can be
 * shared and diagnosed without logcat.
 */
object CrashReportManager {
    private const val TAG = "CrashReportManager"
    const val CRASH_LOG_FILE_NAME = "crash_log.txt"
    const val CRASH_REPORTS_DIR_NAME = "crash_reports"
    const val CRASH_EXPORTS_DIR_NAME = "crash_exports"
    const val MAX_CRASH_LOG_BYTES = 200 * 1024
    const val MAX_TOMBSTONE_BYTES = 2 * 1024 * 1024
    const val MAX_LOGCAT_BYTES = 2 * 1024 * 1024
    const val LOGCAT_TIMEOUT_MS = 5000L
    private const val MAX_BREADCRUMBS = 64
    private const val PREFS_NAME = "crash_report_prefs"
    private const val KEY_LAST_EXIT_TIMESTAMP = "last_exit_reason_timestamp"

    private val fileLock = Any()
    private val breadcrumbLock = Any()
    private val breadcrumbs = ArrayDeque<String>(MAX_BREADCRUMBS)

    private val _reportVersion = MutableStateFlow(0)
    val reportVersion: StateFlow<Int> = _reportVersion.asStateFlow()

    private val logcatExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "CrashLogcatCapture").apply { isDaemon = true }
    }

    /** Optional hook used by JVM/Robolectric tests to simulate logcat capture without /system/bin/logcat. */
    @Volatile
    internal var customLogcatCaptureForTest: ((File) -> Boolean)? = null

    @Volatile
    private var isInstalled = false

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    private fun notifyUpdated() {
        _reportVersion.value = _reportVersion.value + 1
    }

    private fun formatTimestamp(timeMs: Long = System.currentTimeMillis()): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(timeMs))
    }

    fun getCrashLogFile(context: Context): File {
        return File(context.applicationContext.filesDir, CRASH_LOG_FILE_NAME)
    }

    fun getCrashReportsDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, CRASH_REPORTS_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun getCrashReportFiles(context: Context): List<File> {
        synchronized(fileLock) {
            val dir = File(context.applicationContext.filesDir, CRASH_REPORTS_DIR_NAME)
            if (!dir.exists() || !dir.isDirectory) return emptyList()
            return dir.listFiles()
                ?.filter { it.isFile }
                ?.sortedWith(
                    compareByDescending<File> { extractTimestampFromFileName(it.name) }
                        .thenByDescending { it.lastModified() }
                        .thenBy { it.name }
                )
                ?: emptyList()
        }
    }

    private fun extractTimestampFromFileName(name: String): Long {
        val match = Regex("""(\d{4,})""").find(name) ?: return 0L
        return match.groupValues[1].toLongOrNull() ?: 0L
    }

    private val URL_REDACT_REGEX = Regex("""(?i)\b(https?://)([^/\s?#"'()<>]+)([^\s"'()<>]*)""")

    fun redactUrlToHostOnly(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val uri = Uri.parse(trimmed)
            val scheme = uri.scheme?.lowercase(Locale.US)
            val authority = uri.encodedAuthority ?: uri.host
            if ((scheme == "https" || scheme == "http") && !authority.isNullOrBlank()) {
                "$scheme://$authority/<redacted>"
            } else {
                URL_REDACT_REGEX.replace(trimmed) { m -> "${m.groupValues[1]}${m.groupValues[2]}/<redacted>" }
            }
        } catch (_: Throwable) {
            URL_REDACT_REGEX.replace(trimmed) { m -> "${m.groupValues[1]}${m.groupValues[2]}/<redacted>" }
        }
    }

    fun redactUrlsForLog(text: String): String {
        if (text.isEmpty()) return text
        val sanitizedStreamSecrets = StreamDiagnosticLogger.sanitize(text)
        if (!sanitizedStreamSecrets.contains("http://", ignoreCase = true) && !sanitizedStreamSecrets.contains("https://", ignoreCase = true)) {
            return sanitizedStreamSecrets
        }
        return URL_REDACT_REGEX.replace(sanitizedStreamSecrets) { match ->
            val scheme = match.groupValues[1]
            val host = match.groupValues[2]
            val tail = match.groupValues[3]
            if (tail.isEmpty() || tail == "/") "$scheme$host$tail" else "$scheme$host/<redacted>"
        }
    }

    fun recordBreadcrumb(tag: String, message: String) {
        val safeMsg = redactUrlsForLog(message)
        Log.i(tag, safeMsg)
        val entry = "${formatTimestamp()} [$tag] $safeMsg"
        synchronized(breadcrumbLock) {
            if (breadcrumbs.size >= MAX_BREADCRUMBS) {
                breadcrumbs.removeFirst()
            }
            breadcrumbs.addLast(entry)
        }
    }

    fun getBreadcrumbsSnapshot(): List<String> {
        synchronized(breadcrumbLock) {
            return breadcrumbs.toList()
        }
    }

    fun clearBreadcrumbs() {
        synchronized(breadcrumbLock) {
            breadcrumbs.clear()
        }
    }

    fun install(context: Context) {
        val appCtx = context.applicationContext
        synchronized(this) {
            if (isInstalled) return
            previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    writeUncaughtCrashReport(appCtx, thread, throwable)
                } catch (e: Throwable) {
                    Log.e(TAG, "Failed writing crash report: ${e.message}")
                } finally {
                    previousHandler?.uncaughtException(thread, throwable)
                }
            }
            isInstalled = true
        }
        recordBreadcrumb(TAG, "UncaughtExceptionHandler installed")
    }

    internal fun writeUncaughtCrashReport(context: Context, thread: Thread, throwable: Throwable) {
        val appCtx = context.applicationContext
        val ts = System.currentTimeMillis()
        val report = buildUncaughtReportText(appCtx, thread, throwable, ts)
        appendToCrashLog(appCtx, report)
        try {
            synchronized(fileLock) {
                val reportsDir = getCrashReportsDir(appCtx)
                val file = File(reportsDir, "crash_jvm_$ts.txt")
                file.writeText(report, Charsets.UTF_8)
            }
            notifyUpdated()
        } catch (e: Throwable) {
            Log.e(TAG, "Failed writing crash_jvm_$ts.txt: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    internal fun buildUncaughtReportText(
        context: Context,
        thread: Thread,
        throwable: Throwable,
        timestampMs: Long = System.currentTimeMillis()
    ): String {
        val sb = StringBuilder()
        sb.appendLine("============================================================")
        sb.appendLine("UNCAUGHT EXCEPTION @ ${formatTimestamp(timestampMs)} ($timestampMs)")
        sb.appendLine("Thread: ${thread.name} (id=${thread.id})")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        sb.appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(",")}")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine("App Version: ${getAppVersionString(context)}")
        sb.appendLine("Memory: ${getMemorySummary(context)}")
        sb.appendLine("--- Breadcrumbs (latest $MAX_BREADCRUMBS) ---")
        val crumbs = getBreadcrumbsSnapshot()
        if (crumbs.isEmpty()) {
            sb.appendLine("(none)")
        } else {
            for (line in crumbs) {
                sb.appendLine(line)
            }
        }
        val recentStreamLog = StreamDiagnosticLogger.getRecentLinesText(maxLines = 50)
        if (recentStreamLog.isNotEmpty()) {
            sb.appendLine("--- Stream Diagnostic Log (latest 50) ---")
            sb.appendLine(recentStreamLog)
        }
        sb.appendLine("--- Stack Trace ---")
        sb.appendLine(redactUrlsForLog(Log.getStackTraceString(throwable)))
        sb.appendLine()
        return redactUrlsForLog(sb.toString())
    }

    private fun getAppVersionString(context: Context): String {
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

    private fun getMemorySummary(context: Context): String {
        val rt = Runtime.getRuntime()
        val jvmFreeMb = (rt.freeMemory() / (1024 * 1024))
        val jvmTotalMb = (rt.totalMemory() / (1024 * 1024))
        val jvmMaxMb = (rt.maxMemory() / (1024 * 1024))
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val mi = ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                val sysAvailMb = mi.availMem / (1024 * 1024)
                val sysTotalMb = mi.totalMem / (1024 * 1024)
                "sysAvail=${sysAvailMb}MB/${sysTotalMb}MB lowMem=${mi.lowMemory}, jvmFree=${jvmFreeMb}MB/${jvmTotalMb}MB (max=${jvmMaxMb}MB)"
            } else {
                "jvmFree=${jvmFreeMb}MB/${jvmTotalMb}MB (max=${jvmMaxMb}MB)"
            }
        } catch (_: Throwable) {
            "jvmFree=${jvmFreeMb}MB/${jvmTotalMb}MB (max=${jvmMaxMb}MB)"
        }
    }

    fun captureHistoricalExitReasons(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val appCtx = context.applicationContext
        try {
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val exits = am.getHistoricalProcessExitReasons(appCtx.packageName, 0, 5)
            processHistoricalExitReasons(appCtx, exits)
        } catch (e: Throwable) {
            Log.w(TAG, "Unable to inspect historical exit reasons: ${e.message}")
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    internal fun processHistoricalExitReasons(
        context: Context,
        exitInfos: List<ApplicationExitInfo>
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || exitInfos.isEmpty()) return
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastTimestamp = prefs.getLong(KEY_LAST_EXIT_TIMESTAMP, -1L)

        val interestingReasons = setOf(
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_SIGNALED
        )

        val newExits = exitInfos
            .filter { it.reason in interestingReasons && it.timestamp > lastTimestamp }
            .sortedBy { it.timestamp }

        if (newExits.isEmpty()) return

        val reportsDir = getCrashReportsDir(appCtx)
        var maxTimestamp = lastTimestamp
        val summarySb = StringBuilder()

        // Capture logcat once on background thread (with 5s timeout) so VideoPlayerManager Log.i/Log.w history is preserved
        val sharedLogcatTemp = File(appCtx.cacheDir, "temp_logcat_capture_${System.currentTimeMillis()}.txt")
        val hasLogcatSnapshot = captureLogcatToFile(sharedLogcatTemp)

        try {
            for (info in newExits) {
                val ts = info.timestamp
                if (ts > maxTimestamp) {
                    maxTimestamp = ts
                }
                val reasonLabel = when (info.reason) {
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "REASON_CRASH_NATIVE"
                    ApplicationExitInfo.REASON_ANR -> "REASON_ANR"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "REASON_LOW_MEMORY"
                    ApplicationExitInfo.REASON_SIGNALED -> "REASON_SIGNALED"
                    else -> "REASON_${info.reason}"
                }

                // 1) Save RAW tombstone bytes without any String/charset conversion
                val tombstoneFile = File(reportsDir, "tombstone_${ts}.pb")
                val tombstoneSaved = saveRawTombstoneBytes(info, tombstoneFile)

                // 2) Save structured metadata text file for this exit
                val crashTextFile = File(reportsDir, "crash_${ts}.txt")
                val exitText = buildExitMetadataReport(
                    context = appCtx,
                    info = info,
                    reasonLabel = reasonLabel,
                    tombstoneFileName = if (tombstoneSaved) tombstoneFile.name else null,
                    logcatFileName = if (hasLogcatSnapshot) "crash_${ts}_logcat.txt" else null
                )
                synchronized(fileLock) {
                    crashTextFile.writeText(exitText, Charsets.UTF_8)
                }

                // 3) Save captured logcat alongside this exit record
                if (hasLogcatSnapshot && sharedLogcatTemp.exists() && sharedLogcatTemp.length() > 0L) {
                    val logcatFile = File(reportsDir, "crash_${ts}_logcat.txt")
                    synchronized(fileLock) {
                        copyFileRawBytes(sharedLogcatTemp, logcatFile)
                    }
                }

                summarySb.append(exitText)
            }
        } finally {
            try {
                if (sharedLogcatTemp.exists()) sharedLogcatTemp.delete()
            } catch (_: Throwable) {}
        }

        appendToCrashLog(appCtx, summarySb.toString())
        prefs.edit().putLong(KEY_LAST_EXIT_TIMESTAMP, maxTimestamp).commit()
        notifyUpdated()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    internal fun buildExitMetadataReport(
        context: Context,
        info: ApplicationExitInfo,
        reasonLabel: String,
        tombstoneFileName: String? = null,
        logcatFileName: String? = null
    ): String {
        val sb = StringBuilder()
        sb.appendLine("============================================================")
        sb.appendLine("SYSTEM PROCESS EXIT ($reasonLabel)")
        sb.appendLine("Reason: $reasonLabel (code=${info.reason})")
        sb.appendLine("Status: ${info.status}")
        sb.appendLine("Importance: ${info.importance}")
        sb.appendLine("Timestamp: ${info.timestamp} (${formatTimestamp(info.timestamp)})")
        sb.appendLine("PSS: ${info.pss}KB | RSS: ${info.rss}KB")
        sb.appendLine("Description: ${redactUrlsForLog(info.description ?: "(none)")}")
        sb.appendLine("App Version: ${getAppVersionString(context)}")
        sb.appendLine("Device Model: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        sb.appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(",")}")
        sb.appendLine("Android Version: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        if (tombstoneFileName != null) {
            sb.appendLine("Tombstone Raw Protobuf: $tombstoneFileName")
        }
        if (logcatFileName != null) {
            sb.appendLine("Logcat Snapshot: $logcatFileName")
        }
        val recentStreamLog = StreamDiagnosticLogger.getRecentLinesText(maxLines = 50)
        if (recentStreamLog.isNotEmpty()) {
            sb.appendLine("--- Stream Diagnostic Log (latest 50) ---")
            sb.appendLine(recentStreamLog)
        }
        sb.appendLine()
        return redactUrlsForLog(sb.toString())
    }

    @RequiresApi(Build.VERSION_CODES.R)
    internal fun saveRawTombstoneBytes(info: ApplicationExitInfo, targetFile: File): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return try {
            val stream = info.traceInputStream ?: return false
            stream.use { input ->
                copyStreamRawBytes(input, targetFile, MAX_TOMBSTONE_BYTES)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Error saving raw tombstone bytes: ${e.message}")
            try {
                if (targetFile.exists() && targetFile.length() == 0L) targetFile.delete()
            } catch (_: Throwable) {}
            false
        }
    }

    internal fun copyStreamRawBytes(
        input: java.io.InputStream,
        targetFile: File,
        maxBytes: Int = MAX_TOMBSTONE_BYTES
    ): Boolean {
        return synchronized(fileLock) {
            targetFile.parentFile?.mkdirs()
            var totalBytes = 0
            val buffer = ByteArray(8192)
            FileOutputStream(targetFile).use { output ->
                while (totalBytes < maxBytes) {
                    val maxRead = minOf(buffer.size, maxBytes - totalBytes)
                    val n = input.read(buffer, 0, maxRead)
                    if (n <= 0) break
                    output.write(buffer, 0, n)
                    totalBytes += n
                }
            }
            if (totalBytes <= 0) {
                targetFile.delete()
                false
            } else {
                true
            }
        }
    }

    internal fun captureLogcatToFile(targetFile: File): Boolean {
        customLogcatCaptureForTest?.let { custom ->
            return try {
                custom(targetFile)
            } catch (t: Throwable) {
                Log.w(TAG, "Custom logcat capture error: ${t.message}")
                false
            }
        }
        return runLogcatCommandWithTimeout(targetFile, LOGCAT_TIMEOUT_MS)
    }

    internal fun runLogcatCommandWithTimeout(
        targetFile: File,
        timeoutMs: Long = LOGCAT_TIMEOUT_MS,
        command: Array<String> = arrayOf("logcat", "-d", "-v", "threadtime", "-t", "3000")
    ): Boolean {
        var process: Process? = null
        return try {
            targetFile.parentFile?.mkdirs()
            val future = logcatExecutor.submit<Boolean> {
                val proc = Runtime.getRuntime().exec(command)
                process = proc

                val stderrThread = Thread({
                    try {
                        proc.errorStream.use { err ->
                            val buf = ByteArray(1024)
                            while (err.read(buf) > 0) {
                                // Drain stderr so child process cannot block on pipe
                            }
                        }
                    } catch (_: Throwable) {}
                }, "LogcatStderrDrain").apply {
                    isDaemon = true
                    start()
                }

                var totalBytes = 0
                val stdoutThread = Thread({
                    try {
                        proc.inputStream.use { input ->
                            FileOutputStream(targetFile).use { output ->
                                val buf = ByteArray(8192)
                                while (totalBytes < MAX_LOGCAT_BYTES) {
                                    val maxRead = minOf(buf.size, MAX_LOGCAT_BYTES - totalBytes)
                                    val n = input.read(buf, 0, maxRead)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                    totalBytes += n
                                }
                            }
                        }
                    } catch (_: Throwable) {}
                }, "LogcatStdoutCopy").apply {
                    isDaemon = true
                    start()
                }

                val exited = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                } else {
                    val deadline = System.currentTimeMillis() + timeoutMs
                    var done = false
                    while (System.currentTimeMillis() < deadline) {
                        try {
                            proc.exitValue()
                            done = true
                            break
                        } catch (_: IllegalThreadStateException) {
                            Thread.sleep(50)
                        }
                    }
                    done
                }

                if (!exited) {
                    Log.w(TAG, "logcat capture timed out after ${timeoutMs}ms; killing process")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        proc.destroyForcibly()
                    } else {
                        proc.destroy()
                    }
                }

                stdoutThread.join(500)
                stderrThread.join(200)
                totalBytes > 0 && targetFile.exists() && targetFile.length() > 0L
            }
            future.get(timeoutMs + 1000L, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to capture logcat: ${t.message}")
            try {
                process?.let { proc ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) proc.destroyForcibly() else proc.destroy()
                }
            } catch (_: Throwable) {}
            false
        }
    }

    private fun copyFileRawBytes(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                }
            }
        }
    }

    fun getFileProviderAuthority(context: Context): String {
        return "${context.applicationContext.packageName}.fileprovider"
    }

    fun getFileUri(context: Context, file: File): Uri {
        return FileProvider.getUriForFile(context.applicationContext, getFileProviderAuthority(context), file)
    }

    fun getMimeTypeForFile(file: File): String {
        return when (file.extension.lowercase(Locale.US)) {
            "txt", "log" -> "text/plain"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }

    fun createCrashBundleZip(
        context: Context,
        files: List<File> = getCrashReportFiles(context)
    ): File? {
        val validFiles = files.filter { it.exists() && it.isFile }
        if (validFiles.isEmpty()) return null
        val appCtx = context.applicationContext
        val exportDir = File(appCtx.cacheDir, CRASH_EXPORTS_DIR_NAME)
        if (!exportDir.exists()) exportDir.mkdirs()

        // Clean older exported zips
        exportDir.listFiles()?.forEach { oldFile ->
            try {
                oldFile.delete()
            } catch (_: Throwable) {}
        }

        val zipFile = File(exportDir, "KU_LIVE_crash_report_bundle_${System.currentTimeMillis()}.zip")
        return try {
            synchronized(fileLock) {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                    val buf = ByteArray(8192)
                    val addedNames = HashSet<String>()
                    for (file in validFiles) {
                        if (!addedNames.add(file.name)) continue
                        zos.putNextEntry(ZipEntry(file.name))
                        FileInputStream(file).use { fis ->
                            while (true) {
                                val n = fis.read(buf)
                                if (n <= 0) break
                                zos.write(buf, 0, n)
                            }
                        }
                        zos.closeEntry()
                    }
                }
            }
            if (zipFile.exists() && zipFile.length() > 0L) zipFile else null
        } catch (t: Throwable) {
            Log.w(TAG, "Error creating crash bundle zip: ${t.message}")
            try {
                if (zipFile.exists()) zipFile.delete()
            } catch (_: Throwable) {}
            null
        }
    }

    fun buildShareFileIntent(context: Context, file: File): Intent {
        val uri = getFileUri(context, file)
        val mime = getMimeTypeForFile(file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "KU LIVE Crash File: ${file.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri(file.name, uri)
        }
        return Intent.createChooser(sendIntent, "Share ${file.name}").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildShareAllZipIntent(
        context: Context,
        files: List<File> = getCrashReportFiles(context)
    ): Intent? {
        val zipFile = createCrashBundleZip(context, files) ?: return null
        val uri = getFileUri(context, zipFile)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "KU LIVE Crash Bundle (${files.size} files)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri(zipFile.name, uri)
        }
        return Intent.createChooser(sendIntent, "Share All Crash Files").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun appendToCrashLog(context: Context, entry: String) {
        if (entry.isEmpty()) return
        val safeEntry = redactUrlsForLog(entry)
        synchronized(fileLock) {
            try {
                val file = getCrashLogFile(context)
                file.parentFile?.mkdirs()
                val existingBytes = if (file.exists()) file.readBytes() else ByteArray(0)
                val newBytes = safeEntry.toByteArray(Charsets.UTF_8)
                val combined = ByteArray(existingBytes.size + newBytes.size)
                System.arraycopy(existingBytes, 0, combined, 0, existingBytes.size)
                System.arraycopy(newBytes, 0, combined, existingBytes.size, newBytes.size)

                val finalBytes = if (combined.size <= MAX_CRASH_LOG_BYTES) {
                    combined
                } else {
                    val startOffset = combined.size - MAX_CRASH_LOG_BYTES
                    var cleanStart = startOffset
                    while (cleanStart < combined.size && combined[cleanStart] != '\n'.code.toByte()) {
                        cleanStart++
                    }
                    val actualStart = if (cleanStart < combined.size - 1) cleanStart + 1 else startOffset
                    combined.copyOfRange(actualStart, combined.size)
                }
                file.writeBytes(finalBytes)
            } catch (e: Throwable) {
                Log.e(TAG, "Error writing crash_log.txt: ${e.message}")
            }
        }
        notifyUpdated()
    }

    fun readCrashLog(context: Context): String {
        synchronized(fileLock) {
            return try {
                val file = getCrashLogFile(context)
                if (!file.exists()) "" else file.readText(Charsets.UTF_8).trim()
            } catch (_: Throwable) {
                ""
            }
        }
    }

    fun clearCrashLog(context: Context) {
        val appCtx = context.applicationContext
        synchronized(fileLock) {
            try {
                val file = getCrashLogFile(appCtx)
                if (file.exists()) {
                    file.delete()
                }
                val reportsDir = File(appCtx.filesDir, CRASH_REPORTS_DIR_NAME)
                if (reportsDir.exists() && reportsDir.isDirectory) {
                    reportsDir.listFiles()?.forEach { child ->
                        try {
                            child.delete()
                        } catch (_: Throwable) {}
                    }
                }
                val exportsDir = File(appCtx.cacheDir, CRASH_EXPORTS_DIR_NAME)
                if (exportsDir.exists() && exportsDir.isDirectory) {
                    exportsDir.listFiles()?.forEach { child ->
                        try {
                            child.delete()
                        } catch (_: Throwable) {}
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Error deleting crash report files: ${e.message}")
            }
        }
        notifyUpdated()
    }
}
