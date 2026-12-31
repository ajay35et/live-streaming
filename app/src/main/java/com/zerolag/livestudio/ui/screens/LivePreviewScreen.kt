package com.zerolag.livestudio.ui.screens

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.DualMicAccessibilityService
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuCanvasViewportBg
import com.example.ui.theme.KuMonoMetricStyle
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.ReconnectStatus
import com.zerolag.livestudio.data.models.StreamDiagnostics
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.ui.components.AudioLevelMeter
import com.zerolag.livestudio.ui.components.BottomNavBar
import com.zerolag.livestudio.ui.components.KuGradientIconTile
import com.zerolag.livestudio.ui.components.KuStyledSlider
import com.zerolag.livestudio.ui.components.StudioHeader
import com.zerolag.livestudio.ui.components.freshCard
import com.zerolag.livestudio.ui.components.freshPrimaryButton
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuAccentToTrendyAccent
import com.zerolag.livestudio.ui.components.kuAccentToTrendyPastel
import com.zerolag.livestudio.ui.components.kuColorfulBorder
import com.zerolag.livestudio.ui.components.kuPrimaryCtaBrush
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.trendyCard
import com.zerolag.livestudio.ui.components.trendyPillButton
import com.zerolag.livestudio.util.formatBitrate
import com.zerolag.livestudio.util.formatUptimeSeconds
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private enum class LiveHealthLevel {
    READY,
    STARTING,
    GOOD,
    FAIR,
    POOR
}

private data class LiveHealthUi(
    val level: LiveHealthLevel,
    val label: String,
    val dotColor: Color,
    val accent: KuAccent
)

