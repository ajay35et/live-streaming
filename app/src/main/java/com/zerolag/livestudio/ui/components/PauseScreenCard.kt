package com.zerolag.livestudio.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bumptech.glide.gifdecoder.GifDecoder
import com.bumptech.glide.gifdecoder.GifHeaderParser
import com.bumptech.glide.gifdecoder.StandardGifDecoder
import com.example.ui.theme.KuAccent
import com.example.ui.theme.KuCanvasViewportBg
import com.example.ui.theme.KuTheme
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.util.MediaStorageUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

private val PAUSE_BRB_TEXT_COLOR = Color(0xFFE2E8F0)
private val PAUSE_DEFAULT_GRADIENT_BRUSH = Brush.linearGradient(
    colors = listOf(
        Color(0xFF0B1020),
        Color(0xFF211647),
        Color(0xFF090B12)
    )
)

@Composable
fun PauseScreenCard(
    modifier: Modifier = Modifier
) {
    val colors = KuTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val studioPrefs = remember(context) { StudioPreferences(context) }

    val mediaPath by studioPrefs.pauseScreenMediaPath.collectAsStateWithLifecycle(
        initialValue = studioPrefs.getPauseScreenMediaPathSync()
    )
    val scaleMode by studioPrefs.pauseScreenScaleMode.collectAsStateWithLifecycle(
        initialValue = studioPrefs.getPauseScreenScaleModeSync()
    )

    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isPreviewGif by remember { mutableStateOf(false) }

    LaunchedEffect(mediaPath) {
        previewBitmap = null
        isPreviewGif = false
        val path = mediaPath
        if (path.isBlank()) return@LaunchedEffect

        val file = File(path)
        if (!file.exists() || !file.canRead()) return@LaunchedEffect

        val gif = withContext(Dispatchers.IO) { MediaStorageUtil.isGifMedia(path) }
        isPreviewGif = gif

        if (!gif) {
            val loaded = withContext(Dispatchers.IO) {
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 480 || bounds.outHeight / sample > 270) {
                        sample *= 2
                    }
                    BitmapFactory.decodeFile(
                        file.absolutePath,
                        BitmapFactory.Options().apply {
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                    )
                } catch (_: Throwable) {
                    null
                }
            }
            previewBitmap = loaded
        } else {
            val decoder = withContext(Dispatchers.IO) {
                try {
                    val bytes = file.readBytes()
                    val parser = GifHeaderParser()
                    parser.setData(bytes)
                    val header = parser.parseHeader()
                    if (header.numFrames <= 0) return@withContext null
                    var sample = 1
                    while (header.width / sample > 480 || header.height / sample > 270) {
                        sample *= 2
                    }
                    val provider = object : GifDecoder.BitmapProvider {
                        override fun obtain(w: Int, h: Int, config: Bitmap.Config): Bitmap =
                            Bitmap.createBitmap(w, h, config)
                        override fun release(bitmap: Bitmap) {}
                        override fun obtainByteArray(size: Int): ByteArray = ByteArray(size)
                        override fun release(bytes: ByteArray) {}
                        override fun obtainIntArray(size: Int): IntArray = IntArray(size)
                        override fun release(array: IntArray) {}
                    }
                    StandardGifDecoder(provider).apply {
                        setData(header, ByteBuffer.wrap(bytes), sample)
                    }
                } catch (_: Throwable) {
                    null
                }
            } ?: return@LaunchedEffect

            val frameCount = decoder.frameCount
            while (isActive) {
                val frame = withContext(Dispatchers.IO) {
                    try {
                        decoder.advance()
                        decoder.nextFrame
                    } catch (_: Throwable) {
                        null
                    }
                }
                if (frame != null && !frame.isRecycled) {
                    previewBitmap = frame
                }
                if (frameCount <= 1) break
                val delayMs = decoder.nextDelay.coerceIn(30, 1000)
                delay(delayMs.toLong())
            }
        }
    }

    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val previous = mediaPath
                    val savedPath = MediaStorageUtil.savePauseScreenMediaToAppStorage(
                        context = context,
                        uri = uri,
                        previousPath = previous
                    )
                    studioPrefs.setPauseScreenMediaPath(savedPath)
                    RtmpStreamEngine.getInstance(context).refreshPauseScreenMedia(savedPath, scaleMode)
                    Toast.makeText(context, "Pause Screen updated", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(context, "Failed to load image or GIF", Toast.LENGTH_SHORT).show()
                }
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
                    else -> Modifier.kuColorfulBorder(KuAccent.PINK_ROSE, cornerRadius = cardCorner)
                }
            )
            .testTag("pause_screen_card"),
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
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    KuGradientIconTile(
                        icon = Icons.Rounded.PauseCircleOutline,
                        contentDescription = "Pause Screen",
                        accent = KuAccent.PINK_ROSE,
                        fallbackColor = colors.primary,
                        size = 38.dp,
                        iconSize = 20.dp
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Pause Screen",
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = if (mediaPath.isBlank()) {
                                "Custom image or GIF shown when paused"
                            } else {
                                if (isPreviewGif) "Custom animated GIF active" else "Custom image active"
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
                        .background(colors.accentSoft)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = if (mediaPath.isBlank()) "DEFAULT" else if (isPreviewGif) "GIF" else "IMAGE",
                        color = colors.onAccentSoft,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // 16:9 Preview Container
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(KuCanvasViewportBg)
                    .border(1.dp, colors.border, RoundedCornerShape(12.dp))
                    .testTag("pause_screen_preview"),
                contentAlignment = Alignment.Center
            ) {
                val bmp = previewBitmap
                if (bmp != null && !bmp.isRecycled && mediaPath.isNotBlank()) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Pause Screen Preview",
                        contentScale = if (scaleMode == ScreenScaleMode.FIT) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(PAUSE_DEFAULT_GRADIENT_BRUSH),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Be right back",
                            color = PAUSE_BRB_TEXT_COLOR,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // FIT / CROP Scale Mode Selection
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Display:",
                    color = colors.textMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                FilterChip(
                    selected = scaleMode == ScreenScaleMode.CROP,
                    onClick = {
                        scope.launch {
                            studioPrefs.setPauseScreenScaleMode(ScreenScaleMode.CROP)
                            RtmpStreamEngine.getInstance(context).refreshPauseScreenMedia(mediaPath, ScreenScaleMode.CROP)
                        }
                    },
                    label = { Text("Crop", fontSize = 12.sp) },
                    shape = if (isTrendy) RoundedCornerShape(999.dp) else FilterChipDefaults.shape,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = if (isFresh || isTrendy) colors.surfaceElevated else Color.Unspecified,
                        labelColor = if (isFresh || isTrendy) colors.textMuted else Color.Unspecified,
                        selectedContainerColor = when {
                            isTrendy -> colors.trendyPillBg
                            isFresh -> colors.freshPurple
                            else -> colors.primary
                        },
                        selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White
                    ),
                    border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = scaleMode == ScreenScaleMode.CROP
                    ),
                    modifier = Modifier.testTag("pause_screen_scale_crop")
                )
                FilterChip(
                    selected = scaleMode == ScreenScaleMode.FIT,
                    onClick = {
                        scope.launch {
                            studioPrefs.setPauseScreenScaleMode(ScreenScaleMode.FIT)
                            RtmpStreamEngine.getInstance(context).refreshPauseScreenMedia(mediaPath, ScreenScaleMode.FIT)
                        }
                    },
                    label = { Text("Fit", fontSize = 12.sp) },
                    shape = if (isTrendy) RoundedCornerShape(999.dp) else FilterChipDefaults.shape,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = if (isFresh || isTrendy) colors.surfaceElevated else Color.Unspecified,
                        labelColor = if (isFresh || isTrendy) colors.textMuted else Color.Unspecified,
                        selectedContainerColor = when {
                            isTrendy -> colors.trendyPillBg
                            isFresh -> colors.freshPurple
                            else -> colors.primary
                        },
                        selectedLabelColor = if (isTrendy) colors.trendyPillContent else Color.White
                    ),
                    border = if (isFresh || isTrendy) null else FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = scaleMode == ScreenScaleMode.FIT
                    ),
                    modifier = Modifier.testTag("pause_screen_scale_fit")
                )
            }

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        mediaPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isTrendy) colors.trendyPillBg else colors.primary,
                        contentColor = if (isTrendy) colors.trendyPillContent else Color.White
                    ),
                    modifier = Modifier
                        .weight(1.4f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("pause_screen_pick_button"),
                    shape = RoundedCornerShape(if (isTrendy) 999.dp else 12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = "Choose Image or GIF",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Choose Image / GIF", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val previous = mediaPath
                            if (previous.isNotBlank()) {
                                MediaStorageUtil.deleteMediaFile(context, previous)
                            }
                            studioPrefs.setPauseScreenMediaPath("")
                            previewBitmap = null
                            isPreviewGif = false
                            RtmpStreamEngine.getInstance(context).refreshPauseScreenMedia("", scaleMode)
                            Toast.makeText(context, "Default Pause Screen restored", Toast.LENGTH_SHORT).show()
                        }
                    },
                    enabled = mediaPath.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("pause_screen_default_button"),
                    shape = RoundedCornerShape(if (isTrendy) 999.dp else 12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = "Reset to Default",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Default", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
