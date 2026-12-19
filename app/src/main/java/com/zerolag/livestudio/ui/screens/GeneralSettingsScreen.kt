package com.zerolag.livestudio.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuStyle
import com.example.ui.theme.KuTheme
import com.example.ui.theme.KuThemeMode
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.EchoCancellationMode
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.service.FloatingControlManager
import com.zerolag.livestudio.streaming.service.LiveStreamService
import com.zerolag.livestudio.ui.components.BackupExportCard
import com.zerolag.livestudio.ui.components.BottomNavBar
import com.zerolag.livestudio.ui.components.DualMicCard
import com.zerolag.livestudio.ui.components.FreshScreenHeader
import com.zerolag.livestudio.ui.components.GeneralSettingsSkeleton
import com.zerolag.livestudio.ui.components.KuBrandMark
import com.zerolag.livestudio.ui.components.KuGradientIconTile
import com.zerolag.livestudio.ui.components.KuSectionLabel
import com.zerolag.livestudio.ui.components.KuSwitch
import com.zerolag.livestudio.ui.components.PauseScreenCard
import com.zerolag.livestudio.ui.components.RemoteLiveViewCard
import com.zerolag.livestudio.ui.components.SupportReportCard
import com.zerolag.livestudio.ui.components.TrendyScreenHeader
import com.zerolag.livestudio.ui.components.freshCard
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuColorfulBorder
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
import com.zerolag.livestudio.ui.components.trendyCard
import com.zerolag.livestudio.ui.theme.KuStyleRotation
import com.zerolag.livestudio.ui.theme.StyleRotationWorker
import com.zerolag.livestudio.update.AppUpdateManager
import com.zerolag.livestudio.util.OemBackgroundSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val VIDEO_BITRATE_MODE_OPTIONS = listOf(
    StudioPreferences.VIDEO_BITRATE_MODE_CBR to "CBR (recommended)",
    StudioPreferences.VIDEO_BITRATE_MODE_VBR to "VBR"
)

