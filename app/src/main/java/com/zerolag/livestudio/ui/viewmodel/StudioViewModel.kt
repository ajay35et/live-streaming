package com.zerolag.livestudio.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zerolag.livestudio.data.models.*
import com.zerolag.livestudio.data.repository.StudioRepository
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = StudioRepository(application)
    private val engine = RtmpStreamEngine.getInstance(application)
    private val prefs = com.zerolag.livestudio.data.preferences.StudioPreferences(application)

    val activeCanvasMode: StateFlow<CanvasMode> = engine.activeCanvasMode

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val allScenes: StateFlow<List<SceneEntity>> = activeCanvasMode
        .flatMapLatest { mode -> repository.getScenesByMode(mode) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _selectedSceneId = MutableStateFlow<Long?>(null)
    val selectedSceneId: StateFlow<Long?> = _selectedSceneId.asStateFlow()

    private val _currentSources = MutableStateFlow<List<SourceEntity>>(emptyList())
    val currentSources: StateFlow<List<SourceEntity>> = _currentSources.asStateFlow()

    private val _selectedSourceId = MutableStateFlow<Long?>(null)
    val selectedSourceId: StateFlow<Long?> = _selectedSourceId.asStateFlow()

    val isBrbActive: StateFlow<Boolean> = engine.isBrbActive
    val screenScaleMode: StateFlow<ScreenScaleMode> = engine.screenScaleMode
    val screenLookSettings: StateFlow<ScreenLookSettings> = engine.screenLookSettings
    val canvasDimensions: StateFlow<Pair<Int, Int>> = engine.canvasDimensions
    val captureWarning: StateFlow<String?> = engine.captureWarning

    private val _isStudioLoading = MutableStateFlow(true)
    val isStudioLoading: StateFlow<Boolean> = _isStudioLoading.asStateFlow()

    private data class SizeAnchor(
        val baseWidth: Float,
        val baseHeight: Float,
        val centerX: Float,
        val centerY: Float
    )

    companion object {
        fun scaleSourceAroundCenter(
            source: SourceEntity,
            baseWidth: Float,
            baseHeight: Float,
            centerX: Float,
            centerY: Float,
            targetPercent: Int
        ): SourceEntity {
            val clampedPct = targetPercent.coerceIn(10, 300)
            val scale = clampedPct / 100f
            val newW = (baseWidth * scale).coerceIn(0.005f, 6.0f)
            val newH = (baseHeight * scale).coerceIn(0.005f, 6.0f)
            val newX = (centerX - newW / 2f).coerceIn(-3.0f, 4.0f)
            val newY = (centerY - newH / 2f).coerceIn(-3.0f, 4.0f)
            return source.copy(
                posX = newX,
                posY = newY,
                width = newW,
                height = newH,
                sizePercent = clampedPct
            )
        }
    }

    private var sceneJob: Job? = null
    private val sizeAnchorMap = mutableMapOf<Long, SizeAnchor>()
    @Volatile
    private var creatingDefaultVerticalScene = false

    init {
        viewModelScope.launch {
            combine(
                activeCanvasMode,
                prefs.screenScaleMode,
                prefs.verticalScreenScaleMode
            ) { canvasMode, landscapeScale, verticalScale ->
                if (canvasMode == CanvasMode.VERTICAL) verticalScale else landscapeScale
            }.collectLatest { mode ->
                engine.setScreenScaleMode(mode)
            }
        }
        viewModelScope.launch {
            prefs.activeCanvasMode.collectLatest { prefMode ->
                if (!engine.isSessionLive() && engine.activeCanvasMode.value != prefMode) {
                    engine.setCanvasMode(prefMode)
                }
            }
        }
        viewModelScope.launch {
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            activeCanvasMode
                .flatMapLatest { mode ->
                    repository.getScenesByMode(mode).map { scenes -> mode to scenes }
                }
                .collectLatest { (mode, scenes) ->
                    if (scenes.isEmpty()) {
                        if (mode == CanvasMode.VERTICAL && !creatingDefaultVerticalScene) {
                            creatingDefaultVerticalScene = true
                            try {
                                val existingVertical = repository.getScenesByModeSync(CanvasMode.VERTICAL)
                                if (existingVertical.isEmpty()) {
                                    val newId = repository.saveScene(
                                        SceneEntity(
                                            name = "Vertical Scene 1",
                                            displayOrder = 0,
                                            isDefault = true,
                                            canvasMode = CanvasMode.VERTICAL.id
                                        )
                                    )
                                    prefs.saveLastActiveSceneIdSync(CanvasMode.VERTICAL, newId)
                                }
                            } finally {
                                creatingDefaultVerticalScene = false
                            }
                        } else if (repository.getScenesByModeSync(mode).isEmpty()) {
                            _isStudioLoading.value = false
                        }
                        return@collectLatest
                    }

                    val currentId = _selectedSceneId.value
                    val currentExists = currentId != null && scenes.any { it.id == currentId }
                    if (!currentExists) {
                        val lastModeScene = prefs.getLastActiveSceneIdSync(mode)
                            ?.takeIf { id -> scenes.any { it.id == id } }
                        val engineActive = engine.activeSceneId.value
                            ?.takeIf { id -> scenes.any { it.id == id } }
                        val chosenId = lastModeScene
                            ?: engineActive
                            ?: (scenes.firstOrNull { it.isDefault } ?: scenes.first()).id
                        prefs.saveLastActiveSceneIdSync(mode, chosenId)
                        selectSceneInternal(chosenId, syncFromEngine = engine.isSessionLive() && engineActive == chosenId)
                    }

                    // One-time cleanup for clean_canvas_v1 on default Landscape Main Live scene
                    if (mode == CanvasMode.LANDSCAPE) {
                        val isCleaned = prefs.isCleanCanvasDone.first()
                        if (!isCleaned) {
                            val mainLiveScene = scenes.firstOrNull { it.name == "Main Live" }
                                ?: scenes.firstOrNull { it.isDefault }
                            if (mainLiveScene != null) {
                                repository.deleteSourcesForScene(mainLiveScene.id)
                            }
                            prefs.setCleanCanvasDone()
                        }
                    }
                }
        }
        viewModelScope.launch {
            engine.activeSceneId.collectLatest { extSceneId ->
                if (extSceneId != null && extSceneId != _selectedSceneId.value) {
                    val modeScenes = allScenes.value
                    val existsInActiveMode = modeScenes.any { it.id == extSceneId }
                    if (existsInActiveMode) {
                        prefs.saveLastActiveSceneIdSync(activeCanvasMode.value, extSceneId)
                        selectSceneInternal(extSceneId, syncFromEngine = true)
                    }
                }
            }
        }
    }

    fun switchCanvasMode(targetMode: CanvasMode): Boolean {
        if (engine.isSessionLive()) {
            android.widget.Toast.makeText(
                getApplication(),
                "Stop the stream to change mode",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return false
        }
        val oldMode = activeCanvasMode.value
        if (oldMode == targetMode) return true

        engine.resetCanvasAndCachesForMode(targetMode)
        val (w, h) = engine.canvasDimensions.value
        val modeLabel = if (targetMode == CanvasMode.VERTICAL) "Vertical ($w x $h)" else "Landscape ($w x $h)"
        android.widget.Toast.makeText(
            getApplication(),
            "Canvas reset: $modeLabel",
            android.widget.Toast.LENGTH_SHORT
        ).show()

        _selectedSceneId.value?.let { currentId ->
            prefs.saveLastActiveSceneIdSync(oldMode, currentId)
        }
        _selectedSourceId.value = null
        _selectedSceneId.value = null
        sizeAnchorMap.clear()
        sceneJob?.cancel()
        _currentSources.value = emptyList()
        engine.setActiveSources(
            sources = emptyList(),
            restartMediaFromStart = false,
            activeSceneId = null
        )
        viewModelScope.launch {
            prefs.setActiveCanvasMode(targetMode)
        }
        return true
    }

    private fun applyOptimisticSourcesUpdate(updatedList: List<SourceEntity>, sceneId: Long? = _selectedSceneId.value) {
        _currentSources.value = updatedList
        if (sceneId != null) {
            engine.activateScene(
                sceneId = sceneId,
                preloadedSources = updatedList,
                restartMediaFromStart = false
            )
        } else {
            engine.setActiveSources(
                sources = updatedList,
                restartMediaFromStart = false,
                activeSceneId = null
            )
        }
    }

    fun selectScene(sceneId: Long) {
        prefs.saveLastActiveSceneIdSync(activeCanvasMode.value, sceneId)
        selectSceneInternal(sceneId, syncFromEngine = false)
    }

    private fun selectSceneInternal(sceneId: Long, syncFromEngine: Boolean) {
        val isSceneSwitch = _selectedSceneId.value != sceneId
        if (isSceneSwitch) {
            _selectedSourceId.value = null
            sizeAnchorMap.clear()
        }
        val alreadyActiveInEngine = engine.activeSceneId.value == sceneId
        _selectedSceneId.value = sceneId
        this.sceneJob?.cancel()
        this.sceneJob = viewModelScope.launch {
            var firstEmission = isSceneSwitch && !alreadyActiveInEngine && !syncFromEngine
            var initialSync = syncFromEngine
            repository.getSourcesForScene(sceneId).collectLatest { sources ->
                _currentSources.value = sources
                _isStudioLoading.value = false
                if (initialSync) {
                    initialSync = false
                    firstEmission = false
                    return@collectLatest
                }
                val currentEngineScene = engine.activeSceneId.value
                if (!firstEmission && currentEngineScene != null && currentEngineScene != sceneId) {
                    return@collectLatest
                }
                engine.activateSceneAndAwait(
                    sceneId = sceneId,
                    preloadedSources = sources,
                    restartMediaFromStart = firstEmission
                )
                firstEmission = false
            }
        }
    }

    fun createScene(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val mode = activeCanvasMode.value
        val nextOrder = (allScenes.value.maxOfOrNull { it.displayOrder } ?: -1) + 1
        viewModelScope.launch {
            val sceneId = repository.saveScene(
                SceneEntity(
                    name = trimmed,
                    displayOrder = nextOrder,
                    isDefault = false,
                    canvasMode = mode.id
                )
            )
            selectScene(sceneId)
        }
    }

    fun renameScene(scene: SceneEntity, newName: String) {
        val trimmed = newName.trim()
        val mode = activeCanvasMode.value
        if (trimmed.isEmpty() || scene.canvasMode != mode.id) return
        viewModelScope.launch {
            repository.saveScene(scene.copy(name = trimmed))
        }
    }

    fun duplicateScene(scene: SceneEntity) {
        val mode = activeCanvasMode.value
        if (scene.canvasMode != mode.id) return
        val nextOrder = (allScenes.value.maxOfOrNull { it.displayOrder } ?: -1) + 1
        viewModelScope.launch {
            val newSceneId = repository.duplicateScene(
                scene = scene,
                newName = "${scene.name} Copy",
                displayOrder = nextOrder
            )
            selectScene(newSceneId)
        }
    }

    fun moveSceneOrder(sceneId: Long, moveUp: Boolean) {
        val mode = activeCanvasMode.value
        val modeScenes = allScenes.value.filter { it.canvasMode == mode.id }.toMutableList()
        val idx = modeScenes.indexOfFirst { it.id == sceneId }
        if (idx == -1) return
        val targetIdx = if (moveUp) idx - 1 else idx + 1
        if (targetIdx !in modeScenes.indices) return
        val item = modeScenes.removeAt(idx)
        modeScenes.add(targetIdx, item)
        val reordered = modeScenes.mapIndexed { order, sc -> sc.copy(displayOrder = order) }
        viewModelScope.launch {
            repository.saveScenes(reordered)
        }
    }

    fun deleteScene(scene: SceneEntity) {
        val mode = activeCanvasMode.value
        if (scene.canvasMode != mode.id) return
        viewModelScope.launch {
            val existingSources = repository.getSourcesForSceneList(scene.id)
            repository.deleteScene(scene)
            existingSources.forEach { src -> cleanupSourceMedia(src) }
        }
    }

    private suspend fun isMediaUriReferencedElsewhere(uri: String, excludeSourceId: Long): Boolean {
        if (uri.isEmpty()) return false
        if (prefs.getPauseScreenMediaPathSync() == uri) return true
        return repository.getAllSourcesSync().any { other ->
            other.id != excludeSourceId &&
                com.zerolag.livestudio.util.MediaStorageUtil.getSourceMediaUri(other.sourceType, other.configJson) == uri
        }
    }

    private fun cleanupSourceMedia(source: SourceEntity) {
        when (source.sourceType) {
            SourceType.IMAGE -> {
                val uri = try { org.json.JSONObject(source.configJson).optString("imageUri", "") } catch (_: Exception) { "" }
                if (uri.isNotEmpty()) {
                    viewModelScope.launch {
                        if (!isMediaUriReferencedElsewhere(uri, source.id)) {
                            com.zerolag.livestudio.util.MediaStorageUtil.deleteMediaFile(getApplication(), uri)
                            engine.compositor.evictImage(uri)
                        }
                    }
                }
            }
            SourceType.VIDEO -> {
                val uri = try { org.json.JSONObject(source.configJson).optString("videoUri", "") } catch (_: Exception) { "" }
                if (uri.isNotEmpty()) {
                    viewModelScope.launch {
                        if (!isMediaUriReferencedElsewhere(uri, source.id)) {
                            com.zerolag.livestudio.util.MediaStorageUtil.deleteMediaFile(getApplication(), uri)
                        }
                    }
                }
                engine.videoPlayerManager.releaseSource(source.id)
            }
            SourceType.GIF -> {
                val uri = try {
                    val json = org.json.JSONObject(source.configJson)
                    json.optString("gifUri").takeIf { it.isNotEmpty() } ?: json.optString("imageUri", "")
                } catch (_: Exception) { "" }
                if (!uri.isNullOrEmpty()) {
                    viewModelScope.launch {
                        if (!isMediaUriReferencedElsewhere(uri, source.id)) {
                            com.zerolag.livestudio.util.MediaStorageUtil.deleteMediaFile(getApplication(), uri)
                        }
                    }
                }
                engine.gifPlayerManager.releaseSource(source.id)
            }
            SourceType.BROWSER -> {
                engine.browserLayerManager.releaseSource(source.id)
            }
            else -> {}
        }
    }

    fun clearCurrentSceneSources() {
        val sceneId = _selectedSceneId.value ?: return
        val existing = _currentSources.value
        _selectedSourceId.value = null
        sizeAnchorMap.clear()
        applyOptimisticSourcesUpdate(emptyList(), sceneId = sceneId)
        viewModelScope.launch {
            repository.deleteSourcesForScene(sceneId)
            existing.forEach { source ->
                cleanupSourceMedia(source)
            }
        }
    }

    fun selectSource(sourceId: Long?) {
        _selectedSourceId.value = sourceId
    }

    fun addSource(sourceType: SourceType, name: String, configJson: String = "{}") {
        val sceneId = _selectedSceneId.value ?: return
        viewModelScope.launch {
            try {
                val currentList = _currentSources.value
                val count = currentList.size

                if (sourceType == SourceType.VIDEO) {
                    val videoCount = currentList.count { it.sourceType == SourceType.VIDEO }
                    val safeMode = prefs.isSafeVideoModeSync()
                    val maxVideoLayers = if (safeMode) 1 else 2
                    if (videoCount >= maxVideoLayers) {
                        val msg = if (safeMode) {
                            "Safe Video Mode: Maximum 1 video layer allowed"
                        } else {
                            "Maximum 2 video layers allowed"
                        }
                        android.widget.Toast.makeText(getApplication(), msg, android.widget.Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                } else if (sourceType == SourceType.BROWSER) {
                    val browserCount = currentList.count { it.sourceType == SourceType.BROWSER }
                    if (browserCount >= com.zerolag.livestudio.capture.BrowserLayerManager.MAX_BROWSER_LAYERS) {
                        android.widget.Toast.makeText(
                            getApplication(),
                            "Maximum ${com.zerolag.livestudio.capture.BrowserLayerManager.MAX_BROWSER_LAYERS} Browser layers allowed per scene",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                        return@launch
                    }
                }

                // Sensible defaults per source type and active canvas mode
                val isVertical = activeCanvasMode.value == CanvasMode.VERTICAL
                val (defX, defY, defW, defH) = if (isVertical) {
                    when (sourceType) {
                        SourceType.SCREEN -> listOf(0f, 0f, 1.0f, 1.0f)
                        SourceType.CAMERA -> listOf(0.62f, 0.06f, 0.34f, 0.22f)
                        SourceType.IMAGE -> listOf(0.15f, 0.28f, 0.70f, 0.38f)
                        SourceType.VIDEO -> listOf(0.15f, 0.28f, 0.70f, 0.38f)
                        SourceType.GIF -> listOf(0.25f, 0.30f, 0.50f, 0.28f)
                        SourceType.TEXT -> listOf(0.08f, 0.72f, 0.84f, 0.09f)
                        SourceType.INTRO, SourceType.OUTRO, SourceType.BACKGROUND -> listOf(0f, 0f, 1.0f, 1.0f)
                        SourceType.BROWSER -> listOf(0.08f, 0.14f, 0.84f, 0.22f)
                        SourceType.PNGTUBER -> listOf(0.58f, 0.62f, 0.36f, 0.24f)
                    }
                } else {
                    when (sourceType) {
                        SourceType.SCREEN -> listOf(0f, 0f, 1.0f, 1.0f)
                        SourceType.CAMERA -> listOf(0.65f, 0.65f, 0.3f, 0.3f)
                        SourceType.IMAGE -> listOf(0.25f, 0.25f, 0.5f, 0.5f)
                        SourceType.VIDEO -> listOf(0.25f, 0.25f, 0.5f, 0.5f)
                        SourceType.GIF -> listOf(0.25f, 0.25f, 0.4f, 0.4f)
                        SourceType.TEXT -> listOf(0.1f, 0.05f, 0.8f, 0.12f)
                        SourceType.INTRO, SourceType.OUTRO, SourceType.BACKGROUND -> listOf(0f, 0f, 1.0f, 1.0f)
                        SourceType.BROWSER -> listOf(0.1f, 0.1f, 0.8f, 0.4f)
                        SourceType.PNGTUBER -> listOf(0.68f, 0.50f, 0.26f, 0.44f)
                    }
                }

                val finalConfigJson = if (sourceType == SourceType.SCREEN && (configJson == "{}" || configJson.isEmpty())) {
                    if (isVertical) {
                        "{\"scaleMode\":\"${screenScaleMode.value.id}\",\"cropOffsetX\":0.5}"
                    } else {
                        "{\"scaleMode\":\"${screenScaleMode.value.id}\"}"
                    }
                } else configJson

                val source = SourceEntity(
                    sceneId = sceneId,
                    sourceType = sourceType,
                    sourceName = name,
                    posX = defX,
                    posY = defY,
                    width = defW,
                    height = defH,
                    zIndex = count,
                    configJson = finalConfigJson
                )
                val newId = repository.saveSource(source)
                _selectedSourceId.value = newId
            } catch (e: Exception) {
                android.util.Log.e("StudioViewModel", "Error adding source $name: ${e.message}", e)
                android.widget.Toast.makeText(getApplication(), "Failed to add layer", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun updateSourceTransform(
        sourceId: Long,
        posX: Float,
        posY: Float,
        width: Float,
        height: Float,
        rotation: Float
    ) {
        val current = _currentSources.value.find { it.id == sourceId } ?: return
        val clampedW = width.coerceIn(0.005f, 6.0f)
        val clampedH = height.coerceIn(0.005f, 6.0f)
        val sizeChanged = abs(clampedW - current.width) > 0.001f || abs(clampedH - current.height) > 0.001f
        val nextSizePercent = if (sizeChanged) {
            val ratio = clampedW / current.width.coerceAtLeast(0.001f)
            (current.sizePercent * ratio).roundToInt().coerceIn(10, 300)
        } else {
            current.sizePercent.coerceIn(10, 300)
        }
        sizeAnchorMap.remove(sourceId)
        val updated = current.copy(
            posX = posX.coerceIn(-3.0f, 4.0f),
            posY = posY.coerceIn(-3.0f, 4.0f),
            width = clampedW,
            height = clampedH,
            rotation = (rotation % 360f + 360f) % 360f,
            sizePercent = nextSizePercent
        )
        applyOptimisticSourcesUpdate(_currentSources.value.map { if (it.id == sourceId) updated else it })
        viewModelScope.launch {
            repository.saveSource(updated)
        }
    }

    fun updateSourceSizePercent(sourceId: Long, targetPercent: Int) {
        val current = _currentSources.value.find { it.id == sourceId } ?: return
        val clampedPct = targetPercent.coerceIn(10, 300)
        val anchor = sizeAnchorMap.getOrPut(sourceId) {
            val oldScale = current.sizePercent.coerceIn(10, 300) / 100f
            SizeAnchor(
                baseWidth = current.width / oldScale,
                baseHeight = current.height / oldScale,
                centerX = current.posX + current.width / 2f,
                centerY = current.posY + current.height / 2f
            )
        }
        val updated = scaleSourceAroundCenter(
            source = current,
            baseWidth = anchor.baseWidth,
            baseHeight = anchor.baseHeight,
            centerX = anchor.centerX,
            centerY = anchor.centerY,
            targetPercent = clampedPct
        )
        applyOptimisticSourcesUpdate(_currentSources.value.map { if (it.id == sourceId) updated else it })
        viewModelScope.launch {
            repository.saveSource(updated)
        }
    }

    fun updateSourceOpacity(sourceId: Long, opacity: Float) {
        val current = _currentSources.value.find { it.id == sourceId } ?: return
        val updated = current.copy(opacity = opacity.coerceIn(0f, 1.0f))
        applyOptimisticSourcesUpdate(_currentSources.value.map { if (it.id == sourceId) updated else it })
        viewModelScope.launch {
            repository.saveSource(updated)
        }
    }

    fun updateSourceLock(sourceId: Long, isLocked: Boolean) {
        val current = _currentSources.value.find { it.id == sourceId } ?: return
        val updated = current.copy(isLocked = isLocked)
        applyOptimisticSourcesUpdate(_currentSources.value.map { if (it.id == sourceId) updated else it })
        viewModelScope.launch {
            repository.saveSource(updated)
        }
    }

    fun updateSourceConfig(sourceId: Long, configJson: String) {
        val current = _currentSources.value.find { it.id == sourceId } ?: return
        val updatedName = if (current.sourceType == SourceType.PNGTUBER) {
            PngTuberLayerConfig.fromJson(configJson).profileName
        } else {
            current.sourceName
        }
        val updated = current.copy(sourceName = updatedName, configJson = configJson)
        applyOptimisticSourcesUpdate(_currentSources.value.map { if (it.id == sourceId) updated else it })
        viewModelScope.launch {
            repository.saveSource(updated)
            if (current.sourceType == SourceType.SCREEN) {
                val rawMode = try {
                    val json = org.json.JSONObject(configJson)
                    if (json.has("scaleMode")) json.optString("scaleMode") else null
                } catch (_: Exception) {
                    null
                }
                if (!rawMode.isNullOrEmpty()) {
                    val canvasMode = activeCanvasMode.value
                    val defaultMode = ScreenScaleMode.defaultForMode(canvasMode)
                    val parsed = ScreenScaleMode.fromString(rawMode, fallback = defaultMode)
                    val mode = if (parsed in ScreenScaleMode.optionsForMode(canvasMode)) {
                        parsed
                    } else {
                        defaultMode
                    }
                    prefs.setScreenScaleModeForCanvas(canvasMode, mode)
                    engine.setScreenScaleMode(mode)
                }
            }
        }
    }

    fun setScreenScaleMode(mode: ScreenScaleMode) {
        viewModelScope.launch {
            val canvasMode = activeCanvasMode.value
            val sanitized = if (mode in ScreenScaleMode.optionsForMode(canvasMode)) {
                mode
            } else {
                ScreenScaleMode.defaultForMode(canvasMode)
            }
            prefs.setScreenScaleModeForCanvas(canvasMode, sanitized)
            engine.setScreenScaleMode(sanitized)
            val updatedSources = _currentSources.value.map { source ->
                if (source.sourceType == SourceType.SCREEN) {
                    val json = try {
                        org.json.JSONObject(source.configJson)
                    } catch (_: Exception) {
                        org.json.JSONObject()
                    }
                    json.put("scaleMode", sanitized.id)
                    source.copy(configJson = json.toString())
                } else {
                    source
                }
            }
            applyOptimisticSourcesUpdate(updatedSources)
            updatedSources
                .filter { it.sourceType == SourceType.SCREEN }
                .forEach { repository.saveSource(it) }
        }
    }

    fun setScreenLookSettings(settings: ScreenLookSettings) {
        engine.setScreenLookSettings(settings)
    }

    fun resetScreenLookSettings() {
        engine.resetScreenLookSettings()
    }

    fun setScreenLookSettingsForSource(sourceId: Long, settings: ScreenLookSettings) {
        val current = _currentSources.value.find { it.id == sourceId } ?: return
        if (current.sourceType != SourceType.SCREEN) return
        val updated = current.withScreenLookSettings(settings.sanitized())
        applyOptimisticSourcesUpdate(_currentSources.value.map { if (it.id == sourceId) updated else it })
        viewModelScope.launch {
            repository.saveSource(updated)
        }
    }

    fun resetScreenLookSettingsForSource(sourceId: Long) {
        val current = _currentSources.value.find { it.id == sourceId } ?: return
        if (current.sourceType != SourceType.SCREEN) return
        val currentLook = current.getScreenLookSettings(fallback = ScreenLookSettings.DEFAULT)
        setScreenLookSettingsForSource(
            sourceId = sourceId,
            settings = currentLook.copy(
                saturationPercent = ScreenLookSettings.DEFAULT_SATURATION_PERCENT,
                brightness = ScreenLookSettings.DEFAULT_BRIGHTNESS,
                sharpness = ScreenLookSettings.DEFAULT_SHARPNESS
            )
        )
    }

    fun moveSourceZOrder(sourceId: Long, moveUp: Boolean) {
        val sorted = _currentSources.value.sortedBy { it.zIndex }.toMutableList()
        val index = sorted.indexOfFirst { it.id == sourceId }
        if (index == -1) return
        val targetIndex = if (moveUp) index + 1 else index - 1
        if (targetIndex in sorted.indices) {
            val current = sorted[index]
            val other = sorted[targetIndex]
            val currentZ = current.zIndex
            val otherZ = other.zIndex
            val newCurrentZ = if (currentZ == otherZ) (if (moveUp) otherZ + 1 else otherZ - 1) else otherZ
            val updatedCurrent = current.copy(zIndex = newCurrentZ)
            val updatedOther = other.copy(zIndex = currentZ)
            val updatedList = _currentSources.value.map {
                when (it.id) {
                    updatedCurrent.id -> updatedCurrent
                    updatedOther.id -> updatedOther
                    else -> it
                }
            }.sortedBy { it.zIndex }
            applyOptimisticSourcesUpdate(updatedList)
            viewModelScope.launch {
                // Single Room transaction eliminates intermediate duplicate zIndex flicker
                repository.saveSources(listOf(updatedCurrent, updatedOther))
            }
        }
    }

    fun updateSourcePosition(sourceId: Long, posX: Float, posY: Float) {
        val current = _currentSources.value.find { it.id == sourceId } ?: return
        sizeAnchorMap.remove(sourceId)
        val updated = current.copy(posX = posX.coerceIn(-3.0f, 4.0f), posY = posY.coerceIn(-3.0f, 4.0f))
        applyOptimisticSourcesUpdate(_currentSources.value.map { if (it.id == sourceId) updated else it })
        viewModelScope.launch {
            repository.saveSource(updated)
        }
    }

    fun updateSourceSize(sourceId: Long, width: Float, height: Float) {
        val current = _currentSources.value.find { it.id == sourceId } ?: return
        sizeAnchorMap.remove(sourceId)
        val updated = current.copy(width = width.coerceIn(0.005f, 6.0f), height = height.coerceIn(0.005f, 6.0f))
        applyOptimisticSourcesUpdate(_currentSources.value.map { if (it.id == sourceId) updated else it })
        viewModelScope.launch {
            repository.saveSource(updated)
        }
    }

    fun toggleSourceVisibility(source: SourceEntity) {
        val updated = source.copy(isVisible = !source.isVisible)
        applyOptimisticSourcesUpdate(_currentSources.value.map { if (it.id == source.id) updated else it })
        viewModelScope.launch {
            repository.saveSource(updated)
        }
    }

    fun deleteSource(source: SourceEntity) {
        sizeAnchorMap.remove(source.id)
        if (_selectedSourceId.value == source.id) {
            _selectedSourceId.value = null
        }
        val remaining = _currentSources.value.filter { it.id != source.id }
        applyOptimisticSourcesUpdate(remaining)
        viewModelScope.launch {
            cleanupSourceMedia(source)
            repository.deleteSource(source)
        }
    }

    fun toggleBrb() {
        engine.setBrbActive(!engine.isBrbActive.value)
    }

    fun resetScreenSourceLayout() {
        val screenSource = _currentSources.value.find { it.sourceType == SourceType.SCREEN } ?: return
        sizeAnchorMap.remove(screenSource.id)
        val updated = screenSource.copy(
            posX = 0f,
            posY = 0f,
            width = 1.0f,
            height = 1.0f,
            rotation = 0f,
            sizePercent = 100
        )
        applyOptimisticSourcesUpdate(_currentSources.value.map { if (it.id == updated.id) updated else it })
        viewModelScope.launch {
            repository.saveSource(updated)
        }
    }

    fun updatePngTuberProfileNameInAllScenes(profileId: String, newName: String) {
        val trimmed = newName.trim().ifEmpty { return }
        viewModelScope.launch {
            val allSources = repository.getAllSourcesSync()
            val updatedRows = allSources.mapNotNull { src ->
                if (src.sourceType != SourceType.PNGTUBER) return@mapNotNull null
                val cfg = PngTuberLayerConfig.fromJson(src.configJson)
                if (cfg.profileId != profileId) return@mapNotNull null
                val nextCfg = cfg.copy(profileName = trimmed).toJsonString()
                src.copy(sourceName = trimmed, configJson = nextCfg)
            }
            if (updatedRows.isNotEmpty()) {
                repository.saveSources(updatedRows)
                val updatedMap = updatedRows.associateBy { it.id }
                val nextCurrent = _currentSources.value.map { updatedMap[it.id] ?: it }
                applyOptimisticSourcesUpdate(nextCurrent)
            }
        }
    }

    fun removeDeletedPngTuberProfileFromAllScenes(profileId: String) {
        viewModelScope.launch {
            val allSources = repository.getAllSourcesSync()
            val matching = allSources.filter { src ->
                src.sourceType == SourceType.PNGTUBER &&
                    PngTuberLayerConfig.fromJson(src.configJson).profileId == profileId
            }
            if (matching.isEmpty()) return@launch
            val matchingIds = matching.map { it.id }.toSet()
            if (_selectedSourceId.value in matchingIds) {
                _selectedSourceId.value = null
            }
            matching.forEach { src ->
                sizeAnchorMap.remove(src.id)
                repository.deleteSource(src)
            }
            val nextCurrent = _currentSources.value.filterNot { it.id in matchingIds }
            applyOptimisticSourcesUpdate(nextCurrent)
        }
    }
}
