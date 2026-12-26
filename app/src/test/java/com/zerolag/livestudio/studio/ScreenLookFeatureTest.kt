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
import com.zerolag.livestudio.data.models.ScreenLookSettings
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.models.getScreenLookSettings
import com.zerolag.livestudio.data.models.getScreenLookSettingsOrNull
import com.zerolag.livestudio.data.models.withScreenLookSettings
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
    fun perSceneScreenLook_persistsIndependentlyInRoom_andResetLeavesOtherSceneUntouched() = runBlocking {
        val scene1Id = sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Scene 1 Gaming", displayOrder = 0, isDefault = true, canvasMode = CanvasMode.LANDSCAPE.id)
        )
        val scene2Id = sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Scene 2 Lobby", displayOrder = 1, isDefault = false, canvasMode = CanvasMode.LANDSCAPE.id)
        )

        val scene1Look = ScreenLookSettings(enabled = true, saturationPercent = 165, brightness = 22, sharpness = 70)
        val scene2Look = ScreenLookSettings(enabled = true, saturationPercent = 40, brightness = -18, sharpness = 15)

        val scene1Screen = SourceEntity(
            sceneId = scene1Id,
            sourceType = SourceType.SCREEN,
            sourceName = "Gaming Screen",
            posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
            configJson = "{\"scaleMode\":\"CROP\"}"
        ).withScreenLookSettings(scene1Look)

        val scene2Screen = SourceEntity(
            sceneId = scene2Id,
            sourceType = SourceType.SCREEN,
            sourceName = "Lobby Screen",
            posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
            configJson = "{\"scaleMode\":\"FIT\"}"
        ).withScreenLookSettings(scene2Look)

        val id1 = sourceDb.sourceDao().insertSource(scene1Screen)
        val id2 = sourceDb.sourceDao().insertSource(scene2Screen)

        val loaded1 = sourceDb.sourceDao().getSourcesForSceneList(scene1Id).single { it.id == id1 }
        val loaded2 = sourceDb.sourceDao().getSourcesForSceneList(scene2Id).single { it.id == id2 }

        // Independent values persisted alongside scaleMode
        assertEquals("CROP", JSONObject(loaded1.configJson).optString("scaleMode"))
        assertEquals("FIT", JSONObject(loaded2.configJson).optString("scaleMode"))
        assertEquals(scene1Look, loaded1.getScreenLookSettingsOrNull())
        assertEquals(scene2Look, loaded2.getScreenLookSettingsOrNull())

        // Changing saturation & resetting on Scene 1 must NOT affect Scene 2
        val updated1 = loaded1.withScreenLookSettings(
            scene1Look.copy(saturationPercent = 100, brightness = 0, sharpness = 0)
        )
        sourceDb.sourceDao().updateSource(updated1)

        val reloaded1 = sourceDb.sourceDao().getSourcesForSceneList(scene1Id).single()
        val reloaded2 = sourceDb.sourceDao().getSourcesForSceneList(scene2Id).single()
        assertEquals(
            ScreenLookSettings(enabled = true, saturationPercent = 100, brightness = 0, sharpness = 0),
            reloaded1.getScreenLookSettings()
        )
        assertEquals("CROP", JSONObject(reloaded1.configJson).optString("scaleMode"))
        assertEquals(scene2Look, reloaded2.getScreenLookSettings())

        // Non-screen layer returns null / neutral default
        val textLayer = SourceEntity(
            sceneId = scene1Id, sourceType = SourceType.TEXT, sourceName = "Title",
            configJson = "{\"text\":\"LIVE\"}"
        )
        assertEquals(null, textLayer.getScreenLookSettingsOrNull())
        assertEquals(ScreenLookSettings.DEFAULT, textLayer.getScreenLookSettings())
    }

    @Test
    fun compositor_perLayerScreenLook_appliesIndependentlyToEachScreenLayer_andNotOverlays() {
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(160, 90)
        compositor.setScreenLookSettings(ScreenLookSettings.DEFAULT)

        val screenBmp = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(220, 40, 40))
        }
        val camBmp = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(20, 210, 180))
        }
        compositor.updateScreenFrame(screenBmp)
        compositor.updateCameraFrame(camBmp)

        val camSource = SourceEntity(
            id = 99L, sceneId = 1L, sourceType = SourceType.CAMERA, sourceName = "Cam",
            posX = 0.7f, posY = 0.1f, width = 0.25f, height = 0.4f, zIndex = 1,
            configJson = "{\"shape\":\"RECTANGULAR\"}"
        )
        val screenGray = SourceEntity(
            id = 1L, sceneId = 1L, sourceType = SourceType.SCREEN, sourceName = "Scene 1 Screen",
            posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
            configJson = "{\"scaleMode\":\"STRETCH\"}"
        ).withScreenLookSettings(
            ScreenLookSettings(enabled = true, saturationPercent = 0, brightness = 0, sharpness = 0)
        )
        val screenBrightRed = SourceEntity(
            id = 2L, sceneId = 2L, sourceType = SourceType.SCREEN, sourceName = "Scene 2 Screen",
            posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
            configJson = "{\"scaleMode\":\"STRETCH\"}"
        ).withScreenLookSettings(
            ScreenLookSettings(enabled = true, saturationPercent = 100, brightness = 30, sharpness = 0)
        )
        val screenDefault = SourceEntity(
            id = 3L, sceneId = 3L, sourceType = SourceType.SCREEN, sourceName = "Scene 3 Screen",
            posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
            configJson = "{\"scaleMode\":\"STRETCH\"}"
        )

        // Scene 1: grayscale screen, untouched camera
        val out1 = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(out1), listOf(screenGray, camSource))
        val px1 = out1.getPixel(40, 45)
        assertTrue(
            "Expected grayscale for Scene 1, got R=${Color.red(px1)} G=${Color.green(px1)} B=${Color.blue(px1)}",
            abs(Color.red(px1) - Color.green(px1)) <= 3 &&
                abs(Color.green(px1) - Color.blue(px1)) <= 3
        )
        assertEquals(Color.rgb(20, 210, 180), out1.getPixel(130, 27))

        // Scene 2: keeps vibrant red + brighter, completely unaffected by Scene 1
        val out2 = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(out2), listOf(screenBrightRed, camSource))
        val px2 = out2.getPixel(40, 45)
        assertTrue("Expected bright red for Scene 2, got R=${Color.red(px2)} G=${Color.green(px2)}", Color.red(px2) > 235 && Color.green(px2) > 90)
        assertEquals(Color.rgb(20, 210, 180), out2.getPixel(130, 27))

        // Scene 3: no per-layer Screen Look set -> neutral default pixels
        val out3 = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(out3), listOf(screenDefault, camSource))
        assertEquals(Color.rgb(220, 40, 40), out3.getPixel(40, 45))
        assertEquals(Color.rgb(20, 210, 180), out3.getPixel(130, 27))

        // Even if global screenLookSettings is set to grayscale, Scene 2's own Screen Look overrides it cleanly
        compositor.setScreenLookSettings(ScreenLookSettings(enabled = true, saturationPercent = 0))
        val out2Override = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(out2Override), listOf(screenBrightRed, camSource))
        val px2Override = out2Override.getPixel(40, 45)
        assertTrue("Per-layer Screen Look must override global Screen Look, got R=${Color.red(px2Override)} G=${Color.green(px2Override)}", Color.red(px2Override) > 235 && Color.green(px2Override) > 90)

        screenBmp.recycle()
        camBmp.recycle()
        out1.recycle()
        out2.recycle()
        out3.recycle()
        out2Override.recycle()
    }

    @Test
    fun liveStudioScreen_removesColorAndBrightnessCard_andIsolatesScreenLookPerLayer() {
        val scene1 = SceneEntity(id = 1L, name = "Scene 1", isDefault = true, canvasMode = CanvasMode.LANDSCAPE.id)
        val scene2 = SceneEntity(id = 2L, name = "Scene 2", isDefault = false, canvasMode = CanvasMode.LANDSCAPE.id)

        val initialLook1 = ScreenLookSettings(enabled = true, saturationPercent = 160, brightness = 20, sharpness = 50)
        val initialLook2 = ScreenLookSettings(enabled = true, saturationPercent = 55, brightness = -15, sharpness = 10)

        var screen1 by mutableStateOf(
            SourceEntity(
                id = 10L, sceneId = 1L, sourceType = SourceType.SCREEN, sourceName = "Screen 1",
                posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
                configJson = "{\"scaleMode\":\"FIT\"}"
            ).withScreenLookSettings(initialLook1)
        )
        var screen2 by mutableStateOf(
            SourceEntity(
                id = 20L, sceneId = 2L, sourceType = SourceType.SCREEN, sourceName = "Screen 2",
                posX = 0f, posY = 0f, width = 1f, height = 1f, zIndex = 0,
                configJson = "{\"scaleMode\":\"FIT\"}"
            ).withScreenLookSettings(initialLook2)
        )

        var activeSceneId by mutableStateOf(scene1.id)
        var selectedSourceId by mutableStateOf<Long?>(screen1.id)

        composeRule.setContent {
            val activeSources = if (activeSceneId == scene1.id) listOf(screen1) else listOf(screen2)
            LiveStudioScreen(
                scenes = listOf(scene1, scene2),
                selectedSceneId = activeSceneId,
                sources = activeSources,
                selectedSourceId = selectedSourceId,
                streamState = StreamState.IDLE,
                isBrbActive = false,
                onUpdateScreenLookForSource = { id, next ->
                    if (id == screen1.id) screen1 = screen1.withScreenLookSettings(next)
                    if (id == screen2.id) screen2 = screen2.withScreenLookSettings(next)
                },
                onResetScreenLookForSource = { id ->
                    if (id == screen1.id) {
                        val cur = screen1.getScreenLookSettings()
                        screen1 = screen1.withScreenLookSettings(cur.copy(saturationPercent = 100, brightness = 0, sharpness = 0))
                    }
                    if (id == screen2.id) {
                        val cur = screen2.getScreenLookSettings()
                        screen2 = screen2.withScreenLookSettings(cur.copy(saturationPercent = 100, brightness = 0, sharpness = 0))
                    }
                },
                onSelectScene = { activeSceneId = it },
                onSelectSource = { selectedSourceId = it },
                onToggleBrb = {},
                onNavigate = {}
            )
        }

        // 1) Duplicate "Color & Brightness" card must NOT exist
        assertEquals(0, composeRule.onAllNodesWithTag("screen_color_card").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("screen_color_reset_button").fetchSemanticsNodes().size)

        // 2) Scene 1 Screen Look shows its own values
        composeRule.onNodeWithTag("screen_look_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("screen_look_saturation_label").performScrollTo().assertTextEquals("160%")
        composeRule.onNodeWithTag("screen_look_brightness_label").performScrollTo().assertTextEquals("+20")
        composeRule.onNodeWithTag("screen_look_sharpness_label").performScrollTo().assertTextEquals("50")

        // Reset Scene 1 -> only Scene 1 resets
        composeRule.onNodeWithTag("screen_look_reset_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(
            ScreenLookSettings(enabled = true, saturationPercent = 100, brightness = 0, sharpness = 0),
            screen1.getScreenLookSettings()
        )
        assertEquals(initialLook2, screen2.getScreenLookSettings())
        composeRule.onNodeWithTag("screen_look_saturation_label").assertTextEquals("100%")

        // 3) Switch to Scene 2 -> shows Scene 2's untouched independent Screen Look values
        composeRule.runOnUiThread {
            activeSceneId = scene2.id
            selectedSourceId = screen2.id
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_look_saturation_label").performScrollTo().assertTextEquals("55%")
        composeRule.onNodeWithTag("screen_look_brightness_label").performScrollTo().assertTextEquals("-15")
        composeRule.onNodeWithTag("screen_look_sharpness_label").performScrollTo().assertTextEquals("10")
    }
}
