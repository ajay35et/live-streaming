package com.zerolag.livestudio.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuMonoFontFamily
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.util.CrashReportManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private const val MAX_SHARE_INTENT_CHARS = 65_000

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}

private fun crashFileLabel(file: File): String {
    val name = file.name
    return when {
        name.endsWith(".pb", ignoreCase = true) -> "Raw Native Tombstone (Protobuf)"
        name.endsWith("_logcat.txt", ignoreCase = true) -> "App Logcat Snapshot"
        name.startsWith("crash_jvm_", ignoreCase = true) -> "JVM Uncaught Crash Report"
        else -> "Exit Metadata Report"
    }
}

@Composable
fun LastCrashReportCard(
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val reportVersion by CrashReportManager.reportVersion.collectAsStateWithLifecycle()

    var crashFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var crashLog by remember { mutableStateOf("") }

    LaunchedEffect(reportVersion, context) {
        val (files, log) = withContext(Dispatchers.IO) {
            CrashReportManager.getCrashReportFiles(context) to CrashReportManager.readCrashLog(context)
        }
        crashFiles = files
        crashLog = log
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch {
                    val (files, log) = withContext(Dispatchers.IO) {
                        CrashReportManager.getCrashReportFiles(context) to CrashReportManager.readCrashLog(context)
                    }
                    crashFiles = files
                    crashLog = log
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasFiles = crashFiles.isNotEmpty()
    val hasLog = crashLog.isNotBlank()
    val hasAnyCrashData = hasFiles || hasLog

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
                    else -> Modifier.kuColorfulBorder(if (hasAnyCrashData) KuAccent.CORAL_ORANGE else KuAccent.PINK_ROSE, cornerRadius = cardCorner)
                }
            )
            .testTag("last_crash_report_card"),
        colors = CardDefaults.cardColors(containerColor = if (isTrendy) Color.Transparent else colors.surface),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    KuGradientIconTile(
                        icon = Icons.Rounded.BugReport,
                        contentDescription = "Last Crash Report",
                        accent = if (hasAnyCrashData) KuAccent.CORAL_ORANGE else KuAccent.PINK_ROSE,
                        fallbackColor = if (hasAnyCrashData) colors.warningOrange else colors.primary,
                        size = 38.dp,
                        iconSize = 20.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Last Crash Report",
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = when {
                                hasFiles -> "${crashFiles.size} crash file(s) ready"
                                hasLog -> "Crash summary log saved"
                                else -> "No crash reports recorded"
                            },
                            color = colors.textMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (hasAnyCrashData) colors.warningOrange.copy(alpha = 0.16f)
                            else colors.success.copy(alpha = 0.16f)
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = when {
                            hasFiles -> "${crashFiles.size} FILES"
                            hasLog -> "LOG SAVED"
                            else -> "CLEAN"
                        },
                        color = if (hasAnyCrashData) colors.warningOrange else colors.success,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (!hasAnyCrashData) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceElevated)
                        .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                        .padding(14.dp)
                ) {
                    Text(
                        text = "No crash reports found",
                        color = colors.textMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("crash_report_empty_text")
                    )
                }
            } else {
                if (hasFiles) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("crash_report_files_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        crashFiles.forEach { file ->
                            key(file.absolutePath) {
                                val isPb = file.name.endsWith(".pb", ignoreCase = true)
                                val isLogcat = file.name.endsWith("_logcat.txt", ignoreCase = true)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.surfaceElevated)
                                        .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                        .testTag("crash_file_row_${file.name}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = when {
                                            isPb -> Icons.Rounded.Memory
                                            isLogcat -> Icons.Rounded.Terminal
                                            else -> Icons.Rounded.Description
                                        },
                                        contentDescription = crashFileLabel(file),
                                        tint = if (isPb) colors.warningOrange else colors.secondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = file.name,
                                            color = colors.textPrimary,
                                            fontFamily = KuMonoFontFamily,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${crashFileLabel(file)} • ${formatFileSize(file.length())}",
                                            color = colors.textMuted,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            try {
                                                val shareIntent = CrashReportManager.buildShareFileIntent(context, file)
                                                context.startActivity(shareIntent)
                                            } catch (e: Throwable) {
                                                Toast.makeText(
                                                    context,
                                                    "Failed to share file: ${e.message}",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("share_crash_file_${file.name}"),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Share,
                                            contentDescription = "Share ${file.name}",
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Share file", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                try {
                                    val zipIntent = CrashReportManager.buildShareAllZipIntent(context, crashFiles)
                                    if (zipIntent != null) {
                                        context.startActivity(zipIntent)
                                    } else {
                                        Toast.makeText(context, "Failed to create ZIP", Toast.LENGTH_SHORT).show()
                                    }
                                } catch (e: Throwable) {
                                    Toast.makeText(
                                        context,
                                        "Failed to share all: ${e.message}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isTrendy) colors.trendyPillBg else colors.primary,
                                contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                            ),
                            shape = if (isTrendy) RoundedCornerShape(999.dp) else ButtonDefaults.shape,
                            modifier = Modifier
                                .weight(1.2f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("crash_report_share_all_button"),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderZip,
                                contentDescription = "Share all crash files as ZIP",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Share all", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = {
                                CrashReportManager.clearCrashLog(context)
                                crashFiles = emptyList()
                                crashLog = ""
                                Toast.makeText(context, "Crash reports cleared", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("crash_report_clear_button"),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Clear Crash Reports",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Clear", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                if (hasLog) {
                    val logScrollState = rememberScrollState()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 84.dp, max = 210.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceElevated)
                            .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                            .verticalScroll(logScrollState)
                            .padding(12.dp)
                    ) {
                        SelectionContainer {
                            Text(
                                text = crashLog,
                                color = colors.textPrimary,
                                fontFamily = KuMonoFontFamily,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                modifier = Modifier.testTag("crash_report_text")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("KU LIVE Crash Report", crashLog))
                                Toast.makeText(context, "Crash report copied", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("crash_report_copy_button"),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy Crash Report", modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Copy", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }

                        OutlinedButton(
                            onClick = {
                                val payload = if (crashLog.length > MAX_SHARE_INTENT_CHARS) {
                                    "[...truncated older entries for share...]\n" +
                                        crashLog.takeLast(MAX_SHARE_INTENT_CHARS)
                                } else {
                                    crashLog
                                }
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "KU LIVE Crash Report")
                                    putExtra(Intent.EXTRA_TEXT, payload)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Share Crash Report"))
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("crash_report_share_button"),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share Crash Text", modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Share text", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }

                        if (!hasFiles) {
                            OutlinedButton(
                                onClick = {
                                    CrashReportManager.clearCrashLog(context)
                                    crashFiles = emptyList()
                                    crashLog = ""
                                    Toast.makeText(context, "Crash log cleared", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("crash_report_clear_button"),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear Crash Report", modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Clear", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}
