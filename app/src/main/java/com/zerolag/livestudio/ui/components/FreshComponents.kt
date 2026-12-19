package com.zerolag.livestudio.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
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

fun kuAccentToFreshColor(accent: KuAccent, colors: KuColors): Color = when (accent) {
    KuAccent.PURPLE_MAGENTA -> colors.freshPurple
    KuAccent.CORAL_ORANGE -> colors.freshOrange
    KuAccent.CYAN_BLUE -> colors.freshBlue
    KuAccent.EMERALD_TEAL -> colors.freshGreen
    KuAccent.PINK_ROSE -> colors.freshPink
    KuAccent.AMBER_GOLD -> colors.freshYellow
}

fun Modifier.freshCard(
    cornerRadius: Dp = 20.dp,
    selected: Boolean = false,
    selectedBorderColor: Color? = null
): Modifier = composed {
    val colors = KuTheme.colors
    val shape = RoundedCornerShape(cornerRadius)
    val shadowMod = if (!colors.isDark) {
        Modifier.shadow(
            elevation = if (selected) 12.dp else 8.dp,
            shape = shape,
            clip = false,
            spotColor = colors.freshPurple.copy(alpha = 0.18f),
            ambientColor = colors.freshPurple.copy(alpha = 0.12f)
        )
    } else {
        Modifier
    }
    val borderWidth = if (selected) 2.dp else if (colors.isDark) 1.dp else 0.dp
    val borderColor = when {
        selected -> selectedBorderColor ?: colors.freshPurple
        colors.isDark -> colors.border
        else -> Color.Transparent
    }
    val bg = if (selected && !colors.isDark) {
        colors.surface
    } else {
        colors.surface
    }
    this
        .then(shadowMod)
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

fun Modifier.freshPrimaryButton(
    color: Color,
    cornerRadius: Dp = 16.dp,
    enabled: Boolean = true
): Modifier = composed {
    val colors = KuTheme.colors
    val shape = RoundedCornerShape(cornerRadius)
    val bg = if (enabled) color else color.copy(alpha = 0.50f)
    val shadowMod = if (enabled && !colors.isDark) {
        Modifier.shadow(
            elevation = 10.dp,
            shape = shape,
            clip = false,
            spotColor = color.copy(alpha = 0.42f),
            ambientColor = color.copy(alpha = 0.24f)
        )
    } else {
        Modifier
    }
    this
        .then(shadowMod)
        .clip(shape)
        .background(bg)
}

@Composable
fun freshSwitchColors(): SwitchColors {
    val colors = KuTheme.colors
    return SwitchDefaults.colors(
        checkedThumbColor = Color.White,
        checkedTrackColor = colors.freshGreen,
        checkedBorderColor = Color.Transparent,
        uncheckedThumbColor = Color.White,
        uncheckedTrackColor = colors.border,
        uncheckedBorderColor = Color.Transparent
    )
}

@Composable
fun KuSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    when {
        KuTheme.isFresh -> Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = freshSwitchColors(),
            modifier = modifier
        )
        KuTheme.isTrendy -> Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = trendySwitchColors(),
            modifier = modifier
        )
        else -> Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = modifier
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KuStyledSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    accentColor: Color = KuTheme.colors.freshPurple,
    defaultActiveTrackColor: Color = KuTheme.colors.primary,
    defaultThumbColor: Color = KuTheme.colors.primary
) {
    val colors = KuTheme.colors
    if (KuTheme.isFresh || KuTheme.isTrendy) {
        val isTrendy = KuTheme.isTrendy
        val resolvedAccent = if (isTrendy && accentColor == colors.freshPurple) colors.trendyPillBg else accentColor
        val interactionSource = remember { MutableInteractionSource() }
        Slider(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            interactionSource = interactionSource,
            thumb = {
                if (isTrendy) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(if (enabled) resolvedAccent else resolvedAccent.copy(alpha = 0.45f))
                            .border(3.dp, colors.surface, CircleShape)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .shadow(
                                elevation = if (colors.isDark) 0.dp else 4.dp,
                                shape = CircleShape,
                                clip = false,
                                spotColor = accentColor.copy(alpha = 0.35f)
                            )
                            .clip(CircleShape)
                            .background(Color.White)
                            .border(5.dp, if (enabled) accentColor else accentColor.copy(alpha = 0.45f), CircleShape)
                    )
                }
            },
            track = { sliderState ->
                val span = (sliderState.valueRange.endInclusive - sliderState.valueRange.start).coerceAtLeast(1e-5f)
                val fraction = ((sliderState.value - sliderState.valueRange.start) / span).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceElevated)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(if (enabled) resolvedAccent else resolvedAccent.copy(alpha = 0.45f))
                    )
                }
            },
            modifier = modifier
        )
    } else {
        Slider(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            colors = SliderDefaults.colors(
                thumbColor = defaultThumbColor,
                activeTrackColor = defaultActiveTrackColor,
                inactiveTrackColor = colors.surfaceElevated
            ),
            modifier = modifier
        )
    }
}

@Composable
fun FreshScreenHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    backButtonTag: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    titleContent: (@Composable () -> Unit)? = null
) {
    val colors = KuTheme.colors
    val headerBg = colors.freshHeaderPurple
    val yellowCircle = colors.freshYellow
    val softCircle = colors.freshPurpleSoft
    val shape = RoundedCornerShape(bottomStart = 34.dp, bottomEnd = 34.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (!colors.isDark) {
                    Modifier.shadow(
                        elevation = 10.dp,
                        shape = shape,
                        clip = false,
                        spotColor = colors.freshPurple.copy(alpha = 0.24f),
                        ambientColor = colors.freshPurple.copy(alpha = 0.14f)
                    )
                } else {
                    Modifier
                }
            )
            .clip(shape)
            .background(headerBg)
            .drawBehind {
                // Decorative circles only (never intercept touches)
                drawCircle(
                    color = yellowCircle.copy(alpha = if (colors.isDark) 0.85f else 0.95f),
                    radius = 65.dp.toPx(),
                    center = Offset(size.width - 22.dp.toPx(), 16.dp.toPx())
                )
                drawCircle(
                    color = softCircle.copy(alpha = 0.80f),
                    radius = 30.dp.toPx(),
                    center = Offset(size.width - 104.dp.toPx(), 24.dp.toPx())
                )
            }
            .windowInsetsPadding(kuTopBarInsets())
            .padding(horizontal = 8.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .then(if (backButtonTag != null) Modifier.testTag(backButtonTag) else Modifier)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(12.dp))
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
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 20.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                content = actions
            )
        }
    }
}

@Composable
fun FreshTile(
    color: Color,
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    badgeTag: String? = null
) {
    val colors = KuTheme.colors
    val shape = RoundedCornerShape(22.dp)
    val shadowMod = if (!colors.isDark) {
        Modifier.shadow(
            elevation = 10.dp,
            shape = shape,
            clip = false,
            spotColor = color.copy(alpha = 0.34f),
            ambientColor = color.copy(alpha = 0.20f)
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .height(140.dp)
            .then(shadowMod)
            .clip(shape)
            .background(color)
            .clickable(onClick = onClick)
            .padding(14.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = Color.White,
                    modifier = Modifier.size(52.dp)
                )
                if (badgeText != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .then(if (badgeTag != null) Modifier.testTag(badgeTag) else Modifier)
                    ) {
                        Text(
                            text = badgeText,
                            color = colors.freshPurple,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.6.sp
                        )
                    }
                }
            }

            Column {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.84f),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
