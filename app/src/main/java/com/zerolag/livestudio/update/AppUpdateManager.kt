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

class AppUpdateManager private constructor(context: Context) {

    companion object {
        private const val TAG = "AppUpdateManager"
        private const val PREFS_NAME = "ku_live_app_update_prefs"
        private const val KEY_LAST_NOTIFIED_VERSION_CODE = "last_notified_version_code"

        const val NOTIFICATION_CHANNEL_ID = "ku_live_app_updates"
        const val NOTIFICATION_ID = 9901
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val MAX_REDIRECTS = 5

        @Volatile
        private var instance: AppUpdateManager? = null

        fun getInstance(context: Context): AppUpdateManager {
            return instance ?: synchronized(this) {
                instance ?: AppUpdateManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkMutex = Mutex()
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

    @Volatile
    private var dismissedVersionInSession: Int? = null

    @Volatile
    private var deferredPopupUntilLiveEnds: Boolean = false

    @Volatile
    private var wasStreamActive: Boolean = false

    private var downloadJob: Job? = null

    fun checkNow(
        isStreamActive: Boolean =
            com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
                .getExistingInstanceOrNull()?.isSessionLive() == true
    ) {
        checkForUpdatesAsync(fromBackground = false, isStreamActive = isStreamActive)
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

    fun checkForUpdatesAsync(fromBackground: Boolean = false, isStreamActive: Boolean = false) {
        scope.launch {
            checkForUpdates(fromBackground = fromBackground, isStreamActive = isStreamActive)
        }
    }

    suspend fun checkForUpdates(
        fromBackground: Boolean,
        isStreamActive: Boolean
    ): AppUpdateInfo? = checkMutex.withLock {
        val fetched = fetchLatestReleaseSafely() ?: return@withLock _availableUpdate.value
        if (!GitHubReleaseParser.isUpdateAvailable(fetched.versionCode, BuildConfig.VERSION_CODE)) {
            if (_availableUpdate.value != null) {
                _availableUpdate.value = null
                _isPopupVisible.value = false
            }
            return@withLock null
        }

        _availableUpdate.value = fetched

        // If a newer version arrived after user dismissed an older version, reset dismissal
        if (dismissedVersionInSession != null && dismissedVersionInSession != fetched.versionCode) {
            dismissedVersionInSession = null
        }

        if (isStreamActive) {
            deferredPopupUntilLiveEnds = true
            _isPopupVisible.value = false
        } else {
            maybeShowUpdateNotification(fetched)
            if (!fromBackground && dismissedVersionInSession != fetched.versionCode) {
                _isPopupVisible.value = true
            }
        }
        return@withLock fetched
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
        dismissedVersionInSession = _availableUpdate.value?.versionCode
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

    private fun fetchLatestReleaseSafely(): AppUpdateInfo? {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(GitHubReleaseParser.LATEST_RELEASE_API_URL)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "KU-LIVE-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                return null
            }
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            GitHubReleaseParser.parseLatestReleaseJson(body)
        } catch (_: Throwable) {
            null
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

            val notification = NotificationCompat.Builder(appContext, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle("Update your app")
                .setContentText("Version ${info.versionName} is ready to install.")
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
