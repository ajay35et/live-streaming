package com.zerolag.livestudio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraFront
import androidx.compose.material.icons.rounded.CameraRear
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.CameraShape
import com.zerolag.livestudio.ui.components.FreshScreenHeader
import com.zerolag.livestudio.ui.components.KuSectionLabel
import com.zerolag.livestudio.ui.components.KuSwitch
import com.zerolag.livestudio.ui.components.TrendyScreenHeader
import com.zerolag.livestudio.ui.components.freshPrimaryButton
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuPrimaryCtaBrush
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
import com.zerolag.livestudio.ui.components.trendyPillButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraSettingsScreen(
    onAddOrUpdateCamera: (shape: CameraShape, isFront: Boolean, isMirrored: Boolean) -> Unit,
    onBack: () -> Unit
) {
    val colors = KuTheme.colors
    var selectedShape by remember { mutableStateOf(CameraShape.CIRCULAR) }
    var isFrontCamera by remember { mutableStateOf(true) }
    var isMirrored by remember { mutableStateOf(true) }
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy

    Scaffold(
        topBar = {
            when {
                isTrendy -> TrendyScreenHeader(title = "Facecam & Camera", onBack = onBack)
                isFresh -> FreshScreenHeader(title = "Facecam & Camera", onBack = onBack)
                else -> TopAppBar(
                    title = { Text("Facecam & Camera", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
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
        modifier = Modifier.testTag("camera_settings_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            val isColorful = KuTheme.isColorful
            KuSectionLabel(title = "CAMERA FRAME SHAPE", accent = KuAccent.PURPLE_MAGENTA)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Card(
                    modifier = Modifier
                        .weight(1f)
                        .kuAccentCard(
                            KuAccent.PURPLE_MAGENTA,
                            cornerRadius = if (isTrendy) 24.dp else 16.dp,
                            selected = selectedShape == CameraShape.CIRCULAR
                        )
                        .clickable { selectedShape = CameraShape.CIRCULAR },
                    colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                    shape = RoundedCornerShape(if (isTrendy) 24.dp else 16.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .then(
                                    when {
                                        isTrendy -> Modifier.background(colors.trendyAccentPurple)
                                        isFresh -> Modifier.background(colors.freshPurple)
                                        isColorful -> Modifier.background(kuPrimaryCtaBrush())
                                        else -> Modifier.background(colors.primary)
                                    }
                                )
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Circular Facecam", color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Card(
                    modifier = Modifier
                        .weight(1f)
                        .kuAccentCard(
                            KuAccent.CYAN_BLUE,
                            cornerRadius = if (isTrendy) 24.dp else 16.dp,
                            selected = selectedShape == CameraShape.RECTANGULAR
                        )
                        .clickable { selectedShape = CameraShape.RECTANGULAR },
                    colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                    shape = RoundedCornerShape(if (isTrendy) 24.dp else 16.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .then(
                                    when {
                                        isTrendy -> Modifier.background(colors.trendyAccentBlue)
                                        isFresh -> Modifier.background(colors.freshBlue)
                                        isColorful -> Modifier.background(Brush.linearGradient(listOf(KuAccent.CYAN_BLUE.start, KuAccent.CYAN_BLUE.end)))
                                        else -> Modifier.background(colors.secondary)
                                    }
                                )
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Rectangular Box", color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            KuSectionLabel(title = "CAMERA SENSOR", accent = KuAccent.CYAN_BLUE)

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilterChip(
                    selected = isFrontCamera,
                    onClick = { isFrontCamera = true },
                    label = { Text("Front Camera") },
                    leadingIcon = { Icon(Icons.Rounded.CameraFront, contentDescription = null) },
                    shape = if (isTrendy) RoundedCornerShape(999.dp) else FilterChipDefaults.shape,
                    border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(enabled = true, selected = isFrontCamera),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = when {
                            isTrendy -> colors.trendyPillBg
                            isFresh -> colors.freshPurple
                            else -> colors.primary
                        },
                        selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White,
                        selectedLeadingIconColor = if (isTrendy) colors.trendyPillContent else Color.White,
                        containerColor = if (isFresh || isTrendy) colors.surfaceElevated else Color.Unspecified,
                        labelColor = if (isFresh || isTrendy) colors.textPrimary else Color.Unspecified
                    )
                )
                FilterChip(
                    selected = !isFrontCamera,
                    onClick = { isFrontCamera = false },
                    label = { Text("Rear Camera") },
                    leadingIcon = { Icon(Icons.Rounded.CameraRear, contentDescription = null) },
                    shape = if (isTrendy) RoundedCornerShape(999.dp) else FilterChipDefaults.shape,
                    border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(enabled = true, selected = !isFrontCamera),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = when {
                            isTrendy -> colors.trendyPillBg
                            isFresh -> colors.freshPurple
                            else -> colors.primary
                        },
                        selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White,
                        selectedLeadingIconColor = if (isTrendy) colors.trendyPillContent else Color.White,
                        containerColor = if (isFresh || isTrendy) colors.surfaceElevated else Color.Unspecified,
                        labelColor = if (isFresh || isTrendy) colors.textPrimary else Color.Unspecified
                    )
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "Mirror Camera Preview", color = colors.textPrimary, fontSize = 14.sp)
                KuSwitch(
                    checked = isMirrored,
                    onCheckedChange = { isMirrored = it }
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            Button(
                onClick = {
                    onAddOrUpdateCamera(selectedShape, isFrontCamera, isMirrored)
                    onBack()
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
                    .testTag("save_camera_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isTrendy || isFresh || isColorful) Color.Transparent else colors.primary,
                    contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                ),
                shape = RoundedCornerShape(if (isTrendy) 999.dp else if (isFresh) 16.dp else 14.dp)
            ) {
                Text("Add Camera to Studio", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextOverlayEditorScreen(
    onAddTextSource: (text: String, colorHex: String, bgHex: String) -> Unit,
    onBack: () -> Unit
) {
    val colors = KuTheme.colors
    var textContent by remember { mutableStateOf("KU LIVE") }
    var selectedTextColor by remember { mutableStateOf("#FFFFFF") }
    var selectedBgColor by remember { mutableStateOf("#6525F5") }

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy

    Scaffold(
        topBar = {
            when {
                isTrendy -> TrendyScreenHeader(title = "Text Overlay", onBack = onBack)
                isFresh -> FreshScreenHeader(title = "Text Overlay", onBack = onBack)
                else -> TopAppBar(
                    title = { Text("Text Overlay", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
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
        modifier = Modifier.testTag("text_overlay_editor_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            OutlinedTextField(
                value = textContent,
                onValueChange = { textContent = it },
                label = { Text("Overlay Text") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedBorderColor = colors.primary,
                    unfocusedBorderColor = colors.border
                ),
                modifier = Modifier.fillMaxWidth().testTag("overlay_text_input")
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(80.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(android.graphics.Color.parseColor(selectedBgColor))),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = textContent,
                    color = Color(android.graphics.Color.parseColor(selectedTextColor)),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            val isColorfulText = KuTheme.isColorful
            Button(
                onClick = {
                    if (textContent.isNotEmpty()) {
                        onAddTextSource(textContent, selectedTextColor, selectedBgColor)
                        onBack()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTrendy) 58.dp else 52.dp)
                    .then(
                        when {
                            isTrendy -> Modifier.trendyPillButton(colors.trendyPillBg)
                            isFresh -> Modifier.freshPrimaryButton(colors.freshPurple, cornerRadius = 16.dp)
                            isColorfulText -> Modifier.clip(RoundedCornerShape(14.dp)).background(kuPrimaryCtaBrush())
                            else -> Modifier
                        }
                    )
                    .testTag("save_text_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isTrendy || isFresh || isColorfulText) Color.Transparent else colors.primary,
                    contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                ),
                shape = RoundedCornerShape(if (isTrendy) 999.dp else if (isFresh) 16.dp else 14.dp)
            ) {
                Text("Add Text Overlay", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserSourceEditorScreen(
    onAddBrowserSource: (url: String) -> Unit,
    onBack: () -> Unit
) {
    val colors = KuTheme.colors
    var webUrl by remember { mutableStateOf("") }
    var urlError by remember { mutableStateOf<String?>(null) }
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy

    Scaffold(
        topBar = {
            when {
                isTrendy -> TrendyScreenHeader(title = "Browser Overlay", onBack = onBack)
                isFresh -> FreshScreenHeader(title = "Browser Overlay", onBack = onBack)
                else -> TopAppBar(
                    title = { Text("Browser Overlay", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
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
        modifier = Modifier.testTag("browser_source_editor_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(
                value = webUrl,
                onValueChange = {
                    webUrl = it
                    urlError = null
                },
                label = { Text("Browser Overlay URL (https://...)") },
                placeholder = { Text("https://streamelements.com/overlay/...") },
                isError = urlError != null,
                supportingText = urlError?.let { msg -> { Text(msg, color = colors.warningOrange) } },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedBorderColor = colors.primary,
                    unfocusedBorderColor = colors.border
                ),
                modifier = Modifier.fillMaxWidth().testTag("browser_url_input")
            )

            Text(
                text = "Keep this link private; it contains your secret token.",
                color = colors.textMuted,
                fontSize = 12.sp
            )

            Spacer(modifier = Modifier.weight(1f))

            val isColorfulBrowser = KuTheme.isColorful
            Button(
                onClick = {
                    val trimmed = webUrl.trim()
                    if (!com.zerolag.livestudio.capture.BrowserLayerManager.isAllowedHttpsUrl(trimmed)) {
                        urlError = "URL must start with https://"
                    } else {
                        onAddBrowserSource(trimmed)
                        onBack()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTrendy) 58.dp else 52.dp)
                    .then(
                        when {
                            isTrendy -> Modifier.trendyPillButton(colors.trendyPillBg)
                            isFresh -> Modifier.freshPrimaryButton(colors.freshPurple, cornerRadius = 16.dp)
                            isColorfulBrowser -> Modifier.clip(RoundedCornerShape(14.dp)).background(kuPrimaryCtaBrush())
                            else -> Modifier
                        }
                    )
                    .testTag("save_browser_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isTrendy || isFresh || isColorfulBrowser) Color.Transparent else colors.primary,
                    contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                ),
                shape = RoundedCornerShape(if (isTrendy) 999.dp else if (isFresh) 16.dp else 14.dp)
            ) {
                Text("Add Browser Overlay", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}
