package com.zerolag.livestudio.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuCtaPink
import com.example.ui.theme.KuCtaPurple
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.PngTuberProfile
import com.zerolag.livestudio.ui.components.FreshScreenHeader
import com.zerolag.livestudio.ui.components.KuSectionLabel
import com.zerolag.livestudio.ui.components.PngTuberSlotPreview
import com.zerolag.livestudio.ui.components.TrendyScreenHeader
import com.zerolag.livestudio.ui.components.freshCard
import com.zerolag.livestudio.ui.components.freshPrimaryButton
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuColorfulBorder
import com.zerolag.livestudio.ui.components.kuPrimaryCtaBrush
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets
import com.zerolag.livestudio.ui.components.trendyCard
import com.zerolag.livestudio.ui.components.trendyPillButton
import com.zerolag.livestudio.util.MediaStorageUtil
import kotlinx.coroutines.launch

private data class PngTuberSlotSpec(
    val index: Int,
    val emoji: String,
    val shortTitle: String,
    val isTalking: Boolean,
    val isBlinking: Boolean
)

private val PNGTUBER_SLOT_SPECS = listOf(
    PngTuberSlotSpec(0, "👀😐", "Eyes Open • Mouth Closed", isTalking = false, isBlinking = false),
    PngTuberSlotSpec(1, "👀😮", "Eyes Open • Mouth Open", isTalking = true, isBlinking = false),
    PngTuberSlotSpec(2, "😑😐", "Eyes Closed • Mouth Closed", isTalking = false, isBlinking = true),
    PngTuberSlotSpec(3, "😑😮", "Eyes Closed • Mouth Open", isTalking = true, isBlinking = true)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PngTuberManagerScreen(
    profiles: List<PngTuberProfile>,
    onCreateProfile: suspend (
        name: String,
        slot1Uri: String,
        slot2Uri: String,
        slot3Uri: String,
        slot4Uri: String
    ) -> Unit,
    onUpdateProfile: suspend (
        profileId: String,
        newName: String,
        slot1Uri: String?,
        slot2Uri: String?,
        slot3Uri: String?,
        slot4Uri: String?
    ) -> Unit,
    onDeleteProfile: suspend (PngTuberProfile) -> Unit,
    onBack: () -> Unit
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showCreateDialog by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<PngTuberProfile?>(null) }
    var deletingProfile by remember { mutableStateOf<PngTuberProfile?>(null) }

    val isFresh = KuTheme.isFresh
    val isColorful = KuTheme.isColorful
    val isTrendy = KuTheme.isTrendy

    Scaffold(
        topBar = {
            if (isTrendy) {
                TrendyScreenHeader(
                    title = "PNGTuber",
                    onBack = onBack,
                    backButtonTag = "pngtuber_back_button",
                    titleContent = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "PNGTuber",
                                color = colors.textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 22.sp,
                                letterSpacing = (-0.3).sp
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(colors.trendyLilac)
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "BETA",
                                    color = colors.trendyAccentPurple,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    },
                    actions = {
                        Button(
                            onClick = { showCreateDialog = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.Transparent,
                                contentColor = colors.trendyPillContent
                            ),
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .heightIn(min = 48.dp)
                                .trendyPillButton(colors.trendyPillBg)
                                .testTag("pngtuber_create_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Create", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }
                    }
                )
            } else if (isFresh) {
                FreshScreenHeader(
                    title = "PNGTuber",
                    onBack = onBack,
                    backButtonTag = "pngtuber_back_button",
                    titleContent = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "PNGTuber",
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 20.sp
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color.White)
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "BETA",
                                    color = colors.freshPurple,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    },
                    actions = {
                        Button(
                            onClick = { showCreateDialog = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.Transparent,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .heightIn(min = 48.dp)
                                .freshPrimaryButton(colors.freshPink, cornerRadius = 14.dp)
                                .testTag("pngtuber_create_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Create", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }
                    }
                )
            } else {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "PNGTuber",
                                color = colors.textPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .then(
                                        if (isColorful) {
                                            Modifier.background(Brush.horizontalGradient(listOf(KuCtaPink, KuCtaPurple)))
                                        } else {
                                            Modifier
                                                .background(colors.accentSoft)
                                                .border(1.dp, colors.primary.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                        }
                                    )
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "BETA",
                                    color = if (isColorful) Color.White else colors.primary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("pngtuber_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back",
                                tint = colors.textPrimary
                            )
                        }
                    },
                    actions = {
                        Button(
                            onClick = { showCreateDialog = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isColorful) Color.Transparent else colors.primary,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .heightIn(min = 48.dp)
                                .then(
                                    if (isColorful) {
                                        Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(kuPrimaryCtaBrush())
                                    } else {
                                        Modifier
                                    }
                                )
                                .testTag("pngtuber_create_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Create", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                    windowInsets = kuTopBarInsets()
                )
            }
        },
        containerColor = colors.background,
        contentWindowInsets = kuSafeScreenInsets(),
        modifier = Modifier.testTag("pngtuber_manager_screen")
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "header_section") {
                KuSectionLabel(title = "AVATAR PROFILES", accent = KuAccent.AMBER_GOLD)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Upload 4 expressions (idle, talking, blinking) and add any profile inside Studio.",
                    color = colors.textMuted,
                    fontSize = 12.sp
                )
            }

            items(profiles.size, key = { idx -> profiles[idx].id }) { index ->
                val profile = profiles[index]
                PngTuberProfileRowCard(
                    profile = profile,
                    index = index,
                    onEditClick = { editingProfile = profile },
                    onDeleteClick = { deletingProfile = profile }
                )
            }
        }
    }

    if (showCreateDialog) {
        PngTuberEditorDialog(
            title = "Create PNGTuber Profile",
            initialName = "",
            initialSlots = listOf("", "", "", ""),
            allowImageSlotEditing = true,
            requireSlot1 = true,
            dialogTag = "pngtuber_create_dialog",
            nameInputTag = "pngtuber_create_name_input",
            saveButtonTag = "pngtuber_create_save_button",
            onPickImageToInternalStorage = { uri ->
                MediaStorageUtil.saveImageToAppStorage(context, uri)
            },
            onDeleteUnsavedPath = { path ->
                MediaStorageUtil.deleteMediaFile(context, path)
            },
            onSave = { name, slots ->
                scope.launch {
                    onCreateProfile(name, slots[0], slots[1], slots[2], slots[3])
                    showCreateDialog = false
                }
            },
            onDismiss = { showCreateDialog = false }
        )
    }

    editingProfile?.let { target ->
        PngTuberEditorDialog(
            title = if (target.isBuiltInDefault) "Rename Default Profile" else "Edit PNGTuber Profile",
            initialName = target.name,
            initialSlots = listOf(
                target.eyesOpenMouthClosedUri,
                target.eyesOpenMouthOpenUri,
                target.eyesClosedMouthClosedUri,
                target.eyesClosedMouthOpenUri
            ),
            allowImageSlotEditing = !target.isBuiltInDefault,
            requireSlot1 = !target.isBuiltInDefault,
            dialogTag = "pngtuber_edit_dialog",
            nameInputTag = "pngtuber_edit_name_input",
            saveButtonTag = "pngtuber_edit_save_button",
            onPickImageToInternalStorage = { uri ->
                MediaStorageUtil.saveImageToAppStorage(context, uri)
            },
            onDeleteUnsavedPath = { path ->
                MediaStorageUtil.deleteMediaFile(context, path)
            },
            onSave = { newName, slots ->
                scope.launch {
                    if (target.isBuiltInDefault) {
                        onUpdateProfile(target.id, newName, null, null, null, null)
                    } else {
                        onUpdateProfile(target.id, newName, slots[0], slots[1], slots[2], slots[3])
                    }
                    editingProfile = null
                }
            },
            onDismiss = { editingProfile = null }
        )
    }

    deletingProfile?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingProfile = null },
            containerColor = colors.surface,
            modifier = Modifier
                .safeDrawingPadding()
                .testTag("pngtuber_delete_confirm_dialog"),
            title = {
                Text(
                    text = "Delete PNGTuber Profile?",
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Delete \"${target.name}\" and remove any scene layers using this profile?",
                    color = colors.textMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            onDeleteProfile(target)
                            deletingProfile = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.liveRed,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.testTag("pngtuber_confirm_delete_button")
                ) {
                    Text("Delete", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deletingProfile = null },
                    modifier = Modifier.testTag("pngtuber_cancel_delete_button")
                ) {
                    Text("Cancel", color = colors.textMuted)
                }
            }
        )
    }
}

