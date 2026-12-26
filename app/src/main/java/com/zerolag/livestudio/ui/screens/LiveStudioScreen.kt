package com.zerolag.livestudio.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuCanvasGuideSky
import com.example.ui.theme.KuCanvasViewportBg
import com.example.ui.theme.KuMonoMetricStyle
import com.example.ui.theme.KuPurpleSecondary
import com.example.ui.theme.KuSuccessGreen
import com.example.ui.theme.KuTheme
import com.example.ui.theme.KuWarningOrange
import com.zerolag.livestudio.capture.BrowserLayerManager
import com.zerolag.livestudio.data.models.CameraShape
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.PngTuberLayerConfig
import com.zerolag.livestudio.data.models.PngTuberProfile
import com.zerolag.livestudio.data.models.ReconnectStatus
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.ScreenColorAdjustments
import com.zerolag.livestudio.data.models.ScreenLookSettings
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamProfileEntity
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.models.getScreenColorAdjustments
import com.zerolag.livestudio.data.models.withScreenColorAdjustments
import com.zerolag.livestudio.data.repository.PngTuberRepository
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.ui.components.BottomNavBar
import com.zerolag.livestudio.ui.components.KuGradientIconTile
import com.zerolag.livestudio.ui.components.KuStyledSlider
import com.zerolag.livestudio.ui.components.KuSwitch
import com.zerolag.livestudio.ui.components.LiveStudioSkeleton
import com.zerolag.livestudio.ui.components.PngTuberInspectorControls
import com.zerolag.livestudio.ui.components.PngTuberProfilePickerDialog
import com.zerolag.livestudio.ui.components.brush
import com.zerolag.livestudio.ui.components.freshCard
import com.zerolag.livestudio.ui.components.freshPrimaryButton
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuBottomBarInsets
import com.zerolag.livestudio.ui.components.kuColorfulBorder
import com.zerolag.livestudio.ui.components.kuPrimaryCtaBrush
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
import com.zerolag.livestudio.ui.components.softTint
import com.zerolag.livestudio.ui.components.trendyCard
import com.zerolag.livestudio.ui.components.trendyPillButton
import com.zerolag.livestudio.util.MediaStorageUtil
import com.zerolag.livestudio.util.formatUptimeSeconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.roundToInt

enum class HandleType {
    NONE,
    BODY,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    ROTATE
}

@Immutable
data class LayerDraft(
    val id: Long,
    val posX: Float,
    val posY: Float,
    val width: Float,
    val height: Float,
    val rotation: Float
)

