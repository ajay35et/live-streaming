package com.zerolag.livestudio.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuCtaPink
import com.example.ui.theme.KuCtaPurple
import com.example.ui.theme.KuCtaViolet
import com.example.ui.theme.KuTheme

fun KuAccent.brush(): Brush = Brush.linearGradient(listOf(start, end))

fun KuAccent.softTint(isDark: Boolean): Color = if (isDark) tintDark else tintLight

fun kuPrimaryCtaBrush(): Brush =
    Brush.horizontalGradient(listOf(KuCtaPurple, KuCtaViolet, KuCtaPink))

@Composable
fun rememberKuAccentBrush(accent: KuAccent): Brush =
    remember(accent) { accent.brush() }

fun Modifier.kuAccentCard(
    accent: KuAccent,
    cornerRadius: Dp = 16.dp,
    selected: Boolean = false
): Modifier = composed {
    val colors = KuTheme.colors
    if (KuTheme.isTrendy) {
        trendyCard(
            cornerRadius = if (cornerRadius == 16.dp || cornerRadius == 18.dp || cornerRadius == 20.dp) 24.dp else cornerRadius,
            selected = selected,
            selectedBorderColor = kuAccentToTrendyAccent(accent, colors)
        )
    } else if (KuTheme.isFresh) {
        freshCard(
            cornerRadius = if (cornerRadius == 16.dp || cornerRadius == 18.dp) 20.dp else cornerRadius,
            selected = selected,
            selectedBorderColor = colors.freshPurple
        )
    } else if (!KuTheme.isColorful) {
        val shape = RoundedCornerShape(cornerRadius)
        this
            .clip(shape)
            .background(if (selected) colors.accentSoft.copy(alpha = 0.45f) else colors.surface)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) colors.primary else colors.border,
                shape = shape
            )
    } else {
        val shape = RoundedCornerShape(cornerRadius)
        val borderAlpha = when {
            selected -> 0.9f
            colors.isDark -> 0.45f
            else -> 0.35f
        }
        val borderBrush = Brush.linearGradient(
            listOf(accent.start.copy(alpha = borderAlpha), accent.end.copy(alpha = borderAlpha))
        )
        val bg = if (selected) {
            accent.softTint(colors.isDark).copy(alpha = if (colors.isDark) 0.55f else 0.65f)
        } else {
            colors.surface
        }
        this
            .clip(shape)
            .background(bg)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                brush = borderBrush,
                shape = shape
            )
    }
}

fun Modifier.kuColorfulBorder(
    accent: KuAccent,
    cornerRadius: Dp = 16.dp,
    width: Dp = 1.dp,
    alpha: Float? = null
): Modifier = composed {
    val colors = KuTheme.colors
    val shape: Shape = RoundedCornerShape(cornerRadius)
    when {
        KuTheme.isTrendy -> {
            if (colors.isDark) {
                border(width = width, color = colors.border.copy(alpha = 0.7f), shape = shape)
            } else {
                this
            }
        }
        KuTheme.isFresh -> {
            if (colors.isDark) {
                border(width = width, color = colors.border, shape = shape)
            } else {
                this
            }
        }
        !KuTheme.isColorful -> border(width = width, color = colors.border, shape = shape)
        else -> {
            val resolvedAlpha = alpha ?: if (colors.isDark) 0.45f else 0.35f
            border(
                width = width,
                brush = Brush.linearGradient(
                    listOf(accent.start.copy(alpha = resolvedAlpha), accent.end.copy(alpha = resolvedAlpha))
                ),
                shape = shape
            )
        }
    }
}

fun Modifier.kuGradientButton(
    brush: Brush,
    shape: Shape = RoundedCornerShape(14.dp),
    shadowElevation: Dp = 0.dp
): Modifier = composed {
    val base = if (shadowElevation > 0.dp) {
        this.shadow(elevation = shadowElevation, shape = shape, clip = false)
    } else {
        this
    }
    base
        .clip(shape)
        .background(brush)
}

@Composable
fun KuGradientIconTile(
    icon: ImageVector,
    contentDescription: String?,
    accent: KuAccent,
    modifier: Modifier = Modifier,
    fallbackColor: Color = KuTheme.colors.primary,
    size: Dp = 40.dp,
    iconSize: Dp = 22.dp,
    cornerRadius: Dp = 12.dp
) {
    val colors = KuTheme.colors
    val isColorful = KuTheme.isColorful
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val shape = RoundedCornerShape(if (isTrendy) (cornerRadius + 2.dp) else cornerRadius)
    val freshColor = kuAccentToFreshColor(accent, colors)
    val trendyPastel = kuAccentToTrendyPastel(accent, colors)
    val trendyAccent = kuAccentToTrendyAccent(accent, colors)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .then(
                when {
                    isTrendy -> Modifier.background(trendyPastel)
                    isFresh -> Modifier.background(freshColor)
                    isColorful -> Modifier.background(rememberKuAccentBrush(accent))
                    else -> Modifier.background(fallbackColor.copy(alpha = 0.16f))
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = when {
                isTrendy -> trendyAccent
                isColorful || isFresh -> Color.White
                else -> fallbackColor
            },
            modifier = Modifier.size(iconSize)
        )
    }
}
