package com.zerolag.livestudio.update

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppUpdateFeatureTest {

    @Test
    fun parseLatestReleaseJson_parsesVersionCodeSha256ApkUrlAndWhatsNew() {
        val sampleHash = "a".repeat(64)
        val json = """
            {
              "tag_name": "v1.2.3",
              "name": "v1.2.3",
              "draft": false,
              "prerelease": false,
              "body": "versionCode: 12\nversionName: 1.2.3\nsha256: $sampleHash\n\nWhat's new:\n- Streaming improvements\n- Lower latency",
              "assets": [
                {
                  "name": "notes.txt",
                  "browser_download_url": "https://github.com/ajay35et/live-streaming/releases/download/v1.2.3/notes.txt"
                },
                {
                  "name": "KU-LIVE.apk",
                  "browser_download_url": "https://github.com/ajay35et/live-streaming/releases/download/v1.2.3/KU-LIVE.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = GitHubReleaseParser.parseLatestReleaseJson(json)
        assertNotNull(parsed)
        assertEquals(12, parsed!!.versionCode)
        assertEquals("1.2.3", parsed.versionName)
        assertEquals(sampleHash, parsed.sha256)
        assertEquals(
            "https://github.com/ajay35et/live-streaming/releases/download/v1.2.3/KU-LIVE.apk",
            parsed.apkDownloadUrl
        )
        assertEquals("- Streaming improvements\n- Lower latency", parsed.whatsNew)
    }

    @Test
    fun parseLatestReleaseJson_rejectsMissingFieldsOrNonApkOrDraft() {
        val validHash = "b".repeat(64)
        assertNull(GitHubReleaseParser.parseLatestReleaseJson("not-json"))
        assertNull(
            GitHubReleaseParser.parseLatestReleaseJson(
                """{"draft":true,"body":"versionCode: 9\nsha256: $validHash","assets":[{"name":"KU-LIVE.apk","browser_download_url":"https://example.com/a.apk"}]}"""
            )
        )
        assertNull(
            GitHubReleaseParser.parseLatestReleaseJson(
                """{"body":"versionCode: 9","assets":[{"name":"KU-LIVE.apk","browser_download_url":"https://example.com/a.apk"}]}"""
            )
        )
        assertNull(
            GitHubReleaseParser.parseLatestReleaseJson(
                """{"body":"versionCode: 9\nsha256: $validHash","assets":[{"name":"KU-LIVE.zip","browser_download_url":"https://example.com/a.zip"}]}"""
            )
        )
    }

    @Test
    fun isUpdateAvailable_comparesAgainstBuildVersionCode() {
        assertFalse(GitHubReleaseParser.isUpdateAvailable(1, 1))
        assertFalse(GitHubReleaseParser.isUpdateAvailable(1, 5))
        assertTrue(GitHubReleaseParser.isUpdateAvailable(2, 1))
    }

    @Test
    fun verifyFileSha256_detectsValidAndCorruptedFiles() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFile = File(context.cacheDir, "test_update_verify.apk")
        val payload = "fake-apk-payload-bytes".toByteArray()
        tempFile.writeBytes(payload)

        val expectedHash = MessageDigest.getInstance("SHA-256")
            .digest(payload)
            .joinToString("") { "%02x".format(it) }

        assertTrue(GitHubReleaseParser.verifyFileSha256(tempFile, expectedHash))
        assertFalse(GitHubReleaseParser.verifyFileSha256(tempFile, "0".repeat(64)))

        tempFile.delete()
        assertFalse(GitHubReleaseParser.verifyFileSha256(tempFile, expectedHash))
    }

    @Test
    fun appUpdateManager_deduplicatesNotificationAndDefersDuringLive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = AppUpdateManager.getInstance(context)

        assertTrue(manager.shouldNotifyForVersion(999))
        manager.markVersionNotified(999)
        assertFalse(manager.shouldNotifyForVersion(999))
        assertTrue(manager.shouldNotifyForVersion(1000))

        // During live stream, opening popup defers rather than showing immediately
        manager.onStreamActiveChanged(true)
        manager.openPopup(isStreamActive = true)
        assertFalse(manager.isPopupVisible.value)

        // When install is requested while live, it returns DEFERRED_WHILE_LIVE
        val outcome = manager.launchInstallIfAllowed(context, isStreamActive = true)
        assertEquals(InstallLaunchOutcome.DEFERRED_WHILE_LIVE, outcome)
    }
}
