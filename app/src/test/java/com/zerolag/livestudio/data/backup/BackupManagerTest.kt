package com.zerolag.livestudio.data.backup

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.database.AppDatabase
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamDestination
import com.zerolag.livestudio.data.models.StreamProfileEntity
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.util.MediaStorageUtil
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupManagerTest {

    private lateinit var context: Application
    private lateinit var sourceDb: AppDatabase
    private lateinit var targetDb: AppDatabase
    private lateinit var studioPrefs: StudioPreferences

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("studio_scale_prefs", Context.MODE_PRIVATE).edit().clear().commit()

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
    }

    @Test
    fun exportImportRoundTrip_matchesScenesAndSources_stripsMediaAndSecrets() = runBlocking {
        // 1. Seed source database
        val mainSceneId = sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Main Live", displayOrder = 0, isDefault = true)
        )
        val brbSceneId = sourceDb.sceneDao().insertScene(
            SceneEntity(name = "BRB Scene", displayOrder = 1, isDefault = false)
        )

        val expectedSources = listOf(
            SourceEntity(
                sceneId = mainSceneId,
                sourceType = SourceType.SCREEN,
                sourceName = "Gameplay Screen",
                posX = 0f,
                posY = 0f,
                width = 1f,
                height = 1f,
                rotation = 0f,
                opacity = 1f,
                zIndex = 0,
                configJson = "{\"scaleMode\":\"CROP\"}"
            ),
            SourceEntity(
                sceneId = mainSceneId,
                sourceType = SourceType.IMAGE,
                sourceName = "Sponsor Banner",
                posX = 0.12f,
                posY = 0.78f,
                width = 0.35f,
                height = 0.18f,
                rotation = 5f,
                opacity = 0.85f,
                zIndex = 1,
                configJson = "{\"imageUri\":\"/data/user/0/com.example/files/media/banner.png\",\"scaleMode\":\"FIT\"}"
            ),
            SourceEntity(
                sceneId = mainSceneId,
                sourceType = SourceType.VIDEO,
                sourceName = "Intro Clip",
                posX = 0.2f,
                posY = 0.25f,
                width = 0.55f,
                height = 0.45f,
                rotation = 0f,
                opacity = 0.9f,
                zIndex = 2,
                configJson = "{\"videoUri\":\"/data/user/0/com.example/files/media/intro.mp4\",\"loop\":true,\"muted\":false,\"volume\":0.8,\"isPlaying\":true,\"scaleMode\":\"FIT\"}"
            ),
            SourceEntity(
                sceneId = mainSceneId,
                sourceType = SourceType.GIF,
                sourceName = "Sub Alert GIF",
                posX = 0.65f,
                posY = 0.1f,
                width = 0.25f,
                height = 0.25f,
                rotation = 0f,
                opacity = 1f,
                zIndex = 3,
                configJson = "{\"gifUri\":\"/data/user/0/com.example/files/media/sub_alert.gif\",\"playing\":true,\"scaleMode\":\"FIT\"}"
            ),
            SourceEntity(
                sceneId = mainSceneId,
                sourceType = SourceType.BROWSER,
                sourceName = "Alerts Overlay",
                posX = 0.05f,
                posY = 0.05f,
                width = 0.9f,
                height = 0.3f,
                rotation = 0f,
                opacity = 1f,
                zIndex = 4,
                configJson = "{\"url\":\"https://streamelements.com/overlay/abc/secret_token_999\",\"width\":1920,\"height\":1080}"
            ),
            SourceEntity(
                sceneId = brbSceneId,
                sourceType = SourceType.TEXT,
                sourceName = "BRB Label",
                posX = 0.15f,
                posY = 0.4f,
                width = 0.7f,
                height = 0.2f,
                rotation = 0f,
                opacity = 1f,
                zIndex = 0,
                configJson = "{\"text\":\"BE RIGHT BACK\"}"
            )
        )
        sourceDb.sourceDao().insertSources(expectedSources)

        sourceDb.streamProfileDao().insertProfile(
            StreamProfileEntity(
                profileName = "Primary Profile",
                destination = StreamDestination.TWITCH,
                rtmpUrl = "rtmp://live.twitch.tv/app",
                streamKey = "super_secret_stream_key_123",
                resolution = "1080p",
                streamOrientation = "LANDSCAPE",
                fps = 60,
                videoBitrateKbps = 6500,
                audioBitrateKbps = 160,
                audioSampleRateHz = 48000,
                isSelected = true
            )
        )

        studioPrefs.setDualMicEnabled(true)
        studioPrefs.setSafeVideoMode(true)
        studioPrefs.setScreenScaleMode(ScreenScaleMode.CROP)
        studioPrefs.setPauseScreenScaleMode(ScreenScaleMode.FIT)
        studioPrefs.setRemoteLiveViewEnabled(true)
        studioPrefs.setRemoteStopAllowed(true)
        studioPrefs.setRemoteLiveViewKey("secret_remote_key_xyz")
        studioPrefs.setRemotePort(8084)

        // 2. Export backup
        val exportResult = BackupManager.exportBackup(context, sourceDb, studioPrefs)

        assertTrue(exportResult.cacheFile.exists())
        assertTrue(
            "Filename must match KU_LIVE_Backup_YYYYMMDD_HHmm.zlbackup, was ${exportResult.fileName}",
            exportResult.fileName.matches(Regex("KU_LIVE_Backup_\\d{8}_\\d{4}\\.zlbackup"))
        )
        assertEquals(2, exportResult.sceneCount)
        assertEquals(6, exportResult.sourceCount)
        assertEquals(3, exportResult.excludedMediaCount)
        assertTrue(exportResult.hasSensitiveBrowserUrlWarning)
        assertEquals(
            "Exported 2 scenes and 6 sources (3 media files excluded).",
            BackupManager.getSummaryMessage(exportResult)
        )

        val normalizedJson = exportResult.jsonString
            .replace("\\\\/", "/")
            .replace("\\/", "/")

        // Ensure secrets are NOT present in JSON
        assertFalse(normalizedJson.contains("super_secret_stream_key_123"))
        assertFalse(normalizedJson.contains("rtmp://live.twitch.tv/app"))
        assertFalse(normalizedJson.contains("secret_remote_key_xyz"))
        assertFalse(normalizedJson.contains("remote_port"))

        // Browser URL must be exported as-is
        assertTrue(normalizedJson.contains("https://streamelements.com/overlay/abc/secret_token_999"))

        val exportedRoot = JSONObject(exportResult.jsonString)
        assertEquals(1, exportedRoot.getInt("backupVersion"))
        assertTrue(exportedRoot.getString("appVersion").isNotBlank())

        // 3. Prepare target DB with different secrets and old scene, plus different prefs
        val oldSceneId = targetDb.sceneDao().insertScene(
            SceneEntity(name = "Old Unused Scene", displayOrder = 0, isDefault = true)
        )
        targetDb.sourceDao().insertSource(
            SourceEntity(sceneId = oldSceneId, sourceType = SourceType.TEXT, sourceName = "Old Text")
        )
        targetDb.streamProfileDao().insertProfile(
            StreamProfileEntity(
                profileName = "User Existing Destination",
                destination = StreamDestination.CUSTOM_RTMP,
                rtmpUrl = "rtmps://user.ingest.example/live",
                streamKey = "keep_user_existing_stream_key",
                resolution = "480p",
                fps = 30,
                videoBitrateKbps = 1500,
                audioBitrateKbps = 96,
                audioSampleRateHz = 44100,
                isSelected = true
            )
        )
        studioPrefs.setDualMicEnabled(false)
        studioPrefs.setSafeVideoMode(false)
        studioPrefs.setScreenScaleMode(ScreenScaleMode.FIT)
        studioPrefs.setRemoteLiveViewKey("keep_target_remote_key")
        studioPrefs.setRemotePort(8087)

        // 4. Parse & Import (REPLACE_ALL)
        val parsed = BackupManager.parseAndValidateBackup(exportResult.jsonString)
        val importResult = BackupManager.importBackup(
            context = context,
            parsedBackup = parsed,
            mode = BackupImportMode.REPLACE_ALL,
            database = targetDb,
            studioPrefs = studioPrefs,
            applyToRuntimeEngine = false
        )

        assertEquals(2, importResult.importedSceneCount)
        assertEquals(6, importResult.importedSourceCount)
        assertEquals(3, importResult.missingMediaCount)

        val importedScenes = targetDb.sceneDao().getAllScenesSync()
        assertEquals(2, importedScenes.size)
        assertEquals(listOf("Main Live", "BRB Scene"), importedScenes.map { it.name })
        assertTrue(importedScenes.none { it.name == "Old Unused Scene" })

        val importedMainSources = targetDb.sourceDao().getSourcesForSceneList(importedScenes[0].id)
        val importedBrbSources = targetDb.sourceDao().getSourcesForSceneList(importedScenes[1].id)
        assertEquals(5, importedMainSources.size)
        assertEquals(1, importedBrbSources.size)

        val imgSource = importedMainSources.first { it.sourceType == SourceType.IMAGE }
        assertEquals("Sponsor Banner", imgSource.sourceName)
        assertEquals(0.12f, imgSource.posX, 0.0001f)
        assertEquals(0.78f, imgSource.posY, 0.0001f)
        assertEquals(0.35f, imgSource.width, 0.0001f)
        assertEquals(0.18f, imgSource.height, 0.0001f)
        assertEquals(5f, imgSource.rotation, 0.0001f)
        assertEquals(0.85f, imgSource.opacity, 0.0001f)
        val imgCfg = JSONObject(imgSource.configJson)
        assertEquals("", imgCfg.getString("imageUri"))
        assertEquals("banner.png", imgCfg.getString("mediaFileName"))
        assertTrue(MediaStorageUtil.isSourceMediaMissing(imgSource))

        val vidSource = importedMainSources.first { it.sourceType == SourceType.VIDEO }
        val vidCfg = JSONObject(vidSource.configJson)
        assertEquals("", vidCfg.getString("videoUri"))
        assertEquals("intro.mp4", vidCfg.getString("mediaFileName"))
        assertTrue(MediaStorageUtil.isSourceMediaMissing(vidSource))

        val gifSource = importedMainSources.first { it.sourceType == SourceType.GIF }
        val gifCfg = JSONObject(gifSource.configJson)
        assertEquals("", gifCfg.getString("gifUri"))
        assertEquals("sub_alert.gif", gifCfg.getString("mediaFileName"))
        assertTrue(MediaStorageUtil.isSourceMediaMissing(gifSource))

        // Verify profile encoding settings imported WITHOUT overwriting streamKey or rtmpUrl
        val targetProfile = targetDb.streamProfileDao().getSelectedProfileSync()!!
        assertEquals("keep_user_existing_stream_key", targetProfile.streamKey)
        assertEquals("rtmps://user.ingest.example/live", targetProfile.rtmpUrl)
        assertEquals("1080p", targetProfile.resolution)
        assertEquals(60, targetProfile.fps)
        assertEquals(6500, targetProfile.videoBitrateKbps)
        assertEquals(160, targetProfile.audioBitrateKbps)
        assertEquals(48000, targetProfile.audioSampleRateHz)

        // Verify StudioPreferences restored WITHOUT overwriting remote key or port, and always-on prefs stay active
        assertTrue(studioPrefs.isDualMicEnabledSync())
        assertTrue(studioPrefs.isSafeVideoModeSync())
        assertEquals(ScreenScaleMode.CROP, studioPrefs.getScreenScaleModeSync())
        assertEquals(0, studioPrefs.getMaxReconnectMinutesSync())
        assertTrue(studioPrefs.isAutoReconnectEnabledSync())
        assertTrue(studioPrefs.isKeepScreenOnWhileLiveSync())
        assertTrue(studioPrefs.isResumeAfterCrashEnabledSync())
        assertEquals(ScreenScaleMode.FIT, studioPrefs.getPauseScreenScaleModeSync())
        assertEquals("keep_target_remote_key", studioPrefs.getRemoteLiveViewKeySync())
        assertEquals(8087, studioPrefs.getRemotePortSync())

        // Legacy backup containing disabled flags for the 4 always-on options must be ignored cleanly
        val legacyRoot = JSONObject(exportResult.jsonString)
        legacyRoot.getJSONObject("appSettings").apply {
            put("autoReconnectEnabled", false)
            put("maxReconnectMinutes", 5)
            put("keepScreenOnWhileLive", false)
            put("resumeAfterCrash", false)
        }
        val legacyParsed = BackupManager.parseAndValidateBackup(legacyRoot.toString())
        BackupManager.importBackup(
            context = context,
            parsedBackup = legacyParsed,
            mode = BackupImportMode.REPLACE_ALL,
            database = targetDb,
            studioPrefs = studioPrefs,
            applyToRuntimeEngine = false
        )
        assertTrue(studioPrefs.isAutoReconnectEnabledSync())
        assertEquals(0, studioPrefs.getMaxReconnectMinutesSync())
        assertTrue(studioPrefs.isKeepScreenOnWhileLiveSync())
        assertTrue(studioPrefs.isResumeAfterCrashEnabledSync())
    }

    @Test
    fun importAddAsNewScenes_preservesExistingScenesAndSources() = runBlocking {
        val sceneId = sourceDb.sceneDao().insertScene(
            SceneEntity(name = "Backup Scene", displayOrder = 0, isDefault = true)
        )
        sourceDb.sourceDao().insertSource(
            SourceEntity(
                sceneId = sceneId,
                sourceType = SourceType.TEXT,
                sourceName = "Imported Text",
                posX = 0.2f,
                posY = 0.3f,
                width = 0.4f,
                height = 0.1f
            )
        )
        val exported = BackupManager.exportBackup(context, sourceDb, studioPrefs)
        val parsed = BackupManager.parseAndValidateBackup(exported.jsonString)

        val existingSceneId = targetDb.sceneDao().insertScene(
            SceneEntity(name = "Existing Default", displayOrder = 0, isDefault = true)
        )
        targetDb.sourceDao().insertSource(
            SourceEntity(sceneId = existingSceneId, sourceType = SourceType.SCREEN, sourceName = "Existing Screen")
        )

        val result = BackupManager.importBackup(
            context = context,
            parsedBackup = parsed,
            mode = BackupImportMode.ADD_AS_NEW_SCENES,
            database = targetDb,
            studioPrefs = studioPrefs,
            applyToRuntimeEngine = false
        )

        assertEquals(1, result.importedSceneCount)
        val allScenes = targetDb.sceneDao().getAllScenesSync()
        assertEquals(2, allScenes.size)
        assertEquals(listOf("Existing Default", "Backup Scene"), allScenes.map { it.name })
        assertTrue(allScenes[0].isDefault)
        assertFalse(allScenes[1].isDefault)
        assertEquals(1, targetDb.sourceDao().getSourcesForSceneList(allScenes[0].id).size)
        assertEquals(1, targetDb.sourceDao().getSourcesForSceneList(allScenes[1].id).size)
    }

    @Test
    fun parseAndValidateBackup_rejectsCorruptAndUnsupportedVersions() {
        try {
            BackupManager.parseAndValidateBackup("{not json")
            fail("Expected BackupValidationException for invalid JSON")
        } catch (_: BackupValidationException) {
            // expected
        }

        try {
            BackupManager.parseAndValidateBackup("{\"backupVersion\":99,\"scenes\":[{\"name\":\"A\",\"sources\":[]}]}")
            fail("Expected BackupValidationException for unsupported backupVersion")
        } catch (e: BackupValidationException) {
            assertTrue(e.message!!.contains("99"))
        }

        try {
            BackupManager.parseAndValidateBackup("{\"backupVersion\":1,\"scenes\":[]}")
            fail("Expected BackupValidationException for empty scenes")
        } catch (_: BackupValidationException) {
            // expected
        }
    }

    @Test
    fun compositor_rendersWithoutCrashWhenImportedMediaIsMissing() {
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(640, 360)
        val missingSources = listOf(
            SourceEntity(
                id = 10L,
                sceneId = 1L,
                sourceType = SourceType.IMAGE,
                sourceName = "Missing Image",
                configJson = "{\"imageUri\":\"\",\"mediaFileName\":\"banner.png\"}"
            ),
            SourceEntity(
                id = 11L,
                sceneId = 1L,
                sourceType = SourceType.VIDEO,
                sourceName = "Missing Video",
                configJson = "{\"videoUri\":\"\",\"mediaFileName\":\"intro.mp4\"}"
            ),
            SourceEntity(
                id = 12L,
                sceneId = 1L,
                sourceType = SourceType.GIF,
                sourceName = "Missing GIF",
                configJson = "{\"gifUri\":\"\",\"mediaFileName\":\"alert.gif\"}"
            )
        )
        compositor.setVideoLayerStatus(11L, StudioCanvasCompositor.VideoLayerStatus.ERROR)
        compositor.setGifLayerStatus(12L, StudioCanvasCompositor.GifLayerStatus.ERROR)

        val bmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        compositor.drawSceneComposition(canvas, missingSources)
        assertFalse(bmp.isRecycled)
        bmp.recycle()
    }
}
