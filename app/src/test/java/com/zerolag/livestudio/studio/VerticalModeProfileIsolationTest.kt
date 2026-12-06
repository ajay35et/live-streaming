package com.zerolag.livestudio.studio

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.backup.BackupImportMode
import com.zerolag.livestudio.data.backup.BackupManager
import com.zerolag.livestudio.data.database.AppDatabase
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.util.SessionReportGenerator
import com.zerolag.livestudio.util.StreamDiagnosticLogger
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.zerolag.livestudio.ui.screens.LiveStudioScreen
import com.zerolag.livestudio.ui.viewmodel.StudioViewModel
import org.junit.Rule
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VerticalModeProfileIsolationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Application
    private lateinit var sourceDb: AppDatabase
    private lateinit var targetDb: AppDatabase
    private lateinit var studioPrefs: StudioPreferences

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("studio_scale_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        StreamDiagnosticLogger.clear()
        sourceDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        targetDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        studioPrefs = StudioPreferences(context)
    }

    @After
    fun tearDown() {
        sourceDb.close()
        targetDb.close()
        StreamDiagnosticLogger.clear()
    }

    @Test
    fun migration3To4_preservesExistingScenesAsLandscape() {
        val dbName = "migration_test_v3_v4.db"
        context.deleteDatabase(dbName)

        val callback = object : SupportSQLiteOpenHelper.Callback(3) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS scenes (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        displayOrder INTEGER NOT NULL,
                        isDefault INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sources (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        sceneId INTEGER NOT NULL,
                        sourceType TEXT NOT NULL,
                        sourceName TEXT NOT NULL,
                        posX REAL NOT NULL,
                        posY REAL NOT NULL,
                        width REAL NOT NULL,
                        height REAL NOT NULL,
                        rotation REAL NOT NULL,
                        opacity REAL NOT NULL,
                        isVisible INTEGER NOT NULL,
                        isLocked INTEGER NOT NULL,
                        zIndex INTEGER NOT NULL,
                        configJson TEXT NOT NULL,
                        FOREIGN KEY(sceneId) REFERENCES scenes(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO scenes (id, name, displayOrder, isDefault) VALUES (1, 'Main Live', 0, 1)")
                db.execSQL("INSERT INTO scenes (id, name, displayOrder, isDefault) VALUES (2, 'BRB Scene', 1, 0)")
                db.execSQL(
                    """
                    INSERT INTO sources (id, sceneId, sourceType, sourceName, posX, posY, width, height, rotation, opacity, isVisible, isLocked, zIndex, configJson)
                    VALUES (10, 1, 'SCREEN', 'Gameplay', 0.0, 0.0, 1.0, 1.0, 0.0, 1.0, 1, 0, 0, '{"scaleMode":"FIT"}')
                    """.trimIndent()
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(callback)
                .build()
        )
        val sqliteDb = helper.writableDatabase
        AppDatabase.MIGRATION_3_4.migrate(sqliteDb)

        sqliteDb.query("SELECT id, name, canvasMode FROM scenes ORDER BY id ASC").use { cursor ->
            assertEquals(2, cursor.count)
            assertTrue(cursor.moveToFirst())
            assertEquals("Main Live", cursor.getString(1))
            assertEquals("LANDSCAPE", cursor.getString(2))
            assertTrue(cursor.moveToNext())
            assertEquals("BRB Scene", cursor.getString(1))
            assertEquals("LANDSCAPE", cursor.getString(2))
        }
        sqliteDb.query("SELECT COUNT(*) FROM sources WHERE sceneId = 1").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
        helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun sceneQueriesAndScalePrefs_areStrictlyIsolatedByCanvasMode() = runBlocking {
        sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Landscape Main", displayOrder = 0, isDefault = true, canvasMode = CanvasMode.LANDSCAPE.id)
        )
        sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Vertical Shorts 1", displayOrder = 0, isDefault = true, canvasMode = CanvasMode.VERTICAL.id)
        )
        sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Vertical BRB", displayOrder = 1, isDefault = false, canvasMode = CanvasMode.VERTICAL.id)
        )

        val landscapeScenes = sourceDb.sceneDao().getScenesByModeSync(CanvasMode.LANDSCAPE.id)
        val verticalScenes = sourceDb.sceneDao().getScenesByModeSync(CanvasMode.VERTICAL.id)

        assertEquals(listOf("Landscape Main"), landscapeScenes.map { it.name })
        assertEquals(listOf("Vertical Shorts 1", "Vertical BRB"), verticalScenes.map { it.name })

        assertEquals(ScreenScaleMode.FIT, studioPrefs.getScreenScaleModeForCanvasSync(CanvasMode.LANDSCAPE))
        assertEquals(ScreenScaleMode.FIT_BLUR, studioPrefs.getScreenScaleModeForCanvasSync(CanvasMode.VERTICAL))

        studioPrefs.setScreenScaleModeForCanvas(CanvasMode.VERTICAL, ScreenScaleMode.CROP)
        assertEquals(ScreenScaleMode.FIT, studioPrefs.getScreenScaleModeForCanvasSync(CanvasMode.LANDSCAPE))
        assertEquals(ScreenScaleMode.CROP, studioPrefs.getScreenScaleModeForCanvasSync(CanvasMode.VERTICAL))
    }

    @Test
    fun backupExportImport_preservesCanvasMode_andDefaultsLegacyBackupsToLandscape() = runBlocking {
        val lId = sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Main Live", displayOrder = 0, isDefault = true, canvasMode = CanvasMode.LANDSCAPE.id)
        )
        val vId = sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Vertical Live", displayOrder = 0, isDefault = true, canvasMode = CanvasMode.VERTICAL.id)
        )
        sourceDb.sourceDao().insertSource(
            SourceEntity(
                sceneId = vId,
                sourceType = SourceType.SCREEN,
                sourceName = "Screen Share Feed",
                posX = 0f,
                posY = 0f,
                width = 1f,
                height = 1f,
                configJson = "{\"scaleMode\":\"FIT_BLUR\",\"cropOffsetX\":0.5}"
            )
        )
        sourceDb.sourceDao().insertSource(
            SourceEntity(
                sceneId = lId,
                sourceType = SourceType.TEXT,
                sourceName = "Banner",
                posX = 0.1f,
                posY = 0.1f,
                width = 0.5f,
                height = 0.1f,
                configJson = "{\"text\":\"LIVE\"}"
            )
        )

        val export = BackupManager.exportBackup(context, sourceDb, studioPrefs)
        val parsed = BackupManager.parseAndValidateBackup(export.jsonString)
        assertEquals(2, parsed.scenes.size)
        assertEquals(CanvasMode.LANDSCAPE.id, parsed.scenes.first { it.name == "Main Live" }.canvasMode)
        assertEquals(CanvasMode.VERTICAL.id, parsed.scenes.first { it.name == "Vertical Live" }.canvasMode)

        val result = BackupManager.importBackup(
            context = context,
            parsedBackup = parsed,
            mode = BackupImportMode.REPLACE_ALL,
            database = targetDb,
            studioPrefs = studioPrefs,
            applyToRuntimeEngine = false
        )
        assertEquals(2, result.importedSceneCount)
        assertEquals(1, targetDb.sceneDao().getScenesByModeSync(CanvasMode.LANDSCAPE.id).size)
        assertEquals(1, targetDb.sceneDao().getScenesByModeSync(CanvasMode.VERTICAL.id).size)

        val legacyJson = JSONObject().apply {
            put("backupVersion", BackupManager.BACKUP_VERSION)
            put("appVersion", "1.0")
            put("scenes", JSONArray().apply {
                put(JSONObject().apply {
                    put("name", "Legacy Scene")
                    put("displayOrder", 0)
                    put("isDefault", true)
                    put("sources", JSONArray().apply {
                        put(JSONObject().apply {
                            put("sourceType", "TEXT")
                            put("sourceName", "Legacy Text")
                            put("posX", 0.1)
                            put("posY", 0.2)
                            put("width", 0.5)
                            put("height", 0.1)
                            put("rotation", 0.0)
                            put("opacity", 1.0)
                            put("isVisible", true)
                            put("isLocked", false)
                            put("zIndex", 0)
                            put("configJson", "{\"text\":\"OLD\"}")
                        })
                    })
                })
            })
        }.toString()
        val parsedLegacy = BackupManager.parseAndValidateBackup(legacyJson)
        assertEquals(CanvasMode.LANDSCAPE.id, parsedLegacy.scenes.single().canvasMode)
        assertEquals(100, parsedLegacy.scenes.single().sources.single().sizePercent)
        BackupManager.importBackup(
            context = context,
            parsedBackup = parsedLegacy,
            mode = BackupImportMode.REPLACE_ALL,
            database = targetDb,
            studioPrefs = studioPrefs,
            applyToRuntimeEngine = false
        )
        assertEquals(listOf("Legacy Scene"), targetDb.sceneDao().getScenesByModeSync(CanvasMode.LANDSCAPE.id).map { it.name })
        assertTrue(targetDb.sceneDao().getScenesByModeSync(CanvasMode.VERTICAL.id).isEmpty())
    }

    @Test
    fun outputDimensionsAndScaleOptions_matchLandscapeAndVerticalSpecs() {
        assertEquals(720 to 1280, RtmpStreamEngine.computeStreamOutputDimensions("720p", "LANDSCAPE", ScreenScaleMode.FIT_BLUR, 1280, 720, canvasMode = CanvasMode.VERTICAL))
        assertEquals(1080 to 1920, RtmpStreamEngine.computeStreamOutputDimensions("1080p", "LANDSCAPE", ScreenScaleMode.CROP, 1920, 1080, canvasMode = CanvasMode.VERTICAL))
        assertEquals(480 to 854, RtmpStreamEngine.computeStreamOutputDimensions("480p", "LANDSCAPE", ScreenScaleMode.STRETCH, 854, 480, canvasMode = CanvasMode.VERTICAL))

        assertEquals(1280 to 720, RtmpStreamEngine.computeStreamOutputDimensions("720p", "LANDSCAPE", ScreenScaleMode.FIT, 1280, 720, canvasMode = CanvasMode.LANDSCAPE))
        assertEquals(1920 to 1080, RtmpStreamEngine.computeStreamOutputDimensions("1080p", "LANDSCAPE", ScreenScaleMode.FIT, 1920, 1080, canvasMode = CanvasMode.LANDSCAPE))
        assertEquals(854 to 480, RtmpStreamEngine.computeStreamOutputDimensions("480p", "LANDSCAPE", ScreenScaleMode.FIT, 854, 480, canvasMode = CanvasMode.LANDSCAPE))

        assertEquals(
            listOf(ScreenScaleMode.FIT_BLUR, ScreenScaleMode.FIT_NO_BLUR, ScreenScaleMode.CROP, ScreenScaleMode.STRETCH),
            ScreenScaleMode.optionsForMode(CanvasMode.VERTICAL)
        )
        assertEquals(
            listOf(ScreenScaleMode.FIT, ScreenScaleMode.CROP, ScreenScaleMode.MATCH_SOURCE),
            ScreenScaleMode.optionsForMode(CanvasMode.LANDSCAPE)
        )
        assertEquals(ScreenScaleMode.FIT_BLUR, ScreenScaleMode.defaultForMode(CanvasMode.VERTICAL))
        assertEquals(ScreenScaleMode.FIT, ScreenScaleMode.defaultForMode(CanvasMode.LANDSCAPE))
        assertEquals(
            ScreenScaleMode.FIT_BLUR,
            ScreenScaleMode.fromString("UNKNOWN_LEGACY_MODE", fallback = ScreenScaleMode.FIT_BLUR)
        )
    }

    @Test
    fun compositorVerticalScaleModes_fitBlur_cropPan_and_stretch_renderCorrectly() {
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(360, 640)

        val landscapeFrame = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val fc = Canvas(landscapeFrame)
        fc.drawColor(Color.GREEN)
        val pRed = android.graphics.Paint().apply { color = Color.RED }
        val pBlue = android.graphics.Paint().apply { color = Color.BLUE }
        fc.drawRect(0f, 0f, 100f, 180f, pRed)
        fc.drawRect(220f, 0f, 320f, 180f, pBlue)
        compositor.updateScreenFrame(landscapeFrame)

        val fitBlurSource = listOf(
            SourceEntity(
                id = 1L,
                sceneId = 1L,
                sourceType = SourceType.SCREEN,
                sourceName = "Screen",
                posX = 0f,
                posY = 0f,
                width = 1f,
                height = 1f,
                configJson = "{\"scaleMode\":\"FIT_BLUR\"}"
            )
        )
        val outBlur = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        repeat(3) {
            compositor.drawSceneComposition(Canvas(outBlur), fitBlurSource)
        }
        val topBlurPixel = outBlur.getPixel(180, 40)
        val centerPixel = outBlur.getPixel(180, 320)
        assertNotEquals(Color.BLACK, topBlurPixel)
        assertEquals(Color.GREEN, centerPixel)

        val targetRect = Rect(0, 0, 360, 640)
        val rectLeft = Rect()
        val rectCenter = Rect()
        val rectRight = Rect()
        StudioCanvasCompositor.calculateScreenDrawRect(320, 180, targetRect, ScreenScaleMode.CROP, cropOffsetX = 0f).let { rectLeft.set(it) }
        StudioCanvasCompositor.calculateScreenDrawRect(320, 180, targetRect, ScreenScaleMode.CROP, cropOffsetX = 0.5f).let { rectCenter.set(it) }
        StudioCanvasCompositor.calculateScreenDrawRect(320, 180, targetRect, ScreenScaleMode.CROP, cropOffsetX = 1f).let { rectRight.set(it) }

        assertEquals(0, rectLeft.left)
        assertTrue(rectCenter.left < 0)
        assertEquals(360, rectRight.right)
        assertTrue(rectRight.left < rectCenter.left)

        val outCropLeft = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        val outCropRight = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(
            Canvas(outCropLeft),
            listOf(fitBlurSource.first().copy(configJson = "{\"scaleMode\":\"CROP\",\"cropOffsetX\":0.0}"))
        )
        compositor.drawSceneComposition(
            Canvas(outCropRight),
            listOf(fitBlurSource.first().copy(configJson = "{\"scaleMode\":\"CROP\",\"cropOffsetX\":1.0}"))
        )
        assertEquals(Color.RED, outCropLeft.getPixel(180, 320))
        assertEquals(Color.BLUE, outCropRight.getPixel(180, 320))

        val stretchRect = StudioCanvasCompositor.calculateScreenDrawRect(320, 180, targetRect, ScreenScaleMode.STRETCH)
        assertEquals(targetRect, stretchRect)

        landscapeFrame.recycle()
        outBlur.recycle()
        outCropLeft.recycle()
        outCropRight.recycle()
    }

    @Test
    fun sessionReportGenerator_includesModeLineForVerticalAndLandscape() {
        val t0 = 1_732_800_000_000L
        StreamDiagnosticLogger.logEvent(
            "STREAM_START",
            "mode=VERTICAL dims=720x1280 profile=Default res=720p fps=30 host=a.rtmp.youtube.com",
            nowMs = t0
        )
        StreamDiagnosticLogger.logEvent("STREAM_STOP", "durationSec=20 reconnects=0 downtimeMs=0 drops=0", nowMs = t0 + 20_000L)

        val verticalReport = SessionReportGenerator.buildReport(context, nowMs = t0 + 25_000L).fullText
        assertTrue(verticalReport.contains("Mode: Vertical (Beta) 720x1280"))

        StreamDiagnosticLogger.clear()
        StreamDiagnosticLogger.logEvent(
            "STREAM_START",
            "mode=LANDSCAPE dims=1280x720 profile=Default res=720p fps=30 host=a.rtmp.youtube.com",
            nowMs = t0
        )
        StreamDiagnosticLogger.logEvent("STREAM_STOP", "durationSec=20 reconnects=0 downtimeMs=0 drops=0", nowMs = t0 + 20_000L)

        val landscapeReport = SessionReportGenerator.buildReport(context, nowMs = t0 + 25_000L).fullText
        assertTrue(landscapeReport.contains("Mode: Landscape 1280x720"))
    }

    @Test
    fun migration4To5_addsSizePercentDefault100_withoutDataLoss() {
        val dbName = "migration_test_v4_v5.db"
        context.deleteDatabase(dbName)

        val callback = object : SupportSQLiteOpenHelper.Callback(4) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS scenes (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        displayOrder INTEGER NOT NULL,
                        isDefault INTEGER NOT NULL,
                        canvasMode TEXT NOT NULL DEFAULT 'LANDSCAPE',
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sources (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        sceneId INTEGER NOT NULL,
                        sourceType TEXT NOT NULL,
                        sourceName TEXT NOT NULL,
                        posX REAL NOT NULL,
                        posY REAL NOT NULL,
                        width REAL NOT NULL,
                        height REAL NOT NULL,
                        rotation REAL NOT NULL,
                        opacity REAL NOT NULL,
                        isVisible INTEGER NOT NULL,
                        isLocked INTEGER NOT NULL,
                        zIndex INTEGER NOT NULL,
                        configJson TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO scenes (id, name, displayOrder, isDefault, canvasMode, createdAt) VALUES (1, 'Vertical 1', 0, 1, 'VERTICAL', 1000)")
                db.execSQL(
                    """
                    INSERT INTO sources (id, sceneId, sourceType, sourceName, posX, posY, width, height, rotation, opacity, isVisible, isLocked, zIndex, configJson)
                    VALUES (7, 1, 'IMAGE', 'Logo', 0.15, 0.28, 0.70, 0.38, 0.0, 1.0, 1, 0, 1, '{"scaleMode":"FIT"}')
                    """.trimIndent()
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(callback)
                .build()
        )
        val sqliteDb = helper.writableDatabase
        AppDatabase.MIGRATION_4_5.migrate(sqliteDb)

        sqliteDb.query("SELECT id, sourceName, sizePercent FROM sources WHERE id = 7").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Logo", cursor.getString(1))
            assertEquals(100, cursor.getInt(2))
        }
        helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun layerSizeScaling_preservesAspectAndCenter_andPersistsInBackup() = runBlocking {
        val types = listOf(
            SourceType.IMAGE,
            SourceType.VIDEO,
            SourceType.TEXT,
            SourceType.GIF,
            SourceType.SCREEN
        )
        val vId = sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Vertical Sized", displayOrder = 0, isDefault = true, canvasMode = CanvasMode.VERTICAL.id)
        )
        types.forEachIndexed { idx, type ->
            val base = SourceEntity(
                sceneId = vId,
                sourceType = type,
                sourceName = "Layer_${type.name}",
                posX = 0.2f,
                posY = 0.3f,
                width = 0.6f,
                height = 0.3f,
                zIndex = idx
            )
            val scaled85 = StudioViewModel.scaleSourceAroundCenter(
                source = base,
                baseWidth = 0.6f,
                baseHeight = 0.3f,
                centerX = 0.5f,
                centerY = 0.45f,
                targetPercent = 85
            )
            assertEquals(85, scaled85.sizePercent)
            assertEquals(0.51f, scaled85.width, 0.001f)
            assertEquals(0.255f, scaled85.height, 0.001f)
            assertEquals(2.0f, scaled85.width / scaled85.height, 0.001f)
            assertEquals(0.5f, scaled85.posX + scaled85.width / 2f, 0.001f)
            assertEquals(0.45f, scaled85.posY + scaled85.height / 2f, 0.001f)

            val scaled10 = StudioViewModel.scaleSourceAroundCenter(
                source = scaled85,
                baseWidth = 0.6f,
                baseHeight = 0.3f,
                centerX = 0.5f,
                centerY = 0.45f,
                targetPercent = 10
            )
            assertEquals(10, scaled10.sizePercent)
            assertEquals(0.06f, scaled10.width, 0.001f)
            assertEquals(0.03f, scaled10.height, 0.001f)

            val scaled200 = StudioViewModel.scaleSourceAroundCenter(
                source = scaled10,
                baseWidth = 0.6f,
                baseHeight = 0.3f,
                centerX = 0.5f,
                centerY = 0.45f,
                targetPercent = 200
            )
            assertEquals(200, scaled200.sizePercent)
            assertEquals(1.2f, scaled200.width, 0.001f)
            assertEquals(0.6f, scaled200.height, 0.001f)

            sourceDb.sourceDao().insertSource(scaled85)
        }

        val export = BackupManager.exportBackup(context, sourceDb, studioPrefs)
        val parsed = BackupManager.parseAndValidateBackup(export.jsonString)
        BackupManager.importBackup(
            context = context,
            parsedBackup = parsed,
            mode = BackupImportMode.REPLACE_ALL,
            database = targetDb,
            studioPrefs = studioPrefs,
            applyToRuntimeEngine = false
        )
        val restoredScene = targetDb.sceneDao().getScenesByModeSync(CanvasMode.VERTICAL.id).single()
        val restoredSources = targetDb.sourceDao().getSourcesForSceneList(restoredScene.id)
        assertEquals(5, restoredSources.size)
        restoredSources.forEach { src ->
            assertEquals(85, src.sizePercent)
        }
    }

    @Test
    fun verticalUi_compactEmptyPlaceholder_noTemplates_and_layerSizeControls() {
        var mode by androidx.compose.runtime.mutableStateOf(CanvasMode.VERTICAL)
        var selectedId by androidx.compose.runtime.mutableStateOf<Long?>(null)
        var sourcesState by androidx.compose.runtime.mutableStateOf(emptyList<SourceEntity>())

        composeRule.setContent {
            LiveStudioScreen(
                scenes = listOf(SceneEntity(id = 1L, name = "Vertical 1", canvasMode = mode.id)),
                selectedSceneId = 1L,
                sources = sourcesState,
                selectedSourceId = selectedId,
                isLoading = false,
                streamState = com.zerolag.livestudio.data.models.StreamState.IDLE,
                isBrbActive = false,
                canvasDimensions = if (mode == CanvasMode.VERTICAL) 720 to 1280 else 1280 to 720,
                activeCanvasMode = mode,
                onSelectScene = {},
                onSelectSource = { selectedId = it },
                onUpdateSourceSizePercent = { id, pct ->
                    sourcesState = sourcesState.map {
                        if (it.id == id) it.copy(sizePercent = pct.coerceIn(10, 300)) else it
                    }
                },
                onToggleBrb = {},
                onNavigate = {}
            )
        }

        // Requirement 1 & 3: Compact Vertical empty state, no Vertical templates
        composeRule.onNodeWithTag("vertical_empty_canvas_placeholder").assertIsDisplayed()
        composeRule.onNodeWithText("Canvas is empty").assertIsDisplayed()
        composeRule.onNodeWithText("VERTICAL SCENE TEMPLATES").assertDoesNotExist()
        composeRule.onNodeWithTag("vertical_template_gameplay_cam").assertDoesNotExist()
        composeRule.onNodeWithTag("vertical_template_fullscreen").assertDoesNotExist()
        composeRule.onNodeWithTag("vertical_template_brb").assertDoesNotExist()

        // No safe-area guides, no Go Live/Stop buttons, and Fit (No Blur) option present in Vertical
        composeRule.onNodeWithTag("studio_safe_guides_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("vertical_safe_area_guides").assertDoesNotExist()
        composeRule.onNodeWithTag("studio_go_live_button").assertDoesNotExist()
        assertTrue(composeRule.onAllNodesWithText("GO LIVE", ignoreCase = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("END LIVE", ignoreCase = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("studio_quick_scale_section").performScrollTo()
        composeRule.onNodeWithTag("studio_quick_scale_fit_no_blur").performScrollTo().assertIsDisplayed()

        // Landscape keeps its original empty placeholder and still has no Go Live button
        composeRule.runOnUiThread { mode = CanvasMode.LANDSCAPE }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("CANVAS IS EMPTY").assertIsDisplayed()
        composeRule.onNodeWithTag("vertical_empty_canvas_placeholder").assertDoesNotExist()
        composeRule.onNodeWithTag("studio_go_live_button").assertDoesNotExist()
        composeRule.onNodeWithTag("studio_quick_scale_fit_no_blur").assertDoesNotExist()

        // Size slider with 5% step +/- buttons up to 300%
        composeRule.runOnUiThread {
            mode = CanvasMode.VERTICAL
            sourcesState = listOf(
                SourceEntity(
                    id = 99L,
                    sceneId = 1L,
                    sourceType = SourceType.IMAGE,
                    sourceName = "Overlay Badge",
                    posX = 0.2f,
                    posY = 0.2f,
                    width = 0.5f,
                    height = 0.3f,
                    sizePercent = 100
                )
            )
            selectedId = 99L
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("layer_size_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("layer_size_value_label").performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("100%")

        composeRule.onNodeWithTag("layer_size_minus_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("layer_size_value_label").performScrollTo().assertTextEquals("95%")

        composeRule.runOnUiThread {
            sourcesState = sourcesState.map { it.copy(sizePercent = 295) }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("layer_size_value_label").performScrollTo().assertTextEquals("295%")

        composeRule.onNodeWithTag("layer_size_plus_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("layer_size_value_label").performScrollTo().assertTextEquals("300%")

        // Further click at 300% clamps at 300%
        composeRule.onNodeWithTag("layer_size_plus_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("layer_size_value_label").performScrollTo().assertTextEquals("300%")
    }

    @Test
    fun fitNoBlur_preservesAspectRatioWithoutBlur_revealsBackgroundOrSolidCanvas_andPersists() = runBlocking {
        // Invalid/unknown saved value falls back to FIT_BLUR
        context.getSharedPreferences("studio_scale_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("vertical_screen_scale_mode", "BOGUS_OLD_VALUE")
            .commit()
        assertEquals(ScreenScaleMode.FIT_BLUR, studioPrefs.getScreenScaleModeForCanvasSync(CanvasMode.VERTICAL))

        studioPrefs.setScreenScaleModeForCanvas(CanvasMode.VERTICAL, ScreenScaleMode.FIT_NO_BLUR)
        assertEquals(ScreenScaleMode.FIT_NO_BLUR, studioPrefs.getScreenScaleModeForCanvasSync(CanvasMode.VERTICAL))
        assertEquals(ScreenScaleMode.FIT, studioPrefs.getScreenScaleModeForCanvasSync(CanvasMode.LANDSCAPE))

        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(360, 640)

        val screenBmp = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.GREEN)
        }
        compositor.updateScreenFrame(screenBmp)

        val screenSource = SourceEntity(
            id = 10L,
            sceneId = 1L,
            sourceType = SourceType.SCREEN,
            sourceName = "Screen Share",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            zIndex = 1,
            configJson = "{\"scaleMode\":\"FIT_NO_BLUR\"}"
        )

        // Case A: No background layer -> transparent edges over solid #090B12 canvas (no blur)
        val outSolid = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outSolid), listOf(screenSource))
        val expectedCanvasBg = Color.parseColor("#090B12")
        assertEquals(expectedCanvasBg, outSolid.getPixel(180, 40))
        assertEquals(expectedCanvasBg, outSolid.getPixel(180, 600))
        assertEquals(Color.GREEN, outSolid.getPixel(180, 320))

        // Case B: Background image layer (zIndex 0) + SCREEN FIT_NO_BLUR (zIndex 1) + TEXT overlay (zIndex 2)
        val bgFile = java.io.File(context.cacheDir, "test_fit_no_blur_bg.png")
        val bgBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        bgFile.outputStream().use { out ->
            bgBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bgBmp.recycle()
        compositor.preloadImage(bgFile.absolutePath)
        val deadline = System.currentTimeMillis() + 2000L
        val bgLayer = SourceEntity(
            id = 9L,
            sceneId = 1L,
            sourceType = SourceType.IMAGE,
            sourceName = "Wallpaper",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            zIndex = 0,
            configJson = "{\"imageUri\":\"${bgFile.absolutePath}\",\"scaleMode\":\"CROP\"}"
        )
        val overlayLayer = SourceEntity(
            id = 11L,
            sceneId = 1L,
            sourceType = SourceType.TEXT,
            sourceName = "Badge",
            posX = 0.25f,
            posY = 0.78f,
            width = 0.5f,
            height = 0.12f,
            zIndex = 2,
            configJson = "{\"text\":\"LIVE\",\"bgColor\":\"#0000FF\",\"color\":\"#FFFFFF\"}"
        )

        val outWithBg = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        while (System.currentTimeMillis() < deadline) {
            compositor.drawSceneComposition(Canvas(outWithBg), listOf(bgLayer, screenSource, overlayLayer))
            if (outWithBg.getPixel(180, 40) == Color.RED) break
            Thread.sleep(25L)
        }
        assertEquals(Color.RED, outWithBg.getPixel(180, 40))
        assertEquals(Color.GREEN, outWithBg.getPixel(180, 320))
        assertEquals(Color.BLUE, outWithBg.getPixel(180, 520))

        // Pause/BRB with FIT_NO_BLUR still draws pause screen cleanly without crash/flicker
        val outPaused = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outPaused), listOf(bgLayer, screenSource), isPaused = true)
        assertNotEquals(Color.GREEN, outPaused.getPixel(180, 320))

        // Backup roundtrip preserves FIT_NO_BLUR
        val vId = sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Vertical NoBlur", displayOrder = 0, isDefault = true, canvasMode = CanvasMode.VERTICAL.id)
        )
        sourceDb.sourceDao().insertSource(screenSource.copy(id = 0L, sceneId = vId))
        val export = BackupManager.exportBackup(context, sourceDb, studioPrefs)
        val parsed = BackupManager.parseAndValidateBackup(export.jsonString)
        assertEquals(ScreenScaleMode.FIT_NO_BLUR, parsed.appSettings?.verticalScreenScaleMode)

        bgFile.delete()
        screenBmp.recycle()
        outSolid.recycle()
        outWithBg.recycle()
        outPaused.recycle()
    }

    @Test
    fun layerSize300Percent_scalesAroundCenter_andCompositorClipsToCanvasBounds() {
        val base = SourceEntity(
            sceneId = 1L,
            sourceType = SourceType.TEXT,
            sourceName = "Big Text",
            posX = 0.25f,
            posY = 0.25f,
            width = 0.5f,
            height = 0.5f,
            sizePercent = 100,
            configJson = "{\"text\":\"BIG\",\"bgColor\":\"#FF00FF\"}"
        )
        val scaled300 = StudioViewModel.scaleSourceAroundCenter(
            source = base,
            baseWidth = 0.5f,
            baseHeight = 0.5f,
            centerX = 0.5f,
            centerY = 0.5f,
            targetPercent = 300
        )
        assertEquals(300, scaled300.sizePercent)
        assertEquals(1.5f, scaled300.width, 0.001f)
        assertEquals(1.5f, scaled300.height, 0.001f)
        assertEquals(0.5f, scaled300.posX + scaled300.width / 2f, 0.001f)
        assertEquals(0.5f, scaled300.posY + scaled300.height / 2f, 0.001f)

        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(100, 100)
        val hostBmp = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.YELLOW)
        }
        val canvas = Canvas(hostBmp)
        canvas.translate(50f, 50f)
        compositor.drawSceneComposition(canvas, listOf(scaled300))

        // Canvas is at (50..150, 50..150); scaled300 covers (25..175, 25..175).
        // Inside canvas (60,60) draws magenta, while overflow region (30,30 & 170,170) stays BG_CANVAS_COLOR due to clipRect.
        val expectedBg = Color.parseColor("#090B12")
        assertEquals(Color.MAGENTA, hostBmp.getPixel(60, 60))
        assertEquals(expectedBg, hostBmp.getPixel(30, 30))
        assertEquals(expectedBg, hostBmp.getPixel(170, 170))
        hostBmp.recycle()
    }
}