@Composable
fun LivePreviewScreen(
    streamState: StreamState,
    bitrateKbps: Int,
    fps: Int,
    durationSeconds: Long,
    droppedFrames: Int,
    errorMessage: String?,
    diagnostics: StreamDiagnostics = StreamDiagnostics(),
    reconnectStatus: ReconnectStatus = ReconnectStatus(),
    isScreenCaptureInterrupted: Boolean = false,
    isMemoryWarningActive: Boolean = false,
    thermalWarning: String? = null,
    micVolume: Float? = null,
    isMicMuted: Boolean? = null,
    internalVolume: Float? = null,
    isInternalMuted: Boolean? = null,
    onSetMicVolume: ((Float) -> Unit)? = null,
    onToggleMicMute: (() -> Unit)? = null,
    onSetInternalVolume: ((Float) -> Unit)? = null,
    onToggleInternalMute: (() -> Unit)? = null,
    onStartLiveClick: () -> Unit = {},
    onResumeScreenCaptureClick: () -> Unit = {},
    onStopLiveClick: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val colors = KuTheme.colors
    val isFresh = KuTheme.isFresh
    val context = LocalContext.current
    val engine = remember(context) { RtmpStreamEngine.getInstance(context) }

    val engineMicVolume by engine.micVolume.collectAsStateWithLifecycle()
    val engineMicMuted by engine.isMicMuted.collectAsStateWithLifecycle()
    val engineInternalVolume by engine.internalVolume.collectAsStateWithLifecycle()
    val engineInternalMuted by engine.isInternalMuted.collectAsStateWithLifecycle()

    val resolvedMicVolume = micVolume ?: engineMicVolume
    val resolvedMicMuted = isMicMuted ?: engineMicMuted
    val resolvedInternalVolume = internalVolume ?: engineInternalVolume
    val resolvedInternalMuted = isInternalMuted ?: engineInternalMuted

    val isSessionActive by remember(streamState) {
        derivedStateOf {
            streamState == StreamState.LIVE ||
                streamState == StreamState.STALLED ||
                streamState == StreamState.RECONNECTING ||
                streamState == StreamState.PAUSED ||
                streamState == StreamState.CONNECTING ||
                streamState == StreamState.PREPARING ||
                streamState == StreamState.ENDING
        }
    }
    var isStopping by remember { mutableStateOf(false) }

    LaunchedEffect(streamState, isStopping) {
        if (!isSessionActive) {
            isStopping = false
        } else if (isStopping) {
            delay(3000L)
            isStopping = false
        }
    }

    val networkPolicyNotice by engine.networkPolicyNotice.collectAsStateWithLifecycle()

    val pendingQueueSize = remember(
        streamState,
        durationSeconds,
        bitrateKbps,
        droppedFrames,
        diagnostics
    ) {
        if (isSessionActive) engine.rtmpClient.pendingQueueSize else 0
    }
    val queueSpanMs = remember(
        streamState,
        durationSeconds,
        bitrateKbps,
        droppedFrames,
        diagnostics
    ) {
        if (isSessionActive) engine.rtmpClient.getSendQueueSpanMs() else 0L
    }

    val healthUi = remember(
        streamState,
        bitrateKbps,
        droppedFrames,
        diagnostics,
        reconnectStatus,
        thermalWarning,
        pendingQueueSize,
        queueSpanMs,
        colors.success,
        colors.warningOrange,
        colors.liveRed,
        colors.textMuted
    ) {
        computeLiveHealthUi(
            streamState = streamState,
            bitrateKbps = bitrateKbps,
            droppedFrames = droppedFrames,
            diagnostics = diagnostics,
            reconnectStatus = reconnectStatus,
            thermalWarning = thermalWarning,
            pendingQueueSize = pendingQueueSize,
            queueSpanMs = queueSpanMs,
            successColor = colors.success,
            warningColor = colors.warningOrange,
            errorColor = colors.liveRed,
            mutedColor = colors.textMuted
        )
    }

    Scaffold(
        topBar = {
            StudioHeader(
                streamState = streamState,
                onSettingsClick = { onNavigate("settings") }
            )
        },
        bottomBar = {
            BottomNavBar(currentRoute = "live", onNavigate = onNavigate)
        },
        containerColor = colors.background,
        contentWindowInsets = kuSafeScreenInsets(),
        modifier = Modifier.testTag("live_preview_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = if (isFresh) 56.dp else 32.dp
                ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            LivePreviewStatusBanners(
                streamState = streamState,
                isSessionActive = isSessionActive,
                reconnectStatus = reconnectStatus,
                isScreenCaptureInterrupted = isScreenCaptureInterrupted,
                isMemoryWarningActive = isMemoryWarningActive,
                thermalWarning = thermalWarning,
                networkPolicyNotice = networkPolicyNotice,
                onResumeScreenCaptureClick = onResumeScreenCaptureClick,
                onNavigateSettings = { onNavigate("settings") }
            )

            // 1. Live Screen Preview Container (Top)
            LivePreviewCanvasCard(
                engine = engine,
                streamState = streamState
            )

            // 2. Live Stream Duration Timer & Subtle Status Indicator
            LiveTimerSection(
                streamState = streamState,
                durationSeconds = durationSeconds,
                errorMessage = errorMessage
            )

            // 3. Inline Start Live / End Live Toggle Button
            LiveStartStopButton(
                streamState = streamState,
                isSessionActive = isSessionActive,
                isStopping = isStopping,
                onStartLiveClick = onStartLiveClick,
                onStopLiveClick = {
                    if (!isStopping) {
                        isStopping = true
                        onStopLiveClick()
                    }
                }
            )

            // 4. Inline Audio Volume Controls (Synced with Audio Mixer / AudioEncoder)
            LiveAudioControlsCard(
                engine = engine,
                micVolume = resolvedMicVolume,
                isMicMuted = resolvedMicMuted,
                internalVolume = resolvedInternalVolume,
                isInternalMuted = resolvedInternalMuted,
                onSetMicVolume = onSetMicVolume ?: { vol -> engine.setMicVolume(vol) },
                onToggleMicMute = onToggleMicMute ?: { engine.setMicMuted(!resolvedMicMuted) },
                onSetInternalVolume = onSetInternalVolume ?: { vol -> engine.setInternalVolume(vol) },
                onToggleInternalMute = onToggleInternalMute ?: { engine.setInternalMuted(!resolvedInternalMuted) }
            )

            // 5. 2x2 Live Metrics Grid (Bitrate, FPS, Frame Drops, Health)
            LiveMetricsGrid(
                bitrateKbps = bitrateKbps,
                fps = fps,
                droppedFrames = droppedFrames,
                healthUi = healthUi
            )
        }
    }
}

