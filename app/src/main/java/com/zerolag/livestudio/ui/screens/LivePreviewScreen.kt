package com.zerolag.livestudio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MicOff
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
import com.zerolag.livestudio.ui.components.StudioHeader
import com.zerolag.livestudio.ui.components.freshCard
import com.zerolag.livestudio.ui.components.freshPrimaryButton
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuAccentToTrendyAccent
import com.zerolag.livestudio.ui.components.kuAccentToTrendyPastel
import com.zerolag.livestudio.ui.components.kuColorfulBorder
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.trendyCard
import com.zerolag.livestudio.ui.components.trendyPillButton
import com.zerolag.livestudio.util.formatBitrate
import com.zerolag.livestudio.util.formatDowntimeMs
import com.zerolag.livestudio.util.formatUptimeSeconds
import java.util.Locale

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
    onResumeScreenCaptureClick: () -> Unit = {},
    onStopLiveClick: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val engine = remember(context) { RtmpStreamEngine.getInstance(context) }
    val isSessionActive by remember(streamState) {
        derivedStateOf {
            streamState == StreamState.LIVE ||
                streamState == StreamState.STALLED ||
                streamState == StreamState.RECONNECTING ||
                streamState == StreamState.PAUSED ||
                streamState == StreamState.CONNECTING
        }
    }
    val networkPolicyNotice by engine.networkPolicyNotice.collectAsStateWithLifecycle()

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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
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

            LivePreviewCanvasCard(
                engine = engine,
                streamState = streamState
            )

            LiveUptimeBannerCard(
                streamState = streamState,
                durationSeconds = durationSeconds,
                errorMessage = errorMessage
            )

            LiveMicLevelCard(engine = engine)

            LiveMetricsGrid(
                bitrateKbps = bitrateKbps,
                fps = fps,
                droppedFrames = droppedFrames,
                streamState = streamState
            )

            LiveDiagnosticsPanel(
                streamState = streamState,
                diagnostics = diagnostics
            )

            Spacer(modifier = Modifier.height(4.dp))

            val isColorful = KuTheme.isColorful
            val isFresh = KuTheme.isFresh
            val isTrendy = KuTheme.isTrendy
            val stopBrush = remember(colors.liveRed, isColorful) {
                if (isColorful) {
                    Brush.horizontalGradient(listOf(colors.liveRed, KuAccent.CORAL_ORANGE.end))
                } else {
                    Brush.horizontalGradient(listOf(colors.liveRed, colors.liveRed))
                }
            }
            val stopFg = if (isTrendy) colors.trendyPillContent else Color.White
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(
                        when {
                            isTrendy -> 58.dp
                            isFresh -> 54.dp
                            else -> 52.dp
                        }
                    )
                    .then(
                        when {
                            isTrendy -> Modifier.trendyPillButton(colors.trendyPillBg)
                            isFresh -> Modifier.freshPrimaryButton(colors.liveRed, cornerRadius = 16.dp)
                            else -> Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(stopBrush)
                        }
                    )
                    .clickable(onClick = onStopLiveClick)
                    .testTag("stop_live_button"),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = "Stop", tint = stopFg)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("End Live Broadcast", color = stopFg, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        }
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

                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (streamState == StreamState.LIVE) colors.liveRed else colors.warningOrange)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = when (streamState) {
                            StreamState.LIVE -> "LIVE ${canvasDimensions.first}×${canvasDimensions.second} (${streamScaleMode.shortLabel})"
                            StreamState.STALLED -> "STALLED ${canvasDimensions.first}×${canvasDimensions.second}"
                            StreamState.RECONNECTING -> "RECONNECTING ${canvasDimensions.first}×${canvasDimensions.second}"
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
private fun LiveUptimeBannerCard(
    streamState: StreamState,
    durationSeconds: Long,
    errorMessage: String?
) {
    val colors = KuTheme.colors
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val trendyHeroBg = if (streamState == StreamState.LIVE) colors.trendyPink else colors.trendyYellow
    val trendyHeroAccent = if (streamState == StreamState.LIVE) colors.trendyAccentPink else colors.trendyAccentOrange
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = 26.dp, containerColor = trendyHeroBg)
                    isFresh -> Modifier.freshCard(cornerRadius = 20.dp)
                    else -> Modifier.kuColorfulBorder(
                        if (streamState == StreamState.LIVE) KuAccent.PINK_ROSE else KuAccent.AMBER_GOLD,
                        cornerRadius = 16.dp
                    )
                }
            ),
        colors = CardDefaults.cardColors(
            containerColor = when {
                isTrendy || isFresh -> Color.Transparent
                streamState == StreamState.LIVE -> colors.surface
                else -> colors.surfaceElevated
            }
        ),
        shape = RoundedCornerShape(
            when {
                isTrendy -> 26.dp
                isFresh -> 20.dp
                else -> 16.dp
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(if (isTrendy) 20.dp else 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isTrendy -> trendyHeroAccent
                                streamState == StreamState.LIVE -> colors.liveRed
                                StreamState.ERROR == streamState -> colors.warningOrange
                                else -> colors.warningOrange
                            }
                        )
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = when (streamState) {
                        StreamState.LIVE -> "Broadcasting Live"
                        StreamState.STALLED -> "Stream Stalled (No Data Sent)"
                        StreamState.RECONNECTING -> "Reconnecting to RTMP Server..."
                        StreamState.ERROR -> "Stream Disconnected"
                        else -> "Connecting to RTMP Server..."
                    },
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            val timeStr = formatUptimeSeconds(durationSeconds)

            Text(
                text = timeStr,
                color = colors.textPrimary,
                style = KuMonoMetricStyle.copy(fontSize = 32.sp, fontWeight = FontWeight.Bold),
                modifier = Modifier.testTag("live_uptime_text")
            )
            Text(
                text = "Continuous Uptime",
                color = colors.textMuted,
                fontSize = 11.sp
            )

            errorMessage?.let { err ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = err, color = colors.warningOrange, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun LiveMicLevelCard(engine: RtmpStreamEngine) {
    val colors = KuTheme.colors
    val micLevel by engine.micLevel.collectAsStateWithLifecycle()
    val internalLevel by engine.internalAudioLevel.collectAsStateWithLifecycle()
    val isMicMuted by engine.isMicMuted.collectAsStateWithLifecycle()
    val isInternalMuted by engine.isInternalMuted.collectAsStateWithLifecycle()
    val internalSilenceWarning by engine.internalUnexpectedSilenceWarning.collectAsStateWithLifecycle()

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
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
        colors = CardDefaults.cardColors(containerColor = if (isFresh || isTrendy) Color.Transparent else colors.surface),
        shape = RoundedCornerShape(if (isTrendy) 24.dp else if (isFresh) 20.dp else 16.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AudioLevelMeter(
                level = if (isMicMuted) 0f else micLevel,
                label = if (isMicMuted) "Mic Level (Muted)" else "Mic Level"
            )
            AudioLevelMeter(
                level = if (isInternalMuted) 0f else internalLevel,
                label = if (isInternalMuted) "Game audio (Muted)" else "Game audio"
            )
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
    streamState: StreamState
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MetricCard(
                title = "Upload Bitrate",
                value = formatBitrate(bitrateKbps),
                icon = Icons.Rounded.Speed,
                accent = KuAccent.CYAN_BLUE,
                modifier = Modifier.weight(1f)
            )
            MetricCard(
                title = "Frame Rate",
                value = "$fps FPS",
                icon = Icons.Rounded.Videocam,
                accent = KuAccent.PURPLE_MAGENTA,
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MetricCard(
                title = "Dropped Frames",
                value = "$droppedFrames",
                icon = Icons.Rounded.Warning,
                accent = KuAccent.AMBER_GOLD,
                modifier = Modifier.weight(1f)
            )
            MetricCard(
                title = "Stream Health",
                value = when {
                    streamState == StreamState.STALLED -> "STALLED"
                    streamState == StreamState.RECONNECTING -> "RECONNECTING"
                    streamState == StreamState.LIVE && bitrateKbps > 2000 -> "EXCELLENT"
                    streamState == StreamState.LIVE -> "FAIR"
                    else -> "CONNECTING"
                },
                icon = Icons.Rounded.CheckCircle,
                accent = KuAccent.EMERALD_TEAL,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun LiveDiagnosticsPanel(
    streamState: StreamState,
    diagnostics: StreamDiagnostics
) {
    val colors = KuTheme.colors
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = 24.dp, containerColor = colors.surface)
                    isFresh -> Modifier.freshCard(cornerRadius = 20.dp)
                    else -> Modifier.kuColorfulBorder(KuAccent.CYAN_BLUE, cornerRadius = 16.dp)
                }
            ),
        colors = CardDefaults.cardColors(containerColor = if (isFresh || isTrendy) Color.Transparent else colors.surface),
        shape = RoundedCornerShape(if (isTrendy) 24.dp else if (isFresh) 20.dp else 16.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "LIVE DIAGNOSTICS",
                    color = colors.primary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
                Text(
                    text = when {
                        streamState == StreamState.LIVE -> "LIVE VERIFIED"
                        streamState == StreamState.STALLED -> "STALLED"
                        diagnostics.publishAccepted -> "PUBLISH CONFIRMED"
                        else -> "CONNECTING..."
                    },
                    color = if (streamState == StreamState.LIVE) colors.success else colors.warningOrange,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp
                )
            }
            Spacer(modifier = Modifier.height(8.dp))

            DiagnosticRow("MediaProjection Consent", diagnostics.isMediaProjectionGranted)
            DiagnosticRow("VirtualDisplay Active", diagnostics.isVirtualDisplayCreated)
            DiagnosticRow("TCP Socket Connected", diagnostics.tcpConnected)
            DiagnosticRow("RTMP Handshake", diagnostics.handshakeCompleted)
            DiagnosticRow("AMF0 Connect Accepted", diagnostics.connectAccepted)
            DiagnosticRow("CreateStream (ID #${diagnostics.assignedStreamId})", diagnostics.createStreamAccepted)
            DiagnosticRow("Server Publish Accepted", diagnostics.publishAccepted)
            DiagnosticRow("Video H.264 Encoder", diagnostics.videoEncoderInitialized)
            DiagnosticRow("Audio AAC Encoder", diagnostics.audioEncoderInitialized)
            DiagnosticRow("AVC Config (SPS/PPS) Sent", diagnostics.avcHeaderSent)
            DiagnosticRow("AAC Config Header Sent", diagnostics.aacHeaderSent)
            DiagnosticRow("First Keyframe Sent", diagnostics.firstKeyframeSent)

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Capture: Callbacks=${diagnostics.imageReaderCallbackCount} | CapFPS=${diagnostics.capturedFps} | BlackFrames=${diagnostics.blackFrameCount}",
                color = colors.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Pipeline FPS: CompFPS=${diagnostics.compositedFps} | EncFPS=${diagnostics.encodedFps} | ProcTime=${diagnostics.avgFrameProcTimeMs} ms | Drops=${diagnostics.frameDropsCount}",
                color = colors.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Frames: Cap=${diagnostics.capturedFrames} | Comp=${diagnostics.compositedFrames} | Enc=${diagnostics.encodedFrames} | Key=${diagnostics.keyFrames}",
                color = colors.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Video Sent: ${diagnostics.videoPacketsSent} pkts (${diagnostics.videoBytesSent / 1024} KB) | Last PTS: ${diagnostics.lastVideoTimestampMs} ms",
                color = colors.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Audio Sent: ${diagnostics.audioPacketsSent} pkts (${diagnostics.audioBytesSent / 1024} KB) | Last PTS: ${diagnostics.lastAudioTimestampMs} ms",
                color = colors.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
            val speedRatioText = String.format(Locale.US, "%.2fx", diagnostics.sendSpeedRatio)
            Text(
                text = "Send Pace (5s): $speedRatioText${if (diagnostics.isSendingFasterThanRealtime) " FAST" else ""} | PaceWarnings=${diagnostics.realtimeWarningCount}",
                color = if (diagnostics.isSendingFasterThanRealtime) colors.warningOrange else colors.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Reconnects: ${diagnostics.reconnectCount} | Total Downtime: ${formatDowntimeMs(diagnostics.totalDowntimeMs)}",
                color = if (diagnostics.reconnectCount > 0) colors.warningOrange else colors.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.testTag("diagnostics_reconnect_summary")
            )
            Text(
                text = "Last Disconnect Reason: ${diagnostics.lastDisconnectReason ?: "None"}",
                color = colors.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.testTag("diagnostics_last_disconnect_reason")
            )

            diagnostics.lastServerError?.let { err ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Last Error: $err",
                    color = colors.warningOrange,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
fun MetricCard(
    title: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    accent: KuAccent = KuAccent.PURPLE_MAGENTA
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
                    Icon(imageVector = icon, contentDescription = title, tint = colors.primary, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(text = title, color = colors.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Text(
                text = value,
                color = colors.textPrimary,
                style = KuMonoMetricStyle.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold)
            )
        }
    }
}

@Composable
fun DiagnosticRow(label: String, passed: Boolean) {
    val colors = KuTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = colors.textMuted, fontSize = 11.sp)
        Text(
            text = if (passed) "PASS" else "PENDING",
            color = if (passed) colors.success else colors.warningOrange,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp
        )
    }
}
