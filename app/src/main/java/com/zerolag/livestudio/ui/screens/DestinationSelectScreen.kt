package com.zerolag.livestudio.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.StreamDestination
import com.zerolag.livestudio.ui.components.FreshScreenHeader
import com.zerolag.livestudio.ui.components.KuGradientIconTile
import com.zerolag.livestudio.ui.components.TrendyScreenHeader
import com.zerolag.livestudio.ui.components.freshPrimaryButton
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuPrimaryCtaBrush
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
import com.zerolag.livestudio.ui.components.trendyPillButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DestinationSelectScreen(
    onSelectDestination: (StreamDestination) -> Unit,
    onBack: () -> Unit
) {
    val colors = KuTheme.colors
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    Scaffold(
        topBar = {
            when {
                isTrendy -> TrendyScreenHeader(title = "Select Destination", onBack = onBack)
                isFresh -> FreshScreenHeader(title = "Select Destination", onBack = onBack)
                else -> TopAppBar(
                    title = { Text("Select Destination", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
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
        modifier = Modifier.testTag("destination_select_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(text = "Streaming destination", color = colors.textMuted, fontSize = 13.sp)

            val destination = StreamDestination.CUSTOM_RTMP
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .kuAccentCard(KuAccent.CYAN_BLUE, cornerRadius = if (isTrendy) 24.dp else 16.dp, selected = true)
                    .clickable { onSelectDestination(destination) }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KuGradientIconTile(
                    icon = Icons.Rounded.RssFeed,
                    contentDescription = destination.displayName,
                    accent = KuAccent.CYAN_BLUE,
                    fallbackColor = colors.primary,
                    size = 44.dp,
                    iconSize = 26.dp,
                    cornerRadius = 12.dp
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column {
                    Text(text = "Custom RTMP Live", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        text = "Connect to any custom RTMP or RTMPS ingest server",
                        color = colors.textMuted,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RtmpConfigScreen(
    initialDestination: StreamDestination,
    savedRtmpUrl: String,
    savedStreamKey: String,
    onSaveConfig: (
        name: String,
        dest: StreamDestination,
        url: String,
        key: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) -> Unit,
    onNavigateHome: () -> Unit = {},
    onBack: () -> Unit
) {
    val colors = KuTheme.colors
    var profileName by remember { mutableStateOf("${initialDestination.displayName} Config") }
    var rtmpUrl by remember { mutableStateOf(if (savedRtmpUrl.isNotEmpty()) savedRtmpUrl else initialDestination.defaultRtmpServer) }
    var streamKey by remember { mutableStateOf(savedStreamKey) }
    var isKeyVisible by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    val isConfigured = savedRtmpUrl.isNotBlank() && savedStreamKey.isNotBlank()
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy

    Scaffold(
        topBar = {
            when {
                isTrendy -> TrendyScreenHeader(
                    title = "RTMP Settings",
                    onBack = if (isSaving) null else onBack,
                    actions = {
                        Box(
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (isConfigured) colors.trendyGreen
                                    else colors.trendyYellow
                                )
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                .testTag("rtmp_saved_status_badge")
                        ) {
                            Text(
                                text = if (isConfigured) "Saved" else "Not Set",
                                color = if (isConfigured) colors.trendyAccentGreen else colors.trendyAccentOrange,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                )
                isFresh -> FreshScreenHeader(
                    title = "RTMP Settings",
                    onBack = if (isSaving) null else onBack,
                    actions = {
                        Box(
                            modifier = Modifier
                                .padding(end = 10.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (isConfigured) colors.freshGreen
                                    else colors.freshYellow
                                )
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                .testTag("rtmp_saved_status_badge")
                        ) {
                            Text(
                                text = if (isConfigured) "Saved" else "Not Set",
                                color = if (isConfigured) Color.White else Color(0xFF1A1530),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                )
                else -> TopAppBar(
                    title = { Text("RTMP Settings", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        IconButton(onClick = onBack, enabled = !isSaving, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                        }
                    },
                    actions = {
                        Box(
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isConfigured) colors.success.copy(alpha = 0.16f) else colors.warningOrange.copy(alpha = 0.16f))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                .testTag("rtmp_saved_status_badge")
                        ) {
                            Text(
                                text = if (isConfigured) "Saved" else "Not Set",
                                color = if (isConfigured) colors.success else colors.warningOrange,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                    windowInsets = kuTopBarInsets()
                )
            }
        },
        containerColor = colors.background,
        contentWindowInsets = kuSafeScreenInsets(),
        modifier = Modifier.testTag("rtmp_config_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            OutlinedTextField(
                value = profileName,
                onValueChange = { profileName = it; validationError = null },
                label = { Text("Profile Name") },
                enabled = !isSaving,
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedBorderColor = colors.primary,
                    unfocusedBorderColor = colors.border,
                    focusedLabelColor = colors.primary,
                    unfocusedLabelColor = colors.textMuted
                ),
                modifier = Modifier.fillMaxWidth().testTag("profile_name_input")
            )

            OutlinedTextField(
                value = rtmpUrl,
                onValueChange = { rtmpUrl = it; validationError = null },
                label = { Text("RTMP Server URL") },
                enabled = !isSaving,
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedBorderColor = colors.primary,
                    unfocusedBorderColor = colors.border,
                    focusedLabelColor = colors.primary,
                    unfocusedLabelColor = colors.textMuted
                ),
                modifier = Modifier.fillMaxWidth().testTag("rtmp_url_input")
            )

            OutlinedTextField(
                value = streamKey,
                onValueChange = { streamKey = it; validationError = null },
                label = { Text("Stream Key") },
                enabled = !isSaving,
                singleLine = true,
                visualTransformation = if (isKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                if (streamKey.isNotBlank()) {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("KU LIVE Stream Key", streamKey))
                                    Toast.makeText(context, "Stream key copied", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "Stream key is empty", Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = !isSaving,
                            modifier = Modifier.testTag("copy_stream_key_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy Stream Key",
                                tint = colors.textMuted
                            )
                        }
                        IconButton(
                            onClick = { isKeyVisible = !isKeyVisible },
                            enabled = !isSaving,
                            modifier = Modifier.testTag("toggle_stream_key_visibility_button")
                        ) {
                            Icon(
                                imageVector = if (isKeyVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle Key Visibility",
                                tint = colors.textMuted
                            )
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedBorderColor = colors.primary,
                    unfocusedBorderColor = colors.border,
                    focusedLabelColor = colors.primary,
                    unfocusedLabelColor = colors.textMuted
                ),
                modifier = Modifier.fillMaxWidth().testTag("stream_key_input")
            )

            validationError?.let { err ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = colors.warningOrange.copy(alpha = 0.14f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, colors.warningOrange.copy(alpha = 0.55f), RoundedCornerShape(12.dp)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Error, contentDescription = "Error", tint = colors.warningOrange)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = err, color = colors.warningOrange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                modifier = Modifier
                    .fillMaxWidth()
                    .kuAccentCard(KuAccent.EMERALD_TEAL, cornerRadius = if (isTrendy) 24.dp else 14.dp),
                shape = RoundedCornerShape(if (isTrendy) 24.dp else 14.dp)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Lock, contentDescription = "Encrypted", tint = colors.success)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Your stream key is encrypted with Android Keystore AES-256.",
                        color = colors.textMuted,
                        fontSize = 12.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            val isColorful = KuTheme.isColorful
            Button(
                onClick = {
                    if (!rtmpUrl.contains("://")) {
                        validationError = "Please enter a valid RTMP URL (e.g. rtmp://server/live)"
                        return@Button
                    }
                    if (streamKey.isBlank()) {
                        validationError = "Stream Key cannot be empty"
                        return@Button
                    }
                    isSaving = true
                    onSaveConfig(
                        profileName, initialDestination, rtmpUrl, streamKey,
                        {
                            isSaving = false
                            Toast.makeText(context, "RTMP settings saved", Toast.LENGTH_SHORT).show()
                            onNavigateHome()
                        },
                        { err ->
                            isSaving = false
                            validationError = err
                        }
                    )
                },
                enabled = !isSaving,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTrendy) 58.dp else 52.dp)
                    .then(
                        when {
                            isTrendy -> Modifier.trendyPillButton(colors.trendyPillBg, enabled = !isSaving)
                            isFresh -> Modifier.freshPrimaryButton(colors.freshPurple, cornerRadius = 16.dp, enabled = !isSaving)
                            isColorful && !isSaving -> Modifier.clip(RoundedCornerShape(14.dp)).background(kuPrimaryCtaBrush())
                            else -> Modifier
                        }
                    )
                    .testTag("save_rtmp_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isTrendy || isFresh || (isColorful && !isSaving)) Color.Transparent else colors.primary,
                    contentColor = if (isTrendy) colors.trendyPillContent else Color.White,
                    disabledContainerColor = if (isTrendy || isFresh) Color.Transparent else colors.primary.copy(alpha = 0.5f),
                    disabledContentColor = if (isTrendy) colors.trendyPillContent.copy(alpha = 0.7f) else Color.White
                ),
                shape = RoundedCornerShape(if (isTrendy) 999.dp else if (isFresh) 16.dp else 14.dp)
            ) {
                if (isSaving) {
                    Text("Saving...", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                } else {
                    Icon(Icons.Rounded.Check, contentDescription = "Save")
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Save Configuration", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        }
    }
}