private fun canDrawOverlaysCompat(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

private fun isIgnoringBatteryOptimizationsCompat(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
    return try {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    } catch (_: Exception) {
        false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeneralSettingsScreen(
    currentScaleMode: ScreenScaleMode = ScreenScaleMode.FIT,
    onSelectScaleMode: (ScreenScaleMode) -> Unit = {},
    activeCanvasMode: CanvasMode? = null,
    onSelectCanvasMode: ((CanvasMode) -> Unit)? = null,
    isCanvasModeLocked: Boolean? = null,
    savedRtmpUrl: String = "",
    savedStreamKey: String = "",
    isLoading: Boolean? = null,
    onNavigate: (String) -> Unit
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val prefsReady by produceState(initialValue = false, context) {
        withContext(Dispatchers.IO) {
            val prefs = StudioPreferences(context)
            prefs.isFloatingControlsEnabledSync()
            prefs.isDualMicEnabledSync()
        }
        value = true
    }
    val showSkeleton = isLoading ?: !prefsReady
    var developerSettingsExpanded by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            when {
                KuTheme.isTrendy -> TrendyScreenHeader(title = "Settings")
                KuTheme.isFresh -> FreshScreenHeader(title = "Settings")
                else -> TopAppBar(
                    title = { Text("Settings", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                    windowInsets = kuTopBarInsets()
                )
            }
        },
        bottomBar = {
            BottomNavBar(currentRoute = "settings", onNavigate = onNavigate)
        },
        containerColor = colors.background,
        contentWindowInsets = kuSafeScreenInsets(),
        modifier = Modifier.testTag("general_settings_screen")
    ) { paddingValues ->
        if (showSkeleton) {
            GeneralSettingsSkeleton(paddingValues = paddingValues)
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .testTag("general_settings_list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // RTMP Section
                item(key = "sec_rtmp") {
                    KuSectionLabel(title = "RTMP", accent = KuAccent.CYAN_BLUE)
                }

                item(key = "rtmp_summary") {
                    RtmpSummaryCard(
                        savedRtmpUrl = savedRtmpUrl,
                        savedStreamKey = savedStreamKey,
                        onOpenRtmp = { onNavigate("rtmp_config?destination=CUSTOM_RTMP") }
                    )
                }

                // Video Section
                item(key = "sec_video") {
                    Spacer(modifier = Modifier.height(4.dp))
                    KuSectionLabel(title = "VIDEO", accent = KuAccent.PURPLE_MAGENTA)
                }

                item(key = "studio_mode") {
                    StudioModeSettingsCard(
                        externalMode = activeCanvasMode,
                        onExternalSelectMode = onSelectCanvasMode,
                        externalLocked = isCanvasModeLocked
                    )
                }

                item(key = "quality") {
                    SettingRowCard(
                        title = "Video Quality",
                        subtitle = "Set resolution, FPS, and target video bitrate",
                        icon = Icons.Rounded.HighQuality,
                        accent = KuAccent.CYAN_BLUE,
                        onClick = { onNavigate("quality") }
                    )
                }

                item(key = "bitrate_mode") {
                    VideoBitrateModeCard()
                }

                item(key = "scale_mode") {
                    ScaleModeSettingsCard(
                        currentScaleMode = currentScaleMode,
                        activeCanvasMode = activeCanvasMode,
                        onSelectScaleMode = onSelectScaleMode
                    )
                }

                item(key = "freeze_screen_in_studio") {
                    FreezeScreenSettingItem()
                }

                // Audio Section
                item(key = "sec_audio") {
                    Spacer(modifier = Modifier.height(4.dp))
                    KuSectionLabel(title = "AUDIO", accent = KuAccent.EMERALD_TEAL)
                }

                item(key = "audio_mixer_row") {
                    SettingRowCard(
                        title = "Audio Mixer",
                        subtitle = "Adjust microphone and game sound volumes",
                        icon = Icons.Rounded.GraphicEq,
                        accent = KuAccent.EMERALD_TEAL,
                        onClick = { onNavigate("audio") }
                    )
                }

                item(key = "dual_mic") {
                    DualMicCard()
                }

                item(key = "echo_cancellation") {
                    EchoCancellationSettingCard()
                }

                // Advanced Section
                item(key = "sec_advanced") {
                    Spacer(modifier = Modifier.height(4.dp))
                    KuSectionLabel(title = "ADVANCED", accent = KuAccent.CORAL_ORANGE)
                }

                item(key = "permissions") {
                    SettingRowCard(
                        title = "Permissions",
                        subtitle = "Manage camera, mic, and screen permissions",
                        icon = Icons.Rounded.Security,
                        accent = KuAccent.CORAL_ORANGE,
                        onClick = { onNavigate("permissions") }
                    )
                }

                item(key = "floating_controls") {
                    FloatingControlsSettingItem()
                }

                item(key = "hide_icon") {
                    HideIconSettingItem()
                }

                item(key = "pause_screen") {
                    PauseScreenCard()
                }

                item(key = "battery_optimization") {
                    BatteryOptimizationCard()
                }

                item(key = "keep_dual_mic_alive") {
                    KeepDualMicAliveRow()
                }

                item(key = "battery_opt_guide") {
                    BatteryOptimizationGuideCard()
                }

                // Remote Section
                item(key = "sec_remote") {
                    Spacer(modifier = Modifier.height(4.dp))
                    KuSectionLabel(title = "REMOTE", accent = KuAccent.CYAN_BLUE)
                }

                item(key = "remote_live_view") {
                    RemoteLiveViewCard()
                }

                // App Section
                item(key = "sec_app") {
                    Spacer(modifier = Modifier.height(4.dp))
                    KuSectionLabel(title = "APP", accent = KuAccent.PINK_ROSE)
                }

                item(key = "appearance_theme") {
                    AppearanceSettingsCard()
                }

                item(key = "beta_updates") {
                    BetaUpdatesSettingItem()
                }

                item(key = "developer_settings") {
                    DeveloperSettingsToggleCard(
                        expanded = developerSettingsExpanded,
                        onToggle = { developerSettingsExpanded = !developerSettingsExpanded }
                    )
                }

                if (developerSettingsExpanded) {
                    item(key = "dev_debug_stress_mode") {
                        DebugStressModeSettingItem()
                    }
                    item(key = "dev_safe_video_mode") {
                        SafeVideoModeSettingItem()
                    }
                    item(key = "dev_audio_glitch_log") {
                        AudioGlitchLogSettingItem()
                    }
                    item(key = "dev_show_overlay_in_stream") {
                        ShowOverlayDeveloperItem()
                    }
                    item(key = "dev_support_report") {
                        SupportReportCard()
                    }
                    item(key = "dev_backup_export") {
                        BackupExportCard()
                    }
                }

                item(key = "about_footer") {
                    AboutSettingsCard()
                }
            }
        }
    }
}

@Composable
private fun RtmpSummaryCard(
    savedRtmpUrl: String,
    savedStreamKey: String,
    onOpenRtmp: () -> Unit
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val hasUrl = savedRtmpUrl.isNotBlank()
    val hasKey = savedStreamKey.isNotBlank()

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val cardCorner = when {
        isTrendy -> 24.dp
        isFresh -> 20.dp
        else -> 16.dp
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = cardCorner)
                    isFresh -> Modifier.freshCard(cornerRadius = cardCorner)
                    else -> Modifier.kuColorfulBorder(KuAccent.CYAN_BLUE, cornerRadius = cardCorner)
                }
            )
            .clickable(onClick = onOpenRtmp)
            .testTag("settings_rtmp_card"),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KuGradientIconTile(
                    icon = Icons.Rounded.Dns,
                    contentDescription = "RTMP Destination",
                    accent = KuAccent.CYAN_BLUE,
                    fallbackColor = colors.primary,
                    size = 38.dp,
                    iconSize = 20.dp
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "RTMP Destination",
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    Text(
                        text = if (hasUrl) savedRtmpUrl else "Set custom RTMP server and stream key",
                        color = colors.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (hasUrl && hasKey) colors.success.copy(alpha = 0.16f)
                            else colors.warningOrange.copy(alpha = 0.16f)
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = if (hasUrl && hasKey) "Ready" else "Setup",
                        color = if (hasUrl && hasKey) colors.success else colors.warningOrange,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = colors.textMuted)
            }

            if (hasKey) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Stream Key: ••••••••${savedStreamKey.takeLast(4)}",
                        color = colors.textMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("KU LIVE Stream Key", savedStreamKey))
                            Toast.makeText(context, "Stream key copied", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 40.dp)
                            .testTag("settings_copy_stream_key_button"),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy Key", modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Copy Key", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSettingsCard() {
    val colors = KuTheme.colors
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }

    val currentStyle by studioPrefs.uiStyle.collectAsStateWithLifecycle(
        initialValue = studioPrefs.getUiStyleSync()
    )
    val autoSwitchEnabled by studioPrefs.styleAutoSwitchEnabled.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isStyleAutoSwitchEnabledSync()
    )
    val themeModeStr by studioPrefs.themeMode.collectAsStateWithLifecycle(
        initialValue = studioPrefs.getThemeModeSync()
    )
    val amoledBlack by studioPrefs.amoledBlackEnabled.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isAmoledBlackEnabledSync()
    )
    val currentMode = remember(themeModeStr) { KuThemeMode.fromString(themeModeStr) }

    fun toggleAutoSwitch(enabled: Boolean) {
        scope.launch {
            studioPrefs.setStyleAutoSwitchEnabled(enabled)
            if (enabled) {
                if (studioPrefs.getStyleLastRotationPeriodSync().isBlank()) {
                    studioPrefs.setStyleLastRotationPeriod(KuStyleRotation.periodKey())
                }
                StyleRotationWorker.schedulePeriodicCheck(context)
            } else {
                StyleRotationWorker.cancelPeriodicCheck(context)
            }
        }
    }

    val cardCorner = when {
        isTrendy -> 24.dp
        isFresh -> 20.dp
        else -> 16.dp
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = cardCorner)
                    isFresh -> Modifier.freshCard(cornerRadius = cardCorner)
                    else -> Modifier.kuColorfulBorder(KuAccent.PURPLE_MAGENTA, cornerRadius = cardCorner)
                }
            )
            .testTag("appearance_settings_card"),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KuGradientIconTile(
                    icon = Icons.Rounded.Palette,
                    contentDescription = "Appearance",
                    accent = KuAccent.PURPLE_MAGENTA,
                    fallbackColor = colors.primary,
                    size = 38.dp,
                    iconSize = 20.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text("App Theme", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("Choose style, light/dark mode, and auto-rotation", color = colors.textMuted, fontSize = 11.sp)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ui_style_picker"),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                KuStyle.entries.forEach { option ->
                    key(option.id) {
                        val selected = currentStyle == option
                        val optionAccent = when (option) {
                            KuStyle.COLOURFUL -> KuAccent.PINK_ROSE
                            KuStyle.FRESH -> KuAccent.PURPLE_MAGENTA
                            KuStyle.TRENDY -> KuAccent.EMERALD_TEAL
                            KuStyle.DEFAULT -> KuAccent.CYAN_BLUE
                        }
                        val tileBg = when {
                            isTrendy && selected -> colors.trendyGreen
                            isFresh && selected -> colors.freshPurple.copy(alpha = if (colors.isDark) 0.30f else 0.12f)
                            selected -> colors.accentSoft.copy(alpha = if (colors.isDark) 0.65f else 0.9f)
                            else -> colors.surfaceElevated
                        }
                        val tileBorderColor = when {
                            isTrendy && selected -> colors.trendyAccentGreen
                            isFresh && selected -> colors.freshPurple
                            selected -> colors.primary
                            else -> colors.border
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 64.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(tileBg)
                                .border(
                                    width = if (selected) 2.dp else 1.dp,
                                    color = tileBorderColor,
                                    shape = RoundedCornerShape(14.dp)
                                )
                                .clickable {
                                    scope.launch { studioPrefs.setUiStyle(option) }
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp)
                                .testTag("ui_style_option_${option.id.lowercase()}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .then(
                                        if (isFresh || option == KuStyle.FRESH) {
                                            Modifier.background(option.swatchStart)
                                        } else {
                                            Modifier.background(
                                                Brush.linearGradient(
                                                    listOf(option.swatchStart, option.swatchEnd)
                                                )
                                            )
                                        }
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) Color.White.copy(alpha = 0.7f) else optionAccent.start.copy(alpha = 0.4f),
                                        shape = RoundedCornerShape(8.dp)
                                    )
                            )
                            Text(
                                text = option.label,
                                color = if (selected) colors.textPrimary else colors.textMuted,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                lineHeight = 13.sp,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = colors.border.copy(alpha = 0.6f))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                KuThemeMode.entries.forEach { mode ->
                    key(mode.id) {
                        val selected = currentMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = {
                                scope.launch { studioPrefs.setThemeMode(mode.id) }
                            },
                            label = {
                                Text(
                                    text = mode.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = if (isFresh || isTrendy) colors.surfaceElevated else Color.Unspecified,
                                labelColor = if (isFresh || isTrendy) colors.textMuted else Color.Unspecified,
                                selectedContainerColor = when {
                                    isTrendy -> colors.trendyPillBg
                                    isFresh -> colors.freshPurple
                                    else -> colors.primary
                                },
                                selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White
                            ),
                            border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("theme_mode_${mode.id.lowercase()}")
                        )
                    }
                }
            }

            HorizontalDivider(color = colors.border.copy(alpha = 0.6f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { scope.launch { studioPrefs.setAmoledBlackEnabled(!amoledBlack) } },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.DarkMode,
                    contentDescription = "AMOLED Black",
                    tint = colors.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AMOLED Black",
                        color = colors.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "Use pure black background in dark theme",
                        color = colors.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                KuSwitch(
                    checked = amoledBlack,
                    onCheckedChange = { enabled ->
                        scope.launch { studioPrefs.setAmoledBlackEnabled(enabled) }
                    },
                    modifier = Modifier.testTag("amoled_black_switch")
                )
            }

            HorizontalDivider(color = colors.border.copy(alpha = 0.6f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { toggleAutoSwitch(!autoSwitchEnabled) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                KuGradientIconTile(
                    icon = Icons.Rounded.AutoAwesome,
                    contentDescription = "Change theme automatically",
                    accent = KuAccent.PINK_ROSE,
                    fallbackColor = colors.primary,
                    size = 34.dp,
                    iconSize = 18.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Change theme automatically",
                        color = colors.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "Picks a new theme at random twice a month (on the 1st and the 16th). Never while you are live.",
                        color = colors.textMuted,
                        fontSize = 11.sp
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                KuSwitch(
                    checked = autoSwitchEnabled,
                    onCheckedChange = { enabled -> toggleAutoSwitch(enabled) },
                    modifier = Modifier.testTag("style_auto_switch")
                )
            }

            if (autoSwitchEnabled) {
                val nextDate = remember(currentStyle) { KuStyleRotation.nextPeriodDateLabel() }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Current theme: ${currentStyle.label}",
                        color = colors.textMuted,
                        fontSize = 11.sp
                    )
                    Text(
                        text = "Next change: $nextDate",
                        color = colors.textMuted,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun StudioModeSettingsCard(
    externalMode: CanvasMode?,
    onExternalSelectMode: ((CanvasMode) -> Unit)?,
    externalLocked: Boolean?
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val engine = remember(context) { RtmpStreamEngine.getInstance(context) }
    val prefMode by studioPrefs.activeCanvasMode.collectAsStateWithLifecycle(
        initialValue = studioPrefs.getActiveCanvasModeSync()
    )
    val streamState by engine.rtmpClient.streamState.collectAsStateWithLifecycle()
    val currentMode = externalMode ?: prefMode
    val isLocked = externalLocked ?: (
        streamState == StreamState.LIVE ||
            streamState == StreamState.STALLED ||
            streamState == StreamState.CONNECTING ||
            streamState == StreamState.PREPARING ||
            streamState == StreamState.RECONNECTING ||
            streamState == StreamState.PAUSED
        )

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val cardCorner = when {
        isTrendy -> 24.dp
        isFresh -> 20.dp
        else -> 16.dp
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = cardCorner)
                    isFresh -> Modifier.freshCard(cornerRadius = cardCorner)
                    else -> Modifier.kuColorfulBorder(KuAccent.PURPLE_MAGENTA, cornerRadius = cardCorner)
                }
            )
            .testTag("settings_studio_mode_card"),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    KuGradientIconTile(
                        icon = Icons.Rounded.Tune,
                        contentDescription = "Studio mode",
                        accent = KuAccent.PURPLE_MAGENTA,
                        fallbackColor = colors.primary,
                        size = 38.dp,
                        iconSize = 20.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Studio mode",
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.accentSoft)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = currentMode.shortToggleLabel,
                        color = colors.onAccentSoft,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            CanvasMode.entries.forEach { mode ->
                key(mode.id) {
                    val isSelected = currentMode == mode
                    val handleSelect: () -> Unit = {
                        if (!isLocked && currentMode != mode) {
                            if (onExternalSelectMode != null) {
                                onExternalSelectMode(mode)
                            } else {
                                engine.setCanvasMode(mode)
                                scope.launch { studioPrefs.setActiveCanvasMode(mode) }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .kuAccentCard(KuAccent.PURPLE_MAGENTA, cornerRadius = 12.dp, selected = isSelected)
                            .clickable(enabled = !isLocked, onClick = handleSelect)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("settings_studio_mode_${mode.id.lowercase()}"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = handleSelect,
                            enabled = !isLocked
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mode.displayLabel,
                                color = if (isLocked && !isSelected) colors.textMuted else colors.textPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                            Text(
                                text = if (mode == CanvasMode.LANDSCAPE) {
                                    "Standard 16:9 scenes and overlays"
                                } else {
                                    "Isolated 9:16 vertical scenes and layouts"
                                },
                                color = colors.textMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (isLocked) {
                Text(
                    text = "Stop the stream to change mode",
                    color = colors.warningOrange,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("settings_studio_mode_locked_note")
                )
            }
        }
    }
}

@Composable
private fun ScaleModeSettingsCard(
    currentScaleMode: ScreenScaleMode,
    activeCanvasMode: CanvasMode? = null,
    onSelectScaleMode: (ScreenScaleMode) -> Unit
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val prefCanvasMode by studioPrefs.activeCanvasMode.collectAsStateWithLifecycle(
        initialValue = studioPrefs.getActiveCanvasModeSync()
    )
    val resolvedCanvasMode = activeCanvasMode ?: prefCanvasMode
    val scaleOptions = remember(resolvedCanvasMode) { ScreenScaleMode.optionsForMode(resolvedCanvasMode) }
    val sanitizedScaleMode = remember(currentScaleMode, resolvedCanvasMode, scaleOptions) {
        if (currentScaleMode in scaleOptions) currentScaleMode else ScreenScaleMode.defaultForMode(resolvedCanvasMode)
    }
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val cardCorner = when {
        isTrendy -> 24.dp
        isFresh -> 20.dp
        else -> 16.dp
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = cardCorner)
                    isFresh -> Modifier.freshCard(cornerRadius = cardCorner)
                    else -> Modifier.kuColorfulBorder(KuAccent.CYAN_BLUE, cornerRadius = cardCorner)
                }
            )
            .testTag("settings_scale_mode_card"),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    KuGradientIconTile(
                        icon = Icons.Rounded.AspectRatio,
                        contentDescription = null,
                        accent = KuAccent.CYAN_BLUE,
                        fallbackColor = colors.primary,
                        size = 38.dp,
                        iconSize = 20.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("Gameplay Screen Scaling", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.accentSoft)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = sanitizedScaleMode.shortLabel,
                        color = colors.onAccentSoft,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            scaleOptions.forEach { mode ->
                key(mode.name) {
                    val isSelected = sanitizedScaleMode == mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .kuAccentCard(KuAccent.CYAN_BLUE, cornerRadius = 12.dp, selected = isSelected)
                            .clickable { onSelectScaleMode(mode) }
                            .padding(12.dp)
                            .testTag("scale_mode_setting_${mode.id.lowercase()}"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = { onSelectScaleMode(mode) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mode.label,
                                color = colors.textPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                            Text(
                                text = mode.description,
                                color = colors.textMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingControlsSettingItem() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val floatingEnabled by studioPrefs.floatingControlsEnabled.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isFloatingControlsEnabledSync()
    )

    var hasOverlayPermission by remember(context) { mutableStateOf(canDrawOverlaysCompat(context)) }
    var pendingEnableFloating by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = canDrawOverlaysCompat(context)
                hasOverlayPermission = granted
                if (pendingEnableFloating) {
                    pendingEnableFloating = false
                    scope.launch { studioPrefs.setFloatingControlsEnabled(granted) }
                    if (!granted) {
                        Toast.makeText(context, "Overlay permission denied; Floating Controls off", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val granted = canDrawOverlaysCompat(context)
        hasOverlayPermission = granted
        pendingEnableFloating = false
        scope.launch { studioPrefs.setFloatingControlsEnabled(granted) }
        if (!granted) {
            Toast.makeText(context, "Overlay permission denied; Floating Controls off", Toast.LENGTH_SHORT).show()
        }
    }

    SettingSwitchCard(
        title = "Floating Controls",
        subtitle = if (floatingEnabled && !hasOverlayPermission) {
            "Allow display over apps permission"
        } else {
            "Show quick-control bubble over your game"
        },
        icon = Icons.Rounded.Layers,
        checked = floatingEnabled,
        onCheckedChange = { enabled ->
            if (!enabled) {
                pendingEnableFloating = false
                scope.launch { studioPrefs.setFloatingControlsEnabled(false) }
            } else if (canDrawOverlaysCompat(context)) {
                hasOverlayPermission = true
                scope.launch { studioPrefs.setFloatingControlsEnabled(true) }
            } else {
                pendingEnableFloating = true
                scope.launch { studioPrefs.setFloatingControlsEnabled(false) }
                try {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                    overlayPermissionLauncher.launch(intent)
                } catch (_: Exception) {
                    try {
                        overlayPermissionLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                    } catch (_: Exception) {
                        pendingEnableFloating = false
                        Toast.makeText(context, "Unable to open overlay settings", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        },
        modifier = Modifier.testTag("floating_controls_switch_card")
    )
}

@Composable
private fun HideIconSettingItem() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val captureSafeNotification by studioPrefs.captureSafeNotificationMode.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isCaptureSafeNotificationModeSync()
    )

    SettingSwitchCard(
        title = "Hide Floating Bubble",
        subtitle = "Use notification controls instead of bubble",
        icon = Icons.Rounded.NotificationsActive,
        checked = captureSafeNotification,
        onCheckedChange = { captureSafe ->
            scope.launch {
                studioPrefs.setCaptureSafeNotificationMode(captureSafe)
                val engine = RtmpStreamEngine.getInstance(context)
                FloatingControlManager
                    .getInstance(context)
                    .setCaptureSafeNotificationModeEnabled(captureSafe, engine.isSessionLive())
            }
        },
        modifier = Modifier.testTag("capture_safe_notification_switch_card")
    )
}

@Composable
private fun FreezeScreenSettingItem() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val freezeScreenInStudio by studioPrefs.freezeScreenInStudio.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isFreezeScreenInStudioSync()
    )

    SettingSwitchCard(
        title = "Freeze Game in Studio",
        subtitle = "Hold last game frame while Studio is open",
        icon = Icons.Rounded.VisibilityOff,
        checked = freezeScreenInStudio,
        onCheckedChange = { freeze ->
            scope.launch {
                studioPrefs.setFreezeScreenInStudio(freeze)
                RtmpStreamEngine
                    .getInstance(context)
                    .refreshHoldScreenFrameState()
            }
        },
        modifier = Modifier.testTag("freeze_screen_in_studio_switch_card")
    )
}

@Composable
private fun SafeVideoModeSettingItem() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val safeVideoMode by studioPrefs.safeVideoMode.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isSafeVideoModeSync()
    )

    SettingSwitchCard(
        title = "Safe Video Mode",
        subtitle = "Cap video layers to 720p for stability",
        icon = Icons.Rounded.Shield,
        checked = safeVideoMode,
        onCheckedChange = { safeMode ->
            scope.launch {
                studioPrefs.setSafeVideoMode(safeMode)
                val engine = RtmpStreamEngine.getInstance(context)
                val activeId = engine.activeSceneId.value
                if (activeId != null) {
                    engine.activateSceneAndAwait(
                        sceneId = activeId,
                        preloadedSources = engine.activeSources.value,
                        restartMediaFromStart = false
                    )
                }
            }
        },
        modifier = Modifier.testTag("safe_video_mode_switch_card")
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoBitrateModeCard() {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val bitrateMode by studioPrefs.videoBitrateMode.collectAsStateWithLifecycle(
        initialValue = studioPrefs.getVideoBitrateModeSync()
    )

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val cardCorner = when {
        isTrendy -> 24.dp
        isFresh -> 20.dp
        else -> 16.dp
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = cardCorner)
                    isFresh -> Modifier.freshCard(cornerRadius = cardCorner)
                    else -> Modifier.kuColorfulBorder(KuAccent.PURPLE_MAGENTA, cornerRadius = cardCorner)
                }
            )
            .testTag("video_bitrate_mode_card"),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KuGradientIconTile(
                    icon = Icons.Rounded.Tune,
                    contentDescription = "Bitrate mode",
                    accent = KuAccent.PURPLE_MAGENTA,
                    fallbackColor = colors.primary,
                    size = 38.dp,
                    iconSize = 20.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = "Bitrate Mode",
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    Text(
                        text = if (bitrateMode == StudioPreferences.VIDEO_BITRATE_MODE_CBR) {
                            "Constant bitrate keeps live ingest steady"
                        } else {
                            "Variable bitrate adapts to scene complexity"
                        },
                        color = colors.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VIDEO_BITRATE_MODE_OPTIONS.forEach { (mode, label) ->
                    key(mode) {
                        val selected = bitrateMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = {
                                scope.launch { studioPrefs.setVideoBitrateMode(mode) }
                            },
                            label = {
                                Text(
                                    text = label,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = if (isFresh || isTrendy) colors.surfaceElevated else Color.Unspecified,
                                labelColor = if (isFresh || isTrendy) colors.textMuted else Color.Unspecified,
                                selectedContainerColor = when {
                                    isTrendy -> colors.trendyPillBg
                                    isFresh -> colors.freshPurple
                                    else -> colors.primary
                                },
                                selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White
                            ),
                            border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("bitrate_mode_option_$mode")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EchoCancellationSettingCard() {
    val context = LocalContext.current
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val engine = remember(context) { RtmpStreamEngine.getInstance(context) }
    val echoMode by studioPrefs.echoCancellationMode.collectAsStateWithLifecycle(
        initialValue = studioPrefs.getEchoCancellationModeSync()
    )
    val isExternalOutputConnected by engine.isExternalAudioOutputConnected.collectAsStateWithLifecycle()

    LaunchedEffect(engine) {
        engine.refreshAudioOutputRoute(context)
    }

    val effectiveMode = echoMode.resolveForExternalAudioRoute(isExternalOutputConnected)
    val isEchoEnabled = effectiveMode == EchoCancellationMode.STRONG

    SettingSwitchCard(
        title = "Echo Cancellation",
        subtitle = "Enable it if doing live without earphone",
        icon = Icons.Rounded.GraphicEq,
        checked = isEchoEnabled,
        onCheckedChange = { enabled ->
            val nextMode = if (enabled) EchoCancellationMode.STRONG else EchoCancellationMode.OFF
            engine.setEchoCancellationMode(nextMode)
        },
        modifier = Modifier.testTag("echo_cancellation_card"),
        switchModifier = Modifier.testTag("echo_cancellation_switch")
    )
}

@Composable
private fun DeveloperSettingsToggleCard(
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val colors = KuTheme.colors
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val cardCorner = when {
        isTrendy -> 24.dp
        isFresh -> 20.dp
        else -> 16.dp
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = cardCorner)
                    isFresh -> Modifier.freshCard(cornerRadius = cardCorner)
                    else -> Modifier
                        .clip(RoundedCornerShape(cardCorner))
                        .kuColorfulBorder(KuAccent.AMBER_GOLD, cornerRadius = cardCorner)
                }
            )
            .clickable(onClick = onToggle)
            .testTag("developer_settings_card"),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            KuGradientIconTile(
                icon = Icons.Rounded.Code,
                contentDescription = "Developer Settings",
                accent = KuAccent.AMBER_GOLD,
                fallbackColor = colors.primary,
                size = 38.dp,
                iconSize = 20.dp
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Developer Settings",
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    text = if (expanded) "Tap to hide advanced debug, report, and backup tools" else "Debug tools, logs, session report, and backup",
                    color = colors.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse Developer Settings" else "Expand Developer Settings",
                tint = colors.textMuted
            )
        }
    }
}

@Composable
private fun AudioGlitchLogSettingItem() {
    val context = LocalContext.current
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val enabled by studioPrefs.audioGlitchLogEnabled.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isAudioGlitchLogEnabledSync()
    )

    SettingSwitchCard(
        title = "Audio glitch log",
        subtitle = "Records echo, double sound and voice glitches to help find problems.",
        icon = Icons.Rounded.BugReport,
        checked = enabled,
        onCheckedChange = { next ->
            RtmpStreamEngine.getInstance(context).setAudioGlitchLogEnabled(next)
        },
        modifier = Modifier.testTag("audio_glitch_log_switch_card"),
        switchModifier = Modifier.testTag("audio_glitch_log_switch")
    )
}

@Composable
private fun BatteryOptimizationCard() {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isIgnoringBatteryOpt by remember(context) { mutableStateOf(isIgnoringBatteryOptimizationsCompat(context)) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isIgnoringBatteryOpt = isIgnoringBatteryOptimizationsCompat(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val cardCorner = when {
        isTrendy -> 24.dp
        isFresh -> 20.dp
        else -> 16.dp
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = cardCorner)
                    isFresh -> Modifier.freshCard(cornerRadius = cardCorner)
                    else -> Modifier.kuColorfulBorder(KuAccent.EMERALD_TEAL, cornerRadius = cardCorner)
                }
            )
            .testTag("battery_optimization_card"),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            KuGradientIconTile(
                icon = Icons.Rounded.BatteryChargingFull,
                contentDescription = "Battery optimization",
                accent = KuAccent.EMERALD_TEAL,
                fallbackColor = if (isIgnoringBatteryOpt) colors.success else colors.primary,
                size = 38.dp,
                iconSize = 20.dp
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Battery Optimization",
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    text = if (isIgnoringBatteryOpt) {
                        "Unrestricted background running enabled"
                    } else {
                        "Disable battery limits for long streams"
                    },
                    color = if (isIgnoringBatteryOpt) colors.success else colors.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        try {
                            val intent = Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            try {
                                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            } catch (_: Exception) {
                                Toast.makeText(context, "Unable to open battery settings", Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else {
                        Toast.makeText(context, "Not needed on this Android version", Toast.LENGTH_SHORT).show()
                    }
                },
                enabled = !isIgnoringBatteryOpt,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isTrendy) colors.trendyPillBg else colors.primary,
                    contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("battery_optimization_button")
            ) {
                Text(
                    text = if (isIgnoringBatteryOpt) "Enabled" else "Allow",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun KeepDualMicAliveRow() {
    val context = LocalContext.current
    SettingRowCard(
        title = "Keep Dual Mic alive (autostart / background)",
        subtitle = "Open phone autostart and background app settings",
        icon = Icons.Rounded.Shield,
        modifier = Modifier.testTag("keep_dual_mic_alive_row"),
        onClick = {
            val opened = OemBackgroundSettings.openBackgroundSettings(context)
            if (!opened) {
                Toast.makeText(context, "Unable to open background settings", Toast.LENGTH_SHORT).show()
            }
        }
    )
}

@Composable
private fun BatteryOptimizationGuideCard() {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val studioPrefs = remember(context) { StudioPreferences(context) }
    var visible by remember(context) {
        mutableStateOf(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                !isIgnoringBatteryOptimizationsCompat(context) &&
                !studioPrefs.hasShownBatteryOptGuideSync()
        )
    }

    if (!visible) return

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val cardCorner = when {
        isTrendy -> 24.dp
        isFresh -> 20.dp
        else -> 16.dp
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = cardCorner, containerColor = colors.trendyGreen)
                    isFresh -> Modifier.freshCard(cornerRadius = cardCorner)
                    else -> Modifier.border(1.dp, colors.primary.copy(alpha = 0.4f), RoundedCornerShape(cardCorner))
                }
            )
            .testTag("battery_opt_guide_card"),
        colors = CardDefaults.cardColors(containerColor = if (isTrendy) Color.Transparent else colors.accentSoft),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Set Battery to Unrestricted",
                color = colors.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
            Text(
                text = "To prevent Android from pausing or cutting streams after 20+ minutes, set KU LIVE battery usage to Unrestricted.",
                color = colors.textMuted,
                fontSize = 12.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        studioPrefs.markBatteryOptGuideShown()
                        visible = false
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            try {
                                val intent = Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:${context.packageName}")
                                )
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                try {
                                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                } catch (_: Exception) {
                                    Toast.makeText(context, "Unable to open battery settings", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("battery_opt_guide_allow_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isTrendy) colors.trendyPillBg else colors.primary,
                        contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                    )
                ) {
                    Text("Open Battery Settings", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = {
                        studioPrefs.markBatteryOptGuideShown()
                        visible = false
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("battery_opt_guide_dismiss_button")
                ) {
                    Text("Got it", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun DebugStressModeSettingItem() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val debugStressMode by studioPrefs.debugStressMode.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isDebugStressModeEnabledSync()
    )

    SettingSwitchCard(
        title = "Stress Mode (Debug)",
        subtitle = "Simulate network drops for stability testing",
        icon = Icons.Rounded.Science,
        checked = debugStressMode,
        onCheckedChange = { enabled ->
            scope.launch {
                studioPrefs.setDebugStressMode(enabled)
            }
        },
        modifier = Modifier.testTag("debug_stress_mode_switch_card")
    )
}

@Composable
private fun ShowOverlayDeveloperItem() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val showOverlay by studioPrefs.showOverlayInStream.collectAsStateWithLifecycle(initialValue = false)

    SettingSwitchCard(
        title = "Show Overlay in Stream",
        subtitle = "Include floating overlay in broadcast output",
        icon = Icons.Rounded.BugReport,
        checked = showOverlay,
        onCheckedChange = { show ->
            RtmpStreamEngine
                .getExistingInstanceOrNull()
                ?.compositor
                ?.showOverlayInStream = show
            scope.launch { studioPrefs.setShowOverlayInStream(show) }
        },
        modifier = Modifier.testTag("show_overlay_in_stream_switch_card"),
        switchModifier = Modifier.testTag("show_overlay_in_stream_switch")
    )
}

@Composable
private fun BetaUpdatesSettingItem() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val betaUpdatesEnabled by studioPrefs.betaUpdatesEnabled.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isBetaUpdatesEnabledSync()
    )
    var optimisticChecked by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(betaUpdatesEnabled) {
        if (optimisticChecked == betaUpdatesEnabled) {
            optimisticChecked = null
        }
    }
    val isChecked = optimisticChecked ?: betaUpdatesEnabled

    SettingSwitchCard(
        title = "Beta updates",
        subtitle = "Also get pre-release builds. They may be less stable.",
        icon = Icons.Rounded.Science,
        checked = isChecked,
        onCheckedChange = { enabled ->
            optimisticChecked = enabled
            studioPrefs.saveBetaUpdatesEnabledSync(enabled)
            scope.launch {
                studioPrefs.setBetaUpdatesEnabled(enabled)
            }
            AppUpdateManager.getInstance(context).onBetaUpdatesPreferenceChanged()
        },
        modifier = Modifier.testTag("beta_updates_switch_card"),
        switchModifier = Modifier.testTag("beta_updates_switch")
    )
}

@Composable
fun SettingRowCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: KuAccent = KuAccent.PURPLE_MAGENTA
) {
    val colors = KuTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .kuAccentCard(accent, cornerRadius = 16.dp)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        KuGradientIconTile(
            icon = icon,
            contentDescription = title,
            accent = accent,
            fallbackColor = colors.primary,
            size = 38.dp,
            iconSize = 20.dp
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                text = subtitle,
                color = colors.textMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = colors.textMuted)
    }
}

@Composable
fun SettingSwitchCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    switchModifier: Modifier = Modifier,
    accent: KuAccent = KuAccent.PURPLE_MAGENTA
) {
    val colors = KuTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .kuAccentCard(accent, cornerRadius = 16.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        KuGradientIconTile(
            icon = icon,
            contentDescription = title,
            accent = accent,
            fallbackColor = colors.primary,
            size = 38.dp,
            iconSize = 20.dp
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                text = subtitle,
                color = colors.textMuted,
                fontSize = 11.sp
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        KuSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = switchModifier
        )
    }
}

@Composable
fun AboutSettingsCard(
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val mailAddress = "workajaygamer@gmail.com"
    val discordUrl = "https://discord.gg/fpxpc5FsQW"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .kuAccentCard(KuAccent.PURPLE_MAGENTA, cornerRadius = 16.dp)
            .padding(16.dp)
            .testTag("settings_about_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "About",
            color = colors.primary,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            KuBrandMark(size = 40.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "KU LIVE",
                    color = colors.textPrimary,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 16.sp
                )
                Text(
                    text = "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    color = colors.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("settings_current_version_text")
                )
            }
        }

        HorizontalDivider(color = colors.border)

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Contact",
                color = colors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp
            )
            Text(
                text = mailAddress,
                color = colors.textMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = {
                    val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$mailAddress")).apply {
                        putExtra(Intent.EXTRA_SUBJECT, "KU LIVE v${BuildConfig.VERSION_NAME}")
                        if (context !is android.app.Activity) {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    try {
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        Toast.makeText(context, "No email app found", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("about_mail_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Email,
                    contentDescription = "Email $mailAddress",
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Mail", color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }

            OutlinedButton(
                onClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(discordUrl)).apply {
                        if (context !is android.app.Activity) {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    try {
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        Toast.makeText(context, "Unable to open Discord link", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("about_discord_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_discord),
                    contentDescription = "Join Discord",
                    tint = colors.secondary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Discord", color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
        }
    }
}
