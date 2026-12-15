package com.zerolag.livestudio.studio

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ui.theme.KuLiveTheme
import com.zerolag.livestudio.data.backup.BackupImportMode
import com.zerolag.livestudio.data.backup.BackupManager
import com.zerolag.livestudio.data.database.AppDatabase
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.PngTuberLayerConfig
import com.zerolag.livestudio.data.models.PngTuberMovementStyle
import com.zerolag.livestudio.data.models.PngTuberProfile
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.data.repository.PngTuberRepository
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.ui.screens.LiveStudioScreen
import com.zerolag.livestudio.ui.screens.PngTuberManagerScreen
import com.zerolag.livestudio.ui.screens.StreamQualityScreen
import com.zerolag.livestudio.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PngTuberFeatureTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var studioPrefs: StudioPreferences
    private lateinit var repository: PngTuberRepository
    private lateinit var mediaDir: File

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("studio_scale_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        studioPrefs = StudioPreferences(app)
        studioPrefs.savePngTuberProfilesJsonSync("")
        repository = PngTuberRepository.getInstance(app)
        repository.refreshFromPreferences()
        mediaDir = File(app.filesDir, "media").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        mediaDir.listFiles()?.forEach { it.delete() }
        studioPrefs.savePngTuberProfilesJsonSync("")
    }

    private fun writeDummyPngFile(name: String, color: Int): String {
        val file = File(mediaDir, name)
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
        return file.absolutePath
    }

    @Test
    fun repository_seedsDefaultGamer_handlesFallbacks_updateCleanup_andProtectsDefaultFromDelete() = runBlocking {
        val initial = repository.getProfilesSync()
        assertEquals(1, initial.size)
        val defaultProfile = initial.first()
        assertEquals(PngTuberProfile.DEFAULT_PROFILE_ID, defaultProfile.id)
        assertEquals(PngTuberProfile.DEFAULT_PROFILE_NAME, defaultProfile.name)
        assertTrue(defaultProfile.isBuiltInDefault)

        // Create custom profile with only Slot 1 provided; Slots 2/3/4 must fall back cleanly
        val slot1File = writeDummyPngFile("avatar_idle.png", Color.CYAN)
        val created = repository.createCustomProfile(
            name = "Cyber Cat",
            eyesOpenMouthClosedUri = slot1File
        )
        assertFalse(created.isBuiltInDefault)
        assertEquals("Cyber Cat", created.name)
        assertEquals(slot1File, created.resolveSlotUri(isTalking = false, isBlinking = false))
        assertEquals(slot1File, created.resolveSlotUri(isTalking = true, isBlinking = false))
        assertEquals(slot1File, created.resolveSlotUri(isTalking = false, isBlinking = true))
        assertEquals(slot1File, created.resolveSlotUri(isTalking = true, isBlinking = true))

        // Replace Slot 2 with dedicated talk image and rename; verify old unused file cleanup on subsequent replace
        val talkFile1 = writeDummyPngFile("avatar_talk1.png", Color.MAGENTA)
        val talkFile2 = writeDummyPngFile("avatar_talk2.png", Color.YELLOW)
        val updated1 = repository.updateProfile(
            profileId = created.id,
            newName = "Cyber Cat V2",
            eyesOpenMouthOpenUri = talkFile1
        )
        assertNotNull(updated1)
        assertEquals("Cyber Cat V2", updated1!!.name)
        assertEquals(talkFile1, updated1.resolveSlotUri(isTalking = true, isBlinking = false))
        assertEquals(talkFile1, updated1.resolveSlotUri(isTalking = true, isBlinking = true)) // Slot 4 falls back to Slot 2
        assertEquals(slot1File, updated1.resolveSlotUri(isTalking = false, isBlinking = true)) // Slot 3 falls back to Slot 1

        // Updating Slot 2 to talkFile2 deletes orphaned talkFile1 from internal media storage
        val updated2 = repository.updateProfile(
            profileId = created.id,
            newName = "Cyber Cat V3",
            eyesOpenMouthOpenUri = talkFile2
        )
        assertNotNull(updated2)
        assertFalse("Replaced talkFile1 should be deleted", File(talkFile1).exists())
        assertTrue("Active slot1File should remain", File(slot1File).exists())
        assertTrue("Active talkFile2 should remain", File(talkFile2).exists())

        // Built-in Default Gamer cannot be deleted, though it can be renamed
        assertFalse(repository.deleteProfile(PngTuberProfile.DEFAULT_PROFILE_ID))
        assertNotNull(repository.updateProfile(PngTuberProfile.DEFAULT_PROFILE_ID, "My Gamer"))
        assertEquals("My Gamer", repository.getProfileById(PngTuberProfile.DEFAULT_PROFILE_ID).name)

        // Deleting custom profile removes it and cleans up unused files
        assertTrue(repository.deleteProfile(created.id))
        assertFalse(File(slot1File).exists())
        assertFalse(File(talkFile2).exists())
        assertEquals(1, repository.getProfilesSync().size)
    }

    @Test
    fun compositor_evaluatesVoiceThresholdBlinkAndMovementStyles_andDrawsBothFallbackAndBitmaps() {
        val compositor = StudioCanvasCompositor(app)
        compositor.setCanvasSize(360, 640)

        var clockMs = 10_000L
        compositor.pngTuberTimeMsProvider = { clockMs }

        val cfgBounce = PngTuberLayerConfig(
            profileId = PngTuberProfile.DEFAULT_PROFILE_ID,
            profileName = PngTuberProfile.DEFAULT_PROFILE_NAME,
            movementStyle = PngTuberMovementStyle.BOUNCE_SWAY,
            movementIntensity = 1.4f,
            voiceThreshold = 0.08f,
            blinkIntervalSec = 2.0f
        )

        // Idle below threshold -> not talking, no movement offset
        val idleState = compositor.evaluatePngTuberStateForFrame(
            sourceId = 10L,
            config = cfgBounce,
            nowMs = 2000L, // (2000 + 7130) % 2000 = 1130 -> not blinking
            rawMicLevel = 0.01f
        )
        assertFalse(idleState.isTalking)
        assertFalse(idleState.isBlinking)
        assertEquals(0f, idleState.offsetXFactor, 0.0001f)
        assertEquals(0f, idleState.offsetYFactor, 0.0001f)
        assertEquals(0f, idleState.rotationDeg, 0.0001f)

        // Blink phase check: find a timestamp where (nowMs + sourceId*713) % 2000 < 150
        val blinkNow = 2000L * 5L - (10L * 713L) + 50L
        val blinkIdleState = compositor.evaluatePngTuberStateForFrame(
            sourceId = 10L,
            config = cfgBounce,
            nowMs = blinkNow,
            rawMicLevel = 0.0f
        )
        assertTrue("Expected blink frame inside 0..150ms blink window", blinkIdleState.isBlinking)

        // Above voiceThreshold -> talking + BOUNCE_SWAY moves vertically & sways/rotates
        compositor.updateLiveMicLevel(0.25f)
        assertEquals(0.25f, compositor.getLiveMicLevel(), 0.0001f)
        val talkStartMs = 3000L
        compositor.evaluatePngTuberStateForFrame(11L, cfgBounce, nowMs = talkStartMs, rawMicLevel = 0.25f)
        val talkMidState = compositor.evaluatePngTuberStateForFrame(11L, cfgBounce, nowMs = talkStartMs + 90L, rawMicLevel = 0.25f)
        assertTrue(talkMidState.isTalking)
        assertTrue("UP/BOUNCE_SWAY should move upward (negative Y)", talkMidState.offsetYFactor < 0f)
        assertNotEquals(0f, talkMidState.offsetXFactor, 0.0001f)
        assertNotEquals(0f, talkMidState.rotationDeg, 0.0001f)

        // UP_DOWN moves only along Y
        val cfgUpDown = cfgBounce.copy(movementStyle = PngTuberMovementStyle.UP_DOWN)
        compositor.evaluatePngTuberStateForFrame(12L, cfgUpDown, nowMs = 4000L, rawMicLevel = 0.25f)
        val upDownState = compositor.evaluatePngTuberStateForFrame(12L, cfgUpDown, nowMs = 4080L, rawMicLevel = 0.25f)
        assertTrue(upDownState.offsetYFactor < 0f)
        assertEquals(0f, upDownState.offsetXFactor, 0.0001f)
        assertEquals(0f, upDownState.rotationDeg, 0.0001f)

        // LEFT_RIGHT moves only along X
        val cfgLeftRight = cfgBounce.copy(movementStyle = PngTuberMovementStyle.LEFT_RIGHT)
        compositor.evaluatePngTuberStateForFrame(13L, cfgLeftRight, nowMs = 5000L, rawMicLevel = 0.25f)
        val leftRightState = compositor.evaluatePngTuberStateForFrame(13L, cfgLeftRight, nowMs = 5080L, rawMicLevel = 0.25f)
        assertNotEquals(0f, leftRightState.offsetXFactor, 0.0001f)
        assertEquals(0f, leftRightState.offsetYFactor, 0.0001f)

        // NONE stays stationary even while talking
        val cfgNone = cfgBounce.copy(movementStyle = PngTuberMovementStyle.NONE)
        compositor.evaluatePngTuberStateForFrame(14L, cfgNone, nowMs = 6000L, rawMicLevel = 0.25f)
        val noneState = compositor.evaluatePngTuberStateForFrame(14L, cfgNone, nowMs = 6080L, rawMicLevel = 0.25f)
        assertTrue(noneState.isTalking)
        assertEquals(0f, noneState.offsetXFactor, 0.0001f)
        assertEquals(0f, noneState.offsetYFactor, 0.0001f)
        assertEquals(0f, noneState.rotationDeg, 0.0001f)

        // Draw built-in Default Gamer vector avatar onto canvas -> produces visible non-background pixels
        val outVector = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        val defaultLayer = SourceEntity(
            id = 21L,
            sceneId = 1L,
            sourceType = SourceType.PNGTUBER,
            sourceName = "Default Gamer",
            posX = 0.25f,
            posY = 0.25f,
            width = 0.50f,
            height = 0.30f,
            zIndex = 1,
            configJson = cfgUpDown.toJsonString()
        )
        compositor.drawSceneComposition(Canvas(outVector), listOf(defaultLayer))
        val centerPixel = outVector.getPixel(180, 288)
        assertNotEquals(Color.parseColor("#090B12"), centerPixel)
        outVector.recycle()

        // Draw custom bitmap avatar from disk once preloaded
        val customPath = writeDummyPngFile("custom_avatar_slot1.png", Color.GREEN)
        val customProfile = runBlocking {
            repository.createCustomProfile("GreenBot", customPath)
        }
        compositor.preloadPngTuberProfile(customProfile)
        val deadline = System.currentTimeMillis() + 2000L
        val outCustom = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        val customLayer = defaultLayer.copy(
            id = 22L,
            sourceName = customProfile.name,
            configJson = PngTuberLayerConfig(
                profileId = customProfile.id,
                profileName = customProfile.name,
                movementStyle = PngTuberMovementStyle.NONE
            ).toJsonString()
        )
        var foundGreen = false
        while (System.currentTimeMillis() < deadline && !foundGreen) {
            compositor.drawSceneComposition(Canvas(outCustom), listOf(customLayer))
            val px = outCustom.getPixel(180, 288)
            if (Color.green(px) > 200 && Color.red(px) < 40) {
                foundGreen = true
                break
            }
            Thread.sleep(25L)
        }
        outCustom.recycle()
        assertTrue("Custom PNGTuber bitmap should decode and draw onto scene canvas", foundGreen)
    }

    @Test
    fun backupManager_exportsAndRestoresPngTuberProfilesAndLayers_andPreservesLegacyCompatibility() = runBlocking {
        val sourceDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val targetDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val sceneId = sourceDb.sceneDao().insertScene(
                SceneEntity(name = "Main Live", displayOrder = 0, isDefault = true)
            )
            val customSlot = writeDummyPngFile("backup_pngtuber.png", Color.BLUE)
            val customProfile = repository.createCustomProfile("Knight Avatar", customSlot)

            sourceDb.sourceDao().insertSource(
                SourceEntity(
                    sceneId = sceneId,
                    sourceType = SourceType.PNGTUBER,
                    sourceName = customProfile.name,
                    posX = 0.6f,
                    posY = 0.5f,
                    width = 0.3f,
                    height = 0.4f,
                    zIndex = 2,
                    configJson = PngTuberLayerConfig(
                        profileId = customProfile.id,
                        profileName = customProfile.name,
                        movementStyle = PngTuberMovementStyle.BOUNCE_SWAY,
                        voiceThreshold = 0.12f
                    ).toJsonString()
                )
            )

            val export = BackupManager.exportBackup(app, sourceDb, studioPrefs)
            val root = JSONObject(export.jsonString)
            assertTrue(root.has("pngtuberProfiles"))
            assertEquals(2, root.getJSONArray("pngtuberProfiles").length())

            // Wipe profiles and replace from backup
            repository.deleteProfile(customProfile.id)
            assertEquals(1, repository.getProfilesSync().size)

            val parsed = BackupManager.parseAndValidateBackup(export.jsonString)
            assertEquals(2, parsed.pngtuberProfiles.size)

            BackupManager.importBackup(
                context = app,
                parsedBackup = parsed,
                mode = BackupImportMode.REPLACE_ALL,
                database = targetDb,
                studioPrefs = studioPrefs,
                applyToRuntimeEngine = false
            )
            val restoredProfiles = repository.refreshFromPreferences()
            assertTrue(restoredProfiles.any { it.id == customProfile.id && it.name == "Knight Avatar" })
            val restoredSources = targetDb.sourceDao().getAllSourcesSync()
            assertTrue(restoredSources.any { it.sourceType == SourceType.PNGTUBER && it.sourceName == "Knight Avatar" })

            // Legacy backup JSON without pngtuberProfiles field still parses cleanly
            root.remove("pngtuberProfiles")
            val legacyParsed = BackupManager.parseAndValidateBackup(root.toString())
            assertTrue(legacyParsed.pngtuberProfiles.isEmpty())
        } finally {
            sourceDb.close()
            targetDb.close()
        }
    }

    private fun waitForMainCondition(timeoutMs: Long = 4000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun viewModel_addUpdateRenameAndDeletePngTuberProfileSyncsAcrossScenes() {
        val db = AppDatabase.getInstance(app)
        val customProfile = runBlocking(Dispatchers.IO) {
            studioPrefs.setCleanCanvasDone()
            if (db.sceneDao().getScenesByModeSync(CanvasMode.LANDSCAPE.id).isEmpty()) {
                db.sceneDao().insertScene(
                    SceneEntity(
                        name = "Main Live",
                        displayOrder = 0,
                        isDefault = true,
                        canvasMode = CanvasMode.LANDSCAPE.id
                    )
                )
            }
            repository.createCustomProfile("Fox Mascot", writeDummyPngFile("fox.png", Color.RED))
        }
        val vm = StudioViewModel(app)

        // Wait for initial scene load while pumping Main looper
        waitForMainCondition { vm.selectedSceneId.value != null }
        val sceneId = vm.selectedSceneId.value
        assertNotNull(sceneId)

        val cfg = PngTuberLayerConfig(
            profileId = customProfile.id,
            profileName = customProfile.name,
            movementStyle = PngTuberMovementStyle.LEFT_RIGHT
        )
        vm.addSource(SourceType.PNGTUBER, customProfile.name, cfg.toJsonString())

        waitForMainCondition {
            vm.currentSources.value.any { it.sourceType == SourceType.PNGTUBER }
        }
        val addedLayer = vm.currentSources.value.firstOrNull { it.sourceType == SourceType.PNGTUBER }
        assertNotNull("PNGTuber layer should be added to active scene", addedLayer)
        assertEquals("Fox Mascot", addedLayer!!.sourceName)

        // Rename profile across all scenes
        vm.updatePngTuberProfileNameInAllScenes(customProfile.id, "Arctic Fox")
        waitForMainCondition {
            vm.currentSources.value.firstOrNull { it.id == addedLayer.id }?.sourceName == "Arctic Fox"
        }
        val renamedLayer = vm.currentSources.value.firstOrNull { it.id == addedLayer.id }
        assertEquals("Arctic Fox", renamedLayer?.sourceName)
        assertEquals("Arctic Fox", PngTuberLayerConfig.fromJson(renamedLayer?.configJson).profileName)

        // Delete profile removes layers referencing it
        vm.removeDeletedPngTuberProfileFromAllScenes(customProfile.id)
        waitForMainCondition {
            vm.currentSources.value.none { it.sourceType == SourceType.PNGTUBER } &&
                runBlocking(Dispatchers.IO) {
                    db.sourceDao().getAllSourcesSync().none {
                        it.sourceType == SourceType.PNGTUBER &&
                            PngTuberLayerConfig.fromJson(it.configJson).profileId == customProfile.id
                    }
                }
        }
        assertTrue(vm.currentSources.value.none { it.sourceType == SourceType.PNGTUBER })
        val remainingInDb = runBlocking(Dispatchers.IO) { db.sourceDao().getAllSourcesSync() }
        assertTrue(remainingInDb.none {
            it.sourceType == SourceType.PNGTUBER &&
                PngTuberLayerConfig.fromJson(it.configJson).profileId == customProfile.id
        })
    }

    @Test
    fun pngTuberManagerScreen_displaysDefaultProfile_createDialog_rename_andDeleteCustom() {
        val customSlotPath = writeDummyPngFile("pixel_hero.png", Color.BLUE)
        var profilesState by mutableStateOf(
            listOf(
                PngTuberProfile.createBuiltInDefault(app.packageName),
                PngTuberProfile(
                    id = "custom_1",
                    name = "Pixel Hero",
                    isBuiltInDefault = false,
                    eyesOpenMouthClosedUri = customSlotPath,
                    eyesOpenMouthOpenUri = customSlotPath
                )
            )
        )
        var renamedTarget: Pair<String, String>? = null
        var deletedId: String? = null

        composeRule.setContent {
            KuLiveTheme {
                PngTuberManagerScreen(
                    profiles = profilesState,
                    onCreateProfile = { _, _, _, _, _ -> },
                    onUpdateProfile = { id, newName, _, _, _, _ ->
                        renamedTarget = id to newName
                        profilesState = profilesState.map { if (it.id == id) it.copy(name = newName) else it }
                    },
                    onDeleteProfile = { target ->
                        deletedId = target.id
                        profilesState = profilesState.filterNot { it.id == target.id }
                    },
                    onBack = {}
                )
            }
        }
        composeRule.waitForIdle()

        // Default Gamer & custom profile visible, BETA badge visible, Default has no delete button
        composeRule.onNodeWithTag("pngtuber_manager_screen").assertIsDisplayed()
        composeRule.onNodeWithText("Default Gamer").assertIsDisplayed()
        composeRule.onNodeWithText("Pixel Hero").assertIsDisplayed()
        composeRule.onNodeWithText("BETA").assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_delete_${PngTuberProfile.DEFAULT_PROFILE_ID}").assertDoesNotExist()
        composeRule.onNodeWithTag("pngtuber_delete_custom_1").assertIsDisplayed()

        // Open + Create popup and verify 4 expression slots + name input
        composeRule.onNodeWithTag("pngtuber_create_button").performClick()
        composeRule.onNodeWithTag("pngtuber_create_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_slot_1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_slot_2").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_slot_3").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_slot_4").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_create_name_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performScrollTo().performClick()

        // Rename custom profile via Pencil dialog
        composeRule.onNodeWithTag("pngtuber_edit_custom_1").performClick()
        composeRule.onNodeWithTag("pngtuber_edit_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_edit_name_input").performScrollTo().performTextReplacement("Pixel Legend")
        composeRule.onNodeWithTag("pngtuber_edit_save_button").performScrollTo().performClick()
        composeRule.waitUntil(3000L) { renamedTarget != null }
        assertEquals("custom_1" to "Pixel Legend", renamedTarget)
        composeRule.onNodeWithText("Pixel Legend").assertIsDisplayed()

        // Delete custom profile with confirmation dialog
        composeRule.onNodeWithTag("pngtuber_delete_custom_1").performClick()
        composeRule.onNodeWithTag("pngtuber_delete_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_confirm_delete_button").performClick()
        composeRule.waitUntil(3000L) { deletedId != null }
        assertEquals("custom_1", deletedId)
        assertTrue(composeRule.onAllNodesWithText("Pixel Legend").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun liveStudio_addLayerPickerAndInspectorControls_renderAndUpdateConfig() {
        var addedCall: Triple<SourceType, String, String>? = null
        var updatedConfigJson by mutableStateOf(
            PngTuberLayerConfig(
                profileId = PngTuberProfile.DEFAULT_PROFILE_ID,
                profileName = PngTuberProfile.DEFAULT_PROFILE_NAME,
                movementStyle = PngTuberMovementStyle.UP_DOWN,
                voiceThreshold = 0.06f
            ).toJsonString()
        )
        var sourcesState by mutableStateOf(
            listOf(
                SourceEntity(
                    id = 50L,
                    sceneId = 1L,
                    sourceType = SourceType.PNGTUBER,
                    sourceName = "Default Gamer",
                    posX = 0.55f,
                    posY = 0.50f,
                    width = 0.30f,
                    height = 0.35f,
                    zIndex = 1,
                    configJson = updatedConfigJson
                )
            )
        )

        composeRule.setContent {
            KuLiveTheme {
                LiveStudioScreen(
                    scenes = listOf(SceneEntity(id = 1L, name = "Main Live", displayOrder = 0, isDefault = true)),
                    selectedSceneId = 1L,
                    sources = sourcesState,
                    selectedSourceId = 50L,
                    isLoading = false,
                    streamState = StreamState.IDLE,
                    isBrbActive = false,
                    onSelectScene = {},
                    onSelectSource = {},
                    onUpdateSourceConfig = { id, json ->
                        updatedConfigJson = json
                        sourcesState = sourcesState.map { if (it.id == id) it.copy(configJson = json) else it }
                    },
                    onAddSource = { type, name, json ->
                        addedCall = Triple(type, name, json)
                    },
                    onToggleBrb = {},
                    onNavigate = {}
                )
            }
        }
        composeRule.waitForIdle()

        // Inspector shows PNGTuber controls for selected PNGTuber layer
        composeRule.onNodeWithTag("pngtuber_switch_profile_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_move_bounce_sway").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("pngtuber_intensity_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_threshold_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_mic_meter").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_mirror_switch").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val parsedUpdated = PngTuberLayerConfig.fromJson(updatedConfigJson)
        assertEquals(PngTuberMovementStyle.BOUNCE_SWAY, parsedUpdated.movementStyle)
        assertTrue(parsedUpdated.mirrorHorizontal)

        // Open Add Layer sheet -> tap PNGTuber -> select Default Gamer from picker
        composeRule.onNodeWithTag("add_source_button").performClick()
        composeRule.onNodeWithTag("add_layer_option_pngtuber").performScrollTo().performClick()
        composeRule.onNodeWithTag("pngtuber_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_picker_create_new").assertIsDisplayed()
        composeRule.onNodeWithTag("pngtuber_picker_item_${PngTuberProfile.DEFAULT_PROFILE_ID}").performClick()
        composeRule.waitForIdle()

        assertNotNull(addedCall)
        assertEquals(SourceType.PNGTUBER, addedCall!!.first)
        assertEquals(PngTuberProfile.DEFAULT_PROFILE_NAME, addedCall!!.second)
    }

    @Test
    fun streamQualityScreen_verticalLabelHasNoBetaTag() {
        composeRule.setContent {
            KuLiveTheme {
                StreamQualityScreen(
                    activeCanvasMode = CanvasMode.VERTICAL,
                    onSaveQuality = { _, _, _, _ -> },
                    onBack = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("SHORT VERTICAL (9:16)").performScrollTo().assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("BETA", substring = true, ignoreCase = true).fetchSemanticsNodes().isEmpty())
    }
}