private val STUDIO_CANVAS_BG_COLOR = KuCanvasViewportBg
private val STUDIO_GUIDE_LINE_COLOR = KuCanvasGuideSky
private val STUDIO_SNAP_DASH_EFFECT = PathEffect.dashPathEffect(floatArrayOf(10f, 10f), 0f)
private val STUDIO_FRAMING_PILL_BG = Color(0xCC0B0F1A)
private val STUDIO_WARNING_PILL_BG = Color(0xDD78350F)
private val ACCENT_GREEN_IMAGE = KuSuccessGreen
private val ACCENT_PURPLE_VIDEO = KuPurpleSecondary
private val ACCENT_CYAN_GIF = Color(0xFF06B6D4)
private val ACCENT_AMBER_TEXT = KuWarningOrange
private val ACCENT_SKY_BROWSER = KuCanvasGuideSky
private val CROP_SCALE_MODES = setOf("CROP", "FILL")
private val BROWSER_SIZE_PRESETS = listOf(1920 to 1080, 1280 to 720, 800 to 600)
private val BROWSER_RENDER_QUALITIES = listOf(100, 75, 50)
private val BROWSER_RENDER_MODES = listOf(
    BrowserLayerManager.RenderMode.GPU to "GPU",
    BrowserLayerManager.RenderMode.COMPATIBLE to "Compatible"
)
private val ADD_BROWSER_PRESETS = listOf(
    "1920x1080" to (1920 to 1080),
    "1280x720" to (1280 to 720),
    "800x600" to (800 to 600)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveStudioScreen(
    scenes: List<SceneEntity>,
    selectedSceneId: Long?,
    sources: List<SourceEntity>,
    selectedSourceId: Long?,
    isLoading: Boolean = false,
    streamState: StreamState,
    isBrbActive: Boolean,
    selectedProfile: StreamProfileEntity? = null,
    canvasDimensions: Pair<Int, Int> = 1280 to 720,
    activeCanvasMode: CanvasMode = CanvasMode.LANDSCAPE,
    onSelectCanvasMode: (CanvasMode) -> Unit = {},
    screenScaleMode: ScreenScaleMode = ScreenScaleMode.FIT,
    screenLookSettings: ScreenLookSettings = ScreenLookSettings.DEFAULT,
    onUpdateScreenLook: (ScreenLookSettings) -> Unit = {},
    onResetScreenLook: () -> Unit = {},
    captureWarning: String? = null,
    reconnectStatus: ReconnectStatus = ReconnectStatus(),
    durationSeconds: Long = 0L,
    isScreenCaptureInterrupted: Boolean = false,
    isMemoryWarningActive: Boolean = false,
    thermalWarning: String? = null,
    onResumeScreenCaptureClick: () -> Unit = {},
    onSelectScaleMode: (ScreenScaleMode) -> Unit = {},
    onSelectScene: (Long) -> Unit,
    onSelectSource: (Long?) -> Unit,
    onUpdateSourcePosition: (sourceId: Long, posX: Float, posY: Float) -> Unit = { _, _, _ -> },
    onUpdateSourceTransform: (sourceId: Long, posX: Float, posY: Float, width: Float, height: Float, rotation: Float) -> Unit = { _, _, _, _, _, _ -> },
    onUpdateSourceSizePercent: (sourceId: Long, sizePercent: Int) -> Unit = { _, _ -> },
    onUpdateSourceOpacity: (sourceId: Long, opacity: Float) -> Unit = { _, _ -> },
    onUpdateSourceLock: (sourceId: Long, isLocked: Boolean) -> Unit = { _, _ -> },
    onUpdateSourceConfig: (sourceId: Long, configJson: String) -> Unit = { _, _ -> },
    onMoveSourceZOrder: (sourceId: Long, moveUp: Boolean) -> Unit = { _, _ -> },
    onToggleSourceVisibility: (SourceEntity) -> Unit = {},
    onDeleteSource: (SourceEntity) -> Unit = {},
    onClearCanvas: () -> Unit = {},
    onAddSource: (SourceType, String, String) -> Unit = { _, _, _ -> },
    onResetScreenLayout: () -> Unit = {},
    onToggleBrb: () -> Unit,
    onRequestScreenCapture: ((onConsentGranted: () -> Unit) -> Unit)? = null,
    onNavigate: (String) -> Unit,
    bitrateKbps: Int = 0,
    fps: Int = 0,
    micVolume: Float = 1f,
    isMicMuted: Boolean = false,
    internalVolume: Float = 1f,
    isInternalMuted: Boolean = false,
    onSetMicVolume: (Float) -> Unit = {},
    onToggleMicMute: () -> Unit = {},
    onSetInternalVolume: (Float) -> Unit = {},
    onToggleInternalMute: () -> Unit = {}
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val engine = remember(context) { RtmpStreamEngine.getInstance(context) }
    val compositor = engine.compositor
    val studioPrefs = remember(context) { com.zerolag.livestudio.data.preferences.StudioPreferences(context) }
    val safeVideoMode by studioPrefs.safeVideoMode.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isSafeVideoModeSync()
    )
    val maxVideoLayers = remember(safeVideoMode) { if (safeVideoMode) 1 else 2 }
    val networkPolicyNotice by engine.networkPolicyNotice.collectAsStateWithLifecycle()
    val pngTuberRepository = remember(context) { PngTuberRepository.getInstance(context) }
    val pngTuberProfiles by pngTuberRepository.profiles.collectAsStateWithLifecycle()
    val liveMicLevel by engine.micLevel.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()

    val currentScene = remember(scenes, selectedSceneId) { scenes.find { it.id == selectedSceneId } }
    val selectedSource = remember(sources, selectedSourceId) { sources.find { it.id == selectedSourceId } }

    var showClearConfirmDialog by remember { mutableStateOf(false) }
    var showAddSourceSheet by remember { mutableStateOf(false) }
    var showAddBrowserDialog by remember { mutableStateOf(false) }
    var showPngTuberPickerDialog by remember { mutableStateOf(false) }
    var switchPngTuberProfileTarget by remember { mutableStateOf<SourceEntity?>(null) }

    var draftTransform by remember { mutableStateOf<LayerDraft?>(null) }
    var isAspectLocked by remember { mutableStateOf(true) }

    // Snapping guide line indicators
    var snapCenterX by remember { mutableStateOf(false) }
    var snapCenterY by remember { mutableStateOf(false) }
    var snapLeft by remember { mutableStateOf(false) }
    var snapRight by remember { mutableStateOf(false) }
    var snapTop by remember { mutableStateOf(false) }
    var snapBottom by remember { mutableStateOf(false) }

    // Camera permission launcher
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            val isFront = true
            engine.startCameraCapture(isFront)
        } else {
            Toast.makeText(context, "Camera permission required for Facecam", Toast.LENGTH_SHORT).show()
        }
    }

    var isCopyingVideo by remember { mutableStateOf(false) }
    var isCopyingGif by remember { mutableStateOf(false) }
    var repickingSource by remember { mutableStateOf<SourceEntity?>(null) }

    // Photo picker launcher
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val targetRepick = repickingSource
        repickingSource = null
        if (uri != null) {
            coroutineScope.launch(Dispatchers.IO) {
                try {
                    val savedPath = MediaStorageUtil.saveImageToAppStorage(context, uri)
                    compositor.preloadImage(savedPath)
                    if (targetRepick != null && targetRepick.sourceType == SourceType.IMAGE) {
                        val jsonConfig = try {
                            JSONObject(targetRepick.configJson)
                        } catch (_: Exception) {
                            JSONObject()
                        }.apply {
                            put("imageUri", savedPath)
                            if (!has("scaleMode")) put("scaleMode", "FIT")
                        }.toString()
                        withContext(Dispatchers.Main) {
                            onUpdateSourceConfig(targetRepick.id, jsonConfig)
                        }
                    } else {
                        val jsonConfig = JSONObject().apply {
                            put("imageUri", savedPath)
                            put("scaleMode", "FIT")
                        }.toString()
                        withContext(Dispatchers.Main) {
                            onAddSource(SourceType.IMAGE, "Image Overlay", jsonConfig)
                        }
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Failed to load image: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    // Video picker launcher (Crash hardened)
    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val targetRepick = repickingSource
        repickingSource = null
        if (uri != null) {
            val fileSize = MediaStorageUtil.getFileSize(context, uri)
            if (fileSize > 250L * 1024 * 1024) {
                Toast.makeText(context, "Large video (>250MB) may affect performance.", Toast.LENGTH_LONG).show()
            }

            isCopyingVideo = true
            coroutineScope.launch(Dispatchers.IO) {
                try {
                    val savedPath = MediaStorageUtil.saveVideoToAppStorage(context, uri)
                    if (targetRepick != null && targetRepick.sourceType == SourceType.VIDEO) {
                        val jsonConfig = try {
                            JSONObject(targetRepick.configJson)
                        } catch (_: Exception) {
                            JSONObject()
                        }.apply {
                            put("videoUri", savedPath)
                            if (!has("loop")) put("loop", true)
                            if (!has("muted")) put("muted", false)
                            if (!has("volume")) put("volume", 1.0)
                            if (!has("isPlaying")) put("isPlaying", true)
                            if (!has("startPositionMs")) put("startPositionMs", 0)
                            if (!has("scaleMode")) put("scaleMode", "FIT")
                        }.toString()
                        withContext(Dispatchers.Main) {
                            onUpdateSourceConfig(targetRepick.id, jsonConfig)
                        }
                    } else {
                        val jsonConfig = JSONObject().apply {
                            put("videoUri", savedPath)
                            put("loop", true)
                            put("muted", false)
                            put("volume", 1.0)
                            put("isPlaying", true)
                            put("startPositionMs", 0)
                            put("scaleMode", "FIT")
                        }.toString()
                        withContext(Dispatchers.Main) {
                            onAddSource(SourceType.VIDEO, "Video Layer", jsonConfig)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("LiveStudioScreen", "Failed to load video: ${e.message}", e)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Failed to add video", Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        isCopyingVideo = false
                    }
                }
            }
        }
    }

    // GIF picker launcher
    val gifPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        val targetRepick = repickingSource
        repickingSource = null
        if (uri != null) {
            val fileSize = MediaStorageUtil.getFileSize(context, uri)
            if (fileSize > 50L * 1024 * 1024) {
                Toast.makeText(context, "Large GIF (>50MB) may cause lag.", Toast.LENGTH_LONG).show()
            }

            isCopyingGif = true
            coroutineScope.launch(Dispatchers.IO) {
                try {
                    val savedPath = MediaStorageUtil.saveGifToAppStorage(context, uri)
                    if (targetRepick != null && targetRepick.sourceType == SourceType.GIF) {
                        val jsonConfig = try {
                            JSONObject(targetRepick.configJson)
                        } catch (_: Exception) {
                            JSONObject()
                        }.apply {
                            put("gifUri", savedPath)
                            if (!has("scaleMode")) put("scaleMode", "FIT")
                            if (!has("playing")) put("playing", true)
                        }.toString()
                        withContext(Dispatchers.Main) {
                            onUpdateSourceConfig(targetRepick.id, jsonConfig)
                        }
                    } else {
                        val jsonConfig = JSONObject().apply {
                            put("gifUri", savedPath)
                            put("scaleMode", "FIT")
                            put("playing", true)
                        }.toString()
                        withContext(Dispatchers.Main) {
                            onAddSource(SourceType.GIF, "Animated GIF", jsonConfig)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("LiveStudioScreen", "Failed to load GIF: ${e.message}", e)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Failed to add GIF", Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        isCopyingGif = false
                    }
                }
            }
        }
    }

    val isCanvasSizeLocked = remember(streamState) {
        streamState == StreamState.LIVE ||
            streamState == StreamState.CONNECTING ||
            streamState == StreamState.PREPARING ||
            streamState == StreamState.RECONNECTING ||
            streamState == StreamState.PAUSED
    }
    val isModeSwitchLocked = remember(isCanvasSizeLocked, streamState) {
        isCanvasSizeLocked || streamState == StreamState.STALLED
    }

    // Update canvas size from profile when studio opens, profile changes, mode changes, or scale mode changes (when not live)
    LaunchedEffect(selectedProfile?.resolution, selectedProfile?.streamOrientation, screenScaleMode, activeCanvasMode) {
        if (!isModeSwitchLocked) {
            engine.updateCanvasSizeFromProfile(selectedProfile)
        }
    }

    var isStudioVisible by remember { mutableStateOf(true) }
    val currentSelectedProfile by rememberUpdatedState(selectedProfile)
    val currentSources by rememberUpdatedState(sources)
    val currentSelectedSceneId by rememberUpdatedState(selectedSceneId)
    val goLiveRequested by engine.goLiveRequested.collectAsStateWithLifecycle()
    val isStreamPaused by engine.isPaused.collectAsStateWithLifecycle()

    // Studio visibility / Video & GIF player lifecycle (uses real engine state so Go Live never pauses media mid-start)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            val isActiveSession = engine.isActiveOrStartingSession()
            if (event == Lifecycle.Event.ON_RESUME) {
                isStudioVisible = true
                if (!isActiveSession) {
                    engine.updateCanvasSizeFromProfile(currentSelectedProfile)
                }
                if (!engine.isPaused.value) {
                    val latestSources = currentSources
                    val latestSceneId = currentSelectedSceneId
                    if (latestSources.any { it.sourceType == SourceType.BROWSER } &&
                        engine.browserLayerManager.getActiveHolderCountForTest() == 0 &&
                        latestSceneId != null
                    ) {
                        engine.activateScene(
                            sceneId = latestSceneId,
                            preloadedSources = latestSources,
                            restartMediaFromStart = false
                        )
                    }
                    engine.videoPlayerManager.resumeAll()
                    engine.gifPlayerManager.resumeAll()
                    engine.browserLayerManager.resumeAll()
                }
            } else if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                isStudioVisible = false
                if (!isActiveSession) {
                    engine.videoPlayerManager.pauseAll()
                    engine.gifPlayerManager.pauseAll()
                    engine.browserLayerManager.pauseAll()
                    engine.stopCameraCapture()
                    engine.stopMicPreviewMonitor()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            isStudioVisible = false
            if (!engine.isActiveOrStartingSession()) {
                engine.videoPlayerManager.pauseAll()
                engine.gifPlayerManager.pauseAll()
                engine.browserLayerManager.pauseAll()
                engine.stopCameraCapture()
                engine.stopMicPreviewMonitor()
            }
        }
    }

    // Camera Lifecycle: Run camera while a visible CAMERA source exists in active scene and studio is visible or session is active/starting
    val visibleCameraSource = remember(sources) {
        sources.find { it.sourceType == SourceType.CAMERA && it.isVisible }
    }
    val hasVisibleCamera = visibleCameraSource != null
    val cameraConfigIsFront = remember(visibleCameraSource?.configJson) {
        try {
            JSONObject(visibleCameraSource?.configJson ?: "{}").optBoolean("isFront", true)
        } catch (_: Exception) {
            true
        }
    }
    LaunchedEffect(hasVisibleCamera, cameraConfigIsFront, isStudioVisible, streamState, goLiveRequested, isStreamPaused) {
        val shouldRunCamera = hasVisibleCamera && (isStudioVisible || engine.isActiveOrStartingSession())
        if (shouldRunCamera) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                engine.startCameraCapture(cameraConfigIsFront)
            }
        } else {
            engine.stopCameraCapture()
        }
    }

    // Preload image & PNGTuber sources into compositor cache
    LaunchedEffect(sources, pngTuberProfiles) {
        sources.filter { it.sourceType == SourceType.IMAGE }.forEach { imgSource ->
            try {
                val path = JSONObject(imgSource.configJson).optString("imageUri", "")
                if (path.isNotEmpty()) {
                    compositor.preloadImage(path)
                }
            } catch (_: Exception) {}
        }
        sources.filter { it.sourceType == SourceType.PNGTUBER }.forEach { pngSource ->
            val cfg = PngTuberLayerConfig.fromJson(pngSource.configJson)
            val profile = pngTuberRepository.getProfileByIdFast(cfg.profileId)
            compositor.preloadPngTuberProfile(profile)
        }

        // Reset draftTransform once Room updates arrive to avoid UI flicker
        draftTransform?.let { draft ->
            val updated = sources.find { it.id == draft.id }
            if (updated != null &&
                Math.abs(updated.posX - draft.posX) < 0.001f &&
                Math.abs(updated.posY - draft.posY) < 0.001f &&
                Math.abs(updated.width - draft.width) < 0.001f &&
                Math.abs(updated.height - draft.height) < 0.001f
            ) {
                draftTransform = null
            }
        }
    }

    // PNGTuber Studio preview animation tick & idle mic preview monitor
    val hasVisiblePngTuber = remember(sources) {
        sources.any { it.sourceType == SourceType.PNGTUBER && it.isVisible }
    }
    LaunchedEffect(hasVisiblePngTuber, isStudioVisible, streamState, goLiveRequested, isStreamPaused) {
        if (hasVisiblePngTuber && isStudioVisible) {
            if (!engine.isActiveOrStartingSession()) {
                engine.startMicPreviewMonitor()
            }
            while (isActive) {
                compositor.notifyPreviewFrameTick()
                delay(33L)
            }
        } else if (!engine.isActiveOrStartingSession()) {
            engine.stopMicPreviewMonitor()
        }
    }

    // Dialogs
    if (showPngTuberPickerDialog) {
        PngTuberProfilePickerDialog(
            profiles = pngTuberProfiles,
            title = "Choose PNGTuber Profile",
            onSelectProfile = { profile ->
                showPngTuberPickerDialog = false
                compositor.preloadPngTuberProfile(profile)
                val configJson = PngTuberLayerConfig(
                    profileId = profile.id,
                    profileName = profile.name
                ).toJsonString()
                onAddSource(SourceType.PNGTUBER, profile.name, configJson)
            },
            onCreateNewClick = { onNavigate("pngtuber") },
            onDismiss = { showPngTuberPickerDialog = false }
        )
    }

    switchPngTuberProfileTarget?.let { targetLayer ->
        val existingCfg = PngTuberLayerConfig.fromJson(targetLayer.configJson)
        PngTuberProfilePickerDialog(
            profiles = pngTuberProfiles,
            selectedProfileId = existingCfg.profileId,
            title = "Switch PNGTuber Profile",
            onSelectProfile = { profile ->
                switchPngTuberProfileTarget = null
                compositor.preloadPngTuberProfile(profile)
                val nextCfg = existingCfg.copy(
                    profileId = profile.id,
                    profileName = profile.name
                ).toJsonString()
                onUpdateSourceConfig(targetLayer.id, nextCfg)
            },
            onCreateNewClick = { onNavigate("pngtuber") },
            onDismiss = { switchPngTuberProfileTarget = null }
        )
    }
    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            containerColor = colors.surface,
            modifier = Modifier.safeDrawingPadding(),
            title = { Text("Clear Canvas?", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
            text = { Text("Remove all layers and sources from '${currentScene?.name ?: "this scene"}'?", color = colors.textMuted) },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirmDialog = false
                        onClearCanvas()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.warningOrange, contentColor = Color.White)
                ) {
                    Text("Clear All", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) {
                    Text("Cancel", color = colors.textMuted)
                }
            }
        )
    }

    if (isCopyingVideo) {
        AlertDialog(
            onDismissRequest = {},
            containerColor = colors.surface,
            modifier = Modifier.safeDrawingPadding(),
            title = { Text("Importing Video Layer", fontWeight = FontWeight.Bold, color = colors.textPrimary) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = colors.primary)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Copying video to studio media storage...", fontSize = 12.sp, color = colors.textMuted)
                }
            },
            confirmButton = {}
        )
    }

    if (showAddBrowserDialog) {
        AddBrowserLayerDialog(
            onDismiss = { showAddBrowserDialog = false },
            onConfirmAdd = { url, width, height ->
                showAddBrowserDialog = false
                val configJson = BrowserLayerManager.buildConfigJson(
                    url = url,
                    width = width,
                    height = height,
                    renderQuality = BrowserLayerManager.DEFAULT_RENDER_QUALITY,
                    autoRefresh = BrowserLayerManager.DEFAULT_AUTO_REFRESH,
                    scaleMode = BrowserLayerManager.DEFAULT_SCALE_MODE,
                    muted = false
                )
                onAddSource(SourceType.BROWSER, "Browser Overlay", configJson)
            }
        )
    }

    // Add Source BottomSheet
    if (showAddSourceSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAddSourceSheet = false },
            containerColor = colors.surface,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            modifier = Modifier.windowInsetsPadding(kuTopBarInsets()),
            contentWindowInsets = { kuBottomBarInsets() }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "ADD LAYER TO CANVAS",
                        color = colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = { showAddSourceSheet = false }) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = colors.textMuted)
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                val hasCamera = remember(sources) { sources.any { it.sourceType == SourceType.CAMERA } }
                val hasScreen = remember(sources) { sources.any { it.sourceType == SourceType.SCREEN } }

                // 1. Facecam
                SourceOptionItem(
                    title = "Facecam (Camera)",
                    description = "Front or rear camera feed (1 per scene)",
                    icon = Icons.Default.CameraAlt,
                    accentColor = colors.primary,
                    isAdded = hasCamera,
                    onClick = {
                        showAddSourceSheet = false
                        if (hasCamera) {
                            Toast.makeText(context, "Only one Facecam allowed per scene", Toast.LENGTH_SHORT).show()
                        } else {
                            onAddSource(
                                SourceType.CAMERA,
                                "Facecam",
                                "{\"shape\":\"RECTANGULAR\",\"isFront\":true,\"mirrored\":true}"
                            )
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                engine.startCameraCapture(isFront = true)
                            } else {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                        }
                    }
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 2. Screen Capture
                SourceOptionItem(
                    title = "Screen Capture",
                    description = "Capture gameplay or app display (1 per scene)",
                    icon = Icons.Default.ScreenShare,
                    accentColor = colors.secondary,
                    isAdded = hasScreen,
                    onClick = {
                        showAddSourceSheet = false
                        if (hasScreen) {
                            Toast.makeText(context, "Only one Screen Capture source allowed per scene", Toast.LENGTH_SHORT).show()
                        } else {
                            onAddSource(
                                SourceType.SCREEN,
                                "Screen Share Feed",
                                "{\"scaleMode\":\"${screenScaleMode.id}\"}"
                            )
                            onRequestScreenCapture?.invoke {
                                // Screen capture consent granted
                            }
                        }
                    }
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 3. Image (PNG/JPG)
                SourceOptionItem(
                    title = "Image (PNG / JPG)",
                    description = "Logos, watermarks, or transparent overlays",
                    icon = Icons.Default.Image,
                    accentColor = ACCENT_GREEN_IMAGE,
                    isAdded = false,
                    onClick = {
                        showAddSourceSheet = false
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 4. Video (MP4/MKV) - Max 1 in Safe Video Mode, else 2 per scene
                val videoCount = remember(sources) { sources.count { it.sourceType == SourceType.VIDEO } }
                val hasMaxVideos = videoCount >= maxVideoLayers
                SourceOptionItem(
                    title = if (hasMaxVideos) "Video Clip ($videoCount/$maxVideoLayers Limit)" else "Video Clip",
                    description = if (hasMaxVideos) {
                        if (safeVideoMode) {
                            "Safe Video Mode: max 1 video layer per scene"
                        } else {
                            "Limit reached: max 2 video layers per scene"
                        }
                    } else {
                        "Video clips or background loops ($videoCount/$maxVideoLayers active)"
                    },
                    icon = Icons.Default.Movie,
                    accentColor = ACCENT_PURPLE_VIDEO,
                    isAdded = hasMaxVideos,
                    onClick = {
                        showAddSourceSheet = false
                        if (hasMaxVideos) {
                            val msg = if (safeVideoMode) {
                                "Safe Video Mode: Maximum 1 video layer per scene"
                            } else {
                                "Maximum 2 video layers per scene"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        } else {
                            videoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                            )
                        }
                    }
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 5. Animated GIF
                SourceOptionItem(
                    title = "Animated GIF",
                    description = "Animated stickers, alerts, and emotes",
                    icon = Icons.Default.Animation,
                    accentColor = ACCENT_CYAN_GIF,
                    isAdded = false,
                    onClick = {
                        showAddSourceSheet = false
                        gifPickerLauncher.launch("image/gif")
                    }
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 6. Text Overlay
                SourceOptionItem(
                    title = "Text Overlay",
                    description = "Custom titles, social tags, and badges",
                    icon = Icons.Default.TextFields,
                    accentColor = ACCENT_AMBER_TEXT,
                    isAdded = false,
                    onClick = {
                        showAddSourceSheet = false
                        onNavigate("text_overlay_editor")
                    }
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 7. Browser Overlay (StreamElements / Streamlabs)
                val browserCount = remember(sources) { sources.count { it.sourceType == SourceType.BROWSER } }
                val hasMaxBrowsers = browserCount >= BrowserLayerManager.MAX_BROWSER_LAYERS
                SourceOptionItem(
                    title = if (hasMaxBrowsers) "Browser ($browserCount/3 Limit)" else "Browser",
                    description = if (hasMaxBrowsers) {
                        "Limit reached: max 3 browser layers per scene"
                    } else {
                        "Web alert or widget URL ($browserCount/3 active)"
                    },
                    icon = Icons.Default.Language,
                    accentColor = ACCENT_SKY_BROWSER,
                    isAdded = hasMaxBrowsers,
                    onClick = {
                        showAddSourceSheet = false
                        if (hasMaxBrowsers) {
                            Toast.makeText(
                                context,
                                "Maximum ${BrowserLayerManager.MAX_BROWSER_LAYERS} Browser layers per scene",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            showAddBrowserDialog = true
                        }
                    }
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 8. PNGTuber (Voice-reactive Avatar)
                SourceOptionItem(
                    title = "PNGTuber",
                    description = "Voice-reactive avatar that talks & blinks with your mic",
                    icon = Icons.Default.Face,
                    accentColor = colors.secondary,
                    isAdded = false,
                    modifier = Modifier.testTag("add_layer_option_pngtuber"),
                    onClick = {
                        showAddSourceSheet = false
                        showPngTuberPickerDialog = true
                    }
                )

                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    Scaffold(
        topBar = {
            Column(modifier = Modifier.background(colors.background)) {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = currentScene?.name ?: "Main Live Scene",
                                color = colors.textPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        when (streamState) {
                                            StreamState.LIVE -> colors.liveRed
                                            StreamState.RECONNECTING, StreamState.STALLED, StreamState.PAUSED -> colors.warningOrange.copy(alpha = 0.2f)
                                            else -> colors.surfaceElevated
                                        }
                                    )
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = when (streamState) {
                                        StreamState.LIVE -> "LIVE ${formatUptimeSeconds(durationSeconds)} • $bitrateKbps kbps • $fps fps"
                                        StreamState.RECONNECTING -> "RECONNECT ${formatUptimeSeconds(durationSeconds)}"
                                        StreamState.STALLED -> "STALLED ${formatUptimeSeconds(durationSeconds)}"
                                        StreamState.PAUSED -> "PAUSED ${formatUptimeSeconds(durationSeconds)}"
                                        else -> "STUDIO"
                                    },
                                    color = when (streamState) {
                                        StreamState.LIVE -> Color.White
                                        StreamState.RECONNECTING, StreamState.STALLED, StreamState.PAUSED -> colors.warningOrange
                                        else -> colors.textPrimary
                                    },
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    modifier = Modifier.testTag("studio_live_uptime_text")
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showClearConfirmDialog = true },
                            modifier = Modifier.testTag("clear_canvas_button")
                        ) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "Clear Canvas", tint = colors.warningOrange)
                        }
                        IconButton(onClick = onToggleBrb) {
                            Icon(
                                imageVector = if (isBrbActive) Icons.Default.PlayArrow else Icons.Default.Pause,
                                contentDescription = "BRB Pause",
                                tint = if (isBrbActive) colors.warningOrange else colors.textPrimary
                            )
                        }
                        IconButton(onClick = { onNavigate("scenes") }) {
                            Icon(Icons.Default.Layers, contentDescription = "Manage Scenes", tint = colors.textPrimary)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                    windowInsets = kuTopBarInsets()
                )
                StudioModeToggleHeader(
                    activeCanvasMode = activeCanvasMode,
                    isLocked = isModeSwitchLocked,
                    onSelectMode = { targetMode ->
                        if (isModeSwitchLocked) {
                            Toast.makeText(context, "Stop the stream to change mode", Toast.LENGTH_SHORT).show()
                        } else if (targetMode != activeCanvasMode) {
                            draftTransform?.let { d ->
                                onUpdateSourceTransform(d.id, d.posX, d.posY, d.width, d.height, d.rotation)
                                draftTransform = null
                            }
                            onSelectCanvasMode(targetMode)
                        }
                    }
                )
            }
        },
        bottomBar = {
            BottomNavBar(currentRoute = "studio", onNavigate = onNavigate)
        },
        containerColor = colors.background,
        contentWindowInsets = kuSafeScreenInsets(),
        modifier = Modifier.testTag("live_studio_screen")
    ) { paddingValues ->
        if (isLoading) {
            LiveStudioSkeleton(paddingValues = paddingValues)
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) {
            if (streamState == StreamState.RECONNECTING || reconnectStatus.isReconnecting) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.warningOrange.copy(alpha = 0.16f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("studio_reconnect_banner"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.WifiOff,
                        contentDescription = "Reconnecting",
                        tint = colors.warningOrange,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Reconnecting… attempt ${reconnectStatus.attempt.coerceAtLeast(1)} (next in ${reconnectStatus.nextRetrySeconds.coerceAtLeast(0)}s)",
                        color = colors.warningOrange,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else if (streamState == StreamState.STALLED) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.warningOrange.copy(alpha = 0.16f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("studio_stalled_banner"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Stalled",
                        tint = colors.warningOrange,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Stream stalled — no data sent for 6s",
                        color = colors.warningOrange,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else if (!reconnectStatus.justReconnectedMessage.isNullOrEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.success.copy(alpha = 0.16f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("studio_reconnected_banner"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Connected",
                        tint = colors.success,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = reconnectStatus.justReconnectedMessage,
                        color = colors.success,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            if (isScreenCaptureInterrupted) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.warningOrange.copy(alpha = 0.16f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("studio_screen_interrupted_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Screen capture paused (BRB). Mic & overlays active.",
                        color = colors.warningOrange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onResumeScreenCaptureClick) {
                        Text("Resume", color = colors.warningOrange, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (isMemoryWarningActive) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.warningOrange.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                        .testTag("studio_memory_warning_banner"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Memory, contentDescription = "High memory", tint = colors.warningOrange, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "High memory (video capped at 720p)",
                        color = colors.warningOrange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            thermalWarning?.let { warning ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.warningOrange.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                        .testTag("studio_thermal_warning_banner"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Thermostat, contentDescription = "Thermal", tint = colors.warningOrange, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = warning,
                        color = colors.warningOrange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            networkPolicyNotice?.let { notice ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.warningOrange.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                        .testTag("studio_network_policy_banner"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Speed, contentDescription = "Network policy", tint = colors.warningOrange, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = notice,
                        color = colors.warningOrange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            StudioDualMicOffBanner(
                streamState = streamState,
                onNavigateSettings = { onNavigate("settings") }
            )

            // AUTHORITATIVE STREAM CANVAS ASPECT RATIO
            val streamWidth = canvasDimensions.first.toFloat().coerceAtLeast(1f)
            val streamHeight = canvasDimensions.second.toFloat().coerceAtLeast(1f)
            val canvasAspect = streamWidth / streamHeight

            // EFFECTIVE SOURCES (Realtime draft applied to selected layer)
            val effectiveSources = remember(sources, draftTransform) {
                if (draftTransform == null) sources
                else sources.map { s ->
                    if (s.id == draftTransform?.id) {
                        s.copy(
                            posX = draftTransform!!.posX,
                            posY = draftTransform!!.posY,
                            width = draftTransform!!.width,
                            height = draftTransform!!.height,
                            rotation = draftTransform!!.rotation
                        )
                    } else s
                }
            }

            val activeScreenSource = remember(sources) { sources.find { it.sourceType == SourceType.SCREEN } }
            val effectiveScreenScaleMode = remember(activeScreenSource?.configJson, screenScaleMode, activeCanvasMode) {
                val validOptions = ScreenScaleMode.optionsForMode(activeCanvasMode)
                val defaultMode = ScreenScaleMode.defaultForMode(activeCanvasMode)
                val raw = try {
                    val json = JSONObject(activeScreenSource?.configJson ?: "{}")
                    if (json.has("scaleMode")) json.optString("scaleMode") else null
                } catch (_: Exception) {
                    null
                }
                val parsed = if (!raw.isNullOrEmpty()) {
                    ScreenScaleMode.fromString(raw, fallback = defaultMode)
                } else {
                    screenScaleMode
                }
                if (parsed in validOptions) parsed else defaultMode
            }

            val canvasPane: @Composable (Modifier) -> Unit = { paneModifier ->
                // CANVAS AREA
                Box(
                    modifier = paneModifier
                        .background(STUDIO_CANVAS_BG_COLOR),
                    contentAlignment = Alignment.Center
                ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (activeCanvasMode == CanvasMode.VERTICAL) {
                                Modifier.padding(vertical = 8.dp)
                            } else {
                                Modifier
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    val w = if (maxHeight.value > 0f && (maxWidth.value / maxHeight.value) > canvasAspect) {
                        (maxHeight.value * canvasAspect).dp
                    } else {
                        maxWidth
                    }
                    val h = if (canvasAspect > 0f) (w.value / canvasAspect).dp else maxHeight

                    // CANVAS EDITOR CONTAINER
                    Box(
                        modifier = Modifier
                            .size(w, h)
                            .clipToBounds()
                            .background(STUDIO_CANVAS_BG_COLOR)
                            .border(1.dp, colors.border)
                    .pointerInput(selectedSourceId, sources, isAspectLocked) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val canvasW = size.width.toFloat()
                            val canvasH = size.height.toFloat()
                            if (canvasW <= 0f || canvasH <= 0f) return@awaitEachGesture

                            var activeHandle = HandleType.NONE
                            var targetSource = sources.find { it.id == selectedSourceId }

                            // 1. Check if handles of currently selected source were hit
                            if (targetSource != null && targetSource.isVisible) {
                                val rotOffsetPx = 32.dp.toPx()
                                val hitRad = 28.dp.toPx()

                                val curX = draftTransform?.takeIf { it.id == targetSource?.id }?.posX ?: targetSource.posX
                                val curY = draftTransform?.takeIf { it.id == targetSource?.id }?.posY ?: targetSource.posY
                                val curW = draftTransform?.takeIf { it.id == targetSource?.id }?.width ?: targetSource.width
                                val curH = draftTransform?.takeIf { it.id == targetSource?.id }?.height ?: targetSource.height
                                val curRot = draftTransform?.takeIf { it.id == targetSource?.id }?.rotation ?: targetSource.rotation

                                val rotPos = getHandlePos(HandleType.ROTATE, curX, curY, curW, curH, curRot, canvasW, canvasH, rotOffsetPx)
                                val tlPos = getHandlePos(HandleType.TOP_LEFT, curX, curY, curW, curH, curRot, canvasW, canvasH, rotOffsetPx)
                                val trPos = getHandlePos(HandleType.TOP_RIGHT, curX, curY, curW, curH, curRot, canvasW, canvasH, rotOffsetPx)
                                val blPos = getHandlePos(HandleType.BOTTOM_LEFT, curX, curY, curW, curH, curRot, canvasW, canvasH, rotOffsetPx)
                                val brPos = getHandlePos(HandleType.BOTTOM_RIGHT, curX, curY, curW, curH, curRot, canvasW, canvasH, rotOffsetPx)

                                if (isHit(down.position, rotPos, hitRad)) activeHandle = HandleType.ROTATE
                                else if (isHit(down.position, tlPos, hitRad)) activeHandle = HandleType.TOP_LEFT
                                else if (isHit(down.position, trPos, hitRad)) activeHandle = HandleType.TOP_RIGHT
                                else if (isHit(down.position, blPos, hitRad)) activeHandle = HandleType.BOTTOM_LEFT
                                else if (isHit(down.position, brPos, hitRad)) activeHandle = HandleType.BOTTOM_RIGHT
                                else if (isInsideLayer(down.position, curX, curY, curW, curH, curRot, canvasW, canvasH)) {
                                    activeHandle = HandleType.BODY
                                }
                            }

                            // 2. If nothing hit on selected, hit-test all visible sources (descending zIndex)
                            if (activeHandle == HandleType.NONE) {
                                val sorted = sources.filter { it.isVisible }.sortedByDescending { it.zIndex }
                                val hit = sorted.firstOrNull { s ->
                                    isInsideLayer(down.position, s.posX, s.posY, s.width, s.height, s.rotation, canvasW, canvasH)
                                }
                                if (hit != null) {
                                    targetSource = hit
                                    onSelectSource(hit.id)
                                    activeHandle = HandleType.BODY
                                } else {
                                    onSelectSource(null)
                                    draftTransform = null
                                    activeHandle = HandleType.NONE
                                }
                            }

                            // 3. If locked, do not allow move/resize gestures
                            if (targetSource != null && targetSource.isLocked) {
                                activeHandle = HandleType.NONE
                            }

                            if (activeHandle != HandleType.NONE && targetSource != null) {
                                val initialW = targetSource.width
                                val initialH = targetSource.height
                                val initialAspect = (initialW * canvasW) / (initialH * canvasH)

                                var curDraft = draftTransform?.copy() ?: LayerDraft(
                                    id = targetSource.id,
                                    posX = targetSource.posX,
                                    posY = targetSource.posY,
                                    width = targetSource.width,
                                    height = targetSource.height,
                                    rotation = targetSource.rotation
                                )
                                draftTransform = curDraft

                                var pointerCount = 1

                                do {
                                    val event = awaitPointerEvent()
                                    val pointers = event.changes.filter { it.pressed }
                                    pointerCount = pointers.size

                                    if (pointerCount == 1) {
                                        val change = pointers.first()
                                        val dragDelta = change.positionChange()

                                        if (dragDelta != Offset.Zero) {
                                            change.consume()

                                            when (activeHandle) {
                                                HandleType.ROTATE -> {
                                                    val cx = (curDraft.posX + curDraft.width / 2f) * canvasW
                                                    val cy = (curDraft.posY + curDraft.height / 2f) * canvasH
                                                    val angleRad = Math.atan2((change.position.y - cy).toDouble(), (change.position.x - cx).toDouble())
                                                    var deg = Math.toDegrees(angleRad).toFloat() + 90f
                                                    deg = (deg % 360f + 360f) % 360f

                                                    // Snap rotation to 0, 90, 180, 270
                                                    if (Math.abs(deg - 0f) < 4f || Math.abs(deg - 360f) < 4f) deg = 0f
                                                    else if (Math.abs(deg - 90f) < 4f) deg = 90f
                                                    else if (Math.abs(deg - 180f) < 4f) deg = 180f
                                                    else if (Math.abs(deg - 270f) < 4f) deg = 270f

                                                    curDraft = curDraft.copy(rotation = deg)
                                                    draftTransform = curDraft
                                                }

                                                HandleType.BODY -> {
                                                    var newX = curDraft.posX + (dragDelta.x / canvasW)
                                                    var newY = curDraft.posY + (dragDelta.y / canvasH)

                                                    // Center X Snap
                                                    if (Math.abs(newX + curDraft.width / 2f - 0.5f) < 0.02f) {
                                                        newX = 0.5f - curDraft.width / 2f
                                                        snapCenterX = true
                                                    } else snapCenterX = false

                                                    // Center Y Snap
                                                    if (Math.abs(newY + curDraft.height / 2f - 0.5f) < 0.02f) {
                                                        newY = 0.5f - curDraft.height / 2f
                                                        snapCenterY = true
                                                    } else snapCenterY = false

                                                    // Edge snaps
                                                    if (Math.abs(newX) < 0.02f) { newX = 0f; snapLeft = true } else snapLeft = false
                                                    if (Math.abs(newX + curDraft.width - 1.0f) < 0.02f) { newX = 1.0f - curDraft.width; snapRight = true } else snapRight = false
                                                    if (Math.abs(newY) < 0.02f) { newY = 0f; snapTop = true } else snapTop = false
                                                    if (Math.abs(newY + curDraft.height - 1.0f) < 0.02f) { newY = 1.0f - curDraft.height; snapBottom = true } else snapBottom = false

                                                    curDraft = curDraft.copy(
                                                        posX = newX.coerceIn(-3.0f, 4.0f),
                                                        posY = newY.coerceIn(-3.0f, 4.0f)
                                                    )
                                                    draftTransform = curDraft
                                                }

                                                HandleType.BOTTOM_RIGHT, HandleType.BOTTOM_LEFT,
                                                HandleType.TOP_RIGHT, HandleType.TOP_LEFT -> {
                                                    val rad = Math.toRadians(-curDraft.rotation.toDouble())
                                                    val unrotDx = (dragDelta.x * Math.cos(rad) - dragDelta.y * Math.sin(rad)).toFloat() / canvasW
                                                    val unrotDy = (dragDelta.x * Math.sin(rad) + dragDelta.y * Math.cos(rad)).toFloat() / canvasH

                                                    val signX = if (activeHandle == HandleType.BOTTOM_RIGHT || activeHandle == HandleType.TOP_RIGHT) 1f else -1f
                                                    val signY = if (activeHandle == HandleType.BOTTOM_RIGHT || activeHandle == HandleType.BOTTOM_LEFT) 1f else -1f

                                                    var newW = (curDraft.width + unrotDx * signX).coerceIn(0.005f, 6.0f)
                                                    var newH = (curDraft.height + unrotDy * signY).coerceIn(0.005f, 6.0f)

                                                    if (isAspectLocked) {
                                                        newH = (newW * canvasW / (initialAspect * canvasH)).coerceIn(0.005f, 6.0f)
                                                    }

                                                    val posShiftX = if (signX < 0) (curDraft.width - newW) else 0f
                                                    val posShiftY = if (signY < 0) (curDraft.height - newH) else 0f

                                                    curDraft = curDraft.copy(
                                                        posX = (curDraft.posX + posShiftX).coerceIn(-3.0f, 4.0f),
                                                        posY = (curDraft.posY + posShiftY).coerceIn(-3.0f, 4.0f),
                                                        width = newW,
                                                        height = newH
                                                    )
                                                    draftTransform = curDraft
                                                }
                                                else -> {}
                                            }
                                        }
                                    } else if (pointerCount >= 2) {
                                        val p1 = pointers[0]
                                        val p2 = pointers[1]
                                        val prevP1 = p1.previousPosition
                                        val prevP2 = p2.previousPosition

                                        val diffCurr = p1.position - p2.position
                                        val currentDist = kotlin.math.hypot(diffCurr.x, diffCurr.y)
                                        val diffPrev = prevP1 - prevP2
                                        val prevDist = kotlin.math.hypot(diffPrev.x, diffPrev.y)

                                        if (prevDist > 0f && currentDist > 0f) {
                                            val scaleFactor = currentDist / prevDist
                                            val oldW = curDraft.width
                                            val oldH = curDraft.height
                                            val newW = (oldW * scaleFactor).coerceIn(0.005f, 6.0f)
                                            val newH = (oldH * scaleFactor).coerceIn(0.005f, 6.0f)

                                            val dW = newW - oldW
                                            val dH = newH - oldH

                                            val currentAngle = Math.atan2((p2.position.y - p1.position.y).toDouble(), (p2.position.x - p1.position.x).toDouble())
                                            val prevAngle = Math.atan2((prevP2.y - prevP1.y).toDouble(), (prevP2.x - prevP1.x).toDouble())
                                            val deltaAngleDeg = Math.toDegrees(currentAngle - prevAngle).toFloat()

                                            var newRot = (curDraft.rotation + deltaAngleDeg) % 360f
                                            if (newRot < 0f) newRot += 360f

                                            curDraft = curDraft.copy(
                                                posX = (curDraft.posX - dW / 2f).coerceIn(-3.0f, 4.0f),
                                                posY = (curDraft.posY - dH / 2f).coerceIn(-3.0f, 4.0f),
                                                width = newW,
                                                height = newH,
                                                rotation = newRot
                                            )
                                            draftTransform = curDraft
                                            p1.consume()
                                            p2.consume()
                                        }
                                    }
                                } while (pointers.isNotEmpty())

                                // Write to Room ONLY when gesture ends
                                draftTransform?.let { finalDraft ->
                                    onUpdateSourceTransform(
                                        finalDraft.id,
                                        finalDraft.posX,
                                        finalDraft.posY,
                                        finalDraft.width,
                                        finalDraft.height,
                                        finalDraft.rotation
                                    )
                                }

                                // Reset snapping
                                snapCenterX = false
                                snapCenterY = false
                                snapLeft = false
                                snapRight = false
                                snapTop = false
                                snapBottom = false
                                draftTransform = null
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                // STREAM RENDERING CANVAS (isolated so previewFrameVersion invalidates only the draw scope)
                StudioPreviewCanvas(
                    compositor = compositor,
                    effectiveSources = effectiveSources,
                    isBrbActive = isBrbActive,
                    streamWidth = streamWidth,
                    streamHeight = streamHeight
                )

                // EMPTY STATE HINT ON CANVAS
                if (sources.isEmpty()) {
                    if (activeCanvasMode == CanvasMode.VERTICAL) {
                        Card(
                            modifier = Modifier
                                .widthIn(max = w * 0.70f)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.dp, colors.border, RoundedCornerShape(12.dp))
                                .clickable { showAddSourceSheet = true }
                                .testTag("vertical_empty_canvas_placeholder"),
                            colors = CardDefaults.cardColors(containerColor = colors.surface.copy(alpha = 0.9f)),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AddPhotoAlternate,
                                    contentDescription = null,
                                    tint = colors.primary,
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Canvas is empty",
                                    color = colors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Tap + to add layer",
                                    color = colors.textMuted,
                                    fontSize = 11.sp,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        Card(
                            modifier = Modifier
                                .padding(24.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .border(1.dp, colors.border, RoundedCornerShape(16.dp))
                                .clickable { showAddSourceSheet = true },
                            colors = CardDefaults.cardColors(containerColor = colors.surface.copy(alpha = 0.9f))
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AddPhotoAlternate,
                                    contentDescription = null,
                                    tint = colors.primary,
                                    modifier = Modifier.size(36.dp)
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "CANVAS IS EMPTY",
                                    color = colors.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Tap + to add Facecam, Screen, Image or Video",
                                    color = colors.textMuted,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }

                // SNAPPING GUIDE LINES OVERLAY
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeW = 1.5.dp.toPx()

                    if (snapCenterX) {
                        drawLine(STUDIO_GUIDE_LINE_COLOR, Offset(size.width / 2f, 0f), Offset(size.width / 2f, size.height), strokeW, pathEffect = STUDIO_SNAP_DASH_EFFECT)
                    }
                    if (snapCenterY) {
                        drawLine(STUDIO_GUIDE_LINE_COLOR, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), strokeW, pathEffect = STUDIO_SNAP_DASH_EFFECT)
                    }
                    if (snapLeft) drawLine(STUDIO_GUIDE_LINE_COLOR, Offset(0f, 0f), Offset(0f, size.height), strokeW)
                    if (snapRight) drawLine(STUDIO_GUIDE_LINE_COLOR, Offset(size.width, 0f), Offset(size.width, size.height), strokeW)
                    if (snapTop) drawLine(STUDIO_GUIDE_LINE_COLOR, Offset(0f, 0f), Offset(size.width, 0f), strokeW)
                    if (snapBottom) drawLine(STUDIO_GUIDE_LINE_COLOR, Offset(0f, size.height), Offset(size.width, size.height), strokeW)
                }

                // SELECTION BORDER & HANDLES OVERLAY
                selectedSource?.let { source ->
                    val activeDraft = draftTransform?.takeIf { it.id == source.id }
                    val posX = activeDraft?.posX ?: source.posX
                    val posY = activeDraft?.posY ?: source.posY
                    val width = activeDraft?.width ?: source.width
                    val height = activeDraft?.height ?: source.height
                    val rotation = activeDraft?.rotation ?: source.rotation

                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val canvasW = size.width
                        val canvasH = size.height

                        val cx = (posX + width / 2f) * canvasW
                        val cy = (posY + height / 2f) * canvasH
                        val w = width * canvasW
                        val h = height * canvasH
                        val rotOffset = 32.dp.toPx()

                        rotate(degrees = rotation, pivot = Offset(cx, cy)) {
                            // Selection Border
                            val borderColor = if (source.isLocked) colors.warningOrange else colors.primary
                            drawRect(
                                color = borderColor,
                                topLeft = Offset(cx - w / 2f, cy - h / 2f),
                                size = Size(w, h),
                                style = Stroke(width = 2.dp.toPx())
                            )

                            // Rotate Stem Line & Handle
                            if (!source.isLocked) {
                                drawLine(
                                    color = colors.primary,
                                    start = Offset(cx, cy - h / 2f),
                                    end = Offset(cx, cy - h / 2f - rotOffset),
                                    strokeWidth = 2.dp.toPx()
                                )
                                drawCircle(
                                    color = colors.primary,
                                    radius = 8.dp.toPx(),
                                    center = Offset(cx, cy - h / 2f - rotOffset)
                                )
                                drawCircle(
                                    color = Color.White,
                                    radius = 3.dp.toPx(),
                                    center = Offset(cx, cy - h / 2f - rotOffset)
                                )

                                // 4 Corner Resize Handles (zero list allocation per draw)
                                val handleRadius = 6.dp.toPx()
                                val innerRadius = handleRadius - 2.dp.toPx()
                                val left = cx - w / 2f
                                val right = cx + w / 2f
                                val top = cy - h / 2f
                                val bottom = cy + h / 2f

                                val tl = Offset(left, top)
                                drawCircle(color = colors.primary, radius = handleRadius, center = tl)
                                drawCircle(color = Color.White, radius = innerRadius, center = tl)

                                val tr = Offset(right, top)
                                drawCircle(color = colors.primary, radius = handleRadius, center = tr)
                                drawCircle(color = Color.White, radius = innerRadius, center = tr)

                                val bl = Offset(left, bottom)
                                drawCircle(color = colors.primary, radius = handleRadius, center = bl)
                                drawCircle(color = Color.White, radius = innerRadius, center = bl)

                                val br = Offset(right, bottom)
                                drawCircle(color = colors.primary, radius = handleRadius, center = br)
                                drawCircle(color = Color.White, radius = innerRadius, center = br)
                            }
                        }
                    }
                }
            }

            // Final stream framing indicator pill (does not alter canvas fit box)
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(STUDIO_FRAMING_PILL_BG)
                    .border(
                        width = 1.dp,
                        color = if (effectiveScreenScaleMode == ScreenScaleMode.CROP) colors.warningOrange.copy(alpha = 0.6f) else colors.border,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("studio_framing_preview_badge"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${canvasDimensions.first}×${canvasDimensions.second} • ${effectiveScreenScaleMode.label}",
                    color = if (effectiveScreenScaleMode == ScreenScaleMode.CROP) colors.warningOrange else Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (!captureWarning.isNullOrEmpty()) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(STUDIO_WARNING_PILL_BG)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = colors.warningOrange, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = captureWarning, color = Color.White, fontSize = 10.sp)
                }
            }
        }
    }
            }

            val actionBar: @Composable () -> Unit = {
                // TOOLBAR (Canvas quick action strip + BRB Pause when live)
                val isPauseVisible = streamState == StreamState.LIVE ||
                    streamState == StreamState.STALLED ||
                    streamState == StreamState.PAUSED ||
                    streamState == StreamState.RECONNECTING
                val hasScreen = remember(sources) { sources.any { it.sourceType == SourceType.SCREEN } }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .border(1.dp, colors.border.copy(alpha = 0.5f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isColorful = KuTheme.isColorful
                        val isFreshBar = KuTheme.isFresh
                        val isTrendyBar = KuTheme.isTrendy
                        Button(
                            onClick = { showAddSourceSheet = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isTrendyBar || isFreshBar || isColorful) Color.Transparent else colors.primary,
                                contentColor = if (isTrendyBar) colors.trendyPillContent else Color.White
                            ),
                            shape = RoundedCornerShape(if (isTrendyBar) 999.dp else if (isFreshBar) 12.dp else 10.dp),
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .then(
                                    when {
                                        isTrendyBar -> Modifier.trendyPillButton(colors.trendyPillBg)
                                        isFreshBar -> Modifier.freshPrimaryButton(colors.freshPurple, cornerRadius = 12.dp)
                                        isColorful -> Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(kuPrimaryCtaBrush())
                                        else -> Modifier
                                    }
                                )
                                .testTag("add_source_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Add Layer", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }

                        if (hasScreen) {
                            OutlinedButton(
                                onClick = onResetScreenLayout,
                                shape = RoundedCornerShape(if (isTrendyBar) 999.dp else if (isFreshBar) 12.dp else 10.dp),
                                border = when {
                                    isTrendyBar -> androidx.compose.foundation.BorderStroke(1.dp, colors.trendyAccentBlue)
                                    isFreshBar -> androidx.compose.foundation.BorderStroke(1.dp, colors.freshBlue)
                                    isColorful -> androidx.compose.foundation.BorderStroke(
                                        1.dp,
                                        KuAccent.CYAN_BLUE.start.copy(alpha = 0.55f)
                                    )
                                    else -> ButtonDefaults.outlinedButtonBorder(enabled = true)
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier.heightIn(min = 44.dp)
                            ) {
                                Icon(
                                    Icons.Default.Fullscreen,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = when {
                                        isTrendyBar -> colors.trendyAccentBlue
                                        isFreshBar -> colors.freshBlue
                                        isColorful -> KuAccent.CYAN_BLUE.start
                                        else -> colors.primary
                                    }
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Fit", fontSize = 12.sp, color = colors.textPrimary)
                            }
                        }
                    }

                    if (isPauseVisible) {
                        OutlinedButton(
                            onClick = onToggleBrb,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .testTag("studio_pause_button")
                        ) {
                            Icon(
                                imageVector = if (isBrbActive) Icons.Default.PlayArrow else Icons.Default.Pause,
                                contentDescription = if (isBrbActive) "Resume" else "Pause",
                                tint = colors.warningOrange,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            val controlsPane: @Composable (Modifier) -> Unit = { paneModifier ->
                // DYNAMIC INSPECTOR OR AUDIO / SCENE / LAYER STRIP
                Box(
                    modifier = paneModifier.background(colors.background)
                ) {
                    if (selectedSource != null) {
                        // Only observe live browser telemetry while a BROWSER layer is actively selected
                        val isBrowserSelected = selectedSource.sourceType == SourceType.BROWSER
                        val browserStatus = if (isBrowserSelected) {
                            val states by compositor.browserLayerStatesFlow.collectAsStateWithLifecycle()
                            states[selectedSource.id]
                        } else null
                        val browserStats = if (isBrowserSelected) {
                            val stats by engine.browserLayerManager.layerStats.collectAsStateWithLifecycle()
                            stats[selectedSource.id]
                        } else null

                        // LAYER CONTROL PANEL FOR SELECTED LAYER
                        LayerControlPanel(
                            source = selectedSource,
                            canvasDimensions = canvasDimensions,
                            activeCanvasMode = activeCanvasMode,
                            defaultScreenScaleMode = screenScaleMode,
                            screenLookSettings = screenLookSettings,
                            onUpdateScreenLook = onUpdateScreenLook,
                            onResetScreenLook = onResetScreenLook,
                            isLive = isCanvasSizeLocked,
                            isAspectLocked = isAspectLocked,
                            browserStatus = browserStatus,
                            browserStats = browserStats,
                            streamTargetFps = selectedProfile?.fps ?: BrowserLayerManager.DEFAULT_STREAM_FPS,
                            pngTuberProfiles = pngTuberProfiles,
                            liveMicLevel = liveMicLevel,
                            onSwitchPngTuberProfile = { switchPngTuberProfileTarget = selectedSource },
                            onReloadBrowser = { engine.browserLayerManager.reloadLayer(selectedSource.id) },
                            onRequestOverlayPermission = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                        )
                                    }
                                }
                            },
                            onToggleAspectLock = { isAspectLocked = !isAspectLocked },
                            onToggleLock = { onUpdateSourceLock(selectedSource.id, !selectedSource.isLocked) },
                            onToggleVisibility = { onToggleSourceVisibility(selectedSource) },
                            onMoveZOrder = { moveUp -> onMoveSourceZOrder(selectedSource.id, moveUp) },
                            onDelete = { onDeleteSource(selectedSource) },
                            onDeselect = { onSelectSource(null) },
                            onUpdateSizePercent = { pct ->
                                draftTransform = null
                                onUpdateSourceSizePercent(selectedSource.id, pct)
                            },
                            onUpdateOpacity = { op -> onUpdateSourceOpacity(selectedSource.id, op) },
                            onUpdateRotation = { rot ->
                                onUpdateSourceTransform(
                                    selectedSource.id,
                                    selectedSource.posX,
                                    selectedSource.posY,
                                    selectedSource.width,
                                    selectedSource.height,
                                    rot
                                )
                            },
                            onUpdateConfig = { cfg -> onUpdateSourceConfig(selectedSource.id, cfg) },
                            onSelectScreenScaleMode = onSelectScaleMode,
                            onRepickMedia = { src ->
                                repickingSource = src
                                when (src.sourceType) {
                                    SourceType.IMAGE -> photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                    SourceType.VIDEO -> videoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                    )
                                    SourceType.GIF -> gifPickerLauncher.launch("image/gif")
                                    else -> { repickingSource = null }
                                }
                            }
                        )
                    } else {
                        // UNSELECTED: AUDIO MIXER + SCENES + LAYER CHIPS + SCREEN SCALING
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            // Live Telemetry & Mic / Game Audio Sliders
                            val isColorfulPanel = KuTheme.isColorful
                            val isFreshPanel = KuTheme.isFresh
                            val isTrendyPanel = KuTheme.isTrendy
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .kuAccentCard(KuAccent.EMERALD_TEAL, cornerRadius = if (isTrendyPanel) 22.dp else 14.dp)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "AUDIO MIXER",
                                        color = when {
                                            isTrendyPanel -> colors.trendyAccentGreen
                                            isFreshPanel -> colors.freshGreen
                                            isColorfulPanel -> KuAccent.EMERALD_TEAL.start
                                            else -> colors.textMuted
                                        },
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp
                                    )
                                    Text(
                                        text = "$bitrateKbps kbps • $fps fps",
                                        color = when {
                                            isTrendyPanel -> colors.trendyAccentBlue
                                            isFreshPanel -> colors.freshBlue
                                            isColorfulPanel -> KuAccent.CYAN_BLUE.start
                                            else -> colors.primary
                                        },
                                        style = KuMonoMetricStyle.copy(fontSize = 11.sp),
                                        modifier = Modifier.testTag("studio_telemetry_badge")
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(
                                        onClick = onToggleMicMute,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("studio_mic_mute_button")
                                    ) {
                                        Icon(
                                            imageVector = if (isMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                            contentDescription = if (isMicMuted) "Unmute Mic" else "Mute Mic",
                                            tint = when {
                                                isMicMuted -> colors.warningOrange
                                                isTrendyPanel -> colors.trendyAccentPink
                                                isFreshPanel -> colors.freshPink
                                                isColorfulPanel -> KuAccent.PINK_ROSE.start
                                                else -> colors.primary
                                            },
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Text(
                                        text = "Mic",
                                        color = colors.textPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.width(42.dp)
                                    )
                                    KuStyledSlider(
                                        value = if (isMicMuted) 0f else micVolume.coerceIn(0f, 3f),
                                        onValueChange = onSetMicVolume,
                                        valueRange = 0f..3f,
                                        accentColor = if (isTrendyPanel) colors.trendyAccentPink else colors.freshPink,
                                        defaultThumbColor = if (isColorfulPanel) KuAccent.PINK_ROSE.start else colors.primary,
                                        defaultActiveTrackColor = if (isColorfulPanel) KuAccent.PINK_ROSE.start else colors.primary,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("studio_mic_slider")
                                    )
                                    Text(
                                        text = if (isMicMuted) "0%" else "${(micVolume.coerceIn(0f, 3f) * 100).toInt()}%",
                                        color = colors.textMuted,
                                        style = KuMonoMetricStyle.copy(fontSize = 11.sp),
                                        modifier = Modifier.width(46.dp)
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(
                                        onClick = onToggleInternalMute,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("studio_game_audio_mute_button")
                                    ) {
                                        Icon(
                                            imageVector = if (isInternalMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                                            contentDescription = if (isInternalMuted) "Unmute Game Audio" else "Mute Game Audio",
                                            tint = when {
                                                isInternalMuted -> colors.warningOrange
                                                isTrendyPanel -> colors.trendyAccentBlue
                                                isFreshPanel -> colors.freshBlue
                                                isColorfulPanel -> KuAccent.CYAN_BLUE.start
                                                else -> colors.secondary
                                            },
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Text(
                                        text = "Game",
                                        color = colors.textPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.width(42.dp)
                                    )
                                    KuStyledSlider(
                                        value = if (isInternalMuted) 0f else internalVolume.coerceIn(0f, 1f),
                                        onValueChange = onSetInternalVolume,
                                        valueRange = 0f..1f,
                                        accentColor = if (isTrendyPanel) colors.trendyAccentBlue else colors.freshBlue,
                                        defaultThumbColor = if (isColorfulPanel) KuAccent.CYAN_BLUE.start else colors.secondary,
                                        defaultActiveTrackColor = if (isColorfulPanel) KuAccent.CYAN_BLUE.start else colors.secondary,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("studio_game_audio_slider")
                                    )
                                    Text(
                                        text = if (isInternalMuted) "0%" else "${(internalVolume.coerceIn(0f, 1f) * 100).toInt()}%",
                                        color = colors.textMuted,
                                        style = KuMonoMetricStyle.copy(fontSize = 11.sp),
                                        modifier = Modifier.width(38.dp)
                                    )
                                }
                            }

                            // Scenes Bar
                            Column {
                                Text(
                                    text = "STUDIO SCENES",
                                    color = if (isColorfulPanel) KuAccent.PURPLE_MAGENTA.start else colors.textMuted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                                Spacer(modifier = Modifier.height(6.dp))

                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(scenes, key = { it.id }) { scene ->
                                        val isSelected = scene.id == selectedSceneId
                                        Card(
                                            modifier = Modifier
                                                .kuAccentCard(KuAccent.PURPLE_MAGENTA, cornerRadius = 10.dp, selected = isSelected)
                                                .clickable { onSelectScene(scene.id) },
                                            colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    imageVector = if (isSelected) Icons.Default.Videocam else Icons.Default.Layers,
                                                    contentDescription = null,
                                                    tint = if (isSelected) colors.primary else colors.textMuted,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    text = scene.name,
                                                    color = colors.textPrimary,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Layer Chips
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "CANVAS LAYERS (${sources.size})",
                                        color = if (isColorfulPanel) KuAccent.CYAN_BLUE.start else colors.textMuted,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp
                                    )
                                    TextButton(onClick = { onNavigate("sources") }) {
                                        Text("Manage All", color = colors.primary, fontSize = 12.sp)
                                    }
                                }

                                if (sources.isEmpty()) {
                                    Text(
                                        text = "No active layers in this scene. Tap '+ Add Layer' above to start.",
                                        color = colors.textMuted,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(vertical = 8.dp)
                                    )
                                } else {
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(sources, key = { it.id }) { source ->
                                            val isMediaMissingChip = remember(source.id, source.sourceType, source.configJson) {
                                                MediaStorageUtil.isSourceMediaMissing(source)
                                            }
                                            val sourceAccent = remember(source.sourceType) {
                                                when (source.sourceType) {
                                                    SourceType.SCREEN -> KuAccent.CYAN_BLUE
                                                    SourceType.CAMERA -> KuAccent.PURPLE_MAGENTA
                                                    SourceType.IMAGE -> KuAccent.EMERALD_TEAL
                                                    SourceType.VIDEO -> KuAccent.PINK_ROSE
                                                    SourceType.GIF -> KuAccent.CYAN_BLUE
                                                    SourceType.TEXT -> KuAccent.AMBER_GOLD
                                                    SourceType.BROWSER -> KuAccent.CYAN_BLUE
                                                    SourceType.PNGTUBER -> KuAccent.AMBER_GOLD
                                                    else -> KuAccent.PURPLE_MAGENTA
                                                }
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .then(
                                                        if (isMediaMissingChip) {
                                                            Modifier
                                                                .clip(RoundedCornerShape(10.dp))
                                                                .background(colors.warningOrange.copy(alpha = 0.12f))
                                                                .border(
                                                                    width = 1.dp,
                                                                    color = colors.warningOrange,
                                                                    shape = RoundedCornerShape(10.dp)
                                                                )
                                                        } else {
                                                            Modifier.kuAccentCard(sourceAccent, cornerRadius = 10.dp, selected = source.isVisible && isColorfulPanel)
                                                        }
                                                    )
                                                    .clickable { onSelectSource(source.id) }
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    imageVector = if (isMediaMissingChip) {
                                                        Icons.Default.Warning
                                                    } else {
                                                        when (source.sourceType) {
                                                            SourceType.SCREEN -> Icons.Default.ScreenShare
                                                            SourceType.CAMERA -> Icons.Default.CameraAlt
                                                            SourceType.IMAGE -> Icons.Default.Image
                                                            SourceType.VIDEO -> Icons.Default.Movie
                                                            SourceType.GIF -> Icons.Default.Animation
                                                            SourceType.TEXT -> Icons.Default.TextFields
                                                            SourceType.BROWSER -> Icons.Default.Language
                                                            SourceType.PNGTUBER -> Icons.Default.Face
                                                            else -> Icons.Default.Layers
                                                        }
                                                    },
                                                    contentDescription = null,
                                                    tint = when {
                                                        isMediaMissingChip -> colors.warningOrange
                                                        isColorfulPanel && source.isVisible -> sourceAccent.start
                                                        source.isVisible -> colors.primary
                                                        else -> colors.textMuted
                                                    },
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    text = if (isMediaMissingChip) "${source.sourceName} (Missing)" else source.sourceName,
                                                    color = if (isMediaMissingChip) colors.warningOrange else colors.textPrimary,
                                                    fontSize = 12.sp
                                                )
                                            }
                                        }
                                    }
                                }
                                val sceneVideoCount = remember(sources) { sources.count { it.sourceType == SourceType.VIDEO } }
                                if (sceneVideoCount > 0) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = if (sceneVideoCount >= maxVideoLayers) {
                                            if (safeVideoMode) {
                                                "Safe Video Mode: $sceneVideoCount/1 video layer limit"
                                            } else {
                                                "Video layers: $sceneVideoCount/2 limit reached"
                                            }
                                        } else {
                                            "Video layers: $sceneVideoCount/$maxVideoLayers active"
                                        },
                                        color = if (sceneVideoCount >= maxVideoLayers) colors.warningOrange else colors.textMuted,
                                        fontSize = 11.sp,
                                        modifier = Modifier.testTag("video_layer_limit_note")
                                    )
                                }
                            }

                            // Screen Framing Quick Selector (always visible in Studio bottom panel)
                            Column(modifier = Modifier.testTag("studio_quick_scale_section")) {
                                Text(
                                    text = "GAMEPLAY SCREEN SCALING (${canvasDimensions.first}×${canvasDimensions.second})",
                                    color = colors.textMuted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                val scaleOptions = remember(activeCanvasMode) { ScreenScaleMode.optionsForMode(activeCanvasMode) }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(scaleOptions, key = { it.name }) { mode ->
                                        val isModeSelected = effectiveScreenScaleMode == mode
                                        FilterChip(
                                            selected = isModeSelected,
                                            onClick = { onSelectScaleMode(mode) },
                                            enabled = !(isCanvasSizeLocked && mode == ScreenScaleMode.MATCH_SOURCE),
                                            label = { Text(mode.label, fontSize = 11.sp) },
                                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = colors.accentSoft),
                                            modifier = Modifier.testTag("studio_quick_scale_${mode.id.lowercase()}")
                                        )
                                    }
                                }
                                if (isCanvasSizeLocked) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Canvas size is locked while live. Restart stream to change.",
                                        color = colors.textMuted,
                                        fontSize = 11.sp,
                                        modifier = Modifier.testTag("studio_live_canvas_locked_note")
                                    )
                                }
                                if (effectiveScreenScaleMode == ScreenScaleMode.CROP) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = if (activeCanvasMode == CanvasMode.VERTICAL) {
                                            "Fill Screen may crop left/right edges to fill 9:16."
                                        } else {
                                            "Fill Screen may crop edges to fill 16:9."
                                        },
                                        color = colors.warningOrange,
                                        fontSize = 11.sp,
                                        modifier = Modifier.testTag("studio_quick_crop_warning")
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Responsive Portrait vs Landscape Studio Layout
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val isLandscape = maxWidth > maxHeight
                if (isLandscape) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        canvasPane(
                            Modifier
                                .weight(1.25f)
                                .fillMaxHeight()
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .background(colors.background)
                        ) {
                            actionBar()
                            controlsPane(
                                Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                        }
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        canvasPane(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .heightIn(min = 160.dp)
                        )
                        actionBar()
                        controlsPane(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 180.dp, max = 270.dp)
                        )
                    }
                }
            }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LayerControlPanel(
    source: SourceEntity,
    canvasDimensions: Pair<Int, Int> = 1280 to 720,
    activeCanvasMode: CanvasMode = CanvasMode.LANDSCAPE,
    defaultScreenScaleMode: ScreenScaleMode = ScreenScaleMode.FIT,
    screenLookSettings: ScreenLookSettings = ScreenLookSettings.DEFAULT,
    onUpdateScreenLook: (ScreenLookSettings) -> Unit = {},
    onResetScreenLook: () -> Unit = {},
    isLive: Boolean = false,
    isAspectLocked: Boolean,
    browserStatus: StudioCanvasCompositor.BrowserLayerStatus? = null,
    browserStats: BrowserLayerManager.BrowserLayerStats? = null,
    streamTargetFps: Int = BrowserLayerManager.DEFAULT_STREAM_FPS,
    pngTuberProfiles: List<PngTuberProfile> = emptyList(),
    liveMicLevel: Float = 0f,
    onSwitchPngTuberProfile: () -> Unit = {},
    onReloadBrowser: () -> Unit = {},
    onRequestOverlayPermission: () -> Unit = {},
    onToggleAspectLock: () -> Unit,
    onToggleLock: () -> Unit,
    onToggleVisibility: () -> Unit,
    onMoveZOrder: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onDeselect: () -> Unit,
    onUpdateSizePercent: (Int) -> Unit = {},
    onUpdateOpacity: (Float) -> Unit,
    onUpdateRotation: (Float) -> Unit,
    onUpdateConfig: (String) -> Unit,
    onSelectScreenScaleMode: (ScreenScaleMode) -> Unit = {},
    onRepickMedia: (SourceEntity) -> Unit = {}
) {
    val colors = KuTheme.colors
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    Card(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = 24.dp)
                    isFresh -> Modifier.freshCard(cornerRadius = 20.dp)
                    else -> Modifier.kuColorfulBorder(KuAccent.PURPLE_MAGENTA, cornerRadius = 16.dp)
                }
            ),
        colors = CardDefaults.cardColors(containerColor = if (isTrendy || isFresh) Color.Transparent else colors.surface),
        shape = RoundedCornerShape(if (isTrendy) 24.dp else if (isFresh) 20.dp else 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = when (source.sourceType) {
                            SourceType.SCREEN -> Icons.Default.ScreenShare
                            SourceType.CAMERA -> Icons.Default.CameraAlt
                            SourceType.IMAGE -> Icons.Default.Image
                            SourceType.VIDEO -> Icons.Default.Movie
                            SourceType.GIF -> Icons.Default.Animation
                            SourceType.TEXT -> Icons.Default.TextFields
                            SourceType.BROWSER -> Icons.Default.Language
                            SourceType.PNGTUBER -> Icons.Default.Face
                            else -> Icons.Default.Layers
                        },
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = source.sourceName, color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "${(source.opacity * 100).toInt()}% • ${(source.rotation).toInt()}°",
                        color = colors.textMuted,
                        fontSize = 11.sp
                    )
                }

                IconButton(onClick = onDeselect, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Deselect", tint = colors.textMuted, modifier = Modifier.size(18.dp))
                }
            }

            // Quick Actions Strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onToggleLock) {
                    Icon(
                        imageVector = if (source.isLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                        contentDescription = "Lock",
                        tint = if (source.isLocked) colors.warningOrange else colors.textMuted
                    )
                }
                IconButton(onClick = onToggleVisibility) {
                    Icon(
                        imageVector = if (source.isVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                        contentDescription = "Visibility",
                        tint = if (source.isVisible) colors.primary else colors.textMuted
                    )
                }
                IconButton(onClick = onToggleAspectLock) {
                    Icon(
                        imageVector = Icons.Default.AspectRatio,
                        contentDescription = "Aspect Lock",
                        tint = if (isAspectLocked) colors.secondary else colors.textMuted
                    )
                }
                IconButton(onClick = { onMoveZOrder(true) }) {
                    Icon(Icons.Default.ArrowUpward, contentDescription = "Bring Forward", tint = colors.textPrimary)
                }
                IconButton(onClick = { onMoveZOrder(false) }) {
                    Icon(Icons.Default.ArrowDownward, contentDescription = "Send Backward", tint = colors.textPrimary)
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete Layer", tint = colors.warningOrange)
                }
            }

            // Contextual Type Controls: Camera Shape or Screen/Image Fit-Fill
            if (source.sourceType == SourceType.CAMERA) {
                val isCircle = remember(source.configJson) {
                    try {
                        JSONObject(source.configJson).optString("shape", "RECTANGULAR") == "CIRCULAR"
                    } catch (e: Exception) { false }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Camera Shape", color = colors.textMuted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = !isCircle,
                            onClick = {
                                val json = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                                json.put("shape", "RECTANGULAR")
                                onUpdateConfig(json.toString())
                            },
                            label = { Text("Rectangle", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = isCircle,
                            onClick = {
                                val json = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                                json.put("shape", "CIRCULAR")
                                onUpdateConfig(json.toString())
                            },
                            label = { Text("Circle", fontSize = 11.sp) }
                        )
                    }
                }
            } else if (source.sourceType == SourceType.SCREEN) {
                val currentMode = remember(source.configJson, defaultScreenScaleMode, activeCanvasMode) {
                    val validOptions = ScreenScaleMode.optionsForMode(activeCanvasMode)
                    val defaultMode = ScreenScaleMode.defaultForMode(activeCanvasMode)
                    val rawScale = try {
                        val json = JSONObject(source.configJson)
                        if (json.has("scaleMode")) json.optString("scaleMode") else null
                    } catch (_: Exception) {
                        null
                    }
                    val parsed = ScreenScaleMode.fromString(
                        rawScale ?: defaultScreenScaleMode.id,
                        fallback = defaultMode
                    )
                    if (parsed in validOptions) parsed else defaultMode
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(text = "Screen Scaling Mode", color = colors.textMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    val layerScaleOptions = remember(activeCanvasMode) { ScreenScaleMode.optionsForMode(activeCanvasMode) }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        layerScaleOptions.forEach { mode ->
                            key(mode.name) {
                                FilterChip(
                                    selected = currentMode == mode,
                                    onClick = {
                                        val json = try { JSONObject(source.configJson) } catch (_: Exception) { JSONObject() }
                                        json.put("scaleMode", mode.id)
                                        onUpdateConfig(json.toString())
                                        onSelectScreenScaleMode(mode)
                                    },
                                    enabled = !(isLive && mode == ScreenScaleMode.MATCH_SOURCE),
                                    label = { Text(mode.label, fontSize = 11.sp) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = colors.accentSoft),
                                    modifier = Modifier.testTag("layer_scale_mode_${mode.id.lowercase()}")
                                )
                            }
                        }
                    }
                    if (isLive) {
                        Text(
                            text = "Canvas size locked while live",
                            color = colors.textMuted,
                            fontSize = 11.sp
                        )
                    }

                    if (currentMode == ScreenScaleMode.CROP) {
                        val cropOffsetX = remember(source.configJson) {
                            try {
                                JSONObject(source.configJson).optDouble("cropOffsetX", 0.5).toFloat().coerceIn(0f, 1f)
                            } catch (_: Exception) {
                                0.5f
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.warningOrange.copy(alpha = 0.14f))
                                .border(1.dp, colors.warningOrange.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                .padding(8.dp)
                                .testTag("layer_crop_warning"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "Crop Warning",
                                tint = colors.warningOrange,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (activeCanvasMode == CanvasMode.VERTICAL) {
                                    "Left/right edges may be cropped to fill 9:16."
                                } else {
                                    "Edges may be cropped to fill 16:9."
                                },
                                color = colors.warningOrange,
                                fontSize = 11.sp
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Crop Pan",
                                color = colors.textMuted,
                                fontSize = 11.sp,
                                modifier = Modifier.width(60.dp)
                            )
                            Slider(
                                value = cropOffsetX,
                                onValueChange = { nextOffset ->
                                    val json = try { JSONObject(source.configJson) } catch (_: Exception) { JSONObject() }
                                    json.put("scaleMode", currentMode.id)
                                    json.put("cropOffsetX", nextOffset.coerceIn(0f, 1f).toDouble())
                                    onUpdateConfig(json.toString())
                                },
                                valueRange = 0f..1f,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("layer_crop_offset_slider")
                            )
                            TextButton(
                                onClick = {
                                    val json = try { JSONObject(source.configJson) } catch (_: Exception) { JSONObject() }
                                    json.put("scaleMode", currentMode.id)
                                    json.put("cropOffsetX", 0.5)
                                    onUpdateConfig(json.toString())
                                },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                modifier = Modifier.testTag("layer_crop_center_button")
                            ) {
                                Text("Center", fontSize = 11.sp, color = colors.primary)
                            }
                        }
                    } else {
                        Text(
                            text = when (currentMode) {
                                ScreenScaleMode.FIT -> "Shows 100% of captured gameplay inside ${canvasDimensions.first}×${canvasDimensions.second} (no crop)."
                                ScreenScaleMode.FIT_BLUR -> "Shows 100% of gameplay centered over a blurred background inside ${canvasDimensions.first}×${canvasDimensions.second}."
                                ScreenScaleMode.FIT_NO_BLUR -> "Fits gameplay without blur in ${canvasDimensions.first}×${canvasDimensions.second}; background layer or black shows around edges."
                                ScreenScaleMode.STRETCH -> "Stretches captured gameplay edge-to-edge to fill ${canvasDimensions.first}×${canvasDimensions.second}."
                                ScreenScaleMode.MATCH_SOURCE -> "Output canvas ${canvasDimensions.first}×${canvasDimensions.second} matches captured gameplay aspect."
                                ScreenScaleMode.CROP -> ""
                            },
                            color = colors.textMuted,
                            fontSize = 11.sp
                        )
                    }
                }
            } else if (source.sourceType == SourceType.IMAGE) {
                val isCrop = remember(source.configJson) {
                    try {
                        JSONObject(source.configJson).optString("scaleMode", "FIT") in CROP_SCALE_MODES
                    } catch (e: Exception) { false }
                }
                val isImageMissing = remember(source.id, source.configJson) {
                    MediaStorageUtil.isSourceMediaMissing(source)
                }
                val imageFileName = remember(source.configJson) {
                    MediaStorageUtil.getSourceMediaFileName(source.configJson)
                }
                if (isImageMissing) {
                    MissingMediaWarningBanner(
                        mediaFileName = imageFileName,
                        onRepick = { onRepickMedia(source) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Scaling Mode", color = colors.textMuted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = !isCrop,
                            onClick = {
                                val json = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                                json.put("scaleMode", "FIT")
                                onUpdateConfig(json.toString())
                            },
                            label = { Text("Fit (Letterbox)", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = isCrop,
                            onClick = {
                                val json = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                                json.put("scaleMode", "CROP")
                                onUpdateConfig(json.toString())
                            },
                            label = { Text("Fill (Crop)", fontSize = 11.sp) }
                        )
                    }
                }
            } else if (source.sourceType == SourceType.VIDEO) {
                val parsedVideo = remember(source.configJson) {
                    val json = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                    listOf(
                        json.optBoolean("isPlaying", true),
                        json.optBoolean("loop", true),
                        json.optBoolean("muted", false),
                        json.optDouble("volume", 1.0).toFloat().coerceIn(0f, 1f)
                    )
                }
                val isPlaying = parsedVideo[0] as Boolean
                val isLooping = parsedVideo[1] as Boolean
                val isMuted = parsedVideo[2] as Boolean
                val volume = parsedVideo[3] as Float
                val isVideoMissing = remember(source.id, source.configJson) {
                    MediaStorageUtil.isSourceMediaMissing(source)
                }
                val videoFileName = remember(source.configJson) {
                    MediaStorageUtil.getSourceMediaFileName(source.configJson)
                }
                if (isVideoMissing) {
                    MissingMediaWarningBanner(
                        mediaFileName = videoFileName,
                        onRepick = { onRepickMedia(source) }
                    )
                }

                // Video Controls: Play/Pause, Loop, Sound (Mute + Volume)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(
                        selected = isPlaying,
                        onClick = {
                            val newJson = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                            newJson.put("isPlaying", !isPlaying)
                            onUpdateConfig(newJson.toString())
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text(if (isPlaying) "Playing" else "Paused", fontSize = 11.sp) },
                        modifier = Modifier.testTag("video_play_pause_chip")
                    )

                    FilterChip(
                        selected = isLooping,
                        onClick = {
                            val newJson = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                            newJson.put("loop", !isLooping)
                            onUpdateConfig(newJson.toString())
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isLooping) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text(if (isLooping) "Loop" else "Once", fontSize = 11.sp) },
                        modifier = Modifier.testTag("video_loop_chip")
                    )

                    FilterChip(
                        selected = isMuted,
                        onClick = {
                            val newJson = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                            newJson.put("muted", !isMuted)
                            onUpdateConfig(newJson.toString())
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text(if (isMuted) "Muted" else "Sound", fontSize = 11.sp) },
                        modifier = Modifier.testTag("video_sound_mute_chip")
                    )
                }

                // Video Volume Slider
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Volume", color = colors.textMuted, fontSize = 12.sp, modifier = Modifier.width(60.dp))
                    Slider(
                        value = if (isMuted) 0f else volume,
                        onValueChange = { newVol ->
                            val newJson = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                            newJson.put("volume", newVol.toDouble())
                            if (newVol > 0f) newJson.put("muted", false)
                            onUpdateConfig(newJson.toString())
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("video_volume_slider")
                    )
                    Text(
                        text = if (isMuted) "0%" else "${(volume * 100).toInt()}%",
                        color = colors.textPrimary,
                        fontSize = 11.sp,
                        modifier = Modifier.width(40.dp)
                    )
                }
            } else if (source.sourceType == SourceType.GIF) {
                val (isPlaying, isCrop) = remember(source.configJson) {
                    val json = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                    json.optBoolean("playing", true) to (json.optString("scaleMode", "FIT") in CROP_SCALE_MODES)
                }
                val isGifMissing = remember(source.id, source.configJson) {
                    MediaStorageUtil.isSourceMediaMissing(source)
                }
                val gifFileName = remember(source.configJson) {
                    MediaStorageUtil.getSourceMediaFileName(source.configJson)
                }
                if (isGifMissing) {
                    MissingMediaWarningBanner(
                        mediaFileName = gifFileName,
                        onRepick = { onRepickMedia(source) }
                    )
                }

                // GIF Controls Strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Animation", color = colors.textMuted, fontSize = 12.sp)

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = isPlaying,
                            onClick = {
                                val newJson = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                                newJson.put("playing", !isPlaying)
                                onUpdateConfig(newJson.toString())
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = { Text(if (isPlaying) "Playing" else "Paused", fontSize = 11.sp) }
                        )
                    }
                }

                // GIF Scaling Mode
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Scaling Mode", color = colors.textMuted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = !isCrop,
                            onClick = {
                                val newJson = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                                newJson.put("scaleMode", "FIT")
                                onUpdateConfig(newJson.toString())
                            },
                            label = { Text("Fit (Letterbox)", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = isCrop,
                            onClick = {
                                val newJson = try { JSONObject(source.configJson) } catch (e: Exception) { JSONObject() }
                                newJson.put("scaleMode", "CROP")
                                onUpdateConfig(newJson.toString())
                            },
                            label = { Text("Fill (Crop)", fontSize = 11.sp) }
                        )
                    }
                }
            } else if (source.sourceType == SourceType.BROWSER) {
                val parsedBrowserCfg = remember(source.configJson) { BrowserLayerManager.parseConfig(source.configJson) }
                var editUrl by remember(source.id, source.configJson) { mutableStateOf(parsedBrowserCfg.url) }
                var urlError by remember(source.id) { mutableStateOf<String?>(null) }
                var editWidthText by remember(source.id, source.configJson) { mutableStateOf(parsedBrowserCfg.width.toString()) }
                var editHeightText by remember(source.id, source.configJson) { mutableStateOf(parsedBrowserCfg.height.toString()) }
                val isCrop = parsedBrowserCfg.scaleMode.equals("CROP", ignoreCase = true) ||
                    parsedBrowserCfg.scaleMode.equals("FILL", ignoreCase = true)

                // Status badge, Reload & Auto Refresh toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isFallback = browserStats?.isGpuFallback == true
                    val statusLabel = when (browserStatus) {
                        StudioCanvasCompositor.BrowserLayerStatus.READY -> {
                            browserStats?.let { BrowserLayerManager.formatActiveStatusText(it) }
                                ?: "Active ${parsedBrowserCfg.width}x${parsedBrowserCfg.height} @ ${streamTargetFps}fps (actual ${streamTargetFps}fps, draw 0ms)"
                        }
                        StudioCanvasCompositor.BrowserLayerStatus.BLANK ->
                            if (isFallback) "${BrowserLayerManager.GPU_FALLBACK_STATUS_TEXT} • Blank" else "Blank (not rendering)"
                        StudioCanvasCompositor.BrowserLayerStatus.OVERLAY_PERMISSION_REQUIRED ->
                            if (isFallback) "${BrowserLayerManager.GPU_FALLBACK_STATUS_TEXT} • Overlay permission required" else "Overlay permission required"
                        StudioCanvasCompositor.BrowserLayerStatus.ERROR ->
                            if (isFallback) "${BrowserLayerManager.GPU_FALLBACK_STATUS_TEXT} • Error" else "Error loading overlay"
                        else ->
                            if (isFallback) BrowserLayerManager.GPU_FALLBACK_STATUS_TEXT else "Initializing…"
                    }
                    val statusColor = when (browserStatus) {
                        StudioCanvasCompositor.BrowserLayerStatus.READY ->
                            if (isFallback) colors.warningOrange else colors.success
                        StudioCanvasCompositor.BrowserLayerStatus.OVERLAY_PERMISSION_REQUIRED,
                        StudioCanvasCompositor.BrowserLayerStatus.BLANK,
                        StudioCanvasCompositor.BrowserLayerStatus.ERROR -> colors.warningOrange
                        else -> if (isFallback) colors.warningOrange else colors.secondary
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = statusLabel,
                            color = statusColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.testTag("browser_layer_status_text")
                        )
                        if (browserStatus == StudioCanvasCompositor.BrowserLayerStatus.OVERLAY_PERMISSION_REQUIRED) {
                            Spacer(modifier = Modifier.width(6.dp))
                            TextButton(
                                onClick = onRequestOverlayPermission,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text("Grant", color = colors.secondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onReloadBrowser,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("browser_reload_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reload", modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reload", fontSize = 11.sp)
                        }

                        IconToggleButton(
                            checked = parsedBrowserCfg.autoRefresh,
                            onCheckedChange = { nextAutoRefresh ->
                                onUpdateConfig(
                                    BrowserLayerManager.buildConfigJson(
                                        url = parsedBrowserCfg.url,
                                        width = parsedBrowserCfg.width,
                                        height = parsedBrowserCfg.height,
                                        renderQuality = parsedBrowserCfg.renderQuality,
                                        renderMode = parsedBrowserCfg.renderMode,
                                        autoRefresh = nextAutoRefresh,
                                        scaleMode = parsedBrowserCfg.scaleMode,
                                        muted = parsedBrowserCfg.muted
                                    )
                                )
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (parsedBrowserCfg.autoRefresh) colors.accentSoft
                                    else colors.surfaceElevated
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (parsedBrowserCfg.autoRefresh) colors.primary else colors.border,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .testTag("browser_auto_refresh_toggle")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Autorenew,
                                contentDescription = "Auto refresh when scene activates",
                                tint = if (parsedBrowserCfg.autoRefresh) colors.primary else colors.textMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                Text(
                    text = "Auto refresh on scene switch: ${if (parsedBrowserCfg.autoRefresh) "ON (reload)" else "OFF (resume)"}",
                    color = if (parsedBrowserCfg.autoRefresh) colors.primary else colors.textMuted,
                    fontSize = 10.sp,
                    modifier = Modifier.testTag("browser_auto_refresh_label")
                )

                // URL Editor + Apply
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = editUrl,
                        onValueChange = {
                            editUrl = it
                            urlError = null
                        },
                        label = { Text("Overlay URL (https://)", fontSize = 11.sp) },
                        singleLine = true,
                        isError = urlError != null,
                        supportingText = urlError?.let { err -> { Text(err, color = colors.warningOrange, fontSize = 10.sp) } },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary,
                            focusedBorderColor = colors.primary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("browser_panel_url_input")
                    )
                    Button(
                        onClick = {
                            val trimmed = editUrl.trim()
                            if (!BrowserLayerManager.isAllowedHttpsUrl(trimmed)) {
                                urlError = "URL must start with https://"
                            } else {
                                onUpdateConfig(
                                    BrowserLayerManager.buildConfigJson(
                                        url = trimmed,
                                        width = parsedBrowserCfg.width,
                                        height = parsedBrowserCfg.height,
                                        renderQuality = parsedBrowserCfg.renderQuality,
                                        renderMode = parsedBrowserCfg.renderMode,
                                        autoRefresh = parsedBrowserCfg.autoRefresh,
                                        scaleMode = parsedBrowserCfg.scaleMode,
                                        muted = parsedBrowserCfg.muted
                                    )
                                )
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.testTag("browser_panel_url_apply")
                    ) {
                        Text("Apply", fontSize = 11.sp)
                    }
                }

                // Width x Height Presets + Fields
                Text(text = "Resolution (W × H)", color = colors.textMuted, fontSize = 12.sp)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    BROWSER_SIZE_PRESETS.forEach { (pw, ph) ->
                        key("${pw}x${ph}") {
                            FilterChip(
                                selected = parsedBrowserCfg.width == pw && parsedBrowserCfg.height == ph,
                                onClick = {
                                    editWidthText = pw.toString()
                                    editHeightText = ph.toString()
                                    onUpdateConfig(
                                        BrowserLayerManager.buildConfigJson(
                                            url = parsedBrowserCfg.url,
                                            width = pw,
                                            height = ph,
                                            renderQuality = parsedBrowserCfg.renderQuality,
                                            renderMode = parsedBrowserCfg.renderMode,
                                            autoRefresh = parsedBrowserCfg.autoRefresh,
                                            scaleMode = parsedBrowserCfg.scaleMode,
                                            muted = parsedBrowserCfg.muted
                                        )
                                    )
                                },
                                label = { Text("${pw}×${ph}", fontSize = 11.sp) }
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = editWidthText,
                        onValueChange = { editWidthText = it.filter(Char::isDigit).take(4) },
                        label = { Text("W", fontSize = 11.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("browser_panel_width_input")
                    )
                    OutlinedTextField(
                        value = editHeightText,
                        onValueChange = { editHeightText = it.filter(Char::isDigit).take(4) },
                        label = { Text("H", fontSize = 11.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("browser_panel_height_input")
                    )
                    OutlinedButton(
                        onClick = {
                            val newW = (editWidthText.toIntOrNull() ?: parsedBrowserCfg.width)
                                .coerceIn(BrowserLayerManager.MIN_DIMENSION, BrowserLayerManager.MAX_WIDTH)
                            val newH = (editHeightText.toIntOrNull() ?: parsedBrowserCfg.height)
                                .coerceIn(BrowserLayerManager.MIN_DIMENSION, BrowserLayerManager.MAX_HEIGHT)
                            editWidthText = newW.toString()
                            editHeightText = newH.toString()
                            onUpdateConfig(
                                BrowserLayerManager.buildConfigJson(
                                    url = parsedBrowserCfg.url,
                                    width = newW,
                                    height = newH,
                                    renderQuality = parsedBrowserCfg.renderQuality,
                                    renderMode = parsedBrowserCfg.renderMode,
                                    autoRefresh = parsedBrowserCfg.autoRefresh,
                                    scaleMode = parsedBrowserCfg.scaleMode,
                                    muted = parsedBrowserCfg.muted
                                )
                            )
                        },
                        modifier = Modifier.testTag("browser_panel_size_apply")
                    ) {
                        Text("Set", fontSize = 11.sp)
                    }
                }

                // Render Quality (100%, 75%, 50%) - overlay runs at active stream FPS
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Render Quality", color = colors.textMuted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        BROWSER_RENDER_QUALITIES.forEach { quality ->
                            key(quality) {
                                FilterChip(
                                    selected = parsedBrowserCfg.renderQuality == quality,
                                    onClick = {
                                        onUpdateConfig(
                                            BrowserLayerManager.buildConfigJson(
                                                url = parsedBrowserCfg.url,
                                                width = parsedBrowserCfg.width,
                                                height = parsedBrowserCfg.height,
                                                renderQuality = quality,
                                                renderMode = parsedBrowserCfg.renderMode,
                                                autoRefresh = parsedBrowserCfg.autoRefresh,
                                                scaleMode = parsedBrowserCfg.scaleMode,
                                                muted = parsedBrowserCfg.muted
                                            )
                                        )
                                    },
                                    label = { Text("$quality%", fontSize = 11.sp) },
                                    modifier = Modifier.testTag("browser_quality_$quality")
                                )
                            }
                        }
                    }
                }

                // Render mode (GPU default vs Compatible software fallback)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Render mode", color = colors.textMuted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        BROWSER_RENDER_MODES.forEach { (mode, label) ->
                            key(mode.name) {
                                FilterChip(
                                    selected = parsedBrowserCfg.renderMode == mode,
                                    onClick = {
                                        onUpdateConfig(
                                            BrowserLayerManager.buildConfigJson(
                                                url = parsedBrowserCfg.url,
                                                width = parsedBrowserCfg.width,
                                                height = parsedBrowserCfg.height,
                                                renderQuality = parsedBrowserCfg.renderQuality,
                                                renderMode = mode,
                                                autoRefresh = parsedBrowserCfg.autoRefresh,
                                                scaleMode = parsedBrowserCfg.scaleMode,
                                                muted = parsedBrowserCfg.muted
                                            )
                                        )
                                    },
                                    label = { Text(label, fontSize = 11.sp) },
                                    modifier = Modifier.testTag(
                                        if (mode == BrowserLayerManager.RenderMode.GPU) "browser_render_mode_gpu"
                                        else "browser_render_mode_compatible"
                                    )
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Audio & Scaling", color = colors.textMuted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = parsedBrowserCfg.muted,
                            onClick = {
                                onUpdateConfig(
                                    BrowserLayerManager.buildConfigJson(
                                        url = parsedBrowserCfg.url,
                                        width = parsedBrowserCfg.width,
                                        height = parsedBrowserCfg.height,
                                        renderQuality = parsedBrowserCfg.renderQuality,
                                        renderMode = parsedBrowserCfg.renderMode,
                                        autoRefresh = parsedBrowserCfg.autoRefresh,
                                        scaleMode = parsedBrowserCfg.scaleMode,
                                        muted = !parsedBrowserCfg.muted
                                    )
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (parsedBrowserCfg.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = { Text(if (parsedBrowserCfg.muted) "Muted" else "Audio On", fontSize = 11.sp) },
                            modifier = Modifier.testTag("browser_mute_chip")
                        )
                        FilterChip(
                            selected = isCrop,
                            onClick = {
                                onUpdateConfig(
                                    BrowserLayerManager.buildConfigJson(
                                        url = parsedBrowserCfg.url,
                                        width = parsedBrowserCfg.width,
                                        height = parsedBrowserCfg.height,
                                        renderQuality = parsedBrowserCfg.renderQuality,
                                        renderMode = parsedBrowserCfg.renderMode,
                                        autoRefresh = parsedBrowserCfg.autoRefresh,
                                        scaleMode = if (isCrop) "FIT" else "CROP",
                                        muted = parsedBrowserCfg.muted
                                    )
                                )
                            },
                            label = { Text(if (isCrop) "Crop" else "Fit", fontSize = 11.sp) },
                            modifier = Modifier.testTag("browser_scale_chip")
                        )
                    }
                }

                Text(
                    text = "Keep this link private; it contains your secret token.",
                    color = colors.textMuted,
                    fontSize = 10.sp
                )
            } else if (source.sourceType == SourceType.PNGTUBER) {
                val pngCfg = remember(source.configJson) {
                    PngTuberLayerConfig.fromJson(source.configJson)
                }
                val resolvedProfileName = remember(pngTuberProfiles, pngCfg.profileId, pngCfg.profileName) {
                    pngTuberProfiles.firstOrNull { it.id == pngCfg.profileId }?.name ?: pngCfg.profileName
                }
                PngTuberInspectorControls(
                    config = pngCfg,
                    liveMicLevel = liveMicLevel,
                    activeProfileName = resolvedProfileName,
                    onUpdateConfig = { nextCfg ->
                        onUpdateConfig(nextCfg.toJsonString())
                    },
                    onSwitchProfileClick = onSwitchPngTuberProfile
                )
            }

            // Size (10% - 300%, 5% step buttons), Opacity & Rotation Sliders
            val currentSizePercent = source.sizePercent.coerceIn(10, 300)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isCompactWidth = maxWidth < 240.dp
                val minusButton: @Composable () -> Unit = {
                    Surface(
                        onClick = { onUpdateSizePercent((currentSizePercent - 5).coerceIn(10, 300)) },
                        enabled = !source.isLocked && currentSizePercent > 10,
                        shape = RoundedCornerShape(8.dp),
                        color = colors.surfaceElevated,
                        border = androidx.compose.foundation.BorderStroke(1.dp, colors.border),
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("layer_size_minus_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Remove,
                                contentDescription = "Decrease Size 5%",
                                tint = if (!source.isLocked && currentSizePercent > 10) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                val plusButton: @Composable () -> Unit = {
                    Surface(
                        onClick = { onUpdateSizePercent((currentSizePercent + 5).coerceIn(10, 300)) },
                        enabled = !source.isLocked && currentSizePercent < 300,
                        shape = RoundedCornerShape(8.dp),
                        color = colors.surfaceElevated,
                        border = androidx.compose.foundation.BorderStroke(1.dp, colors.border),
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("layer_size_plus_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Increase Size 5%",
                                tint = if (!source.isLocked && currentSizePercent < 300) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                val sizeLabelText: @Composable (Modifier) -> Unit = { mod ->
                    Text(
                        text = "${currentSizePercent}%",
                        color = colors.textPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = mod.testTag("layer_size_value_label")
                    )
                }

                if (isCompactWidth) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = "Size", color = colors.textMuted, fontSize = 12.sp)
                            sizeLabelText(Modifier)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            minusButton()
                            KuStyledSlider(
                                value = currentSizePercent.toFloat(),
                                onValueChange = { raw ->
                                    if (!source.isLocked) {
                                        onUpdateSizePercent(raw.roundToInt().coerceIn(10, 300))
                                    }
                                },
                                enabled = !source.isLocked,
                                valueRange = 10f..300f,
                                accentColor = colors.freshPurple,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("layer_size_slider")
                            )
                            plusButton()
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(text = "Size", color = colors.textMuted, fontSize = 12.sp, modifier = Modifier.width(36.dp))
                        minusButton()
                        KuStyledSlider(
                            value = currentSizePercent.toFloat(),
                            onValueChange = { raw ->
                                if (!source.isLocked) {
                                    onUpdateSizePercent(raw.roundToInt().coerceIn(10, 300))
                                }
                            },
                            enabled = !source.isLocked,
                            valueRange = 10f..300f,
                            accentColor = colors.freshPurple,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("layer_size_slider")
                        )
                        plusButton()
                        sizeLabelText(Modifier.widthIn(min = 38.dp))
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "Opacity", color = colors.textMuted, fontSize = 12.sp, modifier = Modifier.width(60.dp))
                KuStyledSlider(
                    value = source.opacity,
                    onValueChange = onUpdateOpacity,
                    valueRange = 0f..1f,
                    accentColor = colors.freshBlue,
                    modifier = Modifier.weight(1f)
                )
                Text(text = "${(source.opacity * 100).toInt()}%", color = colors.textPrimary, fontSize = 11.sp, modifier = Modifier.width(40.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "Rotation", color = colors.textMuted, fontSize = 12.sp, modifier = Modifier.width(60.dp))
                KuStyledSlider(
                    value = source.rotation,
                    onValueChange = onUpdateRotation,
                    valueRange = 0f..360f,
                    accentColor = colors.freshOrange,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { onUpdateRotation(0f) }, contentPadding = PaddingValues(0.dp)) {
                    Text("0°", fontSize = 12.sp, color = colors.primary)
                }
            }

            if (source.sourceType == SourceType.SCREEN) {
                val layerColorAdj = remember(source.configJson) {
                    source.getScreenColorAdjustments()
                }
                ScreenLayerColorCard(
                    adjustments = layerColorAdj,
                    onUpdateAdjustments = { next ->
                        onUpdateConfig(source.withScreenColorAdjustments(next).configJson)
                    },
                    onReset = {
                        onUpdateConfig(source.withScreenColorAdjustments(ScreenColorAdjustments.DEFAULT).configJson)
                    }
                )
                ScreenLookCard(
                    settings = screenLookSettings,
                    onUpdateSettings = onUpdateScreenLook,
                    onReset = onResetScreenLook
                )
            }
        }
    }
}

@Composable
private fun ScreenLayerColorCard(
    adjustments: ScreenColorAdjustments,
    onUpdateAdjustments: (ScreenColorAdjustments) -> Unit,
    onReset: () -> Unit
) {
    val colors = KuTheme.colors
    val brightnessPct = (adjustments.brightness * 100f).roundToInt().coerceIn(-50, 50)
    val saturationPct = (adjustments.saturation * 100f).roundToInt().coerceIn(0, 200)
    val contrastPct = (adjustments.contrast * 100f).roundToInt().coerceIn(50, 150)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (KuTheme.isColorful) {
                    Modifier.kuColorfulBorder(KuAccent.CYAN_BLUE, cornerRadius = 12.dp)
                } else {
                    Modifier.border(1.dp, colors.border, RoundedCornerShape(12.dp))
                }
            )
            .testTag("screen_color_card"),
        colors = CardDefaults.cardColors(containerColor = colors.screenLookContainer),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Color & Brightness",
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Per-scene screen layer • GPU zero lag",
                        color = colors.textMuted,
                        fontSize = 10.sp
                    )
                }

                OutlinedButton(
                    onClick = onReset,
                    enabled = !adjustments.isNeutral(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 64.dp, minHeight = 48.dp)
                        .testTag("screen_color_reset_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Reset Color & Brightness",
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Reset",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            val brightnessLabel = if (brightnessPct > 0) "+$brightnessPct%" else "$brightnessPct%"
            ScreenLookSliderRow(
                label = "Brightness",
                valueText = brightnessLabel,
                value = brightnessPct.toFloat(),
                valueRange = -50f..50f,
                onValueChange = { raw ->
                    val pct = raw.roundToInt().coerceIn(-50, 50)
                    onUpdateAdjustments(adjustments.copy(brightness = pct / 100f))
                },
                sliderTestTag = "screen_color_brightness_slider",
                labelTestTag = "screen_color_brightness_label"
            )

            ScreenLookSliderRow(
                label = "Saturation",
                valueText = "$saturationPct%",
                value = saturationPct.toFloat(),
                valueRange = 0f..200f,
                onValueChange = { raw ->
                    val pct = raw.roundToInt().coerceIn(0, 200)
                    onUpdateAdjustments(adjustments.copy(saturation = pct / 100f))
                },
                sliderTestTag = "screen_color_saturation_slider",
                labelTestTag = "screen_color_saturation_label"
            )

            ScreenLookSliderRow(
                label = "Contrast",
                valueText = "$contrastPct%",
                value = contrastPct.toFloat(),
                valueRange = 50f..150f,
                onValueChange = { raw ->
                    val pct = raw.roundToInt().coerceIn(50, 150)
                    onUpdateAdjustments(adjustments.copy(contrast = pct / 100f))
                },
                sliderTestTag = "screen_color_contrast_slider",
                labelTestTag = "screen_color_contrast_label"
            )
        }
    }
}

@Composable
private fun ScreenLookCard(
    settings: ScreenLookSettings,
    onUpdateSettings: (ScreenLookSettings) -> Unit,
    onReset: () -> Unit
) {
    val colors = KuTheme.colors
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (KuTheme.isColorful) {
                    Modifier.kuColorfulBorder(KuAccent.PINK_ROSE, cornerRadius = 12.dp)
                } else {
                    Modifier.border(1.dp, colors.screenLookBorder, RoundedCornerShape(12.dp))
                }
            )
            .testTag("screen_look_card"),
        colors = CardDefaults.cardColors(containerColor = colors.screenLookContainer),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = colors.secondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Screen Look",
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "May cause lag on some devices",
                        color = colors.warningOrange,
                        fontSize = 10.sp
                    )
                }

                KuSwitch(
                    checked = settings.enabled,
                    onCheckedChange = { checked ->
                        onUpdateSettings(settings.copy(enabled = checked))
                    },
                    modifier = Modifier.testTag("screen_look_switch")
                )
            }

            AnimatedVisibility(visible = settings.enabled) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ScreenLookSliderRow(
                        label = "Saturation",
                        valueText = "${settings.saturationPercent}%",
                        value = settings.saturationPercent.toFloat(),
                        valueRange = ScreenLookSettings.MIN_SATURATION_PERCENT.toFloat()..
                            ScreenLookSettings.MAX_SATURATION_PERCENT.toFloat(),
                        onValueChange = { raw ->
                            onUpdateSettings(
                                settings.copy(
                                    saturationPercent = raw.roundToInt().coerceIn(
                                        ScreenLookSettings.MIN_SATURATION_PERCENT,
                                        ScreenLookSettings.MAX_SATURATION_PERCENT
                                    )
                                )
                            )
                        },
                        sliderTestTag = "screen_look_saturation_slider",
                        labelTestTag = "screen_look_saturation_label"
                    )

                    val brightnessText = if (settings.brightness > 0) {
                        "+${settings.brightness}"
                    } else {
                        "${settings.brightness}"
                    }
                    ScreenLookSliderRow(
                        label = "Brightness",
                        valueText = brightnessText,
                        value = settings.brightness.toFloat(),
                        valueRange = ScreenLookSettings.MIN_BRIGHTNESS.toFloat()..
                            ScreenLookSettings.MAX_BRIGHTNESS.toFloat(),
                        onValueChange = { raw ->
                            onUpdateSettings(
                                settings.copy(
                                    brightness = raw.roundToInt().coerceIn(
                                        ScreenLookSettings.MIN_BRIGHTNESS,
                                        ScreenLookSettings.MAX_BRIGHTNESS
                                    )
                                )
                            )
                        },
                        sliderTestTag = "screen_look_brightness_slider",
                        labelTestTag = "screen_look_brightness_label"
                    )

                    ScreenLookSliderRow(
                        label = "Sharpness",
                        valueText = "${settings.sharpness}",
                        value = settings.sharpness.toFloat(),
                        valueRange = ScreenLookSettings.MIN_SHARPNESS.toFloat()..
                            ScreenLookSettings.MAX_SHARPNESS.toFloat(),
                        onValueChange = { raw ->
                            onUpdateSettings(
                                settings.copy(
                                    sharpness = raw.roundToInt().coerceIn(
                                        ScreenLookSettings.MIN_SHARPNESS,
                                        ScreenLookSettings.MAX_SHARPNESS
                                    )
                                )
                            )
                        },
                        sliderTestTag = "screen_look_sharpness_slider",
                        labelTestTag = "screen_look_sharpness_label"
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        OutlinedButton(
                            onClick = onReset,
                            enabled = !settings.isDefaultAdjustments(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                colors.screenLookBorder
                            ),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 64.dp, minHeight = 36.dp)
                                .testTag("screen_look_reset_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Reset",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScreenLookSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    sliderTestTag: String,
    labelTestTag: String
) {
    val colors = KuTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            color = colors.textMuted,
            fontSize = 11.sp,
            modifier = Modifier.width(64.dp)
        )
        KuStyledSlider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            accentColor = colors.freshPink,
            modifier = Modifier
                .weight(1f)
                .testTag(sliderTestTag)
        )
        Text(
            text = valueText,
            color = colors.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .widthIn(min = 38.dp)
                .testTag(labelTestTag)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddBrowserLayerDialog(
    onDismiss: () -> Unit,
    onConfirmAdd: (url: String, width: Int, height: Int) -> Unit
) {
    val colors = KuTheme.colors
    var urlInput by remember { mutableStateOf("") }
    var urlError by remember { mutableStateOf<String?>(null) }
    var selectedPreset by remember { mutableStateOf("1920x1080") }
    var customWidthText by remember { mutableStateOf("1920") }
    var customHeightText by remember { mutableStateOf("1080") }
    var sizeError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        modifier = Modifier.safeDrawingPadding(),
        title = {
            Text(
                text = "Add Browser Overlay",
                color = colors.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = {
                        urlInput = it
                        urlError = null
                    },
                    label = { Text("Overlay URL (https://...)", color = colors.textMuted) },
                    placeholder = { Text("https://streamelements.com/overlay/...", color = colors.textMuted) },
                    singleLine = true,
                    isError = urlError != null,
                    supportingText = urlError?.let { err -> { Text(err, color = colors.warningOrange) } },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        focusedBorderColor = colors.primary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_browser_url_input")
                )

                Text(
                    text = "Keep this link private; it contains your secret token.",
                    color = colors.warningOrange,
                    fontSize = 11.sp
                )

                Text(text = "Canvas Size Preset", color = colors.textMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ADD_BROWSER_PRESETS.forEach { (key, dims) ->
                        key(key) {
                            FilterChip(
                                selected = selectedPreset == key,
                                onClick = {
                                    selectedPreset = key
                                    customWidthText = dims.first.toString()
                                    customHeightText = dims.second.toString()
                                    sizeError = null
                                },
                                label = { Text(key, fontSize = 11.sp) },
                                modifier = Modifier.testTag("browser_preset_$key")
                            )
                        }
                    }
                    FilterChip(
                        selected = selectedPreset == "Custom",
                        onClick = {
                            selectedPreset = "Custom"
                            sizeError = null
                        },
                        label = { Text("Custom", fontSize = 11.sp) },
                        modifier = Modifier.testTag("browser_preset_custom")
                    )
                }

                if (selectedPreset == "Custom") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = customWidthText,
                            onValueChange = {
                                customWidthText = it.filter(Char::isDigit).take(4)
                                sizeError = null
                            },
                            label = { Text("Width", fontSize = 11.sp) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("add_browser_custom_width")
                        )
                        OutlinedTextField(
                            value = customHeightText,
                            onValueChange = {
                                customHeightText = it.filter(Char::isDigit).take(4)
                                sizeError = null
                            },
                            label = { Text("Height", fontSize = 11.sp) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("add_browser_custom_height")
                        )
                    }
                    sizeError?.let { err ->
                        Text(text = err, color = colors.warningOrange, fontSize = 11.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedUrl = urlInput.trim()
                    if (!BrowserLayerManager.isAllowedHttpsUrl(trimmedUrl)) {
                        urlError = "URL must start with https://"
                        return@Button
                    }
                    val (w, h) = when (selectedPreset) {
                        "1280x720" -> 1280 to 720
                        "800x600" -> 800 to 600
                        "Custom" -> {
                            val cw = customWidthText.toIntOrNull()
                            val ch = customHeightText.toIntOrNull()
                            if (cw == null || ch == null || cw !in BrowserLayerManager.MIN_DIMENSION..BrowserLayerManager.MAX_WIDTH ||
                                ch !in BrowserLayerManager.MIN_DIMENSION..BrowserLayerManager.MAX_HEIGHT
                            ) {
                                sizeError = "Enter size between ${BrowserLayerManager.MIN_DIMENSION} and ${BrowserLayerManager.MAX_WIDTH}"
                                return@Button
                            }
                            cw to ch
                        }
                        else -> 1920 to 1080
                    }
                    onConfirmAdd(trimmedUrl, w, h)
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = Color.White),
                modifier = Modifier.testTag("add_browser_confirm_button")
            ) {
                Text("Add", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textMuted)
            }
        }
    )
}

@Composable
fun SourceOptionItem(
    title: String,
    description: String,
    icon: ImageVector,
    accentColor: Color,
    isAdded: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = KuTheme.colors
    val isColorful = KuTheme.isColorful
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val mappedAccent = remember(accentColor) {
        when (accentColor) {
            ACCENT_GREEN_IMAGE -> KuAccent.EMERALD_TEAL
            ACCENT_PURPLE_VIDEO -> KuAccent.PINK_ROSE
            ACCENT_CYAN_GIF, ACCENT_SKY_BROWSER -> KuAccent.CYAN_BLUE
            ACCENT_AMBER_TEXT -> KuAccent.AMBER_GOLD
            colors.secondary -> KuAccent.CYAN_BLUE
            else -> KuAccent.PURPLE_MAGENTA
        }
    }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .kuAccentCard(mappedAccent, cornerRadius = if (isTrendy) 22.dp else 14.dp)
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = if (isColorful || isFresh || isTrendy) Color.Transparent else colors.surfaceElevated),
        shape = RoundedCornerShape(if (isTrendy) 22.dp else 14.dp)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isColorful || isFresh || isTrendy) {
                KuGradientIconTile(
                    icon = icon,
                    contentDescription = null,
                    accent = mappedAccent,
                    fallbackColor = accentColor,
                    size = 42.dp,
                    iconSize = 22.dp,
                    cornerRadius = 14.dp
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(imageVector = icon, contentDescription = null, tint = accentColor)
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = title, color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    if (isAdded) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "(Added)",
                            color = colors.warningOrange,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = description, color = colors.textMuted, fontSize = 11.sp)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = colors.textMuted)
        }
    }
}

@Composable
private fun MissingMediaWarningBanner(
    mediaFileName: String,
    onRepick: () -> Unit
) {
    val colors = KuTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.warningOrange.copy(alpha = 0.14f))
            .border(1.dp, colors.warningOrange.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("missing_media_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = "Media missing",
                tint = colors.warningOrange,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column {
                Text(
                    text = "Missing media file — pick again",
                    color = colors.warningOrange,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                if (mediaFileName.isNotBlank()) {
                    Text(
                        text = "Missing: $mediaFileName",
                        color = colors.textMuted,
                        fontSize = 10.sp
                    )
                }
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Button(
            onClick = onRepick,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = Color.White),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("layer_repick_media_button")
        ) {
            Text("Choose File", fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
}

// Helpers for math and hit testing
fun isHit(point: Offset, target: Offset, radius: Float): Boolean {
    val dx = point.x - target.x
    val dy = point.y - target.y
    return (dx * dx + dy * dy) <= (radius * radius)
}

fun isInsideLayer(
    point: Offset,
    posX: Float,
    posY: Float,
    width: Float,
    height: Float,
    rotation: Float,
    canvasW: Float,
    canvasH: Float
): Boolean {
    val cx = (posX + width / 2f) * canvasW
    val cy = (posY + height / 2f) * canvasH
    val hw = (width * canvasW) / 2f
    val hh = (height * canvasH) / 2f

    val rad = Math.toRadians(-rotation.toDouble())
    val dx = point.x - cx
    val dy = point.y - cy
    val unrotX = (dx * Math.cos(rad) - dy * Math.sin(rad)).toFloat()
    val unrotY = (dx * Math.sin(rad) + dy * Math.cos(rad)).toFloat()
    return Math.abs(unrotX) <= hw && Math.abs(unrotY) <= hh
}

fun getHandlePos(
    handle: HandleType,
    posX: Float,
    posY: Float,
    width: Float,
    height: Float,
    rotation: Float,
    canvasW: Float,
    canvasH: Float,
    rotOffset: Float
): Offset {
    val cx = (posX + width / 2f) * canvasW
    val cy = (posY + height / 2f) * canvasH
    val hw = (width * canvasW) / 2f
    val hh = (height * canvasH) / 2f

    val (lx, ly) = when (handle) {
        HandleType.TOP_LEFT -> -hw to -hh
        HandleType.TOP_RIGHT -> hw to -hh
        HandleType.BOTTOM_LEFT -> -hw to hh
        HandleType.BOTTOM_RIGHT -> hw to hh
        HandleType.ROTATE -> 0f to (-hh - rotOffset)
        else -> 0f to 0f
    }
    val rad = Math.toRadians(rotation.toDouble())
    val sx = cx + (lx * Math.cos(rad) - ly * Math.sin(rad)).toFloat()
    val sy = cy + (lx * Math.sin(rad) + ly * Math.cos(rad)).toFloat()
    return Offset(sx, sy)
}

@Composable
private fun StudioPreviewCanvas(
    compositor: StudioCanvasCompositor,
    effectiveSources: List<SourceEntity>,
    isBrbActive: Boolean,
    streamWidth: Float,
    streamHeight: Float
) {
    val previewFrameVersion by compositor.previewFrameVersion.collectAsStateWithLifecycle()
    Canvas(modifier = Modifier.fillMaxSize().clipToBounds()) {
        // Read previewFrameVersion inside Canvas draw scope so frame ticks never recompose LiveStudioScreen
        val ignoredVersion = previewFrameVersion
        val scaleX = size.width / streamWidth
        val scaleY = size.height / streamHeight
        val nativeCanvas = drawContext.canvas.nativeCanvas

        nativeCanvas.save()
        nativeCanvas.scale(scaleX, scaleY)
        compositor.drawSceneComposition(
            canvas = nativeCanvas,
            sources = effectiveSources,
            isBrbActive = isBrbActive
        )
        nativeCanvas.restore()
    }
}

@Composable
private fun StudioDualMicOffBanner(
    streamState: StreamState,
    onNavigateSettings: () -> Unit
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val studioPrefs = remember(context) { com.zerolag.livestudio.data.preferences.StudioPreferences(context) }
    val dualMicEnabled by studioPrefs.dualMicEnabled.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isDualMicEnabledSync()
    )
    val isDualMicServiceConnected by com.example.DualMicAccessibilityService.isServiceConnected.collectAsStateWithLifecycle()
    val isStudioSessionActive = streamState == StreamState.LIVE ||
        streamState == StreamState.STALLED ||
        streamState == StreamState.RECONNECTING ||
        streamState == StreamState.PAUSED ||
        streamState == StreamState.CONNECTING

    if (isStudioSessionActive && dualMicEnabled && !isDualMicServiceConnected) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.warningOrange.copy(alpha = 0.16f))
                .clickable {
                    if (!com.example.DualMicAccessibilityService.openAccessibilitySettings(context)) {
                        onNavigateSettings()
                    }
                }
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag("studio_dual_mic_off_banner"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.MicOff,
                contentDescription = "Dual Mic OFF",
                tint = colors.warningOrange,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Dual Mic OFF: service disabled (Open Settings)",
                color = colors.warningOrange,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun StudioModeToggleHeader(
    activeCanvasMode: CanvasMode,
    isLocked: Boolean,
    onSelectMode: (CanvasMode) -> Unit
) {
    val colors = KuTheme.colors
    val isColorful = KuTheme.isColorful
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.background)
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(if (isTrendy) 999.dp else 10.dp))
                .background(colors.surface)
                .kuColorfulBorder(KuAccent.PURPLE_MAGENTA, cornerRadius = if (isTrendy) 999.dp else 10.dp)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(CanvasMode.LANDSCAPE, CanvasMode.VERTICAL).forEach { mode ->
                val isSelected = activeCanvasMode == mode
                val pillBrush = when {
                    isSelected && isColorful && mode == CanvasMode.LANDSCAPE -> kuPrimaryCtaBrush()
                    isSelected && isColorful && mode == CanvasMode.VERTICAL -> KuAccent.PINK_ROSE.brush()
                    else -> null
                }
                val flatPillColor = when {
                    isSelected && isTrendy -> colors.trendyPillBg
                    isSelected && isFresh && mode == CanvasMode.LANDSCAPE -> colors.freshPurple
                    isSelected && isFresh && mode == CanvasMode.VERTICAL -> colors.freshPink
                    isSelected -> colors.primary
                    else -> Color.Transparent
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 34.dp)
                        .clip(RoundedCornerShape(if (isTrendy) 999.dp else 8.dp))
                        .then(
                            if (pillBrush != null) {
                                Modifier.background(pillBrush)
                            } else {
                                Modifier.background(flatPillColor)
                            }
                        )
                        .clickable { onSelectMode(mode) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag(
                            if (mode == CanvasMode.LANDSCAPE) "studio_mode_landscape"
                            else "studio_mode_vertical"
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mode.shortToggleLabel,
                        color = when {
                            isSelected && isTrendy -> colors.trendyPillContent
                            isSelected -> Color.White
                            isLocked -> colors.textMuted.copy(alpha = 0.6f)
                            else -> colors.textPrimary
                        },
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (isLocked) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "Stop the stream to change mode",
                color = colors.warningOrange,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .testTag("studio_mode_locked_caption")
            )
        }
    }
}


