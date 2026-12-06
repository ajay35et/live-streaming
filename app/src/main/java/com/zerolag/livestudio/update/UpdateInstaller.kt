package com.zerolag.livestudio.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.BuildConfig
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

sealed interface DownloadResult {
    data class Success(val apkFile: File) : DownloadResult
    data class Error(val message: String) : DownloadResult
}

enum class InstallResult {
    LAUNCHED,
    OPENED_UNKNOWN_SOURCES_SETTINGS,
    FAILED
}

object UpdateInstaller {
    const val CORRUPTED_ERROR_MESSAGE = "Update corrupted, try again"
    private const val UPDATES_DIR_NAME = "updates"
    private const val APK_FILE_NAME = "KU-LIVE.apk"
    private const val TIMEOUT_MS = 15_000
    private const val MAX_REDIRECTS = 5

    fun getTargetApkFile(context: Context): File {
        val dir = File(context.applicationContext.cacheDir, UPDATES_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return File(dir, APK_FILE_NAME)
    }

    fun downloadAndVerify(
        context: Context,
        updateInfo: UpdateInfo,
        onProgress: (Int) -> Unit,
        isCancelled: () -> Boolean = { false }
    ): DownloadResult {
        val updatesDir = File(context.applicationContext.cacheDir, UPDATES_DIR_NAME)
        if (!updatesDir.exists()) {
            updatesDir.mkdirs()
        }
        val apkFile = File(updatesDir, APK_FILE_NAME)
        if (apkFile.exists()) {
            apkFile.delete()
        }

        return try {
            onProgress(0)
            val downloaded = downloadWithRedirects(
                initialUrl = updateInfo.apkUrl,
                destFile = apkFile,
                onProgress = onProgress,
                isCancelled = isCancelled
            )
            if (!downloaded || !apkFile.isFile || apkFile.length() <= 0L) {
                apkFile.delete()
                return DownloadResult.Error("Download failed, try again")
            }

            val actualHash = computeSha256(apkFile)
            if (!actualHash.equals(updateInfo.sha256.trim(), ignoreCase = true)) {
                apkFile.delete()
                return DownloadResult.Error(CORRUPTED_ERROR_MESSAGE)
            }

            onProgress(100)
            DownloadResult.Success(apkFile)
        } catch (_: Throwable) {
            try {
                if (apkFile.exists()) apkFile.delete()
            } catch (_: Throwable) {}
            DownloadResult.Error("Download failed, try again")
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
    }

    fun verifyExistingApk(context: Context, expectedSha256: String): File? {
        val apkFile = getTargetApkFile(context)
        if (!apkFile.isFile || apkFile.length() <= 0L) return null
        return try {
            if (computeSha256(apkFile).equals(expectedSha256.trim(), ignoreCase = true)) {
                apkFile
            } else {
                apkFile.delete()
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun installOrRequestPermission(context: Context, apkFile: File): InstallResult {
        if (!canRequestPackageInstalls(context)) {
            return if (openUnknownAppSourcesSettings(context)) {
                InstallResult.OPENED_UNKNOWN_SOURCES_SETTINGS
            } else {
                InstallResult.FAILED
            }
        }

        return try {
            val authority = "${context.packageName}.fileprovider"
            val contentUri = FileProvider.getUriForFile(context, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
            InstallResult.LAUNCHED
        } catch (_: Throwable) {
            InstallResult.FAILED
        }
    }

    private fun openUnknownAppSourcesSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return try {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            try {
                val fallbackIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    if (context !is Activity) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                context.startActivity(fallbackIntent)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    private fun downloadWithRedirects(
        initialUrl: String,
        destFile: File,
        onProgress: (Int) -> Unit,
        isCancelled: () -> Boolean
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
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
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
                var lastPercent = -1
                val buffer = ByteArray(16 * 1024)
                BufferedInputStream(connection.inputStream).use { input ->
                    FileOutputStream(destFile).use { output ->
                        while (true) {
                            if (isCancelled()) return false
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloadedBytes += read
                            if (totalBytes > 0L) {
                                val pct = ((downloadedBytes * 100L) / totalBytes)
                                    .toInt()
                                    .coerceIn(0, 100)
                                if (pct != lastPercent) {
                                    lastPercent = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        output.flush()
                    }
                }
                return !isCancelled()
            } finally {
                try {
                    connection?.disconnect()
                } catch (_: Throwable) {}
            }
        }
        return false
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte ->
            String.format(Locale.US, "%02x", byte)
        }
    }
}
