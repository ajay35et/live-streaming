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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuCtaPink
import com.example.ui.theme.KuCtaPurple
import com.example.ui.theme.KuMonoMetricStyle
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.StreamProfileEntity
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.ui.components.BottomNavBar
import com.zerolag.livestudio.ui.components.FreshTile
import com.zerolag.livestudio.ui.components.HomeDashboardSkeleton
import com.zerolag.livestudio.ui.components.KuGradientIconTile
import com.zerolag.livestudio.ui.components.KuSectionLabel
import com.zerolag.livestudio.ui.components.StudioHeader
import com.zerolag.livestudio.ui.components.TrendyHeroBroadcastIllustration
import com.zerolag.livestudio.ui.components.TrendyTile
import com.zerolag.livestudio.ui.components.freshCard
import com.zerolag.livestudio.ui.components.freshPrimaryButton
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuAccentToFreshColor
import com.zerolag.livestudio.ui.components.kuColorfulBorder
import com.zerolag.livestudio.ui.components.kuPressScale
import com.zerolag.livestudio.ui.components.kuPrimaryCtaBrush
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.softTint
import com.zerolag.livestudio.ui.components.trendyCard
import com.zerolag.livestudio.ui.components.trendyPillButton
import com.zerolag.livestudio.ui.components.trendyShortcutAccent
import com.zerolag.livestudio.ui.components.trendyShortcutPastel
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
                    val isBannerColorful = KuTheme.isColorful
                    val isBannerFresh = KuTheme.isFresh
                    val isBannerTrendy = KuTheme.isTrendy
                    val updateBannerBrush = remember(isBannerColorful, isBannerFresh, colors.liveRed, colors.freshPink) {
                        when {
                            isBannerFresh -> Brush.horizontalGradient(listOf(colors.freshPink, colors.freshPink))
                            isBannerColorful -> Brush.horizontalGradient(listOf(Color(0xFFF43F5E), Color(0xFFFB923C)))
                            else -> Brush.horizontalGradient(listOf(colors.liveRed, colors.liveRed))
                        }
                    }
                    if (isBannerTrendy) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.background)
                                .windowInsetsPadding(kuSafeScreenInsets().only(WindowInsetsSides.Horizontal))
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(CircleShape)
                                    .background(colors.trendyPink)
                                    .clickable(onClick = onUpdateBannerClick)
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                                    .testTag("home_update_available_bar"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SystemUpdate,
                                    contentDescription = updateBannerText,
                                    tint = colors.trendyAccentPink,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = updateBannerText,
                                    color = colors.trendyAccentPink,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .then(
                                    if (isBannerFresh) Modifier.background(colors.freshPink)
                                    else Modifier.background(updateBannerBrush)
                                )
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
            val isColorful = KuTheme.isColorful
            val isFresh = KuTheme.isFresh
            val isTrendy = KuTheme.isTrendy
            val primaryGradient = remember(colors.primary, colors.secondary, isColorful) {
                if (isColorful) {
                    kuPrimaryCtaBrush()
                } else {
                    Brush.horizontalGradient(listOf(colors.primary, colors.secondary))
                }
            }
            val liveBrush = remember(colors.liveRed, isColorful) {
                if (isColorful) {
                    Brush.horizontalGradient(listOf(colors.liveRed, KuAccent.CORAL_ORANGE.end))
                } else {
                    Brush.horizontalGradient(listOf(colors.liveRed, colors.liveRed))
                }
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
                    if (isTrendy) {
                        val heroBg = if (isLiveOrReconnecting) colors.trendyPink else colors.trendyGreen
                        val heroAccent = if (isLiveOrReconnecting) colors.trendyAccentPink else colors.trendyAccentGreen
                        val statusTitle = when (streamState) {
                            StreamState.LIVE -> "Broadcasting Live"
                            StreamState.PAUSED -> "Stream Paused"
                            StreamState.RECONNECTING -> "Reconnecting..."
                            StreamState.STALLED -> "Stream Stalled"
                            StreamState.CONNECTING, StreamState.PREPARING -> "Connecting..."
                            StreamState.ERROR -> "Check Connection"
                            else -> "Ready to Stream"
                        }
                        val profileRes = selectedProfile?.resolution ?: "1080p"
                        val profileFps = selectedProfile?.fps ?: 30
                        val profileBitrate = formatBitrate(selectedProfile?.videoBitrateKbps ?: 4500)
                        val buttonInteraction = remember { MutableInteractionSource() }
                        val ctaBg = when {
                            !isActionEnabled -> colors.surfaceElevated
                            isLiveOrReconnecting -> colors.trendyAccentPink
                            else -> colors.trendyPillBg
                        }
                        val ctaFg = when {
                            !isActionEnabled -> colors.textMuted
                            isLiveOrReconnecting -> Color.White
                            else -> colors.trendyPillContent
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .trendyCard(cornerRadius = 26.dp, containerColor = heroBg)
                                    .padding(20.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(9.dp)
                                                    .clip(CircleShape)
                                                    .background(heroAccent)
                                            )
                                            Text(
                                                text = statusTitle,
                                                color = colors.textPrimary,
                                                style = MaterialTheme.typography.headlineSmall,
                                                fontWeight = FontWeight.ExtraBold,
                                                letterSpacing = (-0.4).sp
                                            )
                                        }

                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (colors.isDark) colors.surfaceElevated
                                                        else Color.White.copy(alpha = 0.78f)
                                                    )
                                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                                    .testTag("home_canvas_mode_badge")
                                            ) {
                                                Text(
                                                    text = activeCanvasMode.badgeLabel,
                                                    color = colors.textPrimary,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (colors.isDark) colors.surfaceElevated
                                                        else Color.White.copy(alpha = 0.78f)
                                                    )
                                                    .clickable { onNavigate("quality") }
                                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                            ) {
                                                Text(
                                                    text = "$profileRes • ${profileFps}fps • $profileBitrate",
                                                    color = colors.textPrimary,
                                                    style = KuMonoMetricStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(8.dp))

                                    TrendyHeroBroadcastIllustration(
                                        accentColor = heroAccent,
                                        surfaceColor = if (colors.isDark) colors.surface else Color.White,
                                        modifier = Modifier.size(66.dp)
                                    )
                                }
                            }

                            // Two small pastel tiles for RTMP Setup & Video Quality
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 52.dp)
                                        .trendyCard(cornerRadius = 22.dp, containerColor = colors.trendyBlue)
                                        .clickable { onNavigate("rtmp_config?destination=CUSTOM_RTMP") }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        Icons.Rounded.Dns,
                                        contentDescription = null,
                                        tint = colors.trendyAccentBlue,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        "RTMP Setup",
                                        color = colors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 52.dp)
                                        .trendyCard(cornerRadius = 22.dp, containerColor = colors.trendyPeach)
                                        .clickable { onNavigate("quality") }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        Icons.Rounded.HighQuality,
                                        contentDescription = null,
                                        tint = colors.trendyAccentOrange,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        "Video Quality",
                                        color = colors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            // Big 58dp fully rounded dark pill Start Live button (light pill in Dark/AMOLED)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(58.dp)
                                    .kuPressScale(buttonInteraction)
                                    .trendyPillButton(containerColor = ctaBg, enabled = isActionEnabled)
                                    .clickable(
                                        enabled = isActionEnabled,
                                        interactionSource = buttonInteraction,
                                        indication = ripple(color = ctaFg),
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
                                        tint = ctaFg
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
                                        color = ctaFg,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    } else {
                        val heroCorner = if (isFresh) 20.dp else 22.dp
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (isFresh) Modifier.freshCard(cornerRadius = heroCorner)
                                    else Modifier.kuColorfulBorder(KuAccent.PURPLE_MAGENTA, cornerRadius = heroCorner)
                                ),
                            colors = CardDefaults.cardColors(containerColor = colors.surface),
                            shape = RoundedCornerShape(heroCorner)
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
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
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
                                            style = if (isFresh) {
                                                MaterialTheme.typography.headlineSmall
                                            } else {
                                                MaterialTheme.typography.titleSmall
                                            },
                                            fontWeight = if (isFresh) FontWeight.ExtraBold else FontWeight.Bold
                                        )
                                    }

                                    Column(
                                        horizontalAlignment = Alignment.End,
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(if (isFresh) 999.dp else 8.dp))
                                                .background(
                                                    when {
                                                        isFresh -> colors.surfaceElevated
                                                        activeCanvasMode == CanvasMode.VERTICAL -> colors.primary.copy(alpha = 0.18f)
                                                        else -> colors.surfaceElevated
                                                    }
                                                )
                                                .then(
                                                    if (isFresh) {
                                                        Modifier
                                                    } else {
                                                        Modifier.border(
                                                            width = 1.dp,
                                                            color = if (activeCanvasMode == CanvasMode.VERTICAL) colors.primary else colors.border,
                                                            shape = RoundedCornerShape(8.dp)
                                                        )
                                                    }
                                                )
                                                .padding(horizontal = 8.dp, vertical = 3.dp)
                                                .testTag("home_canvas_mode_badge")
                                        ) {
                                            Text(
                                                text = activeCanvasMode.badgeLabel,
                                                color = when {
                                                    isFresh && activeCanvasMode == CanvasMode.VERTICAL -> colors.freshPurple
                                                    activeCanvasMode == CanvasMode.VERTICAL -> colors.primary
                                                    else -> colors.textMuted
                                                },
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
                                                .clip(RoundedCornerShape(if (isFresh) 999.dp else 10.dp))
                                                .background(
                                                    when {
                                                        isFresh -> colors.surfaceElevated
                                                        isColorful -> KuAccent.CYAN_BLUE.softTint(colors.isDark)
                                                        else -> colors.accentSoft
                                                    }
                                                )
                                                .then(
                                                    if (!isFresh && isColorful) {
                                                        Modifier.border(
                                                            1.dp,
                                                            KuAccent.CYAN_BLUE.start.copy(alpha = 0.45f),
                                                            RoundedCornerShape(10.dp)
                                                        )
                                                    } else {
                                                        Modifier
                                                    }
                                                )
                                                .clickable { onNavigate("quality") }
                                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                text = "$profileRes • ${profileFps}fps • $profileBitrate",
                                                color = when {
                                                    isFresh -> colors.freshPurple
                                                    isColorful -> if (colors.isDark) KuAccent.CYAN_BLUE.start else KuAccent.CYAN_BLUE.end
                                                    else -> colors.onAccentSoft
                                                },
                                                style = KuMonoMetricStyle.copy(fontSize = 11.sp)
                                            )
                                        }
                                    }
                                }

                                val buttonInteraction = remember { MutableInteractionSource() }
                                val freshCtaColor = when {
                                    !isActionEnabled -> colors.surfaceElevated
                                    isLiveOrReconnecting -> colors.liveRed
                                    else -> colors.freshPink
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(54.dp)
                                        .kuPressScale(buttonInteraction)
                                        .then(
                                            when {
                                                isFresh -> Modifier.freshPrimaryButton(
                                                    color = freshCtaColor,
                                                    cornerRadius = 16.dp,
                                                    enabled = isActionEnabled
                                                )
                                                isColorful && isActionEnabled && !isLiveOrReconnecting && !KuTheme.reducedMotion ->
                                                    Modifier
                                                        .shadow(10.dp, RoundedCornerShape(15.dp), clip = false)
                                                        .clip(RoundedCornerShape(15.dp))
                                                        .background(ctaBrush)
                                                else -> Modifier
                                                    .clip(RoundedCornerShape(15.dp))
                                                    .background(ctaBrush)
                                            }
                                        )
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
                                        shape = RoundedCornerShape(if (isFresh) 50 else 12),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = if (isFresh) colors.surfaceElevated else Color.Transparent
                                        ),
                                        border = when {
                                            isFresh && !colors.isDark -> null
                                            isFresh -> androidx.compose.foundation.BorderStroke(1.dp, colors.border)
                                            isColorful -> androidx.compose.foundation.BorderStroke(
                                                1.dp,
                                                KuAccent.CYAN_BLUE.start.copy(alpha = 0.55f)
                                            )
                                            else -> ButtonDefaults.outlinedButtonBorder(enabled = true)
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Dns,
                                            contentDescription = null,
                                            tint = when {
                                                isFresh -> colors.freshBlue
                                                isColorful -> KuAccent.CYAN_BLUE.start
                                                else -> colors.primary
                                            },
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
                                        shape = RoundedCornerShape(if (isFresh) 50 else 12),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = if (isFresh) colors.surfaceElevated else Color.Transparent
                                        ),
                                        border = when {
                                            isFresh && !colors.isDark -> null
                                            isFresh -> androidx.compose.foundation.BorderStroke(1.dp, colors.border)
                                            isColorful -> androidx.compose.foundation.BorderStroke(
                                                1.dp,
                                                KuAccent.PURPLE_MAGENTA.start.copy(alpha = 0.55f)
                                            )
                                            else -> ButtonDefaults.outlinedButtonBorder(enabled = true)
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.HighQuality,
                                            contentDescription = null,
                                            tint = when {
                                                isFresh -> colors.freshOrange
                                                isColorful -> KuAccent.PURPLE_MAGENTA.start
                                                else -> colors.primary
                                            },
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
                }

                // Quick Shortcuts 2x2 Grid + 2-col Audio Mixer / PNGTuber row
                item(key = "quick_shortcuts") {
                    KuSectionLabel(title = "QUICK SHORTCUTS", accent = KuAccent.PURPLE_MAGENTA)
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
                            accent = KuAccent.PURPLE_MAGENTA,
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
                            accent = KuAccent.CORAL_ORANGE,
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
                            accent = KuAccent.CYAN_BLUE,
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
                            accent = KuAccent.EMERALD_TEAL,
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
                            accent = KuAccent.PINK_ROSE,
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
                            accent = KuAccent.AMBER_GOLD,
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
                    KuSectionLabel(title = "STREAM DESTINATION", accent = KuAccent.CYAN_BLUE)
                    Spacer(modifier = Modifier.height(10.dp))

                    val configured = !selectedProfile?.rtmpUrl.isNullOrBlank()
                    val interaction = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .kuPressScale(interaction)
                            .kuAccentCard(KuAccent.CYAN_BLUE, cornerRadius = 16.dp, selected = configured)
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
                            KuGradientIconTile(
                                icon = Icons.Rounded.RssFeed,
                                contentDescription = "Custom RTMP",
                                accent = KuAccent.CYAN_BLUE,
                                fallbackColor = colors.primary,
                                size = 40.dp,
                                iconSize = 22.dp,
                                cornerRadius = 12.dp
                            )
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
    accent: KuAccent? = null,
    onClick: () -> Unit
) {
    val colors = KuTheme.colors
    val isColorful = KuTheme.isColorful
    val resolvedAccent = accent ?: KuAccent.PURPLE_MAGENTA
    if (KuTheme.isTrendy) {
        TrendyTile(
            pastelColor = trendyShortcutPastel(title, colors),
            accentColor = trendyShortcutAccent(title, colors),
            icon = icon,
            title = title,
            subtitle = subtitle,
            onClick = onClick,
            modifier = modifier,
            badgeText = badgeText?.takeIf { it.isNotBlank() },
            badgeTag = badgeText?.takeIf { it.isNotBlank() }?.let { "studio_tool_card_badge_${title.lowercase()}" }
        )
        return
    }
    if (KuTheme.isFresh) {
        FreshTile(
            color = kuAccentToFreshColor(resolvedAccent, colors),
            icon = icon,
            title = title,
            subtitle = subtitle,
            onClick = onClick,
            modifier = modifier,
            badgeText = badgeText?.takeIf { it.isNotBlank() },
            badgeTag = badgeText?.takeIf { it.isNotBlank() }?.let { "studio_tool_card_badge_${title.lowercase()}" }
        )
        return
    }
    val interaction = remember { MutableInteractionSource() }
    Card(
        modifier = modifier
            .kuPressScale(interaction)
            .kuAccentCard(resolvedAccent, cornerRadius = 18.dp)
            .clickable(
                interactionSource = interaction,
                indication = ripple(),
                onClick = onClick
            ),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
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
                KuGradientIconTile(
                    icon = icon,
                    contentDescription = title,
                    accent = resolvedAccent,
                    fallbackColor = color,
                    size = 40.dp,
                    iconSize = 22.dp,
                    cornerRadius = 12.dp
                )
                if (!badgeText.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .then(
                                if (isColorful) {
                                    Modifier.background(
                                        Brush.horizontalGradient(listOf(KuCtaPink, KuCtaPurple))
                                    )
                                } else {
                                    Modifier
                                        .background(colors.accentSoft)
                                        .border(1.dp, colors.primary.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                }
                            )
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .testTag("studio_tool_card_badge_${title.lowercase()}")
                    ) {
                        Text(
                            text = badgeText,
                            color = if (isColorful) Color.White else colors.primary,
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