private fun computeLiveHealthUi(
    streamState: StreamState,
    bitrateKbps: Int,
    droppedFrames: Int,
    diagnostics: StreamDiagnostics,
    reconnectStatus: ReconnectStatus,
    thermalWarning: String?,
    pendingQueueSize: Int,
    queueSpanMs: Long,
    successColor: Color,
    warningColor: Color,
    errorColor: Color,
    mutedColor: Color
): LiveHealthUi {
    val severeThermal = thermalWarning?.let { msg ->
        val lower = msg.lowercase()
        lower.contains("critical") ||
            lower.contains("severe") ||
            lower.contains("emergency") ||
            lower.contains("shutdown") ||
            lower.contains("throttl")
    } == true

    return when {
        streamState == StreamState.IDLE -> LiveHealthUi(
            level = LiveHealthLevel.READY,
            label = "Ready",
            dotColor = mutedColor,
            accent = KuAccent.EMERALD_TEAL
        )
        streamState == StreamState.CONNECTING || streamState == StreamState.PREPARING -> LiveHealthUi(
            level = LiveHealthLevel.STARTING,
            label = "Starting",
            dotColor = warningColor,
            accent = KuAccent.AMBER_GOLD
        )
        streamState == StreamState.ENDING -> LiveHealthUi(
            level = LiveHealthLevel.STARTING,
            label = "Stopping",
            dotColor = warningColor,
            accent = KuAccent.AMBER_GOLD
        )
        streamState == StreamState.ERROR ||
            streamState == StreamState.STALLED ||
            streamState == StreamState.RECONNECTING ||
            reconnectStatus.isReconnecting ||
            severeThermal ||
            queueSpanMs >= 3000L ||
            pendingQueueSize >= 60 ||
            diagnostics.sendSpeedRatio > 1.8f ||
            (diagnostics.isSendingFasterThanRealtime && diagnostics.realtimeWarningCount >= 3) ||
            droppedFrames >= 60 -> LiveHealthUi(
            level = LiveHealthLevel.POOR,
            label = "Poor",
            dotColor = errorColor,
            accent = KuAccent.CORAL_ORANGE
        )
        thermalWarning != null ||
            diagnostics.isSendingFasterThanRealtime ||
            queueSpanMs >= 1200L ||
            pendingQueueSize >= 25 ||
            reconnectStatus.attempt > 0 ||
            diagnostics.reconnectCount > 0 ||
            droppedFrames >= 10 ||
            (streamState == StreamState.LIVE && bitrateKbps in 1..1500) -> LiveHealthUi(
            level = LiveHealthLevel.FAIR,
            label = "Fair",
            dotColor = warningColor,
            accent = KuAccent.AMBER_GOLD
        )
        else -> LiveHealthUi(
            level = LiveHealthLevel.GOOD,
            label = "Good",
            dotColor = successColor,
            accent = KuAccent.EMERALD_TEAL
        )
    }
}

