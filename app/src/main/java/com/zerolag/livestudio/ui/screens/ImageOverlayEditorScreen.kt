package com.zerolag.livestudio.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.ui.components.FreshScreenHeader
import com.zerolag.livestudio.ui.components.TrendyScreenHeader
import com.zerolag.livestudio.ui.components.freshCard
import com.zerolag.livestudio.ui.components.freshPrimaryButton
import com.zerolag.livestudio.ui.components.kuColorfulBorder
import com.zerolag.livestudio.ui.components.kuPrimaryCtaBrush
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
import com.zerolag.livestudio.ui.components.trendyCard
import com.zerolag.livestudio.ui.components.trendyPillButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageOverlayEditorScreen(
    onAddImageSource: (imageUri: String) -> Unit,
    onBack: () -> Unit
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    var selectedImageUri by remember { mutableStateOf<Uri?>(null) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        selectedImageUri = uri
    }

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy

    Scaffold(
        topBar = {
            when {
                isTrendy -> TrendyScreenHeader(title = "Image Overlay", onBack = onBack)
                isFresh -> FreshScreenHeader(title = "Image Overlay", onBack = onBack)
                else -> TopAppBar(
                    title = { Text("Image Overlay", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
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
        modifier = Modifier.testTag("image_overlay_editor_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val isColorful = KuTheme.isColorful
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .then(
                        when {
                            isTrendy -> Modifier.trendyCard(cornerRadius = 24.dp)
                            isFresh -> Modifier.freshCard(cornerRadius = 20.dp)
                            else -> Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(colors.surface)
                                .kuColorfulBorder(KuAccent.EMERALD_TEAL, cornerRadius = 16.dp)
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (selectedImageUri != null) {
                    val thumbnailRequest = remember(context, selectedImageUri) {
                        ImageRequest.Builder(context)
                            .data(selectedImageUri)
                            .size(512)
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = thumbnailRequest,
                        contentDescription = "Selected Overlay Image",
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.Image, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(48.dp))
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("No image selected", color = colors.textMuted, fontSize = 13.sp)
                    }
                }
            }

            Button(
                onClick = {
                    photoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceElevated,
                    contentColor = colors.textPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("select_image_button"),
                shape = RoundedCornerShape(if (isTrendy) 999.dp else 14.dp)
            ) {
                Text("Select Image from Gallery", fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.weight(1f))

            Button(
                onClick = {
                    selectedImageUri?.let { uri ->
                        onAddImageSource(uri.toString())
                        onBack()
                    }
                },
                enabled = selectedImageUri != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTrendy) 58.dp else 52.dp)
                    .then(
                        when {
                            isTrendy -> Modifier.trendyPillButton(colors.trendyPillBg, enabled = selectedImageUri != null)
                            isFresh -> Modifier.freshPrimaryButton(colors.freshPurple, cornerRadius = 16.dp, enabled = selectedImageUri != null)
                            isColorful && selectedImageUri != null -> Modifier.clip(RoundedCornerShape(14.dp)).background(kuPrimaryCtaBrush())
                            else -> Modifier
                        }
                    )
                    .testTag("save_image_overlay_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isTrendy || isFresh || (isColorful && selectedImageUri != null)) Color.Transparent else colors.primary,
                    contentColor = if (isTrendy) colors.trendyPillContent else Color.White,
                    disabledContainerColor = if (isTrendy || isFresh) Color.Transparent else colors.primary.copy(alpha = 0.45f),
                    disabledContentColor = if (isTrendy) colors.trendyPillContent.copy(alpha = 0.7f) else Color.White
                ),
                shape = RoundedCornerShape(if (isTrendy) 999.dp else if (isFresh) 16.dp else 14.dp)
            ) {
                Text("Add Image Overlay", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}
