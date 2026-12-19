package com.zerolag.livestudio.ui.screens

import android.Manifest
import android.os.Build
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuTheme
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.PermissionStatus
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import com.zerolag.livestudio.ui.components.FreshScreenHeader
import com.zerolag.livestudio.ui.components.KuGradientIconTile
import com.zerolag.livestudio.ui.components.TrendyScreenHeader
import com.zerolag.livestudio.ui.components.freshPrimaryButton
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuPrimaryCtaBrush
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
import com.zerolag.livestudio.ui.components.trendyPillButton
import com.zerolag.livestudio.util.getStartupNormalRuntimePermissions

@OptIn(ExperimentalPermissionsApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PermissionSetupScreen(
    onPermissionsGranted: () -> Unit,
    onBack: () -> Unit
) {
    val colors = KuTheme.colors
    val permissionList = remember { getStartupNormalRuntimePermissions() }
    val permissionState = rememberMultiplePermissionsState(
        permissions = permissionList
    )

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy

    Scaffold(
        topBar = {
            when {
                isTrendy -> TrendyScreenHeader(title = "Required Permissions", onBack = onBack)
                isFresh -> FreshScreenHeader(title = "Required Permissions", onBack = onBack)
                else -> TopAppBar(
                    title = { Text("Required Permissions", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                    windowInsets = kuTopBarInsets()
                )
            }
        },
        containerColor = colors.background,
        contentWindowInsets = kuSafeScreenInsets(),
        modifier = Modifier.testTag("permission_setup_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "KU LIVE requires the following device permissions for live broadcasting:",
                color = colors.textMuted,
                fontSize = 13.sp
            )

            PermissionCard(
                title = "Camera Access",
                description = "Required for facecam and camera overlays",
                icon = Icons.Rounded.CameraAlt,
                accent = KuAccent.PURPLE_MAGENTA,
                isGranted = permissionState.permissions.find { it.permission == Manifest.permission.CAMERA }?.status?.let {
                    it is PermissionStatus.Granted
                } ?: false
            )

            PermissionCard(
                title = "Microphone Access",
                description = "Required for live voice and audio mixing",
                icon = Icons.Rounded.Mic,
                accent = KuAccent.PINK_ROSE,
                isGranted = permissionState.permissions.find { it.permission == Manifest.permission.RECORD_AUDIO }?.status?.let {
                    it is PermissionStatus.Granted
                } ?: false
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                PermissionCard(
                    title = "Notifications",
                    description = "Required for live stream controls and alerts",
                    icon = Icons.Rounded.Notifications,
                    accent = KuAccent.AMBER_GOLD,
                    isGranted = permissionState.permissions.find { it.permission == Manifest.permission.POST_NOTIFICATIONS }?.status?.let {
                        it is PermissionStatus.Granted
                    } ?: false
                )
            }

            PermissionCard(
                title = "Screen Capture",
                description = "Requested when you tap Start Live for gameplay",
                icon = Icons.Rounded.ScreenShare,
                accent = KuAccent.CYAN_BLUE,
                isGranted = true
            )

            Spacer(modifier = Modifier.weight(1f))

            val isColorful = KuTheme.isColorful
            Button(
                onClick = {
                    if (permissionState.allPermissionsGranted) {
                        onPermissionsGranted()
                    } else {
                        permissionState.launchMultiplePermissionRequest()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTrendy) 58.dp else 52.dp)
                    .then(
                        when {
                            isTrendy -> Modifier.trendyPillButton(colors.trendyPillBg)
                            isFresh -> Modifier.freshPrimaryButton(colors.freshPurple, cornerRadius = 16.dp)
                            isColorful -> Modifier.clip(RoundedCornerShape(14.dp)).background(kuPrimaryCtaBrush())
                            else -> Modifier
                        }
                    )
                    .testTag("grant_permissions_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isTrendy || isFresh || isColorful) Color.Transparent else colors.primary,
                    contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                ),
                shape = RoundedCornerShape(if (isTrendy) 999.dp else if (isFresh) 16.dp else 14.dp)
            ) {
                Text(
                    text = if (permissionState.allPermissionsGranted) "Permissions Ready — Continue" else "Grant Permissions",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }
        }
    }
}

@Composable
fun PermissionCard(
    title: String,
    description: String,
    icon: ImageVector,
    isGranted: Boolean,
    accent: KuAccent = KuAccent.PURPLE_MAGENTA
) {
    val colors = KuTheme.colors
    val isColorful = KuTheme.isColorful
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .kuAccentCard(
                accent,
                cornerRadius = if (isTrendy) 24.dp else 16.dp,
                selected = isGranted && (isColorful || isTrendy)
            ),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        shape = RoundedCornerShape(if (isTrendy) 24.dp else 16.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isColorful || isFresh || isTrendy) {
                KuGradientIconTile(
                    icon = icon,
                    contentDescription = title,
                    accent = accent,
                    fallbackColor = colors.primary,
                    size = 40.dp,
                    iconSize = 22.dp,
                    cornerRadius = 12.dp
                )
            } else {
                Icon(imageVector = icon, contentDescription = title, tint = colors.primary, modifier = Modifier.size(26.dp))
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(text = description, color = colors.textMuted, fontSize = 12.sp)
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = if (isGranted) Icons.Rounded.CheckCircle else Icons.Rounded.Error,
                contentDescription = if (isGranted) "Granted" else "Needed",
                tint = if (isGranted) colors.success else colors.warningOrange
            )
        }
    }
}
