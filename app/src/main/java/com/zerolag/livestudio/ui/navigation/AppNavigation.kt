package com.zerolag.livestudio.ui.navigation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.ui.theme.KuDarkBackground
import com.example.ui.theme.KuDarkSurfaceElevated
import com.example.ui.theme.KuLightText
import com.example.ui.theme.KuPurplePrimary
import com.example.ui.theme.KuPurpleSecondary
import com.example.ui.theme.KuTheme
import com.example.ui.theme.KuVioletTint
import com.zerolag.livestudio.data.database.AppDatabase
import com.zerolag.livestudio.data.models.CameraShape
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamDestination
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.service.LiveStreamService
import com.zerolag.livestudio.ui.screens.*
import com.zerolag.livestudio.ui.viewmodel.StreamViewModel
import com.zerolag.livestudio.ui.viewmodel.StudioViewModel
import com.zerolag.livestudio.update.AppUpdateDownloadState
import com.zerolag.livestudio.update.AppUpdateManager
import com.zerolag.livestudio.update.InstallLaunchOutcome
import com.zerolag.livestudio.util.LiveSessionSnapshot
import com.zerolag.livestudio.util.LiveSessionTracker
import com.zerolag.livestudio.util.getMissingStartupRuntimePermissions

private fun hasOverlayPermissionCompat(ctx: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)

internal fun shouldRequestMediaProjectionUpFront(hasActiveProjection: Boolean): Boolean = !hasActiveProjection

