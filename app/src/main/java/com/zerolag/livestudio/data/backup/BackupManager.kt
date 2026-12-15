package com.zerolag.livestudio.data.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import androidx.room.withTransaction
import com.example.BuildConfig
import com.zerolag.livestudio.data.database.AppDatabase
import com.zerolag.livestudio.data.models.AudioMixMode
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.DspStrength
import com.zerolag.livestudio.data.models.EchoCancellationMode
import com.zerolag.livestudio.data.models.MicSourcePreference
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.ScreenLookSettings
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamDestination
import com.zerolag.livestudio.data.models.StreamProfileEntity
import com.zerolag.livestudio.data.models.normalizeStreamOrientation
import com.zerolag.livestudio.data.models.withNormalizedOrientation
import com.zerolag.livestudio.data.models.PngTuberProfile
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.data.repository.PngTuberRepository
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.service.FloatingControlManager
import com.zerolag.livestudio.util.MediaStorageUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class BackupImportMode {
    REPLACE_ALL,
    ADD_AS_NEW_SCENES
}

@Immutable
data class BackupSourceItem(
    val sourceType: SourceType,
    val sourceName: String,
    val posX: Float,
    val posY: Float,
    val width: Float,
    val height: Float,
    val rotation: Float,
    val opacity: Float,
    val isVisible: Boolean,
    val isLocked: Boolean,
    val zIndex: Int,
    val configJson: String,
    val sizePercent: Int = 100
)

@Immutable
data class BackupSceneItem(
    val name: String,
    val displayOrder: Int,
    val isDefault: Boolean,
    val sources: List<BackupSourceItem>,
    val canvasMode: String = CanvasMode.LANDSCAPE.id
)

@Immutable
data class BackupProfileSettings(
    val resolution: String,
    val orientation: String,
    val fps: Int,
    val bitrateKbps: Int,
    val audioBitrateKbps: Int,
    val audioSampleRateHz: Int
)

@Immutable
data class BackupAppSettings(
    val floatingControlsEnabled: Boolean,
    val showOverlayInStream: Boolean,
    val screenScaleMode: ScreenScaleMode,
    val freezeScreenInStudio: Boolean,
    val captureSafeNotificationMode: Boolean,
    val remoteLiveViewEnabled: Boolean,
    val remoteStopAllowed: Boolean,
    val safeVideoMode: Boolean,
    val pauseScreenScaleMode: ScreenScaleMode,
    val debugStressMode: Boolean,
    val dualMicEnabled: Boolean,
    val verticalScreenScaleMode: ScreenScaleMode = ScreenScaleMode.FIT_BLUR,
    val landscapeScreenLook: ScreenLookSettings = ScreenLookSettings.DEFAULT,
    val verticalScreenLook: ScreenLookSettings = ScreenLookSettings.DEFAULT,
    val echoCancellationMode: EchoCancellationMode? = null,
    val audioGlitchLogEnabled: Boolean? = null,
    val micVolume: Float? = null,
    val micSourcePreference: MicSourcePreference? = null,
    val audioMixMode: AudioMixMode? = null,
    val micAgcEnabled: Boolean? = null,
    val micAgcStrength: DspStrength? = null,
    val micGateEnabled: Boolean? = null,
    val micGateStrength: DspStrength? = null
)

@Immutable
data class ParsedBackup(
    val backupVersion: Int,
    val appVersion: String,
    val scenes: List<BackupSceneItem>,
    val streamProfile: BackupProfileSettings?,
    val appSettings: BackupAppSettings?,
    val totalSourceCount: Int,
    val missingMediaCount: Int,
    val activeCanvasMode: CanvasMode? = null,
    val pngtuberProfiles: List<PngTuberProfile> = emptyList()
)

@Immutable
data class BackupExportResult(
    val cacheFile: File,
    val fileName: String,
    val jsonString: String,
    val sceneCount: Int,
    val sourceCount: Int,
    val excludedMediaCount: Int,
    val hasSensitiveBrowserUrlWarning: Boolean
)

@Immutable
data class BackupImportResult(
    val importedSceneCount: Int,
    val importedSourceCount: Int,
    val missingMediaCount: Int,
    val activatedSceneId: Long?
)

class BackupValidationException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

object BackupManager {
    private const val TAG = "BackupManager"
    const val BACKUP_VERSION = 1
    const val BACKUP_FILE_PREFIX = "KU_LIVE_Backup_"
    const val BACKUP_FILE_EXTENSION = ".zlbackup"
    private const val CACHE_DIR_NAME = "backup_exports"

    private val SENSITIVE_URL_KEYWORDS = listOf(
        "token",
        "key",
        "secret",
        "auth",
        "sig=",
        "streamelements",
        "streamlabs",
        "widget",
        "overlay",
        "alert"
    )

