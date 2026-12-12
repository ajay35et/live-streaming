package com.zerolag.livestudio.update

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.MainActivity
import com.example.R
import com.zerolag.livestudio.data.preferences.StudioPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class AppUpdateManager private constructor(context: Context) {

    companion object {
        private const val TAG = "AppUpdateManager"
        private const val PREFS_NAME = "ku_live_app_update_prefs"
        private const val KEY_LAST_NOTIFIED_VERSION_CODE = "last_notified_version_code"
        private const val KEY_POSTPONED_VERSION_CODE = "postponed_version_code"
        private const val KEY_POSTPONED_DATE = "postponed_date"
        private const val FOREGROUND_CHECK_THROTTLE_MS = 2 * 60 * 1000L
        private val DATE_FORMAT_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")

        const val NOTIFICATION_CHANNEL_ID = "ku_live_app_updates"
        const val NOTIFICATION_ID = 9901
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val MAX_REDIRECTS = 5

        @Volatile
        private var instance: AppUpdateManager? = null

        fun getInstance(context: Context): AppUpdateManager {
            val appCtx = context.applicationContext ?: context
            val existing = instance
            if (existing != null && existing.appContext === appCtx) {
                return existing
            }
            return synchronized(this) {
                val current = instance
                if (current != null && current.appContext === appCtx) {
                    current
                } else {
                    AppUpdateManager(appCtx).also { instance = it }
                }
            }
        }
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var checkMutex = Mutex()
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _availableUpdate = MutableStateFlow<AppUpdateInfo?>(null)
    val availableUpdate: StateFlow<AppUpdateInfo?> = _availableUpdate.asStateFlow()

    private val _downloadState = MutableStateFlow<AppUpdateDownloadState>(AppUpdateDownloadState.Idle)
    val downloadState: StateFlow<AppUpdateDownloadState> = _downloadState.asStateFlow()

    private val _isPopupVisible = MutableStateFlow(false)
    val isPopupVisible: StateFlow<Boolean> = _isPopupVisible.asStateFlow()

    private val _pendingInstallAfterPermission = MutableStateFlow(false)
    val pendingInstallAfterPermission: StateFlow<Boolean> = _pendingInstallAfterPermission.asStateFlow()

    private val _pendingInstallAfterLive = MutableStateFlow(false)
    val pendingInstallAfterLive: StateFlow<Boolean> = _pendingInstallAfterLive.asStateFlow()

    internal sealed interface ReleaseFetchResult {
        data class Success(val release: AppUpdateInfo?) : ReleaseFetchResult
        data object NetworkOrHttpFailure : ReleaseFetchResult
    }

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    @Volatile
    internal var releaseFetcherOverride: ((includePrereleases: Boolean) -> ReleaseFetchResult)? = null

    @Volatile
    private var checkGeneration: Long = 0L

    @Volatile
    private var lastForegroundCheckStartedAtMs: Long = -1L

    @Volatile
    private var dismissedVersionInSession: Int? = null

    @Volatile
    private var deferredPopupUntilLiveEnds: Boolean = false

    @Volatile
    private var wasStreamActive: Boolean = false

    private var downloadJob: Job? = null

    fun checkNow(
        force: Boolean = false,
        isStreamActive: Boolean =
            com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
                .getExistingInstanceOrNull()?.isSessionLive() == true
    ) {
        checkForUpdatesAsync(fromBackground = false, isStreamActive = isStreamActive, force = force)
    }

    fun onBetaUpdatesPreferenceChanged() {
        val isDownloading = _downloadState.value is AppUpdateDownloadState.Downloading
        checkGeneration++
        lastForegroundCheckStartedAtMs = -1L
        dismissedVersionInSession = null
        clearPostponedDismissal()
        if (!isDownloading) {
            _availableUpdate.value = null
            _isPopupVisible.value = false
            _downloadState.value = AppUpdateDownloadState.Idle
            _pendingInstallAfterPermission.value = false
            _pendingInstallAfterLive.value = false
            deferredPopupUntilLiveEnds = false
        }
        checkNow(force = true)
    }

    fun continuePendingInstall(
        context: Context = appContext,
        isStreamActive: Boolean =
            com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
                .getExistingInstanceOrNull()?.isSessionLive() == true
    ) {
        if (!isStreamActive && _pendingInstallAfterPermission.value && canInstallPackages(context)) {
            launchInstallIfAllowed(context, isStreamActive = false)
        }
    }

    fun checkForUpdatesAsync(
        fromBackground: Boolean = false,
        isStreamActive: Boolean = false,
        force: Boolean = false
    ) {
        if (!fromBackground && !force) {
            if (checkMutex.isLocked) return
            val lastStarted = lastForegroundCheckStartedAtMs
            if (lastStarted >= 0L && (clockMs() - lastStarted) < FOREGROUND_CHECK_THROTTLE_MS) {
                return
            }
        }
        scope.launch {
            checkForUpdates(
                fromBackground = fromBackground,
                isStreamActive = isStreamActive,
                force = force
            )
        }
    }

    suspend fun checkForUpdates(
        fromBackground: Boolean,
        isStreamActive: Boolean,
        force: Boolean = false
    ): AppUpdateInfo? {
        if (!fromBackground && !force && checkMutex.isLocked) {
            return _availableUpdate.value
        }
        return checkMutex.withLock {
            if (_downloadState.value is AppUpdateDownloadState.Downloading) {
                return@withLock _availableUpdate.value
            }
            val nowMs = clockMs()
            if (!fromBackground && !force) {
                val lastStarted = lastForegroundCheckStartedAtMs
                if (lastStarted >= 0L && (nowMs - lastStarted) < FOREGROUND_CHECK_THROTTLE_MS) {
                    return@withLock _availableUpdate.value
                }
            }
            if (!fromBackground) {
                lastForegroundCheckStartedAtMs = nowMs
            }

            val generationAtStart = checkGeneration
            val includePrereleases = StudioPreferences(appContext).isBetaUpdatesEnabledSync()
            val fetchResult = fetchLatestReleaseResult(includePrereleases)
            if (generationAtStart != checkGeneration ||
                _downloadState.value is AppUpdateDownloadState.Downloading
            ) {
                return@withLock _availableUpdate.value
            }
            if (fetchResult is ReleaseFetchResult.NetworkOrHttpFailure) {
                if (!fromBackground) {
                    lastForegroundCheckStartedAtMs = -1L
                }
                return@withLock _availableUpdate.value
            }

            val fetched = (fetchResult as ReleaseFetchResult.Success).release
                ?: return@withLock _availableUpdate.value
            val isDownloading = _downloadState.value is AppUpdateDownloadState.Downloading
            if (!GitHubReleaseParser.isUpdateAvailable(fetched.versionCode, BuildConfig.VERSION_CODE)) {
                clearPostponedDismissal()
                dismissedVersionInSession = null
                if (!isDownloading && _availableUpdate.value != null) {
                    _availableUpdate.value = null
                    _isPopupVisible.value = false
                }
                return@withLock null
            }

            val alreadyShowingSameVersion = _isPopupVisible.value &&
                _availableUpdate.value?.versionCode == fetched.versionCode
            if (_availableUpdate.value != fetched) {
                _availableUpdate.value = fetched
            }

            if (dismissedVersionInSession != null && dismissedVersionInSession != fetched.versionCode) {
                dismissedVersionInSession = null
            }

            if (isStreamActive) {
                if (!alreadyShowingSameVersion) {
                    deferredPopupUntilLiveEnds = true
                }
                if (!isDownloading) {
                    _isPopupVisible.value = false
                }
            } else if (!alreadyShowingSameVersion) {
                maybeShowUpdateNotification(fetched)
                if (!fromBackground && !isPostponedForToday(fetched.versionCode)) {
                    _isPopupVisible.value = true
                }
            }
            return@withLock fetched
        }
    }

    fun onStreamActiveChanged(isStreamActive: Boolean) {
        val prev = wasStreamActive
        wasStreamActive = isStreamActive
        if (isStreamActive) {
            if (_isPopupVisible.value) {
                deferredPopupUntilLiveEnds = true
                _isPopupVisible.value = false
            }
            return
        }

        if (prev && !isStreamActive) {
            val update = _availableUpdate.value ?: return
            maybeShowUpdateNotification(update)
            if (deferredPopupUntilLiveEnds || _pendingInstallAfterLive.value) {
                deferredPopupUntilLiveEnds = false
                _isPopupVisible.value = true
            }
        }
    }

    fun openPopup(isStreamActive: Boolean) {
        if (isStreamActive) {
            deferredPopupUntilLiveEnds = true
            return
        }
        if (_availableUpdate.value != null) {
            _isPopupVisible.value = true
        }
    }

    fun dismissForLater() {
        downloadJob?.cancel()
        downloadJob = null
        if (_downloadState.value is AppUpdateDownloadState.Downloading ||
            _downloadState.value is AppUpdateDownloadState.Error
        ) {
            _downloadState.value = AppUpdateDownloadState.Idle
        }
        _pendingInstallAfterPermission.value = false
        _pendingInstallAfterLive.value = false
        deferredPopupUntilLiveEnds = false
        val versionCode = _availableUpdate.value?.versionCode
        dismissedVersionInSession = versionCode
        if (versionCode != null) {
            prefs.edit()
                .putInt(KEY_POSTPONED_VERSION_CODE, versionCode)
                .putString(KEY_POSTPONED_DATE, formatLocalDate(clockMs()))
                .apply()
        }
        _isPopupVisible.value = false
    }

    fun startDownloadAndVerify(
        onVerifiedReady: (File) -> Unit = {}
    ) {
        val update = _availableUpdate.value ?: return
        val existingReady = _downloadState.value as? AppUpdateDownloadState.VerifiedReady
        if (existingReady != null && GitHubReleaseParser.verifyFileSha256(existingReady.apkFile, update.sha256)) {
            onVerifiedReady(existingReady.apkFile)
            return
        }
        if (_downloadState.value is AppUpdateDownloadState.Downloading) return

        downloadJob?.cancel()
        downloadJob = scope.launch {
            _pendingInstallAfterPermission.value = false
            _downloadState.value = AppUpdateDownloadState.Downloading(
                progress = 0f,
                bytesDownloaded = 0L,
                totalBytes = -1L
            )

            val updatesDir = File(appContext.cacheDir, "app_updates")
            if (!updatesDir.exists()) {
                updatesDir.mkdirs()
            } else {
                // Clean old cached update files
                updatesDir.listFiles()?.forEach { oldFile ->
                    if (oldFile.name != "ku_live_v${update.versionCode}.apk") {
                        try {
                            oldFile.delete()
                        } catch (_: Throwable) {}
                    }
                }
            }

            val targetApk = File(updatesDir, "ku_live_v${update.versionCode}.apk")
            if (targetApk.isFile && GitHubReleaseParser.verifyFileSha256(targetApk, update.sha256)) {
                _downloadState.value = AppUpdateDownloadState.VerifiedReady(targetApk)
                withContext(Dispatchers.Main) {
                    onVerifiedReady(targetApk)
                }
                return@launch
            }

            val tempFile = File(updatesDir, "ku_live_v${update.versionCode}.apk.tmp")
            try {
                if (tempFile.exists()) tempFile.delete()
                if (targetApk.exists()) targetApk.delete()

                val downloadedOk = downloadFileWithRedirects(
                    initialUrl = update.apkDownloadUrl,
                    destFile = tempFile
                ) { downloaded, total ->
                    val progress = if (total > 0L) {
                        (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    } else {
                        null
                    }
                    _downloadState.value = AppUpdateDownloadState.Downloading(
                        progress = progress,
                        bytesDownloaded = downloaded,
                        totalBytes = total
                    )
                }

                if (!isActive) {
                    try { tempFile.delete() } catch (_: Throwable) {}
                    return@launch
                }

                if (!downloadedOk || !tempFile.isFile || tempFile.length() <= 0L) {
                    try { tempFile.delete() } catch (_: Throwable) {}
                    _downloadState.value = AppUpdateDownloadState.Error("Download failed, try again")
                    return@launch
                }

                if (!GitHubReleaseParser.verifyFileSha256(tempFile, update.sha256)) {
                    try { tempFile.delete() } catch (_: Throwable) {}
                    try { targetApk.delete() } catch (_: Throwable) {}
                    _downloadState.value = AppUpdateDownloadState.Error(
                        GitHubReleaseParser.CORRUPTED_UPDATE_MESSAGE
                    )
                    return@launch
                }

                if (!tempFile.renameTo(targetApk)) {
                    tempFile.copyTo(targetApk, overwrite = true)
                    tempFile.delete()
                }

                _downloadState.value = AppUpdateDownloadState.VerifiedReady(targetApk)
                withContext(Dispatchers.Main) {
                    onVerifiedReady(targetApk)
                }
            } catch (ce: CancellationException) {
                try { tempFile.delete() } catch (_: Throwable) {}
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "APK download failed silently: ${t.message}")
                try { tempFile.delete() } catch (_: Throwable) {}
                try { targetApk.delete() } catch (_: Throwable) {}
                _downloadState.value = AppUpdateDownloadState.Error("Download failed, try again")
            }
        }
    }

    fun canInstallPackages(context: Context = appContext): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
    }

    fun launchInstallIfAllowed(
        context: Context,
        isStreamActive: Boolean
    ): InstallLaunchOutcome {
        if (isStreamActive) {
            _pendingInstallAfterLive.value = true
            return InstallLaunchOutcome.DEFERRED_WHILE_LIVE
        }
        val readyState = _downloadState.value as? AppUpdateDownloadState.VerifiedReady
        val apkFile = readyState?.apkFile
        if (apkFile == null || !apkFile.isFile) {
            return InstallLaunchOutcome.FILE_MISSING
        }
        val update = _availableUpdate.value
        if (update != null && !GitHubReleaseParser.verifyFileSha256(apkFile, update.sha256)) {
            try { apkFile.delete() } catch (_: Throwable) {}
            _downloadState.value = AppUpdateDownloadState.Error(
                GitHubReleaseParser.CORRUPTED_UPDATE_MESSAGE
            )
            return InstallLaunchOutcome.FILE_MISSING
        }

        if (!canInstallPackages(context)) {
            _pendingInstallAfterPermission.value = true
            return InstallLaunchOutcome.NEEDS_UNKNOWN_APP_PERMISSION
        }

        _pendingInstallAfterPermission.value = false
        _pendingInstallAfterLive.value = false

        return try {
            val authority = "${context.packageName}.fileprovider"
            val apkUri: Uri = FileProvider.getUriForFile(context, authority, apkFile)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(installIntent)
            InstallLaunchOutcome.LAUNCHED
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to launch package installer: ${t.message}")
            InstallLaunchOutcome.FAILED
        }
    }

    fun clearPendingInstallAfterPermission() {
        _pendingInstallAfterPermission.value = false
    }

    internal fun isPostponedForToday(versionCode: Int): Boolean {
        val postponedVersion = prefs.getInt(KEY_POSTPONED_VERSION_CODE, -1)
        if (postponedVersion <= 0 || postponedVersion != versionCode) {
            return false
        }
        val storedDate = prefs.getString(KEY_POSTPONED_DATE, null)?.trim() ?: return false
        if (!DATE_FORMAT_REGEX.matches(storedDate)) {
            return false
        }
        return storedDate == formatLocalDate(clockMs())
    }

    private fun clearPostponedDismissal() {
        prefs.edit()
            .remove(KEY_POSTPONED_VERSION_CODE)
            .remove(KEY_POSTPONED_DATE)
            .apply()
    }

    private fun formatLocalDate(epochMs: Long): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        formatter.timeZone = TimeZone.getDefault()
        return formatter.format(Date(epochMs))
    }

    internal fun resetStateForTesting() {
        checkGeneration++
        checkMutex = Mutex()
        lastForegroundCheckStartedAtMs = -1L
        dismissedVersionInSession = null
        deferredPopupUntilLiveEnds = false
        wasStreamActive = false
        downloadJob?.cancel()
        downloadJob = null
        _availableUpdate.value = null
        _downloadState.value = AppUpdateDownloadState.Idle
        _isPopupVisible.value = false
        _pendingInstallAfterPermission.value = false
        _pendingInstallAfterLive.value = false
        releaseFetcherOverride = null
        clockMs = { System.currentTimeMillis() }
        prefs.edit().clear().commit()
    }

    private fun fetchLatestReleaseResult(includePrereleases: Boolean): ReleaseFetchResult {
        val override = releaseFetcherOverride
        if (override != null) {
            return try {
                override(includePrereleases)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                ReleaseFetchResult.NetworkOrHttpFailure
            }
        }
        var connection: HttpURLConnection? = null
        return try {
            val endpoint = if (includePrereleases) {
                GitHubReleaseParser.RELEASES_LIST_API_URL
            } else {
                GitHubReleaseParser.LATEST_RELEASE_API_URL
            }
            val url = URL(endpoint)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "KU-LIVE-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                return ReleaseFetchResult.NetworkOrHttpFailure
            }
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = if (includePrereleases) {
                GitHubReleaseParser.parseLatestIncludingPrereleasesJson(body)
            } else {
                GitHubReleaseParser.parseLatestReleaseJson(body)
            }
            ReleaseFetchResult.Success(parsed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ReleaseFetchResult.NetworkOrHttpFailure
        } finally {
            try {
                connection?.disconnect()
            } catch (_: Throwable) {}
        }
    }

    private suspend fun downloadFileWithRedirects(
        initialUrl: String,
        destFile: File,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): Boolean {
        var currentUrl = initialUrl
        var redirects = 0
        while (redirects <= MAX_REDIRECTS) {
            var connection: HttpURLConnection? = null
            try {
                if (!currentUrl.startsWith("https://", ignoreCase = true)) {
                    return false
                }
                connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    setRequestProperty("Accept", "application/octet-stream")
                    setRequestProperty("User-Agent", "KU-LIVE-Android/${BuildConfig.VERSION_NAME}")
                }
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")?.trim() ?: return false
                    currentUrl = URL(URL(currentUrl), location).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    return false
                }
                val totalBytes = connection.contentLengthLong
                var downloadedBytes = 0L
                val buffer = ByteArray(16 * 1024)
                BufferedInputStream(connection.inputStream).use { input ->
                    FileOutputStream(destFile).use { output ->
                        while (true) {
                            if (!scope.isActive) return false
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloadedBytes += read
                            onProgress(downloadedBytes, totalBytes)
                        }
                        output.flush()
                    }
                }
                return true
            } finally {
                try {
                    connection?.disconnect()
                } catch (_: Throwable) {}
            }
        }
        return false
    }

    internal fun shouldNotifyForVersion(versionCode: Int): Boolean {
        val lastNotified = prefs.getInt(KEY_LAST_NOTIFIED_VERSION_CODE, -1)
        return versionCode > BuildConfig.VERSION_CODE && versionCode > lastNotified
    }

    internal fun markVersionNotified(versionCode: Int) {
        prefs.edit().putInt(KEY_LAST_NOTIFIED_VERSION_CODE, versionCode).apply()
    }

    private fun maybeShowUpdateNotification(info: AppUpdateInfo) {
        if (!shouldNotifyForVersion(info.versionCode)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        try {
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "App Updates",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Notifies when a new KU LIVE app version is available"
                }
                nm.createNotificationChannel(channel)
            }

            val openHomeIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(MainActivity.EXTRA_OPEN_HOME_FOR_UPDATE, true)
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pendingIntent = PendingIntent.getActivity(
                appContext,
                NOTIFICATION_ID,
                openHomeIntent,
                pendingFlags
            )

            val versionLabel = if (info.isPrerelease) {
                "${info.versionName} Beta"
            } else {
                info.versionName
            }
            val notification = NotificationCompat.Builder(appContext, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle("Update your app")
                .setContentText("Version $versionLabel is ready to install.")
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(pendingIntent)
                .build()

            nm.notify(NOTIFICATION_ID, notification)
            markVersionNotified(info.versionCode)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to show update notification: ${t.message}")
        }
    }
}
