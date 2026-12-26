package com.zerolag.livestudio.studio

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.backup.BackupImportMode
import com.zerolag.livestudio.data.backup.BackupManager
import com.zerolag.livestudio.data.database.AppDatabase
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.ScreenColorAdjustments
import com.zerolag.livestudio.data.models.ScreenLookSettings
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.models.getScreenColorAdjustments
import com.zerolag.livestudio.data.models.withScreenColorAdjustments
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.ui.screens.LiveStudioScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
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
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenLookFeatureTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Application
    private lateinit var studioPrefs: StudioPreferences
    private lateinit var sourceDb: AppDatabase
    private lateinit var targetDb: AppDatabase

    @Before
    fun setUp() {
        RtmpStreamEngine.resetInstanceForTest()
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("studio_scale_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        studioPrefs = StudioPreferences(context)
        sourceDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        targetDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        sourceDb.close()
        targetDb.close()
        RtmpStreamEngine.resetInstanceForTest()
    }

    @Test
    fun compositor_saturationBrightnessSharpness_affectOnlyScreenLayerAndNotOverlaysOrBrb() {
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(160, 90)

        // Screen source: bright saturated red on left half, darker neutral on right half for edge contrast
        val screenBmp = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        for (y in 0 until 90) {
            for (x in 0 until 160) {
                val color = if (x < 80) Color.rgb(220, 40, 40) else Color.rgb(120, 60, 60)
                screenBmp.setPixel(x, y, color)
            }
        }
        compositor.updateScreenFrame(screenBmp)

        // Camera overlay in top-right corner with bright cyan/green so we verify overlay stays untouched
        val camBmp = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        camBmp.eraseColor(Color.rgb(20, 210, 180))
        compositor.updateCameraFrame(camBmp)

        val sources = listOf(
            SourceEntity(
                id = 1L,
                sceneId = 1L,
                sourceType = SourceType.SCREEN,
                sourceName = "Screen",
                posX = 0f,
                posY = 0f,
                width = 1f,
                height = 1f,
                zIndex = 0,
                configJson = "{\"scaleMode\":\"STRETCH\"}"
            ),
            SourceEntity(
                id = 2L,
                sceneId = 1L,
                sourceType = SourceType.CAMERA,
                sourceName = "Camera",
                posX = 0.7f,
                posY = 0.1f,
                width = 0.25f,
                height = 0.4f,
                zIndex = 1,
                configJson = "{\"shape\":\"RECTANGULAR\"}"
            )
        )

        val outDefault = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.setScreenLookSettings(ScreenLookSettings.DEFAULT)
        compositor.drawSceneComposition(Canvas(outDefault), sources)
        val defaultLeftPx = outDefault.getPixel(40, 45)
        val defaultEdgeLeftPx = outDefault.getPixel(79, 45)
        val defaultCamPx = outDefault.getPixel(130, 27) // Inside camera rect

        assertEquals(220, Color.red(defaultLeftPx))
        assertEquals(40, Color.green(defaultLeftPx))
        assertEquals(20, Color.red(defaultCamPx))
        assertEquals(210, Color.green(defaultCamPx))

        // 1) Saturation 0% -> Screen becomes grayscale; Camera stays vibrant cyan/green
        val outGray = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.setScreenLookSettings(ScreenLookSettings(enabled = true, saturationPercent = 0))
        compositor.drawSceneComposition(Canvas(outGray), sources)
        val grayLeftPx = outGray.getPixel(40, 45)
        val grayCamPx = outGray.getPixel(130, 27)
        assertTrue(
            "Expected grayscale on screen layer when saturation=0, got R=${Color.red(grayLeftPx)} G=${Color.green(grayLeftPx)} B=${Color.blue(grayLeftPx)}",
            abs(Color.red(grayLeftPx) - Color.green(grayLeftPx)) <= 3 &&
                abs(Color.green(grayLeftPx) - Color.blue(grayLeftPx)) <= 3
        )
        assertEquals("Camera overlay must NOT be affected by Screen Look", defaultCamPx, grayCamPx)

        // 2) Brightness +40 -> Screen pixels brighten significantly; Camera stays identical
        val outBright = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.setScreenLookSettings(ScreenLookSettings(enabled = true, brightness = 40))
        compositor.drawSceneComposition(Canvas(outBright), sources)
        val brightRightPx = outBright.getPixel(100, 60) // screen right half
        val brightCamPx = outBright.getPixel(130, 27)
        assertTrue(Color.red(brightRightPx) > 190)
        assertTrue(Color.green(brightRightPx) > 130)
        assertEquals(defaultCamPx, brightCamPx)

        // 3) Brightness -40 -> Screen pixels darken significantly; Camera stays identical
        val outDark = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.setScreenLookSettings(ScreenLookSettings(enabled = true, brightness = -40))
        compositor.drawSceneComposition(Canvas(outDark), sources)
        val darkRightPx = outDark.getPixel(100, 60)
        assertTrue(Color.red(darkRightPx) < 50)
        assertEquals(defaultCamPx, outDark.getPixel(130, 27))

        // 4) Sharpness 100 -> Edge pixel at x=79 (next to darker x=80) gets stronger red boost than x=40 flat interior
        val outSharp = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.setScreenLookSettings(ScreenLookSettings(enabled = true, sharpness = 100))
        compositor.drawSceneComposition(Canvas(outSharp), sources)
        val sharpEdgeLeftPx = outSharp.getPixel(79, 45)
        val sharpEdgeRightPx = outSharp.getPixel(80, 45)
        assertTrue(
            "Expected sharper red contrast on bright side of boundary: edgeR=${Color.red(sharpEdgeLeftPx)} vs base=${Color.red(defaultEdgeLeftPx)}",
            Color.red(sharpEdgeLeftPx) > Color.red(defaultEdgeLeftPx)
        )
        assertTrue(
            "Expected darker drop on dark side of boundary: edgeR=${Color.red(sharpEdgeRightPx)} vs base=120",
            Color.red(sharpEdgeRightPx) < 120
        )
        assertEquals(defaultCamPx, outSharp.getPixel(130, 27))

        // 5) Toggle OFF with non-default slider values -> immediate fast path back to original pixels
        val outOff = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.setScreenLookSettings(ScreenLookSettings(enabled = false, saturationPercent = 0, brightness = -40, sharpness = 100))
        compositor.drawSceneComposition(Canvas(outOff), sources)
        assertEquals(defaultLeftPx, outOff.getPixel(40, 45))

        // 6) Pause/BRB must render cleanly without color adjustment bleed
        val pauseBmp = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(30, 140, 220))
        }
        compositor.updatePauseScreenBitmap(pauseBmp)
        compositor.setScreenLookSettings(ScreenLookSettings(enabled = true, saturationPercent = 0, brightness = -40))
        val outPause = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outPause), sources, isBrbActive = true)
        val pauseSample = outPause.getPixel(80, 20)
        assertTrue("Pause screen should retain blue chroma", Color.blue(pauseSample) > Color.red(pauseSample) + 100)

        screenBmp.recycle()
        camBmp.recycle()
        pauseBmp.recycle()
        outDefault.recycle()
        outGray.recycle()
        outBright.recycle()
        outDark.recycle()
        outSharp.recycle()
        outOff.recycle()
        outPause.recycle()
    }

    @Test
    fun compositor_fitNoBlurVertical_preservesBackgroundBehindTransparentEdges() {
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(180, 320) // 9:16 vertical

        val bgBmp = Bitmap.createBitmap(180, 320, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(20, 220, 100))
        }
        val bgPath = context.cacheDir.resolve("test_bg_screenlook.png").absolutePath
        context.cacheDir.resolve("test_bg_screenlook.png").outputStream().use {
            bgBmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        val screenBmp = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(220, 40, 40))
        }
        compositor.updateScreenFrame(screenBmp)
        compositor.preloadImage(bgPath)
        // Wait briefly for preloadImage cache
        val deadline = System.currentTimeMillis() + 2000L
        while (System.currentTimeMillis() < deadline) {
            val testOut = Bitmap.createBitmap(180, 320, Bitmap.Config.ARGB_8888)
            compositor.drawSceneComposition(
                Canvas(testOut),
                listOf(
                    SourceEntity(
                        id = 1L, sceneId = 1L, sourceType = SourceType.IMAGE, sourceName = "BG",
                        posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
                        configJson = "{\"imageUri\":\"$bgPath\",\"scaleMode\":\"CROP\"}"
                    )
                )
            )
            val px = testOut.getPixel(90, 10)
            testOut.recycle()
            if (Color.green(px) > 180) break
            Thread.sleep(20L)
        }

        val sources = listOf(
            SourceEntity(
                id = 1L,
                sceneId = 1L,
                sourceType = SourceType.IMAGE,
                sourceName = "BG",
                posX = 0f,
                posY = 0f,
                width = 1f,
                height = 1f,
                zIndex = 0,
                configJson = "{\"imageUri\":\"$bgPath\",\"scaleMode\":\"CROP\"}"
            ),
            SourceEntity(
                id = 2L,
                sceneId = 1L,
                sourceType = SourceType.SCREEN,
                sourceName = "Screen",
                posX = 0f,
                posY = 0f,
                width = 1f,
                height = 1f,
                zIndex = 1,
                configJson = "{\"scaleMode\":\"${ScreenScaleMode.FIT_NO_BLUR.id}\"}"
            )
        )

        compositor.setScreenLookSettings(ScreenLookSettings(enabled = true, saturationPercent = 0, sharpness = 50))
        val out = Bitmap.createBitmap(180, 320, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(out), sources)

        // Top letterbox area (y=15) should show the green background image untouched
        val topEdgePx = out.getPixel(90, 15)
        assertTrue(Color.green(topEdgePx) > 180 && Color.red(topEdgePx) < 50)
        // Center screen area (y=160) should be grayscale from Screen Look saturation=0%
        val centerPx = out.getPixel(90, 160)
        assertTrue(abs(Color.red(centerPx) - Color.green(centerPx)) <= 3)

        out.recycle()
        bgBmp.recycle()
        screenBmp.recycle()
    }

    @Test
    fun preferencesAndEngine_isolateLandscapeAndVerticalScreenLook_andBackupRoundTripsSafely() = runBlocking {
        // Default OFF for both profiles
        assertEquals(ScreenLookSettings.DEFAULT, studioPrefs.getScreenLookSettingsForCanvasSync(CanvasMode.LANDSCAPE))
        assertEquals(ScreenLookSettings.DEFAULT, studioPrefs.getScreenLookSettingsForCanvasSync(CanvasMode.VERTICAL))

        val landscapeLook = ScreenLookSettings(enabled = true, saturationPercent = 145, brightness = 18, sharpness = 60)
        val verticalLook = ScreenLookSettings(enabled = true, saturationPercent = 70, brightness = -12, sharpness = 25)

        studioPrefs.setScreenLookSettingsForCanvas(CanvasMode.LANDSCAPE, landscapeLook)
        studioPrefs.setScreenLookSettingsForCanvas(CanvasMode.VERTICAL, verticalLook)

        assertEquals(landscapeLook, studioPrefs.getScreenLookSettingsForCanvasSync(CanvasMode.LANDSCAPE))
        assertEquals(verticalLook, studioPrefs.getScreenLookSettingsForCanvasSync(CanvasMode.VERTICAL))
        assertEquals(landscapeLook, studioPrefs.landscapeScreenLookSettings.first())
        assertEquals(verticalLook, studioPrefs.verticalScreenLookSettings.first())

        val engine = RtmpStreamEngine.getInstance(context)
        engine.setCanvasMode(CanvasMode.LANDSCAPE)
        assertEquals(landscapeLook, engine.screenLookSettings.value)
        assertEquals(landscapeLook, engine.compositor.getScreenLookSettings())
        assertEquals(StreamState.IDLE, engine.rtmpClient.streamState.value)

        engine.setCanvasMode(CanvasMode.VERTICAL)
        assertEquals(verticalLook, engine.screenLookSettings.value)
        assertEquals(verticalLook, engine.compositor.getScreenLookSettings())

        // Reset only adjusts 3 sliders back to default (keeps enabled)
        engine.resetScreenLookSettings()
        assertEquals(
            ScreenLookSettings(enabled = true, saturationPercent = 100, brightness = 0, sharpness = 0),
            engine.screenLookSettings.value
        )

        // Restore vertical look and test Backup export/import
        engine.setScreenLookSettings(verticalLook)
        studioPrefs.setScreenLookSettingsForCanvas(CanvasMode.VERTICAL, verticalLook)
        sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Main Live", displayOrder = 0, isDefault = true, canvasMode = CanvasMode.LANDSCAPE.id)
        )
        val export = BackupManager.exportBackup(context, sourceDb, studioPrefs)
        val parsed = BackupManager.parseAndValidateBackup(export.jsonString)
        assertEquals(landscapeLook, parsed.appSettings?.landscapeScreenLook)
        assertEquals(verticalLook, parsed.appSettings?.verticalScreenLook)

        // Clear prefs and import back
        studioPrefs.setScreenLookSettingsForCanvas(CanvasMode.LANDSCAPE, ScreenLookSettings.DEFAULT)
        studioPrefs.setScreenLookSettingsForCanvas(CanvasMode.VERTICAL, ScreenLookSettings.DEFAULT)
        BackupManager.importBackup(context, parsed, BackupImportMode.REPLACE_ALL, targetDb, studioPrefs, applyToRuntimeEngine = true)
        assertEquals(landscapeLook, studioPrefs.getScreenLookSettingsForCanvasSync(CanvasMode.LANDSCAPE))
        assertEquals(verticalLook, studioPrefs.getScreenLookSettingsForCanvasSync(CanvasMode.VERTICAL))

        // Legacy backup without Screen Look fields must safely default to OFF
        val legacyRoot = JSONObject(export.jsonString)
        legacyRoot.getJSONObject("appSettings").apply {
            remove("landscapeScreenLook")
            remove("verticalScreenLook")
        }
        val parsedLegacy = BackupManager.parseAndValidateBackup(legacyRoot.toString())
        assertEquals(ScreenLookSettings.DEFAULT, parsedLegacy.appSettings?.landscapeScreenLook)
        assertEquals(ScreenLookSettings.DEFAULT, parsedLegacy.appSettings?.verticalScreenLook)
        assertFalse(parsedLegacy.appSettings?.landscapeScreenLook?.enabled ?: true)
    }

    @Test
    fun liveStudioScreen_screenLookCardVisibleOnlyForScreen_expandsAndResets() {
        val scene = SceneEntity(id = 1L, name = "Main Live", isDefault = true, canvasMode = CanvasMode.LANDSCAPE.id)
        val screenSource = SourceEntity(
            id = 10L,
            sceneId = 1L,
            sourceType = SourceType.SCREEN,
            sourceName = "Screen Share",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            zIndex = 0,
            configJson = "{\"scaleMode\":\"FIT\"}"
        )
        val textSource = SourceEntity(
            id = 11L,
            sceneId = 1L,
            sourceType = SourceType.TEXT,
            sourceName = "Title",
            posX = 0.1f,
            posY = 0.1f,
            width = 0.8f,
            height = 0.12f,
            zIndex = 1,
            configJson = "{\"text\":\"LIVE\"}"
        )

        var selectedSourceId by mutableStateOf<Long?>(screenSource.id)
        var screenLook by mutableStateOf(ScreenLookSettings.DEFAULT)

        composeRule.setContent {
            LiveStudioScreen(
                scenes = listOf(scene),
                selectedSceneId = scene.id,
                sources = listOf(screenSource, textSource),
                selectedSourceId = selectedSourceId,
                streamState = StreamState.IDLE,
                isBrbActive = false,
                screenLookSettings = screenLook,
                onUpdateScreenLook = { screenLook = it.sanitized() },
                onResetScreenLook = {
                    screenLook = screenLook.copy(saturationPercent = 100, brightness = 0, sharpness = 0)
                },
                onSelectScene = {},
                onSelectSource = { selectedSourceId = it },
                onToggleBrb = {},
                onNavigate = {}
            )
        }

        // Screen layer selected: card & warning visible, switch OFF, sliders collapsed
        composeRule.onNodeWithTag("screen_look_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Screen Look").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("May cause lag on some devices").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("screen_look_switch").performScrollTo().assertIsOff()
        assertEquals(0, composeRule.onAllNodesWithTag("screen_look_saturation_slider").fetchSemanticsNodes().size)

        // Toggle ON -> sliders and Reset button appear
        composeRule.onNodeWithTag("screen_look_switch").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_look_switch").assertIsOn()
        composeRule.onNodeWithTag("screen_look_saturation_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("screen_look_brightness_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("screen_look_sharpness_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("screen_look_saturation_label").performScrollTo().assertTextEquals("100%")
        composeRule.onNodeWithTag("screen_look_brightness_label").performScrollTo().assertTextEquals("0")
        composeRule.onNodeWithTag("screen_look_sharpness_label").performScrollTo().assertTextEquals("0")

        // Adjust values and verify labels + Reset button restores 100% / 0 / 0
        composeRule.runOnUiThread {
            screenLook = ScreenLookSettings(enabled = true, saturationPercent = 160, brightness = 25, sharpness = 75)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_look_saturation_label").assertTextEquals("160%")
        composeRule.onNodeWithTag("screen_look_brightness_label").assertTextEquals("+25")
        composeRule.onNodeWithTag("screen_look_sharpness_label").assertTextEquals("75")

        composeRule.onNodeWithTag("screen_look_reset_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ScreenLookSettings(enabled = true, saturationPercent = 100, brightness = 0, sharpness = 0), screenLook)
        composeRule.onNodeWithTag("screen_look_saturation_label").assertTextEquals("100%")
        composeRule.onNodeWithTag("screen_look_brightness_label").assertTextEquals("0")
        composeRule.onNodeWithTag("screen_look_sharpness_label").assertTextEquals("0")

        // Select Text overlay layer -> Screen Look card must NOT appear
        composeRule.runOnUiThread {
            selectedSourceId = textSource.id
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("screen_look_card").fetchSemanticsNodes().size)
    }

    @Test
    fun perSceneScreenColorAdjustments_persistIndependentlyInRoom_andResetRestoresDefaults() = runBlocking {
        val gamingSceneId = sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Scene 1 Gaming", displayOrder = 0, isDefault = true, canvasMode = CanvasMode.LANDSCAPE.id)
        )
        val lobbySceneId = sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Scene 2 Lobby/Chat", displayOrder = 1, isDefault = false, canvasMode = CanvasMode.LANDSCAPE.id)
        )

        val gamingAdj = ScreenColorAdjustments(brightness = 0.25f, contrast = 1.3f, saturation = 1.6f)
        val lobbyAdj = ScreenColorAdjustments(brightness = -0.20f, contrast = 0.85f, saturation = 0.4f)

        val gamingScreen = SourceEntity(
            sceneId = gamingSceneId,
            sourceType = SourceType.SCREEN,
            sourceName = "Gaming Screen",
            posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
            configJson = "{\"scaleMode\":\"CROP\"}"
        ).withScreenColorAdjustments(gamingAdj)

        val lobbyScreen = SourceEntity(
            sceneId = lobbySceneId,
            sourceType = SourceType.SCREEN,
            sourceName = "Lobby Screen",
            posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
            configJson = "{\"scaleMode\":\"FIT\"}"
        ).withScreenColorAdjustments(lobbyAdj)

        val gamingId = sourceDb.sourceDao().insertSource(gamingScreen)
        val lobbyId = sourceDb.sourceDao().insertSource(lobbyScreen)

        val loadedGaming = sourceDb.sourceDao().getSourcesForSceneList(gamingSceneId).single { it.id == gamingId }
        val loadedLobby = sourceDb.sourceDao().getSourcesForSceneList(lobbySceneId).single { it.id == lobbyId }

        // Independent per-scene values persisted alongside scaleMode
        assertEquals("CROP", JSONObject(loadedGaming.configJson).optString("scaleMode"))
        assertEquals("FIT", JSONObject(loadedLobby.configJson).optString("scaleMode"))
        assertEquals(0.25f, loadedGaming.getScreenColorAdjustments().brightness, 0.001f)
        assertEquals(1.3f, loadedGaming.getScreenColorAdjustments().contrast, 0.001f)
        assertEquals(1.6f, loadedGaming.getScreenColorAdjustments().saturation, 0.001f)

        assertEquals(-0.20f, loadedLobby.getScreenColorAdjustments().brightness, 0.001f)
        assertEquals(0.85f, loadedLobby.getScreenColorAdjustments().contrast, 0.001f)
        assertEquals(0.4f, loadedLobby.getScreenColorAdjustments().saturation, 0.001f)

        // Resetting Gaming scene restores neutral defaults without touching Lobby scene
        val resetGaming = loadedGaming.withScreenColorAdjustments(ScreenColorAdjustments.DEFAULT)
        sourceDb.sourceDao().updateSource(resetGaming)

        val reloadedGaming = sourceDb.sourceDao().getSourcesForSceneList(gamingSceneId).single()
        val reloadedLobby = sourceDb.sourceDao().getSourcesForSceneList(lobbySceneId).single()
        assertTrue(reloadedGaming.getScreenColorAdjustments().isNeutral())
        assertEquals("CROP", JSONObject(reloadedGaming.configJson).optString("scaleMode"))
        assertEquals(-0.20f, reloadedLobby.getScreenColorAdjustments().brightness, 0.001f)
        assertEquals(0.85f, reloadedLobby.getScreenColorAdjustments().contrast, 0.001f)
        assertEquals(0.4f, reloadedLobby.getScreenColorAdjustments().saturation, 0.001f)

        // Clamping and NaN handling
        val clamped = ScreenColorAdjustments(brightness = 2.0f, contrast = Float.NaN, saturation = -1.0f).sanitized()
        assertEquals(0.5f, clamped.brightness, 0.001f)
        assertEquals(1.0f, clamped.contrast, 0.001f)
        assertEquals(0.0f, clamped.saturation, 0.001f)
    }

    @Test
    fun compositor_perLayerScreenColorAdjustments_applyBrightnessContrastRec709Saturation_independently() {
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(160, 90)
        compositor.setScreenLookSettings(ScreenLookSettings.DEFAULT)

        val screenBmp = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(180, 60, 60))
        }
        val camBmp = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(30, 200, 150))
        }
        compositor.updateScreenFrame(screenBmp)
        compositor.updateCameraFrame(camBmp)

        val camSource = SourceEntity(
            id = 99L, sceneId = 1L, sourceType = SourceType.CAMERA, sourceName = "Cam",
            posX = 0.7f, posY = 0.1f, width = 0.25f, height = 0.4f, zIndex = 1,
            configJson = "{\"shape\":\"RECTANGULAR\"}"
        )
        val gamingScreen = SourceEntity(
            id = 1L, sceneId = 1L, sourceType = SourceType.SCREEN, sourceName = "Gaming",
            posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
            configJson = "{\"scaleMode\":\"STRETCH\"}"
        ).withScreenColorAdjustments(
            ScreenColorAdjustments(brightness = 0.2f, contrast = 1.2f, saturation = 0.0f)
        )
        val lobbyScreen = SourceEntity(
            id = 2L, sceneId = 2L, sourceType = SourceType.SCREEN, sourceName = "Lobby",
            posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
            configJson = "{\"scaleMode\":\"STRETCH\"}"
        ).withScreenColorAdjustments(
            ScreenColorAdjustments(brightness = -0.2f, contrast = 1.0f, saturation = 1.8f)
        )

        val outGaming = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outGaming), listOf(gamingScreen, camSource))
        val gamingPx = outGaming.getPixel(40, 45)
        val gamingCamPx = outGaming.getPixel(130, 27)

        // Gaming has saturation=0.0 (grayscale), brightness=+0.2, contrast=1.2
        assertTrue(
            "Expected grayscale on Gaming screen layer, got R=${Color.red(gamingPx)} G=${Color.green(gamingPx)} B=${Color.blue(gamingPx)}",
            abs(Color.red(gamingPx) - Color.green(gamingPx)) <= 3 &&
                abs(Color.green(gamingPx) - Color.blue(gamingPx)) <= 3
        )
        assertEquals(Color.rgb(30, 200, 150), gamingCamPx)

        val outLobby = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outLobby), listOf(lobbyScreen, camSource))
        val lobbyPx = outLobby.getPixel(40, 45)
        val lobbyCamPx = outLobby.getPixel(130, 27)

        // Lobby: brightness=-0.2 (180->129, 60->9), Rec.709 sat=1.8 -> R≈205, G/B clamped to 0
        assertTrue("Expected Lobby screen layer to remain red-saturated, got R=${Color.red(lobbyPx)} G=${Color.green(lobbyPx)}", Color.red(lobbyPx) > Color.green(lobbyPx) + 80)
        assertTrue("Expected Rec.709 red boost near 205, got R=${Color.red(lobbyPx)}", abs(Color.red(lobbyPx) - 205) <= 4)
        assertTrue("Expected green clamped to 0, got G=${Color.green(lobbyPx)}", Color.green(lobbyPx) <= 2)
        assertEquals(Color.rgb(30, 200, 150), lobbyCamPx)

        // Pure brightness -0.2 (contrast=1.0, saturation=1.0) darkens RGB(180,60,60) -> ~RGB(129,9,9)
        val darkenedOnly = gamingScreen.withScreenColorAdjustments(
            ScreenColorAdjustments(brightness = -0.2f, contrast = 1.0f, saturation = 1.0f)
        )
        val outDarkOnly = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outDarkOnly), listOf(darkenedOnly, camSource))
        val darkOnlyPx = outDarkOnly.getPixel(40, 45)
        assertTrue("Expected darkened red near 129, got ${Color.red(darkOnlyPx)}", abs(Color.red(darkOnlyPx) - 129) <= 3)
        assertTrue("Expected darkened green near 9, got ${Color.green(darkOnlyPx)}", abs(Color.green(darkOnlyPx) - 9) <= 3)
        outDarkOnly.recycle()

        // Resetting back to neutral matches original pixel values
        val neutralScreen = gamingScreen.withScreenColorAdjustments(ScreenColorAdjustments.DEFAULT)
        val outNeutral = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outNeutral), listOf(neutralScreen, camSource))
        assertEquals(Color.rgb(180, 60, 60), outNeutral.getPixel(40, 45))

        screenBmp.recycle()
        camBmp.recycle()
        outGaming.recycle()
        outLobby.recycle()
        outNeutral.recycle()
    }

    @Test
    fun liveStudioScreen_colorAndBrightnessCard_visibleOnlyForScreen_andResetsToDefaults() {
        val scene = SceneEntity(id = 1L, name = "Gaming", isDefault = true, canvasMode = CanvasMode.LANDSCAPE.id)
        val initialScreen = SourceEntity(
            id = 10L,
            sceneId = 1L,
            sourceType = SourceType.SCREEN,
            sourceName = "Screen Share",
            posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
            configJson = "{\"scaleMode\":\"FIT\"}"
        ).withScreenColorAdjustments(
            ScreenColorAdjustments(brightness = 0.25f, contrast = 1.2f, saturation = 1.5f)
        )
        val textSource = SourceEntity(
            id = 11L,
            sceneId = 1L,
            sourceType = SourceType.TEXT,
            sourceName = "Title",
            posX = 0.1f, posY = 0.1f, width = 0.8f, height = 0.12f, zIndex = 1,
            configJson = "{\"text\":\"LIVE\"}"
        )

        var currentScreen by mutableStateOf(initialScreen)
        var selectedSourceId by mutableStateOf<Long?>(initialScreen.id)

        composeRule.setContent {
            LiveStudioScreen(
                scenes = listOf(scene),
                selectedSceneId = scene.id,
                sources = listOf(currentScreen, textSource),
                selectedSourceId = selectedSourceId,
                streamState = StreamState.IDLE,
                isBrbActive = false,
                onUpdateSourceConfig = { id, cfg ->
                    if (id == currentScreen.id) currentScreen = currentScreen.copy(configJson = cfg)
                },
                onSelectScene = {},
                onSelectSource = { selectedSourceId = it },
                onToggleBrb = {},
                onNavigate = {}
            )
        }

        composeRule.onNodeWithTag("screen_color_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Color & Brightness").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("screen_color_brightness_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("screen_color_saturation_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("screen_color_contrast_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("screen_color_brightness_label").performScrollTo().assertTextEquals("+25%")
        composeRule.onNodeWithTag("screen_color_saturation_label").performScrollTo().assertTextEquals("150%")
        composeRule.onNodeWithTag("screen_color_contrast_label").performScrollTo().assertTextEquals("120%")

        // Click Reset -> restores 0%, 100%, 100%
        composeRule.onNodeWithTag("screen_color_reset_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(currentScreen.getScreenColorAdjustments().isNeutral())
        composeRule.onNodeWithTag("screen_color_brightness_label").assertTextEquals("0%")
        composeRule.onNodeWithTag("screen_color_saturation_label").assertTextEquals("100%")
        composeRule.onNodeWithTag("screen_color_contrast_label").assertTextEquals("100%")

        // Non-Screen layer selected -> Color & Brightness card must NOT appear
        composeRule.runOnUiThread {
            selectedSourceId = textSource.id
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("screen_color_card").fetchSemanticsNodes().size)
    }
}
