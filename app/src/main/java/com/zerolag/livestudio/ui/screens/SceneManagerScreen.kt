package com.zerolag.livestudio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuCtaPink
import com.example.ui.theme.KuCtaPurple
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.CanvasMode
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.ui.components.FreshScreenHeader
import com.zerolag.livestudio.ui.components.KuGradientIconTile
import com.zerolag.livestudio.ui.components.TrendyScreenHeader
import com.zerolag.livestudio.ui.components.kuAccentCard
import com.zerolag.livestudio.ui.components.kuSafeScreenInsets
import com.zerolag.livestudio.ui.components.kuTopBarInsets

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SceneManagerScreen(
    scenes: List<SceneEntity>,
    selectedSceneId: Long?,
    activeCanvasMode: CanvasMode = CanvasMode.LANDSCAPE,
    onSelectScene: (Long) -> Unit,
    onCreateScene: (String) -> Unit,
    onRenameScene: (SceneEntity, String) -> Unit = { _, _ -> },
    onDuplicateScene: (SceneEntity) -> Unit = {},
    onMoveSceneOrder: (Long, Boolean) -> Unit = { _, _ -> },
    onDeleteScene: (SceneEntity) -> Unit,
    onBack: () -> Unit
) {
    val colors = KuTheme.colors
    var showCreateDialog by remember { mutableStateOf(false) }
    var newSceneName by remember { mutableStateOf("") }
    var renameTargetScene by remember { mutableStateOf<SceneEntity?>(null) }
    var renameSceneText by remember { mutableStateOf("") }

    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy

    Scaffold(
        topBar = {
            if (isTrendy) {
                TrendyScreenHeader(
                    title = "Scene Manager",
                    onBack = onBack,
                    titleContent = {
                        Column {
                            Text(
                                text = "Scene Manager",
                                color = colors.textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 20.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = activeCanvasMode.displayLabel,
                                color = colors.textMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showCreateDialog = true },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("add_scene_button")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "Add Scene", tint = colors.textPrimary)
                        }
                    }
                )
            } else if (isFresh) {
                FreshScreenHeader(
                    title = "Scene Manager",
                    onBack = onBack,
                    titleContent = {
                        Column {
                            Text(
                                text = "Scene Manager",
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 20.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = activeCanvasMode.displayLabel,
                                color = Color.White.copy(alpha = 0.80f),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showCreateDialog = true },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("add_scene_button")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "Add Scene", tint = Color.White)
                        }
                    }
                )
            } else {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = "Scene Manager",
                                color = colors.textPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = activeCanvasMode.displayLabel,
                                color = colors.textMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showCreateDialog = true },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("add_scene_button")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "Add Scene", tint = colors.primary)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                    windowInsets = kuTopBarInsets()
                )
            }
        },
        containerColor = colors.background,
        contentWindowInsets = kuSafeScreenInsets(),
        modifier = Modifier.testTag("scene_manager_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp)
        ) {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(scenes.size, key = { idx -> scenes[idx].id }) { index ->
                    val scene = scenes[index]
                    val isSelected = scene.id == selectedSceneId
                    val canMoveUp = index > 0
                    val canMoveDown = index < scenes.lastIndex
                    val canDelete = scenes.size > 1
                    val isColorful = KuTheme.isColorful
                    val sceneAccent = remember(index) {
                        when (index % 4) {
                            0 -> KuAccent.PURPLE_MAGENTA
                            1 -> KuAccent.CYAN_BLUE
                            2 -> KuAccent.CORAL_ORANGE
                            else -> KuAccent.EMERALD_TEAL
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .kuAccentCard(sceneAccent, cornerRadius = 14.dp, selected = isSelected)
                            .clickable { onSelectScene(scene.id) }
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                if (isColorful || isFresh || isTrendy) {
                                    KuGradientIconTile(
                                        icon = Icons.Rounded.Layers,
                                        contentDescription = null,
                                        accent = sceneAccent,
                                        fallbackColor = colors.primary,
                                        size = 34.dp,
                                        iconSize = 18.dp,
                                        cornerRadius = 10.dp
                                    )
                                } else {
                                    Icon(Icons.Rounded.Layers, contentDescription = null, tint = colors.primary)
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = scene.name,
                                    color = colors.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            if (isSelected) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(if (isFresh || isTrendy) 999.dp else 8.dp))
                                        .then(
                                            when {
                                                isTrendy -> Modifier.background(colors.trendyGreen)
                                                isFresh -> Modifier.background(colors.freshPurple)
                                                isColorful -> Modifier.background(Brush.horizontalGradient(listOf(KuCtaPurple, KuCtaPink)))
                                                else -> Modifier.background(colors.primary)
                                            }
                                        )
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        "ACTIVE",
                                        color = if (isTrendy) colors.trendyAccentGreen else Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End
                        ) {
                            IconButton(
                                onClick = { onMoveSceneOrder(scene.id, true) },
                                enabled = canMoveUp,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("scene_move_up_${scene.id}")
                            ) {
                                Icon(
                                    Icons.Rounded.ArrowUpward,
                                    contentDescription = "Move Scene Up",
                                    tint = if (canMoveUp) colors.textPrimary else colors.textMuted.copy(alpha = 0.35f)
                                )
                            }
                            IconButton(
                                onClick = { onMoveSceneOrder(scene.id, false) },
                                enabled = canMoveDown,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("scene_move_down_${scene.id}")
                            ) {
                                Icon(
                                    Icons.Rounded.ArrowDownward,
                                    contentDescription = "Move Scene Down",
                                    tint = if (canMoveDown) colors.textPrimary else colors.textMuted.copy(alpha = 0.35f)
                                )
                            }
                            IconButton(
                                onClick = {
                                    renameTargetScene = scene
                                    renameSceneText = scene.name
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("scene_rename_${scene.id}")
                            ) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Rename Scene", tint = colors.textPrimary)
                            }
                            IconButton(
                                onClick = { onDuplicateScene(scene) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("scene_duplicate_${scene.id}")
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy Scene", tint = colors.textPrimary)
                            }
                            IconButton(
                                onClick = { onDeleteScene(scene) },
                                enabled = canDelete,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("scene_delete_${scene.id}")
                            ) {
                                Icon(
                                    Icons.Rounded.Delete,
                                    contentDescription = "Delete",
                                    tint = if (canDelete) colors.textMuted else colors.textMuted.copy(alpha = 0.35f)
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showCreateDialog) {
            AlertDialog(
                onDismissRequest = { showCreateDialog = false },
                modifier = Modifier.safeDrawingPadding(),
                title = { Text("Create New Scene", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
                text = {
                    OutlinedTextField(
                        value = newSceneName,
                        onValueChange = { newSceneName = it },
                        label = { Text("Scene Name") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary,
                            focusedBorderColor = colors.primary,
                            unfocusedBorderColor = colors.border
                        )
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (newSceneName.trim().isNotEmpty()) {
                                onCreateScene(newSceneName.trim())
                                newSceneName = ""
                                showCreateDialog = false
                            }
                        }
                    ) {
                        Text("Create", color = colors.primary, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showCreateDialog = false }) {
                        Text("Cancel", color = colors.textMuted)
                    }
                },
                containerColor = colors.surface
            )
        }

        renameTargetScene?.let { target ->
            AlertDialog(
                onDismissRequest = { renameTargetScene = null },
                modifier = Modifier.safeDrawingPadding(),
                title = { Text("Rename Scene", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
                text = {
                    OutlinedTextField(
                        value = renameSceneText,
                        onValueChange = { renameSceneText = it },
                        label = { Text("Scene Name") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary,
                            focusedBorderColor = colors.primary,
                            unfocusedBorderColor = colors.border
                        )
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val trimmed = renameSceneText.trim()
                            if (trimmed.isNotEmpty()) {
                                onRenameScene(target, trimmed)
                                renameTargetScene = null
                            }
                        }
                    ) {
                        Text("Save", color = colors.primary, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { renameTargetScene = null }) {
                        Text("Cancel", color = colors.textMuted)
                    }
                },
                containerColor = colors.surface
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceManagerScreen(
    sources: List<SourceEntity>,
    onToggleVisibility: (SourceEntity) -> Unit,
    onDeleteSource: (SourceEntity) -> Unit,
    onBack: () -> Unit
) {
    val colors = KuTheme.colors
    val isFresh = KuTheme.isFresh
    val isTrendy = KuTheme.isTrendy
    Scaffold(
        topBar = {
            when {
                isTrendy -> TrendyScreenHeader(title = "Layer & Source Manager", onBack = onBack)
                isFresh -> FreshScreenHeader(title = "Layer & Source Manager", onBack = onBack)
                else -> TopAppBar(
                    title = { Text("Layer & Source Manager", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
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
        modifier = Modifier.testTag("source_manager_screen")
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp)
        ) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(sources, key = { it.id }) { source ->
                    val isColorful = KuTheme.isColorful
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .kuAccentCard(KuAccent.CYAN_BLUE, cornerRadius = 14.dp, selected = source.isVisible && (isColorful || isFresh || isTrendy))
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.DragHandle,
                                contentDescription = "Reorder",
                                tint = when {
                                    isTrendy -> colors.trendyAccentBlue
                                    isFresh -> colors.freshBlue
                                    isColorful -> KuAccent.CYAN_BLUE.start
                                    else -> colors.textMuted
                                }
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(text = source.sourceName, color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(text = "Type: ${source.sourceType.name}", color = colors.textMuted, fontSize = 11.sp)
                            }
                        }

                        Row {
                            IconButton(
                                onClick = { onToggleVisibility(source) },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    imageVector = if (source.isVisible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                    contentDescription = "Visibility",
                                    tint = if (source.isVisible) colors.primary else colors.textMuted
                                )
                            }
                            IconButton(
                                onClick = { onDeleteSource(source) },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = colors.textMuted)
                            }
                        }
                    }
                }
            }
        }
    }
}
