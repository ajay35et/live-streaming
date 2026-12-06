package com.zerolag.livestudio.update

import android.content.Context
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
import kotlinx.coroutines.withContext

class UpdateManager private constructor(context: Context) {

    companion object {
        @Volatile
        private var instance: UpdateManager? = null

        fun getInstance(context: Context): UpdateManager {
            return instance ?: synchronized(this) {
                instance ?: UpdateManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _availableUpdate = MutableStateFlow<UpdateInfo?>(null)
    val availableUpdate: StateFlow<UpdateInfo?> = _availableUpdate.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Int?>(null)
    val downloadProgress: StateFlow<Int?> = _downloadProgress.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    @Volatile
    private var dismissedVersionCode: Int? = null

    @Volatile
    private var pendingInstallInfo: UpdateInfo? = null

    private var checkJob: Job? = null
    private var downloadJob: Job? = null

    fun checkNow() {
        if (checkJob?.isActive == true) return
        checkJob = scope.launch {
            val latest = UpdateChecker.checkLatestRelease()
            if (latest != null && dismissedVersionCode != latest.versionCode) {
                _availableUpdate.value = latest
            } else if (latest == null) {
                _availableUpdate.value = null
            }
        }
    }

    fun startDownloadAndInstall(context: Context = appContext) {
        val info = _availableUpdate.value ?: return
        if (downloadJob?.isActive == true) return

        downloadJob = scope.launch {
            _errorMessage.value = null
            _downloadProgress.value = 0
            try {
                val result = UpdateInstaller.downloadAndVerify(
                    context = appContext,
                    updateInfo = info,
                    onProgress = { pct -> _downloadProgress.value = pct },
                    isCancelled = { !isActive }
                )
                when (result) {
                    is DownloadResult.Success -> {
                        _downloadProgress.value = null
                        val installOutcome = withContext(Dispatchers.Main) {
                            UpdateInstaller.installOrRequestPermission(context, result.apkFile)
                        }
                        when (installOutcome) {
                            InstallResult.OPENED_UNKNOWN_SOURCES_SETTINGS -> {
                                pendingInstallInfo = info
                            }
                            InstallResult.LAUNCHED -> {
                                pendingInstallInfo = null
                            }
                            InstallResult.FAILED -> {
                                pendingInstallInfo = null
                                _errorMessage.value = "Unable to start installer"
                            }
                        }
                    }
                    is DownloadResult.Error -> {
                        _downloadProgress.value = null
                        _errorMessage.value = result.message
                    }
                }
            } catch (ce: CancellationException) {
                _downloadProgress.value = null
                throw ce
            } catch (_: Throwable) {
                _downloadProgress.value = null
                _errorMessage.value = "Download failed, try again"
            }
        }
    }

    fun continuePendingInstall(context: Context = appContext) {
        val info = pendingInstallInfo ?: return
        if (!UpdateInstaller.canRequestPackageInstalls(context)) return

        scope.launch {
            val verifiedFile = UpdateInstaller.verifyExistingApk(appContext, info.sha256)
            if (verifiedFile == null) {
                pendingInstallInfo = null
                _errorMessage.value = UpdateInstaller.CORRUPTED_ERROR_MESSAGE
                return@launch
            }
            val outcome = withContext(Dispatchers.Main) {
                UpdateInstaller.installOrRequestPermission(context, verifiedFile)
            }
            if (outcome == InstallResult.LAUNCHED) {
                pendingInstallInfo = null
            } else if (outcome == InstallResult.FAILED) {
                pendingInstallInfo = null
                _errorMessage.value = "Unable to start installer"
            }
        }
    }

    fun dismissForSession() {
        downloadJob?.cancel()
        downloadJob = null
        pendingInstallInfo = null
        dismissedVersionCode = _availableUpdate.value?.versionCode
        _downloadProgress.value = null
        _errorMessage.value = null
        _availableUpdate.value = null
    }
}