@Composable
private fun PngTuberProfileRowCard(
    profile: PngTuberProfile,
    index: Int = 0,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val colors = KuTheme.colors
    val isFresh = KuTheme.isFresh
    val isColorful = KuTheme.isColorful
    val isTrendy = KuTheme.isTrendy
    val cardAccent = if (profile.isBuiltInDefault) KuAccent.PURPLE_MAGENTA else KuAccent.AMBER_GOLD
    val freshTileColor = remember(index, colors) {
        val cycle = listOf(
            colors.freshPurple,
            colors.freshOrange,
            colors.freshBlue,
            colors.freshPink,
            colors.freshGreen
        )
        cycle[index % cycle.size]
    }
    val trendyPastelBg = remember(index, colors) {
        val cycle = listOf(
            colors.trendyLilac,
            colors.trendyYellow,
            colors.trendyBlue,
            colors.trendyPink,
            colors.trendyMint
        )
        cycle[index % cycle.size]
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    isTrendy -> Modifier.trendyCard(
                        cornerRadius = 24.dp,
                        containerColor = if (profile.isBuiltInDefault) colors.trendyLilac else trendyPastelBg
                    )
                    isFresh -> Modifier.freshCard(cornerRadius = 20.dp)
                    else -> Modifier.kuAccentCard(cardAccent, cornerRadius = 18.dp, selected = profile.isBuiltInDefault && isColorful)
                }
            )
            .testTag("pngtuber_profile_card_${profile.id}"),
        shape = RoundedCornerShape(if (isTrendy) 24.dp else if (isFresh) 20.dp else 18.dp),
        color = Color.Transparent,
        border = if (isColorful || isFresh || isTrendy) null else BorderStroke(
            1.dp,
            if (profile.isBuiltInDefault) colors.primary.copy(alpha = 0.45f) else colors.border
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(if (isTrendy) 16.dp else 14.dp))
                    .background(
                        when {
                            isTrendy -> if (colors.isDark) colors.surfaceElevated else Color.White.copy(alpha = 0.85f)
                            isFresh -> freshTileColor
                            else -> colors.surfaceElevated
                        }
                    )
                    .then(
                        if (isFresh || isTrendy) Modifier
                        else Modifier.kuColorfulBorder(cardAccent, cornerRadius = 14.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                PngTuberSlotPreview(
                    uriOrPath = profile.eyesOpenMouthClosedUri,
                    isTalking = false,
                    isBlinking = false,
                    contentDescription = profile.name,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(4.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = profile.name,
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (profile.isBuiltInDefault) colors.accentSoft else colors.surfaceElevated)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = if (profile.isBuiltInDefault) "DEFAULT" else "CUSTOM",
                            color = if (profile.isBuiltInDefault) colors.primary else colors.textMuted,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
                Text(
                    text = if (profile.isBuiltInDefault) {
                        "Built-in 4-state gamer avatar • Ready to stream"
                    } else {
                        "4-state voice-reactive PNGTuber"
                    },
                    color = colors.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onEditClick,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("pngtuber_edit_${profile.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "Edit ${profile.name}",
                        tint = colors.textPrimary
                    )
                }
                if (!profile.isBuiltInDefault) {
                    IconButton(
                        onClick = onDeleteClick,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("pngtuber_delete_${profile.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "Delete ${profile.name}",
                            tint = colors.liveRed
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PngTuberEditorDialog(
    title: String,
    initialName: String,
    initialSlots: List<String>,
    allowImageSlotEditing: Boolean,
    requireSlot1: Boolean,
    dialogTag: String,
    nameInputTag: String,
    saveButtonTag: String,
    onPickImageToInternalStorage: suspend (Uri) -> String,
    onDeleteUnsavedPath: (String) -> Unit,
    onSave: (name: String, slots: List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var profileName by remember { mutableStateOf(initialName) }
    val slotPaths = remember {
        mutableStateListOf(
            initialSlots.getOrElse(0) { "" },
            initialSlots.getOrElse(1) { "" },
            initialSlots.getOrElse(2) { "" },
            initialSlots.getOrElse(3) { "" }
        )
    }
    val newlySavedTempPaths = remember { mutableStateListOf<String>() }
    var pendingSlotIndex by remember { mutableStateOf<Int?>(null) }
    var isCopyingSlot by remember { mutableStateOf(false) }

    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val slotIdx = pendingSlotIndex
        pendingSlotIndex = null
        if (uri != null && slotIdx != null && slotIdx in 0..3) {
            scope.launch {
                isCopyingSlot = true
                try {
                    val savedPath = onPickImageToInternalStorage(uri)
                    val previous = slotPaths[slotIdx]
                    if (previous in newlySavedTempPaths && previous != savedPath) {
                        onDeleteUnsavedPath(previous)
                        newlySavedTempPaths.remove(previous)
                    }
                    newlySavedTempPaths.add(savedPath)
                    slotPaths[slotIdx] = savedPath
                } catch (e: Exception) {
                    Toast.makeText(context, "Could not load selected image", Toast.LENGTH_SHORT).show()
                } finally {
                    isCopyingSlot = false
                }
            }
        }
    }

    val cleanupUnsavedAndDismiss = {
        newlySavedTempPaths.forEach { tempPath ->
            onDeleteUnsavedPath(tempPath)
        }
        newlySavedTempPaths.clear()
        onDismiss()
    }

    val canSave = profileName.trim().isNotEmpty() &&
        (!requireSlot1 || slotPaths[0].isNotBlank()) &&
        !isCopyingSlot

    val isFresh = KuTheme.isFresh
    val isColorful = KuTheme.isColorful

    Dialog(
        onDismissRequest = cleanupUnsavedAndDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        if (isFresh) {
            val freshCardBg = when {
                colors.isAmoled -> Color(0xFF15131F)
                colors.isDark -> Color(0xFF26223D)
                else -> Color(0xFFF1EBFB)
            }
            val scrimColor = if (colors.isDark) {
                Color.Black.copy(alpha = 0.70f)
            } else {
                colors.freshPurple.copy(alpha = 0.70f)
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimColor)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = cleanupUnsavedAndDismiss
                    ),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .safeDrawingPadding()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                        .testTag(dialogTag),
                    shape = RoundedCornerShape(28.dp),
                    color = freshCardBg
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                drawCircle(
                                    color = colors.freshYellow.copy(alpha = 0.35f),
                                    radius = 55.dp.toPx(),
                                    center = Offset(size.width - 14.dp.toPx(), 18.dp.toPx())
                                )
                                drawCircle(
                                    color = colors.freshPurpleSoft.copy(alpha = 0.30f),
                                    radius = 30.dp.toPx(),
                                    center = Offset(size.width - 82.dp.toPx(), 24.dp.toPx())
                                )
                            }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = title,
                                color = colors.textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 19.sp
                            )

                            if (allowImageSlotEditing) {
                                Text(
                                    text = "Tap any expression box to upload a PNG/image. Slot 1 is required; empty slots automatically fall back.",
                                    color = colors.textMuted,
                                    fontSize = 12.sp
                                )

                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    for (rowIdx in 0 until 2) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            for (colIdx in 0 until 2) {
                                                val slotIdx = rowIdx * 2 + colIdx
                                                val spec = PNGTUBER_SLOT_SPECS[slotIdx]
                                                val uri = slotPaths[slotIdx]
                                                val isChosen = uri.isNotBlank()
                                                val slotBg = if (isChosen) {
                                                    colors.freshPurple.copy(alpha = 0.10f)
                                                } else {
                                                    colors.surface
                                                }
                                                val slotShape = RoundedCornerShape(14.dp)
                                                Box(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .aspectRatio(1f)
                                                        .clip(slotShape)
                                                        .background(slotBg)
                                                        .then(
                                                            if (isChosen) {
                                                                Modifier.border(2.dp, colors.freshPurple, slotShape)
                                                            } else {
                                                                Modifier.drawBehind {
                                                                    drawRoundRect(
                                                                        color = colors.freshPurple.copy(alpha = 0.50f),
                                                                        cornerRadius = CornerRadius(14.dp.toPx()),
                                                                        style = Stroke(
                                                                            width = 1.5.dp.toPx(),
                                                                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                                                                        )
                                                                    )
                                                                }
                                                            }
                                                        )
                                                        .clickable(enabled = !isCopyingSlot) {
                                                            pendingSlotIndex = slotIdx
                                                            pickerLauncher.launch(
                                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                                            )
                                                        }
                                                        .padding(8.dp)
                                                        .testTag("pngtuber_slot_${slotIdx + 1}")
                                                ) {
                                                    if (!isChosen) {
                                                        PngTuberSlotFaceHint(
                                                            eyesOpen = !spec.isBlinking,
                                                            mouthOpen = spec.isTalking,
                                                            modifier = Modifier
                                                                .fillMaxSize()
                                                                .padding(14.dp)
                                                        )
                                                    }
                                                    if (isChosen) {
                                                        PngTuberSlotPreview(
                                                            uriOrPath = uri,
                                                            isTalking = spec.isTalking,
                                                            isBlinking = spec.isBlinking,
                                                            contentDescription = spec.shortTitle,
                                                            modifier = Modifier
                                                                .fillMaxSize()
                                                                .padding(top = 18.dp, bottom = 14.dp)
                                                        )
                                                    } else {
                                                        Icon(
                                                            imageVector = Icons.Rounded.AddPhotoAlternate,
                                                            contentDescription = spec.shortTitle,
                                                            tint = colors.freshPurple,
                                                            modifier = Modifier
                                                                .size(30.dp)
                                                                .align(Alignment.Center)
                                                        )
                                                    }
                                                    Box(
                                                        modifier = Modifier
                                                            .align(Alignment.TopStart)
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .background(colors.background.copy(alpha = 0.85f))
                                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                                    ) {
                                                        Text(
                                                            text = spec.emoji,
                                                            fontSize = 11.sp
                                                        )
                                                    }
                                                    Text(
                                                        text = spec.shortTitle,
                                                        color = colors.textPrimary,
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.align(Alignment.BottomCenter)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = profileName,
                                onValueChange = { profileName = it },
                                label = { Text("Profile Name") },
                                placeholder = { Text("e.g. Chibi Cyber Cat") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = colors.surface,
                                    unfocusedContainerColor = colors.surface,
                                    focusedBorderColor = colors.freshPurple,
                                    unfocusedBorderColor = colors.border,
                                    focusedTextColor = colors.textPrimary,
                                    unfocusedTextColor = colors.textPrimary,
                                    focusedLabelColor = colors.freshPurple,
                                    unfocusedLabelColor = colors.textMuted
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag(nameInputTag)
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = cleanupUnsavedAndDismiss,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Cancel", color = colors.textMuted)
                                }
                                Button(
                                    onClick = {
                                        newlySavedTempPaths.clear()
                                        onSave(profileName.trim(), slotPaths.toList())
                                    },
                                    enabled = canSave,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.Transparent,
                                        contentColor = Color.White,
                                        disabledContainerColor = Color.Transparent,
                                        disabledContentColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .freshPrimaryButton(colors.freshPink, cornerRadius = 16.dp, enabled = canSave)
                                        .testTag(saveButtonTag)
                                ) {
                                    Text(if (isCopyingSlot) "Saving..." else "Save", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .safeDrawingPadding()
                    .kuColorfulBorder(KuAccent.AMBER_GOLD, cornerRadius = 22.dp)
                    .testTag(dialogTag),
                shape = RoundedCornerShape(22.dp),
                color = colors.surface,
                border = if (isColorful) null else BorderStroke(1.dp, colors.border)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )

                    if (allowImageSlotEditing) {
                        Text(
                            text = "Tap any expression box to upload a PNG/image. Slot 1 is required; empty slots automatically fall back.",
                            color = colors.textMuted,
                            fontSize = 12.sp
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            for (rowIdx in 0 until 2) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    for (colIdx in 0 until 2) {
                                        val slotIdx = rowIdx * 2 + colIdx
                                        val spec = PNGTUBER_SLOT_SPECS[slotIdx]
                                        val uri = slotPaths[slotIdx]
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .aspectRatio(1f)
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(colors.surfaceElevated)
                                                .border(
                                                    width = 1.dp,
                                                    color = if (uri.isNotBlank()) colors.primary else colors.border,
                                                    shape = RoundedCornerShape(14.dp)
                                                )
                                                .clickable(enabled = !isCopyingSlot) {
                                                    pendingSlotIndex = slotIdx
                                                    pickerLauncher.launch(
                                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                                    )
                                                }
                                                .padding(8.dp)
                                                .testTag("pngtuber_slot_${slotIdx + 1}")
                                        ) {
                                            if (uri.isNotBlank()) {
                                                PngTuberSlotPreview(
                                                    uriOrPath = uri,
                                                    isTalking = spec.isTalking,
                                                    isBlinking = spec.isBlinking,
                                                    contentDescription = spec.shortTitle,
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .padding(top = 18.dp, bottom = 14.dp)
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Rounded.AddPhotoAlternate,
                                                    contentDescription = spec.shortTitle,
                                                    tint = colors.textMuted,
                                                    modifier = Modifier
                                                        .size(30.dp)
                                                        .align(Alignment.Center)
                                                )
                                            }
                                            // Corner state emoji badge
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopStart)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(colors.background.copy(alpha = 0.85f))
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                Text(
                                                    text = spec.emoji,
                                                    fontSize = 11.sp
                                                )
                                            }
                                            // Bottom label
                                            Text(
                                                text = spec.shortTitle,
                                                color = colors.textPrimary,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.align(Alignment.BottomCenter)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = profileName,
                        onValueChange = { profileName = it },
                        label = { Text("Profile Name") },
                        placeholder = { Text("e.g. Chibi Cyber Cat") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(nameInputTag)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = cleanupUnsavedAndDismiss,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Cancel", color = colors.textMuted)
                        }
                        Button(
                            onClick = {
                                newlySavedTempPaths.clear()
                                onSave(profileName.trim(), slotPaths.toList())
                            },
                            enabled = canSave,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(saveButtonTag)
                        ) {
                            Text(if (isCopyingSlot) "Saving..." else "Save", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PngTuberSlotFaceHint(
    eyesOpen: Boolean,
    mouthOpen: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    val tint = (if (colors.isDark) Color.White else colors.freshPurple).copy(alpha = 0.15f)
    Canvas(modifier = modifier) {
        val s = minOf(size.width, size.height).coerceAtLeast(16f)
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = s * 0.42f
        val strokeW = (s * 0.055f).coerceAtLeast(2f)

        // Subtle face ring
        drawCircle(
            color = tint,
            radius = r,
            center = Offset(cx, cy),
            style = Stroke(width = strokeW)
        )

        val eyeX = r * 0.38f
        val eyeY = cy - r * 0.16f
        val eyeR = (r * 0.13f).coerceAtLeast(2f)
        if (eyesOpen) {
            drawCircle(color = tint, radius = eyeR, center = Offset(cx - eyeX, eyeY))
            drawCircle(color = tint, radius = eyeR, center = Offset(cx + eyeX, eyeY))
        } else {
            drawLine(
                color = tint,
                start = Offset(cx - eyeX - eyeR, eyeY),
                end = Offset(cx - eyeX + eyeR, eyeY),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
            drawLine(
                color = tint,
                start = Offset(cx + eyeX - eyeR, eyeY),
                end = Offset(cx + eyeX + eyeR, eyeY),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
        }

        val mouthY = cy + r * 0.32f
        if (mouthOpen) {
            val mw = r * 0.34f
            val mh = r * 0.28f
            drawOval(
                color = tint,
                topLeft = Offset(cx - mw * 0.5f, mouthY - mh * 0.5f),
                size = Size(mw, mh)
            )
        } else {
            drawLine(
                color = tint,
                start = Offset(cx - r * 0.22f, mouthY),
                end = Offset(cx + r * 0.22f, mouthY),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
        }
    }
}
