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
import com.example.ui.theme.KuTheme
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.PermissionStatus
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Required Permissions", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                windowInsets = kuTopBarInsets()
            )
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
                isGranted = permissionState.permissions.find { it.permission == Manifest.permission.CAMERA }?.status?.let {
                    it is PermissionStatus.Granted
                } ?: false
            )

            PermissionCard(
                title = "Microphone Access",
                description = "Required for live voice and audio mixing",
                icon = Icons.Rounded.Mic,
                isGranted = permissionState.permissions.find { it.permission == Manifest.permission.RECORD_AUDIO }?.status?.let {
                    it is PermissionStatus.Granted
                } ?: false
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                PermissionCard(
                    title = "Notifications",
                    description = "Required for live stream controls and alerts",
                    icon = Icons.Rounded.Notifications,
                    isGranted = permissionState.permissions.find { it.permission == Manifest.permission.POST_NOTIFICATIONS }?.status?.let {
                        it is PermissionStatus.Granted
                    } ?: false
                )
            }

            PermissionCard(
                title = "Screen Capture",
                description = "Requested when you tap Start Live for gameplay",
                icon = Icons.Rounded.ScreenShare,
                isGranted = true
            )

            Spacer(modifier = Modifier.weight(1f))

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
                    .height(52.dp)
                    .testTag("grant_permissions_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(14.dp)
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
    isGranted: Boolean
) {
    val colors = KuTheme.colors
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.border, RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = title, tint = colors.primary, modifier = Modifier.size(26.dp))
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