@Composable
fun AppNavigation(
    studioViewModel: StudioViewModel = viewModel(),
    streamViewModel: StreamViewModel = viewModel(),
    reacquireScreenCaptureTrigger: Int = 0,
    resumeCrashedStreamTrigger: Int = 0,
    openHomeForUpdateTrigger: Int = 0,
    onRequestScreenCapture: (onConsentGranted: () -> Unit, onConsentDenied: () -> Unit) -> Unit = { _, _ -> }
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val studioPrefs = remember(context) { StudioPreferences(context) }
    val updateManager = remember(context) { AppUpdateManager.getInstance(context) }

    val dbRecoveryNotice by AppDatabase.recoveryNoticeMessage.collectAsStateWithLifecycle()

    LaunchedEffect(context) {
        AppDatabase.loadPendingRecoveryNoticeIfAny(context)
    }

    val availableUpdate by updateManager.availableUpdate.collectAsStateWithLifecycle()
    val updateDownloadState by updateManager.downloadState.collectAsStateWithLifecycle()
    val isUpdatePopupVisible by updateManager.isPopupVisible.collectAsStateWithLifecycle()
    val pendingInstallAfterPermission by updateManager.pendingInstallAfterPermission.collectAsStateWithLifecycle()
    val pendingInstallAfterLive by updateManager.pendingInstallAfterLive.collectAsStateWithLifecycle()

    val globalStreamState by streamViewModel.streamState.collectAsStateWithLifecycle()
    val isStreamActive = globalStreamState == StreamState.PREPARING ||
        globalStreamState == StreamState.CONNECTING ||
        globalStreamState == StreamState.LIVE ||
        globalStreamState == StreamState.PAUSED ||
        globalStreamState == StreamState.RECONNECTING ||
        globalStreamState == StreamState.STALLED ||
        globalStreamState == StreamState.ENDING
    val latestIsStreamActive by rememberUpdatedState(isStreamActive)
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    var showOverlayPermissionDialog by remember { mutableStateOf(false) }
    var pendingGoLiveNavigateToPreview by remember { mutableStateOf(false) }
    var showScreenCaptureDeniedDialog by remember { mutableStateOf(false) }
    var pendingRetryNavigateToPreview by remember { mutableStateOf(false) }
    var recoverableSession by remember {
        mutableStateOf<LiveSessionSnapshot?>(null)
    }
    var crashDialogDismissedForSession by remember { mutableStateOf(false) }

    val unknownAppSourcesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        if (updateManager.pendingInstallAfterPermission.value) {
            if (!latestIsStreamActive && updateManager.canInstallPackages(context)) {
                updateManager.launchInstallIfAllowed(context, isStreamActive = false)
            } else if (!updateManager.canInstallPackages(context)) {
                updateManager.clearPendingInstallAfterPermission()
                Toast.makeText(
                    context,
                    "Allow 'Install unknown apps' to install the update.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun triggerInstallOrPermission() {
        val outcome = updateManager.launchInstallIfAllowed(
            context = context,
            isStreamActive = latestIsStreamActive
        )
        when (outcome) {
            InstallLaunchOutcome.NEEDS_UNKNOWN_APP_PERMISSION -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        unknownAppSourcesLauncher.launch(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    } catch (_: Exception) {
                        try {
                            unknownAppSourcesLauncher.launch(
                                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                            )
                        } catch (_: Exception) {
                            updateManager.clearPendingInstallAfterPermission()
                            Toast.makeText(
                                context,
                                "Unable to open Install unknown apps settings",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
            InstallLaunchOutcome.FAILED -> {
                Toast.makeText(context, "Unable to start update installer", Toast.LENGTH_SHORT).show()
            }
            else -> Unit
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                updateManager.pendingInstallAfterPermission.value &&
                !latestIsStreamActive &&
                updateManager.canInstallPackages(context)
            ) {
                updateManager.launchInstallIfAllowed(context, isStreamActive = false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isStreamActive) {
        updateManager.onStreamActiveChanged(isStreamActive)
    }

    LaunchedEffect(currentRoute, isStreamActive, pendingInstallAfterLive) {
        if (currentRoute == "home" && !isStreamActive && pendingInstallAfterLive) {
            triggerInstallOrPermission()
        }
    }

    LaunchedEffect(openHomeForUpdateTrigger) {
        if (openHomeForUpdateTrigger > 0) {
            if (!latestIsStreamActive && navController.currentDestination?.route != "home") {
                val onSplash = navController.currentDestination?.route == "splash"
                navController.navigate("home") {
                    popUpTo(navController.graph.startDestinationId) { inclusive = onSplash }
                    launchSingleTop = true
                }
            }
            updateManager.openPopup(isStreamActive = latestIsStreamActive)
        }
    }

    LaunchedEffect(Unit, resumeCrashedStreamTrigger) {
        val engine = RtmpStreamEngine.getInstance(context)
        if (!engine.isSessionLive() && studioPrefs.isResumeAfterCrashEnabledSync()) {
            val found = LiveSessionTracker.getRecoverableSession(context)
            if (found != null && (!crashDialogDismissedForSession || resumeCrashedStreamTrigger > 0)) {
                recoverableSession = found
            }
        }
    }

    LaunchedEffect(reacquireScreenCaptureTrigger) {
        if (reacquireScreenCaptureTrigger > 0) {
            onRequestScreenCapture({}, {})
        }
    }

    fun proceedWithMediaProjectionAndStart(navigateToPreview: Boolean) {
        val engine = RtmpStreamEngine.getInstance(context)
        if (shouldRequestMediaProjectionUpFront(engine.mediaProjection != null)) {
            onRequestScreenCapture(
                {
                    showScreenCaptureDeniedDialog = false
                    streamViewModel.startStream()
                    if (navigateToPreview) {
                        navController.navigate("live_preview")
                    }
                },
                {
                    engine.setGoLiveRequested(false)
                    pendingRetryNavigateToPreview = navigateToPreview
                    showScreenCaptureDeniedDialog = true
                }
            )
        } else {
            streamViewModel.startStream()
            if (navigateToPreview) {
                navController.navigate("live_preview")
            }
        }
    }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        if (hasOverlayPermissionCompat(context)) {
            proceedWithMediaProjectionAndStart(pendingGoLiveNavigateToPreview)
        } else {
            RtmpStreamEngine.getInstance(context).setGoLiveRequested(false)
            Toast.makeText(
                context,
                "Overlay permission denied. Tap Skip to stream without floating controls.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun beginGoLiveFlow(navigateToPreview: Boolean) {
        val currentProfile = streamViewModel.selectedProfile.value
        if (currentProfile == null || currentProfile.rtmpUrl.isEmpty()) {
            navController.navigate("rtmp_config?destination=CUSTOM_RTMP")
            return
        }
        RtmpStreamEngine.getInstance(context).setGoLiveRequested(true)
        val floatingEnabled = studioPrefs.isFloatingControlsEnabledSync()
        if (floatingEnabled && !hasOverlayPermissionCompat(context)) {
            pendingGoLiveNavigateToPreview = navigateToPreview
            showOverlayPermissionDialog = true
        } else {
            proceedWithMediaProjectionAndStart(navigateToPreview)
        }
    }

    if (showOverlayPermissionDialog) {
        AlertDialog(
            onDismissRequest = {
                showOverlayPermissionDialog = false
                RtmpStreamEngine.getInstance(context).setGoLiveRequested(false)
            },
            modifier = Modifier.safeDrawingPadding(),
            title = {
                Text("Floating Controls Permission", fontWeight = FontWeight.Bold)
            },
            text = {
                Text("Allow 'Display over other apps' permission for floating controls.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showOverlayPermissionDialog = false
                        try {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            overlayPermissionLauncher.launch(intent)
                        } catch (_: Exception) {
                            try {
                                overlayPermissionLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                            } catch (e: Exception) {
                                RtmpStreamEngine.getInstance(context).setGoLiveRequested(false)
                                Toast.makeText(context, "Unable to open overlay settings", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier.testTag("overlay_permission_allow_button")
                ) {
                    Text("Allow", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showOverlayPermissionDialog = false
                        proceedWithMediaProjectionAndStart(pendingGoLiveNavigateToPreview)
                    },
                    modifier = Modifier.testTag("overlay_permission_skip_button")
                ) {
                    Text("Skip")
                }
            }
        )
    }

    if (showScreenCaptureDeniedDialog) {
        AlertDialog(
            onDismissRequest = {
                showScreenCaptureDeniedDialog = false
                RtmpStreamEngine.getInstance(context).setGoLiveRequested(false)
            },
            modifier = Modifier
                .safeDrawingPadding()
                .testTag("screen_capture_denied_dialog"),
            title = {
                Text("Screen Capture Required", fontWeight = FontWeight.Bold)
            },
            text = {
                Text("Screen capture permission is needed to go live.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showScreenCaptureDeniedDialog = false
                        RtmpStreamEngine.getInstance(context).setGoLiveRequested(true)
                        proceedWithMediaProjectionAndStart(pendingRetryNavigateToPreview)
                    },
                    modifier = Modifier.testTag("screen_capture_retry_button")
                ) {
                    Text("Try Again", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showScreenCaptureDeniedDialog = false
                        RtmpStreamEngine.getInstance(context).setGoLiveRequested(false)
                    },
                    modifier = Modifier.testTag("screen_capture_cancel_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    recoverableSession?.let { crashedSession ->
        AlertDialog(
            modifier = Modifier.safeDrawingPadding(),
            onDismissRequest = {
                crashDialogDismissedForSession = true
                recoverableSession = null
            },
            title = {
                Text("Previous stream stopped. Resume?", fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    "Resumes with your saved RTMP profile and scene. Confirm screen capture once."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        recoverableSession = null
                        LiveStreamService.cancelCrashRecoveryNotification(context)
                        val engine = RtmpStreamEngine.getInstance(context)
                        engine.setGoLiveRequested(true)
                        streamViewModel.prepareCrashRecoverySession(
                            profileId = crashedSession.profileId,
                            activeSceneId = crashedSession.activeSceneId,
                            onPrepared = { _ ->
                                if (shouldRequestMediaProjectionUpFront(engine.mediaProjection != null)) {
                                    onRequestScreenCapture(
                                        {
                                            showScreenCaptureDeniedDialog = false
                                            streamViewModel.startStream()
                                            navController.navigate("live_preview")
                                        },
                                        {
                                            engine.setGoLiveRequested(false)
                                            pendingRetryNavigateToPreview = true
                                            showScreenCaptureDeniedDialog = true
                                        }
                                    )
                                } else {
                                    streamViewModel.startStream()
                                    navController.navigate("live_preview")
                                }
                            },
                            onError = { err ->
                                engine.setGoLiveRequested(false)
                                Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                            }
                        )
                    },
                    modifier = Modifier.testTag("crash_recovery_resume_button")
                ) {
                    Text("Resume", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        crashDialogDismissedForSession = true
                        recoverableSession = null
                        LiveSessionTracker.clear(context)
                        LiveStreamService.cancelCrashRecoveryNotification(context)
                    },
                    modifier = Modifier.testTag("crash_recovery_cancel_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (currentRoute != null && currentRoute != "splash" && dbRecoveryNotice != null) {
        AlertDialog(
            modifier = Modifier
                .safeDrawingPadding()
                .testTag("database_recovery_dialog"),
            onDismissRequest = { AppDatabase.clearRecoveryNotice(context) },
            title = {
                Text("Database Recovery", fontWeight = FontWeight.Bold)
            },
            text = {
                Text(dbRecoveryNotice.orEmpty())
            },
            confirmButton = {
                Button(
                    onClick = {
                        AppDatabase.clearRecoveryNotice(context)
                        if (currentRoute != "settings") {
                            navController.navigate("settings") {
                                launchSingleTop = true
                            }
                        }
                    },
                    modifier = Modifier.testTag("database_recovery_settings_button")
                ) {
                    Text("Open Settings", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { AppDatabase.clearRecoveryNotice(context) },
                    modifier = Modifier.testTag("database_recovery_ok_button")
                ) {
                    Text("OK")
                }
            }
        )
    }

    val activeUpdate = availableUpdate
    if (currentRoute == "home" && !isStreamActive && isUpdatePopupVisible && activeUpdate != null) {
        val isDownloading = updateDownloadState is AppUpdateDownloadState.Downloading
        val isDarkTheme = KuTheme.colors.isDark
        val cardShape = RoundedCornerShape(24.dp)
        val backgroundGradient = remember(isDarkTheme) {
            if (isDarkTheme) {
                Brush.verticalGradient(
                    colors = listOf(
                        KuPurplePrimary,
                        Color(0xFF3E1C96),
                        KuDarkSurfaceElevated,
                        KuDarkBackground
                    )
                )
            } else {
                Brush.verticalGradient(
                    colors = listOf(
                        KuVioletTint,
                        Color(0xFFF6F2FF),
                        Color.White
                    )
                )
            }
        }
        val glowOverlay = remember(isDarkTheme) {
            Brush.radialGradient(
                colors = listOf(
                    if (isDarkTheme) KuPurpleSecondary.copy(alpha = 0.34f) else KuPurpleSecondary.copy(alpha = 0.14f),
                    Color.Transparent
                )
            )
        }
        val titleColor = if (isDarkTheme) Color.White else KuLightText
        val versionColor = if (isDarkTheme) Color.White.copy(alpha = 0.92f) else KuPurplePrimary
        val sectionColor = if (isDarkTheme) KuVioletTint else KuLightText
        val bodyColor = if (isDarkTheme) Color.White.copy(alpha = 0.86f) else KuLightText.copy(alpha = 0.85f)
        val borderColor = if (isDarkTheme) KuPurpleSecondary.copy(alpha = 0.45f) else KuPurplePrimary.copy(alpha = 0.22f)

        Dialog(
            onDismissRequest = {
                if (!isDownloading) {
                    updateManager.dismissForLater()
                }
            },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .safeDrawingPadding()
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 400.dp)
                    .fillMaxWidth()
                    .shadow(elevation = 16.dp, shape = cardShape)
                    .clip(cardShape)
                    .background(backgroundGradient)
                    .background(glowOverlay)
                    .border(width = 1.dp, color = borderColor, shape = cardShape)
                    .testTag("app_update_dialog")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(
                                if (isDarkTheme) Color.White.copy(alpha = 0.16f)
                                else KuPurplePrimary.copy(alpha = 0.14f)
                            )
                            .border(
                                width = 1.dp,
                                color = if (isDarkTheme) Color.White.copy(alpha = 0.28f) else KuPurplePrimary.copy(alpha = 0.28f),
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = "Update available",
                            tint = if (isDarkTheme) Color.White else KuPurplePrimary,
                            modifier = Modifier.size(26.dp)
                        )
                    }

                    Text(
                        text = "Update available",
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = titleColor
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val versionLabel = if (activeUpdate.isPrerelease) {
                            "Version ${activeUpdate.versionName} Beta (Build ${activeUpdate.versionCode})"
                        } else {
                            "Version ${activeUpdate.versionName} (Build ${activeUpdate.versionCode})"
                        }
                        Text(
                            text = versionLabel,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = versionColor,
                            modifier = Modifier.testTag("app_update_version_text")
                        )
                        Text(
                            text = "What's new",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = sectionColor
                        )
                        Text(
                            text = activeUpdate.whatsNew,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = bodyColor
                        )

                        when (val dlState = updateDownloadState) {
                            is AppUpdateDownloadState.Downloading -> {
                                Spacer(modifier = Modifier.height(4.dp))
                                val progressColor = if (isDarkTheme) Color.White else KuPurplePrimary
                                val trackColor = if (isDarkTheme) Color.White.copy(alpha = 0.22f) else KuPurplePrimary.copy(alpha = 0.16f)
                                if (dlState.progress != null) {
                                    LinearProgressIndicator(
                                        progress = { dlState.progress },
                                        color = progressColor,
                                        trackColor = trackColor,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("app_update_progress_bar")
                                    )
                                    Text(
                                        text = "Downloading update... ${(dlState.progress * 100).toInt()}%",
                                        fontSize = 12.sp,
                                        color = bodyColor
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        color = progressColor,
                                        trackColor = trackColor,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("app_update_progress_bar")
                                    )
                                    Text(
                                        text = "Downloading update...",
                                        fontSize = 12.sp,
                                        color = bodyColor
                                    )
                                }
                            }
                            is AppUpdateDownloadState.Error -> {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = dlState.message,
                                    color = if (isDarkTheme) Color(0xFFFFB4AB) else MaterialTheme.colorScheme.error,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                    modifier = Modifier.testTag("app_update_error_text")
                                )
                            }
                            else -> Unit
                        }

                        if (pendingInstallAfterPermission) {
                            Text(
                                text = "Allow 'Install unknown apps' in Settings to continue installation.",
                                fontSize = 12.sp,
                                color = bodyColor
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { updateManager.dismissForLater() },
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (isDarkTheme) Color.White.copy(alpha = 0.35f) else KuPurplePrimary.copy(alpha = 0.32f)
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = titleColor
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("update_later_button")
                        ) {
                            Text("Later", fontWeight = FontWeight.SemiBold)
                        }

                        Button(
                            onClick = {
                                if (updateDownloadState is AppUpdateDownloadState.VerifiedReady) {
                                    triggerInstallOrPermission()
                                } else {
                                    updateManager.startDownloadAndVerify {
                                        triggerInstallOrPermission()
                                    }
                                }
                            },
                            enabled = !isDownloading,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isDarkTheme) Color.White else KuPurplePrimary,
                                contentColor = if (isDarkTheme) KuPurplePrimary else Color.White,
                                disabledContainerColor = if (isDarkTheme) Color.White.copy(alpha = 0.55f) else KuPurplePrimary.copy(alpha = 0.45f),
                                disabledContentColor = if (isDarkTheme) KuPurplePrimary.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.75f)
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("update_now_button")
                        ) {
                            Text("Update now", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = "splash",
        enterTransition = { fadeIn(animationSpec = tween(220)) },
        exitTransition = { fadeOut(animationSpec = tween(180)) },
        popEnterTransition = { fadeIn(animationSpec = tween(220)) },
        popExitTransition = { fadeOut(animationSpec = tween(180)) }
    ) {
        composable("splash") {
            SplashScreen(
                onSplashFinished = {
                    navController.navigate("home") {
                        popUpTo("splash") { inclusive = true }
                    }
                }
            )
        }

        composable("home") {
            val streamState by streamViewModel.streamState.collectAsStateWithLifecycle()
            val selectedProfile by streamViewModel.selectedProfile.collectAsStateWithLifecycle()
            val activeCanvasMode by studioViewModel.activeCanvasMode.collectAsStateWithLifecycle()
            val isHomeLoading by streamViewModel.isHomeLoading.collectAsStateWithLifecycle()

            val initialPermissionsLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions()
            ) { /* Runtime grant status is checked dynamically before camera/mic/notification use */ }

            LaunchedEffect(Unit) {
                if (!studioPrefs.isInitialPermissionsPromptedSync()) {
                    studioPrefs.markInitialPermissionsPrompted()
                    val missing = getMissingStartupRuntimePermissions(context)
                    if (missing.isNotEmpty()) {
                        initialPermissionsLauncher.launch(missing)
                    }
                }
            }

            HomeDashboardScreen(
                streamState = streamState,
                selectedProfile = selectedProfile,
                activeCanvasMode = activeCanvasMode,
                isLoading = isHomeLoading,
                hasAvailableUpdate = availableUpdate != null,
                isBetaUpdate = availableUpdate?.isPrerelease == true,
                onUpdateBannerClick = {
                    if (latestIsStreamActive) {
                        Toast.makeText(
                            context,
                            "Update prompt will open after the live stream ends.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    updateManager.openPopup(isStreamActive = latestIsStreamActive)
                },
                onNavigate = { route -> navController.navigate(route) },
                onStartLiveClick = { beginGoLiveFlow(navigateToPreview = true) },
                onStopLiveClick = { streamViewModel.stopStream() }
            )
        }

        composable("destinations") {
            DestinationSelectScreen(
                onSelectDestination = { dest ->
                    navController.navigate("rtmp_config?destination=${dest.name}")
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = "rtmp_config?destination={destination}",
            arguments = listOf(
                navArgument("destination") {
                    type = NavType.StringType
                    defaultValue = "CUSTOM_RTMP"
                }
            )
        ) { backStackEntry ->
            val destName = backStackEntry.arguments?.getString("destination") ?: "CUSTOM_RTMP"
            val dest = remember(destName) {
                try { StreamDestination.valueOf(destName) } catch (e: Exception) { StreamDestination.CUSTOM_RTMP }
            }
            val selectedProfile by streamViewModel.selectedProfile.collectAsStateWithLifecycle()
            val decryptedKey by streamViewModel.decryptedKey.collectAsStateWithLifecycle()

            RtmpConfigScreen(
                initialDestination = dest,
                savedRtmpUrl = selectedProfile?.rtmpUrl ?: "",
                savedStreamKey = decryptedKey,
                onSaveConfig = { name, destination, url, key, onSuccess, onError ->
                    streamViewModel.saveProfile(
                        name = name,
                        destination = StreamDestination.CUSTOM_RTMP,
                        rtmpUrl = url,
                        streamKey = key,
                        onSuccess = onSuccess,
                        onError = onError
                    )
                },
                onNavigateHome = {
                    navController.navigate("home") {
                        popUpTo("home") { inclusive = true }
                    }
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable("quality") {
            val streamState by streamViewModel.streamState.collectAsStateWithLifecycle()
            val selectedProfile by streamViewModel.selectedProfile.collectAsStateWithLifecycle()
            val decryptedKey by streamViewModel.decryptedKey.collectAsStateWithLifecycle()
            val screenScaleMode by studioViewModel.screenScaleMode.collectAsStateWithLifecycle()
            val activeCanvasMode by studioViewModel.activeCanvasMode.collectAsStateWithLifecycle()
            val isStreamLiveOrConnecting by remember {
                derivedStateOf {
                    streamState == StreamState.LIVE ||
                        streamState == StreamState.STALLED ||
                        streamState == StreamState.CONNECTING ||
                        streamState == StreamState.PREPARING ||
                        streamState == StreamState.RECONNECTING
                }
            }
            StreamQualityScreen(
                currentResolution = selectedProfile?.resolution ?: "1080p",
                currentOrientation = "LANDSCAPE",
                currentFps = selectedProfile?.fps ?: 30,
                currentBitrateKbps = selectedProfile?.videoBitrateKbps ?: 4500,
                currentScaleMode = screenScaleMode,
                activeCanvasMode = activeCanvasMode,
                isLive = isStreamLiveOrConnecting,
                onSelectScaleMode = { mode ->
                    if (!isStreamLiveOrConnecting || mode != ScreenScaleMode.MATCH_SOURCE) {
                        studioViewModel.setScreenScaleMode(mode)
                    }
                },
                onSaveQuality = { res, orientation, fps, bitrate ->
                    if (!isStreamLiveOrConnecting) {
                        selectedProfile?.let { prof ->
                            streamViewModel.saveProfile(
                                name = prof.profileName,
                                destination = prof.destination,
                                rtmpUrl = prof.rtmpUrl,
                                streamKey = decryptedKey,
                                resolution = res,
                                streamOrientation = orientation,
                                fps = fps,
                                videoBitrateKbps = bitrate
                            )
                        }
                    }
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable("permissions") {
            PermissionSetupScreen(
                onPermissionsGranted = { navController.popBackStack() },
                onBack = { navController.popBackStack() }
            )
        }

        composable("live") {
            LivePreviewRoute(
                streamViewModel = streamViewModel,
                onResumeScreenCaptureClick = { onRequestScreenCapture({}, {}) },
                onNavigate = { route -> navController.navigate(route) }
            )
        }

        composable("live_preview") {
            LivePreviewRoute(
                streamViewModel = streamViewModel,
                onResumeScreenCaptureClick = { onRequestScreenCapture({}, {}) },
                onNavigate = { route -> navController.navigate(route) }
            )
        }

        composable("studio") {
            LiveStudioRoute(
                studioViewModel = studioViewModel,
                streamViewModel = streamViewModel,
                onRequestScreenCapture = { onGranted -> onRequestScreenCapture(onGranted, {}) },
                onNavigate = { route -> navController.navigate(route) }
            )
        }

        composable("scenes") {
            val scenes by studioViewModel.allScenes.collectAsStateWithLifecycle()
            val selectedSceneId by studioViewModel.selectedSceneId.collectAsStateWithLifecycle()
            val activeCanvasMode by studioViewModel.activeCanvasMode.collectAsStateWithLifecycle()
            SceneManagerScreen(
                scenes = scenes,
                selectedSceneId = selectedSceneId,
                activeCanvasMode = activeCanvasMode,
                onSelectScene = { id -> studioViewModel.selectScene(id) },
                onCreateScene = { name -> studioViewModel.createScene(name) },
                onRenameScene = { scene, name -> studioViewModel.renameScene(scene, name) },
                onDuplicateScene = { scene -> studioViewModel.duplicateScene(scene) },
                onMoveSceneOrder = { id, up -> studioViewModel.moveSceneOrder(id, up) },
                onDeleteScene = { scene -> studioViewModel.deleteScene(scene) },
                onBack = { navController.popBackStack() }
            )
        }

        composable("sources") {
            val sources by studioViewModel.currentSources.collectAsStateWithLifecycle()
            SourceManagerScreen(
                sources = sources,
                onToggleVisibility = { source -> studioViewModel.toggleSourceVisibility(source) },
                onDeleteSource = { source -> studioViewModel.deleteSource(source) },
                onBack = { navController.popBackStack() }
            )
        }

        composable("camera_settings") {
            CameraSettingsScreen(
                onAddOrUpdateCamera = { shape, isFront, isMirrored ->
                    val shapeStr = if (shape == CameraShape.CIRCULAR) "CIRCULAR" else "RECTANGULAR"
                    val json = "{\"shape\":\"$shapeStr\",\"isFront\":$isFront,\"mirrored\":$isMirrored}"
                    studioViewModel.addSource(SourceType.CAMERA, "Facecam", json)
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable("text_overlay_editor") {
            TextOverlayEditorScreen(
                onAddTextSource = { text, color, bg ->
                    val json = "{\"text\":\"$text\",\"color\":\"$color\",\"bgColor\":\"$bg\",\"fontSize\":18}"
                    studioViewModel.addSource(SourceType.TEXT, "Text: $text", json)
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable("image_overlay_editor") {
            ImageOverlayEditorScreen(
                onAddImageSource = { uri ->
                    val json = "{\"imageUri\":\"$uri\"}"
                    studioViewModel.addSource(SourceType.IMAGE, "Image Overlay", json)
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable("browser_source_editor") {
            BrowserSourceEditorScreen(
                onAddBrowserSource = { url ->
                    val json = com.zerolag.livestudio.capture.BrowserLayerManager.buildConfigJson(url = url)
                    studioViewModel.addSource(SourceType.BROWSER, "Browser Overlay", json)
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable("audio") {
            AudioMixerScreen(
                onBack = { navController.popBackStack() }
            )
        }

        composable("pngtuber") {
            val pngTuberRepo = remember(context) {
                com.zerolag.livestudio.data.repository.PngTuberRepository.getInstance(context)
            }
            val profiles by pngTuberRepo.profiles.collectAsStateWithLifecycle()
            PngTuberManagerScreen(
                profiles = profiles,
                onCreateProfile = { name, s1, s2, s3, s4 ->
                    pngTuberRepo.createCustomProfile(
                        name = name,
                        eyesOpenMouthClosedUri = s1,
                        eyesOpenMouthOpenUri = s2,
                        eyesClosedMouthClosedUri = s3,
                        eyesClosedMouthOpenUri = s4
                    )
                },
                onUpdateProfile = { profileId, newName, s1, s2, s3, s4 ->
                    val updated = pngTuberRepo.updateProfile(
                        profileId = profileId,
                        newName = newName,
                        eyesOpenMouthClosedUri = s1,
                        eyesOpenMouthOpenUri = s2,
                        eyesClosedMouthClosedUri = s3,
                        eyesClosedMouthOpenUri = s4
                    )
                    if (updated != null) {
                        studioViewModel.updatePngTuberProfileNameInAllScenes(profileId, updated.name)
                    }
                },
                onDeleteProfile = { profile ->
                    val deleted = pngTuberRepo.deleteProfile(profile.id)
                    if (deleted) {
                        studioViewModel.removeDeletedPngTuberProfileFromAllScenes(profile.id)
                    }
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable("settings") {
            val screenScaleMode by studioViewModel.screenScaleMode.collectAsStateWithLifecycle()
            val activeCanvasMode by studioViewModel.activeCanvasMode.collectAsStateWithLifecycle()
            val streamState by streamViewModel.streamState.collectAsStateWithLifecycle()
            val selectedProfile by streamViewModel.selectedProfile.collectAsStateWithLifecycle()
            val decryptedKey by streamViewModel.decryptedKey.collectAsStateWithLifecycle()
            val isCanvasModeLocked = streamState == StreamState.LIVE ||
                streamState == StreamState.STALLED ||
                streamState == StreamState.CONNECTING ||
                streamState == StreamState.PREPARING ||
                streamState == StreamState.RECONNECTING ||
                streamState == StreamState.PAUSED
            GeneralSettingsScreen(
                currentScaleMode = screenScaleMode,
                onSelectScaleMode = { mode -> studioViewModel.setScreenScaleMode(mode) },
                activeCanvasMode = activeCanvasMode,
                onSelectCanvasMode = { mode -> studioViewModel.switchCanvasMode(mode) },
                isCanvasModeLocked = isCanvasModeLocked,
                savedRtmpUrl = selectedProfile?.rtmpUrl ?: "",
                savedStreamKey = decryptedKey,
                onNavigate = { route -> navController.navigate(route) }
            )
        }
    }
}

@Composable
private fun LivePreviewRoute(
    streamViewModel: StreamViewModel,
    onResumeScreenCaptureClick: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val streamState by streamViewModel.streamState.collectAsStateWithLifecycle()
    val bitrateKbps by streamViewModel.bitrateKbps.collectAsStateWithLifecycle()
    val fps by streamViewModel.fps.collectAsStateWithLifecycle()
    val durationSeconds by streamViewModel.durationSeconds.collectAsStateWithLifecycle()
    val droppedFrames by streamViewModel.droppedFrames.collectAsStateWithLifecycle()
    val errorMessage by streamViewModel.errorMessage.collectAsStateWithLifecycle()
    val diagnostics by streamViewModel.diagnostics.collectAsStateWithLifecycle()
    val reconnectStatus by streamViewModel.reconnectStatus.collectAsStateWithLifecycle()
    val isScreenCaptureInterrupted by streamViewModel.isScreenCaptureInterrupted.collectAsStateWithLifecycle()
    val isMemoryWarningActive by streamViewModel.isMemoryWarningActive.collectAsStateWithLifecycle()
    val thermalWarning by streamViewModel.thermalWarning.collectAsStateWithLifecycle()

    LivePreviewScreen(
        streamState = streamState,
        bitrateKbps = bitrateKbps,
        fps = fps,
        durationSeconds = durationSeconds,
        droppedFrames = droppedFrames,
        errorMessage = errorMessage,
        diagnostics = diagnostics,
        reconnectStatus = reconnectStatus,
        isScreenCaptureInterrupted = isScreenCaptureInterrupted,
        isMemoryWarningActive = isMemoryWarningActive,
        thermalWarning = thermalWarning,
        onResumeScreenCaptureClick = onResumeScreenCaptureClick,
        onStopLiveClick = { streamViewModel.stopStream() },
        onNavigate = onNavigate
    )
}

@Composable
private fun LiveStudioRoute(
    studioViewModel: StudioViewModel,
    streamViewModel: StreamViewModel,
    onRequestScreenCapture: (onConsentGranted: () -> Unit) -> Unit,
    onNavigate: (String) -> Unit
) {
    val scenes by studioViewModel.allScenes.collectAsStateWithLifecycle()
    val selectedSceneId by studioViewModel.selectedSceneId.collectAsStateWithLifecycle()
    val sources by studioViewModel.currentSources.collectAsStateWithLifecycle()
    val selectedSourceId by studioViewModel.selectedSourceId.collectAsStateWithLifecycle()
    val streamState by streamViewModel.streamState.collectAsStateWithLifecycle()
    val isBrbActive by studioViewModel.isBrbActive.collectAsStateWithLifecycle()
    val selectedProfile by streamViewModel.selectedProfile.collectAsStateWithLifecycle()
    val canvasDimensions by studioViewModel.canvasDimensions.collectAsStateWithLifecycle()
    val activeCanvasMode by studioViewModel.activeCanvasMode.collectAsStateWithLifecycle()
    val screenScaleMode by studioViewModel.screenScaleMode.collectAsStateWithLifecycle()
    val screenLookSettings by studioViewModel.screenLookSettings.collectAsStateWithLifecycle()
    val captureWarning by studioViewModel.captureWarning.collectAsStateWithLifecycle()
    val reconnectStatus by streamViewModel.reconnectStatus.collectAsStateWithLifecycle()
    val durationSeconds by streamViewModel.durationSeconds.collectAsStateWithLifecycle()
    val isScreenCaptureInterrupted by streamViewModel.isScreenCaptureInterrupted.collectAsStateWithLifecycle()
    val isMemoryWarningActive by streamViewModel.isMemoryWarningActive.collectAsStateWithLifecycle()
    val thermalWarning by streamViewModel.thermalWarning.collectAsStateWithLifecycle()
    val isStudioLoading by studioViewModel.isStudioLoading.collectAsStateWithLifecycle()
    val bitrateKbps by streamViewModel.bitrateKbps.collectAsStateWithLifecycle()
    val fps by streamViewModel.fps.collectAsStateWithLifecycle()
    val micVolume by streamViewModel.micVolume.collectAsStateWithLifecycle()
    val isMicMuted by streamViewModel.isMicMuted.collectAsStateWithLifecycle()
    val internalVolume by streamViewModel.internalVolume.collectAsStateWithLifecycle()
    val isInternalMuted by streamViewModel.isInternalMuted.collectAsStateWithLifecycle()

    LiveStudioScreen(
        scenes = scenes,
        selectedSceneId = selectedSceneId,
        sources = sources,
        selectedSourceId = selectedSourceId,
        isLoading = isStudioLoading,
        streamState = streamState,
        isBrbActive = isBrbActive,
        selectedProfile = selectedProfile,
        canvasDimensions = canvasDimensions,
        activeCanvasMode = activeCanvasMode,
        onSelectCanvasMode = { mode -> studioViewModel.switchCanvasMode(mode) },
        screenScaleMode = screenScaleMode,
        screenLookSettings = screenLookSettings,
        onUpdateScreenLook = { look -> studioViewModel.setScreenLookSettings(look) },
        onResetScreenLook = { studioViewModel.resetScreenLookSettings() },
        captureWarning = captureWarning,
        reconnectStatus = reconnectStatus,
        durationSeconds = durationSeconds,
        isScreenCaptureInterrupted = isScreenCaptureInterrupted,
        isMemoryWarningActive = isMemoryWarningActive,
        thermalWarning = thermalWarning,
        onResumeScreenCaptureClick = { onRequestScreenCapture {} },
        onSelectScaleMode = { mode -> studioViewModel.setScreenScaleMode(mode) },
        onSelectScene = { id -> studioViewModel.selectScene(id) },
        onSelectSource = { id -> studioViewModel.selectSource(id) },
        onUpdateSourcePosition = { id, x, y -> studioViewModel.updateSourcePosition(id, x, y) },
        onUpdateSourceTransform = { id, x, y, w, h, rot -> studioViewModel.updateSourceTransform(id, x, y, w, h, rot) },
        onUpdateSourceSizePercent = { id, pct -> studioViewModel.updateSourceSizePercent(id, pct) },
        onUpdateSourceOpacity = { id, op -> studioViewModel.updateSourceOpacity(id, op) },
        onUpdateSourceLock = { id, lock -> studioViewModel.updateSourceLock(id, lock) },
        onUpdateSourceConfig = { id, cfg -> studioViewModel.updateSourceConfig(id, cfg) },
        onMoveSourceZOrder = { id, up -> studioViewModel.moveSourceZOrder(id, up) },
        onToggleSourceVisibility = { source -> studioViewModel.toggleSourceVisibility(source) },
        onDeleteSource = { source -> studioViewModel.deleteSource(source) },
        onClearCanvas = { studioViewModel.clearCurrentSceneSources() },
        onAddSource = { type, name, cfg -> studioViewModel.addSource(type, name, cfg) },
        onResetScreenLayout = { studioViewModel.resetScreenSourceLayout() },
        onToggleBrb = { studioViewModel.toggleBrb() },
        onRequestScreenCapture = onRequestScreenCapture,
        onNavigate = onNavigate,
        bitrateKbps = bitrateKbps,
        fps = fps,
        micVolume = micVolume,
        isMicMuted = isMicMuted,
        internalVolume = internalVolume,
        isInternalMuted = isInternalMuted,
        onSetMicVolume = { vol -> streamViewModel.setMicVolume(vol) },
        onToggleMicMute = { streamViewModel.setMicMuted(!isMicMuted) },
        onSetInternalVolume = { vol -> streamViewModel.setInternalVolume(vol) },
        onToggleInternalMute = { streamViewModel.setInternalMuted(!isInternalMuted) }
    )
}
