package com.zerolag.livestudio.update

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

data class AppUpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val sha256: String,
    val apkDownloadUrl: String,
    val whatsNew: String,
    val isPrerelease: Boolean = false
)

sealed interface AppUpdateDownloadState {
    data object Idle : AppUpdateDownloadState
    data class Downloading(
        val progress: Float?,
        val bytesDownloaded: Long,
        val totalBytes: Long
    ) : AppUpdateDownloadState
    data class VerifiedReady(val apkFile: File) : AppUpdateDownloadState
    data class Error(val message: String) : AppUpdateDownloadState
}

enum class InstallLaunchOutcome {
    LAUNCHED,
    NEEDS_UNKNOWN_APP_PERMISSION,
    DEFERRED_WHILE_LIVE,
    FILE_MISSING,
    FAILED
}

object GitHubReleaseParser {
    const val GITHUB_REPO = "ajay35et/live-streaming"
    const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/$GITHUB_REPO/releases/latest"
    const val RELEASES_LIST_API_URL =
        "https://api.github.com/repos/$GITHUB_REPO/releases?per_page=10"
    const val CORRUPTED_UPDATE_MESSAGE = "Update corrupted, try again"

    private val VERSION_CODE_LINE_REGEX = Regex("""(?im)^\s*versionCode\s*:\s*(\d+)\s*$""")
    private val VERSION_CODE_INLINE_REGEX = Regex("""(?i)\bversionCode\s*:\s*(\d+)""")
    private val VERSION_NAME_LINE_REGEX = Regex("""(?im)^\s*versionName\s*:\s*([^\r\n]+?)\s*$""")
    private val SHA256_LINE_REGEX = Regex("""(?im)^\s*sha256\s*:\s*([a-fA-F0-9]{64})\s*$""")
    private val SHA256_INLINE_REGEX = Regex("""(?i)\bsha256\s*:\s*([a-fA-F0-9]{64})""")
    private val METADATA_LINE_REGEX = Regex("""(?im)^\s*(versionCode|versionName|sha256)\s*:.*$""")
    private val WHATS_NEW_HEADER_REGEX = Regex("""(?im)^\s*what'?s\s+new\s*:?\s*$""")

    fun isUpdateAvailable(remoteVersionCode: Int, currentVersionCode: Int): Boolean {
        return remoteVersionCode > currentVersionCode
    }

    fun parseVersionCode(body: String): Int? {
        val match = VERSION_CODE_LINE_REGEX.find(body) ?: VERSION_CODE_INLINE_REGEX.find(body)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun parseSha256(body: String): String? {
        val match = SHA256_LINE_REGEX.find(body) ?: SHA256_INLINE_REGEX.find(body)
        return match?.groupValues?.getOrNull(1)?.lowercase(Locale.US)
    }

    fun parseVersionNameFromBody(body: String): String? {
        return VERSION_NAME_LINE_REGEX.find(body)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    fun extractWhatsNew(body: String): String {
        if (body.isBlank()) return "Bug fixes and improvements."
        val headerMatch = WHATS_NEW_HEADER_REGEX.find(body)
        val rawSection = if (headerMatch != null) {
            body.substring(headerMatch.range.last + 1)
        } else {
            val inlineHeaderIdx = body.indexOf("What's new", ignoreCase = true)
            if (inlineHeaderIdx >= 0) {
                body.substring(inlineHeaderIdx + "What's new".length).trimStart(':', ' ', '\r', '\n')
            } else {
                METADATA_LINE_REGEX.replace(body, "")
            }
        }
        val cleanedLines = rawSection
            .lines()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() && !METADATA_LINE_REGEX.matches(line)
            }
        return if (cleanedLines.isEmpty()) {
            "Bug fixes and improvements."
        } else {
            cleanedLines.joinToString("\n")
        }
    }

    fun parseLatestReleaseJson(json: String): AppUpdateInfo? {
        return try {
            val root = JSONObject(json)
            parseReleaseObject(root, allowPrerelease = false)
        } catch (_: Throwable) {
            null
        }
    }

    fun parseLatestIncludingPrereleasesJson(jsonArray: String): AppUpdateInfo? {
        return try {
            val releases = JSONArray(jsonArray)
            var best: AppUpdateInfo? = null
            for (i in 0 until releases.length()) {
                val obj = releases.optJSONObject(i) ?: continue
                val candidate = parseReleaseObject(obj, allowPrerelease = true) ?: continue
                if (best == null || candidate.versionCode > best.versionCode) {
                    best = candidate
                }
            }
            best
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseReleaseObject(root: JSONObject, allowPrerelease: Boolean): AppUpdateInfo? {
        if (root.optBoolean("draft", false)) {
            return null
        }
        val isPrerelease = root.optBoolean("prerelease", false)
        if (!allowPrerelease && isPrerelease) {
            return null
        }
        val body = root.optString("body", "")
        val versionCode = parseVersionCode(body) ?: return null
        val sha256 = parseSha256(body) ?: return null

        val assets = root.optJSONArray("assets") ?: return null
        var preferredApkUrl: String? = null
        var fallbackApkUrl: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "").trim()
            val downloadUrl = asset.optString("browser_download_url", "").trim()
            if (name.endsWith(".apk", ignoreCase = true) &&
                downloadUrl.startsWith("https://", ignoreCase = true)
            ) {
                if (name.equals("KU-LIVE.apk", ignoreCase = true)) {
                    preferredApkUrl = downloadUrl
                    break
                } else if (fallbackApkUrl == null) {
                    fallbackApkUrl = downloadUrl
                }
            }
        }
        val apkUrl = preferredApkUrl ?: fallbackApkUrl ?: return null

        val tagVersion = root.optString("tag_name", "").trim().removePrefix("v").removePrefix("V")
        val releaseName = root.optString("name", "").trim().removePrefix("v").removePrefix("V")
        val versionName = parseVersionNameFromBody(body)
            ?: tagVersion.ifBlank { releaseName.ifBlank { versionCode.toString() } }

        return AppUpdateInfo(
            versionCode = versionCode,
            versionName = versionName,
            sha256 = sha256,
            apkDownloadUrl = apkUrl,
            whatsNew = extractWhatsNew(body),
            isPrerelease = isPrerelease
        )
    }

    fun computeFileSha256(file: File): String {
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

    fun verifyFileSha256(file: File, expectedSha256: String): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        val normalizedExpected = expectedSha256.trim().lowercase(Locale.US)
        if (normalizedExpected.length != 64) return false
        return try {
            computeFileSha256(file).equals(normalizedExpected, ignoreCase = true)
        } catch (_: Throwable) {
            false
        }
    }
}
