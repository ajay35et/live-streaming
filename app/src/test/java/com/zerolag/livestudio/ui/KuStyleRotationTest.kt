package com.zerolag.livestudio.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.graphics.Color
import com.example.ui.theme.KuAmoledBackground
import com.example.ui.theme.KuDarkBackground
import com.example.ui.theme.KuLiveTheme
import com.example.ui.theme.KuStyle
import com.example.ui.theme.KuTheme
import com.example.ui.theme.KuThemeMode
import com.example.ui.theme.KuTrendyLightBg
import com.example.ui.theme.KuTrendyLightText
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.service.buildRemoteControlHtml
import com.zerolag.livestudio.ui.components.KuUpdateDialog
import com.zerolag.livestudio.ui.screens.GeneralSettingsScreen
import com.zerolag.livestudio.ui.screens.HomeDashboardScreen
import com.zerolag.livestudio.ui.theme.KuStyleRotation
import com.zerolag.livestudio.update.AppUpdateDownloadState
import com.zerolag.livestudio.update.AppUpdateInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KuStyleRotationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun kuStyleFromString_parsesValidAndFallsBackToDefault() {
        assertEquals(KuStyle.FRESH, KuStyle.DEFAULT_APP_STYLE)
        assertEquals(KuStyle.DEFAULT_APP_STYLE, KuStyle.fromString(null))
        assertEquals(KuStyle.DEFAULT_APP_STYLE, KuStyle.fromString(""))
        assertEquals(KuStyle.DEFAULT_APP_STYLE, KuStyle.fromString("unknown"))
        assertEquals(KuStyle.DEFAULT, KuStyle.fromString("DEFAULT"))
        assertEquals(KuStyle.COLOURFUL, KuStyle.fromString("COLOURFUL"))
        assertEquals(KuStyle.COLOURFUL, KuStyle.fromString("colourful"))
        assertEquals(KuStyle.FRESH, KuStyle.fromString("FRESH"))
        assertEquals(KuStyle.FRESH, KuStyle.fromString("fresh"))
        assertEquals(KuStyle.TRENDY, KuStyle.fromString("TRENDY"))
        assertEquals(KuStyle.TRENDY, KuStyle.fromString("trendy"))
    }

    @Test
    fun periodKey_formatsHalfMonthBoundariesCorrectly() {
        assertEquals("2026-01-H1", KuStyleRotation.periodKey(2026, 1, 1))
        assertEquals("2026-01-H1", KuStyleRotation.periodKey(2026, 1, 15))
        assertEquals("2026-01-H2", KuStyleRotation.periodKey(2026, 1, 16))
        assertEquals("2024-02-H2", KuStyleRotation.periodKey(2024, 2, 29))
        assertEquals("2026-12-H1", KuStyleRotation.periodKey(2026, 12, 15))
        assertEquals("2026-12-H2", KuStyleRotation.periodKey(2026, 12, 16))
        assertEquals("2026-12-H2", KuStyleRotation.periodKey(2026, 12, 31))
    }

    @Test
    fun nextPeriodDateLabel_calculates16thForH1AndNextMonth1stForH2() {
        val tz = TimeZone.getTimeZone("UTC")
        val h1Cal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.MARCH, 10, 12, 0, 0)
        }
        val h1Label = KuStyleRotation.nextPeriodDateLabel(h1Cal.timeInMillis, tz)
        assertTrue("Expected 16 in H1 next label, got: $h1Label", h1Label.contains("16"))

        val h2Cal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 20, 12, 0, 0)
        }
        val h2Label = KuStyleRotation.nextPeriodDateLabel(h2Cal.timeInMillis, tz)
        assertTrue("Expected 1 in H2 next label, got: $h2Label", h2Label.contains("1"))
    }

    @Test
    fun nextStyle_neverEqualsCurrentStyle() {
        val rng = Random(42)
        KuStyle.entries.forEach { current ->
            val seen = mutableSetOf<KuStyle>()
            repeat(30) {
                val picked = KuStyleRotation.nextStyle(current, rng)
                assertNotEquals(current, picked)
                seen += picked
            }
            assertEquals("Expected all other styles to be reachable from $current", KuStyle.entries.size - 1, seen.size)
        }
    }

    @Test
    fun decide_coversDisabledFirstEnableSamePeriodNewPeriodAndLiveGuard() {
        val disabled = KuStyleRotation.decide(
            enabled = false,
            currentStyle = KuStyle.DEFAULT,
            lastPeriod = "2026-01-H1",
            todayPeriod = "2026-01-H2",
            isStreamLive = false
        )
        assertFalse(disabled.styleChanged)
        assertFalse(disabled.periodUpdated)
        assertEquals(KuStyle.DEFAULT, disabled.newStyle)

        val firstEnable = KuStyleRotation.decide(
            enabled = true,
            currentStyle = KuStyle.DEFAULT,
            lastPeriod = "",
            todayPeriod = "2026-03-H1",
            isStreamLive = false
        )
        assertFalse(firstEnable.styleChanged)
        assertTrue(firstEnable.periodUpdated)
        assertEquals(KuStyle.DEFAULT, firstEnable.newStyle)
        assertEquals("2026-03-H1", firstEnable.newLastPeriod)

        val samePeriod = KuStyleRotation.decide(
            enabled = true,
            currentStyle = KuStyle.COLOURFUL,
            lastPeriod = "2026-03-H1",
            todayPeriod = "2026-03-H1",
            isStreamLive = false
        )
        assertFalse(samePeriod.styleChanged)
        assertFalse(samePeriod.periodUpdated)
        assertEquals(KuStyle.COLOURFUL, samePeriod.newStyle)

        val whileLive = KuStyleRotation.decide(
            enabled = true,
            currentStyle = KuStyle.DEFAULT,
            lastPeriod = "2026-03-H1",
            todayPeriod = "2026-03-H2",
            isStreamLive = true
        )
        assertFalse(whileLive.styleChanged)
        assertFalse(whileLive.periodUpdated)
        assertEquals("2026-03-H1", whileLive.newLastPeriod)

        val newPeriod = KuStyleRotation.decide(
            enabled = true,
            currentStyle = KuStyle.DEFAULT,
            lastPeriod = "2026-03-H1",
            todayPeriod = "2026-03-H2",
            isStreamLive = false,
            random = Random(7)
        )
        assertTrue(newPeriod.styleChanged)
        assertTrue(newPeriod.periodUpdated)
        assertNotEquals(KuStyle.DEFAULT, newPeriod.newStyle)
        assertEquals("2026-03-H2", newPeriod.newLastPeriod)
    }

    @Test
    fun preferencesAndMaybeRotate_persistDefaultsAndSkipWhileLive() = runBlocking {
        val prefs = StudioPreferences(context)
        assertEquals(KuStyle.DEFAULT_APP_STYLE, prefs.getUiStyleSync())
        assertEquals(KuStyle.DEFAULT_APP_STYLE, prefs.uiStyle.first())
        assertFalse(prefs.isStyleAutoSwitchEnabledSync())
        assertFalse(prefs.styleAutoSwitchEnabled.first())
        assertEquals("", prefs.getStyleLastRotationPeriodSync())

        val tz = TimeZone.getTimeZone("UTC")
        val h1Time = Calendar.getInstance(tz).apply { set(2026, Calendar.APRIL, 4, 10, 0, 0) }.timeInMillis
        val h2Time = Calendar.getInstance(tz).apply { set(2026, Calendar.APRIL, 18, 10, 0, 0) }.timeInMillis

        prefs.setStyleAutoSwitchEnabled(true)
        assertTrue(prefs.isStyleAutoSwitchEnabledSync())

        assertFalse(KuStyleRotation.maybeRotate(context, isStreamLive = false, nowMillis = h1Time, timeZone = tz))
        assertEquals(KuStyle.DEFAULT_APP_STYLE, prefs.getUiStyleSync())
        assertEquals("2026-04-H1", prefs.getStyleLastRotationPeriodSync())

        assertFalse(KuStyleRotation.maybeRotate(context, isStreamLive = true, nowMillis = h2Time, timeZone = tz))
        assertEquals(KuStyle.DEFAULT_APP_STYLE, prefs.getUiStyleSync())
        assertEquals("2026-04-H1", prefs.getStyleLastRotationPeriodSync())

        assertTrue(KuStyleRotation.maybeRotate(context, isStreamLive = false, nowMillis = h2Time, timeZone = tz, random = Random(7)))
        assertNotEquals(KuStyle.DEFAULT_APP_STYLE, prefs.getUiStyleSync())
        assertEquals(prefs.getUiStyleSync(), prefs.uiStyle.first())
        assertEquals("2026-04-H2", prefs.getStyleLastRotationPeriodSync())
    }

    @Test
    fun remoteControlHtml_supportsDefaultColourfulAndFreshStylesWithoutExternalLinks() {
        val defaultHtml = buildRemoteControlHtml("DEFAULT")
        val colourfulHtml = buildRemoteControlHtml("COLOURFUL")
        val freshHtml = buildRemoteControlHtml("FRESH")

        assertTrue(defaultHtml.contains("""<body data-style="DEFAULT">"""))
        assertTrue(colourfulHtml.contains("""<body data-style="COLOURFUL">"""))
        assertTrue(colourfulHtml.contains("""body[data-style="COLOURFUL"]"""))
        assertTrue(freshHtml.contains("""<body data-style="FRESH">"""))
        assertTrue(freshHtml.contains("""body[data-style="FRESH"]"""))
        assertTrue(freshHtml.contains("document.body.dataset.style = s.uiStyle"))
        assertTrue(freshHtml.contains("<title>KU LIVE — Remote Live View</title>"))
        assertFalse(colourfulHtml.contains("https://"))
        assertFalse(freshHtml.contains("https://"))
    }

    @Test
    fun kuLiveTheme_colourfulFreshAndDefaultSupportLightDarkAndAmoled() {
        var isColorfulCaptured = false
        var isFreshCaptured = false
        var isTrendyCaptured = false
        var bgCaptured = KuDarkBackground
        var pillBgCaptured = Color.Transparent
        var pillContentCaptured = Color.Transparent
        var style by mutableStateOf(KuStyle.COLOURFUL)
        var themeMode by mutableStateOf(KuThemeMode.DARK)
        var amoled by mutableStateOf(false)

        composeRule.setContent {
            KuLiveTheme(
                themeMode = themeMode,
                amoledBlack = amoled,
                style = style,
                isStreamLive = true
            ) {
                isColorfulCaptured = KuTheme.isColorful
                isFreshCaptured = KuTheme.isFresh
                isTrendyCaptured = KuTheme.isTrendy
                bgCaptured = KuTheme.colors.background
                pillBgCaptured = KuTheme.colors.trendyPillBg
                pillContentCaptured = KuTheme.colors.trendyPillContent
            }
        }
        composeRule.waitForIdle()
        assertTrue(isColorfulCaptured)
        assertFalse(isFreshCaptured)
        assertFalse(isTrendyCaptured)
        assertEquals(KuDarkBackground, bgCaptured)

        style = KuStyle.FRESH
        themeMode = KuThemeMode.LIGHT
        composeRule.waitForIdle()
        assertFalse(isColorfulCaptured)
        assertTrue(isFreshCaptured)
        assertFalse(isTrendyCaptured)
        assertNotEquals(KuDarkBackground, bgCaptured)

        style = KuStyle.TRENDY
        themeMode = KuThemeMode.LIGHT
        amoled = false
        composeRule.waitForIdle()
        assertFalse(isColorfulCaptured)
        assertFalse(isFreshCaptured)
        assertTrue(isTrendyCaptured)
        assertEquals(KuTrendyLightBg, bgCaptured)
        assertEquals(KuTrendyLightText, pillBgCaptured)
        assertEquals(Color.White, pillContentCaptured)

        themeMode = KuThemeMode.DARK
        amoled = false
        composeRule.waitForIdle()
        assertTrue(isTrendyCaptured)
        assertEquals(Color(0xFFF2F6F4), pillBgCaptured)
        assertEquals(KuTrendyLightText, pillContentCaptured)

        themeMode = KuThemeMode.DARK
        amoled = true
        composeRule.waitForIdle()
        assertTrue(isTrendyCaptured)
        assertEquals(KuAmoledBackground, bgCaptured)
        assertEquals(Color(0xFFF2F6F4), pillBgCaptured)
        assertEquals(KuTrendyLightText, pillContentCaptured)
    }

    @Test
    fun generalSettingsScreen_rendersAppThemeOptionsAndAutoRotationToggle() {
        composeRule.setContent {
            KuLiveTheme(style = KuStyle.FRESH, isStreamLive = true) {
                GeneralSettingsScreen(
                    isLoading = false,
                    onNavigate = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("general_settings_list").performScrollToKey("appearance_theme")
        composeRule.onNodeWithTag("appearance_settings_card").assertIsDisplayed()
        composeRule.onNodeWithText("App Theme").assertIsDisplayed()
        composeRule.onNodeWithTag("ui_style_option_default").assertIsDisplayed()
        composeRule.onNodeWithText("Black (Default)").assertIsDisplayed()
        composeRule.onNodeWithTag("ui_style_option_colourful").assertIsDisplayed()
        composeRule.onNodeWithText("Colourful").assertIsDisplayed()
        composeRule.onNodeWithTag("ui_style_option_fresh").assertIsDisplayed()
        composeRule.onNodeWithText("Fresh").assertIsDisplayed()
        composeRule.onNodeWithTag("ui_style_option_trendy").assertIsDisplayed()
        composeRule.onNodeWithText("Trendy").assertIsDisplayed()
        composeRule.onNodeWithTag("style_auto_switch").assertExists()
        composeRule.onNodeWithText("Change theme automatically").assertExists()
    }

    @Test
    fun updateDialog_supportsDefaultAndColourfulInAllStatesAndThemes() {
        var style by mutableStateOf(KuStyle.COLOURFUL)
        var themeMode by mutableStateOf(KuThemeMode.DARK)
        var isBeta by mutableStateOf(true)
        var whatsNew by mutableStateOf(
            "- Crisp 60fps capture fix\n- Faster RTMP reconnect\n- PNGTuber mic gain polish\n- Cleaner update bar"
        )
        var dlState by mutableStateOf<AppUpdateDownloadState>(AppUpdateDownloadState.Idle)
        var pendingPerm by mutableStateOf(false)

        composeRule.setContent {
            KuLiveTheme(
                themeMode = themeMode,
                style = style,
                isStreamLive = true
            ) {
                KuUpdateDialog(
                    activeUpdate = AppUpdateInfo(
                        versionCode = 42,
                        versionName = "2.4.0",
                        sha256 = "a".repeat(64),
                        apkDownloadUrl = "https://example.com/app.apk",
                        whatsNew = whatsNew,
                        isPrerelease = isBeta
                    ),
                    updateDownloadState = dlState,
                    pendingInstallAfterPermission = pendingPerm,
                    isDownloading = dlState is AppUpdateDownloadState.Downloading,
                    onLaterClick = {},
                    onUpdateNowClick = {}
                )
            }
        }
        composeRule.waitForIdle()

        // COLOURFUL + Dark + Beta + Multi-line notes
        composeRule.onNodeWithTag("app_update_dialog").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Update available").assertIsDisplayed()
        composeRule.onNodeWithText("Update available").assertIsDisplayed()
        composeRule.onNodeWithTag("app_update_version_text").assertIsDisplayed()
        composeRule.onNodeWithText("Version 2.4.0 Beta (Build 42)").assertIsDisplayed()
        composeRule.onNodeWithText("What's new").assertIsDisplayed()
        composeRule.onNodeWithText("- Crisp 60fps capture fix").assertIsDisplayed()
        composeRule.onNodeWithText("- Cleaner update bar").assertIsDisplayed()
        composeRule.onNodeWithTag("update_later_button").assertIsDisplayed()
        composeRule.onNodeWithTag("update_now_button").assertIsDisplayed().assertIsEnabled()

        // Determinate download in Light COLOURFUL
        themeMode = KuThemeMode.LIGHT
        isBeta = false
        whatsNew = "Single line release notes for bug fixes."
        dlState = AppUpdateDownloadState.Downloading(progress = 0.65f, bytesDownloaded = 65L, totalBytes = 100L)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Version 2.4.0 (Build 42)").assertIsDisplayed()
        composeRule.onNodeWithText("Single line release notes for bug fixes.").assertIsDisplayed()
        composeRule.onNodeWithTag("app_update_progress_bar").assertIsDisplayed()
        composeRule.onNodeWithText("Downloading update... 65%").assertIsDisplayed()
        composeRule.onNodeWithTag("update_now_button").assertIsNotEnabled()

        // Indeterminate download
        dlState = AppUpdateDownloadState.Downloading(progress = null, bytesDownloaded = 10L, totalBytes = -1L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_update_progress_bar").assertIsDisplayed()
        composeRule.onNodeWithText("Downloading update...").assertIsDisplayed()

        // Error + permission hint in COLOURFUL
        dlState = AppUpdateDownloadState.Error("Checksum verification failed")
        pendingPerm = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_update_error_text").assertIsDisplayed()
        composeRule.onNodeWithText("Checksum verification failed").assertIsDisplayed()
        composeRule.onNodeWithText("Allow 'Install unknown apps' in Settings to continue installation.").assertIsDisplayed()
        composeRule.onNodeWithTag("update_now_button").assertIsEnabled()

        // FRESH style also renders with original tags in Light and Dark
        style = KuStyle.FRESH
        themeMode = KuThemeMode.LIGHT
        dlState = AppUpdateDownloadState.Downloading(progress = 0.45f, bytesDownloaded = 45L, totalBytes = 100L)
        pendingPerm = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_update_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("app_update_version_text").assertIsDisplayed()
        composeRule.onNodeWithTag("app_update_progress_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("update_later_button").assertIsDisplayed()
        composeRule.onNodeWithTag("update_now_button").assertIsDisplayed()

        // TRENDY style renders with original tags in Light and Dark
        style = KuStyle.TRENDY
        themeMode = KuThemeMode.LIGHT
        dlState = AppUpdateDownloadState.Idle
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_update_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("app_update_version_text").assertIsDisplayed()
        composeRule.onNodeWithTag("update_later_button").assertIsDisplayed()
        composeRule.onNodeWithTag("update_now_button").assertIsDisplayed()

        themeMode = KuThemeMode.DARK
        dlState = AppUpdateDownloadState.Downloading(progress = 0.50f, bytesDownloaded = 50L, totalBytes = 100L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_update_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("app_update_progress_bar").assertIsDisplayed()

        // DEFAULT style still renders identically with tags
        style = KuStyle.DEFAULT
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_update_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("app_update_version_text").assertIsDisplayed()
        composeRule.onNodeWithTag("update_now_button").assertIsDisplayed()
    }

    @Test
    fun homeUpdateBanner_rendersInColorfulAndFreshModeWithOriginalTagsAndCopy() {
        var style by mutableStateOf(KuStyle.COLOURFUL)
        composeRule.setContent {
            KuLiveTheme(style = style, isStreamLive = true) {
                HomeDashboardScreen(
                    streamState = StreamState.IDLE,
                    selectedProfile = null,
                    isLoading = false,
                    hasAvailableUpdate = true,
                    isBetaUpdate = true,
                    onNavigate = {},
                    onStartLiveClick = {},
                    onStopLiveClick = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_update_available_bar").assertIsDisplayed()
        composeRule.onNodeWithText("New beta update available").assertIsDisplayed()

        style = KuStyle.FRESH
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_update_available_bar").assertIsDisplayed()
        composeRule.onNodeWithText("New beta update available").assertIsDisplayed()

        style = KuStyle.TRENDY
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_update_available_bar").assertIsDisplayed()
        composeRule.onNodeWithText("New beta update available").assertIsDisplayed()
    }
}
