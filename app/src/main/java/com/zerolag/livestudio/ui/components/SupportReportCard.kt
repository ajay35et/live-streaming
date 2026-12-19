package com.zerolag.livestudio.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Share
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
import com.zerolag.livestudio.util.SessionReportGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SupportReportCard(
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val reportVersion by CrashReportManager.reportVersion.collectAsStateWithLifecycle()

    var reportSummaryVerdict by remember { mutableStateOf("No stream session or crash recorded") }
    var reportFileName by remember { mutableStateOf(SessionReportGenerator.formatReportFileName()) }
    var hasCrashOrIssue by remember { mutableStateOf(false) }
    var hasAnyData by remember { mutableStateOf(false) }

    fun refreshSnapshotAsync() {
        scope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val generated = SessionReportGenerator.buildReport(context)
                val anyData = SessionReportGenerator.hasAnyReportData(context)
                Triple(generated, anyData, CrashReportManager.readCrashLog(context).isNotBlank())
            }
            val (generated, anyData, hasCrash) = snapshot
            reportSummaryVerdict = generated.summaryVerdict
            reportFileName = generated.fileName
            hasAnyData = anyData
            hasCrashOrIssue = hasCrash || generated.probableCauses.isNotEmpty()
        }
    }

    LaunchedEffect(reportVersion, context) {
        refreshSnapshotAsync()
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshSnapshotAsync()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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
                    else -> Modifier.kuColorfulBorder(if (hasCrashOrIssue) KuAccent.CORAL_ORANGE else KuAccent.PURPLE_MAGENTA, cornerRadius = cardCorner)
                }
            )
            .testTag("support_report_card"),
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
                        contentDescription = "Session Report",
                        accent = if (hasCrashOrIssue) KuAccent.CORAL_ORANGE else KuAccent.PURPLE_MAGENTA,
                        fallbackColor = if (hasCrashOrIssue) colors.warningOrange else colors.primary,
                        size = 38.dp,
                        iconSize = 20.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Session Report",
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "Crash log, stream health & timeline ($reportFileName)",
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
                            if (hasCrashOrIssue) colors.warningOrange.copy(alpha = 0.16f)
                            else colors.success.copy(alpha = 0.16f)
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = if (hasCrashOrIssue) "ISSUE" else if (hasAnyData) "READY" else "CLEAN",
                        color = if (hasCrashOrIssue) colors.warningOrange else colors.success,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceElevated)
                    .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                    .padding(12.dp)
            ) {
                Text(
                    text = reportSummaryVerdict,
                    color = colors.textPrimary,
                    fontFamily = KuMonoFontFamily,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("support_report_verdict_text")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            try {
                                val shareIntent = withContext(Dispatchers.IO) {
                                    SessionReportGenerator.buildShareReportIntent(context)
                                }
                                withContext(Dispatchers.Main) {
                                    context.startActivity(shareIntent)
                                }
                            } catch (e: Throwable) {
                                showToastOnMain(context, "Failed to share report: ${e.message}")
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isTrendy) colors.trendyPillBg else colors.primary,
                        contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                    ),
                    shape = if (isTrendy) RoundedCornerShape(999.dp) else ButtonDefaults.shape,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("share_report_button"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "Share report",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share report", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val reportText = withContext(Dispatchers.IO) {
                                SessionReportGenerator.generateReportText(context)
                            }
                            withContext(Dispatchers.Main) {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("KU LIVE Session Report", reportText))
                                showToastOnMain(context, "Session report copied")
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("copy_report_button"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy report",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy report", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            OutlinedButton(
                onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            SessionReportGenerator.clearAllReports(context)
                        }
                        withContext(Dispatchers.Main) {
                            refreshSnapshotAsync()
                            showToastOnMain(context, "Old reports cleared")
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("clear_old_reports_button"),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Clear old reports",
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Clear old reports", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private fun showToastOnMain(context: Context, message: String) {
    if (Looper.myLooper() != null) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    } else {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}
