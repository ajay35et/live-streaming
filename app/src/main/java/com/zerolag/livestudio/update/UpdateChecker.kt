package com.zerolag.livestudio.update

import com.example.BuildConfig
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

object UpdateChecker {
    private const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/ajay35et/live-streaming/releases/latest"
    private const val TIMEOUT_MS = 10_000

    private val VERSION_CODE_REGEX = Regex("""(?im)^\s*versionCode\s*:\s*(\d+)\s*$""")
    private val VERSION_NAME_REGEX = Regex("""(?im)^\s*versionName\s*:\s*([^\r\n]+?)\s*$""")
    private val SHA256_REGEX = Regex("""(?im)^\s*sha256\s*:\s*([a-fA-F0-9]{64})\s*$""")
    private val WHATS_NEW_REGEX = Regex("""(?is)What's new\s*:\s*(.*)$""")

    fun checkLatestRelease(): UpdateInfo? {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(LATEST_RELEASE_URL)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "KU-LIVE-Android/${BuildConfig.VERSION_NAME}")
            }
            if (connection.responseCode !in 200..299) {
                return null
            }
            val responseText = connection.inputStream
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            parseReleaseJson(responseText)
        } catch (_: Throwable) {
            null
        } finally {
            try {
                connection?.disconnect()
            } catch (_: Throwable) {}
        }
    }

    internal fun parseReleaseJson(json: String): UpdateInfo? {
        return try {
            val root = JSONObject(json)
            if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) {
                return null
            }
            val body = root.optString("body", "")
            val versionCode = VERSION_CODE_REGEX.find(body)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: return null
            if (versionCode <= BuildConfig.VERSION_CODE) {
                return null
            }

            val sha256 = SHA256_REGEX.find(body)
                ?.groupValues?.getOrNull(1)?.lowercase(Locale.US)
                ?: return null

            val tagVersion = root.optString("tag_name", "")
                .trim()
                .removePrefix("v")
                .removePrefix("V")
            val versionName = VERSION_NAME_REGEX.find(body)
                ?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: tagVersion.ifBlank { versionCode.toString() }

            val notes = WHATS_NEW_REGEX.find(body)
                ?.groupValues?.getOrNull(1)
                ?.trim()
                .orEmpty()

            val assets = root.optJSONArray("assets") ?: return null
            var apkUrl: String? = null
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "").trim()
                val downloadUrl = asset.optString("browser_download_url", "").trim()
                if (name.endsWith(".apk", ignoreCase = true) && downloadUrl.isNotEmpty()) {
                    apkUrl = downloadUrl
                    break
                }
            }
            if (apkUrl.isNullOrBlank()) {
                return null
            }

            UpdateInfo(
                versionCode = versionCode,
                versionName = versionName,
                sha256 = sha256,
                apkUrl = apkUrl,
                notes = notes
            )
        } catch (_: Throwable) {
            null
        }
    }
}
