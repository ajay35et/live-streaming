package com.zerolag.livestudio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.KuMonoMetricStyle
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.StreamProfileEntity
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.ui.components.BottomNavBar
import com.zerolag.livestudio.ui.components.HomeDashboardSkeleton
import com.zerolag.livestudio.ui.components.KuSectionLabel
import com.zerolag.livestudio.ui.components.StudioHeader
import com.zerolag.livestudio.ui.components.kuPressScale
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.util.formatBitrate

@Composable
fun HomeDashboardScreen(
    streamState: StreamState,
    selectedProfile: StreamProfileEntity?,
    activeCanvasMode: CanvasMode = CanvasMode.LANDSCAPE,
    isLoading: Boolean = false,
    hasAvailableUpdate: Boolean = false,
    isBetaUpdate: Boolean = false,
    onUpdateBannerClick: () -> Unit = {},
    onNavigate: (String) -> Unit,
    onStartLiveClick: () -> Unit,
    onStopLiveClick: () -> Unit
) {
    val colors = KuTheme.colors
    var showEndConfirmDialog by remember { mutableStateOf(false) }

    if (showEndConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showEndConfirmDialog = false },
            containerColor = colors.surface,
            modifier = Modifier.safeDrawingPadding(),
            title = {
                Text(
                    text = "End Broadcast?",
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "This stops your active live stream.",
                    color = colors.textMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showEndConfirmDialog = false
                        onStopLiveClick()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.liveRed,
                        contentColor = Color.White
                    )
                ) {
                    Text("End Broadcast", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEndConfirmDialog = false }) {
                    Text("Cancel", color = colors.textMuted)
                }
            }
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
            Column(modifier = Modifier.fillMaxWidth()) {
                if (hasAvailableUpdate && !isLoading) {
                    val updateBannerText = if (isBetaUpdate) {
                        "New beta update available"
                    } else {
                        "New update available"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .background(colors.liveRed)
                            .clickable(onClick = onUpdateBannerClick)
                            .windowInsetsPadding(kuSafeScreenInsets().only(WindowInsetsSides.Horizontal))
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .testTag("home_update_available_bar"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = updateBannerText,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = updateBannerText,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                BottomNavBar(currentRoute = "home", onNavigate = onNavigate)
            }
        },
        containerColor = colors.background,
        contentWindowInsets = kuSafeScreenInsets(),
        modifier = Modifier.testTag("home_dashboard_screen")
    ) { paddingValues ->
        if (isLoading) {
            HomeDashboardSkeleton(paddingValues = paddingValues)
        } else {
            val isLiveOrReconnecting = streamState == StreamState.LIVE ||
                streamState == StreamState.STALLED ||
                streamState == StreamState.PAUSED ||
                streamState == StreamState.RECONNECTING
            val isActionEnabled = streamState == StreamState.IDLE ||
                streamState == StreamState.LIVE ||
                streamState == StreamState.STALLED ||
                streamState == StreamState.PAUSED ||
                streamState == StreamState.RECONNECTING ||
                streamState == StreamState.ERROR
            val primaryGradient = remember(colors.primary, colors.secondary) {
                Brush.horizontalGradient(listOf(colors.primary, colors.secondary))
            }
            val liveBrush = remember(colors.liveRed) {
                Brush.horizontalGradient(listOf(colors.liveRed, colors.liveRed))
            }
            val disabledBrush = remember(colors.surfaceElevated) {
                Brush.horizontalGradient(listOf(colors.surfaceElevated, colors.surfaceElevated))
            }
            val ctaBrush = when {
                !isActionEnabled -> disabledBrush
                isLiveOrReconnecting -> liveBrush
                else -> primaryGradient
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                // Hero Start Live Card
                item(key = "main_action_card") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, colors.border, RoundedCornerShape(22.dp)),
                        colors = CardDefaults.cardColors(containerColor = colors.surface),
                        shape = RoundedCornerShape(22.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(
                                                when (streamState) {
                                                    StreamState.LIVE -> colors.liveRed
                                                    StreamState.RECONNECTING, StreamState.STALLED, StreamState.CONNECTING,
                                                    StreamState.PREPARING, StreamState.PAUSED,
                                                    StreamState.ERROR -> colors.warningOrange
                                                    else -> colors.success
                                                }
                                            )
                                    )
                                    Text(
                                        text = when (streamState) {
                                            StreamState.LIVE -> "Broadcasting Live"
                                            StreamState.PAUSED -> "Stream Paused"
                                            StreamState.RECONNECTING -> "Reconnecting..."
                                            StreamState.STALLED -> "Stream Stalled"
                                            StreamState.CONNECTING, StreamState.PREPARING -> "Connecting..."
                                            StreamState.ERROR -> "Check Connection"
                                            else -> "Ready to Stream"
                                        },
                                        color = colors.textPrimary,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Column(
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(
                                                if (activeCanvasMode == CanvasMode.VERTICAL) colors.primary.copy(alpha = 0.18f)
                                                else colors.surfaceElevated
                                            )
                                            .border(
                                                width = 1.dp,
                                                color = if (activeCanvasMode == CanvasMode.VERTICAL) colors.primary else colors.border,
                                                shape = RoundedCornerShape(8.dp)
                                            )
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                            .testTag("home_canvas_mode_badge")
                                    ) {
                                        Text(
                                            text = activeCanvasMode.badgeLabel,
                                            color = if (activeCanvasMode == CanvasMode.VERTICAL) colors.primary else colors.textMuted,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1
                                        )
                                    }

                                    val profileRes = selectedProfile?.resolution ?: "1080p"
                                    val profileFps = selectedProfile?.fps ?: 30
                                    val profileBitrate = formatBitrate(selectedProfile?.videoBitrateKbps ?: 4500)
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(colors.accentSoft)
                                            .clickable { onNavigate("quality") }
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            text = "$profileRes • ${profileFps}fps • $profileBitrate",
                                            color = colors.onAccentSoft,
                                            style = KuMonoMetricStyle.copy(fontSize = 11.sp)
                                        )
                                    }
                                }
                            }

                            val buttonInteraction = remember { MutableInteractionSource() }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp)
                                    .kuPressScale(buttonInteraction)
                                    .clip(RoundedCornerShape(15.dp))
                                    .background(ctaBrush)
                                    .clickable(
                                        enabled = isActionEnabled,
                                        interactionSource = buttonInteraction,
                                        indication = ripple(color = Color.White),
                                        onClick = {
                                            when (streamState) {
                                                StreamState.LIVE, StreamState.STALLED, StreamState.PAUSED, StreamState.RECONNECTING -> showEndConfirmDialog = true
                                                else -> onStartLiveClick()
                                            }
                                        }
                                    )
                                    .testTag("start_live_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = when (streamState) {
                                            StreamState.LIVE, StreamState.STALLED, StreamState.PAUSED, StreamState.RECONNECTING -> Icons.Rounded.Stop
                                            StreamState.PREPARING, StreamState.CONNECTING -> Icons.Rounded.HourglassTop
                                            StreamState.ENDING -> Icons.Rounded.Stop
                                            else -> Icons.Rounded.PlayArrow
                                        },
                                        contentDescription = "Stream Control",
                                        tint = if (isActionEnabled) Color.White else colors.textMuted
                                    )
                                    Text(
                                        text = when (streamState) {
                                            StreamState.LIVE, StreamState.PAUSED -> "End Broadcast"
                                            StreamState.STALLED -> "Stop Stalled Stream"
                                            StreamState.RECONNECTING -> "Stop Reconnecting"
                                            StreamState.PREPARING -> "Preparing Encoders..."
                                            StreamState.CONNECTING -> "Connecting to RTMP..."
                                            StreamState.ENDING -> "Stopping Stream..."
                                            StreamState.ERROR -> "Retry Broadcast"
                                            else -> "Start Live"
                                        },
                                        color = if (isActionEnabled) Color.White else colors.textMuted,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { onNavigate("rtmp_config?destination=CUSTOM_RTMP") },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Dns,
                                        contentDescription = null,
                                        tint = colors.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        "RTMP Setup",
                                        color = colors.textPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }

                                OutlinedButton(
                                    onClick = { onNavigate("quality") },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.HighQuality,
                                        contentDescription = null,
                                        tint = colors.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        "Video Quality",
                                        color = colors.textPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }

                // Quick Shortcuts 2x2 Grid + Full-width Audio Mixer Card
                item(key = "quick_shortcuts") {
                    KuSectionLabel(title = "QUICK SHORTCUTS")
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        StudioToolCard(
                            title = "Studio",
                            subtitle = "Canvas & live controls",
                            icon = Icons.Rounded.Videocam,
                            color = colors.primary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_studio_card"),
                            onClick = { onNavigate("studio") }
                        )

                        StudioToolCard(
                            title = "Scenes",
                            subtitle = "Manage your scenes",
                            icon = Icons.Rounded.Layers,
                            color = colors.warningOrange,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_scenes_card"),
                            onClick = { onNavigate("scenes") }
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        StudioToolCard(
                            title = "Overlays",
                            subtitle = "Active scene layers",
                            icon = Icons.Rounded.Layers,
                            color = colors.secondary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_overlays_card"),
                            onClick = { onNavigate("sources") }
                        )

                        StudioToolCard(
                            title = "Settings",
                            subtitle = "RTMP, theme & audio",
                            icon = Icons.Rounded.Tune,
                            color = colors.success,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_settings_card"),
                            onClick = { onNavigate("settings") }
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        StudioToolCard(
                            title = "Audio Mixer",
                            subtitle = "Mic & game audio levels",
                            icon = Icons.Rounded.GraphicEq,
                            color = colors.primary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_audio_mixer_card"),
                            onClick = { onNavigate("audio") }
                        )

                        StudioToolCard(
                            title = "PNGTuber",
                            subtitle = "Voice-reactive avatar",
                            icon = Icons.Rounded.Face,
                            color = colors.secondary,
                            badgeText = "BETA",
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_pngtuber_card"),
                            onClick = { onNavigate("pngtuber") }
                        )
                    }
                }

                // RTMP Destination Summary Card
                item(key = "broadcast_destination") {
                    KuSectionLabel(title = "STREAM DESTINATION")
                    Spacer(modifier = Modifier.height(10.dp))

                    val configured = !selectedProfile?.rtmpUrl.isNullOrBlank()
                    val interaction = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .kuPressScale(interaction)
                            .clip(RoundedCornerShape(16.dp))
                            .background(colors.surface)
                            .border(
                                width = 1.dp,
                                color = if (configured) colors.primary.copy(alpha = 0.6f) else colors.border,
                                shape = RoundedCornerShape(16.dp)
                            )
                            .clickable(
                                interactionSource = interaction,
                                indication = ripple(),
                                onClick = { onNavigate("rtmp_config?destination=CUSTOM_RTMP") }
                            )
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.accentSoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.RssFeed,
                                    contentDescription = "Custom RTMP",
                                    tint = colors.primary
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Custom RTMP Live",
                                    color = colors.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = selectedProfile?.rtmpUrl?.ifBlank { "Tap to enter RTMP URL and Stream Key" }
                                        ?: "Tap to enter RTMP URL and Stream Key",
                                    color = colors.textMuted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = if (configured) Icons.Rounded.CheckCircle else Icons.Rounded.ChevronRight,
                            contentDescription = if (configured) "Configured" else "Configure",
                            tint = if (configured) colors.success else colors.textMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun StudioToolCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    color: Color,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    onClick: () -> Unit
) {
    val colors = KuTheme.colors
    val interaction = remember { MutableInteractionSource() }
    Card(
        modifier = modifier
            .kuPressScale(interaction)
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, colors.border, RoundedCornerShape(18.dp))
            .clickable(
                interactionSource = interaction,
                indication = ripple(),
                onClick = onClick
            ),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(color.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(imageVector = icon, contentDescription = title, tint = color, modifier = Modifier.size(22.dp))
                }
                if (!badgeText.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(colors.accentSoft)
                            .border(1.dp, colors.primary.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .testTag("studio_tool_card_badge_${title.lowercase()}")
                    ) {
                        Text(
                            text = badgeText,
                            color = colors.primary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.5.sp
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = title,
                color = colors.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = colors.textMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
