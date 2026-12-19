package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

// KU LIVE Brand & Semantic Tokens
val KuPurplePrimary = Color(0xFF6525F5)
val KuPurpleSecondary = Color(0xFF873EFF)
val KuVioletTint = Color(0xFFE9DFFF)

val KuSuccessGreen = Color(0xFF20B878)
val KuLiveRed = Color(0xFFEA4560)
val KuWarningOrange = Color(0xFFF59E0B)

// Light Surface Palette
val KuLightBackground = Color(0xFFF8F7FC)
val KuLightSurface = Color(0xFFFFFFFF)
val KuLightSurfaceElevated = Color(0xFFF1EEFA)
val KuLightBorder = Color(0xFFE2DCF5)
val KuLightText = Color(0xFF17152A)
val KuLightMuted = Color(0xFF77738A)

// Dark Surface Palette
val KuDarkBackground = Color(0xFF0B0F1A)
val KuAmoledBackground = Color(0xFF000000)
val KuDarkSurface = Color(0xFF141A2A)
val KuDarkSurfaceElevated = Color(0xFF1B2338)
val KuDarkBorder = Color(0xFF2B3654)
val KuDarkText = Color(0xFFF1F5F9)
val KuDarkMuted = Color(0xFF94A3B8)

// Static Canvas Viewport Color (broadcast video frame itself stays true black)
val KuCanvasViewportBg = Color(0xFF06080F)
val KuCanvasGuideSky = Color(0xFF38BDF8)

// Colourful Style Primary CTA & Brand Gradient Tokens
val KuCtaPurple = Color(0xFF6525F5)
val KuCtaViolet = Color(0xFFB03BFF)
val KuCtaPink = Color(0xFFFF4D9D)

enum class KuAccent(
    val start: Color,
    val end: Color,
    val tintLight: Color,
    val tintDark: Color
) {
    PURPLE_MAGENTA(
        start = Color(0xFF6525F5),
        end = Color(0xFFD946EF),
        tintLight = Color(0xFFF3E8FF),
        tintDark = Color(0xFF28184B)
    ),
    CORAL_ORANGE(
        start = Color(0xFFFF6B6B),
        end = Color(0xFFF59E0B),
        tintLight = Color(0xFFFFF0EC),
        tintDark = Color(0xFF3A1D1B)
    ),
    CYAN_BLUE(
        start = Color(0xFF06B6D4),
        end = Color(0xFF3B82F6),
        tintLight = Color(0xFFE6F8FD),
        tintDark = Color(0xFF132C3E)
    ),
    EMERALD_TEAL(
        start = Color(0xFF10B981),
        end = Color(0xFF14B8A6),
        tintLight = Color(0xFFE6FAF3),
        tintDark = Color(0xFF10342A)
    ),
    PINK_ROSE(
        start = Color(0xFFEC4899),
        end = Color(0xFFF43F5E),
        tintLight = Color(0xFFFDE8F2),
        tintDark = Color(0xFF3B1528)
    ),
    AMBER_GOLD(
        start = Color(0xFFF59E0B),
        end = Color(0xFFEAB308),
        tintLight = Color(0xFFFEF6E4),
        tintDark = Color(0xFF382810)
    )
}

// FRESH Flat Style Palette Tokens (no gradients)
val KuFreshPurple = Color(0xFF6A2FB4)
val KuFreshDarkHeaderPurple = Color(0xFF4A238A)
val KuFreshPurpleSoft = Color(0xFF8A4FE0)
val KuFreshOrange = Color(0xFFFF8947)
val KuFreshBlue = Color(0xFF13B6F4)
val KuFreshPink = Color(0xFFF2127F)
val KuFreshYellow = Color(0xFFFFC93C)
val KuFreshGreen = Color(0xFF22C55E)

// TRENDY Pastel Flat Style Tokens (Light)
val KuTrendyLightBg = Color(0xFFF6F5F1)
val KuTrendyLightSurface = Color(0xFFFFFFFF)
val KuTrendyLightText = Color(0xFF14211C)
val KuTrendyLightTextSecondary = Color(0xFF4A5651)
val KuTrendyLightDivider = Color(0xFFECEAE3)