@Composable
private fun LivePreviewStatusBanners(
    streamState: StreamState,
    isSessionActive: Boolean,
    reconnectStatus: ReconnectStatus,
    isScreenCaptureInterrupted: Boolean,
    isMemoryWarningActive: Boolean,
    thermalWarning: String?,
    networkPolicyNotice: String?,
    onResumeScreenCaptureClick: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val dualMicEnabled by studioPrefs.dualMicEnabled.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isDualMicEnabledSync()
    )
    val isDualMicServiceConnected by DualMicAccessibilityService.isServiceConnected.collectAsStateWithLifecycle()

    if (isSessionActive && dualMicEnabled && !isDualMicServiceConnected) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.warningOrange.copy(alpha = 0.16f))
                .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .clickable {
                    if (!DualMicAccessibilityService.openAccessibilitySettings(context)) {
                        onNavigateSettings()
                    }
                }
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("dual_mic_off_banner"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.MicOff,
                contentDescription = "Dual Mic OFF",
                tint = colors.warningOrange,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Dual Mic OFF: service disabled (Open Settings)",
                color = colors.warningOrange,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
    if (streamState == StreamState.RECONNECTING || reconnectStatus.isReconnecting) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.warningOrange.copy(alpha = 0.16f))
                .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("reconnect_banner"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.WifiOff,
                contentDescription = "Reconnecting",
                tint = colors.warningOrange,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Reconnecting… attempt ${reconnectStatus.attempt.coerceAtLeast(1)} (next in ${reconnectStatus.nextRetrySeconds.coerceAtLeast(0)}s)",
                color = colors.warningOrange,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
    } else if (streamState == StreamState.STALLED) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.warningOrange.copy(alpha = 0.16f))
                .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("stalled_banner"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = "Stalled",
                tint = colors.warningOrange,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Stream Stalled (No Data Sent)",
                color = colors.warningOrange,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
    } else if (!reconnectStatus.justReconnectedMessage.isNullOrEmpty()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.success.copy(alpha = 0.16f))
                .border(1.dp, colors.success.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("reconnected_banner"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Connected",
                tint = colors.success,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = reconnectStatus.justReconnectedMessage,
                color = colors.success,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
    if (isScreenCaptureInterrupted) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.warningOrange.copy(alpha = 0.16f))
                .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("screen_capture_interrupted_banner"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.ScreenShare,
                    contentDescription = "Screen capture interrupted",
                    tint = colors.warningOrange,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Screen capture paused (BRB). Mic & stream active.",
                    color = colors.warningOrange,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(
                onClick = onResumeScreenCaptureClick,
                modifier = Modifier.testTag("resume_screen_capture_button")
            ) {
                Text("Resume", color = colors.warningOrange, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
    }
    if (isMemoryWarningActive) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.warningOrange.copy(alpha = 0.14f))
                .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .testTag("memory_warning_banner"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Memory,
                contentDescription = "High memory",
                tint = colors.warningOrange,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "High memory — video layers capped at 720p",
                color = colors.warningOrange,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
    thermalWarning?.let { warning ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.warningOrange.copy(alpha = 0.14f))
                .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .testTag("thermal_warning_banner"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Thermostat,
                contentDescription = "Thermal warning",
                tint = colors.warningOrange,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = warning,
                color = colors.warningOrange,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
    networkPolicyNotice?.let { notice ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.warningOrange.copy(alpha = 0.14f))
                .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .testTag("network_policy_notice_banner"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Speed,
                contentDescription = "Network bitrate notice",
                tint = colors.warningOrange,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = notice,
                color = colors.warningOrange,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun LivePreviewCanvasCard(
    engine: RtmpStreamEngine,
    streamState: StreamState
) {
    val colors = KuTheme.colors
    val compositor = engine.compositor
    val sources by engine.activeSources.collectAsStateWithLifecycle()
    val isBrbActive by engine.isBrbActive.collectAsStateWithLifecycle()
    val isPaused by engine.isPaused.collectAsStateWithLifecycle()
    val canvasDimensions by engine.canvasDimensions.collectAsStateWithLifecycle()
    val streamScaleMode by engine.screenScaleMode.collectAsStateWithLifecycle()
    val streamWidth = canvasDimensions.first.toFloat().coerceAtLeast(1f)
    val streamHeight = canvasDimensions.second.toFloat().coerceAtLeast(1f)
    val previewAspect = (streamWidth / streamHeight).coerceIn(0.45f, 2.6f)
    val isVerticalPreview = streamHeight > streamWidth

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .then(
                    if (isVerticalPreview) {
                        Modifier
                            .widthIn(max = 220.dp)
                            .heightIn(max = 360.dp)
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                    }
                )
                .aspectRatio(previewAspect)
                .kuColorfulBorder(KuAccent.PURPLE_MAGENTA, cornerRadius = 16.dp),
            colors = CardDefaults.cardColors(containerColor = KuCanvasViewportBg),
            shape = RoundedCornerShape(16.dp)
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                    val scaleX = size.width / streamWidth
                    val scaleY = size.height / streamHeight

                    val nativeCanvas = drawContext.canvas.nativeCanvas
                    nativeCanvas.save()
                    nativeCanvas.scale(scaleX, scaleY)
                    compositor.drawSceneComposition(
                        canvas = nativeCanvas,
                        sources = sources,
                        isBrbActive = isBrbActive,
                        isPaused = isPaused
                    )
                    nativeCanvas.restore()
                }

                val badgeColor = when (streamState) {
                    StreamState.LIVE -> colors.liveRed
                    StreamState.STALLED,
                    StreamState.RECONNECTING,
                    StreamState.CONNECTING,
                    StreamState.PREPARING,
                    StreamState.PAUSED,
                    StreamState.ENDING -> colors.warningOrange
                    StreamState.ERROR -> colors.liveRed
                    StreamState.IDLE -> Color.Black.copy(alpha = 0.65f)
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(badgeColor)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = when (streamState) {
                            StreamState.LIVE -> "LIVE ${canvasDimensions.first}×${canvasDimensions.second} (${streamScaleMode.shortLabel})"
                            StreamState.STALLED -> "STALLED ${canvasDimensions.first}×${canvasDimensions.second}"
                            StreamState.RECONNECTING -> "RECONNECTING ${canvasDimensions.first}×${canvasDimensions.second}"
                            StreamState.PAUSED -> "PAUSED ${canvasDimensions.first}×${canvasDimensions.second}"
                            StreamState.CONNECTING, StreamState.PREPARING -> "STARTING ${canvasDimensions.first}×${canvasDimensions.second}"
                            else -> "PREVIEW ${canvasDimensions.first}×${canvasDimensions.second} (${streamScaleMode.shortLabel})"
                        },
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveTimerSection(
    streamState: StreamState,
    durationSeconds: Long,
    errorMessage: String?
) {
    val colors = KuTheme.colors
    val isLive = streamState == StreamState.LIVE
    val statusBadgeText = when (streamState) {
        StreamState.LIVE -> "LIVE"
        StreamState.PAUSED -> "PAUSED"
        StreamState.STALLED -> "STALLED"
        StreamState.RECONNECTING -> "RECONNECTING"
        StreamState.CONNECTING, StreamState.PREPARING -> "CONNECTING"
        StreamState.ENDING -> "STOPPING"
        StreamState.ERROR -> "ERROR"
        StreamState.IDLE -> "READY"
    }
    val statusSubtitle = when (streamState) {
        StreamState.LIVE -> "Broadcasting Live"
        StreamState.PAUSED -> "Stream Paused"
        StreamState.STALLED -> "Stream Stalled"
        StreamState.RECONNECTING -> "Reconnecting..."
        StreamState.CONNECTING, StreamState.PREPARING -> "Starting Stream..."
        StreamState.ENDING -> "Ending Stream..."
        StreamState.ERROR -> "Connection Error"
        StreamState.IDLE -> "Ready to Stream"
    }
    val statusColor = when (streamState) {
        StreamState.LIVE -> colors.liveRed
        StreamState.PAUSED,
        StreamState.STALLED,
        StreamState.RECONNECTING,
        StreamState.CONNECTING,
        StreamState.PREPARING,
        StreamState.ENDING -> colors.warningOrange
        StreamState.ERROR -> colors.liveRed
        StreamState.IDLE -> colors.success
    }

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val trendyHeroBg = when {
        isLive -> colors.trendyPink
        streamState == StreamState.IDLE -> colors.trendyGreen
        else -> colors.trendyYellow
    }
    val cornerRadius = if (isTrendy) 24.dp else if (isFresh) 18.dp else 16.dp

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = cornerRadius, containerColor = trendyHeroBg)
                    isFresh -> Modifier.freshCard(cornerRadius = cornerRadius)
                    else -> Modifier.kuColorfulBorder(
                        if (isLive) KuAccent.PINK_ROSE else if (streamState == StreamState.IDLE) KuAccent.EMERALD_TEAL else KuAccent.AMBER_GOLD,
                        cornerRadius = cornerRadius
                    )
                }
            ),
        colors = CardDefaults.cardColors(
            containerColor = if (isTrendy || isFresh) Color.Transparent else colors.surface
        ),
        shape = RoundedCornerShape(cornerRadius)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(statusColor.copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = statusBadgeText,
                        color = statusColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.6.sp
                    )
                }

                Text(
                    text = formatUptimeSeconds(durationSeconds),
                    color = colors.textPrimary,
                    style = KuMonoMetricStyle.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold),
                    modifier = Modifier.testTag("live_uptime_text")
                )

                Text(
                    text = statusSubtitle,
                    color = colors.textMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = errorMessage,
                    color = colors.warningOrange,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun LiveStartStopButton(
    streamState: StreamState,
    isSessionActive: Boolean,
    isStopping: Boolean,
    onStartLiveClick: () -> Unit,
    onStopLiveClick: () -> Unit
) {
    val colors = KuTheme.colors
    val isColorful = KuTheme.isColorful
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val isBusyTransition = isStopping ||
        streamState == StreamState.CONNECTING ||
        streamState == StreamState.PREPARING ||
        streamState == StreamState.RECONNECTING ||
        streamState == StreamState.ENDING

    val startBrush = remember(colors.primary, colors.secondary, isColorful) {
        if (isColorful) {
            kuPrimaryCtaBrush()
        } else {
            Brush.horizontalGradient(listOf(colors.primary, colors.secondary))
        }
    }
    val stopBrush = remember(colors.liveRed, isColorful) {
        if (isColorful) {
            Brush.horizontalGradient(listOf(colors.liveRed, KuAccent.CORAL_ORANGE.end))
        } else {
            Brush.horizontalGradient(listOf(colors.liveRed, colors.liveRed))
        }
    }
    val buttonHeight = when {
        isTrendy -> 56.dp
        isFresh -> 54.dp
        else -> 52.dp
    }
    val cornerRadius = if (isFresh) 16.dp else 14.dp

    val isEnabled = !isStopping && streamState != StreamState.ENDING
    val contentColor = when {
        isTrendy && !isSessionActive -> colors.trendyPillContent
        else -> Color.White
    }

    val buttonModifier = Modifier
        .fillMaxWidth()
        .height(buttonHeight)
        .then(
            when {
                isTrendy && isSessionActive -> Modifier.trendyPillButton(colors.liveRed)
                isTrendy -> Modifier.trendyPillButton(colors.trendyPillBg)
                isFresh && isSessionActive -> Modifier.freshPrimaryButton(colors.liveRed, cornerRadius = cornerRadius)
                isFresh -> Modifier.freshPrimaryButton(colors.freshPurple, cornerRadius = cornerRadius)
                else -> Modifier
                    .clip(RoundedCornerShape(cornerRadius))
                    .background(if (isSessionActive) stopBrush else startBrush)
            }
        )
        .clickable(enabled = isEnabled) {
            if (isSessionActive) {
                onStopLiveClick()
            } else {
                onStartLiveClick()
            }
        }
        .testTag(if (isSessionActive) "stop_live_button" else "start_live_button")

    Box(
        modifier = buttonModifier,
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (isBusyTransition) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = contentColor,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    imageVector = if (isSessionActive) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = if (isSessionActive) "End Live" else "Start Live",
                    tint = contentColor,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = when {
                    isStopping || streamState == StreamState.ENDING -> "Stopping..."
                    isSessionActive && (streamState == StreamState.CONNECTING || streamState == StreamState.PREPARING) -> "Stop Live"
                    isSessionActive -> "End Live"
                    else -> "Start Live"
                },
                color = contentColor,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp
            )
        }
    }
}

@Composable
private fun LiveAudioControlsCard(
    engine: RtmpStreamEngine,
    micVolume: Float,
    isMicMuted: Boolean,
    internalVolume: Float,
    isInternalMuted: Boolean,
    onSetMicVolume: (Float) -> Unit,
    onToggleMicMute: () -> Unit,
    onSetInternalVolume: (Float) -> Unit,
    onToggleInternalMute: () -> Unit
) {
    val colors = KuTheme.colors
    val isColorful = KuTheme.isColorful
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val micLevel by engine.micLevel.collectAsStateWithLifecycle()
    val internalLevel by engine.internalAudioLevel.collectAsStateWithLifecycle()
    val internalSilenceWarning by engine.internalUnexpectedSilenceWarning.collectAsStateWithLifecycle()
    val isInternalAudioSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    val micPercent = if (isMicMuted) 0 else (micVolume.coerceIn(0f, com.zerolag.livestudio.data.models.MicVolumeConstants.MAX_MIC_VOLUME) * 100f).roundToInt()
    val isMicHighBoost = !isMicMuted && micPercent > com.zerolag.livestudio.data.models.MicVolumeConstants.MIC_HIGH_BOOST_THRESHOLD_PERCENT
    val internalPercent = if (isInternalMuted || !isInternalAudioSupported) {
        0
    } else {
        (internalVolume.coerceIn(0f, 1f) * 100f).roundToInt()
    }
    val micAccent = when {
        isTrendy -> colors.trendyAccentPink
        isFresh -> colors.freshPink
        isColorful -> KuAccent.PINK_ROSE.start
        else -> colors.primary
    }
    val internalAccent = when {
        isTrendy -> colors.trendyAccentBlue
        isFresh -> colors.freshBlue
        isColorful -> KuAccent.CYAN_BLUE.start
        else -> colors.secondary
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = 24.dp, containerColor = colors.surface)
                    isFresh -> Modifier.freshCard(cornerRadius = 20.dp)
                    else -> Modifier.kuColorfulBorder(KuAccent.EMERALD_TEAL, cornerRadius = 16.dp)
                }
            )
            .testTag("live_preview_mic_level"),
        colors = CardDefaults.cardColors(
            containerColor = if (isFresh || isTrendy) Color.Transparent else colors.surface
        ),
        shape = RoundedCornerShape(if (isTrendy) 24.dp else if (isFresh) 20.dp else 16.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Mic Volume Row
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onToggleMicMute,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("live_preview_mic_mute_button")
                        ) {
                            Icon(
                                imageVector = if (isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                contentDescription = if (isMicMuted) "Unmute microphone" else "Mute microphone",
                                tint = if (isMicMuted) colors.warningOrange else micAccent,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Text(
                            text = if (isMicMuted) "Mic (Muted)" else "Mic",
                            color = colors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Text(
                        text = if (isMicHighBoost) "$micPercent% (High Boost)" else "$micPercent%",
                        color = if (isMicMuted || isMicHighBoost) colors.warningOrange else micAccent,
                        style = KuMonoMetricStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .testTag("live_preview_mic_percent")
                    )
                }

                KuStyledSlider(
                    value = if (isMicMuted) 0f else micVolume.coerceIn(0f, com.zerolag.livestudio.data.models.MicVolumeConstants.MAX_MIC_VOLUME),
                    onValueChange = { newVal ->
                        if (isMicMuted && newVal > 0f) {
                            onToggleMicMute()
                        }
                        onSetMicVolume(newVal)
                    },
                    valueRange = 0f..com.zerolag.livestudio.data.models.MicVolumeConstants.MAX_MIC_VOLUME,
                    accentColor = micAccent,
                    defaultThumbColor = micAccent,
                    defaultActiveTrackColor = micAccent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("live_preview_mic_slider")
                )

                AudioLevelMeter(
                    level = if (isMicMuted) 0f else micLevel,
                    label = "Mic Level"
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.border.copy(alpha = 0.6f))

            // Game / Internal Audio Volume Row
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            enabled = isInternalAudioSupported,
                            onClick = onToggleInternalMute,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("live_preview_internal_mute_button")
                        ) {
                            Icon(
                                imageVector = if (isInternalMuted) {
                                    Icons.AutoMirrored.Rounded.VolumeOff
                                } else {
                                    Icons.AutoMirrored.Rounded.VolumeUp
                                },
                                contentDescription = if (isInternalMuted) "Unmute game audio" else "Mute game audio",
                                tint = when {
                                    !isInternalAudioSupported -> colors.textMuted
                                    isInternalMuted -> colors.warningOrange
                                    else -> internalAccent
                                },
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column {
                            Text(
                                text = if (isInternalMuted) "Game Audio (Muted)" else "Game Audio",
                                color = colors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (!isInternalAudioSupported) {
                                Text(
                                    text = "Requires Android 10+ (API 29)",
                                    color = colors.warningOrange,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }

                    Text(
                        text = "$internalPercent%",
                        color = when {
                            !isInternalAudioSupported -> colors.textMuted
                            isInternalMuted -> colors.warningOrange
                            else -> internalAccent
                        },
                        style = KuMonoMetricStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .testTag("live_preview_internal_percent")
                    )
                }

                KuStyledSlider(
                    enabled = isInternalAudioSupported,
                    value = if (isInternalMuted) 0f else internalVolume.coerceIn(0f, 1f),
                    onValueChange = { newVal ->
                        if (isInternalMuted && newVal > 0f) {
                            onToggleInternalMute()
                        }
                        onSetInternalVolume(newVal)
                    },
                    valueRange = 0f..1f,
                    accentColor = internalAccent,
                    defaultThumbColor = internalAccent,
                    defaultActiveTrackColor = internalAccent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("live_preview_internal_slider")
                )

                AudioLevelMeter(
                    level = if (!isInternalAudioSupported || isInternalMuted) 0f else internalLevel,
                    label = "Game audio"
                )
            }

            if (internalSilenceWarning) {
                Text(
                    text = "Game audio may be routed to a path Android cannot capture (in-game voice chat). Use speaker mode or check game audio settings.",
                    color = colors.warningOrange,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.testTag("live_preview_internal_silence_warning")
                )
            }
        }
    }
}

@Composable
private fun LiveMetricsGrid(
    bitrateKbps: Int,
    fps: Int,
    droppedFrames: Int,
    healthUi: LiveHealthUi
) {
    val colors = KuTheme.colors
    val dropValueColor = when {
        droppedFrames >= 30 -> colors.liveRed
        droppedFrames > 0 -> colors.warningOrange
        else -> colors.textPrimary
    }
    val dropAccent = when {
        droppedFrames >= 30 -> KuAccent.CORAL_ORANGE
        droppedFrames > 0 -> KuAccent.AMBER_GOLD
        else -> KuAccent.AMBER_GOLD
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MetricCard(
                title = "Bitrate",
                value = formatBitrate(bitrateKbps),
                icon = Icons.Rounded.Speed,
                accent = KuAccent.CYAN_BLUE,
                modifier = Modifier
                    .weight(1f)
                    .testTag("live_bitrate_metric_card")
            )
            MetricCard(
                title = "FPS",
                value = "$fps FPS",
                icon = Icons.Rounded.Videocam,
                accent = KuAccent.PURPLE_MAGENTA,
                modifier = Modifier
                    .weight(1f)
                    .testTag("live_fps_metric_card")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MetricCard(
                title = "Frame Drops",
                value = "$droppedFrames",
                valueColor = dropValueColor,
                icon = Icons.Rounded.Warning,
                accent = dropAccent,
                modifier = Modifier
                    .weight(1f)
                    .testTag("live_drops_metric_card")
            )
            MetricCard(
                title = "Health",
                value = healthUi.label,
                statusDotColor = healthUi.dotColor,
                icon = Icons.Rounded.CheckCircle,
                accent = healthUi.accent,
                modifier = Modifier
                    .weight(1f)
                    .testTag("live_health_metric_card")
            )
        }
    }
}

@Composable
fun MetricCard(
    title: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    accent: KuAccent = KuAccent.PURPLE_MAGENTA,
    valueColor: Color? = null,
    statusDotColor: Color? = null
) {
    val colors = KuTheme.colors
    val isColorful = KuTheme.isColorful
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    Card(
        modifier = modifier.then(
            if (isTrendy) {
                Modifier.trendyCard(
                    cornerRadius = 24.dp,
                    containerColor = kuAccentToTrendyPastel(accent, colors)
                )
            } else {
                Modifier.kuAccentCard(accent, cornerRadius = 16.dp)
            }
        ),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        shape = RoundedCornerShape(if (isTrendy) 24.dp else 16.dp)
    ) {
        Column(modifier = Modifier.padding(if (isTrendy) 16.dp else 14.dp)) {
            when {
                isTrendy -> {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (colors.isDark) colors.surfaceElevated else Color.White.copy(alpha = 0.8f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = title,
                            tint = kuAccentToTrendyAccent(accent, colors),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                isColorful || isFresh -> {
                    KuGradientIconTile(
                        icon = icon,
                        contentDescription = title,
                        accent = accent,
                        fallbackColor = colors.primary,
                        size = 32.dp,
                        iconSize = 18.dp,
                        cornerRadius = 10.dp
                    )
                }
                else -> {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = statusDotColor ?: colors.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(text = title, color = colors.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (statusDotColor != null) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(statusDotColor)
                    )
                }
                Text(
                    text = value,
                    color = valueColor ?: colors.textPrimary,
                    style = KuMonoMetricStyle.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
