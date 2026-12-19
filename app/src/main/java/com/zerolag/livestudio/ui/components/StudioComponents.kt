package com.zerolag.livestudio.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuCtaPink
import com.example.ui.theme.KuCtaPurple
import com.example.ui.theme.KuMonoMetricStyle
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.StreamState

@Immutable
private data class BottomNavItem(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private val BOTTOM_NAV_ITEMS = listOf(
    BottomNavItem("home", "Home", Icons.Rounded.Home),
    BottomNavItem("studio", "Studio", Icons.Rounded.Videocam),
    BottomNavItem("live", "Live", Icons.Rounded.Sensors),
    BottomNavItem("settings", "Settings", Icons.Rounded.Settings)
)

fun Modifier.kuPressScale(
    interactionSource: MutableInteractionSource? = null,
    pressedScale: Float = 0.97f
): Modifier = composed {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val isPressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) pressedScale else 1f,
        animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
        label = "ku_press_scale"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
fun KuBrandMark(
    size: Dp = 38.dp,
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    val isColorful = KuTheme.isColorful
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val gradient = remember(colors.primary, colors.secondary, colors.freshPurple, colors.trendyPillBg, isColorful, isFresh, isTrendy) {
        when {
            isTrendy -> Brush.linearGradient(listOf(colors.trendyPillBg, colors.trendyPillBg))
            isFresh -> Brush.linearGradient(listOf(colors.freshPurple, colors.freshPurple))
            isColorful -> Brush.linearGradient(listOf(KuCtaPink, KuCtaPurple))
            else -> Brush.linearGradient(listOf(colors.secondary, colors.primary))
        }
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(if (isTrendy) size * 0.34f else size * 0.29f))
            .background(gradient),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.PlayArrow,
            contentDescription = "KU LIVE Logo",
            tint = if (isTrendy) colors.trendyPillContent else Color.White,
            modifier = Modifier.size(size * 0.6f)
        )
    }
}

@Composable
fun KuSectionLabel(
    title: String,
    modifier: Modifier = Modifier,
    accent: KuAccent? = null
) {
    val colors = KuTheme.colors
    val isColorful = KuTheme.isColorful
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    when {
        isTrendy -> {
            Text(
                text = title,
                color = colors.textMuted,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.0.sp,
                modifier = modifier
            )
        }
        isFresh -> {
            Row(
                modifier = modifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (accent != null) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(14.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(kuAccentToFreshColor(accent, colors))
                    )
                }
                Text(
                    text = title,
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.8.sp
                )
            }
        }
        isColorful && accent != null -> {
            Row(
                modifier = modifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height(14.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(rememberKuAccentBrush(accent))
                )
                Text(
                    text = title,
                    color = accent.start,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.8.sp
                )
            }
        }
        else -> {
            Text(
                text = title,
                color = colors.textMuted,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                modifier = modifier
            )
        }
    }
}

val LocalKuTestWindowInsets = androidx.compose.runtime.staticCompositionLocalOf<WindowInsets?> { null }

@Composable
fun kuSafeScreenInsets(): WindowInsets =
    LocalKuTestWindowInsets.current ?: WindowInsets.systemBars.union(WindowInsets.displayCutout)

@Composable
fun kuTopBarInsets(): WindowInsets =
    kuSafeScreenInsets().only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)

@Composable
fun kuBottomBarInsets(): WindowInsets =
    kuSafeScreenInsets().only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)

