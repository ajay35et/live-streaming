package com.zerolag.livestudio.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.DualMicAccessibilityService
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.ui.components.KuSwitch
import com.zerolag.livestudio.ui.components.freshCard
import com.zerolag.livestudio.data.models.AudioEffectAttachStatus
import com.zerolag.livestudio.data.models.EchoCancellationMode
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.util.CrashReportManager
import com.zerolag.livestudio.util.OemBackgroundSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal const val DUAL_MIC_BACKGROUND_HINT_MESSAGE =
    "Allow background activity for KU LIVE (battery settings), then toggle Dual Mic off and on."
internal const val DUAL_MIC_LIVE_DISCONNECT_HINT_MESSAGE =
    "Dual Mic service stopped. Allow background activity for KU LIVE."

internal fun formatDualMicDiagnosticsText(
    serviceConnected: Boolean,
    enabledInSystem: Boolean,
    ourMicSilenced: Boolean,
    otherAppMicSource: String?,
    otherAppMicSilenced: Boolean = false,
    currentMicSource: String = "MIC",
    recoveryAttempts: Int = 0,
    usedVoiceRecognitionFallback: Boolean = false,
    echoCancellationMode: EchoCancellationMode = EchoCancellationMode.AUTO,
    aecStatus: AudioEffectAttachStatus = AudioEffectAttachStatus.NOT_AVAILABLE,
    nsStatus: AudioEffectAttachStatus = AudioEffectAttachStatus.NOT_AVAILABLE
): String {
    fun yesNo(v: Boolean) = if (v) "yes" else "no"
    return buildString {
        appendLine("Service connected: ${yesNo(serviceConnected)}")
        appendLine("Enabled in system: ${yesNo(enabledInSystem)}")
        appendLine("Our mic silenced: ${yesNo(ourMicSilenced)}")
        appendLine("Other app mic: ${otherAppMicSource ?: "None"} (silenced: ${yesNo(otherAppMicSilenced)})")
        appendLine("Mic source in use: $currentMicSource")
        appendLine("Recovery attempts: $recoveryAttempts (VOICE_RECOGNITION fallback: ${yesNo(usedVoiceRecognitionFallback)})")
        append("Echo cancellation: ${echoCancellationMode.label}, AEC: ${aecStatus.label}, NS: ${nsStatus.label}")
    }
}

private fun openAppDetailsForBatterySettings(context: Context) {
    try {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        DualMicAccessibilityService.openAccessibilitySettings(context)
    }
}

