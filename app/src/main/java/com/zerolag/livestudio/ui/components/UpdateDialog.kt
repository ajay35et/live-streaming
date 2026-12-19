package com.zerolag.livestudio.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.KuCtaPink
import com.example.ui.theme.KuCtaPurple
import com.example.ui.theme.KuCtaViolet
import com.example.ui.theme.KuDarkBackground
import com.example.ui.theme.KuDarkSurfaceElevated
import com.example.ui.theme.KuLightText
import com.example.ui.theme.KuPurplePrimary
import com.example.ui.theme.KuPurpleSecondary
import com.example.ui.theme.KuTheme
import com.example.ui.theme.KuVioletTint
import com.zerolag.livestudio.update.AppUpdateDownloadState
import com.zerolag.livestudio.update.AppUpdateInfo

@Composable
fun KuUpdateDialog(
    activeUpdate: AppUpdateInfo,
    updateDownloadState: AppUpdateDownloadState,
    pendingInstallAfterPermission: Boolean,
    isDownloading: Boolean,
    onLaterClick: () -> Unit,
    onUpdateNowClick: () -> Unit
) {
    val isColorful = KuTheme.isColorful
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    Dialog(
        onDismissRequest = {
            if (!isDownloading) {
                onLaterClick()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        when {
            isTrendy -> TrendyUpdateDialogCard(
                activeUpdate = activeUpdate,
                updateDownloadState = updateDownloadState,
                pendingInstallAfterPermission = pendingInstallAfterPermission,
                isDownloading = isDownloading,
                onLaterClick = onLaterClick,
                onUpdateNowClick = onUpdateNowClick
            )
            isFresh -> FreshUpdateDialogCard(
                activeUpdate = activeUpdate,
                updateDownloadState = updateDownloadState,
                pendingInstallAfterPermission = pendingInstallAfterPermission,
                isDownloading = isDownloading,
                onLaterClick = onLaterClick,
                onUpdateNowClick = onUpdateNowClick
            )
            isColorful -> ColorfulUpdateDialogCard(
                activeUpdate = activeUpdate,
                updateDownloadState = updateDownloadState,
                pendingInstallAfterPermission = pendingInstallAfterPermission,
                isDownloading = isDownloading,
                onLaterClick = onLaterClick,
                onUpdateNowClick = onUpdateNowClick
            )
            else -> DefaultUpdateDialogCard(
                activeUpdate = activeUpdate,
                updateDownloadState = updateDownloadState,
                pendingInstallAfterPermission = pendingInstallAfterPermission,
                isDownloading = isDownloading,
                onLaterClick = onLaterClick,
                onUpdateNowClick = onUpdateNowClick
            )
        }
    }
}

@Composable
private fun DefaultUpdateDialogCard(
    activeUpdate: AppUpdateInfo,
    updateDownloadState: AppUpdateDownloadState,
    pendingInstallAfterPermission: Boolean,
    isDownloading: Boolean,
    onLaterClick: () -> Unit,
    onUpdateNowClick: () -> Unit
) {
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
                    onClick = onLaterClick,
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
                    onClick = onUpdateNowClick,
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

@Composable
private fun ColorfulUpdateDialogCard(
    activeUpdate: AppUpdateInfo,
    updateDownloadState: AppUpdateDownloadState,
    pendingInstallAfterPermission: Boolean,
    isDownloading: Boolean,
    onLaterClick: () -> Unit,
    onUpdateNowClick: () -> Unit
) {
    val colors = KuTheme.colors
    val isDarkTheme = colors.isDark
    val reducedMotion = KuTheme.reducedMotion
    val cardShape = RoundedCornerShape(24.dp)
    val iconShape = RoundedCornerShape(18.dp)
    val btnShape = RoundedCornerShape(14.dp)

    val backgroundGradient = remember(isDarkTheme) {
        if (isDarkTheme) {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF4C1D95),
                    Color(0xFF2A1A5E),
                    Color(0xFF1B2338),
                    Color(0xFF0B0F1A)
                )
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    Color(0xFFF3E8FF),
                    Color(0xFFFDF2F8),
                    Color.White
                )
            )
        }
    }
    val borderColor = if (isDarkTheme) {
        Color(0xFF873EFF).copy(alpha = 0.50f)
    } else {
        Color(0xFF7C3AED).copy(alpha = 0.28f)
    }
    val titleColor = if (isDarkTheme) Color.White else colors.textPrimary
    val sectionColor = if (isDarkTheme) KuVioletTint else colors.textPrimary
    val bodyColor = (if (isDarkTheme) Color.White else colors.textPrimary).copy(alpha = 0.86f)
    val versionChipBg = remember {
        Brush.horizontalGradient(
            colors = listOf(
                Color(0xFF7C3AED).copy(alpha = 0.18f),
                Color(0xFFEC4899).copy(alpha = 0.18f)
            )
        )
    }
    val versionChipBorder = Color(0xFF7C3AED).copy(alpha = 0.35f)
    val versionTextColor = if (isDarkTheme) Color.White else KuPurplePrimary
    val iconTileBrush = remember {
        Brush.linearGradient(listOf(Color(0xFF7C3AED), Color(0xFFEC4899)))
    }
    val progressGradient = remember {
        Brush.horizontalGradient(
            colors = listOf(
                Color(0xFF0EA5E9),
                Color(0xFF7C3AED),
                Color(0xFFEC4899)
            )
        )
    }
    val disabledCtaBrush = remember {
        Brush.horizontalGradient(
            colors = listOf(
                KuCtaPurple.copy(alpha = 0.50f),
                KuCtaViolet.copy(alpha = 0.50f),
                KuCtaPink.copy(alpha = 0.50f)
            )
        )
    }
    val bulletDotBrushes = remember {
        listOf(
            Brush.linearGradient(listOf(Color(0xFF7C3AED), Color(0xFFEC4899))),
            Brush.linearGradient(listOf(Color(0xFFF97316), Color(0xFFEAB308))),
            Brush.linearGradient(listOf(Color(0xFF3B82F6), Color(0xFF06B6D4))),
            Brush.linearGradient(listOf(Color(0xFF10B981), Color(0xFF84CC16)))
        )
    }

    var visible by remember { mutableStateOf(reducedMotion) }
    LaunchedEffect(reducedMotion) {
        visible = true
    }

    val cardContent: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .safeDrawingPadding()
                .padding(horizontal = 24.dp)
                .widthIn(max = 400.dp)
                .fillMaxWidth()
                .shadow(
                    elevation = 20.dp,
                    shape = cardShape,
                    spotColor = Color(0xFF7C3AED).copy(alpha = 0.38f),
                    ambientColor = Color(0xFF7C3AED).copy(alpha = 0.24f)
                )
                .clip(cardShape)
                .background(backgroundGradient)
                .border(width = 1.dp, color = borderColor, shape = cardShape)
                .testTag("app_update_dialog")
        ) {
            // Decorative corner glows behind content
            Canvas(modifier = Modifier.matchParentSize()) {
                val pinkRadius = 220.dp.toPx()
                val pinkCenter = Offset(size.width, 0f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFFEC4899).copy(alpha = if (isDarkTheme) 0.38f else 0.28f),
                            Color.Transparent
                        ),
                        center = pinkCenter,
                        radius = pinkRadius
                    ),
                    radius = pinkRadius,
                    center = pinkCenter
                )
                val cyanRadius = 200.dp.toPx()
                val cyanCenter = Offset(0f, size.height)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF0EA5E9).copy(alpha = if (isDarkTheme) 0.28f else 0.22f),
                            Color.Transparent
                        ),
                        center = cyanCenter,
                        radius = cyanRadius
                    ),
                    radius = cyanRadius,
                    center = cyanCenter
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .shadow(
                            elevation = 10.dp,
                            shape = iconShape,
                            spotColor = Color(0xFF7C3AED).copy(alpha = 0.55f),
                            ambientColor = Color(0xFFEC4899).copy(alpha = 0.35f)
                        )
                        .clip(iconShape)
                        .background(iconTileBrush),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = "Update available",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }

                Text(
                    text = "Update available",
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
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
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(versionChipBg)
                            .border(width = 1.dp, color = versionChipBorder, shape = CircleShape)
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = versionLabel,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = versionTextColor,
                            modifier = Modifier.testTag("app_update_version_text")
                        )
                    }

                    Text(
                        text = "What's new",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = sectionColor
                    )

                    val noteLines = remember(activeUpdate.whatsNew) {
                        activeUpdate.whatsNew.lines().filter { it.isNotBlank() }
                    }
                    if (noteLines.size > 1) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            noteLines.forEachIndexed { idx, line ->
                                val dotBrush = bulletDotBrushes[idx % bulletDotBrushes.size]
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 6.dp)
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(dotBrush)
                                    )
                                    Text(
                                        text = line,
                                        fontSize = 13.sp,
                                        lineHeight = 19.sp,
                                        color = bodyColor
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = activeUpdate.whatsNew,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = bodyColor
                        )
                    }

                    when (val dlState = updateDownloadState) {
                        is AppUpdateDownloadState.Downloading -> {
                            Spacer(modifier = Modifier.height(4.dp))
                            val trackColor = KuPurplePrimary.copy(alpha = 0.18f)
                            if (dlState.progress != null) {
                                val fraction = dlState.progress.coerceIn(0f, 1f)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(CircleShape)
                                        .background(trackColor)
                                        .testTag("app_update_progress_bar")
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(fraction)
                                            .fillMaxHeight()
                                            .clip(CircleShape)
                                            .background(progressGradient)
                                    )
                                }
                                Text(
                                    text = "Downloading update... ${(dlState.progress * 100).toInt()}%",
                                    fontSize = 12.sp,
                                    color = bodyColor
                                )
                            } else {
                                LinearProgressIndicator(
                                    color = Color(0xFF7C3AED),
                                    trackColor = trackColor,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(CircleShape)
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
                                color = if (isDarkTheme) Color(0xFFFFB4AB) else Color(0xFFF43F5E),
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
                        onClick = onLaterClick,
                        border = BorderStroke(
                            width = 1.dp,
                            color = Color(0xFF7C3AED).copy(alpha = 0.40f)
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = titleColor
                        ),
                        shape = btnShape,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("update_later_button")
                    ) {
                        Text("Later", fontWeight = FontWeight.SemiBold)
                    }

                    Button(
                        onClick = onUpdateNowClick,
                        enabled = !isDownloading,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            contentColor = Color.White,
                            disabledContentColor = Color.White.copy(alpha = 0.85f)
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        shape = btnShape,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .then(
                                if (!isDownloading) {
                                    Modifier.shadow(
                                        elevation = 10.dp,
                                        shape = btnShape,
                                        spotColor = KuCtaPurple.copy(alpha = 0.55f),
                                        ambientColor = KuCtaPink.copy(alpha = 0.35f)
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .clip(btnShape)
                            .background(if (!isDownloading) kuPrimaryCtaBrush() else disabledCtaBrush)
                            .testTag("update_now_button")
                    ) {
                        Text("Update now", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (reducedMotion) {
        cardContent()
    } else {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.96f, animationSpec = tween(180))
        ) {
            cardContent()
        }
    }
}

@Composable
private fun FreshUpdateDialogCard(
    activeUpdate: AppUpdateInfo,
    updateDownloadState: AppUpdateDownloadState,
    pendingInstallAfterPermission: Boolean,
    isDownloading: Boolean,
    onLaterClick: () -> Unit,
    onUpdateNowClick: () -> Unit
) {
    val colors = KuTheme.colors
    Box(
        modifier = Modifier
            .safeDrawingPadding()
            .padding(horizontal = 24.dp)
            .widthIn(max = 400.dp)
            .fillMaxWidth()
            .freshCard(cornerRadius = 28.dp)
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
                        .size(64.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(colors.freshPurple),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = "Update available",
                        tint = Color.White,
                        modifier = Modifier.size(32.dp)
                    )
                }

                Text(
                    text = "Update available",
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 22.sp,
                    color = colors.textPrimary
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
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accentSoft)
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = versionLabel,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = colors.onAccentSoft,
                            modifier = Modifier.testTag("app_update_version_text")
                        )
                    }

                    Text(
                        text = "What's new",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = colors.textPrimary
                    )

                    Text(
                        text = activeUpdate.whatsNew,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = colors.textPrimary.copy(alpha = 0.86f)
                    )

                    when (val dlState = updateDownloadState) {
                        is AppUpdateDownloadState.Downloading -> {
                            Spacer(modifier = Modifier.height(4.dp))
                            if (dlState.progress != null) {
                                val fraction = dlState.progress.coerceIn(0f, 1f)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(CircleShape)
                                        .background(colors.accentSoft)
                                        .testTag("app_update_progress_bar")
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(fraction)
                                            .fillMaxHeight()
                                            .clip(CircleShape)
                                            .background(colors.freshPurple)
                                    )
                                }
                                Text(
                                    text = "Downloading update... ${(dlState.progress * 100).toInt()}%",
                                    fontSize = 12.sp,
                                    color = colors.textMuted
                                )
                            } else {
                                LinearProgressIndicator(
                                    color = colors.freshPurple,
                                    trackColor = colors.accentSoft,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(CircleShape)
                                        .testTag("app_update_progress_bar")
                                )
                                Text(
                                    text = "Downloading update...",
                                    fontSize = 12.sp,
                                    color = colors.textMuted
                                )
                            }
                        }
                        is AppUpdateDownloadState.Error -> {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = dlState.message,
                                color = colors.liveRed,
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
                            color = colors.textMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onLaterClick,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.surfaceElevated,
                            contentColor = colors.textPrimary
                        ),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("update_later_button")
                    ) {
                        Text("Later", fontWeight = FontWeight.SemiBold)
                    }

                    Button(
                        onClick = onUpdateNowClick,
                        enabled = !isDownloading,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            contentColor = Color.White,
                            disabledContentColor = Color.White.copy(alpha = 0.85f)
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .freshPrimaryButton(colors.freshPink, cornerRadius = 16.dp, enabled = !isDownloading)
                            .testTag("update_now_button")
                    ) {
                        Text("Update now", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
}

@Composable
private fun TrendyUpdateDialogCard(
    activeUpdate: AppUpdateInfo,
    updateDownloadState: AppUpdateDownloadState,
    pendingInstallAfterPermission: Boolean,
    isDownloading: Boolean,
    onLaterClick: () -> Unit,
    onUpdateNowClick: () -> Unit
) {
    val colors = KuTheme.colors
    Box(
        modifier = Modifier
            .safeDrawingPadding()
            .padding(horizontal = 24.dp)
            .widthIn(max = 400.dp)
            .fillMaxWidth()
            .trendyCard(cornerRadius = 28.dp, containerColor = colors.surface)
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
                    .size(60.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(colors.trendyPink),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = "Update available",
                    tint = colors.trendyAccentPink,
                    modifier = Modifier.size(30.dp)
                )
            }

            Text(
                text = "Update available",
                fontWeight = FontWeight.ExtraBold,
                fontSize = 22.sp,
                color = colors.textPrimary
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
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(colors.trendyGreen)
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = versionLabel,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = colors.textPrimary,
                        modifier = Modifier.testTag("app_update_version_text")
                    )
                }

                Text(
                    text = "What's new",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = colors.textPrimary
                )

                Text(
                    text = activeUpdate.whatsNew,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = colors.textMuted
                )

                when (val dlState = updateDownloadState) {
                    is AppUpdateDownloadState.Downloading -> {
                        Spacer(modifier = Modifier.height(4.dp))
                        if (dlState.progress != null) {
                            val fraction = dlState.progress.coerceIn(0f, 1f)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(CircleShape)
                                    .background(colors.surfaceElevated)
                                    .testTag("app_update_progress_bar")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(fraction)
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(colors.trendyAccentGreen)
                                )
                            }
                            Text(
                                text = "Downloading update... ${(dlState.progress * 100).toInt()}%",
                                fontSize = 12.sp,
                                color = colors.textMuted
                            )
                        } else {
                            LinearProgressIndicator(
                                color = colors.trendyAccentGreen,
                                trackColor = colors.surfaceElevated,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(CircleShape)
                                    .testTag("app_update_progress_bar")
                            )
                            Text(
                                text = "Downloading update...",
                                fontSize = 12.sp,
                                color = colors.textMuted
                            )
                        }
                    }
                    is AppUpdateDownloadState.Error -> {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = dlState.message,
                            color = colors.trendyAccentPink,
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
                        color = colors.textMuted
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onLaterClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.textPrimary
                    ),
                    shape = CircleShape,
                    modifier = Modifier
                        .heightIn(min = 50.dp)
                        .testTag("update_later_button")
                ) {
                    Text("Later", fontWeight = FontWeight.SemiBold)
                }

                Button(
                    onClick = onUpdateNowClick,
                    enabled = !isDownloading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.trendyPillBg,
                        disabledContainerColor = colors.trendyPillBg.copy(alpha = 0.45f),
                        contentColor = colors.trendyPillContent,
                        disabledContentColor = colors.trendyPillContent.copy(alpha = 0.7f)
                    ),
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    shape = CircleShape,
                    modifier = Modifier
                        .heightIn(min = 50.dp)
                        .testTag("update_now_button")
                ) {
                    Text("Update now", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

