package com.example.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

val LocalKuColors = staticCompositionLocalOf { DarkKuColors }
val LocalKuSpacing = staticCompositionLocalOf { KuSpacing() }
val LocalKuReducedMotion = staticCompositionLocalOf { false }
val LocalKuStyle = staticCompositionLocalOf { KuStyle.DEFAULT_APP_STYLE }

object KuTheme {
    val colors: KuColors
        @Composable
        @ReadOnlyComposable
        get() = LocalKuColors.current

    val spacing: KuSpacing
        @Composable
        @ReadOnlyComposable
        get() = LocalKuSpacing.current

    val reducedMotion: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalKuReducedMotion.current

    val style: KuStyle
        @Composable
        @ReadOnlyComposable
        get() = LocalKuStyle.current

    val isColorful: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalKuStyle.current == KuStyle.COLOURFUL

    val isFresh: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalKuStyle.current == KuStyle.FRESH

    val isTrendy: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalKuStyle.current == KuStyle.TRENDY
}

private fun KuColors.toMaterialColorScheme() = if (isDark) {
    darkColorScheme(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = accentSoft,
        onPrimaryContainer = onAccentSoft,
        secondary = secondary,
        onSecondary = onPrimary,
        secondaryContainer = surfaceElevated,
        onSecondaryContainer = textPrimary,
        background = background,
        onBackground = textPrimary,
        surface = surface,
        onSurface = textPrimary,
        surfaceVariant = surfaceElevated,
        onSurfaceVariant = textMuted,
        outline = border,
        outlineVariant = border.copy(alpha = 0.6f),
        error = warningOrange,
        onError = Color.Black
    )
} else {
    lightColorScheme(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = accentSoft,
        onPrimaryContainer = onAccentSoft,
        secondary = secondary,
        onSecondary = Color.White,
        secondaryContainer = surfaceElevated,
        onSecondaryContainer = textPrimary,
        background = background,
        onBackground = textPrimary,
        surface = surface,
        onSurface = textPrimary,
        surfaceVariant = surfaceElevated,
        onSurfaceVariant = textMuted,
        outline = border,
        outlineVariant = border.copy(alpha = 0.7f),
        error = warningOrange,
        onError = Color.White
    )
}

@Composable
fun KuLiveTheme(
    themeMode: KuThemeMode = KuThemeMode.SYSTEM,
    amoledBlack: Boolean = false,
    style: KuStyle = KuStyle.DEFAULT_APP_STYLE,
    isStreamLive: Boolean = false,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        KuThemeMode.SYSTEM -> systemDark
        KuThemeMode.LIGHT -> false
        KuThemeMode.DARK -> true
    }

    val targetColors = when (style) {
        KuStyle.FRESH -> when {
            !useDark -> FreshLightKuColors
            amoledBlack -> FreshAmoledKuColors
            else -> FreshDarkKuColors
        }
        KuStyle.TRENDY -> when {
            !useDark -> TrendyLightKuColors
            amoledBlack -> TrendyAmoledKuColors
            else -> TrendyDarkKuColors
        }
        else -> when {
            !useDark -> LightKuColors
            amoledBlack -> AmoledKuColors
            else -> DarkKuColors
        }
    }

    val animMs = if (isStreamLive) 0 else 250
    val animBackground by animateColorAsState(targetColors.background, tween(animMs), label = "ku_bg")
    val animSurface by animateColorAsState(targetColors.surface, tween(animMs), label = "ku_surface")
    val animSurfaceElevated by animateColorAsState(targetColors.surfaceElevated, tween(animMs), label = "ku_surface_el")
    val animBorder by animateColorAsState(targetColors.border, tween(animMs), label = "ku_border")
    val animPrimary by animateColorAsState(targetColors.primary, tween(animMs), label = "ku_primary")
    val animSecondary by animateColorAsState(targetColors.secondary, tween(animMs), label = "ku_secondary")
    val animAccentSoft by animateColorAsState(targetColors.accentSoft, tween(animMs), label = "ku_accent_soft")

    val kuColors = targetColors.copy(
        primary = animPrimary,
        secondary = animSecondary,
        accentSoft = animAccentSoft,
        background = animBackground,
        surface = animSurface,
        surfaceElevated = animSurfaceElevated,
        border = animBorder
    )

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context.findActivity()
            activity?.window?.let { window ->
                WindowCompat.setDecorFitsSystemWindows(window, false)
                @Suppress("DEPRECATION")
                window.statusBarColor = Color.Transparent.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = Color.Transparent.toArgb()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isStatusBarContrastEnforced = false
                    window.isNavigationBarContrastEnforced = false
                }
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !useDark
                controller.isAppearanceLightNavigationBars = !useDark
            }
        }
    }

    CompositionLocalProvider(
        LocalKuColors provides kuColors,
        LocalKuSpacing provides KuSpacing(),
        LocalKuReducedMotion provides isStreamLive,
        LocalKuStyle provides style
    ) {
        MaterialTheme(
            colorScheme = kuColors.toMaterialColorScheme(),
            typography = KuTypography,
            shapes = KuShapes,
            content = content
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
