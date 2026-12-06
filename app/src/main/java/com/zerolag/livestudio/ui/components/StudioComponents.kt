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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val gradient = remember(colors.primary, colors.secondary) {
        Brush.linearGradient(listOf(colors.secondary, colors.primary))
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.29f))
            .background(gradient),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.PlayArrow,
            contentDescription = "KU LIVE Logo",
            tint = Color.White,
            modifier = Modifier.size(size * 0.6f)
        )
    }
}

@Composable
fun KuSectionLabel(
    title: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = title,
        color = KuTheme.colors.textMuted,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        modifier = modifier
    )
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
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
    ) {
        HorizontalDivider(thickness = 1.dp, color = colors.border.copy(alpha = 0.7f))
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
                        selectedIconColor = colors.primary,
                        selectedTextColor = colors.primary,
                        unselectedIconColor = colors.textMuted,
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
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (isLive) colors.liveRed.copy(alpha = 0.14f) else colors.surface)
                    .border(
                        width = 1.dp,
                        color = if (isLive) colors.liveRed.copy(alpha = 0.55f) else colors.border,
                        shape = RoundedCornerShape(20.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .graphicsLayer { alpha = liveDotAlpha }
                        .background(statusColor)
                )
                Text(
                    text = statusText,
                    color = if (isLive) colors.liveRed else colors.textPrimary,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            IconButton(
                onClick = onSettingsClick,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(CircleShape)
                    .background(colors.surface)
                    .border(1.dp, colors.border, CircleShape)
                    .testTag("header_settings_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Settings",
                    tint = colors.textPrimary,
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
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(colors.surfaceElevated)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(animatedLevel)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (animatedLevel > 0.85f) colors.warningOrange else colors.primary)
            )
        }
    }
}