val KuTrendyGreen = Color(0xFFD9EFC8)
val KuTrendyBlue = Color(0xFFD6E6FA)
val KuTrendyPeach = Color(0xFFFBE0C3)
val KuTrendyPink = Color(0xFFFADCE6)
val KuTrendyLilac = Color(0xFFE4DCF8)
val KuTrendyMint = Color(0xFFD3F0E4)
val KuTrendyYellow = Color(0xFFFBEFC0)

val KuTrendyAccentGreen = Color(0xFF3E9B4A)
val KuTrendyAccentBlue = Color(0xFF2F5FB8)
val KuTrendyAccentOrange = Color(0xFFB85A24)
val KuTrendyAccentPink = Color(0xFFD93A63)
val KuTrendyAccentPurple = Color(0xFF5B3FD0)

enum class KuThemeMode(val id: String, val label: String) {
    SYSTEM("SYSTEM", "System"),
    LIGHT("LIGHT", "Light"),
    DARK("DARK", "Dark");

    companion object {
        fun fromString(raw: String?): KuThemeMode =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: SYSTEM
    }
}

@Immutable
data class KuColors(
    val isDark: Boolean,
    val isAmoled: Boolean,
    val primary: Color,
    val secondary: Color,
    val accentSoft: Color,
    val onAccentSoft: Color,
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val border: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val success: Color,
    val liveRed: Color,
    val warningOrange: Color,
    val shimmerBase: Color,
    val shimmerHighlight: Color,
    val onPrimary: Color = Color.White,
    val screenLookContainer: Color = Color(0xFF211642),
    val screenLookBorder: Color = Color(0xFF5D3FD3),
    val freshPurple: Color = KuFreshPurple,
    val freshHeaderPurple: Color = if (isDark) KuFreshDarkHeaderPurple else KuFreshPurple,
    val freshPurpleSoft: Color = KuFreshPurpleSoft,
    val freshOrange: Color = KuFreshOrange,
    val freshBlue: Color = KuFreshBlue,
    val freshPink: Color = KuFreshPink,
    val freshYellow: Color = KuFreshYellow,
    val freshGreen: Color = KuFreshGreen,
    val trendyGreen: Color = KuTrendyGreen,
    val trendyBlue: Color = KuTrendyBlue,
    val trendyPeach: Color = KuTrendyPeach,
    val trendyPink: Color = KuTrendyPink,
    val trendyLilac: Color = KuTrendyLilac,
    val trendyMint: Color = KuTrendyMint,
    val trendyYellow: Color = KuTrendyYellow,
    val trendyAccentGreen: Color = KuTrendyAccentGreen,
    val trendyAccentBlue: Color = KuTrendyAccentBlue,
    val trendyAccentOrange: Color = KuTrendyAccentOrange,
    val trendyAccentPink: Color = KuTrendyAccentPink,
    val trendyAccentPurple: Color = KuTrendyAccentPurple,
    val trendyPillBg: Color = KuTrendyLightText,
    val trendyPillContent: Color = Color.White
)

val LightKuColors = KuColors(
    isDark = false,
    isAmoled = false,
    primary = KuPurplePrimary,
    secondary = KuPurpleSecondary,
    accentSoft = KuVioletTint,
    onAccentSoft = Color(0xFF4413B8),
    background = KuLightBackground,
    surface = KuLightSurface,
    surfaceElevated = KuLightSurfaceElevated,
    border = KuLightBorder,
    textPrimary = KuLightText,
    textMuted = KuLightMuted,
    success = KuSuccessGreen,
    liveRed = KuLiveRed,
    warningOrange = KuWarningOrange,
    shimmerBase = Color(0xFFECE8F7),
    shimmerHighlight = Color(0xFFF7F5FD),
    screenLookContainer = Color(0xFFEDE7FE),
    screenLookBorder = Color(0xFFC4B5FD)
)

