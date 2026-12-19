package com.zerolag.livestudio.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuMonoFontFamily
import com.example.ui.theme.KuTheme
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.service.RemoteControlServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun generateRemoteQrBitmap(content: String, sizePx: Int = 420): Bitmap? {
    if (content.isBlank() || sizePx <= 0) return null
    return try {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE
            }
        }
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    } catch (_: Exception) {
        null
    }
}

internal fun ensureHttpRemoteUrl(rawUrl: String?): String? {
    val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        trimmed.startsWith("http://", ignoreCase = true) -> "http://${trimmed.substring(7)}"
        trimmed.startsWith("https://", ignoreCase = true) -> "http://${trimmed.substring(8)}"
        else -> "http://$trimmed"
    }
}

@Composable
fun RemoteLiveViewCard(
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val studioPrefs = remember(context) { StudioPreferences(context) }

    val serverStatus by RemoteControlServer.serverState.collectAsStateWithLifecycle()
    val remoteEnabled by studioPrefs.remoteLiveViewEnabled.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isRemoteLiveViewEnabledSync()
    )
    val allowRemoteStop by studioPrefs.remoteStopAllowed.collectAsStateWithLifecycle(
        initialValue = studioPrefs.isRemoteStopAllowedSync()
    )

    DisposableEffect(context) {
        RemoteControlServer.ensureNetworkCallbackRegistered(context)
        RemoteControlServer.refreshState(context)
        onDispose { }
    }

    var showResetKeyConfirmDialog by remember { mutableStateOf(false) }

    val activeUrl = ensureHttpRemoteUrl(serverStatus.url)
    val qrBitmap by produceState<Bitmap?>(initialValue = null, activeUrl) {
        value = if (activeUrl != null) {
            withContext(Dispatchers.Default) {
                generateRemoteQrBitmap(activeUrl)
            }
        } else {
            null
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
                    else -> Modifier.kuColorfulBorder(KuAccent.CYAN_BLUE, cornerRadius = cardCorner)
                }
            )
            .testTag("remote_live_view_card"),
        colors = CardDefaults.cardColors(containerColor = if (isTrendy) Color.Transparent else colors.surface),
        shape = RoundedCornerShape(cardCorner)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable {
                        RemoteControlServer.setRemoteEnabled(context, !remoteEnabled)
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                KuGradientIconTile(
                    icon = Icons.Rounded.WifiTethering,
                    contentDescription = "Remote Live View",
                    accent = if (remoteEnabled && serverStatus.isRunning) KuAccent.EMERALD_TEAL else KuAccent.CYAN_BLUE,
                    fallbackColor = if (remoteEnabled && serverStatus.isRunning) colors.success else colors.primary,
                    size = 38.dp,
                    iconSize = 20.dp
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Remote Live View",
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    Text(
                        text = if (remoteEnabled && serverStatus.isRunning) {
                            "Browser remote active on port ${serverStatus.port ?: 8080}"
                        } else {
                            "Control scenes and audio from a local browser"
                        },
                        color = colors.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                KuSwitch(
                    checked = remoteEnabled,
                    onCheckedChange = { checked ->
                        RemoteControlServer.setRemoteEnabled(context, checked)
                    },
                    modifier = Modifier.testTag("remote_live_view_switch")
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceElevated)
                    .border(1.dp, colors.border, RoundedCornerShape(12.dp))
                    .minimumInteractiveComponentSize()
                    .clickable {
                        RemoteControlServer.setAllowRemoteStop(context, !allowRemoteStop)
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.StopCircle,
                    contentDescription = "Allow Remote Stop",
                    tint = if (allowRemoteStop) colors.liveRed else colors.textMuted,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Allow Remote Stop",
                        color = colors.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "Allow ending broadcast from remote browser",
                        color = colors.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                KuSwitch(
                    checked = allowRemoteStop,
                    onCheckedChange = { allowed ->
                        RemoteControlServer.setAllowRemoteStop(context, allowed)
                    },
                    modifier = Modifier.testTag("remote_stop_allow_switch")
                )
            }

            if (remoteEnabled) {
                if (serverStatus.noLanIpError || serverStatus.lanIp == null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.warningOrange.copy(alpha = 0.14f))
                            .border(1.dp, colors.warningOrange.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                            .padding(12.dp)
                            .testTag("remote_live_view_no_network_text"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WifiOff,
                            contentDescription = "No WiFi or Hotspot",
                            tint = colors.warningOrange,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Connect to WiFi or hotspot",
                            color = colors.warningOrange,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else if (activeUrl != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceElevated)
                            .border(1.dp, colors.border, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Browser Link (Same WiFi / Hotspot)",
                            color = colors.textMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )

                        SelectionContainer {
                            Text(
                                text = activeUrl,
                                color = colors.secondary,
                                fontFamily = KuMonoFontFamily,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.surface)
                                    .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                                    .padding(10.dp)
                                    .testTag("remote_live_view_url")
                            )
                        }

                        Text(
                            text = "Stays active until app is closed. Use http:// on same Wi-Fi or Hotspot.",
                            color = colors.textMuted,
                            fontSize = 11.sp,
                            modifier = Modifier.testTag("remote_live_view_stays_active_note")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Remote Live View URL", activeUrl))
                                    Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("remote_copy_button"),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy Link", modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Copy", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }

                            OutlinedButton(
                                onClick = {
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, "KU LIVE Remote Live View")
                                        putExtra(Intent.EXTRA_TEXT, activeUrl)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "Share Remote Link"))
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("remote_share_button"),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = "Share Link", modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Share", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }

                            Button(
                                onClick = { showResetKeyConfirmDialog = true },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isTrendy) colors.trendyPillBg else colors.primary,
                                    contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                                ),
                                shape = if (isTrendy) RoundedCornerShape(999.dp) else ButtonDefaults.shape,
                                modifier = Modifier
                                    .weight(1.15f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("remote_rotate_key_button"),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Rounded.Key, contentDescription = "Reset Key", modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Reset Key", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }

                        val currentQrBitmap = qrBitmap
                        if (currentQrBitmap != null) {
                            val qrImageBitmap = remember(currentQrBitmap) { currentQrBitmap.asImageBitmap() }
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color.White)
                                        .padding(10.dp)
                                        .testTag("remote_qr_code")
                                ) {
                                    Image(
                                        bitmap = qrImageBitmap,
                                        contentDescription = "Remote Live View QR Code",
                                        modifier = Modifier.size(164.dp)
                                    )
                                }
                                Text(
                                    text = "Scan QR from another device on WiFi",
                                    color = colors.textMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showResetKeyConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showResetKeyConfirmDialog = false },
            containerColor = colors.surface,
            modifier = Modifier.safeDrawingPadding(),
            title = {
                Text(
                    text = "Reset Key?",
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Creates a new link and disables the old key.",
                    color = colors.textMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showResetKeyConfirmDialog = false
                        RemoteControlServer.rotateKeyAsync(context) {
                            Toast.makeText(context, "New key created; old link disabled", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.testTag("remote_reset_key_confirm_button")
                ) {
                    Text("Reset", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showResetKeyConfirmDialog = false },
                    modifier = Modifier.testTag("remote_reset_key_cancel_button")
                ) {
                    Text("Cancel", color = colors.textMuted)
                }
            }
        )
    }
}
