package com.zerolag.livestudio.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuColors
import com.example.ui.theme.KuTheme

fun kuAccentToTrendyPastel(accent: KuAccent, colors: KuColors): Color = when (accent) {
    KuAccent.PURPLE_MAGENTA -> colors.trendyLilac
    KuAccent.CORAL_ORANGE -> colors.trendyPeach
    KuAccent.CYAN_BLUE -> colors.trendyBlue
    KuAccent.EMERALD_TEAL -> colors.trendyMint
    KuAccent.PINK_ROSE -> colors.trendyPink
    KuAccent.AMBER_GOLD -> colors.trendyYellow
}

fun kuAccentToTrendyAccent(accent: KuAccent, colors: KuColors): Color = when (accent) {
    KuAccent.PURPLE_MAGENTA -> colors.trendyAccentPurple
    KuAccent.CORAL_ORANGE -> colors.trendyAccentOrange
    KuAccent.CYAN_BLUE -> colors.trendyAccentBlue
    KuAccent.EMERALD_TEAL -> colors.trendyAccentGreen
    KuAccent.PINK_ROSE -> colors.trendyAccentPink
    KuAccent.AMBER_GOLD -> colors.trendyAccentOrange
}

fun trendyShortcutPastel(title: String, colors: KuColors): Color = when {
    title.contains("Studio", ignoreCase = true) -> colors.trendyPeach
    title.contains("Scene", ignoreCase = true) -> colors.trendyBlue
    title.contains("Overlay", ignoreCase = true) -> colors.trendyPink
    title.contains("Setting", ignoreCase = true) -> colors.trendyMint
    title.contains("Audio", ignoreCase = true) || title.contains("Mixer", ignoreCase = true) -> colors.trendyYellow
    title.contains("PNG", ignoreCase = true) || title.contains("Tuber", ignoreCase = true) -> colors.trendyLilac
    else -> colors.trendyGreen
}

fun trendyShortcutAccent(title: String, colors: KuColors): Color = when {
    title.contains("Studio", ignoreCase = true) -> colors.trendyAccentOrange
    title.contains("Scene", ignoreCase = true) -> colors.trendyAccentBlue
    title.contains("Overlay", ignoreCase = true) -> colors.trendyAccentPink
    title.contains("Setting", ignoreCase = true) -> colors.trendyAccentGreen
    title.contains("Audio", ignoreCase = true) || title.contains("Mixer", ignoreCase = true) -> colors.trendyAccentOrange
    title.contains("PNG", ignoreCase = true) || title.contains("Tuber", ignoreCase = true) -> colors.trendyAccentPurple
    else -> colors.trendyAccentGreen
}

fun Modifier.trendyCard(
    cornerRadius: Dp = 26.dp,
    containerColor: Color? = null,
    selected: Boolean = false,
    selectedBorderColor: Color? = null
): Modifier = composed {
    val colors = KuTheme.colors
    val shape = RoundedCornerShape(cornerRadius)
    val bg = containerColor ?: colors.surface
    val borderWidth = when {
        selected -> 1.5.dp
        colors.isDark -> 1.dp
        else -> 0.dp
    }
    val borderColor = when {
        selected -> selectedBorderColor ?: colors.trendyAccentGreen
        colors.isDark -> colors.border.copy(alpha = 0.7f)
        else -> Color.Transparent
    }
    this
        .clip(shape)
        .background(bg)
        .then(
            if (borderWidth > 0.dp) {
                Modifier.border(width = borderWidth, color = borderColor, shape = shape)
            } else {
                Modifier
            }
        )
}

fun Modifier.trendyPillButton(
    containerColor: Color,
    cornerRadius: Dp = 999.dp,
    enabled: Boolean = true
): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    val bg = if (enabled) containerColor else containerColor.copy(alpha = 0.45f)
    return this
        .clip(shape)
        .background(bg)
}

@Composable
fun trendySwitchColors(): SwitchColors {
    val colors = KuTheme.colors
    return SwitchDefaults.colors(
        checkedThumbColor = if (colors.isDark) colors.background else Color.White,
        checkedTrackColor = colors.trendyAccentGreen,
        checkedBorderColor = Color.Transparent,
        uncheckedThumbColor = colors.textMuted,
        uncheckedTrackColor = colors.surfaceElevated,
        uncheckedBorderColor = colors.border
    )
}

@Composable
fun TrendyScreenHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    backButtonTag: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    titleContent: (@Composable () -> Unit)? = null
) {
    val colors = KuTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.background)
            .windowInsetsPadding(kuTopBarInsets())
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .background(colors.surface)
                        .then(
                            if (colors.isDark) Modifier.border(1.dp, colors.border, CircleShape)
                            else Modifier
                        )
                        .then(if (backButtonTag != null) Modifier.testTag(backButtonTag) else Modifier)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(4.dp))
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
            ) {
                if (titleContent != null) {
                    titleContent()
                } else {
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 22.sp,
                        letterSpacing = (-0.3).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = actions
            )
        }
    }
}

