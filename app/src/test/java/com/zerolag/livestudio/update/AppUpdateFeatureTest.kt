package com.zerolag.livestudio.update

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.ui.theme.KuLiveTheme
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.ui.screens.GeneralSettingsScreen
import com.zerolag.livestudio.ui.screens.HomeDashboardScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppUpdateFeatureTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var manager: AppUpdateManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        StudioPreferences(context).saveBetaUpdatesEnabledSync(false)
        manager = AppUpdateManager.getInstance(context)
        manager.resetStateForTesting()
    }

    @After
    fun tearDown() {
        manager.resetStateForTesting()
        StudioPreferences(context).saveBetaUpdatesEnabledSync(false)
    }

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
        assertFalse(parsed.isPrerelease)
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
    fun parseLatestIncludingPrereleasesJson_picksHighestNonDraftIncludingPrerelease() {
        val hashA = "a".repeat(64)
        val hashB = "b".repeat(64)
        val hashC = "c".repeat(64)
        val jsonArray = """
            [
              {
                "tag_name": "v9.0.0-draft",
                "draft": true,
                "prerelease": true,
                "body": "versionCode: 999\nversionName: 9.0.0-draft\nsha256: $hashA",
                "assets": [{"name": "KU-LIVE.apk", "browser_download_url": "https://example.com/draft.apk"}]
              },
              {
                "tag_name": "v2.1.0-beta.1",
                "draft": false,
                "prerelease": true,
                "body": "versionCode: 25\nversionName: 2.1.0-beta.1\nsha256: $hashB\n\nWhat's new:\n- Beta audio tweak",
                "assets": [{"name": "KU-LIVE.apk", "browser_download_url": "https://example.com/beta.apk"}]
              },
              {
                "tag_name": "v2.0.0",
                "draft": false,
                "prerelease": false,
                "body": "versionCode: 20\nversionName: 2.0.0\nsha256: $hashC\n\nWhat's new:\n- Stable build",
                "assets": [{"name": "KU-LIVE.apk", "browser_download_url": "https://example.com/stable.apk"}]
              }
            ]
        """.trimIndent()

        val parsed = GitHubReleaseParser.parseLatestIncludingPrereleasesJson(jsonArray)
        assertNotNull(parsed)
        assertEquals(25, parsed!!.versionCode)
        assertEquals("2.1.0-beta.1", parsed.versionName)
        assertTrue(parsed.isPrerelease)
        assertEquals("https://example.com/beta.apk", parsed.apkDownloadUrl)
    }

    @Test
    fun isUpdateAvailable_comparesAgainstBuildVersionCode() {
        assertFalse(GitHubReleaseParser.isUpdateAvailable(1, 1))
        assertFalse(GitHubReleaseParser.isUpdateAvailable(1, 5))
        assertTrue(GitHubReleaseParser.isUpdateAvailable(2, 1))
    }

    @Test
    fun verifyFileSha256_detectsValidAndCorruptedFiles() {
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

    @Test
    fun foregroundCheck_throttlesWithinTwoMinutes_andRetriesAfterFailure() = runBlocking {
        var nowMs = 1_700_000_000_000L
        var fetchCalls = 0
        var shouldFailNext = true
        val remoteVersion = BuildConfig.VERSION_CODE + 10
        val sampleUpdate = AppUpdateInfo(
            versionCode = remoteVersion,
            versionName = "9.9.9",
            sha256 = "d".repeat(64),
            apkDownloadUrl = "https://example.com/KU-LIVE.apk",
            whatsNew = "Fixes"
        )

        manager.clockMs = { nowMs }
        manager.releaseFetcherOverride = {
            fetchCalls++
            if (shouldFailNext) {
                AppUpdateManager.ReleaseFetchResult.NetworkOrHttpFailure
            } else {
                AppUpdateManager.ReleaseFetchResult.Success(sampleUpdate)
            }
        }

        // First foreground check fails -> should NOT throttle the immediate retry
        manager.checkForUpdates(fromBackground = false, isStreamActive = false)
        assertEquals(1, fetchCalls)
        assertNull(manager.availableUpdate.value)

        // Advance only 10 seconds; retry should execute because previous failed
        nowMs += 10_000L
        shouldFailNext = false
        manager.checkForUpdates(fromBackground = false, isStreamActive = false)
        assertEquals(2, fetchCalls)
        assertEquals(remoteVersion, manager.availableUpdate.value?.versionCode)
        assertTrue(manager.isPopupVisible.value)

        // Advance 30 seconds -> throttled (< 2 minutes)
        nowMs += 30_000L
        manager.checkForUpdates(fromBackground = false, isStreamActive = false)
        assertEquals(2, fetchCalls)

        // Background worker bypasses foreground 2-minute throttle
        manager.checkForUpdates(fromBackground = true, isStreamActive = false)
        assertEquals(3, fetchCalls)

        // After 2 full minutes, foreground check executes again and does not flicker open popup
        nowMs += 90_001L
        manager.checkForUpdates(fromBackground = false, isStreamActive = false)
        assertEquals(4, fetchCalls)
        assertTrue(manager.isPopupVisible.value)
    }

    @Test
    fun dismissForLater_hidesForRestOfToday_andReopensNextCalendarDay() = runBlocking {
        val cal = Calendar.getInstance(TimeZone.getDefault()).apply {
            set(2026, Calendar.DECEMBER, 12, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        var nowMs = cal.timeInMillis
        val remoteVersion = BuildConfig.VERSION_CODE + 15
        val update = AppUpdateInfo(
            versionCode = remoteVersion,
            versionName = "3.0.0",
            sha256 = "e".repeat(64),
            apkDownloadUrl = "https://example.com/KU-LIVE.apk",
            whatsNew = "New features"
        )

        manager.clockMs = { nowMs }
        manager.releaseFetcherOverride = {
            AppUpdateManager.ReleaseFetchResult.Success(update)
        }

        // Initial check shows popup
        manager.checkForUpdates(fromBackground = false, isStreamActive = false)
        assertTrue(manager.isPopupVisible.value)

        // Click Later -> hides popup for today, keeps availableUpdate (Home banner stays visible)
        manager.dismissForLater()
        assertFalse(manager.isPopupVisible.value)
        assertEquals(remoteVersion, manager.availableUpdate.value?.versionCode)
        assertTrue(manager.isPostponedForToday(remoteVersion))

        // Re-check same day 5 minutes later -> stays hidden
        nowMs += 5 * 60_000L
        manager.checkForUpdates(fromBackground = false, isStreamActive = false)
        assertFalse(manager.isPopupVisible.value)
        assertEquals(remoteVersion, manager.availableUpdate.value?.versionCode)

        // Tapping Home banner still opens popup manually on same day
        manager.openPopup(isStreamActive = false)
        assertTrue(manager.isPopupVisible.value)
        manager.dismissForLater()
        assertFalse(manager.isPopupVisible.value)

        // Next calendar day -> foreground check opens popup automatically again
        cal.add(Calendar.DAY_OF_YEAR, 1)
        nowMs = cal.timeInMillis
        assertFalse(manager.isPostponedForToday(remoteVersion))
        manager.checkForUpdates(fromBackground = false, isStreamActive = false)
        assertTrue(manager.isPopupVisible.value)

        // When installed app is already up to date, postponed values are cleared
        manager.dismissForLater()
        assertTrue(manager.isPostponedForToday(remoteVersion))
        nowMs += 5 * 60_000L
        manager.releaseFetcherOverride = {
            AppUpdateManager.ReleaseFetchResult.Success(
                update.copy(versionCode = BuildConfig.VERSION_CODE)
            )
        }
        manager.checkForUpdates(fromBackground = false, isStreamActive = false)
        assertNull(manager.availableUpdate.value)
        assertFalse(manager.isPopupVisible.value)
        assertFalse(manager.isPostponedForToday(remoteVersion))
    }

    @Test
    fun betaPreference_routesCorrectEndpoint_andNeverDowngrades() = runBlocking {
        val stableVersion = BuildConfig.VERSION_CODE + 5
        val betaVersion = BuildConfig.VERSION_CODE + 8
        val stableUpdate = AppUpdateInfo(
            versionCode = stableVersion,
            versionName = "4.0.0",
            sha256 = "f".repeat(64),
            apkDownloadUrl = "https://example.com/stable.apk",
            whatsNew = "Stable",
            isPrerelease = false
        )
        val betaUpdate = AppUpdateInfo(
            versionCode = betaVersion,
            versionName = "4.1.0-beta.1",
            sha256 = "1".repeat(64),
            apkDownloadUrl = "https://example.com/beta.apk",
            whatsNew = "Beta",
            isPrerelease = true
        )

        var lastIncludePrereleases: Boolean? = null
        manager.releaseFetcherOverride = { includePrereleases ->
            lastIncludePrereleases = includePrereleases
            val chosen = if (includePrereleases) betaUpdate else stableUpdate
            AppUpdateManager.ReleaseFetchResult.Success(chosen)
        }

        // Default is OFF
        assertFalse(StudioPreferences(context).isBetaUpdatesEnabledSync())
        manager.checkForUpdates(fromBackground = false, isStreamActive = false)
        assertEquals(false, lastIncludePrereleases)
        assertEquals(stableVersion, manager.availableUpdate.value?.versionCode)
        assertFalse(manager.availableUpdate.value?.isPrerelease == true)

        // Toggle Beta ON and clear/re-check immediately with force = true
        StudioPreferences(context).saveBetaUpdatesEnabledSync(true)
        assertTrue(StudioPreferences(context).isBetaUpdatesEnabledSync())
        manager.checkForUpdates(fromBackground = false, isStreamActive = false, force = true)
        assertEquals(true, lastIncludePrereleases)
        assertEquals(betaVersion, manager.availableUpdate.value?.versionCode)
        assertTrue(manager.availableUpdate.value?.isPrerelease == true)

        // Older beta release below installed BuildConfig.VERSION_CODE must never downgrade
        manager.releaseFetcherOverride = {
            AppUpdateManager.ReleaseFetchResult.Success(
                betaUpdate.copy(versionCode = BuildConfig.VERSION_CODE - 1)
            )
        }
        val downgradeCheck = manager.checkForUpdates(fromBackground = false, isStreamActive = false, force = true)
        assertNull(downgradeCheck)
        assertNull(manager.availableUpdate.value)
    }

    @Test
    fun homeUpdateBanner_reflectsBetaOrNormalUpdateLabel() {
        var isBeta by mutableStateOf(false)
        composeRule.setContent {
            KuLiveTheme {
                HomeDashboardScreen(
                    streamState = StreamState.IDLE,
                    selectedProfile = null,
                    isLoading = false,
                    hasAvailableUpdate = true,
                    isBetaUpdate = isBeta,
                    onNavigate = {},
                    onStartLiveClick = {},
                    onStopLiveClick = {}
                )
            }
        }
        composeRule.onNodeWithText("New update available").assertIsDisplayed()

        isBeta = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("New beta update available").assertIsDisplayed()
    }

    @Test
    fun generalSettings_betaUpdatesToggle_defaultsOffAndTriggersImmediateCheck() {
        val checkLatch = CountDownLatch(1)
        var capturedIncludePrereleases: Boolean? = null
        manager.releaseFetcherOverride = { includePrereleases ->
            capturedIncludePrereleases = includePrereleases
            checkLatch.countDown()
            AppUpdateManager.ReleaseFetchResult.Success(null)
        }

        composeRule.setContent {
            KuLiveTheme {
                GeneralSettingsScreen(
                    isLoading = false,
                    onNavigate = {}
                )
            }
        }

        composeRule.onNodeWithTag("general_settings_list").performScrollToKey("beta_updates")
        composeRule.onNodeWithTag("beta_updates_switch_card").assertIsDisplayed()
        composeRule.onNodeWithText("Beta updates").assertIsDisplayed()
        composeRule.onNodeWithText("Also get pre-release builds. They may be less stable.").assertIsDisplayed()
        composeRule.onNodeWithTag("beta_updates_switch").assertIsOff().performClick()

        composeRule.waitForIdle()
        assertTrue(checkLatch.await(3, TimeUnit.SECONDS))
        assertEquals(true, capturedIncludePrereleases)
        assertTrue(StudioPreferences(context).isBetaUpdatesEnabledSync())
        composeRule.onNodeWithTag("beta_updates_switch").assertIsOn()
    }

    @Test
    fun checkForUpdates_preservesPopupAndAvailableUpdateWhileDownloading() = runBlocking {
        val currentRemote = BuildConfig.VERSION_CODE + 12
        val newerRemote = BuildConfig.VERSION_CODE + 20
        val initialUpdate = AppUpdateInfo(
            versionCode = currentRemote,
            versionName = "5.0.0",
            sha256 = "a".repeat(64),
            apkDownloadUrl = "https://example.com/v5.apk",
            whatsNew = "v5"
        )
        val newerUpdate = initialUpdate.copy(
            versionCode = newerRemote,
            versionName = "5.1.0",
            apkDownloadUrl = "https://example.com/v5_1.apk"
        )

        var offerNewer = false
        manager.releaseFetcherOverride = {
            AppUpdateManager.ReleaseFetchResult.Success(if (offerNewer) newerUpdate else initialUpdate)
        }
        manager.checkForUpdates(fromBackground = false, isStreamActive = false)
        assertTrue(manager.isPopupVisible.value)

        val dlField = AppUpdateManager::class.java.getDeclaredField("_downloadState")
        dlField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val dlFlow = dlField.get(manager) as kotlinx.coroutines.flow.MutableStateFlow<AppUpdateDownloadState>
        dlFlow.value = AppUpdateDownloadState.Downloading(
            progress = 0.4f,
            bytesDownloaded = 40L,
            totalBytes = 100L
        )

        offerNewer = true
        manager.checkForUpdates(fromBackground = false, isStreamActive = false, force = true)
        assertEquals(currentRemote, manager.availableUpdate.value?.versionCode)
        assertTrue(manager.isPopupVisible.value)
        assertTrue(manager.downloadState.value is AppUpdateDownloadState.Downloading)
    }
}