val DarkKuColors = KuColors(
    isDark = true,
    isAmoled = false,
    primary = KuPurplePrimary,
    secondary = KuPurpleSecondary,
    accentSoft = Color(0xFF26184D),
    onAccentSoft = KuVioletTint,
    background = KuDarkBackground,
    surface = KuDarkSurface,
    surfaceElevated = KuDarkSurfaceElevated,
    border = KuDarkBorder,
    textPrimary = KuDarkText,
    textMuted = KuDarkMuted,
    success = KuSuccessGreen,
    liveRed = KuLiveRed,
    warningOrange = KuWarningOrange,
    shimmerBase = Color(0xFF1B2338),
    shimmerHighlight = Color(0xFF2B3654),
    screenLookContainer = Color(0xFF211642),
    screenLookBorder = Color(0xFF5D3FD3)
)

val AmoledKuColors = DarkKuColors.copy(
    isAmoled = true,
    background = KuAmoledBackground,
    surface = Color(0xFF101522),
    surfaceElevated = Color(0xFF182033),
    border = Color(0xFF242E49),
    shimmerBase = Color(0xFF141A2A),
    shimmerHighlight = Color(0xFF242E49),
    screenLookContainer = Color(0xFF1A1036),
    screenLookBorder = Color(0xFF5D3FD3)
)

val FreshLightKuColors = KuColors(
    isDark = false,
    isAmoled = false,
    primary = KuFreshPurple,
    secondary = KuFreshPurpleSoft,
    accentSoft = Color(0xFFEFE8FB),
    onAccentSoft = KuFreshPurple,
    background = Color(0xFFF1F2F8),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFEFEDF8),
    border = Color(0xFFE6E3F2),
    textPrimary = Color(0xFF1A1530),
    textMuted = Color(0xFF8B88A0),
    success = KuFreshGreen,
    liveRed = KuLiveRed,
    warningOrange = KuFreshOrange,
    shimmerBase = Color(0xFFE7E4F3),
    shimmerHighlight = Color(0xFFF7F6FC),
    screenLookContainer = Color(0xFFEFE8FB),
    screenLookBorder = KuFreshPurple,
    freshHeaderPurple = KuFreshPurple
)

val FreshDarkKuColors = KuColors(
    isDark = true,
    isAmoled = false,
    primary = KuFreshPurple,
    secondary = KuFreshPurpleSoft,
    accentSoft = Color(0xFF2F2A4D),
    onAccentSoft = Color(0xFFF4F2FF),
    background = Color(0xFF12101F),
    surface = Color(0xFF1C1930),
    surfaceElevated = Color(0xFF26223D),
    border = Color(0xFF322E4D),
    textPrimary = Color(0xFFF4F2FF),
    textMuted = Color(0xFFA09CB8),
    success = KuFreshGreen,
    liveRed = KuLiveRed,
    warningOrange = KuFreshOrange,
    shimmerBase = Color(0xFF26223D),
    shimmerHighlight = Color(0xFF352F54),
    screenLookContainer = Color(0xFF26223D),
    screenLookBorder = KuFreshPurpleSoft,
    freshHeaderPurple = KuFreshDarkHeaderPurple
)

val FreshAmoledKuColors = FreshDarkKuColors.copy(
    isAmoled = true,
    background = Color(0xFF000000),
    surface = Color(0xFF0B0B12),
    surfaceElevated = Color(0xFF15131F),
    border = Color(0xFF1F1C30),
    shimmerBase = Color(0xFF15131F),
    shimmerHighlight = Color(0xFF26223D),
    screenLookContainer = Color(0xFF15131F),
    freshHeaderPurple = KuFreshDarkHeaderPurple
)