@Composable
fun DualMicCard(
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val engine = remember(context) { RtmpStreamEngine.getInstance(context) }

    val dualMicEnabled by studioPrefs.dualMicEnabled.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isDualMicEnabledSync()
    )
    val isServiceConnected by DualMicAccessibilityService.isServiceConnected.collectAsStateWithLifecycle()
    val dualMicDiagnostics by engine.dualMicDiagnostics.collectAsStateWithLifecycle()
    val streamState by engine.rtmpClient.streamState.collectAsStateWithLifecycle()
    val isStreamLive = streamState == StreamState.PREPARING ||
        streamState == StreamState.CONNECTING ||
        streamState == StreamState.LIVE ||
        streamState == StreamState.STALLED ||
        streamState == StreamState.RECONNECTING ||
        streamState == StreamState.PAUSED ||
        engine.isSessionLive()

    var isSystemServiceEnabled by remember(context) {
        mutableStateOf(DualMicAccessibilityService.isAccessibilityEnabledInSystem(context))
    }
    var pendingEnableCheck by remember { mutableStateOf(false) }
    var showGuideDialog by remember { mutableStateOf(false) }
    var showMicTestPanel by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var showBackgroundHint by remember { mutableStateOf(false) }
    var wasConnectedWhileLive by remember { mutableStateOf(false) }
    var hasShownLiveDisconnectHintThisSession by remember { mutableStateOf(false) }
    var showLiveDisconnectHint by remember { mutableStateOf(false) }

    LaunchedEffect(isStreamLive, dualMicEnabled, isServiceConnected) {
        if (!isStreamLive) {
            wasConnectedWhileLive = false
            hasShownLiveDisconnectHintThisSession = false
            showLiveDisconnectHint = false
        } else if (dualMicEnabled) {
            if (isServiceConnected) {
                wasConnectedWhileLive = true
                showLiveDisconnectHint = false
            } else if (wasConnectedWhileLive && !hasShownLiveDisconnectHintThisSession) {
                hasShownLiveDisconnectHintThisSession = true
                showLiveDisconnectHint = true
                CrashReportManager.recordBreadcrumb(
                    "DualMic",
                    "Accessibility service disconnected while live; showing OEM background activity hint"
                )
            }
        } else {
            showLiveDisconnectHint = false
        }
    }

    LaunchedEffect(isSystemServiceEnabled, isServiceConnected) {
        if (isSystemServiceEnabled && !isServiceConnected) {
            delay(5_000L)
            if (isSystemServiceEnabled && !isServiceConnected) {
                showBackgroundHint = true
                CrashReportManager.recordBreadcrumb(
                    "DualMic",
                    "Service enabled in system but disconnected after 5s; showing battery/background hint"
                )
            }
        } else {
            showBackgroundHint = false
        }
    }

    LaunchedEffect(engine) {
        while (isActive) {
            isSystemServiceEnabled = DualMicAccessibilityService.isAccessibilityEnabledInSystem(context) ||
                DualMicAccessibilityService.isServiceConnected.value
            if (!engine.isSessionLive()) {
                engine.refreshIdleAudioRecordingDiagnostics(context)
            }
            delay(2_000L)
        }
    }

    LaunchedEffect(
        isServiceConnected,
        isSystemServiceEnabled,
        dualMicDiagnostics.ourMicSilenced,
        dualMicDiagnostics.otherAppMicSource,
        dualMicDiagnostics.otherAppMicSilenced,
        dualMicDiagnostics.currentMicSource
    ) {
        CrashReportManager.recordBreadcrumb(
            "DualMic",
            "Diagnostics: connected=$isServiceConnected enabledInSystem=$isSystemServiceEnabled " +
                "ourMicSilenced=${dualMicDiagnostics.ourMicSilenced} " +
                "otherAppMic=${dualMicDiagnostics.otherAppMicSource ?: "None"} " +
                "otherAppSilenced=${dualMicDiagnostics.otherAppMicSilenced} " +
                "micSource=${dualMicDiagnostics.currentMicSource}"
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val systemEnabled = DualMicAccessibilityService.isAccessibilityEnabledInSystem(context) ||
                    DualMicAccessibilityService.isServiceConnected.value
                isSystemServiceEnabled = systemEnabled
                if (!engine.isSessionLive()) {
                    engine.refreshIdleAudioRecordingDiagnostics(context)
                }
                if (pendingEnableCheck) {
                    pendingEnableCheck = false
                    if (systemEnabled) {
                        studioPrefs.saveDualMicEnabledSync(true)
                        scope.launch { studioPrefs.setDualMicEnabled(true) }
                        if (engine.isSessionLive()) {
                            engine.onDualMicPreferenceChanged(true)
                            CrashReportManager.recordBreadcrumb("DualMic", "Enabled via Accessibility while live; applied immediately")
                        }
                        val msg = "Dual Mic active"
                        feedbackMessage = msg
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    } else {
                        studioPrefs.saveDualMicEnabledSync(false)
                        scope.launch { studioPrefs.setDualMicEnabled(false) }
                        if (engine.isSessionLive()) {
                            engine.onDualMicPreferenceChanged(false)
                        }
                        feedbackMessage = "Accessibility service is OFF"
                        Toast.makeText(context, "Accessibility service is OFF", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val statusText: String
    val statusBgColor: Color
    val statusTextColor: Color
    when {
        !dualMicEnabled -> {
            statusText = "OFF"
            statusBgColor = colors.surfaceElevated
            statusTextColor = colors.textMuted
        }
        isServiceConnected -> {
            statusText = "Active"
            statusBgColor = colors.success.copy(alpha = 0.2f)
            statusTextColor = colors.success
        }
        else -> {
            statusText = "Service OFF"
            statusBgColor = colors.warningOrange.copy(alpha = 0.2f)
            statusTextColor = colors.warningOrange
        }
    }

    if (showGuideDialog) {
        AlertDialog(
            onDismissRequest = {
                showGuideDialog = false
                pendingEnableCheck = false
                scope.launch { studioPrefs.setDualMicEnabled(false) }
            },
            title = {
                Text(
                    text = "Dual Mic Setup",
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Enable Accessibility service for Dual Mic.\n" +
                        "1) Tap 'Open Settings' and enable KU LIVE.\n" +
                        "2) If restricted, open App Info > More (⋮) > Allow restricted settings.\n" +
                        "This service never reads screen content.",
                    color = colors.textMuted,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showGuideDialog = false
                        pendingEnableCheck = true
                        val opened = DualMicAccessibilityService.openAccessibilitySettings(context)
                        if (!opened) {
                            pendingEnableCheck = false
                            Toast.makeText(context, "Unable to open Accessibility settings", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = Color.White
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("dual_mic_open_settings_button")
                ) {
                    Text("Open Settings", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showGuideDialog = false
                        pendingEnableCheck = false
                        scope.launch { studioPrefs.setDualMicEnabled(false) }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("dual_mic_cancel_dialog_button")
                ) {
                    Text("Cancel", color = colors.textMuted)
                }
            },
            containerColor = colors.surface,
            modifier = Modifier
                .safeDrawingPadding()
                .testTag("dual_mic_guide_dialog")
        )
    }

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    val cardCorner = when {
        isTrendy -> 24.dp
        isFresh -> 20.dp
        else -> 16.dp
    }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(cornerRadius = cardCorner)
                    isFresh -> Modifier.freshCard(cornerRadius = cardCorner)
                    else -> Modifier.kuColorfulBorder(KuAccent.EMERALD_TEAL, cornerRadius = cardCorner)
                }
            )
            .testTag("dual_mic_card"),
        colors = CardDefaults.cardColors(containerColor = if (isTrendy) Color.Transparent else colors.surface),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KuGradientIconTile(
                    icon = Icons.Rounded.Mic,
                    contentDescription = "Dual Mic",
                    accent = KuAccent.EMERALD_TEAL,
                    fallbackColor = if (dualMicEnabled && isServiceConnected) colors.success else colors.primary,
                    size = 38.dp,
                    iconSize = 20.dp
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Dual Mic",
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(statusBgColor)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                .testTag("dual_mic_status_chip")
                        ) {
                            Text(
                                text = statusText,
                                color = statusTextColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Share mic between game chat and stream",
                        color = colors.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                KuSwitch(
                    checked = dualMicEnabled,
                    onCheckedChange = { checked ->
                        feedbackMessage = null
                        val isLive = engine.isSessionLive()
                        if (!checked) {
                            pendingEnableCheck = false
                            studioPrefs.saveDualMicEnabledSync(false)
                            scope.launch { studioPrefs.setDualMicEnabled(false) }
                            if (isLive) {
                                engine.onDualMicPreferenceChanged(false)
                                CrashReportManager.recordBreadcrumb("DualMic", "Dual Mic switched OFF while stream live; applied immediately")
                            }
                            feedbackMessage = "Dual Mic OFF"
                        } else {
                            val enabledNow = DualMicAccessibilityService.isAccessibilityEnabledInSystem(context) ||
                                DualMicAccessibilityService.isServiceConnected.value
                            isSystemServiceEnabled = enabledNow
                            if (enabledNow) {
                                studioPrefs.saveDualMicEnabledSync(true)
                                scope.launch { studioPrefs.setDualMicEnabled(true) }
                                if (isLive) {
                                    engine.onDualMicPreferenceChanged(true)
                                    CrashReportManager.recordBreadcrumb("DualMic", "Dual Mic switched ON while stream live; applied immediately")
                                }
                                feedbackMessage = "Dual Mic active"
                            } else {
                                showGuideDialog = true
                            }
                        }
                    },
                    modifier = Modifier.testTag("dual_mic_switch")
                )
            }

            feedbackMessage?.let { msg ->
                Text(
                    text = msg,
                    color = if (msg == "Dual Mic active") colors.success else colors.warningOrange,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("dual_mic_feedback_text")
                )
            }

            if (dualMicEnabled && !isServiceConnected) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.warningOrange.copy(alpha = 0.14f))
                        .border(1.dp, colors.warningOrange.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                        .clickable {
                            pendingEnableCheck = true
                            DualMicAccessibilityService.openAccessibilitySettings(context)
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("dual_mic_service_off_warning"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (isSystemServiceEnabled) {
                            "Connecting Accessibility service..."
                        } else {
                            "Dual Mic OFF: service disabled"
                        },
                        color = colors.warningOrange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "Settings",
                        color = colors.warningOrange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (showLiveDisconnectHint) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.warningOrange.copy(alpha = 0.14f))
                        .border(1.dp, colors.warningOrange.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                        .clickable {
                            showLiveDisconnectHint = false
                            OemBackgroundSettings.openBackgroundSettings(context)
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("dual_mic_live_disconnect_hint"),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = DUAL_MIC_LIVE_DISCONNECT_HINT_MESSAGE,
                        color = colors.warningOrange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            if (showBackgroundHint && isSystemServiceEnabled && !isServiceConnected) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.warningOrange.copy(alpha = 0.12f))
                        .border(1.dp, colors.warningOrange.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        .clickable { openAppDetailsForBatterySettings(context) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("dual_mic_background_hint"),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = DUAL_MIC_BACKGROUND_HINT_MESSAGE,
                        color = colors.warningOrange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            if (!dualMicEnabled) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceElevated)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Manage service in Accessibility settings",
                        color = colors.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    TextButton(
                        onClick = { DualMicAccessibilityService.openAccessibilitySettings(context) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("dual_mic_open_accessibility_off_button")
                    ) {
                        Text(
                            text = "Open Settings",
                            color = colors.primary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            DualMicDiagnosticsSection(
                serviceConnected = isServiceConnected,
                enabledInSystem = isSystemServiceEnabled,
                diagnostics = dualMicDiagnostics,
                onCopyDiagnostics = {
                    val diagText = formatDualMicDiagnosticsText(
                        serviceConnected = isServiceConnected,
                        enabledInSystem = isSystemServiceEnabled,
                        ourMicSilenced = dualMicDiagnostics.ourMicSilenced,
                        otherAppMicSource = dualMicDiagnostics.otherAppMicSource,
                        otherAppMicSilenced = dualMicDiagnostics.otherAppMicSilenced,
                        currentMicSource = dualMicDiagnostics.currentMicSource,
                        recoveryAttempts = dualMicDiagnostics.recoveryAttempts,
                        usedVoiceRecognitionFallback = dualMicDiagnostics.usedVoiceRecognitionFallback,
                        echoCancellationMode = dualMicDiagnostics.echoCancellationMode,
                        aecStatus = dualMicDiagnostics.aecStatus,
                        nsStatus = dualMicDiagnostics.nsStatus
                    )
                    try {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("KU LIVE Dual Mic Diagnostics", diagText))
                        CrashReportManager.recordBreadcrumb("DualMic", "Copied diagnostics to clipboard")
                        Toast.makeText(context, "Diagnostics copied", Toast.LENGTH_SHORT).show()
                    } catch (_: Exception) {
                        Toast.makeText(context, "Unable to copy diagnostics", Toast.LENGTH_SHORT).show()
                    }
                }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { showMicTestPanel = !showMicTestPanel },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("dual_mic_test_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = "Test Dual Mic",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (showMicTestPanel) "Hide Test" else "Test",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (dualMicEnabled) {
                    TextButton(
                        onClick = {
                            pendingEnableCheck = true
                            DualMicAccessibilityService.openAccessibilitySettings(context)
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("dual_mic_settings_shortcut_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Accessibility settings",
                            tint = colors.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Open Settings", color = colors.textMuted, fontSize = 11.sp)
                    }
                }
            }

            AnimatedVisibility(visible = showMicTestPanel) {
                DualMicTestPanel(engine = engine)
            }
        }
    }
}

@Composable
private fun DualMicDiagnosticsSection(
    serviceConnected: Boolean,
    enabledInSystem: Boolean,
    diagnostics: RtmpStreamEngine.DualMicDiagnostics,
    onCopyDiagnostics: () -> Unit
) {
    val colors = KuTheme.colors
    fun yesNo(v: Boolean) = if (v) "yes" else "no"
    val otherSourceLabel = diagnostics.otherAppMicSource ?: "None"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceElevated)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("dual_mic_diagnostics_card"),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "Service connected: ${yesNo(serviceConnected)}",
                    color = if (serviceConnected) colors.success else colors.textPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "Enabled in system: ${yesNo(enabledInSystem)}",
                    color = colors.textPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "Our mic silenced: ${yesNo(diagnostics.ourMicSilenced)}",
                    color = if (diagnostics.ourMicSilenced) colors.warningOrange else colors.textPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            OutlinedButton(
                onClick = onCopyDiagnostics,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("dual_mic_copy_diagnostics_button"),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "Copy diagnostics",
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Copy diagnostics",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Text(
            text = "Other app mic: $otherSourceLabel (silenced: ${yesNo(diagnostics.otherAppMicSilenced)})",
            color = colors.textMuted,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "Mic source in use: ${diagnostics.currentMicSource}",
            color = colors.textMuted,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "Echo cancellation: ${diagnostics.echoCancellationMode.label}, AEC: ${diagnostics.aecStatus.label}, NS: ${diagnostics.nsStatus.label}",
            color = colors.textMuted,
            fontSize = 11.sp,
            modifier = Modifier.testTag("dual_mic_echo_diagnostics_text")
        )
    }
}

@Composable
private fun DualMicTestPanel(engine: RtmpStreamEngine) {
    val colors = KuTheme.colors
    val micLevel by engine.micLevel.collectAsStateWithLifecycle()
    val internalLevel by engine.internalAudioLevel.collectAsStateWithLifecycle()
    val isMicMuted by engine.isMicMuted.collectAsStateWithLifecycle()
    val isInternalMuted by engine.isInternalMuted.collectAsStateWithLifecycle()
    val streamState by engine.rtmpClient.streamState.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceElevated)
            .padding(10.dp)
            .testTag("dual_mic_test_panel"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        AudioLevelMeter(
            level = if (isMicMuted) 0f else micLevel,
            label = "Live Mic Level"
        )
        AudioLevelMeter(
            level = if (isInternalMuted) 0f else internalLevel,
            label = "Game audio"
        )
        Text(
            text = "Open game voice chat and speak to test.",
            color = colors.textMuted,
            fontSize = 11.sp
        )
        if (streamState == StreamState.IDLE || streamState == StreamState.ERROR) {
            Text(
                text = "Mic meter runs only while streaming.",
                color = colors.warningOrange,
                fontSize = 10.sp
            )
        }
    }
}