    fun generateBackupFileName(nowMs: Long = System.currentTimeMillis()): String {
        val formatter = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US)
        return "$BACKUP_FILE_PREFIX${formatter.format(Date(nowMs))}$BACKUP_FILE_EXTENSION"
    }

    fun getSummaryMessage(result: BackupExportResult): String {
        return "Exported ${result.sceneCount} scenes and ${result.sourceCount} sources (${result.excludedMediaCount} media files excluded)."
    }

    internal fun extractMediaFileName(rawPathOrUri: String): String {
        val trimmed = rawPathOrUri.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val uri = Uri.parse(trimmed)
            val scheme = uri.scheme
            if (scheme.isNullOrEmpty() || scheme == "file") {
                File(uri.path ?: trimmed).name.ifBlank { trimmed.substringAfterLast('/') }
            } else {
                val seg = uri.lastPathSegment.orEmpty()
                if (seg.contains('/')) seg.substringAfterLast('/') else seg
            }
        } catch (_: Exception) {
            trimmed.substringAfterLast('/')
        }
    }

    internal fun sanitizeSourceConfigForExport(
        sourceType: SourceType,
        configJson: String
    ): Pair<String, Boolean> {
        if (sourceType != SourceType.IMAGE && sourceType != SourceType.VIDEO && sourceType != SourceType.GIF) {
            val normalizedJson = try {
                JSONObject(configJson).toString()
            } catch (_: Exception) {
                "{}"
            }
            return normalizedJson to false
        }

        val json = try {
            JSONObject(configJson)
        } catch (_: Exception) {
            JSONObject()
        }

        val rawUri = when (sourceType) {
            SourceType.IMAGE -> json.optString("imageUri", "")
            SourceType.VIDEO -> json.optString("videoUri", "")
            SourceType.GIF -> json.optString("gifUri").takeIf { it.isNotEmpty() } ?: json.optString("imageUri", "")
            else -> ""
        }.trim()

        val existingFileName = json.optString("mediaFileName", "").trim()
        val fileName = if (rawUri.isNotEmpty()) {
            extractMediaFileName(rawUri)
        } else {
            existingFileName
        }

        when (sourceType) {
            SourceType.IMAGE -> json.put("imageUri", "")
            SourceType.VIDEO -> json.put("videoUri", "")
            SourceType.GIF -> {
                json.put("gifUri", "")
                if (json.has("imageUri")) {
                    json.put("imageUri", "")
                }
            }
            else -> {}
        }

        if (fileName.isNotEmpty()) {
            json.put("mediaFileName", fileName)
        }

        val excludedMedia = rawUri.isNotEmpty() || fileName.isNotEmpty()
        return json.toString() to excludedMedia
    }

    internal fun isPossiblySensitiveBrowserUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase(Locale.US)
        if (trimmed.contains("?") || trimmed.contains("=")) return true
        return SENSITIVE_URL_KEYWORDS.any { keyword -> lower.contains(keyword) }
    }

    suspend fun exportBackup(
        context: Context,
        database: AppDatabase = AppDatabase.getInstance(context),
        studioPrefs: StudioPreferences = StudioPreferences(context)
    ): BackupExportResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val scenes = database.sceneDao().getAllScenesSync()
        val allSources = database.sourceDao().getAllSourcesSync()
        val sourcesByScene = allSources.groupBy { it.sceneId }
        val selectedProfile = database.streamProfileDao().getSelectedProfileSync()?.withNormalizedOrientation()

        var totalSourceCount = 0
        var excludedMediaCount = 0
        var hasSensitiveBrowserUrlWarning = false

        val scenesArray = JSONArray()
        for (scene in scenes) {
            val sceneSources = (sourcesByScene[scene.id] ?: emptyList()).sortedBy { it.zIndex }
            val sourcesArray = JSONArray()
            for (source in sceneSources) {
                totalSourceCount++
                val (sanitizedConfig, mediaExcluded) = sanitizeSourceConfigForExport(
                    sourceType = source.sourceType,
                    configJson = source.configJson
                )
                if (mediaExcluded) {
                    excludedMediaCount++
                }
                if (source.sourceType == SourceType.BROWSER) {
                    val url = try {
                        JSONObject(sanitizedConfig).optString("url", "")
                    } catch (_: Exception) {
                        ""
                    }
                    if (isPossiblySensitiveBrowserUrl(url)) {
                        hasSensitiveBrowserUrlWarning = true
                    }
                }
                val sourceObj = JSONObject().apply {
                    put("sourceType", source.sourceType.name)
                    put("sourceName", source.sourceName)
                    put("posX", source.posX.toDouble())
                    put("posY", source.posY.toDouble())
                    put("width", source.width.toDouble())
                    put("height", source.height.toDouble())
                    put("rotation", source.rotation.toDouble())
                    put("opacity", source.opacity.toDouble())
                    put("isVisible", source.isVisible)
                    put("isLocked", source.isLocked)
                    put("zIndex", source.zIndex)
                    put("configJson", sanitizedConfig)
                    put("sizePercent", source.sizePercent.coerceIn(10, 300))
                }
                sourcesArray.put(sourceObj)
            }

            val sceneObj = JSONObject().apply {
                put("name", scene.name)
                put("displayOrder", scene.displayOrder)
                put("isDefault", scene.isDefault)
                put("canvasMode", CanvasMode.fromString(scene.canvasMode).id)
                put("sources", sourcesArray)
            }
            scenesArray.put(sceneObj)
        }

        val pngtuberProfiles = PngTuberRepository.getInstance(appContext).getProfilesSync()

        val root = JSONObject().apply {
            put("backupVersion", BACKUP_VERSION)
            put("appVersion", BuildConfig.VERSION_NAME)
            put("appVersionCode", BuildConfig.VERSION_CODE)
            put("exportedAt", System.currentTimeMillis())
            put("activeCanvasMode", studioPrefs.getActiveCanvasModeSync().id)
            put("scenes", scenesArray)
            put("pngtuberProfiles", PngTuberProfile.toJsonArray(pngtuberProfiles))

            if (selectedProfile != null) {
                put(
                    "streamProfile",
                    JSONObject().apply {
                        put("resolution", selectedProfile.resolution)
                        put("orientation", normalizeStreamOrientation(selectedProfile.streamOrientation))
                        put("fps", selectedProfile.fps)
                        put("bitrate", selectedProfile.videoBitrateKbps)
                        put("audioBitrateKbps", selectedProfile.audioBitrateKbps)
                        put("audioSampleRateHz", selectedProfile.audioSampleRateHz)
                    }
                )
            }

            put(
                "appSettings",
                JSONObject().apply {
                    put("floatingControlsEnabled", studioPrefs.isFloatingControlsEnabledSync())
                    put("showOverlayInStream", appContext.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).getBoolean("show_overlay_in_stream", false))
                    put("screenScaleMode", studioPrefs.getScreenScaleModeSync().id)
                    put("verticalScreenScaleMode", studioPrefs.getVerticalScreenScaleModeSync().id)
                    put("freezeScreenInStudio", studioPrefs.isFreezeScreenInStudioSync())
                    put("captureSafeNotificationMode", studioPrefs.isCaptureSafeNotificationModeSync())
                    put("remoteLiveViewEnabled", studioPrefs.isRemoteLiveViewEnabledSync())
                    put("remoteStopAllowed", studioPrefs.isRemoteStopAllowedSync())
                    put("safeVideoMode", studioPrefs.isSafeVideoModeSync())
                    put("pauseScreenScaleMode", studioPrefs.getPauseScreenScaleModeSync().id)
                    put("debugStressMode", studioPrefs.isDebugStressModeEnabledSync())
                    put("dualMicEnabled", studioPrefs.isDualMicEnabledSync())
                    put("echoCancellationMode", studioPrefs.getEchoCancellationModeSync().id)
                    put("audioGlitchLogEnabled", studioPrefs.isAudioGlitchLogEnabledSync())
                    put("micVolume", studioPrefs.getMicVolumeSync().toDouble())
                    put("micSourcePreference", studioPrefs.getMicSourcePreferenceSync().id)
                    put("audioMixMode", studioPrefs.getAudioMixModeSync().id)
                    put("micAgcEnabled", studioPrefs.isMicAgcEnabledSync())
                    put("micAgcStrength", studioPrefs.getMicAgcStrengthSync().id)
                    put("micGateEnabled", studioPrefs.isMicGateEnabledSync())
                    put("micGateStrength", studioPrefs.getMicGateStrengthSync().id)
                    val landscapeLook = studioPrefs.getScreenLookSettingsForCanvasSync(CanvasMode.LANDSCAPE)
                    put(
                        "landscapeScreenLook",
                        JSONObject().apply {
                            put("enabled", landscapeLook.enabled)
                            put("saturationPercent", landscapeLook.saturationPercent)
                            put("brightness", landscapeLook.brightness)
                            put("sharpness", landscapeLook.sharpness)
                        }
                    )
                    val verticalLook = studioPrefs.getScreenLookSettingsForCanvasSync(CanvasMode.VERTICAL)
                    put(
                        "verticalScreenLook",
                        JSONObject().apply {
                            put("enabled", verticalLook.enabled)
                            put("saturationPercent", verticalLook.saturationPercent)
                            put("brightness", verticalLook.brightness)
                            put("sharpness", verticalLook.sharpness)
                        }
                    )
                }
            )
        }

        val jsonString = root.toString(2)
        val fileName = generateBackupFileName()
        val exportDir = File(appContext.cacheDir, CACHE_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }
        // Clean up older backup temp files to keep cache tidy
        exportDir.listFiles()?.forEach { existing ->
            if (existing.isFile && existing.name.endsWith(BACKUP_FILE_EXTENSION)) {
                runCatching { existing.delete() }
            }
        }
        val cacheFile = File(exportDir, fileName)
        cacheFile.writeText(jsonString, Charsets.UTF_8)

        BackupExportResult(
            cacheFile = cacheFile,
            fileName = fileName,
            jsonString = jsonString,
            sceneCount = scenes.size,
            sourceCount = totalSourceCount,
            excludedMediaCount = excludedMediaCount,
            hasSensitiveBrowserUrlWarning = hasSensitiveBrowserUrlWarning
        )
    }

    suspend fun writeBackupToUri(
        context: Context,
        destinationUri: Uri,
        jsonContent: String
    ) = withContext(Dispatchers.IO) {
        val out = context.contentResolver.openOutputStream(destinationUri)
            ?: throw IOException("Unable to open output stream to save file")
        out.use { stream ->
            stream.write(jsonContent.toByteArray(Charsets.UTF_8))
            stream.flush()
        }
    }

    fun buildShareIntent(context: Context, cacheFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            cacheFile
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "KU LIVE Backup (${cacheFile.name})")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    suspend fun readAndValidateBackupFromUri(context: Context, uri: Uri): ParsedBackup = withContext(Dispatchers.IO) {
        val rawText = context.contentResolver.openInputStream(uri)?.use { input ->
            input.bufferedReader(Charsets.UTF_8).readText()
        } ?: throw BackupValidationException("Unable to read backup file.")
        parseAndValidateBackup(rawText)
    }

    fun parseAndValidateBackup(rawJson: String): ParsedBackup {
        if (rawJson.isBlank()) {
            throw BackupValidationException("Backup file is empty.")
        }
        val root = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            throw BackupValidationException("Backup file is not valid JSON.", e)
        }

        if (!root.has("backupVersion")) {
            throw BackupValidationException("Missing backup version. Not a valid KU LIVE backup.")
        }
        val version = root.optInt("backupVersion", -1)
        if (version != BACKUP_VERSION) {
            throw BackupValidationException("Unsupported backup version: $version. Please update the app.")
        }

        val appVersion = root.optString("appVersion", "")
        if (!root.has("scenes")) {
            throw BackupValidationException("Missing scenes data in backup.")
        }
        val scenesArray = root.optJSONArray("scenes")
            ?: throw BackupValidationException("Invalid scenes format in backup.")
        if (scenesArray.length() == 0) {
            throw BackupValidationException("No scenes found in backup file.")
        }

        val parsedScenes = mutableListOf<BackupSceneItem>()
        var totalSources = 0
        var missingMediaCount = 0

        for (i in 0 until scenesArray.length()) {
            val sceneObj = scenesArray.optJSONObject(i)
                ?: throw BackupValidationException("Scene #${i + 1} data is corrupted.")
            val sceneName = sceneObj.optString("name", "").trim()
            if (sceneName.isEmpty()) {
                throw BackupValidationException("Scene #${i + 1} name is missing.")
            }
            val displayOrder = sceneObj.optInt("displayOrder", i)
            val isDefault = sceneObj.optBoolean("isDefault", i == 0)
            val sceneCanvasMode = CanvasMode.fromString(sceneObj.optString("canvasMode", "")).id
            val sourcesArray = sceneObj.optJSONArray("sources") ?: JSONArray()

            val parsedSources = mutableListOf<BackupSourceItem>()
            for (j in 0 until sourcesArray.length()) {
                val srcObj = sourcesArray.optJSONObject(j)
                    ?: throw BackupValidationException("Source #${j + 1} in scene '$sceneName' is corrupted.")
                val typeRaw = srcObj.optString("sourceType", "")
                val sourceType = try {
                    SourceType.valueOf(typeRaw.trim().uppercase(Locale.US))
                } catch (e: Exception) {
                    throw BackupValidationException("Unknown sourceType '$typeRaw' in scene '$sceneName'.", e)
                }
                val sourceName = srcObj.optString("sourceName", sourceType.name)
                val posX = srcObj.optDouble("posX", 0.1).toFloat().coerceIn(-3.0f, 4.0f)
                val posY = srcObj.optDouble("posY", 0.1).toFloat().coerceIn(-3.0f, 4.0f)
                val width = srcObj.optDouble("width", 0.4).toFloat().coerceIn(0.005f, 6.0f)
                val height = srcObj.optDouble("height", 0.3).toFloat().coerceIn(0.005f, 6.0f)
                val rotation = srcObj.optDouble("rotation", 0.0).toFloat()
                val opacity = srcObj.optDouble("opacity", 1.0).toFloat().coerceIn(0f, 1f)
                val isVisible = srcObj.optBoolean("isVisible", true)
                val isLocked = srcObj.optBoolean("isLocked", false)
                val zIndex = srcObj.optInt("zIndex", j)
                val sizePercent = srcObj.optInt("sizePercent", 100).coerceIn(10, 300)
                val configJson = srcObj.optString("configJson", "{}").ifBlank { "{}" }
                try {
                    JSONObject(configJson)
                } catch (e: Exception) {
                    throw BackupValidationException("Source '$sourceName' configJson is corrupted.", e)
                }

                if (sourceType == SourceType.IMAGE || sourceType == SourceType.VIDEO || sourceType == SourceType.GIF) {
                    val uri = MediaStorageUtil.getSourceMediaUri(sourceType, configJson)
                    if (uri.isEmpty()) {
                        missingMediaCount++
                    }
                }

                totalSources++
                parsedSources.add(
                    BackupSourceItem(
                        sourceType = sourceType,
                        sourceName = sourceName,
                        posX = posX,
                        posY = posY,
                        width = width,
                        height = height,
                        rotation = rotation,
                        opacity = opacity,
                        isVisible = isVisible,
                        isLocked = isLocked,
                        zIndex = zIndex,
                        configJson = configJson,
                        sizePercent = sizePercent
                    )
                )
            }

            parsedScenes.add(
                BackupSceneItem(
                    name = sceneName,
                    displayOrder = displayOrder,
                    isDefault = isDefault,
                    sources = parsedSources,
                    canvasMode = sceneCanvasMode
                )
            )
        }

        val profileObj = root.optJSONObject("streamProfile")
        val profileSettings = profileObj?.let { p ->
            val rawRes = p.optString("resolution", "1080p")
            val validRes = if (rawRes in listOf("480p", "720p", "1080p")) rawRes else "1080p"
            val rawFps = p.optInt("fps", 30)
            val validFps = if (rawFps in listOf(30, 60)) rawFps else 30
            val rawBitrate = p.optInt("bitrate", 4500).coerceIn(500, 25000)
            val audioBitrate = p.optInt("audioBitrateKbps", 128).coerceIn(64, 320)
            val audioSampleRate = p.optInt("audioSampleRateHz", 48000).let {
                if (it == 48000 || it == 44100) it else 48000
            }
            BackupProfileSettings(
                resolution = validRes,
                orientation = normalizeStreamOrientation(p.optString("orientation", "LANDSCAPE")),
                fps = validFps,
                bitrateKbps = rawBitrate,
                audioBitrateKbps = audioBitrate,
                audioSampleRateHz = audioSampleRate
            )
        }

        val settingsObj = root.optJSONObject("appSettings")
        val appSettings = settingsObj?.let { s ->
            val pauseScaleRaw = ScreenScaleMode.fromString(s.optString("pauseScreenScaleMode", ScreenScaleMode.CROP.id))
            val pauseScale = if (pauseScaleRaw == ScreenScaleMode.FIT || pauseScaleRaw == ScreenScaleMode.CROP) {
                pauseScaleRaw
            } else {
                ScreenScaleMode.CROP
            }
            val verticalScaleRaw = ScreenScaleMode.fromString(
                s.optString("verticalScreenScaleMode", ScreenScaleMode.FIT_BLUR.id),
                fallback = ScreenScaleMode.FIT_BLUR
            )
            val verticalScale = if (verticalScaleRaw in ScreenScaleMode.optionsForMode(CanvasMode.VERTICAL)) {
                verticalScaleRaw
            } else {
                ScreenScaleMode.FIT_BLUR
            }
            val parseScreenLook: (String) -> ScreenLookSettings = { key ->
                val obj = s.optJSONObject(key)
                if (obj == null) {
                    ScreenLookSettings.DEFAULT
                } else {
                    ScreenLookSettings(
                        enabled = obj.optBoolean("enabled", false),
                        saturationPercent = obj.optInt("saturationPercent", ScreenLookSettings.DEFAULT_SATURATION_PERCENT),
                        brightness = obj.optInt("brightness", ScreenLookSettings.DEFAULT_BRIGHTNESS),
                        sharpness = obj.optInt("sharpness", ScreenLookSettings.DEFAULT_SHARPNESS)
                    ).sanitized()
                }
            }
            BackupAppSettings(
                floatingControlsEnabled = s.optBoolean("floatingControlsEnabled", true),
                showOverlayInStream = s.optBoolean("showOverlayInStream", false),
                screenScaleMode = ScreenScaleMode.fromString(s.optString("screenScaleMode", ScreenScaleMode.FIT.id)),
                freezeScreenInStudio = s.optBoolean("freezeScreenInStudio", true),
                captureSafeNotificationMode = s.optBoolean("captureSafeNotificationMode", false),
                remoteLiveViewEnabled = s.optBoolean("remoteLiveViewEnabled", false),
                remoteStopAllowed = s.optBoolean("remoteStopAllowed", false),
                safeVideoMode = s.optBoolean("safeVideoMode", false),
                pauseScreenScaleMode = pauseScale,
                debugStressMode = s.optBoolean("debugStressMode", false),
                dualMicEnabled = s.optBoolean("dualMicEnabled", false),
                verticalScreenScaleMode = verticalScale,
                landscapeScreenLook = parseScreenLook("landscapeScreenLook"),
                verticalScreenLook = parseScreenLook("verticalScreenLook"),
                echoCancellationMode = if (s.has("echoCancellationMode")) {
                    EchoCancellationMode.fromString(s.optString("echoCancellationMode", EchoCancellationMode.AUTO.id))
                } else {
                    null
                },
                audioGlitchLogEnabled = if (s.has("audioGlitchLogEnabled")) {
                    s.optBoolean("audioGlitchLogEnabled", true)
                } else {
                    null
                },
                micVolume = if (s.has("micVolume")) {
                    s.optDouble("micVolume", 1.0).toFloat().coerceIn(0f, 2f)
                } else {
                    null
                },
                micSourcePreference = if (s.has("micSourcePreference")) {
                    MicSourcePreference.fromString(s.optString("micSourcePreference", MicSourcePreference.AUTO.id))
                } else {
                    null
                },
                audioMixMode = if (s.has("audioMixMode")) {
                    AudioMixMode.fromString(s.optString("audioMixMode", AudioMixMode.MIX.id))
                } else {
                    null
                },
                micAgcEnabled = if (s.has("micAgcEnabled")) s.optBoolean("micAgcEnabled", true) else null,
                micAgcStrength = if (s.has("micAgcStrength")) DspStrength.fromString(s.optString("micAgcStrength", DspStrength.MEDIUM.id)) else null,
                micGateEnabled = if (s.has("micGateEnabled")) s.optBoolean("micGateEnabled", true) else null,
                micGateStrength = if (s.has("micGateStrength")) DspStrength.fromString(s.optString("micGateStrength", DspStrength.MEDIUM.id)) else null
            )
        }

        val activeCanvasMode = if (root.has("activeCanvasMode")) {
            CanvasMode.fromString(root.optString("activeCanvasMode", ""))
        } else {
            null
        }

        val parsedPngTuberProfiles = root.optJSONArray("pngtuberProfiles")?.let { arr ->
            PngTuberProfile.decodeListFromJson(arr.toString())
        } ?: emptyList()

        return ParsedBackup(
            backupVersion = version,
            appVersion = appVersion,
            scenes = parsedScenes,
            streamProfile = profileSettings,
            appSettings = appSettings,
            totalSourceCount = totalSources,
            missingMediaCount = missingMediaCount,
            activeCanvasMode = activeCanvasMode,
            pngtuberProfiles = parsedPngTuberProfiles
        )
    }

    suspend fun importBackup(
        context: Context,
        parsedBackup: ParsedBackup,
        mode: BackupImportMode,
        database: AppDatabase = AppDatabase.getInstance(context),
        studioPrefs: StudioPreferences = StudioPreferences(context),
        applyToRuntimeEngine: Boolean = true
    ): BackupImportResult = withContext(Dispatchers.IO) {
        val sceneDao = database.sceneDao()
        val sourceDao = database.sourceDao()
        val profileDao = database.streamProfileDao()

        var targetSceneIdToActivate: Long? = null
        var importedSourceCount = 0
        var updatedSelectedProfile: StreamProfileEntity? = null

        val activeModeBeforeImport = studioPrefs.getActiveCanvasModeSync()
        val insertedScenesByMode = mutableMapOf<CanvasMode, MutableList<Pair<Long, Boolean>>>()

        database.withTransaction {
            val existingScenes = sceneDao.getAllScenesSync()
            val hasExistingDefaultByMode = existingScenes
                .groupBy { CanvasMode.fromString(it.canvasMode) }
                .mapValues { (_, list) -> list.any { it.isDefault } }
            val nextDisplayOrderBase = if (mode == BackupImportMode.REPLACE_ALL) {
                0
            } else {
                (existingScenes.maxOfOrNull { it.displayOrder } ?: -1) + 1
            }

            if (mode == BackupImportMode.REPLACE_ALL) {
                sourceDao.deleteAllSources()
                sceneDao.deleteAllScenes()
            }

            var defaultCandidateSceneId: Long? = null
            var firstInsertedSceneId: Long? = null

            parsedBackup.scenes.forEachIndexed { index, sceneItem ->
                val sceneMode = CanvasMode.fromString(sceneItem.canvasMode)
                val hasExistingDefaultForMode = hasExistingDefaultByMode[sceneMode] == true
                val isDefaultForInsert = if (mode == BackupImportMode.REPLACE_ALL) {
                    sceneItem.isDefault
                } else {
                    !hasExistingDefaultForMode && sceneItem.isDefault
                }
                val newSceneId = sceneDao.insertScene(
                    SceneEntity(
                        id = 0L,
                        name = sceneItem.name,
                        displayOrder = nextDisplayOrderBase + index,
                        isDefault = isDefaultForInsert,
                        canvasMode = sceneMode.id
                    )
                )
                insertedScenesByMode.getOrPut(sceneMode) { mutableListOf() }.add(newSceneId to sceneItem.isDefault)
                if (firstInsertedSceneId == null) {
                    firstInsertedSceneId = newSceneId
                }
                if (sceneItem.isDefault && defaultCandidateSceneId == null) {
                    defaultCandidateSceneId = newSceneId
                }

                if (sceneItem.sources.isNotEmpty()) {
                    val sourceEntities = sceneItem.sources.map { src ->
                        SourceEntity(
                            id = 0L,
                            sceneId = newSceneId,
                            sourceType = src.sourceType,
                            sourceName = src.sourceName,
                            posX = src.posX,
                            posY = src.posY,
                            width = src.width,
                            height = src.height,
                            rotation = src.rotation,
                            opacity = src.opacity,
                            isVisible = src.isVisible,
                            isLocked = src.isLocked,
                            zIndex = src.zIndex,
                            configJson = src.configJson,
                            sizePercent = src.sizePercent
                        )
                    }
                    sourceDao.insertSources(sourceEntities)
                    importedSourceCount += sourceEntities.size
                }
            }

            val preferredList = insertedScenesByMode[activeModeBeforeImport]
            val preferredDefaultId = preferredList?.firstOrNull { it.second }?.first ?: preferredList?.firstOrNull()?.first
            targetSceneIdToActivate = preferredDefaultId ?: defaultCandidateSceneId ?: firstInsertedSceneId

            // Update stream profile encoding settings WITHOUT touching streamKey or rtmpUrl
            val importedProfile = parsedBackup.streamProfile
            if (importedProfile != null) {
                val existingSelected = profileDao.getSelectedProfileSync()
                if (existingSelected != null) {
                    val updated = existingSelected.copy(
                        resolution = importedProfile.resolution,
                        streamOrientation = normalizeStreamOrientation(importedProfile.orientation),
                        fps = importedProfile.fps,
                        videoBitrateKbps = importedProfile.bitrateKbps,
                        audioBitrateKbps = importedProfile.audioBitrateKbps,
                        audioSampleRateHz = importedProfile.audioSampleRateHz
                    )
                    profileDao.updateProfile(updated)
                    updatedSelectedProfile = updated
                } else {
                    val inserted = StreamProfileEntity(
                        id = 0L,
                        profileName = "YouTube Live (Primary)",
                        destination = StreamDestination.YOUTUBE,
                        rtmpUrl = StreamDestination.YOUTUBE.defaultRtmpServer,
                        streamKey = "",
                        resolution = importedProfile.resolution,
                        streamOrientation = normalizeStreamOrientation(importedProfile.orientation),
                        fps = importedProfile.fps,
                        videoBitrateKbps = importedProfile.bitrateKbps,
                        audioBitrateKbps = importedProfile.audioBitrateKbps,
                        audioSampleRateHz = importedProfile.audioSampleRateHz,
                        isSelected = true
                    )
                    val newProfId = profileDao.insertProfile(inserted)
                    updatedSelectedProfile = inserted.copy(id = newProfId)
                }
            }
        }

        // Apply preferences outside DB transaction (preserving remote_live_view_key, remote_port, pause_screen_media_path)
        studioPrefs.setCleanCanvasDone()
        val settings = parsedBackup.appSettings
        if (settings != null) {
            studioPrefs.setFloatingControlsEnabled(settings.floatingControlsEnabled)
            studioPrefs.setShowOverlayInStream(settings.showOverlayInStream)
            studioPrefs.setScreenScaleMode(settings.screenScaleMode)
            studioPrefs.setVerticalScreenScaleMode(settings.verticalScreenScaleMode)
            studioPrefs.setFreezeScreenInStudio(settings.freezeScreenInStudio)
            studioPrefs.setCaptureSafeNotificationMode(settings.captureSafeNotificationMode)
            studioPrefs.setRemoteLiveViewEnabled(settings.remoteLiveViewEnabled)
            studioPrefs.setRemoteStopAllowed(settings.remoteStopAllowed)
            studioPrefs.setSafeVideoMode(settings.safeVideoMode)
            studioPrefs.setPauseScreenScaleMode(settings.pauseScreenScaleMode)
            studioPrefs.setDebugStressMode(settings.debugStressMode)
            studioPrefs.setDualMicEnabled(settings.dualMicEnabled)
            settings.echoCancellationMode?.let { studioPrefs.setEchoCancellationMode(it) }
            settings.audioGlitchLogEnabled?.let { studioPrefs.setAudioGlitchLogEnabled(it) }
            settings.micVolume?.let { studioPrefs.setMicVolume(it) }
            settings.micSourcePreference?.let { studioPrefs.setMicSourcePreference(it) }
            settings.audioMixMode?.let { studioPrefs.setAudioMixMode(it) }
            settings.micAgcEnabled?.let { studioPrefs.setMicAgcEnabled(it) }
            settings.micAgcStrength?.let { studioPrefs.setMicAgcStrength(it) }
            settings.micGateEnabled?.let { studioPrefs.setMicGateEnabled(it) }
            settings.micGateStrength?.let { studioPrefs.setMicGateStrength(it) }
            studioPrefs.setScreenLookSettingsForCanvas(CanvasMode.LANDSCAPE, settings.landscapeScreenLook)
            studioPrefs.setScreenLookSettingsForCanvas(CanvasMode.VERTICAL, settings.verticalScreenLook)
        }
        if (parsedBackup.pngtuberProfiles.isNotEmpty()) {
            PngTuberRepository.getInstance(context).replaceProfilesFromBackup(parsedBackup.pngtuberProfiles)
        }

        if (applyToRuntimeEngine) {
            try {
                val engine = RtmpStreamEngine.getInstance(context)
                if (settings != null) {
                    settings.echoCancellationMode?.let { engine.setEchoCancellationMode(it) }
                    settings.audioGlitchLogEnabled?.let { engine.setAudioGlitchLogEnabled(it) }
                    settings.micVolume?.let { engine.setMicVolume(it) }
                    settings.micSourcePreference?.let { engine.setMicSourcePreference(it) }
                    settings.audioMixMode?.let { engine.setAudioMixMode(it) }
                    settings.micAgcEnabled?.let { engine.setMicAgcEnabled(it) }
                    settings.micAgcStrength?.let { engine.setMicAgcStrength(it) }
                    settings.micGateEnabled?.let { engine.setMicGateEnabled(it) }
                    settings.micGateStrength?.let { engine.setMicGateStrength(it) }
                    engine.compositor.showOverlayInStream = settings.showOverlayInStream
                    val activeModeAfterImport = studioPrefs.getActiveCanvasModeSync()
                    val activeScaleAfterImport = if (activeModeAfterImport == CanvasMode.VERTICAL) {
                        settings.verticalScreenScaleMode
                    } else {
                        settings.screenScaleMode
                    }
                    engine.setScreenScaleMode(activeScaleAfterImport)
                    val activeLookAfterImport = if (activeModeAfterImport == CanvasMode.VERTICAL) {
                        settings.verticalScreenLook
                    } else {
                        settings.landscapeScreenLook
                    }
                    engine.setScreenLookSettings(activeLookAfterImport)
                    engine.refreshPauseScreenMedia(scaleMode = settings.pauseScreenScaleMode)
                    engine.refreshHoldScreenFrameState()
                    FloatingControlManager.getInstance(context)
                        .setCaptureSafeNotificationModeEnabled(settings.captureSafeNotificationMode, engine.isSessionLive())
                }
                if (updatedSelectedProfile != null) {
                    engine.updateCanvasSizeFromProfile(updatedSelectedProfile)
                }
                val activateId = targetSceneIdToActivate
                if (activateId != null) {
                    engine.activateSceneAndAwait(
                        sceneId = activateId,
                        restartMediaFromStart = true
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Non-fatal runtime engine sync warning after import: ${e.message}")
            }
        }

        BackupImportResult(
            importedSceneCount = parsedBackup.scenes.size,
            importedSourceCount = importedSourceCount,
            missingMediaCount = parsedBackup.missingMediaCount,
            activatedSceneId = targetSceneIdToActivate
        )
    }
}