val TrendyLightKuColors = KuColors(
    isDark = false,
    isAmoled = false,
    primary = KuTrendyLightText,
    secondary = KuTrendyAccentGreen,
    accentSoft = KuTrendyGreen,
    onAccentSoft = KuTrendyLightText,
    background = KuTrendyLightBg,
    surface = KuTrendyLightSurface,
    surfaceElevated = Color(0xFFEFEDE7),
    border = KuTrendyLightDivider,
    textPrimary = KuTrendyLightText,
    textMuted = KuTrendyLightTextSecondary,
    success = KuTrendyAccentGreen,
    liveRed = KuTrendyAccentPink,
    warningOrange = KuTrendyAccentOrange,
    shimmerBase = Color(0xFFEBE8E0),
    shimmerHighlight = Color(0xFFF6F5F1),
    onPrimary = Color.White,
    screenLookContainer = KuTrendyGreen,
    screenLookBorder = KuTrendyAccentGreen,
    trendyGreen = KuTrendyGreen,
    trendyBlue = KuTrendyBlue,
    trendyPeach = KuTrendyPeach,
    trendyPink = KuTrendyPink,
    trendyLilac = KuTrendyLilac,
    trendyMint = KuTrendyMint,
    trendyYellow = KuTrendyYellow,
    trendyAccentGreen = KuTrendyAccentGreen,
    trendyAccentBlue = KuTrendyAccentBlue,
    trendyAccentOrange = KuTrendyAccentOrange,
    trendyAccentPink = KuTrendyAccentPink,
    trendyAccentPurple = KuTrendyAccentPurple,
    trendyPillBg = KuTrendyLightText,
    trendyPillContent = Color.White
)

val TrendyDarkKuColors = KuColors(
    isDark = true,
    isAmoled = false,
    primary = Color(0xFFF2F6F4),
    secondary = Color(0xFF78D684),
    accentSoft = Color(0xFF213525),
    onAccentSoft = Color(0xFFD9EFC8),
    background = Color(0xFF0F1613),
    surface = Color(0xFF18221E),
    surfaceElevated = Color(0xFF222F29),
    border = Color(0xFF2B3A33),
    textPrimary = Color(0xFFF2F6F4),
    textMuted = Color(0xFFA8B5B0),
    success = Color(0xFF78D684),
    liveRed = Color(0xFFFF7CA1),
    warningOrange = Color(0xFFF2A16B),
    shimmerBase = Color(0xFF1E2A25),
    shimmerHighlight = Color(0xFF2B3A33),
    onPrimary = KuTrendyLightText,
    screenLookContainer = Color(0xFF1F3522),
    screenLookBorder = Color(0xFF78D684),
    trendyGreen = Color(0xFF1F3522),
    trendyBlue = Color(0xFF1B2B40),
    trendyPeach = Color(0xFF38271A),
    trendyPink = Color(0xFF3A1F2B),
    trendyLilac = Color(0xFF27213E),
    trendyMint = Color(0xFF1A332A),
    trendyYellow = Color(0xFF362F1A),
    trendyAccentGreen = Color(0xFF78D684),
    trendyAccentBlue = Color(0xFF7BA8F5),
    trendyAccentOrange = Color(0xFFF2A16B),
    trendyAccentPink = Color(0xFFFF7CA1),
    trendyAccentPurple = Color(0xFFB5A0FF),
    trendyPillBg = Color(0xFFF2F6F4),
    trendyPillContent = KuTrendyLightText
)

val TrendyAmoledKuColors = TrendyDarkKuColors.copy(
    isAmoled = true,
    background = Color(0xFF000000),
    surface = Color(0xFF0B120F),
    surfaceElevated = Color(0xFF121C18),
    border = Color(0xFF1E2C26),
    accentSoft = Color(0xFF132216),
    shimmerBase = Color(0xFF0F1814),
    shimmerHighlight = Color(0xFF1E2C26),
    screenLookContainer = Color(0xFF102014),
    trendyGreen = Color(0xFF102014),
    trendyBlue = Color(0xFF0E1A2A),
    trendyPeach = Color(0xFF21150D),
    trendyPink = Color(0xFF24101A),
    trendyLilac = Color(0xFF161227),
    trendyMint = Color(0xFF0D1F18),
    trendyYellow = Color(0xFF201B0D)
)