@Composable
fun TrendyTile(
    pastelColor: Color,
    accentColor: Color,
    @Suppress("UNUSED_PARAMETER") icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    badgeTag: String? = null
) {
    val colors = KuTheme.colors
    Box(
        modifier = modifier
            .height(142.dp)
            .trendyCard(cornerRadius = 26.dp, containerColor = pastelColor)
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        // Small flat vector illustration anchored at bottom-right
        TrendyShortcutIllustration(
            title = title,
            accentColor = accentColor,
            surfaceColor = if (colors.isDark) colors.surfaceElevated else Color.White.copy(alpha = 0.86f),
            modifier = Modifier
                .size(56.dp)
                .align(Alignment.BottomEnd)
        )

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.2).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = subtitle,
                        color = colors.textMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 36.dp)
                    )
                }

                if (badgeText != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(accentColor.copy(alpha = if (colors.isDark) 0.24f else 0.16f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                            .then(if (badgeTag != null) Modifier.testTag(badgeTag) else Modifier)
                    ) {
                        Text(
                            text = badgeText,
                            color = accentColor,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.5.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun TrendyHeroBroadcastIllustration(
    accentColor: Color,
    surfaceColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        // Soft backdrop circle
        drawCircle(
            color = accentColor.copy(alpha = 0.16f),
            radius = w * 0.44f,
            center = Offset(w * 0.56f, h * 0.50f)
        )

        // Broadcast arcs
        val waveStroke = Stroke(width = w * 0.055f, cap = StrokeCap.Round)
        drawArc(
            color = accentColor.copy(alpha = 0.55f),
            startAngle = -40f,
            sweepAngle = 80f,
            useCenter = false,
            topLeft = Offset(w * 0.56f, h * 0.16f),
            size = Size(w * 0.36f, h * 0.68f),
            style = waveStroke
        )
        drawArc(
            color = accentColor.copy(alpha = 0.32f),
            startAngle = -44f,
            sweepAngle = 88f,
            useCenter = false,
            topLeft = Offset(w * 0.48f, h * 0.06f),
            size = Size(w * 0.48f, h * 0.88f),
            style = Stroke(width = w * 0.045f, cap = StrokeCap.Round)
        )

        // Minimal camera body
        drawRoundRect(
            color = surfaceColor,
            topLeft = Offset(w * 0.10f, h * 0.28f),
            size = Size(w * 0.50f, h * 0.44f),
            cornerRadius = CornerRadius(w * 0.11f, w * 0.11f)
        )
        drawRoundRect(
            color = accentColor,
            topLeft = Offset(w * 0.22f, h * 0.38f),
            size = Size(w * 0.24f, h * 0.24f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f)
        )
        drawCircle(
            color = surfaceColor,
            radius = w * 0.05f,
            center = Offset(w * 0.34f, h * 0.50f)
        )

        // Camera lens wing
        val wing = Path().apply {
            moveTo(w * 0.59f, h * 0.40f)
            lineTo(w * 0.74f, h * 0.31f)
            lineTo(w * 0.74f, h * 0.69f)
            lineTo(w * 0.59f, h * 0.60f)
            close()
        }
        drawPath(path = wing, color = accentColor)
    }
}

@Composable
fun TrendyShortcutIllustration(
    title: String,
    accentColor: Color,
    surfaceColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        when {
            title.contains("Studio", ignoreCase = true) -> {
                // Flat camera card + play triangle
                drawCircle(
                    color = accentColor.copy(alpha = 0.14f),
                    radius = w * 0.44f,
                    center = Offset(w * 0.55f, h * 0.55f)
                )
                drawRoundRect(
                    color = surfaceColor,
                    topLeft = Offset(w * 0.12f, h * 0.28f),
                    size = Size(w * 0.58f, h * 0.48f),
                    cornerRadius = CornerRadius(w * 0.14f, w * 0.14f)
                )
                val lens = Path().apply {
                    moveTo(w * 0.70f, h * 0.42f)
                    lineTo(w * 0.90f, h * 0.31f)
                    lineTo(w * 0.90f, h * 0.73f)
                    lineTo(w * 0.70f, h * 0.62f)
                    close()
                }
                drawPath(path = lens, color = accentColor)
                drawCircle(
                    color = accentColor,
                    radius = w * 0.12f,
                    center = Offset(w * 0.41f, h * 0.52f)
                )
            }
            title.contains("Scene", ignoreCase = true) -> {
                // Overlapping flat scene frames
                drawRoundRect(
                    color = accentColor.copy(alpha = 0.28f),
                    topLeft = Offset(w * 0.26f, h * 0.18f),
                    size = Size(w * 0.60f, h * 0.46f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f)
                )
                drawRoundRect(
                    color = surfaceColor,
                    topLeft = Offset(w * 0.12f, h * 0.34f),
                    size = Size(w * 0.64f, h * 0.50f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f)
                )
                drawRoundRect(
                    color = accentColor,
                    topLeft = Offset(w * 0.22f, h * 0.46f),
                    size = Size(w * 0.26f, h * 0.22f),
                    cornerRadius = CornerRadius(w * 0.06f, w * 0.06f)
                )
                drawCircle(
                    color = accentColor.copy(alpha = 0.45f),
                    radius = w * 0.08f,
                    center = Offset(w * 0.60f, h * 0.57f)
                )
            }
            title.contains("Overlay", ignoreCase = true) -> {
                // Stacked layer diamonds/cards + sparkle dot
                drawRoundRect(
                    color = accentColor.copy(alpha = 0.26f),
                    topLeft = Offset(w * 0.22f, h * 0.48f),
                    size = Size(w * 0.64f, h * 0.30f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f)
                )
                drawRoundRect(
                    color = surfaceColor,
                    topLeft = Offset(w * 0.12f, h * 0.28f),
                    size = Size(w * 0.64f, h * 0.34f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f)
                )
                drawCircle(
                    color = accentColor,
                    radius = w * 0.10f,
                    center = Offset(w * 0.72f, h * 0.26f)
                )
                drawCircle(
                    color = accentColor.copy(alpha = 0.45f),
                    radius = w * 0.055f,
                    center = Offset(w * 0.32f, h * 0.45f)
                )
            }
            title.contains("Setting", ignoreCase = true) -> {
                // Clean flat sliders card
                drawRoundRect(
                    color = surfaceColor,
                    topLeft = Offset(w * 0.14f, h * 0.20f),
                    size = Size(w * 0.72f, h * 0.64f),
                    cornerRadius = CornerRadius(w * 0.16f, w * 0.16f)
                )
                val barX = w * 0.26f
                val barW = w * 0.48f
                drawRoundRect(
                    color = accentColor.copy(alpha = 0.25f),
                    topLeft = Offset(barX, h * 0.38f),
                    size = Size(barW, h * 0.09f),
                    cornerRadius = CornerRadius(w * 0.05f, w * 0.05f)
                )
                drawCircle(
                    color = accentColor,
                    radius = w * 0.08f,
                    center = Offset(w * 0.60f, h * 0.425f)
                )
                drawRoundRect(
                    color = accentColor.copy(alpha = 0.25f),
                    topLeft = Offset(barX, h * 0.60f),
                    size = Size(barW, h * 0.09f),
                    cornerRadius = CornerRadius(w * 0.05f, w * 0.05f)
                )
                drawCircle(
                    color = accentColor,
                    radius = w * 0.08f,
                    center = Offset(w * 0.38f, h * 0.645f)
                )
            }
            title.contains("Audio", ignoreCase = true) || title.contains("Mixer", ignoreCase = true) -> {
                // Flat equalizer bars
                drawCircle(
                    color = surfaceColor,
                    radius = w * 0.40f,
                    center = Offset(w * 0.54f, h * 0.54f)
                )
                val barWidth = w * 0.11f
                val heights = listOf(0.26f, 0.48f, 0.34f, 0.52f)
                val xs = listOf(0.26f, 0.41f, 0.56f, 0.71f)
                heights.forEachIndexed { i, hf ->
                    drawRoundRect(
                        color = if (i % 2 == 1) accentColor else accentColor.copy(alpha = 0.48f),
                        topLeft = Offset(w * xs[i], h * (0.78f - hf)),
                        size = Size(barWidth, h * hf),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                    )
                }
            }
            else -> {
                // PNGTuber flat avatar circle + ears/headset accent
                drawCircle(
                    color = accentColor.copy(alpha = 0.22f),
                    radius = w * 0.38f,
                    center = Offset(w * 0.54f, h * 0.52f)
                )
                drawCircle(
                    color = surfaceColor,
                    radius = w * 0.28f,
                    center = Offset(w * 0.54f, h * 0.50f)
                )
                drawCircle(
                    color = accentColor,
                    radius = w * 0.055f,
                    center = Offset(w * 0.45f, h * 0.48f)
                )
                drawCircle(
                    color = accentColor,
                    radius = w * 0.055f,
                    center = Offset(w * 0.63f, h * 0.48f)
                )
                drawArc(
                    color = accentColor,
                    startAngle = 20f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(w * 0.44f, h * 0.54f),
                    size = Size(w * 0.20f, h * 0.12f),
                    style = Stroke(width = w * 0.045f, cap = StrokeCap.Round)
                )
            }
        }
    }
}