@Composable
fun BottomNavBar(
    currentRoute: String,
    onNavigate: (String) -> Unit
) {
    val colors = KuTheme.colors
    val isColorful = KuTheme.isColorful
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    if (isTrendy) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surface)
        ) {
            HorizontalDivider(thickness = 1.dp, color = colors.border)
            NavigationBar(
                containerColor = colors.surface,
                tonalElevation = 0.dp,
                windowInsets = kuBottomBarInsets(),
                modifier = Modifier.testTag("bottom_nav_bar")
            ) {
                BOTTOM_NAV_ITEMS.forEach { (route, label, icon) ->
                    val isSelected = currentRoute == route
                    NavigationBarItem(
                        selected = isSelected,
                        onClick = {
                            if (!isSelected) {
                                onNavigate(route)
                            }
                        },
                        icon = {
                            Icon(
                                imageVector = icon,
                                contentDescription = label
                            )
                        },
                        label = {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = colors.textPrimary,
                            selectedTextColor = colors.textPrimary,
                            unselectedIconColor = colors.textMuted,
                            unselectedTextColor = colors.textMuted,
                            indicatorColor = colors.trendyGreen
                        )
                    )
                }
            }
        }
        return
    }
    if (isFresh) {
        val barShape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Transparent)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .then(
                        if (!colors.isDark) {
                            Modifier.shadow(
                                elevation = 14.dp,
                                shape = barShape,
                                clip = false,
                                spotColor = colors.freshPurple.copy(alpha = 0.16f),
                                ambientColor = colors.freshPurple.copy(alpha = 0.10f)
                            )
                        } else {
                            Modifier
                        }
                    )
                    .then(
                        if (colors.isDark) {
                            Modifier.border(1.dp, colors.border, barShape)
                        } else {
                            Modifier
                        }
                    )
                    .testTag("bottom_nav_bar"),
                shape = barShape,
                color = colors.surface
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(kuBottomBarInsets())
                        .heightIn(min = 80.dp)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BOTTOM_NAV_ITEMS.forEach { (route, label, icon) ->
                        val isSelected = currentRoute == route
                        if (route == "live") {
                            // Reserve slot width in the bar while raised pink circle floats cleanly above
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .clickable { if (!isSelected) onNavigate(route) }
                                    .padding(top = 34.dp, bottom = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = label,
                                    color = if (isSelected) colors.freshPink else colors.textMuted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            val itemColor = if (isSelected) colors.freshPurple else colors.textMuted
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { if (!isSelected) onNavigate(route) }
                                    .padding(vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = label,
                                    tint = itemColor,
                                    modifier = Modifier.size(24.dp)
                                )
                                Text(
                                    text = label,
                                    color = itemColor,
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Raised 56dp round freshPink Live button lifted above the bar
            val liveIndex = BOTTOM_NAV_ITEMS.indexOfFirst { it.route == "live" }
            val liveSelected = currentRoute == "live"
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(kuBottomBarInsets())
                    .padding(horizontal = 8.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                BOTTOM_NAV_ITEMS.forEachIndexed { idx, item ->
                    if (idx == liveIndex) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .offset(y = (-24).dp),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(66.dp)
                                    .clip(CircleShape)
                                    .background(colors.background),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .then(
                                            if (!colors.isDark) {
                                                Modifier.shadow(
                                                    elevation = 10.dp,
                                                    shape = CircleShape,
                                                    clip = false,
                                                    spotColor = colors.freshPink.copy(alpha = 0.45f),
                                                    ambientColor = colors.freshPink.copy(alpha = 0.28f)
                                                )
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .clip(CircleShape)
                                        .background(colors.freshPink)
                                        .clickable { if (!liveSelected) onNavigate(item.route) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = item.label,
                                        tint = Color.White,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
    ) {
        if (isColorful) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.5.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                KuCtaPurple.copy(alpha = 0.5f),
                                KuCtaPink.copy(alpha = 0.5f),
                                Color(0xFF14B8A6).copy(alpha = 0.5f)
                            )
                        )
                    )
            )
        } else {
            HorizontalDivider(thickness = 1.dp, color = colors.border.copy(alpha = 0.7f))
        }
        NavigationBar(
            containerColor = colors.surface,
            tonalElevation = 0.dp,
            windowInsets = kuBottomBarInsets(),
            modifier = Modifier.testTag("bottom_nav_bar")
        ) {
            BOTTOM_NAV_ITEMS.forEach { (route, label, icon) ->
                val isSelected = currentRoute == route
                val unselectedColor = if (isColorful) {
                    when (route) {
                        "studio" -> Color(0xFFFF6B6B)
                        "live" -> Color(0xFF14B8A6)
                        "settings" -> Color(0xFFF59E0B)
                        else -> colors.textMuted
                    }
                } else {
                    colors.textMuted
                }
                NavigationBarItem(
                    selected = isSelected,
                    onClick = {
                        if (!isSelected) {
                            onNavigate(route)
                        }
                    },
                    icon = {
                        Icon(
                            imageVector = icon,
                            contentDescription = label
                        )
                    },
                    label = {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = colors.primary,
                        selectedTextColor = colors.primary,
                        unselectedIconColor = unselectedColor,
                        unselectedTextColor = colors.textMuted,
                        indicatorColor = colors.accentSoft
                    )
                )
            }
        }
    }
}

@Composable
fun StudioHeader(
    streamState: StreamState = StreamState.IDLE,
    @Suppress("UNUSED_PARAMETER") onProfileClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {}
) {
    val colors = KuTheme.colors
    val reducedMotion = KuTheme.reducedMotion
    val isLive = streamState == StreamState.LIVE
    val statusColor by animateColorAsState(
        targetValue = when (streamState) {
            StreamState.LIVE -> colors.liveRed
            StreamState.CONNECTING, StreamState.PREPARING, StreamState.RECONNECTING,
            StreamState.STALLED, StreamState.PAUSED, StreamState.ERROR -> colors.warningOrange
            else -> colors.success
        },
        animationSpec = tween(200),
        label = "header_status_color"
    )

    val liveDotAlpha = if (isLive && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "live_dot_pulse")
        val anim by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.35f,
            animationSpec = infiniteRepeatable(
                animation = tween(750, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "live_dot_alpha"
        )
        anim
    } else {
        1f
    }

    val statusText = when (streamState) {
        StreamState.LIVE -> "LIVE"
        StreamState.PAUSED -> "PAUSED"
        StreamState.RECONNECTING -> "RECONNECT"
        StreamState.STALLED -> "STALLED"
        StreamState.CONNECTING, StreamState.PREPARING -> "STARTING"
        StreamState.ERROR -> "CHECK"
        StreamState.IDLE, StreamState.ENDING -> "READY"
    }

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.background)
            .windowInsetsPadding(kuTopBarInsets())
            .testTag("studio_header_container")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            KuBrandMark(size = 38.dp)

            Column {
                Text(
                    text = "KU LIVE",
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.6.sp
                )
                Text(
                    text = "Broadcast Studio",
                    color = colors.textMuted,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val freshChipBg = when {
                isLive -> colors.freshPink.copy(alpha = 0.14f)
                streamState == StreamState.IDLE || streamState == StreamState.ENDING -> colors.freshGreen.copy(alpha = 0.14f)
                else -> colors.freshOrange.copy(alpha = 0.16f)
            }
            val freshChipText = when {
                isLive -> colors.freshPink
                streamState == StreamState.IDLE || streamState == StreamState.ENDING -> colors.freshGreen
                else -> colors.freshOrange
            }
            val trendyChipBg = when {
                isLive -> colors.trendyPink
                streamState == StreamState.IDLE || streamState == StreamState.ENDING -> colors.trendyGreen
                else -> colors.trendyPeach
            }
            val trendyChipText = when {
                isLive -> colors.trendyAccentPink
                streamState == StreamState.IDLE || streamState == StreamState.ENDING -> colors.trendyAccentGreen
                else -> colors.trendyAccentOrange
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        when {
                            isTrendy -> trendyChipBg
                            isFresh -> freshChipBg
                            isLive -> colors.liveRed.copy(alpha = 0.14f)
                            else -> colors.surface
                        }
                    )
                    .then(
                        if (isFresh || isTrendy) {
                            Modifier
                        } else {
                            Modifier.border(
                                width = 1.dp,
                                color = if (isLive) colors.liveRed.copy(alpha = 0.55f) else colors.border,
                                shape = RoundedCornerShape(20.dp)
                            )
                        }
                    )
                    .padding(horizontal = if (isTrendy) 12.dp else 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .graphicsLayer { alpha = liveDotAlpha }
                        .background(if (isTrendy) trendyChipText else statusColor)
                )
                Text(
                    text = statusText,
                    color = when {
                        isTrendy -> trendyChipText
                        isFresh -> freshChipText
                        isLive -> colors.liveRed
                        else -> colors.textPrimary
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            IconButton(
                onClick = onSettingsClick,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .then(
                        when {
                            isTrendy -> Modifier.trendyCard(cornerRadius = 50.dp)
                            isFresh -> Modifier.freshCard(cornerRadius = 50.dp)
                            else -> Modifier
                                .clip(CircleShape)
                                .background(colors.surface)
                                .then(
                                    if (KuTheme.isColorful) {
                                        Modifier.kuColorfulBorder(KuAccent.AMBER_GOLD, cornerRadius = 50.dp)
                                    } else {
                                        Modifier.border(1.dp, colors.border, CircleShape)
                                    }
                                )
                        }
                    )
                    .testTag("header_settings_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Settings",
                    tint = when {
                        isTrendy -> colors.textPrimary
                        isFresh -> colors.freshPurple
                        KuTheme.isColorful -> KuAccent.AMBER_GOLD.start
                        else -> colors.textPrimary
                    },
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
    }
}

@Composable
fun AudioLevelMeter(
    level: Float,
    label: String,
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    val animatedLevel by animateFloatAsState(
        targetValue = level.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 90),
        label = "audio_level"
    )
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                color = colors.textMuted,
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = "${(animatedLevel * 100).toInt()}%",
                color = colors.textPrimary,
                style = KuMonoMetricStyle.copy(fontSize = 12.sp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        val isFresh = KuTheme.isFresh
        val isTrendy = KuTheme.isTrendy
        if (isTrendy) {
            val barColor = when {
                animatedLevel > 0.85f -> colors.trendyAccentPink
                label.contains("Mic", ignoreCase = true) -> colors.trendyAccentPink
                label.contains("Game", ignoreCase = true) || label.contains("System", ignoreCase = true) -> colors.trendyAccentBlue
                else -> colors.trendyAccentGreen
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceElevated)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(animatedLevel)
                        .clip(CircleShape)
                        .background(barColor)
                )
            }
        } else if (isFresh) {
            val segments = 10
            val accentColor = if (label.contains("Mic", ignoreCase = true)) colors.freshPink else colors.freshBlue
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                for (i in 0 until segments) {
                    val threshold = (i + 1).toFloat() / segments.toFloat()
                    val lit = animatedLevel >= threshold - (0.5f / segments.toFloat()) && animatedLevel > 0.01f
                    val segColor = when {
                        !lit -> colors.surfaceElevated
                        threshold > 0.85f -> colors.liveRed
                        threshold > 0.72f -> colors.freshOrange
                        else -> accentColor
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(4.dp))
                            .background(segColor)
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.surfaceElevated)
            ) {
                val isColorful = KuTheme.isColorful
                val meterBrush = remember(colors.primary, colors.warningOrange, animatedLevel, isColorful) {
                    if (isColorful) {
                        Brush.horizontalGradient(
                            listOf(
                                Color(0xFF10B981),
                                Color(0xFF84CC16),
                                Color(0xFFF59E0B),
                                Color(0xFFEF4444)
                            )
                        )
                    } else {
                        val solid = if (animatedLevel > 0.85f) colors.warningOrange else colors.primary
                        Brush.horizontalGradient(listOf(solid, solid))
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(animatedLevel)
                        .clip(RoundedCornerShape(4.dp))
                        .background(meterBrush)
                )
            }
        }
    }
}
