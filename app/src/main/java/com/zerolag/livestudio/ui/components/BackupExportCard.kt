package com.zerolag.livestudio.ui.components

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.backup.BackupExportResult
import com.zerolag.livestudio.data.backup.BackupImportMode
import com.zerolag.livestudio.data.backup.BackupManager
import com.zerolag.livestudio.data.backup.ParsedBackup
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import kotlinx.coroutines.launch

@Composable
fun BackupExportCard(
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember(context) { RtmpStreamEngine.getInstance(context) }
    val streamState by engine.rtmpClient.streamState.collectAsStateWithLifecycle()

    val isStreamLive = streamState == StreamState.LIVE ||
        streamState == StreamState.STALLED ||
        streamState == StreamState.PREPARING ||
        streamState == StreamState.CONNECTING ||
        streamState == StreamState.RECONNECTING ||
        streamState == StreamState.PAUSED

    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var lastExportResult by remember { mutableStateOf<BackupExportResult?>(null) }
    var pendingJsonForDeviceSave by remember { mutableStateOf<String?>(null) }
    var pendingImportBackup by remember { mutableStateOf<ParsedBackup?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }

    val saveToDeviceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val json = pendingJsonForDeviceSave
        pendingJsonForDeviceSave = null
        if (uri != null && json != null) {
            isBusy = true
            busyLabel = "Saving backup..."
            scope.launch {
                try {
                    BackupManager.writeBackupToUri(context, uri, json)
                    statusIsError = false
                    val summary = lastExportResult?.let { BackupManager.getSummaryMessage(it) }
                        ?: "Backup saved to device"
                    statusMessage = summary
                    Toast.makeText(context, "Backup saved to device", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    statusIsError = true
                    val err = e.message ?: "Failed to save backup"
                    statusMessage = err
                    Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                } finally {
                    isBusy = false
                    busyLabel = ""
                }
            }
        }
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            isBusy = true
            busyLabel = "Checking backup file..."
            scope.launch {
                try {
                    val parsed = BackupManager.readAndValidateBackupFromUri(context, uri)
                    statusIsError = false
                    statusMessage = null
                    pendingImportBackup = parsed
                } catch (e: Exception) {
                    statusIsError = true
                    val err = e.message ?: "Invalid or corrupted backup file"
                    statusMessage = err
                    Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                } finally {
                    isBusy = false
                    busyLabel = ""
                }
            }
        }
    }

    fun executeExport(openShareSheet: Boolean) {
        if (isBusy) return
        isBusy = true
        busyLabel = "Creating backup..."
        scope.launch {
            try {
                val result = BackupManager.exportBackup(context)
                lastExportResult = result
                val summary = BackupManager.getSummaryMessage(result)
                statusIsError = false
                statusMessage = summary
                if (openShareSheet) {
                    val shareIntent = BackupManager.buildShareIntent(context, result.cacheFile)
                    val chooser = Intent.createChooser(shareIntent, "Share KU LIVE Backup")
                    context.startActivity(chooser)
                } else {
                    pendingJsonForDeviceSave = result.jsonString
                    saveToDeviceLauncher.launch(result.fileName)
                }
            } catch (e: Exception) {
                statusIsError = true
                val err = e.message ?: "Failed to export backup"
                statusMessage = err
                Toast.makeText(context, err, Toast.LENGTH_LONG).show()
            } finally {
                isBusy = false
                busyLabel = ""
            }
        }
    }

    fun executeImport(parsed: ParsedBackup, mode: BackupImportMode) {
        if (isBusy) return
        isBusy = true
        busyLabel = "Importing backup..."
        scope.launch {
            try {
                val importResult = BackupManager.importBackup(
                    context = context,
                    parsedBackup = parsed,
                    mode = mode
                )
                statusIsError = false
                val msg = if (importResult.missingMediaCount > 0) {
                    "Imported ${importResult.importedSceneCount} scenes and ${importResult.importedSourceCount} sources (${importResult.missingMediaCount} media files missing)."
                } else {
                    "Imported ${importResult.importedSceneCount} scenes and ${importResult.importedSourceCount} sources."
                }
                statusMessage = msg
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                statusIsError = true
                val err = e.message ?: "Failed to import backup"
                statusMessage = err
                Toast.makeText(context, err, Toast.LENGTH_LONG).show()
            } finally {
                isBusy = false
                busyLabel = ""
            }
        }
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
                    else -> Modifier.kuColorfulBorder(KuAccent.AMBER_GOLD, cornerRadius = cardCorner)
                }
            )
            .testTag("backup_export_card"),
        colors = CardDefaults.cardColors(containerColor = if (isTrendy) Color.Transparent else colors.surface),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    KuGradientIconTile(
                        icon = Icons.Rounded.SaveAlt,
                        contentDescription = "Backup / Export",
                        accent = KuAccent.AMBER_GOLD,
                        fallbackColor = colors.primary,
                        size = 38.dp,
                        iconSize = 20.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Backup & Export",
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "Save or restore scenes, layers, and settings",
                            color = colors.textMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (isBusy) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceElevated)
                        .padding(10.dp)
                        .testTag("backup_progress_row"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = busyLabel.ifBlank { "Processing..." },
                        color = colors.textPrimary,
                        fontSize = 12.sp
                    )
                    SkeletonBox(
                        modifier = Modifier.fillMaxWidth().height(8.dp),
                        shape = RoundedCornerShape(4.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { executeExport(openShareSheet = true) },
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isTrendy) colors.trendyPillBg else colors.primary,
                        contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                    ),
                    shape = if (isTrendy) RoundedCornerShape(999.dp) else ButtonDefaults.shape,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("export_backup_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "Export backup",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export backup", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = { executeExport(openShareSheet = false) },
                    enabled = !isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("save_backup_to_device_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = "Save to device",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save to device", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            Button(
                onClick = {
                    if (!isStreamLive && !isBusy) {
                        openBackupLauncher.launch(arrayOf("*/*"))
                    }
                },
                enabled = !isStreamLive && !isBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceElevated,
                    contentColor = colors.textPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("import_backup_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.FileUpload,
                    contentDescription = "Import backup",
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isStreamLive) "Import backup (Stop stream first)" else "Import backup",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            if (isStreamLive) {
                Text(
                    text = "Stop stream to import",
                    color = colors.warningOrange,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.testTag("import_live_locked_note")
                )
            }

            if (lastExportResult?.hasSensitiveBrowserUrlWarning == true) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.warningOrange.copy(alpha = 0.14f))
                        .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .padding(10.dp)
                        .testTag("backup_browser_token_warning"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = "Browser link token warning",
                        tint = colors.warningOrange,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Browser link may include private alert tokens.",
                        color = colors.warningOrange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            statusMessage?.let { msg ->
                Text(
                    text = msg,
                    color = if (statusIsError) colors.warningOrange else colors.success,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.testTag("backup_status_message")
                )
            }
        }
    }

    pendingImportBackup?.let { parsed ->
        AlertDialog(
            onDismissRequest = { pendingImportBackup = null },
            title = {
                Text("Backup Import", color = colors.textPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "This replaces existing scenes. Continue?",
                        color = colors.textPrimary,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "Backup contains ${parsed.scenes.size} scenes and ${parsed.totalSourceCount} sources.",
                        color = colors.textMuted,
                        fontSize = 12.sp
                    )
                    if (parsed.missingMediaCount > 0) {
                        Text(
                            text = "${parsed.missingMediaCount} media files missing — re-pick in Studio.",
                            color = colors.warningOrange,
                            fontSize = 11.sp
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                pendingImportBackup = null
                                executeImport(parsed, BackupImportMode.REPLACE_ALL)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("import_replace_everything_button")
                        ) {
                            Text("Replace everything", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = {
                                pendingImportBackup = null
                                executeImport(parsed, BackupImportMode.ADD_AS_NEW_SCENES)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("import_add_scenes_button")
                        ) {
                            Text("Add as new scenes", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { pendingImportBackup = null },
                    modifier = Modifier.testTag("import_cancel_button")
                ) {
                    Text("Cancel", color = colors.textMuted)
                }
            },
            containerColor = colors.surface,
            modifier = Modifier
                .safeDrawingPadding()
                .testTag("import_backup_confirm_dialog")
        )
    }
}
