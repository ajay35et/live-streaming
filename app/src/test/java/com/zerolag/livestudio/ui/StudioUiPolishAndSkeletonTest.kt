package com.zerolag.livestudio.ui

import android.Manifest
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets as CompatInsets
import androidx.core.view.DisplayCutoutCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.ui.theme.KuAmoledBackground
import com.example.ui.theme.KuDarkBackground
import com.example.ui.theme.KuLightBackground
import com.example.ui.theme.KuLiveTheme
import com.example.ui.theme.KuTheme
import com.example.ui.theme.KuThemeMode
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamDestination
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.service.buildRemoteControlHtml
import com.zerolag.livestudio.ui.screens.AboutSettingsCard
import com.zerolag.livestudio.ui.screens.AudioMixerScreen
import com.zerolag.livestudio.ui.screens.GeneralSettingsScreen
import com.zerolag.livestudio.ui.screens.HomeDashboardScreen
import com.zerolag.livestudio.ui.screens.LivePreviewScreen
import com.zerolag.livestudio.ui.screens.LiveStudioScreen
import com.zerolag.livestudio.ui.screens.RtmpConfigScreen
import com.zerolag.livestudio.ui.screens.SceneManagerScreen
import com.zerolag.livestudio.ui.screens.SplashScreen
import com.zerolag.livestudio.util.getMissingStartupRuntimePermissions
import com.zerolag.livestudio.util.getStartupNormalRuntimePermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StudioUiPolishAndSkeletonTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun videoControlPanel_showsOnlyPlayPauseLoopAndSoundWithoutScalingMode() {
        val scene = SceneEntity(id = 1L, name = "Main", displayOrder = 0, isDefault = true)
        val videoSource = SourceEntity(
            id = 42L,
            sceneId = 1L,
            sourceType = SourceType.VIDEO,
            sourceName = "Intro Video",
            posX = 0.1f,
            posY = 0.1f,
            width = 0.5f,
            height = 0.5f,
            isVisible = true,
            configJson = "{\"videoUri\":\"\",\"loop\":true,\"muted\":false,\"volume\":0.8,\"isPlaying\":true}"
        )

        composeRule.setContent {
            KuLiveTheme {
                LiveStudioScreen(
                    scenes = listOf(scene),
                    selectedSceneId = 1L,
                    sources = listOf(videoSource),
                    selectedSourceId = 42L,
                    isLoading = false,
                    streamState = StreamState.IDLE,
                    isBrbActive = false,
                    onSelectScene = {},
                    onSelectSource = {},
                    onToggleBrb = {},
                    onNavigate = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("video_play_pause_chip").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("video_loop_chip").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("video_sound_mute_chip").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("video_volume_slider").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Playing").assertIsDisplayed()
        composeRule.onNodeWithText("Loop").assertIsDisplayed()
        composeRule.onNodeWithText("Sound").assertIsDisplayed()
        composeRule.onNodeWithText("Volume").assertIsDisplayed()

        assertTrue(composeRule.onAllNodesWithText("Scaling Mode").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Fit (Letterbox)").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Fill (Crop)").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun homeDashboardScreen_showsSkeletonWhileLoading_andRealUiWhenLoaded() {
        var loading by mutableStateOf(true)
        composeRule.setContent {
            KuLiveTheme {
                HomeDashboardScreen(
                    streamState = StreamState.IDLE,
                    selectedProfile = null,
                    isLoading = loading,
                    onNavigate = {},
                    onStartLiveClick = {},
                    onStopLiveClick = {}
                )
            }
        }
        composeRule.onNodeWithTag("home_skeleton").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Loading...", substring = true).fetchSemanticsNodes().isEmpty())

        loading = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("start_live_button").assertIsDisplayed()
    }

    @Test
    fun liveStudioScreen_showsSkeletonWhileLoading_andRealUiWhenLoaded() {
        var loading by mutableStateOf(true)
        composeRule.setContent {
            KuLiveTheme {
                LiveStudioScreen(
                    scenes = emptyList(),
                    selectedSceneId = null,
                    sources = emptyList(),
                    selectedSourceId = null,
                    isLoading = loading,
                    streamState = StreamState.IDLE,
                    isBrbActive = false,
                    onSelectScene = {},
                    onSelectSource = {},
                    onToggleBrb = {},
                    onNavigate = {}
                )
            }
        }
        composeRule.onNodeWithTag("studio_skeleton").assertIsDisplayed()

        loading = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_source_button").assertIsDisplayed()
    }

    @Test
    fun generalSettingsScreen_showsSkeletonWhileLoading_andEnglishSettingsWhenLoaded() {
        var loading by mutableStateOf(true)
        composeRule.setContent {
            KuLiveTheme {
                GeneralSettingsScreen(
                    isLoading = loading,
                    onNavigate = {}
                )
            }
        }
        composeRule.onNodeWithTag("settings_skeleton").assertIsDisplayed()

        loading = false
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Settings").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("RTMP").assertIsDisplayed()
        composeRule.onNodeWithText("VIDEO").assertIsDisplayed()
    }

    @Test
    fun remoteControlHtml_usesSkeletonShimmerAndEnglishConfirmCopyWithoutLoadingText() {
        val html = buildRemoteControlHtml()
        assertTrue(html.contains(".skeleton-scene"))
        assertTrue(html.contains("Stop live stream?"))
        assertTrue(html.contains("Yes, Stop"))
        assertFalse(html.contains("Loading..."))
        assertFalse(html.contains("Loading scenes..."))
        assertFalse(html.contains("Pakka"))
    }

    @Test
    fun aboutSettingsCard_displaysAppVersionEmailAndDiscord_andLaunchesRedirects() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)

        composeRule.setContent {
            KuLiveTheme {
                AboutSettingsCard()
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_about_card").assertIsDisplayed()
        composeRule.onNodeWithText("KU LIVE").assertIsDisplayed()
        composeRule.onNodeWithText("Version ${BuildConfig.VERSION_NAME}", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("workajaygamer@gmail.com").assertIsDisplayed()

        composeRule.onNodeWithTag("about_mail_button").assertIsDisplayed().performClick()
        val mailIntent = shadowApp.nextStartedActivity
        assertNotNull(mailIntent)
        assertEquals(Intent.ACTION_SENDTO, mailIntent.action)
        assertEquals(Uri.parse("mailto:workajaygamer@gmail.com"), mailIntent.data)

        composeRule.onNodeWithTag("about_discord_button").assertIsDisplayed().performClick()
        val discordIntent = shadowApp.nextStartedActivity
        assertNotNull(discordIntent)
        assertEquals(Intent.ACTION_VIEW, discordIntent.action)
        assertEquals(Uri.parse("https://discord.gg/fpxpc5FsQW"), discordIntent.data)
    }

    @Test
    fun homeDashboard_showsKuLiveBrandingScenesAndTwoColumnAudioMixerAndPngTuberCards_withoutIntroOutro() {
        val navigatedRoutes = mutableListOf<String>()
        composeRule.setContent {
            KuLiveTheme {
                HomeDashboardScreen(
                    streamState = StreamState.IDLE,
                    selectedProfile = null,
                    isLoading = false,
                    onNavigate = { navigatedRoutes.add(it) },
                    onStartLiveClick = {},
                    onStopLiveClick = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("KU LIVE").assertIsDisplayed()
        composeRule.onNodeWithTag("start_live_button").assertIsDisplayed()
        composeRule.onNodeWithTag("home_studio_card").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("Studio").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Scenes").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Manage your scenes").assertIsDisplayed()
        composeRule.onNodeWithText("Overlays").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("Settings").onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag("home_audio_mixer_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Audio Mixer").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("home_pngtuber_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("PNGTuber").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("studio_tool_card_badge_pngtuber", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("BETA").assertIsDisplayed()

        assertTrue(composeRule.onAllNodesWithText("Intro / Outro", substring = true, ignoreCase = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("RECENT STREAM ACTIVITY", substring = true, ignoreCase = true).fetchSemanticsNodes().isEmpty())

        // Verify Audio Mixer & PNGTuber cards form a balanced 2-column row matching top Quick Shortcuts
        val studioBounds = composeRule.onNodeWithTag("home_studio_card").getUnclippedBoundsInRoot()
        val scenesBounds = composeRule.onNodeWithTag("home_scenes_card").getUnclippedBoundsInRoot()
        val audioBounds = composeRule.onNodeWithTag("home_audio_mixer_card").getUnclippedBoundsInRoot()
        val pngTuberBounds = composeRule.onNodeWithTag("home_pngtuber_card").getUnclippedBoundsInRoot()
        val studioHeight = studioBounds.bottom.value - studioBounds.top.value
        val audioHeight = audioBounds.bottom.value - audioBounds.top.value
        val pngTuberHeight = pngTuberBounds.bottom.value - pngTuberBounds.top.value
        assertEquals(studioHeight, audioHeight, 2f)
        assertEquals(audioHeight, pngTuberHeight, 2f)
        assertEquals(studioBounds.right.value - studioBounds.left.value, audioBounds.right.value - audioBounds.left.value, 2f)
        assertEquals(scenesBounds.right.value - scenesBounds.left.value, pngTuberBounds.right.value - pngTuberBounds.left.value, 2f)
        assertTrue(
            "PNGTuber card should sit to the right of Audio Mixer card",
            pngTuberBounds.left.value > audioBounds.right.value
        )

        composeRule.onNodeWithTag("home_scenes_card").performScrollTo().performClick()
        composeRule.onNodeWithTag("home_audio_mixer_card").performScrollTo().performClick()
        composeRule.onNodeWithTag("home_pngtuber_card").performScrollTo().performClick()
        assertEquals(listOf("scenes", "audio", "pngtuber"), navigatedRoutes)
    }

    @Test
    fun liveStudio_displaysBitrateFpsTelemetryAndAudioMixerSliders() {
        composeRule.setContent {
            KuLiveTheme {
                LiveStudioScreen(
                    scenes = listOf(SceneEntity(id = 1L, name = "Main", displayOrder = 0, isDefault = true)),
                    selectedSceneId = 1L,
                    sources = emptyList(),
                    selectedSourceId = null,
                    isLoading = false,
                    streamState = StreamState.LIVE,
                    isBrbActive = false,
                    durationSeconds = 15L,
                    bitrateKbps = 4500,
                    fps = 60,
                    micVolume = 0.8f,
                    internalVolume = 0.7f,
                    onSelectScene = {},
                    onSelectSource = {},
                    onToggleBrb = {},
                    onNavigate = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("studio_live_uptime_text").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_telemetry_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_mic_mute_button").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_mic_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_game_audio_mute_button").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_game_audio_slider").assertIsDisplayed()
    }

    @Test
    fun rtmpConfig_showsSavedStatusAndCopyKeyButton() {
        composeRule.setContent {
            KuLiveTheme {
                RtmpConfigScreen(
                    initialDestination = StreamDestination.CUSTOM_RTMP,
                    savedRtmpUrl = "rtmp://live.example.com/app",
                    savedStreamKey = "secret-key-123",
                    onSaveConfig = { _, _, _, _, _, _ -> },
                    onBack = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rtmp_saved_status_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("copy_stream_key_button").assertIsDisplayed()
    }

    @Test
    fun kuLiveTheme_supportsLightDarkAndAmoledBlackBackgrounds() {
        var mode by mutableStateOf(KuThemeMode.LIGHT)
        var amoled by mutableStateOf(false)
        var capturedBg = KuLightBackground

        composeRule.setContent {
            KuLiveTheme(themeMode = mode, amoledBlack = amoled) {
                capturedBg = KuTheme.colors.background
            }
        }
        composeRule.waitForIdle()
        assertEquals(KuLightBackground, capturedBg)

        mode = KuThemeMode.DARK
        amoled = false
        composeRule.waitForIdle()
        assertEquals(KuDarkBackground, capturedBg)

        amoled = true
        composeRule.waitForIdle()
        assertEquals(KuAmoledBackground, capturedBg)
    }

    @Test
    fun remoteHtml_containsKuLiveBrandingAndPalette() {
        val html = buildRemoteControlHtml()
        assertTrue(html.contains("<title>KU LIVE — Remote Live View</title>"))
        assertTrue(html.contains("<div class=\"header-sub\">KU LIVE</div>"))
        assertTrue(html.contains("#0B0F1A"))
        assertTrue(html.contains("#6525F5"))
        assertTrue(html.contains("#EA4560"))
        assertTrue(html.contains("#20B878"))
        assertFalse(html.contains("Zero Lag"))
    }

    @Test
    fun splashScreen_displaysStartupSkeletonWithoutLoadingText() {
        composeRule.setContent {
            KuLiveTheme {
                SplashScreen(onSplashFinished = {})
            }
        }

        composeRule.onNodeWithTag("splash_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("splash_skeleton").assertIsDisplayed()
        composeRule.onNodeWithTag("home_skeleton").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Loading...", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun startupPermissionsHelper_andFirstLaunchFlag_behaveAsExpected() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = StudioPreferences(app)

        assertFalse(prefs.isInitialPermissionsPromptedSync())
        prefs.markInitialPermissionsPrompted()
        assertTrue(prefs.isInitialPermissionsPromptedSync())

        val api34Perms = getStartupNormalRuntimePermissions(sdkInt = 34)
        assertEquals(
            listOf(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.POST_NOTIFICATIONS
            ),
            api34Perms
        )

        val api32Perms = getStartupNormalRuntimePermissions(sdkInt = 32)
        assertEquals(
            listOf(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO
            ),
            api32Perms
        )

        Shadows.shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        val missingAfterCameraGrant = getMissingStartupRuntimePermissions(app, sdkInt = 34).toList()
        assertFalse(missingAfterCameraGrant.contains(Manifest.permission.CAMERA))
        assertTrue(missingAfterCameraGrant.contains(Manifest.permission.RECORD_AUDIO))
        assertTrue(missingAfterCameraGrant.contains(Manifest.permission.POST_NOTIFICATIONS))
    }

    @Test
    fun homeAndLiveHeaders_respectStatusBarAndCutoutInsets_withoutDoublePadding() {
        var screen by mutableStateOf(0)
        val topInset = 24.dp
        val leftInset = 14.dp
        val rightInset = 10.dp
        val bottomInset = 18.dp
        val rootWidth = 400.dp
        val rootHeight = 800.dp

        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                com.zerolag.livestudio.ui.components.LocalKuTestWindowInsets provides androidx.compose.foundation.layout.WindowInsets(
                    left = leftInset,
                    top = topInset,
                    right = rightInset,
                    bottom = bottomInset
                )
            ) {
                KuLiveTheme {
                    Box(modifier = Modifier.size(width = rootWidth, height = rootHeight)) {
                        when (screen) {
                            0 -> HomeDashboardScreen(
                                streamState = StreamState.IDLE,
                                selectedProfile = null,
                                isLoading = false,
                                onNavigate = {},
                                onStartLiveClick = {},
                                onStopLiveClick = {}
                            )
                            1 -> LivePreviewScreen(
                                streamState = StreamState.LIVE,
                                bitrateKbps = 4500,
                                fps = 60,
                                durationSeconds = 12L,
                                droppedFrames = 0,
                                errorMessage = null,
                                onStopLiveClick = {},
                                onNavigate = {}
                            )
                            2 -> GeneralSettingsScreen(
                                isLoading = false,
                                onNavigate = {}
                            )
                            else -> SceneManagerScreen(
                                scenes = emptyList(),
                                selectedSceneId = null,
                                onSelectScene = {},
                                onCreateScene = {},
                                onDeleteScene = {},
                                onBack = {}
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Home: KU LIVE header text must sit below 24dp status/cutout inset without double padding, and bottom nav must clear bottom inset
        val homeTitleBounds = composeRule.onNodeWithText("KU LIVE").getUnclippedBoundsInRoot()
        assertTrue("Home header top ${homeTitleBounds.top.value} should be >= ${topInset.value}", homeTitleBounds.top.value >= topInset.value)
        assertTrue("Home header top ${homeTitleBounds.top.value} should not double-pad", homeTitleBounds.top.value < topInset.value + 40f)
        assertTrue("Home header left ${homeTitleBounds.left.value} should clear cutout ${leftInset.value}", homeTitleBounds.left.value >= leftInset.value)
        val homeBottomNavBounds = composeRule.onNodeWithTag("bottom_nav_bar").getUnclippedBoundsInRoot()
        assertTrue(
            "BottomNavBar height ${homeBottomNavBounds.bottom.value - homeBottomNavBounds.top.value} should include bottom inset ${bottomInset.value}",
            (homeBottomNavBounds.bottom.value - homeBottomNavBounds.top.value) >= 80f + bottomInset.value
        )

        // Live: KU LIVE header text must sit below status bar & cutout
        screen = 1
        composeRule.waitForIdle()
        val liveTitleBounds = composeRule.onNodeWithText("KU LIVE").getUnclippedBoundsInRoot()
        assertTrue("Live header top ${liveTitleBounds.top.value} should be >= ${topInset.value}", liveTitleBounds.top.value >= topInset.value)
        assertTrue("Live header top ${liveTitleBounds.top.value} should not double-pad", liveTitleBounds.top.value < topInset.value + 40f)
        assertTrue("Live header left ${liveTitleBounds.left.value} should clear cutout ${leftInset.value}", liveTitleBounds.left.value >= leftInset.value)

        // Settings: TopAppBar title must clear top & left cutout
        screen = 2
        composeRule.waitForIdle()
        val settingsTitleBounds = composeRule.onAllNodesWithText("Settings").onFirst().getUnclippedBoundsInRoot()
        assertTrue("Settings title top ${settingsTitleBounds.top.value} should be >= ${topInset.value}", settingsTitleBounds.top.value >= topInset.value)
        assertTrue("Settings title left ${settingsTitleBounds.left.value} should clear cutout ${leftInset.value}", settingsTitleBounds.left.value >= leftInset.value)

        // Scene Manager: TopAppBar title must clear top & left cutout
        screen = 3
        composeRule.waitForIdle()
        val sceneTitleBounds = composeRule.onNodeWithText("Scene Manager").getUnclippedBoundsInRoot()
        assertTrue("Scenes title top ${sceneTitleBounds.top.value} should be >= ${topInset.value}", sceneTitleBounds.top.value >= topInset.value)
        assertTrue("Scenes title left ${sceneTitleBounds.left.value} should clear cutout ${leftInset.value}", sceneTitleBounds.left.value >= leftInset.value)
    }

    @Test
    fun landscapeStudioScreen_respectsTopHorizontalAndBottomCutoutInsets() {
        val topInset = 18.dp
        val leftInset = 22.dp
        val rightInset = 20.dp
        val bottomInset = 16.dp
        val rootWidth = 840.dp
        val rootHeight = 390.dp

        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                com.zerolag.livestudio.ui.components.LocalKuTestWindowInsets provides androidx.compose.foundation.layout.WindowInsets(
                    left = leftInset,
                    top = topInset,
                    right = rightInset,
                    bottom = bottomInset
                )
            ) {
                KuLiveTheme {
                    Box(modifier = Modifier.size(width = rootWidth, height = rootHeight)) {
                        LiveStudioScreen(
                            scenes = listOf(SceneEntity(id = 1L, name = "Main", displayOrder = 0, isDefault = true)),
                            selectedSceneId = 1L,
                            sources = emptyList(),
                            selectedSourceId = null,
                            isLoading = false,
                            streamState = StreamState.IDLE,
                            isBrbActive = false,
                            onSelectScene = {},
                            onSelectSource = {},
                            onToggleBrb = {},
                            onNavigate = {}
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val badgeBounds = composeRule.onNodeWithTag("studio_live_uptime_text").getUnclippedBoundsInRoot()
        assertTrue("Studio landscape top ${badgeBounds.top.value} should be >= ${topInset.value}", badgeBounds.top.value >= topInset.value)
        assertTrue("Studio landscape left ${badgeBounds.left.value} should clear cutout ${leftInset.value}", badgeBounds.left.value >= leftInset.value)

        composeRule.onNodeWithTag("studio_go_live_button").assertDoesNotExist()
        val clearBtnBounds = composeRule.onNodeWithTag("clear_canvas_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "Studio landscape right action (${clearBtnBounds.right.value}) should clear right cutout (${rootWidth.value - rightInset.value})",
            clearBtnBounds.right.value <= rootWidth.value - rightInset.value + 0.5f
        )
        composeRule.onNodeWithTag("add_source_button").assertIsDisplayed()
        composeRule.onNodeWithTag("bottom_nav_bar").assertIsDisplayed()
    }

    @Test
    fun kuLiveTheme_updatesSystemBarIconAppearanceForLightAndDarkModes() {
        val activity = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        val activityView = android.view.View(activity)
        var mode by mutableStateOf(KuThemeMode.LIGHT)
        var amoled by mutableStateOf(false)

        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(LocalView provides activityView) {
                KuLiveTheme(themeMode = mode, amoledBlack = amoled) {
                    Box(modifier = Modifier.size(10.dp))
                }
            }
        }
        composeRule.waitForIdle()
        val controller = androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        assertTrue("Light theme should use dark status bar icons", controller.isAppearanceLightStatusBars)
        assertTrue("Light theme should use dark navigation bar icons", controller.isAppearanceLightNavigationBars)

        mode = KuThemeMode.DARK
        composeRule.waitForIdle()
        assertFalse("Dark theme should use light/white status bar icons", controller.isAppearanceLightStatusBars)
        assertFalse("Dark theme should use light/white navigation bar icons", controller.isAppearanceLightNavigationBars)

        amoled = true
        composeRule.waitForIdle()
        assertFalse("AMOLED theme should use light/white status bar icons", controller.isAppearanceLightStatusBars)
        assertFalse("AMOLED theme should use light/white navigation bar icons", controller.isAppearanceLightNavigationBars)
    }
}
